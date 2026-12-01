#include "win32_window.h"

#include <flutter_windows.h>

#include "resource.h"

namespace {
constexpr const wchar_t kWindowClassName[] = L"FLUTTER_RUNNER_WIN32_WINDOW";
int g_active_window_count = 0;
int Scale(int value, double factor) {
  return static_cast<int>(value * factor);
}
}  // namespace

class WindowClassRegistrar {
 public:
  static WindowClassRegistrar* GetInstance() {
    static WindowClassRegistrar instance;
    return &instance;
  }
  const wchar_t* GetWindowClass() {
    if (!registered_) {
      WNDCLASS window_class{};
      window_class.hCursor = LoadCursor(nullptr, IDC_ARROW);
      window_class.lpszClassName = kWindowClassName;
      window_class.style = CS_HREDRAW | CS_VREDRAW;
      window_class.hInstance = GetModuleHandle(nullptr);
      window_class.hIcon =
          LoadIcon(window_class.hInstance, MAKEINTRESOURCE(IDI_APP_ICON));
      window_class.lpfnWndProc = Win32Window::WndProc;
      if (!RegisterClass(&window_class) &&
          GetLastError() != ERROR_CLASS_ALREADY_EXISTS) return nullptr;
      registered_ = true;
    }
    return kWindowClassName;
  }
  void UnregisterWindowClass() {
    UnregisterClass(kWindowClassName, nullptr);
    registered_ = false;
  }
 private:
  bool registered_ = false;
};

Win32Window::Win32Window() { ++g_active_window_count; }
Win32Window::~Win32Window() {
  --g_active_window_count;
  Destroy();
}

bool Win32Window::Create(const std::wstring& title, const Point& origin,
                         const Size& size) {
  Destroy();
  destroy_notified_ = false;
  last_create_error_ = 0;
  const wchar_t* window_class =
      WindowClassRegistrar::GetInstance()->GetWindowClass();
  if (!window_class) {
    last_create_error_ = GetLastError();
    return false;
  }
  const POINT point = {static_cast<LONG>(origin.x),
                       static_cast<LONG>(origin.y)};
  HMONITOR monitor = MonitorFromPoint(point, MONITOR_DEFAULTTONEAREST);
  const double scale = FlutterDesktopGetDpiForMonitor(monitor) / 96.0;
  // flutter_design_windows owns caption, hit testing, DWM and child subclasses.
  HWND window = CreateWindow(
      window_class, title.c_str(), WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
      Scale(origin.x, scale), Scale(origin.y, scale), Scale(size.width, scale),
      Scale(size.height, scale), nullptr, nullptr, GetModuleHandle(nullptr), this);
  if (!window) {
    last_create_error_ = GetLastError();
    Destroy();
    return false;
  }
  if (!OnCreate()) {
    last_create_error_ = ERROR_NOT_READY;
    Destroy();
    return false;
  }
  return true;
}

bool Win32Window::Show() { return ShowWindow(window_handle_, SW_SHOWNORMAL); }
LRESULT CALLBACK Win32Window::WndProc(HWND window, UINT message, WPARAM wparam,
                                      LPARAM lparam) noexcept {
  if (message == WM_NCCREATE) {
    auto* created = reinterpret_cast<CREATESTRUCT*>(lparam);
    auto* self = static_cast<Win32Window*>(created->lpCreateParams);
    SetWindowLongPtr(window, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
    self->window_handle_ = window;
  } else if (auto* self = GetThisFromHandle(window)) {
    return self->MessageHandler(window, message, wparam, lparam);
  }
  return DefWindowProc(window, message, wparam, lparam);
}
LRESULT Win32Window::MessageHandler(HWND hwnd, UINT message, WPARAM wparam,
                                    LPARAM lparam) noexcept {
  switch (message) {
    case WM_SIZING:
      if (!resize_session_) {
        resize_session_ = true;
        OnResizeSessionChanged(true);
      }
      break;
    case WM_EXITSIZEMOVE:
      if (resize_session_) {
        resize_session_ = false;
        OnResizeSessionChanged(false);
      }
      break;
    case WM_DESTROY:
      child_content_ = nullptr;
      window_handle_ = nullptr;
      NotifyDestroyedOnce();
      if (quit_on_close_) PostQuitMessage(0);
      return 0;
    case WM_SIZE:
      SyncChildToClientArea();
      return 0;
    case WM_DPICHANGED: {
      auto* rect = reinterpret_cast<RECT*>(lparam);
      SetWindowPos(hwnd, nullptr, rect->left, rect->top,
                   rect->right - rect->left, rect->bottom - rect->top,
                   SWP_NOZORDER | SWP_NOACTIVATE);
      return 0;
    }
  }
  return DefWindowProc(hwnd, message, wparam, lparam);
}
void Win32Window::Destroy() {
  const HWND window = window_handle_;
  if (window && IsWindow(window)) DestroyWindow(window);
  window_handle_ = nullptr;
  child_content_ = nullptr;
  NotifyDestroyedOnce();
  if (g_active_window_count == 0) {
    WindowClassRegistrar::GetInstance()->UnregisterWindowClass();
  }
}
void Win32Window::NotifyDestroyedOnce() {
  if (destroy_notified_) return;
  destroy_notified_ = true;
  OnDestroy();
}
Win32Window* Win32Window::GetThisFromHandle(HWND window) noexcept {
  return reinterpret_cast<Win32Window*>(GetWindowLongPtr(window, GWLP_USERDATA));
}
void Win32Window::SetChildContent(HWND content) {
  child_content_ = content;
  SetParent(content, window_handle_);
  SyncChildToClientArea();
  SetFocus(content);
}
void Win32Window::SyncChildToClientArea() {
  if (!child_content_) return;
  const RECT rect = GetClientArea();
  MoveWindow(child_content_, rect.left, rect.top, rect.right - rect.left,
             rect.bottom - rect.top, TRUE);
}
RECT Win32Window::GetClientArea() {
  RECT rect{};
  GetClientRect(window_handle_, &rect);
  return rect;
}
HWND Win32Window::GetHandle() { return window_handle_; }
void Win32Window::SetQuitOnClose(bool value) { quit_on_close_ = value; }
bool Win32Window::OnCreate() { return true; }
void Win32Window::OnDestroy() {}
void Win32Window::OnResizeSessionChanged(bool active) {}
