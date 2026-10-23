<#
Create a formal GitHub Release for nekobyran/Androiddesktop.

Run:
  powershell -NoProfile -File command/Publish-GitHubRelease.ps1 `
    -Tag v0.3.35 -Title "Androiddesktop 0.3.35" `
    -NotesFile docs/release-0.3.35.md `
    -Assets artifacts/Androiddesktop-0.3.35-source.zip

The four per-ABI release APKs under artifacts are always attached; any -Assets
entries (for example the source ZIP) are appended and de-duplicated. All assets
are checked before anything is created. The release is created as a draft with
every asset, then promoted with --draft=false --latest.
#>
param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [Parameter(Mandatory = $true)][string]$Title,
    [Parameter(Mandatory = $true)][string]$NotesFile,
    [string[]]$Assets = @()
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path

$notesCandidate = if ([System.IO.Path]::IsPathRooted($NotesFile)) { $NotesFile } else { Join-Path $root $NotesFile }
if (!(Test-Path -Path $notesCandidate -PathType Leaf)) { throw "Release notes file missing: $notesCandidate" }
$notesPath = (Resolve-Path -Path $notesCandidate).Path

$defaultAssets = @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86') |
    ForEach-Object { Join-Path $root "artifacts\Androiddesktop-release-$_.apk" }
$Assets = @($defaultAssets) + @($Assets)
$assetPaths = @()
foreach ($asset in $Assets) {
    $candidate = if ([System.IO.Path]::IsPathRooted($asset)) { $asset } else { Join-Path $root $asset }
    if (!(Test-Path -Path $candidate -PathType Leaf)) { throw "Release asset missing: $candidate" }
    $resolved = (Resolve-Path -Path $candidate).Path
    if ($assetPaths -notcontains $resolved) { $assetPaths += $resolved }
}
if ($assetPaths.Count -eq 0) { throw 'No release assets were provided.' }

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

$repo = 'nekobyran/Androiddesktop'

function Invoke-Gh {
    param(
        [Parameter(Mandatory = $true)][string[]]$ArgumentList,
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

$existing = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'url,tagName') -AllowFailure
if ($existing.ExitCode -eq 0) {
    throw "GitHub Release already exists: $Tag"
}

$createArgs = @(
    'release', 'create', $Tag
) + $assetPaths + @(
    '--repo', $repo,
    '--target', 'main',
    '--title', $Title,
    '--notes-file', $notesPath,
    '--draft'
)
$publish = Invoke-Gh -ArgumentList $createArgs
if (-not [string]::IsNullOrWhiteSpace($publish.StdOut)) { $publish.StdOut }
if (-not [string]::IsNullOrWhiteSpace($publish.StdErr)) { $publish.StdErr }

$promote = Invoke-Gh -ArgumentList @(
    'release', 'edit', $Tag,
    '--repo', $repo,
    '--draft=false',
    '--latest'
)
if (-not [string]::IsNullOrWhiteSpace($promote.StdOut)) { $promote.StdOut }
if (-not [string]::IsNullOrWhiteSpace($promote.StdErr)) { $promote.StdErr }

'---release---'
$finalView = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'url,tagName,targetCommitish,assets')
$finalView.StdOut
'---assets---'
$assetPaths
