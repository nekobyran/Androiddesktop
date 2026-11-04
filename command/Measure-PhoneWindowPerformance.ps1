<#
Controlled, local-only probe for the already installed release on one phone.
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
    [ValidateSet('baseline','after')][string]$Phase = 'baseline',
    [string]$ExpectedVersionName = '0.3.44',
    [string]$OutputDirectory = '',
    [string]$ReplayPlan = ''
)
$ErrorActionPreference = 'Stop'
$adb = 'D:\vibecoding\sdk\android\platform-tools\adb.exe'
$package = 'io.github.androiddesktop'
$activity = "$package/.MainActivity"
$document = 'RELEASE44_SMOKE_20261031.docx'
$minimizeDocument = '文档'
$settings = '设置'
$runId = Get-Date -Format 'yyyyMMdd-HHmmss'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (!$OutputDirectory) { $OutputDirectory = Join-Path $root "verification/performance-phone-controlled-20261031/$Phase-$runId" }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$remoteUi = "/sdcard/androiddesktop-phone-perf-$runId.xml"
$measuring = $false
$sequence = 0
$results = @()
$errors = [Collections.Generic.List[string]]::new()
$original = $null
$plan = $null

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
    Adb @('shell','uiautomator','dump',$remoteUi) | Out-Null
    $raw = Adb @('shell','cat',$remoteUi)
    if (!$raw.Contains('androiddesktop-window-titlebar')) {
        Adb @('shell','am','start','--display','0','-n',$activity) | Out-Null
        Start-Sleep -Milliseconds 500
        Adb @('shell','uiautomator','dump',$remoteUi) | Out-Null
        $raw = Adb @('shell','cat',$remoteUi)
    }
    if (!$raw.Contains('androiddesktop-window-titlebar')) { throw "HOST_UI_UNAVAILABLE: $name" }
    $script:sequence++
    Save ("ui-{0:D3}-$name.xml" -f $script:sequence) $raw
    return [xml]$raw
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
    $focus = @($ui.SelectNodes('//node') | Where-Object { $_.'content-desc' -like '*，当前焦点' } |
        ForEach-Object { ([string]$_.'content-desc').Replace('，当前焦点','') })
    return [pscustomobject]@{Windows=@(Bars $ui); Previews=$previews; Focus=$focus}
}
function Geometry($state) {
    return ConvertTo-Json -Compress -Depth 5 -InputObject @($state.Windows | Select-Object Label,Bounds,BarBounds)
}
function PreviewIds($state) { return (@($state.Previews.Desc) -join '|') }
function SemanticPreviews($state) {
    return (@($state.Previews.Desc | ForEach-Object {$_ -replace '-\d+$',''} | Group-Object | Sort-Object Name |
        ForEach-Object {"$($_.Name):$($_.Count)"}) -join '|')
}
function SystemPoint($ui, $label) {
    $node=@($ui.SelectNodes('//node') | Where-Object {$_.'content-desc' -in @("切换到 $label","$label，当前焦点")})
    if($node.Count -ne 1) {throw "SYSTEM_FOCUS_POINT_MISSING: $label"}
    return Point $node[0].bounds
}
function AssertRestored($expected, $actual, $name) {
    if ((Geometry $expected) -cne (Geometry $actual)) { throw "WINDOW_GEOMETRY_CHANGED: $name" }
    if ((PreviewIds $expected) -cne (PreviewIds $actual)) { throw "BASELINE_PREVIEWS_CHANGED: $name" }
}
function Identity($name) {
    $activities = Adb @('shell','dumpsys','activity','activities')
    $display = Adb @('shell','dumpsys','display')
    Save "$name-activities.txt" $activities
    Save "$name-display.txt" $display
    $displayId = -1; $taskId = -1
    foreach ($line in ($activities -split "`n")) {
        if ($line -match '^Display #(\d+)') { $displayId=[int]$Matches[1] }
        if ($displayId -gt 0 -and $line -match 'ActivityRecord\{[^}]*com\.android\.settings/[^ ]+\s+t(\d+)') { $taskId=[int]$Matches[1]; break }
    }
    if ($taskId -lt 0) { throw 'SETTINGS_LIVE_TASK_MISSING' }
    $match = [regex]::Match($display, 'mBaseDisplayInfo=DisplayInfo\{"Androiddesktop-[^\r\n]*displayId '+$displayId+'"[^\r\n]*real (\d+) x (\d+)')
    if (!$match.Success) { throw 'SETTINGS_VIRTUAL_DISPLAY_MISSING' }
    return [pscustomobject]@{DisplayId=$displayId;TaskId=$taskId;Width=[int]$match.Groups[1].Value;Height=[int]$match.Groups[2].Value}
}
function AssertIdentity($expected, $actual, $name) {
    foreach ($field in @('DisplayId','TaskId','Width','Height')) {
        if ($expected.$field -ne $actual.$field) { throw "SETTINGS_IDENTITY_CHANGED: $name $field" }
    }
}
function Cpu($name) {
    $values = foreach ($thread in $script:threads) {
        $line = Adb @('shell','cat',"/proc/$hostProcess/task/$($thread.Tid)/stat")
        Save "$name-$($thread.Name)-stat.txt" $line
        $cells = $line.Substring($line.LastIndexOf(')')+2).Split(' ',[StringSplitOptions]::RemoveEmptyEntries)
        [pscustomobject]@{Name=$thread.Name;Tid=$thread.Tid;Ticks=([long]$cells[11]+[long]$cells[12])}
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
function Invoke-WindowSegment($segment) {
    Write-Host "SEGMENT_PREPARE $($segment.Name)"
    foreach($point in $segment.StartPoints) {Tap $point;Start-Sleep -Milliseconds 1000}
    $expected=if($segment.Name -eq 'minimize-restore-3') {$minStart} else {$original}
    $before=State "$($segment.Name)-before"
    AssertRestored $expected $before "$($segment.Name)-before"
    AssertIdentity $identity (Identity "$($segment.Name)-before") "$($segment.Name)-before"
    $remoteTrace="/data/misc/perfetto-traces/phone-$runId-$($segment.Name).perfetto-trace"
    $traceStart=[Diagnostics.Stopwatch]::StartNew()
    $oldTracePids=@((Adb @('shell','pidof','perfetto') -AllowFailure).Trim() -split '\s+' | Where-Object {$_ -match '^\d+$'})
    Save "$($segment.Name)-perfetto-start.txt" (Adb @('shell','perfetto','--background','--txt','-c',$remoteConfig,'-o',$remoteTrace))
    $newTracePids=@((Adb @('shell','pidof','perfetto')).Trim() -split '\s+' | Where-Object {$_ -match '^\d+$' -and $_ -notin $oldTracePids})
    if($newTracePids.Count -ne 1) {throw 'TRACE_PROCESS_NOT_UNIQUE'}
    $traceProcess=[int]$newTracePids[0]
    Save "$($segment.Name)-trace-pid.txt" $traceProcess
    Start-Sleep -Milliseconds 500
    $script:measuring=$true
    $cpuBefore=Cpu "$($segment.Name)-before"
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
    Save "$($segment.Name)-framestats.txt" $frameText
    $cpuAfter=Cpu "$($segment.Name)-after"
    $script:measuring=$false
    do {
        $traceRunning=(Adb @('shell',"if [ -d /proc/$traceProcess ]; then echo running; else echo completed; fi")).Trim() -eq 'running'
        if($traceRunning) {Start-Sleep -Milliseconds 250}
        if($traceStart.ElapsedMilliseconds -gt 40000 -and $traceRunning) {throw 'TRACE_PROCESS_STILL_RUNNING_NO_RESTART'}
    } while($traceRunning)
    $localTrace=Join-Path $OutputDirectory "$($segment.Name).perfetto-trace"
    Adb @('pull',$remoteTrace,$localTrace) | Out-Null
    if((Get-Item -LiteralPath $localTrace).Length -lt 1024) {throw 'TRACE_EMPTY'}
    $after=State "$($segment.Name)-after"
    AssertRestored $expected $after "$($segment.Name)-after"
    AssertIdentity $identity (Identity "$($segment.Name)-after") "$($segment.Name)-after"
    $cpu=foreach($b in $cpuBefore) {
        $end=$cpuAfter|Where-Object Tid -EQ $b.Tid
        [pscustomobject]@{Name=$b.Name;Tid=$b.Tid;CpuMs=1000*($end.Ticks-$b.Ticks)/$clockTicks}
    }
    $frames=Frames $frameText
    $result=[pscustomobject]@{Name=$segment.Name;Valid=$true;Frames=$frames;ThreadCpu=@($cpu);Actions=$actual.ToArray();Trace=$localTrace;TraceBytes=(Get-Item -LiteralPath $localTrace).Length}
    Json "$($segment.Name)-summary.json" $result
    Write-Host "SEGMENT_VALID $($segment.Name) frames=$($frames.Count) p95=$($frames.P95Ms) traceBytes=$($result.TraceBytes)"
    return $result
}

try {
    if ((Adb @('get-state')).Trim() -ne 'device') {throw 'PHONE_OFFLINE'}
    if ((Adb @('shell','getprop','ro.product.model')).Trim() -cne 'BRQ-AN00') {throw 'EXPECTED_PHONE_MODEL_REQUIRED'}
    $pkg=Adb @('shell','dumpsys','package',$package); Save 'package.txt' $pkg
    $actualVersion=[regex]::Match($pkg,'versionName=([^\r\n]+)').Groups[1].Value.Trim()
    if($actualVersion -cne $ExpectedVersionName -or $pkg -match 'pkgFlags=\[[^\]]*DEBUGGABLE') {throw "EXPECTED_RELEASE_REQUIRED: expected=$ExpectedVersionName actual=$actualVersion"}
    Save 'actual-version.txt' $actualVersion
    Save 'dev-package.txt' (Adb @('shell','dumpsys','package','io.github.androiddesktop.dev'))
    $hostProcess=[int](Adb @('shell','pidof',$package)).Trim()
    $threadText=Adb @('shell','ps','-T','-p',"$hostProcess"); Save 'threads.txt' $threadText
    $render=[regex]::Match($threadText,'(?m)^\S+\s+\d+\s+(\d+)\s+.*RenderThread\s*$')
    if(!$render.Success) {throw 'RENDERTHREAD_MISSING'}
    $threads=@([pscustomobject]@{Name='main';Tid=$hostProcess},[pscustomobject]@{Name='render';Tid=[int]$render.Groups[1].Value})
    $clockTicks=[int](Adb @('shell','getconf','CLK_TCK')).Trim()
    Save 'thermal-before.txt' (Adb @('shell','dumpsys','thermalservice'))
    Save 'sources.txt' @('https://github.com/google/perfetto/blob/main/test/configs/scheduling.cfg','https://github.com/google/perfetto/blob/main/test/configs/atrace.cfg','Adapted official ftrace/process_stats and atrace options;32MiB/20s;no logs or stack sampling.','Local frame parsing/measurement separation reused from command/Measure-ReleaseWindowStress.ps1.','All raw evidence including traces/UI/dumpsys stays local. Not for upload.')
    $original=State 'baseline'; Json 'baseline-state.json' $original
    $settingsFocus=SystemPoint (Ui 'baseline-system-focus') $settings
    $identity=Identity 'baseline'; Json 'baseline-identity.json' $identity
    $docBar=FindBar $original $document; $settingBar=FindBar $original $settings
    if(!$docBar.MinPoint) {throw 'DOCUMENT_MINIMIZE_NOT_VISIBLE'}
    Write-Output 'GATE focus-and-minimize-restore'
    Tap $docBar.TitlePoint; Start-Sleep -Milliseconds 900
    $focusedDoc=State 'gate-document'
    FindBar $focusedDoc $document | Out-Null
    Tap $settingsFocus; Start-Sleep -Milliseconds 900
    $focusedSettings=State 'gate-settings'
    AssertRestored $original $focusedSettings 'gate-settings'
    Tap $settingBar.TitlePoint; Start-Sleep -Milliseconds 700
    AssertRestored $original (State 'gate-repeat-settings') 'gate-repeat-settings'
    Tap $docBar.TitlePoint; Start-Sleep -Milliseconds 900
    $blankBar=FindBar $focusedDoc $minimizeDocument
    Tap $blankBar.TitlePoint;Start-Sleep -Milliseconds 900
    $minStart=State 'gate-minimize-entry'
    $minBar=FindBar $minStart $minimizeDocument
    if(!$minBar.MinPoint) {throw 'FOCUSED_TEST_DOCUMENT_MINIMIZE_NOT_VISIBLE'}
    Tap $minBar.MinPoint; Start-Sleep -Milliseconds 1500
    $minimized=State 'gate-minimized'
    if(@($minimized.Windows | Where-Object Label -CEQ $minimizeDocument).Count) {throw 'MINIMIZE_DID_NOT_HIDE_DOCUMENT'}
    $restore=@($minimized.Previews | Where-Object {$_.Desc -notin @($minStart.Previews.Desc)})
    if($restore.Count -ne 1) {throw "RESTORE_PREVIEW_NOT_UNIQUE: $($restore.Count)"}
    Tap $restore[0].Point; Start-Sleep -Milliseconds 1500
    $restored=State 'gate-restored'
    AssertRestored $minStart $restored 'gate-restored'
    AssertIdentity $identity (Identity 'gate-restored') 'gate-restored'
    if($ReplayPlan) {
        $plan=Get-Content -LiteralPath $ReplayPlan -Raw | ConvertFrom-Json
        if($plan.Serial -ne $Serial -or $plan.OriginalGeometry -cne (Geometry $original) -or $plan.OriginalPreviews -cne (SemanticPreviews $original)) {throw 'REPLAY_BASELINE_GEOMETRY_MISMATCH'}
        if($plan.MinimizeGeometry -cne (Geometry $minStart) -or $plan.MinimizePreviews -cne (SemanticPreviews $minStart)) {throw 'REPLAY_MINIMIZE_STATE_MISMATCH'}
    } else {
        $same=@(for($i=0;$i -lt 12;$i++){Action $settingBar.TitlePoint (1000+1250*$i) 'same-window-focus'})
        $switch=@(for($i=0;$i -lt 8;$i++){Action $docBar.TitlePoint (1000+2000*$i) 'focus-document';Action $settingsFocus (2000+2000*$i) 'focus-settings'})
        $min=@(for($i=0;$i -lt 3;$i++){Action $minBar.MinPoint (1000+6000*$i) 'minimize-document';Action $restore[0].Point (4000+6000*$i) 'restore-document'})
        $plan=[pscustomobject]@{Serial=$Serial;OriginalGeometry=Geometry $original;OriginalPreviews=SemanticPreviews $original;DocumentFocusGeometry=Geometry $focusedDoc;MinimizeGeometry=Geometry $minStart;MinimizePreviews=SemanticPreviews $minStart;DurationMs=20000;Segments=@(
            [pscustomobject]@{Name='same-focus-12';StartPoints=@($settingsFocus);Actions=$same},
            [pscustomobject]@{Name='switch-8-roundtrips';StartPoints=@($settingsFocus);Actions=$switch},
            [pscustomobject]@{Name='minimize-restore-3';StartPoints=@($settingsFocus,$docBar.TitlePoint,$blankBar.TitlePoint);Actions=$min})}
    }
    Json 'workload.json' $plan
    $config=@'
buffers { size_kb: 32768 fill_policy: RING_BUFFER }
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
    Write-Output 'GATE_VALID baseline-preserved;begin-three-segments'
    foreach($segment in $plan.Segments) {
        # Capture function output as objects; progress is emitted on the host stream.
        $items=@(Invoke-WindowSegment $segment)
        foreach($item in $items) {if($item -is [string]) {Write-Output $item} else {$results+=,$item}}
    }
} catch {
    $errors.Add($_.Exception.Message)
    Save 'failure.txt' ($_ | Out-String)
} finally {
    $measuring=$false
    if($original) {
        try {
            $end=State 'final-before-focus'
            if($restore -and !@($end.Windows|Where-Object Label -CEQ $document).Count) {
                Tap $restore[0].Point;Start-Sleep -Milliseconds 1500
                $end=State 'final-restored-document'
            }
            if($settingsFocus) {Tap $settingsFocus;Start-Sleep -Milliseconds 700}
            $end=State 'final'
            Json 'final-state.json' $end
            AssertRestored $original $end 'final'
            if($identity) {AssertIdentity $identity (Identity 'final') 'final'}
        } catch {$errors.Add("RESTORE: $($_.Exception.Message)")}
    }
    Save 'thermal-after.txt' (Adb @('shell','dumpsys','thermalservice'))
    $summary=[pscustomobject]@{Phase=$Phase;Serial=$Serial;VersionName=$actualVersion;Valid=($errors.Count -eq 0 -and $results.Count -eq 3);Errors=$errors.ToArray();Segments=@($results);Scope='Host UI frames and main/RenderThread CPU. Not embedded/video FPS. No resize performance segment in this minimal baseline.'}
    Json 'summary.json' $summary
}
if(!$summary.Valid) {Write-Output "PHONE_PERF_INVALID output=$OutputDirectory errors=$($errors -join '; ')";exit 2}
Write-Output "PHONE_PERF_VALID phase=$Phase output=$OutputDirectory segments=$($results.Count)"
