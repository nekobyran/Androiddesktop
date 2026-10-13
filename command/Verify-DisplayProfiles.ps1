param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial='127.0.0.1:16416',
    [switch]$SkipBuild,
    [string]$OutputDirectory='verification/desktop-upgrade/runtime/mumu-1/display-profiles'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb='D:/vibecoding/sdk/android/platform-tools/adb.exe'
$artifacts='D:/vibecoding/release/Androiddesktop/debug/desktop-upgrade'
$output=Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
if(!$SkipBuild){ & (Join-Path $PSScriptRoot 'Build-Debug.ps1') -AndroidTests -LogDirectory (Join-Path $output 'build') }
function Device([string[]]$Arguments){
    $reply=& $adb -s $Serial @Arguments 2>&1
    if($LASTEXITCODE -ne 0){throw "Selected emulator command failed: $($reply -join ' ')"}
    return @($reply)
}
Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
& (Join-Path $PSScriptRoot 'Start-ShellCore.ps1') -Serial $Serial -HostPackage 'io.github.androiddesktop.dev' -OutputDir $OutputDirectory -LocalPort 38389 -Restart
Device @('logcat','-c') | Out-Null
$result=Device @('shell','am','instrument','-w','-e','class','io.github.androiddesktop.DisplayProfileTest','-e','profileUserA','12','io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner')
$result | Set-Content -LiteralPath (Join-Path $output 'instrumentation.log') -Encoding utf8
$log=Device @('logcat','-d','-v','threadtime','-s','AndroiddesktopDisplayTest:I','AndroiddesktopScale:I','AndroidRuntime:E','*:S')
$log | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
if(($result -join "`n") -notmatch 'OK \(3 tests\)'){ $result | Select-Object -Last 55; throw 'Display profile tests failed.' }
$log | Select-String 'MODE_PROFILE_OK|NATIVE_PROFILE_OK|PHONE_FONT_MANUAL_OK' | ForEach-Object {$_.Line}
"DISPLAY_PROFILES_OK serial=$Serial tests=3 evidence=$output"
