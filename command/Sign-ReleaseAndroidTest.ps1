$ErrorActionPreference = 'Stop'

$root = (Resolve-Path -Path (Join-Path $PSScriptRoot '..')).Path
$script = Join-Path $root 'verification\Sign-ReleaseAndroidTest.ps1'
if (!(Test-Path -LiteralPath $script)) {
    throw "Signing implementation missing: $script"
}

& pwsh -NoProfile -File $script
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}
