package io.github.androiddesktop

import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import java.util.UUID

private const val LINK = "androiddesktop.docklink."
private const val GROUP = "androiddesktop.dockgroup."
private const val FOLDER = "androiddesktop.dockfolder."
private const val BIN = "androiddesktop.dockbin"
private const val START = "androiddesktop.dockstart"

internal fun MainActivity.DesktopHost.isDockSession(name: String) =
    name == aswWindowPackage || name == remoteWindowPackage || name == internalWebAppPackage

internal fun isDockBin(key: String) = key.substringBeforeLast('@') == BIN

internal fun MainActivity.DesktopHost.forgetDockMinimize(id: Int) {
    val key = windowApps[id]?.instanceKey ?: return
    val saved = dockState.minimizedGroups[key] ?: return
    val remaining = saved - id
    if (remaining.isEmpty()) dockState.minimizedGroups.remove(key)
    else dockState.minimizedGroups[key] = remaining
}

internal fun MainActivity.DesktopHost.dockWindows(key: String) = windowApps.entries
    .filter { (id, app) -> app.instanceKey == key && id !in closingWindowIds && id in columnViews }
    .map { it.key }

internal fun MainActivity.DesktopHost.activateDockItem(app: DesktopApp, anchor: View, foreground: Int) {
    dockState.feedback.hide()
    hideDockWindowPreview()
    val key = app.instanceKey
    val name = app.packageName
    when {
        name.startsWith(GROUP) -> return openDockGroup(app, anchor)
        name.startsWith(FOLDER) -> return desktopItemHost.openFolderChild(name.removePrefix(FOLDER), anchor)
        name == START -> {
            if (startMenuPanel == null) startMenuPanel = buildStartMenuPanel().also { rootLayer.addView(it) }
            toggleStartMenu()
            return
        }
        name == BIN -> return openDesktopTrash()
        name.startsWith(LINK) -> {
            val path = dockPrefs.getString("path.$key", null) ?: return
            if (path.startsWith("/asw/")) openAswPath(path)
            else fileManagerController.resolveDesktopReference(path) { result ->
                result.onSuccess { openFileDocument(it, app.label) }.onFailure(::showDesktopFileError)
            }
            return
        }
    }
    val windows = dockWindows(key)
    if (windows.isEmpty()) {
        if (key in pinnedDockIdentities && !isDockSession(name)) openAppFromChrome(app, anchor)
        return
    }
    val visible = windows.filterNot { it in minimizedWindowIds }
    if (foreground in visible && niriManager.isFocused(foreground)) {
        val group = visible.filter { it != foreground } + foreground
        dockState.minimizedGroups[key] = group
        group.forEach(::minimizeWindow)
        return
    }
    val previous = dockState.minimizedGroups.remove(key).orEmpty().filter { it in windows && it in minimizedWindowIds }
    if (previous.isNotEmpty()) previous.forEach { focusColumn(it) }
    else {
        val front = visible.maxWithOrNull(compareBy<Int> { columnViews[it]?.z }
            .thenBy { windowLayer.indexOfChild(columnViews[it]) })
        focusColumn(front ?: windows.first())
    }
}

internal fun MainActivity.DesktopHost.removeDockPin(key: String) {
    if (!pinnedDockIdentities.remove(key)) return
    persistPinnedDockIdentities()
    refreshDockApps()
}

internal fun MainActivity.DesktopHost.resolveDockEntry(key: String): DesktopApp? {
    val name = key.substringBeforeLast('@')
    val label = when {
        name == BIN -> "回收站"
        name == START -> "开始菜单"
        name.startsWith(FOLDER) -> desktopItemStore.gridItems().find { it.id == name.removePrefix(FOLDER) }?.title
        name.startsWith(LINK) || name.startsWith(GROUP) -> dockPrefs.getString("label.$key", null)
        else -> return resolveAppIdentity(key)
    } ?: return null
    return DesktopApp(label, name, "", label)
}

internal fun MainActivity.DesktopHost.dockLinkIcon(app: DesktopApp): Drawable? {
    val resource = when {
        app.packageName == BIN -> R.drawable.ic_delete_24
        app.packageName == START -> R.drawable.ic_apps_24
        app.packageName.startsWith(LINK) -> R.drawable.ic_desktop_file_24
        isDockCollection(app.instanceKey) -> R.drawable.ic_folder_24
        else -> return null
    }
    return AppCompatResources.getDrawable(hostActivity, resource)?.mutate()?.apply {
        setTint(Material3Tokens.Primary)
    }
}

internal fun MainActivity.DesktopHost.isDockCollection(key: String) =
    key.startsWith(GROUP) || key.startsWith(FOLDER)

internal fun MainActivity.DesktopHost.dockFile(path: String, title: String, save: Boolean): DesktopApp {
    val name = dockPrefs.getString("file.$path", null) ?: (LINK + UUID.randomUUID())
    val app = DesktopApp(title, name, "", title)
    if (save) dockPrefs.edit().putString("file.$path", name).putString("label.${app.instanceKey}", title)
        .putString("path.${app.instanceKey}", path).apply()
    return app
}

internal fun MainActivity.DesktopHost.dockDesktopItem(record: DesktopItemRecord, save: Boolean): DesktopApp? {
    val name = when {
        record.id == RecycleBinStore.ICON_ID -> BIN
        record.kind == DesktopItemKind.File -> return dockFile(requireNotNull(record.filePath), record.title, save)
        record.kind == DesktopItemKind.Folder -> FOLDER + record.id
        else -> return resolveAppIdentity(DesktopCoreNative.desktopAppIdentity(record.packageName, record.userId))
    }
    return DesktopApp(record.title, name, "", record.title)
}

private fun MainActivity.DesktopHost.members(key: String) =
    dockPrefs.getString("members.$key", "").orEmpty().lineSequence().filter(String::isNotBlank).toMutableList()

internal fun MainActivity.DesktopHost.collectDockItem(key: String, app: DesktopApp): Boolean {
    if (isDockCollection(app.instanceKey) || app.packageName == BIN) return false
    if (key.startsWith(FOLDER)) {
        if (app.packageName == START) return false
        val folder = key.substringBeforeLast('@').removePrefix(FOLDER)
        val children = desktopItemStore.load().filter { it.parentFolderId == folder }
        if (app.packageName.startsWith(LINK)) {
            val path = dockPrefs.getString("path.${app.instanceKey}", null) ?: return false
            if (children.none { it.filePath == path }) desktopItemStore.addFile(path, app.label, folder, 0, 0)
        } else if (children.none { it.packageName == app.packageName && it.userId == app.userId }) {
            desktopItemStore.addApp(app, folder, 0, 0)
        }
        desktopItemHost.refresh()
    } else {
        val entries = members(key)
        if (app.instanceKey !in entries) entries.add(app.instanceKey)
        dockPrefs.edit().putString("members.$key", entries.joinToString("\n")).apply()
    }
    DesktopFeedback.show(rootLayer, "已加入收纳")
    return true
}

private fun MainActivity.DesktopHost.openDockGroup(app: DesktopApp, anchor: View) {
    val items = members(app.instanceKey).mapNotNull { key ->
        val member = resolveDockEntry(key) ?: return@mapNotNull null
        DesktopMaterialDialogItem(member.label, {
            if (member.packageName.startsWith(LINK) || member.packageName == START) activateDockItem(member, anchor, -1)
            else {
                val id = dockWindows(key).firstOrNull()
                if (id == null) openAppFromChrome(member, anchor) else focusColumn(id)
            }
        })
    }
    showDesktopMaterialDialog(DesktopMaterialDialogSpec(
        title = app.label, items = items,
        message = if (items.isEmpty()) "将固定图标或文件拖到此收纳中" else null,
        negativeAction = DesktopMaterialDialogAction("cancel", "关闭"),
    ))
}

private fun MainActivity.DesktopHost.editGroup(existing: DesktopApp?) {
    val field = createDesktopMaterialTextField(hostActivity, "名称", existing?.label ?: "新建收纳")
    showDesktopMaterialDialog(DesktopMaterialDialogSpec(
        title = if (existing == null) "新建收纳" else "重命名收纳", content = field.layout,
        negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
        positiveAction = DesktopMaterialDialogAction("save", "保存") {
            val label = field.input.text.toString().trim().ifEmpty { "收纳" }
            val key = existing?.instanceKey ?: DesktopApp(label, GROUP + UUID.randomUUID(), "", label).instanceKey
            dockPrefs.edit().putString("label.$key", label).apply()
            pinnedDockIdentities.add(key)
            pinnedDockViews.remove(key)
            persistPinnedDockIdentities()
            refreshDockApps()
        },
    ))
}

private fun MainActivity.DesktopHost.renameDockFile(app: DesktopApp) {
    val key = app.instanceKey
    val path = dockPrefs.getString("path.$key", null) ?: return
    val field = createDesktopMaterialTextField(hostActivity, "文件名", java.io.File(path).name)
    showDesktopMaterialDialog(DesktopMaterialDialogSpec(
        title = "重命名文件", message = "将同时更改原文件名。", content = field.layout,
        negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
        positiveAction = DesktopMaterialDialogAction("rename", "重命名") {
            val title = field.input.text.toString().trim()
            val source = io.github.androiddesktop.files.AndroidFileManagerController.FileEntry(
                path, app.label, false, null, null, hidden = false, readOnly = false,
            )
            fileManagerController.rename(source, title) { outcome ->
                outcome.onSuccess {
                    val next = java.io.File(java.io.File(path).parentFile, title).absolutePath
                    dockPrefs.edit().remove("file.$path").putString("file.$next", app.packageName)
                        .putString("path.$key", next).putString("label.$key", title).apply()
                    pinnedDockViews.remove(key)
                    refreshDockApps()
                }.onFailure(::showDesktopFileError)
            }
        },
    ))
}

internal fun MainActivity.DesktopHost.showDockActions(anchor: View, items: List<KotlinDesignActionMenu.Item>) {
    dockState.feedback.hide()
    hideDockWindowPreview()
    KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER, onShown = { menu ->
        dockWindowMenu = menu
        if (customization.autoHideDock) updateDockAutoVisibility()
        menu.setOnDismissListener {
            if (dockWindowMenu === menu) {
                dockWindowMenu = null
                if (customization.autoHideDock) updateDockAutoVisibility()
            }
        }
    })
}

internal fun MainActivity.DesktopHost.showDockMenu(anchor: View, app: DesktopApp?) {
    var group = 0
    fun MutableList<KotlinDesignActionMenu.Item>.action(
        label: String,
        icon: Int,
        destructive: Boolean = false,
        children: List<KotlinDesignActionMenu.Item> = emptyList(),
        invoke: () -> Unit = {},
    ) {
        add(KotlinDesignActionMenu.Item(size, label, group, icon, destructive = destructive,
            children = children, onInvoke = invoke))
    }
    fun update(value: DesktopCustomization) {
        customizationStore.save(value)
        applyDesktopCustomization(value)
    }
    val items = buildList<KotlinDesignActionMenu.Item> {
        if (app != null) {
            val key = app.instanceKey
            val windows = dockWindows(key)
            action("打开 ${app.label}", R.drawable.ic_open_24) { activateDockItem(app, anchor, -1) }
            for (id in windows) {
                val state = when {
                    id in minimizedWindowIds -> " · 已最小化"
                    niriManager.isFocused(id) -> " · 当前"
                    else -> ""
                }
                action("${windowApps[id]?.label}  #$id$state", R.drawable.ic_desktop_24) { focusColumn(id) }
            }
            if (windows.isNotEmpty()) {
                if (!isDockSession(app.packageName)) action("新建窗口", R.drawable.ic_add_24) {
                    val mode = if (isHostedToolApp(app)) DisplayMode.PlaceholderSurface else DisplayMode.PrivilegedVirtualDisplay
                    addWindow(app, mode, app.label, allowDuplicate = true,
                        launchOriginRect = NiriWindowMotion.anchorRect(anchor, rootLayer))
                }
                action(if (windows.size == 1) "关闭窗口" else "关闭全部窗口", R.drawable.ic_close_24, destructive = true) {
                    windows.forEach { id -> if (id in columnViews) removeColumn(id) }
                }
            }
            if (app.packageName.startsWith(LINK)) action("重命名文件", R.drawable.ic_edit_24) { renameDockFile(app) }
            if (app.packageName.startsWith(GROUP)) {
                action("重命名收纳", R.drawable.ic_edit_24) { editGroup(app) }
                val list = members(key)
                if (list.isNotEmpty()) {
                    val extract = list.mapIndexed { index, child ->
                        KotlinDesignActionMenu.Item(index, resolveDockEntry(child)?.label ?: child,
                            iconRes = R.drawable.ic_open_24) {
                            list.remove(child)
                            dockPrefs.edit().putString("members.$key", list.joinToString("\n")).apply()
                            pinnedDockIdentities.add(child)
                            persistPinnedDockIdentities()
                            refreshDockApps()
                        }
                    }
                    action("移出收纳", R.drawable.ic_folder_open_24, children = extract)
                }
                action("删除收纳", R.drawable.ic_delete_24, destructive = true) {
                    showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                        title = "删除收纳", message = "只移除收纳，里面的快捷方式将回到 Dock。",
                        negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                        positiveAction = DesktopMaterialDialogAction("delete", "删除") {
                            pinnedDockIdentities.addAll(list)
                            dockPrefs.edit().remove("members.$key").remove("label.$key").apply()
                            removeDockPin(key)
                        },
                    ))
                }
            } else if (!isDockSession(app.packageName) || key in pinnedDockIdentities) {
                val pinned = key in pinnedDockIdentities
                action(if (pinned) "从 Dock 移除" else "固定到 Dock",
                    if (pinned) R.drawable.ic_close_24 else R.drawable.ic_pin_24) {
                    togglePinnedDockApp(app)
                }
            }
            if (!isHostedToolApp(app) && !app.packageName.startsWith("androiddesktop.dock") &&
                app.userId == android.os.Process.myUid() / 100_000) {
                action("应用信息", R.drawable.ic_info_24) {
                    hostActivity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${app.packageName}")))
                }
            }
        }
        group = 1
        if (customization.displayMode == DesktopDisplayMode.Android) {
            action("固定应用", R.drawable.ic_add_24) { chooseMobileDockApps() }
        }
        action("新建收纳", R.drawable.ic_folder_add_24) { editGroup(null) }
        for ((name, label) in listOf(START to "开始菜单", BIN to "回收站")) {
            val shortcut = DesktopApp(label, name, "", label)
            if (shortcut.instanceKey !in pinnedDockIdentities) {
                action("添加$label", if (name == START) R.drawable.ic_apps_24 else R.drawable.ic_delete_24) { togglePinnedDockApp(shortcut) }
            }
        }
        group = 2
        val looks = listOf(DesktopSurfaceStyle.Liquid to "液态玻璃",
             DesktopSurfaceStyle.Gaussian to "磨砂玻璃", DesktopSurfaceStyle.Acrylic to "亚克力",
             DesktopSurfaceStyle.Transparent to "透明", DesktopSurfaceStyle.Solid to "纯色").mapIndexed { index, (style, label) ->
            val icon = if (customization.dockSurfaceStyle == style) R.drawable.ic_check_24 else R.drawable.ic_palette_24
            KotlinDesignActionMenu.Item(index, label, iconRes = icon) {
                update(customization.copy(dockSurfaceStyle = style))
            }
        }
        action("材质设置", R.drawable.ic_palette_24, children = looks)
        action("Dock 设置", R.drawable.ic_settings_24) { openSettingsPage("Dock") }
        action("关闭 Dock", R.drawable.ic_close_24, destructive = true) { update(customization.withActiveDock(false)) }
    }
    showDockActions(anchor, items)
}

internal fun MainActivity.DesktopHost.handleDockFileTarget(
    file: io.github.androiddesktop.files.DesktopFileDrag, x: Float, y: Float, commit: Boolean,
): Boolean {
    if (!dockDrag.binAt(x, y)) return false
    dockDrag.endExternal()
    if (commit) {
        val record = desktopItemStore.load().firstOrNull { it.id == file.desktopRecordId && it.filePath == file.path }
        if (record != null) desktopItemHost.moveToRecycleBin(listOf(record))
        else DesktopFeedback.show(rootLayer, "回收站只接收桌面上的引用，原文件未移动")
    }
    return true
}
