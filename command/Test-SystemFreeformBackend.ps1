param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [string]$PackageName = 'com.android.settings',
    [string]$AdbPath = 'D:\vibecoding\sdk\android\platform-tools\adb.exe'
)

$ErrorActionPreference = 'Stop'

if (!(Test-Path -Path $AdbPath)) { throw "adb missing: $AdbPath" }
if ($PackageName -notmatch '^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+$') { throw "invalid package: $PackageName" }

function Invoke-AdbShell([string]$Command) {
    $output = & $AdbPath -s $Serial shell $Command 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb shell failed ($LASTEXITCODE): $Command`n$($output -join "`n")" }
    return ($output -join "`n").Trim()
}

$state = (& $AdbPath -s $Serial get-state 2>$null | Out-String).Trim()
if ($state -ne 'device') { throw "ADB device not ready: $Serial state=$state" }

$settingsKeys = @(
    'enable_freeform_support',
    'force_resizable_activities',
    'enable_non_resizable_multi_window'
)
$previous = @{}
foreach ($key in $settingsKeys) {
    $previous[$key] = Invoke-AdbShell "settings get global $key"
}

try {
    foreach ($key in $settingsKeys) {
        Invoke-AdbShell "settings put global $key 1" | Out-Null
    }

    $componentOutput = Invoke-AdbShell "cmd package resolve-activity --brief --user current -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $PackageName"
    $component = $componentOutput -split "`r?`n" | Where-Object { $_ -match '^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$' } | Select-Object -First 1
    if (!$component) { throw "launcher component not found: $PackageName output=$componentOutput" }

    Invoke-AdbShell "am force-stop $PackageName" | Out-Null
    $launch = Invoke-AdbShell "am start -W --user current -n $component --windowingMode 5 -f 0x10000000"
    if ($launch -notmatch 'Status:\s*ok') { throw "freeform launch not accepted: $launch" }

    Start-Sleep -Milliseconds 500
    $dump = Invoke-AdbShell 'dumpsys activity activities'
    $taskLine = $dump -split "`r?`n" | Where-Object {
        $_ -match 'Task\{' -and $_ -match [regex]::Escape($PackageName) -and $_ -match 'mode=freeform'
    } | Select-Object -First 1
    if (!$taskLine) { throw "freeform task not found for $PackageName" }
    if ($taskLine -notmatch '#(\d+)') { throw "task id not found: $taskLine" }
    $taskId = [int]$Matches[1]

        $displayDump = Invoke-AdbShell 'dumpsys window displays'
    if ($displayDump -match '\bcur=(\d+)x(\d+)\b') {
        $screenWidth = [int]$Matches[1]
        $screenHeight = [int]$Matches[2]
    }
    else {
        $wmSize = Invoke-AdbShell 'wm size'
        $sizeMatches = [regex]::Matches($wmSize, '(\d+)x(\d+)')
        if ($sizeMatches.Count -eq 0) { throw "display size unreadable: $wmSize" }
        $screen = $sizeMatches[$sizeMatches.Count - 1]
        $screenWidth = [int]$screen.Groups[1].Value
        $screenHeight = [int]$screen.Groups[2].Value
    }


    $left = [Math]::Max(0, [int]($screenWidth * 0.08))
    $top = [Math]::Max(0, [int]($screenHeight * 0.08))
    $right = [Math]::Min($screenWidth, [Math]::Max($left + 320, [int]($screenWidth * 0.82)))
    $bottom = [Math]::Min($screenHeight, [Math]::Max($top + 320, [int]($screenHeight * 0.72)))

    Invoke-AdbShell "am task resize $taskId $left $top $right $bottom" | Out-Null
    Start-Sleep -Milliseconds 350

    $after = Invoke-AdbShell 'dumpsys activity activities'
    $lines = $after -split "`r?`n"
    $taskIndex = -1
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match "Task\{.*#$taskId" -and $lines[$i] -match 'mode=freeform') {
            $taskIndex = $i
            break
        }
    }
    if ($taskIndex -lt 0) { throw "freeform task disappeared after resize: $taskId" }
    $window = $lines[$taskIndex..([Math]::Min($lines.Count - 1, $taskIndex + 12))] -join "`n"
    $expectedBounds = "Rect($left, $top - $right, $bottom)"
    if ($window -notmatch [regex]::Escape($expectedBounds)) {
        throw "task bounds mismatch expected=$expectedBounds`n$window"
    }

    $manufacturer = Invoke-AdbShell 'getprop ro.product.manufacturer'
    $model = Invoke-AdbShell 'getprop ro.product.model'
    $sdk = Invoke-AdbShell 'getprop ro.build.version.sdk'
    $uid = Invoke-AdbShell 'id -u'
    Write-Output "SYSTEM_FREEFORM_PASS serial=$Serial manufacturer=$manufacturer model=$model sdk=$sdk shellUid=$uid package=$PackageName taskId=$taskId bounds=$left,$top,$right,$bottom"
}
finally {
    foreach ($key in $settingsKeys) {
        $value = $previous[$key]
        if ([string]::IsNullOrWhiteSpace($value) -or $value -eq 'null') {
            Invoke-AdbShell "settings delete global $key" | Out-Null
        }
        else {
            Invoke-AdbShell "settings put global $key $value" | Out-Null
        }
    }
}
