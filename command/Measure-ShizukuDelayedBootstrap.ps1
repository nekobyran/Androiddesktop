param(
    [string]$Package = 'io.github.androiddesktop',
    [ValidateRange(8, 30)][int]$DelaySeconds = 9,
    [string]$OutputDirectory = 'verification/shizuku-timeout/release-delayed'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$serial = '127.0.0.1:16448'
$vm = & D:/MuMuPlayer/nx_main/MuMuManager.exe info -v 2 | ConvertFrom-Json
if ($vm.created_timestamp -ne 1792820406245259 -or $vm.adb_port -ne 16448) {
    throw 'The dedicated Shizuku QA device identity changed.'
}
if ($Package -notin @('io.github.androiddesktop', 'io.github.androiddesktop.dev')) { throw 'Unexpected QA package.' }
$out = Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $out | Out-Null
& $adb -P 5047 connect $serial | Out-Null
$processRows = @(& $adb -P 5047 -s $serial shell ps -A -o USER,PID,NAME)
$pattern = '^shell\s+(\d+)\s+' + [regex]::Escape("${Package}:desktop_core") + '$'
$serviceRows = @($processRows | Where-Object { $_ -match $pattern })
if ($serviceRows.Count -ne 1) { throw 'Start and authorize the app through shell Shizuku before this delay test.' }
$serviceRows[0] -match $pattern | Out-Null
$coreProcessId = [int]$Matches[1]
$tags = @('AndroiddesktopCoreRecovery:I', 'AndroiddesktopCoreAutostart:I', 'AndroiddesktopRoute:I', 'AndroiddesktopShizuku:I', 'AndroidRuntime:E')
& $adb -P 5047 -s $serial shell am force-stop $Package
& $adb -P 5047 -s $serial logcat -c
& $adb -P 5047 -s $serial shell kill -STOP $coreProcessId
$started = [Diagnostics.Stopwatch]::StartNew()
try {
    & $adb -P 5047 -s $serial shell am start -n "$Package/io.github.androiddesktop.MainActivity" `
        --es androiddesktop_debug_window_route VirtualDisplayWorkspace `
        --es androiddesktop_debug_window_target com.android.settings
    if ($Package -eq 'io.github.androiddesktop') {
        & $adb -P 5047 -s $serial shell uiautomator dump /sdcard/shizuku-qa.xml | Out-Null
        $treePath = Join-Path $out 'desktop.xml'
        & $adb -P 5047 -s $serial pull /sdcard/shizuku-qa.xml $treePath | Out-Null
        [xml]$tree = Get-Content -LiteralPath $treePath
        # The built-in Settings shortcut is first; the Android Settings app is the last
        # desktop shortcut with this accessible name on the dedicated QA image.
        $shortcut = @($tree.SelectNodes('//node') | Where-Object { $_.'content-desc' -eq '设置' })[-1]
        if (!$shortcut -or $shortcut.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            throw 'The Android Settings desktop shortcut is not visible.'
        }
        $touchX = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
        $touchY = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
        & $adb -P 5047 -s $serial shell input -d 0 swipe $touchX $touchY $touchX $touchY 120
    }
    Start-Sleep -Seconds $DelaySeconds
    $pending = @(& $adb -P 5047 -s $serial logcat -d -v threadtime -s @tags)
    $pending | Set-Content (Join-Path $out 'pending.log') -Encoding utf8
    & $adb -P 5047 -s $serial shell screencap -p /sdcard/shizuku-qa.png
    & $adb -P 5047 -s $serial pull /sdcard/shizuku-qa.png (Join-Path $out 'pending.png') | Out-Null
} finally {
    & $adb -P 5047 -s $serial shell kill -CONT $coreProcessId
}
$suspendedMs = $started.ElapsedMilliseconds
$deadline = [DateTime]::UtcNow.AddSeconds(20)
do {
    $events = @(& $adb -P 5047 -s $serial logcat -d -v threadtime -s @tags)
    $ready = @($events | Select-String 'lifecycle reason=core-ready|coreStarted=true').Count -gt 0
    $firstFrame = @($events | Select-String 'target=com.android.settings.*launched=true').Count -gt 0
    if ($ready -and $firstFrame) { break }
    Start-Sleep -Milliseconds 300
} while ([DateTime]::UtcNow -lt $deadline)
$events | Set-Content (Join-Path $out 'settled.log') -Encoding utf8
$sameProcess = @(& $adb -P 5047 -s $serial shell ps -A -o USER,PID,NAME | Where-Object { $_ -match $pattern -and [int]$Matches[1] -eq $coreProcessId }).Count -eq 1
$result = [ordered]@{
    package = $Package
    serial = $serial
    coreProcessId = $coreProcessId
    suspendedMs = $suspendedMs
    sameUserServiceSurvived = $sameProcess
    readyAfterResume = $ready
    firstFrameAfterResume = $firstFrame
    wirelessStarted = @($events | Select-String 'backend=wireless-adb').Count -gt 0
    fatalException = @($events | Select-String 'FATAL EXCEPTION').Count -gt 0
    pendingWindowStayedNonterminal = @($pending | Select-String 'terminal=false message=CORE 启动仍在继续').Count -gt 0
    validationScope = 'Existing authorized UserService observation delay; this does not simulate the permission dialog itself'
}
$result | ConvertTo-Json | Set-Content (Join-Path $out 'summary.json') -Encoding utf8
$result | ConvertTo-Json
if (!$sameProcess -or !$ready -or !$firstFrame -or !$result.pendingWindowStayedNonterminal -or $result.wirelessStarted -or $result.fatalException) { throw 'Delayed Shizuku startup did not satisfy its runtime contract.' }
