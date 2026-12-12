# Compile the fixed-purpose guest exchange endpoint independently of the tablet APK.
[CmdletBinding()]
param([string]$OutDir=(Join-Path $PSScriptRoot '..\..\work\android-space\build'))
$ErrorActionPreference='Stop'
$dir=[IO.Path]::GetFullPath($OutDir)
$classes=Join-Path $dir 'classes'
$android=Join-Path $env:ANDROID_HOME 'platforms\android-35\android.jar'
$d8=Join-Path $env:ANDROID_HOME 'build-tools\35.0.0\d8.bat'
$javac=Join-Path $env:JAVA_HOME 'bin\javac.exe'
$main=Join-Path $PSScriptRoot '..\..\WinXclipse-0.9.6\app\src\main\java\com\winlator\cmod\space'
$dex=Join-Path $dir 'guest-folders.jar'
[void][IO.Directory]::CreateDirectory($classes)
$initialTmp=$env:TMP;$initialTemp=$env:TEMP
try{
    $env:TMP=$env:TEMP=$dir
    & $javac -encoding UTF-8 --release 8 -classpath $android -d $classes "$main\SpaceBridge.java" "$main\SpaceExchange.java" "$PSScriptRoot\GuestFolders.java" "$main\SpacePrograms.java" "$PSScriptRoot\GuestPrograms.java" "$PSScriptRoot\GuestScreen.java"
    if($LASTEXITCODE){throw 'Guest Android compilation failed.'}
    $files=@(Get-ChildItem -LiteralPath "$classes\com\winlator\cmod\space" -File -Filter '*.class'|Where-Object Name -Match '^(SpaceBridge|SpaceExchange|SpacePrograms|GuestFolders|GuestPrograms|GuestScreen)(\$[^.]+)?\.class$'|ForEach-Object FullName)
    & $d8 '--min-api' '31' '--release' '--lib' $android '--output' $dex @files
    if($LASTEXITCODE){throw 'Guest DEX build failed.'}
    Get-FileHash -LiteralPath $dex -Algorithm SHA256
}finally{$env:TMP=$initialTmp;$env:TEMP=$initialTemp}

