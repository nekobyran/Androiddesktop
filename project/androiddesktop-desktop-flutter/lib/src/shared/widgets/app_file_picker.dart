import 'package:file_selector/file_selector.dart';
import 'package:flutter/material.dart';

import '../platform/app_file_picker_platform.dart';

class AppFilePickerButton extends StatefulWidget {
  const AppFilePickerButton({
    super.key,
    required this.onChanged,
    this.value,
    this.acceptedTypeGroups = const <XTypeGroup>[],
    this.platform = const FileSelectorAppFilePickerPlatform(),
    this.enabled = true,
    this.browseLabel = '选择文件',
    this.emptyLabel = '未选择文件',
  });

  final XFile? value;
  final ValueChanged<XFile?> onChanged;
  final List<XTypeGroup> acceptedTypeGroups;
  final AppFilePickerPlatform platform;
  final bool enabled;
  final String browseLabel;
  final String emptyLabel;

  @override
  State<AppFilePickerButton> createState() => _AppFilePickerButtonState();
}

class _AppFilePickerButtonState extends State<AppFilePickerButton> {
  bool _picking = false;

  Future<void> _pick() async {
    if (_picking || !widget.enabled) return;

    setState(() => _picking = true);
    try {
      final file = await widget.platform.pickFile(widget.acceptedTypeGroups);
      if (!mounted || file == null) return;
      widget.onChanged(file);
    } finally {
      if (mounted) setState(() => _picking = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final file = widget.value;
    final selectedText = file?.name ?? widget.emptyLabel;
    final enabled = widget.enabled && !_picking;

    return Semantics(
      button: true,
      enabled: widget.enabled,
      label: widget.browseLabel,
      value: file?.path,
      child: Tooltip(
        message: file?.path ?? widget.browseLabel,
        child: OutlinedButton(
          onPressed: enabled ? _pick : null,
          style: OutlinedButton.styleFrom(
            alignment: AlignmentDirectional.centerStart,
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
            minimumSize: const Size(0, 56),
          ),
          child: Row(
            children: [
              if (_picking)
                const SizedBox.square(
                  dimension: 20,
                  child: CircularProgressIndicator(strokeWidth: 2),
                )
              else
                const Icon(Icons.attach_file_rounded, size: 20),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(widget.browseLabel, style: theme.textTheme.labelLarge),
                    const SizedBox(height: 2),
                    Text(
                      selectedText,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: theme.colorScheme.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 8),
              const Icon(Icons.folder_open_rounded, size: 20),
            ],
          ),
        ),
      ),
    );
  }
}
