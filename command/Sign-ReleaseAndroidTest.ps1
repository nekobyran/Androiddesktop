param(
    [string]$JdkHome = 'H:\vibecoding\sdk\jdk-temurin21',
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
. (Join-Path $PSScriptRoot 'Get-AndroidReleaseSigning.ps1')
$signing = Get-AndroidReleaseSigning -ProjectRoot $root
$inputApk = Join-Path $root 'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk'
if (!(Test-Path -LiteralPath $inputApk -PathType Leaf)) { throw 'Build assembleReleaseAndroidTest before signing.' }
if (!$OutputDirectory) { $OutputDirectory = Split-Path -Parent $inputApk }
$outDir = [IO.Path]::GetFullPath($OutputDirectory, $root)
New-Item -ItemType Directory -Path $outDir -Force | Out-Null
$testApk = Join-Path $outDir 'app-release-androidTest-signed.apk'
$buildTools = 'D:/vibecoding/sdk/android/build-tools/36.1.0'
& (Join-Path $buildTools 'zipalign.exe') -p -f 4 $inputApk $testApk
if ($LASTEXITCODE) { throw "Test APK alignment failed: $LASTEXITCODE" }

$java = Join-Path $JdkHome 'bin/java.exe'
$signer = Join-Path $buildTools 'lib/apksigner.jar'
$start = [Diagnostics.ProcessStartInfo]::new($java)
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.Environment['ANDROIDDESKTOP_SIGN_STORE_PASSWORD'] = $signing.StorePassword
$start.Environment['ANDROIDDESKTOP_SIGN_KEY_PASSWORD'] = $signing.KeyPassword
foreach ($arg in @('-jar', $signer, 'sign', '--ks', $signing.Keystore, '--ks-key-alias', $signing.Alias,
    '--ks-pass', 'env:ANDROIDDESKTOP_SIGN_STORE_PASSWORD', '--key-pass', 'env:ANDROIDDESKTOP_SIGN_KEY_PASSWORD', $testApk)) {
    $start.ArgumentList.Add($arg)
}
$process = [Diagnostics.Process]::Start($start)
try {
    $process.WaitForExit()
    if ($process.ExitCode) { throw "Test APK signing failed: $($process.ExitCode)" }
} finally { $process.Dispose() }
& $java -jar $signer verify $testApk
if ($LASTEXITCODE) { throw "Test APK signature verification failed: $LASTEXITCODE" }
Write-Output "SIGNED_TEST_APK=$testApk"
