import 'package:file_selector/file_selector.dart';

abstract interface class AppFilePickerPlatform {
  Future<XFile?> pickFile(List<XTypeGroup> acceptedTypeGroups);
}

final class FileSelectorAppFilePickerPlatform implements AppFilePickerPlatform {
  const FileSelectorAppFilePickerPlatform();

  @override
  Future<XFile?> pickFile(List<XTypeGroup> acceptedTypeGroups) {
    return openFile(acceptedTypeGroups: acceptedTypeGroups);
  }
}
