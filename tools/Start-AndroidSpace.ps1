#requires -Version 5.1
<#
.SYNOPSIS
Link an already running, user-authorized LDPlayer instance to WinDeck's Android Space for Google Play and Android apps.
.EXAMPLE
.\Start-AndroidSpace.ps1 -Serial DEVICE_ID -Index 0 -Port 5555
.NOTES
USB connection to the WinDeck device. LDPlayer must have local ADB access enabled, normal shell UID,
and its own system Play Store and Google services. No OS changes, login, package installation, root,
or acquisition of Google components. Only applications selected in WinDeck can open on a newly verified secondary display.
Use -Files to also connect the guest Download/WinDeck directory on request. Only the Shared folders
window can request a copy, with separate confirmation each time. No file contents are staged on this PC.
WinDeck reads the guest launcher catalog, icons and signing identities, never its running desktop. Stop with Disconnect inside WinDeck, or Ctrl+C here.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)]
    [ValidatePattern('^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,124}$')][string]$Serial,
    [ValidateRange(0,999)][int]$Index=0,
    [ValidateRange(1024,65535)][int]$Port=5555,
    [string]$InstallDir=$env:LDPLAYER_HOME,
    [switch]$Once,[switch]$Check,[switch]$Files,
    [ValidateRange(0,86400)][int]$IdleSeconds=0
)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$adb=(Get-Command adb.exe -CommandType Application | Select-Object -First 1).Source
if (!$InstallDir) { throw 'Set LDPLAYER_HOME or pass -InstallDir to your LDPlayer installation directory.' }
$ld=Join-Path $InstallDir 'ldconsole.exe'
$guest="127.0.0.1:$Port"
$jar=Join-Path $PSScriptRoot 'scrcpy\scrcpy-server-v4.0.bin'
$hash='84924bd564a1eb6089c872c7521f968058977f91f5ff02514a8c74aff3210f3a'
$remote='/data/local/tmp/windeck-guest-4.0-84924bd5.jar'
$uri='content://local.windeck.mobile.display'
$key=[guid]::NewGuid().ToString('N')
$paired=$false
$connected=$false
$copied=$false
$screens=@{}
$opened=$false
$work=Join-Path (Split-Path $PSScriptRoot -Parent) 'work\android-space'
$runId=[guid]::NewGuid().ToString('N')
$prefix=Join-Path $work $runId
$folder=$null
$lastFolder=''
$guestFolderJar=Join-Path $PSScriptRoot 'Space\guest-folders.jar'
$folderHash='fd8158f7d277019040b9228a90150e56ed0d5ece88048347c267d68e9429fcbb'
$folderPath="/data/local/tmp/wd-folders-$runId.jar"
$folderCopied=$false
function Assert-WinDeckInstance {
    $rows=@(& $ld list2|Where-Object {$_ -match "^$Index,"})
    if($rows.Count -ne 1){throw 'Select a running LDPlayer instance with -Index.'}
    $fields=$rows[0].Split(',')
    if($fields.Length -ne 10 -or $fields[4] -ne '1'){throw 'Wait for LDPlayer to finish booting.'}
    $owned=Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue |
        Where-Object OwningProcess -In ([int]$fields[5]),([int]$fields[6])
    if(!$owned){throw 'The selected LDPlayer instance does not own that ADB port.'}
}
function Invoke-WinDeckGuest([string]$line){
    $result=@(& $adb -s $guest shell -T -n $line)
    if($LASTEXITCODE){throw 'LDPlayer command failed. Check the connection and Android version.'}
    $result
}
function Invoke-WinDeckLink([string]$Method,[string[]]$Extra=@()){
    $reply=& $adb -s $Serial shell content call --uri $uri --method $Method --arg $key @Extra
    if($LASTEXITCODE -ne 0 -or "$reply" -notmatch "(?:\{|, )uid=$userId[,}]"){
        throw 'WinDeck is not available on the selected tablet. Open the desktop first.'
    }
    "$reply"
}
function Assert-WinDeckPlay {
    if((Invoke-WinDeckGuest 'id -u') -ne '2000' -or (Invoke-WinDeckGuest 'getprop sys.boot_completed') -ne '1'){
        throw 'Use a booted LDPlayer instance with regular shell access.'
    }
    if([int](Invoke-WinDeckGuest 'getprop ro.build.version.sdk') -lt 31){throw 'Use LDPlayer with Android 12 or newer.'}
    $signer=''
    foreach($component in @('com.android.vending','com.google.android.gms','com.google.android.gsf')){
        if(!(Invoke-WinDeckGuest "pm list packages -s -e --user current $component" | Where-Object {$_ -eq "package:$component"})){
            throw "Missing enabled system component in LDPlayer: $component"
        }
        $record=Invoke-WinDeckGuest "dumpsys package $component | grep 'signatures=' | sed -n '1p'"
        if("$record" -notmatch 'signatures:\[([a-fA-F0-9]+)\]'){throw "No package signing record for $component"}
        if($component -eq 'com.android.vending'){$signer=$Matches[1]}
        if($component -eq 'com.google.android.gms' -and $Matches[1] -ne $signer){throw 'Store and services have different signing records.'}
    }
    # PackageManager's summary is a consistency check, never a Play certification verdict.
    $activity=Invoke-WinDeckGuest 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p com.android.vending'
    if(!($activity -match '^com\.android\.vending/')){throw 'The system Play Store cannot be opened.'}
}
function Assert-WinDeckPayload {
    $readback=Invoke-WinDeckGuest "[ ! -L $remote ] && sha256sum $remote"
    if(("$readback" -split '\s+')[0] -ne $hash){throw 'The display server on the guest has changed.'}
}
function New-WinDeckSpaceForward($screen){
        $local=& $adb -s $guest forward tcp:0 $screen.Source
        if($LASTEXITCODE -ne 0 -or "$local" -notmatch '^[1-9][0-9]{0,4}$' -or [int]$local -gt 65535){throw 'ADB could not allocate a port.'}
        $screen.Forward=[int]$local
        $ips=[System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties()
        $listeners=@($ips.GetActiveTcpListeners()|Where-Object {$_.Port -eq $screen.Forward})
        if(!$listeners.Count){throw 'Missing local ADB forward.'}
        foreach($endpoint in $listeners){
            if(![System.Net.IPAddress]::IsLoopback($endpoint.Address)){throw 'Refusing a non-loopback ADB listener.'}
        }
        return $screen.Forward
}
function Assert-WinDeckFolderPayload {
    $readback=Invoke-WinDeckGuest "[ ! -L $folderPath ] && sha256sum $folderPath"
    if(("$readback" -split '\s+')[0] -ne $folderHash){throw 'The file helper on the guest has changed.'}
}
function Start-WinDeckFolder([string]$ticket){
    if(!$Files -or !$folderCopied -or $ticket -cnotmatch '^[a-f0-9]{32}$'){throw 'Invalid file link.'}
    Assert-WinDeckInstance
    Assert-WinDeckFolderPayload
    $sha=[Security.Cryptography.SHA256]::Create()
    $secret=[Text.Encoding]::ASCII.GetBytes($ticket)
    try{$tag=[BitConverter]::ToString($sha.ComputeHash($secret)).Replace('-','').ToLowerInvariant().Substring(0,24)}
    finally{$sha.Dispose()}
    $name="localabstract:windeck_files_$tag"
    $transfer=@{Ticket=$ticket;Source=$name;Destination=$name;Client=$null;Forward=0;Reversed=$false}
    try{
        $local=New-WinDeckSpaceForward $transfer
        $psi=New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName=$adb
        $psi.UseShellExecute=$false
        $psi.CreateNoWindow=$true
        $psi.RedirectStandardInput=$true
        $psi.Arguments="-s $guest shell -T CLASSPATH=$folderPath app_process / com.winlator.cmod.space.GuestFolders"
        $transfer.Client=[Diagnostics.Process]::Start($psi)
        $pipe=$transfer.Client.StandardInput.BaseStream
        $pipe.Write($secret,0,$secret.Length)
        $pipe.Flush()
        & $adb -s $Serial reverse --no-rebind $name "tcp:$local"|Out-Null
        if($LASTEXITCODE){throw 'The folder link could not be opened.'}
        $transfer.Reversed=$true
        Write-Host 'Connected the on-demand LDPlayer file link.'
        return $transfer
    }catch{Stop-WinDeckSpaceDisplay $transfer;throw}
}
function Update-WinDeckSpaceCatalog {
    Assert-WinDeckInstance
    Assert-WinDeckFolderPayload
    $programs=@(Invoke-WinDeckGuest "CLASSPATH=$folderPath app_process / com.winlator.cmod.space.GuestPrograms list")
    $records=@($programs|Where-Object {$_ -clike 'APP *'})
    if($records.Count -gt 512 -or $records.Count -lt 1 -or $programs -cnotcontains ("COUNT "+$records.Count)){
        throw 'Unable to verify installed launchable applications.'
    }
    if((Invoke-WinDeckLink 'spaceCatalogBegin') -notmatch 'ok=true'){throw 'The catalog link expired.'}
    foreach($row in $records){
        $line=$row.Substring(4)
        if($line.Length -gt 5100 -or $line -cnotmatch '^[a-zA-Z][a-zA-Z0-9_.]{1,239},[0-9a-f]{64},[a-zA-Z0-9_-]{1,480},[a-zA-Z0-9_-]{0,4140}$'){
            throw 'Invalid Android application descriptor.'
        }
        if((Invoke-WinDeckLink 'spaceProgram' @('--extra',"record:s:$line")) -notmatch 'ok=true'){
            throw 'The tablet rejected the application descriptor.'
        }
    }
    $count=$records.Count
    if((Invoke-WinDeckLink 'spacePublish' @('--extra',"count:i:$count")) -notmatch 'ok=true'){throw 'Incomplete application catalog.'}
    Write-Host "Published $count verified launcher entries."
}
function Start-WinDeckSpaceDisplay([string]$ticket,[string]$packageName,[string]$signer){
    if($ticket -cnotmatch '^[a-f0-9]{32}$' -or $packageName -cnotmatch '^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$' -or
        $packageName.Length -gt 240 -or $signer -cnotmatch '^[0-9a-f]{64}$'){throw 'Unknown local request.'}
    Assert-WinDeckInstance
    Assert-WinDeckPayload
    Assert-WinDeckFolderPayload
    $status=Invoke-WinDeckGuest "CLASSPATH=$folderPath app_process / com.winlator.cmod.space.GuestPrograms check $packageName $signer"
    if($status -ne 'READY'){throw 'App identity changed or a task already exists. Close the original window first.'}
    $scid='4'+([guid]::NewGuid().ToString('N')).Substring(0,7)
    $screen=@{Ticket=$ticket;Source="localabstract:windeck_view_$scid";Destination="localabstract:windeck_space_$ticket";
        Prefix="$prefix.$scid";Client=$null;Relay=$null;Forward=0;Reversed=$false;Display=0;Active=$false;Deadline=[datetime]::UtcNow.AddSeconds(17)}
    try {
        $local=New-WinDeckSpaceForward $screen
        $log=$screen.Prefix
        $options=@('-s',$guest,'shell','-T','-n',"CLASSPATH=$remote",'app_process','/','com.genymobile.scrcpy.Server','4.0',
            'new_display=1280x800/200','flex_display=true',"scid=$scid",'tunnel_forward=true',
            'video=true','video_codec=h264','max_fps=60','video_bit_rate=10000000','audio=false','control=true',
            'capture_orientation=@0','display_ime_policy=local','vd_system_decorations=false','vd_destroy_content=true',
            'clipboard_autosync=false','cleanup=false','power_on=false','downsize_on_error=false',
            'send_device_meta=false','send_dummy_byte=true','send_stream_meta=true','send_frame_meta=true')
        $screen.Client=Start-Process -FilePath $adb -ArgumentList $options -WindowStyle Hidden -PassThru -RedirectStandardOutput "$log.stdout" -RedirectStandardError "$log.stderr"
        $psi=New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName=$adb
        $psi.UseShellExecute=$false
        $psi.CreateNoWindow=$true
        $psi.RedirectStandardInput=$true
        $psi.RedirectStandardOutput=$true
        $psi.RedirectStandardError=$true
        $psi.Arguments="-s $guest shell -T CLASSPATH=$folderPath app_process / com.winlator.cmod.space.GuestScreen $scid $packageName $signer"
        $screen.Relay=[Diagnostics.Process]::Start($psi)
        $screen.Result=$screen.Relay.StandardOutput.ReadToEndAsync()
        $screen.Warning=$screen.Relay.StandardError.ReadToEndAsync()
        $secret=[Text.Encoding]::ASCII.GetBytes($ticket)
        $pipe=$screen.Relay.StandardInput.BaseStream
        $pipe.Write($secret,0,$secret.Length)
        $pipe.Flush()
        & $adb -s $Serial reverse --no-rebind $screen.Destination "tcp:$local"|Out-Null
        if($LASTEXITCODE){throw 'The USB display tunnel could not be opened.'}
        $screen.Reversed=$true
        Write-Host "Connecting the new LDPlayer display over loopback."
        return $screen
    }catch{Stop-WinDeckSpaceDisplay $screen;throw}
}
function Stop-WinDeckSpaceDisplay($session){
    if(!$session){return}
    $portNumber=$session.Forward
    if($session.Reversed){
        $pattern='\s'+[regex]::Escape($session.Destination)+"\s+tcp:$portNumber\s*$"
        if(@(& $adb -s $Serial reverse --list) -match $pattern){
            & $adb -s $Serial reverse --remove $session.Destination |Out-Null
        }
    }
    if($portNumber){
        $pattern='^'+[regex]::Escape($guest)+"\s+tcp:$portNumber\s+"+[regex]::Escape($session.Source)+'\s*$'
        if(@(& $adb -s $guest forward --list) -match $pattern){
            & $adb -s $guest forward --remove "tcp:$portNumber"|Out-Null
        }
    }
    if($session.ContainsKey('Relay') -and $session.Relay){
        $session.Relay.StandardInput.Close()
        if(!$session.Relay.HasExited -and !$session.Relay.WaitForExit(950)){try{$session.Relay.Kill()}catch{}}
        if($session.Result.IsCompleted -and !$session.Result.IsFaulted){
            foreach($line in ($session.Result.Result -split '\r?\n')){
                if($line -cmatch '^(FRESH|APPROVED|END|NO_APP_FRAME|UNEXPECTED_START|LEFT_APP|WATCH)(?: [a-zA-Z0-9.= _-]+)?$'){Write-Host "Android Space: $line"}
            }
        }
        $session.Relay.Dispose()
    }
    if($session.Client -and !$session.Client.HasExited -and !$session.Client.WaitForExit(1600)){
        try{$session.Client.Kill()}catch{Write-Warning 'Check the LDPlayer display process.'}
    }
    if($session.Client){$session.Client.Dispose()}
    if($session.Source -like "localabstract:windeck_files_*"){Write-Host "Released the WinDeck file link."}
    else{Write-Host "Released the WinDeck USB display."}
}

try {
    if(!(Test-Path -LiteralPath $ld -PathType Leaf)){throw 'Use -InstallDir to select your LDPlayer folder.'}
    if((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne $hash){throw 'scrcpy 4.0 server hash mismatch.'}
    Assert-WinDeckInstance
    $dev=& $adb devices
    if(!($dev -match ('^'+[regex]::Escape($Serial)+'\s+device\s*$')) -or (& $adb -s $Serial shell id -u) -ne '2000'){
        throw 'Connect the WinDeck tablet using an authorized USB shell, then specify its serial.'
    }
    $identity=& $adb -s $Serial shell cmd package list packages -U --user current local.windeck.mobile
    if("$identity" -notmatch '^package:local\.windeck\.mobile\s+uid:(\d+)$'){throw 'WinDeck must be installed on the connected tablet.'}
    $userId=$Matches[1]
    if(!($dev -match ("^127\.0\.0\.1:$Port\s+device\s*$"))){
        & $adb connect $guest|Out-Null
        $connected=$true
    }
    Assert-WinDeckPlay
    $null=Invoke-WinDeckLink 'spacePoll'
    Write-Host "WinDeck and the LDPlayer $Index system Play components were found. Certification is managed by Google."
    if((Get-FileHash -LiteralPath $guestFolderJar -Algorithm SHA256).Hash -ne $folderHash){
        throw 'File helper hash mismatch.'
    }
    if($Check){return}
    if((Invoke-WinDeckGuest "if [ -e $remote ] || [ -L $remote ]; then echo present; else echo absent; fi") -eq 'absent'){
        & $adb -s $guest push $jar $remote |Out-Null
        if($LASTEXITCODE){throw 'Cannot transfer the display server.'}
        Invoke-WinDeckGuest "chmod 444 $remote" |Out-Null
        $copied=$true
    }
    Assert-WinDeckPayload
    $null=New-Item -ItemType Directory -Path $work -Force
    $options=@('--extra',"slot:i:$Index",'--extra','version:i:2')
    if($Files){$options+=@('--extra','folders:i:1')}
    if(!$folderCopied){
        if((Invoke-WinDeckGuest "if [ -e $folderPath ] || [ -L $folderPath ]; then echo present; else echo absent; fi") -ne 'absent'){
            throw 'A temporary name collision prevented folder sharing.'
        }
        & $adb -s $guest push $guestFolderJar $folderPath |Out-Null
        if($LASTEXITCODE){throw 'Cannot transfer the folder helper.'}
        $folderCopied=$true
        Invoke-WinDeckGuest "chmod 444 $folderPath" |Out-Null
        Assert-WinDeckFolderPayload
    }
    $result=Invoke-WinDeckLink 'spaceOffer' $options
    if($result -notmatch 'ok=true'){throw 'The tablet already has an active link, or needs an updated WinDeck APK.'}
    $paired=$true
    Update-WinDeckSpaceCatalog
    Write-Host "Android Space is linked to LDPlayer $Index. In WinDeck, open Android Space and select Refresh."
    $idle=[Diagnostics.Stopwatch]::StartNew()
    while($true){
        $answer=Invoke-WinDeckLink 'spacePoll'
        if($answer -notmatch 'ok=true'){Write-Host 'The WinDeck link ended.';break}
        $ticket=''
        if($Files -and $answer -match 'folders=([0-9a-f]{32})[,}]'){$ticket=$Matches[1]}
        if($folder -and ($ticket -ne $folder.Ticket -or $folder.Client.HasExited)){
            Stop-WinDeckSpaceDisplay $folder
            $folder=$null
            $idle.Restart()
        }
        if(!$folder -and $ticket -and $ticket -ne $lastFolder){
            $lastFolder=$ticket
            $folder=Start-WinDeckFolder $ticket
        }
        if($answer -match 'refresh=true'){Update-WinDeckSpaceCatalog}
        $requests=[ordered]@{}
        if($answer -cmatch 'jobs=([^,}]+)'){
            foreach($job in ($Matches[1] -split '\|')){
                if($job -cnotmatch '^([a-f0-9]{32}):([A-Za-z][A-Za-z0-9_.]{1,239}):([a-f0-9]{64})$'){throw 'Invalid Android app request.'}
                $requests[$Matches[1]]=@($Matches[2],$Matches[3])
            }
        }
        if($requests.Count -gt 3){throw 'Unexpected number of displays.'}
        foreach($existing in @($screens.Keys)){
            if(!$requests.Contains($existing)){
                Stop-WinDeckSpaceDisplay $screens[$existing]
                $screens.Remove($existing)
                $idle.Restart()
            }
        }
        if($Once -and $opened -and !$requests.Count){break}
        $waiting=$false
        foreach($request in $requests.Keys){
            try{
                if(!$screens.ContainsKey($request)){
                    $info=$requests[$request]
                    $screens[$request]=Start-WinDeckSpaceDisplay $request $info[0] $info[1]
                    $opened=$true
                }
                $display=$screens[$request]
                if($display.Client.HasExited -or $display.Relay.HasExited){throw 'The independent window closed.'}
                if(!$display.Display){
                    $waiting=$true
                    $log=$display.Prefix
                    $line=Get-Content -LiteralPath "$log.stdout" -Tail 30 -ErrorAction SilentlyContinue | Select-String 'New display: 1280x800/200 \(id=([1-9][0-9]*)\)' | Select-Object -Last 1
                    if($line){
                        $screenId=[int]$line.Matches[0].Groups[1].Value
                        $verified=Invoke-WinDeckGuest 'dumpsys display | grep "DisplayDeviceInfo" | grep -i scrcpy'
                        if("$verified" -notmatch 'virtual:com\.android\.shell,2000,scrcpy,\d+".*1280 x 800'){throw 'Independent display verification failed.'}
                        $grant=Invoke-WinDeckLink 'spaceDisplay' @('--extra',"ticket:s:$request",'--extra',"display:i:$screenId")
                        if($grant -notmatch 'ok=true'){throw 'The window request has expired.'}
                        $display.Display=$screenId
                        Write-Host "Verified a new Android Space display #$screenId."
                    }elseif([datetime]::UtcNow -ge $display.Deadline){throw 'Timed out waiting for an independent display.'}
                }
            }catch{
                Write-Warning $_.Exception.Message
                if($screens.ContainsKey($request)){
                    Stop-WinDeckSpaceDisplay $screens[$request]
                    $screens.Remove($request)
                }
                $null=Invoke-WinDeckLink 'spaceDisplay' @('--extra',"ticket:s:$request",'--extra','display:i:-1')
                $idle.Restart()
            }
        }
        if(!$folder -and !$screens.Count -and $IdleSeconds -and $idle.Elapsed.TotalSeconds -gt $IdleSeconds){
            Write-Host 'Reached the idle timeout.';break
        }
        if($waiting){Start-Sleep -Milliseconds 120}
        elseif($screens.Count){Start-Sleep -Milliseconds 450}
        else{Start-Sleep -Milliseconds 570}
    }
}finally{
    if($paired){
        try{$null=Invoke-WinDeckLink 'spaceEnd'}catch{Write-Warning 'The tablet will expire this link automatically.'}
    }
    foreach($display in $screens.Values){Stop-WinDeckSpaceDisplay $display}
    Stop-WinDeckSpaceDisplay $folder
    if($folderCopied){
        try{
            Assert-WinDeckInstance
            Assert-WinDeckFolderPayload
            Invoke-WinDeckGuest "rm $folderPath"|Out-Null
        }catch{Write-Warning 'Unable to remove the temporary file helper in LDPlayer.'}
    }
    if($copied){
        try{
            Assert-WinDeckInstance
            Assert-WinDeckPayload
            Invoke-WinDeckGuest "rm $remote"|Out-Null
        }catch{Write-Warning 'The temporary verified display server was left in the LDPlayer temp directory.'}
    }
    if($connected){& $adb disconnect $guest|Out-Null}
}

