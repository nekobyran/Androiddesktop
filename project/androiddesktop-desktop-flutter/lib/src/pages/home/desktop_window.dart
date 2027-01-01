import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Owned by the page so navigation never leaves a floating window behind.
mixin DesktopWindows<P extends StatefulWidget> on State<P> {
  final _windows = <_WindowHost>[];

  Widget windowStack(Widget page) =>
      Stack(fit: StackFit.expand, children: [page, ..._windows]);

  Future<T?> showDesktopWindow<T>({
    required Widget Function(void Function([T?]) close) builder,
  }) {
    final result = Completer<T?>();
    late final _WindowHost window;
    void close([T? value]) {
      if (result.isCompleted) return;
      if (_windows.contains(window)) setState(() => _windows.remove(window));
      result.complete(value);
    }

    window = _WindowHost(
      key: UniqueKey(),
      close: () => close(),
      activate: () {
        if (_windows.last == window) return;
        setState(() {
          _windows.remove(window);
          _windows.add(window);
        });
      },
      child: builder(close),
    );
    setState(() => _windows.add(window));
    return result.future;
  }

  @override
  void dispose() {
    while (_windows.isNotEmpty) {
      _windows.removeLast().close();
    }
    super.dispose();
  }
}

class _WindowHost extends StatefulWidget {
  const _WindowHost({
    super.key,
    required this.activate,
    required this.close,
    required this.child,
  });
  final VoidCallback activate;
  final VoidCallback close;
  final Widget child;

  @override
  State<_WindowHost> createState() => _WindowHostState();
}

class _WindowHostState extends State<_WindowHost> {
  Offset offset = Offset.zero;
  final panel = GlobalKey();

  @override
  Widget build(BuildContext context) => SafeArea(
    child: Padding(
      padding: const EdgeInsets.all(12),
      child: CustomSingleChildLayout(
        delegate: _WindowPosition(offset),
        child: CallbackShortcuts(
          bindings: {
            const SingleActivator(LogicalKeyboardKey.escape): widget.close,
          },
          child: FocusScope(
            autofocus: true,
            child: Listener(
              onPointerDown: (_) {
                widget.activate();
                final scope = FocusScope.of(panel.currentContext!);
                if (!scope.hasFocus) scope.requestFocus();
              },
              child: Material(
                key: panel,
                elevation: 10,
                borderRadius: BorderRadius.circular(24),
                clipBehavior: Clip.antiAlias,
                color: Theme.of(context).colorScheme.surfaceContainerHigh,
                child: widget.child,
              ),
            ),
          ),
        ),
      ),
    ),
  );

  void move(DragUpdateDetails event) {
    final available = context.size!;
    final size = panel.currentContext!.size!;
    final dx =
        (available.width - 24 - size.width).clamp(0.0, available.width) / 2;
    final dy =
        (available.height - 24 - size.height).clamp(0.0, available.height) / 2;
    final next = offset + event.delta;
    setState(() {
      offset = Offset(
        next.dx.clamp(-dx, dx).toDouble(),
        next.dy.clamp(-dy, dy).toDouble(),
      );
    });
  }
}

class _WindowPosition extends SingleChildLayoutDelegate {
  const _WindowPosition(this.offset);
  final Offset offset;

  @override
  BoxConstraints getConstraintsForChild(BoxConstraints constraints) =>
      constraints.loosen();

  @override
  Offset getPositionForChild(Size size, Size childSize) {
    final x = (size.width - childSize.width).clamp(0.0, size.width);
    final y = (size.height - childSize.height).clamp(0.0, size.height);
    return Offset(
      (x / 2 + offset.dx).clamp(0, x).toDouble(),
      (y / 2 + offset.dy).clamp(0, y).toDouble(),
    );
  }

  @override
  bool shouldRelayout(_WindowPosition oldDelegate) =>
      offset != oldDelegate.offset;
}

class DesktopWindowContent extends StatelessWidget {
  const DesktopWindowContent({
    super.key,
    required this.title,
    required this.content,
    required this.actions,
    this.width = 464,
    this.bounded = false,
  });
  final Widget title;
  final Widget content;
  final List<Widget> actions;
  final double width;
  final bool bounded;

  @override
  Widget build(BuildContext context) {
    final host = context.findAncestorStateOfType<_WindowHostState>()!;
    return SizedBox(
      width: width,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          GestureDetector(
            behavior: HitTestBehavior.opaque,
            onPanUpdate: host.move,
            child: Padding(
              padding: const EdgeInsets.only(left: 20, right: 4),
              child: Row(
                children: [
                  Expanded(
                    child: DefaultTextStyle(
                      style: Theme.of(context).textTheme.titleMedium!,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      child: title,
                    ),
                  ),
                  CloseButton(onPressed: host.widget.close),
                ],
              ),
            ),
          ),
          const Divider(height: 1),
          Flexible(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(20, 16, 20, 4),
              child: bounded ? content : SingleChildScrollView(child: content),
            ),
          ),
          Padding(
            padding: const EdgeInsets.all(12),
            child: OverflowBar(
              alignment: MainAxisAlignment.end,
              spacing: 8,
              children: actions,
            ),
          ),
        ],
      ),
    );
  }
}
