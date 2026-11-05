<#
Controlled, local-only probe for the already installed release on the selected target.
No installs, settings changes, app force-stop, token access, or core commands.
Official Perfetto examples adapted (Apache-2.0):
https://github.com/google/perfetto/blob/main/test/configs/scheduling.cfg
https://github.com/google/perfetto/blob/main/test/configs/atrace.cfg
The gfx reset/input/framestats separation follows Measure-ReleaseWindowStress.ps1.
Use -ReplayPlan <baseline/workload.json> to replay the exact coordinates/timing.
Only host UI frames are scored. Embedded application/video FPS is not measured.
#>
param(
    [Parameter(Mandatory)][string]$Serial,
    [Parameter(Mandatory)][ValidateSet('PhoneBRQ','MuMuQA2')][string]$TargetProfile,
    [Parameter(Mandatory)][ValidateNotNullOrEmpty()][string]$ExpectedVersionName,
    [Parameter(Mandatory)][ValidateNotNullOrEmpty()][string]$DocumentTitle,
    [string]$MuMuCreationId = '',
    [ValidateSet('baseline','after')][string]$Phase = 'baseline',
    [string]$OutputDirectory = '',
    [string]$ReplayPlan = '',
    [ValidateSet('all','same-focus-12','switch-8-roundtrips','minimize-restore-3')][string]$Segment = 'all'
)
$ErrorActionPreference = 'Stop'
$adb = 'D:\vibecoding\sdk\android\platform-tools\adb.exe'
$package = 'io.github.androiddesktop'
$document = $DocumentTitle
$settings = '设置'
$runId = Get-Date -Format 'yyyyMMdd-HHmmss'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (!$OutputDirectory) { $OutputDirectory = Join-Path $root "verification/performance-controlled/$Phase-$runId" }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$remoteUi = "/sdcard/androiddesktop-phone-perf-$runId.xml"
$measuring = $false
$sequence = 0
$results = @()
$selectedNames = if($Segment -eq 'all') { @('same-focus-12','switch-8-roundtrips','minimize-restore-3') } else { @($Segment) }
$errors = [Collections.Generic.List[string]]::new()
$original = $null
$plan = $null
$deviceVerified = $false
$remoteConfig = $null
$remoteTraces = [Collections.Generic.List[string]]::new()
$runningTraceProcess = $null
$traceStartedUnknown = $false
$initialFocus = $null
$restoreDescription = $null

function Save($name, $value) {
    $value | Set-Content -LiteralPath (Join-Path $OutputDirectory $name) -Encoding utf8
}
function Json($name, $value) { Save $name (ConvertTo-Json -InputObject $value -Depth 15) }
function Adb([string[]]$arguments, [switch]$AllowFailure) {
    $value = & $adb -P 5047 -s $Serial @arguments 2>&1
    if ($LASTEXITCODE -ne 0 -and !$AllowFailure) { throw "ADB_FAILED: $($arguments -join ' ') :: $($value -join ' ')" }
    return ($value -join "`n")
}
function Point($bounds) {
    if ($bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw "BOUNDS_INVALID: $bounds" }
    $l=[int]$Matches[1]; $t=[int]$Matches[2]; $r=[int]$Matches[3]; $b=[int]$Matches[4]
    if ($r -le $l -or $b -le $t) { return $null }
    return [pscustomobject]@{X=[int](($l+$r)/2); Y=[int](($t+$b)/2)}
}
function Tap($point) {
    if ($null -eq $point) { throw 'INPUT_POINT_MISSING' }
    Adb @('shell','input','touchscreen','-d','0','swipe',"$($point.X)","$($point.Y)","$($point.X)","$($point.Y)",'80') | Out-Null
}
function Ui($name) {
    if ($script:measuring) { throw 'UI_DUMP_INSIDE_MEASUREMENT' }
    $script:sequence++
    $safeName=$name -replace '[^A-Za-z0-9._-]', '-'
    Adb @('shell','rm','-f',$remoteUi) | Out-Null
    $dump=Adb @('shell','uiautomator','dump',$remoteUi) -AllowFailure
    Save ("ui-{0:D3}-$safeName-dump.txt" -f $script:sequence) $dump
    $raw = Adb @('shell','cat',$remoteUi)
    Save ("ui-{0:D3}-$safeName.xml" -f $script:sequence) $raw
    try { $ui=[xml]$raw } catch { throw "HOST_UI_XML_INVALID: $name" }
    if($ui.DocumentElement.Name -ne 'hierarchy' -or !$ui.SelectSingleNode('//node[@content-desc="androiddesktop-window-titlebar"]')) {
        throw "HOST_UI_UNAVAILABLE: $name"
    }
    return $ui
}
function Bars($ui) {
    $items = foreach ($bar in $ui.SelectNodes('//node[@content-desc="androiddesktop-window-titlebar"]')) {
        $title = $bar.SelectSingleNode('.//node[@content-desc="androiddesktop-window-title"]')
        $min = $bar.SelectSingleNode('.//node[@content-desc="最小化"]')
        if (!$title -or !(Point $bar.bounds)) { continue }
        [pscustomobject]@{
            Label=[string]$title.text; Bounds=[string]$bar.ParentNode.bounds
            BarBounds=[string]$bar.bounds; TitlePoint=Point $title.bounds
            MinPoint=if ($min) {Point $min.bounds} else {$null}
        }
    }
    return @($items | Sort-Object Label)
}
function FindBar($state, $label) {
    $found = @($state.Windows | Where-Object Label -CEQ $label)
    if ($found.Count -ne 1) { throw "UNIQUE_WINDOW_REQUIRED: $label count=$($found.Count)" }
    return $found[0]
}
function State($name) {
    $ui = Ui $name
    $previews = @($ui.SelectNodes('//node') | Where-Object { $_.'content-desc' -like 'androiddesktop-dock-preview-*' } |
        ForEach-Object { [pscustomobject]@{Desc=[string]$_.'content-desc'; Point=Point $_.bounds} } | Sort-Object Desc)
    $chips = @($ui.SelectNodes('//node') | Where-Object { $_.'content-desc' -like '切换到 *' -or $_.'content-desc' -like '*，当前焦点' } |
        ForEach-Object { [pscustomobject]@{Desc=[string]$_.'content-desc'; Point=Point $_.bounds} })
    $focus = @($chips | Where-Object { $_.Desc -like '*，当前焦点' } |
        ForEach-Object { $_.Desc.Replace('，当前焦点','') })
    return [pscustomobject]@{Windows=@(Bars $ui); Previews=$previews; Focus=$focus; Chips=$chips}
}
function PreviewIds($state) { return (@($state.Previews.Desc) -join '|') }
function SemanticPreviews($state) {
    return (@($state.Previews.Desc | ForEach-Object {$_ -replace '-\d+$',''} | Group-Object | Sort-Object Name |
        ForEach-Object {"$($_.Name):$($_.Count)"}) -join '|')
}
function ChipPoint($state, $label) {
    $items=@($state.Chips | Where-Object { $_.Desc -in @("切换到 $label", "$label，当前焦点") })
    if($items.Count -ne 1 -or !$items[0].Point) {throw "UNIQUE_CHIP_REQUIRED: $label count=$($items.Count)"}
    return $items[0].Point
}
function AssertFocus($state, $label, $name) {
    if (@($state.Focus).Count -ne 1 -or $state.Focus[0] -cne $label) {throw "FOCUS_MISMATCH: $name expected=$label actual=$($state.Focus -join ',')"}
}
function Edges([string]$bounds) {
    if ($bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {throw "BOUNDS_INVALID: $bounds"}
    return @([int]$Matches[1],[int]$Matches[2],[int]$Matches[3],[int]$Matches[4])
}
function AssertGeometry($expected, $actual, $name) {
    if (@($expected).Count -ne @($actual).Count) {throw "WINDOW_COUNT_CHANGED: $name"}
    foreach($item in $expected) {
        $found=@($actual | Where-Object Label -CEQ $item.Label)
        if($found.Count -ne 1) {throw "UNIQUE_WINDOW_REQUIRED: $name $($item.Label) count=$($found.Count)"}
        foreach($field in @('Bounds','BarBounds')) {
            $a=Edges $item.$field; $b=Edges $found[0].$field
            $delta=@(for($i=0;$i -lt 4;$i++){[int]$b[$i]-[int]$a[$i]})
            Write-Host "GEOMETRY_DELTA: $name $($item.Label) $field delta=$($delta -join ',')"
            if(@($delta | Where-Object { [Math]::Abs($_) -gt 1 }).Count) {throw "WINDOW_GEOMETRY_CHANGED: $name $($item.Label) $field delta=$($delta -join ',')"}
        }
    }
}
function AssertRestored($expected, $actual, $name) {
    AssertGeometry $expected.Windows $actual.Windows $name
    if ((PreviewIds $expected) -cne (PreviewIds $actual)) {throw "BASELINE_PREVIEWS_CHANGED: $name"}
    if (($expected.Focus -join '|') -cne ($actual.Focus -join '|')) {throw "FOCUS_MISMATCH: $name expected=$($expected.Focus -join ',') actual=$($actual.Focus -join ',')"}
    foreach($label in @($settings,$document)) {AssertPoint (ChipPoint $expected $label) (ChipPoint $actual $label) "$name-chip-$label"}
}
function AssertPoint($expected, $actual, $name) {
    $dx=[int]$actual.X-[int]$expected.X; $dy=[int]$actual.Y-[int]$expected.Y
    if([Math]::Abs($dx) -gt 1 -or [Math]::Abs($dy) -gt 1) {throw "REPLAY_POINT_CHANGED: $name dx=$dx dy=$dy"}
}
function DismissRationale {
    $ui=Ui 'notification-check'
    $dialogs=@($ui.SelectNodes('//node') | Where-Object { $_.'content-desc' -eq 'Material 3 弹窗：无线调试通知权限' })
    if(!$dialogs.Count) {return}
    if($dialogs.Count -ne 1) {throw 'NOTIFICATION_RATIONALE_NOT_UNIQUE'}
    $buttons=@($dialogs[0].SelectNodes('.//node') | Where-Object { $_.text -ceq '暂不允许' -and (Point $_.bounds) })
    if($buttons.Count -ne 1) {throw 'NOTIFICATION_DISMISS_NOT_UNIQUE'}
    Tap (Point $buttons[0].bounds)
    $deadline=[Diagnostics.Stopwatch]::StartNew()
    do {
        Start-Sleep -Milliseconds 200
        $ui=Ui 'notification-dismissed'
        $remaining=@($ui.SelectNodes('//node') | Where-Object { $_.'content-desc' -eq 'Material 3 弹窗：无线调试通知权限' })
        if(!$remaining.Count) {return}
    } while($deadline.ElapsedMilliseconds -lt 10000)
    throw 'NOTIFICATION_RATIONALE_STILL_VISIBLE'
}
function Identity($name) {
    $activities = Adb @('shell','dumpsys','activity','activities')
    $display = Adb @('shell','dumpsys','display')
    Save "$name-activities.txt" $activities
    Save "$name-display.txt" $display
    $displayId = -1; $taskId = -1
    foreach ($line in ($activities -split "`n")) {
        if ($line -match '^\s*Display #(\d+)') { $displayId=[int]$Matches[1] }
        if ($displayId -gt 0 -and $line -match 'ActivityRecord\{[^}]*com\.android\.settings/[^ ]+\s+t(\d+)') { $taskId=[int]$Matches[1]; break }
    }
    if ($taskId -lt 0) { throw 'SETTINGS_LIVE_TASK_MISSING' }
    $match = [regex]::Match($display, '(?m)^\s*mBaseDisplayInfo=DisplayInfo\{"Androiddesktop-[^"\r\n]+",\s*displayId\s+'+$displayId+',[^\r\n]*?\breal\s+(\d+)\s+x\s+(\d+)[^\r\n]*')
    if (!$match.Success) { throw 'SETTINGS_VIRTUAL_DISPLAY_MISSING' }
    $displayLine=$match.Value
    $density=[regex]::Match($displayLine,'(?:density|densityDpi|logicalDensityDpi)\s*[=:]?\s*(\d+)')
    if(!$density.Success) {throw 'SETTINGS_VIRTUAL_DISPLAY_DENSITY_MISSING'}
    return [pscustomobject]@{DisplayId=$displayId;TaskId=$taskId;Width=[int]$match.Groups[1].Value;Height=[int]$match.Groups[2].Value;Density=[int]$density.Groups[1].Value}
}
function AssertIdentity($expected, $actual, $name) {
    foreach ($field in @('DisplayId','TaskId','Width','Height','Density')) {
        if ($expected.$field -ne $actual.$field) { throw "SETTINGS_IDENTITY_CHANGED: $name $field" }
    }
}
function HostDisplayConfig {
    $size=(Adb @('shell','wm','size')).Trim()
    $density=(Adb @('shell','wm','density')).Trim()
    if($size -notmatch 'Physical size:\s*\d+x\d+' -or $density -notmatch 'Physical density:\s*\d+') {
        throw 'HOST_DISPLAY_CONFIG_UNPARSED'
    }
    $config=[pscustomobject]@{
        WmSize=$size
        WmDensity=$density
        FontScale=(Adb @('shell','settings','get','system','font_scale')).Trim()
        WindowAnimationScale=(Adb @('shell','settings','get','global','window_animation_scale')).Trim()
        TransitionAnimationScale=(Adb @('shell','settings','get','global','transition_animation_scale')).Trim()
        AnimatorDurationScale=(Adb @('shell','settings','get','global','animator_duration_scale')).Trim()
    }
    foreach($field in @('FontScale','WindowAnimationScale','TransitionAnimationScale','AnimatorDurationScale')) {
        if([string]::IsNullOrWhiteSpace($config.$field)) {throw "HOST_DISPLAY_CONFIG_MISSING: $field"}
    }
    return $config
}
function Cpu($name) {
    $values = foreach ($thread in $script:threads) {
        $line = Adb @('shell','cat',"/proc/$hostProcess/task/$($thread.Tid)/stat")
        Save "$name-$($thread.Name)-stat.txt" $line
        $cells = $line.Substring($line.LastIndexOf(')')+2).Split(' ',[StringSplitOptions]::RemoveEmptyEntries)
        [pscustomobject]@{Name=$thread.Name;Tid=$thread.Tid;StartTime=[long]$cells[19];Ticks=([long]$cells[11]+[long]$cells[12])}
    }
    return @($values)
}
function Frames($text) {
    $inside=$false; $header=$null; $flags=0; $incomplete=0
    $values=[Collections.Generic.List[double]]::new()
    foreach ($line in ($text -split "`n")) {
        if ($line.Trim() -eq '---PROFILEDATA---') { if ($inside) {break}; $inside=$true; continue }
        if (!$inside -or !$line.Trim()) {continue}
        if ($null -eq $header) { $header=$line.Trim().Split(','); continue }
        $cells=$line.Trim().Split(','); if ($cells.Count -lt $header.Count) {continue}
        $row=@{}; for($i=0;$i -lt $header.Count;$i++) {$row[$header[$i]]=$cells[$i]}
        if ([int]$row.Flags -ne 0) {$flags++; continue}
        $a=[double]$row.IntendedVsync; $b=[double]$row.FrameCompleted
        if ($a -le 0 -or $b -lt $a -or $b -eq 9223372036854775807) {$incomplete++; continue}
        $values.Add(($b-$a)/1000000)
    }
    if (!$header -or 'FrameCompleted' -notin $header) {throw 'FRAMESTATS_HEADER_MISSING'}
    $sorted=@($values | Sort-Object)
    $percentiles=@{}; foreach($p in @(50,95,99)) {
        $percentiles["P${p}Ms"]=if($sorted.Count) {[Math]::Round($sorted[[Math]::Ceiling($p*$sorted.Count/100)-1],3)} else {$null}
    }
    return [pscustomobject]@{Count=$values.Count;P50Ms=$percentiles.P50Ms;P95Ms=$percentiles.P95Ms;P99Ms=$percentiles.P99Ms;FlagsExcluded=$flags;IncompleteExcluded=$incomplete;DurationsMs=$values.ToArray()}
}
function Action($point, $at, $label) { return [pscustomobject]@{AtMs=$at;Point=$point;Label=$label;DurationMs=80} }
function AssertProcess($sample, $name) {
    $current=(Adb @('shell','pidof',$package)).Trim()
    if($current -ne "$hostProcess") {throw "HOST_PID_CHANGED: $name"}
    foreach($thread in $script:threadBaseline) {
        $item=@($sample | Where-Object Tid -EQ $thread.Tid)
        if($item.Count -ne 1 -or $item[0].StartTime -ne $thread.StartTime) {throw "THREAD_IDENTITY_CHANGED: $name $($thread.Name)"}
    }
}
function FocusWindow($state, $label, $name) {
    if(@($state.Focus).Count -ne 1) {throw "FOCUS_NOT_UNIQUE: $name"}
    if($state.Focus[0] -cne $label) {
        Tap (ChipPoint $state $label)
        Start-Sleep -Milliseconds 900
        $state=State $name
    }
    AssertFocus $state $label $name
    return $state
}
function Invoke-WindowSegment($segment) {
    Write-Host "SEGMENT_PREPARE $($segment.Name)"
    $before=State "$($segment.Name)-prepare"
    $before=FocusWindow $before $segment.StartFocus "$($segment.Name)-focus"
    $expected=if($segment.StartFocus -ceq $settings) {$settingsState} else {$documentState}
    AssertRestored $expected $before "$($segment.Name)-before"
    AssertIdentity $identity (Identity "$($segment.Name)-before") "$($segment.Name)-before"
    $remoteTrace="/data/misc/perfetto-traces/androiddesktop-$runId-$($segment.Name).perfetto-trace"
    $remoteTraces.Add($remoteTrace)
    $traceStart=[Diagnostics.Stopwatch]::StartNew()
    $oldTracePids=@((Adb @('shell','pidof','perfetto') -AllowFailure).Trim() -split '\s+' | Where-Object {$_ -match '^\d+$'})
    $script:traceStartedUnknown=$true
    Save "$($segment.Name)-perfetto-start.txt" (Adb @('shell','perfetto','--background','--txt','-c',$remoteConfig,'-o',$remoteTrace))
    $newTracePids=@((Adb @('shell','pidof','perfetto')).Trim() -split '\s+' | Where-Object {$_ -match '^\d+$' -and $_ -notin $oldTracePids})
    if($newTracePids.Count -ne 1) {throw 'TRACE_PROCESS_NOT_UNIQUE'}
    $script:runningTraceProcess=[int]$newTracePids[0]
    $script:traceStartedUnknown=$false
    Save "$($segment.Name)-trace-pid.txt" $script:runningTraceProcess
    Start-Sleep -Milliseconds 500
    $script:measuring=$true
    $cpuClock=[Diagnostics.Stopwatch]::StartNew()
    $cpuBefore=Cpu "$($segment.Name)-before"
    AssertProcess $cpuBefore "$($segment.Name)-before"
    Adb @('shell','dumpsys','gfxinfo',$package,'reset') | Out-Null
    $clock=[Diagnostics.Stopwatch]::StartNew()
    $actual=[Collections.Generic.List[object]]::new()
    foreach($action in $segment.Actions) {
        $wait=[int]($action.AtMs-$clock.ElapsedMilliseconds)
        if($wait -gt 0) {Start-Sleep -Milliseconds $wait}
        $at=$clock.ElapsedMilliseconds
        Tap $action.Point
        $actual.Add([pscustomobject]@{Label=$action.Label;PlannedMs=$action.AtMs;ActualMs=$at;DurationMs=80})
    }
    $wait=[int](18000-$clock.ElapsedMilliseconds); if($wait -gt 0) {Start-Sleep -Milliseconds $wait}
    $frameText=Adb @('shell','dumpsys','gfxinfo',$package,'framestats')
    $measurementMs=$clock.ElapsedMilliseconds
    Save "$($segment.Name)-framestats.txt" $frameText
    $cpuAfter=Cpu "$($segment.Name)-after"
    $cpuWallMs=$cpuClock.ElapsedMilliseconds
    AssertProcess $cpuAfter "$($segment.Name)-after"
    $script:measuring=$false
    do {
        $traceRunning=(Adb @('shell',"if [ -d /proc/$script:runningTraceProcess ]; then echo running; else echo completed; fi")).Trim() -eq 'running'
        if($traceRunning) {Start-Sleep -Milliseconds 250}
        if($traceStart.ElapsedMilliseconds -gt 40000 -and $traceRunning) {throw 'TRACE_PROCESS_STILL_RUNNING_NO_RESTART'}
    } while($traceRunning)
    $script:runningTraceProcess=$null
    $localTrace=Join-Path $OutputDirectory "$($segment.Name).perfetto-trace"
    Adb @('pull',$remoteTrace,$localTrace) | Out-Null
    if((Get-Item -LiteralPath $localTrace).Length -lt 1024) {throw 'TRACE_EMPTY'}
    $after=State "$($segment.Name)-after"
    AssertRestored $expected $after "$($segment.Name)-after"
    AssertIdentity $identity (Identity "$($segment.Name)-after") "$($segment.Name)-after"
    $cpu=foreach($b in $cpuBefore) {
        $end=$cpuAfter|Where-Object Tid -EQ $b.Tid
        [pscustomobject]@{Name=$b.Name;Tid=$b.Tid;StartTime=$b.StartTime;CpuMs=1000*($end.Ticks-$b.Ticks)/$clockTicks}
    }
    $frames=Frames $frameText
    $result=[pscustomobject]@{Name=$segment.Name;Valid=$true;MeasurementMs=$measurementMs;CpuWallMs=$cpuWallMs;Frames=$frames;ThreadCpu=@($cpu);Actions=$actual.ToArray();Trace=$localTrace;TraceBytes=(Get-Item -LiteralPath $localTrace).Length;TraceContents='not inspected';FocusSequence='requires Perfetto analysis'}
    Json "$($segment.Name)-summary.json" $result
    Write-Host "SEGMENT_VALID $($segment.Name) frames=$($frames.Count) p95=$($frames.P95Ms) traceBytes=$($result.TraceBytes)"
    return $result
}

try {
    if($Phase -eq 'after' -and !$ReplayPlan) {throw 'AFTER_REQUIRES_REPLAY_PLAN'}
    if([string]::IsNullOrWhiteSpace($document) -or $document -ceq $settings -or !$document.EndsWith('.docx',[StringComparison]::OrdinalIgnoreCase)) {throw 'UNIQUE_DOCX_TITLE_REQUIRED'}
    if($TargetProfile -eq 'MuMuQA2') {
        if($Serial -cne '127.0.0.1:16448' -or [string]::IsNullOrWhiteSpace($MuMuCreationId)) {throw 'QA2_IDENTITY_PARAMETERS_REQUIRED'}
        $mumuRaw=(& 'D:/MuMuPlayer/nx_main/MuMuManager.exe' info -v 2 2>&1) -join "`n"
        if($LASTEXITCODE -ne 0) {throw 'QA2_MANAGER_INFO_FAILED'}
        $mumu=$mumuRaw | ConvertFrom-Json
        if([string]$mumu.created_timestamp -cne $MuMuCreationId -or [int]$mumu.adb_port -ne 16448 -or
            $mumu.name -cne 'Androiddesktop-Shizuku-QA' -or $mumu.is_android_started -ne $true) {throw 'QA2_INSTANCE_MISMATCH'}
    }
    if ((Adb @('get-state')).Trim() -ne 'device') {throw 'TARGET_OFFLINE'}
    if($TargetProfile -eq 'PhoneBRQ' -and (Adb @('shell','getprop','ro.product.model')).Trim() -cne 'BRQ-AN00') {throw 'EXPECTED_PHONE_MODEL_REQUIRED'}
    if($TargetProfile -eq 'MuMuQA2' -and (Adb @('shell','getprop','ro.build.version.sdk')).Trim() -cne '35') {throw 'EXPECTED_QA2_API35_REQUIRED'}
    $pkg=Adb @('shell','dumpsys','package',$package); Save 'package.txt' $pkg
    $actualVersion=[regex]::Match($pkg,'versionName=([^\r\n]+)').Groups[1].Value.Trim()
    $flags=[regex]::Match($pkg,'pkgFlags=\[([^\]]*)\]')
    if($actualVersion -cne $ExpectedVersionName -or !$flags.Success -or $flags.Groups[1].Value -match '\bDEBUGGABLE\b') {throw "EXPECTED_RELEASE_REQUIRED: expected=$ExpectedVersionName actual=$actualVersion"}
    $deviceVerified=$true
    Save 'actual-version.txt' $actualVersion
    $hostProcessText=(Adb @('shell','pidof',$package)).Trim()
    if($hostProcessText -notmatch '^\d+$') {throw 'HOST_PROCESS_NOT_UNIQUE'}
    $hostProcess=[int]$hostProcessText
    $threadText=Adb @('shell','ps','-T','-p',"$hostProcess"); Save 'threads.txt' $threadText
    $render=[regex]::Match($threadText,'(?m)^\S+\s+\d+\s+(\d+)\s+.*RenderThread\s*$')
    if(!$render.Success) {throw 'RENDERTHREAD_MISSING'}
    $threads=@([pscustomobject]@{Name='main';Tid=$hostProcess},[pscustomobject]@{Name='render';Tid=[int]$render.Groups[1].Value})
    $clockTicks=[int](Adb @('shell','getconf','CLK_TCK')).Trim()
    $threadBaseline=@(Cpu 'identity-baseline')
    AssertProcess $threadBaseline 'baseline'
    Save 'thermal-before.txt' (Adb @('shell','dumpsys','thermalservice'))
    Save 'sources.txt' @('https://github.com/google/perfetto/blob/main/test/configs/scheduling.cfg','https://github.com/google/perfetto/blob/main/test/configs/atrace.cfg','Adapted official ftrace/process_stats and atrace options;64MiB/20s;no logs or stack sampling.','Local frame parsing/measurement separation reused from command/Measure-ReleaseWindowStress.ps1.','All raw evidence including traces/UI/dumpsys stays local. Not for upload.')
    DismissRationale
    $original=State 'baseline'; Json 'baseline-state.json' $original
    FindBar $original $document | Out-Null
    FindBar $original $settings | Out-Null
    if(@($original.Focus).Count -ne 1 -or $original.Focus[0] -cnotin @($document,$settings)) {throw 'INITIAL_FOCUS_MUST_BE_DOCUMENT_OR_SETTINGS'}
    $initialFocus=$original.Focus[0]
    $identity=Identity 'baseline'; Json 'baseline-identity.json' $identity
    $hostDisplay=HostDisplayConfig
    Write-Output 'GATE focus-and-minimize-restore'
    $settingsState=FocusWindow $original $settings 'gate-settings'
    $samePoint=ChipPoint $settingsState $settings
    Tap $samePoint; Start-Sleep -Milliseconds 900
    $sameCheck=State 'gate-repeat-settings'
    AssertRestored $settingsState $sameCheck 'gate-repeat-settings'
    AssertPoint $samePoint (ChipPoint $sameCheck $settings) 'gate-same-chip'
    $documentPoint=ChipPoint $settingsState $document
    Tap $documentPoint; Start-Sleep -Milliseconds 900
    $documentState=State 'gate-document'
    AssertFocus $documentState $document 'gate-document'
    FindBar $documentState $document | Out-Null
    $settingsPoint=ChipPoint $documentState $settings
    Tap $settingsPoint; Start-Sleep -Milliseconds 900
    $settingsReturn=State 'gate-settings-return'
    AssertRestored $settingsState $settingsReturn 'gate-settings-return'
    AssertPoint $documentPoint (ChipPoint $settingsReturn $document) 'gate-document-chip'
    Tap (ChipPoint $settingsReturn $document); Start-Sleep -Milliseconds 900
    $documentReturn=State 'gate-document-return'
    AssertRestored $documentState $documentReturn 'gate-document-return'
    AssertPoint $settingsPoint (ChipPoint $documentReturn $settings) 'gate-settings-chip'
    $documentBar=FindBar $documentState $document
    if(!$documentBar.MinPoint) {throw 'DOCUMENT_MINIMIZE_NOT_VISIBLE'}
    Tap $documentBar.MinPoint; Start-Sleep -Milliseconds 1500
    $minimized=State 'gate-minimized'
    if(@($minimized.Windows | Where-Object Label -CEQ $document).Count) {throw 'MINIMIZE_DID_NOT_HIDE_DOCUMENT'}
    AssertFocus $minimized $settings 'gate-minimized'
    $restore=@($minimized.Previews | Where-Object {$_.Desc -notin @($documentState.Previews.Desc)})
    if($restore.Count -ne 1) {throw "RESTORE_PREVIEW_NOT_UNIQUE: $($restore.Count)"}
    $restoreDescription=$restore[0].Desc
    Tap $restore[0].Point; Start-Sleep -Milliseconds 1500
    $restored=State 'gate-restored'
    AssertRestored $documentState $restored 'gate-restored'
    AssertIdentity $identity (Identity 'gate-restored') 'gate-restored'
    $anchors=[pscustomobject]@{Same=$samePoint;Document=$documentPoint;Settings=$settingsPoint;Minimize=$documentBar.MinPoint;Restore=$restore[0].Point}
    if($ReplayPlan) {
        $prior=Get-Content -LiteralPath $ReplayPlan -Raw | ConvertFrom-Json
        if($prior.Serial -cne $Serial -or $prior.TargetProfile -cne $TargetProfile -or $prior.DocumentTitle -cne $document) {throw 'REPLAY_TARGET_MISMATCH'}
        foreach($field in @('Width','Height','Density')) {
            if($null -eq $prior.SettingsDisplay.$field -or $prior.SettingsDisplay.$field -ne $identity.$field) {throw "REPLAY_SETTINGS_DISPLAY_MISMATCH: $field"}
        }
        foreach($field in @('WmSize','WmDensity','FontScale','WindowAnimationScale','TransitionAnimationScale','AnimatorDurationScale')) {
            if($null -eq $prior.HostDisplay.$field -or $prior.HostDisplay.$field -cne $hostDisplay.$field) {throw "REPLAY_HOST_DISPLAY_MISMATCH: $field"}
        }
        AssertGeometry $prior.SettingsWindows $settingsState.Windows 'replay-settings'
        AssertGeometry $prior.DocumentWindows $documentState.Windows 'replay-document'
        AssertGeometry $prior.MinimizedWindows $minimized.Windows 'replay-minimized'
        if($prior.SettingsPreviews -cne (SemanticPreviews $settingsState) -or $prior.DocumentPreviews -cne (SemanticPreviews $documentState) -or $prior.MinimizedPreviews -cne (SemanticPreviews $minimized)) {throw 'REPLAY_PREVIEWS_MISMATCH'}
        foreach($name in @('Same','Document','Settings','Minimize','Restore')) {AssertPoint $prior.Anchors.$name $anchors.$name "replay-$name"}
        $anchors=$prior.Anchors
    }
    $same=@(for($i=0;$i -lt 12;$i++){Action $anchors.Same (1000+1250*$i) 'same-window-focus'})
    $switch=@(for($i=0;$i -lt 8;$i++){Action $anchors.Document (1000+2000*$i) 'focus-document';Action $anchors.Settings (2000+2000*$i) 'focus-settings'})
    $min=@(for($i=0;$i -lt 3;$i++){Action $anchors.Minimize (1000+6000*$i) 'minimize-document';Action $anchors.Restore (4000+6000*$i) 'restore-document'})
    $plan=[pscustomobject]@{Serial=$Serial;TargetProfile=$TargetProfile;DocumentTitle=$document;SettingsDisplay=[pscustomobject]@{Width=$identity.Width;Height=$identity.Height;Density=$identity.Density};HostDisplay=$hostDisplay;SettingsWindows=@($settingsState.Windows);DocumentWindows=@($documentState.Windows);MinimizedWindows=@($minimized.Windows);SettingsPreviews=SemanticPreviews $settingsState;DocumentPreviews=SemanticPreviews $documentState;MinimizedPreviews=SemanticPreviews $minimized;Anchors=$anchors;DurationMs=20000;Segments=@(
        [pscustomobject]@{Name='same-focus-12';StartFocus=$settings;Actions=$same},
        [pscustomobject]@{Name='switch-8-roundtrips';StartFocus=$settings;Actions=$switch},
        [pscustomobject]@{Name='minimize-restore-3';StartFocus=$document;Actions=$min})}
    if($ReplayPlan) {
        if($prior.DurationMs -ne $plan.DurationMs -or @($prior.Segments).Count -ne @($plan.Segments).Count) {throw 'REPLAY_SCHEDULE_MISMATCH'}
        for($i=0;$i -lt $plan.Segments.Count;$i++) {
            $a=$plan.Segments[$i]; $b=$prior.Segments[$i]
            if($a.Name -cne $b.Name -or $a.StartFocus -cne $b.StartFocus -or @($a.Actions).Count -ne @($b.Actions).Count) {throw 'REPLAY_SCHEDULE_MISMATCH'}
            for($j=0;$j -lt $a.Actions.Count;$j++) {
                $x=$a.Actions[$j]; $y=$b.Actions[$j]
                if($x.AtMs -ne $y.AtMs -or $x.DurationMs -ne $y.DurationMs -or $x.Label -cne $y.Label -or $x.Point.X -ne $y.Point.X -or $x.Point.Y -ne $y.Point.Y) {throw 'REPLAY_SCHEDULE_MISMATCH'}
            }
        }
        $plan.Segments=$prior.Segments
    }
    Json 'workload.json' $plan
    $config=@'
buffers { size_kb: 65536 fill_policy: RING_BUFFER }
data_sources { config { name: "linux.ftrace" ftrace_config {
  ftrace_events: "sched/sched_switch"
  ftrace_events: "sched/sched_waking"
  ftrace_events: "sched/sched_wakeup"
  ftrace_events: "task/task_newtask"
  ftrace_events: "task/task_rename"
  ftrace_events: "power/cpu_frequency"
  ftrace_events: "power/cpu_idle"
  ftrace_events: "binder/binder_transaction"
  ftrace_events: "binder/binder_transaction_received"
  atrace_categories: "gfx"
  atrace_categories: "view"
  atrace_categories: "input"
  atrace_categories: "wm"
  atrace_categories: "am"
  atrace_categories: "dalvik"
  atrace_categories: "binder_driver"
  atrace_apps: "io.github.androiddesktop"
} } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true proc_stats_poll_ms: 1000 } } }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
duration_ms: 20000
'@
    Save 'trace-config.pbtxt' $config
    $remoteConfig="/data/local/tmp/androiddesktop-phone-perf-$runId.pbtxt"
    Adb @('push',(Join-Path $OutputDirectory 'trace-config.pbtxt'),$remoteConfig) | Out-Null
    Write-Output "GATE_VALID baseline-preserved;begin-selected-segments=$($selectedNames -join ',')"
    foreach($segment in @($plan.Segments | Where-Object { $_.Name -in $selectedNames })) {
        # Capture function output as objects; progress is emitted on the host stream.
        $items=@(Invoke-WindowSegment $segment)
        foreach($item in $items) {if($item -is [string]) {Write-Output $item} else {$results+=,$item}}
    }
} catch {
    $errors.Add($_.Exception.Message)
    Save 'failure.txt' ($_ | Out-String)
} finally {
    $measuring=$false
    if($deviceVerified -and $original -and $initialFocus) {
        try {
            $end=State 'final-before-focus'
            if(!@($end.Windows|Where-Object Label -CEQ $document).Count) {
                if(!$restoreDescription) {throw 'RESTORE_PREVIEW_ID_UNKNOWN'}
                $restoreNow=@($end.Previews | Where-Object Desc -CEQ $restoreDescription)
                if($restoreNow.Count -ne 1) {throw 'RESTORE_PREVIEW_NOT_UNIQUE'}
                Tap $restoreNow[0].Point; Start-Sleep -Milliseconds 1500
                $end=State 'final-restored-document'
            }
            $end=FocusWindow $end $initialFocus 'final-focus'
            Json 'final-state.json' $end
            AssertRestored $original $end 'final'
            if($identity) {AssertIdentity $identity (Identity 'final') 'final'}
            if($threadBaseline) {AssertProcess (Cpu 'identity-final') 'final'}
        } catch {$errors.Add("RESTORE: $($_.Exception.Message)")}
    }
    if($deviceVerified) {
        try { Save 'thermal-after.txt' (Adb @('shell','dumpsys','thermalservice')) } catch { $errors.Add("THERMAL: $($_.Exception.Message)") }
        try {
            if($runningTraceProcess) {
                $waitTrace=[Diagnostics.Stopwatch]::StartNew()
                do {
                    $alive=(Adb @('shell',"if [ -d /proc/$runningTraceProcess ]; then echo running; else echo completed; fi")).Trim() -eq 'running'
                    if($alive) {Start-Sleep -Milliseconds 250}
                } while($alive -and $waitTrace.ElapsedMilliseconds -lt 40000)
                if($alive) {throw 'TRACE_PROCESS_STILL_RUNNING_NO_CLEANUP'}
                $runningTraceProcess=$null
            }
            Adb @('shell','rm','-f',$remoteUi) | Out-Null
            if($traceStartedUnknown) {throw 'TRACE_PROCESS_UNKNOWN_NO_CLEANUP'}
            foreach($path in $remoteTraces) {Adb @('shell','rm','-f',$path) | Out-Null}
            if($remoteConfig) {Adb @('shell','rm','-f',$remoteConfig) | Out-Null}
        } catch {$errors.Add("REMOTE_CLEANUP: $($_.Exception.Message)")}
    }
    $summary=[pscustomobject]@{Phase=$Phase;Serial=$Serial;TargetProfile=$TargetProfile;VersionName=$actualVersion;SelectedSegments=@($selectedNames);ExpectedSegmentCount=$selectedNames.Count;CompletedSegmentCount=$results.Count;Valid=($errors.Count -eq 0 -and $results.Count -eq $selectedNames.Count);Errors=$errors.ToArray();Segments=@($results);Scope='Host UI frames and main/RenderThread CPU. Not embedded/video FPS. No resize performance segment in this minimal baseline.'}
    Json 'summary.json' $summary
}

if(!$summary.Valid) {Write-Output "CONTROLLED_PERF_INVALID output=$OutputDirectory errors=$($errors -join '; ')";exit 2}
Write-Output "CONTROLLED_PERF_VALID phase=$Phase output=$OutputDirectory segments=$($results.Count)"
