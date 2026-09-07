param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true)][string]$PackageName,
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

function Get-FreeformTasks([string]$Raw, [string]$Package) {
    $results = @()
    $rootTaskId = $null
    $freeform = $false
    foreach ($line in ($Raw -split "`r?`n")) {
        if ($line -match '^RootTask id=(\d+)\b') {
            $rootTaskId = [int]$Matches[1]
            $freeform = $false
            continue
        }
        if ($line -match 'mWindowingMode=freeform|mode=freeform') {
            $freeform = $true
        }
        if ($freeform -and $null -ne $rootTaskId -and $line -match '^\s*taskId=(\d+):\s+([^\s]+)') {
            $taskId = [int]$Matches[1]
            $component = $Matches[2]
            if ($component.StartsWith("$Package/")) {
                $bounds = $null
                if ($line -match 'bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]') {
                    $bounds = "$($Matches[1]),$($Matches[2]),$($Matches[3]),$($Matches[4])"
                }
                $results += [pscustomobject]@{ RootTaskId = $rootTaskId; TaskId = $taskId; Bounds = $bounds }
            }
        }
    }
    return @($results)
}

function Wait-NewTask([int[]]$Excluded) {
    for ($attempt = 0; $attempt -lt 10; $attempt++) {
        $raw = Invoke-AdbShell 'am stack list'
        $candidate = Get-FreeformTasks $raw $PackageName |
            Where-Object { $_.TaskId -notin $Excluded } |
            Sort-Object TaskId -Descending |
            Select-Object -First 1
        if ($candidate) { return $candidate }
        Start-Sleep -Milliseconds 120
    }
    return $null
}

$state = (& $AdbPath -s $Serial get-state 2>$null | Out-String).Trim()
if ($state -ne 'device') { throw "ADB device not ready: $Serial state=$state" }

$settingsKeys = @('enable_freeform_support', 'force_resizable_activities', 'enable_non_resizable_multi_window')
$previous = @{}
foreach ($key in $settingsKeys) { $previous[$key] = Invoke-AdbShell "settings get global $key" }
$newTasks = @()

try {
    foreach ($key in $settingsKeys) { Invoke-AdbShell "settings put global $key 1" | Out-Null }

    $componentOutput = Invoke-AdbShell "cmd package resolve-activity --brief --user current -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $PackageName"
    $component = $componentOutput -split "`r?`n" | Where-Object { $_ -match '^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$' } | Select-Object -First 1
    if (!$component) { throw "launcher component not found: $PackageName output=$componentOutput" }

    $beforeRaw = Invoke-AdbShell 'am stack list'
    $excluded = @(Get-FreeformTasks $beforeRaw $PackageName | ForEach-Object TaskId)

    for ($instance = 0; $instance -lt 2; $instance++) {
        $launch = Invoke-AdbShell "am start -W --user current --windowingMode 5 -f 0x18080000 -n $component"
        if ($launch -notmatch 'Status:\s*ok') { throw "instance $instance launch not accepted: $launch" }
        $task = Wait-NewTask (@($excluded) + @($newTasks | ForEach-Object TaskId))
        if (!$task) {
            $afterIds = @(Get-FreeformTasks (Invoke-AdbShell 'am stack list') $PackageName | ForEach-Object TaskId)
            throw "multi-instance-rejected instance=$instance existing=$($excluded -join ',') after=$($afterIds -join ',')"
        }
        $newTasks += $task
    }

    if ($newTasks.Count -ne 2 -or $newTasks[0].TaskId -eq $newTasks[1].TaskId) {
        throw "expected two distinct tasks; got=$($newTasks.TaskId -join ',')"
    }

    $displayDump = Invoke-AdbShell 'dumpsys window displays'
    if ($displayDump -match '\bcur=(\d+)x(\d+)\b') {
        $screenWidth = [int]$Matches[1]
        $screenHeight = [int]$Matches[2]
    }
    else {
        $wmSize = Invoke-AdbShell 'wm size'
        $matches = [regex]::Matches($wmSize, '(\d+)x(\d+)')
        if ($matches.Count -eq 0) { throw "display size unreadable" }
        $screenWidth = [int]$matches[$matches.Count - 1].Groups[1].Value
        $screenHeight = [int]$matches[$matches.Count - 1].Groups[2].Value
    }

        $screenWidth = [int](@($screenWidth)[0])
    $screenHeight = [int](@($screenHeight)[0])
    $margin = [Math]::Max(12, [int]($screenWidth * 0.04))

    $gap = [Math]::Max(10, [int]($screenWidth * 0.02))
    $top = [Math]::Max(10, [int]($screenHeight * 0.08))
    $bottom = [Math]::Max($top + 220, $screenHeight - [Math]::Max(10, [int]($screenHeight * 0.08)))
        $mid = [int]($screenWidth / 2)
    $leftRight = [Math]::Max(([int]$margin + 220), ([int]$mid - [int]$gap))
    $rightLeft = [Math]::Min(([int]$screenWidth - 220), ([int]$mid + [int]$gap))
    $rightRight = [int]$screenWidth - [int]$margin
    $leftBounds = @([int]$margin, [int]$top, [int]$leftRight, [int]$bottom)
    $rightBounds = @([int]$rightLeft, [int]$top, [int]$rightRight, [int]$bottom)


    $boundsList = @($leftBounds, $rightBounds)
    for ($i = 0; $i -lt 2; $i++) {
        $b = $boundsList[$i]
        Invoke-AdbShell "am task resize $($newTasks[$i].TaskId) $($b[0]) $($b[1]) $($b[2]) $($b[3])" | Out-Null
    }
    Start-Sleep -Milliseconds 300

    $afterRaw = Invoke-AdbShell 'am stack list'
    $afterTasks = @(Get-FreeformTasks $afterRaw $PackageName)
    for ($i = 0; $i -lt 2; $i++) {
        $taskId = $newTasks[$i].TaskId
        $actual = $afterTasks | Where-Object TaskId -eq $taskId | Select-Object -First 1
        if (!$actual) { throw "task disappeared after resize: $taskId" }
        $expected = ($boundsList[$i] -join ',')
        if ($actual.Bounds -ne $expected) { throw "task bounds mismatch task=$taskId expected=$expected actual=$($actual.Bounds)" }
    }

    $manufacturer = Invoke-AdbShell 'getprop ro.product.manufacturer'
    $model = Invoke-AdbShell 'getprop ro.product.model'
    $sdk = Invoke-AdbShell 'getprop ro.build.version.sdk'
    $uid = Invoke-AdbShell 'id -u'
    Write-Output "SYSTEM_FREEFORM_MULTI_PASS serial=$Serial manufacturer=$manufacturer model=$model sdk=$sdk shellUid=$uid package=$PackageName taskIds=$($newTasks.TaskId -join ',') left=$($leftBounds -join ',') right=$($rightBounds -join ',')"
}
finally {
    foreach ($task in $newTasks) {
        try { Invoke-AdbShell "am stack remove $($task.RootTaskId)" | Out-Null } catch { }
    }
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
