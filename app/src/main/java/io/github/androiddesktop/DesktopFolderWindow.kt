package io.github.androiddesktop

import io.github.androiddesktop.files.DesktopFolderSource
import io.github.androiddesktop.files.FileTabTransfer
import io.github.androiddesktop.files.desktopFolderTab

internal fun MainActivity.DesktopHost.openDesktopFolder(folder: DesktopItemRecord, preview: android.view.View?) {
    val origin = preview?.let { NiriWindowMotion.anchorRect(it, rootLayer) }
    val source = DesktopFolderSource(
        id = folder.id,
        title = folder.title,
        children = {
            desktopItemStore.load().filter { it.parentFolderId == folder.id }
        },
        icon = { child ->
            if (child.kind == DesktopItemKind.App) {
                resolveAppIdentity(DesktopCoreNative.desktopAppIdentity(child.packageName, child.userId))
                    ?.let { resolveLauncherIconFast(it) }
            } else null
        },
        open = desktopItemHost::openFolderChild,
        menu = desktopItemHost::showFolderChildMenu,
        add = { desktopItemHost.addFolderChild(folder.id) },
    )
    addWindow(
        requestedApp = fileManagerApp(),
        mode = DisplayMode.PlaceholderSurface,
        note = folder.title,
        allowDuplicate = true,
        fileInitialTab = desktopFolderTab(source),
        launchOriginRect = origin,
    )
}

internal fun MainActivity.DesktopHost.openDesktopTrash() {
    val path = fileManagerController.trashLocation.path
    val windows = fileManagerPanels.filterKeys { it !in filePickerDialogs && it !in closingWindowIds }
    val existing = windows.entries.firstOrNull { it.value.containsDirectory(path) }
        ?: windows.entries.firstOrNull { it.key == niriManager.snapshot().focusedWindowId }
        ?: windows.entries.lastOrNull()
    if (existing != null) {
        focusColumn(existing.key)
        existing.value.openOrSelectDirectory(path)
        return
    }
    addWindow(
        requestedApp = fileManagerApp(),
        mode = DisplayMode.PlaceholderSurface,
        note = fileManagerController.trashLocation.label,
        allowDuplicate = true,
        fileInitialTab = FileTabTransfer(path),
    )
}
