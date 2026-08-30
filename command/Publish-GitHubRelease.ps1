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
$tag = 'v0.3.9'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.9 bounded Shizuku CORE startup + diagnostics release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Fixes the v0.3.8 failure mode where a synchronous Shizuku UserService Binder start call could leave Androiddesktop showing “CORE 启动中” indefinitely.
- Wraps Shizuku UserService UID/start/state Binder transactions in hard client-side timeouts and keeps the total Shizuku CORE bootstrap within a bounded budget.
- Adds a 7-second UI watchdog: a stuck startup is marked failed, the stale daemon UserService is removed, and the operation becomes retryable instead of staying in an infinite loading state.
- Adds a stable Shizuku UserService tag plus app-version-based service versioning so Shizuku/Sui can reliably recreate updated service code; keeps daemon mode for normal CORE persistence.
- Adds the Shizuku v13 Context constructor compatibility path and preserves the default constructor used by older supported service behavior.
- Adds UserService-side startup stages and `getCoreState()` diagnostics covering bind, UID validation, core thread startup, loopback authentication, timeout, exit and exception state.
- Automatic CORE clipboard diagnostics now include `shizukuCore=stage=... binding=... serviceAlive=... detail=...`, making the next physical-device failure directly actionable.
- Keeps Shizuku/Sui as the preferred privileged transport and Wireless ADB as fallback; historical pairing is still kept separate from current ADB connectivity.
- Preserves shell-owned TRUSTED VirtualDisplay + AVC MediaCodec streaming and Material 3 UI.

Verification: Android AIDL/Kotlin/Java debug compilation, unit-test task, lint, stable signed Release build, package badging, APK signature verification and SHA-256 verification. Emulator runtime verification remains skipped per project instruction.

Boundary: Shizuku follows Android's security model. Androiddesktop does not bypass Shizuku authorization, system confirmations, signature-level permissions or root restrictions.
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
                '--title', 'Androiddesktop 0.3.9 bounded Shizuku CORE startup diagnostics',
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
