package io.github.androiddesktop

import io.github.androiddesktop.files.ArchiveLaunch
import io.github.androiddesktop.files.DesktopFileDrag
import io.github.androiddesktop.files.FileShareTargets

/** 固定一次整组拖动的落点，避免第二个文件误命中刚建立的第一个图标。 */
internal fun MainActivity.DesktopHost.dropFileReferences(
    payload: DesktopFileDrag,
    x: Float,
    y: Float,
    folder: String? = null,
    child: DesktopItemRecord? = null,
) {
    val profile = desktopItemStore.profile
    val many = payload.items.size > 1
    val target = if (folder != null) child else desktopItemHost.nativeDropTarget(x, y, payload.desktopRecordId)
    val destination = folder ?: target?.takeIf { it.kind == DesktopItemKind.Folder }?.id
    if (many && target?.kind == DesktopItemKind.App) {
        val paths = payload.items.map { it.path }
        when {
            target.packageName == ARCHIVE_PACKAGE ->
                hostActivity.openCompression(ArchiveLaunch(fileManagerController.documentsRoot.path, paths))
            target.packageName.startsWith("io.github.androiddesktop.internal.") ->
                DesktopFeedback.show(rootLayer, "该应用需要逐个打开文件")
            target.userId != android.os.Process.myUid() / 100000 ->
                DesktopFeedback.show(rootLayer, "无法向其他用户的应用发送文件")
            else -> FileShareTargets.send(hostActivity, paths, target.packageName)
        }
        return
    }
    val blank = many && destination == null
    fun refresh() = fileManagerPanels.values.forEach { it.refreshDesktopFolder() }
    for (item in payload.items) {
        if (item.desktopRecordId != null) {
            if (desktopItemHost.dropShortcut(item.desktopRecordId, x, y, destination, child, blank)) refresh()
        } else {
            fileManagerController.resolveDroppedEntry(item.path) { result ->
                result.onSuccess { file ->
                    if (desktopItemStore.profile != profile ||
                        destination != null && desktopItemStore.load().none { it.id == destination }) {
                        DesktopFeedback.show(rootLayer, "桌面或文件夹已变化，请重新拖放")
                        return@onSuccess
                    }
                    desktopItemHost.acceptFileDrop(file.path, item.title, x, y, destination, child, blank)
                    refresh()
                }.onFailure(::showDesktopFileError)
            }
        }
    }
}
