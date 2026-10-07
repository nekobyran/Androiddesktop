import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../theme/app_ui_tokens.dart';

/// Boot surface for the desktop window.
///
/// The native runner gives the window an Acrylic / Gaussian blurred backdrop and
/// deliberately paints nothing of its own, so this widget is what the user sees
/// from the first frame: the blurred desktop with the app mark breathing in the
/// center. Once the entrance animation is done the mark fades out and the real
/// application underneath takes over.
class StartupSplashHost extends StatefulWidget {
  const StartupSplashHost({
    super.key,
    required this.child,
    required this.title,
    required this.icon,
    this.duration = AppUiTokens.startupSplashDuration,
  });

  final Widget child;
  final String title;
  final IconData icon;
  final Duration duration;

  @override
  State<StartupSplashHost> createState() => _StartupSplashHostState();
}

class _StartupSplashHostState extends State<StartupSplashHost>
    with SingleTickerProviderStateMixin {
  late final AnimationController _controller;
  bool _dismissed = false;

  @override
  void initState() {
    super.initState();
    _controller = AnimationController(vsync: this, duration: widget.duration)
      ..addStatusListener(_handleStatus)
      ..forward();
  }

  @override
  void dispose() {
    _controller.removeStatusListener(_handleStatus);
    _controller.dispose();
    super.dispose();
  }

  void _handleStatus(AnimationStatus status) {
    if (status != AnimationStatus.completed || !mounted) return;
    setState(() => _dismissed = true);
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _controller,
      builder: (context, _) {
        final progress = _controller.value;
        // The application only becomes visible while the splash fades away, so
        // the boot surface really is the naked Acrylic backdrop instead of the
        // application bleeding through the mark.
        final reveal = _dismissed
            ? 1.0
            : const Interval(
                0.78,
                1,
                curve: Curves.easeOut,
              ).transform(progress);
        return Stack(
          fit: StackFit.expand,
          children: [
            // Opacity(0) skips painting entirely, so the boot surface really is
            // the naked Acrylic backdrop instead of the application bleeding
            // through the mark. The subtree stays onstage for finders.
            Opacity(opacity: reveal, child: widget.child),
            if (!_dismissed)
              Positioned.fill(
                // The splash owns the whole window while it is up: clicks must
                // not reach the application that is still hidden behind it.
                child: AbsorbPointer(
                  child: StartupSplash(
                    title: widget.title,
                    icon: widget.icon,
                    progress: progress,
                  ),
                ),
              ),
          ],
        );
      },
    );
  }
}

/// The splash itself, driven by a 0..1 [progress] so it can be rebuilt from any
/// animation source.
@visibleForTesting
class StartupSplash extends StatelessWidget {
  const StartupSplash({
    super.key,
    required this.title,
    required this.icon,
    required this.progress,
  });

  final String title;
  final IconData icon;
  final double progress;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final entrance = Curves.easeOutCubic.transform(
      const Interval(0, 0.30, curve: Curves.easeOutCubic).transform(progress),
    );
    final hold = const Interval(0.22, 0.80).transform(progress);
    final exit = Curves.easeInCubic.transform(
      const Interval(0.82, 1).transform(progress),
    );
    final breath = 1 + 0.035 * math.sin(hold * math.pi * 2);
    final opacity = (1 - exit).clamp(0.0, 1.0);

    return Opacity(
      opacity: opacity,
      child: DecoratedBox(
        decoration: BoxDecoration(
          gradient: RadialGradient(
            radius: 0.85,
            colors: [
              scheme.surface.withValues(alpha: 0.30),
              scheme.surface.withValues(alpha: 0.08),
            ],
          ),
        ),
        child: Center(
          child: Semantics(
            container: true,
            label: '$title 正在启动',
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                SizedBox(
                  width: AppUiTokens.startupSplashRingSize,
                  height: AppUiTokens.startupSplashRingSize,
                  child: Stack(
                    alignment: Alignment.center,
                    children: [
                      CustomPaint(
                        size: const Size.square(
                          AppUiTokens.startupSplashRingSize,
                        ),
                        painter: _SplashRingPainter(
                          progress: entrance,
                          sweep: hold,
                          color: scheme.primary,
                          trackColor: scheme.primary.withValues(alpha: 0.14),
                        ),
                      ),
                      Transform.scale(
                        scale: (0.78 + 0.22 * entrance) * breath,
                        child: _SplashMark(icon: icon, scheme: scheme),
                      ),
                    ],
                  ),
                ),
                const SizedBox(height: 30),
                Text(
                  title,
                  textAlign: TextAlign.center,
                  style: theme.textTheme.titleMedium?.copyWith(
                    color: scheme.onSurface,
                    fontWeight: FontWeight.w600,
                  ),
                ),
                const SizedBox(height: 8),
                Text(
                  '正在准备窗口…',
                  textAlign: TextAlign.center,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: scheme.onSurfaceVariant,
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _SplashMark extends StatelessWidget {
  const _SplashMark({required this.icon, required this.scheme});

  final IconData icon;
  final ColorScheme scheme;

  @override
  Widget build(BuildContext context) {
    const size = AppUiTokens.startupSplashMarkSize;
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(size * 0.28),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [scheme.primary, scheme.tertiary],
        ),
        boxShadow: [
          BoxShadow(
            color: scheme.primary.withValues(alpha: 0.42),
            blurRadius: 34,
            spreadRadius: 2,
          ),
        ],
      ),
      child: Icon(icon, size: size * 0.46, color: scheme.onPrimary),
    );
  }
}

class _SplashRingPainter extends CustomPainter {
  const _SplashRingPainter({
    required this.progress,
    required this.sweep,
    required this.color,
    required this.trackColor,
  });

  final double progress;
  final double sweep;
  final Color color;
  final Color trackColor;

  @override
  void paint(Canvas canvas, Size size) {
    final center = size.center(Offset.zero);
    final radius = size.shortestSide / 2 - 3;
    final stroke = 2.5;

    canvas.drawCircle(
      center,
      radius,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = stroke
        ..color = trackColor,
    );

    const fullSweep = math.pi * 1.55;
    final arcRect = Rect.fromCircle(center: center, radius: radius);
    canvas.save();
    canvas.translate(center.dx, center.dy);
    canvas.rotate(-math.pi / 2 + progress * math.pi * 1.5);
    canvas.translate(-center.dx, -center.dy);
    canvas.drawArc(
      arcRect,
      0,
      fullSweep *
          (0.35 + 0.65 * progress) *
          (0.9 + 0.1 * math.sin(sweep * math.pi * 2)),
      false,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = stroke
        ..strokeCap = StrokeCap.round
        ..shader = SweepGradient(
          startAngle: 0,
          endAngle: math.pi * 2,
          colors: [color.withValues(alpha: 0), color],
        ).createShader(arcRect),
    );
    canvas.restore();
  }

  @override
  bool shouldRepaint(_SplashRingPainter oldDelegate) =>
      oldDelegate.progress != progress ||
      oldDelegate.sweep != sweep ||
      oldDelegate.color != color ||
      oldDelegate.trackColor != trackColor;
}
