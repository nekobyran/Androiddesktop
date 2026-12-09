# Androiddesktop Remote

Flutter desktop controller for Androiddesktop on Windows, Linux, and macOS. Flutter is the thin presentation layer; local discovery, pairing, TLS pinning, protocol parsing, persistent trust, session management, and input commands are implemented by the Rust remote core.

## Connection model

Androiddesktop starts its remote pairing service automatically and advertises `_androiddesktop._tcp` on the local network. The desktop client continuously discovers nearby instances over LAN or Bluetooth PAN. Devices attached through USB or Android wireless debugging (`adb pair` / `adb connect`) are listed by the same ADB flow.

## Display quality

A session asks the device for its own display size and refresh rate. The protocol encodes this as `0|0|0`; the Android core resolves the default display's logical resolution and current refresh rate, encodes H.264 at up to 40 Mbps, and returns the actual width, height and frame rate. Only when the device encoder rejects the native mode does the client retry at 60 fps and then at a 1920-pixel long edge.

The home screen lists discovered devices as cards. Tapping a card pairs or connects and enters borderless fullscreen immediately. The live picture uses a cover fit, so it fills the screen without black bars, and pointer mapping follows the same crop.

A new device is paired once with the 6-digit code shown by Androiddesktop. The code is used by SPAKE2 and is never sent as a plaintext password. The PAKE result authenticates the Android TLS certificate fingerprint, and both sides derive the same long-term random-equivalent access credential without transmitting it as the pairing result. The desktop persists the certificate pin and credential; Android persists only the credential hash. A paired device connects from its card without another code.

Control and H.264 desktop streams use TLS. The desktop validates the saved certificate pin before sending the long-term credential. Protocol v3 intentionally has no fallback to the previous plaintext pairing protocol.

## Multi-device behavior

Multiple Androiddesktop phones can be discovered and controlled concurrently. Each Android device owns one Androiddesktop remote desktop session because the Android desktop activity itself is single-task; different phones can remain active at the same time.

## Architecture

- `lib/`: Material 3 Flutter UI, input wiring, media view, and typed FFI adapter.
- `../androiddesktop-remote-rust-core/`: mDNS discovery, SPAKE2/TLS client, persistent pairing, session/control protocol, and local media relay.
- `../androiddesktop-pairing-core/`: shared SPAKE2/key-confirmation/TLS-binding implementation used by both Android and desktop Rust cores.
- `windows/`, `linux/`, `macos/`: platform packaging for the Rust native library and Flutter runner.

## Validation

From this directory:

```text
flutter pub get
dart format --output=none --set-exit-if-changed lib test
flutter analyze
flutter test
```

### Windows

Use the project-workspace build script because `media_kit` can exceed the legacy MSBuild 260-character tracking path when the repository is deeply nested. The script creates a temporary `subst` mapping for the shared engineering-project root, builds through that stable short path, and always removes the mapping afterward.

```powershell
pwsh -File ..\..\command\Build-DesktopRemote.ps1 -Configuration release -Package
```

The final bundle contains `androiddesktop_remote.exe`, `androiddesktop_remote_core.dll`, Flutter runtime files, and media dependencies. `-Package` writes the distributable ZIP and its SHA-256 file to `release/androiddesktop-desktop-flutter/windows/release/`.

### Linux

```text
flutter build linux --release
```

CMake builds `libandroiddesktop_remote_core.so` with Cargo and installs it beside the executable in the generated bundle.

### macOS

```text
flutter build macos --release
```

The Xcode Runner build phase builds the Rust core for the active Apple architectures, creates a universal dylib when necessary, places it in the app `MacOS` directory, and signs it with the app signing identity (or ad-hoc identity for unsigned local development). Local-network/Bonjour permissions are declared for Androiddesktop discovery.

## Open source references

- [leanflutter/window_manager](https://github.com/leanflutter/window_manager) (MIT): Windows native borderless fullscreen switching workflow, `WINDOWPLACEMENT` style preservation and restoration, monitor-relative `WM_GETMINMAXINFO` coordinates, and DPI change boundary maintenance.
- [once_cell](https://github.com/matklad/once_cell/tree/v1.21.4) (MIT OR Apache-2.0): fallible initialization that caches successful pairing-store state while allowing failed initialization to be retried.
- [Dart SDK](https://github.com/dart-lang/sdk) (BSD-3-Clause): stream error events preserve the discovery subscription for subsequent results.
