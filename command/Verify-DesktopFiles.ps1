param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial='127.0.0.1:16416',
    [switch]$SkipBuild,
    [string]$TestClass='io.github.androiddesktop.DesktopFileDragIntegrationTest,io.github.androiddesktop.DesktopFileItemsTest',
    [int]$ExpectedTests=5,
    [string]$OutputDirectory='verification/desktop-upgrade/runtime/mumu-1/desktop-files'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb='D:/vibecoding/sdk/android/platform-tools/adb.exe'
$python='D:/vibecoding/sdk/python312/python.exe'
$artifacts='D:/vibecoding/release/Androiddesktop/debug/desktop-upgrade'
$output=Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
if(!$SkipBuild){ & (Join-Path $PSScriptRoot 'Build-Debug.ps1') -AndroidTests -LogDirectory (Join-Path $output 'build') }
$emulator=& 'D:/MuMuPlayer/nx_main/MuMuManager.exe' info -v 1 | ConvertFrom-Json
if($emulator.created_timestamp -ne 1791822551030470 -or $emulator.adb_port -ne 16416 -or !$emulator.is_android_started){
    throw 'The task-owned MuMu 1 is unavailable.'
}
function Device([string[]]$Arguments) {
    $reply=& $adb -s $Serial @Arguments 2>&1
    if($LASTEXITCODE -ne 0){throw "Owned emulator command failed: $($reply -join ' ')"}
    return @($reply)
}
& $adb connect $Serial | Out-Null
Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
Device @('shell','run-as','io.github.androiddesktop.dev','mkdir','-p','files/desktop-file-verification') | Out-Null
$run=Device @('shell','am','instrument','-w','-e','class',$TestClass,
    'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner')
$run | Set-Content -LiteralPath (Join-Path $output 'instrumentation.log') -Encoding utf8
$log=Device @('logcat','-d','-v','threadtime','-s','AndroiddesktopDesktopFilesTest:I','AndroiddesktopDesktopFiles:I','AndroiddesktopDesktopItems:I','AndroidRuntime:E','*:S')
$log | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
$archive=Join-Path $output 'desktop-file-verification.tar'
& $adb -s $Serial exec-out run-as io.github.androiddesktop.dev tar -C files -cf - desktop-file-verification > $archive
if($LASTEXITCODE -ne 0){throw 'Could not export desktop file verification artifacts.'}
& $python -c 'import sys,tarfile; tarfile.open(sys.argv[1],encoding="utf-8").extractall(sys.argv[2],filter="data")' $archive $output
if($LASTEXITCODE -ne 0){throw 'UTF-8 verification artifact extraction failed.'}
if(($run -join "`n") -notmatch "OK \($ExpectedTests tests\)") { $run; throw 'Desktop file checks failed.' }
$log | Select-String 'DESKTOP_NATIVE_DRAG_OK|DESKTOP_DURABLE_REFERENCE_OK|DESKTOP_FILE_' | ForEach-Object {$_.Line}
"DESKTOP_FILES_OK serial=$Serial tests=$ExpectedTests evidence=$output"
