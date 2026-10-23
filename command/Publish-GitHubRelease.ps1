<#
Create a formal GitHub Release for nekobyran/Androiddesktop.

Run:
  powershell -NoProfile -File command/Publish-GitHubRelease.ps1 `
    -Tag v0.3.35 -Title "Androiddesktop 0.3.35" `
    -NotesFile docs/release-0.3.35.md `
    -Assets artifacts/Androiddesktop-0.3.35-source.zip

The four per-ABI release APKs under artifacts are always attached; any -Assets
entries (for example the source ZIP) are appended and de-duplicated. All assets
are checked before anything is created.

Flow: create the draft with no assets, upload each asset one at a time, verify
every asset is state=uploaded with the local byte size, then promote to a formal
latest release. An existing draft with the same tag is resumed; a published
release ends the script without changes. Uploads run over HTTP/1.1 because
large bodies intermittently hit 408 inactivity timeouts over HTTP/2.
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
    # gh uploads large assets through net/http; HTTP/2 flow control caused
    # "408 Upload body timed out due to inactivity". Force HTTP/1.1 for every call.
    $psi.Environment['GODEBUG'] = if ($psi.Environment.ContainsKey('GODEBUG')) {
        "$($psi.Environment['GODEBUG']),http2client=0"
    } else {
        'http2client=0'
    }
    foreach ($argument in $ArgumentList) {
        $null = $psi.ArgumentList.Add($argument)
    }

    $process = [System.Diagnostics.Process]::Start($psi)
    # Read both pipes concurrently so a 200MB upload cannot deadlock on a full buffer.
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()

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

function Get-ReleaseAssets {
    $view = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'assets')
    if ([string]::IsNullOrWhiteSpace($view.StdOut)) { return @() }
    $parsed = $view.StdOut | ConvertFrom-Json
    return @($parsed.assets)
}

$existing = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'databaseId,isDraft,url,assets') -AllowFailure
if ($existing.ExitCode -eq 0) {
    $release = $existing.StdOut | ConvertFrom-Json
    if ($release.isDraft -ne $true) {
        "RELEASE_ALREADY_PUBLISHED tag=$Tag releaseId=$($release.databaseId) url=$($release.url)"
        'No changes made: a published release is never modified by this script.'
        exit 0
    }
    "RELEASE_RESUME_DRAFT tag=$Tag releaseId=$($release.databaseId)"
} else {
    $create = Invoke-Gh -ArgumentList @(
        'release', 'create', $Tag,
        '--repo', $repo,
        '--target', 'main',
        '--title', $Title,
        '--notes-file', $notesPath,
        '--draft'
    )
    if (-not [string]::IsNullOrWhiteSpace($create.StdOut)) { $create.StdOut }
    if (-not [string]::IsNullOrWhiteSpace($create.StdErr)) { $create.StdErr }
    "RELEASE_DRAFT_CREATED tag=$Tag"
}

foreach ($assetPath in $assetPaths) {
    $assetName = [System.IO.Path]::GetFileName($assetPath)
    $localBytes = (Get-Item -LiteralPath $assetPath).Length
    $remote = @(Get-ReleaseAssets) | Where-Object { $_.name -eq $assetName } | Select-Object -First 1
    if ($null -ne $remote -and $remote.state -eq 'uploaded' -and [long]$remote.size -eq [long]$localBytes) {
        "ASSET_SKIP name=$assetName state=uploaded bytes=$localBytes"
        continue
    }
    $remoteState = if ($null -ne $remote) { $remote.state } else { 'absent' }
    "ASSET_UPLOAD name=$assetName remoteState=$remoteState bytes=$localBytes"
    try {
        $upload = Invoke-Gh -ArgumentList @('release', 'upload', $Tag, $assetPath, '--repo', $repo, '--clobber')
    } catch {
        "ASSET_UPLOAD_FAILED name=$assetName draftPreserved=true"
        throw
    }
    if (-not [string]::IsNullOrWhiteSpace($upload.StdOut)) { $upload.StdOut }
}

$finalAssets = @(Get-ReleaseAssets)
foreach ($assetPath in $assetPaths) {
    $assetName = [System.IO.Path]::GetFileName($assetPath)
    $localBytes = (Get-Item -LiteralPath $assetPath).Length
    $remote = $finalAssets | Where-Object { $_.name -eq $assetName } | Select-Object -First 1
    if ($null -eq $remote) { throw "Asset missing after upload: $assetName" }
    if ($remote.state -ne 'uploaded') { throw "Asset not uploaded: $assetName state=$($remote.state)" }
    if ([long]$remote.size -ne [long]$localBytes) {
        throw "Asset size mismatch: $assetName remote=$($remote.size) local=$localBytes"
    }
    "ASSET_OK name=$assetName state=uploaded bytes=$localBytes"
}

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
