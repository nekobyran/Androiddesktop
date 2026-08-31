import 'package:file_selector/file_selector.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:androiddesktop_remote/src/shared/platform/app_file_picker_platform.dart';
import 'package:androiddesktop_remote/src/shared/platform/app_open_with_platform.dart';
import 'package:androiddesktop_remote/src/shared/widgets/app_file_picker.dart';
import 'package:androiddesktop_remote/src/shared/widgets/app_open_with.dart';

class _FakeFilePickerPlatform implements AppFilePickerPlatform {
  _FakeFilePickerPlatform(this.selected);

  final XFile? selected;

  @override
  Future<XFile?> pickFile(List<XTypeGroup> acceptedTypeGroups) async =>
      selected;
}

class _FakeOpenWithPlatform implements AppOpenWithPlatform {
  final handlers = const <AppOpenWithEntry>[
    AppOpenWithEntry(id: 'editor', label: '编辑器', detail: 'example.editor'),
    AppOpenWithEntry(id: 'viewer', label: '查看器', detail: 'example.viewer'),
  ];

  String? openedPath;
  AppOpenWithEntry? openedHandler;

  @override
  Future<List<AppOpenWithEntry>> queryHandlers(String path) async => handlers;

  @override
  Future<void> openWith(String path, AppOpenWithEntry handler) async {
    openedPath = path;
    openedHandler = handler;
  }
}

void main() {
  testWidgets('AppFilePickerButton returns the selected XFile', (tester) async {
    final selected = XFile('C:/tmp/example.txt');
    XFile? received;

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: AppFilePickerButton(
            onChanged: (value) => received = value,
            platform: _FakeFilePickerPlatform(selected),
          ),
        ),
      ),
    );

    await tester.tap(find.text('选择文件'));
    await tester.pumpAndSettle();

    expect(received?.path, selected.path);
  });

  testWidgets('AppMoreWaysToOpenButton lists and invokes system handlers', (
    tester,
  ) async {
    final platform = _FakeOpenWithPlatform();
    const path = 'C:/tmp/example.txt';

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: AppMoreWaysToOpenButton(path: path, platform: platform),
        ),
      ),
    );

    await tester.tap(find.text('更多方式打开'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.text('编辑器'), findsOneWidget);
    expect(find.text('查看器'), findsOneWidget);

    await tester.tap(find.text('编辑器'));
    await tester.pumpAndSettle();

    expect(platform.openedPath, path);
    expect(platform.openedHandler?.id, 'editor');
  });
}
