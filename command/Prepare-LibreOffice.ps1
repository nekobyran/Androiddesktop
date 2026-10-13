param([switch]$Download)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$inputRoot = Join-Path $root 'resource/upstream/libreoffice-android'
$assetRoot = Join-Path $root 'app/build/generated/libreOfficeAssets'
$nativeRoot = Join-Path $root 'app/build/generated/libreOfficeJniLibs'
$aapt = 'D:/vibecoding/sdk/android/build-tools/36.1.0/aapt.exe'
$packages = @(
    @{ Code=131; Abi='arm64-v8a' },
    @{ Code=130; Abi='armeabi-v7a' },
    @{ Code=129; Abi='x86_64' },
    @{ Code=128; Abi='x86' }
)
New-Item -ItemType Directory -Force -Path $inputRoot,$assetRoot,$nativeRoot | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach ($package in $packages) {
    $apk = Join-Path $inputRoot "libreoffice-$($package.Code).apk"
    if (!(Test-Path -LiteralPath $apk)) {
        if (!$Download) { throw "Pinned LibreOffice APK missing: $apk; run Prepare-LibreOffice.ps1 -Download" }
        Invoke-WebRequest -Uri "https://f-droid.org/repo/org.documentfoundation.libreoffice_$($package.Code).apk" -OutFile $apk
    }
    $badging = (& $aapt dump badging $apk 2>&1) -join "`n"
    if ($LASTEXITCODE -ne 0 -or $badging -notmatch "name='org.documentfoundation.libreoffice'" -or $badging -notmatch "versionName='26.2.6.3'" -or $badging -notmatch "native-code: '$($package.Abi)'") {
        throw "LibreOffice package version/ABI mismatch: $apk"
    }
    $archive = [IO.Compression.ZipFile]::OpenRead($apk)
    try {
        $nativeCount = 0
        foreach ($entry in $archive.Entries) {
            $target = $null
            if ($entry.FullName.StartsWith("lib/$($package.Abi)/") -and $entry.FullName.EndsWith('.so')) {
                $target = Join-Path $nativeRoot $entry.FullName.Substring(4)
                $nativeCount++
            } elseif ($package.Abi -eq 'x86_64' -and $entry.FullName -match '^assets/(program|share|unpack)/' -and !$entry.FullName.EndsWith('/')) {
                $target = Join-Path $assetRoot $entry.FullName.Substring(7)
            }
            if ($target) {
                New-Item -ItemType Directory -Force -Path (Split-Path -Parent $target) | Out-Null
                $stream = $entry.Open()
                $output = [IO.File]::Create($target)
                try { $stream.CopyTo($output) } finally { $output.Dispose(); $stream.Dispose() }
            }
        }
        if ($nativeCount -ne 14) { throw "LibreOffice native dependency count differs: $($package.Abi) count=$nativeCount" }
        "LIBREOFFICE_PREPARED version=26.2.6.3 abi=$($package.Abi) nativeLibraries=$nativeCount apkBytes=$((Get-Item -LiteralPath $apk).Length)"
    } finally { $archive.Dispose() }
}
'LibreOffice engine prepared; no upstream application UI is included.'
