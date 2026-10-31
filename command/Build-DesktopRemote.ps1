param(
    [ValidateSet('debug', 'profile', 'release')]
    [string]$Configuration = 'release',
    [string]$SdkRoot = 'D:\vibecoding\sdk',
    [switch]$Clean,
    [switch]$Package,
    [string]$DesktopShortcutDirectory = 'C:/Users/Administrator/Desktop/project'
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
$env:CARGO_TARGET_DIR = Join-Path $SdkRoot 'cargo-target\androiddesktop-remote-windows'
$env:CARGO_BUILD_JOBS = '1'
$env:CMAKE_BUILD_PARALLEL_LEVEL = '2'

$workspaceRoot = Split-Path -Parent $PSScriptRoot
$sourceRoot = Join-Path $workspaceRoot 'project\androiddesktop-desktop-flutter'
$workspaceProjectsRoot = Split-Path -Parent $workspaceRoot
$releaseRoot = Join-Path $workspaceRoot 'release\androiddesktop-desktop-flutter\windows\release'

if (-not (Test-Path -LiteralPath $sourceRoot -PathType Container)) {
    throw "Desktop Flutter project was not found: $sourceRoot"
}
if ([string]::IsNullOrWhiteSpace($env:SystemDrive)) { $env:SystemDrive = 'C:' }
if ([string]::IsNullOrWhiteSpace($env:ProgramData)) { $env:ProgramData = 'C:\ProgramData' }
if ([string]::IsNullOrWhiteSpace($env:ALLUSERSPROFILE)) { $env:ALLUSERSPROFILE = $env:ProgramData }

# This workstation keeps the MSVC toolset as a portable layout instead of a
# Visual Studio Installer registration, so neither `flutter build windows` nor
# CMake can discover it on their own. Point PROGRAMFILES(X86) at the portable
# vswhere shim and publish the same instance metadata the plain VS install would
# have provided. TEMP moves to the same D: root because link.exe cannot write
# temporary files under the C: user profile on this machine.
function Initialize-PortableVisualStudio {
    param([string]$Root)

    $vsRoot = Join-Path $Root 'visual-studio-build-tools-vs2022'
    $windowsSdkRoot = Join-Path $Root 'windows-sdk'
    $portableProgramFilesX86 = Join-Path $Root 'program-files-x86'
    $vswhere = Join-Path $portableProgramFilesX86 'Microsoft Visual Studio\Installer\vswhere.exe'
    $msbuild = Join-Path $vsRoot 'MSBuild\Current\Bin\MSBuild.exe'
    if (-not (Test-Path -LiteralPath $vsRoot -PathType Container)) {
        throw "Portable Visual Studio Build Tools were not found: $vsRoot"
    }
    if (-not (Test-Path -LiteralPath $windowsSdkRoot -PathType Container)) {
        throw "Portable Windows SDK was not found: $windowsSdkRoot"
    }
    if (-not (Test-Path -LiteralPath $vswhere -PathType Leaf)) {
        throw "Portable vswhere shim was not found: $vswhere"
    }

    $msvc = Get-ChildItem -LiteralPath (Join-Path $vsRoot 'VC\Tools\MSVC') -Directory |
        Sort-Object { [version]$_.Name } -Descending |
        Select-Object -First 1
    $windowsSdk = Get-ChildItem -LiteralPath (Join-Path $windowsSdkRoot 'Include') -Directory |
        Where-Object { $_.Name -match '^\d+\.\d+\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending |
        Select-Object -First 1
    if (-not $msvc -or -not $windowsSdk) {
        throw 'The portable MSVC or Windows SDK layout is incomplete.'
    }

    $msvcBin = Join-Path $msvc.FullName 'bin\Hostx64\x64'
    $sdkBin = Join-Path $windowsSdkRoot "bin\$($windowsSdk.Name)\x64"
    $msbuildVersion = (Get-Item -LiteralPath $msbuild).VersionInfo.FileVersion

    $env:VSINSTALLDIR = "$vsRoot\"
    $env:VCINSTALLDIR = "$(Join-Path $vsRoot 'VC')\"
    $env:VCToolsInstallDir = "$($msvc.FullName)\"
    $env:VCToolsVersion = $msvc.Name
    $env:WindowsSdkDir = "$windowsSdkRoot\"
    $env:WindowsSDKVersion = "$($windowsSdk.Name)\"
    $env:WindowsTargetPlatformVersion = $windowsSdk.Name
    $env:UniversalCRTSdkDir = "$windowsSdkRoot\"
    $env:UCRTVersion = $windowsSdk.Name
    $env:NEKOSTAR_VS_BUILD_VERSION = $msbuildVersion
    $script:portableVsInstance = "$($vsRoot.Replace('\', '/')),version=$msbuildVersion"
    [Environment]::SetEnvironmentVariable('PROGRAMFILES(X86)', $portableProgramFilesX86, 'Process')

    $tempRoot = Join-Path $Root 'temp'
    New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null
    $env:TEMP = $tempRoot
    $env:TMP = $tempRoot

    $env:PATH = (@(
        (Join-Path $Root 'flutter\bin'),
        $msvcBin,
        $sdkBin,
        (Join-Path $vsRoot 'MSBuild\Current\Bin'),
        (Join-Path $vsRoot 'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin'),
        (Join-Path $vsRoot 'Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja')
    ) + @($env:PATH -split ';') | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -Unique) -join ';'
}

if (Test-Path -LiteralPath (Join-Path $SdkRoot 'program-files-x86') -PathType Container) {
    Initialize-PortableVisualStudio -Root $SdkRoot
}

$drive = @('R:', 'Q:', 'P:') | Where-Object { -not (Test-Path "$_\") } | Select-Object -First 1
if (-not $drive) { throw 'No temporary drive letter is available for the Windows short-path build.' }

$originalLocation = Get-Location
$mapped = $false
try {
    # Keep the external flutter_design path dependency resolvable while still
    # shortening the build tree. Mapping only the repository's project folder
    # would make ../../../flutter-design escape the substituted drive root.
    & subst $drive $workspaceProjectsRoot
    if ($LASTEXITCODE -ne 0) { throw "subst failed for $drive -> $workspaceProjectsRoot" }
    $mapped = $true

    $sourceRelativePath = [IO.Path]::GetRelativePath($workspaceProjectsRoot, $sourceRoot)
    Set-Location (Join-Path "$drive\" $sourceRelativePath)
    if (Test-Path -LiteralPath (Join-Path $SdkRoot 'program-files-x86') -PathType Container) {
        # Portable VS needs both location and version; start a fresh configure so
        # an earlier path-only instance is never changed inside an initialized cache.
        & cmake --fresh -S windows -B build/windows/x64 -G 'Visual Studio 17 2022' -A x64 `
            "-DCMAKE_GENERATOR_INSTANCE=$portableVsInstance" '-DFLUTTER_TARGET_PLATFORM=windows-x64'
        if ($LASTEXITCODE -ne 0) { throw 'Portable Visual Studio CMake configuration failed.' }
    }
    if ($Clean) {
        & cmake --build build/windows/x64 --target clean --config $Configuration
        if ($LASTEXITCODE -ne 0) { throw "Windows $Configuration clean failed." }
    }
    & flutter build windows "--$Configuration"
    if ($LASTEXITCODE -ne 0) { throw "Flutter Windows $Configuration build failed." }
} finally {
    Set-Location $originalLocation
    if ($mapped) { & subst $drive /D | Out-Null }
}

$configurationName = switch ($Configuration) {
    debug { 'Debug' }
    profile { 'Profile' }
    release { 'Release' }
}
$bundleRoot = Join-Path $sourceRoot "build\windows\x64\runner\$configurationName"
$clientExecutable = Join-Path $bundleRoot 'androiddesktop_remote.exe'
if (-not (Test-Path -LiteralPath $clientExecutable -PathType Leaf)) {
    throw "Windows $configurationName bundle is incomplete: $bundleRoot"
}
if ($Configuration -eq 'debug' -and (Test-Path -LiteralPath (Join-Path $SdkRoot 'program-files-x86') -PathType Container)) {
    # The portable SDK's debug UCRT is not installed in System32. Keep it app-local
    # for developer builds; release bundles use the system release runtime.
    $debugUcrt = Join-Path $env:WindowsSdkDir "bin\$env:WindowsTargetPlatformVersion\x64\ucrt\ucrtbased.dll"
    Copy-Item -LiteralPath $debugUcrt -Destination $bundleRoot -Force
}
$shortcutDirectory = [IO.Path]::GetFullPath($DesktopShortcutDirectory)
New-Item -ItemType Directory -Path $shortcutDirectory -Force | Out-Null
$shortcutPath = Join-Path $shortcutDirectory 'Androiddesktop Remote.lnk'
$shortcutShell = New-Object -ComObject WScript.Shell
$shortcut = $shortcutShell.CreateShortcut($shortcutPath)
$shortcut.TargetPath = $clientExecutable
$shortcut.WorkingDirectory = $bundleRoot
$shortcut.IconLocation = $clientExecutable
$shortcut.Save()
Write-Output "Desktop shortcut: $shortcutPath"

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
    Write-Output "Release package: $zipPath"
    Write-Output "Package bytes: $((Get-Item -LiteralPath $zipPath).Length)"
}
