import 'package:androiddesktop_remote/src/pages/home/remote_input_surface.dart';
import 'package:androiddesktop_remote/src/shared/platform/remote_core_bridge.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _session = RemoteSessionView(
  id: 'session-1',
  deviceId: 'device-1',
  deviceName: 'Test device',
  displayId: 0,
  width: 200,
  height: 100,
  fps: 60,
  mediaUri: 'http://127.0.0.1/stream.ts',
);

void main() {
  test('letterbox mapping rejects the bars and clamps dragged edges', () {
    const viewport = Size(400, 400);
    const remote = Size(200, 100);

    expect(
      mapPointerToRemote(
        viewport: viewport,
        remote: remote,
        localPosition: const Offset(200, 200),
      ),
      const Offset(100, 50),
    );
    expect(
      mapPointerToRemote(
        viewport: viewport,
        remote: remote,
        localPosition: const Offset(20, 20),
      ),
      isNull,
    );
    expect(
      mapPointerToRemote(
        viewport: viewport,
        remote: remote,
        localPosition: const Offset(500, 500),
        clamp: true,
      ),
      const Offset(199, 99),
    );
  });

  testWidgets('multi-button pointer changes stay single-bit and ordered', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(1, PointerDeviceKind.mouse);

    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(20, 20)),
    );
    await tester.sendEventToBinding(
      pointer.down(
        origin + const Offset(100, 200),
        buttons: kPrimaryButton | kSecondaryButton,
      ),
    );
    await tester.pump();

    expect(api.pointerEvents.map((event) => event.phase), [
      RemotePointerPhase.down,
      RemotePointerPhase.down,
    ]);
    expect(api.pointerEvents.map((event) => event.changedButton), [
      kPrimaryButton,
      kSecondaryButton,
    ]);
    expect(api.pointerEvents.map((event) => event.buttons), [
      kPrimaryButton,
      kPrimaryButton | kSecondaryButton,
    ]);
    expect(api.pointerEvents.map((event) => (event.x, event.y)), [
      (50, 50),
      (50, 50),
    ]);

    await tester.sendEventToBinding(
      pointer.move(origin + const Offset(500, 500), buttons: kSecondaryButton),
    );
    await tester.pump();

    final releasedAndMoved = api.pointerEvents.sublist(2);
    expect(releasedAndMoved.map((event) => event.phase), [
      RemotePointerPhase.up,
      RemotePointerPhase.move,
    ]);
    expect(releasedAndMoved.map((event) => event.changedButton), [
      kPrimaryButton,
      0,
    ]);
    expect(releasedAndMoved.map((event) => event.buttons), [
      kSecondaryButton,
      kSecondaryButton,
    ]);
    expect(releasedAndMoved.map((event) => (event.x, event.y)), [
      (199, 99),
      (199, 99),
    ]);

    await tester.sendEventToBinding(pointer.up());
    await tester.pump();

    final finalUp = api.pointerEvents.last;
    expect(finalUp.phase, RemotePointerPhase.up);
    expect(finalUp.changedButton, kSecondaryButton);
    expect(finalUp.buttons, 0);
    expect((finalUp.x, finalUp.y), (199, 99));

    final releaseMovePointer = TestPointer(5, PointerDeviceKind.mouse, 5);
    await tester.sendEventToBinding(
      releaseMovePointer.addPointer(location: origin + const Offset(160, 220)),
    );
    await tester.sendEventToBinding(
      releaseMovePointer.down(origin + const Offset(160, 220)),
    );
    final beforeZeroButtonMove = api.pointerEvents.length;
    await tester.sendEventToBinding(
      releaseMovePointer.move(origin + const Offset(170, 230), buttons: 0),
    );
    await tester.pump();

    final zeroButtonEvents = api.pointerEvents.skip(beforeZeroButtonMove);
    expect(zeroButtonEvents.map((event) => event.phase), [
      RemotePointerPhase.up,
    ]);
    expect(zeroButtonEvents.single.changedButton, kPrimaryButton);
    expect(zeroButtonEvents.single.buttons, 0);

    final cancelPointer = TestPointer(2, PointerDeviceKind.mouse, 2);
    await tester.sendEventToBinding(
      cancelPointer.addPointer(location: origin + const Offset(180, 220)),
    );
    await tester.sendEventToBinding(
      cancelPointer.down(
        origin + const Offset(180, 220),
        buttons: kPrimaryButton | kSecondaryButton,
      ),
    );
    await tester.sendEventToBinding(cancelPointer.cancel());
    await tester.pump();

    final cancel = api.pointerEvents.last;
    expect(cancel.phase, RemotePointerPhase.cancel);
    expect(cancel.changedButton, 0);
    expect(cancel.buttons, 0);
    for (final event in api.pointerEvents) {
      if (event.phase == RemotePointerPhase.move) {
        expect(event.changedButton, 0);
      } else if (event.phase == RemotePointerPhase.down ||
          event.phase == RemotePointerPhase.up) {
        expect(_isSingleBit(event.changedButton), isTrue);
      }
    }
  });

  testWidgets('held mouse reentry sends drag moves without hover events', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(7, PointerDeviceKind.mouse, 7);
    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(20, 20)),
    );
    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(100, 200)),
    );
    await tester.sendEventToBinding(
      pointer.move(origin + const Offset(500, 500)),
    );
    await tester.sendEventToBinding(
      pointer.move(origin + const Offset(120, 220)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.pump();
    expect(api.pointerEvents.map((event) => event.phase), [
      RemotePointerPhase.down,
      RemotePointerPhase.move,
      RemotePointerPhase.move,
      RemotePointerPhase.up,
    ]);
    expect(api.pointerEvents.last.buttons, 0);
    await tester.sendEventToBinding(pointer.removePointer());
  });

  testWidgets('hover and wheel preserve Flutter logical deltas', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(3, PointerDeviceKind.mouse);

    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(20, 20)),
    );
    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(100, 200)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.sendEventToBinding(
      pointer.hover(origin + const Offset(120, 220)),
    );
    await tester.pump();

    expect(api.pointerEvents.map((event) => event.phase), [
      RemotePointerPhase.down,
      RemotePointerPhase.up,
      RemotePointerPhase.hoverEnter,
      RemotePointerPhase.hoverMove,
    ]);
    expect(
      api.pointerEvents.skip(2).map((event) => (event.x, event.y)).toList(),
      [(60, 60), (60, 60)],
    );

    await tester.sendEventToBinding(pointer.scroll(const Offset(3.5, -8.25)));
    await tester.pump();

    expect(api.scrollEvents, hasLength(1));
    expect(api.scrollEvents.single.horizontal, 3.5);
    expect(api.scrollEvents.single.vertical, -8.25);
    expect((api.scrollEvents.single.x, api.scrollEvents.single.y), (60, 60));

    await tester.sendEventToBinding(
      pointer.hover(origin + const Offset(300, 350)),
    );
    await tester.pump();

    final exit = api.pointerEvents.last;
    expect(exit.phase, RemotePointerPhase.hoverExit);
    expect((exit.x, exit.y), (150, 99));
  });

  testWidgets('keyboard sends HID, logical key, repeat, and Home intent', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    surfaceKey.currentState!.requestFocus();
    await tester.pump();

    await tester.sendKeyDownEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.sendKeyRepeatEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.sendKeyUpEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.pump();

    expect(api.keyboardEvents.map((event) => event.phase), [
      RemoteKeyboardPhase.down,
      RemoteKeyboardPhase.repeat,
      RemoteKeyboardPhase.up,
    ]);
    expect(api.keyboardEvents.map((event) => event.logicalKey).toSet(), {
      LogicalKeyboardKey.keyA.keyId,
    });
    expect(api.keyboardEvents.map((event) => event.physicalKey).toSet(), {
      PhysicalKeyboardKey.keyA.usbHidUsage,
    });

    await tester.sendKeyDownEvent(
      LogicalKeyboardKey.home,
      physicalKey: PhysicalKeyboardKey.home,
    );
    await tester.sendKeyUpEvent(
      LogicalKeyboardKey.home,
      physicalKey: PhysicalKeyboardKey.home,
    );
    await tester.pump();

    final home = api.keyboardEvents[3];
    expect(home.phase, RemoteKeyboardPhase.down);
    expect(home.logicalKey, LogicalKeyboardKey.home.keyId);
    expect(home.physicalKey, PhysicalKeyboardKey.home.usbHidUsage);
  });

  testWidgets('pointer click on the surface captures keyboard input', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(9, PointerDeviceKind.mouse);

    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(20, 20)),
    );
    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(100, 200)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.pump();

    expect(api.pointerEvents, isNotEmpty);
    expect(
      tester.binding.focusManager.primaryFocus?.debugLabel,
      'remote-input-surface',
    );

    await tester.sendKeyDownEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.sendKeyUpEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.pump();

    expect(api.keyboardEvents.map((event) => event.phase), [
      RemoteKeyboardPhase.down,
      RemoteKeyboardPhase.up,
    ]);
    expect(api.keyboardEvents.map((event) => event.logicalKey).toSet(), {
      LogicalKeyboardKey.keyA.keyId,
    });
  });

  testWidgets('child focus cannot consume captured keyboard input', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final childFocus = FocusNode(debugLabel: 'remote-video-child');
    addTearDown(childFocus.dispose);
    final surfaceKey = await _pumpSurface(
      tester,
      api,
      child: Focus(
        focusNode: childFocus,
        onKeyEvent: (node, event) => KeyEventResult.handled,
        child: const SizedBox.expand(),
      ),
    );
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(10, PointerDeviceKind.mouse);

    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(20, 20)),
    );
    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(100, 200)),
    );
    await tester.sendEventToBinding(pointer.up());
    childFocus.requestFocus();
    await tester.pump();

    expect(tester.binding.focusManager.primaryFocus, childFocus);
    await tester.sendKeyDownEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.sendKeyUpEvent(
      LogicalKeyboardKey.keyA,
      physicalKey: PhysicalKeyboardKey.keyA,
    );
    await tester.pump();

    expect(api.keyboardEvents.map((event) => event.phase), [
      RemoteKeyboardPhase.down,
      RemoteKeyboardPhase.up,
    ]);
  });

  testWidgets('captured Escape does not invoke the local parent shortcut', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    var localEscapes = 0;
    final surfaceKey = await _pumpSurface(
      tester,
      api,
      onEscape: () => localEscapes++,
    );
    surfaceKey.currentState!.requestFocus();
    await tester.pump();

    await tester.sendKeyEvent(LogicalKeyboardKey.escape);
    await tester.pump();
    expect(localEscapes, 0);
    expect(api.keyboardEvents.map((event) => event.phase), [
      RemoteKeyboardPhase.down,
      RemoteKeyboardPhase.up,
    ]);
    expect(
      api.keyboardEvents.every(
        (event) => event.logicalKey == LogicalKeyboardKey.escape.keyId,
      ),
      isTrue,
    );

    await surfaceKey.currentState!.releaseInput();
    await tester.pump();
    await tester.sendKeyEvent(LogicalKeyboardKey.escape);
    await tester.pump();
    expect(localEscapes, 1);
    expect(api.keyboardEvents, hasLength(2));
  });

  testWidgets('disconnect drops local drag and accepts a new gesture', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(20, PointerDeviceKind.mouse);
    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(100, 200)),
    );
    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(100, 200)),
    );
    await tester.pump();
    expect(api.pointerEvents.last.phase, RemotePointerPhase.down);
    final beforeDisconnect = api.pointerEvents.length;

    surfaceKey.currentState!.resetAfterDisconnect();
    await tester.pump();
    await tester.sendEventToBinding(
      pointer.move(origin + const Offset(120, 210)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.pump();
    expect(api.pointerEvents, hasLength(beforeDisconnect));
    expect(api.releaseCount, 0);

    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(130, 210)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.pump();
    expect(
      api.pointerEvents.skip(beforeDisconnect).map((event) => event.phase),
      [RemotePointerPhase.down, RemotePointerPhase.up],
    );
  });

  testWidgets('Alt+Shift exits capture and stops hover and wheel input', (
    tester,
  ) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    final origin = tester.getTopLeft(find.byKey(surfaceKey));
    final pointer = TestPointer(4, PointerDeviceKind.mouse);

    await tester.sendEventToBinding(
      pointer.addPointer(location: origin + const Offset(20, 20)),
    );
    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(100, 200)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.sendEventToBinding(
      pointer.hover(origin + const Offset(120, 220)),
    );
    await tester.pump();
    final pointerCount = api.pointerEvents.length;

    await tester.sendKeyDownEvent(
      LogicalKeyboardKey.altLeft,
      physicalKey: PhysicalKeyboardKey.altLeft,
    );
    await tester.sendKeyDownEvent(
      LogicalKeyboardKey.shiftLeft,
      physicalKey: PhysicalKeyboardKey.shiftLeft,
    );
    await tester.pump();
    await tester.sendKeyUpEvent(
      LogicalKeyboardKey.shiftLeft,
      physicalKey: PhysicalKeyboardKey.shiftLeft,
    );
    await tester.sendKeyUpEvent(
      LogicalKeyboardKey.altLeft,
      physicalKey: PhysicalKeyboardKey.altLeft,
    );
    await tester.pump();

    expect(api.releaseCount, 1);
    expect(surfaceKey.currentState, isNotNull);
    await tester.sendEventToBinding(
      pointer.hover(origin + const Offset(140, 240)),
    );
    await tester.sendEventToBinding(pointer.scroll(const Offset(12, 30)));
    await tester.pump();
    expect(api.pointerEvents, hasLength(pointerCount));
    expect(api.scrollEvents, isEmpty);

    await tester.sendEventToBinding(
      pointer.down(origin + const Offset(140, 240)),
    );
    await tester.sendEventToBinding(pointer.up());
    await tester.sendEventToBinding(
      pointer.hover(origin + const Offset(160, 260)),
    );
    await tester.sendEventToBinding(pointer.scroll(const Offset(7, -11)));
    await tester.pump();

    expect(api.pointerEvents.skip(pointerCount).map((event) => event.phase), [
      RemotePointerPhase.down,
      RemotePointerPhase.up,
      RemotePointerPhase.hoverEnter,
      RemotePointerPhase.hoverMove,
    ]);
    expect(api.scrollEvents, hasLength(1));
    expect(api.scrollEvents.single.horizontal, 7);
    expect(api.scrollEvents.single.vertical, -11);
  });

  testWidgets('losing focus releases captured input', (tester) async {
    final api = _RecordingRemoteApi();
    final surfaceKey = await _pumpSurface(tester, api);
    surfaceKey.currentState!.requestFocus();
    await tester.pump();

    FocusManager.instance.primaryFocus?.unfocus();
    await tester.pump();

    expect(api.releaseCount, 1);
  });
}

bool _isSingleBit(int value) => value != 0 && (value & (value - 1)) == 0;

Future<GlobalKey<RemoteInputSurfaceState>> _pumpSurface(
  WidgetTester tester,
  _RecordingRemoteApi api, {
  Widget child = const ColoredBox(color: Colors.black),
  VoidCallback? onEscape,
}) async {
  final surfaceKey = GlobalKey<RemoteInputSurfaceState>();
  await tester.pumpWidget(
    MaterialApp(
      home: Scaffold(
        body: Center(
          child: SizedBox(
            width: 400,
            height: 400,
            child: CallbackShortcuts(
              bindings: {
                const SingleActivator(LogicalKeyboardKey.escape): ?onEscape,
              },
              child: RemoteInputSurface(
                key: surfaceKey,
                session: _session,
                api: api,
                onError: api.errors.add,
                child: child,
              ),
            ),
          ),
        ),
      ),
    ),
  );
  return surfaceKey;
}

class _RecordingRemoteApi implements RemoteDesktopApi {
  final List<RemotePointerIntent> pointerEvents = [];
  final List<RemoteScrollIntent> scrollEvents = [];
  final List<RemoteKeyboardIntent> keyboardEvents = [];
  final List<Object> errors = [];
  int releaseCount = 0;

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
  Future<void> pointer(String sessionId, RemotePointerIntent intent) async {
    pointerEvents.add(intent);
  }

  @override
  Future<void> scroll(String sessionId, RemoteScrollIntent intent) async {
    scrollEvents.add(intent);
  }

  @override
  Future<void> keyboard(String sessionId, RemoteKeyboardIntent intent) async {
    keyboardEvents.add(intent);
  }

  @override
  Future<void> releaseInput(String sessionId) async {
    releaseCount++;
  }

  @override
  Stream<RemoteCoreException> watchInputErrors(String sessionId) =>
      const Stream.empty();

  @override
  Future<void> closeSession(String sessionId) async {}
}
