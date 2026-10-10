import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_design/flutter_design.dart' as design;

import 'pages/home/home_page.dart';
import 'shared/platform/remote_core_bridge.dart';
import 'shared/startup_splash.dart';
import 'shared/window_resize_blur.dart';

class App extends StatefulWidget {
  const App({super.key, this.remoteApi});

  final RemoteDesktopApi? remoteApi;

  @override
  State<App> createState() => _AppState();
}

class _AppState extends State<App> with SingleTickerProviderStateMixin {
  static const _title = 'Androiddesktop Remote';
  static const _seedColor = Color(0xFF6750A4);
  final GlobalKey<NavigatorState> _navigatorKey = GlobalKey<NavigatorState>();
  late final design.MethodChannelAppWindowsBackdropPlatform _backdropPlatform;
  late final design.AppWindowsBackdropController _backdrop;

  @override
  void initState() {
    super.initState();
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
          child: ListenableBuilder(
            listenable: _backdrop,
            builder: (context, _) => design.AppWindowsShell(
              navigatorKey: _navigatorKey,
              title: _title,
              closeTopTransientLayer: () => false,
              nativeMaterialVisible: _backdrop.nativeActive,
              materialAnimation: _backdrop.progress,
              child: child ?? const SizedBox.shrink(),
            ),
          ),
        ),
      ),
      home: HomePage(remoteApi: widget.remoteApi),
    );
  }
}
