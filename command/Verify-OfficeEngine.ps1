param(
    [string]$Serial='127.0.0.1:16448',
    [switch]$SkipBuild,
    [string]$OutputDirectory='verification/self-office/native'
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
$result=Device @('shell','am','instrument','-w','-e','class','io.github.androiddesktop.SelfOfficeNativeTest','io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner')
$result | Set-Content -LiteralPath (Join-Path $output 'instrumentation.log') -Encoding utf8
$log=Device @('logcat','-d','-v','threadtime','-s','SelfOfficeNativeTest:I','AndroidRuntime:E','*:S')
$log | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
if(($result -join "`n") -notmatch 'OK \(\d+ tests?\)' -or ($result -join "`n") -match 'FAILURES!!!'){ $result | Select-Object -Last 35; throw 'Self Office native tests failed.' }
"SELF_OFFICE_ENGINE_OK serial=$Serial evidence=$output"
