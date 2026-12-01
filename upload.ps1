<#
.SYNOPSIS
Runs Androiddesktop verification, signed Release build, and an explicit-path Git commit/push.

.EXAMPLE
pwsh -NoProfile -File .\upload.ps1 -Files app/src/main/java/io/github/androiddesktop/MainActivity.kt -CommitMessage "fix: ..."

.EXAMPLE
pwsh -NoProfile -File .\upload.ps1 -BuildOnly

.NOTES
Only the paths passed through -Files are staged. A failed build leaves source files untouched.
A pre-commit failure unstages only this invocation's selected paths. A failed push keeps the local commit.
This command does not create branches or publish a GitHub Release.
#>
[CmdletBinding()]
param(
    [string[]]$Files = @(),
    [string]$CommitMessage,
    [switch]$BuildOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)

$root = (Resolve-Path -LiteralPath $PSScriptRoot).Path
$commandDir = Join-Path $root 'command'
$rustManifest = Join-Path $root 'project\androiddesktop-rust-core\Cargo.toml'
$gradle = Join-Path $root 'gradlew.bat'
$buildScript = Join-Path $commandDir 'Build-Release.ps1'

function Invoke-CheckedNative {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Label
    )
    Write-Host "==> $Label"
    & $FilePath @Arguments
    $code = $LASTEXITCODE
    if ($code -ne 0) {
        throw "$Label failed (exit $code). Working files and generated outputs are preserved."
    }
}

function Invoke-Gradle {
    param([string[]]$Arguments)
    # H:\vibecoding\sdk\jdk 是 JetBrains Runtime，它报 File.canWrite()=false（任何路径），
    # Gradle 的 DefaultSettingsLoader.validate 会据此判定工程目录不可写而直接失败，改用 Temurin。
    $env:JAVA_HOME = 'H:\vibecoding\sdk\jdk-temurin21'
    $env:ANDROID_HOME = 'D:\vibecoding\sdk\android'
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $env:GRADLE_USER_HOME = 'D:\vibecoding\sdk\cache\gradle'
    $env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:ANDROID_HOME\build-tools\36.1.0;$env:Path"
    Invoke-CheckedNative -FilePath $gradle -Arguments $Arguments -Label ("Gradle " + ($Arguments -join ' '))
}

function Invoke-Git {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)
    & git -C $root @Arguments
    $code = $LASTEXITCODE
    if ($code -ne 0) {
        throw "git $($Arguments[0]) failed (exit $code)."
    }
}

Push-Location $root
try {
    if (-not (Test-Path -LiteralPath $gradle -PathType Leaf)) { throw "Gradle wrapper missing: $gradle" }
    if (-not (Test-Path -LiteralPath $buildScript -PathType Leaf)) { throw "Release build script missing: $buildScript" }
    if (-not (Test-Path -LiteralPath $rustManifest -PathType Leaf)) { throw "Rust manifest missing: $rustManifest" }
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'git is not available in PATH.' }

    $branch = (& git -C $root branch --show-current).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($branch)) { throw 'Cannot determine the current Git branch.' }

    if (-not $BuildOnly) {
        if ($Files.Count -eq 0) { throw 'Pass explicit -Files paths. The script never stages the whole working tree.' }
        if ([string]::IsNullOrWhiteSpace($CommitMessage)) { throw 'Pass -CommitMessage, or use -BuildOnly.' }

        $staged = & git -C $root diff --cached --quiet
        $stagedCode = $LASTEXITCODE
        if ($stagedCode -eq 1) { throw 'The Git index already contains staged changes. Commit or unstage them before running upload.' }
        if ($stagedCode -ne 0) { throw "Cannot inspect the Git index (exit $stagedCode)." }

                foreach ($path in $Files) {
            if ([string]::IsNullOrWhiteSpace($path) -or [System.IO.Path]::IsPathRooted($path)) {
                throw "Each -Files entry must be a non-empty repository-relative path: '$path'"
            }
            $segments = $path -split '[\\/]'
            if ($segments -contains '..') { throw "Parent traversal is not allowed in -Files: '$path'" }
            if ($path.IndexOfAny([char[]]'*?[]') -ge 0) { throw "Use explicit file or directory paths, not wildcard patterns: '$path'" }
        }

                $upstream = & git -C $root rev-parse --abbrev-ref --symbolic-full-name '@{u}' 2>$null
        if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace(($upstream -join '').Trim())) {
            throw "Branch '$branch' has no upstream. Configure its intended remote explicitly before upload."
        }
        Invoke-Git -Arguments @('fetch', '--quiet')
        $divergence = @(& git -C $root rev-list --left-right --count 'HEAD...@{u}')
        $divergenceCode = $LASTEXITCODE
        if ($divergenceCode -ne 0) { throw "Cannot compare current branch with its upstream (exit $divergenceCode)." }
        $counts = ($divergence -join ' ').Trim() -split '\s+'
        if ($counts.Count -ne 2) { throw 'Git returned an invalid upstream divergence result.' }
        if ([int]$counts[1] -gt 0) {
            throw "Branch '$branch' is behind its upstream by $($counts[1]) commit(s). Integrate upstream first; no paths have been staged."
        }
    }

    $cargoHome = 'D:\vibecoding\sdk\rust\cargo'
    $rustupHome = 'D:\vibecoding\sdk\rust\rustup'
    $rustToolchain = '1.97.0-x86_64-pc-windows-msvc'
    $cargo = Join-Path $rustupHome "toolchains\$rustToolchain\bin\cargo.exe"
    if (-not (Test-Path -LiteralPath $cargo -PathType Leaf)) { throw "Cargo executable missing: $cargo" }
    $env:CARGO_HOME = $cargoHome
    $env:RUSTUP_HOME = $rustupHome
    $env:RUSTUP_TOOLCHAIN = $rustToolchain
    $env:PATH = @((Split-Path -Parent $cargo), (Join-Path $cargoHome 'bin'), $env:PATH) -join ';'
    # Rust 用 MSVC 工具链编译 proc-macro 与 build script，需要 link.exe；
    # 和 Build-Release.ps1 一样先把 vcvars64 的环境变量导入当前进程。
    $vcvars = 'D:\vibecoding\sdk\visual-studio-build-tools-vs2022\VC\Auxiliary\Build\vcvars64.bat'
    if (-not (Test-Path -LiteralPath $vcvars -PathType Leaf)) { throw "MSVC vcvars64 missing: $vcvars" }
    cmd.exe /c "`"$vcvars`" >nul 2>&1 && set" | ForEach-Object {
        if ($_ -match '^([^=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2]) }
    }
    Invoke-CheckedNative -FilePath $cargo -Arguments @('test', '--manifest-path', $rustManifest, '--locked') -Label 'Rust locked tests'

    Invoke-Gradle -Arguments @('--offline', ':app:lintRelease', '--no-daemon', '--max-workers=1')
    Write-Host '==> Signed Android Release build and verification'
    & $buildScript
    if (-not $?) { throw 'Build-Release.ps1 failed. Existing working files and build outputs are preserved.' }

    $releaseDir = 'D:\vibecoding\release\Androiddesktop\release'
    # ABI splits: every supported ABI ships its own signed APK plus its reports.
    $abis = @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86')
    $releasedApks = @()
    foreach ($abi in $abis) {
        $apk = Join-Path $releaseDir "Androiddesktop-release-$abi.apk"
        $signatureReport = Join-Path $releaseDir "Androiddesktop-release-$abi-signature.txt"
        $badgingReport = Join-Path $releaseDir "Androiddesktop-release-$abi-badging.txt"
        foreach ($artifact in @($apk, $signatureReport, $badgingReport)) {
            if (-not (Test-Path -LiteralPath $artifact -PathType Leaf) -or (Get-Item -LiteralPath $artifact).Length -eq 0) {
                throw "Expected non-empty Release output is missing: $artifact"
            }
        }
        $signatureText = Get-Content -LiteralPath $signatureReport -Raw
        if ($signatureText -notmatch '(?im)v2 scheme.*true' -or $signatureText -notmatch '(?im)v3 scheme.*true') {
            throw "Release signature report does not confirm APK v2 and v3: $signatureReport"
        }
        $releasedApks += $apk
    }

    if ($BuildOnly) {
        Write-Host "UPLOAD_BUILD_OK branch=$branch apks=$($releasedApks -join ',')"
        exit 0
    }

    $stagedByUpload = $false
    try {
        Invoke-Git -Arguments (@('add', '--') + $Files)
        $stagedByUpload = $true

        $stagedPaths = @(& git -C $root diff --cached --name-only)
        $stageCode = $LASTEXITCODE
        if ($stageCode -ne 0) { throw "Cannot inspect staged paths (exit $stageCode)." }
                $requested = @($Files | ForEach-Object { ($_ -replace '\\', '/').TrimEnd('/') })
        $unexpected = @()
        foreach ($stagedPath in $stagedPaths) {
            $insideSelection = $false
            foreach ($selectedPath in $requested) {
                if ($stagedPath.Equals($selectedPath, [System.StringComparison]::OrdinalIgnoreCase) -or
                    $stagedPath.StartsWith("$selectedPath/", [System.StringComparison]::OrdinalIgnoreCase)) {
                    $insideSelection = $true
                    break
                }
            }
            if (-not $insideSelection) { $unexpected += $stagedPath }
        }
        if ($unexpected.Count -gt 0) {
            throw "Git staged paths outside the explicit -Files list: $($unexpected -join ', ')"
        }

        Invoke-Git -Arguments @('commit', '-m', $CommitMessage)
        $stagedByUpload = $false
    } catch {
        if ($stagedByUpload) {
            & git -C $root reset --quiet -- $Files
            $resetCode = $LASTEXITCODE
            if ($resetCode -ne 0) {
                Write-Warning "Could not unstage upload-selected paths (exit $resetCode); the worktree was left intact."
            } else {
                Write-Host 'UPLOAD_ROLLBACK: selected paths were unstaged; working files were preserved.'
            }
        }
        throw
    }

    try {
        Invoke-Git -Arguments @('push')
    } catch {
        Write-Error "Commit succeeded locally, but push failed. The commit and working files are preserved; retry with git push. $($_.Exception.Message)"
        exit 1
    }

    $fileList = $Files -join ','
    Write-Host ("UPLOAD_OK branch={0} files={1} apks={2}" -f $branch, $fileList, ($releasedApks -join ','))
} catch {
    [Console]::Error.WriteLine("UPLOAD_FAILED: $($_.Exception.Message)")
    exit 1
} finally {
    Pop-Location
}
