import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_design/flutter_design.dart';

import '../../shared/platform/remote_core_bridge.dart';
import 'device_tools.dart';
import 'remote_session_pane.dart';

/// Quality applied when a device card opens a new session. Native keeps the
/// device's own display size and refresh rate, so the mirror is pixel-exact
/// and runs at the source frame rate.
enum _SessionQuality { native, fullHd, hd }

extension on _SessionQuality {
  String get label => switch (this) {
    _SessionQuality.native => '原画 · 设备分辨率与刷新率',
    _SessionQuality.fullHd => '1080p · 60 FPS',
    _SessionQuality.hd => '720p · 60 FPS',
  };

  String get shortLabel => switch (this) {
    _SessionQuality.native => '原画',
    _SessionQuality.fullHd => '1080p',
    _SessionQuality.hd => '720p',
  };
}

class HomePage extends StatefulWidget {
  const HomePage({super.key, this.remoteApi, this.toastController});

  final RemoteDesktopApi? remoteApi;
  final AppToastController? toastController;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  late final RemoteDesktopApi _api;
  late final AppToastController _toastController;
  bool _ownsToastController = false;

  StreamSubscription<List<RemoteDeviceView>>? _discoverySubscription;
  late final AppLifecycleListener _discoveryLifecycle;
  List<RemoteDeviceView> _devices = const [];
  final List<RemoteSessionView> _sessions = [];
  final Set<String> _busyDeviceIds = {};
  final Set<String> _closingSessionIds = {};
  final Map<String, String> _connectionErrors = {};
  final Set<String> _usbDeviceIds = {};
  final Map<String, String> _usbSerials = {};
  final Map<String, RemoteDeviceView> _usbDevices = {};
  bool _directConnectBusy = false;
  bool _usbConnecting = false;
  RemoteDisplayMode _displayMode = RemoteDisplayMode.mirror;
  _SessionQuality _quality = _SessionQuality.native;
  String? _discoveryError;

  @override
  void initState() {
    super.initState();
    if (widget.toastController != null) {
      _toastController = widget.toastController!;
    } else {
      _toastController = AppToastController();
      _ownsToastController = true;
    }

    _api = widget.remoteApi ?? const RemoteCoreBridge();
    _discoverySubscription = _api.watchDevices().listen(
      _handleDevices,
      onError: _handleDiscoveryError,
    );
    _discoveryLifecycle = AppLifecycleListener(
      onStateChange: _updateDiscoveryVisibility,
    );
    final lifecycle = WidgetsBinding.instance.lifecycleState;
    if (lifecycle != null) _updateDiscoveryVisibility(lifecycle);
  }

  void _updateDiscoveryVisibility(AppLifecycleState state) {
    final subscription = _discoverySubscription;
    if (subscription == null) return;
    final visible =
        state == AppLifecycleState.resumed ||
        state == AppLifecycleState.inactive;
    if (visible && subscription.isPaused) {
      subscription.resume();
    } else if (!visible && !subscription.isPaused) {
      subscription.pause();
    }
  }

  @override
  void dispose() {
    _discoveryLifecycle.dispose();
    _discoverySubscription?.cancel();
    for (final session in _sessions) {
      unawaited(_disposeSession(session));
    }
    if (_ownsToastController) {
      _toastController.dispose();
    }
    super.dispose();
  }

  Future<void> _disposeSession(RemoteSessionView session) async {
    await _api.closeSession(session.id);
    await _disconnectUsb(session.deviceId);
  }

  Future<void> _disconnectUsb(String deviceId) async {
    final api = _api;
    if (api is RemoteUsbApi && _usbDeviceIds.contains(deviceId)) {
      await (api as RemoteUsbApi).disconnectUsb(deviceId);
      _usbDeviceIds.remove(deviceId);
      _usbSerials.remove(deviceId);
      _usbDevices.remove(deviceId);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    return Scaffold(
      backgroundColor: Colors.transparent,
      body: AppToastHost(
        controller: _toastController,
        child: SafeArea(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              _buildHeader(theme, scheme),
              _buildStatusStrip(theme, scheme),
              Expanded(
                child: _devices.isEmpty
                    ? _buildEmptyState(theme, scheme)
                    : _buildDeviceGrid(),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildHeader(ThemeData theme, ColorScheme scheme) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(28, 22, 20, 6),
      child: Row(
        children: [
          Icon(Icons.devices_rounded, color: scheme.primary, size: 30),
          const SizedBox(width: 14),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('设备', style: theme.textTheme.headlineSmall),
                const SizedBox(height: 4),
                Text(
                  '局域网与蓝牙 PAN 自动发现 · 点击卡片连接，按设备原生分辨率与源刷新率全屏出画',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: scheme.onSurfaceVariant,
                  ),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: _usbConnecting ? '正在连接 ADB' : 'USB / 无线调试连接',
            onPressed: _usbConnecting ? null : _connectUsb,
            icon: const Icon(Icons.usb_rounded),
          ),
          IconButton(
            tooltip: _directConnectBusy ? '正在直连' : '直连设备',
            onPressed: _directConnectBusy ? null : _connectDirectEndpoint,
            icon: _directConnectBusy
                ? const SizedBox(
                    width: 20,
                    height: 20,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  )
                : const Icon(Icons.add_link_rounded),
          ),
          IconButton(
            tooltip: '连接设置',
            onPressed: _showConnectionSettings,
            icon: const Icon(Icons.settings_rounded),
          ),
        ],
      ),
    );
  }

  Widget _buildStatusStrip(ThemeData theme, ColorScheme scheme) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(28, 0, 28, 6),
      child: Row(
        children: [
          SizedBox(
            width: 14,
            height: 14,
            child: CircularProgressIndicator(
              strokeWidth: 2,
              color: scheme.primary,
            ),
          ),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              _devices.isEmpty
                  ? '自动搜索局域网与蓝牙 PAN'
                  : '发现 ${_devices.length} 台设备 · ${_sessions.length} 个活跃会话',
              style: theme.textTheme.bodySmall?.copyWith(
                color: scheme.onSurfaceVariant,
              ),
            ),
          ),
          if (_discoveryError != null)
            Flexible(
              child: Text(
                _discoveryError!,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: theme.textTheme.bodySmall?.copyWith(color: scheme.error),
              ),
            ),
        ],
      ),
    );
  }

  Widget _buildEmptyState(ThemeData theme, ColorScheme scheme) {
    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 520),
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                Icons.cast_connected_rounded,
                size: 56,
                color: scheme.primary,
              ),
              const SizedBox(height: 20),
              Text('等待 Androiddesktop', style: theme.textTheme.headlineSmall),
              const SizedBox(height: 10),
              Text(
                '同一局域网或蓝牙 PAN 会自动发现设备。首次连接输入 Androiddesktop 显示的 6 位配对码；'
                '也可使用右上角的直连设备或 ADB（USB / 无线调试）连接。',
                textAlign: TextAlign.center,
                style: theme.textTheme.bodyLarge?.copyWith(
                  color: scheme.onSurfaceVariant,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildDeviceGrid() {
    return GridView.builder(
      padding: const EdgeInsets.fromLTRB(28, 8, 28, 28),
      gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
        maxCrossAxisExtent: 380,
        mainAxisExtent: 214,
        crossAxisSpacing: 16,
        mainAxisSpacing: 16,
      ),
      itemCount: _devices.length,
      itemBuilder: (context, index) => _buildDeviceCard(_devices[index]),
    );
  }

  Widget _buildDeviceCard(RemoteDeviceView device) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final connected = _sessions.any((session) => session.deviceId == device.id);
    final busy = _busyDeviceIds.contains(device.id);
    final pairingState = device.paired ? '已永久配对' : '等待 6 位配对码';
    final connectionError = _connectionErrors[device.id];
    final accent = connected || device.paired
        ? scheme.primary
        : scheme.onSurfaceVariant;

    return Card(
      elevation: 0,
      margin: EdgeInsets.zero,
      color: scheme.surfaceContainerLow,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(22),
        side: BorderSide(
          color: connected ? scheme.primary : scheme.outlineVariant,
          width: connected ? 1.4 : 1,
        ),
      ),
      child: InkWell(
        onTap: busy ? null : () => _handleCardTap(device),
        child: Padding(
          padding: const EdgeInsets.all(18),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  CircleAvatar(
                    radius: 21,
                    backgroundColor: scheme.primaryContainer,
                    child: Icon(
                      connected
                          ? Icons.desktop_windows_rounded
                          : device.paired
                          ? Icons.verified_user_rounded
                          : Icons.smartphone_rounded,
                      color: scheme.onPrimaryContainer,
                    ),
                  ),
                  const Spacer(),
                  if (busy)
                    const SizedBox(
                      width: 22,
                      height: 22,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  else ...[
                    if (device.paired)
                      PopupMenuButton<int>(
                        tooltip: '设备操作',
                        onSelected: (tab) => _showDeviceTools(device, tab),
                        itemBuilder: (_) => const [
                          PopupMenuItem(value: 0, child: Text('Android 应用')),
                          PopupMenuItem(value: 1, child: Text('共享本机窗口')),
                        ],
                      ),
                    IconButton(
                      tooltip: connected
                          ? '进入全屏'
                          : device.paired
                          ? '连接并全屏'
                          : '输入 6 位码永久配对',
                      onPressed: () => _handleCardTap(device),
                      icon: Icon(
                        connected
                            ? Icons.check_circle_rounded
                            : device.paired
                            ? Icons.link_rounded
                            : Icons.pin_rounded,
                        color: accent,
                      ),
                    ),
                  ],
                ],
              ),
              const SizedBox(height: 10),
              Text(
                device.name,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: theme.textTheme.titleMedium,
              ),
              const SizedBox(height: 4),
              Text(
                '${device.host}:${device.port}',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: theme.textTheme.bodySmall?.copyWith(
                  color: scheme.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              Text(
                '$pairingState · ${device.transport}',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: theme.textTheme.bodySmall?.copyWith(color: accent),
              ),
              if (connectionError != null) ...[
                const SizedBox(height: 6),
                Text(
                  connectionError,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: scheme.error,
                  ),
                ),
              ],
              const Spacer(),
              Row(
                children: [
                  Icon(
                    connected
                        ? Icons.fullscreen_rounded
                        : Icons.touch_app_rounded,
                    size: 16,
                    color: scheme.onSurfaceVariant,
                  ),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      connected
                          ? '已连接 · 点击进入全屏'
                          : device.paired
                          ? '点击连接并全屏'
                          : '点击输入配对码',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.labelMedium?.copyWith(
                        color: scheme.onSurfaceVariant,
                      ),
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  void _handleCardTap(RemoteDeviceView device) {
    if (_busyDeviceIds.contains(device.id)) return;
    final session = _sessions
        .where((candidate) => candidate.deviceId == device.id)
        .firstOrNull;
    if (session != null) {
      unawaited(_openSessionView(session));
      return;
    }
    unawaited(_connectFromUser(device));
  }

  Future<void> _openSessionView(RemoteSessionView session) async {
    if (!mounted) return;
    await Navigator.of(context).push<void>(
      MaterialPageRoute<void>(
        builder: (_) => PopScope(
          canPop: true,
          onPopInvokedWithResult: (didPop, _) {
            if (didPop) unawaited(_closeSession(session));
          },
          child: RemoteSessionPane(
            key: ValueKey(session.id),
            session: session,
            api: _api,
            autoFullscreen: true,
            onClose: () async {
              await _closeSession(session);
              if (mounted && Navigator.of(context).canPop()) {
                Navigator.of(context).pop();
              }
            },
            onError: _showError,
          ),
        ),
      ),
    );
  }

  Future<void> _showConnectionSettings() async {
    final result =
        await showAppMaterialDialog<(RemoteDisplayMode, _SessionQuality)>(
          context,
          builder: (dialogContext) => StatefulBuilder(
            builder: (context, setDialogState) {
              var mode = _displayMode;
              var quality = _quality;
              return AlertDialog(
                title: const Text('连接设置'),
                content: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 420),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      const Text('显示模式'),
                      const SizedBox(height: 8),
                      SegmentedButton<RemoteDisplayMode>(
                        segments: const [
                          ButtonSegment(
                            value: RemoteDisplayMode.mirror,
                            label: Text('镜像'),
                          ),
                          ButtonSegment(
                            value: RemoteDisplayMode.extend,
                            label: Text('扩展'),
                          ),
                        ],
                        selected: {mode},
                        onSelectionChanged: (value) =>
                            setDialogState(() => mode = value.first),
                      ),
                      const SizedBox(height: 18),
                      const Text('画质'),
                      const SizedBox(height: 8),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          for (final option in _SessionQuality.values)
                            ChoiceChip(
                              label: Text(option.shortLabel),
                              selected: quality == option,
                              onSelected: (_) =>
                                  setDialogState(() => quality = option),
                            ),
                        ],
                      ),
                      const SizedBox(height: 8),
                      Text(
                        quality.label,
                        style: Theme.of(context).textTheme.bodySmall,
                      ),
                      const SizedBox(height: 6),
                      const Text('原画使用设备原生分辨率与源刷新率；更改在下次连接时生效。'),
                    ],
                  ),
                ),
                actions: [
                  TextButton(
                    onPressed: () => Navigator.of(dialogContext).pop(),
                    child: const Text('取消'),
                  ),
                  FilledButton(
                    onPressed: () =>
                        Navigator.of(dialogContext).pop((mode, quality)),
                    child: const Text('保存'),
                  ),
                ],
              );
            },
          ),
        );
    if (result == null || !mounted) return;
    setState(() {
      _displayMode = result.$1;
      _quality = result.$2;
    });
  }

  void _handleDevices(List<RemoteDeviceView> devices) {
    if (!mounted) return;
    setState(() {
      _devices = [
        ...devices.where((device) => !_usbDevices.containsKey(device.id)),
        ..._usbDevices.values,
      ];
      _discoveryError = null;
    });
  }

  void _handleDiscoveryError(Object error, StackTrace stackTrace) {
    if (!mounted) return;
    setState(() {
      _discoveryError = error.toString();
    });
  }

  Future<void> _connectUsb() async {
    final api = _api;
    if (api is! RemoteUsbApi || _usbConnecting) return;
    final usbApi = api as RemoteUsbApi;
    if (_busyDeviceIds.isNotEmpty) {
      _showMessage('设备正在连接，请稍后重试 USB 连接');
      return;
    }
    setState(() => _usbConnecting = true);
    try {
      var devices = usbApi.listUsbDevices();
      final serial = await showAppMaterialDialog<String>(
        context,
        builder: (dialogContext) => StatefulBuilder(
          builder: (context, setDialogState) => AlertDialog(
            title: const Text('ADB 连接'),
            content: SizedBox(
              width: 420,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text(
                    '支持 USB 调试与无线调试设备。首次连接请启用 USB 调试或无线调试，并在设备上允许此电脑调试；'
                    '无线调试设备需先用 adb pair / adb connect 建立连接。',
                  ),
                  const SizedBox(height: 12),
                  FutureBuilder<List<RemoteUsbDeviceView>>(
                    future: devices,
                    builder: (context, snapshot) {
                      if (snapshot.connectionState != ConnectionState.done) {
                        return const Center(child: CircularProgressIndicator());
                      }
                      if (snapshot.hasError) {
                        return Text('读取 USB 设备失败：${snapshot.error}');
                      }
                      final items =
                          snapshot.data ?? const <RemoteUsbDeviceView>[];
                      if (items.isEmpty) {
                        return const Text(
                          '未发现 ADB 设备，请连接 USB 或先 adb connect 无线调试设备后刷新。',
                        );
                      }
                      return ConstrainedBox(
                        constraints: const BoxConstraints(maxHeight: 300),
                        child: ListView(
                          shrinkWrap: true,
                          children: [
                            for (final device in items)
                              ListTile(
                                leading: const Icon(Icons.usb_rounded),
                                title: Text(device.name),
                                subtitle: Text(
                                  device.state == 'unauthorized'
                                      ? '${device.serial} · 未授权，请在设备上允许调试'
                                      : '${device.serial} · ${device.state}',
                                ),
                                enabled: device.state == 'device',
                                onTap: () => Navigator.of(
                                  dialogContext,
                                ).pop(device.serial),
                              ),
                          ],
                        ),
                      );
                    },
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.of(dialogContext).pop(),
                child: const Text('取消'),
              ),
              TextButton(
                onPressed: () =>
                    setDialogState(() => devices = usbApi.listUsbDevices()),
                child: const Text('刷新'),
              ),
            ],
          ),
        ),
      );
      if (serial == null || !mounted) return;
      final device = await usbApi.connectUsb(serial);
      if (!mounted) {
        await usbApi.disconnectUsb(device.id);
        return;
      }
      _usbDeviceIds.add(device.id);
      _usbSerials[device.id] = serial;
      _usbDevices[device.id] = device;
      setState(
        () => _devices = [
          ..._devices.where((value) => value.id != device.id),
          device,
        ],
      );
      try {
        if (_busyDeviceIds.contains(device.id)) {
          _showMessage('设备正在连接，请稍后重试 USB 连接');
          return;
        }
        final current = _sessions
            .where((value) => value.deviceId == device.id)
            .firstOrNull;
        if (current != null) {
          await _api.closeSession(current.id);
          if (!mounted) return;
          setState(
            () => _sessions.removeWhere((value) => value.id == current.id),
          );
        }
        await _connectFromUser(device);
      } finally {
        if (!_sessions.any((session) => session.deviceId == device.id)) {
          await _disconnectUsb(device.id);
        }
      }
    } catch (error) {
      if (mounted) _showError(error);
    } finally {
      if (mounted) setState(() => _usbConnecting = false);
    }
  }

  Future<void> _connectDirectEndpoint() async {
    final endpoint = await _askForDirectEndpoint();
    if (endpoint == null || !mounted) return;
    setState(() => _directConnectBusy = true);
    late final RemoteDeviceView device;
    try {
      device = await _api.probeEndpoint(endpoint);
      if (!mounted) return;
      setState(() {
        final existing = _devices.indexWhere((value) => value.id == device.id);
        if (existing < 0) {
          _devices = [..._devices, device];
        } else {
          _devices = _devices
              .map((value) => value.id == device.id ? device : value)
              .toList(growable: false);
        }
      });
    } catch (error) {
      if (mounted) _showError(error);
      return;
    } finally {
      if (mounted) setState(() => _directConnectBusy = false);
    }
    await _connectFromUser(device);
  }

  Future<String?> _askForDirectEndpoint() async {
    var endpoint = '';
    return showAppMaterialDialog<String>(
      context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) {
          final valid = endpoint.trim().isNotEmpty;
          return AlertDialog(
            title: const Text('直连设备'),
            content: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 380),
              child: TextField(
                autofocus: true,
                textInputAction: TextInputAction.done,
                decoration: const InputDecoration(
                  labelText: 'IP 地址或 IP:端口',
                  helperText: '适用于 mDNS 无法穿过 NAT 或虚拟网卡的设备。默认端口 38490。',
                  border: OutlineInputBorder(),
                ),
                onChanged: (value) {
                  endpoint = value;
                  setDialogState(() {});
                },
                onSubmitted: (value) {
                  if (value.trim().isNotEmpty) {
                    Navigator.of(dialogContext).pop(value.trim());
                  }
                },
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.of(dialogContext).pop(),
                child: const Text('取消'),
              ),
              FilledButton(
                onPressed: valid
                    ? () => Navigator.of(dialogContext).pop(endpoint.trim())
                    : null,
                child: const Text('连接'),
              ),
            ],
          );
        },
      ),
    );
  }

  Future<void> _connectFromUser(RemoteDeviceView device) async {
    if (device.paired) {
      await _openPairedDevice(device);
      return;
    }

    final code = await _askForPairingCode(device);
    if (code == null || !mounted) return;
    setState(() => _busyDeviceIds.add(device.id));
    late final RemoteDeviceView pairedDevice;
    try {
      pairedDevice = await _api.pair(device.id, code);
      if (!mounted) return;
      setState(() {
        if (_usbDevices.containsKey(pairedDevice.id)) {
          _usbDevices[pairedDevice.id] = pairedDevice;
        }
        _devices = _devices
            .map(
              (current) =>
                  current.id == pairedDevice.id ? pairedDevice : current,
            )
            .toList(growable: false);
      });
      _showMessage('${pairedDevice.name} 已永久配对');
    } catch (error) {
      if (mounted) _showError(error);
      return;
    } finally {
      if (mounted) {
        setState(() => _busyDeviceIds.remove(device.id));
      }
    }
    if (pairedDevice.paired) {
      await _openPairedDevice(pairedDevice);
    }
  }

  Future<String?> _askForPairingCode(RemoteDeviceView device) async {
    var pairingCode = '';
    return showAppMaterialDialog<String>(
      context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) {
          final valid = pairingCode.length == 6;
          return AlertDialog(
            scrollable: true,
            title: Text('配对 ${device.name}'),
            content: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 360),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const Text(
                    '在 Androiddesktop「设置 → 远程配对」中查看 6 位配对码。首次成功后会永久保存，本机以后自动连接。',
                  ),
                  const SizedBox(height: 18),
                  TextField(
                    autofocus: true,
                    keyboardType: TextInputType.number,
                    textInputAction: TextInputAction.done,
                    inputFormatters: [
                      FilteringTextInputFormatter.digitsOnly,
                      LengthLimitingTextInputFormatter(6),
                    ],
                    decoration: const InputDecoration(
                      labelText: '6 位配对码',
                      border: OutlineInputBorder(),
                      counterText: '',
                    ),
                    maxLength: 6,
                    onChanged: (value) {
                      pairingCode = value;
                      setDialogState(() {});
                    },
                    onSubmitted: (value) {
                      if (value.length == 6) {
                        Navigator.of(dialogContext).pop(value);
                      }
                    },
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.of(dialogContext).pop(),
                child: const Text('取消'),
              ),
              FilledButton(
                onPressed: valid
                    ? () => Navigator.of(dialogContext).pop(pairingCode)
                    : null,
                child: const Text('永久配对'),
              ),
            ],
          );
        },
      ),
    );
  }

  RemoteSessionOptions _sessionOptions() {
    return switch (_quality) {
      _SessionQuality.native => RemoteSessionOptions(displayMode: _displayMode),
      _SessionQuality.fullHd => RemoteSessionOptions(
        displayMode: _displayMode,
        width: 1920,
        height: 1080,
        fps: 60,
      ),
      _SessionQuality.hd => RemoteSessionOptions(
        displayMode: _displayMode,
        width: 1280,
        height: 720,
        fps: 60,
      ),
    };
  }

  Future<void> _openPairedDevice(RemoteDeviceView device) async {
    if (_busyDeviceIds.contains(device.id) ||
        _sessions.any((session) => session.deviceId == device.id)) {
      return;
    }
    setState(() => _busyDeviceIds.add(device.id));
    try {
      final api = _api;
      final options = _sessionOptions();
      final session = api is RemoteSessionOptionsApi
          ? await (api as RemoteSessionOptionsApi).openSessionWithOptions(
              device.id,
              options,
            )
          : await api.openSession(device.id);
      if (!mounted) {
        await _api.closeSession(session.id);
        return;
      }
      setState(() {
        _connectionErrors.remove(device.id);
        _sessions.add(session);
      });
      unawaited(_openSessionView(session));
    } catch (error) {
      if (mounted) {
        setState(() {
          _connectionErrors[device.id] = error is RemoteCoreException
              ? error.message
              : '设备连接失败，请重试';
        });
        _showError(error);
      }
    } finally {
      if (mounted) {
        setState(() => _busyDeviceIds.remove(device.id));
      }
    }
  }

  Future<void> _closeSession(RemoteSessionView session) async {
    if (!_sessions.any((value) => value.id == session.id)) return;
    if (!_closingSessionIds.add(session.id)) return;
    try {
      await _api.closeSession(session.id);
      if (!mounted) return;
      setState(() {
        _sessions.removeWhere((value) => value.id == session.id);
      });
      await _disconnectUsb(session.deviceId);
    } catch (error) {
      if (mounted) _showError(error);
    } finally {
      _closingSessionIds.remove(session.id);
    }
  }

  void _showMessage(String message) {
    _toastController.show(message: message);
  }

  void _showError(Object error) => _showMessage(error.toString());

  void _showDeviceTools(RemoteDeviceView device, int tab) {
    final api = _api;
    if (api is! RemoteAppApi) return;
    showAppMaterialDialog<void>(
      context,
      builder: (_) => DeviceToolsDialog(
        device: device,
        api: api as RemoteAppApi,
        usbSerial: _usbSerials[device.id],
        initialTab: tab,
      ),
    );
  }
}
