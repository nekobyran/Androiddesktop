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
$tag = 'v0.3.3'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.3 desktop customization, motion and core-hardening release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Adds the desktop Settings surface for Dock direction, size, opacity, material style and offset.
- Adds compact DockFinder controls, including enable/disable, height/opacity, date/seconds, battery and core-status visibility.
- Adds Start menu style selection and an optional centered Windows 11-like acrylic bottom bar with configurable direction, size and opacity.
- Refines launchpad/Dock presentation and adds Dock-origin macOS-like app open/close motion while preserving reduced-motion behavior.
- Hardens persistent core startup by resolving the real app_process path, selecting setsid/nohup/HUP-trap detachment, and surfacing richer SELinux/process diagnostics.
- Moves the core authentication token to internal app storage with atomic writes while preserving legacy tokens during migration.

Verification: Android debug compilation, unit-test task, lint, stable signed Release build, package badging, APK signature verification and SHA-256 verification. Emulator runtime verification remains skipped per project instruction.

Boundary: this release uses Android's Wireless debugging/ADB security model; it does not bypass system confirmation, signature-level permissions or root restrictions.
"@

& $gh release view $tag --repo $repo --json url,tagName,assets | Out-Host
$viewExit = $LASTEXITCODE
"VIEW_EXIT=$viewExit"
if ($viewExit -eq 0) {
        & $gh release upload $tag $apk --repo $repo --clobber
} else {
    & $gh release create $tag $apk --repo $repo --target main --title 'Androiddesktop 0.3.3 desktop customization and core hardening' --notes $notes
}
if ($LASTEXITCODE -ne 0) { throw "GitHub release publish failed with exit code $LASTEXITCODE" }

"---release---"
& $gh release view $tag --repo $repo --json url,tagName,assets
"---artifact---"
"path=$apk"
"sha256=$hash"
"bytes=$bytes"
