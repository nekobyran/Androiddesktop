#pragma once

#include <dwmapi.h>
#include <windows.h>

#ifndef DWMWA_WINDOW_CORNER_PREFERENCE
#define DWMWA_WINDOW_CORNER_PREFERENCE 33
#endif

#ifndef DWMWA_SYSTEMBACKDROP_TYPE
#define DWMWA_SYSTEMBACKDROP_TYPE 38
#endif

namespace windows_shell {

// Keep these logical-pixel constants aligned with AppUiTokens in Dart.
inline constexpr int kMinimumWindowLogicalWidth = 720;
inline constexpr int kMinimumWindowLogicalHeight = 560;
inline constexpr int kResizeBorderLogicalWidth = 8;
inline constexpr int kTitleBarLogicalHeight = 32;
inline constexpr int kCaptionButtonLogicalWidth = 46;
inline constexpr int kCaptionButtonCount = 3;
inline constexpr char kCaptionVisualChannel[] = "app/windows_caption_visuals";
inline constexpr char kResizeStateChannel[] = "app/windows_resize_state";

enum DwmWindowCornerPreference {
  kDwmWindowCornerPreferenceDoNotRound = 1,
  kDwmWindowCornerPreferenceRound = 2,
};

inline void UpdateRoundedCornerPreference(HWND hwnd) {
  const DwmWindowCornerPreference preference =
      IsZoomed(hwnd) ? kDwmWindowCornerPreferenceDoNotRound
                     : kDwmWindowCornerPreferenceRound;
  DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, &preference,
                        sizeof(preference));
}

// --- Startup backdrop ------------------------------------------------------
//
// The splash window paints no background of its own: the window class brush is
// null, WM_ERASEBKGND is short-circuited and the Flutter child renders with a
// premultiplied-alpha composition surface. Every pixel the Flutter layer leaves
// transparent is therefore filled by the DWM backdrop underneath, which is what
// turns the old "black rectangle while the engine boots" into a Gaussian blurred
// view of whatever is behind the window.

enum DwmSystemBackdropType {
  kDwmSystemBackdropTypeAuto = 0,
  kDwmSystemBackdropTypeNone = 1,
  kDwmSystemBackdropTypeMica = 2,
  kDwmSystemBackdropTypeAcrylic = 3,
  kDwmSystemBackdropTypeTabbed = 4,
};

inline constexpr DWORD kAccentEnableAcrylicBlurBehind = 4;
inline constexpr DWORD kWindowCompositionAttributeAccentPolicy = 19;

struct AccentPolicy {
  DWORD accent_state;
  DWORD accent_flags;
  DWORD gradient_color;  // 0xAABBGGRR
  DWORD animation_id;
};

struct WindowCompositionAttributeData {
  DWORD attribute;
  void* data;
  SIZE_T size_of_data;
};

using SetWindowCompositionAttributeFn =
    BOOL(WINAPI*)(HWND, WindowCompositionAttributeData*);

// Turns the whole window into a DWM frame surface. Besides letting the backdrop
// show through every translucent pixel this is also what keeps the native drop
// shadow and the DWM border on a window that dropped WS_CAPTION.
inline void ExtendGlassAcrossWindow(HWND hwnd) {
  MARGINS margins = {-1, -1, -1, -1};
  DwmExtendFrameIntoClientArea(hwnd, &margins);
  const DWMNCRENDERINGPOLICY rendering_policy = DWMNCRP_ENABLED;
  DwmSetWindowAttribute(hwnd, DWMWA_NCRENDERING_POLICY, &rendering_policy,
                        sizeof(rendering_policy));
}

// 0xAABBGGRR, kept in sync with the Dart splash scrim so the boot backdrop and
// the rendered splash read as one single surface.
inline DWORD AccentGradientColorFor(bool dark_mode) {
  constexpr DWORD kBackdropAlpha = 0x99;
  if (dark_mode) {
    return (kBackdropAlpha << 24) | 0x00241E21u;
  }
  return (kBackdropAlpha << 24) | 0x00F0F2F5u;
}

inline bool TryApplyAcrylicAccent(HWND hwnd, DWORD gradient_color) {
  HMODULE user32_module = LoadLibraryA("User32.dll");
  if (!user32_module) return false;
  auto set_window_composition_attribute =
      reinterpret_cast<SetWindowCompositionAttributeFn>(
          GetProcAddress(user32_module, "SetWindowCompositionAttribute"));
  if (!set_window_composition_attribute) {
    FreeLibrary(user32_module);
    return false;
  }

  AccentPolicy policy{};
  policy.accent_state = kAccentEnableAcrylicBlurBehind;
  policy.accent_flags = 0;
  policy.gradient_color = gradient_color;
  policy.animation_id = 0;

  WindowCompositionAttributeData data{};
  data.attribute = kWindowCompositionAttributeAccentPolicy;
  data.data = &policy;
  data.size_of_data = sizeof(policy);

  const BOOL applied = set_window_composition_attribute(hwnd, &data);
  FreeLibrary(user32_module);
  return applied != FALSE;
}

inline void ApplyWindowBackdrop(HWND hwnd, bool dark_mode) {
  ExtendGlassAcrossWindow(hwnd);
  const DwmSystemBackdropType backdrop_type = kDwmSystemBackdropTypeAcrylic;
  const HRESULT backdrop_result = DwmSetWindowAttribute(
      hwnd, DWMWA_SYSTEMBACKDROP_TYPE, &backdrop_type, sizeof(backdrop_type));
  if (FAILED(backdrop_result)) {
    // Windows 10 1803+ has no system backdrop attribute; the undocumented
    // accent policy is what still gives a real Gaussian blur there.
    TryApplyAcrylicAccent(hwnd, AccentGradientColorFor(dark_mode));
  }
}

}  // namespace windows_shell
