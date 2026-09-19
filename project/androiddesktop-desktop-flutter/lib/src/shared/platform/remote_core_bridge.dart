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
  });

  final String id;
  final String deviceId;
  final String deviceName;
  final int displayId;
  final int width;
  final int height;
  final int fps;
  final String mediaUri;
}

abstract interface class RemoteDesktopApi {
  Stream<List<RemoteDeviceView>> watchDevices();

  Future<RemoteDeviceView> probeEndpoint(String endpoint);

  Future<RemoteDeviceView> pair(String deviceId, String code);

  Future<RemoteSessionView> openSession(String deviceId);

  Future<void> tap(String sessionId, int x, int y);

  Future<void> key(String sessionId, int keyCode);

  Future<void> closeSession(String sessionId);
}

final class RemoteCoreBridge implements RemoteDesktopApi {
  const RemoteCoreBridge();

  @override
  Stream<List<RemoteDeviceView>> watchDevices() async* {
    while (true) {
      yield await _discover();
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
  Future<RemoteSessionView> openSession(String deviceId) async {
    final response = await _invoke(<String, Object>{
      'op': 'openSession',
      'deviceId': deviceId,
      'width': 1280,
      'height': 720,
      'density': 240,
      'fps': 60,
    });
    final rawSession = response['session'];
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
    );
  }

  @override
  Future<void> tap(String sessionId, int x, int y) async {
    await _invoke(<String, Object>{
      'op': 'tap',
      'sessionId': sessionId,
      'x': x,
      'y': y,
    });
  }

  @override
  Future<void> key(String sessionId, int keyCode) async {
    await _invoke(<String, Object>{
      'op': 'key',
      'sessionId': sessionId,
      'keyCode': keyCode,
    });
  }

  @override
  Future<void> closeSession(String sessionId) async {
    await _invoke(<String, Object>{
      'op': 'closeSession',
      'sessionId': sessionId,
    });
  }

  Future<Map<String, Object?>> _invoke(Map<String, Object> request) async {
    final encoded = jsonEncode(request);
    final raw = await Isolate.run(() => _invokeRemoteCoreSync(encoded));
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

String _invokeRemoteCoreSync(String request) {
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
  final command = library.lookupFunction<_NativeCommand, _DartCommand>(
    'ad_remote_command',
  );
  final stringFree = library.lookupFunction<_NativeStringFree, _DartStringFree>(
    'ad_remote_string_free',
  );
  final input = request.toNativeUtf8();
  try {
    final output = command(input);
    if (output == nullptr) {
      throw const RemoteCoreException('Rust core returned a null response.');
    }
    try {
      return output.toDartString();
    } finally {
      stringFree(output);
    }
  } finally {
    malloc.free(input);
  }
}
