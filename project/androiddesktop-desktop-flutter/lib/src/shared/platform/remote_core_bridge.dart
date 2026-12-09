import 'dart:async';
import 'dart:convert';
import 'dart:ffi';
import 'dart:io';
import 'dart:isolate';

import 'package:ffi/ffi.dart';

final class RemoteDeviceView {
  const RemoteDeviceView({
    required this.id,
    required this.name,
    required this.host,
    required this.port,
    required this.transport,
    required this.paired,
  });

  final String id;
  final String name;
  final String host;
  final int port;
  final String transport;
  final bool paired;
}

final class RemoteUsbDeviceView {
  const RemoteUsbDeviceView({
    required this.serial,
    required this.name,
    required this.state,
  });
  final String serial;
  final String name;
  final String state;
}

enum RemoteDisplayMode { mirror, extend, app }

final class RemoteAndroidApp {
  const RemoteAndroidApp({
    required this.package,
    required this.user,
    required this.label,
  });
  final String package;
  final int user;
  final String label;
}

final class HostWindowView {
  const HostWindowView({
    required this.id,
    required this.title,
    required this.width,
    required this.height,
  });
  final int id;
  final String title;
  final int width;
  final int height;
}

final class HostShareView {
  const HostShareView({
    required this.shareId,
    required this.deviceId,
    required this.windowId,
    required this.running,
    this.error,
  });
  final String shareId;
  final String deviceId;
  final int windowId;
  final bool running;
  final String? error;
}

abstract interface class RemoteAppApi {
  Future<List<RemoteAndroidApp>> listAndroidApps(String deviceId);
  Future<RemoteSessionView> openAndroidApp(
    String deviceId,
    String package,
    int user,
    int width,
    int height,
  );
  Future<RemoteSessionView> resizeAndroidApp(
    String sessionId,
    int width,
    int height,
  );
  Future<List<HostWindowView>> listHostWindows();
  Future<HostShareView> startHostWindow(String deviceId, int windowId);
  Future<void> stopHostWindow(String shareId);
  Future<List<HostShareView>> hostWindowStatus();
}

final class RemoteSessionOptions {
  /// Zero width, height or fps asks the device for its own display size and
  /// refresh rate, so the mirror is encoded at the source resolution instead
  /// of a fixed 1080p canvas.
  const RemoteSessionOptions({
    this.displayMode = RemoteDisplayMode.mirror,
    this.width = 0,
    this.height = 0,
    this.fps = 0,
  });
  final RemoteDisplayMode displayMode;
  final int width;
  final int height;
  final int fps;

  bool get nativeResolution => width <= 0 || height <= 0;
  bool get nativeFrameRate => fps <= 0;
}

abstract interface class RemoteUsbApi {
  Future<List<RemoteUsbDeviceView>> listUsbDevices();
  Future<RemoteDeviceView> connectUsb(String serial);
  Future<void> disconnectUsb(String deviceId);
}

abstract interface class RemoteSessionOptionsApi {
  Future<RemoteSessionView> openSessionWithOptions(
    String deviceId,
    RemoteSessionOptions options,
  );
}

final class RemoteSessionView {
  const RemoteSessionView({
    required this.id,
    required this.deviceId,
    required this.deviceName,
    required this.displayId,
    required this.width,
    required this.height,
    required this.fps,
    required this.mediaUri,
    this.displayMode = RemoteDisplayMode.mirror,
  });

  final String id;
  final String deviceId;
  final String deviceName;
  final int displayId;
  final int width;
  final int height;
  final int fps;
  final String mediaUri;
  final RemoteDisplayMode displayMode;
}

final class RemoteModifiers {
  const RemoteModifiers({
    this.shift = false,
    this.control = false,
    this.alt = false,
    this.meta = false,
    this.capsLock = false,
    this.numLock = false,
  });

  final bool shift;
  final bool control;
  final bool alt;
  final bool meta;
  final bool capsLock;
  final bool numLock;

  Map<String, Object> toJson() => <String, Object>{
    'shift': shift,
    'control': control,
    'alt': alt,
    'meta': meta,
    'capsLock': capsLock,
    'numLock': numLock,
  };
}

enum RemotePointerPhase {
  down,
  up,
  move,
  cancel,
  hoverEnter,
  hoverMove,
  hoverExit,
}

final class RemotePointerIntent {
  const RemotePointerIntent({
    required this.phase,
    required this.x,
    required this.y,
    required this.buttons,
    required this.changedButton,
    required this.modifiers,
  });

  final RemotePointerPhase phase;
  final int x;
  final int y;
  final int buttons;
  final int changedButton;
  final RemoteModifiers modifiers;

  Map<String, Object> toJson() => <String, Object>{
    'phase': phase.name,
    'x': x,
    'y': y,
    'buttons': buttons,
    'changedButton': changedButton,
    'modifiers': modifiers.toJson(),
  };
}

final class RemoteScrollIntent {
  const RemoteScrollIntent({
    required this.x,
    required this.y,
    required this.horizontal,
    required this.vertical,
    required this.buttons,
    required this.modifiers,
  });

  final int x;
  final int y;
  final double horizontal;
  final double vertical;
  final int buttons;
  final RemoteModifiers modifiers;

  Map<String, Object> toJson() => <String, Object>{
    'x': x,
    'y': y,
    'horizontal': horizontal,
    'vertical': vertical,
    'buttons': buttons,
    'modifiers': modifiers.toJson(),
  };
}

enum RemoteKeyboardPhase { down, up, repeat }

final class RemoteKeyboardIntent {
  const RemoteKeyboardIntent({
    required this.phase,
    required this.physicalKey,
    required this.logicalKey,
    required this.modifiers,
  });

  final RemoteKeyboardPhase phase;
  final int physicalKey;
  final int logicalKey;
  final RemoteModifiers modifiers;

  Map<String, Object> toJson() => <String, Object>{
    'phase': phase.name,
    'physicalKey': physicalKey,
    'logicalKey': logicalKey,
    'modifiers': modifiers.toJson(),
  };
}

abstract interface class RemoteDesktopApi {
  Stream<List<RemoteDeviceView>> watchDevices();

  Future<RemoteDeviceView> probeEndpoint(String endpoint);

  Future<RemoteDeviceView> pair(String deviceId, String code);

  Future<RemoteSessionView> openSession(String deviceId);

  Future<void> pointer(String sessionId, RemotePointerIntent intent);

  Future<void> scroll(String sessionId, RemoteScrollIntent intent);

  Future<void> keyboard(String sessionId, RemoteKeyboardIntent intent);

  Future<void> releaseInput(String sessionId);

  Stream<RemoteCoreException> watchInputErrors(String sessionId);

  Future<void> closeSession(String sessionId);
}

final class RemoteCoreBridge
    implements
        RemoteDesktopApi,
        RemoteUsbApi,
        RemoteSessionOptionsApi,
        RemoteAppApi {
  const RemoteCoreBridge();

  @override
  Stream<List<RemoteDeviceView>> watchDevices() async* {
    while (true) {
      try {
        yield await _discover();
      } on RemoteCoreException catch (error, stackTrace) {
        yield* Stream<List<RemoteDeviceView>>.error(error, stackTrace);
      }
      await Future<void>.delayed(const Duration(milliseconds: 900));
    }
  }

  Future<List<RemoteDeviceView>> _discover() async {
    final response = await _invoke(<String, Object>{
      'op': 'discover',
      'timeoutMs': 1100,
    });
    final rawDevices = response['devices'];
    if (rawDevices is! List) {
      throw const RemoteCoreException(
        'Rust core returned an invalid device list.',
      );
    }
    return rawDevices
        .map((raw) {
          if (raw is! Map) {
            throw const RemoteCoreException(
              'Rust core returned an invalid device snapshot.',
            );
          }
          final map = Map<String, Object?>.from(raw);
          return RemoteDeviceView(
            id: _stringField(map, 'id'),
            name: _stringField(map, 'name'),
            host: _stringField(map, 'host'),
            port: _intField(map, 'port'),
            transport: _stringField(map, 'transport'),
            paired: _boolField(map, 'paired'),
          );
        })
        .toList(growable: false);
  }

  @override
  Future<RemoteDeviceView> probeEndpoint(String endpoint) async {
    final response = await _invoke(<String, Object>{
      'op': 'probeEndpoint',
      'endpoint': endpoint,
    });
    final rawDevice = response['device'];
    if (rawDevice is! Map) {
      throw const RemoteCoreException(
        'Rust core returned an invalid direct device snapshot.',
      );
    }
    final map = Map<String, Object?>.from(rawDevice);
    return RemoteDeviceView(
      id: _stringField(map, 'id'),
      name: _stringField(map, 'name'),
      host: _stringField(map, 'host'),
      port: _intField(map, 'port'),
      transport: _stringField(map, 'transport'),
      paired: _boolField(map, 'paired'),
    );
  }

  @override
  Future<RemoteDeviceView> pair(String deviceId, String code) async {
    final response = await _invoke(<String, Object>{
      'op': 'pair',
      'deviceId': deviceId,
      'code': code,
    });
    final rawDevice = response['device'];
    if (rawDevice is! Map) {
      throw const RemoteCoreException(
        'Rust core returned an invalid paired device snapshot.',
      );
    }
    final map = Map<String, Object?>.from(rawDevice);
    return RemoteDeviceView(
      id: _stringField(map, 'id'),
      name: _stringField(map, 'name'),
      host: _stringField(map, 'host'),
      port: _intField(map, 'port'),
      transport: _stringField(map, 'transport'),
      paired: _boolField(map, 'paired'),
    );
  }

  @override
  Future<List<RemoteUsbDeviceView>> listUsbDevices() async {
    final response = await _invoke(<String, Object>{'op': 'listUsbDevices'});
    final devices = response['devices'];
    if (devices is! List) {
      throw const RemoteCoreException(
        'Rust core returned an invalid USB device list.',
      );
    }
    return devices
        .map((raw) {
          final map = Map<String, Object?>.from(raw as Map);
          return RemoteUsbDeviceView(
            serial: _stringField(map, 'serial'),
            name: _stringField(map, 'name'),
            state: _stringField(map, 'state'),
          );
        })
        .toList(growable: false);
  }

  @override
  Future<RemoteDeviceView> connectUsb(String serial) async {
    final response = await _invoke(<String, Object>{
      'op': 'connectUsb',
      'serial': serial,
    });
    final raw = response['device'];
    if (raw is! Map) {
      throw const RemoteCoreException(
        'Rust core returned an invalid USB device snapshot.',
      );
    }
    final map = Map<String, Object?>.from(raw);
    return RemoteDeviceView(
      id: _stringField(map, 'id'),
      name: _stringField(map, 'name'),
      host: _stringField(map, 'host'),
      port: _intField(map, 'port'),
      transport: _stringField(map, 'transport'),
      paired: _boolField(map, 'paired'),
    );
  }

  @override
  Future<void> disconnectUsb(String deviceId) async {
    await _invoke(<String, Object>{
      'op': 'disconnectUsb',
      'deviceId': deviceId,
    });
  }

  @override
  Future<RemoteSessionView> openSession(String deviceId) =>
      openSessionWithOptions(deviceId, const RemoteSessionOptions());

  @override
  Future<RemoteSessionView> openSessionWithOptions(
    String deviceId,
    RemoteSessionOptions options,
  ) async {
    final response = await _invoke(<String, Object>{
      'op': 'openSession',
      'deviceId': deviceId,
      'displayMode': options.displayMode.name,
      'width': options.width,
      'height': options.height,
      'fps': options.fps,
    });
    return _session(response['session']);
  }

  static RemoteSessionView _session(Object? rawSession) {
    if (rawSession is! Map) {
      throw const RemoteCoreException(
        'Rust core returned an invalid session snapshot.',
      );
    }
    final map = Map<String, Object?>.from(rawSession);
    return RemoteSessionView(
      id: _stringField(map, 'id'),
      deviceId: _stringField(map, 'deviceId'),
      deviceName: _stringField(map, 'deviceName'),
      displayId: _intField(map, 'displayId'),
      width: _intField(map, 'width'),
      height: _intField(map, 'height'),
      fps: _intField(map, 'fps'),
      mediaUri: _stringField(map, 'mediaUri'),
      displayMode: switch (map['displayMode']) {
        'extend' => RemoteDisplayMode.extend,
        'app' => RemoteDisplayMode.app,
        _ => RemoteDisplayMode.mirror,
      },
    );
  }

  @override
  Future<List<RemoteAndroidApp>> listAndroidApps(String deviceId) async {
    final response = await _invoke({
      'op': 'android_app_list',
      'deviceId': deviceId,
    });
    return (response['apps'] as List).map((raw) {
      final map = Map<String, Object?>.from(raw as Map);
      return RemoteAndroidApp(
        package: _stringField(map, 'package'),
        user: _intField(map, 'user'),
        label: _stringField(map, 'label'),
      );
    }).toList();
  }

  @override
  Future<RemoteSessionView> openAndroidApp(
    String deviceId,
    String package,
    int user,
    int width,
    int height,
  ) async {
    final response = await _invoke({
      'op': 'android_app_open',
      'deviceId': deviceId,
      'package': package,
      'user': user,
      'width': width,
      'height': height,
      'fps': 60,
    });
    return _session(response['session']);
  }

  @override
  Future<RemoteSessionView> resizeAndroidApp(
    String sessionId,
    int width,
    int height,
  ) async {
    final response = await _invoke({
      'op': 'android_app_resize',
      'sessionId': sessionId,
      'width': width,
      'height': height,
    });
    return _session(response['session']);
  }

  @override
  Future<List<HostWindowView>> listHostWindows() async {
    final response = await _invoke({'op': 'host_window_list'});
    return (response['windows'] as List).map((raw) {
      final map = Map<String, Object?>.from(raw as Map);
      return HostWindowView(
        id: _intField(map, 'id'),
        title: _stringField(map, 'title'),
        width: _intField(map, 'width'),
        height: _intField(map, 'height'),
      );
    }).toList();
  }

  static HostShareView _share(Object? raw) {
    final map = Map<String, Object?>.from(raw as Map);
    return HostShareView(
      shareId: _stringField(map, 'share_id'),
      deviceId: _stringField(map, 'device_id'),
      windowId: _intField(map, 'window_id'),
      running: _boolField(map, 'running'),
      error: switch (map['error']) {
        final String value when value.isNotEmpty => value,
        null || '' => null,
        _ => throw const RemoteCoreException(
          'Rust core field error is invalid.',
        ),
      },
    );
  }

  @override
  Future<HostShareView> startHostWindow(String deviceId, int windowId) async {
    final response = await _invoke({
      'op': 'host_window_start',
      'deviceId': deviceId,
      'windowId': windowId,
    });
    return _share(response['status']);
  }

  @override
  Future<void> stopHostWindow(String shareId) async {
    await _invoke({'op': 'host_window_stop', 'shareId': shareId});
  }

  @override
  Future<List<HostShareView>> hostWindowStatus() async {
    final response = await _invoke({'op': 'host_window_status'});
    return (response['shares'] as List).map(_share).toList();
  }

  @override
  Future<void> pointer(String sessionId, RemotePointerIntent intent) async {
    _invokeRemoteCoreRequestSync(<String, Object>{
      'op': 'pointer',
      'sessionId': sessionId,
      'event': intent.toJson(),
    });
  }

  @override
  Future<void> scroll(String sessionId, RemoteScrollIntent intent) async {
    _invokeRemoteCoreRequestSync(<String, Object>{
      'op': 'scroll',
      'sessionId': sessionId,
      'event': intent.toJson(),
    });
  }

  @override
  Future<void> keyboard(String sessionId, RemoteKeyboardIntent intent) async {
    _invokeRemoteCoreRequestSync(<String, Object>{
      'op': 'keyboard',
      'sessionId': sessionId,
      'event': intent.toJson(),
    });
  }

  @override
  Future<void> releaseInput(String sessionId) async {
    final response = _invokeRemoteCoreRequestSync(<String, Object>{
      'op': 'releaseInput',
      'sessionId': sessionId,
    });
    final ticket = response['ticket'];
    if (ticket is! int) {
      throw const RemoteCoreException(
        'Rust core returned an invalid input release ticket.',
      );
    }
    await _invoke(<String, Object>{
      'op': 'waitInputRelease',
      'sessionId': sessionId,
      'ticket': ticket,
    });
  }

  @override
  Stream<RemoteCoreException> watchInputErrors(String sessionId) {
    late final StreamController<RemoteCoreException> controller;
    var active = true;
    Future<void>? polling;

    Future<void> poll() async {
      while (active) {
        final Map<String, Object?> response;
        try {
          response = await _invoke(<String, Object>{
            'op': 'inputErrors',
            'sessionId': sessionId,
            'timeoutMs': 500,
          });
        } catch (error, stackTrace) {
          if (active) {
            controller.addError(error, stackTrace);
            unawaited(controller.close());
          }
          return;
        }
        if (!active) return;

        final errors = response['errors'];
        final closed = response['closed'];
        if (errors is! List ||
            errors.any((error) => error is! String) ||
            closed is! bool) {
          controller.add(
            const RemoteCoreException(
              'Rust core returned an invalid input error response.',
            ),
          );
          unawaited(controller.close());
          return;
        }
        for (final error in errors.cast<String>()) {
          if (!active) return;
          controller.add(RemoteCoreException(error));
        }
        if (closed) {
          unawaited(controller.close());
          return;
        }
        if (errors.isEmpty) {
          await Future<void>.delayed(const Duration(milliseconds: 50));
        }
      }
    }

    controller = StreamController<RemoteCoreException>(
      onListen: () {
        polling = poll();
      },
      onCancel: () async {
        active = false;
        final activePolling = polling;
        if (activePolling != null) await activePolling;
      },
    );
    return controller.stream;
  }

  @override
  Future<void> closeSession(String sessionId) async {
    await _invoke(<String, Object>{
      'op': 'closeSession',
      'sessionId': sessionId,
    });
  }

  Future<Map<String, Object?>> _invoke(Map<String, Object> request) async {
    final raw = await Isolate.run(
      () => _invokeRemoteCoreSync(jsonEncode(request)),
    );
    return _decodeRemoteCoreResponse(raw);
  }

  static Map<String, Object?> _invokeRemoteCoreRequestSync(
    Map<String, Object> request,
  ) {
    return _decodeRemoteCoreResponse(
      _invokeRemoteCoreSync(jsonEncode(request)),
    );
  }

  static Map<String, Object?> _decodeRemoteCoreResponse(String raw) {
    final decoded = jsonDecode(raw);
    if (decoded is! Map) {
      throw const RemoteCoreException('Rust core returned invalid JSON.');
    }
    final response = Map<String, Object?>.from(decoded);
    if (response['ok'] != true) {
      final error = response['error'];
      throw RemoteCoreException(
        error is String ? error : 'Rust core request failed.',
      );
    }
    return response;
  }

  static String _stringField(Map<String, Object?> map, String name) {
    final value = map[name];
    if (value is! String || value.isEmpty) {
      throw RemoteCoreException('Rust core field $name is invalid.');
    }
    return value;
  }

  static int _intField(Map<String, Object?> map, String name) {
    final value = map[name];
    if (value is! int) {
      throw RemoteCoreException('Rust core field $name is invalid.');
    }
    return value;
  }

  static bool _boolField(Map<String, Object?> map, String name) {
    final value = map[name];
    if (value is! bool) {
      throw RemoteCoreException('Rust core field $name is invalid.');
    }
    return value;
  }
}

final class RemoteCoreException implements Exception {
  const RemoteCoreException(this.message);

  final String message;

  @override
  String toString() => message;
}

typedef _NativeCommand = Pointer<Utf8> Function(Pointer<Utf8> input);
typedef _DartCommand = Pointer<Utf8> Function(Pointer<Utf8> input);
typedef _NativeStringFree = Void Function(Pointer<Utf8> value);
typedef _DartStringFree = void Function(Pointer<Utf8> value);

final class _RemoteCoreBindings {
  _RemoteCoreBindings({required this.command, required this.stringFree});

  static _RemoteCoreBindings? _instance;

  final _DartCommand command;
  final _DartStringFree stringFree;

  static _RemoteCoreBindings get instance {
    final existing = _instance;
    if (existing != null) return existing;
    final executableDirectory = File(Platform.resolvedExecutable).parent.path;
    final libraryName = switch (Platform.operatingSystem) {
      'windows' => 'androiddesktop_remote_core.dll',
      'linux' => 'libandroiddesktop_remote_core.so',
      'macos' => 'libandroiddesktop_remote_core.dylib',
      final unsupported => throw UnsupportedError(
        'Androiddesktop Remote does not support $unsupported.',
      ),
    };
    final libraryPath =
        '$executableDirectory${Platform.pathSeparator}$libraryName';
    final library = DynamicLibrary.open(libraryPath);
    return _instance = _RemoteCoreBindings(
      command: library.lookupFunction<_NativeCommand, _DartCommand>(
        'ad_remote_command',
      ),
      stringFree: library.lookupFunction<_NativeStringFree, _DartStringFree>(
        'ad_remote_string_free',
      ),
    );
  }
}

String _invokeRemoteCoreSync(String request) {
  final bindings = _RemoteCoreBindings.instance;
  final input = request.toNativeUtf8();
  try {
    final output = bindings.command(input);
    if (output == nullptr) {
      throw const RemoteCoreException('Rust core returned a null response.');
    }
    try {
      return output.toDartString();
    } finally {
      bindings.stringFree(output);
    }
  } finally {
    malloc.free(input);
  }
}
