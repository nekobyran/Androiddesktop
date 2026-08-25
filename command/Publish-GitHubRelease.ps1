$ErrorActionPreference = 'Stop'
$apk = 'D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release.apk'
if (!(Test-Path -Path $apk)) { throw "APK missing: $apk" }

$hash = (Get-FileHash -Algorithm SHA256 -Path $apk).Hash
$bytes = (Get-Item -Path $apk).Length
$tag = 'v0.3.2'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.2 persistent-core OEM compatibility release.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Repairs persistent shell-core bootstrap on OEM ROMs by removing dependencies on ps/awk/head/cut output formats.
- Uses a stable androiddesktop_core process name plus pidof-based cleanup, while still cleaning legacy v0.3.1 app_process instances.
- Adds a staged core startup checklist: shell uid, APK path/readability, app_process availability, start PID, live PID, authenticated ping, SELinux state and core log tail.
- Keeps Wireless ADB shell direct launch/input only as a fallback transport; ADB fallback is no longer reported as a healthy persistent core.
- Removes ordinary-app launchDisplayId fallback, preventing the phone-side Permission Denial caused by Androiddesktop's app UID launching another package onto a VirtualDisplay.
- Wireless-debugging setup stays open when ADB works but persistent core fails, so the phone shows the real core failure checklist; it auto-closes only after CORE is authenticated.
- Notification pairing still accepts the six-digit pairing code directly, but reports core failure separately from successful ADB pairing.

Verification: git diff checks, Android debug compilation, lint, stable signed Release build, package badging, APK signature verification, Release DEX verification for PrivilegedShellCore and SHA-256 verification. Emulator runtime verification is intentionally skipped at the user's request.

Boundary: this release uses Android's Wireless debugging/ADB security model; it does not bypass system confirmation, signature-level permissions or root restrictions.
"@

& gh release view $tag --repo $repo --json url,tagName,assets | Out-Host
$viewExit = $LASTEXITCODE
"VIEW_EXIT=$viewExit"
if ($viewExit -eq 0) {
    & gh release upload $tag $apk --repo $repo --clobber
} else {
    & gh release create $tag $apk --repo $repo --target main --title 'Androiddesktop 0.3.2 persistent-core OEM fix' --notes $notes
}
if ($LASTEXITCODE -ne 0) { throw "GitHub release publish failed with exit code $LASTEXITCODE" }

"---release---"
& gh release view $tag --repo $repo --json url,tagName,assets
"---artifact---"
"path=$apk"
"sha256=$hash"
"bytes=$bytes"
