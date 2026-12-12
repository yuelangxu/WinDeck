#requires -Version 5.1
<#
.SYNOPSIS
Start WinDeck's on-device Android window helper once per boot (Android 12+).
.EXAMPLE
.\Start-LocalAndroid.ps1 -Serial DEVICE_ID
.EXAMPLE
.\Start-LocalAndroid.ps1 -Serial DEVICE_ID -Status
.EXAMPLE
.\Start-LocalAndroid.ps1 -Serial DEVICE_ID -Stop
.NOTES
Requires an authorized ADB connection only during startup or maintenance.
Uses the existing Android SDK and JDK to build the small local helper.
No root, permission grant, OS settings change, TCP listener or auto-start.
The service runs under the ADB shell identity until stopped or rebooted.
Close any open Android windows before using -Stop. The legacy PC helper
remains usable separately. See tools/scrcpy/LICENSE for the unmodified server.
#>
[CmdletBinding(DefaultParameterSetName='Start')]
param(
    [ValidatePattern('\A[A-Za-z0-9][A-Za-z0-9._:-]{0,127}\z')][string]$Serial,
    [Parameter(ParameterSetName='Status')][switch]$Status,
    [Parameter(ParameterSetName='Stop')][switch]$Stop
)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$adb=(Get-Command adb.exe -CommandType Application | Select-Object -First 1).Source
if(!$Serial){
    $devices=@(& $adb devices | ForEach-Object {
        if($_ -cmatch '\A([A-Za-z0-9][A-Za-z0-9._:-]{0,127})\s+device\s*\z'){$Matches[1]}
    })
    if($devices.Count -ne 1){throw 'Connect one device or pass -Serial DEVICE_ID.'}
    $Serial=$devices[0]
}
$root=Split-Path -LiteralPath $PSScriptRoot
$server=Join-Path $PSScriptRoot 'scrcpy\scrcpy-server-v4.0.bin'
$expected='84924bd564a1eb6089c872c7521f968058977f91f5ff02514a8c74aff3210f3a'
$remoteServer='/data/local/tmp/windeck-scrcpy-4.0.jar'
$remoteBridge='/data/local/tmp/windeck-local.jar'
$entry='CLASSPATH=/data/local/tmp/windeck-local.jar app_process / local.windeck.bridge.WinDeckBridge'
function Invoke-WinDeckLocalCommand([string]$Command){
    $lines=@(& $adb -s $Serial shell -T -n $Command)
    if($LASTEXITCODE){throw "Device command failed with exit code $LASTEXITCODE."}
    $lines
}
if($Status -or $Stop){
    if($Stop){Invoke-WinDeckLocalCommand "$entry stop"}
    else{Invoke-WinDeckLocalCommand "$entry status"}
    return
}
$level=Invoke-WinDeckLocalCommand 'getprop ro.build.version.sdk'
if("$level" -cnotmatch '\A[0-9]{2,3}\z' -or [int]$level -lt 31){throw 'On-device mode requires Android 12 or newer.'}
if("$(Invoke-WinDeckLocalCommand 'id -u')" -cne '2000'){throw 'Use the regular Android shell account.'}
$identity=@(Invoke-WinDeckLocalCommand 'cmd package list packages -U --user current local.windeck.mobile' |
    Where-Object {$_ -cmatch '\Apackage:local\.windeck\.mobile\s+uid:[0-9]+\z'})
if($identity.Count -ne 1){throw 'Install WinDeck on the active Android user first.'}
$appUid=[int](($identity[0] -split 'uid:')[1])
if($appUid -lt 10000){throw 'Unexpected WinDeck UID.'}
if((Get-FileHash -LiteralPath $server -Algorithm SHA256).Hash -ne $expected){throw 'Bundled scrcpy 4.0 hash mismatch.'}
$active=Invoke-WinDeckLocalCommand 'pidof windeck_local_bridge || true'
if($active){
    $state=Invoke-WinDeckLocalCommand "$entry status"
    if("$state" -cnotmatch "^WinDeckBridge uid=$appUid sessions=[0-3]$"){throw 'The running helper belongs to another user. Stop it before switching.'}
    Write-Output "Already running. $state"
    return
}
$build=Join-Path $root 'work\v172\bridge'
& (Join-Path $PSScriptRoot 'AndroidBridge\Build.ps1') -OutDir $build | Out-Null
$bridge=Join-Path $build 'windeck-local.jar'
function Copy-WinDeckPayload([string]$InputPath,[string]$Remote,[string]$Sha){
    $existing=Invoke-WinDeckLocalCommand "if [ -f '$Remote' ]; then sha256sum '$Remote'; fi"
    if("$existing" -ieq "$Sha  $Remote"){return}
    $stage=$Remote+'.'+[guid]::NewGuid().ToString('N')+'.stage'
    & $adb -s $Serial push $InputPath $stage
    if($LASTEXITCODE){throw 'Could not stage device helper.'}
    $receipt=Invoke-WinDeckLocalCommand "sha256sum '$stage'"
    if("$receipt" -ine "$Sha  $stage"){throw 'Device helper hash mismatch.'}
    Invoke-WinDeckLocalCommand "chmod 444 '$stage' && mv -f '$stage' '$Remote'"
}
Copy-WinDeckPayload $server $remoteServer $expected
Copy-WinDeckPayload $bridge $remoteBridge (Get-FileHash -LiteralPath $bridge -Algorithm SHA256).Hash
Invoke-WinDeckLocalCommand "CLASSPATH=/data/local/tmp/windeck-local.jar nohup app_process / --nice-name=windeck_local_bridge local.windeck.bridge.WinDeckBridge $appUid </dev/null >/data/local/tmp/windeck-local.log 2>&1 &"
Start-Sleep -Milliseconds 1250
$state=Invoke-WinDeckLocalCommand "$entry status"
if("$state" -cnotmatch "^WinDeckBridge uid=$appUid sessions=[0-3]$"){throw 'Unexpected local helper response. Check /data/local/tmp/windeck-local.log.'}
Write-Output "Ready. $state. USB may now be disconnected."
