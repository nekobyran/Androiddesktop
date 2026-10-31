param(
    [string]$Serial = '127.0.0.1:16448',
    [switch]$SkipBuild,
    [string]$TestClass = 'io.github.androiddesktop.office.SelfOfficeWindowPanelTest',
    [int]$ExpectedTests = 15,
    [string]$OutputDirectory = 'verification/self-office/window'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$artifacts = 'D:/vibecoding/release/Androiddesktop/debug/desktop-upgrade'
$output = Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null

if (!$SkipBuild) {
    & (Join-Path $PSScriptRoot 'Build-Debug.ps1') -AndroidTests -LogDirectory (Join-Path $output 'build')
}

function Device([string[]]$Arguments) {
    $reply = & $adb -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "Owned device command failed: $($reply -join ' ')"
    }
    return @($reply)
}

& $adb connect $Serial | Out-Null
Device @(
    'install', '-r', '--no-streaming',
    (Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')
) | Out-Null
Device @(
    'install', '-r', '--no-streaming',
    (Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')
) | Out-Null

$stdout = Join-Path $output 'instrumentation.log'
$stderr = Join-Path $output 'instrumentation.stderr.log'
$instrumentation = Device @(
    'shell', 'am', 'instrument', '-w',
    '-e', 'class', $TestClass,
    'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner'
)
$instrumentation | Set-Content -LiteralPath $stdout -Encoding utf8
if ($LASTEXITCODE -ne 0) {
    $instrumentation | Select-Object -Last 35
    throw 'Self Office window tests failed.'
}

$joined = $instrumentation -join "`n"
$match = [regex]::Match($joined, 'OK \((\d+) tests?\)')
if (!$match.Success -or $joined -match 'FAILURES!!!') {
    $instrumentation | Select-Object -Last 35
    throw 'Self Office window tests failed.'
}
$tests = [int]$match.Groups[1].Value
if ($ExpectedTests -gt 0 -and $tests -ne $ExpectedTests) {
    throw "Self Office window test count mismatch: expected=$ExpectedTests actual=$tests"
}

$runtime = Device @(
    'logcat', '-d', '-v', 'threadtime', '-s',
    'SelfOfficeWindowPanelTest:I', 'AndroidRuntime:E', '*:S'
)
$runtime | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8

"SELF_OFFICE_WINDOW_OK serial=$Serial tests=$tests evidence=$output"
