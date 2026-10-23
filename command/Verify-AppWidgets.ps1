param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial = '127.0.0.1:16416',
    [string]$ApkPath,
    [string]$TestApkPath,
    [string]$TestClass = 'io.github.androiddesktop.DesktopAppWidgetTest',
    [int]$TimeoutSeconds = 300,
    [string]$OutputDirectory = 'verification/desktop-upgrade/runtime/mumu-1/app-widgets'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$targetPackage = 'io.github.androiddesktop.dev'
$runner = 'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner'
if (!$ApkPath) { $ApkPath = Join-Path $root 'app/build/outputs/apk/debug/app-x86_64-debug.apk' }
if (!$TestApkPath) { $TestApkPath = Join-Path $root 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk' }
foreach ($apk in @($ApkPath, $TestApkPath)) {
    if (!(Test-Path -LiteralPath $apk)) { throw "App widget APK is missing: $apk" }
}
$output = Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
function Device([string[]]$Arguments) {
    $reply = & $adb -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Owned device command failed: $($reply -join ' ')" }
    return @($reply)
}
& $adb connect $Serial | Out-Null
if ((Device @('get-state') | Select-Object -First 1) -ne 'device') { throw "The task-owned device is unavailable: $Serial" }
Device @('install', '-r', '--no-streaming', $ApkPath) | Out-Null
Device @('install', '-r', '--no-streaming', $TestApkPath) | Out-Null
$stdout = Join-Path $output 'instrumentation.log'
$stderr = Join-Path $output 'instrumentation.stderr.log'
$watch = [System.Diagnostics.Stopwatch]::StartNew()
$process = Start-Process -FilePath $adb `
    -ArgumentList @('-s', $Serial, 'shell', 'am', 'instrument', '-w', '-e', 'class', $TestClass, $runner) `
    -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
$timedOut = !$process.WaitForExit($TimeoutSeconds * 1000)
if ($timedOut) {
    Device @('shell', 'am', 'force-stop', $targetPackage) | Out-Null
    if (!$process.WaitForExit(30000)) { $process.Kill() }
    "Instrumentation exceeded $TimeoutSeconds seconds; stopped $targetPackage." |
        Set-Content -LiteralPath (Join-Path $output 'timeout.txt') -Encoding utf8
}
$watch.Stop()
$process.WaitForExit()
$exitCode = $process.ExitCode
$result = Get-Content -LiteralPath $stdout -Raw -Encoding utf8
Device @('logcat', '-d', '-v', 'threadtime', '-s', 'AndroidRuntime:E', 'AppWidgetHost:I', 'AppWidgetService:I', '*:S') |
    Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
$tests = $null
if ($result -match 'OK \((\d+) tests?\)') { $tests = [int]$Matches[1] }
$testSeconds = $null
if ($result -match '(?m)^Time: ([0-9.]+)') { $testSeconds = [double]$Matches[1] }
$status = if (!$timedOut -and $null -ne $tests -and $tests -gt 0 -and $exitCode -eq 0) { 'passed' } else { 'failed' }
$apk = Get-Item -LiteralPath $ApkPath
$testApk = Get-Item -LiteralPath $TestApkPath
$summary = [ordered]@{
    stage = 'desktop-app-widgets-runtime'
    result = $status
    timedOut = $timedOut
    exitCode = $exitCode
    serial = $Serial
    package = $targetPackage
    testClass = $TestClass
    tests = $tests
    wallSeconds = [math]::Round($watch.Elapsed.TotalSeconds, 3)
    testSeconds = $testSeconds
    timeoutSeconds = $TimeoutSeconds
    apk = [ordered]@{ path = $ApkPath; bytes = $apk.Length; modifiedAt = $apk.LastWriteTimeUtc.ToString('o') }
    testApk = [ordered]@{ path = $TestApkPath; bytes = $testApk.Length; modifiedAt = $testApk.LastWriteTimeUtc.ToString('o') }
    evidence = $OutputDirectory
}
$summary | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $output 'appwidget-runtime-summary.json') -Encoding utf8
$result
if ($status -ne 'passed') { throw "App widget instrumentation $status; evidence retained in $output" }
"APP_WIDGETS_OK serial=$Serial tests=$tests testSeconds=$testSeconds wallSeconds=$([math]::Round($watch.Elapsed.TotalSeconds, 3)) evidence=$output"
