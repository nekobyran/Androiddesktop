param(
    [ValidateSet('debug', 'profile', 'release')]
    [string]$Configuration = 'release',
    [switch]$Package
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$workspaceRoot = Split-Path -Parent $PSScriptRoot
$sourceRoot = Join-Path $workspaceRoot 'project\androiddesktop-desktop-flutter'
$projectsRoot = Join-Path $workspaceRoot 'project'
$releaseRoot = Join-Path $workspaceRoot 'release\androiddesktop-desktop-flutter\windows\release'

if (-not (Test-Path -LiteralPath $sourceRoot -PathType Container)) {
    throw "Desktop Flutter project was not found: $sourceRoot"
}
if ([string]::IsNullOrWhiteSpace($env:SystemDrive)) { $env:SystemDrive = 'C:' }
if ([string]::IsNullOrWhiteSpace($env:ProgramData)) { $env:ProgramData = 'C:\ProgramData' }
if ([string]::IsNullOrWhiteSpace($env:ALLUSERSPROFILE)) { $env:ALLUSERSPROFILE = $env:ProgramData }

$drive = @('R:', 'Q:', 'P:') | Where-Object { -not (Test-Path "$_\") } | Select-Object -First 1
if (-not $drive) { throw 'No temporary drive letter is available for the Windows short-path build.' }

$originalLocation = Get-Location
$mapped = $false
try {
    & subst $drive $projectsRoot
    if ($LASTEXITCODE -ne 0) { throw "subst failed for $drive -> $projectsRoot" }
    $mapped = $true

    Set-Location "$drive\androiddesktop-desktop-flutter"
    & flutter build windows "--$Configuration"
    if ($LASTEXITCODE -ne 0) { throw "Flutter Windows $Configuration build failed." }
} finally {
    Set-Location $originalLocation
    if ($mapped) { & subst $drive /D | Out-Null }
}

if ($Package) {
    if ($Configuration -ne 'release') { throw '-Package requires -Configuration release.' }
    $bundleRoot = Join-Path $sourceRoot 'build\windows\x64\runner\Release'
    if (-not (Test-Path -LiteralPath (Join-Path $bundleRoot 'androiddesktop_remote.exe') -PathType Leaf)) {
        throw "Windows Release bundle is incomplete: $bundleRoot"
    }

    $pubspec = Get-Content -LiteralPath (Join-Path $sourceRoot 'pubspec.yaml') -Raw
    if ($pubspec -notmatch '(?m)^version:\s*([^+\s]+)') { throw 'pubspec version is missing.' }
    $version = $Matches[1]
    New-Item -ItemType Directory -Path $releaseRoot -Force | Out-Null
    $zipName = "AndroiddesktopRemote-$version-windows-x64.zip"
    $zipPath = Join-Path $releaseRoot $zipName
    Compress-Archive -Path (Join-Path $bundleRoot '*') -DestinationPath $zipPath -CompressionLevel Optimal -Force
    $hash = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
    $shaPath = "$zipPath.sha256"
    Set-Content -LiteralPath $shaPath -Value "$hash  $zipName" -Encoding utf8NoBOM
    Write-Output "Release package: $zipPath"
    Write-Output "SHA256: $hash"
}
