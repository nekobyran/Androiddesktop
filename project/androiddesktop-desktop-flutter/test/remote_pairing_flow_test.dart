import 'dart:async';

import 'package:androiddesktop_remote/src/pages/home/home_page.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  setUp(() {
    TestWidgetsFlutterBinding.ensureInitialized()
        .handleAppLifecycleStateChanged(AppLifecycleState.resumed);
  });

  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
    TestWidgetsFlutterBinding.ensureInitialized()
        .handleAppLifecycleStateChanged(AppLifecycleState.resumed);
  });

  testWidgets('hidden discovery waits for a visible window and disposes', (
    tester,
  ) async {
    final api = _FakeRemoteApi();
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);

    api.emit(_device(paired: true));
    await tester.pump();
    expect(api.openedDeviceIds, isEmpty);

    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));
    expect(api.openedDeviceIds, isEmpty);

    api.emit(_device(paired: true));
    await tester.pump();
    expect(api.openedDeviceIds, isEmpty);

    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    api.emit(_device(paired: true));
    await tester.pump();

    await tester.pumpWidget(const SizedBox.shrink());
    // Hidden windows do not schedule normal frames; finish disposal before resume.
    tester.binding.scheduleForcedFrame();
    await tester.pump();
    expect(find.byType(HomePage), findsNothing);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    expect(tester.takeException(), isNull);
  });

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

  testWidgets('paired device connects when its card is tapped', (tester) async {
    final api = _FakeRemoteApi();
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));
    api.emit(_device(paired: true));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));

    expect(api.openedDeviceIds, isEmpty);
    await tester.tap(find.text('Androiddesktop · Test Phone'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));

    expect(api.openedDeviceIds, ['phone-abcdefghijklmnop']);
    expect(
      find.textContaining('test stops before media playback'),
      findsWidgets,
    );
  });

  testWidgets('a failed card connection can be retried', (tester) async {
    final api = _FakeRemoteApi();
    await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));

    api.emit(_device(paired: true));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));
    await tester.tap(find.byIcon(Icons.link_rounded));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 20));
    await tester.tap(find.byIcon(Icons.link_rounded));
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

  testWidgets(
    'Windows platform direct endpoint probe enters pairing flow and displays probed device via GUI dialog',
    (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.windows;
      try {
        final api = _FakeRemoteApi();
        await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));
        await tester.pump();

        final directConnectBtn = find.byIcon(Icons.add_link_rounded);
        expect(directConnectBtn, findsOneWidget);
        await tester.tap(directConnectBtn);

        // Pump complete dialog presentation animation
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 300));
        expect(find.text('直连设备'), findsOneWidget);

        final textField = find.byType(TextField);
        expect(textField, findsOneWidget);
        await tester.enterText(textField, '10.0.2.15');
        await tester.pump();

        final connectBtn = find.text('连接');
        expect(connectBtn, findsOneWidget);
        await tester.tap(connectBtn);

        // Pump full dialog dismiss and probe async resolution
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 350));

        expect(api.probedEndpoints, ['10.0.2.15']);
        expect(find.text('6 位配对码'), findsOneWidget);
        expect(find.text('Androiddesktop · Test Phone'), findsWidgets);
      } finally {
        debugDefaultTargetPlatformOverride = null;
      }
    },
  );

  testWidgets(
    'Windows platform direct endpoint pairing code completion opens session',
    (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.windows;
      try {
        final api = _FakeRemoteApi();
        await tester.pumpWidget(MaterialApp(home: HomePage(remoteApi: api)));
        await tester.pump();

        await tester.tap(find.byIcon(Icons.add_link_rounded));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 300));

        await tester.enterText(find.byType(TextField), '10.0.2.15');
        await tester.pump();
        await tester.tap(find.text('连接'));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 350));

        expect(find.text('6 位配对码'), findsOneWidget);
        await tester.enterText(find.byType(TextField), '123456');
        await tester.pump();

        await tester.tap(find.text('永久配对'));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 350));

        expect(api.pairedCode, '123456');
        expect(api.openedDeviceIds, ['phone-abcdefghijklmnop']);
      } finally {
        debugDefaultTargetPlatformOverride = null;
      }
    },
  );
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
