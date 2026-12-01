import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_design/flutter_design.dart';

import '../../shared/platform/remote_core_bridge.dart';
import 'device_tools.dart';
import 'remote_session_pane.dart';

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
  final Map<String, String> _connectionErrors = {};
  final Set<String> _manuallyDisconnectedDeviceIds = {};
  final Set<String> _usbDeviceIds = {};
  final Map<String, String> _usbSerials = {};
  final Map<String, RemoteDeviceView> _usbDevices = {};
  bool _directConnectBusy = false;
  bool _usbConnecting = false;
  RemoteDisplayMode _displayMode = RemoteDisplayMode.mirror;
  bool _fullHd = true;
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
    return Scaffold(
      backgroundColor: Colors.transparent,
      body: AppToastHost(
        controller: _toastController,
        child: AppAdaptiveMasterDetailLayout(
          masterMinWidth: 260,
          masterMaxWidth: 380,
          masterColor:
              Theme.of(
                context,
              ).extension<AppSurfaceHierarchy>()?.navigationSurface ??
              Theme.of(context).colorScheme.surfaceContainerLow,
          detailColor: Colors.transparent,
          master: _DevicePane(
            devices: _devices,
            sessions: _sessions,
            busyDeviceIds: _busyDeviceIds,
            connectionErrors: _connectionErrors,
            directConnectBusy: _directConnectBusy,
            discoveryError: _discoveryError,
            usbConnecting: _usbConnecting,
            displayMode: _displayMode,
            fullHd: _fullHd,
            onConnect: _connectFromUser,
            onTools: _showDeviceTools,
            onDirectConnect: _connectDirectEndpoint,
            onUsbConnect: _connectUsb,
            onDisplayModeChanged: (value) =>
                setState(() => _displayMode = value),
            onQualityChanged: (value) => setState(() => _fullHd = value),
          ),
          detail: _SessionWorkspace(
            sessions: _sessions,
            api: _api,
            onClose: _closeSession,
            onError: _showError,
          ),
        ),
      ),
    );
  }

  void _handleDevices(List<RemoteDeviceView> devices) {
    if (!mounted) return;
    final autoConnect = devices.where(
      (device) =>
          !_usbConnecting &&
          device.paired &&
          !_manuallyDisconnectedDeviceIds.contains(device.id) &&
          !_busyDeviceIds.contains(device.id) &&
          !_sessions.any((session) => session.deviceId == device.id),
    );
    setState(() {
      _devices = [
        ...devices.where((device) => !_usbDevices.containsKey(device.id)),
        ..._usbDevices.values,
      ];
      _discoveryError = null;
    });
    for (final device in autoConnect) {
      unawaited(_openPairedDevice(device, automatic: true));
    }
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
            title: const Text('USB 连接'),
            content: SizedBox(
              width: 420,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('首次连接请在 Android 设备启用 USB 调试，并在设备上允许此电脑调试。'),
                  const SizedBox(height: 12),
                  FutureBuilder<List<RemoteUsbDeviceView>>(
                    future: devices,
                    builder: (context, snapshot) {
                      if (snapshot.connectionState != ConnectionState.done) {
                        return const Center(child: CircularProgressIndicator());
                      }
                      if (snapshot.hasError)
                        return Text('读取 USB 设备失败：${snapshot.error}');
                      final items =
                          snapshot.data ?? const <RemoteUsbDeviceView>[];
                      if (items.isEmpty)
                        return const Text('未发现 USB 设备，请连接设备后刷新。');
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
          _manuallyDisconnectedDeviceIds.add(device.id);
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
    _manuallyDisconnectedDeviceIds.remove(device.id);
    if (device.paired) {
      await _openPairedDevice(device, automatic: false);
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
      await _openPairedDevice(pairedDevice, automatic: false);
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

  Future<void> _openPairedDevice(
    RemoteDeviceView device, {
    required bool automatic,
  }) async {
    if (_busyDeviceIds.contains(device.id) ||
        _sessions.any((session) => session.deviceId == device.id)) {
      return;
    }
    if (!automatic) _manuallyDisconnectedDeviceIds.remove(device.id);
    setState(() => _busyDeviceIds.add(device.id));
    try {
      final api = _api;
      final options = RemoteSessionOptions(
        displayMode: _displayMode,
        width: _fullHd ? 1920 : 1280,
        height: _fullHd ? 1080 : 720,
      );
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
    } catch (error) {
      if (mounted) {
        setState(() {
          _connectionErrors[device.id] = error is RemoteCoreException
              ? error.message
              : '设备连接失败，请重试';
        });
        if (!automatic) _showError(error);
      }
    } finally {
      if (mounted) {
        setState(() => _busyDeviceIds.remove(device.id));
      }
    }
  }

  Future<void> _closeSession(RemoteSessionView session) async {
    try {
      await _api.closeSession(session.id);
      if (!mounted) return;
      setState(() {
        _manuallyDisconnectedDeviceIds.add(session.deviceId);
        _sessions.removeWhere((value) => value.id == session.id);
      });
      await _disconnectUsb(session.deviceId);
    } catch (error) {
      if (mounted) _showError(error);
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

class _DevicePane extends StatelessWidget {
  const _DevicePane({
    required this.devices,
    required this.sessions,
    required this.busyDeviceIds,
    required this.connectionErrors,
    required this.directConnectBusy,
    required this.discoveryError,
    required this.usbConnecting,
    required this.displayMode,
    required this.fullHd,
    required this.onConnect,
    required this.onTools,
    required this.onDirectConnect,
    required this.onUsbConnect,
    required this.onDisplayModeChanged,
    required this.onQualityChanged,
  });

  final List<RemoteDeviceView> devices;
  final List<RemoteSessionView> sessions;
  final Set<String> busyDeviceIds;
  final Map<String, String> connectionErrors;
  final bool directConnectBusy;
  final String? discoveryError;
  final bool usbConnecting;
  final RemoteDisplayMode displayMode;
  final bool fullHd;
  final ValueChanged<RemoteDeviceView> onConnect;
  final void Function(RemoteDeviceView, int) onTools;
  final VoidCallback onDirectConnect;
  final VoidCallback onUsbConnect;
  final ValueChanged<RemoteDisplayMode> onDisplayModeChanged;
  final ValueChanged<bool> onQualityChanged;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        AppMasterDetailPaneHeader(
          title: '设备',
          subtitle: '局域网与蓝牙 PAN 自动发现',
          leading: Icon(Icons.devices_rounded, color: scheme.primary),
          actions: [
            IconButton(
              tooltip: usbConnecting ? '正在连接 USB' : 'USB 连接',
              onPressed: usbConnecting ? null : onUsbConnect,
              icon: const Icon(Icons.usb_rounded),
            ),
            IconButton(
              tooltip: directConnectBusy ? '正在直连' : '直连设备',
              onPressed: directConnectBusy ? null : onDirectConnect,
              icon: directConnectBusy
                  ? const SizedBox(
                      width: 20,
                      height: 20,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : const Icon(Icons.add_link_rounded),
            ),
          ],
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text('显示模式', style: theme.textTheme.labelMedium),
              const SizedBox(height: 6),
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
                selected: {displayMode},
                onSelectionChanged: (value) =>
                    onDisplayModeChanged(value.first),
              ),
              const SizedBox(height: 12),
              Text('画质 · 60 FPS', style: theme.textTheme.labelMedium),
              const SizedBox(height: 6),
              SegmentedButton<bool>(
                segments: const [
                  ButtonSegment(value: true, label: Text('1080p')),
                  ButtonSegment(value: false, label: Text('720p')),
                ],
                selected: {fullHd},
                onSelectionChanged: (value) => onQualityChanged(value.first),
              ),
              const SizedBox(height: 4),
              Text('更改在下次连接时生效', style: theme.textTheme.bodySmall),
            ],
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16),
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
                  '自动搜索局域网与蓝牙 PAN',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: scheme.onSurfaceVariant,
                  ),
                ),
              ),
            ],
          ),
        ),
        if (discoveryError != null)
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
            child: Text(
              discoveryError!,
              maxLines: 4,
              overflow: TextOverflow.ellipsis,
              style: theme.textTheme.bodySmall?.copyWith(color: scheme.error),
            ),
          ),
        const SizedBox(height: 12),
        Expanded(
          child: devices.isEmpty
              ? Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Text(
                      '正在查找 Androiddesktop…\n同一局域网或蓝牙 PAN 会自动发现；NAT / 虚拟网卡环境可使用上方“直连设备”。',
                      textAlign: TextAlign.center,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        color: scheme.onSurfaceVariant,
                      ),
                    ),
                  ),
                )
              : ListView.builder(
                  padding: const EdgeInsets.only(bottom: 16),
                  itemCount: devices.length,
                  itemBuilder: (context, index) {
                    final device = devices[index];
                    final connected = sessions.any(
                      (session) => session.deviceId == device.id,
                    );
                    final busy = busyDeviceIds.contains(device.id);
                    final pairingState = device.paired ? '已永久配对' : '等待 6 位配对码';
                    final connectionError = connectionErrors[device.id];
                    return ListTile(
                      contentPadding: const EdgeInsets.only(
                        left: 24,
                        right: 10,
                      ),
                      leading: Icon(
                        connected
                            ? Icons.desktop_windows_rounded
                            : device.paired
                            ? Icons.verified_user_rounded
                            : Icons.smartphone_rounded,
                        color: connected || device.paired
                            ? scheme.primary
                            : scheme.onSurfaceVariant,
                      ),
                      title: Text(
                        device.name,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      subtitle: Text(
                        '${device.host}:${device.port}\n$pairingState · ${device.transport}'
                        '${connectionError == null ? '' : '\n$connectionError'}',
                        maxLines: connectionError == null ? 2 : 5,
                        overflow: TextOverflow.ellipsis,
                      ),
                      isThreeLine: true,
                      trailing: busy
                          ? const SizedBox(
                              width: 24,
                              height: 24,
                              child: CircularProgressIndicator(strokeWidth: 2),
                            )
                          : Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                if (device.paired)
                                  PopupMenuButton<int>(
                                    tooltip: '设备操作',
                                    onSelected: (tab) => onTools(device, tab),
                                    itemBuilder: (_) => const [
                                      PopupMenuItem(
                                        value: 0,
                                        child: Text('Android 应用'),
                                      ),
                                      PopupMenuItem(
                                        value: 1,
                                        child: Text('共享本机窗口'),
                                      ),
                                    ],
                                  ),
                                IconButton(
                                  tooltip: connected
                                      ? '已连接'
                                      : device.paired
                                      ? '连接'
                                      : '输入 6 位码永久配对',
                                  onPressed: connected
                                      ? null
                                      : () => onConnect(device),
                                  icon: Icon(
                                    connected
                                        ? Icons.check_circle_rounded
                                        : device.paired
                                        ? Icons.link_rounded
                                        : Icons.pin_rounded,
                                  ),
                                ),
                              ],
                            ),
                    );
                  },
                ),
        ),
      ],
    );
  }
}

class _SessionWorkspace extends StatelessWidget {
  const _SessionWorkspace({
    required this.sessions,
    required this.api,
    required this.onClose,
    required this.onError,
  });

  final List<RemoteSessionView> sessions;
  final RemoteDesktopApi api;
  final Future<void> Function(RemoteSessionView session) onClose;
  final ValueChanged<Object> onError;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        AppMasterDetailPaneHeader(
          title: '工作区',
          subtitle: sessions.isEmpty ? '等待设备连接' : '共 ${sessions.length} 个活跃会话',
          leading: Icon(Icons.desktop_windows_rounded, color: scheme.primary),
        ),
        Expanded(
          child: sessions.isEmpty
              ? Center(
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 460),
                    child: Padding(
                      padding: const EdgeInsets.all(32),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(
                            Icons.cast_connected_rounded,
                            size: 52,
                            color: scheme.primary,
                          ),
                          const SizedBox(height: 20),
                          Text(
                            '等待 Androiddesktop',
                            style: theme.textTheme.headlineSmall,
                          ),
                          const SizedBox(height: 10),
                          Text(
                            '已永久配对的设备发现后会自动连接。首次设备只需从左侧输入 Androiddesktop 显示的 6 位配对码。',
                            textAlign: TextAlign.center,
                            style: theme.textTheme.bodyLarge?.copyWith(
                              color: scheme.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                )
              : LayoutBuilder(
                  builder: (context, constraints) {
                    final columns = constraints.maxWidth >= 1180 ? 2 : 1;
                    final availableWidth =
                        constraints.maxWidth - 48 - ((columns - 1) * 16);
                    final cellWidth = availableWidth / columns;
                    final cellHeight = (cellWidth * 9 / 16 + 220)
                        .clamp(420.0, 900.0)
                        .toDouble();
                    return GridView.builder(
                      padding: const EdgeInsets.all(24),
                      gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                        crossAxisCount: columns,
                        crossAxisSpacing: 16,
                        mainAxisSpacing: 16,
                        mainAxisExtent: cellHeight,
                      ),
                      itemCount: sessions.length,
                      itemBuilder: (context, index) {
                        final session = sessions[index];
                        return RemoteSessionPane(
                          key: ValueKey(session.id),
                          session: session,
                          api: api,
                          onClose: () => onClose(session),
                          onError: onError,
                        );
                      },
                    );
                  },
                ),
        ),
      ],
    );
  }
}
