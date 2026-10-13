$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$source = Join-Path $root 'app/src/main/cpp/office_jni.c'
$include = Join-Path $root 'app/src/main/cpp/include'
$output = Join-Path $root 'app/build/generated/officeInteropJniLibs'
$bin = 'D:/vibecoding/sdk/android/ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin'
$targets = @(
    @{ Abi='arm64-v8a'; Compiler='aarch64-linux-android24-clang.cmd' },
    @{ Abi='armeabi-v7a'; Compiler='armv7a-linux-androideabi24-clang.cmd' },
    @{ Abi='x86_64'; Compiler='x86_64-linux-android24-clang.cmd' },
    @{ Abi='x86'; Compiler='i686-linux-android24-clang.cmd' }
)
foreach ($target in $targets) {
    $directory = Join-Path $output $target.Abi
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
    & (Join-Path $bin $target.Compiler) -std=c11 -fPIC -shared -O2 -Wall -Wextra -Werror '-Wl,-z,max-page-size=16384' -I $include $source -o (Join-Path $directory 'libandroiddesktop_office_jni.so')
    if ($LASTEXITCODE -ne 0) { throw "Office interop compilation failed: $($target.Abi)" }
    "OFFICE_INTEROP_OK abi=$($target.Abi)"
}
