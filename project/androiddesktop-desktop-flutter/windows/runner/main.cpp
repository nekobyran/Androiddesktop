#include <flutter/dart_project.h>
#include <flutter/flutter_view_controller.h>
#include <windows.h>

#include <cstdio>
#include <utility>
#include <vector>

#include "flutter_window.h"
#include "utils.h"

namespace {

// This process is a pure GUI binary: the runner never allocates or attaches a
// console, so launching the app can no longer flash a black terminal window.
// Diagnostics go to a message box instead, which is also the only way to make a
// failed start visible at all.
int ReportStartupFailure(const wchar_t* stage, unsigned long error_code) {
  wchar_t message[512] = {};
  swprintf_s(message, L"%s\n\nWindows error code: %lu", stage, error_code);
  ::MessageBoxW(nullptr, message, L"Androiddesktop Remote",
                MB_OK | MB_ICONERROR | MB_SETFOREGROUND);
  return EXIT_FAILURE;
}

}  // namespace

int APIENTRY wWinMain(_In_ HINSTANCE instance, _In_opt_ HINSTANCE prev,
                      _In_ wchar_t *command_line, _In_ int show_command) {
  // Initialize COM, so that it is available for use in the library and/or
  // plugins.
  ::CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);

  flutter::DartProject project(L"data");

  std::vector<std::string> command_line_arguments =
      GetCommandLineArguments();

  // A shortcut launched with `--android-app ...` is a standalone single-app
  // window. Its WM_CLOSE must not tear the process down before Dart has
  // released the remote Android session (and USB forwarding); FlutterWindow
  // intercepts it and defers DestroyWindow until Dart confirms cleanup.
  const bool android_app_mode = !command_line_arguments.empty() &&
                                command_line_arguments.front() == "--android-app";

  project.set_dart_entrypoint_arguments(std::move(command_line_arguments));

  constexpr unsigned int kDefaultWindowWidth = 1301;
  constexpr unsigned int kDefaultWindowHeight = 855;
  RECT work_area{};
  const bool has_work_area =
      ::SystemParametersInfo(SPI_GETWORKAREA, 0, &work_area, 0) != FALSE;
  const unsigned int system_dpi = ::GetDpiForSystem();
  const double scale_factor = system_dpi == 0 ? 1.0 : system_dpi / 96.0;
  const unsigned int available_width = has_work_area
                                           ? static_cast<unsigned int>(
                                                 (work_area.right - work_area.left) /
                                                 scale_factor)
                                           : kDefaultWindowWidth;
  const unsigned int available_height = has_work_area
                                            ? static_cast<unsigned int>(
                                                  (work_area.bottom - work_area.top) /
                                                  scale_factor)
                                            : kDefaultWindowHeight;
  const unsigned int width =
      kDefaultWindowWidth < available_width ? kDefaultWindowWidth
                                            : available_width;
  const unsigned int height =
      kDefaultWindowHeight < available_height ? kDefaultWindowHeight
                                              : available_height;

  FlutterWindow window(project, android_app_mode);
  // Keep aligned with AppUiTokens and the clamped, centered 1301x855dp desktop
  // default.
  Win32Window::Point origin((available_width - width) / 2,
                            (available_height - height) / 2);
  Win32Window::Size size(width, height);
  if (!window.Create(L"Androiddesktop Remote", origin, size)) {
    const unsigned long error = window.GetLastCreateError();
    if (error == ERROR_NOT_READY) {
      return ReportStartupFailure(
          L"The window was created but the Flutter engine or view could not be "
          L"initialised.",
          error);
    }
    return ReportStartupFailure(L"The application window could not be created.",
                                error);
  }
  window.SetQuitOnClose(true);

  ::MSG msg;
  while (::GetMessage(&msg, nullptr, 0, 0)) {
    ::TranslateMessage(&msg);
    ::DispatchMessage(&msg);
  }

  ::CoUninitialize();
  return EXIT_SUCCESS;
}
