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
$tag = 'v0.3.10'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.10 bounded Wireless ADB CORE startup + real Huawei ADB verification release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Fixes the Wireless ADB failure mode where libadb shell stream reads could block indefinitely waiting for EOF and leave Androiddesktop showing CORE startup forever.
- Every app-local libadb shell command now has a hard read budget. On timeout Androiddesktop closes the AdbStream, disconnects the stale libadb transport, cancels the worker and returns an actionable failure.
- Wraps the complete Wireless ADB CORE bootstrap in a 15-second total budget, so transport/runtime/core startup cannot remain in an infinite loading state.
- Adds adbCore=stage=... detail=... to automatic CORE clipboard diagnostics, including adb-shell-timeout, bootstrap-timeout, probe-shell and runtime-discovery stages.
- Keeps the v0.3.9 bounded Shizuku/Sui UserService startup path and the shell-owned TRUSTED VirtualDisplay + AVC MediaCodec architecture.
- Adds command/Test-RealAdbHuawei.ps1 as a repeatable physical-device gate. On a real HUAWEI BRQ-AN00 (HarmonyOS 4.2 / EMUI 14.2, Android API 31), adb shell was uid=2000 and Huawei Calculator, File Manager and AppGallery all completed real cold launches with live process/resumed-activity verification.
- Preserves Material 3 UI and keeps historical Wireless ADB pairing separate from current transport state.

Verification: real adb Huawei physical-device app launch test, Android AIDL/Kotlin/Java debug compilation, unit-test task, lint, stable signed Release build, package badging, APK signature verification and SHA-256 verification.

Boundary: the physical Huawei device currently has an older Androiddesktop installation and the execution environment blocked adb install -r of the new APK, so the real-device proof covers adb shell/uid/activity launch behavior rather than claiming the final v0.3.10 APK itself ran on that Huawei device.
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
                '--title', 'Androiddesktop 0.3.10 bounded Wireless ADB CORE startup',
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
