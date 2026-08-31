import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

void main() {
  test(
    'pages and reusable widgets stay on the thin Dart presentation side',
    () {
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

      final filePickerWidget = File(
        'lib/src/shared/widgets/app_file_picker.dart',
      ).readAsStringSync();
      if (filePickerWidget.contains('openFile(')) {
        violations.add('app_file_picker.dart: direct openFile(');
      }

      expect(
        violations,
        isEmpty,
        reason: 'Pages/widgets must stay presentation-only. Move OS/FFI/channel side effects into shared/platform or shell adapters.',
      );
    },
  );
}
