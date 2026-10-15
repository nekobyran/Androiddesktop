param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial='127.0.0.1:16416',
    [switch]$SkipBuild,
    [switch]$SkipHostCapture,
    [string]$TestClass='io.github.androiddesktop.BuiltinMediaTest',
    [int]$ExpectedTests=5,
    [string]$OutputDirectory='verification/desktop-upgrade/runtime/mumu-1/builtin-media'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb='D:/vibecoding/sdk/android/platform-tools/adb.exe'
$python='D:/vibecoding/sdk/python312/python.exe'
$ui='C:/Users/Administrator/.codex/skills/desktop-control-for-windows/scripts/ui_control.py'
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
$uiToken=$null
$hostCaptured=$false
$process=$null
try {
    if(!$SkipHostCapture) {
        $lock=& $python $ui lock acquire --owner androiddesktop-media-verification | ConvertFrom-Json
        if(!$lock.ok){throw 'UI verification lock unavailable.'}
        $uiToken=$lock.token
    }
    & $adb connect $Serial | Out-Null
    Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-x86_64.apk')) | Out-Null
    Device @('install','-r','--no-streaming',(Join-Path $artifacts 'Androiddesktop-debug-androidTest.apk')) | Out-Null
    $runId=[DateTimeOffset]::Now.ToUnixTimeMilliseconds().ToString()
    $stdout=Join-Path $output 'instrumentation.log'
    $stderr=Join-Path $output 'instrumentation.stderr.log'
    $holdMs=if($SkipHostCapture){'0'}else{'25000'}
    $process=Start-Process -FilePath $adb -ArgumentList @('-s',$Serial,'shell','am','instrument','-w','-e','class',$TestClass,
        '-e','mediaRunId',$runId,'-e','mediaHoldMs',$holdMs,'io.github.androiddesktop.dev.test/androidx.test.runner.AndroidJUnitRunner') `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    if(!$SkipHostCapture) {
        $deadline=[DateTime]::UtcNow.AddSeconds(180)
        while([DateTime]::UtcNow -lt $deadline -and !$process.HasExited) {
            $log=Device @('logcat','-d','-v','brief','-s','AndroiddesktopBuiltinMediaTest:I','*:S')
            if(($log -join "`n").Contains("BUILTIN_VIDEO_VISIBLE run=$runId")) {
                & $python $ui --lock-token $uiToken window restore 'MuMu安卓设备-1' | Out-Null
                $activated=& $python $ui --lock-token $uiToken --pause-after 0.25 window activate 'MuMu安卓设备-1' | ConvertFrom-Json
                if(!$activated.ok -or !$activated.window.isActive){throw 'Required emulator window did not become foreground.'}
                $capture=& $python $ui --lock-token $uiToken screenshot --window 'MuMu安卓设备-1' --out (Join-Path $output 'host-video.png') | ConvertFrom-Json
                if(!$capture.ok -or !$capture.target.isActive){throw 'Visible foreground emulator capture failed.'}
                $hostCaptured=$true
                break
            }
            Start-Sleep -Milliseconds 250
            $process.Refresh()
        }
    }
    if (!$process.WaitForExit(300000)) {
        Device @('shell','am','force-stop','io.github.androiddesktop.dev') | Out-Null
        $process.WaitForExit()
        'Instrumentation exceeded five minutes; stopped the owned test app.' |
            Set-Content -LiteralPath (Join-Path $output 'timeout.txt') -Encoding utf8
    }
    $result=Get-Content -LiteralPath $stdout -Raw -Encoding utf8
    $log=Device @('logcat','-d','-v','threadtime','-s','AndroiddesktopBuiltinMediaTest:I','AndroidRuntime:E','*:S')
    $log | Set-Content -LiteralPath (Join-Path $output 'runtime.log') -Encoding utf8
    $archive=Join-Path $output 'builtin-media-verification.tar'
    & $adb -s $Serial exec-out run-as io.github.androiddesktop.dev tar -C files -cf - builtin-media-verification > $archive
    if($LASTEXITCODE -ne 0){throw 'Could not export media verification artifacts.'}
    & $python -c 'import sys,tarfile; tarfile.open(sys.argv[1],encoding="utf-8").extractall(sys.argv[2],filter="data")' $archive $output
    if($LASTEXITCODE -ne 0){throw 'UTF-8 verification artifact extraction failed.'}
    if($result -notmatch "OK \($ExpectedTests tests\)") { $result; throw 'Builtin media checks failed.' }
    if(!$SkipHostCapture -and !$hostCaptured){throw 'Required visible emulator window evidence missing.'}
    $log | Select-String 'BUILTIN_MP3_OK|BUILTIN_VIDEO_VISIBLE' | ForEach-Object {$_.Line}
    "BUILTIN_MEDIA_OK serial=$Serial tests=$ExpectedTests visibleWindow=$hostCaptured evidence=$output"
} finally {
    if($process -and !$process.HasExited){$process.WaitForExit()}
    if($uiToken){ & $python $ui lock release --token $uiToken | Out-Null }
}
