$ErrorActionPreference = 'Stop'

$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
$env:JAVA_HOME = 'D:\vibecoding\sdk\jdk-temurin21'
$env:ANDROID_HOME = 'D:\vibecoding\sdk\android'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = 'D:\vibecoding\sdk\cache\gradle'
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

$releaseDir = 'D:\vibecoding\release\Androiddesktop\release'
$artifactDir = Join-Path $root 'artifacts'
New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
New-Item -ItemType Directory -Force -Path $artifactDir | Out-Null

$gradle = Join-Path $root 'gradlew.bat'
if (!(Test-Path -Path $gradle)) { throw "Gradle wrapper missing: $gradle" }

function Invoke-ExternalProcess {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Label
    )

    $joinedArgs = ($Arguments | ForEach-Object {
        if ($_ -match '\s') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
    }) -join ' '

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    if ($FilePath.EndsWith('.bat', [System.StringComparison]::OrdinalIgnoreCase) -or
        $FilePath.EndsWith('.cmd', [System.StringComparison]::OrdinalIgnoreCase)) {
        $psi.FileName = 'cmd.exe'
        $psi.Arguments = "/d /c `"$FilePath`" $joinedArgs"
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

        $process = [System.Diagnostics.Process]::Start($psi)
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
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
        $releaseLockAcquired = $releaseMutex.WaitOne([TimeSpan]::FromMinutes(5))
    } catch [System.Threading.AbandonedMutexException] {
        $releaseLockAcquired = $true
    }
    if (-not $releaseLockAcquired) { throw 'Timed out waiting for another Androiddesktop release build to finish.' }

        $gradleResult = Invoke-ExternalProcess -FilePath $gradle -Arguments @('--offline', ':app:assembleRelease', '--stacktrace') -Label 'Gradle assembleRelease'
    $gradleResult.Stdout | Set-Content -Encoding utf8 -Path (Join-Path $root 'resource\analysis\gradle-release.stdout.log')
    $gradleResult.Stderr | Set-Content -Encoding utf8 -Path (Join-Path $root 'resource\analysis\gradle-release.stderr.log')

$unsigned = Join-Path $root 'app\build\outputs\apk\release\app-release-unsigned.apk'
if (!(Test-Path -Path $unsigned)) { throw "Unsigned release APK missing: $unsigned" }

$zipalign = Join-Path $env:ANDROID_HOME 'build-tools\36.1.0\zipalign.exe'
$apksigner = Join-Path $env:ANDROID_HOME 'build-tools\36.1.0\apksigner.bat'
$aapt = Join-Path $env:ANDROID_HOME 'build-tools\36.1.0\aapt.exe'
foreach ($tool in @($zipalign, $apksigner, $aapt)) {
    if (!(Test-Path -Path $tool)) { throw "Required Android build tool missing: $tool" }
}

function Read-LocalProperties([string]$path) {
    $map = @{}
    foreach ($line in Get-Content -Path $path -Encoding utf8) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0 -or $trimmed.StartsWith('#')) { continue }
        $index = $trimmed.IndexOf('=')
        if ($index -le 0) { continue }
        $map[$trimmed.Substring(0, $index).Trim()] = $trimmed.Substring($index + 1).Trim()
    }
    return $map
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


$ks = $env:ANDROIDDESKTOP_KEYSTORE
$ksAlias = $env:ANDROIDDESKTOP_KEY_ALIAS
$ksPass = $env:ANDROIDDESKTOP_KEYSTORE_PASS
$keyPass = $env:ANDROIDDESKTOP_KEY_PASS
$usingEnv = -not [string]::IsNullOrWhiteSpace($ks) -and -not [string]::IsNullOrWhiteSpace($ksAlias) -and -not [string]::IsNullOrWhiteSpace($ksPass)

if ($usingEnv) {
    if ([string]::IsNullOrWhiteSpace($keyPass)) { $keyPass = $ksPass }
} else {
    $propertiesPath = Join-Path $root 'app\signing\release.local.properties'
    if (!(Test-Path -Path $propertiesPath)) {
        throw "Stable release signing is not initialized. Run .\command\Initialize-ReleaseSigning.ps1 once, back up the generated key/config securely, then rerun this build."
    }
    $properties = Read-LocalProperties $propertiesPath
    foreach ($required in @('keystore', 'alias', 'storePassword', 'keyPassword')) {
        if (!$properties.ContainsKey($required) -or [string]::IsNullOrWhiteSpace($properties[$required])) {
            throw "Missing '$required' in $propertiesPath"
        }
    }
    $ks = $properties['keystore']
    if (![System.IO.Path]::IsPathRooted($ks)) { $ks = Join-Path $root $ks }
    $ksAlias = $properties['alias']
    $ksPass = $properties['storePassword']
    $keyPass = $properties['keyPassword']
}

if (!(Test-Path -Path $ks)) { throw "Release keystore missing: $ks. Refusing to generate a replacement key." }

$aligned = Join-Path $releaseDir 'Androiddesktop-release-candidate-aligned.apk'
$candidateSigned = Join-Path $releaseDir 'Androiddesktop-release-candidate.apk'
$candidateSignatureReport = Join-Path $releaseDir 'Androiddesktop-release-candidate-signature.txt'
$candidateBadgingReport = Join-Path $releaseDir 'Androiddesktop-release-candidate-badging.txt'
$signed = Join-Path $releaseDir 'Androiddesktop-release.apk'
$signatureReport = Join-Path $releaseDir 'Androiddesktop-release-signature.txt'
$badgingReport = Join-Path $releaseDir 'Androiddesktop-release-badging.txt'
foreach ($path in @($aligned, $candidateSigned, $candidateSignatureReport, $candidateBadgingReport)) {
    if (Test-Path -Path $path) { Remove-Item -Path $path -Force }
}


try {
    Invoke-ExternalProcess -FilePath $zipalign -Arguments @('-p', '-f', '4', $unsigned, $aligned) -Label 'zipalign' | Out-Null

    Invoke-ExternalProcess -FilePath $apksigner -Arguments @(
        'sign', '--ks', $ks, '--ks-key-alias', $ksAlias,
        '--ks-pass', "pass:$ksPass", '--key-pass', "pass:$keyPass",
                '--out', $candidateSigned, $aligned
    ) -Label 'apksigner sign' | Out-Null
        Wait-ForReadableFile -path $candidateSigned -timeoutSeconds 30

                $verifyResult = Invoke-ExternalProcess -FilePath $apksigner -Arguments @('verify', '--verbose', $candidateSigned) -Label 'apksigner verify'

                $verifyResult.Stdout.TrimEnd("`r", "`n") | Set-Content -Encoding utf8 -Path $candidateSignatureReport

        $badgingResult = Invoke-ExternalProcess -FilePath $aapt -Arguments @('dump', 'badging', $candidateSigned) -Label 'aapt badging'
        $badgingResult.Stdout.TrimEnd("`r", "`n") | Set-Content -Encoding utf8 -Path $candidateBadgingReport


    

        # Publish only after the candidate is fully signed, verified, and inspected.
    # Until this point the previously stable release files remain untouched.
    Copy-Item -Path $candidateSigned -Destination $signed -Force
    Copy-Item -Path $candidateSignatureReport -Destination $signatureReport -Force
    Copy-Item -Path $candidateBadgingReport -Destination $badgingReport -Force

    Copy-Item -Path $signed -Destination (Join-Path $artifactDir 'Androiddesktop-release.apk') -Force
    Copy-Item -Path $signatureReport -Destination (Join-Path $artifactDir 'Androiddesktop-release-signature.txt') -Force
    Copy-Item -Path $badgingReport -Destination (Join-Path $artifactDir 'Androiddesktop-release-badging.txt') -Force

    "RELEASE_OK path=$signed bytes=$((Get-Item -Path $signed).Length) signerSource=$(if($usingEnv){'environment'}else{'app/signing/release.local.properties'}) artifactDir=$artifactDir"
} finally {
        foreach ($path in @($aligned, $candidateSigned, $candidateSignatureReport, $candidateBadgingReport)) {
        if (Test-Path -Path $path) { Remove-Item -Path $path -Force }
    }
}
} finally {
    if ($releaseLockAcquired) { $releaseMutex.ReleaseMutex() }
    $releaseMutex.Dispose()
}
