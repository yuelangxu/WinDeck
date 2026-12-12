#requires -Version 5.1
<#
.SYNOPSIS
Start an ADB-assisted WinDeck virtual display on explicit local requests.
.EXAMPLE
.\Start-AndroidWindows.ps1 -Serial DEVICE_ID
.EXAMPLE
.\Start-AndroidWindows.ps1 -Serial DEVICE_ID -Once
.EXAMPLE
.\Start-AndroidWindows.ps1 -Serial DEVICE_ID -IdleSeconds 30
.NOTES
Requires WinDeck already installed, a user-authorized device and adb.exe on
PATH. This helper uses its bundled scrcpy server without installing a desktop
client. Each display uses a separate loopback-only ADB forward
and a reverse endpoint on the selected device. No device settings or grants.
Ctrl+C stops accepting requests and releases this helper's tunnels. With
-Once, the helper waits for that display to close before removing its tunnels.
-IdleSeconds sets an optional timeout before the first display or after the
last display closes. Zero keeps listening while idle.
The versioned server file stays in /data/local/tmp for subsequent sessions.

The bundled server is the unmodified scrcpy v4.0 release from Genymobile.
Copyright (C) 2018 Genymobile
Copyright (C) 2018-2026 Romain Vimont
Licensed under Apache License 2.0. See scrcpy/LICENSE.
Source https://github.com/Genymobile/scrcpy/tree/v4.0/server
Binary https://github.com/Genymobile/scrcpy/releases/download/v4.0/scrcpy-server-v4.0
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory=$false)]
    [ValidatePattern('\A[A-Za-z0-9][A-Za-z0-9._:-]{0,127}\z')]
    [string]$Serial,
    [switch]$Once,
    [switch]$Check,
    [ValidateRange(0,2147483647)]
    [int]$IdleSeconds = 0
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# Release asset "scrcpy-server-v4.0" (732,226 bytes). The wire protocol is
# version-specific. Never substitute the host's installed scrcpy-server.
# https://api.github.com/repos/Genymobile/scrcpy/releases/tags/v4.0
$expected = '84924bd564a1eb6089c872c7521f968058977f91f5ff02514a8c74aff3210f3a'
$remote = '/data/local/tmp/windeck-scrcpy-4.0.jar'
$adb = (Get-Command adb.exe -CommandType Application | Select-Object -First 1).Source
if (!$Serial) {
    $devices = @(& $adb devices | ForEach-Object {
        if ($_ -cmatch '\A([A-Za-z0-9][A-Za-z0-9._:-]{0,127})\s+device\s*\z') { $Matches[1] }
    })
    if ($devices.Count -ne 1) {
        throw 'Connect one authorized Android device or use Start-AndroidWindows.ps1 -Serial DEVICE_ID.'
    }
    $Serial = $devices[0]
}
$server = Join-Path $PSScriptRoot 'scrcpy\scrcpy-server-v4.0.bin'
if (!(Test-Path -LiteralPath $server -PathType Leaf) -or
    (Get-Item -LiteralPath $server).Length -ne 732226 -or
    (Get-FileHash -Algorithm SHA256 -LiteralPath $server).Hash -ne $expected) {
    throw 'The bundled scrcpy server is missing or does not match the official 4.0 release.'
}

$logs = Join-Path (Split-Path -LiteralPath $PSScriptRoot) 'work\AndroidWindows'
[void](New-Item -ItemType Directory -Path $logs -Force)
$runId = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + $PID
$log = Join-Path $logs "$runId.log"
function Write-WinDeckStatus([string]$Text) {
    $line = (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' ' + $Text
    Add-Content -LiteralPath $log -Value $line -Encoding UTF8
    Write-Host $line
}

function Assert-WinDeckServer {
    $digest = & $adb -s $Serial shell sha256sum /data/local/tmp/windeck-scrcpy-4.0.jar
    if ($LASTEXITCODE -ne 0 -or "$digest" -cne "$expected  $remote") {
        throw 'The device copy of the WinDeck server failed verification.'
    }
}

# Filter at the device before reading any log messages. Never accept user
# supplied package names, components, executable paths or server options.
$package = @(& $adb -s $Serial shell cmd package list packages -U --user current local.windeck.mobile |
    Where-Object { $_ -cmatch '\Apackage:local\.windeck\.mobile\s+uid:[0-9]+\z' })
if ($LASTEXITCODE -ne 0 -or $package.Count -ne 1) {
    throw 'WinDeck must be installed for the current Android user on the selected device.'
}
$appUid = [int](($package[0] -split 'uid:')[1])
if ($appUid -lt 10000) { throw 'Unexpected Android application UID.' }

if ($Check) { Write-Host "Verified WinDeck on $Serial (UID $appUid) and the bundled scrcpy 4.0 server."; return }
& $adb -s $Serial push $server $remote
if ($LASTEXITCODE -ne 0) { throw 'Could not stage the verified scrcpy server.' }
Assert-WinDeckServer
# logcat -T 1 may replay one historical entry. Compare against the device's
# own clock, not the computer's clock, so old requests cannot consume -Once.
$now = & $adb -s $Serial shell date '+%s'
if ($LASTEXITCODE -ne 0 -or "$now" -cnotmatch '\A[0-9]{10,12}\z') {
    throw 'Could not read the Android session start time.'
}
$startEpoch = [long]$now

$sessions = @{}
$idle = New-Object System.Diagnostics.Stopwatch
function Test-WinDeckIdle {
    return $IdleSeconds -gt 0 -and $sessions.Count -eq 0 -and $idle.Elapsed.TotalSeconds -ge $IdleSeconds
}

function Close-WinDeckDisplay([string]$ScreenId) {
    if (!$sessions.ContainsKey($ScreenId)) { return }
    $session = $sessions[$ScreenId]
    # Check the exact endpoint pairs before removal. Never remove someone
    # else's binding if ADB restarted and recycled the original port.
    if ($session.Reversed) {
        try {
            $bindings = @(& $adb -s $Serial reverse --list)
            if ($LASTEXITCODE -ne 0) { throw 'Could not verify the reverse endpoint.' }
            $pair = '\A(?:\S+\s+)?localabstract:windeck_' + $ScreenId + '\s+tcp:' + $session.Port + '\s*\z'
            if ($bindings -cmatch $pair) {
                & $adb -s $Serial reverse --remove "localabstract:windeck_$ScreenId" | Out-Null
                if ($LASTEXITCODE -ne 0) { throw 'Could not remove the reverse endpoint.' }
            }
        } catch { Write-WinDeckStatus "Reverse cleanup for $ScreenId failed. $($_.Exception.Message)" }
    }
    if ($session.Port) {
        try {
            $bindings = @(& $adb -s $Serial forward --list)
            if ($LASTEXITCODE -ne 0) { throw 'Could not verify the forward endpoint.' }
            $pair = '\A' + [regex]::Escape($Serial) + '\s+tcp:' + $session.Port + '\s+localabstract:scrcpy_' + $ScreenId + '\s*\z'
            if ($bindings -cmatch $pair) {
                & $adb -s $Serial forward --remove "tcp:$($session.Port)" | Out-Null
                if ($LASTEXITCODE -ne 0) { throw 'Could not remove the forward endpoint.' }
            }
        } catch { Write-WinDeckStatus "Forward cleanup for $ScreenId failed. $($_.Exception.Message)" }
    }
    if ($null -ne $session.Child) {
        try { if (!$session.Child.HasExited) { $session.Child.Kill() } }
        catch { Write-WinDeckStatus "Could not stop the display's ADB client. $($_.Exception.Message)" }
        $session.Child.Dispose()
    }
    $sessions.Remove($ScreenId)
    if ($sessions.Count -eq 0) { $idle.Restart() }
    Write-WinDeckStatus "Finished display $ScreenId on local port $($session.Port)."
}

function Update-WinDeckDisplays {
    if ($sessions.Count -eq 0) { return }
    $tcp = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties()
    $connections = $tcp.GetActiveTcpConnections()
    foreach ($id in @($sessions.Keys)) {
        $session = $sessions[$id]
        if ($session.Child.HasExited) { Close-WinDeckDisplay $id; continue }
        $open = 0
        foreach ($connection in $connections) {
            if ($connection.LocalEndPoint.Port -eq $session.Port -and
                $connection.State -eq [System.Net.NetworkInformation.TcpState]::Established -and
                [System.Net.IPAddress]::IsLoopback($connection.RemoteEndPoint.Address)) { $open++ }
        }
        # Two sockets carry video and control. Allow time for the server to
        # start and for a client's retry after a failed dummy-byte exchange.
        if ($open -ge 2) {
            $session.Ready = $true
            $session.Deadline = [DateTime]::UtcNow.AddSeconds(5)
        } elseif ([DateTime]::UtcNow -gt $session.Deadline) {
            $reason = if ($session.Ready) { 'disconnected' } else { 'startup timed out' }
            Write-WinDeckStatus "Display $id $reason."
            Close-WinDeckDisplay $id
        }
    }
}

function Start-WinDeckDisplay([string]$ScreenId) {
    if ($ScreenId -cnotmatch '\A[0-7][0-9a-f]{7}\z') { throw 'Invalid screen request.' }
    Assert-WinDeckServer
    # These are literal argv tokens. The sole varying server argument is a
    # validated 31-bit hexadecimal socket suffix. No remote shell text is read.
    # The Android client connects to windeck_<id> and reads the single dummy
    # byte on video before connecting control. Only create a new display.
    $arguments = @(
        '-s', $Serial, 'shell', '-T', '-n',
        'CLASSPATH=/data/local/tmp/windeck-scrcpy-4.0.jar',
        'app_process', '/', 'com.genymobile.scrcpy.Server', '4.0',
        'new_display=1280x800/200', 'flex_display=true', "scid=$ScreenId", 'tunnel_forward=true',
        'video=true', 'video_codec=h264', 'max_fps=60', 'video_bit_rate=15000000',
        'capture_orientation=@0', 'display_ime_policy=local',
        'vd_system_decorations=false', 'vd_destroy_content=true',
        'control=true', 'audio=false', 'clipboard_autosync=false',
        'cleanup=false', 'power_on=false', 'downsize_on_error=false',
        'send_device_meta=false', 'send_dummy_byte=true',
        'send_stream_meta=true', 'send_frame_meta=true'
    )
    $prefix = Join-Path $logs "$runId-$ScreenId"
    $session = @{ Port=0; Reversed=$false; Child=$null; Ready=$false; Deadline=[DateTime]::UtcNow.AddSeconds(30) }
    $sessions[$ScreenId] = $session
    $idle.Stop()
    try {
        $port = & $adb -s $Serial forward tcp:0 "localabstract:scrcpy_$ScreenId"
        if ($LASTEXITCODE -ne 0 -or "$port" -cnotmatch '\A[1-9][0-9]{0,4}\z' -or [int]$port -gt 65535) {
            throw 'ADB did not allocate a local TCP port.'
        }
        $session.Port = [int]$port
        $tcp = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties()
        $listeners = @($tcp.GetActiveTcpListeners() | Where-Object { $_.Port -eq $session.Port })
        if ($listeners.Count -eq 0) { throw 'The local ADB listener was not found.' }
        foreach ($endpoint in $listeners) {
            if (![System.Net.IPAddress]::IsLoopback($endpoint.Address)) {
                throw 'ADB is not restricted to loopback. Refusing to start a virtual display.'
            }
        }
        $session.Child = Start-Process -FilePath $adb -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput "$prefix.out.log" -RedirectStandardError "$prefix.err.log"
        & $adb -s $Serial reverse --no-rebind "localabstract:windeck_$ScreenId" "tcp:$port" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'The WinDeck reverse endpoint is unavailable.' }
        $session.Reversed = $true
        Write-WinDeckStatus "Display $ScreenId uses loopback port $port and ADB process $($session.Child.Id)."
    } catch {
        Close-WinDeckDisplay $ScreenId
        throw
    }
}

$accepted = New-Object 'System.Collections.Generic.HashSet[string]'
$listener = New-Object System.Diagnostics.Process
$listener.StartInfo.FileName = $adb
$listener.StartInfo.Arguments = "-s $Serial logcat -b main --uid=$appUid -v threadtime -v epoch -T 1 -s WinDeckScreen:I"
$listener.StartInfo.UseShellExecute = $false
$listener.StartInfo.CreateNoWindow = $true
$listener.StartInfo.RedirectStandardOutput = $true
$listener.StartInfo.RedirectStandardError = $true
$started = $false
$gate = $null
$owned = $false
try {
    $key = 'Local\WinDeckDisplay_' + ($Serial -replace '[^a-zA-Z0-9_-]', '_')
    $gate = New-Object System.Threading.Mutex($false, $key)
    $owned = $false
    try { $owned = $gate.WaitOne(0) } catch [System.Threading.AbandonedMutexException] { $owned = $true }
    if (!$owned) { throw 'An Android Windows helper for this device is already running.' }
    $started = $listener.Start()
    if (!$started) { throw 'Unable to start the WinDeck log listener.' }
    $errors = $listener.StandardError.ReadToEndAsync()
    Write-WinDeckStatus "Listening for WinDeck screen requests on $Serial with scrcpy 4.0. Press Ctrl+C to stop."
    $idle.Start()
    while ($true) {
        $pending = $listener.StandardOutput.ReadLineAsync()
        while (!$pending.Wait(500)) {
            Update-WinDeckDisplays
            if (Test-WinDeckIdle) { break }
        }
        Update-WinDeckDisplays
        if (Test-WinDeckIdle) {
            Write-WinDeckStatus "No active displays for $IdleSeconds seconds."
            break
        }
        $line = $pending.Result
        if ($null -eq $line) {
            $listener.WaitForExit()
            throw "The device log listener stopped. $($errors.Result)"
        }
        if ($line -cnotmatch '\A\s*([0-9]{10,12})\.[0-9]{3,9}\s+([1-9][0-9]{0,7})\s+[1-9][0-9]{0,7}\s+I\s+WinDeckScreen *: REQUEST ([0-7][0-9a-f]{7})\z') { continue }
        $epoch = [long]$Matches[1]
        $sender = $Matches[2]
        $screen = $Matches[3]
        if ($epoch -lt $startEpoch -or $accepted.Contains($screen)) { continue }
        $current = & $adb -s $Serial shell pidof local.windeck.mobile
        if ($LASTEXITCODE -ne 0 -or ("$current" -split '\s+') -cnotcontains $sender) { continue }
        [void]$accepted.Add($screen)
        try { Start-WinDeckDisplay $screen }
        catch {
            Write-WinDeckStatus "Display $screen failed. $($_.Exception.Message)"
            if ($Once) { throw }
            continue
        }
        if ($Once) {
            while ($sessions.Count -gt 0 -and !$listener.HasExited) {
                Start-Sleep -Milliseconds 500
                Update-WinDeckDisplays
            }
            break
        }
    }
} finally {
    foreach ($id in @($sessions.Keys)) { Close-WinDeckDisplay $id }
    if ($started -and !$listener.HasExited) { $listener.Kill() }
    $listener.Dispose()
    if ($owned) { $gate.ReleaseMutex() }
    if ($gate) { $gate.Dispose() }
    Write-WinDeckStatus 'No longer accepting new screen requests.'
}
