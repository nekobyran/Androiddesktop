import 'dart:async';
import 'dart:ui' show AppExitResponse;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_design/flutter_design.dart';

import '../../shared/platform/android_app_close_platform.dart';
import '../../shared/platform/android_app_launcher.dart';
import '../../shared/platform/remote_core_bridge.dart';
import 'remote_session_pane.dart';

class AndroidAppWindow extends StatefulWidget {
  const AndroidAppWindow({super.key, required this.launch, required this.api});
  final AndroidAppLaunch launch;
  final RemoteDesktopApi api;

  @override
  State<AndroidAppWindow> createState() => _AndroidAppWindowState();
}

class _AndroidAppWindowState extends State<AndroidAppWindow> {
  // Keep these aligned with android_app_open/android_app_resize in
  // androiddesktop-remote-rust-core.
  static const int _minDisplayEdge = 160;
  static const int _maxDisplayEdge = 4096;
  static const Duration _discoveryTimeout = Duration(seconds: 12);

  RemoteSessionView? _session;
  String? _error;
  String? _resizeError;
  String? _sessionError;
  int _videoAttempt = 0;
  Size? _desiredSize;
  Size? _lastRequestedSize;
  Size? _failedSize;
  bool _geometryBusy = false;
  bool _closing = false;
  String? _usbDeviceId;
  Future<void>? _releaseFuture;
  late final AppLifecycleListener _lifecycleListener;
  // Windows-only: the native runner intercepts WM_CLOSE in app-only mode and
  // asks this channel to release the remote session + USB forwarding before it
  // destroys the window. Kept separate from AppLifecycleListener so the close
  // is driven natively instead of through the exit-request path.
  static const AndroidAppClosePlatform _windowsClose =
      AndroidAppClosePlatform();

  RemoteAppApi get _appApi => widget.api as RemoteAppApi;

  @override
  void initState() {
    super.initState();
    _windowsClose.setHandler(_handleWindowsClose);
    _lifecycleListener = AppLifecycleListener(
      onExitRequested: _handleExitRequested,
    );
  }

  @override
  void dispose() {
    _windowsClose.setHandler(null);
    _lifecycleListener.dispose();
    _closing = true;
    unawaited(
      _releaseResources().catchError((Object error) {
        debugPrint('Android app window cleanup failed: $error');
      }),
    );
    super.dispose();
  }

  /// Called by the Windows runner when the user closes the app-only window.
  /// Always answers so the runner can destroy the HWND (success, error, or the
  /// runner's own platform-not-registered fallback). Reuses the shared
  /// [_releaseResources] path so the session and USB device are released once.
  Future<Object?> _handleWindowsClose(MethodCall call) async {
    if (call.method != 'requestClose') {
      throw MissingPluginException();
    }
    _closing = true;
    try {
      await _releaseResources();
      return true;
    } catch (error) {
      debugPrint(
        'Android app window cleanup failed during native close: $error',
      );
      rethrow;
    }
  }

  /// Awaits the shared cleanup before allowing a native close (WM_CLOSE) to
  /// terminate the process, so the Android display is released instead of
  /// being orphaned when the isolate exits.
  Future<AppExitResponse> _handleExitRequested() async {
    _closing = true;
    try {
      await _releaseResources();
    } catch (error) {
      debugPrint('Android app window cleanup failed during exit: $error');
    }
    return AppExitResponse.exit;
  }

  void _viewport(Size pixels) {
    if (_closing || pixels.width < 1 || pixels.height < 1) return;
    final next = Size(
      _displayEdge(pixels.width).toDouble(),
      _displayEdge(pixels.height).toDouble(),
    );
    if (next == _desiredSize) return;
    _desiredSize = next;
    if (next != _failedSize) _failedSize = null;
    unawaited(_pumpGeometry());
  }

  /// Clamps a physical pixel edge into range and aligns it down to an even
  /// value: a H.264 surface encoder (MediaCodec) stalls with odd edges.
  int _displayEdge(double pixels) {
    final clamped = pixels
        .round()
        .clamp(_minDisplayEdge, _maxDisplayEdge)
        .toInt();
    return clamped.isEven ? clamped : clamped - 1;
  }

  Future<void> _pumpGeometry() async {
    if (_geometryBusy || _closing || !mounted) return;
    _geometryBusy = true;
    try {
      while (mounted && !_closing) {
        final desired = _desiredSize;
        if (desired == null ||
            desired == _failedSize ||
            desired == _lastRequestedSize) {
          break;
        }
        final session = _session;
        if (session == null) {
          final opened = await _openSession(desired);
          if (opened == null) break;
          _lastRequestedSize = desired;
        } else {
          final width = desired.width.round();
          final height = desired.height.round();
          if (session.width == width && session.height == height) {
            _lastRequestedSize = desired;
            break;
          }
          final resized = await _resizeSession(session, desired);
          if (resized == null) break;
          _lastRequestedSize = desired;
        }
      }
    } finally {
      _geometryBusy = false;
      if (mounted && !_closing) {
        final desired = _desiredSize;
        if (desired != null &&
            desired != _lastRequestedSize &&
            desired != _failedSize) {
          scheduleMicrotask(() => unawaited(_pumpGeometry()));
        }
      }
    }
  }

  Future<RemoteSessionView?> _openSession(Size size) async {
    try {
      final deviceId = await _resolveDeviceId();
      if (deviceId == null || !mounted || _closing) return null;
      final opened = await _appApi.openAndroidApp(
        deviceId,
        widget.launch.package,
        widget.launch.user,
        size.width.round(),
        size.height.round(),
      );
      if (!mounted || _closing) {
        await widget.api.closeSession(opened.id);
        return null;
      }
      setState(() {
        _session = opened;
        _error = null;
        _resizeError = null;
      });
      _failedSize = null;
      return opened;
    } catch (error) {
      _failedSize = size;
      if (mounted && !_closing) {
        setState(() => _error = _messageFor(error));
      }
      return null;
    }
  }

  Future<RemoteSessionView?> _resizeSession(
    RemoteSessionView session,
    Size size,
  ) async {
    try {
      final resized = await _appApi.resizeAndroidApp(
        session.id,
        size.width.round(),
        size.height.round(),
      );
      if (!mounted || _closing) return null;
      setState(() {
        _session = resized;
        _resizeError = null;
      });
      _failedSize = null;
      return resized;
    } catch (error) {
      _failedSize = size;
      if (mounted && !_closing) {
        setState(() => _resizeError = _messageFor(error));
      }
      return null;
    }
  }

  Future<String?> _resolveDeviceId() async {
    final expectedDeviceId = widget.launch.deviceId;
    final serial = widget.launch.usbSerial;
    if (serial != null) {
      final api = widget.api;
      if (api is! RemoteUsbApi) {
        throw const RemoteCoreException('此快捷方式需要 USB 设备转发支持。');
      }
      final usbApi = api as RemoteUsbApi;
      final device = await usbApi.connectUsb(serial);
      _usbDeviceId = device.id;
      if (!mounted) {
        await usbApi.disconnectUsb(device.id);
        _usbDeviceId = null;
        return null;
      }
      if (device.id != expectedDeviceId) {
        throw RemoteCoreException(
          'USB 串口 $serial 连接到了设备 ${device.id}，'
          '与快捷方式绑定的设备 $expectedDeviceId 不一致。'
          '请从主界面重新创建该快捷方式。',
        );
      }
      if (!device.paired) {
        throw RemoteCoreException('USB 设备 $serial 尚未与当前客户端配对。请先在主界面完成配对。');
      }
      return device.id;
    }

    final RemoteDeviceView discovered;
    try {
      discovered = await widget.api
          .watchDevices()
          .expand((devices) => devices)
          .firstWhere((device) => device.id == expectedDeviceId)
          .timeout(_discoveryTimeout);
    } on TimeoutException {
      throw RemoteCoreException(
        '在 ${_discoveryTimeout.inSeconds} 秒内未发现设备 $expectedDeviceId。'
        '请确认设备已开启远程控制并与电脑处于同一网络，然后重试。',
      );
    }
    if (!discovered.paired) {
      throw RemoteCoreException('设备 $expectedDeviceId 尚未配对。请先在主界面完成配对。');
    }
    return discovered.id;
  }

  Future<void> _releaseResources() {
    final pending = _releaseFuture;
    if (pending != null) return pending;
    final future = _releaseNow();
    _releaseFuture = future;
    future.then<void>(
      (_) {
        if (identical(_releaseFuture, future)) _releaseFuture = null;
      },
      onError: (Object _) {
        if (identical(_releaseFuture, future)) _releaseFuture = null;
      },
    );
    return future;
  }

  Future<void> _releaseNow() async {
    final session = _session;
    Object? failure;
    if (session != null) {
      try {
        await widget.api.closeSession(session.id);
        _session = null;
      } catch (error) {
        failure = error;
      }
    }
    final usbDeviceId = _usbDeviceId;
    final api = widget.api;
    if (usbDeviceId != null && api is RemoteUsbApi) {
      try {
        await (api as RemoteUsbApi).disconnectUsb(usbDeviceId);
        _usbDeviceId = null;
      } catch (error) {
        failure ??= error;
      }
    }
    if (failure != null) throw failure;
  }

  void _retryOpen() {
    setState(() {
      _error = null;
      _failedSize = null;
    });
    unawaited(_pumpGeometry());
  }

  void _retryResize() {
    setState(() {
      _resizeError = null;
      _failedSize = null;
    });
    unawaited(_pumpGeometry());
  }

  @override
  Widget build(BuildContext context) {
    if (_closing) return const Scaffold(backgroundColor: Colors.transparent);
    final session = _session;
    if (session == null) return _buildPending(context);
    return Stack(
      children: [
        Positioned.fill(
          child: KeyedSubtree(
            key: ValueKey<int>(_videoAttempt),
            child: RemoteSessionPane(
              session: session,
              api: widget.api,
              onViewportChanged: _viewport,
              onError: _showError,
              onClose: _closeWindow,
            ),
          ),
        ),
        if (_sessionError != null)
          Positioned(
            left: 16,
            right: 16,
            top: 8,
            child: _sessionErrorBanner(context),
          ),
        if (_resizeError != null)
          Positioned(
            left: 16,
            right: 16,
            bottom: 16,
            child: _resizeErrorBanner(context),
          ),
      ],
    );
  }

  Widget _buildPending(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      backgroundColor: Colors.transparent,
      body: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          AppMasterDetailPaneHeader(
            safeAreaTop: false,
            title: widget.launch.package,
            subtitle: '应用 · 正在准备远程会话',
            leading: Icon(Icons.smartphone_rounded, color: scheme.primary),
          ),
          Expanded(
            child: LayoutBuilder(
              builder: (context, constraints) {
                final ratio = MediaQuery.devicePixelRatioOf(context);
                _viewport(
                  Size(
                    constraints.maxWidth * ratio,
                    constraints.maxHeight * ratio,
                  ),
                );
                final error = _error;
                if (error == null) {
                  return const Center(child: CircularProgressIndicator());
                }
                return Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          Icons.error_outline_rounded,
                          color: scheme.error,
                          size: 32,
                        ),
                        const SizedBox(height: 12),
                        Text(error, textAlign: TextAlign.center),
                        const SizedBox(height: 8),
                        TextButton(
                          onPressed: _retryOpen,
                          child: const Text('重试'),
                        ),
                      ],
                    ),
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }

  Widget _resizeErrorBanner(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Material(
      color: scheme.errorContainer,
      elevation: 3,
      borderRadius: BorderRadius.circular(16),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 8, 8, 8),
        child: Row(
          children: [
            Icon(Icons.warning_amber_rounded, color: scheme.onErrorContainer),
            const SizedBox(width: 12),
            Expanded(
              child: Text(
                '调整远程窗口失败：$_resizeError',
                style: TextStyle(color: scheme.onErrorContainer),
              ),
            ),
            TextButton(onPressed: _retryResize, child: const Text('重试')),
          ],
        ),
      ),
    );
  }

  void _showError(Object error) {
    if (!mounted || _closing) return;
    setState(() => _sessionError = _messageFor(error));
  }

  void _retryVideo() {
    setState(() {
      _sessionError = null;
      _videoAttempt++;
    });
  }

  Future<void> _closeWindow() async {
    if (_closing) return;
    _closing = true;
    try {
      await _releaseResources();
    } catch (_) {
      _closing = false;
      rethrow;
    }
    await SystemNavigator.pop();
  }

  Widget _sessionErrorBanner(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Material(
      color: scheme.errorContainer,
      elevation: 3,
      borderRadius: BorderRadius.circular(16),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 8, 8, 8),
        child: Row(
          children: [
            Icon(Icons.error_outline_rounded, color: scheme.onErrorContainer),
            const SizedBox(width: 12),
            Expanded(
              child: Text(
                '远程会话错误：$_sessionError',
                style: TextStyle(color: scheme.onErrorContainer),
              ),
            ),
            TextButton(onPressed: _retryVideo, child: const Text('重试')),
            TextButton(
              onPressed: () => unawaited(_closeWindow()),
              child: const Text('关闭'),
            ),
          ],
        ),
      ),
    );
  }

  String _messageFor(Object error) =>
      error is RemoteCoreException ? error.message : '$error';
}
