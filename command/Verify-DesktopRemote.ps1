param(
    [switch]$WindowsBuild,
    [string]$SdkRoot = 'D:\vibecoding\sdk'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$SdkRoot = [IO.Path]::GetFullPath($SdkRoot)
if ($SdkRoot -notmatch '^(?i)[DH]:[\\/]+vibecoding[\\/]+sdk[\\/]*$') {
    throw "SDK root must be D:\vibecoding\sdk or H:\vibecoding\sdk: $SdkRoot"
}
$env:PUB_CACHE = Join-Path $SdkRoot 'cache\pub'
$env:CARGO_HOME = Join-Path $SdkRoot 'rust\cargo'
$env:RUSTUP_HOME = Join-Path $SdkRoot 'rust\rustup'
$rustToolchain = '1.97.0-x86_64-pc-windows-msvc'
$env:RUSTUP_TOOLCHAIN = $rustToolchain
$rustBin = Join-Path $SdkRoot "rust\rustup\toolchains\$rustToolchain\bin"
if (-not (Test-Path -LiteralPath (Join-Path $rustBin 'cargo.exe') -PathType Leaf)) {
    throw "Pinned cargo missing: $rustBin"
}
$env:PATH = @($rustBin, $env:PATH) -join ';'
$env:CARGO_BUILD_JOBS = '1'

$workspaceRoot = Split-Path -Parent $PSScriptRoot
$flutterRoot = Join-Path $workspaceRoot 'project\androiddesktop-desktop-flutter'
$remoteCoreRoot = Join-Path $workspaceRoot 'project\androiddesktop-remote-rust-core'
$pairingCoreRoot = Join-Path $workspaceRoot 'project\androiddesktop-pairing-core'
$targetBase = if (Test-Path -LiteralPath 'H:\vibecoding\sdk') { 'H:\vibecoding\sdk\cargo-target' } else { 'D:\vibecoding\sdk\cargo-target' }
$flutterBin = Join-Path $SdkRoot 'flutter\bin'
$flutter = Join-Path $flutterBin 'flutter.bat'
$dart = Join-Path $flutterBin 'dart.bat'

if (-not (Test-Path -LiteralPath $flutter -PathType Leaf)) {
    throw "Flutter was not found under the configured SDK root: $flutterBin"
}
if (-not (Test-Path -LiteralPath $dart -PathType Leaf)) {
    throw "Dart was not found under the configured SDK root: $flutterBin"
}
$env:PATH = @($flutterBin, $env:PATH) -join ';'

function Initialize-MsvcEnvironment {
    param([string]$Root)

    if (Get-Command link.exe -ErrorAction SilentlyContinue) { return }

    $vcvars = Join-Path $Root 'visual-studio-build-tools-vs2022\VC\Auxiliary\Build\vcvars64.bat'
    if (-not (Test-Path -LiteralPath $vcvars -PathType Leaf)) {
        throw "MSVC linker is unavailable and vcvars64.bat was not found: $vcvars"
    }

    $environment = & cmd.exe /d /s /c "call `"$vcvars`" >nul && set"
    if ($LASTEXITCODE -ne 0) { throw "vcvars64.bat failed: $vcvars" }
    foreach ($entry in $environment) {
        if ($entry -match '^(?<name>[^=]+)=(?<value>.*)$') {
            Set-Item -Path "Env:$($Matches.name)" -Value $Matches.value
        }
    }
    if (-not (Get-Command link.exe -ErrorAction SilentlyContinue)) {
        throw 'vcvars64.bat completed without exposing link.exe.'
    }
}

function Test-DartFormatting {
    & $dart format --output=none --set-exit-if-changed lib test
    if ($LASTEXITCODE -eq 0) { return }

    # On Windows with core.autocrlf=true Dart may report CRLF-only changes. Verify a
    # formatted temporary copy byte-for-byte after normalizing line endings, without
    # modifying the source tree.
    $tempRoot = Join-Path $workspaceRoot ".tmp\desktop-remote-format-check-$PID"
    try {
        New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null
        Copy-Item -LiteralPath (Join-Path $flutterRoot 'lib') -Destination $tempRoot -Recurse
        Copy-Item -LiteralPath (Join-Path $flutterRoot 'test') -Destination $tempRoot -Recurse
        Push-Location $tempRoot
        try {
            & $dart format lib test | Out-Host
            if ($LASTEXITCODE -ne 0) { throw 'dart format fallback failed.' }
        } finally {
            Pop-Location
        }

        $differences = [System.Collections.Generic.List[string]]::new()
        foreach ($source in Get-ChildItem -LiteralPath (Join-Path $flutterRoot 'lib'), (Join-Path $flutterRoot 'test') -Recurse -File -Filter '*.dart') {
            $relative = [System.IO.Path]::GetRelativePath($flutterRoot, $source.FullName)
            $formatted = Join-Path $tempRoot $relative
            $sourceText = [System.IO.File]::ReadAllText($source.FullName).Replace("`r`n", "`n").Replace("`r", "`n")
            $formattedText = [System.IO.File]::ReadAllText($formatted).Replace("`r`n", "`n").Replace("`r", "`n")
            if ($sourceText -cne $formattedText) { $differences.Add($relative) }
        }
        if ($differences.Count -gt 0) {
            throw "dart format check failed: $($differences -join ', ')"
        }
        Write-Output 'Dart formatting check passed after CRLF normalization.'
    } finally {
        Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Initialize-MsvcEnvironment -Root $SdkRoot

Push-Location $flutterRoot
try {
    & $flutter pub get
    if ($LASTEXITCODE -ne 0) { throw 'flutter pub get failed.' }
    Test-DartFormatting
    & $flutter analyze


    if ($LASTEXITCODE -ne 0) { throw 'flutter analyze failed.' }
    & $flutter test --concurrency=1
    if ($LASTEXITCODE -ne 0) { throw 'flutter test failed.' }
} finally {
    Pop-Location
}

$env:CARGO_TARGET_DIR = Join-Path $targetBase 'androiddesktop-pairing-core'
& cargo test --manifest-path (Join-Path $pairingCoreRoot 'Cargo.toml') --locked
if ($LASTEXITCODE -ne 0) { throw 'pairing core tests failed.' }
& cargo clippy --manifest-path (Join-Path $pairingCoreRoot 'Cargo.toml') --locked --all-targets -- -D warnings
if ($LASTEXITCODE -ne 0) { throw 'pairing core clippy failed.' }

$env:CARGO_TARGET_DIR = Join-Path $targetBase 'androiddesktop-remote-core'
& cargo test --manifest-path (Join-Path $remoteCoreRoot 'Cargo.toml') --locked
if ($LASTEXITCODE -ne 0) { throw 'remote core tests failed.' }
& cargo clippy --manifest-path (Join-Path $remoteCoreRoot 'Cargo.toml') --locked --all-targets -- -D warnings
if ($LASTEXITCODE -ne 0) { throw 'remote core clippy failed.' }

if ($WindowsBuild) {
    & (Join-Path $PSScriptRoot 'Build-DesktopRemote.ps1') -Configuration debug -SdkRoot $SdkRoot
    if ($LASTEXITCODE -ne 0) { throw 'Windows debug build failed.' }
}

Write-Output 'Androiddesktop Remote verification passed.'
