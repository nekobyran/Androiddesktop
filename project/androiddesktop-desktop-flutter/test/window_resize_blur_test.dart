import 'package:androiddesktop_remote/src/shared/platform/window_resize_platform.dart';
import 'package:androiddesktop_remote/src/shared/window_resize_blur.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  Future<void> sendResize(WidgetTester tester, bool active) async {
    final message = const StandardMethodCodec().encodeMethodCall(
      MethodCall('resize', <String, Object?>{'active': active}),
    );
    await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
      WindowsResizeContract.channelName,
      message,
      (_) {},
    );
  }

  testWidgets('frosts the window for the duration of a native resize session', (
    tester,
  ) async {
    final bridge = WindowResizeBridge(
      channel: const MethodChannel(WindowsResizeContract.channelName),
      supported: true,
    );
    await tester.pumpWidget(
      MaterialApp(
        home: WindowResizeBlurHost(
          bridge: bridge,
          child: const Text('window content'),
        ),
      ),
    );

    expect(find.byType(ImageFiltered), findsNothing);

    await sendResize(tester, true);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 200));
    expect(find.byType(ImageFiltered), findsOneWidget);
    expect(find.text('window content'), findsOneWidget);

    await sendResize(tester, false);
    await tester.pumpAndSettle();
    expect(find.byType(ImageFiltered), findsNothing);
    expect(find.text('window content'), findsOneWidget);
  });

  testWidgets('leaves non-Windows platforms untouched', (tester) async {
    final bridge = WindowResizeBridge(
      channel: const MethodChannel(WindowsResizeContract.channelName),
      supported: false,
    );
    await tester.pumpWidget(
      MaterialApp(
        home: WindowResizeBlurHost(
          bridge: bridge,
          child: const Text('window content'),
        ),
      ),
    );

    await sendResize(tester, true);
    await tester.pump(const Duration(milliseconds: 200));
    expect(find.byType(ImageFiltered), findsNothing);
  });
}
