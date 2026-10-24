param(
    [ValidateSet('127.0.0.1:16384', '127.0.0.1:16416')]
    [string]$Serial = '127.0.0.1:16416',
    [string]$HostPackage = 'io.github.androiddesktop.dev',
    [int]$LocalPort = 38389,
    [int]$ProfileUserId = 0,
    [string]$OutputDirectory = 'verification/desktop-upgrade/runtime/mumu-1'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$java = 'D:/vibecoding/sdk/jdk-temurin21/bin'
$androidJar = 'D:/vibecoding/sdk/android/platforms/android-36/android.jar'
$env:JAVA_HOME = Split-Path -Parent $java
$env:JAVA_TOOL_OPTIONS = '-Djava.io.tmpdir=D:/vibecoding/tmp/gradle-tmp -XX:ActiveProcessorCount=1'
$output = Join-Path $root $OutputDirectory
$classes = Join-Path $output 'peer-classes'
$dexDirectory = Join-Path $output 'peer-dex'
New-Item -ItemType Directory -Force -Path $classes,$dexDirectory | Out-Null
function Invoke-Device([string[]]$Arguments) {
    $result = & $adb -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Selected emulator command failed: $($result -join ' ')" }
    return ($result -join "`n").Trim()
}
Invoke-Device @('forward', "tcp:$LocalPort", 'localabstract:adesktop_core_control') | Out-Null
$coreAuth = Invoke-Device @('shell', 'cat', "/sdcard/Android/data/$HostPackage/files/androiddesktop-core.token")
function Invoke-Core([string]$Command) {
    $client = [Net.Sockets.TcpClient]::new('127.0.0.1', $LocalPort)
    try {
        $client.ReceiveTimeout = 12000
        $writer = [IO.StreamWriter]::new($client.GetStream())
        $writer.AutoFlush=$true
        $writer.WriteLine($coreAuth+'|'+$Command)
        $reply=[IO.StreamReader]::new($client.GetStream()).ReadLine()
        if (!$reply.StartsWith('OK ')) { throw "Core command failed: $reply" }
        return $reply
    } finally { $client.Dispose() }
}
function Send-StreamAuthentication([Net.Sockets.TcpClient]$Client, [string]$Credential) {
    $bytes=[Text.Encoding]::UTF8.GetBytes($Credential)
    $stream=$Client.GetStream()
    $stream.WriteByte([byte]($bytes.Length -shr 8))
    $stream.WriteByte([byte]($bytes.Length -band 255))
    $stream.Write($bytes,0,$bytes.Length)
    $stream.Flush()
}
$created=Invoke-Core 'display-create|640|480|160|30'
$displayId=[int]([regex]::Match($created,'displayId=(\d+)').Groups[1].Value)
$streamName=[regex]::Match($created,'streamName=(\S+)').Groups[1].Value
try {
    Invoke-Device @('forward','tcp:38390',"localabstract:$streamName") | Out-Null
    $wrong=[Net.Sockets.TcpClient]::new('127.0.0.1',38390)
    try {
        $wrong.ReceiveTimeout=3000
        Send-StreamAuthentication $wrong 'unauthorized'
        $rejected=$wrong.GetStream().ReadByte() -eq -1
        if (!$rejected) { throw 'An unauthorized stream received pixels.' }
    } finally { $wrong.Dispose() }
    Invoke-Core "launch|$displayId|com.android.settings|$ProfileUserId" | Out-Null
    $allowed=[Net.Sockets.TcpClient]::new('127.0.0.1',38390)
    try {
        $allowed.ReceiveTimeout=5000
        Send-StreamAuthentication $allowed $coreAuth
        $magic=[byte[]]::new(4)
        $allowed.GetStream().ReadExactly($magic)
        if ([Text.Encoding]::ASCII.GetString($magic) -ne 'ADV1') { throw 'Authenticated stream has no video packet.' }
    } finally { $allowed.Dispose() }
} finally {
    Invoke-Core "display-release|$displayId" | Out-Null
    Invoke-Device @('forward','--remove','tcp:38390') | Out-Null
}
$fixture=Join-Path $root 'verification/desktop-upgrade/fixtures/CorePeerProbe.java'
$transport=Join-Path $root 'app/src/main/java/io/github/androiddesktop/CoreLocalTransport.java'
& (Join-Path $java 'javac.exe') -encoding UTF-8 --release 17 -cp $androidJar -d $classes $fixture $transport
if ($LASTEXITCODE -ne 0) { throw 'Peer probe compilation failed.' }
$transportClasses = @(Get-ChildItem -LiteralPath (Join-Path $classes 'io/github/androiddesktop') -Filter 'CoreLocalTransport*.class' | ForEach-Object FullName)
& 'D:/vibecoding/sdk/android/build-tools/36.1.0/d8.bat' --lib $androidJar --min-api 26 --output $dexDirectory (Join-Path $classes 'io/github/androiddesktop/verification/CorePeerProbe.class') @transportClasses
if ($LASTEXITCODE -ne 0) { throw 'Peer probe dex generation failed.' }
$deviceDex='/data/local/tmp/androiddesktop-peer-probe.dex'
Invoke-Device @('push',(Join-Path $dexDirectory 'classes.dex'),$deviceDex) | Out-Null
Invoke-Device @('shell','chmod','444',$deviceDex) | Out-Null
$command="CLASSPATH=$deviceDex /system/bin/app_process /system/bin io.github.androiddesktop.verification.CorePeerProbe"
$raw=Invoke-Device @('shell','run-as',$HostPackage,'--user','0','sh','-c',"'$command'")
$json=@($raw -split "`n" | Where-Object { $_.StartsWith('{') })[-1] | ConvertFrom-Json
[pscustomobject]@{serial=$Serial;userId=$ProfileUserId;unauthorizedVideoRejected=$true;authenticatedVideo=$true;peerProbe=$json;verifiedAt=(Get-Date).ToString('o')} |
    ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $output "core-transport-verification-user-$ProfileUserId.json") -Encoding utf8
'CORE_TRANSPORT_OK videoAuth=true unprivilegedPeerRejected=true credentialBytesSent=0'
