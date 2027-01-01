import 'package:androiddesktop_remote/src/app.dart';
import 'package:androiddesktop_remote/src/pages/home/home_page.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('desktop prompts drag and keep the workspace interactive', (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(1080, 820);
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      const MaterialApp(home: HomePage(remoteApi: _EmptyRemoteApi())),
    );
    final barriers = find.byType(ModalBarrier).evaluate().length;
    await tester.tap(find.byIcon(Icons.settings_rounded));
    await tester.pump(const Duration(milliseconds: 250));
    final title = find.text('连接设置');
    final start = tester.getCenter(title);
    await tester.drag(title, const Offset(-150, 60));
    await tester.pump(const Duration(milliseconds: 250));
    expect(tester.getCenter(title).dx, lessThan(start.dx - 80));
    await tester.tap(find.byIcon(Icons.add_link_rounded));
    await tester.pump(const Duration(milliseconds: 250));
    expect(find.text('直连设备'), findsOneWidget);
    expect(find.byType(CloseButton), findsNWidgets(2));
    expect(find.byType(ModalBarrier), findsNWidgets(barriers));
    await tester.tap(find.byType(CloseButton).last);
    await tester.pump(const Duration(milliseconds: 250));
    expect(title, findsOneWidget);
    expect(find.text('直连设备'), findsNothing);
    await tester.tap(find.byType(CloseButton));
    await tester.pump(const Duration(milliseconds: 250));
    expect(title, findsNothing);
  });

  testWidgets(
    'minimum window keeps the empty workspace inside the detail pane',
    (tester) async {
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = const Size(720, 820);
      addTearDown(tester.view.reset);

      await tester.pumpWidget(const App(remoteApi: _EmptyRemoteApi()));
      await tester.pump();
      await tester.pump(const Duration(seconds: 3));

      expect(tester.takeException(), isNull);
      final title = tester.getRect(find.text('等待 Androiddesktop'));
      final description = tester.getRect(
        find.textContaining('同一局域网或蓝牙 PAN 会自动发现设备'),
      );
      expect(title.right, lessThanOrEqualTo(720));
      expect(description.right, lessThanOrEqualTo(720));
    },
  );

  testWidgets(
    'device header exposes ADB, direct connect and settings actions',
    (tester) async {
      await tester.pumpWidget(const App(remoteApi: _EmptyRemoteApi()));
      await tester.pump();

      expect(find.byIcon(Icons.usb_rounded), findsOneWidget);
      expect(find.byIcon(Icons.add_link_rounded), findsOneWidget);
      expect(find.byIcon(Icons.settings_rounded), findsOneWidget);
    },
  );
}

class _EmptyRemoteApi implements RemoteDesktopApi {
  const _EmptyRemoteApi();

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
