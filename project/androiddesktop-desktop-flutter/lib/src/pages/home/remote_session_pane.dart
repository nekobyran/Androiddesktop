import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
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

  @override
  void initState() {
    super.initState();
    _player = Player();
    _videoController = VideoController(_player);
    _player.open(Media(widget.session.mediaUri), play: true).catchError((
      Object error,
    ) {
      widget.onError(error);
    });
  }

  @override
  void dispose() {
    _focusNode.dispose();
    _player.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final session = widget.session;
    return Card(
      clipBehavior: Clip.antiAlias,
      margin: EdgeInsets.zero,
      child: Column(
        children: [
          SizedBox(
            height: 52,
            child: Padding(
              padding: const EdgeInsets.only(left: 16, right: 6),
              child: Row(
                children: [
                  Icon(
                    Icons.smartphone_rounded,
                    color: theme.colorScheme.primary,
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      mainAxisAlignment: MainAxisAlignment.center,
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          session.deviceName,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: theme.textTheme.titleSmall,
                        ),
                        Text(
                          '${session.width}×${session.height} · ${session.fps} FPS',
                          style: theme.textTheme.bodySmall?.copyWith(
                            color: theme.colorScheme.onSurfaceVariant,
                          ),
                        ),
                      ],
                    ),
                  ),
                  IconButton(
                    tooltip: '断开连接',
                    onPressed: () => widget.onClose(),
                    icon: const Icon(Icons.close_rounded),
                  ),
                ],
              ),
            ),
          ),
          Expanded(
            child: Focus(
              focusNode: _focusNode,
              onKeyEvent: _handleKeyEvent,
              child: LayoutBuilder(
                builder: (context, constraints) {
                  final viewport = Size(
                    constraints.maxWidth,
                    constraints.maxHeight,
                  );
                  return GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTapDown: (_) => _focusNode.requestFocus(),
                    onTapUp: (details) =>
                        _handleTap(viewport, details.localPosition),
                    child: ColoredBox(
                      color: Colors.black,
                      child: Video(
                        controller: _videoController,
                        fit: BoxFit.contain,
                        controls: null,
                        wakelock: false,
                      ),
                    ),
                  );
                },
              ),
            ),
          ),
        ],
      ),
    );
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
