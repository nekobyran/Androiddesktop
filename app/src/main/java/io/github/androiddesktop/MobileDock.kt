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

internal val DesktopCustomization.mobileCoreWindows: Boolean
    get() = displayMode == DesktopDisplayMode.Android && pseudoWindowEnabled

internal val DesktopCustomization.takeOverNavigation: Boolean
    get() = mobileCoreWindows && navigationTakeoverEnabled

internal val DesktopCustomization.activeDockDirection: DesktopBarDirection
    get() = dockDirection

internal val DesktopCustomization.dockScale: Float
    get() = dockSizePercent / 100f

internal fun DesktopCustomization.withActiveDock(enabled: Boolean): DesktopCustomization =
    if (displayMode == DesktopDisplayMode.Android) copy(mobileDockEnabled = enabled) else copy(dockEnabled = enabled)

internal fun MainActivity.DesktopHost.navigationHeight() = if (customization.takeOverNavigation) dp(52) else 0

internal fun MainActivity.DesktopHost.mobileContentInsets() =
    Rect(desktopSafeInsets).apply { bottom += navigationHeight() }

internal class MobileNavigation(private val host: MainActivity.DesktopHost) {
    private val activity = host.hostActivity
    private val strip = MaterialSurfaceControls.iconActionRow(activity)
    private val viewport = android.widget.HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip)
    }
    private var keys: List<String> = emptyList()
    val bar = LinearLayout(activity).apply {
        tag = "mobile-navigation"
        gravity = Gravity.CENTER
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(Material3Tokens.SurfaceContainer)
        isClickable = true
        layoutParams = FrameLayout.LayoutParams(-1, host.navigationHeight(), Gravity.BOTTOM)
        addView(viewport, LinearLayout.LayoutParams(0, -1, 1f))
    }

    init {
        fun action(key: String, label: String, icon: Int, invoke: (View) -> Unit) {
            val name = activity.desktopText(label)
            val button = android.widget.ImageButton(activity).apply {
                tag = "mobile-dock-$key"
                contentDescription = name
                setImageResource(icon)
                applyEntryIconTint(this, Material3Tokens.OnSurface)
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                val padding = host.dp(13)
                setPadding(padding, padding, padding, padding)
                background = Material3Tokens.ripple(Color.TRANSPARENT, host.dp(24))
                AppMotion.installPressFeedback(this)
                setOnClickListener { invoke(this) }
            }
            bar.addView(button, LinearLayout.LayoutParams(host.dp(48), host.dp(48)))
        }
        action("back", "返回", R.drawable.ic_browser_back_24) {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        action("home", "主页", R.drawable.ic_browser_home_24) {
            host.dismissTopmostDesktopOverlay()
            host.desktopItemHost.endMobileSelection()
            host.minimizeAllWindowsToDesktop()
        }
        action("recents", "多任务", R.drawable.ic_view_grid_24) { host.showMobileTasks(it) }
        insets()
        refresh()
    }

    fun insets() {
        val safe = host.desktopSafeInsets
        bar.setPadding(safe.left, 0, safe.right, safe.bottom)
        val height = host.navigationHeight() + safe.bottom
        if (bar.layoutParams.height != height) bar.layoutParams = bar.layoutParams.apply { this.height = height }
    }

    fun refresh() {
        val active = host.fullscreenFront && !host.barsState.chromeSuppressedByShell
        val apps = if (active) buildList<DesktopApp> {
            for (key in host.pinnedDockIdentities) {
                val app = host.resolveDockEntry(key) ?: continue
                if (host.mobileLibrary.visibleInDock(app)) add(app)
            }
            for (id in host.dockWindowPlan().running) {
                val app = host.windowApps[id] ?: continue
                if (!app.packageName.startsWith(host.internalDialogPackagePrefix)) add(host.builtinDisplayApp(app))
            }
        }.distinctBy { it.instanceKey } else emptyList()
        viewport.visibility = if (apps.isEmpty()) View.GONE else View.VISIBLE
        val next = apps.map { it.instanceKey }
        if (keys == next) return
        keys = next
        strip.removeAllViews()
        for (app in apps) {
            val button = android.widget.ImageButton(activity).apply {
                tag = "mobile-nav-" + app.instanceKey
                contentDescription = app.label
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setImageDrawable(host.resolveAppIcon(app))
                val inset = host.dp(5)
                setPadding(inset, inset, inset, inset)
                background = Material3Tokens.ripple(Color.TRANSPARENT, host.dp(24))
                setOnClickListener { host.activateDockItem(app, it, host.niriManager.focusedId) }
                setOnLongClickListener {
                    host.showDockMenu(it, app)
                    true
                }
            }
            strip.addView(button, LinearLayout.LayoutParams(host.dp(48), host.dp(48)))
        }
    }
}

private fun MainActivity.DesktopHost.showMobileTasks(anchor: View) {
    if (!customization.mobileCoreWindows && DesktopWindowAccessibilityService.showRecentsFromDock()) return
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
