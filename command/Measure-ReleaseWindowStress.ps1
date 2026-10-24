<#
Multi-window UI probe for the dedicated Shizuku QA MuMu 2 (127.0.0.1:16448).

The installed package is not installed, built, or published by this script.
The shell core must already be running. All input is explicitly sent to
display 0, so a focused VirtualDisplay cannot steal host coordinates.

Each measured segment:
  fresh host UI check -> gfxinfo reset -> one input -> wait -> framestats
  -> fresh host UI check -> reset -> one restore input -> wait -> framestats
  -> fresh host UI check

No uiautomator dump occurs between a reset and its framestats capture. The
reported frame statistics are host Androiddesktop UI frames only; they are not
embedded app, capture, or video FPS. DisplayRefreshHz comes from dumpsys.

At least four real managed windows are opened: the built-in browser, the
built-in file manager, and at least two of the allowed system apps.
#>
param(
    [ValidateSet('127.0.0.1:16448')]
    [string]$Serial = '127.0.0.1:16448',
    [string]$PackageName = 'io.github.androiddesktop',
    [ValidateSet('release', 'debug')]
    [string]$Variant = 'release',
    [string[]]$ExternalPackages = @(
        'com.android.settings',
        'com.android.gallery3d',
        'com.android.documentsui'
    ),
    [string]$OutputDirectory = '',
    [ValidateRange(5, 120)]
    [int]$OpenTimeoutSeconds = 30
)

$ErrorActionPreference = 'Stop'
function U($v) { return [regex]::Unescape($v) }
$Minimize = U '\u6700\u5C0F\u5316'
$Close = U '\u5173\u95ED'
$LaunchpadClose = U '\u5173\u95ED\u542F\u52A8\u53F0'

$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$AdbPath = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$MuMuManager = 'D:/MuMuPlayer/nx_main/MuMuManager.exe'
$HostPackage = $PackageName.Trim()
$HostActivity = "$HostPackage/io.github.androiddesktop.MainActivity"
$AllowedExternal = @('com.android.settings', 'com.android.gallery3d', 'com.android.documentsui')
$ExplicitExternal = $PSBoundParameters.ContainsKey('ExternalPackages')
$RunId = [DateTimeOffset]::Now.ToUnixTimeMilliseconds().ToString()
$RemoteUi = "/sdcard/androiddesktop-window-stress-$RunId.xml"
$UiSequence = 0
$OutputDirectory = if ([string]::IsNullOrWhiteSpace($OutputDirectory)) {
    Join-Path $ProjectRoot "resource/test/release-window-stress-$RunId"
} elseif ([System.IO.Path]::IsPathRooted($OutputDirectory)) {
    [System.IO.Path]::GetFullPath($OutputDirectory)
} else {
    [System.IO.Path]::GetFullPath((Join-Path $ProjectRoot $OutputDirectory))
}
New-Item -ItemType Directory -Force -Path (Join-Path $OutputDirectory 'uiautomator') | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $OutputDirectory 'dumpsys') | Out-Null

function Save-Text($path, $value) {
    $text = if ($value -is [string]) { $value } else { $value | Out-String }
    Set-Content -LiteralPath $path -Value $text -Encoding utf8
}

function Adb([string[]]$arguments, [switch]$allowFailure) {
    $ErrorActionPreference = 'Continue'
    $output = & $AdbPath -P 5047 -s $Serial @arguments 2>&1
    $exitCode = $LASTEXITCODE
    if ($exitCode -ne 0 -and !$allowFailure) {
        throw "adb exit=${exitCode}: $($arguments -join ' ') :: $($output -join ' ')"
    }
    return @($output)
}

function Save-Dump($name, [string[]]$arguments) {
    $text = (Adb $arguments -allowFailure) -join "`n"
    Save-Text (Join-Path $OutputDirectory "dumpsys/$name.txt") $text
    return $text
}

function Test-HostRaw($raw) {
    return $raw -and (
        $raw.Contains('content-desc="androiddesktop-dock-launcher"') -or
        $raw.Contains('content-desc="androiddesktop-window-titlebar"') -or
        $raw.Contains("content-desc=`"$LaunchpadClose`"")
    )
}

function Get-RawUi {
    for ($i = 0; $i -lt 3; $i++) {
        Adb @('shell', 'rm', '-f', $RemoteUi) -allowFailure | Out-Null
        Adb @('shell', 'uiautomator', 'dump', $RemoteUi) -allowFailure | Out-Null
        $localUi = Join-Path $OutputDirectory 'ui-current.xml'
        if (Test-Path -LiteralPath $localUi) { Remove-Item -LiteralPath $localUi }
        Adb @('pull', $RemoteUi, $localUi) -allowFailure | Out-Null
        $raw = if (Test-Path -LiteralPath $localUi) { Get-Content -LiteralPath $localUi -Raw } else { $null }
        if ($raw -and $raw.Contains('<hierarchy')) { return $raw }
        Start-Sleep -Milliseconds 400
    }
    return $null
}

function Host-Ui($name) {
    $raw = Get-RawUi
    if (!(Test-HostRaw $raw)) {
        # A focused VirtualDisplay makes uiautomator dump the app tree. Bring the
        # existing singleTask host to display 0; its managed windows remain.
        Adb @('shell', 'am', 'start', '--display', '0', '-n', $HostActivity) -allowFailure | Out-Null
        Start-Sleep -Milliseconds 450
        $raw = Get-RawUi
    }
    if (!(Test-HostRaw $raw)) { throw "HOST_UI_UNAVAILABLE: $name" }
    $script:UiSequence++
    $safe = $name -replace '[^A-Za-z0-9._-]', '-'
    Save-Text (Join-Path $OutputDirectory ("uiautomator/{0:D3}-{1}.xml" -f $script:UiSequence, $safe)) $raw
    try { return [xml]$raw } catch { throw "HOST_UI_XML_INVALID: $name" }
}

function A($node, $name) {
    if ($null -eq $node) { return '' }
    return [string]$node.Attributes[$name].Value
}

function C($node) {
    $v = A $node 'bounds'
    if ($v -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { return $null }
    $left = [int]$Matches[1]; $top = [int]$Matches[2]
    $right = [int]$Matches[3]; $bottom = [int]$Matches[4]
    if ($right -le $left -or $bottom -le $top) { return $null }
    return [pscustomobject]@{
        X = [int](($left + $right) / 2)
        Y = [int](($top + $bottom) / 2)
    }
}

function N($doc, $description) {
    foreach ($node in $doc.SelectNodes('//node')) {
        if ((A $node 'content-desc') -eq $description -and $null -ne (C $node)) { return $node }
    }
    return $null
}

function Bars($doc) {
    $result = @()
    foreach ($bar in $doc.SelectNodes('//node')) {
        if ((A $bar 'content-desc') -ne 'androiddesktop-window-titlebar') { continue }
        if ($null -eq (C $bar)) { continue }
        $title = $bar.SelectSingleNode(".//node[@content-desc='androiddesktop-window-title']")
        $min = $bar.SelectSingleNode(".//node[@content-desc='$Minimize']")
        $closeButton = $bar.SelectSingleNode(".//node[@content-desc='$Close']")
        $label = (A $title 'text').Trim()
        if (!$label) { continue }
        $result += [pscustomobject]@{
            Label = $label
            TitlePoint = C $title
            MinPoint = if ($null -ne $min) { C $min } else { $null }
            ClosePoint = if ($null -ne $closeButton) { C $closeButton } else { $null }
        }
    }
    return $result
}

function Bar($doc, $label) {
    $found = @(Bars $doc | Where-Object { $_.Label -ceq $label })
    if ($found.Count -ne 1) { return $null }
    return $found[0]
}

function Previews($doc) {
    $result = @()
    foreach ($node in $doc.SelectNodes('//node')) {
        $description = A $node 'content-desc'
        if (!$description.StartsWith('androiddesktop-dock-preview-')) { continue }
        $point = C $node
        if ($null -ne $point) {
            $result += [pscustomobject]@{ Desc = $description; Point = $point }
        }
    }
    return $result
}

function PreviewFor($doc, $package) {
    return @(Previews $doc | Where-Object { $_.Desc.StartsWith("androiddesktop-dock-preview-$package") })
}

function Tile($doc, $package) {
    $suffix = "androiddesktop-launch-app-$package"
    foreach ($node in $doc.SelectNodes('//node')) {
        if ((A $node 'content-desc').EndsWith($suffix) -and $null -ne (C $node)) {
            return [pscustomobject]@{ Desc = A $node 'content-desc'; Point = C $node }
        }
    }
    return $null
}

function TileLabel($description) {
    $left = $description.Split([char]0x00B7)[0].Trim()
    $space = $left.IndexOf(' ')
    if ($space -lt 0) { return $left }
    return $left.Substring($space + 1).Trim()
}

function Tap($point, $name) {
    if ($null -eq $point) { throw "INPUT_POINT_MISSING: $name" }
    Adb @('shell', 'input', '-d', '0', 'swipe', [string]$point.X, [string]$point.Y,
        [string]$point.X, [string]$point.Y, '120') | Out-Null
}

function Keys([int[]]$codes) {
    $args = @('shell', 'input', '-d', '0', 'keyevent') + @($codes | ForEach-Object { [string]$_ })
    Adb $args | Out-Null
}

function TypeText($text) {
    Adb @('shell', 'input', '-d', '0', 'text', $text) | Out-Null
}

function LaunchpadOpen($doc) {
    return $null -ne (N $doc $LaunchpadClose)
}

function Wait-Bar($label, $name) {
    $deadline = (Get-Date).AddSeconds($OpenTimeoutSeconds)
    do {
        $doc = Host-Ui $name
        $bar = Bar $doc $label
        if ($null -ne $bar -and $null -ne $bar.MinPoint -and $null -ne $bar.ClosePoint) {
            return [pscustomobject]@{ Doc = $doc; Bar = $bar }
        }
        Start-Sleep -Milliseconds 600
    } while ((Get-Date) -lt $deadline)
    throw "WINDOW_TITLE_NOT_VISIBLE: $label"
}

function Open-App($target, $baselineTitles) {
    $doc = Host-Ui "before-$($target.Key)"
    if (LaunchpadOpen $doc) {
        Tap (C (N $doc $LaunchpadClose)) 'close-launchpad'
        Start-Sleep -Milliseconds 650
        $doc = Host-Ui "reset-$($target.Key)"
    }
    $dock = N $doc 'androiddesktop-dock-launcher'
    if ($null -eq $dock) { throw 'DOCK_LAUNCHER_MISSING' }
    Tap (C $dock) 'dock-launcher'
    Start-Sleep -Milliseconds 900
    $doc = Host-Ui "launchpad-$($target.Key)"
    $search = N $doc 'androiddesktop-launchpad-search'
    if ($null -eq $search) { throw 'LAUNCHPAD_SEARCH_MISSING' }
    Tap (C $search) 'launchpad-search'
    Keys @(123)
    Keys ([int[]](1..64 | ForEach-Object { 67 }))
    Start-Sleep -Milliseconds 180
    TypeText $target.Package
    Start-Sleep -Milliseconds 700
    $doc = Host-Ui "search-$($target.Key)"
    $search = N $doc 'androiddesktop-launchpad-search'
    if ($null -eq $search -or !(A $search 'text').Contains($target.Package)) {
        throw "LAUNCHPAD_SEARCH_NOT_APPLIED: $($target.Package)"
    }
    $tile = Tile $doc $target.Package
    if ($null -eq $tile) { throw "LAUNCHPAD_TILE_MISSING: $($target.Package)" }
    $label = TileLabel $tile.Desc
    if ($baselineTitles.ContainsKey($label) -and $baselineTitles[$label] -gt 0) {
        throw "BASELINE_TITLE_CONFLICT: $label"
    }
    Tap $tile.Point "tile-$($target.Package)"
    $prior = if ($script:createdTitles.ContainsKey($label)) { $script:createdTitles[$label] } else { 0 }
    $script:createdTitles[$label] = $prior + 1
    $waited = Wait-Bar $label "open-$($target.Key)"
    return [pscustomobject]@{
        Key = $target.Key; Kind = $target.Kind; Package = $target.Package
        Label = $label; Bar = $waited.Bar; Doc = $waited.Doc
    }
}

function Tasks($text) {
    $list = @()
    $display = -1
    $current = $null
    foreach ($line in $text -split "`n") {
        if ($line -match '^\s*Display #(\d+)') {
            $display = [int]$Matches[1]; $current = $null; continue
        }
        if ($line -match '\*\s*Task\{[^#]*#(\d+)\s+[^}]*?A=\d+:([^\s}]+)') {
            $current = [pscustomobject]@{
                TaskId = [int]$Matches[1]
                Affinity = $Matches[2]
                DisplayId = $display
                Visible = $line -match 'visible=true'
                Packages = [System.Collections.Generic.HashSet[string]]::new()
            }
            $list += $current
            continue
        }
        if ($null -ne $current -and $line -match 'ActivityRecord\{[^ ]+\s+u\d+\s+([^\s/]+)/([^\s}]+)\s+t(\d+)') {
            if ([int]$Matches[3] -eq $current.TaskId) { [void]$current.Packages.Add($Matches[1]) }
        }
    }
    return $list
}

function Virtuals($text) {
    $map = @{}
    foreach ($match in [regex]::Matches($text, "displayId=(\d+),\s*uniqueId='([^']+)'")) {
        $id = [int]$match.Groups[1].Value
        $unique = $match.Groups[2].Value
        if ($unique.StartsWith('virtual:') -and $unique.Contains('Androiddesktop-')) {
            $map[$id] = $unique
        }
    }
    return $map
}

function ExternalMap($opened) {
    $activities = Save-Dump 'activities' @('shell', 'dumpsys', 'activity', 'activities')
    $displays = Save-Dump 'display' @('shell', 'dumpsys', 'display')
    $tasks = Tasks $activities
    $virtual = Virtuals $displays
    $result = @{}
    foreach ($item in @($opened | Where-Object { $_.Kind -eq 'external' })) {
        $candidates = @($tasks | Where-Object {
            $virtual.ContainsKey($_.DisplayId) -and (
                $_.Affinity -eq $item.Package -or
                $_.Affinity.StartsWith("$($item.Package).") -or
                $_.Packages.Contains($item.Package)
            )
        })
        if ($candidates.Count -eq 0) { throw "TASK_DISPLAY_MAPPING_MISSING: $($item.Package)" }
        $picked = @($candidates | Where-Object { $_.Visible })[0]
        if ($null -eq $picked) { $picked = $candidates[0] }
        $result[$item.Package] = [pscustomobject]@{
            TaskId = $picked.TaskId
            DisplayId = $picked.DisplayId
            Virtual = $virtual[$picked.DisplayId]
        }
    }
    return $result
}

function Assert-Identity($expected, $current, $where) {
    foreach ($package in $expected.Keys) {
        if (!$current.ContainsKey($package)) { throw "TASK_IDENTITY_MISSING: $package ($where)" }
        $a = $expected[$package]; $b = $current[$package]
        if ($a.TaskId -ne $b.TaskId -or $a.DisplayId -ne $b.DisplayId -or $a.Virtual -ne $b.Virtual) {
            throw "TASK_IDENTITY_CHANGED: $package ($where) task=$($a.TaskId)/$($b.TaskId) display=$($a.DisplayId)/$($b.DisplayId)"
        }
    }
}

function Pss($target, $name) {
    $text = Save-Dump "meminfo-$name" @('shell', 'dumpsys', 'meminfo', $target)
    $value = if ($text -match 'No process found') {
        $null
    } elseif ($text -match '(?m)^\s*TOTAL PSS:\s*(\d+)') {
        [int]$Matches[1]
    } else {
        $null
    }
    return [pscustomobject]@{
        Target = $target
        PssKb = $value
        Status = if ($null -ne $value) { 'ok' } elseif ($text -match 'No process found') { 'no-process-found' } else { 'total-pss-missing' }
    }
}

function Percentile([double[]]$values, [double]$p) {
    if ($values.Count -eq 0) { return $null }
    $sorted = @($values | Sort-Object)
    $index = [Math]::Ceiling($p * $sorted.Count) - 1
    $index = [Math]::Max(0, [Math]::Min($sorted.Count - 1, $index))
    return [double]$sorted[$index]
}

function Frames($text, $name) {
    $header = $null
    $inside = $false
    $durations = [System.Collections.Generic.List[double]]::new()
    $flagsExcluded = 0
    $incomplete = 0
    foreach ($line in $text -split "`n") {
        if ($line.Trim() -eq '---PROFILEDATA---') {
            if ($inside) { break }
            $inside = $true
            continue
        }
        if (!$inside) { continue }
        if ($null -eq $header) {
            if ([string]::IsNullOrWhiteSpace($line)) { continue }
            $header = @($line.Trim().Split(',') | ForEach-Object { $_.Trim() })
            continue
        }
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        $cells = $line.Trim().Split(',')
        if ($cells.Count -lt $header.Count) { continue }
        $row = @{}
        for ($i = 0; $i -lt $header.Count; $i++) { $row[$header[$i]] = $cells[$i] }
        $flags = 0; $intended = [double]0; $completed = [double]0
        if (![int]::TryParse([string]$row['Flags'], [ref]$flags) -or $flags -ne 0) {
            $flagsExcluded++
            continue
        }
        if (![double]::TryParse([string]$row['IntendedVsync'], [ref]$intended) -or
            ![double]::TryParse([string]$row['FrameCompleted'], [ref]$completed) -or
            $intended -le 0 -or $completed -le 0 -or $completed -lt $intended) {
            $incomplete++
            continue
        }
        $durations.Add(($completed - $intended) / 1000000.0)
    }
    if ($null -eq $header -or !($header -contains 'Flags') -or
        !($header -contains 'IntendedVsync') -or !($header -contains 'FrameCompleted')) {
        throw "GFXINFO_HEADER_MISSING: $name"
    }
    if ($durations.Count -eq 0) {
        throw "GFXINFO_NO_VALID_FRAMES: $name flagsExcluded=$flagsExcluded incomplete=$incomplete"
    }
    $values = [double[]]$durations.ToArray()
    return [pscustomobject]@{
        FrameCount = $values.Count
        P50Ms = [Math]::Round((Percentile $values 0.50), 2)
        P95Ms = [Math]::Round((Percentile $values 0.95), 2)
        P99Ms = [Math]::Round((Percentile $values 0.99), 2)
        FlagsExcluded = $flagsExcluded
        IncompleteExcluded = $incomplete
        Durations = $values
    }
}

function DisplayRefreshHz($text) {
    if ($text -match 'uniqueId="local:[^"]+"[^\n]*?renderFrameRate\s+([\d.]+)') { return [double]$Matches[1] }
    if ($text -match 'uniqueId="local:[^"]+"[^\n]*?fps=([\d.]+)') { return [double]$Matches[1] }
    return $null
}

function Measure-Window($item, $expectedIdentity, $opened) {
    $doc = Host-Ui "measure-$($item.Key)-before"
    $bar = Bar $doc $item.Label
    $preview = @(PreviewFor $doc $item.Package)
    $running = N $doc "androiddesktop-dock-running-$($item.Package)@0"
    if ($preview.Count -gt 0 -or $null -ne $running -or $null -eq $bar -or $null -eq $bar.MinPoint) {
        if ($preview.Count -eq 1) { Tap $preview[0].Point "focus-dock-$($item.Label)" }
        elseif ($null -ne $running) { Tap (C $running) "focus-dock-$($item.Label)" }
        else { throw "FOCUS_TARGET_MISSING: $($item.Label)" }
        Start-Sleep -Milliseconds 650
        $doc = Host-Ui "measure-$($item.Key)-revealed"
        $bar = Bar $doc $item.Label
    }
    if ($null -eq $bar -or $null -eq $bar.MinPoint) { throw "MINIMIZE_BUTTON_MISSING: $($item.Label)" }
    Tap $bar.TitlePoint "focus-$($item.Label)"
    Start-Sleep -Milliseconds 450

    $doc = Host-Ui "measure-$($item.Key)-focused"
    $bar = Bar $doc $item.Label
    if ($null -eq $bar -or $null -eq $bar.MinPoint) { throw "MINIMIZE_BUTTON_LOST_AFTER_FOCUS: $($item.Label)" }
    Assert-Identity $expectedIdentity (ExternalMap $opened) "focus $($item.Label)"
    $before = @(PreviewFor $doc $item.Package)
    $beforeDesc = @($before | ForEach-Object { $_.Desc })

    Adb @('shell', 'dumpsys', 'gfxinfo', $HostPackage, 'reset') | Out-Null
    Tap $bar.MinPoint "minimize-$($item.Label)"
    Start-Sleep -Milliseconds 1600
    $minStats = Frames (Save-Dump "gfxinfo-minimize-$($item.Key)" @('shell', 'dumpsys', 'gfxinfo', $HostPackage, 'framestats')) "minimize-$($item.Key)"
    $doc = Host-Ui "measure-$($item.Key)-minimized"
    if ($null -ne (Bar $doc $item.Label)) { throw "MINIMIZE_DID_NOT_HIDE_TITLE: $($item.Label)" }
    $new = @(PreviewFor $doc $item.Package | Where-Object { $beforeDesc -notcontains $_.Desc })
    if ($new.Count -ne 1) { throw "DOCK_PREVIEW_NOT_CREATED: $($item.Label) new=$($new.Count)" }
    $script:createdPreviews.Add($new[0].Desc)
    if ($null -eq (N $doc 'androiddesktop-dock-minimized-windows')) {
        throw "DOCK_MINIMIZED_ROW_NOT_VISIBLE: $($item.Label)"
    }

    Adb @('shell', 'dumpsys', 'gfxinfo', $HostPackage, 'reset') | Out-Null
    Tap $new[0].Point "restore-$($item.Label)"
    Start-Sleep -Milliseconds 1600
    $restoreStats = Frames (Save-Dump "gfxinfo-restore-$($item.Key)" @('shell', 'dumpsys', 'gfxinfo', $HostPackage, 'framestats')) "restore-$($item.Key)"
    $doc = Host-Ui "measure-$($item.Key)-restored"
    if ($null -eq (Bar $doc $item.Label)) { throw "RESTORE_DID_NOT_SHOW_TITLE: $($item.Label)" }
    if (@(Previews $doc | Where-Object { $_.Desc -eq $new[0].Desc }).Count -gt 0) {
        throw "RESTORE_DID_NOT_REMOVE_PREVIEW: $($new[0].Desc)"
    }
    Assert-Identity $expectedIdentity (ExternalMap $opened) "restore $($item.Label)"
    return [pscustomobject]@{
        Key = $item.Key; Label = $item.Label; Package = $item.Package
        Minimize = $minStats; Restore = $restoreStats
    }
}

function Close-AllCreated([hashtable]$titles, [string[]]$previews) {
    # Only the labels and dock previews recorded as created by this run are
    # touched. Unrelated windows the user already had open are never closed.
    for ($i = 0; $i -lt 30; $i++) {
        $doc = Host-Ui "cleanup-$i"
        if (LaunchpadOpen $doc) {
            Tap (C (N $doc $LaunchpadClose)) 'cleanup-launchpad'
            Start-Sleep -Milliseconds 600
            continue
        }
        $entries = @(Bars $doc)
        $target = $null
        foreach ($label in @($titles.Keys)) {
            if ($titles[$label] -le 0) { continue }
            $base = if ($baselineTitles.ContainsKey($label)) { $baselineTitles[$label] } else { 0 }
            $hit = @($entries | Where-Object { $_.Label -ceq $label -and $null -ne $_.ClosePoint })
            if ($hit.Count -gt $base) { $target = $hit[0]; break }
        }
        if ($null -ne $target) {
            $item = @($script:opened | Where-Object { $_.Label -eq $target.Label }) | Select-Object -First 1
            $preview = if ($item) { @(PreviewFor $doc $item.Package) } else { @() }
            $running = if ($item) { N $doc "androiddesktop-dock-running-$($item.Package)@0" } else { $null }
            if ($preview.Count -eq 1) { Tap $preview[0].Point "cleanup-focus-$($target.Label)" }
            elseif ($null -ne $running) { Tap (C $running) "cleanup-focus-$($target.Label)" }
            else { Tap $target.TitlePoint "cleanup-focus-$($target.Label)" }
            Start-Sleep -Milliseconds 350
            $focused = Host-Ui "cleanup-focused-$i"
            $target = Bar $focused $target.Label
            if ($null -eq $target -or $null -eq $target.ClosePoint) { continue }
            Tap $target.ClosePoint "cleanup-$($target.Label)"
            Start-Sleep -Milliseconds 900
            $remaining = Host-Ui "cleanup-closed-$i"
            if ($null -eq (Bar $remaining $target.Label)) {
                $titles[$target.Label] = $titles[$target.Label] - 1
            }
            continue
        }
        $ownedPackages = @($script:opened | ForEach-Object Package)
        $created = @(Previews $doc | Where-Object {
            $description = $_.Desc
            ($previews -contains $description) -or (
                $baselinePreviews -notcontains $description -and
                @($ownedPackages | Where-Object { $description.StartsWith("androiddesktop-dock-preview-$_@") }).Count -gt 0
            )
        })
        if ($created.Count -gt 0) {
            Tap $created[0].Point 'cleanup-preview'
            Start-Sleep -Milliseconds 900
            continue
        }
        break
    }
    $doc = Host-Ui 'cleanup-final'
    $final = @(Bars $doc)
    $finalPreviews = @(Previews $doc | ForEach-Object { $_.Desc })
    foreach ($label in @($titles.Keys)) {
        $base = if ($baselineTitles.ContainsKey($label)) { $baselineTitles[$label] } else { 0 }
        if (@($final | Where-Object { $_.Label -ceq $label }).Count -gt $base) {
            throw "CREATED_WINDOW_REMAINS: $label"
        }
    }
    foreach ($description in $previews) {
        if ($finalPreviews -contains $description) { throw "CREATED_PREVIEW_REMAINS: $description" }
    }
    foreach ($label in $baselineTitles.Keys) {
        if (@($final | Where-Object { $_.Label -ceq $label }).Count -lt $baselineTitles[$label]) {
            throw "BASELINE_WINDOW_LOST: $label"
        }
    }
    foreach ($description in $baselinePreviews) {
        if ($finalPreviews -notcontains $description) { throw "BASELINE_PREVIEW_LOST: $description" }
    }
    return [pscustomobject]@{
        BaselinePreserved = $true
        RemainingTitles = @($final | ForEach-Object { $_.Label })
        RemainingPreviews = $finalPreviews
    }
}

$errors = [System.Collections.Generic.List[string]]::new()
$baselineTitles = @{}
$baselinePreviews = @()
$createdTitles = @{}
$createdPreviews = [System.Collections.Generic.List[string]]::new()
$deviceVerified = $false
$baselineCaptured = $false
$opened = @()
$segments = @()
$pssOpen = [ordered]@{}
$displayRefresh = $null
$corePid = $null
$cleanup = $null
$summary = [ordered]@{ Passed = $false; Errors = @() }

try {
    $ErrorActionPreference = 'Continue'
    $mumuRaw = (& $MuMuManager info -v 2 2>&1) -join "`n"
    $ErrorActionPreference = 'Stop'
    $mumu = $mumuRaw | ConvertFrom-Json
    if ([string]$mumu.created_timestamp -ne '1792820406245259' -or [int]$mumu.adb_port -ne 16448 -or
        $mumu.name -ne 'Androiddesktop-Shizuku-QA' -or $mumu.is_android_started -ne $true) {
        throw 'MUMU_INSTANCE_MISMATCH'
    }
    Save-Text (Join-Path $OutputDirectory 'mumu-info.json') $mumuRaw
    Adb @('connect', $Serial) | Out-Null
    if (((Adb @('get-state')) -join '').Trim() -ne 'device') { throw 'ADB_NOT_READY' }

    $pkgDump = Save-Dump 'package-host' @('shell', 'dumpsys', 'package', $HostPackage)
    if (((Adb @('shell', 'pm', 'path', $HostPackage) -allowFailure) -join '') -notmatch 'package:') {
        throw 'HOST_PACKAGE_NOT_INSTALLED'
    }
    $debuggable = $pkgDump -match '(?:pkgFlags|flags)=\[[^\]]*DEBUGGABLE'
    if ($debuggable -ne ($Variant -eq 'debug')) { throw 'HOST_PACKAGE_VARIANT_MISMATCH' }
    $coreNames = @('adesktop_core', "${HostPackage}:desktop_core")
    $corePattern = '^\s*(\d+)\s+(0|1000|2000)\s+(' + (($coreNames | ForEach-Object { [regex]::Escape($_) }) -join '|') + ')\s*$'
    $coreLine = @((Adb @('shell', 'ps', '-A', '-o', 'PID,UID,NAME') -allowFailure) | Where-Object {
        $_ -match $corePattern
    })
    if ($coreLine.Count -ne 1) { throw 'CORE_NOT_RUNNING: expected one current host core process.' }
    if ($coreLine[0] -match $corePattern) { $corePid = [int]$Matches[1] }
    $deviceVerified = $true

    $requested = @($ExternalPackages | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } |
        Where-Object { $_ } | Select-Object -Unique)
    foreach ($package in $requested) {
        if ($AllowedExternal -notcontains $package) { throw "EXTERNAL_PACKAGE_NOT_ALLOWED: $package" }
    }
    $external = @()
    $rejected = @()
    foreach ($package in $requested) {
        $resolved = (Adb @('shell', 'cmd', 'package', 'resolve-activity', '--brief',
            '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER', $package) -allowFailure) -join "`n"
        if ($resolved -notmatch '(?m)^\s*' + [regex]::Escape($package) + '/\S+\s*$') {
            $rejected += $package
            continue
        }
        $external += [pscustomobject]@{ Key = "external-$package"; Kind = 'external'; Package = $package }
    }
    if ($rejected.Count -gt 0 -and $ExplicitExternal) { throw "EXPLICIT_EXTERNAL_UNAVAILABLE: $($rejected -join ',')" }
    if ($external.Count -lt 2) { throw "INSUFFICIENT_SYSTEM_APPS: got $($external.Count)" }
    $targets = @(
        [pscustomobject]@{ Key = 'builtin-browser'; Kind = 'builtin'; Package = 'io.github.androiddesktop.internal.browser' },
        [pscustomobject]@{ Key = 'builtin-files'; Kind = 'builtin'; Package = 'io.github.androiddesktop.internal.files' }
    ) + $external

    $doc = Host-Ui 'baseline'
    if (LaunchpadOpen $doc) {
        Tap (C (N $doc $LaunchpadClose)) 'baseline-close-launchpad'
        Start-Sleep -Milliseconds 650
        $doc = Host-Ui 'baseline-clean'
    }
    foreach ($bar in @(Bars $doc)) {
        if (!$baselineTitles.ContainsKey($bar.Label)) { $baselineTitles[$bar.Label] = 0 }
        $baselineTitles[$bar.Label]++
    }
    $baselinePreviews = @(Previews $doc | ForEach-Object { $_.Desc })
    $baselineCaptured = $true

    foreach ($target in $targets) { $opened += Open-App $target $baselineTitles }
    if ($opened.Count -lt 4) { throw "WINDOW_COUNT_TOO_LOW: $($opened.Count)" }
    $identity = ExternalMap $opened
    if ($identity.Keys.Count -lt 2) { throw 'MANAGED_DISPLAY_COUNT_TOO_LOW' }

    $pssOpen['host'] = Pss $HostPackage 'host-open'
    $pssOpen['core'] = Pss ([string]$corePid) 'core-open'
    foreach ($item in @($opened | Where-Object { $_.Kind -eq 'external' })) {
        $pssOpen[$item.Package] = Pss $item.Package "app-$($item.Key)-open"
    }
    foreach ($key in $pssOpen.Keys) {
        if ($pssOpen[$key].Status -ne 'ok') { throw "PSS_MISSING: $key $($pssOpen[$key].Status)" }
    }
    $displayRefresh = DisplayRefreshHz (Save-Dump 'display-base' @('shell', 'dumpsys', 'display'))
    if ($null -eq $displayRefresh) { throw 'DISPLAY_REFRESH_UNPARSED' }

    foreach ($item in $opened) { $segments += Measure-Window $item $identity $opened }
    $cleanup = Close-AllCreated $createdTitles $createdPreviews.ToArray()
} catch {
    $errors.Add($_.Exception.Message)
} finally {
    if ($null -eq $cleanup) {
        if ($deviceVerified -and $baselineCaptured) {
            try { $cleanup = Close-AllCreated $createdTitles $createdPreviews.ToArray() }
            catch { $errors.Add("CLEANUP: $($_.Exception.Message)") }
        } else {
            $errors.Add('CLEANUP_SKIPPED: device identity and baseline were not both established; no window was touched.')
        }
    }
}

$allDurations = @()
foreach ($segment in $segments) {
    $allDurations += $segment.Minimize.Durations
    $allDurations += $segment.Restore.Durations
}
$aggregate = $null
if ($allDurations.Count -gt 0) {
    $values = [double[]]$allDurations
    $aggregate = [ordered]@{
        FrameCount = $values.Count
        P50Ms = [Math]::Round((Percentile $values 0.50), 2)
        P95Ms = [Math]::Round((Percentile $values 0.95), 2)
        P99Ms = [Math]::Round((Percentile $values 0.99), 2)
        FlagsExcluded = ($segments | ForEach-Object { $_.Minimize.FlagsExcluded + $_.Restore.FlagsExcluded } | Measure-Object -Sum).Sum
        IncompleteExcluded = ($segments | ForEach-Object { $_.Minimize.IncompleteExcluded + $_.Restore.IncompleteExcluded } | Measure-Object -Sum).Sum
    }
}

$summary.Passed = $errors.Count -eq 0 -and $null -ne $cleanup -and $cleanup.BaselinePreserved -and $segments.Count -ge 4
$summary.CapturedAt = (Get-Date).ToString('o')
$summary.Errors = @($errors)
$summary.Serial = $Serial
$summary.Variant = $Variant
$summary.PackageName = $HostPackage
$summary.VersionName = if ($pkgDump -match '(?m)^\s*versionName=(\S+)') { $Matches[1] } else { $null }
$summary.CorePid = $corePid
$summary.Targets = $targets
$summary.WindowCount = $opened.Count
$summary.ExternalWindows = @($opened | Where-Object { $_.Kind -eq 'external' }).Count
$summary.Baseline = [ordered]@{ Titles = $baselineTitles; Previews = $baselinePreviews }
$summary.DisplayRefreshHz = $displayRefresh
$summary.Segments = @($segments | ForEach-Object {
    [ordered]@{
        Key = $_.Key; Label = $_.Label; Package = $_.Package
        Minimize = [ordered]@{ Frames = $_.Minimize.FrameCount; P50Ms = $_.Minimize.P50Ms; P95Ms = $_.Minimize.P95Ms; P99Ms = $_.Minimize.P99Ms }
        Restore = [ordered]@{ Frames = $_.Restore.FrameCount; P50Ms = $_.Restore.P50Ms; P95Ms = $_.Restore.P95Ms; P99Ms = $_.Restore.P99Ms }
    }
})
$summary.FrameAggregate = $aggregate
$summary.PssWhileWindowsOpenKb = [ordered]@{}
foreach ($key in $pssOpen.Keys) { $summary.PssWhileWindowsOpenKb[$key] = $pssOpen[$key].PssKb }
$summary.PssAfterCleanupKb = [ordered]@{
    host = (Pss $HostPackage 'host-final').PssKb
    core = (Pss ([string]$corePid) 'core-final').PssKb
}
$summary.Cleanup = if ($null -ne $cleanup) {
    [ordered]@{ BaselinePreserved = $cleanup.BaselinePreserved; RemainingTitles = $cleanup.RemainingTitles }
} else {
    $null
}
$summary.MeasurementScope = 'Androiddesktop host UI frames from gfxinfo framestats. Not embedded app, capture, or video FPS.'
Save-Text (Join-Path $OutputDirectory 'summary.json') ($summary | ConvertTo-Json -Depth 10)

if ($summary.Passed) {
    "WINDOW_STRESS_OK windows=$($opened.Count) external=$($summary.ExternalWindows) segments=$($segments.Count) $($aggregate | ConvertTo-Json -Compress) displayRefresh=$displayRefresh output=$OutputDirectory"
    exit 0
}
"WINDOW_STRESS_FAIL output=$OutputDirectory errors=$($errors -join ' | ')"
exit 2
