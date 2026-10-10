#include "flutter_window.h"

#include <flutter/standard_method_codec.h>

#include <optional>

#include "flutter/generated_plugin_registrant.h"

FlutterWindow::FlutterWindow(const flutter::DartProject& project)
    : project_(project) {}

FlutterWindow::~FlutterWindow() { Destroy(); }

bool FlutterWindow::OnCreate() {
  if (!Win32Window::OnCreate()) return false;

  RECT frame = GetClientArea();
  flutter_controller_ = std::make_unique<flutter::FlutterViewController>(
      frame.right - frame.left, frame.bottom - frame.top, project_);
  if (!flutter_controller_->engine() || !flutter_controller_->view()) {
    return false;
  }

  RegisterPlugins(flutter_controller_->engine());
  resize_state_channel_ =
      std::make_unique<flutter::MethodChannel<flutter::EncodableValue>>(
          flutter_controller_->engine()->messenger(),
          "app/windows_resize_state",
          &flutter::StandardMethodCodec::GetInstance());

  SetChildContent(flutter_controller_->view()->GetNativeWindow());
  // Reveal on the first rendered frame so the window never flashes empty, with a
  // timer as the hard guarantee that it becomes visible either way.
  flutter_controller_->engine()->SetNextFrameCallback([this]() {
    RevealWindow();
  });
  SetTimer(GetHandle(), kShowFallbackTimerId, kShowFallbackTimeoutMs, nullptr);
  flutter_controller_->ForceRedraw();
  return true;
}

void FlutterWindow::OnDestroy() {
  if (GetHandle()) {
    KillTimer(GetHandle(), kShowFallbackTimerId);
  }
  resize_state_channel_ = nullptr;
  flutter_controller_ = nullptr;

  Win32Window::OnDestroy();
}

void FlutterWindow::RevealWindow() {
  const HWND window = GetHandle();
  if (!window) return;
  KillTimer(window, kShowFallbackTimerId);
  Show();
}

void FlutterWindow::OnResizeSessionChanged(bool active) {
  if (!resize_state_channel_) return;
  auto state = std::make_unique<flutter::EncodableValue>(flutter::EncodableMap{
      {flutter::EncodableValue("active"), flutter::EncodableValue(active)},
  });
  resize_state_channel_->InvokeMethod("resize", std::move(state));
}

LRESULT FlutterWindow::MessageHandler(HWND hwnd, UINT const message,
                                      WPARAM const wparam,
                                      LPARAM const lparam) noexcept {
  if (message == WM_TIMER && wparam == kShowFallbackTimerId) {
    RevealWindow();
    return 0;
  }

  if (message == WM_SIZING || message == WM_EXITSIZEMOVE) {
    return Win32Window::MessageHandler(hwnd, message, wparam, lparam);
  }

  if (flutter_controller_) {
    std::optional<LRESULT> result =
        flutter_controller_->HandleTopLevelWindowProc(hwnd, message, wparam,
                                                      lparam);
    if (result) return *result;
  }

  if (message == WM_FONTCHANGE && flutter_controller_) {
    flutter_controller_->engine()->ReloadSystemFonts();
  }
  return Win32Window::MessageHandler(hwnd, message, wparam, lparam);
}
