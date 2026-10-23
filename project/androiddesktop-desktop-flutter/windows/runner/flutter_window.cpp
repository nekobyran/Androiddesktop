#include "flutter_window.h"

#include <flutter/standard_method_codec.h>

#include <optional>
#include <variant>

#include "flutter/generated_plugin_registrant.h"

static bool SetWindowLongPtrChecked(HWND hwnd, int index, LONG_PTR value,
                                    std::string* error_out,
                                    const char* operation_name) {
  SetLastError(ERROR_SUCCESS);
  LONG_PTR prev = SetWindowLongPtr(hwnd, index, value);
  DWORD err = GetLastError();
  if (prev == 0 && err != ERROR_SUCCESS) {
    if (error_out) {
      *error_out = std::string(operation_name) +
                   " failed (error " + std::to_string(err) + ")";
    }
    return false;
  }
  return true;
}

static bool RestoreSavedWindow(HWND hwnd,
                               DWORD style,
                               DWORD ex_style,
                               const WINDOWPLACEMENT& placement,
                               std::string* details_out) {
  std::string details;
  bool ok_style = SetWindowLongPtrChecked(hwnd, GWL_STYLE,
                                          static_cast<LONG_PTR>(style),
                                          &details, "Restore GWL_STYLE");
  bool ok_ex_style = SetWindowLongPtrChecked(hwnd, GWL_EXSTYLE,
                                             static_cast<LONG_PTR>(ex_style),
                                             &details, "Restore GWL_EXSTYLE");
  BOOL ok_placement = SetWindowPlacement(hwnd, &placement);
  if (!ok_placement && details.empty()) {
    details = "SetWindowPlacement failed (error " +
              std::to_string(GetLastError()) + ")";
  }
  BOOL ok_pos = SetWindowPos(hwnd, nullptr, 0, 0, 0, 0,
                             SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER |
                                 SWP_NOOWNERZORDER | SWP_FRAMECHANGED);
  if (!ok_pos && details.empty()) {
    details = "SetWindowPos failed (error " +
              std::to_string(GetLastError()) + ")";
  }
  bool all_ok = ok_style && ok_ex_style && ok_placement && ok_pos;
  if (!all_ok && details_out) {
    *details_out = details.empty() ? "unknown restore failure" : details;
  }
  return all_ok;
}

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

  fullscreen_channel_ =
      std::make_unique<flutter::MethodChannel<flutter::EncodableValue>>(
          flutter_controller_->engine()->messenger(),
          "app/windows_fullscreen",
          &flutter::StandardMethodCodec::GetInstance());

  fullscreen_channel_->SetMethodCallHandler(
      [this](const flutter::MethodCall<flutter::EncodableValue>& call,
             std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>>
                 result) {
        if (call.method_name() == "isFullScreen") {
          result->Success(flutter::EncodableValue(IsFullScreen()));
          return;
        }
        if (call.method_name() == "setFullScreen") {
          const auto* args = call.arguments();
          if (args == nullptr ||
              !std::holds_alternative<flutter::EncodableMap>(*args)) {
            result->Error("INVALID_ARGUMENT",
                          "Arguments must be an EncodableMap with key 'fullscreen'");
            return;
          }
          const auto& map = std::get<flutter::EncodableMap>(*args);
          auto it = map.find(flutter::EncodableValue("fullscreen"));
          if (it == map.end() || !std::holds_alternative<bool>(it->second)) {
            result->Error("INVALID_ARGUMENT",
                          "Missing or invalid boolean 'fullscreen' field in map");
            return;
          }
          bool requested = std::get<bool>(it->second);

          std::string error_msg;
          if (SetFullScreen(requested, &error_msg)) {
            result->Success();
          } else {
            result->Error("FULLSCREEN_FAILED",
                          error_msg.empty() ? "Failed to toggle fullscreen"
                                            : error_msg);
          }
          return;
        }
        result->NotImplemented();
      });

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
  if (fullscreen_channel_) {
    fullscreen_channel_->SetMethodCallHandler(nullptr);
  }
  fullscreen_channel_ = nullptr;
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

bool FlutterWindow::SetFullScreen(bool full_screen, std::string* error_out) {
  const HWND hwnd = GetHandle();
  if (!hwnd || !IsWindow(hwnd)) {
    if (error_out) *error_out = "Window handle is invalid";
    return false;
  }

  if (is_full_screen_ == full_screen) {
    return true;
  }

  target_full_screen_ = full_screen;

  if (full_screen) {
    saved_window_style_ = static_cast<DWORD>(GetWindowLongPtr(hwnd, GWL_STYLE));
    saved_window_ex_style_ =
        static_cast<DWORD>(GetWindowLongPtr(hwnd, GWL_EXSTYLE));
    saved_window_placement_.length = sizeof(WINDOWPLACEMENT);
    if (!GetWindowPlacement(hwnd, &saved_window_placement_)) {
      DWORD err = GetLastError();
      if (error_out) {
        *error_out =
            "GetWindowPlacement failed (error " + std::to_string(err) + ")";
      }
      target_full_screen_.reset();
      return false;
    }

    HMONITOR monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    if (!monitor) {
      DWORD err = GetLastError();
      if (error_out) {
        *error_out =
            "MonitorFromWindow failed (error " + std::to_string(err) + ")";
      }
      target_full_screen_.reset();
      return false;
    }
    MONITORINFO monitor_info{};
    monitor_info.cbSize = sizeof(MONITORINFO);
    if (!GetMonitorInfoW(monitor, &monitor_info)) {
      DWORD err = GetLastError();
      if (error_out) {
        *error_out =
            "GetMonitorInfoW failed (error " + std::to_string(err) + ")";
      }
      target_full_screen_.reset();
      return false;
    }

    DWORD new_style = saved_window_style_ & ~(WS_CAPTION | WS_THICKFRAME);
    DWORD new_ex_style = saved_window_ex_style_ &
                         ~(WS_EX_DLGMODALFRAME | WS_EX_WINDOWEDGE |
                           WS_EX_CLIENTEDGE | WS_EX_STATICEDGE);

    if (!SetWindowLongPtrChecked(hwnd, GWL_STYLE, static_cast<LONG_PTR>(new_style),
                                 error_out, "SetWindowLongPtr(GWL_STYLE)")) {
      target_full_screen_.reset();
      return false;
    }

    if (!SetWindowLongPtrChecked(hwnd, GWL_EXSTYLE,
                                 static_cast<LONG_PTR>(new_ex_style),
                                 error_out, "SetWindowLongPtr(GWL_EXSTYLE)")) {
      std::string original_err =
          error_out ? *error_out : "SetWindowLongPtr(GWL_EXSTYLE) failed";
      target_full_screen_ = false;
      std::string rollback_err;
      if (!RestoreSavedWindow(hwnd, saved_window_style_, saved_window_ex_style_,
                              saved_window_placement_, &rollback_err)) {
        if (error_out) {
          *error_out =
              original_err + " and rollback failed (" + rollback_err + ")";
        }
      }
      target_full_screen_.reset();
      return false;
    }

    BOOL ok = SetWindowPos(
        hwnd, HWND_TOP,
        monitor_info.rcMonitor.left,
        monitor_info.rcMonitor.top,
        monitor_info.rcMonitor.right - monitor_info.rcMonitor.left,
        monitor_info.rcMonitor.bottom - monitor_info.rcMonitor.top,
        SWP_NOOWNERZORDER | SWP_FRAMECHANGED);

    if (!ok) {
      DWORD enter_err = GetLastError();
      std::string original_err =
          "SetWindowPos failed during fullscreen entry (error " +
          std::to_string(enter_err) + ")";
      target_full_screen_ = false;
      std::string rollback_err;
      if (!RestoreSavedWindow(hwnd, saved_window_style_, saved_window_ex_style_,
                              saved_window_placement_, &rollback_err)) {
        if (error_out) {
          *error_out =
              original_err + " and rollback failed (" + rollback_err + ")";
        }
      } else {
        if (error_out) *error_out = original_err;
      }
      target_full_screen_.reset();
      return false;
    }

    is_full_screen_ = true;
    target_full_screen_.reset();
    return true;
  } else {
    std::string restore_err;
    if (!RestoreSavedWindow(hwnd, saved_window_style_, saved_window_ex_style_,
                            saved_window_placement_, &restore_err)) {
      if (error_out) {
        *error_out = "Failed to restore window state (" + restore_err + ")";
      }
      target_full_screen_.reset();
      return false;
    }

    is_full_screen_ = false;
    target_full_screen_.reset();
    return true;
  }
}

LRESULT FlutterWindow::MessageHandler(HWND hwnd, UINT const message,
                                      WPARAM const wparam,
                                      LPARAM const lparam) noexcept {
  if (message == WM_TIMER && wparam == kShowFallbackTimerId) {
    RevealWindow();
    return 0;
  }

  bool full_screen_active = target_full_screen_.value_or(is_full_screen_);

  if (message == WM_GETMINMAXINFO && full_screen_active) {
    HMONITOR monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    if (monitor) {
      MONITORINFO monitor_info{};
      monitor_info.cbSize = sizeof(MONITORINFO);
      if (GetMonitorInfoW(monitor, &monitor_info)) {
        MINMAXINFO* mmi = reinterpret_cast<MINMAXINFO*>(lparam);
        if (mmi) {
          mmi->ptMaxSize.x =
              monitor_info.rcMonitor.right - monitor_info.rcMonitor.left;
          mmi->ptMaxSize.y =
              monitor_info.rcMonitor.bottom - monitor_info.rcMonitor.top;
          mmi->ptMaxPosition.x = 0;
          mmi->ptMaxPosition.y = 0;
          mmi->ptMaxTrackSize.x = mmi->ptMaxSize.x;
          mmi->ptMaxTrackSize.y = mmi->ptMaxSize.y;
          mmi->ptMinTrackSize.x = 0;
          mmi->ptMinTrackSize.y = 0;
          return 0;
        }
      }
    }
  }

  if (message == WM_DPICHANGED && full_screen_active) {
    if (flutter_controller_) {
      flutter_controller_->HandleTopLevelWindowProc(hwnd, message, wparam,
                                                    lparam);
    }
    HMONITOR monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    if (monitor) {
      MONITORINFO monitor_info{};
      monitor_info.cbSize = sizeof(MONITORINFO);
      if (GetMonitorInfoW(monitor, &monitor_info)) {
        SetWindowPos(
            hwnd, nullptr,
            monitor_info.rcMonitor.left,
            monitor_info.rcMonitor.top,
            monitor_info.rcMonitor.right - monitor_info.rcMonitor.left,
            monitor_info.rcMonitor.bottom - monitor_info.rcMonitor.top,
            SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
      }
    }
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
