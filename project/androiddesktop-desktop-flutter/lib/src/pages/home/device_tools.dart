import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../shared/platform/android_app_launcher.dart';
import '../../shared/platform/remote_core_bridge.dart';
import 'desktop_window.dart';

class DeviceToolsDialog extends StatefulWidget {
  const DeviceToolsDialog({
    super.key,
    required this.close,
    required this.device,
    required this.api,
    this.usbSerial,
    this.initialTab = 0,
  });
  final RemoteDeviceView device;
  final RemoteAppApi api;
  final String? usbSerial;
  final VoidCallback close;
  final int initialTab;

  @override
  State<DeviceToolsDialog> createState() => _DeviceToolsDialogState();
}

class _DeviceToolsDialogState extends State<DeviceToolsDialog> {
  final _launcher = const AndroidAppLauncher();
  late Future<List<RemoteAndroidApp>> _apps;
  late Future<List<HostWindowView>> _windows;
  late Future<List<HostShareView>> _shares;
  String? _shortcutResult;
  bool _shortcutFailed = false;
  bool _shortcutNeedsFolder = false;
  RemoteAndroidApp? _shortcutApp;

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  void _refresh() {
    _apps = widget.api.listAndroidApps(widget.device.id);
    _windows = widget.api.listHostWindows();
    _shares = widget.api.hostWindowStatus();
  }

  /// Reports the shortcut outcome in-dialog. The dialog already covers the
  /// window, so a SnackBar outside the modal is not readable here.
  Future<void> _createShortcut(
    RemoteAndroidApp app, {
    String? directory,
  }) async {
    setState(() {
      _shortcutApp = app;
      _shortcutResult = '正在创建桌面快捷方式…';
      _shortcutFailed = false;
      _shortcutNeedsFolder = false;
    });
    try {
      final path = await _launcher.createShortcut(
        _launch(app),
        app,
        directory: directory,
      );
      if (!mounted) return;
      setState(() {
        _shortcutResult = '已创建桌面快捷方式：$path';
        _shortcutFailed = false;
        _shortcutNeedsFolder = false;
      });
    } on PlatformException catch (error) {
      if (!mounted) return;
      final denied = error.code == 'SHORTCUT_ACCESS_DENIED';
      final location = directory == null ? '桌面' : '所选文件夹';
      setState(() {
        _shortcutResult = denied
            ? '$location写入被系统拒绝，请换一个可写文件夹：${error.message}'
            : '创建桌面快捷方式失败：${error.message}';
        _shortcutFailed = true;
        _shortcutNeedsFolder = denied;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _shortcutResult = '创建桌面快捷方式失败：$error';
        _shortcutFailed = true;
      });
    }
  }

  Future<void> _pickShortcutFolder() async {
    final app = _shortcutApp;
    if (app == null) return;
    try {
      final directory = await _launcher.pickShortcutDirectory();
      if (directory == null || directory.isEmpty) return;
      await _createShortcut(app, directory: directory);
    } on PlatformException catch (error) {
      if (!mounted) return;
      setState(() {
        _shortcutResult = '选择保存位置失败：${error.code} ${error.message}';
        _shortcutFailed = true;
      });
    }
  }

  Widget _shortcutResultCard(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final background = _shortcutFailed
        ? scheme.errorContainer
        : scheme.secondaryContainer;
    final foreground = _shortcutFailed
        ? scheme.onErrorContainer
        : scheme.onSecondaryContainer;
    return Material(
      color: background,
      borderRadius: BorderRadius.circular(12),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 8, 4, 8),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Icon(
              _shortcutFailed
                  ? Icons.error_outline_rounded
                  : Icons.check_circle_outline_rounded,
              size: 20,
              color: foreground,
            ),
            const SizedBox(width: 8),
            Expanded(
              child: SelectableText(
                _shortcutResult ?? '',
                style: TextStyle(color: foreground),
              ),
            ),
            if (_shortcutNeedsFolder)
              TextButton(
                onPressed: _pickShortcutFolder,
                child: const Text('选择保存位置'),
              ),
            IconButton(
              tooltip: '关闭',
              visualDensity: VisualDensity.compact,
              iconSize: 18,
              onPressed: () => setState(() => _shortcutResult = null),
              icon: Icon(Icons.close_rounded, color: foreground),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _action(Future<void> Function() action) async {
    try {
      await action();
      if (mounted) setState(_refresh);
    } catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(
          context,
        ).showSnackBar(SnackBar(content: Text(error.toString())));
      }
    }
  }

  AndroidAppLaunch _launch(RemoteAndroidApp app) => AndroidAppLaunch(
    widget.device.id,
    app.package,
    app.user,
    usbSerial: widget.usbSerial,
  );

  @override
  Widget build(BuildContext context) => DefaultTabController(
    length: 2,
    initialIndex: widget.initialTab,
    child: DesktopWindowContent(
      width: 640,
      bounded: true,
      title: Text(widget.device.name),
      content: SizedBox(
        width: 600,
        height: 500,
        child: Column(
          children: [
            if (_shortcutResult != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
                child: _shortcutResultCard(context),
              ),
            const TabBar(
              tabs: [
                Tab(text: 'Android 应用'),
                Tab(text: '共享本机窗口'),
              ],
            ),
            Expanded(
              child: TabBarView(
                children: [
                  FutureBuilder<List<RemoteAndroidApp>>(
                    future: _apps,
                    builder: (context, snapshot) {
                      if (snapshot.hasError) {
                        return Center(child: Text('读取应用失败：${snapshot.error}'));
                      }
                      if (!snapshot.hasData) {
                        return const Center(child: CircularProgressIndicator());
                      }
                      final apps = snapshot.data!;
                      if (apps.isEmpty) {
                        return const Center(child: Text('没有可启动的应用'));
                      }
                      return ListView.builder(
                        itemCount: apps.length,
                        itemBuilder: (context, index) {
                          final app = apps[index];
                          return ListTile(
                            title: GestureDetector(
                              behavior: HitTestBehavior.opaque,
                              onDoubleTap: () =>
                                  _action(() => _launcher.open(_launch(app))),
                              child: Text(app.label),
                            ),
                            subtitle: Text('${app.package} · 用户 ${app.user}'),
                            trailing: Wrap(
                              children: [
                                IconButton(
                                  tooltip: '创建桌面快捷方式',
                                  icon: const Icon(Icons.shortcut_rounded),
                                  onPressed: () => _createShortcut(app),
                                ),
                                IconButton(
                                  tooltip: '在独立窗口打开',
                                  icon: const Icon(Icons.open_in_new_rounded),
                                  onPressed: () => _action(
                                    () => _launcher.open(_launch(app)),
                                  ),
                                ),
                              ],
                            ),
                          );
                        },
                      );
                    },
                  ),
                  FutureBuilder<List<HostWindowView>>(
                    future: _windows,
                    builder: (context, windowSnapshot) =>
                        FutureBuilder<List<HostShareView>>(
                          future: _shares,
                          builder: (context, shareSnapshot) {
                            if (windowSnapshot.hasError ||
                                shareSnapshot.hasError) {
                              return Center(
                                child: Text(
                                  '读取窗口失败：'
                                  '${windowSnapshot.error ?? shareSnapshot.error}',
                                ),
                              );
                            }
                            if (!windowSnapshot.hasData ||
                                !shareSnapshot.hasData) {
                              return const Center(
                                child: CircularProgressIndicator(),
                              );
                            }
                            final windows = windowSnapshot.data!;
                            final deviceShares = shareSnapshot.data!
                                .where((s) => s.deviceId == widget.device.id)
                                .toList(growable: false);
                            final sharesByWindow = <int, HostShareView>{};
                            for (final share in deviceShares) {
                              final previous = sharesByWindow[share.windowId];
                              if (previous == null ||
                                  share.running ||
                                  !previous.running) {
                                sharesByWindow[share.windowId] = share;
                              }
                            }
                            final listedWindowIds = windows
                                .map((window) => window.id)
                                .toSet();
                            final unlistedShares = deviceShares.where(
                              (share) =>
                                  !listedWindowIds.contains(share.windowId) &&
                                  (share.running || share.error != null),
                            );
                            return ListView(
                              children: [
                                if (windows.isEmpty)
                                  const ListTile(title: Text('没有可共享的窗口')),
                                for (final window in windows)
                                  _windowTile(
                                    window,
                                    sharesByWindow[window.id],
                                  ),
                                for (final share in unlistedShares)
                                  ListTile(
                                    leading: const Icon(
                                      Icons.screen_share_rounded,
                                    ),
                                    title: Text('共享窗口 ${share.windowId}'),
                                    subtitle: Text(
                                      share.error != null
                                          ? '共享失败：${share.error}'
                                          : '正在共享',
                                    ),
                                    trailing: share.running
                                        ? TextButton(
                                            onPressed: () => _action(
                                              () => widget.api.stopHostWindow(
                                                share.shareId,
                                              ),
                                            ),
                                            child: const Text('停止'),
                                          )
                                        : null,
                                  ),
                              ],
                            );
                          },
                        ),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => setState(_refresh),
          child: const Text('刷新'),
        ),
        TextButton(
          onPressed: widget.close,
          child: const Text('关闭'),
        ),
      ],
    ),
  );

  Widget _windowTile(HostWindowView window, HostShareView? share) {
    final running = share?.running ?? false;
    final error = share?.error;
    return ListTile(
      title: Text(window.title),
      subtitle: Text(
        error != null
            ? '共享失败：$error'
            : running
            ? '共享中 · ${window.width} × ${window.height}'
            : '${window.width} × ${window.height}',
      ),
      trailing: running
          ? TextButton(
              onPressed: () =>
                  _action(() => widget.api.stopHostWindow(share!.shareId)),
              child: const Text('停止'),
            )
          : FilledButton.tonal(
              onPressed: () => _action(() async {
                await widget.api.startHostWindow(widget.device.id, window.id);
              }),
              child: const Text('共享'),
            ),
    );
  }
}
