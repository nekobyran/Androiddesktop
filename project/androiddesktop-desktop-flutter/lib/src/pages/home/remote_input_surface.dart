import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../shared/platform/remote_core_bridge.dart';

Offset? mapPointerToRemote({
  required Size viewport,
  required Size remote,
  required Offset localPosition,
  bool clamp = false,
  BoxFit fit = BoxFit.contain,
}) {
  if (viewport.isEmpty || remote.isEmpty) return null;
  final sizes = applyBoxFit(fit, remote, viewport);
  // Match the centered FittedBox used by Video, including the fullscreen crop.
  final source = Alignment.center.inscribe(sizes.source, Offset.zero & remote);
  final contentRect = Alignment.center.inscribe(
    sizes.destination,
    Offset.zero & viewport,
  );
  if (!clamp && !contentRect.contains(localPosition)) return null;
  final clamped = clamp
      ? Offset(
          localPosition.dx
              .clamp(contentRect.left, contentRect.right)
              .toDouble(),
          localPosition.dy
              .clamp(contentRect.top, contentRect.bottom)
              .toDouble(),
        )
      : localPosition;
  final maxX = remote.width.round() - 1;
  final maxY = remote.height.round() - 1;
  return Offset(
    (source.left +
            (clamped.dx - contentRect.left) * source.width / contentRect.width)
        .round()
        .clamp(0, maxX)
        .toDouble(),
    (source.top +
            (clamped.dy - contentRect.top) * source.height / contentRect.height)
        .round()
        .clamp(0, maxY)
        .toDouble(),
  );
}

class RemoteInputSurface extends StatefulWidget {
  const RemoteInputSurface({
    super.key,
    required this.session,
    required this.api,
    required this.child,
    required this.onError,
    this.autofocus = false,
    this.fit = BoxFit.contain,
  });

  final RemoteSessionView session;
  final RemoteDesktopApi api;
  final Widget child;
  final ValueChanged<Object> onError;
  final bool autofocus;
  final BoxFit fit;

  @override
  State<RemoteInputSurface> createState() => RemoteInputSurfaceState();
}

class RemoteInputSurfaceState extends State<RemoteInputSurface>
    with WidgetsBindingObserver {
  final FocusNode _focusNode = FocusNode(debugLabel: 'remote-input-surface');
  final Map<int, int> _pointerButtons = <int, int>{};
  late final KeyEventCallback _hardwareKeyHandler;
  bool _captured = false;
  bool _hoverInside = false;
  int _debugHardwareKeyEventCount = 0;

  Size get _remoteSize =>
      Size(widget.session.width.toDouble(), widget.session.height.toDouble());

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _focusNode.addListener(_handleFocusChange);
    _hardwareKeyHandler = _handleHardwareKey;
    HardwareKeyboard.instance.addHandler(_hardwareKeyHandler);
    if (widget.autofocus) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _focusNode.requestFocus();
      });
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _focusNode.removeListener(_handleFocusChange);
    HardwareKeyboard.instance.removeHandler(_hardwareKeyHandler);
    if (_captured || _pointerButtons.isNotEmpty) {
      _captured = false;
      _pointerButtons.clear();
      unawaited(_releaseRemoteInput());
    }
    _focusNode.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed) {
      _releaseForLifecycle();
      if (_focusNode.hasFocus) _focusNode.unfocus();
    }
  }

  Future<void> releaseInput() async {
    final shouldRelease =
        _captured || _pointerButtons.isNotEmpty || _focusNode.hasFocus;
    _captured = false;
    _pointerButtons.clear();
    _hoverInside = false;
    if (mounted) setState(() {});
    if (!shouldRelease) return;
    await _releaseRemoteInput();
  }

  void resetAfterDisconnect() {
    _captured = false;
    _pointerButtons.clear();
    _hoverInside = false;
    if (_focusNode.hasFocus) _focusNode.unfocus();
    if (mounted) setState(() {});
  }

  void requestFocus() {
    _focusNode.requestFocus();
  }

  void _releaseForLifecycle() {
    if (!_captured && _pointerButtons.isEmpty) return;
    _captured = false;
    _pointerButtons.clear();
    _hoverInside = false;
    if (mounted) setState(() {});
    unawaited(_releaseRemoteInput());
  }

  Future<void> _releaseRemoteInput() async {
    try {
      await widget.api.releaseInput(widget.session.id);
    } catch (error) {
      widget.onError(error);
    }
  }

  void _handleFocusChange() {
    if (_focusNode.hasFocus) {
      if (!_captured && mounted) setState(() => _captured = true);
      assert(() {
        debugPrint(
          'remote-input focus captured=$_captured '
          'hasFocus=${_focusNode.hasFocus}',
        );
        return true;
      }());
      return;
    }
    _releaseForLifecycle();
  }

  void _captureInput() {
    if (!_captured && mounted) setState(() => _captured = true);
    _focusNode.requestFocus();
  }

  bool _handleHardwareKey(KeyEvent event) {
    assert(() {
      _debugHardwareKeyEventCount++;
      if (_debugHardwareKeyEventCount == 1 ||
          _debugHardwareKeyEventCount % 32 == 0) {
        debugPrint(
          'remote-input hardware key events=$_debugHardwareKeyEventCount '
          'captured=$_captured hasFocus=${_focusNode.hasFocus}',
        );
      }
      return true;
    }());
    if (!_captured) return false;
    final keyboard = HardwareKeyboard.instance;
    if (keyboard.isAltPressed && keyboard.isShiftPressed) {
      unawaited(releaseInput());
      _focusNode.unfocus();
      return true;
    }
    final RemoteKeyboardPhase phase;
    if (event is KeyDownEvent) {
      phase = RemoteKeyboardPhase.down;
    } else if (event is KeyUpEvent) {
      phase = RemoteKeyboardPhase.up;
    } else if (event is KeyRepeatEvent) {
      phase = RemoteKeyboardPhase.repeat;
    } else {
      return false;
    }
    unawaited(
      widget.api
          .keyboard(
            widget.session.id,
            RemoteKeyboardIntent(
              phase: phase,
              physicalKey: event.physicalKey.usbHidUsage,
              logicalKey: event.logicalKey.keyId,
              modifiers: _modifiers(),
            ),
          )
          .catchError(widget.onError),
    );
    return true;
  }

  RemoteModifiers _modifiers() {
    final keyboard = HardwareKeyboard.instance;
    return RemoteModifiers(
      shift: keyboard.isShiftPressed,
      control: keyboard.isControlPressed,
      alt: keyboard.isAltPressed,
      meta: keyboard.isMetaPressed,
      capsLock: keyboard.lockModesEnabled.contains(KeyboardLockMode.capsLock),
      numLock: keyboard.lockModesEnabled.contains(KeyboardLockMode.numLock),
    );
  }

  void _handlePointerDown(PointerDownEvent event, Size viewport) {
    final mapped = _map(event.localPosition, viewport, clamp: false);
    if (mapped == null) return;
    _captureInput();
    final previous = _pointerButtons[event.pointer] ?? 0;
    _sendButtonChanges(
      mapped,
      previous: previous,
      current: event.buttons,
      pressedPhase: RemotePointerPhase.down,
      releasedPhase: RemotePointerPhase.up,
    );
    _rememberButtons(event.pointer, event.buttons);
  }

  void _handlePointerMove(PointerMoveEvent event, Size viewport) {
    final previous = _pointerButtons[event.pointer];
    if (previous == null) return;
    final mapped = _map(event.localPosition, viewport, clamp: true);
    if (mapped == null) return;
    _sendButtonChanges(
      mapped,
      previous: previous,
      current: event.buttons,
      pressedPhase: RemotePointerPhase.down,
      releasedPhase: RemotePointerPhase.up,
    );
    _rememberButtons(event.pointer, event.buttons);
    if (event.buttons == 0) return;
    _sendPointer(
      RemotePointerPhase.move,
      mapped,
      buttons: event.buttons,
      changedButton: 0,
    );
  }

  void _handlePointerUp(PointerUpEvent event, Size viewport) {
    final previous = _pointerButtons[event.pointer];
    if (previous == null) return;
    final mapped = _map(event.localPosition, viewport, clamp: true);
    if (mapped == null) return;
    _sendButtonChanges(
      mapped,
      previous: previous,
      current: event.buttons,
      pressedPhase: RemotePointerPhase.down,
      releasedPhase: RemotePointerPhase.up,
    );
    _rememberButtons(event.pointer, event.buttons);
  }

  void _handlePointerCancel(PointerCancelEvent event, Size viewport) {
    if (_pointerButtons.remove(event.pointer) == null) return;
    final mapped = _map(event.localPosition, viewport, clamp: true);
    if (mapped == null) return;
    _sendPointer(
      RemotePointerPhase.cancel,
      mapped,
      buttons: 0,
      changedButton: 0,
    );
  }

  void _handleHover(PointerEvent event, Size viewport) {
    if (!_captured || event.buttons != 0 || _pointerButtons.isNotEmpty) return;
    final mapped = _map(event.localPosition, viewport, clamp: false);
    if (mapped != null) {
      if (!_hoverInside) {
        _hoverInside = true;
        _sendPointer(
          RemotePointerPhase.hoverEnter,
          mapped,
          buttons: event.buttons,
          changedButton: 0,
        );
      }
      _sendPointer(
        RemotePointerPhase.hoverMove,
        mapped,
        buttons: event.buttons,
        changedButton: 0,
      );
      return;
    }
    _sendHoverExit(event.localPosition, viewport);
  }

  void _sendHoverExit(Offset localPosition, Size viewport) {
    if (!_captured || !_hoverInside) return;
    _hoverInside = false;
    final mapped = _map(localPosition, viewport, clamp: true);
    if (mapped == null) return;
    _sendPointer(
      RemotePointerPhase.hoverExit,
      mapped,
      buttons: 0,
      changedButton: 0,
    );
  }

  void _handlePointerSignal(PointerSignalEvent event, Size viewport) {
    if (!_captured) return;
    if (event is! PointerScrollEvent) return;
    final mapped = _map(event.localPosition, viewport, clamp: false);
    if (mapped == null) return;
    unawaited(
      widget.api
          .scroll(
            widget.session.id,
            RemoteScrollIntent(
              x: mapped.dx.round(),
              y: mapped.dy.round(),
              horizontal: event.scrollDelta.dx,
              vertical: event.scrollDelta.dy,
              buttons: event.buttons,
              modifiers: _modifiers(),
            ),
          )
          .catchError(widget.onError),
    );
  }

  Offset? _map(Offset localPosition, Size viewport, {required bool clamp}) {
    return mapPointerToRemote(
      viewport: viewport,
      remote: _remoteSize,
      localPosition: localPosition,
      clamp: clamp,
      fit: widget.fit,
    );
  }

  void _rememberButtons(int pointer, int buttons) {
    if (buttons == 0) {
      _pointerButtons.remove(pointer);
    } else {
      _pointerButtons[pointer] = buttons;
    }
  }

  void _sendButtonChanges(
    Offset mapped, {
    required int previous,
    required int current,
    required RemotePointerPhase pressedPhase,
    required RemotePointerPhase releasedPhase,
  }) {
    var running = previous;
    for (final bit in _buttonBits(previous & ~current)) {
      running &= ~bit;
      _sendPointer(releasedPhase, mapped, buttons: running, changedButton: bit);
    }
    for (final bit in _buttonBits(current & ~previous)) {
      running |= bit;
      _sendPointer(pressedPhase, mapped, buttons: running, changedButton: bit);
    }
  }

  static Iterable<int> _buttonBits(int buttons) sync* {
    var remaining = buttons;
    while (remaining != 0) {
      final bit = remaining & -remaining;
      yield bit;
      remaining &= ~bit;
    }
  }

  void _sendPointer(
    RemotePointerPhase phase,
    Offset mapped, {
    required int buttons,
    required int changedButton,
  }) {
    unawaited(
      widget.api
          .pointer(
            widget.session.id,
            RemotePointerIntent(
              phase: phase,
              x: mapped.dx.round(),
              y: mapped.dy.round(),
              buttons: buttons,
              changedButton: changedButton,
              modifiers: _modifiers(),
            ),
          )
          .catchError(widget.onError),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final statusText = _captured ? '正在控制 · Alt+Shift 释放' : '单击画面以控制';
    return LayoutBuilder(
      builder: (context, constraints) {
        final viewport = constraints.biggest;
        return Focus(
          focusNode: _focusNode,
          // HardwareKeyboard forwards once; captured keys stop at this boundary
          // so ancestor shortcuts cannot also handle the remote key.
          onKeyEvent: (_, _) =>
              _captured ? KeyEventResult.handled : KeyEventResult.ignored,
          child: Listener(
            behavior: HitTestBehavior.opaque,
            onPointerDown: (event) => _handlePointerDown(event, viewport),
            onPointerMove: (event) => _handlePointerMove(event, viewport),
            onPointerUp: (event) => _handlePointerUp(event, viewport),
            onPointerCancel: (event) => _handlePointerCancel(event, viewport),
            onPointerSignal: (event) => _handlePointerSignal(event, viewport),
            child: MouseRegion(
              cursor: SystemMouseCursors.basic,
              onEnter: (event) => _handleHover(event, viewport),
              onHover: (event) => _handleHover(event, viewport),
              onExit: (event) => _sendHoverExit(event.localPosition, viewport),
              child: Stack(
                fit: StackFit.expand,
                children: [
                  widget.child,
                  Positioned(
                    left: 12,
                    right: 12,
                    bottom: 12,
                    child: Align(
                      alignment: Alignment.bottomLeft,
                      child: Semantics(
                        container: true,
                        liveRegion: true,
                        excludeSemantics: true,
                        label: _captured
                            ? '远程输入已捕获。Alt+Shift 释放控制'
                            : '远程输入尚未捕获。单击画面以控制',
                        child: IgnorePointer(
                          child: DecoratedBox(
                            decoration: BoxDecoration(
                              color: scheme.inverseSurface.withValues(
                                alpha: 0.82,
                              ),
                              borderRadius: BorderRadius.circular(999),
                            ),
                            child: Padding(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 8,
                                vertical: 6,
                              ),
                              child: Text(
                                statusText,
                                style: theme.textTheme.labelSmall?.copyWith(
                                  color: scheme.onInverseSurface,
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}
