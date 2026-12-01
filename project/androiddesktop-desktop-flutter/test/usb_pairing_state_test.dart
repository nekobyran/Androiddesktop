import 'dart:async';

import 'package:androiddesktop_remote/src/pages/home/home_page.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('USB pairing remains visible after the next discovery update', (
    tester,
  ) async {
    final api = _UsbPairingApi();
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));

    await tester.tap(find.byIcon(Icons.usb_rounded));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));
    await tester.tap(find.text('USB fixture'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));
    expect(find.text('6 位配对码'), findsOneWidget);
    api.discovery.add(const []);
    await tester.pump();
    expect(api.disconnectCount, 0);
    await tester.enterText(find.byType(TextField), '123456');
    await tester.pump();
    await tester.tap(find.text('永久配对'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 350));

    expect(api.paired, isTrue);
    expect(find.textContaining('已永久配对 · USB'), findsOneWidget);
    api.discovery.add(const []);
    await tester.pump();
    expect(find.textContaining('已永久配对 · USB'), findsOneWidget);
    expect(find.textContaining('等待 6 位配对码 · USB'), findsNothing);

    api.pendingOpen.completeError(const RemoteCoreException('stop fixture'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));
    expect(api.disconnectCount, 1);
    await tester.pumpWidget(const SizedBox.shrink());
    await api.discovery.close();
  });
}

const _unpairedDevice = RemoteDeviceView(
  id: 'usb-device',
  name: 'Test phone',
  host: '127.0.0.1',
  port: 38490,
  transport: 'USB',
  paired: false,
);

const _pairedDevice = RemoteDeviceView(
  id: 'usb-device',
  name: 'Test phone',
  host: '127.0.0.1',
  port: 38490,
  transport: 'USB',
  paired: true,
);

class _UsbPairingApi implements RemoteDesktopApi, RemoteUsbApi {
  final discovery = StreamController<List<RemoteDeviceView>>.broadcast();
  final pendingOpen = Completer<RemoteSessionView>();
  bool paired = false;
  int disconnectCount = 0;

  @override
  Stream<List<RemoteDeviceView>> watchDevices() => discovery.stream;

  @override
  Future<List<RemoteUsbDeviceView>> listUsbDevices() async => const [
    RemoteUsbDeviceView(
      serial: 'test-serial',
      name: 'USB fixture',
      state: 'device',
    ),
  ];

  @override
  Future<RemoteDeviceView> connectUsb(String serial) async => _unpairedDevice;

  @override
  Future<void> disconnectUsb(String deviceId) async {
    disconnectCount++;
  }

  @override
  Future<RemoteDeviceView> pair(String deviceId, String code) async {
    paired = true;
    return _pairedDevice;
  }

  @override
  Future<RemoteSessionView> openSession(String deviceId) => pendingOpen.future;

  @override
  Future<RemoteDeviceView> probeEndpoint(String endpoint) =>
      throw UnsupportedError('probeEndpoint is not used by this test');

  @override
  Future<void> pointer(String sessionId, RemotePointerIntent intent) async {}

  @override
  Future<void> scroll(String sessionId, RemoteScrollIntent intent) async {}

  @override
  Future<void> keyboard(String sessionId, RemoteKeyboardIntent intent) async {}

  @override
  Future<void> releaseInput(String sessionId) async {}

  @override
  Stream<RemoteCoreException> watchInputErrors(String sessionId) =>
      const Stream.empty();

  @override
  Future<void> closeSession(String sessionId) async {}
}
