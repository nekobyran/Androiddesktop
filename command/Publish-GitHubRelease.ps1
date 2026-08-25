$ErrorActionPreference = 'Stop'
$apk = 'D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release.apk'
if (!(Test-Path -Path $apk)) { throw "APK missing: $apk" }

$hash = (Get-FileHash -Algorithm SHA256 -Path $apk).Hash
$bytes = (Get-Item -Path $apk).Length
$tag = 'v0.3.2'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.2 privileged-display fallback fix signed release APK.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Fixes the phone-side Permission Denial seen when a VirtualDisplay was created but Androiddesktop's ordinary app UID attempted launchDisplayId directly.
- Removes the ordinary-app specified-display fallback completely: third-party apps are now launched only through a privileged shell transport.
- Keeps the authenticated persistent shell core as the low-latency first choice, but automatically falls back to the already-paired Wireless ADB shell stream when an OEM prevents app_process core persistence.
- Wireless ADB shell fallback executes am start --display and input -d as the shell UID, so a persistent core failure no longer blocks embedded app launch/input.
- Status now distinguishes CORE ready from ADB shell fallback ready; pairing/setup can complete when either privileged transport is usable.
- Wireless debugging remains a normal desktop window, with inline notification pairing-code entry and automatic/manual close behavior.

Verification: source diff checks, Android lint/debug compilation, stable signed Release build, package badging, APK signature verification and SHA-256 verification. Emulator runtime verification was intentionally skipped for this patch release at the user's request.

Boundary: this release uses Android's Wireless debugging/ADB security model; it does not bypass system confirmation or signature/root restrictions.
"@

& gh release view $tag --repo $repo --json url,tagName,assets | Out-Host
$viewExit = $LASTEXITCODE
"VIEW_EXIT=$viewExit"
if ($viewExit -eq 0) {
    & gh release upload $tag $apk --repo $repo --clobber
} else {
                        & gh release create $tag $apk --repo $repo --target main --title 'Androiddesktop 0.3.2 privileged-display fallback fix' --notes $notes
}
if ($LASTEXITCODE -ne 0) { throw "GitHub release publish failed with exit code $LASTEXITCODE" }

"---release---"
& gh release view $tag --repo $repo --json url,tagName,assets
"---artifact---"
"path=$apk"
"sha256=$hash"
"bytes=$bytes"
