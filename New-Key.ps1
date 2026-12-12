# Only for a fresh copy of WinDeck. Restoring the original key is necessary for in-place updates.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$private = Join-Path $PSScriptRoot 'private'
if (Test-Path -LiteralPath $private) {
    throw 'The private folder already exists. No signing files were created or changed.'
}
$keytool = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\keytool.exe' } else { (Get-Command keytool.exe -ErrorAction Stop).Source }
if (!(Test-Path -LiteralPath $keytool -PathType Leaf)) { throw 'JDK keytool.exe could not be found.' }
$stage = Join-Path $PSScriptRoot ('work\key-' + [Guid]::NewGuid().ToString('N'))
$null = [IO.Directory]::CreateDirectory($stage)
$keystore = Join-Path $stage 'WinDeck.p12'
$file = Join-Path $stage 'signing.txt'
$bytes = [byte[]]::new(36)
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
$old = [Environment]::GetEnvironmentVariable('WINDECK_NEW_STORE_PASSWORD','Process')
try {
    $random.GetBytes($bytes)
    $env:WINDECK_NEW_STORE_PASSWORD = [Convert]::ToBase64String($bytes)
    [IO.File]::WriteAllText($file, $env:WINDECK_NEW_STORE_PASSWORD, [Text.Encoding]::ASCII)
    & $keytool -genkeypair -alias windeck -keyalg RSA -keysize 3072 -validity 10000 -storetype PKCS12 -keystore $keystore -storepass:env WINDECK_NEW_STORE_PASSWORD -keypass:env WINDECK_NEW_STORE_PASSWORD -dname 'CN=WinDeck Local Build' -noprompt
    if ($LASTEXITCODE -ne 0) { throw 'Key generation failed.' }
    & $keytool -list -keystore $keystore -storetype PKCS12 -storepass:env WINDECK_NEW_STORE_PASSWORD -alias windeck | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Key verification failed.' }
    # Directory.Move refuses to replace a directory created by a concurrent invocation.
    [IO.Directory]::Move($stage, $private)
    Write-Output 'Created private\WinDeck.p12 and private\signing.txt. Back up both securely and keep them out of source control.'
} finally {
    [Environment]::SetEnvironmentVariable('WINDECK_NEW_STORE_PASSWORD', $old, 'Process')
    [Array]::Clear($bytes,0,$bytes.Length)
    $random.Dispose()
    foreach ($item in $file,$keystore) {
        if (Test-Path -LiteralPath $item -PathType Leaf) { Remove-Item -LiteralPath $item -Force }
    }
    if (Test-Path -LiteralPath $stage -PathType Container) { [IO.Directory]::Delete($stage, $false) }
}
