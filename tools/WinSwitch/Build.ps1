# Produce a Windows x64 GUI PE for Wine. All output is local to this folder.
[CmdletBinding()]
param(
    [string]$Llvm = $env:LLVM_BIN,
    [string]$Msvc = $env:MSVC_TOOLS,
    [string]$Sdk = $env:WindowsSdkDir,
    [string]$Version = "10.0.22621.0"
)
$ErrorActionPreference = "Stop"
$oldTemp = $env:TEMP
$oldTmp = $env:TMP
$include = "$Sdk\Include\$Version"
$lib = "$Sdk\Lib\$Version\um\x64"
$object = Join-Path $PSScriptRoot "WinSwitch.obj"
$payload = Join-Path $PSScriptRoot "WinSwitch.bin"
try {
    $env:TEMP = $env:TMP = $PSScriptRoot
    & "$Llvm\clang-cl.exe" --target=x86_64-pc-windows-msvc /nologo /TC /W4 /WX /O1 /Zl /c /clang:-fno-builtin `
        "/imsvc$Msvc\include" "/imsvc$include\um" "/imsvc$include\shared" "/imsvc$include\ucrt" `
        "/Fo$object" "$PSScriptRoot\WinSwitch.c"
    if ($LASTEXITCODE) {throw "x64 compilation failed."}
    & "$Llvm\lld-link.exe" /machine:x64 /subsystem:windows /entry:GuestMain /nodefaultlib `
        /nxcompat /dynamicbase /fixed:no /opt:ref /opt:icf /brepro "/out:$payload" `
        $object "$lib\kernel32.lib" "$lib\user32.lib"
    if ($LASTEXITCODE) {throw "x64 link failed."}
    $inspect = & "$Llvm\llvm-readobj.exe" --file-headers --coff-imports "$payload"
    if ($LASTEXITCODE -or ($inspect -join " ") -notmatch "IMAGE_FILE_MACHINE_AMD64 \(0x8664\)") {
        throw "Missing AMD64 header."
    }
    $inspect | Select-String "Machine:|Subsystem:|  Name: .*dll"
    Get-FileHash -Algorithm SHA256 -LiteralPath $payload |Format-List
} finally {
    $env:TEMP = $oldTemp
    $env:TMP = $oldTmp
}

