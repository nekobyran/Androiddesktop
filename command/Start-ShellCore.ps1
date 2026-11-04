# Starts the Androiddesktop privileged shell core on a connected device over plain ADB.
#
# Why this exists: PrivilegedCoreRecovery.recover() can only bootstrap the core through Shizuku
# (BACKEND_SHIZUKU_SUI) or wireless ADB pairing (BACKEND_WIRELESS_ADB). When neither channel is
# authenticated, the app never obtains a uid=2000 core and "cannot create windows". This script
# bootstraps the same core from the PC side, where adb already runs as uid=2000, so the app's
# existing-core path (ShizukuCoreBridge.kt:226 "core-ready-existing") picks it up immediately.
#
# The token file MUST come from the package that is actually running. Every package has its own
# token (io.github.androiddesktop and io.github.androiddesktop.dev differ), and a token mismatch
# makes the core answer "ERR auth", which the app reports as "Shizuku/Sui 未运行".
param(
    [string]$Serial = '',
    [string]$HostPackage = 'io.github.androiddesktop',
    [string]$OutputDir = 'verification\shell-core',
    [int]$LocalPort = 38388,
    [switch]$Restart
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
$protocolSource = Get-Content -Raw -LiteralPath (Join-Path $root 'app/src/main/java/io/github/androiddesktop/PrivilegedCoreClient.kt')
$protocolMatches = [regex]::Matches($protocolSource, '(?m)^\s*const val CORE_PROTOCOL_VERSION\s*=\s*(\d+)\s*$')
if ($protocolMatches.Count -ne 1) { throw 'Expected exactly one CORE_PROTOCOL_VERSION constant.' }
$coreProtocol = [int]$protocolMatches[0].Groups[1].Value
if ($coreProtocol -le 0) { throw 'CORE_PROTOCOL_VERSION must be positive.' }
$protocolPattern = "^OK .*protocol=$coreProtocol(?=\s|$)"
$adb = 'D:\vibecoding\sdk\android\platform-tools\adb.exe'
if (!(Test-Path $adb)) { throw "adb missing: $adb" }
if (![System.IO.Path]::IsPathRooted($OutputDir)) { $OutputDir = Join-Path $root $OutputDir }
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

function Invoke-Adb {
    $argumentList = @($args)
    if ($Serial) { $argumentList = @('-s', $Serial) + $argumentList }
    $result = & $adb @argumentList
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE): adb $($argumentList -join ' ')`n$result" }
    return $result
}

function Send-CoreCommand([string]$Token, [string]$Command, [int]$WaitMs = 1200) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $client.Connect('127.0.0.1', $LocalPort)
        $client.ReceiveTimeout = 3000
        $stream = $client.GetStream()
        $writer = New-Object System.IO.StreamWriter($stream)
        $writer.AutoFlush = $true
        $writer.WriteLine("$Token|$Command")
        Start-Sleep -Milliseconds $WaitMs
        $reader = New-Object System.IO.StreamReader($stream)
        return $reader.ReadLine()
    } finally {
        $client.Close()
    }
}

if (!$Serial) {
    $devices = @(Invoke-Adb devices -l | Where-Object { $_ -match '\sdevice\s' })
    if ($devices.Count -lt 1) { throw 'No authorized Android device attached.' }
    $Serial = ($devices[0] -split '\s+')[0]
    Write-Host "Using device $Serial"
}

$tokenPath = "/sdcard/Android/data/$HostPackage/files/androiddesktop-core.token"
$innerFilesToken = "/data/data/$HostPackage/files/androiddesktop-core.token"

# Cold-start the app once so CoreAuthTokenStore provisions this install's token.
Invoke-Adb shell am force-stop $HostPackage | Out-Null
Invoke-Adb shell am start -n "$HostPackage/io.github.androiddesktop.MainActivity" | Out-Null
Start-Sleep -Seconds 3

$token = ((Invoke-Adb shell cat $tokenPath) -join '').Trim()
if ($token -notmatch '^[A-Za-z0-9_-]{40,64}$') {
    # Production builds are not debuggable, so run-as cannot reach the internal token; the
    # app-scoped external token is the same value that CoreAuthTokenStore writes on every launch.
    throw "Could not read a valid core token for $HostPackage from $tokenPath."
}

Invoke-Adb forward "tcp:$LocalPort" localabstract:adesktop_core_control | Out-Null
$existingPing = $null
try { $existingPing = Send-CoreCommand -Token $token -Command 'ping' -WaitMs 0 }
catch [System.Net.Sockets.SocketException] { }
catch [System.IO.IOException] { }
if (!$Restart -and $existingPing -match $protocolPattern) {
    $existingPing | Set-Content (Join-Path $OutputDir '05-ping.txt') -Encoding utf8
    Write-Host "CORE_REUSED serial=$Serial $existingPing"
    return
}
if ($existingPing -eq 'ERR auth') {
    throw 'A core owned by another installation already occupies the control port.'
}
if ($existingPing -match '^OK .*pid=(\d+)') {
    Invoke-Adb shell kill $Matches[1] | Out-Null
}

$apkPath = ((Invoke-Adb shell "pm path $HostPackage") -join '').Trim() -replace '^package:', '' -replace "`r", ''
if (!$apkPath) { throw "Could not resolve APK path for $HostPackage." }
$apkPath | Set-Content (Join-Path $OutputDir '02-apk.txt') -Encoding utf8

$dexPath = '/data/local/tmp/androiddesktop-shell-core.dex'
$localApk = Join-Path $OutputDir 'installed-core.apk'
Invoke-Adb pull $apkPath $localApk | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($localApk)
try {
    $coreDex = $null
    foreach ($entry in $archive.Entries | Where-Object FullName -Match '^classes[0-9]*\.dex$') {
        $inputStream = $entry.Open()
        $buffer = [IO.MemoryStream]::new()
        try {
            $inputStream.CopyTo($buffer)
            $bytes = $buffer.ToArray()
            if ([Text.Encoding]::ASCII.GetString($bytes).Contains('Lio/github/androiddesktop/ShellCoreMain;')) {
                $coreDex = $bytes
                break
            }
        } finally {
            $inputStream.Dispose()
            $buffer.Dispose()
        }
    }
    if ($null -eq $coreDex) { throw 'Installed APK does not contain ShellCoreMain.' }
    $localDex = Join-Path $OutputDir 'installed-core.dex'
    [IO.File]::WriteAllBytes($localDex, $coreDex)
} finally {
    $archive.Dispose()
}
Remove-Item -LiteralPath $localApk

Start-Sleep -Milliseconds 700
Invoke-Adb shell "if [ -f $dexPath ]; then chmod 644 $dexPath; fi" | Out-Null
Invoke-Adb push $localDex $dexPath | Out-Null
Invoke-Adb shell "chmod 444 $dexPath" | Out-Null

# setsid detaches the core from the adb shell session so it survives the adb client exiting.
$startCommand = "setsid sh -c 'CLASSPATH=$dexPath /system/bin/app_process /system/bin --nice-name=adesktop_core io.github.androiddesktop.ShellCoreMain --token-file $tokenPath' > /data/local/tmp/androiddesktop-core.log 2>&1 < /dev/null &"
Invoke-Adb shell $startCommand | Out-Null
Start-Sleep -Seconds 4

$coreLog = @(Invoke-Adb shell "sed -n '/^ANDROIDDESKTOP_CORE_READY socket=adesktop_core_control/p' /data/local/tmp/androiddesktop-core.log")
$coreLog | Set-Content (Join-Path $OutputDir '04-core-log.txt') -Encoding utf8
if (($coreLog -join "`n") -notmatch 'ANDROIDDESKTOP_CORE_READY socket=adesktop_core_control') {
    throw "Privileged shell core did not reach READY state. Log:`n$($coreLog -join "`n")"
}

Invoke-Adb forward "tcp:$LocalPort" localabstract:adesktop_core_control | Out-Null
$ping = Send-CoreCommand -Token $token -Command 'ping' -WaitMs 1200
$ping | Set-Content (Join-Path $OutputDir '05-ping.txt') -Encoding utf8
if ($ping -notmatch $protocolPattern) {
    throw "Core rejected the authenticated ping for $HostPackage : $ping"
}

$pidLine = @(Invoke-Adb shell "ps -A -o PID,USER,NAME | grep desktop_core | grep -v grep")
$pidLine | Set-Content (Join-Path $OutputDir '06-pid.txt') -Encoding utf8

Invoke-Adb logcat -c | Out-Null
Invoke-Adb shell am force-stop $HostPackage | Out-Null
Invoke-Adb shell am start -n "$HostPackage/io.github.androiddesktop.MainActivity" | Out-Null
Start-Sleep -Seconds 6
$recovery = @(Invoke-Adb logcat -d -v brief | Select-String -Pattern 'AndroiddesktopCoreRecovery' | Select-Object -Last 4)
$recovery | Set-Content (Join-Path $OutputDir '07-recovery.txt') -Encoding utf8

Write-Host "ping=$ping"
Write-Host "core=$($pidLine -join ' | ')"
Write-Host ($recovery -join "`n")
if (($recovery -join "`n") -notmatch 'coreStarted=true') {
    throw "App did not adopt the running core; see $OutputDir\07-recovery.txt"
}
Write-Host 'SHELL CORE READY and adopted by the app.'
