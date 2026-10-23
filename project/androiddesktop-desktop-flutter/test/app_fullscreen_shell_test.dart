import 'package:androiddesktop_remote/src/app.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:androiddesktop_remote/src/shared/platform/windows_fullscreen_adapter.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets(
    'fullscreen presentation hides desktop chrome without replacing navigator state',
    (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.windows;
      final presentation = RemoteFullscreenController();
      try {
        await tester.pumpWidget(
          App(
            remoteApi: const _FakeRemoteDesktopApi(),
            fullscreenController: presentation,
          ),
        );
        await tester.pump();

        final titleBar = find.byKey(const ValueKey('windows-custom-titlebar'));
        expect(titleBar, findsOneWidget);

        final navigatorFinder = find.byType(Navigator).first;
        final navigator = tester.state<NavigatorState>(navigatorFinder);

        presentation.activate();
        await tester.pump();
        expect(titleBar, findsNothing);
        expect(tester.state<NavigatorState>(navigatorFinder), same(navigator));

        navigator.push<void>(
          MaterialPageRoute<void>(
            builder: (_) => const _FullscreenRouteProbe(),
          ),
        );
        await tester.pumpAndSettle();
        final routeState = tester.state<_FullscreenRouteProbeState>(
          find.byType(_FullscreenRouteProbe),
        );
        routeState.increment();
        await tester.pump();
        expect(find.text('全屏路由保持 1'), findsOneWidget);

        presentation.deactivate();
        await tester.pump();
        expect(titleBar, findsOneWidget);
        expect(find.text('全屏路由保持 1'), findsOneWidget);
        expect(tester.state<NavigatorState>(navigatorFinder), same(navigator));
        expect(
          tester.state<_FullscreenRouteProbeState>(
            find.byType(_FullscreenRouteProbe),
          ),
          same(routeState),
        );

        presentation.activate();
        await tester.pump();
        expect(titleBar, findsNothing);
        expect(find.text('全屏路由保持 1'), findsOneWidget);

        routeState.focusNode.requestFocus();
        await tester.pump();
        expect(routeState.focusNode.hasFocus, isTrue);
        expect(navigator.canPop(), isTrue);
        expect(find.byType(CallbackShortcuts), findsOneWidget);
        await tester.sendKeyEvent(LogicalKeyboardKey.escape);
        for (var frame = 0; frame < 30; frame++) {
          await tester.pump(const Duration(milliseconds: 16));
        }
        expect(find.text('全屏路由保持 1'), findsNothing);
        expect(tester.state<NavigatorState>(navigatorFinder), same(navigator));

        presentation.deactivate();
        await tester.pump();
        expect(titleBar, findsOneWidget);
      } finally {
        debugDefaultTargetPlatformOverride = null;
      }
    },
  );

  testWidgets('fullscreen navigator can be disposed cleanly', (tester) async {
    debugDefaultTargetPlatformOverride = TargetPlatform.windows;
    final presentation = RemoteFullscreenController();
    try {
      await tester.pumpWidget(
        App(
          remoteApi: const _FakeRemoteDesktopApi(),
          fullscreenController: presentation,
        ),
      );
      await tester.pump();

      final navigator = tester.state<NavigatorState>(
        find.byType(Navigator).first,
      );
      presentation.activate();
      await tester.pump();
      navigator.push<void>(
        MaterialPageRoute<void>(builder: (_) => const _FullscreenRouteProbe()),
      );
      await tester.pumpAndSettle();

      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      expect(tester.takeException(), isNull);
    } finally {
      debugDefaultTargetPlatformOverride = null;
    }
  });
}

class _FullscreenRouteProbe extends StatefulWidget {
  const _FullscreenRouteProbe();

  @override
  State<_FullscreenRouteProbe> createState() => _FullscreenRouteProbeState();
}

class _FullscreenRouteProbeState extends State<_FullscreenRouteProbe> {
  final FocusNode focusNode = FocusNode(debugLabel: 'fullscreen-route');
  int count = 0;

  void increment() {
    setState(() => count++);
  }

  @override
  void dispose() {
    focusNode.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Focus(
      focusNode: focusNode,
      autofocus: true,
      child: Scaffold(body: Center(child: Text('全屏路由保持 $count'))),
    );
  }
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
