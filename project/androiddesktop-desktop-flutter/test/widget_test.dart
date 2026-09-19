import 'package:androiddesktop_remote/src/app.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets(
    'Material 3 remote shell starts without touching the native core',
    (tester) async {
      await tester.pumpWidget(const App(remoteApi: _FakeRemoteDesktopApi()));
      await tester.pump();

      expect(find.text('设备'), findsOneWidget);
      expect(find.text('等待 Androiddesktop'), findsOneWidget);
      final materialApp = tester.widget<MaterialApp>(find.byType(MaterialApp));
      expect(materialApp.debugShowCheckedModeBanner, isFalse);
      expect(materialApp.theme?.useMaterial3, isTrue);
    },
  );
}

class _FakeRemoteDesktopApi implements RemoteDesktopApi {
  const _FakeRemoteDesktopApi();

  @override
  Stream<List<RemoteDeviceView>> watchDevices() => const Stream.empty();

  @override
  Future<RemoteDeviceView> probeEndpoint(String endpoint) =>
      throw UnsupportedError('probeEndpoint is not used by this test');

  @override
  Future<RemoteDeviceView> pair(String deviceId, String code) =>
      throw UnsupportedError('pair is not used by this test');

  @override
  Future<RemoteSessionView> openSession(String deviceId) =>
      throw UnsupportedError('openSession is not used by this test');

  @override
  Future<void> tap(String sessionId, int x, int y) async {}

  @override
  Future<void> key(String sessionId, int keyCode) async {}

  @override
  Future<void> closeSession(String sessionId) async {}
}
