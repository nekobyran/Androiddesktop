function Get-AndroidReleaseSigning {
    param([Parameter(Mandatory)][string]$ProjectRoot)

    $keystore = $env:ANDROIDDESKTOP_KEYSTORE
    $alias = $env:ANDROIDDESKTOP_KEY_ALIAS
    $storePassword = $env:ANDROIDDESKTOP_KEYSTORE_PASS
    $keyPassword = $env:ANDROIDDESKTOP_KEY_PASS
    $source = 'environment'
    if (-not [string]::IsNullOrWhiteSpace($keystore) -and -not [string]::IsNullOrWhiteSpace($alias) -and
        -not [string]::IsNullOrWhiteSpace($storePassword)) {
        if ([string]::IsNullOrWhiteSpace($keyPassword)) { $keyPassword = $storePassword }
    } else {
        $source = 'app/signing/release.local.properties'
        $path = Join-Path $ProjectRoot $source
        if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw 'Project release signing configuration is missing.' }
        $properties = @{}
        foreach ($line in Get-Content -LiteralPath $path -Encoding utf8) {
            $text = $line.Trim()
            $separator = $text.IndexOf('=')
            if (!$text.StartsWith('#') -and $separator -gt 0) {
                $properties[$text.Substring(0, $separator).Trim()] = $text.Substring($separator + 1).Trim()
            }
        }
        foreach ($name in @('keystore', 'alias', 'storePassword', 'keyPassword')) {
            if ([string]::IsNullOrWhiteSpace($properties[$name])) { throw "Missing signing property: $name" }
        }
        $keystore = [IO.Path]::GetFullPath($properties['keystore'], $ProjectRoot)
        $alias = $properties['alias']
        $storePassword = $properties['storePassword']
        $keyPassword = $properties['keyPassword']
    }
    if (!(Test-Path -LiteralPath $keystore -PathType Leaf)) { throw 'The configured release keystore is missing.' }
    [pscustomobject]@{ Keystore=$keystore; Alias=$alias; StorePassword=$storePassword; KeyPassword=$keyPassword; Source=$source }
}
