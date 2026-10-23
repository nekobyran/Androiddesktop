import 'package:androiddesktop_remote/src/app.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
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
        find.text('已永久配对的设备发现后会自动连接。首次设备只需从左侧输入 Androiddesktop 显示的 6 位配对码。'),
      );
      expect(title.right, lessThanOrEqualTo(720));
      expect(description.right, lessThanOrEqualTo(720));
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
