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
$tag = 'v0.3.11'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.11 shell system-context compatibility release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Fixes the OnePlus Android 16 trusted-display failure reported by v0.3.10: ContextWrapper(null) caused OEM DisplayManager code to throw getSystemServiceName(Class) NullPointerException during VirtualDisplay creation.
- ShellCoreMain no longer permits a null Context base. It first reuses the current ActivityThread system context and falls back to ActivityThread.systemMain().getSystemContext() when an app_process/UserService process has no usable current system context.
- Keeps the shell identity explicit (com.android.shell, uid 2000/root, AttributionSource) while allowing OEM framework code to use normal Context services/resources safely.
- If system-context construction itself fails, CORE now returns a concrete shell-context-init cause with per-attempt diagnostics instead of hiding the problem behind a ContextWrapper NullPointerException.
- Keeps bounded Shizuku/Sui startup, bounded Wireless ADB shell/bootstrap watchdogs, shell-owned TRUSTED VirtualDisplay and AVC MediaCodec streaming from v0.3.10.
- Retains the repeatable real-Huawei adb cold-launch gate and Material 3 UI without mixing unrelated launcher/wallpaper/Rust worktree changes into this release.

Verification: Android AIDL/Kotlin/Java debug compilation, unit-test task, lint, real adb app_process ShellCoreMain context/display probe where supported, stable signed Release build, package badging, APK signature verification and SHA-256 verification.

Boundary: final OnePlus OPD2404 Android 16 OEM runtime confirmation still requires installing this build on that device; no success claim is made before that physical-device retest.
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
                '--title', 'Androiddesktop 0.3.11 shell system-context compatibility',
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
