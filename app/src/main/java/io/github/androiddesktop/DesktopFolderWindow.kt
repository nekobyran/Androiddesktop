package io.github.androiddesktop

import io.github.androiddesktop.files.DesktopFolderSource
import io.github.androiddesktop.files.desktopFolderTab

internal fun MainActivity.DesktopHost.openDesktopFolder(folder: DesktopItemRecord) {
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
    )
}
