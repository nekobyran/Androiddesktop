param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial='127.0.0.1:16416',
    [switch]$SkipBuild,
    [string]$OutputDirectory='verification/desktop-upgrade/runtime/mumu-1/office-native'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb='D:/vibecoding/sdk/android/platform-tools/adb.exe'
$artifacts='D:/vibecoding/release/Androiddesktop/debug/desktop-upgrade'
$output=Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
if(!$SkipBuild){ & (Join-Path $PSScriptRoot 'Build-Debug.ps1') -AndroidTests -LogDirectory (Join-Path $output 'build') }
function Device([string[]]$Arguments) {
    $reply=& $adb -s $Serial @Arguments 2>&1
    if($LASTEXITCODE -ne 0){throw "Owned emulator command failed: $($reply -join ' ')"}
    return @($reply)
}
Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
Device @('logcat','-c') | Out-Null
$result=Device @('shell','am','instrument','-w','-e','class','io.github.androiddesktop.OfficeEngineTest','io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner')
$result | Set-Content -LiteralPath (Join-Path $output 'instrumentation.log') -Encoding utf8
$log=Device @('logcat','-d','-v','threadtime','-s','AndroiddesktopOfficeTest:I','LibreOfficeKit:I','lo-bootstrap:I','AndroidRuntime:E','*:S')
$log | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
Device @('pull','/data/data/io.github.androiddesktop.dev/files/office-verification',$output) | Out-Null
if(($result -join "`n") -notmatch 'OK \(1 test\)'){ $result | Select-Object -Last 35; throw 'Native Office test failed.' }
$log | Select-String 'OFFICE_NATIVE_OK' | ForEach-Object {$_.Line}
"OFFICE_ENGINE_OK serial=$Serial tests=1 evidence=$output"
