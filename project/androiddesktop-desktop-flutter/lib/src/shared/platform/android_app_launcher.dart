import 'dart:io';

import 'package:flutter/services.dart';

import 'remote_core_bridge.dart';

final class AndroidAppLaunch {
  const AndroidAppLaunch(
    this.deviceId,
    this.package,
    this.user, {
    this.usbSerial,
  });
  final String deviceId;
  final String package;
  final int user;
  final String? usbSerial;

  List<String> get arguments => [
    '--android-app',
    deviceId,
    package,
    '$user',
    if (usbSerial != null) ...['--usb', usbSerial!],
  ];

  static AndroidAppLaunch? parse(List<String> args) {
    if (args.length < 4 || args[0] != '--android-app') return null;
    final user = int.tryParse(args[3]);
    if (user == null) return null;
    return AndroidAppLaunch(
      args[1],
      args[2],
      user,
      usbSerial: args.length >= 6 && args[4] == '--usb' ? args[5] : null,
    );
  }
}

final class AndroidAppLauncher {
  const AndroidAppLauncher();

  static const MethodChannel _windowsShortcutChannel = MethodChannel(
    'app/windows_shortcut',
  );

  Future<void> open(AndroidAppLaunch launch) async {
    final bundle = Platform.isMacOS
        ? _macAppBundle(Platform.resolvedExecutable)
        : null;
    if (bundle != null) {
      // LaunchServices starts a separate instance that receives the real
      // command line and comes to the front as a normal app window.
      await Process.run('/usr/bin/open', [
        '-n',
        '-a',
        bundle,
        '--args',
        ...launch.arguments,
      ]);
      return;
    }
    await Process.start(
      Platform.resolvedExecutable,
      launch.arguments,
      mode: ProcessStartMode.detached,
    );
  }

  static String? _macAppBundle(String executable) {
    final bundle = File(executable).parent.parent.parent;
    return bundle.path.endsWith('.app') ? bundle.path : null;
  }

  /// Creates the desktop entry and returns the real file path the system
  /// reported back, so callers never show a success that did not happen.
  Future<String> createShortcut(
    AndroidAppLaunch launch,
    RemoteAndroidApp app, {
    String? directory,
  }) async {
    final name = app.label.replaceAll(RegExp(r'[\\/:*?"<>|\r\n]'), '_');
    final executable = Platform.resolvedExecutable;
    if (Platform.isWindows) {
      String quote(String value) =>
          '"${value.replaceAllMapped(RegExp(r'(\\*)"'), (m) => '${m[1]}${m[1]}\\"').replaceAllMapped(RegExp(r'(\\+)$'), (m) => '${m[1]}${m[1]}')}"';
      final created = await _windowsShortcutChannel
          .invokeMapMethod<String, Object?>('createShortcut', {
            'target': executable,
            'arguments': launch.arguments.map(quote).join(' '),
            'name': name,
            'directory': directory ?? '',
          });
      final path = created?['path'];
      if (path is! String || path.isEmpty) {
        throw const RemoteCoreException('创建桌面快捷方式失败：系统未返回路径');
      }
      return path;
    }
    final home = Platform.environment['HOME']!;
    final desktop = Directory('$home${Platform.pathSeparator}Desktop');
    if (Platform.isLinux) {
      String quote(String value) =>
          '"${value.replaceAll('\\', '\\\\').replaceAll('"', '\\"').replaceAll('`', '\\`').replaceAll(r'$', r'\$').replaceAll('%', '%%')}"';
      final file = File('${desktop.path}/$name.desktop');
      await file.writeAsString(
        '[Desktop Entry]\nType=Application\nName=${name.replaceAll('\\', '\\\\')}\nExec=${[executable, ...launch.arguments].map(quote).join(' ')}\nTerminal=false\n',
      );
      await Process.run('chmod', ['+x', file.path]);
      if (!await file.exists()) {
        throw const RemoteCoreException('创建桌面快捷方式失败：未能写入桌面文件');
      }
      return file.path;
    }
    if (Platform.isMacOS) {
      String quote(String value) => "'${value.replaceAll("'", "'\\''")}'";
      // Launch through LaunchServices as a fresh app instance so repeated
      // shortcuts stay independent processes; `--args` carries the real
      // command line to `NSProcessInfo.arguments`, which MainFlutterWindow
      // forwards to the Dart entrypoint.
      final bundle = _macAppBundle(executable);
      final command = bundle != null
          ? <String>[
              '/usr/bin/open',
              '-n',
              '-a',
              bundle,
              '--args',
              ...launch.arguments,
            ]
          : <String>[executable, ...launch.arguments];
      final file = File('${desktop.path}/$name.command');
      await file.writeAsString(
        '#!/bin/sh\nexec ${command.map(quote).join(' ')}\n',
      );
      await Process.run('chmod', ['+x', file.path]);
      if (!await file.exists()) {
        throw const RemoteCoreException('创建桌面快捷方式失败：未能写入桌面文件');
      }
      return file.path;
    }
    throw const RemoteCoreException('当前系统不支持创建桌面快捷方式');
  }

  /// Asks Windows for a writable folder when the real Desktop is protected.
  Future<String?> pickShortcutDirectory() async {
    if (!Platform.isWindows) return null;
    return _windowsShortcutChannel.invokeMethod<String>(
      'pickShortcutDirectory',
    );
  }
}
