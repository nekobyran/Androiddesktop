$ErrorActionPreference = 'Stop'
$apk = 'D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release.apk'
if (!(Test-Path -Path $apk)) { throw "APK missing: $apk" }

$ghCommand = Get-Command gh -ErrorAction SilentlyContinue
$gh = if ($ghCommand) {
    [string]$ghCommand.Source
} else {
    $winGetRoot = Join-Path $HOME 'AppData\Local\Microsoft\WinGet\Packages'
    if (Test-Path $winGetRoot) {
        Get-ChildItem $winGetRoot -Filter gh.exe -File -Recurse -Depth 6 -ErrorAction SilentlyContinue |
            Select-Object -First 1 -ExpandProperty FullName
    }
}
if ([string]::IsNullOrWhiteSpace($gh) -or !(Test-Path $gh)) {
    throw 'GitHub CLI (gh.exe) was not found in PATH or the WinGet package directory.'
}


$hash = (Get-FileHash -Algorithm SHA256 -Path $apk).Hash
$bytes = (Get-Item -Path $apk).Length
$tag = 'v0.3.8'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.8 Shizuku/Sui-first privileged CORE recovery release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Makes Shizuku/Sui the preferred privileged transport. When Shizuku is already running and Androiddesktop is authorized, a Shizuku UserService starts the same authenticated CORE as shell uid=2000 or Sui/root uid=0 without Androiddesktop maintaining its own Wireless ADB transport.
- Keeps device-local Wireless ADB TLS pairing as an explicit fallback for devices without a usable Shizuku/Sui backend.
- Separates historical Wireless ADB pairing from current transport state; removes the misleading `wirelessAuthorizationSaved` status and no longer treats a saved key or prior pairing as proof that adbd is currently reachable.
- CORE diagnostics now include current Shizuku binder state, Androiddesktop Shizuku permission state, Shizuku backend uid, and whether Wireless ADB pairing was completed previously.
- Avoids unnecessary ADB discovery/connect waits when Shizuku is running but Androiddesktop is waiting for Shizuku permission.
- Adds Material 3 actions for opening Shizuku and the official Shizuku Android 11+ wireless-debugging setup guide, while keeping the direct ADB pairing workflow available below as a fallback.
- Adds OnePlus/OPPO guidance derived from the Shizuku troubleshooting flow: check developer-option permission monitoring and adb authorization timeout settings when the Shizuku backend is unstable.
- Preserves v0.3.7 shell-owned TRUSTED VirtualDisplay + AVC MediaCodec streaming, explicit launcher-component startup, visible-first-frame validation, and automatic terminal CORE-error clipboard diagnostics.

Verification: Android AIDL/Kotlin/Java debug compilation, unit-test task, lint, stable signed Release build, package badging, APK signature verification and SHA-256 verification. Emulator runtime verification remains skipped per project instruction.

Boundary: Shizuku still follows Android's security model. Non-root Shizuku must itself be running after device reboot; Androiddesktop does not bypass Shizuku authorization, system confirmations, signature-level permissions or root restrictions.
"@

function Invoke-Gh {
    param(
        [Parameter(Mandatory = $true)]
        [string[]]$ArgumentList,
        [switch]$AllowFailure
    )

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $gh
    $psi.WorkingDirectory = (Get-Location).Path
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    foreach ($argument in $ArgumentList) {
        $null = $psi.ArgumentList.Add($argument)
    }

    $process = [System.Diagnostics.Process]::Start($psi)
    $stdout = $process.StandardOutput.ReadToEnd()
    $stderr = $process.StandardError.ReadToEnd()
    $process.WaitForExit()

    if (-not $AllowFailure -and $process.ExitCode -ne 0) {
        $detail = if ([string]::IsNullOrWhiteSpace($stderr)) { $stdout.Trim() } else { $stderr.Trim() }
        throw "GitHub CLI failed with exit code $($process.ExitCode): $detail"
    }

    [pscustomobject]@{
        ExitCode = [int]$process.ExitCode
        StdOut = $stdout.Trim()
        StdErr = $stderr.Trim()
    }
}

$view = Invoke-Gh -ArgumentList @('release', 'view', $tag, '--repo', $repo, '--json', 'url,tagName,assets') -AllowFailure
if (-not [string]::IsNullOrWhiteSpace($view.StdOut)) { $view.StdOut }
if (-not [string]::IsNullOrWhiteSpace($view.StdErr)) { $view.StdErr }
"VIEW_EXIT=$($view.ExitCode)"

if ($view.ExitCode -eq 0) {
    $publish = Invoke-Gh -ArgumentList @('release', 'upload', $tag, $apk, '--repo', $repo, '--clobber')
} else {
    $publish = Invoke-Gh -ArgumentList @(
        'release', 'create', $tag, $apk,
        '--repo', $repo,
        '--target', 'main',
        '--title', 'Androiddesktop 0.3.8 Shizuku/Sui-first CORE recovery',
        '--notes', $notes
    )
}
if (-not [string]::IsNullOrWhiteSpace($publish.StdOut)) { $publish.StdOut }
if (-not [string]::IsNullOrWhiteSpace($publish.StdErr)) { $publish.StdErr }

"---release---"
$finalView = Invoke-Gh -ArgumentList @('release', 'view', $tag, '--repo', $repo, '--json', 'url,tagName,targetCommitish,assets')
$finalView.StdOut
"---artifact---"
"path=$apk"
"sha256=$hash"
"bytes=$bytes"
