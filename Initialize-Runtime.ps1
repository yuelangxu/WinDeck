#requires -Version 5.1
[CmdletBinding()]
param([string]$ArchivePath)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath($PSScriptRoot) + [IO.Path]::DirectorySeparatorChar
$manifest = Get-Content -LiteralPath (Join-Path $root 'runtime-assets.json') -Raw | ConvertFrom-Json
function Resolve-RuntimePath([string]$Relative) {
    if ([IO.Path]::IsPathRooted($Relative) -or $Relative -match '(^|[\\/])\.\.([\\/]|$)') { throw 'Unsafe runtime path.' }
    $full = [IO.Path]::GetFullPath((Join-Path $root $Relative))
    if (!$full.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) { throw 'Runtime path escapes the checkout.' }
    return $full
}
$complete = $true
foreach ($item in $manifest.files) {
    $dest = Resolve-RuntimePath $item.path
    if (!(Test-Path -LiteralPath $dest -PathType Leaf) -or
        (Get-Item -LiteralPath $dest).Length -ne $item.bytes -or
        (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash -ne $item.sha256) {
        $complete = $false
        break
    }
}
if ($complete) { Write-Output "Verified $($manifest.files.Count) runtime files already present."; return }
$work = Join-Path $root 'work'
[void][IO.Directory]::CreateDirectory($work)
if (!$ArchivePath) {
    $ArchivePath = Join-Path $work $manifest.archive.name
    if (!(Test-Path -LiteralPath $ArchivePath -PathType Leaf) -or
        (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash -ne $manifest.archive.sha256) {
        Write-Output "Downloading $($manifest.archive.name)..."
        Invoke-WebRequest -UseBasicParsing -Uri $manifest.archive.url -OutFile ($ArchivePath + '.partial')
        if ((Get-FileHash -LiteralPath ($ArchivePath + '.partial') -Algorithm SHA256).Hash -ne $manifest.archive.sha256) {
            throw 'Downloaded runtime archive failed SHA-256 verification.'
        }
        Move-Item -LiteralPath ($ArchivePath + '.partial') -Destination $ArchivePath -Force
    }
}
$ArchivePath = (Resolve-Path -LiteralPath $ArchivePath).Path
if ((Get-Item -LiteralPath $ArchivePath).Length -ne $manifest.archive.bytes -or
    (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash -ne $manifest.archive.sha256) {
    throw 'Runtime archive size or SHA-256 mismatch.'
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($ArchivePath)
try {
    if ($zip.Entries.Count -ne $manifest.files.Count) { throw 'Unexpected runtime archive inventory.' }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($entry in $zip.Entries) {
        if (!$seen.Add($entry.FullName)) { throw 'Duplicate runtime archive entry.' }
        [void](Resolve-RuntimePath $entry.FullName)
    }
    foreach ($item in $manifest.files) {
        $entry = $zip.GetEntry($item.path)
        if (!$entry -or $entry.Length -ne $item.bytes) { throw "Missing or invalid runtime entry: $($item.path)" }
        $dest = Resolve-RuntimePath $item.path
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($dest))
        $part = $dest + '.partial'
        $inputStream = $entry.Open()
        $outputStream = [IO.File]::Create($part)
        try { $inputStream.CopyTo($outputStream) } finally { $outputStream.Dispose(); $inputStream.Dispose() }
        if ((Get-FileHash -LiteralPath $part -Algorithm SHA256).Hash -ne $item.sha256) { throw "Runtime file hash mismatch: $($item.path)" }
        Move-Item -LiteralPath $part -Destination $dest -Force
        Write-Output "Verified $($item.path)"
    }
} finally { $zip.Dispose() }
Write-Output "Restored and verified $($manifest.files.Count) runtime files."
