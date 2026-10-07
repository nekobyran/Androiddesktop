import 'package:flutter/material.dart';
import 'package:flutter_design/flutter_design.dart';
import 'package:flutter_test/flutter_test.dart';

class _FakeFileBrowserPlatform implements AppFileBrowserPlatform {
  const _FakeFileBrowserPlatform();

  static const root = r'C:\tmp';
  static const file = AppFileEntry(
    path: r'C:\tmp\example.txt',
    name: 'example.txt',
    isDirectory: false,
    size: 3,
  );

  @override
  Future<String> initialDirectory() async => root;

  @override
  Future<List<String>> rootDirectories() async => const [root];

  @override
  Future<List<AppFileEntry>> listDirectory(String path) async => const [file];

  @override
  String? parentDirectory(String path) => null;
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
  testWidgets('flutter_design AppFilePickerButton returns the selected file', (
    tester,
  ) async {
    AppFileEntry? received;

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: AppFilePickerButton(
            onChanged: (value) => received = value,
            browser: const _FakeFileBrowserPlatform(),
          ),
        ),
      ),
    );

    await tester.tap(find.text('选择文件'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('example.txt'));
    await tester.pump();
    await tester.tap(find.text('选择'));
    await tester.pumpAndSettle();

    expect(received?.path, _FakeFileBrowserPlatform.file.path);
  });

  testWidgets('flutter_design AppMoreWaysToOpenButton invokes handlers', (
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
