import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_design/flutter_design.dart';
import 'package:media_kit/media_kit.dart';
import 'package:media_kit_video/media_kit_video.dart';

import '../../shared/platform/remote_core_bridge.dart';
import '../../shared/platform/windows_fullscreen_adapter.dart';
import 'remote_input_surface.dart';
import 'remote_live_stream.dart';

class RemoteSessionPane extends StatefulWidget {
  const RemoteSessionPane({
    super.key,
    required this.session,
    required this.api,
    required this.onClose,
    required this.onError,
    this.fullscreenAdapter,
    this.videoBuilder,
    this.onViewportChanged,
    this.autoFullscreen = false,
  });

  final RemoteSessionView session;
  final RemoteDesktopApi api;
  final Future<void> Function() onClose;
  final ValueChanged<Object> onError;
  final WindowsFullscreenAdapter? fullscreenAdapter;
  final WidgetBuilder? videoBuilder;
  final ValueChanged<Size>? onViewportChanged;

  /// Enters borderless fullscreen as soon as the session view is mounted, so a
  /// card tap goes straight from the device list to the live picture.
  final bool autoFullscreen;

  @override
  State<RemoteSessionPane> createState() => RemoteSessionPaneState();
}

class RemoteSessionPaneState extends State<RemoteSessionPane> {
  static const Duration _videoTextureTimeout = Duration(seconds: 8);

  Player? _player;
  VideoController? _videoController;
  RemoteLiveStream? _liveStream;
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
      unawaited(_reportVideoTextureInit(_videoController!));
      final stream = RemoteLiveStream(
        open: _openRemoteStream,
        onError: (error) => widget.onError(error),
      );
      _liveStream = stream;
      _playerSubscriptions.add(
        player.stream.error.listen(stream.onPlayerError),
      );
      _playerSubscriptions.add(
        player.stream.position.listen(stream.onPosition),
      );
      _playerSubscriptions.add(
        player.stream.completed.listen(stream.onCompleted),
      );
      stream.load(widget.session.mediaUri);
    }
    _inputErrorSubscription = widget.api
        .watchInputErrors(widget.session.id)
        .listen(_onInputError, onError: _onInputError);
    if (widget.autoFullscreen) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && !_closing && !_fullscreenOpen) {
          unawaited(_openFullscreen());
        }
      });
    }
  }

  void _onInputError(Object error) {
    _surfaceKey.currentState?.resetAfterDisconnect();
    _fullscreenSurfaceKey.currentState?.resetAfterDisconnect();
    widget.onError(error);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _fullscreenPresentation = RemoteFullscreenScope.maybeOf(context);
  }

  @override
  void didUpdateWidget(covariant RemoteSessionPane oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.videoBuilder != null ||
        widget.session.mediaUri == oldWidget.session.mediaUri) {
      return;
    }
    // A new relay URI means the core restarted the stream; resize keeps the
    // same URI and is carried by mpv without a reload.
    _liveStream?.load(widget.session.mediaUri);
  }

  /// Opens the MPEG-TS relay that the core already published for this session.
  ///
  /// Native playback uses libmpv's replace command to avoid a temporary playlist
  /// and to ensure a new relay URI replaces the previous stream.
  Future<void> _openRemoteStream(String uri) async {
    final player = _player;
    if (player == null || _closing) return;
    final platform = player.platform;
    if (platform is! NativePlayer) {
      await player.open(Media(uri));
      return;
    }
    await _applyLiveLatencyProfile(player);
    await platform.command(['loadfile', uri, 'replace']);
    await player.play();
  }

  /// Keeps the live relay from building a playback cache before the first
  /// frame and lets the GPU decode the H.264 stream at the source frame rate.
  /// Every mode is a live relay, so mirror and extend use the same profile.
  Future<void> _applyLiveLatencyProfile(Player player) async {
    final platform = player.platform;
    if (platform is! NativePlayer) return;
    // Live playback options from https://github.com/mpv-player/mpv/blob/master/etc/builtin.conf
    const properties = <String, String>{
      'cache': 'no',
      'cache-pause': 'no',
      'demuxer-readahead-secs': '0',
      'interpolation': 'no',
      'video-latency-hacks': 'yes',
      // Rust sends live H.264 in MPEG-TS. Present each decoded frame immediately.
      'untimed': 'yes',
      'demuxer-lavf-format': 'mpegts',
      'demuxer-lavf-analyzeduration': '0.05',
      'demuxer-lavf-probe-info': 'nostreams',
      'vd-lavc-threads': '1',
      'stream-buffer-size': '4k',
      'hwdec': 'auto-safe',
    };
    for (final entry in properties.entries) {
      await platform.setProperty(entry.key, entry.value);
    }
  }

  /// Reports a texture-registration failure or timeout through the existing
  /// error handler; otherwise loadfile/play wait on the controller forever.
  Future<void> _reportVideoTextureInit(VideoController controller) async {
    try {
      await controller.platform.future.timeout(_videoTextureTimeout);
    } catch (error) {
      if (mounted) widget.onError(error);
    }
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
    _liveStream?.dispose();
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
          subtitle:
              '${switch (session.displayMode) {
                RemoteDisplayMode.mirror => '镜像',
                RemoteDisplayMode.extend => '独立扩展',
                RemoteDisplayMode.app => '应用',
              }} · ${session.width}×${session.height} · ${session.fps} FPS',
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
    BoxFit fit = BoxFit.contain,
  }) {
    final videoWidget = widget.videoBuilder != null
        ? widget.videoBuilder!(context)
        : (_videoController != null
              ? Video(
                  controller: _videoController!,
                  fit: fit,
                  controls: null,
                  wakelock: false,
                )
              : const SizedBox());

    final surface = RemoteInputSurface(
      key: surfaceKey,
      session: widget.session,
      api: widget.api,
      autofocus: autofocus,
      fit: fit,
      onError: widget.onError,
      child: ColoredBox(color: Colors.black, child: videoWidget),
    );
    if (widget.onViewportChanged == null) return surface;
    return LayoutBuilder(
      builder: (context, constraints) {
        final ratio = MediaQuery.devicePixelRatioOf(context);
        final size = Size(
          constraints.maxWidth * ratio,
          constraints.maxHeight * ratio,
        );
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) widget.onViewportChanged?.call(size);
        });
        return surface;
      },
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
                      fit: BoxFit.cover,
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
