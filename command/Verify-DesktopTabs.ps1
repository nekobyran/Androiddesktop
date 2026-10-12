param(
    [ValidateSet('127.0.0.1:16416')]
    [string]$Serial = '127.0.0.1:16416',
    [switch]$SkipBuild,
    [int]$ProfileUserA = 12,
    [int]$ProfileUserB = 13,
    [string]$OutputDirectory = 'verification/desktop-upgrade/runtime/mumu-1/tabs-lifecycle'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$artifacts = 'D:/vibecoding/release/Androiddesktop/debug/desktop-upgrade'
$output = Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
if (!$SkipBuild) {
    & (Join-Path $PSScriptRoot 'Build-Debug.ps1') -AndroidTests -LogDirectory (Join-Path $output 'build')
    if ($LASTEXITCODE -ne 0) { throw 'Tabs verification build failed.' }
}
function Device([string[]]$Arguments) {
    $reply = & $adb -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Selected emulator command failed: $($reply -join ' ')" }
    return @($reply)
}
Device @('install', '-r', '--no-streaming', (Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
Device @('install', '-r', '--no-streaming', (Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
Device @('shell', 'appops', 'set', 'io.github.androiddesktop.dev', 'MANAGE_EXTERNAL_STORAGE', 'allow') | Out-Null
& (Join-Path $PSScriptRoot 'Start-ShellCore.ps1') -Serial $Serial -HostPackage 'io.github.androiddesktop.dev' -OutputDir $OutputDirectory -LocalPort 38389 -Restart
Device @('logcat', '-c') | Out-Null
$classes = @('io.github.androiddesktop.BrowserTabTransferTest', 'io.github.androiddesktop.FileTabTransferTest', 'io.github.androiddesktop.EmbeddedRenderLifecycleTest') -join ','
$run = Device @('shell', 'am', 'instrument', '-w', '-e', 'class', $classes,
    '-e', 'profileUserA', "$ProfileUserA", '-e', 'profileUserB', "$ProfileUserB",
    'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner')
$run | Set-Content -LiteralPath (Join-Path $output 'instrumentation.log') -Encoding utf8
$tags = @('AndroiddesktopBrowserTest:I','AndroiddesktopFileTabsTest:I','AndroiddesktopLifecycleTest:I','AndroiddesktopEmbed:I','AndroiddesktopRender:I','AndroiddesktopEmbedRecovery:I','AndroidRuntime:E','*:S')
$deviceLog = Device (@('logcat', '-d', '-v', 'threadtime', '-s') + $tags)
$deviceLog | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
if (($run -join "`n") -notmatch 'OK \(4 tests\)') {
    $run | Select-Object -Last 65
    throw "Tabs/lifecycle instrumentation failed; see $output"
}
foreach ($name in @('browser-live-transfer.png', 'files-live-tabs.png')) {
    Device @('pull', "/sdcard/Android/data/io.github.androiddesktop.dev/files/$name", (Join-Path $output $name)) | Out-Null
}
$deviceLog | Select-String -Pattern 'LIVE_TRANSFER_OK|FILE_TABS_OK|TWO_DISPLAY_OK' | ForEach-Object { $_.Line }
"DESKTOP_TABS_OK serial=$Serial tests=4 evidence=$output"
