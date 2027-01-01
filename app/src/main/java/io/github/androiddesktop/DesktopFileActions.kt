package io.github.androiddesktop

import io.github.androiddesktop.KotlinDesignActionMenu.Item
import io.github.androiddesktop.files.ArchiveDialogs
import io.github.androiddesktop.files.creationItems
import io.github.androiddesktop.files.showNewFileDialog
import java.io.File

/** 文件由文件管理器保存，桌面仅持有可移动、可还原的快捷方式。 */
internal class DesktopFileActions(private val desktop: MainActivity.DesktopHost) {
    private val activity get() = desktop.hostActivity
    private val controller get() = desktop.fileManagerController
    private val archiveDialogs = lazy {
        ArchiveDialogs(
            activity, controller, activity, desktop::openFileDocument,
            onChanged = { controller.directoryChanged(controller.desktopRoot.path) },
            onError = { _, error -> desktop.showDesktopFileError(error) },
        )
    }

    fun installMenu() {
        desktop.desktopLayer.setOnContextClickListener {
            showMenu(it.width / 2f, it.height / 2f)
            true
        }
        val backdrop = DesktopSelectionBackdrop(desktop, desktop.shellLayoutState.wallpaperBlurTarget)
        desktop.desktopLayer.addView(backdrop, 0, android.widget.FrameLayout.LayoutParams(-1, -1))
        DesktopSelectionController(
            desktop.desktopLayer,
            desktop.desktopItemHost::selectionViews,
            { desktop.desktopWindowModeActive() },
            { selection ->
                desktop.desktopItemHost.setSelectedItems(selection)
                backdrop.select(selection)
            },
        ).apply {
            onEmptyLongPress = ::showMenu
            onEmptyContextClick = ::showMenu
            install()
        }
    }

    private fun showMenu(x: Float, y: Float) {
        if (desktop.desktopItemHost.isMobileSelectionActive() || KotlinDesignActionMenu.isOpen) return
        KotlinDesignActionMenu.show(
            anchor = desktop.desktopLayer,
            gravity = android.view.Gravity.START,
            point = android.graphics.Point(x.toInt(), y.toInt()),
            items = creationMenu() + listOf(
                Item(4, activity.getString(R.string.desktop_arrange_items), groupId = 1, iconRes = R.drawable.ic_view_grid_24) {
                    desktop.desktopItemHost.arrange()
                },
                Item(5, activity.getString(R.string.desktop_refresh), groupId = 1, iconRes = R.drawable.ic_refresh_24) {
                    desktop.loadLauncherAppsAsync()
                    desktop.desktopItemHost.refresh()
                    desktop.rebuildDesktopChrome()
                },
                Item(6, activity.desktopText("更改壁纸…"), groupId = 2, iconRes = R.drawable.ic_wallpaper_24) {
                    desktop.pickDesktopWallpaper()
                },
                Item(10, activity.desktopText("系统设置…"), groupId = 2, iconRes = R.drawable.ic_settings_24) {
                    desktop.openAppFromChrome(desktop.settingsApp())
                },
            ),
        )
    }

    private fun creationMenu(): List<Item> = creationItems(
        onFolder = desktop.desktopItemHost::createFolder,
        onFile = { kind ->
            showNewFileDialog(activity, activity, controller, controller.desktopRoot.path, kind, ::addReference)
        },
        onArchive = { archive(desktop.desktopItemHost.selectedFilePaths()) },
        shortcuts = listOf(
            Item(321, "应用快捷方式", groupId = 1, iconRes = R.drawable.ic_apps_24) {
                desktop.desktopItemHost.addAppToDesktop()
            },
            Item(322, "桌面组件", groupId = 1, iconRes = R.drawable.ic_view_grid_24, onInvoke = desktop::showMobileWidgetPicker),
        ),
    )

    fun archive(paths: List<String>) {
        controller.desktopArchiveSources(paths) { result ->
            if (activity.isDestroyed || activity.isFinishing) return@desktopArchiveSources
            result.onSuccess { entries ->
                val selected = if (paths.isEmpty()) emptyList() else entries.map { it.path }
                archiveDialogs.value.create(controller.desktopRoot.path, entries, selected, ::addReference)
            }.onFailure(desktop::showDesktopFileError)
        }
    }

    private fun addReference(file: File) {
        if (activity.isDestroyed || activity.isFinishing) return
        if (!desktop.desktopItemHost.addFileReference(file.path, file.name)) {
            DesktopFeedback.show(desktop.rootLayer, "桌面已满，文件已保存到应用文档／桌面", longDuration = true)
        }
    }

    fun dispose() {
        if (archiveDialogs.isInitialized()) archiveDialogs.value.dispose()
    }
}
