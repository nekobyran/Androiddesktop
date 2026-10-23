import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_design/flutter_design.dart';
import 'package:media_kit/media_kit.dart';
import 'package:media_kit_video/media_kit_video.dart';

import '../../shared/platform/remote_core_bridge.dart';
import '../../shared/platform/windows_fullscreen_adapter.dart';
import 'remote_input_surface.dart';

class RemoteSessionPane extends StatefulWidget {
  const RemoteSessionPane({
    super.key,
    required this.session,
    required this.api,
    required this.onClose,
    required this.onError,
    this.fullscreenAdapter,
    this.videoBuilder,
  });

  final RemoteSessionView session;
  final RemoteDesktopApi api;
  final Future<void> Function() onClose;
  final ValueChanged<Object> onError;
  final WindowsFullscreenAdapter? fullscreenAdapter;
  final WidgetBuilder? videoBuilder;

  @override
  State<RemoteSessionPane> createState() => RemoteSessionPaneState();
}

class RemoteSessionPaneState extends State<RemoteSessionPane> {
  Player? _player;
  VideoController? _videoController;
  final List<StreamSubscription<dynamic>> _playerSubscriptions = [];
  final GlobalKey<RemoteInputSurfaceState> _surfaceKey =
      GlobalKey<RemoteInputSurfaceState>();
  final GlobalKey<RemoteInputSurfaceState> _fullscreenSurfaceKey =
      GlobalKey<RemoteInputSurfaceState>();
  final ValueNotifier<bool> _muted = ValueNotifier<bool>(false);
  late final WindowsFullscreenAdapter _fullscreenAdapter;
  RemoteFullscreenController? _fullscreenPresentation;
  StreamSubscription<RemoteCoreException>? _inputErrorSubscription;
  bool _fullscreenOpen = false;
  bool _closing = false;
  bool _nativeEnterPending = false;
  bool _nativeFullscreenActive = false;
  bool _ownsFullscreenPresentation = false;
  Future<void>? _fullscreenFuture;

  @override
  void initState() {
    super.initState();
    _fullscreenAdapter = widget.fullscreenAdapter ?? WindowsFullscreenAdapter();
    if (widget.videoBuilder == null) {
      final player = Player(
        configuration: const PlayerConfiguration(logLevel: MPVLogLevel.info),
      );
      _player = player;
      _videoController = VideoController(player);
      _playerSubscriptions.add(player.stream.error.listen(widget.onError));
      unawaited(
        _openRemoteStream().catchError((Object error) {
          widget.onError(error);
        }),
      );
    }
    _inputErrorSubscription = widget.api
        .watchInputErrors(widget.session.id)
        .listen(
          widget.onError,
          onError: (Object error) => widget.onError(error),
        );
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _fullscreenPresentation = RemoteFullscreenScope.maybeOf(context);
  }

  /// Opens the MPEG-TS relay that the core already published for this session.
  Future<void> _openRemoteStream() async {
    final player = _player;
    if (player == null) return;
    await player.add(Media(widget.session.mediaUri));
    await player.jump(0);
    await player.play();
  }

  /// Programmatically triggers fullscreen entry.
  Future<void> openFullscreen() => _openFullscreen();

  /// Programmatically triggers disconnect and teardown.
  Future<void> disconnect() => _disconnect();

  @override
  void dispose() {
    final restoreNative =
        _nativeFullscreenActive &&
        !_nativeEnterPending &&
        _fullscreenAdapter.isSupported;
    _nativeFullscreenActive = false;
    _fullscreenOpen = false;
    _releaseFullscreenPresentation();
    if (restoreNative) unawaited(_restoreNativeAfterDispose());
    for (final subscription in _playerSubscriptions) {
      unawaited(subscription.cancel());
    }
    unawaited(_inputErrorSubscription?.cancel());
    _muted.dispose();
    final player = _player;
    if (player != null) {
      unawaited(player.dispose());
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final session = widget.session;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        AppMasterDetailPaneHeader(
          safeAreaTop: false,
          title: session.deviceName,
          subtitle: '${session.width}×${session.height} · ${session.fps} FPS',
          leading: Icon(Icons.smartphone_rounded, color: scheme.primary),
          actions: [
            _buildMuteButton(),
            IconButton(
              tooltip: '全屏',
              onPressed: _openFullscreen,
              icon: const Icon(Icons.fullscreen_rounded),
            ),
            IconButton(
              tooltip: '断开连接',
              onPressed: () => unawaited(_disconnect()),
              icon: const Icon(Icons.close_rounded),
            ),
          ],
        ),
        Expanded(child: _buildInputSurface(surfaceKey: _surfaceKey)),
      ],
    );
  }

  Widget _buildMuteButton() {
    return ValueListenableBuilder<bool>(
      valueListenable: _muted,
      builder: (context, muted, _) => IconButton(
        tooltip: muted ? '取消静音' : '静音',
        onPressed: _toggleMuted,
        icon: Icon(muted ? Icons.volume_off_rounded : Icons.volume_up_rounded),
      ),
    );
  }

  Widget _buildInputSurface({
    required GlobalKey<RemoteInputSurfaceState> surfaceKey,
    bool autofocus = false,
  }) {
    final videoWidget = widget.videoBuilder != null
        ? widget.videoBuilder!(context)
        : (_videoController != null
              ? Video(
                  controller: _videoController!,
                  fit: BoxFit.contain,
                  controls: null,
                  wakelock: false,
                )
              : const SizedBox());

    return RemoteInputSurface(
      key: surfaceKey,
      session: widget.session,
      api: widget.api,
      autofocus: autofocus,
      onError: widget.onError,
      child: ColoredBox(color: Colors.black, child: videoWidget),
    );
  }

  Future<void> _openFullscreen() {
    if (_fullscreenOpen || _closing) return Future<void>.value();
    _fullscreenOpen = true;
    final task = _performOpenFullscreen();
    _fullscreenFuture = task;
    return task;
  }

  Future<void> _performOpenFullscreen() async {
    final oldSurface = _surfaceKey.currentState;
    if (oldSurface != null) {
      await oldSurface.releaseInput();
    }

    if (!mounted || _closing) {
      _fullscreenOpen = false;
      return;
    }

    if (_fullscreenAdapter.isSupported) {
      _nativeEnterPending = true;
      try {
        await _fullscreenAdapter.setFullScreen(true);
        _nativeFullscreenActive = true;
      } catch (error) {
        _fullscreenOpen = false;
        widget.onError(error);
        return;
      } finally {
        _nativeEnterPending = false;
      }
    }

    if (!mounted || _closing) {
      if (_nativeFullscreenActive && _fullscreenAdapter.isSupported) {
        _nativeFullscreenActive = false;
        try {
          await _fullscreenAdapter.setFullScreen(false);
        } catch (error) {
          widget.onError(error);
        }
      }
      _fullscreenOpen = false;
      return;
    }

    _fullscreenPresentation?.activate();
    _ownsFullscreenPresentation = _fullscreenPresentation != null;
    try {
      await Navigator.of(context).push<void>(
        MaterialPageRoute<void>(
          builder: (routeContext) => PopScope(
            canPop: true,
            onPopInvokedWithResult: (didPop, _) {
              if (didPop) {
                final fsSurface = _fullscreenSurfaceKey.currentState;
                if (fsSurface != null) {
                  unawaited(fsSurface.releaseInput());
                }
              }
            },
            child: Scaffold(
              backgroundColor: Colors.black,
              body: Stack(
                children: [
                  Positioned.fill(
                    child: _buildInputSurface(
                      surfaceKey: _fullscreenSurfaceKey,
                      autofocus: true,
                    ),
                  ),
                  SafeArea(
                    child: Align(
                      alignment: Alignment.topRight,
                      child: Padding(
                        padding: const EdgeInsets.all(12),
                        child: Material(
                          color: Colors.black54,
                          shape: const CircleBorder(),
                          child: IconButton(
                            tooltip: '退出全屏',
                            color: Colors.white,
                            onPressed: () =>
                                unawaited(_exitFullscreen(routeContext)),
                            icon: const Icon(Icons.fullscreen_exit_rounded),
                          ),
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
    } finally {
      if (_nativeFullscreenActive && _fullscreenAdapter.isSupported) {
        _nativeFullscreenActive = false;
        try {
          await _fullscreenAdapter.setFullScreen(false);
        } catch (error) {
          widget.onError(error);
        }
      }
      _releaseFullscreenPresentation();
      _fullscreenOpen = false;
    }
    if (!mounted) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _surfaceKey.currentState?.requestFocus();
    });
  }

  Future<void> _exitFullscreen(BuildContext routeContext) async {
    final fsSurface = _fullscreenSurfaceKey.currentState;
    if (fsSurface != null) {
      await fsSurface.releaseInput();
    }
    if (routeContext.mounted) {
      Navigator.of(routeContext).pop();
    }
  }

  void _toggleMuted() {
    final muted = !_muted.value;
    _muted.value = muted;
    final player = _player;
    if (player != null) {
      unawaited(
        player.setVolume(muted ? 0 : 100).catchError((Object error) {
          widget.onError(error);
        }),
      );
    }
  }

  Future<void> _disconnect() async {
    if (_closing) return;
    _closing = true;
    try {
      if (_fullscreenOpen) {
        if (mounted && Navigator.of(context).canPop()) {
          Navigator.of(context).pop();
        }
        final future = _fullscreenFuture;
        if (future != null) {
          await future;
        }
      }
      final surfaces = <RemoteInputSurfaceState?>[
        _surfaceKey.currentState,
        _fullscreenSurfaceKey.currentState,
      ];
      for (final surface in surfaces) {
        if (surface != null) await surface.releaseInput();
      }
      await widget.onClose();
    } catch (error) {
      widget.onError(error);
    } finally {
      if (mounted) _closing = false;
    }
  }

  Future<void> _restoreNativeAfterDispose() async {
    try {
      await _fullscreenAdapter.setFullScreen(false);
    } catch (error) {
      widget.onError(error);
    }
  }

  void _releaseFullscreenPresentation() {
    if (!_ownsFullscreenPresentation) return;
    _ownsFullscreenPresentation = false;
    _fullscreenPresentation?.deactivate();
  }
}
