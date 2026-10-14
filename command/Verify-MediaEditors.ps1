param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial = '127.0.0.1:16416',
    [switch]$SkipBuild,
    [string]$TestClass = 'io.github.androiddesktop.NativeImageEditorTest,io.github.androiddesktop.NativeVideoEditorTest',
    [int]$ExpectedTests = 9,
    [string]$OutputDirectory = 'verification/desktop-upgrade/runtime/mumu-1/media-editors'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$python = 'D:/vibecoding/sdk/python312/python.exe'
$artifacts = 'D:/vibecoding/release/Androiddesktop/debug/desktop-upgrade'
$output = Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
if (!$SkipBuild) { & (Join-Path $PSScriptRoot 'Build-Debug.ps1') -AndroidTests -LogDirectory (Join-Path $output 'build') }
$emulator = & 'D:/MuMuPlayer/nx_main/MuMuManager.exe' info -v 1 | ConvertFrom-Json
if ($emulator.created_timestamp -ne 1791822551030470 -or $emulator.adb_port -ne 16416 -or !$emulator.is_android_started) {
    throw 'The task-owned MuMu 1 is unavailable.'
}
function Device([string[]]$Arguments) {
    $reply = & $adb -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Owned emulator command failed: $($reply -join ' ')" }
    return @($reply)
}
& $adb connect $Serial | Out-Null
Device @('install', '-r', '--no-streaming', (Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
Device @('install', '-r', '--no-streaming', (Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
Device @('logcat', '-c') | Out-Null
$stdout = Join-Path $output 'instrumentation.log'
$stderr = Join-Path $output 'instrumentation.stderr.log'
$process = Start-Process -FilePath $adb -ArgumentList @('-s', $Serial, 'shell', 'am', 'instrument', '-w',
    '-e', 'class', $TestClass, 'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner') `
    -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
if (!$process.WaitForExit(300000)) {
    Device @('shell', 'am', 'force-stop', 'io.github.androiddesktop.dev') | Out-Null
    $process.WaitForExit()
    'Instrumentation exceeded five minutes; stopped the owned test app.' |
        Set-Content -LiteralPath (Join-Path $output 'timeout.txt') -Encoding utf8
}
$result = Get-Content -LiteralPath $stdout -Raw -Encoding utf8
Device @('logcat', '-d', '-v', 'threadtime', '-s', 'AndroidRuntime:E', 'VideoFrameProcessor:E', 'Transformer:E', '*:S') |
    Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
foreach ($name in @('image-editor-verification', 'video-editor-verification')) {
    if (($name.StartsWith('image') -and $TestClass.Contains('NativeImageEditorTest')) -or
        ($name.StartsWith('video') -and $TestClass.Contains('NativeVideoEditorTest'))) {
        $archive = Join-Path $output "$name.tar"
        & $adb -s $Serial exec-out run-as io.github.androiddesktop.dev tar -C files -cf - $name > $archive
        if ($LASTEXITCODE -ne 0) { throw "Could not export $name artifacts." }
        & $python -c 'import sys,tarfile; tarfile.open(sys.argv[1],encoding="utf-8").extractall(sys.argv[2],filter="data")' $archive $output
        if ($LASTEXITCODE -ne 0) { throw 'UTF-8 editor artifact extraction failed.' }
    }
}
$result
if ($result -notmatch "OK \($ExpectedTests tests?\)") { throw 'Media editor checks failed; evidence retained.' }
"MEDIA_EDITORS_OK serial=$Serial tests=$ExpectedTests evidence=$output"
