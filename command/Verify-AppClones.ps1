param(
    [ValidateSet('127.0.0.1:16384', '127.0.0.1:16416')]
    [string]$Serial = '127.0.0.1:16416',
    [string]$HostPackage = 'io.github.androiddesktop.dev',
    [int]$LocalPort = 38389,
    [string]$OutputDirectory = 'verification/desktop-upgrade/runtime/mumu-1',
    [switch]$DataOnly
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
$java = 'D:/vibecoding/sdk/jdk-temurin21/bin'
$androidJar = 'D:/vibecoding/sdk/android/platforms/android-36/android.jar'
$d8 = 'D:/vibecoding/sdk/android/build-tools/36.1.0/d8.bat'
$env:JAVA_HOME = Split-Path -Parent $java
$env:JAVA_TOOL_OPTIONS = '-Djava.io.tmpdir=D:/vibecoding/tmp/gradle-tmp -XX:ActiveProcessorCount=1'
$output = Join-Path $root $OutputDirectory
$classes = Join-Path $output 'probe-classes'
$dexDirectory = Join-Path $output 'probe-dex'
New-Item -ItemType Directory -Force -Path $output, $classes, $dexDirectory | Out-Null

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
        $client.ReceiveTimeout = 190000
        $writer = [IO.StreamWriter]::new($client.GetStream())
        $writer.AutoFlush = $true
        $writer.WriteLine($coreAuth + '|' + $Command)
        $reader = [IO.StreamReader]::new($client.GetStream())
        $response = $reader.ReadLine()
        if (!$response.StartsWith('OK ')) { throw "Core command failed: $response" }
        return $response
    } finally { $client.Dispose() }
}

function New-Clone([string]$Package, [string]$Label) {
    $catalog = (Invoke-Core 'clone-list|0').Substring(10) | ConvertFrom-Json
    $existing = @($catalog | Where-Object { $_.packageName -eq $Package -and $_.label -eq $Label })
    if ($existing.Count -eq 1) { return [int]$existing[0].userId }
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Label)).TrimEnd('=').Replace('+','-').Replace('/','_')
    $created = Invoke-Core "clone-create|$Package|$encoded|0"
    if ($created -notmatch 'userId=(\d+)') { throw "Missing profile id: $created" }
    return [int]$Matches[1]
}

$ping = Invoke-Core 'ping'
$settingsA = New-Clone 'com.android.settings' 'Verification Settings A'
$settingsB = New-Clone 'com.android.settings' 'Verification Settings B'
if ($settingsA -eq $settingsB) { throw 'Two instances of the same package share a user.' }
$hostA = New-Clone $HostPackage 'Verification Data A'
$hostB = New-Clone $HostPackage 'Verification Data B'
if ($hostA -eq $hostB) { throw 'Data proof clones share a user.' }

$fixture = Join-Path $root 'verification/desktop-upgrade/fixtures/CloneIsolationProbe.java'
& (Join-Path $java 'javac.exe') -encoding UTF-8 --release 17 -cp $androidJar -d $classes $fixture
if ($LASTEXITCODE -ne 0) { throw 'Isolation probe compilation failed.' }
& $d8 --lib $androidJar --min-api 26 --output $dexDirectory (Join-Path $classes 'io/github/androiddesktop/verification/CloneIsolationProbe.class')
if ($LASTEXITCODE -ne 0) { throw 'Isolation probe dex generation failed.' }
$deviceDex = '/data/local/tmp/androiddesktop-clone-isolation.dex'
Invoke-Device @('push', (Join-Path $dexDirectory 'classes.dex'), $deviceDex) | Out-Null
Invoke-Device @('shell', 'chmod', '444', $deviceDex) | Out-Null

function Invoke-Probe([int]$UserId, [string]$Operation, [string]$Value = '') {
    $command = "CLASSPATH=$deviceDex /system/bin/app_process /system/bin io.github.androiddesktop.verification.CloneIsolationProbe $HostPackage $Operation $Value"
    $raw = Invoke-Device @('shell', 'run-as', $HostPackage, '--user', [string]$UserId, 'sh', '-c', "'$command'")
    $json = @($raw -split "`n" | Where-Object { $_.StartsWith('{') })[-1]
    return $json | ConvertFrom-Json
}

Invoke-Probe 0 'write' 'Owner' | Out-Null
Invoke-Probe $hostA 'write' 'Alpha' | Out-Null
Invoke-Probe $hostB 'write' 'Beta' | Out-Null
$data = @(Invoke-Probe 0 'read'; Invoke-Probe $hostA 'read'; Invoke-Probe $hostB 'read')
if (($data.uid | Select-Object -Unique).Count -ne 3) { throw 'Isolation probe UIDs are not independent.' }
for ($index = 0; $index -lt 3; $index++) {
    $expected = @('Owner', 'Alpha', 'Beta')[$index]
    if ($data[$index].file -ne $expected -or $data[$index].database -ne $expected) { throw 'One app instance overwrote another instance data.' }
}
$data | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $output 'clone-data-isolation.json') -Encoding utf8
'CLONE_DATA_OK independentFiles=3 independentDatabases=3'
if ($DataOnly) { return }

$displays = @()
try {
    foreach ($userId in @($settingsA, $settingsB)) {
        $timer = [Diagnostics.Stopwatch]::StartNew()
        $created = Invoke-Core 'display-create|800|600|160|30'
        if ($created -notmatch 'displayId=(\d+)') { throw "No real display id: $created" }
        $displayId = [int]$Matches[1]
        $displays += [pscustomobject]@{userId=$userId;displayId=$displayId;createMs=$timer.Elapsed.TotalMilliseconds}
        Invoke-Core "launch|$displayId|com.android.settings|$userId" | Out-Null
        $status = Invoke-Core "task-status|$displayId|com.android.settings|$userId"
        $displays[-1] | Add-Member -NotePropertyName taskStatus -NotePropertyValue $status
        if ($status -notmatch "displayId=$displayId ") { throw "Task is not on its assigned display: $status" }
        $activityDump = Invoke-Device @('shell', 'dumpsys', 'activity', 'activities')
        if ($activityDump -notmatch "u$userId com.android.settings/") { throw 'ActivityManager did not observe the selected profile activity.' }
        $activityDump | Set-Content -LiteralPath (Join-Path $output "activities-user-$userId.txt") -Encoding utf8
    }
    if (($displays.displayId | Select-Object -Unique).Count -ne 2) { throw 'Clone windows share a display.' }
    $catalog = (Invoke-Core 'clone-list|0').Substring(10) | ConvertFrom-Json
    [pscustomobject]@{serial=$Serial;ping=$ping;data=$data;displays=$displays;catalog=$catalog;verifiedAt=(Get-Date).ToString('o')} |
        ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $output 'clone-verification.json') -Encoding utf8
    'CLONE_ISOLATION_OK independentFiles=3 independentDatabases=3 independentWindows=2'
} finally {
    foreach ($entry in $displays) { Invoke-Core "display-release|$($entry.displayId)" | Out-Null }
}
