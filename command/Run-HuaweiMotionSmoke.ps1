param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true)][string]$Apk,
    [int]$WaitSeconds = 3
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:\vibecoding\sdk\android\platform-tools\adb.exe'
if (!(Test-Path $adb)) { throw "adb missing: $adb" }
if (!(Test-Path $Apk)) { throw "APK missing: $Apk" }

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$out = Join-Path $root "resource\verification\huawei-motion-$stamp"
New-Item -ItemType Directory -Force -Path $out | Out-Null

function Invoke-Adb([string[]]$Arguments, [string]$LogName) {
    $result = & $adb -s $Serial @Arguments 2>&1
    $result | Set-Content -Encoding utf8 -Path (Join-Path $out $LogName)
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE): $($Arguments -join ' ')" }
    $result
}

Invoke-Adb @('install', '-r', $Apk) 'install.txt' | Out-Null
Invoke-Adb @('shell', 'am', 'force-stop', 'io.github.androiddesktop') 'force-stop.txt' | Out-Null
Invoke-Adb @('shell', 'monkey', '-p', 'io.github.androiddesktop', '-c', 'android.intent.category.LAUNCHER', '1') 'launch.txt' | Out-Null
Start-Sleep -Seconds $WaitSeconds
Invoke-Adb @('shell', 'screencap', '-p', '/sdcard/androiddesktop-motion-home.png') 'screencap.txt' | Out-Null
Invoke-Adb @('pull', '/sdcard/androiddesktop-motion-home.png', (Join-Path $out 'home.png')) 'pull-home.txt' | Out-Null
Invoke-Adb @('shell', 'uiautomator', 'dump', '/sdcard/androiddesktop-motion-home.xml') 'uiautomator.txt' | Out-Null
Invoke-Adb @('pull', '/sdcard/androiddesktop-motion-home.xml', (Join-Path $out 'home.xml')) 'pull-xml.txt' | Out-Null
Invoke-Adb @('shell', 'dumpsys', 'activity', 'activities') 'activity.txt' | Out-Null
Invoke-Adb @('shell', 'dumpsys', 'window') 'window.txt' | Out-Null
Invoke-Adb @('shell', 'rm', '/sdcard/androiddesktop-motion-home.png', '/sdcard/androiddesktop-motion-home.xml') 'cleanup.txt' | Out-Null

$hash = Get-FileHash -Algorithm SHA256 -Path (Join-Path $out 'home.png')
Write-Output "HUAWEI_MOTION_SMOKE_OK out=$out screenshotSha256=$($hash.Hash)"
