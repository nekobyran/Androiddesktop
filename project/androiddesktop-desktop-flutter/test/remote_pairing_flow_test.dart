import 'dart:async';

import 'package:androiddesktop_remote/src/pages/home/home_page.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets(
    'unpaired device accepts one 6-digit code then attempts connection',
    (tester) async {
      final api = _FakeRemoteApi();
      await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));
      api.emit(_device(paired: false));
      await tester.pump();

      await tester.tap(find.byIcon(Icons.pin_rounded));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
      expect(find.text('6 位配对码'), findsOneWidget);

      await tester.enterText(find.byType(TextField), '123456');
      await tester.pump();
      await tester.tap(find.text('永久配对'));

      await tester.pump();
      await tester.pump(const Duration(milliseconds: 350));

      expect(api.pairedCode, '123456');
      expect(api.openedDeviceIds, ['phone-abcdefghijklmnop']);
    },
  );

  testWidgets('permanently paired device auto-connects after discovery', (
    tester,
  ) async {
    final api = _FakeRemoteApi();
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));
    api.emit(_device(paired: true));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));

    expect(api.openedDeviceIds, ['phone-abcdefghijklmnop']);
    expect(
      find.textContaining('test stops before media playback'),
      findsOneWidget,
    );
  });

  testWidgets('transient auto-connect failure does not disable later retry', (
    tester,
  ) async {
    final api = _FakeRemoteApi();
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));

    api.emit(_device(paired: true));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));
    api.emit(_device(paired: true));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));

    expect(api.openedDeviceIds, [
      'phone-abcdefghijklmnop',
      'phone-abcdefghijklmnop',
    ]);
  });

  testWidgets('direct endpoint probe enters the normal pairing flow', (
    tester,
  ) async {
    final api = _FakeRemoteApi();
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));

    await tester.tap(find.byIcon(Icons.add_link_rounded));
    await tester.pump();
    expect(find.text('直连设备'), findsOneWidget);

    await tester.enterText(find.byType(TextField), '10.0.2.15');
    await tester.pump();
    await tester.tap(find.text('连接'));

    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));

    expect(api.probedEndpoints, ['10.0.2.15']);
    expect(find.text('6 位配对码'), findsOneWidget);
  });
}

RemoteDeviceView _device({required bool paired}) => RemoteDeviceView(
  id: 'phone-abcdefghijklmnop',
  name: 'Androiddesktop · Test Phone',
  host: '192.168.1.20',
  port: 38490,
  transport: 'LAN / Bluetooth PAN',
  paired: paired,
);

class _FakeRemoteApi implements RemoteDesktopApi {
  final _controller = StreamController<List<RemoteDeviceView>>.broadcast();
  String? pairedCode;
  final List<String> probedEndpoints = [];
  final List<String> openedDeviceIds = [];

  void emit(RemoteDeviceView device) => _controller.add([device]);

  @override
  Stream<List<RemoteDeviceView>> watchDevices() => _controller.stream;

  @override
  Future<RemoteDeviceView> probeEndpoint(String endpoint) async {
    probedEndpoints.add(endpoint);
    return _device(paired: false);
  }

  @override
  Future<RemoteDeviceView> pair(String deviceId, String code) async {
    pairedCode = code;
    return _device(paired: true);
  }

  @override
  Future<RemoteSessionView> openSession(String deviceId) async {
    openedDeviceIds.add(deviceId);
    throw const RemoteCoreException('test stops before media playback');
  }

  @override
  Future<void> tap(String sessionId, int x, int y) async {}

  @override
  Future<void> key(String sessionId, int keyCode) async {}

  @override
  Future<void> closeSession(String sessionId) async {}
}
