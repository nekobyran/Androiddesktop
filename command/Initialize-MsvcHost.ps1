param([string]$SdkRoot = 'D:\vibecoding\sdk')

$ErrorActionPreference = 'Stop'
$msvcRoot = Join-Path $SdkRoot 'visual-studio-build-tools-vs2022\VC\Tools\MSVC'
$msvcVersion = (Get-ChildItem -LiteralPath $msvcRoot -Directory | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1).Name
$msvcBin = Join-Path $msvcRoot "$msvcVersion\bin\Hostx64\x64"
$sdkLibRoot = Join-Path $SdkRoot 'windows-sdk\Lib'
$sdkVersion = (Get-ChildItem -LiteralPath $sdkLibRoot -Directory | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1).Name
$env:Path = "$msvcBin;$env:Path"
$env:LIB = @(
    (Join-Path $msvcRoot "$msvcVersion\lib\x64"),
    (Join-Path $sdkLibRoot "$sdkVersion\ucrt\x64"),
    (Join-Path $sdkLibRoot "$sdkVersion\um\x64")
) -join ';'
if (-not (Test-Path -LiteralPath (Join-Path $msvcBin 'link.exe'))) {
    throw 'D/H drive MSVC host linker is unavailable.'
}
