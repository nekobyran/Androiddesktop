<#
Create a formal GitHub Release for nekobyran/Androiddesktop.

Stable release (local validation before publishing):
  pwsh -NoProfile -File command/Publish-GitHubRelease.ps1 `
    -Tag v0.0.1 -Title "Androiddesktop 0.0.1" `
    -NotesFile docs/release-0.0.1.md `
    -ReleaseDirectory release/androiddesktop-android/android/release/v0.0.1 `
    -ValidateOnly

Run the same command without -ValidateOnly to publish. Use -Assets to add
other files, such as a source ZIP. The release directory must contain exactly
one Androiddesktop-<version>-vc<code>-<abi>.apk for each ABI. Stable releases
also require neko-update-channel.json and neko-data-pack.b64 in that directory.
Pass -TargetCommitish with the published source commit used to build the APKs.

Prerelease example (alpha/beta/rc tags are detected automatically):
  pwsh -NoProfile -File command/Publish-GitHubRelease.ps1 `
    -Tag v0.0.2-beta.1 -Title "Androiddesktop 0.0.2 beta 1" `
    -NotesFile docs/release-0.0.2-beta.1.md `
    -ReleaseDirectory D:/vibecoding/release/Androiddesktop/release/v0.0.2-beta.1 `
    -Prerelease -ValidateOnly

For an existing historical workflow with unversioned APKs in artifacts/,
pass -LegacyArtifacts instead of -ReleaseDirectory. Those APK names cannot be
discovered by the current updater and are unsuitable for new update releases.

A draft is created or resumed and verified before publication. With
-DataPackOnly, only the data pack channel on the latest stable release is updated.
Prereleases are not marked latest. No APKs are copied by this script.
#>
param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [string]$Title,
    [string]$NotesFile,
    [switch]$DataPackOnly,
    [string]$ReleaseDirectory = '',
    [string[]]$Assets = @(),
    [switch]$LegacyArtifacts,
    [switch]$Prerelease,
    [switch]$ValidateOnly,
    [string]$TargetCommitish = ''
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path

if (!$DataPackOnly) {
    if (!$Title -or !$NotesFile) { throw 'Pass -Title and -NotesFile for an Android release.' }
    $notesCandidate = if ([IO.Path]::IsPathRooted($NotesFile)) { $NotesFile } else { Join-Path $root $NotesFile }
    if (!(Test-Path -LiteralPath $notesCandidate -PathType Leaf)) { throw "Release notes file missing: $notesCandidate" }
    $notesPath = (Resolve-Path -LiteralPath $notesCandidate).Path
}

$version = if ($Tag.StartsWith('v', [System.StringComparison]::Ordinal)) { $Tag.Substring(1) } else { $Tag }
$isPrerelease = $Prerelease.IsPresent -or $version -match '(?i)(alpha|beta|rc)'
$versionCode = 'legacy'
if ($DataPackOnly) {
    if (!$ReleaseDirectory -or $LegacyArtifacts -or $isPrerelease -or $Assets.Count) {
        throw '-DataPackOnly requires a release directory and a stable tag.'
    }
    $releaseDir = [IO.Path]::GetFullPath($ReleaseDirectory, $root)
    $channelPath = Join-Path $releaseDir 'neko-update-channel.json'
    $pack = (Get-Content -LiteralPath $channelPath -Raw -Encoding UTF8 | ConvertFrom-Json).pack
    if ($pack.version -notmatch '^\d{1,4}(\.\d{1,4}){3}$') { throw 'Invalid data pack version.' }
    $packName = "neko-data-pack-$($pack.version).b64"
    $defaultAssets = @((Join-Path $releaseDir $packName), $channelPath)
} elseif ($LegacyArtifacts) {
    if (-not [string]::IsNullOrWhiteSpace($ReleaseDirectory)) { throw 'Use either -ReleaseDirectory or -LegacyArtifacts, not both.' }
    Write-Warning 'Legacy APK names are not discoverable by the current updater; use -ReleaseDirectory for new releases.'
    $defaultAssets = @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86') |
        ForEach-Object { Join-Path $root "artifacts\Androiddesktop-release-$_.apk" }
} else {
    if ([string]::IsNullOrWhiteSpace($ReleaseDirectory)) { throw 'Specify -ReleaseDirectory for a new release, or -LegacyArtifacts for the historical unversioned APKs.' }
    $directoryCandidate = if ([System.IO.Path]::IsPathRooted($ReleaseDirectory)) { $ReleaseDirectory } else { Join-Path $root $ReleaseDirectory }
    if (!(Test-Path -LiteralPath $directoryCandidate -PathType Container)) { throw "Release directory missing: $directoryCandidate" }
    $releaseDir = (Resolve-Path -LiteralPath $directoryCandidate).Path

    $pattern = '^Androiddesktop-{0}-vc(?<code>[0-9]+)-(?<abi>arm64-v8a|armeabi-v7a|x86_64|x86)\.apk$' -f [regex]::Escape($version)
    $apkPattern = [regex]::new($pattern, [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
    $matchesByAbi = @(
        foreach ($file in Get-ChildItem -LiteralPath $releaseDir -File) {
            $match = $apkPattern.Match($file.Name)
            if ($match.Success) {
                [long]$code = 0
                if (-not [long]::TryParse($match.Groups['code'].Value, [ref]$code)) { throw "Invalid versionCode in $($file.Name)" }
                [pscustomobject]@{ Abi = $match.Groups['abi'].Value; Code = $code; Path = $file.FullName }
            }
        }
    )
    $defaultAssets = @()
    $versionCodes = @()
    foreach ($abi in @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86')) {
        $matching = @($matchesByAbi | Where-Object { $_.Abi -eq $abi })
        if ($matching.Count -ne 1) { throw "Expected exactly one APK for version $version and ABI $abi; found $($matching.Count) in $releaseDir" }
        $defaultAssets += $matching[0].Path
        $versionCodes += $matching[0].Code
    }
    if (@($versionCodes | Select-Object -Unique).Count -ne 1) {
        throw "The four APKs must have the same versionCode: $($versionCodes -join ', ')"
    }
    $versionCode = $versionCodes[0]
    if (-not $isPrerelease) {
        $defaultAssets += Join-Path $releaseDir 'neko-update-channel.json'
        $defaultAssets += Join-Path $releaseDir 'neko-data-pack.b64'
    }
}

$Assets = @($defaultAssets) + @($Assets)
$assetPaths = @()
foreach ($asset in $Assets) {
    $candidate = if ([System.IO.Path]::IsPathRooted($asset)) { $asset } else { Join-Path $root $asset }
    if (!(Test-Path -LiteralPath $candidate -PathType Leaf)) { throw "Release asset missing: $candidate" }
    $resolved = (Resolve-Path -LiteralPath $candidate).Path
    $assetName = [System.IO.Path]::GetFileName($resolved)
    $duplicate = @($assetPaths | Where-Object { [System.IO.Path]::GetFileName($_) -eq $assetName -and $_ -ne $resolved })
    if ($duplicate.Count -gt 0) { throw "Release assets have the same filename: $assetName" }
    if ($assetPaths -notcontains $resolved) { $assetPaths += $resolved }
}

$repo = 'nekobyran/Androiddesktop'
if ($DataPackOnly -or (!$LegacyArtifacts -and !$isPrerelease)) {
    if (!$DataPackOnly) {
        $channelPath = Join-Path $releaseDir 'neko-update-channel.json'
        $pack = (Get-Content -LiteralPath $channelPath -Raw -Encoding UTF8 | ConvertFrom-Json).pack
        $packName = 'neko-data-pack.b64'
    }
    $packBytes = (Get-Item -LiteralPath (Join-Path $releaseDir $packName)).Length
    $expectedUrl = "https://github.com/$repo/releases/download/$Tag/$packName"
    $validUrl = $pack.url -ceq $expectedUrl -or (!$DataPackOnly -and $pack.url -ceq $packName)
    if (!$validUrl -or !$pack.version -or $pack.encoding -ne 'base64' -or $packBytes -le 0 -or
        ($pack.size -and [long]$pack.size -ne $packBytes)) {
        throw "Data pack channel does not match $packName."
    }
    if (!$DataPackOnly -and $pack.minAppVersionCode -gt $versionCode) {
        throw 'The data pack requires a newer APK build than this release provides.'
    }

    $payloadStream = [IO.File]::OpenRead((Join-Path $releaseDir $packName))
    try {
        $decoder = [Security.Cryptography.CryptoStream]::new(
            $payloadStream, [Security.Cryptography.FromBase64Transform]::new(),
            [Security.Cryptography.CryptoStreamMode]::Read, $true
        )
        try {
            $zip = [IO.Compression.ZipArchive]::new($decoder, [IO.Compression.ZipArchiveMode]::Read, $true)
            try {
                $entry = $zip.GetEntry('pack.json')
                if (!$entry) { throw "$packName has no pack.json." }
                $reader = [IO.StreamReader]::new($entry.Open())
                try { $manifest = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
                $files = @($zip.Entries | Where-Object Name | Where-Object FullName -CNE 'pack.json')
                if ($manifest.version -cne $pack.version -or $manifest.minAppVersionCode -ne $pack.minAppVersionCode -or
                    !$files.Count -or $manifest.files.Count -ne $files.Count) {
                    throw 'Data pack manifest does not match the channel or the archive.'
                }
                $entries = [Collections.Generic.Dictionary[string, long]]::new([StringComparer]::Ordinal)
                foreach ($file in $files) { $entries.Add($file.FullName, $file.Length) }
                foreach ($file in $manifest.files) {
                    if (!$entries.ContainsKey($file.path) -or $entries[$file.path] -ne $file.size) {
                        throw "Data pack manifest entry does not match the archive: $($file.path)"
                    }
                    $null = $entries.Remove($file.path)
                }
            } finally {
                $zip.Dispose()
            }
        } finally {
            $decoder.Dispose()
        }
    } finally {
        $payloadStream.Dispose()
    }
}
$promoteArgs = @('release', 'edit', $Tag, '--repo', $repo, '--draft=false')
if ($isPrerelease) {
    $promoteArgs += @('--prerelease', '--latest=false')
} else {
    $promoteArgs += @('--prerelease=false', '--latest')
}

if ($ValidateOnly) {
    "VALIDATION_OK tag=$Tag version=$version versionCode=$versionCode prerelease=$isPrerelease"
    if ($DataPackOnly) { "DATA_PACK candidate=$($pack.version) minAppVersionCode=$($pack.minAppVersionCode)" }
    else { "PROMOTE $($promoteArgs -join ' ')" }
    foreach ($assetPath in $assetPaths) {
        "ASSET path=$assetPath bytes=$((Get-Item -LiteralPath $assetPath).Length)"
    }
    return
}

if (!$DataPackOnly -and !$LegacyArtifacts -and [string]::IsNullOrWhiteSpace($TargetCommitish)) {
    throw 'Pass -TargetCommitish with the source commit for this release.'
}
if ($LegacyArtifacts -and !$TargetCommitish) { $TargetCommitish = 'main' }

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
    $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [Text.Encoding]::UTF8
    # Use HTTP/1.1 after the observed 408 upload failure.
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

if ($DataPackOnly) {
    $latestEndpoint = "repos/$repo/releases/latest"
    $latest = (Invoke-Gh @('api', $latestEndpoint)).StdOut | ConvertFrom-Json
    if ($latest.tag_name -cne $Tag -or $latest.immutable) {
        throw "The data pack target $Tag must be the latest mutable Android release."
    }

    $channelName = 'neko-update-channel.json'
    $current = $latest.assets | Where-Object name -CEQ $channelName
    if ($current) {
        $feedDownload = Invoke-Gh @('release', 'download', $Tag, '--repo', $repo, '--pattern', $channelName, '--output', '-')
        $currentFeed = $feedDownload.StdOut | ConvertFrom-Json
        if ([version]$pack.version -le [version]$currentFeed.pack.version) {
            throw "The published data pack version is already $($currentFeed.pack.version) or newer."
        }
    }
    $uploadCode = @(
        foreach ($asset in $latest.assets) {
            if ($asset.name -match '^Androiddesktop-.+-vc(\d+)-.+\.apk$') { [int]$Matches[1] }
        }
    ) | Measure-Object -Maximum
    if (!$uploadCode.Count -or $pack.minAppVersionCode -gt $uploadCode.Maximum) {
        throw "Data pack requires an APK build newer than those on $Tag."
    }

    $payloadAsset = $latest.assets | Where-Object name -CEQ $packName
    if ($payloadAsset) {
        # An earlier attempt can leave the versioned payload uploaded before the channel switch.
        $remoteText = (Invoke-Gh @('release', 'download', $Tag, '--repo', $repo, '--pattern', $packName, '--output', '-')).StdOut
        if ($remoteText -cne (Get-Content -LiteralPath $assetPaths[0] -Raw)) {
            throw "Data pack asset $packName already exists with different content."
        }
    } else {
        $null = Invoke-Gh @('release', 'upload', $Tag, $assetPaths[0], '--repo', $repo)
        Start-Sleep -Seconds 2
    }

    $pendingName = "neko-update-channel-$($pack.version).json"
    $pendingPath = Join-Path $releaseDir $pendingName
    Copy-Item -LiteralPath $channelPath -Destination $pendingPath -Force
    $null = Invoke-Gh @('release', 'upload', $Tag, $pendingPath, '--repo', $repo, '--clobber')

    $latest = (Invoke-Gh @('api', $latestEndpoint)).StdOut | ConvertFrom-Json
    $expectedCurrentId = if ($current) { $current.id }
    $currentId = ($latest.assets | Where-Object name -CEQ $channelName).id
    $pending = $latest.assets | Where-Object name -CEQ $pendingName
    $payloadAsset = $latest.assets | Where-Object name -CEQ $packName
    if ($latest.tag_name -cne $Tag -or $currentId -ne $expectedCurrentId -or
        $pending.state -ne 'uploaded' -or $pending.size -ne (Get-Item -LiteralPath $pendingPath).Length -or
        $payloadAsset.state -ne 'uploaded' -or $payloadAsset.size -ne $packBytes) {
        throw 'The latest release changed or an asset upload is incomplete.'
    }

    if ($current) {
        $currentEndpoint = "repos/$repo/releases/assets/$($current.id)"
        $null = Invoke-Gh @('api', '--method', 'PATCH', $currentEndpoint, '-f', "name=neko-update-channel-previous-$($current.id).json")
    }
    try {
        $null = Invoke-Gh @('api', '--method', 'PATCH', "repos/$repo/releases/assets/$($pending.id)", '-f', "name=$channelName")
    } catch {
        if ($current) {
            $restore = Invoke-Gh @('api', '--method', 'PATCH', $currentEndpoint, '-f', "name=$channelName") -AllowFailure
            if ($restore.ExitCode -ne 0) { Write-Warning "Previous channel restore failed: $($restore.StdErr)" }
        }
        throw
    }
    "DATA_PACK_PUBLISHED version=$($pack.version) url=$($latest.html_url)"
    return
}

function Get-ReleaseAssets {
    $view = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'assets')
    if ([string]::IsNullOrWhiteSpace($view.StdOut)) { return @() }
    $parsed = $view.StdOut | ConvertFrom-Json
    return @($parsed.assets)
}

$existing = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'databaseId,isDraft,url,targetCommitish') -AllowFailure
if ($existing.ExitCode -eq 0) {
    $release = $existing.StdOut | ConvertFrom-Json
    if ($release.isDraft -ne $true) {
        if (!$LegacyArtifacts -and $release.targetCommitish -cne $TargetCommitish) {
            throw "Published release $Tag targets $($release.targetCommitish). Expected $TargetCommitish."
        }
        "RELEASE_ALREADY_PUBLISHED tag=$Tag releaseId=$($release.databaseId) url=$($release.url)"
        return
    }
    if ($release.targetCommitish -cne $TargetCommitish) {
        throw "Existing draft $Tag targets $($release.targetCommitish). Expected $TargetCommitish."
    }
    "RELEASE_RESUME_DRAFT tag=$Tag releaseId=$($release.databaseId)"
} else {
    $createArgs = @(
        'release', 'create', $Tag,
        '--repo', $repo,
        '--target', $TargetCommitish,
        '--title', $Title,
        '--notes-file', $notesPath,
        '--draft'
    )
    if ($isPrerelease) { $createArgs += '--prerelease' }
    $create = Invoke-Gh -ArgumentList $createArgs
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
    Start-Sleep -Seconds 2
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

$promote = Invoke-Gh -ArgumentList $promoteArgs
if (-not [string]::IsNullOrWhiteSpace($promote.StdOut)) { $promote.StdOut }
if (-not [string]::IsNullOrWhiteSpace($promote.StdErr)) { $promote.StdErr }

'---release---'
$finalView = Invoke-Gh -ArgumentList @('release', 'view', $Tag, '--repo', $repo, '--json', 'url,tagName,targetCommitish,assets', '--jq', '{url,tagName,targetCommitish,assets:[.assets[]|{name,size,state,url}]}')
$finalView.StdOut
'---assets---'
$assetPaths
