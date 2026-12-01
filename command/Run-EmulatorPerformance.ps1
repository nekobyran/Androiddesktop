<#
Emulator interaction + frame performance probe.

Run:
  powershell -NoProfile -File command/Run-EmulatorPerformance.ps1 -Phase after `
    -VmIndex 1 -Runs 7 -PackageName io.github.androiddesktop `
    -ApkPath artifacts/Androiddesktop-release-x86_64.apk

The interaction gate toggles the desktop dock launcher, the system bar control
center and the workspace overview (workbench), each opened and then closed, and
requires the matching open-state control to appear/disappear after every step.
Discovery records coordinates; a second process replays them with UI dumps to
prove the transitions; the frame pass replays the same taps with no UI dumps so
gfxinfo is not polluted. If the gate fails, the script writes the evidence,
prints PERF_INVALID and exits 2. PERF_OK is only printed for a valid run.

The device must already be past onboarding. If an onboarding or wireless-guide
overlay is present, the gate fails with onboarding-or-guide-overlay.
#>
param(
    [ValidateSet('baseline', 'after')]
    [string]$Phase = 'baseline',
    [int[]]$VmIndex = @(0, 1),
    [ValidateRange(3, 20)]
        [int]$Runs = 7,
    [string]$ApkPath = 'D:\vibecoding\release\Androiddesktop\debug\desktop-upgrade\Androiddesktop-debug-x86_64.apk',
    [string]$PackageName = 'io.github.androiddesktop.dev',
    [string]$OutputRoot = ''
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:\vibecoding\sdk\android\platform-tools\adb.exe'
$loopbackPortByVmIndex = @{
    0 = 16384
    1 = 16416
}
$packageName = $PackageName.Trim()
if ([string]::IsNullOrWhiteSpace($packageName)) { throw 'PackageName must not be empty.' }
$activity = "$packageName/io.github.androiddesktop.MainActivity"

$benchmarkPackages = @(
    'com.dragon.read',
    'com.android.settings',
    'com.android.chrome',
    'com.google.android.documentsui',
    'com.google.android.apps.photos'
)

foreach ($required in @($adb, $ApkPath)) {

    if (!(Test-Path -Path $required)) { throw "Required path missing: $required" }
}

if ([string]::IsNullOrWhiteSpace($OutputRoot)) {
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $OutputRoot = Join-Path $root "resource\test\performance-emulator-$Phase-$stamp"
}
New-Item -ItemType Directory -Force -Path $OutputRoot | Out-Null

function Invoke-Adb {
    param(
        [Parameter(Mandatory)][string]$Serial,
        [Parameter(Mandatory)][string[]]$Arguments,
        [switch]$AllowFailure
    )
    $output = & $adb -s $Serial @Arguments 2>&1
    $exit = $LASTEXITCODE
    if ($exit -ne 0 -and !$AllowFailure) {
        throw "adb failed serial=$Serial exit=$exit args=$($Arguments -join ' ') output=$($output -join ' ')"
    }
    return @($output)
}

function Connect-Mumu {
    param([int]$Index)
    if (!$loopbackPortByVmIndex.ContainsKey($Index)) {
        throw "Unsupported MuMu vmindex=$Index. Safety gate only permits explicit loopback instances: $($loopbackPortByVmIndex.Keys -join ',')."
    }
    $serial = "127.0.0.1:$($loopbackPortByVmIndex[$Index])"
    if (!$serial.StartsWith('127.0.0.1:')) {
        throw "Refusing non-loopback ADB target: $serial"
    }
    $connect = & $adb connect $serial 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to connect MuMu vmindex=$Index at $serial output=$($connect -join ' ')"
    }
    $state = ((& $adb -s $serial get-state 2>&1 | Select-Object -First 1) -join '').Trim()
    if ($state -ne 'device') {
        throw "MuMu target is not ready: vmindex=$Index serial=$serial state=$state"
    }
    return [pscustomobject]@{ Index = $Index; Serial = $serial }
}


function Get-PropValue {
    param([string]$Serial, [string]$Name)
    return ((Invoke-Adb -Serial $Serial -Arguments @('shell', 'getprop', $Name)) -join '').Trim()
}

function Ensure-AppForeground {
    param([string]$Serial)
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        Invoke-Adb -Serial $Serial -Arguments @('shell', 'am', 'start', '-n', $activity) -AllowFailure | Out-Null
        Start-Sleep -Milliseconds 350
        $window = (Invoke-Adb -Serial $Serial -Arguments @('shell', 'dumpsys', 'window') -AllowFailure) -join "`n"
        if ($window -match [regex]::Escape($packageName + '/')) { return $true }
    }
    return $false
}


function Get-UiDump {
    param([string]$Serial)
    $remote = '/sdcard/androiddesktop-perf-ui.xml'
    # Drop any previous dump first so a failed dump cannot be read as fresh evidence.
    Invoke-Adb -Serial $Serial -Arguments @('shell', 'rm', '-f', $remote) -AllowFailure | Out-Null
    Invoke-Adb -Serial $Serial -Arguments @('shell', 'uiautomator', 'dump', $remote) -AllowFailure | Out-Null
    $raw = (Invoke-Adb -Serial $Serial -Arguments @('exec-out', 'cat', $remote) -AllowFailure) -join "`n"
    if ([string]::IsNullOrWhiteSpace($raw) -or !$raw.Contains('<hierarchy')) { return $null }
    return $raw
}

function Get-UiPointFromXml {
    param([string]$Xml, [string]$Description)
    if ([string]::IsNullOrWhiteSpace($Xml)) { return $null }
    $desc = [regex]::Escape($Description)
    foreach ($nodeMatch in [regex]::Matches($Xml, '<node\b[^>]*>')) {
        $tag = $nodeMatch.Value
        if ($tag -notmatch ('content-desc="' + $desc + '"')) { continue }
        $boundsMatch = [regex]::Match($tag, 'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
        if (!$boundsMatch.Success) { continue }
        return [pscustomobject]@{
            X = [int]( ([int]$boundsMatch.Groups[1].Value + [int]$boundsMatch.Groups[3].Value) / 2 )
            Y = [int]( ([int]$boundsMatch.Groups[2].Value + [int]$boundsMatch.Groups[4].Value) / 2 )
        }
    }
    return $null
}

function Test-UiDescription {
    param([string]$Xml, [string]$Description)
    if ([string]::IsNullOrWhiteSpace($Xml)) { return $false }
    return ($Xml -match ('content-desc="' + [regex]::Escape($Description) + '"'))
}


function Tap-UiPoint {
    param([string]$Serial, [Parameter(Mandatory)]$Point)
    Invoke-Adb -Serial $Serial -Arguments @('shell', 'input', 'tap', [string]$Point.X, [string]$Point.Y) | Out-Null
}



function Get-Percentile {
    param([double[]]$Values, [double]$Percentile)
    if (!$Values -or $Values.Count -eq 0) { return $null }
    $sorted = @($Values | Sort-Object)
    $index = [Math]::Ceiling($Percentile * $sorted.Count) - 1
    $index = [Math]::Max(0, [Math]::Min($sorted.Count - 1, $index))
    return [double]$sorted[$index]
}

$apkArtifact = Get-Item -LiteralPath $ApkPath
$apkBytes = $apkArtifact.Length
$apkModifiedUtc = $apkArtifact.LastWriteTimeUtc.ToString('o')
$allSummaries = @()

foreach ($index in $VmIndex) {
    $target = Connect-Mumu -Index $index
    $serial = $target.Serial
    $deviceDir = Join-Path $OutputRoot "mumu-$index"
    New-Item -ItemType Directory -Force -Path $deviceDir | Out-Null

    $model = Get-PropValue -Serial $serial -Name 'ro.product.model'
    $manufacturer = Get-PropValue -Serial $serial -Name 'ro.product.manufacturer'
    $product = Get-PropValue -Serial $serial -Name 'ro.product.name'
    $hardware = Get-PropValue -Serial $serial -Name 'ro.hardware'
    @(
        "phase=$Phase",
        "vmIndex=$index",
        "serial=$serial",
        "model=$model",
        "manufacturer=$manufacturer",
        "product=$product",
        "hardware=$hardware",
        "apkBytes=$apkBytes",
        "apkModifiedUtc=$apkModifiedUtc"
    ) | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'device.txt')

    $install = Invoke-Adb -Serial $serial -Arguments @('install', '-r', '-t', $ApkPath)
    $install | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'install.txt')

    $availability = foreach ($benchmarkPackage in $benchmarkPackages) {
        $pathOutput = Invoke-Adb -Serial $serial -Arguments @('shell', 'pm', 'path', $benchmarkPackage) -AllowFailure
        [pscustomobject]@{
            Package = $benchmarkPackage
            Installed = (($pathOutput -join "`n") -match '^package:')
        }
    }
    $availability | Export-Csv -NoTypeInformation -Encoding utf8 -Path (Join-Path $deviceDir 'benchmark-packages.csv')

    $startups = @()
    for ($run = 1; $run -le $Runs; $run++) {
        Invoke-Adb -Serial $serial -Arguments @('shell', 'am', 'force-stop', $packageName) | Out-Null
        Start-Sleep -Milliseconds 180
        $startOutput = Invoke-Adb -Serial $serial -Arguments @('shell', 'am', 'start', '-W', '-n', $activity)
        $joined = $startOutput -join "`n"
        $total = if ($joined -match '(?m)^TotalTime:\s*(\d+)') { [int]$Matches[1] } else { $null }
        $wait = if ($joined -match '(?m)^WaitTime:\s*(\d+)') { [int]$Matches[1] } else { $null }
        $thisTime = if ($joined -match '(?m)^ThisTime:\s*(\d+)') { [int]$Matches[1] } else { $null }
        if ($null -eq $total) { throw "Unable to parse startup TotalTime on vmindex=$index run=$run. Output: $joined" }
        $startups += [pscustomobject]@{ Run = $run; ThisTimeMs = $thisTime; TotalTimeMs = $total; WaitTimeMs = $wait }
        Start-Sleep -Milliseconds 240
    }
    $startups | Export-Csv -NoTypeInformation -Encoding utf8 -Path (Join-Path $deviceDir 'startup.csv')

    # Interaction gate: launcher, control center and workbench, each opened then
    # closed. Discovery records the coordinates once. A second process replays them
    # and dumps the UI after every step to prove the state transition. Only after
    # that does the frame pass replay the same taps with no UIAutomator dump, so
    # gfxinfo measures the interaction itself.
    $interactionSteps = @(
        @{ Key = 'launcher-open'; Tap = 'androiddesktop-dock-launcher'; Expect = @('关闭启动台'); WaitMs = 1000 },
        @{ Key = 'launcher-close'; Tap = '关闭启动台'; Expect = @('androiddesktop-dock-launcher'); Gone = @('关闭启动台'); WaitMs = 700 },
        @{ Key = 'control-open'; Tap = '控制中心'; Expect = @('关闭控制中心'); WaitMs = 900 },
        @{ Key = 'control-close'; Tap = '关闭控制中心'; Expect = @('控制中心'); Gone = @('关闭控制中心'); WaitMs = 600 },
        @{ Key = 'workbench-open'; Tap = '工作区概览'; Expect = @('关闭领航工作台'); WaitMs = 1600 },
        @{ Key = 'workbench-close'; Tap = '关闭领航工作台'; Expect = @('工作区概览'); Gone = @('关闭领航工作台'); WaitMs = 900 }
    )
    $entryDescriptions = @('androiddesktop-dock-launcher', '控制中心', '工作区概览')
    $openStateMarkers = @('关闭启动台', '关闭控制中心', '关闭领航工作台')
    $blockingMarkers = @('text="继续"', 'text="上一步"', 'text="开始使用"', 'content-desc="androiddesktop-guide-close"')

    function Get-InteractionBlockReason {
        param([string]$Xml)
        if (!$Xml) { return 'ui-dump-empty' }
        if (@($blockingMarkers | Where-Object { $Xml.Contains($_) }).Count -gt 0) { return 'onboarding-or-guide-overlay' }
        if (@($openStateMarkers | Where-Object { Test-UiDescription -Xml $Xml -Description $_ }).Count -gt 0) { return 'desktop-surface-not-reset' }
        $missing = @($entryDescriptions | Where-Object { !(Test-UiDescription -Xml $Xml -Description $_) })
        if ($missing.Count -gt 0) { return "missing-entries:$($missing -join ',')" }
        return $null
    }

    function Close-DesktopOverlays {
        param([string]$Serial)
        $ui = Get-UiDump -Serial $Serial
        foreach ($marker in $openStateMarkers) {
            $point = Get-UiPointFromXml -Xml $ui -Description $marker
            if ($null -eq $point) { continue }
            Tap-UiPoint -Serial $Serial -Point $point
            Start-Sleep -Milliseconds 550
            $ui = Get-UiDump -Serial $Serial
        }
        return $ui
    }

    function Test-StepState {
        param([string]$Xml, [string[]]$Expect, [string[]]$Gone)
        if (!$Xml) { return 'ui-dump-empty' }
        foreach ($item in $Expect) {
            if (!(Test-UiDescription -Xml $Xml -Description $item)) { return "missing:$item" }
        }
        foreach ($item in $Gone) {
            if (Test-UiDescription -Xml $Xml -Description $item) { return "still-visible:$item" }
        }
        return 'ok'
    }

    function Start-BenchmarkActivity {
        param([string]$Serial, [string]$Stage)
        Invoke-Adb -Serial $Serial -Arguments @('shell', 'am', 'force-stop', $packageName) | Out-Null
        Invoke-Adb -Serial $Serial -Arguments @('shell', 'am', 'start', '-W', '-n', $activity) | Out-Null
        Start-Sleep -Milliseconds 700
        if (!(Ensure-AppForeground -Serial $Serial)) {
            throw "Unable to keep benchmark app foreground for $Stage on vmindex=$index serial=$Serial"
        }
        return Close-DesktopOverlays -Serial $Serial
    }

    $ui = Start-BenchmarkActivity -Serial $serial -Stage 'discovery'
    if ($ui) {
        $ui | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'interaction-discovery-start.xml')
    }
    $blockReason = Get-InteractionBlockReason -Xml $ui
    $points = @{}
    $discoveryResults = [ordered]@{}
    if ($blockReason) {
        $discoveryResults['preflight'] = "blocked:$blockReason"
    } else {
        foreach ($step in $interactionSteps) {
            $point = Get-UiPointFromXml -Xml $ui -Description $step.Tap
            if ($null -eq $point) {
                $discoveryResults[$step.Key] = 'missing-entry'
                break
            }
            $points[$step.Key] = $point
            Tap-UiPoint -Serial $serial -Point $point
            Start-Sleep -Milliseconds $step.WaitMs
            $ui = Get-UiDump -Serial $serial
            if ($ui) {
                $ui | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir "interaction-discovery-$($step.Key).xml")
            } else {
                'ui-dump-empty' | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir "interaction-discovery-$($step.Key).txt")
            }
            $gone = if ($step.ContainsKey('Gone')) { [string[]]$step.Gone } else { [string[]]@() }
            $state = Test-StepState -Xml $ui -Expect ([string[]]$step.Expect) -Gone $gone
            $discoveryResults[$step.Key] = if ($state -eq 'ok') { "ok x=$($point.X) y=$($point.Y)" } else { $state }
        }
    }
    $discoveryResults.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" } |
        Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'interaction-discovery.txt')

    $discoveryOk = $null -eq $blockReason -and @($discoveryResults.Values | Where-Object { $_ -notlike 'ok*' }).Count -eq 0
    $validationResults = [ordered]@{}
    $validationOk = $false
    if ($discoveryOk) {
        $ui = Start-BenchmarkActivity -Serial $serial -Stage 'validation'
        if ($ui) {
            $ui | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'interaction-validation-start.xml')
        }
        $blockReason = Get-InteractionBlockReason -Xml $ui
        if ($blockReason) {
            $validationResults['preflight'] = "blocked:$blockReason"
        } else {
            foreach ($step in $interactionSteps) {
                if (!(Test-UiDescription -Xml $ui -Description $step.Tap)) {
                    $validationResults[$step.Key] = "missing-tap-target:$($step.Tap)"
                    break
                }
                Tap-UiPoint -Serial $serial -Point $points[$step.Key]
                Start-Sleep -Milliseconds $step.WaitMs
                $ui = Get-UiDump -Serial $serial
                if ($ui) {
                    $ui | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir "interaction-validation-$($step.Key).xml")
                } else {
                    'ui-dump-empty' | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir "interaction-validation-$($step.Key).txt")
                }
                $gone = if ($step.ContainsKey('Gone')) { [string[]]$step.Gone } else { [string[]]@() }
                $validationResults[$step.Key] = Test-StepState -Xml $ui -Expect ([string[]]$step.Expect) -Gone $gone
            }
            $validationOk = @($validationResults.Values | Where-Object { $_ -ne 'ok' }).Count -eq 0
        }
    } else {
        $validationResults['preflight'] = 'skipped:discovery-failed'
    }
    $validationResults.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" } |
        Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'interaction-validation.txt')

    $interaction = [ordered]@{}
    $gfx = @()
    if ($discoveryOk -and $validationOk) {
        # Frame pass: fresh process, gfxinfo reset, recorded taps only, no UI dumps.
        Start-BenchmarkActivity -Serial $serial -Stage 'replay' | Out-Null
        Invoke-Adb -Serial $serial -Arguments @('shell', 'dumpsys', 'gfxinfo', $packageName, 'reset') | Out-Null
        foreach ($step in $interactionSteps) {
            $point = $points[$step.Key]
            $interaction[$step.Key] = $null -ne $point
            if ($null -ne $point) {
                Tap-UiPoint -Serial $serial -Point $point
                Start-Sleep -Milliseconds $step.WaitMs
            }
        }
        $interaction.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" } |
            Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'interaction-replay.txt')
        $gfx = Invoke-Adb -Serial $serial -Arguments @('shell', 'dumpsys', 'gfxinfo', $packageName)
    } else {
        'frame-pass-skipped:interaction-gate-failed' |
            Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'interaction-replay.txt')
    }
    $mem = Invoke-Adb -Serial $serial -Arguments @('shell', 'dumpsys', 'meminfo', $packageName)
        $homeResolver = Invoke-Adb -Serial $serial -Arguments @('shell', 'cmd', 'package', 'resolve-activity', '--brief', '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.HOME') -AllowFailure
    if ($gfx.Count -gt 0) {
        $gfx | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'gfxinfo.txt')
    }
    $mem | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'meminfo.txt')
    $homeResolver | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'home-resolver.txt')

    $gfxText = $gfx -join "`n"
    $memText = $mem -join "`n"
    $frames = if ($gfxText -match 'Total frames rendered:\s*(\d+)') { [int]$Matches[1] } else { $null }
    $jankyFrames = if ($gfxText -match 'Janky frames:\s*(\d+)\s*\(([\d.]+)%\)') { [int]$Matches[1] } else { $null }
    $jankyPct = if ($gfxText -match 'Janky frames:\s*\d+\s*\(([\d.]+)%\)') { [double]$Matches[1] } else { $null }
        $frameP50 = if ($frames -gt 0 -and $gfxText -match '50th percentile:\s*(\d+)ms') { [int]$Matches[1] } else { $null }
    $frameP95 = if ($frames -gt 0 -and $gfxText -match '95th percentile:\s*(\d+)ms') { [int]$Matches[1] } else { $null }
    $frameP99 = if ($frames -gt 0 -and $gfxText -match '99th percentile:\s*(\d+)ms') { [int]$Matches[1] } else { $null }
    $interactionValid = $discoveryOk -and $validationOk -and @($interaction.Values | Where-Object { $_ -ne $true }).Count -eq 0

    $totalPssKb = if ($memText -match 'TOTAL PSS:\s*(\d+)') { [int]$Matches[1] } else { $null }
    $startupValues = @($startups | ForEach-Object { [double]$_.TotalTimeMs })
    $avg = [Math]::Round((($startupValues | Measure-Object -Average).Average), 1)
    $p95 = Get-Percentile -Values $startupValues -Percentile 0.95
    $validationText = @($validationResults.Keys | ForEach-Object { "$($_)=$($validationResults[$_])" }) -join ';'
    $discoveryText = @($discoveryResults.Keys | ForEach-Object { "$($_)=$($discoveryResults[$_])" }) -join ';'

    $summary = [ordered]@{
        Phase = $Phase
        VmIndex = $index
        Serial = $serial
        Model = $model
        Manufacturer = $manufacturer
        Product = $product
        ApkBytes = $apkBytes
        ApkModifiedUtc = $apkModifiedUtc
        StartupRuns = $Runs
        StartupAvgMs = $avg
        StartupP95Ms = $p95
        Frames = $frames
        JankyFrames = $jankyFrames
        JankyPct = $jankyPct
        FrameP50Ms = $frameP50
        FrameP95Ms = $frameP95
                FrameP99Ms = $frameP99
        TotalPssKb = $totalPssKb
        InteractionDiscoveryOk = $discoveryOk
        InteractionValidationOk = $validationOk
        InteractionDiscovery = $discoveryText
        InteractionSteps = $validationText
        InteractionValid = $interactionValid
        FanqieInstalled = [bool](($availability | Where-Object Package -eq 'com.dragon.read').Installed)
        CapturedAt = (Get-Date).ToString('o')
    }
    $summary | ConvertTo-Json -Depth 4 | Set-Content -Encoding utf8 -Path (Join-Path $deviceDir 'summary.json')
    $allSummaries += [pscustomobject]$summary
}

$aggregate = [ordered]@{
    Phase = $Phase
    ApkPath = $ApkPath
    ApkBytes = $apkBytes
    ApkModifiedUtc = $apkModifiedUtc
    PhysicalDeviceCommandsIssued = $false
    MuMuVmIndexes = @($VmIndex)
    DeviceCount = $allSummaries.Count
    StartupAvgMs = if ($allSummaries.Count) { [Math]::Round((($allSummaries.StartupAvgMs | Measure-Object -Average).Average), 1) } else { $null }
    StartupP95WorstMs = if ($allSummaries.Count) { ($allSummaries.StartupP95Ms | Measure-Object -Maximum).Maximum } else { $null }
        JankyPctWorst = if ($allSummaries.Count) { ($allSummaries.JankyPct | Measure-Object -Maximum).Maximum } else { $null }
    FrameP95WorstMs = @($allSummaries.FrameP95Ms | Where-Object { $null -ne $_ }).Count -gt 0 ? (($allSummaries.FrameP95Ms | Where-Object { $null -ne $_ } | Measure-Object -Maximum).Maximum) : $null
    TotalPssAvgKb = if ($allSummaries.Count) { [Math]::Round((($allSummaries.TotalPssKb | Measure-Object -Average).Average), 0) } else { $null }
    InteractionValid = $allSummaries.Count -gt 0 -and @($allSummaries.InteractionValid | Where-Object { $_ -ne $true }).Count -eq 0
    InteractionInvalidDevices = @($allSummaries | Where-Object { $_.InteractionValid -ne $true } | ForEach-Object { $_.VmIndex })
    Devices = $allSummaries
    CapturedAt = (Get-Date).ToString('o')
}
$aggregate | ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 -Path (Join-Path $OutputRoot 'summary.json')
if ($aggregate.InteractionValid -ne $true) {
    "PERF_INVALID phase=$Phase output=$OutputRoot devices=$($allSummaries.Count) invalidVmIndexes=$($aggregate.InteractionInvalidDevices -join ',')"
    "Interaction gate failed. Evidence: $OutputRoot\mumu-*\interaction-*.txt and interaction-*.xml. The run is NOT a performance pass."
    exit 2
}
"PERF_OK phase=$Phase output=$OutputRoot devices=$($allSummaries.Count) startupAvgMs=$($aggregate.StartupAvgMs) frameP95WorstMs=$($aggregate.FrameP95WorstMs) jankyPctWorst=$($aggregate.JankyPctWorst) pssAvgKb=$($aggregate.TotalPssAvgKb)"
