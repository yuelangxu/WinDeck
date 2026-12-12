# Build the device-only helper with the Android SDK already used by WinDeck.
[CmdletBinding()]
param([string]$OutDir=(Join-Path $PSScriptRoot '..\..\work\v172\bridge'))
$ErrorActionPreference='Stop'
$OutDir=[IO.Path]::GetFullPath($OutDir)
$android=Join-Path $env:ANDROID_HOME 'platforms\android-35\android.jar'
$d8=Join-Path $env:ANDROID_HOME 'build-tools\35.0.0\d8.bat'
$javac=Join-Path $env:JAVA_HOME 'bin\javac.exe'
$classes=Join-Path $OutDir 'classes'
$dex=Join-Path $OutDir 'windeck-local.jar'
[void][IO.Directory]::CreateDirectory($classes)
$prevTmp=$env:TMP; $prevTemp=$env:TEMP
try {
    $env:TMP=$env:TEMP=$OutDir
    & $javac '-encoding' 'UTF-8' '--release' '8' '-classpath' $android '-d' $classes (Join-Path $PSScriptRoot 'WinDeckBridge.java')
    if($LASTEXITCODE){throw 'Bridge javac failed'}
    $compiled=@(Get-ChildItem -LiteralPath (Join-Path $classes 'local\windeck\bridge') -Filter 'WinDeckBridge*.class' | ForEach-Object {$_.FullName})
    & $d8 '--min-api' '31' '--lib' $android '--output' $dex @compiled
    if($LASTEXITCODE){throw 'Bridge dex failed'}
    Get-FileHash -LiteralPath $dex -Algorithm SHA256
}finally{
    $env:TMP=$prevTmp; $env:TEMP=$prevTemp
}
