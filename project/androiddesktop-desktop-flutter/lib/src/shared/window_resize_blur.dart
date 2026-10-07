import 'dart:ui' as ui;

import 'package:flutter/material.dart';

import '../theme/app_ui_tokens.dart';
import 'platform/window_resize_platform.dart';

/// Frosts the window while the user drags a native window border.
///
/// The runner keeps resizing the Flutter view through the drag, so the window
/// content would otherwise show every intermediate layout. One blurred, dimmed
/// picture is what the user sees instead, and the real content sharpens once
/// the border drag ends.
class WindowResizeBlurHost extends StatefulWidget {
  const WindowResizeBlurHost({super.key, required this.child, this.bridge});

  final Widget child;

  /// Test seam. Production code uses the platform default bridge.
  final WindowResizeBridge? bridge;

  @override
  State<WindowResizeBlurHost> createState() => _WindowResizeBlurHostState();
}

class _WindowResizeBlurHostState extends State<WindowResizeBlurHost>
    with SingleTickerProviderStateMixin {
  late final WindowResizeBridge _bridge = widget.bridge ?? WindowResizeBridge();
  late final AnimationController _fade = AnimationController(
    vsync: this,
    duration: AppUiTokens.windowResizeBlurFadeIn,
    reverseDuration: AppUiTokens.windowResizeBlurFadeOut,
  );

  @override
  void initState() {
    super.initState();
    _bridge.attach();
    _bridge.resizing.addListener(_handleResizeChanged);
  }

  @override
  void dispose() {
    _bridge.resizing.removeListener(_handleResizeChanged);
    _bridge.detach();
    _fade.dispose();
    super.dispose();
  }

  void _handleResizeChanged() {
    if (!mounted) return;
    if (_bridge.resizing.value) {
      _fade.forward();
    } else {
      _fade.reverse();
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!_bridge.isSupported) return widget.child;

    final scheme = Theme.of(context).colorScheme;
    return AnimatedBuilder(
      animation: _fade,
      child: widget.child,
      builder: (context, child) {
        final progress = Curves.easeOut.transform(_fade.value);
        if (progress <= 0.001) return child!;
        return IgnorePointer(
          child: Stack(
            fit: StackFit.expand,
            children: [
              ImageFiltered(
                imageFilter: ui.ImageFilter.blur(
                  sigmaX: AppUiTokens.windowResizeBlurSigma * progress,
                  sigmaY: AppUiTokens.windowResizeBlurSigma * progress,
                  tileMode: TileMode.clamp,
                ),
                child: child,
              ),
              ColoredBox(
                color: scheme.surface.withValues(
                  alpha: AppUiTokens.windowResizeScrimOpacity * progress,
                ),
              ),
            ],
          ),
        );
      },
    );
  }
}
