#ifndef RUNNER_FLUTTER_WINDOW_H_
#define RUNNER_FLUTTER_WINDOW_H_

#include <flutter/dart_project.h>
#include <flutter/flutter_view_controller.h>
#include <flutter/method_channel.h>

#include <memory>
#include <optional>
#include <string>

#include "win32_window.h"


class FlutterWindow : public Win32Window {
 public:
  explicit FlutterWindow(const flutter::DartProject& project);
  virtual ~FlutterWindow();

  bool IsFullScreen() const { return is_full_screen_; }
  bool SetFullScreen(bool full_screen, std::string* error_out = nullptr);

 protected:
  bool OnCreate() override;
  void OnDestroy() override;
  void OnResizeSessionChanged(bool active) override;
  LRESULT MessageHandler(HWND window, UINT const message, WPARAM const wparam,
                         LPARAM const lparam) noexcept override;

 private:
  // Timer id used to reveal the window even when the engine never reports a
  // first frame, so a raster stall can no longer leave an invisible process.
  static constexpr UINT_PTR kShowFallbackTimerId = 0xA17D;
  static constexpr UINT kShowFallbackTimeoutMs = 2500;

  void RevealWindow();

  flutter::DartProject project_;
  std::unique_ptr<flutter::FlutterViewController> flutter_controller_;
  std::unique_ptr<flutter::MethodChannel<flutter::EncodableValue>>
      resize_state_channel_;
  std::unique_ptr<flutter::MethodChannel<flutter::EncodableValue>>
      fullscreen_channel_;

  bool is_full_screen_ = false;
  std::optional<bool> target_full_screen_;
  DWORD saved_window_style_ = 0;
  DWORD saved_window_ex_style_ = 0;
  WINDOWPLACEMENT saved_window_placement_{sizeof(WINDOWPLACEMENT)};
};

#endif  // RUNNER_FLUTTER_WINDOW_H_
