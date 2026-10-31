param(
    [Parameter(Mandatory = $true)]
    [string[]]$ApkPath
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$legacyPatterns = @(
    '(^|/)(liblo-native-code|libfreebl3|libnspr4|libnss3|libnssckbi|libnssdbm3|libnssutil3|libplc4|libplds4|libsmime3|libsoftokn3|libsqlite3|libssl3|libc\+\+_shared|libandroiddesktop_office_jni)\.so$',
    '^assets/office/editor\.html$',
    '^assets/office/licenses/',
    '^assets/program/',
    '^assets/share/registry/',
    '^assets/unpack/etc/fonts/fonts\.conf$',
    '^assets/unpack/program/sofficerc$',
    '^assets/unpack/user/fonts/NotoEmoji-VF\.ttf$'
)

foreach ($candidate in $ApkPath) {
    $apk = [System.IO.Path]::GetFullPath($candidate)
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw "APK missing for Office packaging check: $apk"
    }
    $archive = [System.IO.Compression.ZipFile]::OpenRead($apk)
    try {
        $entryCount = $archive.Entries.Count
        $legacyEntries = [System.Collections.Generic.List[string]]::new()
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName.Replace('\', '/')
            if ($legacyPatterns | Where-Object { $name -match $_ } | Select-Object -First 1) {
                $legacyEntries.Add($name)
            }
        }
    } finally {
        $archive.Dispose()
    }
    if ($legacyEntries.Count -gt 0) {
        throw "Legacy LibreOffice payload found in ${apk}: $($legacyEntries -join ', ')"
    }
    "OFFICE_PACKAGING_OK path=$apk entries=$entryCount"
}
