param(
    [switch]$NoOffline,
    [switch]$AndroidTests,
    [switch]$CompileOnly,
    [string]$OutputDirectory = 'D:\vibecoding\release\Androiddesktop\debug\desktop-upgrade',
    [string]$LogDirectory = '',
    [ValidateRange(1024, 3072)][int]$MaxHeapMiB = 3072,
    [ValidateRange(1, 7)][int]$BuildProcessors = 7
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
# H:\vibecoding\sdk\jdk 是 JetBrains Runtime：它报 File.canWrite()=false（任何路径都会），
# Gradle 的 DefaultSettingsLoader.validate 据此判定工程目录不可写而直接失败，必须用 Temurin。
$env:JAVA_HOME = 'H:\vibecoding\sdk\jdk-temurin21'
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

$logDir = if ($LogDirectory) { $LogDirectory } else { Join-Path $root 'verification\desktop-upgrade\build' }
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Resolve-GradleCommand {
    $wrapper = Join-Path $root 'gradlew.bat'
    if (Test-Path -LiteralPath $wrapper) { return $wrapper }
    throw 'Current project Gradle wrapper is missing.'
}

function Invoke-GradleBuild {
    param(
        [string]$GradleCommand,
        [string[]]$Arguments,
        [string]$LogName
    )

    $stdoutPath = Join-Path $logDir "$LogName.stdout.log"
    $stderrPath = Join-Path $logDir "$LogName.stderr.log"
    $joinedArgs = ($Arguments | ForEach-Object {
        if ($_ -match '\s') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
    }) -join ' '

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    if ($GradleCommand.EndsWith('.bat', [System.StringComparison]::OrdinalIgnoreCase) -or $GradleCommand.EndsWith('.cmd', [System.StringComparison]::OrdinalIgnoreCase)) {
        $psi.FileName = 'cmd.exe'
        $psi.Arguments = '/d /s /c ""' + $GradleCommand + '" ' + $joinedArgs + '"'
    } else {
        $psi.FileName = $GradleCommand
        $psi.Arguments = $joinedArgs
    }
    $psi.WorkingDirectory = $root
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.Environment['JAVA_HOME'] = $env:JAVA_HOME
    $psi.Environment['ANDROID_HOME'] = $env:ANDROID_HOME
    $psi.Environment['ANDROID_SDK_ROOT'] = $env:ANDROID_SDK_ROOT
    $psi.Environment['Path'] = $env:Path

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
    $stdout | Set-Content -Encoding utf8 -Path $stdoutPath
    $stderr | Set-Content -Encoding utf8 -Path $stderrPath
    Write-Host "GRADLE_LOG stdout=$stdoutPath stderr=$stderrPath exit=$($process.ExitCode)"
    return [int]$process.ExitCode
}

$gradle = Resolve-GradleCommand
"GRADLE_COMMAND=$gradle"
$baseArgs = @('-p', $root, "--max-workers=$BuildProcessors", '--no-daemon', "-Dorg.gradle.jvmargs=-Xmx$($MaxHeapMiB)m -XX:ActiveProcessorCount=$BuildProcessors -Dfile.encoding=UTF-8 -Djava.io.tmpdir=D:/vibecoding/tmp/gradle-tmp", '-Pkotlin.compiler.execution.strategy=in-process', '--stacktrace')
if ($CompileOnly) { $baseArgs += ':app:compileDebugKotlin' }
else { $baseArgs += ':app:assembleDebug' }
if ($AndroidTests) {
    $baseArgs += '-PandroiddesktopTestBuildType=debug'
    if ($CompileOnly) { $baseArgs += ':app:compileDebugAndroidTestKotlin' }
    else { $baseArgs += @(':app:assembleDebugAndroidTest', ':app:testDebugUnitTest', ':app:lintDebug') }
}
$exitCode = 1
if (!$NoOffline) {
    $exitCode = Invoke-GradleBuild -GradleCommand $gradle -Arguments (@('--offline') + $baseArgs) -LogName 'gradle-debug-offline'
    if ($exitCode -ne 0) {
        $offlineOutput = (Get-Content -LiteralPath (Join-Path $logDir 'gradle-debug-offline.stdout.log') -Raw) +
            (Get-Content -LiteralPath (Join-Path $logDir 'gradle-debug-offline.stderr.log') -Raw)
        if ($offlineOutput -notmatch 'No cached version.*offline mode|not available for offline mode') {
            throw "Gradle source/build verification failed with exit code $exitCode; see $logDir"
        }
        Write-Warning 'Offline Gradle build failed; retrying without --offline.'
        $exitCode = Invoke-GradleBuild -GradleCommand $gradle -Arguments $baseArgs -LogName 'gradle-debug-online'
    }
} else {
    $exitCode = Invoke-GradleBuild -GradleCommand $gradle -Arguments $baseArgs -LogName 'gradle-debug-online'
}
if ($exitCode -ne 0) { throw "Gradle build failed with exit code $exitCode" }
if ($CompileOnly) {
    "COMPILE_DEBUG_OK androidTests=$($AndroidTests.IsPresent) logs=$logDir"
    exit 0
}

$metadataPath = Join-Path $root 'app\build\outputs\apk\debug\output-metadata.json'
$metadata = Get-Content -LiteralPath $metadataPath -Raw | ConvertFrom-Json
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
foreach ($abi in @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86')) {
    $element = $metadata.elements | Where-Object { $_.filters.value -contains $abi } | Select-Object -First 1
    if (!$element) { throw "Debug APK metadata missing ABI: $abi" }
    $apk = Join-Path (Split-Path -Parent $metadataPath) $element.outputFile
    if (!(Test-Path -LiteralPath $apk)) { throw "Debug APK missing: $apk" }
    & (Join-Path $PSScriptRoot 'Test-NoLibreOfficeApk.ps1') -ApkPath $apk
    $dest = Join-Path $OutputDirectory "Androiddesktop-debug-$abi.apk"
    Copy-Item -LiteralPath $apk -Destination $dest -Force
    "BUILD_OK abi=$abi version=$($element.versionName) path=$dest bytes=$((Get-Item -LiteralPath $dest).Length)"
}
if ($AndroidTests) {
    $testApk = Join-Path $root 'app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'
    $testDest = Join-Path $OutputDirectory 'Androiddesktop-debug-androidTest.apk'
    Copy-Item -LiteralPath $testApk -Destination $testDest -Force
    "TEST_BUILD_OK target=debug path=$testDest bytes=$((Get-Item -LiteralPath $testDest).Length)"
}
