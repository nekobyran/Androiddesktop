#requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$SourceDirectory,
    [Parameter(Mandatory)][ValidatePattern('^\d{1,4}(\.\d{1,4}){3}$')][string]$Version,
    [Parameter(Mandatory)][ValidateRange(1, 2100000000)][int]$MinAppVersionCode,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [Parameter(Mandatory)][ValidatePattern('^v\d+\.\d+\.\d+$')][string]$ReleaseTag,
    [string]$Note,
    [switch]$VersionedAsset
)

$ErrorActionPreference = 'Stop'
$source = (Resolve-Path -LiteralPath $SourceDirectory).Path
$output = [IO.Path]::GetFullPath($OutputDirectory)
if ($output.Equals($source, [StringComparison]::OrdinalIgnoreCase) -or
    $output.StartsWith(($source.TrimEnd('\') + '\'), [StringComparison]::OrdinalIgnoreCase)) {
    throw 'The output directory must be outside the data pack source directory.'
}

$files = @(
    foreach ($item in Get-ChildItem -LiteralPath $source -Recurse -Force | Sort-Object FullName) {
        $path = [IO.Path]::GetRelativePath($source, $item.FullName).Replace('\', '/')
        if ($item.Attributes.HasFlag([IO.FileAttributes]::ReparsePoint) -or $path.Contains('..')) {
            throw "Unsupported data pack path: $path"
        }
        if ($item.PSIsContainer) { continue }
        if ($path -in @('pack.json', 'manifest.json')) {
            throw "Remove $path from the source directory. The packager generates pack.json."
        }
        if ($item.Length -gt 64MB) { throw "Data pack entry exceeds 64 MiB: $path" }
        [pscustomobject]@{ path = $path; size = $item.Length; source = $item.FullName }
    }
)
if (!$files.Count) { throw 'The data pack source directory contains no files.' }

$manifest = @{
    version = $Version
    minAppVersionCode = $MinAppVersionCode
    files = @($files | Select-Object path, size)
} | ConvertTo-Json -Depth 4 -Compress
$manifestBytes = [Text.Encoding]::UTF8.GetBytes($manifest)
if ((($files | Measure-Object -Property size -Sum).Sum + $manifestBytes.Length) -gt 512MB) {
    throw 'Data pack exceeds the 512 MiB extraction limit.'
}

$null = New-Item -ItemType Directory -Force -Path $output
$name = if ($VersionedAsset) { "neko-data-pack-$Version.b64" } else { 'neko-data-pack.b64' }
$payload = Join-Path $output $name
$file = [IO.File]::Create($payload)
try {
    $encoder = [Security.Cryptography.CryptoStream]::new(
        $file, [Security.Cryptography.ToBase64Transform]::new(), [Security.Cryptography.CryptoStreamMode]::Write, $true
    )
    try {
        $zip = [IO.Compression.ZipArchive]::new($encoder, [IO.Compression.ZipArchiveMode]::Create, $true)
        try {
            $manifestEntry = $zip.CreateEntry('pack.json')
            $entryTime = [DateTimeOffset]::new(1980, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
            $manifestEntry.LastWriteTime = $entryTime
            $stream = $manifestEntry.Open()
            try { $stream.Write($manifestBytes, 0, $manifestBytes.Length) } finally { $stream.Dispose() }
            foreach ($entry in $files) {
                $zipEntry = $zip.CreateEntry($entry.path)
                $zipEntry.LastWriteTime = $entryTime
                $inputStream = [IO.File]::OpenRead($entry.source)
                try {
                    $stream = $zipEntry.Open()
                    try { $inputStream.CopyTo($stream) } finally { $stream.Dispose() }
                } finally {
                    $inputStream.Dispose()
                }
            }
        } finally {
            $zip.Dispose()
        }
    } finally {
        $encoder.Dispose()
    }
} finally {
    $file.Dispose()
}

$size = (Get-Item -LiteralPath $payload).Length
if ($size -gt 512MB) { throw 'Encoded data pack exceeds the 512 MiB download limit.' }
@{ pack = [ordered]@{
    version = $Version
    url = "https://github.com/nekobyran/Androiddesktop/releases/download/$ReleaseTag/$name"
    encoding = 'base64'
    minAppVersionCode = $MinAppVersionCode
    size = $size
    note = $Note
}} | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $output 'neko-update-channel.json') -Encoding utf8NoBOM
$payload
