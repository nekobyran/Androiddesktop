import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

abstract final class WindowsResizeContract {
  static const channelName = 'app/windows_resize_state';
}

/// Bridges the native interactive-resize session into the widget tree.
///
/// The Windows runner reports when the user grabs and releases a window border.
/// The presentation layer uses that edge to frost the window for the duration
/// of the drag instead of exposing each intermediate re-layout frame.
class WindowResizeBridge {
  WindowResizeBridge({MethodChannel? channel, bool? supported})
    : _channel =
          channel ?? const MethodChannel(WindowsResizeContract.channelName),
      _supported =
          supported ??
          (!kIsWeb && defaultTargetPlatform == TargetPlatform.windows);

  final MethodChannel _channel;
  final bool _supported;

  /// True while the user is dragging a window border.
  final ValueNotifier<bool> resizing = ValueNotifier<bool>(false);

  bool get isSupported => _supported;

  void attach() {
    if (!_supported) return;
    _channel.setMethodCallHandler(_handle);
  }

  void detach() {
    if (!_supported) return;
    _channel.setMethodCallHandler(null);
    resizing.value = false;
  }

  Future<void> _handle(MethodCall call) async {
    if (call.method != 'resize') return;
    final arguments = call.arguments;
    if (arguments is! Map) return;
    final active = arguments['active'];
    if (active is! bool) return;
    resizing.value = active;
  }
}
