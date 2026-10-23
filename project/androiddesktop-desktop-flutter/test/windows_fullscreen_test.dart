import 'dart:async';

import 'package:androiddesktop_remote/src/pages/home/remote_session_pane.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:androiddesktop_remote/src/shared/platform/windows_fullscreen_adapter.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _testSession = RemoteSessionView(
  id: 'session-fs-1',
  deviceId: 'device-1',
  deviceName: 'Pixel Test',
  displayId: 0,
  width: 1080,
  height: 2400,
  fps: 60,
  mediaUri: 'http://127.0.0.1:8080/stream.ts',
);

void main() {
  group('WindowsFullscreenAdapter', () {
    test('throws UnsupportedError on non-Windows platforms', () async {
      final adapter = WindowsFullscreenAdapter(supported: false);
      expect(adapter.isSupported, isFalse);
      expect(() => adapter.isFullScreen(), throwsUnsupportedError);
      expect(() => adapter.setFullScreen(true), throwsUnsupportedError);
    });

    test(
      'queries and toggles fullscreen via MethodChannel when supported',
      () async {
        final calls = <MethodCall>[];
        bool currentFullscreen = false;

        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(
              const MethodChannel(WindowsFullscreenContract.channelName),
              (MethodCall call) async {
                calls.add(call);
                if (call.method ==
                    WindowsFullscreenContract.isFullScreenMethod) {
                  return currentFullscreen;
                }
                if (call.method ==
                    WindowsFullscreenContract.setFullScreenMethod) {
                  final args = call.arguments as Map<dynamic, dynamic>;
                  currentFullscreen = args['fullscreen'] as bool;
                  return null;
                }
                throw MissingPluginException();
              },
            );

        final adapter = WindowsFullscreenAdapter(supported: true);
        expect(adapter.isSupported, isTrue);

        expect(await adapter.isFullScreen(), isFalse);
        expect(calls.last.method, WindowsFullscreenContract.isFullScreenMethod);

        await adapter.setFullScreen(true);
        expect(
          calls.last.method,
          WindowsFullscreenContract.setFullScreenMethod,
        );
        expect(calls.last.arguments, {'fullscreen': true});
        expect(await adapter.isFullScreen(), isTrue);

        await adapter.setFullScreen(false);
        expect(
          calls.last.method,
          WindowsFullscreenContract.setFullScreenMethod,
        );
        expect(calls.last.arguments, {'fullscreen': false});
        expect(await adapter.isFullScreen(), isFalse);

        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(
              const MethodChannel(WindowsFullscreenContract.channelName),
              null,
            );
      },
    );

    test('rethrows PlatformException from native channel failure', () async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(
            const MethodChannel(WindowsFullscreenContract.channelName),
            (MethodCall call) async {
              throw PlatformException(
                code: 'FULLSCREEN_FAILED',
                message: 'SetWindowPos failed',
              );
            },
          );

      final adapter = WindowsFullscreenAdapter(supported: true);
      expect(
        () => adapter.setFullScreen(true),
        throwsA(
          isA<PlatformException>().having(
            (e) => e.code,
            'code',
            'FULLSCREEN_FAILED',
          ),
        ),
      );

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(
            const MethodChannel(WindowsFullscreenContract.channelName),
            null,
          );
    });
  });

  group('RemoteSessionPane Fullscreen Handover & Lifecycle', () {
    testWidgets(
      'entering fullscreen toggles native fullscreen and shows fullscreen route',
      (tester) async {
        final adapter = _SpyFullscreenAdapter();
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];
        final presentation = RemoteFullscreenController();

        await tester.pumpWidget(
          RemoteFullscreenScope(
            controller: presentation,
            child: MaterialApp(
              home: Scaffold(
                body: RemoteSessionPane(
                  session: _testSession,
                  api: api,
                  fullscreenAdapter: adapter,
                  videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                  onClose: () async {},
                  onError: errors.add,
                ),
              ),
            ),
          ),
        );
        await tester.pump();

        // Find fullscreen button and tap it
        final fullscreenBtn = find.byTooltip('全屏');
        expect(fullscreenBtn, findsOneWidget);
        await tester.tap(fullscreenBtn);
        await tester.pumpAndSettle();

        // Verified native fullscreen is activated
        expect(adapter.history, [true]);
        expect(errors, isEmpty);
        expect(presentation.value, isTrue);

        // Exit fullscreen button is visible in the pushed route
        final exitFullscreenBtn = find.byTooltip('退出全屏');
        expect(exitFullscreenBtn, findsOneWidget);

        // Tapping exit fullscreen releases input, restores native window, and pops route
        await tester.tap(exitFullscreenBtn);
        await tester.pumpAndSettle();

        expect(adapter.history, [true, false]);
        expect(presentation.value, isFalse);
        expect(find.byTooltip('退出全屏'), findsNothing);
        expect(find.byTooltip('全屏'), findsOneWidget);
      },
    );

    testWidgets(
      'fails safely and keeps original window if native fullscreen fails',
      (tester) async {
        final adapter = _SpyFullscreenAdapter(failOnSet: true);
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];
        final presentation = RemoteFullscreenController();

        await tester.pumpWidget(
          RemoteFullscreenScope(
            controller: presentation,
            child: MaterialApp(
              home: Scaffold(
                body: RemoteSessionPane(
                  session: _testSession,
                  api: api,
                  fullscreenAdapter: adapter,
                  videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                  onClose: () async {},
                  onError: errors.add,
                ),
              ),
            ),
          ),
        );
        await tester.pump();

        await tester.tap(find.byTooltip('全屏'));
        await tester.pumpAndSettle();

        // Route is not pushed, error was reported
        expect(find.byTooltip('退出全屏'), findsNothing);
        expect(find.byTooltip('全屏'), findsOneWidget);
        expect(errors, isNotEmpty);
        expect(errors.first, isA<PlatformException>());
        expect(presentation.value, isFalse);
      },
    );

    testWidgets(
      'disconnecting while in fullscreen restores native window and releases input',
      (tester) async {
        final adapter = _SpyFullscreenAdapter();
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];
        bool closed = false;
        final paneKey = GlobalKey<RemoteSessionPaneState>();
        final presentation = RemoteFullscreenController();

        await tester.pumpWidget(
          RemoteFullscreenScope(
            controller: presentation,
            child: MaterialApp(
              home: Scaffold(
                body: RemoteSessionPane(
                  key: paneKey,
                  session: _testSession,
                  api: api,
                  fullscreenAdapter: adapter,
                  videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                  onClose: () async {
                    closed = true;
                  },
                  onError: errors.add,
                ),
              ),
            ),
          ),
        );
        await tester.pump();

        // Enter fullscreen
        await tester.tap(find.byTooltip('全屏'));
        await tester.pumpAndSettle();
        expect(adapter.history, [true]);
        expect(presentation.value, isTrue);

        // Disconnect while in fullscreen
        await paneKey.currentState!.disconnect();
        await tester.pumpAndSettle();

        expect(closed, isTrue);
        expect(adapter.history, [true, false]);
        expect(presentation.value, isFalse);
        expect(api.releaseInputCalls, greaterThanOrEqualTo(1));
      },
    );

    testWidgets(
      'disposing an unrelated pane keeps the active pane fullscreen presentation',
      (tester) async {
        final activeAdapter = _SpyFullscreenAdapter();
        final inactiveAdapter = _SpyFullscreenAdapter();
        final api = _TrackingRemoteDesktopApi();
        final presentation = RemoteFullscreenController();
        final activePaneKey = GlobalKey<RemoteSessionPaneState>();
        final inactivePaneKey = GlobalKey<RemoteSessionPaneState>();

        Widget host({required bool showInactivePane}) {
          return RemoteFullscreenScope(
            controller: presentation,
            child: MaterialApp(
              home: Scaffold(
                body: Column(
                  children: [
                    Expanded(
                      child: RemoteSessionPane(
                        key: activePaneKey,
                        session: _testSession,
                        api: api,
                        fullscreenAdapter: activeAdapter,
                        videoBuilder: (_) => const SizedBox(),
                        onClose: () async {},
                        onError: (_) {},
                      ),
                    ),
                    if (showInactivePane)
                      Expanded(
                        child: RemoteSessionPane(
                          key: inactivePaneKey,
                          session: _testSession,
                          api: api,
                          fullscreenAdapter: inactiveAdapter,
                          videoBuilder: (_) => const SizedBox(),
                          onClose: () async {},
                          onError: (_) {},
                        ),
                      ),
                  ],
                ),
              ),
            ),
          );
        }

        await tester.pumpWidget(host(showInactivePane: true));
        await tester.pump();

        await tester.tap(
          find.descendant(
            of: find.byKey(activePaneKey),
            matching: find.byTooltip('全屏'),
          ),
        );
        await tester.pumpAndSettle();
        expect(presentation.value, isTrue);

        await tester.pumpWidget(host(showInactivePane: false));
        await tester.pumpAndSettle();

        expect(presentation.value, isTrue);
        expect(inactiveAdapter.history, isEmpty);
        expect(find.byTooltip('退出全屏'), findsOneWidget);

        await tester.tap(find.byTooltip('退出全屏'));
        await tester.pumpAndSettle();
        expect(activeAdapter.history, [true, false]);
        expect(presentation.value, isFalse);
      },
    );

    testWidgets('disposing while in fullscreen restores native window', (
      tester,
    ) async {
      final adapter = _SpyFullscreenAdapter();
      final api = _TrackingRemoteDesktopApi();
      final errors = <Object>[];

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: RemoteSessionPane(
              session: _testSession,
              api: api,
              fullscreenAdapter: adapter,
              videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
              onClose: () async {},
              onError: errors.add,
            ),
          ),
        ),
      );
      await tester.pump();

      // Enter fullscreen
      await tester.tap(find.byTooltip('全屏'));
      await tester.pumpAndSettle();
      expect(adapter.history, [true]);

      // Unmount widget (simulate parent discarding pane)
      await tester.pumpWidget(
        const MaterialApp(home: Scaffold(body: SizedBox())),
      );
      await tester.pumpAndSettle();

      expect(adapter.history, [true, false]);
    });

    testWidgets(
      'rapid duplicate clicks do not trigger re-entrant fullscreen calls or multiple routes',
      (tester) async {
        final adapter = _DelayedFullscreenAdapter();
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];
        final presentation = RemoteFullscreenController();

        await tester.pumpWidget(
          RemoteFullscreenScope(
            controller: presentation,
            child: MaterialApp(
              home: Scaffold(
                body: RemoteSessionPane(
                  session: _testSession,
                  api: api,
                  fullscreenAdapter: adapter,
                  videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                  onClose: () async {},
                  onError: errors.add,
                ),
              ),
            ),
          ),
        );
        await tester.pump();

        final fullscreenBtn = find.byTooltip('全屏');
        expect(fullscreenBtn, findsOneWidget);

        // Rapid duplicate taps before async native call finishes
        await tester.tap(fullscreenBtn);
        await tester.tap(fullscreenBtn);
        await tester.pump();

        adapter.completeSet();
        await tester.pumpAndSettle();

        expect(adapter.history, [true]);
        expect(errors, isEmpty);
        expect(find.byTooltip('退出全屏'), findsOneWidget);
      },
    );

    testWidgets(
      'unmounting during native fullscreen entry restores native window and does not leak fullscreen',
      (tester) async {
        final adapter = _DelayedFullscreenAdapter();
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];
        final presentation = RemoteFullscreenController();

        await tester.pumpWidget(
          RemoteFullscreenScope(
            controller: presentation,
            child: MaterialApp(
              home: Scaffold(
                body: RemoteSessionPane(
                  session: _testSession,
                  api: api,
                  fullscreenAdapter: adapter,
                  videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                  onClose: () async {},
                  onError: errors.add,
                ),
              ),
            ),
          ),
        );
        await tester.pump();

        await tester.tap(find.byTooltip('全屏'));
        await tester.pump();

        // Unmount before native setFullScreen completes
        await tester.pumpWidget(
          const MaterialApp(home: Scaffold(body: SizedBox())),
        );
        await tester.pump();

        adapter.completeSet();
        await tester.pumpAndSettle();

        expect(presentation.value, isFalse);
        presentation.dispose();
        // Because it unmounted after native succeeded, native window was restored
        expect(adapter.history, [true, false]);
        expect(tester.takeException(), isNull);
        expect(find.byTooltip('退出全屏'), findsNothing);
      },
    );

    testWidgets(
      'handles native fullscreen exit failure gracefully via onError',
      (tester) async {
        final adapter = _SpyFullscreenAdapter(failOnExit: true);
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: RemoteSessionPane(
                session: _testSession,
                api: api,
                fullscreenAdapter: adapter,
                videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                onClose: () async {},
                onError: errors.add,
              ),
            ),
          ),
        );
        await tester.pump();

        await tester.tap(find.byTooltip('全屏'));
        await tester.pumpAndSettle();
        expect(adapter.history, [true]);

        // Tap exit fullscreen - native exit fails
        await tester.tap(find.byTooltip('退出全屏'));
        await tester.pumpAndSettle();

        expect(adapter.history, [true, false]);
        expect(errors, isNotEmpty);
        expect(errors.first, isA<PlatformException>());
        expect(find.byTooltip('退出全屏'), findsNothing);
        expect(find.byTooltip('全屏'), findsOneWidget);
      },
    );

    testWidgets(
      'non-Windows platform opens client area route without calling native fullscreen or throwing',
      (tester) async {
        final adapter = WindowsFullscreenAdapter(supported: false);
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: RemoteSessionPane(
                session: _testSession,
                api: api,
                fullscreenAdapter: adapter,
                videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                onClose: () async {},
                onError: errors.add,
              ),
            ),
          ),
        );
        await tester.pump();

        expect(adapter.isSupported, isFalse);

        // Tap fullscreen on non-Windows
        await tester.tap(find.byTooltip('全屏'));
        await tester.pumpAndSettle();

        // No errors should be reported (no UnsupportedError!)
        expect(errors, isEmpty);
        // Fullscreen client route is shown
        final exitBtn = find.byTooltip('退出全屏');
        expect(exitBtn, findsOneWidget);

        // Exit client route
        await tester.tap(exitBtn);
        await tester.pumpAndSettle();

        expect(errors, isEmpty);
        expect(find.byTooltip('退出全屏'), findsNothing);
        expect(find.byTooltip('全屏'), findsOneWidget);
      },
    );

    testWidgets(
      'cannot re-enter fullscreen while exit restoration is in progress',
      (tester) async {
        final adapter = _DelayedFullscreenAdapter(delayExit: true);
        final api = _TrackingRemoteDesktopApi();
        final errors = <Object>[];
        final paneKey = GlobalKey<RemoteSessionPaneState>();

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: RemoteSessionPane(
                key: paneKey,
                session: _testSession,
                api: api,
                fullscreenAdapter: adapter,
                videoBuilder: (_) => const SizedBox(key: Key('mock_video')),
                onClose: () async {},
                onError: errors.add,
              ),
            ),
          ),
        );
        await tester.pump();

        // Enter fullscreen
        await tester.tap(find.byTooltip('全屏'));
        await tester.pump();
        adapter.completeSet();
        await tester.pumpAndSettle();
        expect(adapter.history, [true]);

        // Start exit fullscreen
        await tester.tap(find.byTooltip('退出全屏'));
        await tester.pump();

        // While native exit call is pending, attempt re-entry
        unawaited(paneKey.currentState?.openFullscreen());
        await tester.pump();

        // Complete exit
        adapter.completeSet();
        await tester.pumpAndSettle();

        // Re-entry was rejected because _fullscreenOpen remained occupied until exit completed
        expect(adapter.history, [true, false]);
        expect(find.byTooltip('退出全屏'), findsNothing);
        expect(find.byTooltip('全屏'), findsOneWidget);
      },
    );
  });
}

class _SpyFullscreenAdapter extends WindowsFullscreenAdapter {
  _SpyFullscreenAdapter({this.failOnSet = false, this.failOnExit = false})
    : super(supported: true);

  final bool failOnSet;
  final bool failOnExit;
  final List<bool> history = [];
  bool _fullscreen = false;

  @override
  Future<bool> isFullScreen() async => _fullscreen;

  @override
  Future<void> setFullScreen(bool fullscreen) async {
    history.add(fullscreen);
    if (fullscreen && failOnSet) {
      throw PlatformException(
        code: 'FULLSCREEN_FAILED',
        message: 'Mock native entry failure',
      );
    }
    if (!fullscreen && failOnExit) {
      throw PlatformException(
        code: 'FULLSCREEN_FAILED',
        message: 'Mock native exit failure',
      );
    }
    _fullscreen = fullscreen;
  }
}

class _DelayedFullscreenAdapter extends WindowsFullscreenAdapter {
  _DelayedFullscreenAdapter({this.delayExit = false}) : super(supported: true);

  final bool delayExit;
  final List<bool> history = [];
  Completer<void>? _completer;
  bool _fullscreen = false;

  void completeSet() {
    _completer?.complete();
    _completer = null;
  }

  @override
  Future<bool> isFullScreen() async => _fullscreen;

  @override
  Future<void> setFullScreen(bool fullscreen) async {
    history.add(fullscreen);
    if ((fullscreen || delayExit) && _completer == null) {
      _completer = Completer<void>();
      await _completer!.future;
    }
    _fullscreen = fullscreen;
  }
}

class _TrackingRemoteDesktopApi implements RemoteDesktopApi {
  int releaseInputCalls = 0;

  @override
  Stream<List<RemoteDeviceView>> watchDevices() => const Stream.empty();

  @override
  Future<RemoteDeviceView> probeEndpoint(String endpoint) =>
      throw UnimplementedError();

  @override
  Future<RemoteDeviceView> pair(String deviceId, String code) =>
      throw UnimplementedError();

  @override
  Future<RemoteSessionView> openSession(String deviceId) =>
      throw UnimplementedError();

  @override
  Future<void> pointer(String sessionId, RemotePointerIntent intent) async {}

  @override
  Future<void> scroll(String sessionId, RemoteScrollIntent intent) async {}

  @override
  Future<void> keyboard(String sessionId, RemoteKeyboardIntent intent) async {}

  @override
  Future<void> releaseInput(String sessionId) async {
    releaseInputCalls++;
  }

  @override
  Stream<RemoteCoreException> watchInputErrors(String sessionId) =>
      const Stream.empty();

  @override
  Future<void> closeSession(String sessionId) async {}
}
