import 'dart:async';

import 'package:androiddesktop_remote/src/pages/home/remote_live_stream.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('EOF reopens the current relay and stops after disposal', (
    tester,
  ) async {
    final opened = <String>[];
    final errors = <Object>[];
    final stream = RemoteLiveStream(
      open: (uri) async => opened.add(uri),
      onError: errors.add,
    );

    stream.load('http://127.0.0.1:1/remote.ts');
    await tester.pump();
    stream.onCompleted(true);
    stream.onCompleted(true);
    await tester.pump(const Duration(seconds: 1));
    expect(opened, [
      'http://127.0.0.1:1/remote.ts',
      'http://127.0.0.1:1/remote.ts',
    ]);

    stream.onCompleted(true);
    stream.load('http://127.0.0.1:2/remote.ts');
    await tester.pump(const Duration(seconds: 1));
    expect(opened.last, 'http://127.0.0.1:2/remote.ts');
    expect(opened, hasLength(3));

    stream.onCompleted(true);
    stream.dispose();
    await tester.pump(const Duration(seconds: 1));
    expect(opened, hasLength(3));
    expect(errors, isEmpty);
  });

  testWidgets('relay open errors are reported', (tester) async {
    final errors = <Object>[];
    final stream = RemoteLiveStream(
      open: (_) async => throw StateError('stream failed'),
      onError: errors.add,
    );
    stream.load('http://127.0.0.1:1/remote.ts');
    await tester.pump();
    expect(errors.single, isA<StateError>());
    stream.dispose();
  });

  testWidgets('player errors retry and are reported again after playback', (
    tester,
  ) async {
    final opened = <String>[];
    final errors = <Object>[];
    final stream = RemoteLiveStream(
      open: (uri) async => opened.add(uri),
      onError: errors.add,
    );
    stream.load('http://127.0.0.1:1/remote.ts');
    await tester.pump();
    stream.onPlayerError('unavailable');
    stream.onPlayerError('unavailable');
    expect(errors, ['unavailable']);
    await tester.pump(const Duration(seconds: 1));
    expect(opened, hasLength(2));

    stream.onPosition(const Duration(milliseconds: 1));
    stream.onPlayerError('unavailable');
    expect(errors, ['unavailable', 'unavailable']);
    stream.dispose();
    await tester.pump(const Duration(seconds: 1));
    expect(opened, hasLength(2));
  });

  testWidgets('a replacement waits for an earlier pending open', (
    tester,
  ) async {
    final pending = Completer<void>();
    final opened = <String>[];
    final stream = RemoteLiveStream(
      open: (uri) async {
        opened.add(uri);
        if (opened.length == 1) await pending.future;
      },
      onError: (error) => fail('unexpected open error: $error'),
    );
    stream.load('old');
    await tester.pump();
    stream.load('new');
    await tester.pump();
    expect(opened, ['old']);
    pending.complete();
    await tester.pump();
    expect(opened, ['old', 'new']);
    stream.dispose();
  });
}
