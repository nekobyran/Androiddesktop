import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_design/flutter_design.dart';
import 'package:media_kit/media_kit.dart';
import 'package:media_kit_video/media_kit_video.dart';

import '../../shared/platform/remote_core_bridge.dart';

Offset? mapPointerToRemote({
  required Size viewport,
  required Size remote,
  required Offset localPosition,
}) {
  if (viewport.isEmpty || remote.isEmpty) return null;
  final fitted = applyBoxFit(BoxFit.contain, remote, viewport).destination;
  final left = (viewport.width - fitted.width) / 2;
  final top = (viewport.height - fitted.height) / 2;
  final contentRect = Rect.fromLTWH(left, top, fitted.width, fitted.height);
  if (!contentRect.contains(localPosition)) return null;
  return Offset(
    (localPosition.dx - left) * remote.width / fitted.width,
    (localPosition.dy - top) * remote.height / fitted.height,
  );
}

class RemoteSessionPane extends StatefulWidget {
  const RemoteSessionPane({
    super.key,
    required this.session,
    required this.api,
    required this.onClose,
    required this.onError,
  });

  final RemoteSessionView session;
  final RemoteDesktopApi api;
  final Future<void> Function() onClose;
  final ValueChanged<Object> onError;

  @override
  State<RemoteSessionPane> createState() => _RemoteSessionPaneState();
}

class _RemoteSessionPaneState extends State<RemoteSessionPane> {
  late final Player _player;
  late final VideoController _videoController;
  final FocusNode _focusNode = FocusNode(debugLabel: 'remote-session');
  final List<StreamSubscription<dynamic>> _playerSubscriptions = [];
  final ValueNotifier<AppVideoPlayerState> _playerState =
      ValueNotifier<AppVideoPlayerState>(
        const AppVideoPlayerState(
          position: Duration.zero,
          duration: Duration.zero,
        ),
      );
  double _audibleVolume = 1;

  @override
  void initState() {
    super.initState();
    _player = Player(
      configuration: const PlayerConfiguration(logLevel: MPVLogLevel.info),
    );
    _videoController = VideoController(_player);
    _playerSubscriptions.addAll([
      _player.stream.error.listen(widget.onError),
      _player.stream.position.listen(
        (position) =>
            _updatePlayerState((state) => state.copyWith(position: position)),
      ),
      _player.stream.duration.listen(
        (duration) =>
            _updatePlayerState((state) => state.copyWith(duration: duration)),
      ),
      _player.stream.playing.listen(
        (playing) =>
            _updatePlayerState((state) => state.copyWith(playing: playing)),
      ),
      _player.stream.volume.listen((volume) {
        final normalized = volume / 100;
        if (normalized > 0) _audibleVolume = normalized;
        _updatePlayerState(
          (state) => state.copyWith(volume: normalized, muted: volume == 0),
        );
      }),
    ]);
    unawaited(
      _openRemoteStream().catchError((Object error) {
        widget.onError(error);
      }),
    );
  }

  /// Opens the MPEG-TS relay that the core already published for this session.
  Future<void> _openRemoteStream() async {
    // A fresh live player needs no stop/loadlist cycle. Select the appended
    // stream explicitly so mpv starts reading its relay immediately.
    await _player.add(Media(widget.session.mediaUri));
    await _player.jump(0);
    await _player.play();
  }

  @override
  void dispose() {
    for (final subscription in _playerSubscriptions) {
      unawaited(subscription.cancel());
    }
    _playerState.dispose();
    _focusNode.dispose();
    _player.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final session = widget.session;
    return ValueListenableBuilder<AppVideoPlayerState>(
      valueListenable: _playerState,
      builder: (context, playerState, _) => Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          AppMasterDetailPaneHeader(
            safeAreaTop: false,
            title: session.deviceName,
            subtitle: '${session.width}×${session.height} · ${session.fps} FPS',
            leading: Icon(Icons.smartphone_rounded, color: scheme.primary),
            actions: [
              IconButton(
                tooltip: '断开连接',
                onPressed: () => widget.onClose(),
                icon: const Icon(Icons.close_rounded),
              ),
            ],
          ),
          Expanded(
            child: Focus(
              focusNode: _focusNode,
              onKeyEvent: _handleKeyEvent,
              child: SingleChildScrollView(child: _buildPlayer(playerState)),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildPlayer(
    AppVideoPlayerState playerState, {
    VoidCallback? onFullscreen,
  }) {
    return AppVideoPlayer(
      state: playerState,
      preview: _RemoteVideoPreview(
        controller: _videoController,
        onFocusRequested: _focusNode.requestFocus,
        onTap: _handleTap,
      ),
      onPlayPause: _togglePlayback,
      onSeek: (position) => unawaited(_player.seek(position)),
      onVolumeChanged: _setVolume,
      onMuteChanged: _setMuted,
      onPlaybackSpeedChanged: (speed) {
        unawaited(_player.setRate(speed));
        _updatePlayerState((state) => state.copyWith(playbackSpeed: speed));
      },
      onBrightnessChanged: (brightness) =>
          _updatePlayerState((state) => state.copyWith(brightness: brightness)),
      onContrastChanged: (contrast) =>
          _updatePlayerState((state) => state.copyWith(contrast: contrast)),
      onSaturationChanged: (saturation) =>
          _updatePlayerState((state) => state.copyWith(saturation: saturation)),
      onFullscreen: onFullscreen ?? () => _openFullscreen(context),
      showAdjustments: false,
    );
  }

  void _openFullscreen(BuildContext context) {
    Navigator.of(context).push<void>(
      MaterialPageRoute<void>(
        builder: (routeContext) => Scaffold(
          backgroundColor: Colors.black,
          body: SafeArea(
            child: Center(
              child: ValueListenableBuilder<AppVideoPlayerState>(
                valueListenable: _playerState,
                builder: (context, playerState, _) => _buildPlayer(
                  playerState,
                  onFullscreen: () => Navigator.of(routeContext).pop(),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  void _updatePlayerState(
    AppVideoPlayerState Function(AppVideoPlayerState state) update,
  ) {
    if (!mounted) return;
    _playerState.value = update(_playerState.value);
  }

  void _togglePlayback() {
    unawaited(_player.playOrPause());
  }

  void _setVolume(double volume) {
    if (volume > 0) _audibleVolume = volume;
    _updatePlayerState(
      (state) => state.copyWith(volume: volume, muted: volume == 0),
    );
    unawaited(_player.setVolume(volume * 100));
  }

  void _setMuted(bool muted) {
    final volume = muted ? 0.0 : _audibleVolume;
    _updatePlayerState((state) => state.copyWith(volume: volume, muted: muted));
    unawaited(_player.setVolume(volume * 100));
  }

  void _handleTap(Size viewport, Offset localPosition) {
    final remote = mapPointerToRemote(
      viewport: viewport,
      remote: Size(
        widget.session.width.toDouble(),
        widget.session.height.toDouble(),
      ),
      localPosition: localPosition,
    );
    if (remote == null) return;
    widget.api
        .tap(widget.session.id, remote.dx.round(), remote.dy.round())
        .catchError(widget.onError);
  }

  KeyEventResult _handleKeyEvent(FocusNode node, KeyEvent event) {
    if (event is! KeyDownEvent) return KeyEventResult.ignored;
    final androidKeyCode = _androidKeyCode(event.logicalKey);
    if (androidKeyCode == null) return KeyEventResult.ignored;
    widget.api
        .key(widget.session.id, androidKeyCode)
        .catchError(widget.onError);
    return KeyEventResult.handled;
  }
}

class _RemoteVideoPreview extends StatelessWidget {
  const _RemoteVideoPreview({
    required this.controller,
    required this.onFocusRequested,
    required this.onTap,
  });

  final VideoController controller;
  final VoidCallback onFocusRequested;
  final void Function(Size viewport, Offset localPosition) onTap;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final viewport = Size(constraints.maxWidth, constraints.maxHeight);
        return GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTapDown: (_) => onFocusRequested(),
          onTapUp: (details) => onTap(viewport, details.localPosition),
          child: Video(
            controller: controller,
            fit: BoxFit.contain,
            controls: null,
            wakelock: false,
          ),
        );
      },
    );
  }
}

int? _androidKeyCode(LogicalKeyboardKey key) {
  final direct = <LogicalKeyboardKey, int>{
    LogicalKeyboardKey.home: 3,
    LogicalKeyboardKey.arrowUp: 19,
    LogicalKeyboardKey.arrowDown: 20,
    LogicalKeyboardKey.arrowLeft: 21,
    LogicalKeyboardKey.arrowRight: 22,
    LogicalKeyboardKey.enter: 66,
    LogicalKeyboardKey.numpadEnter: 66,
    LogicalKeyboardKey.backspace: 67,
    LogicalKeyboardKey.tab: 61,
    LogicalKeyboardKey.space: 62,
  };
  final mapped = direct[key];
  if (mapped != null) return mapped;

  const letters = <LogicalKeyboardKey>[
    LogicalKeyboardKey.keyA,
    LogicalKeyboardKey.keyB,
    LogicalKeyboardKey.keyC,
    LogicalKeyboardKey.keyD,
    LogicalKeyboardKey.keyE,
    LogicalKeyboardKey.keyF,
    LogicalKeyboardKey.keyG,
    LogicalKeyboardKey.keyH,
    LogicalKeyboardKey.keyI,
    LogicalKeyboardKey.keyJ,
    LogicalKeyboardKey.keyK,
    LogicalKeyboardKey.keyL,
    LogicalKeyboardKey.keyM,
    LogicalKeyboardKey.keyN,
    LogicalKeyboardKey.keyO,
    LogicalKeyboardKey.keyP,
    LogicalKeyboardKey.keyQ,
    LogicalKeyboardKey.keyR,
    LogicalKeyboardKey.keyS,
    LogicalKeyboardKey.keyT,
    LogicalKeyboardKey.keyU,
    LogicalKeyboardKey.keyV,
    LogicalKeyboardKey.keyW,
    LogicalKeyboardKey.keyX,
    LogicalKeyboardKey.keyY,
    LogicalKeyboardKey.keyZ,
  ];
  final letterIndex = letters.indexOf(key);
  if (letterIndex >= 0) return 29 + letterIndex;

  const digits = <LogicalKeyboardKey>[
    LogicalKeyboardKey.digit0,
    LogicalKeyboardKey.digit1,
    LogicalKeyboardKey.digit2,
    LogicalKeyboardKey.digit3,
    LogicalKeyboardKey.digit4,
    LogicalKeyboardKey.digit5,
    LogicalKeyboardKey.digit6,
    LogicalKeyboardKey.digit7,
    LogicalKeyboardKey.digit8,
    LogicalKeyboardKey.digit9,
  ];
  final digitIndex = digits.indexOf(key);
  return digitIndex < 0 ? null : 7 + digitIndex;
}
