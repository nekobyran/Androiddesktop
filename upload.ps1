#requires -Version 7.0
<#
.SYNOPSIS
Build and push Androiddesktop, publish a signed Android Release, or publish a data pack.
.EXAMPLE
./upload.ps1 -Publish -NotesFile docs/release-0.0.4.md -Files @('docs/release-0.0.4.md')
.EXAMPLE
./upload.ps1 -PublishDataPack -DataPackDirectory D:/path/to/pack -DataPackNote 'Updated resources'
.EXAMPLE
./upload.ps1 -BuildOnly
#>
[CmdletBinding(DefaultParameterSetName = 'Upload')]
param(
    [Parameter(ParameterSetName = 'Upload')]
    [Parameter(ParameterSetName = 'Publish')]
    [string[]]$Files = @(),
    [Parameter(ParameterSetName = 'Upload')]
    [Parameter(ParameterSetName = 'Publish')]
    [string]$CommitMessage,
    [Parameter(Mandatory, ParameterSetName = 'Build')]
    [switch]$BuildOnly,
    [Parameter(Mandatory, ParameterSetName = 'Publish')]
    [switch]$Publish,
    [Parameter(ParameterSetName = 'Publish')]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version,
    [Parameter(Mandatory, ParameterSetName = 'Publish')]
    [string]$NotesFile,
    [Parameter(ParameterSetName = 'Publish')]
    [string[]]$Assets = @(),
    [Parameter(Mandatory, ParameterSetName = 'DataPack')]
    [switch]$PublishDataPack,
    [Parameter(Mandatory, ParameterSetName = 'DataPack')]
    [Parameter(ParameterSetName = 'Publish')]
    [string]$DataPackDirectory,
    [Parameter(ParameterSetName = 'DataPack')]
    [Parameter(ParameterSetName = 'Publish')]
    [ValidatePattern('^\d{1,4}(\.\d{1,4}){3}$')]
    [string]$DataPackVersion,
    [Parameter(ParameterSetName = 'DataPack')]
    [Parameter(ParameterSetName = 'Publish')]
    [ValidateRange(1, 2100000000)]
    [int]$MinAppVersionCode,
    [Parameter(ParameterSetName = 'DataPack')]
    [Parameter(ParameterSetName = 'Publish')]
    [string]$DataPackNote,
    [Parameter(ParameterSetName = 'DataPack')]
    [Parameter(ParameterSetName = 'Publish')]
    [switch]$ValidateOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$repo = 'nekobyran/Androiddesktop'
$publisher = Join-Path $root 'command/Publish-GitHubRelease.ps1'
$releaseRoot = Join-Path $root 'release/androiddesktop-android/android/release'
$versionFile = 'app/build.gradle.kts'

function Invoke-Native {
    param([string]$Executable, [string[]]$Arguments)
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Executable $($Arguments[0]) failed (exit $LASTEXITCODE)." }
}

function Invoke-Git {
    Invoke-Native git (@('-c', 'core.quotepath=false', '--literal-pathspecs', '-C', $root) + $args)
}

function Assert-ReleaseChanges {
    $changed = @(Invoke-Git diff --name-only HEAD) + @(Invoke-Git ls-files --others --exclude-standard)
    $outside = @(foreach ($path in $changed) {
        if (-not ($Files | Where-Object { $path -ceq $_ -or $path.StartsWith("$_/", [StringComparison]::Ordinal) })) {
            $path
        }
    })
    if ($outside.Count) { throw "Release source includes paths outside -Files: $($outside -join ', ')" }
}

function Invoke-ReleaseBuild {
    param([string]$OutputDirectory)

    $arguments = @('-NoProfile', '-File', (Join-Path $root 'command/Build-Release.ps1'), '-BuildProcessors', '5')
    if ($OutputDirectory) { $arguments += @('-OutputDirectory', $OutputDirectory) }
    $queue = 'D:/vibecoding/project/codex-desktop-keeper/command/Invoke-LowMemoryBuild.ps1'
    & $queue -Executable (Get-Process -Id $PID).Path -Arguments $arguments -WorkingDirectory $root -MaxPhysicalUsagePercent 80
    if (!$?) { throw 'Android release build failed.' }
}

function Get-ReleaseFeed {
    $release = Invoke-Native gh @('api', "repos/$repo/releases/latest") | ConvertFrom-Json
    $channelUrl = [Uri]"https://github.com/$repo/releases/download/$($release.tag_name)/neko-update-channel.json"
    $channel = $null
    if ($release.assets.name -contains 'neko-update-channel.json') {
        $response = Invoke-WebRequest -Uri $channelUrl
        $json = if ($response.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($response.Content) } else { $response.Content }
        $channel = $json | ConvertFrom-Json -AsHashtable
    }
    [pscustomobject]@{ Release = $release; Url = $channelUrl; Channel = $channel }
}

function New-ReleaseDataPack {
    param([string]$Tag, [string]$Destination, [switch]$VersionedAsset)

    $current = if ($feed.Channel) { [version]$feed.Channel.pack.version } else { [version]'0.0.0.0' }
    if (!$DataPackVersion) {
        $today = [version]((Get-Date -Format 'yyyy.M.d') + '.1')
        $DataPackVersion = if ($today -gt $current) { "$today" } else {
            "$($current.Major).$($current.Minor).$($current.Build).$($current.Revision + 1)"
        }
    }
    if ([version]$DataPackVersion -le $current) { throw "Data pack version must be newer than $current." }

    $minimum = if ($MinAppVersionCode) { $MinAppVersionCode } elseif ($feed.Channel -and $feed.Channel.pack.minAppVersionCode) {
        $feed.Channel.pack.minAppVersionCode
    } else { throw 'Pass -MinAppVersionCode for the first data pack.' }
    if ($minimum -gt $apkCode) { throw "Data pack requires APK build $minimum, but the release provides build $apkCode." }
    $packArgs = @{
        SourceDirectory = $DataPackDirectory
        Version = $DataPackVersion
        ReleaseTag = $Tag
        MinAppVersionCode = $minimum
        Note = $DataPackNote
        OutputDirectory = $Destination
        VersionedAsset = $VersionedAsset
    }
    & (Join-Path $root 'command/New-DataPack.ps1') @packArgs
}

function Copy-ReleaseDataPack {
    param([string]$Tag, [string]$Destination)

    if (!$feed.Channel -or $feed.Channel.pack.encoding -ne 'base64') {
        throw 'The latest Release has no Base64 data pack. Pass -DataPackDirectory to create one.'
    }
    $pack = $feed.Channel.pack
    $null = New-Item -ItemType Directory -Force -Path $Destination
    $name = 'neko-data-pack.b64'
    $payload = Join-Path $Destination $name
    Invoke-WebRequest -Uri ([Uri]::new($feed.Url, [string]$pack.url)) -OutFile $payload
    $pack['size'] = (Get-Item -LiteralPath $payload).Length
    $pack['url'] = "https://github.com/$repo/releases/download/$Tag/$name"
    $feed.Channel | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $Destination 'neko-update-channel.json') -Encoding utf8NoBOM
}

Push-Location $root
try {
    if ($Publish -or $PublishDataPack) {
        $feed = Get-ReleaseFeed
        $publishedCodes = @(
            foreach ($asset in $feed.Release.assets) {
                if ($asset.name -match '^Androiddesktop-.+-vc(\d+)-.+\.apk$') { [int]$Matches[1] }
            }
        )
        if (!$publishedCodes.Count) { throw 'No Android build code found on the latest APK release.' }
        $apkCode = ($publishedCodes | Measure-Object -Maximum).Maximum
    }

    if ($PublishDataPack) {
        $tag = $feed.Release.tag_name
        $output = Join-Path $releaseRoot "$tag-data-pack"
        New-ReleaseDataPack -Tag $tag -Destination $output -VersionedAsset | Out-Null
        & $publisher -Tag $tag -DataPackOnly -ReleaseDirectory $output -ValidateOnly:$ValidateOnly
        return
    }

    if ($BuildOnly) {
        Invoke-ReleaseBuild
        return
    }

    $Files = @($Files | ForEach-Object {
        $path = $_.Replace('\', '/').TrimEnd('/')
        if (!$path -or [IO.Path]::IsPathRooted($path) -or ($path -split '/') -contains '..' -or ($path -split '/') -contains '.') {
            throw "Use repository-relative -Files paths: '$_'"
        }
        $path
    } | Select-Object -Unique)

    if ($Publish) {
        if (!$DataPackDirectory -and ($DataPackVersion -or $MinAppVersionCode -or $DataPackNote)) {
            throw 'Pass -DataPackDirectory to set data pack metadata.'
        }
        $notesPath = [IO.Path]::GetFullPath($NotesFile, $root)
        if (!(Test-Path -LiteralPath $notesPath -PathType Leaf)) { throw "Release notes file missing: $notesPath" }

        $gradlePath = Join-Path $root $versionFile
        $gradle = [IO.File]::ReadAllText($gradlePath)
        $namePattern = [regex]'(?m)^([ \t]*versionName\s*=\s*")(\d+\.\d+\.\d+)(")'
        $codePattern = [regex]'(?m)^([ \t]*versionCode\s*=\s*)(\d+)'
        if ($namePattern.Matches($gradle).Count -ne 1 -or $codePattern.Matches($gradle).Count -ne 1) {
            throw "Expected a single stable versionName and versionCode in $versionFile."
        }
        # Reuse the planned version when a failed build left the version edit unstaged.
        $committedGradle = (Invoke-Git show "HEAD:$versionFile") -join [Environment]::NewLine
        $localVersion = [version]$namePattern.Match($committedGradle).Groups[2].Value
        $localCode = [int]$codePattern.Match($committedGradle).Groups[2].Value
        $publishedVersion = [version]$feed.Release.tag_name.TrimStart('v')
        $currentVersion = if ($localVersion -gt $publishedVersion) { $localVersion } else { $publishedVersion }
        if (!$Version) { $Version = "$($currentVersion.Major).$($currentVersion.Minor).$($currentVersion.Build + 1)" }
        if ([version]$Version -le $currentVersion) { throw "APK version must be newer than $currentVersion." }
        $apkCode = [int]([Math]::Max([int]$apkCode, $localCode) + 1)
        $workingVersion = [version]$namePattern.Match($gradle).Groups[2].Value
        $workingCode = [int]$codePattern.Match($gradle).Groups[2].Value
        if (!(($workingVersion -eq $localVersion -and $workingCode -eq $localCode) -or
                ($workingVersion -eq [version]$Version -and $workingCode -eq $apkCode))) {
            throw "Working Android version $workingVersion / $workingCode conflicts with $Version / $apkCode."
        }
        $tag = "v$Version"
        $output = Join-Path $releaseRoot $tag
        if (!$CommitMessage) { $CommitMessage = "Release Androiddesktop $Version" }
        $Files = @(($Files + $versionFile) | Select-Object -Unique)

        if ($ValidateOnly) {
            if ($DataPackDirectory) { New-ReleaseDataPack -Tag $tag -Destination $output | Out-Null }
            else { Copy-ReleaseDataPack -Tag $tag -Destination $output }
            "RELEASE_PLAN tag=$tag versionCode=$apkCode directory=$output"
            return
        }

        if (@(Invoke-Git ls-remote --tags origin "refs/tags/$tag").Count) { throw "GitHub tag already exists: $tag" }
        Assert-ReleaseChanges
    }

    if (!$Files.Count -or [string]::IsNullOrWhiteSpace($CommitMessage)) {
        throw 'Pass explicit -Files and -CommitMessage, or choose -BuildOnly or -Publish.'
    }
    if (@(Invoke-Git diff --cached --name-only).Count) { throw 'The Git index already contains staged changes.' }
    $branch = Invoke-Git branch --show-current
    if (!$branch) { throw 'Check out the branch you want to push.' }
    $null = Invoke-Git rev-parse --abbrev-ref --symbolic-full-name '@{u}'
    Invoke-Git fetch --quiet
    $behind = Invoke-Git rev-list --count 'HEAD..@{u}'
    if ([int]$behind -gt 0) { throw "Branch $branch is behind its upstream by $behind commit(s)." }

    if ($Publish) {
        if ($DataPackDirectory) { New-ReleaseDataPack -Tag $tag -Destination $output | Out-Null }
        else { Copy-ReleaseDataPack -Tag $tag -Destination $output }
        $gradle = $namePattern.Replace($gradle, { param($match) $match.Groups[1].Value + $Version + '"' })
        $gradle = $codePattern.Replace($gradle, { param($match) $match.Groups[1].Value + $apkCode })
        [IO.File]::WriteAllText($gradlePath, $gradle, [Text.UTF8Encoding]::new($false))
        Invoke-ReleaseBuild -OutputDirectory $output
        Assert-ReleaseChanges
        $release = @{
            Tag = $tag
            Title = "Androiddesktop $Version"
            NotesFile = $NotesFile
            ReleaseDirectory = $output
            Assets = $Assets
        }
        & $publisher @release -ValidateOnly
    } else {
        Invoke-ReleaseBuild
    }

    # Explicit paths keep other worktree changes outside this commit.
    Invoke-Git add -- @Files
    try {
        Invoke-Git commit --only -m $CommitMessage -- @Files
    } catch {
        Invoke-Git reset --quiet -- @Files
        throw
    }
    $commit = Invoke-Git rev-parse HEAD
    if ($Publish) {
        $source = Join-Path $output "Androiddesktop-$Version-vc$apkCode-source.zip"
        Invoke-Git archive --format=zip "--output=$source" $commit
    }
    Invoke-Git push

    if ($Publish) {
        $release.Assets += $source
        & $publisher @release -TargetCommitish $commit
    }
    "UPLOAD_OK branch=$branch commit=$commit"
} finally {
    Pop-Location
}
