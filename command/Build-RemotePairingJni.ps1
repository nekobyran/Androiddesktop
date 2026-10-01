param(
    [ValidateSet('debug', 'release')]
    [string]$Configuration = 'debug'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$workspace = Split-Path -Parent $PSScriptRoot
$core = Join-Path $workspace 'project\androiddesktop-pairing-jni-rust-core'
$outRoot = Join-Path $workspace 'app\build\generated\remotePairingJniLibs'
$targetRoot = if (Test-Path -LiteralPath 'H:\vibecoding\sdk') {
    'H:\vibecoding\sdk\cargo-target\androiddesktop-pairing-jni'
} else {
    'D:\vibecoding\sdk\cargo-target\androiddesktop-pairing-jni'
}
$ndk = 'D:\vibecoding\sdk\android\ndk\29.0.14206865'
$toolBin = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'

if (-not (Test-Path -LiteralPath $core -PathType Container)) { throw "Pairing JNI core missing: $core" }
if (-not (Test-Path -LiteralPath $toolBin -PathType Container)) { throw "Android NDK toolchain missing: $toolBin" }

# The user's %TEMP% is not writable for spawned toolchains on this host; rustc needs a
# writable temp directory for its scratch files.
$env:TEMP = 'D:\vibecoding\tmp\gradle-tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force -Path $env:TEMP | Out-Null

# 交叉编译到 Android 时，构建脚本（proc-macro）仍会用宿主的 MSVC 链接器，因此必须先导入 MSVC 环境。
$vsRoot = 'D:\vibecoding\sdk\visual-studio-build-tools-vs2022'
$msvcRoot = Join-Path $vsRoot 'VC\Tools\MSVC'
$sdkLibRoot = 'D:\vibecoding\sdk\windows-sdk\Lib\10.0.26100.0'
if (Test-Path -LiteralPath $msvcRoot -PathType Container) {
    $msvcVersion = (Get-ChildItem -LiteralPath $msvcRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1).Name
    $msvcBin = Join-Path $msvcRoot "$msvcVersion\bin\Hostx64\x64"
    if (Test-Path -LiteralPath $msvcBin -PathType Container) {
        $env:Path = "$msvcBin;$env:Path"
    }
    $libParts = @((Join-Path $msvcRoot "$msvcVersion\lib\x64"))
    foreach ($part in @('ucrt\x64', 'um\x64')) {
        $candidate = Join-Path $sdkLibRoot $part
        if (Test-Path -LiteralPath $candidate -PathType Container) { $libParts += $candidate }
    }
    $env:LIB = ($libParts -join ';')
}
if (-not (Get-Command link.exe -ErrorAction SilentlyContinue)) {
    throw "MSVC link.exe is unavailable; cannot build host build scripts for cross-compilation."
}

$env:CARGO_HOME = 'D:/vibecoding/sdk/rust/cargo'
$env:RUSTUP_HOME = 'D:/vibecoding/sdk/rust/rustup'
$env:CARGO_TARGET_DIR = $targetRoot
$cargo = Join-Path $env:CARGO_HOME 'bin/cargo.exe'
if (-not (Test-Path -LiteralPath $cargo -PathType Leaf)) {
    $cargo = Join-Path $env:RUSTUP_HOME 'toolchains/stable-x86_64-pc-windows-msvc/bin/cargo.exe'
}
if (-not (Test-Path -LiteralPath $cargo -PathType Leaf)) { throw "Cargo executable missing: $cargo" }

$targets = @(
    @{ Rust = 'aarch64-linux-android'; Abi = 'arm64-v8a'; Linker = 'aarch64-linux-android24-clang.cmd' },
    @{ Rust = 'armv7-linux-androideabi'; Abi = 'armeabi-v7a'; Linker = 'armv7a-linux-androideabi24-clang.cmd' },
    @{ Rust = 'i686-linux-android'; Abi = 'x86'; Linker = 'i686-linux-android24-clang.cmd' },
    @{ Rust = 'x86_64-linux-android'; Abi = 'x86_64'; Linker = 'x86_64-linux-android24-clang.cmd' }
)

foreach ($target in $targets) {
    $linker = Join-Path $toolBin $target.Linker
    if (-not (Test-Path -LiteralPath $linker -PathType Leaf)) { throw "NDK linker missing: $linker" }
    $envName = 'CARGO_TARGET_' + ($target.Rust.ToUpperInvariant().Replace('-', '_')) + '_LINKER'
    Set-Item -Path "Env:$envName" -Value $linker

    $args = @('build', '--manifest-path', (Join-Path $core 'Cargo.toml'), '--target', $target.Rust, '--locked')
    if ($Configuration -eq 'release') { $args += '--release' }
    & $cargo @args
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
