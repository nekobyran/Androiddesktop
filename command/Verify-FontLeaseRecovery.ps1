param(
    [ValidateSet('127.0.0.1:16416')][string]$Serial='127.0.0.1:16416',
    [string]$OutputDirectory='verification/desktop-upgrade/runtime/mumu-1/font-lease-recovery'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$protocolSource=Get-Content -Raw -LiteralPath (Join-Path $root 'app/src/main/java/io/github/androiddesktop/PrivilegedCoreClient.kt')
$protocolMatches=[regex]::Matches($protocolSource,'(?m)^\s*const val CORE_PROTOCOL_VERSION\s*=\s*(\d+)\s*$')
if($protocolMatches.Count -ne 1){throw 'Expected exactly one CORE_PROTOCOL_VERSION constant.'}
$coreProtocol=[int]$protocolMatches[0].Groups[1].Value
if($coreProtocol -le 0){throw 'CORE_PROTOCOL_VERSION must be positive.'}
$protocolPattern="^OK .*pid=(\d+) protocol=$coreProtocol(?=\s|$)"
$adb='D:/vibecoding/sdk/android/platform-tools/adb.exe'
$output=Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force -Path $output | Out-Null
function Device([string[]]$Arguments) {
    $reply=& $adb -s $Serial @Arguments 2>&1
    if($LASTEXITCODE -ne 0){throw "Owned emulator command failed: $($reply -join ' ')"}
    return @($reply)
}
$original=(Device @('shell','settings','--user','0','get','system','font_scale') -join '').Trim()
$taskToken=(Device @('shell','cat','/sdcard/Android/data/io.github.androiddesktop.dev/files/androiddesktop-core.token') -join '').Trim()
Device @('forward','tcp:38389','localabstract:adesktop_core_control') | Out-Null
function Core([string]$Command) {
    $client=[Net.Sockets.TcpClient]::new('127.0.0.1',38389)
    try {
        $client.ReceiveTimeout=8000
        $writer=[IO.StreamWriter]::new($client.GetStream()); $writer.AutoFlush=$true
        $writer.WriteLine($taskToken+'|'+$Command)
        $reader=[IO.StreamReader]::new($client.GetStream())
        return $reader.ReadLine()
    } finally {$client.Dispose()}
}
$evidence=[Collections.Generic.List[string]]::new()
try {
    foreach($preserveManual in @($false,$true)) {
        $ping=Core 'ping'
        if($ping -notmatch $protocolPattern){throw 'Authenticated owned core not available.'}
        $coreProcess=[int]$Matches[1]
        $created=Core 'display-create|800|600|160|60'
        if($created -notmatch '^OK .*displayId=(\d+)'){throw $created}
        $display=$Matches[1]
        $profile=Core ('display-profile|'+$display+'|160|1.65')
        if($profile -notmatch '^OK '){throw $profile}
        if($preserveManual){Device @('shell','settings','--user','0','put','system','font_scale','1.8') | Out-Null}
        # Only the authenticated task-owned core on the owned emulator is terminated.
        Device @('shell','kill','-9',[string]$coreProcess) | Out-Null
        $stage=if($preserveManual){'manual'}else{'crash'}
        & (Join-Path $PSScriptRoot 'Start-ShellCore.ps1') -Serial $Serial -HostPackage 'io.github.androiddesktop.dev' -OutputDir (Join-Path $OutputDirectory $stage) -LocalPort 38389 -Restart
        $restored=(Device @('shell','settings','--user','0','get','system','font_scale') -join '').Trim()
        $lease=(Device @('shell','settings','--user','0','get','secure','androiddesktop_font_lease_v1') -join '').Trim()
        $expected=if($preserveManual){'1.8'}else{$original}
        if($restored -ne $expected -or $lease -ne 'null'){throw "Font lease restoration failed: stage=$stage font=$restored expected=$expected lease=$lease"}
        $evidence.Add("FONT_LEASE_OK stage=$stage killed=$coreProcess restored=$restored leaseCleared=true")
    }
} finally {
    Device @('shell','settings','--user','0','put','system','font_scale',$original) | Out-Null
    $evidence | Set-Content -LiteralPath (Join-Path $output 'recovery.txt') -Encoding utf8
}
$evidence
