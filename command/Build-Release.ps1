param(
    [ValidateRange(1024, 3072)][int]$MaxHeapMiB = 3072,
    [ValidateRange(1, 7)][int]$BuildProcessors = 7,
    # An explicit directory receives the versioned APK names used by the updater.
    [string]$OutputDirectory,
    [string]$LogDirectory,
    [string]$JdkHome = 'H:\vibecoding\sdk\jdk-temurin21',
    [string]$GradleExecutable = 'gradlew.bat',
    [switch]$SignExisting,
    [switch]$WithAndroidTest,
    [switch]$VerifyLint
)

$ErrorActionPreference = 'Stop'

$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
$env:JAVA_HOME = [IO.Path]::GetFullPath($JdkHome, $root)
$env:ANDROID_HOME = 'D:\vibecoding\sdk\android'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
# Isolate this project's Gradle cache to avoid another project's cache journal lock.
$env:GRADLE_USER_HOME = 'D:\vibecoding\sdk\cache\gradle-androiddesktop'
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:ANDROID_HOME\build-tools\36.1.0;$env:Path"

# The user's %TEMP% is not writable for JVM processes on this host; Gradle and AGP
# both call File.createTempFile, so point TEMP/TMP and java.io.tmpdir at a writable dir.
$env:TEMP = 'D:\vibecoding\tmp\gradle-tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force -Path $env:TEMP | Out-Null
$tmpArg = "-Djava.io.tmpdir=$($env:TEMP)"
$env:GRADLE_OPTS = (($env:GRADLE_OPTS, $tmpArg) | Where-Object { $_ }) -join ' '

# JVM processes cannot write under C:\Users\Administrator, where AGP keeps the debug
# keystore and Kotlin keeps its daemon marker files. Relocate both onto D:.
$env:ANDROID_USER_HOME = 'D:\vibecoding\cache\android-home'
New-Item -ItemType Directory -Force -Path (Join-Path $env:ANDROID_USER_HOME '.android') | Out-Null
$env:KOTLIN_COMPILER_EXECUTION_STRATEGY = 'in-process'

# Rust builds its host-side build scripts and proc macros with the MSVC toolchain,
# so cargo needs link.exe from the Visual Studio Build Tools on PATH.
$vcvars = 'D:\vibecoding\sdk\visual-studio-build-tools-vs2022\VC\Auxiliary\Build\vcvars64.bat'
cmd.exe /c "`"$vcvars`" >nul 2>&1 && set" | ForEach-Object {
    if ($_ -match '^([^=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2]) }
}

$versionedOutput = -not [string]::IsNullOrWhiteSpace($OutputDirectory)
$releaseDir = if ($versionedOutput) { [IO.Path]::GetFullPath($OutputDirectory, $root) }
    else { 'D:\vibecoding\release\Androiddesktop\release' }
# Java's APK signer cannot canonicalize CodexMax's Windows extended drive prefix.
if ($releaseDir.StartsWith('\\?\') -and $releaseDir.Substring(4) -match '^[A-Za-z]:\\') {
    $releaseDir = $releaseDir.Substring(4)
}
$artifactDir = if (!$versionedOutput) { Join-Path $root 'artifacts' }
$logDir = if ($LogDirectory) { [IO.Path]::GetFullPath($LogDirectory, $root) }
    else { Join-Path $root 'resource\analysis' }
New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
if ($artifactDir) { New-Item -ItemType Directory -Force -Path $artifactDir | Out-Null }

function Remove-ReleaseCandidate {
    param(
        [string]$Path,
        [string]$AllowedDirectory
    )

    if ([string]::IsNullOrWhiteSpace($Path)) {
        throw 'Refusing to delete an empty release candidate path.'
    }
    if (-not [System.IO.Path]::IsPathFullyQualified($Path)) {
        throw "Refusing to delete a non-fully-qualified release candidate path: $Path"
    }
    if ([string]::IsNullOrWhiteSpace($AllowedDirectory) -or -not [System.IO.Path]::IsPathFullyQualified($AllowedDirectory)) {
        throw "Refusing to delete with an invalid release root: $AllowedDirectory"
    }

    $canonicalPath = [System.IO.Path]::GetFullPath($Path)
    $canonicalReleaseDir = [System.IO.Path]::GetFullPath($AllowedDirectory).TrimEnd(
        [System.IO.Path]::DirectorySeparatorChar,
        [System.IO.Path]::AltDirectorySeparatorChar
    )
    $canonicalParent = [System.IO.Path]::GetDirectoryName($canonicalPath)
    if (-not [string]::Equals($canonicalParent, $canonicalReleaseDir, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to delete release candidate that is not a direct child of the release directory: $Path"
    }

    if (Test-Path -LiteralPath $canonicalPath -PathType Leaf) {
        Remove-Item -LiteralPath $canonicalPath -Force
    }
}

$gradle = [IO.Path]::GetFullPath($GradleExecutable, $root)
if (!(Test-Path -Path $gradle)) { throw "Gradle wrapper missing: $gradle" }

function Invoke-ExternalProcess {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Label,
        [hashtable]$Environment = @{},
        [string]$LogPrefix
    )

    $joinedArgs = ($Arguments | ForEach-Object {
        if ($_ -match '\s') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
    }) -join ' '

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    if ($FilePath.EndsWith('.bat', [System.StringComparison]::OrdinalIgnoreCase) -or
        $FilePath.EndsWith('.cmd', [System.StringComparison]::OrdinalIgnoreCase)) {
        $psi.FileName = 'cmd.exe'
        $psi.Arguments = '/d /s /c ""' + $FilePath + '" ' + $joinedArgs + '"'
    } else {
        $psi.FileName = $FilePath
        $psi.Arguments = $joinedArgs
    }
    $psi.WorkingDirectory = $root
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.Environment['JAVA_HOME'] = $env:JAVA_HOME
    $psi.Environment['ANDROID_HOME'] = $env:ANDROID_HOME
    $psi.Environment['ANDROID_SDK_ROOT'] = $env:ANDROID_SDK_ROOT
    $psi.Environment['GRADLE_USER_HOME'] = $env:GRADLE_USER_HOME
    $psi.Environment['Path'] = $env:Path
    foreach ($entry in $Environment.GetEnumerator()) { $psi.Environment[$entry.Key] = $entry.Value }

    $availableCores = (Get-Counter -Counter '\Processor(*)\% Processor Time' -MaxSamples 1).CounterSamples |
        Where-Object InstanceName -ne '_total' | Sort-Object CookedValue | Select-Object -First $BuildProcessors
    $processorMask = [long]0
    foreach ($core in $availableCores) { $processorMask = $processorMask -bor ([long]1 -shl [int]$core.InstanceName) }
    $hostProcess = [System.Diagnostics.Process]::GetCurrentProcess()
    $hostProcess.PriorityClass = [System.Diagnostics.ProcessPriorityClass]::BelowNormal
    $hostProcess.ProcessorAffinity = [IntPtr]$processorMask
    $process = [System.Diagnostics.Process]::Start($psi)
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    if ($LogPrefix) {
        $stdout | Set-Content -Encoding utf8 -LiteralPath "$LogPrefix.stdout.log"
        $stderr | Set-Content -Encoding utf8 -LiteralPath "$LogPrefix.stderr.log"
    }
    if ($process.ExitCode -ne 0) {
        $tail = (($stderr + "`n" + $stdout) -split "`r?`n" | Select-Object -Last 16) -join "`n"
        throw "$Label failed with exit code $($process.ExitCode).`n$tail"
    }
    [pscustomobject]@{
        ExitCode = $process.ExitCode
        Stdout = $stdout
        Stderr = $stderr
    }
}

$releaseMutex = [System.Threading.Mutex]::new($false, 'Global\Androiddesktop.ReleaseBuild')
$releaseLockAcquired = $false
try {
    try {
        $releaseLockAcquired = $releaseMutex.WaitOne([TimeSpan]::FromMinutes(45))
    } catch [System.Threading.AbandonedMutexException] {
        $releaseLockAcquired = $true
    }
    if (-not $releaseLockAcquired) { throw 'Timed out waiting for another Androiddesktop release build to finish.' }

    if (!$SignExisting) {
        $gradleJvmArgs = "-Dorg.gradle.jvmargs=-Xmx$($MaxHeapMiB)m -XX:ActiveProcessorCount=$BuildProcessors -Dfile.encoding=UTF-8 -Djava.io.tmpdir=D:/vibecoding/tmp/gradle-tmp"
        $gradleArgs = @('--offline', '-p', $root, "--max-workers=$BuildProcessors", '--no-daemon', "-Dorg.gradle.java.home=$env:JAVA_HOME", $gradleJvmArgs, '-Pkotlin.compiler.execution.strategy=in-process', ':app:assembleRelease', '--stacktrace')
        if ($VerifyLint) { $gradleArgs += ':app:lintRelease' }
        if ($WithAndroidTest) { $gradleArgs += ':app:assembleReleaseAndroidTest' }
        Invoke-ExternalProcess -FilePath $gradle -Arguments $gradleArgs -Label 'Gradle release build' -LogPrefix (Join-Path $logDir 'gradle-release') | Out-Null
    }

# ABI splits: AGP emits one unsigned APK per ABI (app-<abi>-release-unsigned.apk).
$unsignedDir = Join-Path $root 'app\build\outputs\apk\release'
$unsignedSplits = @(Get-ChildItem -Path $unsignedDir -Filter 'app-*-release-unsigned.apk' -File -ErrorAction SilentlyContinue | Sort-Object -Property Name)
if ($unsignedSplits.Count -eq 0) {
    $universalUnsigned = Join-Path $unsignedDir 'app-release-unsigned.apk'
    if (!(Test-Path -Path $universalUnsigned)) { throw "Unsigned release APK missing under: $unsignedDir" }
    $unsignedSplits = @(Get-Item -Path $universalUnsigned)
}
& (Join-Path $PSScriptRoot 'Test-NoLibreOfficeApk.ps1') -ApkPath @($unsignedSplits.FullName)

$zipalign = Join-Path $env:ANDROID_HOME 'build-tools\36.1.0\zipalign.exe'
$apksigner = Join-Path $env:ANDROID_HOME 'build-tools\36.1.0\apksigner.bat'
$aapt = Join-Path $env:ANDROID_HOME 'build-tools\36.1.0\aapt.exe'
foreach ($tool in @($zipalign, $apksigner, $aapt)) {
    if (!(Test-Path -Path $tool)) { throw "Required Android build tool missing: $tool" }
}

function Wait-ForReadableFile([string]$path, [int]$timeoutSeconds = 30) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    do {
        if (Test-Path -Path $path) {
            try {
                $stream = [System.IO.File]::Open($path, 'Open', 'Read', 'Read')
                try {
                    if ($stream.Length -gt 0) { return }
                } finally {
                    $stream.Dispose()
                }
            } catch [System.IO.IOException] {
                # Another process may still be finalizing the APK.
            }
        }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    throw "Release artifact did not become readable within $timeoutSeconds seconds: $path"
}


. (Join-Path $PSScriptRoot 'Get-AndroidReleaseSigning.ps1')
$signing = Get-AndroidReleaseSigning -ProjectRoot $root

$candidates = @()
$apkMetadata = if ($versionedOutput) {
    Get-Content -Raw -LiteralPath (Join-Path $unsignedDir 'output-metadata.json') | ConvertFrom-Json
}
foreach ($split in $unsignedSplits) {
    $abi = 'universal'
    $match = [regex]::Match($split.BaseName, '^app-(.+)-release-unsigned$')
    if ($match.Success) { $abi = $match.Groups[1].Value }
    $stem = if ($versionedOutput) {
        $entry = $apkMetadata.elements | Where-Object outputFile -eq $split.Name
        if (!$entry.versionName -or !$entry.versionCode) {
            throw "Release metadata missing version for $($split.Name)."
        }
        "Androiddesktop-$($entry.versionName)-vc$($entry.versionCode)-$abi"
    } else { "Androiddesktop-release-$abi" }
    $candidates += [pscustomobject]@{
        Abi       = $abi
        Stem      = $stem
        Unsigned  = $split.FullName
        Aligned   = Join-Path $releaseDir "Androiddesktop-release-$abi-candidate-aligned.apk"
        Signed    = Join-Path $releaseDir "Androiddesktop-release-$abi-candidate.apk"
        Signature = Join-Path $releaseDir "Androiddesktop-release-$abi-candidate-signature.txt"
        Badging   = Join-Path $releaseDir "Androiddesktop-release-$abi-candidate-badging.txt"
    }
}
foreach ($candidate in $candidates) {
    foreach ($path in @($candidate.Aligned, $candidate.Signed, $candidate.Signature, $candidate.Badging)) {
        Remove-ReleaseCandidate -Path $path -AllowedDirectory $releaseDir
    }
}


try {
    foreach ($candidate in $candidates) {
        Invoke-ExternalProcess -FilePath $zipalign -Arguments @('-p', '-f', '4', $candidate.Unsigned, $candidate.Aligned) -Label "zipalign $($candidate.Abi)" | Out-Null

        Invoke-ExternalProcess -FilePath $apksigner -Arguments @(
            'sign', '--ks', $signing.Keystore, '--ks-key-alias', $signing.Alias,
            '--ks-pass', 'env:ANDROIDDESKTOP_SIGN_STORE_PASSWORD',
            '--key-pass', 'env:ANDROIDDESKTOP_SIGN_KEY_PASSWORD',
            '--out', $candidate.Signed, $candidate.Aligned
        ) -Label "apksigner sign $($candidate.Abi)" -Environment @{
            ANDROIDDESKTOP_SIGN_STORE_PASSWORD = $signing.StorePassword
            ANDROIDDESKTOP_SIGN_KEY_PASSWORD = $signing.KeyPassword
        } | Out-Null
        Wait-ForReadableFile -path $candidate.Signed -timeoutSeconds 30

        $verifyResult = Invoke-ExternalProcess -FilePath $apksigner -Arguments @('verify', '--verbose', $candidate.Signed) -Label "apksigner verify $($candidate.Abi)"
        if ($verifyResult.Stdout -notmatch '(?im)v2 scheme.*true' -or $verifyResult.Stdout -notmatch '(?im)v3 scheme.*true') {
            throw "APK signing verification did not confirm v2 and v3 for $($candidate.Abi)."
        }
        $verifyResult.Stdout.TrimEnd("`r", "`n") | Set-Content -Encoding utf8 -Path $candidate.Signature

        $badgingResult = Invoke-ExternalProcess -FilePath $aapt -Arguments @('dump', 'badging', $candidate.Signed) -Label "aapt badging $($candidate.Abi)"
        $badgingResult.Stdout.TrimEnd("`r", "`n") | Set-Content -Encoding utf8 -Path $candidate.Badging
    }

    # Publish only after every split is signed, verified and inspected.
    # Until this point the previously stable release files remain untouched.
    $published = @()
    foreach ($candidate in $candidates) {
        $finalApk = Join-Path $releaseDir "$($candidate.Stem).apk"
        $finalSignature = Join-Path $releaseDir "$($candidate.Stem)-signature.txt"
        $finalBadging = Join-Path $releaseDir "$($candidate.Stem)-badging.txt"
        Copy-Item -Path $candidate.Signed -Destination $finalApk -Force
        Copy-Item -Path $candidate.Signature -Destination $finalSignature -Force
        Copy-Item -Path $candidate.Badging -Destination $finalBadging -Force

        if ($artifactDir) {
            Copy-Item -LiteralPath $finalApk,$finalSignature,$finalBadging -Destination $artifactDir -Force
        }
        $published += "$($candidate.Abi)=$((Get-Item -Path $finalApk).Length)"
    }

    if ($WithAndroidTest) {
        & (Join-Path $PSScriptRoot 'Sign-ReleaseAndroidTest.ps1') -JdkHome $env:JAVA_HOME -OutputDirectory (Join-Path $logDir 'androidTest')
    }
    "RELEASE_OK splits=$($candidates.Count) [$(($published -join ' '))] signerSource=$($signing.Source) outputDir=$releaseDir"
} finally {
    foreach ($candidate in $candidates) {
        foreach ($path in @($candidate.Aligned, $candidate.Signed, $candidate.Signature, $candidate.Badging)) {
            Remove-ReleaseCandidate -Path $path -AllowedDirectory $releaseDir
        }
    }
}
} finally {
    if ($releaseLockAcquired) { $releaseMutex.ReleaseMutex() }
    $releaseMutex.Dispose()
}
