abstract final class AppUiTokens {
  /// How long the boot mark stays on the Acrylic backdrop before the real
  /// application takes over. Keep this in sync with the native reveal fallback
  /// timer in `windows/runner/flutter_window.cpp`.
  static const Duration startupSplashDuration = Duration(milliseconds: 2600);
  static const double startupSplashMarkSize = 96;
  static const double startupSplashRingSize = 152;

  /// Frost applied to the window content while a native resize drag is in
  /// flight. The user sees one blurred picture instead of the intermediate
  /// re-layout frames, and the frost is lifted once the drag ends.
  static const double windowResizeBlurSigma = 16;
  static const double windowResizeScrimOpacity = 0.22;
  static const Duration windowResizeBlurFadeIn = Duration(milliseconds: 120);
  static const Duration windowResizeBlurFadeOut = Duration(milliseconds: 220);
}
