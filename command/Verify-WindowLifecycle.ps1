param(
    [ValidateSet('127.0.0.1:16384','127.0.0.1:16416')]
    [string]$Serial='127.0.0.1:16416',
    [string]$HostPackage='io.github.androiddesktop.dev',
    [int]$LocalPort=38389,
    [int]$UserId=12,
    [string]$OutputDirectory='verification/desktop-upgrade/runtime/mumu-1'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb='D:/vibecoding/sdk/android/platform-tools/adb.exe'
$output=Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
function Device([string[]]$Arguments) {
    $result=& $adb -s $Serial @Arguments 2>&1
    if($LASTEXITCODE -ne 0){throw "Selected emulator command failed: $($result -join ' ')"}
    return ($result -join "`n").Trim()
}
Device @('forward',"tcp:$LocalPort",'localabstract:adesktop_core_control') | Out-Null
$coreAuth=Device @('shell','cat',"/sdcard/Android/data/$HostPackage/files/androiddesktop-core.token")
function Core([string]$Command){
    $client=[Net.Sockets.TcpClient]::new('127.0.0.1',$LocalPort)
    try{
        $client.ReceiveTimeout=15000
        $writer=[IO.StreamWriter]::new($client.GetStream());$writer.AutoFlush=$true
        $writer.WriteLine($coreAuth+'|'+$Command)
        $reply=[IO.StreamReader]::new($client.GetStream()).ReadLine()
        if(!$reply.StartsWith('OK ')){throw "Core command failed: $reply"}
        return $reply
    }finally{$client.Dispose()}
}
function Fields([string]$Reply){
    $map=@{}
    foreach($part in $Reply.Split(' ')){if($part.Contains('=')){ $pair=$part.Split('=',2);$map[$pair[0]]=$pair[1] }}
    return $map
}
function Read-Video([string]$StreamName){
    Device @('forward','tcp:38391',"localabstract:$StreamName") | Out-Null
    $client=[Net.Sockets.TcpClient]::new('127.0.0.1',38391)
    try{
        $client.ReceiveTimeout=5000
        $bytes=[Text.Encoding]::UTF8.GetBytes($coreAuth);$stream=$client.GetStream()
        $stream.WriteByte([byte]($bytes.Length -shr 8));$stream.WriteByte([byte]($bytes.Length -band 255))
        $stream.Write($bytes,0,$bytes.Length);$stream.Flush()
        $header=[byte[]]::new(4);$stream.ReadExactly($header)
        if([Text.Encoding]::ASCII.GetString($header) -ne 'ADV1'){throw 'Missing authenticated video packet'}
    }finally{$client.Dispose()}
}
$created=Fields (Core 'display-create|800|600|160|60')
$id=[int]$created.displayId
try{
    Core "launch|$id|com.android.settings|$UserId" | Out-Null
    Read-Video $created.streamName
    $beforeTask=Core "task-status|$id|com.android.settings|$UserId"
    $beforeStats=Fields (Core "display-stats|$id")
    $timer=[Diagnostics.Stopwatch]::StartNew()
    Core "display-visibility|$id|false" | Out-Null
    $suspendMs=$timer.Elapsed.TotalMilliseconds
    Start-Sleep -Milliseconds 300
    $suspended=Fields (Core "display-stats|$id")
    Start-Sleep -Seconds 9
    $idle=Fields (Core "display-stats|$id")
    if($idle.visible -ne 'false' -or $idle.encoderLive -ne 'false'){throw 'Idle window retained a live encoder'}
    if($idle.encodedFrames -ne $suspended.encodedFrames){throw 'Background encoding continued after suspension'}
    $idleTask=Core "task-status|$id|com.android.settings|$UserId"
    if($idleTask -ne $beforeTask){throw 'Reclaim changed or destroyed the app task'}
    $timer.Restart()
    Core "display-visibility|$id|true" | Out-Null
    Read-Video $created.streamName
    $resumeMs=$timer.Elapsed.TotalMilliseconds
    $afterTask=Core "task-status|$id|com.android.settings|$UserId"
    $resumed=Fields (Core "display-stats|$id")
    if($afterTask -ne $beforeTask -or $resumed.streamName -ne $created.streamName){throw 'Resume changed display, stream or task identity'}
    if($resumed.encoderLive -ne 'true' -or $resumed.visible -ne 'true'){throw 'Foreground renderer did not resume'}
    [pscustomobject]@{serial=$Serial;userId=$UserId;displayId=$id;before=$beforeStats;suspended=$suspended;idle=$idle;resumed=$resumed;task=$afterTask;suspendMs=$suspendMs;resumeMs=$resumeMs;verifiedAt=(Get-Date).ToString('o')} |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $output 'window-lifecycle-verification.json') -Encoding utf8
    "WINDOW_LIFECYCLE_OK backgroundFramesStopped=true idleEncoderReleased=true taskRetained=true suspendMs=$([math]::Round($suspendMs,2)) resumeMs=$([math]::Round($resumeMs,2))"
}finally{
    Core "display-release|$id" | Out-Null
    Device @('forward','--remove','tcp:38391') | Out-Null
}
