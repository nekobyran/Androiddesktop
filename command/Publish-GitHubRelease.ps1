$ErrorActionPreference = 'Stop'
$apk = 'D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release.apk'
if (!(Test-Path -Path $apk)) { throw "APK missing: $apk" }

$hash = (Get-FileHash -Algorithm SHA256 -Path $apk).Hash
$bytes = (Get-Item -Path $apk).Length
$tag = 'v0.3.0'
$repo = 'nekobyran/Androiddesktop'
$notes = @"
Androiddesktop 0.3.0 signed release APK.

SHA-256: $hash
Size: $bytes bytes

Highlights:
- Dock is now a strict three-way desktop taskbar: launcher on the left, pinned apps in the center, and running apps on the right.
- Pinned apps default to empty; long-press a launchpad app to pin/unpin it, then click the pinned entry to focus or launch it.
- Built-in wireless ADB pairing and the real PackageManager launchpad are included from the current main branch.
- Performance work moves diagnostics and launchpad enumeration off the UI thread, coalesces wireless refreshes, removes redundant VirtualDisplay work, and cuts VR idle redraw cost.
- App-local global UI scaling remains 50%-125% with shell / VirtualDisplay DPI alignment and HOME-role support.

Verification: MuMu loopback runtime validated the 1:1:1 Dock geometry, empty default pinned/running state, pin -> launch -> running separation, and 0% jank in the latest performance regression. A second MuMu instance was offline during this release cycle.

Boundary: real third-party app embedding still depends on the privileged shell/core path and Android platform permissions. The release does not bypass Android security prompts.
"@

& gh release view $tag --repo $repo --json url,tagName,assets | Out-Host
$viewExit = $LASTEXITCODE
"VIEW_EXIT=$viewExit"
if ($viewExit -eq 0) {
    & gh release upload $tag $apk --repo $repo --clobber
} else {
                    & gh release create $tag $apk --repo $repo --target main --title 'Androiddesktop 0.3.0 dock-performance release' --notes $notes
}
if ($LASTEXITCODE -ne 0) { throw "GitHub release publish failed with exit code $LASTEXITCODE" }

"---release---"
& gh release view $tag --repo $repo --json url,tagName,assets
"---artifact---"
"path=$apk"
"sha256=$hash"
"bytes=$bytes"
