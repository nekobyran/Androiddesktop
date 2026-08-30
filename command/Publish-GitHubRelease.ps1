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
$tag = 'v0.3.7'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.7 shell-owned trusted-display architecture release for Android 16 arbitrary-app launching.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Migrates the desktop shell/settings surfaces toward a real Material 3 theme with dynamic color, edge-to-edge layout, Material controls, reusable Material action menus and shared content/window motion.
- Splits Settings into a persistent side navigation for Dock, DockFinder, Start menu and Bottom bar configuration.
- Persists the Wireless ADB RSA key/certificate and authorization state so a prior authorization is reused across ordinary app restarts; persistent-core failure no longer forces re-pairing.
- Separates ADB transport connectivity from verified shell readiness and only reports shell ready after `id -u` confirms uid 2000.
- Automatically copies CORE/ADB failure diagnostics with app version, Android version and device model to the clipboard, while de-duplicating rapid repeats.
- Keeps the Xiaomi/HyperOS libadb remote-close/read race tolerance from v0.3.5.
- Removes the app-owned untrusted VirtualDisplay path that Android 10+ cannot use for arbitrary third-party activities.
- Moves VirtualDisplay ownership into the uid=2000 shell core and requests Android 13+ TRUSTED/OWN_DISPLAY_GROUP plus Android 14+ OWN_FOCUS/DEVICE_DISPLAY_GROUP semantics; it intentionally omits ALWAYS_UNLOCKED because Android 16 checks that flag through a separate permission not required for trusted activity hosting.

- Streams the shell-owned display through a local H.264 MediaCodec encoder/decoder path into the managed desktop window; the long-lived video stream never occupies the bounded core command dispatcher.
- Resolves the real MAIN/LAUNCHER component and launches only after the trusted display video channel is connected; there is no ADB am-start fallback to an app-owned display.
- Keeps PixelCopy visible-first-frame verification so an accepted launch command with an empty/black trusted display is reported as a terminal failure and automatically copied for diagnosis.

Verification: Android debug compilation, unit-test task, lint, stable signed Release build, package badging, APK signature verification and SHA-256 verification. Emulator runtime verification remains skipped per project instruction.

Boundary: this release uses Android's Wireless debugging/ADB security model; it does not bypass system confirmation, signature-level permissions or root restrictions.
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
        '--title', 'Androiddesktop 0.3.7 trusted shell display + Android 16 app launch',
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
