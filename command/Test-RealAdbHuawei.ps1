param(
    [string]$Serial = "",
    [string[]]$Packages = @(
        "com.huawei.calculator",
        "com.huawei.filemanager",
        "com.huawei.appmarket"
    )
)

$ErrorActionPreference = "Stop"

$adbCandidates = @(
    "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe",
    "$env:ANDROID_HOME\platform-tools\adb.exe",
    "D:\vibecoding\sdk\android\platform-tools\adb.exe"
) | Where-Object { $_ -and (Test-Path -LiteralPath $_) }

$adb = $adbCandidates | Select-Object -First 1
if (-not $adb) {
    $command = Get-Command adb -ErrorAction SilentlyContinue
    if ($command) { $adb = $command.Source }
}
if (-not $adb) { throw "adb.exe not found" }

$deviceLines = & $adb devices -l | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice(?:\s|$)' }
if (-not $Serial) {
    if ($deviceLines.Count -ne 1) {
        throw "Expected exactly one connected ADB device; pass -Serial when multiple devices are attached."
    }
    $Serial = ($deviceLines[0] -split '\s+')[0]
}
if (-not ($deviceLines | Where-Object { $_ -match "^$([regex]::Escape($Serial))\s+device(?:\s|$)" })) {
    throw "ADB device $Serial is not connected in device state."
}

function Invoke-AdbShell([Parameter(Mandatory = $true)][string[]]$Args) {
    $output = & $adb -s $Serial shell @Args
    if ($LASTEXITCODE -ne 0) { throw "adb shell failed: $($Args -join ' ')" }
    return @($output)
}

$manufacturer = (Invoke-AdbShell @("getprop", "ro.product.manufacturer") | Select-Object -First 1).Trim()
$model = (Invoke-AdbShell @("getprop", "ro.product.model") | Select-Object -First 1).Trim()
$release = (Invoke-AdbShell @("getprop", "ro.build.version.release") | Select-Object -First 1).Trim()
$sdk = (Invoke-AdbShell @("getprop", "ro.build.version.sdk") | Select-Object -First 1).Trim()
$display = (Invoke-AdbShell @("getprop", "ro.build.display.id") | Select-Object -First 1).Trim()
$identity = (Invoke-AdbShell @("id") | Select-Object -First 1).Trim()

if ($manufacturer -notmatch '^HUAWEI$') {
    throw "Connected device is not Huawei: manufacturer=$manufacturer model=$model"
}
if ($identity -notmatch 'uid=2000\(shell\)') {
    throw "ADB shell is not uid=2000: $identity"
}

Write-Output "REAL_ADB_HUAWEI_DEVICE serial=$Serial manufacturer=$manufacturer model=$model android=$release sdk=$sdk"
Write-Output "build=$display"
Write-Output "shell=$identity"

$results = foreach ($packageName in $Packages) {
    $resolvedLines = Invoke-AdbShell @(
        "cmd", "package", "resolve-activity", "--brief",
        "-a", "android.intent.action.MAIN",
        "-c", "android.intent.category.LAUNCHER",
        $packageName
    )
    $component = $resolvedLines |
        ForEach-Object { $_.Trim() } |
        Where-Object { $_ -match '/' } |
        ForEach-Object { ($_ -split '\s+')[-1] } |
        Select-Object -Last 1
    if (-not $component) {
        [pscustomobject]@{ Package=$packageName; Component=""; Status="NO_LAUNCHER"; LaunchState=""; TotalMs=""; WaitMs=""; Pid="" }
        continue
    }

    $null = Invoke-AdbShell @("am", "force-stop", $packageName)
    Start-Sleep -Milliseconds 250
    $launchLines = Invoke-AdbShell @("am", "start", "-W", "-n", $component)
    $launchText = $launchLines -join "`n"
    $status = ([regex]::Match($launchText, '(?m)^Status:\s*(.+)$')).Groups[1].Value.Trim()
    $launchState = ([regex]::Match($launchText, '(?m)^LaunchState:\s*(.+)$')).Groups[1].Value.Trim()
    $totalMs = ([regex]::Match($launchText, '(?m)^TotalTime:\s*(\d+)$')).Groups[1].Value
    $waitMs = ([regex]::Match($launchText, '(?m)^WaitTime:\s*(\d+)$')).Groups[1].Value
    $processId = (Invoke-AdbShell @("pidof", $packageName) | Select-Object -First 1).Trim()

    [pscustomobject]@{
        Package = $packageName
        Component = $component
        Status = $status
        LaunchState = $launchState
        TotalMs = $totalMs
        WaitMs = $waitMs
        Pid = $processId
    }
}

$results | Format-Table -AutoSize | Out-String | Write-Output

$activityDump = & $adb -s $Serial shell dumpsys activity activities
$resumed = $activityDump | Select-String -Pattern 'mResumedActivity|topResumedActivity' | Select-Object -First 1
Write-Output "RESUMED=$($resumed.Line.Trim())"

$failed = @($results | Where-Object { $_.Status -ne 'ok' -or [string]::IsNullOrWhiteSpace($_.Pid) })
if ($failed.Count -gt 0) {
    throw "Real Huawei ADB launch test failed for: $($failed.Package -join ', ')"
}

Write-Output "REAL_ADB_HUAWEI_PASS packages=$($results.Count)"
