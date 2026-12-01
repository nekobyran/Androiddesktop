import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_design/flutter_design.dart' as design;

import 'pages/home/home_page.dart';
import 'pages/home/android_app_window.dart';
import 'shared/platform/android_app_launcher.dart';
import 'shared/platform/remote_core_bridge.dart';
import 'shared/platform/windows_fullscreen_adapter.dart';
import 'shared/startup_splash.dart';
import 'shared/window_resize_blur.dart';

class App extends StatefulWidget {
  const App({
    super.key,
    this.remoteApi,
    this.fullscreenController,
    this.appLaunch,
  });

  final RemoteDesktopApi? remoteApi;
  final RemoteFullscreenController? fullscreenController;
  final AndroidAppLaunch? appLaunch;

  @override
  State<App> createState() => _AppState();
}

class _AppState extends State<App> with SingleTickerProviderStateMixin {
  static const _title = 'Androiddesktop Remote';
  static const _seedColor = Color(0xFF6750A4);
  final GlobalKey<NavigatorState> _navigatorKey = GlobalKey<NavigatorState>();
  late final design.MethodChannelAppWindowsBackdropPlatform _backdropPlatform;
  late final design.AppWindowsBackdropController _backdrop;
  late final RemoteFullscreenController _fullscreen;
  late final bool _ownsFullscreenController;

  @override
  void initState() {
    super.initState();
    _ownsFullscreenController = widget.fullscreenController == null;
    _fullscreen = widget.fullscreenController ?? RemoteFullscreenController();
    _backdropPlatform = design.MethodChannelAppWindowsBackdropPlatform();
    _backdrop = design.AppWindowsBackdropController(
      vsync: this,
      platform: _backdropPlatform,
    );
    unawaited(_backdrop.initialize());
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    unawaited(
      _backdrop.setDark(
        MediaQuery.platformBrightnessOf(context) == Brightness.dark,
      ),
    );
    _backdrop.setReducedMotion(MediaQuery.disableAnimationsOf(context));
  }

  @override
  void dispose() {
    _backdrop.dispose();
    if (_ownsFullscreenController) _fullscreen.dispose();
    unawaited(_backdropPlatform.dispose());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final translucentWindow =
        !kIsWeb && defaultTargetPlatform == TargetPlatform.windows;
    return MaterialApp(
      navigatorKey: _navigatorKey,
      title: _title,
      debugShowCheckedModeBanner: false,
      themeMode: ThemeMode.system,
      theme: design.AppTheme.create(
        seedColor: _seedColor,
        brightness: Brightness.light,
        transparentWindow: translucentWindow,
        windowsFontFallback:
            !kIsWeb && defaultTargetPlatform == TargetPlatform.windows,
      ),
      darkTheme: design.AppTheme.create(
        seedColor: _seedColor,
        brightness: Brightness.dark,
        transparentWindow: translucentWindow,
        windowsFontFallback:
            !kIsWeb && defaultTargetPlatform == TargetPlatform.windows,
      ),
      builder: (context, child) => StartupSplashHost(
        title: _title,
        icon: Icons.apps_rounded,
        child: WindowResizeBlurHost(
          child: RemoteFullscreenScope(
            controller: _fullscreen,
            child: ValueListenableBuilder<bool>(
              valueListenable: _fullscreen,
              builder: (context, fullscreen, _) => ListenableBuilder(
                listenable: _backdrop,
                builder: (context, _) {
                  final navigator = child ?? const SizedBox.shrink();
                  if (fullscreen) {
                    return _AppKeyboardHost(
                      navigatorKey: _navigatorKey,
                      child: ColoredBox(color: Colors.black, child: navigator),
                    );
                  }
                  return design.AppWindowsShell(
                    navigatorKey: _navigatorKey,
                    title: _title,
                    closeTopTransientLayer: () => false,
                    nativeMaterialVisible: _backdrop.nativeActive,
                    materialAnimation: _backdrop.progress,
                    child: navigator,
                  );
                },
              ),
            ),
          ),
        ),
      ),
      home: widget.appLaunch == null
          ? HomePage(remoteApi: widget.remoteApi)
          : AndroidAppWindow(
              launch: widget.appLaunch!,
              api: widget.remoteApi ?? const RemoteCoreBridge(),
            ),
    );
  }
}

/// Keeps Escape routing available while the desktop chrome is hidden.
class _AppKeyboardHost extends StatelessWidget {
  const _AppKeyboardHost({required this.navigatorKey, required this.child});

  final GlobalKey<NavigatorState> navigatorKey;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final escapeDispatcher = design.AppEscapeDispatcher(
      navigatorKey: navigatorKey,
      closeTopTransientLayer: () => false,
    );
    return CallbackShortcuts(
      bindings: {
        const SingleActivator(LogicalKeyboardKey.escape):
            escapeDispatcher.dispatch,
      },
      child: Focus(child: child),
    );
  }
}
