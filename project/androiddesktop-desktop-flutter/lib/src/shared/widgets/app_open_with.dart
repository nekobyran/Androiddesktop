import 'package:flutter/material.dart';

import '../platform/app_open_with_platform.dart';

Future<AppOpenWithEntry?> showAppMoreWaysToOpenDialog(
  BuildContext context, {
  required List<AppOpenWithEntry> handlers,
  String title = '更多方式打开',
  String emptyLabel = '没有找到可打开此文件的应用',
  String cancelLabel = '取消',
}) {
  return showDialog<AppOpenWithEntry>(
    context: context,
    builder: (context) {
      final availableWidth = MediaQuery.sizeOf(context).width - 80;
      final contentWidth = availableWidth.clamp(280.0, 440.0);
      final listHeight = (handlers.length * 72.0).clamp(72.0, 460.0);
      return AlertDialog(
        title: Text(title),
        content: handlers.isEmpty
            ? SizedBox(
                width: contentWidth,
                child: Padding(
                  padding: const EdgeInsets.symmetric(vertical: 20),
                  child: Text(emptyLabel),
                ),
              )
            : SizedBox(
                width: contentWidth,
                height: listHeight,
                child: ListView.separated(
                  itemCount: handlers.length,
                  separatorBuilder: (_, _) => const Divider(height: 1),
                  itemBuilder: (context, index) {
                    final handler = handlers[index];
                    return ListTile(
                      leading: const Icon(Icons.apps_rounded),
                      title: Text(handler.label),
                      subtitle: handler.detail == null
                          ? null
                          : Text(handler.detail!),
                      onTap: () => Navigator.of(context).pop(handler),
                    );
                  },
                ),
              ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(),
            child: Text(cancelLabel),
          ),
        ],
      );
    },
  );
}

class AppMoreWaysToOpenButton extends StatefulWidget {
  const AppMoreWaysToOpenButton({
    super.key,
    required this.path,
    this.platform = const MethodChannelAppOpenWithPlatform(),
    this.onOpened,
    this.label = '更多方式打开',
    this.emptyLabel = '没有找到可打开此文件的应用',
    this.cancelLabel = '取消',
    this.enabled = true,
  });

  final String path;
  final AppOpenWithPlatform platform;
  final ValueChanged<AppOpenWithEntry>? onOpened;
  final String label;
  final String emptyLabel;
  final String cancelLabel;
  final bool enabled;

  @override
  State<AppMoreWaysToOpenButton> createState() =>
      _AppMoreWaysToOpenButtonState();
}

class _AppMoreWaysToOpenButtonState extends State<AppMoreWaysToOpenButton> {
  bool _opening = false;

  Future<void> _showAndOpen() async {
    if (_opening || !widget.enabled) return;

    setState(() => _opening = true);
    try {
      final handlers = await widget.platform.queryHandlers(widget.path);
      if (!mounted) return;

      final selected = await showAppMoreWaysToOpenDialog(
        context,
        handlers: handlers,
        title: widget.label,
        emptyLabel: widget.emptyLabel,
        cancelLabel: widget.cancelLabel,
      );
      if (selected == null) return;

      await widget.platform.openWith(widget.path, selected);
      if (!mounted) return;
      widget.onOpened?.call(selected);
    } on AppOpenWithPlatformException catch (error) {
      if (!mounted) rethrow;
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(error.message)));
    } finally {
      if (mounted) setState(() => _opening = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return OutlinedButton.icon(
      onPressed: widget.enabled && !_opening ? _showAndOpen : null,
      icon: _opening
          ? const SizedBox.square(
              dimension: 18,
              child: CircularProgressIndicator(strokeWidth: 2),
            )
          : const Icon(Icons.open_in_new_rounded),
      label: Text(widget.label),
    );
  }
}
