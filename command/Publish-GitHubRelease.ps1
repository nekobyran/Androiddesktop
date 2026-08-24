$ErrorActionPreference = 'Stop'
$apk = 'D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release.apk'
if (!(Test-Path -Path $apk)) { throw "APK missing: $apk" }

$hash = (Get-FileHash -Algorithm SHA256 -Path $apk).Hash
$bytes = (Get-Item -Path $apk).Length
$tag = 'v0.3.1'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.1 core-fix signed release APK.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Fixes privileged shell core startup by replacing broad pkill matching with precise app_process core PID cleanup.
- Detects an already-running authenticated core before attempting a restart, then uses bounded readiness polling instead of a fixed startup sleep.
- Core bootstrap failures now surface the tail of the shell-core log to make phone-side startup failures diagnosable.
- Wireless debugging is now a normal desktop workspace window that can be closed manually and auto-closes after setup completes.
- When Android's TLS pairing mDNS service is discovered, Androiddesktop can post a notification with RemoteInput for the six-digit pairing code and bootstrap the core after pairing.
- Dock semantics remain launcher-only by default, with empty pinned/running app regions until apps are pinned or launched.

Verification: source diff checks, Android lint/debug compilation, stable signed Release build, package badging, APK signature verification and SHA-256 verification. Emulator runtime verification was intentionally skipped for this patch release at the user's request.

Boundary: this release uses Android's Wireless debugging/ADB security model; it does not bypass system confirmation or signature/root restrictions.
"@

& gh release view $tag --repo $repo --json url,tagName,assets | Out-Host
$viewExit = $LASTEXITCODE
"VIEW_EXIT=$viewExit"
if ($viewExit -eq 0) {
    & gh release upload $tag $apk --repo $repo --clobber
} else {
                        & gh release create $tag $apk --repo $repo --target main --title 'Androiddesktop 0.3.1 core-fix release' --notes $notes
}
if ($LASTEXITCODE -ne 0) { throw "GitHub release publish failed with exit code $LASTEXITCODE" }

"---release---"
& gh release view $tag --repo $repo --json url,tagName,assets
"---artifact---"
"path=$apk"
"sha256=$hash"
"bytes=$bytes"
