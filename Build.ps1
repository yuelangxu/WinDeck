[CmdletBinding()]
param(
    [ValidatePattern('^(?::?app:)?[a-zA-Z][a-zA-Z0-9]*$')]
    [string]$Task = 'assembleRelease',
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$project = Join-Path $PSScriptRoot 'WinXclipse-0.9.6'
$work = Join-Path $PSScriptRoot 'work'
$passwordFile = Join-Path $PSScriptRoot 'private\signing.txt'
$store = Join-Path $PSScriptRoot 'private\WinDeck.p12'
if (!(Test-Path -LiteralPath $store -PathType Leaf) -or !(Test-Path -LiteralPath $passwordFile -PathType Leaf)) {
    throw 'Local signing files missing. Restore your matching private folder or, for a new signing identity only, run .\New-Key.ps1.'
}
$local = Join-Path $project 'local.properties'
if ((Test-Path -LiteralPath $local) -and (Select-String -LiteralPath $local -Pattern '^\s*keystore\.' -Quiet)) {
    throw 'Signing entries in local.properties would override the WinDeck key. Remove those entries first.'
}
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (!$sdk -or !(Test-Path -LiteralPath "$sdk\platforms\android-35\android.jar") -or !(Test-Path -LiteralPath "$sdk\build-tools\35.0.0\aapt2.exe")) {
    throw 'Set ANDROID_HOME to an SDK with platforms;android-35 and build-tools;35.0.0.'
}
$cache = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $HOME '.gradle' }
$null = [IO.Directory]::CreateDirectory($work)
$null = [IO.Directory]::CreateDirectory((Join-Path $PSScriptRoot 'verification'))
$gradle = $null
$candidates = @()
if ($env:GRADLE_HOME) { $candidates += $env:GRADLE_HOME }
foreach ($edition in 'bin','all') {
    $parent = Join-Path $cache "wrapper\dists\gradle-8.14-$edition"
    if (Test-Path -LiteralPath $parent) {
        foreach ($entry in (Get-ChildItem -LiteralPath $parent -Directory)) {
            $candidates += (Join-Path $entry.FullName 'gradle-8.14')
        }
    }
}
foreach ($base in $candidates) {
    if ((Test-Path -LiteralPath "$base\bin\gradle.bat") -and (Test-Path -LiteralPath "$base\lib\gradle-launcher-8.14.jar")) {
        $gradle = Join-Path $base 'bin\gradle.bat'
        break
    }
}
$cached = [bool]$gradle
if (!$cached) {
    if ($Offline) { throw 'Gradle 8.14 is missing. Set GRADLE_HOME or run Build.ps1 once without -Offline.' }
    # Keep the upstream wrapper files intact. Only the work copy targets Gradle 8.14.
    $boot = Join-Path $work 'bootstrap'
    $wrapper = Join-Path $boot 'gradle\wrapper'
    $null = [IO.Directory]::CreateDirectory($wrapper)
    $jar = Join-Path $project 'gradle\wrapper\gradle-wrapper.jar'
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne 'e996d452d2645e70c01c11143ca2d3742734a28da2bf61f25c82bdc288c9e637') {
        throw 'Unexpected Gradle wrapper JAR.'
    }
    $gradle = Join-Path $boot 'gradlew.bat'
    Copy-Item -LiteralPath "$project\gradlew.bat" -Destination $gradle -Force
    Copy-Item -LiteralPath $jar -Destination $wrapper -Force
    @(
        'distributionBase=GRADLE_USER_HOME'
        'distributionPath=wrapper/dists'
        'distributionUrl=https\://services.gradle.org/distributions/gradle-8.14-bin.zip'
        'distributionSha256Sum=61ad310d3c7d3e5da131b76bbf22b5a4c0786e9d892dae8c1658d4b484de3caa'
        'zipStoreBase=GRADLE_USER_HOME'
        'zipStorePath=wrapper/dists'
    ) | Set-Content -LiteralPath "$wrapper\gradle-wrapper.properties" -Encoding Ascii
}

$prior = @{}
foreach ($name in 'TEMP','TMP','ANDROID_HOME','ANDROID_SDK_ROOT','KEYSTORE_KEY_ALIAS','KEYSTORE_STORE_FILE','KEYSTORE_STORE_PASSWORD','KEYSTORE_KEY_PASSWORD') {
    $prior[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
Push-Location -LiteralPath $project
try {
    $env:TEMP = $env:TMP = $work
    $env:ANDROID_HOME = $env:ANDROID_SDK_ROOT = $sdk
    $env:KEYSTORE_KEY_ALIAS = 'windeck'
    $env:KEYSTORE_STORE_FILE = $store
    $env:KEYSTORE_STORE_PASSWORD = $env:KEYSTORE_KEY_PASSWORD = [IO.File]::ReadAllText($passwordFile).Trim()
    if (!$env:KEYSTORE_STORE_PASSWORD) { throw 'The signing password file is empty.' }
    $options = @('--no-configuration-cache','--console=plain','--max-workers=6')
    $missingDependency = $false
    # Retry only dependency-resolution failures, never compilation or signing errors.
    foreach ($offlineAttempt in $(if ($Offline) { $true } elseif ($cached) { $true; $false } else { $false })) {
        $flags = $options
        if ($offlineAttempt) { $flags += '--offline' }
        & $gradle $Task @flags 2>&1 | ForEach-Object {
            $line = "$_".Replace($env:KEYSTORE_STORE_PASSWORD,'[redacted]')
            if ($line -match 'available for offline mode|offline mode is enabled|was not found in any of the following sources') { $missingDependency = $true }
            Write-Output $line
        }
        $status = $LASTEXITCODE
        if ($status -eq 0 -or $Offline -or !$offlineAttempt -or !$missingDependency) { break }
        Write-Output 'Missing cached dependencies. Retrying with the configured Gradle repositories.'
    }
} finally {
    Pop-Location
    foreach ($name in $prior.Keys) {
        [Environment]::SetEnvironmentVariable($name, $prior[$name], 'Process')
    }
}
exit $status
