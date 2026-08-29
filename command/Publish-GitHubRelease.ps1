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
$tag = 'v0.3.5'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.5 Xiaomi/HyperOS ADB stream-lifecycle compatibility release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Fixes the libadb 3.1.1 remote-close/read race that surfaced on Xiaomi Android 16 as `IOException: Stream closed` after Wireless ADB had already connected.
- Reads shell output as raw bytes and treats only a confirmed closed ADB stream as EOF, preserving output already delivered before the remote CLSE packet.
- Keeps other I/O failures fatal instead of swallowing transport errors, so real ADB failures remain diagnosable.
- Retains the v0.3.4 standalone ShellCoreMain/core-dex path, app_process/dalvikvm runtime matrix, detach modes, and ABI/zygote ordering.
- Retains Wireless debugging return detection and automatic core recovery while onboarding stays incomplete until authenticated CORE is actually ready.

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
        '--title', 'Androiddesktop 0.3.5 Xiaomi/HyperOS ADB stream compatibility',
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
