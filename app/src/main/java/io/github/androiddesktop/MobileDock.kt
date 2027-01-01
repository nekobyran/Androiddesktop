package io.github.androiddesktop

import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView

internal val DesktopCustomization.mobileDockActive: Boolean
    get() = displayMode == DesktopDisplayMode.Android && mobileDockEnabled

internal val DesktopCustomization.activeDockEnabled: Boolean
    get() = if (displayMode == DesktopDisplayMode.Android) mobileDockEnabled else dockEnabled

internal val DesktopCustomization.activeDockDirection: DesktopBarDirection
    get() = if (mobileDockActive) DesktopBarDirection.Bottom else dockDirection

internal val DesktopCustomization.dockScale: Float
    get() = if (mobileDockActive) (dockSizePercent * .0064f).coerceIn(.56f, .8f) else dockSizePercent / 100f

internal fun DesktopCustomization.withActiveDock(enabled: Boolean): DesktopCustomization =
    if (displayMode == DesktopDisplayMode.Android) copy(mobileDockEnabled = enabled) else copy(dockEnabled = enabled)

private const val MobileGapDp = 8

internal fun MainActivity.DesktopHost.mobileContentInsets(): Rect {
    if (!customization.mobileDockActive) return desktopSafeInsets
    return Rect(desktopSafeInsets).apply {
        bottom += dockSurfaceThicknessPx() + dp(MobileGapDp * 2)
    }
}

/** Only the app strip scrolls. Navigation remains reachable with any number of pins. */
internal fun MainActivity.DesktopHost.attachMobileDock(holder: FrameLayout, viewport: View, height: Int) {
    val gap = dp(MobileGapDp)
    fun bottomParams() = FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM).apply {
        setMargins(gap, 0, gap, gap)
    }
    holder.addView(dockGlass, bottomParams())
    val row = MaterialSurfaceControls.iconActionRow(hostActivity).apply {
        elevation = dockGlass.elevation + dp(1)
        setPaddingRelative(0, 0, gap, 0)
        addView(viewport, LinearLayout.LayoutParams(0, -1, 1f))
    }
    fun action(key: String, label: String, icon: Int, invoke: (View) -> Unit) {
        val name = hostActivity.desktopText(label)
        val button = taskbarButton(name, false, 1f, icon, invoke).apply {
            tag = "mobile-dock-$key"
            contentDescription = name
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(24))
        }
        row.addView(button, LinearLayout.LayoutParams(dp(48), dp(48)))
    }
    action("back", "返回", R.drawable.ic_browser_back_24) {
        hostActivity.onBackPressedDispatcher.onBackPressed()
    }
    action("home", "主页", R.drawable.ic_browser_home_24) {
        dismissTopmostDesktopOverlay()
        desktopItemHost.endMobileSelection()
        minimizeAllWindowsToDesktop()
    }
    action("recents", "多任务", R.drawable.ic_view_grid_24) { showMobileTasks(it) }
    holder.addView(row, bottomParams())
}

private fun MainActivity.DesktopHost.showMobileTasks(anchor: View) {
    if (DesktopWindowAccessibilityService.showRecentsFromDock()) return
    val windows = windowApps.filter { (id, app) ->
        id in columnViews && id !in closingWindowIds && !app.packageName.startsWith(internalDialogPackagePrefix)
    }
    val running = windows.values.mapTo(mutableSetOf()) { it.instanceKey }
    val items = buildList {
        for ((id, app) in windows) {
            add(KotlinDesignActionMenu.Item(size + 1, app.label, iconRes = R.drawable.ic_desktop_24) {
                focusColumn(id)
            })
        }
        for (app in mobileLibrary.recentDockApps()) {
            if (app.instanceKey in running) continue
            add(KotlinDesignActionMenu.Item(size + 1, app.label, groupId = 1, iconRes = R.drawable.ic_apps_24) {
                openAppFromChrome(app, anchor)
            })
        }
    }
    if (items.isEmpty()) {
        DesktopFeedback.show(rootLayer, hostActivity.desktopText("暂无最近应用"))
    } else {
        KotlinDesignActionMenu.show(anchor, items)
    }
}

internal fun MainActivity.DesktopHost.chooseMobileDockApps() {
    val apps = launchableAppsCache.orEmpty().filter(mobileLibrary::visibleInDock)
        .distinctBy { it.instanceKey }.sortedBy { it.label }
    if (apps.isEmpty()) {
        toggleLauncher(true)
        return
    }
    val list = ListView(hostActivity).apply {
        choiceMode = ListView.CHOICE_MODE_MULTIPLE
        adapter = ArrayAdapter(hostActivity, android.R.layout.simple_list_item_multiple_choice, apps.map { it.label })
        apps.forEachIndexed { index, app -> setItemChecked(index, app.instanceKey in pinnedDockIdentities) }
    }
    AppWindowDialog(hostActivity)
        .setTitle(hostActivity.desktopText("固定应用"))
        .setView(list)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(hostActivity.desktopText("完成")) { _, _ ->
            apps.forEachIndexed { index, app ->
                if (list.isItemChecked(index)) pinnedDockIdentities.add(app.instanceKey)
                else pinnedDockIdentities.remove(app.instanceKey)
            }
            persistPinnedDockIdentities()
            refreshDockApps()
        }.show()
}
