import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

void main() {
  test('pages and reusable widgets stay on the thin Dart presentation side', () {
    final roots = <Directory>[
      Directory('lib/src/pages'),
      Directory('lib/src/shared/widgets'),
      Directory('lib/pages'),
      Directory('lib/shared/widgets'),
    ];
    final violations = <String>[];

    for (final root in roots.where((directory) => directory.existsSync())) {
      for (final entity in root.listSync(recursive: true)) {
        if (entity is! File || !entity.path.endsWith('.dart')) continue;
        final source = entity.readAsStringSync();
        final forbidden = <String>[
          "import 'dart:io'",
          'import "dart:io"',
          "import 'dart:ffi'",
          'import "dart:ffi"',
          'MethodChannel(',
          'EventChannel(',
        ];
        for (final token in forbidden) {
          if (source.contains(token)) {
            violations.add('${entity.path}: $token');
          }
        }
      }
    }

    for (final path in const [
      'lib/src/shared/app_escape_dispatcher.dart',
      'lib/src/shared/platform/app_file_picker_platform.dart',
      'lib/src/shared/platform/app_open_with_platform.dart',
      'lib/src/shared/widgets/app_file_picker.dart',
      'lib/src/shared/widgets/app_open_with.dart',
    ]) {
      if (File(path).existsSync()) {
        violations.add('$path: local flutter_design bypass');
      }
    }

    expect(
      violations,
      isEmpty,
      reason:
          'Pages/widgets must stay presentation-only. Move OS/FFI/channel side effects into shared/platform or shell adapters.',
    );
  });

  test('remote session presentation uses flutter_design standard controls', () {
    final source = File(
      'lib/src/pages/home/remote_session_pane.dart',
    ).readAsStringSync();

    expect(source, contains("package:flutter_design/flutter_design.dart"));
    expect(source, contains('AppMasterDetailPaneHeader('));
    expect(source, contains('AppVideoPlayer('));
    expect(
      source,
      isNot(contains('return Card(')),
      reason:
          'The remote session pane must not bypass the standard control surface with a local Card shell.',
    );
  });

  test('desktop window shell uses the flutter_design control directly', () {
    final source = File('lib/src/app.dart').readAsStringSync();

    expect(source, contains("package:flutter_design/flutter_design.dart"));
    expect(source, contains('design.AppWindowsShell('));
    expect(source, isNot(contains('shared/windows_app_shell.dart')));
    expect(source, isNot(contains('shared/window_chrome.dart')));
  });

  test('desktop interop dependencies stay on flutter_design', () {
    final pubspec = File('pubspec.yaml').readAsStringSync();
    expect(pubspec, isNot(contains('file_selector:')));
  });
}
