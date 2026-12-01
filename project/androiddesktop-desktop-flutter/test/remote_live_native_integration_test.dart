import 'dart:io';

import 'package:androiddesktop_remote/src/pages/home/remote_live_stream.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:media_kit/media_kit.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final fixtureDir =
      Platform.environment['ANDROIDDESKTOP_REMOTE_NATIVE_FIXTURE'];
  final mpvLibrary = Platform.environment['ANDROIDDESKTOP_REMOTE_MPV'];
  final combinedUri =
      Platform.environment['ANDROIDDESKTOP_REMOTE_COMBINED_URI'];
  final combinedMarker =
      Platform.environment['ANDROIDDESKTOP_REMOTE_COMBINED_MARKER'];

  test(
    'native player recovers after an interrupted relay and opens changed video',
    () async {
      MediaKit.ensureInitialized(libmpv: mpvLibrary);
      final landscape = await File('$fixtureDir/landscape.ts').readAsBytes();
      final portrait = await File('$fixtureDir/portrait.ts').readAsBytes();
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      var requests = 0;
      final serverSubscription = server.listen((request) async {
        requests++;
        request.response.headers.contentType = ContentType('video', 'mp2t');
        request.response.headers.chunkedTransferEncoding = false;
        request.response.persistentConnection = false;
        if (requests != 2 && requests != 3) {
          request.response.add(requests == 1 ? landscape : portrait);
        }
        await request.response.close();
      });
      final player = Player();
      final native = player.platform as NativePlayer;
      // VideoController normally enables video decoding; the headless fixture
      // uses mpv's null output and enables the same decoder without a window.
      await native.setProperty('vid', 'auto');
      final errors = <String>[];
      final completions = <bool>[];
      final live = RemoteLiveStream(
        open: (uri) async {
          await native.command(['loadfile', uri, 'replace']);
          await player.play();
        },
        onError: (error) => errors.add('$error'),
      );
      final errorSubscription = player.stream.error.listen(live.onPlayerError);
      final positionSubscription = player.stream.position.listen(
        live.onPosition,
      );
      final completionSubscription = player.stream.completed.listen((value) {
        completions.add(value);
        live.onCompleted(value);
      });
      try {
        live.load('http://127.0.0.1:${server.port}/remote.ts');
        await _eventually(
          () =>
              player.state.width == 160 &&
              player.state.position.inMilliseconds > 300,
          'initial decoded video',
          () =>
              'requests=$requests width=${player.state.width} '
              'position=${player.state.position} errors=$errors',
        );
        await _eventually(
          () =>
              requests >= 4 &&
              player.state.width == 120 &&
              player.state.position.inMilliseconds > 300,
          'resumed decoded video',
          () =>
              'requests=$requests completed=$completions errors=$errors '
              'position=${player.state.position} buffering=${player.state.buffering}',
        );
      } finally {
        live.dispose();
        await completionSubscription.cancel();
        await errorSubscription.cancel();
        await positionSubscription.cancel();
        await player.dispose();
        await serverSubscription.cancel();
        await server.close(force: true);
      }
    },
    skip: fixtureDir == null || mpvLibrary == null
        ? 'Requires the opt-in Windows native player fixture.'
        : false,
    timeout: const Timeout(Duration(seconds: 45)),
  );

  test(
    'native decoder follows a video geometry change on one HTTP connection',
    () async {
      MediaKit.ensureInitialized(libmpv: mpvLibrary);
      final landscape = await File('$fixtureDir/landscape.ts').readAsBytes();
      final portrait = await File(
        '$fixtureDir/portrait-offset.ts',
      ).readAsBytes();
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      var requests = 0;
      final serverSubscription = server.listen((request) async {
        requests++;
        request.response.headers.contentType = ContentType('video', 'mp2t');
        request.response.headers.chunkedTransferEncoding = false;
        request.response.persistentConnection = false;
        request.response.add(landscape);
        await request.response.flush();
        await Future<void>.delayed(const Duration(milliseconds: 250));
        request.response.add(portrait);
        await request.response.close();
      });
      final player = Player();
      final native = player.platform as NativePlayer;
      await native.setProperty('vid', 'auto');
      final widths = <int?>{};
      final widthSubscription = player.stream.width.listen(widths.add);
      try {
        await native.command([
          'loadfile',
          'http://127.0.0.1:${server.port}/remote.ts',
          'replace',
        ]);
        await player.play();
        await _eventually(
          () =>
              widths.contains(160) &&
              player.state.width == 120 &&
              player.state.position > const Duration(seconds: 3),
          'video after geometry change',
          () =>
              'requests=$requests widths=$widths '
              'position=${player.state.position}',
        );
        expect(requests, 1);
      } finally {
        await widthSubscription.cancel();
        await player.dispose();
        await serverSubscription.cancel();
        await server.close(force: true);
      }
    },
    skip: fixtureDir == null || mpvLibrary == null
        ? 'Requires the opt-in Windows native player fixture.'
        : false,
    timeout: const Timeout(Duration(seconds: 30)),
  );

  test(
    'native player automatically resumes the interrupted Rust relay',
    () async {
      MediaKit.ensureInitialized(libmpv: mpvLibrary);
      final player = Player();
      final native = player.platform as NativePlayer;
      await native.setProperty('vid', 'auto');
      var opens = 0;
      final errors = <String>[];
      final completions = <bool>[];
      final resumedPositions = <Duration>[];
      final live = RemoteLiveStream(
        open: (uri) async {
          opens++;
          await native.command(['loadfile', uri, 'replace']);
          await player.play();
        },
        onError: (error) => errors.add('$error'),
      );
      final errorSubscription = player.stream.error.listen(live.onPlayerError);
      final positionSubscription = player.stream.position.listen((position) {
        live.onPosition(position);
        if (opens >= 2 && player.state.width == 120) {
          resumedPositions.add(position);
        }
      });
      final completionSubscription = player.stream.completed.listen((value) {
        completions.add(value);
        live.onCompleted(value);
      });
      try {
        live.load(combinedUri!);
        await _eventually(
          () =>
              player.state.width == 160 &&
              player.state.position.inMilliseconds > 300,
          'initial Rust relay video',
          () =>
              'opens=$opens width=${player.state.width} '
              'position=${player.state.position} errors=$errors',
        );
        await File(combinedMarker!).writeAsString('decoded');
        await _eventually(
          () =>
              opens >= 2 &&
              player.state.width == 120 &&
              resumedPositions.any((position) => position.inMilliseconds > 300),
          'resumed Rust relay video',
          () =>
              'opens=$opens width=${player.state.width} '
              'position=${player.state.position} '
              'resumedPositions=$resumedPositions completed=$completions errors=$errors',
        );
        stdout.writeln(
          'rust-relay-player initial=160x120 resumed=120x160 opens=$opens',
        );
      } finally {
        live.dispose();
        await completionSubscription.cancel();
        await errorSubscription.cancel();
        await positionSubscription.cancel();
        await player.dispose();
      }
    },
    skip: combinedUri == null || combinedMarker == null || mpvLibrary == null
        ? 'Requires the opt-in native Rust relay fixture.'
        : false,
    timeout: const Timeout(Duration(seconds: 45)),
  );
}

Future<void> _eventually(
  bool Function() condition,
  String stage,
  String Function() diagnostics,
) async {
  final deadline = DateTime.now().add(const Duration(seconds: 20));
  while (DateTime.now().isBefore(deadline)) {
    if (condition()) return;
    await Future<void>.delayed(const Duration(milliseconds: 100));
  }
  fail('Timed out waiting for $stage: ${diagnostics()}');
}
