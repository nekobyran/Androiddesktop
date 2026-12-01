#include "flutter_window.h"

#include <flutter/standard_method_codec.h>
#include <flutter/method_result_functions.h>
#include <objbase.h>
#include <shlobj.h>
#include <shlguid.h>
#include <shobjidl.h>

#include <cstdio>
#include <cwchar>
#include <optional>
#include <variant>

#include "flutter/generated_plugin_registrant.h"

#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "shell32.lib")

static std::wstring Utf8ToWide(const std::string& value) {
  if (value.empty()) return std::wstring();
  const int size = MultiByteToWideChar(CP_UTF8, 0, value.data(),
                                       static_cast<int>(value.size()), nullptr,
                                       0);
  if (size <= 0) return std::wstring();
  std::wstring result(static_cast<size_t>(size), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, value.data(), static_cast<int>(value.size()),
                      result.data(), size);
  return result;
}

static std::string WideToUtf8(const std::wstring& value) {
  if (value.empty()) return std::string();
  const int size = WideCharToMultiByte(CP_UTF8, 0, value.data(),
                                       static_cast<int>(value.size()), nullptr,
                                       0, nullptr, nullptr);
  if (size <= 0) return std::string();
  std::string result(static_cast<size_t>(size), '\0');
  WideCharToMultiByte(CP_UTF8, 0, value.data(), static_cast<int>(value.size()),
                      result.data(), size, nullptr, nullptr);
  return result;
}

static std::string HResultCode(HRESULT hr) {
  char buffer[16] = {};
  std::snprintf(buffer, sizeof(buffer), "0x%08lX",
                static_cast<unsigned long>(hr));
  return std::string(buffer);
}

static std::wstring KnownDesktopDirectory(HRESULT* error_out) {
  PWSTR raw = nullptr;
  const HRESULT hr = SHGetKnownFolderPath(FOLDERID_Desktop, KF_FLAG_DEFAULT,
                                          nullptr, &raw);
  if (FAILED(hr) || raw == nullptr) {
    if (error_out != nullptr) *error_out = hr;
    if (raw != nullptr) CoTaskMemFree(raw);
    return std::wstring();
  }
  std::wstring path(raw);
  CoTaskMemFree(raw);
  return path;
}

static std::wstring SanitizeShortcutName(std::wstring name) {
  for (auto& ch : name) {
    if (ch < 0x20 || std::wcschr(L"\\/:*?\"<>|", ch) != nullptr) {
      ch = L'_';
    }
  }
  while (!name.empty() && (name.back() == L' ' || name.back() == L'.')) {
    name.pop_back();
  }
  return name;
}

static std::wstring DirectoryOf(const std::wstring& path) {
  const size_t slash = path.find_last_of(L"\\/");
  return slash == std::wstring::npos ? std::wstring() : path.substr(0, slash);
}

static std::wstring StripExtendedPrefix(std::wstring path) {
  if (path.rfind(L"\\\\?\\", 0) == 0) {
    path.erase(0, 4);
  }
  return path;
}

static HRESULT WriteShellLink(const std::wstring& shortcut,
                              const std::wstring& target,
                              const std::wstring& arguments,
                              const std::wstring& working_directory,
                              const char** step_out) {
  *step_out = "CoCreateInstance(CLSID_ShellLink)";
  IShellLinkW* link = nullptr;
  HRESULT hr = CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER,
                                IID_PPV_ARGS(&link));
  if (FAILED(hr) || link == nullptr) return hr;
  *step_out = "IShellLink::SetPath";
  hr = link->SetPath(target.c_str());
  if (SUCCEEDED(hr)) {
    *step_out = "IShellLink::SetArguments";
    hr = link->SetArguments(arguments.c_str());
  }
  if (SUCCEEDED(hr)) {
    *step_out = "IShellLink::SetWorkingDirectory";
    hr = link->SetWorkingDirectory(working_directory.c_str());
  }
  if (SUCCEEDED(hr)) {
    *step_out = "IShellLink::SetIconLocation";
    hr = link->SetIconLocation(target.c_str(), 0);
  }
  IPersistFile* file = nullptr;
  if (SUCCEEDED(hr)) {
    *step_out = "QueryInterface(IPersistFile)";
    hr = link->QueryInterface(IID_PPV_ARGS(&file));
  }
  if (SUCCEEDED(hr) && file != nullptr) {
    *step_out = "IPersistFile::Save";
    hr = file->Save(shortcut.c_str(), TRUE);
  }
  if (file != nullptr) file->Release();
  link->Release();
  return hr;
}

static bool ShellLinkMatches(const std::wstring& shortcut,
                             const std::wstring& target,
                             const std::wstring& arguments) {
  IShellLinkW* link = nullptr;
  if (FAILED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER,
                              IID_PPV_ARGS(&link))) ||
      link == nullptr) {
    return false;
  }
  bool matches = false;
  IPersistFile* file = nullptr;
  if (SUCCEEDED(link->QueryInterface(IID_PPV_ARGS(&file))) &&
      file != nullptr) {
    if (SUCCEEDED(file->Load(shortcut.c_str(), STGM_READ))) {
      wchar_t stored_target[MAX_PATH] = {};
      wchar_t stored_arguments[4096] = {};
      WIN32_FIND_DATAW find_data{};
      matches =
          SUCCEEDED(link->GetPath(stored_target, MAX_PATH, &find_data,
                                  SLGP_RAWPATH)) &&
          SUCCEEDED(link->GetArguments(stored_arguments, 4096)) &&
          _wcsicmp(stored_target, target.c_str()) == 0 &&
          wcscmp(stored_arguments, arguments.c_str()) == 0;
    }
    file->Release();
  }
  link->Release();
  return matches;
}

/// Writes a real .lnk through IShellLinkW/IPersistFile on the known Desktop
/// folder. Existing links are never overwritten: an identical link is reused
/// and a different one forces a numbered file name.
static std::wstring PickDirectory(HWND owner, HRESULT* hr_out) {
  *hr_out = S_OK;
  const HRESULT init = CoInitializeEx(
      nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
  const bool uninitialize = SUCCEEDED(init);
  if (FAILED(init) && init != RPC_E_CHANGED_MODE) {
    *hr_out = init;
    return std::wstring();
  }
  std::wstring result;
  IFileOpenDialog* dialog = nullptr;
  HRESULT hr = CoCreateInstance(CLSID_FileOpenDialog, nullptr,
                                CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&dialog));
  if (SUCCEEDED(hr) && dialog != nullptr) {
    DWORD options = 0;
    if (SUCCEEDED(dialog->GetOptions(&options))) {
      dialog->SetOptions(options | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM |
                         FOS_PATHMUSTEXIST);
    }
    hr = dialog->Show(owner);
    if (SUCCEEDED(hr)) {
      IShellItem* item = nullptr;
      hr = dialog->GetResult(&item);
      if (SUCCEEDED(hr) && item != nullptr) {
        PWSTR path = nullptr;
        hr = item->GetDisplayName(SIGDN_FILESYSPATH, &path);
        if (SUCCEEDED(hr) && path != nullptr) {
          result.assign(path);
          CoTaskMemFree(path);
        }
        item->Release();
      }
    }
    dialog->Release();
  }
  if (uninitialize) CoUninitialize();
  *hr_out = hr;
  return result;
}

static bool CreateDesktopShortcut(const std::string& target_utf8,
                                  const std::string& arguments_utf8,
                                  const std::string& name_utf8,
                                  const std::string& directory_utf8,
                                  std::string* path_utf8,
                                  std::string* error_out,
                                  HRESULT* hr_out) {
  std::wstring target = Utf8ToWide(target_utf8);
  const std::wstring arguments = Utf8ToWide(arguments_utf8);
  if (target.rfind(L"\\\\?\\", 0) == 0) {
    target = StripExtendedPrefix(target);
  }
  if (target.empty() ||
      GetFileAttributesW(target.c_str()) == INVALID_FILE_ATTRIBUTES) {
    if (error_out) *error_out = "target executable not found";
    if (hr_out) *hr_out = HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND);
    return false;
  }
  std::wstring desktop;
  if (!directory_utf8.empty()) {
    desktop = Utf8ToWide(directory_utf8);
  } else {
    HRESULT desktop_error = S_OK;
    desktop = KnownDesktopDirectory(&desktop_error);
    if (desktop.empty()) {
      if (error_out) {
        *error_out = "known desktop unavailable (" +
                     HResultCode(desktop_error) + ")";
      }
      if (hr_out) *hr_out = desktop_error;
      return false;
    }
  }
  if (GetFileAttributesW(desktop.c_str()) == INVALID_FILE_ATTRIBUTES) {
    if (error_out) *error_out = "save directory not found";
    if (hr_out) *hr_out = HRESULT_FROM_WIN32(ERROR_PATH_NOT_FOUND);
    return false;
  }
  std::wstring name = SanitizeShortcutName(Utf8ToWide(name_utf8));
  if (name.empty()) name = L"Androiddesktop";

  const HRESULT init = CoInitializeEx(
      nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
  const bool uninitialize = SUCCEEDED(init);
  if (FAILED(init) && init != RPC_E_CHANGED_MODE) {
    if (error_out) *error_out = "COM init failed (" + HResultCode(init) + ")";
    if (hr_out) *hr_out = init;
    return false;
  }

  std::wstring shortcut;
  bool existing_match = false;
  for (int attempt = 0; attempt < 100; ++attempt) {
    std::wstring candidate = desktop + L"\\" + name;
    if (attempt > 0) {
      candidate += L" (" + std::to_wstring(attempt + 1) + L")";
    }
    candidate += L".lnk";
    if (GetFileAttributesW(candidate.c_str()) == INVALID_FILE_ATTRIBUTES) {
      shortcut = candidate;
      break;
    }
    if (ShellLinkMatches(candidate, target, arguments)) {
      shortcut = candidate;
      existing_match = true;
      break;
    }
  }

  bool ok = false;
  if (shortcut.empty()) {
    if (error_out) *error_out = "no available shortcut name";
    if (hr_out) *hr_out = HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS);
  } else if (existing_match) {
    ok = true;
  } else {
    const char* step = "";
    const HRESULT hr =
        WriteShellLink(shortcut, target, arguments, DirectoryOf(target), &step);
    if (SUCCEEDED(hr) &&
        GetFileAttributesW(shortcut.c_str()) != INVALID_FILE_ATTRIBUTES) {
      ok = true;
    } else {
      if (hr_out) *hr_out = hr;
      if (error_out) {
        *error_out = std::string(step) + " failed (" + HResultCode(hr) + ")";
      }
    }
  }

  if (uninitialize) CoUninitialize();

  if (ok && path_utf8 != nullptr) *path_utf8 = WideToUtf8(shortcut);
  return ok;
}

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

FlutterWindow::FlutterWindow(const flutter::DartProject& project,
                             bool android_app_mode)
    : project_(project), android_app_mode_(android_app_mode) {}

FlutterWindow::~FlutterWindow() { Destroy(); }

bool FlutterWindow::OnCreate() {
  if (!Win32Window::OnCreate()) return false;

  RECT frame = GetClientArea();
  flutter_controller_ = std::make_unique<flutter::FlutterViewController>(
      frame.right - frame.left, frame.bottom - frame.top, project_);
  if (!flutter_controller_->engine() || !flutter_controller_->view()) {
    return false;
  }

  // Reparent the Flutter view onto this top-level window before plugins are
  // registered. media_kit_video resolves GetAncestor(registrar view, GA_ROOT)
  // at registration time and posts its first-texture callback to that HWND; if
  // the view is still parentless the callback goes to the view window and the
  // VideoController never receives a texture id.
  SetChildContent(flutter_controller_->view()->GetNativeWindow());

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

  android_app_close_channel_ =
      std::make_unique<flutter::MethodChannel<flutter::EncodableValue>>(
          flutter_controller_->engine()->messenger(),
          "app/android_app_close",
          &flutter::StandardMethodCodec::GetInstance());

  shortcut_channel_ =
      std::make_unique<flutter::MethodChannel<flutter::EncodableValue>>(
          flutter_controller_->engine()->messenger(), "app/windows_shortcut",
          &flutter::StandardMethodCodec::GetInstance());
  shortcut_channel_->SetMethodCallHandler(
      [this](const flutter::MethodCall<flutter::EncodableValue>& call,
             std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>>
                 result) {
        if (call.method_name() == "pickShortcutDirectory") {
          HRESULT pick_hr = S_OK;
          const std::wstring directory = PickDirectory(GetHandle(), &pick_hr);
          if (directory.empty()) {
            if (FAILED(pick_hr) &&
                pick_hr != HRESULT_FROM_WIN32(ERROR_CANCELLED)) {
              result->Error(
                  "SHORTCUT_DIRECTORY_FAILED",
                  "folder picker failed (" + HResultCode(pick_hr) + ")");
              return;
            }
            result->Success(flutter::EncodableValue());
            return;
          }
          result->Success(flutter::EncodableValue(WideToUtf8(directory)));
          return;
        }
        if (call.method_name() != "createShortcut") {
          result->NotImplemented();
          return;
        }
        const auto* args = call.arguments();
        if (args == nullptr ||
            !std::holds_alternative<flutter::EncodableMap>(*args)) {
          result->Error("INVALID_ARGUMENT", "createShortcut expects a map");
          return;
        }
        std::string target;
        std::string arguments;
        std::string name;
        std::string directory;
        for (const auto& entry : std::get<flutter::EncodableMap>(*args)) {
          if (!std::holds_alternative<std::string>(entry.first) ||
              !std::holds_alternative<std::string>(entry.second)) {
            continue;
          }
          const std::string& key = std::get<std::string>(entry.first);
          const std::string& value = std::get<std::string>(entry.second);
          if (key == "target") {
            target = value;
          } else if (key == "arguments") {
            arguments = value;
          } else if (key == "name") {
            name = value;
          } else if (key == "directory") {
            directory = value;
          }
        }
        std::string path;
        std::string error;
        HRESULT hr = S_OK;
        if (!CreateDesktopShortcut(target, arguments, name, directory, &path,
                                   &error, &hr)) {
          result->Error(
              hr == E_ACCESSDENIED ? "SHORTCUT_ACCESS_DENIED"
                                   : "SHORTCUT_FAILED",
              error);
          return;
        }
        result->Success(flutter::EncodableValue(flutter::EncodableMap{
            {flutter::EncodableValue("path"), flutter::EncodableValue(path)},
        }));
      });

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
  if (android_app_close_channel_) {
    android_app_close_channel_->SetMethodCallHandler(nullptr);
  }
  if (shortcut_channel_) {
    shortcut_channel_->SetMethodCallHandler(nullptr);
  }
  fullscreen_channel_ = nullptr;
  resize_state_channel_ = nullptr;
  android_app_close_channel_ = nullptr;
  shortcut_channel_ = nullptr;
  flutter_controller_ = nullptr;

  Win32Window::OnDestroy();
}

void FlutterWindow::RevealWindow() {
  const HWND window = GetHandle();
  if (!window) return;
  KillTimer(window, kShowFallbackTimerId);
  Show();
}

void FlutterWindow::RequestNativeClose() {
  if (native_close_pending_ || native_close_finished_) return;
  const HWND window = GetHandle();
  if (!window || !IsWindow(window)) {
    native_close_finished_ = true;
    return;
  }
  if (!android_app_close_channel_) {
    // No engine-side listener is possible, so fall back to destroying now to
    // avoid a window that cannot be closed.
    native_close_finished_ = true;
    DestroyWindow(window);
    return;
  }
  native_close_pending_ = true;
  // The Dart side always answers (success/error/platform-not-registered) after
  // awaiting the shared resource release, so either reply finishes the close.
  auto result =
      std::make_unique<flutter::MethodResultFunctions<flutter::EncodableValue>>(
          [this](const flutter::EncodableValue*) { FinishNativeClose(); },
          [this](const std::string&, const std::string&,
                 const flutter::EncodableValue*) { FinishNativeClose(); },
          [this]() { FinishNativeClose(); });
  android_app_close_channel_->InvokeMethod("requestClose", nullptr,
                                           std::move(result));
}

void FlutterWindow::FinishNativeClose() {
  if (native_close_finished_) return;
  native_close_finished_ = true;
  const HWND window = GetHandle();
  if (window && IsWindow(window)) {
    // Destroy from the message loop, not from inside the channel reply.
    PostMessage(window, kDestroyAfterReleaseMessage, 0, 0);
  }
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

  if (message == kDestroyAfterReleaseMessage) {
    DestroyWindow(hwnd);
    return 0;
  }

  // In app-only mode a WM_CLOSE must not tear down the process before Dart has
  // released the remote session and USB forwarding. Consume it once, ask Dart
  // to release, and destroy the window from FinishNativeClose() instead. The
  // normal main window keeps the stock WM_CLOSE behaviour below.
  if (message == WM_CLOSE && android_app_mode_) {
    RequestNativeClose();
    return 0;
  }

  // A standalone Android app window is a fixed-size device surface. The
  // flutter_design_windows chrome host hit-tests the 8dp border as HTLEFT and
  // forwards the raw message, so Win32 would enter its modal sizing loop.
  // Consume only the user sizing entry points; maximize/restore, DPI changes,
  // movement and programmatic sizing keep working. The connection manager
  // keeps the default behaviour.
  if (android_app_mode_) {
    if ((message == WM_NCLBUTTONDOWN || message == WM_NCLBUTTONDBLCLK) &&
        wparam >= HTLEFT && wparam <= HTBOTTOMRIGHT) {
      return 0;
    }
    if (message == WM_SYSCOMMAND && (wparam & 0xFFF0) == SC_SIZE) {
      return 0;
    }
  }

  // Match the blocked sizing entry: keep the arrow cursor on the outer border
  // instead of showing a resize cursor that cannot do anything.
  if (android_app_mode_ && message == WM_SETCURSOR &&
      LOWORD(lparam) >= HTLEFT && LOWORD(lparam) <= HTBOTTOMRIGHT) {
    SetCursor(LoadCursor(nullptr, IDC_ARROW));
    return TRUE;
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
