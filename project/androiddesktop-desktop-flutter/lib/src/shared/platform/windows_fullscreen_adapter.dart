import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter/services.dart';

abstract final class WindowsFullscreenContract {
  static const channelName = 'app/windows_fullscreen';
  static const isFullScreenMethod = 'isFullScreen';
  static const setFullScreenMethod = 'setFullScreen';
}

/// App-local presentation state for fullscreen routes.
///
/// The state lives above the app navigator so the desktop chrome can leave the
/// tree while active routes keep their navigator state.
class RemoteFullscreenController extends ValueNotifier<bool> {
  RemoteFullscreenController([super.value = false]);

  void activate() {
    if (!value) value = true;
  }

  void deactivate() {
    if (value) value = false;
  }
}

/// Supplies the app's fullscreen presentation state to remote session routes.
class RemoteFullscreenScope
    extends InheritedNotifier<RemoteFullscreenController> {
  const RemoteFullscreenScope({
    super.key,
    required RemoteFullscreenController controller,
    required super.child,
  }) : super(notifier: controller);

  static RemoteFullscreenController? maybeOf(BuildContext context) {
    return context
        .dependOnInheritedWidgetOfExactType<RemoteFullscreenScope>()
        ?.notifier;
  }
}

/// Thin platform adapter bridging Windows native fullscreen to Dart presentation.
class WindowsFullscreenAdapter {
  WindowsFullscreenAdapter({MethodChannel? channel, bool? supported})
    : _channel =
          channel ?? const MethodChannel(WindowsFullscreenContract.channelName),
      _supported =
          supported ??
          (!kIsWeb && defaultTargetPlatform == TargetPlatform.windows);

  final MethodChannel _channel;
  final bool _supported;

  /// Whether native Windows fullscreen control is supported in the current environment.
  bool get isSupported => _supported;

  /// Returns whether the native window is currently in fullscreen mode.
  ///
  /// Throws [UnsupportedError] if called on non-Windows platforms.
  Future<bool> isFullScreen() async {
    if (!_supported) {
      throw UnsupportedError(
        'Windows fullscreen is only supported on Windows platform.',
      );
    }
    final result = await _channel.invokeMethod<bool>(
      WindowsFullscreenContract.isFullScreenMethod,
    );
    return result ?? false;
  }

  /// Sets the native window fullscreen state.
  ///
  /// Throws [UnsupportedError] if called on non-Windows platforms.
  /// Propagates any [PlatformException] on native Win32 errors.
  Future<void> setFullScreen(bool fullscreen) async {
    if (!_supported) {
      throw UnsupportedError(
        'Windows fullscreen is only supported on Windows platform.',
      );
    }
    await _channel.invokeMethod<void>(
      WindowsFullscreenContract.setFullScreenMethod,
      <String, Object?>{'fullscreen': fullscreen},
    );
  }
}
