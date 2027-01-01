param(
    [ValidateSet('debug', 'release')]
    [string]$Configuration = 'debug'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$workspace = Split-Path -Parent $PSScriptRoot
$core = Join-Path $workspace 'project\androiddesktop-pairing-jni-rust-core'
$outRoot = Join-Path $workspace "app\build\generated\$Configuration\remotePairingJniLibs"
$targetBase = if ([string]::IsNullOrWhiteSpace($env:ANDROIDDESKTOP_CARGO_TARGET_ROOT)) {
    'H:\vibecoding\Androiddesktoptarget'
} else {
    [IO.Path]::GetFullPath($env:ANDROIDDESKTOP_CARGO_TARGET_ROOT)
}
$targetRoot = Join-Path $targetBase 'androiddesktop-pairing-jni'
$ndk = 'D:\vibecoding\sdk\android\ndk\29.0.14206865'
$toolBin = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'

if (-not (Test-Path -LiteralPath $core -PathType Container)) { throw "Pairing JNI core missing: $core" }
if (-not (Test-Path -LiteralPath $toolBin -PathType Container)) { throw "Android NDK toolchain missing: $toolBin" }

# The user's %TEMP% is not writable for spawned toolchains on this host; rustc needs a
# writable temp directory for its scratch files.
$env:TEMP = 'D:\vibecoding\tmp\gradle-tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force -Path $env:TEMP | Out-Null

# Android cross-compilation still needs the host linker for proc-macros/build scripts.
. (Join-Path $PSScriptRoot 'Initialize-MsvcHost.ps1')

$env:CARGO_HOME = 'D:/vibecoding/sdk/rust/cargo'
$env:RUSTUP_HOME = 'D:/vibecoding/sdk/rust/rustup'
$env:CARGO_TARGET_DIR = $targetRoot
$toolchain = '1.97.0-x86_64-pc-windows-msvc'
$rustup = Join-Path $env:CARGO_HOME 'bin/rustup.exe'
$rustc = Join-Path $env:RUSTUP_HOME "toolchains/$toolchain/bin/rustc.exe"
$rustdoc = Join-Path $env:RUSTUP_HOME "toolchains/$toolchain/bin/rustdoc.exe"
if (-not (Test-Path -LiteralPath $rustup -PathType Leaf)) { throw "rustup executable missing: $rustup" }
if (-not (Test-Path -LiteralPath $rustc -PathType Leaf)) { throw "Pinned rustc missing: $rustc" }
if (-not (Test-Path -LiteralPath $rustdoc -PathType Leaf)) { throw "Pinned rustdoc missing: $rustdoc" }
$env:RUSTUP_TOOLCHAIN = $toolchain
$env:RUSTC = $rustc
$env:RUSTDOC = $rustdoc
$env:PATH = @((Join-Path $env:RUSTUP_HOME "toolchains/$toolchain/bin"), $env:PATH) -join ';'

$targets = @(
    @{ Rust = 'aarch64-linux-android'; Abi = 'arm64-v8a'; Linker = 'aarch64-linux-android24-clang.cmd' },
    @{ Rust = 'armv7-linux-androideabi'; Abi = 'armeabi-v7a'; Linker = 'armv7a-linux-androideabi24-clang.cmd' },
    @{ Rust = 'i686-linux-android'; Abi = 'x86'; Linker = 'i686-linux-android24-clang.cmd' },
    @{ Rust = 'x86_64-linux-android'; Abi = 'x86_64'; Linker = 'x86_64-linux-android24-clang.cmd' }
)

if ($env:ANDROIDDESKTOP_ARM64_ONLY -eq '1') { $targets = $targets | Where-Object Abi -eq 'arm64-v8a' }
foreach ($target in $targets) {
    $linker = Join-Path $toolBin $target.Linker
    if (-not (Test-Path -LiteralPath $linker -PathType Leaf)) { throw "NDK linker missing: $linker" }
    $envName = 'CARGO_TARGET_' + ($target.Rust.ToUpperInvariant().Replace('-', '_')) + '_LINKER'
    Set-Item -Path "Env:$envName" -Value $linker

    $args = @('build', '--manifest-path', (Join-Path $core 'Cargo.toml'), '--target', $target.Rust, '--locked')
    if ($Configuration -eq 'release') { $args += '--release' }
    & $rustup run $toolchain cargo @args
    if ($LASTEXITCODE -ne 0) { throw "Pairing JNI cargo build failed for $($target.Rust)" }

    $profile = if ($Configuration -eq 'release') { 'release' } else { 'debug' }
    $built = Join-Path $targetRoot "$($target.Rust)\$profile\libandroiddesktop_pairing_jni.so"
    if (-not (Test-Path -LiteralPath $built -PathType Leaf)) {
        throw "Pairing JNI library was not produced for $($target.Rust): $built"
    }
    $abiDir = Join-Path $outRoot $target.Abi
    New-Item -ItemType Directory -Path $abiDir -Force | Out-Null
    Copy-Item -LiteralPath $built -Destination (Join-Path $abiDir 'libandroiddesktop_pairing_jni.so') -Force
}

Write-Output "Androiddesktop pairing JNI libraries ready: $outRoot"
