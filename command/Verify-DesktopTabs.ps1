param(
    [ValidateSet('127.0.0.1:16416')]
    [string]$Serial = '127.0.0.1:16416',
    [switch]$SkipBuild,
    [string]$TestClass = 'io.github.androiddesktop.BrowserTabTransferTest,io.github.androiddesktop.FileTabTransferTest,io.github.androiddesktop.EmbeddedRenderLifecycleTest',
    [int]$ExpectedTests = 9,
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
if ($TestClass.Contains('EmbeddedRenderLifecycleTest')) {
    Device @('root') | Out-Null
    Device @('wait-for-device') | Out-Null
    $coreUid = ((Device @('shell', 'id', '-u')) -join '').Trim()
    if ($coreUid -ne '0') { throw 'Real display tests require root ADB on the task-owned MuMu 1.' }
}
Device @('install', '-r', '--no-streaming', (Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
Device @('install', '-r', '--no-streaming', (Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
Device @('shell', 'appops', 'set', 'io.github.androiddesktop.dev', 'MANAGE_EXTERNAL_STORAGE', 'allow') | Out-Null
& (Join-Path $PSScriptRoot 'Start-ShellCore.ps1') -Serial $Serial -HostPackage 'io.github.androiddesktop.dev' -OutputDir $OutputDirectory -LocalPort 38389 -Restart
Device @('logcat', '-c') | Out-Null
$classes = $TestClass
$proxySettings = @{}
try {
    if ($TestClass.Contains('BrowserDownloadsTest')) {
        # DownloadManager honors the device proxy even for our loopback HTTP fixture. MuMu 1 can
        # inherit an unavailable proxy; temporarily use direct networking and restore every key.
        foreach ($key in @('global_http_proxy_host', 'global_http_proxy_port', 'http_proxy')) {
            $proxySettings[$key] = ((Device @('shell', 'settings', 'get', 'global', $key)) -join '').Trim()
        }
        Device @('shell', 'settings', 'delete', 'global', 'global_http_proxy_host') | Out-Null
        Device @('shell', 'settings', 'delete', 'global', 'global_http_proxy_port') | Out-Null
        Device @('shell', 'settings', 'put', 'global', 'http_proxy', ':0') | Out-Null
    }
    $run = Device @('shell', 'am', 'instrument', '-w', '-e', 'class', $classes,
        '-e', 'profileUserA', "$ProfileUserA", '-e', 'profileUserB', "$ProfileUserB",
        'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner')
} finally {
    foreach ($key in @('global_http_proxy_host', 'global_http_proxy_port', 'http_proxy')) {
        if (!$proxySettings.ContainsKey($key)) { continue }
        $value = $proxySettings[$key]
        if ($value -eq 'null') {
            Device @('shell', 'settings', 'delete', 'global', $key) | Out-Null
        } else {
            $quoted = "'" + $value.Replace("'", "'\''") + "'"
            Device @('shell', 'settings', 'put', 'global', $key, $quoted) | Out-Null
        }
    }
}
$run | Set-Content -LiteralPath (Join-Path $output 'instrumentation.log') -Encoding utf8
$tags = @('AndroiddesktopBrowserTest:I','AndroiddesktopFileTabsTest:I','AndroiddesktopLifecycleTest:I','AndroiddesktopEmbed:I','AndroiddesktopRender:I','AndroiddesktopEmbedRecovery:I','AndroidRuntime:E','*:S')
$deviceLog = Device (@('logcat', '-d', '-v', 'threadtime', '-s') + $tags)
$deviceLog | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
if (($run -join "`n") -notmatch "OK \($ExpectedTests tests\)") {
    $run | Select-Object -Last 65
    throw "Tabs/lifecycle instrumentation failed; see $output"
}
$images = @()
if ($TestClass.Contains('BrowserTabTransferTest')) { $images += 'browser-live-transfer.png' }
if ($TestClass.Contains('FileTabTransferTest')) { $images += @('files-live-tabs.png','file-tab-drag-middle.png') }
if ($TestClass.Contains('DesktopDockRuntimeTest')) { $images += 'dock-preview-restore-mid.png' }
foreach ($name in $images) {
    Device @('pull', "/sdcard/Android/data/io.github.androiddesktop.dev/files/$name", (Join-Path $output $name)) | Out-Null
}
$deviceLog | Select-String -Pattern 'LIVE_TRANSFER_OK|FILE_TABS_OK|TWO_DISPLAY_OK' | ForEach-Object { $_.Line }
"DESKTOP_TABS_OK serial=$Serial tests=$ExpectedTests evidence=$output"
