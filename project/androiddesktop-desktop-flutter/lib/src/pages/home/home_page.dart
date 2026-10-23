import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_design/flutter_design.dart';

import '../../shared/platform/remote_core_bridge.dart';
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
  bool _directConnectBusy = false;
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
      unawaited(_api.closeSession(session.id));
    }
    if (_ownsToastController) {
      _toastController.dispose();
    }
    super.dispose();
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
            onConnect: _connectFromUser,
            onDirectConnect: _connectDirectEndpoint,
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
          device.paired &&
          !_manuallyDisconnectedDeviceIds.contains(device.id) &&
          !_busyDeviceIds.contains(device.id) &&
          !_sessions.any((session) => session.deviceId == device.id),
    );
    setState(() {
      _devices = devices;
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
    try {
      final pairedDevice = await _api.pair(device.id, code);
      if (!mounted) return;
      setState(() {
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
    final pairedDevice = _devices
        .where((value) => value.id == device.id)
        .firstOrNull;
    if (pairedDevice != null && pairedDevice.paired) {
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
      final session = await _api.openSession(device.id);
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
    } catch (error) {
      if (mounted) _showError(error);
    }
  }

  void _showMessage(String message) {
    _toastController.show(message: message);
  }

  void _showError(Object error) => _showMessage(error.toString());
}

class _DevicePane extends StatelessWidget {
  const _DevicePane({
    required this.devices,
    required this.sessions,
    required this.busyDeviceIds,
    required this.connectionErrors,
    required this.directConnectBusy,
    required this.discoveryError,
    required this.onConnect,
    required this.onDirectConnect,
  });

  final List<RemoteDeviceView> devices;
  final List<RemoteSessionView> sessions;
  final Set<String> busyDeviceIds;
  final Map<String, String> connectionErrors;
  final bool directConnectBusy;
  final String? discoveryError;
  final ValueChanged<RemoteDeviceView> onConnect;
  final VoidCallback onDirectConnect;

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
                          : IconButton(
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
