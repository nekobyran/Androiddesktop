package io.github.androiddesktop

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import eightbitlab.com.blurview.CroppedBlurView as BlurView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import io.github.androiddesktop.MainActivity.ResizableLauncherLayout
import io.github.androiddesktop.MainActivity.StartMenuScrollView

private const val START_MENU_TILE_WIDTH_DP = 512
private const val START_MENU_PINNED_WIDTH_DP = 480

internal class DesktopActivityBarsState {
    var desktopSelectionController: DesktopSelectionController? = null
    /** 桌面上下文菜单的 1px 落点锚点；复用它让菜单跟随鼠标/手指落点。 */
    var desktopMenuAnchorHost: FrameLayout? = null
    var chromeSuppressedByShell = false
    var startMenuBackdrop: StartMenuAttachedBackdrop? = null
    lateinit var scaleValueView: TextView
    var bottomBarIdentitySignature: List<String> = emptyList()
    var startMenuBody: LinearLayout? = null
    var startMenuAppsSignature: String = ""
    val isScaleValueViewInitialized get() = ::scaleValueView.isInitialized
}

internal fun MainActivity.DesktopHost.buildTopBar(): View {
    with(barsState) {
        with(hostActivity) {
            desktopSystemUi?.dispose()
                    val controller = DesktopSystemUiController(
                activity = this,
                blurTarget = if (customization.surfaces.wallpaperOnly) shellLayoutState.wallpaperBlurTarget else desktopBlurTarget,
                callbacks = object : DesktopSystemUiController.Callbacks {
                                    override fun activeAppTitle(): String {
                        val focusedId = niriManager.focusedId
                        return focusedId?.let { windowApps[it]?.label } ?: "Androiddesktop"
                    }
                                    override fun runningAppCount(): Int = niriManager.snapshot().windows.size
                    override fun runningApps(): List<DesktopApp> = windowApps.values
                        .filter { it.packageName.isNotBlank() }
                        .distinctBy { it.instanceKey }
                        .map(::builtinDisplayApp)
                    override fun focusedAppIdentity(): String? = niriManager.focusedId.takeIf { it >= 0 }?.let { windowApps[it]?.instanceKey }
                    override fun focusRunningApp(identity: String, anchor: View) {
                        val id = windowApps.entries.lastOrNull { it.value.instanceKey == identity }?.key ?: return
                        if (columnViews.containsKey(id)) {
                            val origin = NiriWindowMotion.anchorRect(anchor, rootLayer)
                            focusColumn(id, restoreOrigin = origin)
                        }
                    }
                    override fun resolveAppIcon(app: DesktopApp, tint: Int): Drawable = resolveLauncherIconFast(app, tint)
                    override fun coreStatusLabel(): String = topBarCoreStatusLabel
                    override fun coreStatusDescription(): String = topBarCoreStatusDescription
                    override fun customization(): DesktopCustomization = customization
                    override fun keepAwake(enabled: Boolean) {
                        val next = customizationStore.load().copy(keepScreenOn = enabled)
                        customizationStore.save(next)
                        applyDesktopCustomization(next)
                        settingsPanels.values.toList().forEach { it.refreshFromStore() }
                    }
                    override fun onTopBarHeightChanged(bar: View) {
                        if (finderBar === bar) {
                            applyDesktopSafeInsets()
                            updateTopDockOffsets()
                        }
                    }


                    override fun showLauncher(focusSearch: Boolean) {

                        toggleLauncher(true)
                        if (focusSearch) {
                            launcherPanel.post {
                                launcherSearchInput.requestFocus()
                                launcherSearchInput.selectAll()
                            }
                        }
                    }

                    override fun showDesktop() {
                        niriManager.snapshot().windows
                            .map { it.windowId }
                            .filter { it !in minimizedWindowIds }
                            .forEach(::minimizeWindow)
                    }

                                    override fun openSettings() = openAppFromChrome(settingsApp())
                    override fun openCoreSetup() = toggleWirelessGuide(true)
                                    override fun openTools() = toggleToolsPanel(true)

                    override fun workspaceAction(action: DesktopShortcutAction) {
                        executeDesktopAction(action)
                    }
                    override fun openWorkbench() = toggleWorkbench(true)
                    override fun openMobileWorkbench() = openMobileWorkbenchMode()
                    override fun openKeymapEditor() {
                        // 需求 17：只列出真实安装的应用（内部工具没有独立触摸面，映射无意义）。
                        val apps = (launchableAppsCache ?: emptyList()).filter {
                            it.packageName.isNotBlank() && !it.packageName.startsWith("io.github.androiddesktop.internal.")
                        }
                        KeymapEditorPanel.show(hostActivity, apps) {
                            DesktopFeedback.show(rootLayer, hostActivity.desktopText("键位映射已保存，重新打开该应用窗口后生效"))
                        }
                    }
                    override fun openPerformance() = showPerformanceSnapshot()
                    override fun showDisplayOutput() = showDisplayOutputDialog()
                    override fun pickWallpaper() = pickDesktopWallpaper()

                    override fun addDesktopWidget(type: DesktopWidgetType) {
                        desktopWidgetHost.add(type)
                    }
                    override fun showAppWidgetPicker() {
                        desktopAppWidgetController?.showPicker()
                    }
                    override fun createDesktopFolder() = desktopItemHost.createFolder()
                    override fun addAppToDesktop() = desktopItemHost.addAppToDesktop()
                    override fun arrangeDesktopItems() = desktopItemHost.arrange()
                    override fun refreshDesktop() {
                        loadLauncherAppsAsync()
                        desktopItemHost.refresh()
                        rebuildDesktopChrome()
                    }
                    override fun shortcutLabel(action: DesktopShortcutAction): String =
                        (shortcuts[action] ?: shortcutStore.defaultFor(action)).displayLabel(customization.superKeyStyle)
                    override fun toggleTheme() {
                        val next = if (customization.themeMode == DesktopThemeMode.Dark) DesktopThemeMode.Light else DesktopThemeMode.Dark
                        customizationStore.save(customization.copy(themeMode = next))
                        applyDesktopCustomization(customization.copy(themeMode = next))
                    }
                    override fun requestNotificationPermission() = ensurePairingNotificationPermission()
                },
            )
                    desktopSystemUi = controller
            controller.installDesktopContextMenu(desktopLayer)
            val selection = desktopSelectionController ?: DesktopSelectionController(
                desktopLayer,
                { desktopItemHost.selectionViews() },
                { customization.displayMode == DesktopDisplayMode.Desktop },
                desktopItemHost::setSelectedItems,
            ).also { desktopSelectionController = it }
            selection.onEmptyLongPress = { x, y -> showDesktopContextMenuAt(x, y) }
            selection.onEmptyContextClick = { x, y -> showDesktopContextMenuAt(x, y) }
            selection.install(controller::updateDesktopPointer)
            return controller.buildTopBar()
        }
    }
}

/**
 * Android 的 PopupWindow 以锚点视图的实际屏幕位置定位；直接把尚未布局的 1px
 * 视图塞进桌面层会得到 (0,0)，菜单就固定跑到左上角。这里先把锚点宿主放到
 * 落点并等待布局，再交给既有的桌面菜单，保证弹窗跟随落点。
 */
private fun MainActivity.DesktopHost.showDesktopContextMenuAt(x: Float, y: Float) {
    with(barsState) {
        with(hostActivity) {
            val controller = desktopSystemUi ?: return
            val host = desktopMenuAnchorHost ?: FrameLayout(this).apply {
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                alpha = 0f
                desktopLayer.addView(this, FrameLayout.LayoutParams(1, 1))
                desktopMenuAnchorHost = this
            }
            val params = host.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = x.toInt().coerceIn(0, (desktopLayer.width - 1).coerceAtLeast(0))
            params.topMargin = y.toInt().coerceIn(0, (desktopLayer.height - 1).coerceAtLeast(0))
            host.layoutParams = params
            host.requestLayout()
            host.doOnPreDraw { if (!isFinishing && !isDestroyed) controller.showDesktopContextMenu(host, 0f, 0f) }
        }
    }
}

private fun MainActivity.DesktopHost.showDisplayOutputDialog() {
    with(hostActivity) {
        val controller = displayOutputController
        val displays = controller.availableDisplays()
        val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("外接显示器\n$displayOutputStatus")
            .setNegativeButton(hostActivity.desktopText("关闭"), null)
            .setNeutralButton(hostActivity.desktopText("停止输出")) { _, _ ->
                controller.stop()
                displayOutputStatus = hostActivity.desktopText("桌面输出已停止")
                DesktopFeedback.show(rootLayer, displayOutputStatus)
            }
        if (displays.isNotEmpty()) {
            builder.setItems(displays.map { it.name }.toTypedArray()) { _, index ->
                controller.start(displays[index].displayId)
            }
        } else {
            builder.setMessage(hostActivity.desktopText("未发现可用显示器"))
        }
        builder.show()
    }
}

/** 需求 11：读取所有正在运行的窗口，异步补缩略图（PixelCopy 抓帧，失败回落图标）。 */
internal fun MainActivity.DesktopHost.buildMobileWindows(): List<WorkbenchMobileModeView.MobileWindow> {
    with(hostActivity) {
        return niriManager.snapshot().windows.filterNot { it.windowId in closingWindowIds }.map { state ->
            val app = windowApps[state.windowId]
            val label = app?.label ?: "窗口 ${state.windowId}"
            val icon = app?.let { runCatching { resolveLauncherIconFast(it) }.getOrNull() }
            val preview = mobileThumbCache.request(state.windowId, columnViews[state.windowId])
            WorkbenchMobileModeView.MobileWindow(
                windowId = state.windowId,
                label = label,
                icon = icon,
                thumbnail = preview?.bitmap,
                thumbnailPending = preview?.pending == true,
                focused = state.focused,
            )
        }
    }
}

/**
 * 需求 11：切换窗口。位置互换的连续动效由 WorkbenchMobileModeView 的叠层快照负责，
 * 这里把真实窗口聚焦并恢复到主显示区。
 */
internal fun MainActivity.DesktopHost.onMobileSwitchRequest(request: WorkbenchMobileModeView.SwitchRequest): Boolean {
    with(hostActivity) {
        val frame = columnViews[request.windowId] as? BorderlessDesktopWindow ?: return false
        if (request.windowId in closingWindowIds) return false
        focusColumn(request.windowId)
        if (request.destination == WorkbenchMobileModeView.SwitchDestination.RETURN_TO_DESKTOP) return true
        // 需求 11：切换后把选中窗口真正放大到移动模式的主显示区，
        // 而不是只切焦点、让真实窗口回到平铺列造成跳变。
        val mainRectF = request.mainRect
        val mainRect = if (mainRectF.width() > 1f && mainRectF.height() > 1f) {
            Rect(
                mainRectF.left.roundToInt(),
                mainRectF.top.roundToInt(),
                mainRectF.right.roundToInt(),
                mainRectF.bottom.roundToInt(),
            )
        } else {
            voyageWorkbench?.mobileModeMainRect() ?: return false
        }
        val workbench = voyageWorkbench ?: return false
        val workbenchOrigin = IntArray(2).also(workbench::getLocationInWindow)
        val windowOrigin = IntArray(2).also(windowLayer::getLocationInWindow)
        val target = Rect(mainRect).apply {
            offset(workbenchOrigin[0] - windowOrigin[0], workbenchOrigin[1] - windowOrigin[1])
        }
        if (target.width() <= 0 || target.height() <= 0) return false
        niriManager.setFloating(request.windowId, true)
        val from = frame.currentBounds()
        NiriWindowMotion.animateBounds(frame, from, target) { bounds -> frame.applyWindowBounds(bounds) }
        return true
    }
}

private fun MainActivity.DesktopHost.toggleWorkbench(forceVisible: Boolean? = null) {
    with(hostActivity) {
        if (customization.displayMode == DesktopDisplayMode.Android) return
        if (!customization.workbenchEnabled) {
            DesktopFeedback.show(rootLayer, hostActivity.desktopText("领航工作台已在设置中关闭"))
            return
        }
        val workbench = voyageWorkbench ?: VoyageWorkbenchView(
            context = this,
            blurTarget = desktopBlurTarget,
            availableApps = {
                launchableAppsCache.orEmpty().filter { app ->
                    app.packageName.isNotBlank() && !app.packageName.startsWith("io.github.androiddesktop.internal.")
                }
            },
            resolveApp = ::resolveAppIdentity,
            resolveIcon = ::resolveLauncherIconFast,
            privilegeChannel = { customization.privilegeChannel },
            onSessionState = { app, state ->
                Log.i(
                    "AndroiddesktopRoute",
                    "workbench target=${app.packageName} displayId=${state.displayId ?: -1} core=${state.coreConnected} launched=${state.launched} terminal=${state.terminalFailure} message=${state.message.take(480)}",
                )
                if (state.terminalFailure) {
                    voyageWorkbench?.close()
                    rootLayer.postDelayed(
                        { showAppLaunchFailureDialog(app) },
                        AppMotion.duration(this, 180L),
                    )
                }
            },
            onOpenStateChanged = ::setDesktopChromeSuppressed,
            // 需求 11：移动模式自动读取正在运行的窗口并列出缩略图。
            mobileWindows = ::buildMobileWindows,
            onMobileSwitch = { onMobileSwitchRequest(it) },
        ).also { view ->
            voyageWorkbench = view
            rootLayer.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        val show = forceVisible ?: !workbench.isOpen()
        if (show) {
            toggleLauncher(false)
            toggleToolsPanel(false)
            toggleStartMenu(false)
            workbench.bringToFront()
            workbench.open()
        } else {
            workbench.close()
        }
    }
}

/**
 * 需求 11：移动模式是桌面内的工作台**模式**，不是启动器里的独立 App。
 * 入口只在桌面菜单；点击后把它放进独立任务栈（MobileWorkbenchActivity），
 * 窗口快照与切换通过进程内 WorkbenchBridge 复用本 Activity 的实时窗口列表。
 */
private fun MainActivity.DesktopHost.openMobileWorkbenchMode() {
    with(hostActivity) {
        if (customization.displayMode == DesktopDisplayMode.Android) return
        // 需求 11：每次进入移动模式重新抓一帧缩略图，避免展示过期画面。
        mobileThumbCache.clear()
        startActivity(
            Intent(this, MobileWorkbenchActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
                )
            },
        )
    }
}

internal fun MainActivity.DesktopHost.setDesktopChromeSuppressed(suppressed: Boolean) {
    with(barsState) {
        with(hostActivity) {
            chromeSuppressedByShell = suppressed
            applyDesktopChromeSuppression()
        }
    }
}

internal fun MainActivity.DesktopHost.applyDesktopChromeSuppression() {
    with(barsState) {
        with(hostActivity) {
            val suppressed = chromeSuppressedByShell || compactPickerExpanded || fullscreenFront
            chromeSuppressed = suppressed
            if (suppressed) {
                bottomBarInfo?.dismiss()
                hideDockWindowPreview()
                startMenuPanel?.visibility = View.GONE
                clearStartMenuBackdrop()
                scheduleStartMenuTileRefresh(false)
                dockIdleHideToken += 1
                desktopChromeViews().forEach { view ->
                    view.animate().cancel()
                    if (AppMotion.reducedMotion(this)) {
                        view.alpha = 0f
                        if (view === finderBar) view.translationY = 8f * resources.displayMetrics.density
                        view.visibility = View.INVISIBLE
                        return@forEach
                    }
                    view.animate()
                        .alpha(0f)
                        .translationY(if (view === finderBar) 8f * resources.displayMetrics.density else 0f)
                        .setDuration(MotionTokens.DmsShortMs)
                        .withEndAction { if (chromeSuppressed) view.visibility = View.INVISIBLE }
                        .start()
                }
                return
            }
            finderBar?.let { view ->
                view.animate().cancel()
                // 全屏窗口前台时不允许恢复顶栏；否则会重新占用顶部高度压住全屏内容。
                view.visibility = when {
                    !customization.finderEnabled -> View.GONE
                    fullscreenFront -> View.INVISIBLE
                    else -> View.VISIBLE
                }
                if (customization.finderEnabled && !fullscreenFront) AppMotion.showTopBarChrome(view)
            }
            bottomBar?.let { view ->
                view.animate().cancel()
                view.visibility = if (customization.bottomBarEnabled) View.VISIBLE else View.GONE
                if (customization.bottomBarEnabled) {
                    if (AppMotion.reducedMotion(this)) view.alpha = 1f
                    else view.animate().alpha(1f).setDuration(MotionTokens.DmsShortMs).start()
                }
            }
            updateDockAutoVisibility()
        }
    }
}

private fun MainActivity.DesktopHost.desktopChromeViews(): List<View> = with(hostActivity) {
    listOfNotNull(
        finderBar,
        if (isDockHolderInitialized) dockHolder else null,
        bottomBar,
    )
}

internal fun MainActivity.DesktopHost.scheduleFinderClockTick() {
    with(hostActivity) {
        val clock = finderClockView ?: return
        clock.removeCallbacks(finderClockTicker)
        finderClockTicker.run()
    }
}

internal fun MainActivity.DesktopHost.currentFinderClockText(): String {
    with(hostActivity) {
        val pattern = buildString {
            if (customization.finderShowDate) append("M月d日 ")
            append(if (customization.finderShowSeconds) "HH:mm:ss" else "HH:mm")
        }
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
    }
}

private fun MainActivity.DesktopHost.currentBatteryText(): String {
    with(hostActivity) {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra("level", -1) ?: -1
        val scale = battery?.getIntExtra("scale", 100) ?: 100
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        return if (percent >= 0) "电量 $percent%" else hostActivity.desktopText("电量 --")
    }
}

    /**
     * 需求 13 托盘入口：把当前所有普通窗口收起，回到干净桌面。
     * 与 DesktopSystemUiController 的 showDesktop() 语义保持一致。
     */
private fun MainActivity.DesktopHost.minimizeAllWindowsToDesktop() {
    with(hostActivity) {
            niriManager.snapshot().windows
                .map { it.windowId }
                .filter { it !in minimizedWindowIds }
                .forEach(::minimizeWindow)
    }
}

internal fun MainActivity.DesktopHost.buildBottomBar(): View {
    with(hostActivity) {
        val vertical = customization.bottomBarDirection.vertical
        val scale = customization.bottomBarSizePercent / 100f
        fun scaled(value: Int): Int = dp((value * scale).toInt().coerceAtLeast(1))

        val holder = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            clipChildren = false
        }
        // 需求 13：内容按「左侧系统入口 / 中间运行应用 / 右侧托盘」分组，
        // 由 DesktopBottomBarVariants 决定是全宽、单岛、双岛还是三岛。
        val systemGroup = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(scaled(4), scaled(3), scaled(4), scaled(3))
        }
        systemGroup.addView(taskbarButton(hostActivity.desktopText("开始"), vertical, scale, R.drawable.ic_material_apps_24) { toggleStartMenu() })
        systemGroup.addView(taskbarButton(hostActivity.desktopText("启动台"), vertical, scale, R.drawable.ic_launchpad_apps_24) { toggleLauncher() })
        systemGroup.addView(taskbarButton(hostActivity.desktopText("设置"), vertical, scale, R.drawable.ic_settings_24) { anchor -> openAppFromChrome(settingsApp(), anchor) })
        bottomBarSystemGroup = systemGroup
        bottomBarAppsRow = if (customization.bottomBarShowRunningApps) LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(scaled(3), scaled(2), scaled(3), scaled(2))
        } else null
        val trayGroup = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(scaled(4), scaled(3), scaled(4), scaled(3))
        }
        trayGroup.addView(taskbarButton(hostActivity.desktopText("桌面"), vertical, scale, R.drawable.ic_desktop_24) { minimizeAllWindowsToDesktop() })
        bottomBarTrayGroup = trayGroup
        if (customization.bottomBarShowClock || customization.bottomBarShowSystemInfo) {
            bottomBarInfo = BottomBarInfo(
                context = this,
                host = rootLayer,
                direction = customization.bottomBarDirection,
                showClock = customization.bottomBarShowClock,
                showSystemInfo = customization.bottomBarShowSystemInfo,
                batteryText = ::currentBatteryText,
                barForAnchor = { anchor ->
                    generateSequence(anchor) { it.parent as? View }.firstOrNull { it is BlurView } ?: anchor
                },
            ).also(trayGroup::addView)
        }
        val capacityListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) systemGroup.post { refreshBottomBarApps() }
        }
        systemGroup.addOnLayoutChangeListener(capacityListener)
        trayGroup.addOnLayoutChangeListener(capacityListener)

        val style = customization.bottomBarSurfaceStyle
        val effects = customization.surfaces
        val blurEnabled = effects.blurEnabled && (style == DesktopSurfaceStyle.Gaussian || style == DesktopSurfaceStyle.Acrylic)
        val requestedAlpha = effects.alpha(customization.bottomBarOpacityPercent)
        val surfaceColor = when (style) {
            DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.58f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, (requestedAlpha * 0.52f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
            DesktopSurfaceStyle.Solid -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, effects.alpha())
        }
        val borderColor = if (style == DesktopSurfaceStyle.Transparent) {
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 40)
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, (requestedAlpha * 0.35f).toInt().coerceIn(24, 110))
        }
        val makeIsland: (View) -> View = { inner ->
            BlurView(this).apply {
                clipToOutline = true
                clipChildren = true
                elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
                background = Material3Tokens.surface(if (blurEnabled) Color.TRANSPARENT else surfaceColor, scaled(15), borderColor, 1)
                if (blurEnabled) {
                    val target = if (effects.wallpaperOnly) shellLayoutState.wallpaperBlurTarget else desktopBlurTarget
                    val blurController = setupWith(target).setOverlayColor(surfaceColor)
                    blurController.setBlurRadius(scaled(if (style == DesktopSurfaceStyle.Acrylic) 30 else 22).toFloat())
                }
                val thickness = scaled(if (vertical) 58 else 56).coerceAtLeast(dp(if (vertical) 58 else 56))
                addView(
                    inner,
                    FrameLayout.LayoutParams(
                        if (customization.bottomBarLayoutStyle == DesktopBottomBarLayoutStyle.FullWidth) {
                            ViewGroup.LayoutParams.MATCH_PARENT
                        } else {
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        },
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    ),
                )
                minimumHeight = thickness
                minimumWidth = if (vertical) thickness else 0
            }
        }
        DesktopBottomBarVariants.build(
            context = this,
            config = customization,
            holder = holder,
            makeIsland = makeIsland,
            leftContent = systemGroup,
            centerContent = bottomBarAppsRow,
            rightContent = trayGroup,
        )
        for (index in 0 until holder.childCount) {
            holder.getChildAt(index).addOnLayoutChangeListener { view, l, t, r, b, ol, ot, oldR, oldB ->
                if (customization.dockDirection == customization.bottomBarDirection) updateDockOffsets()
                applyDesktopItemChromeInsets()
                if (r - l != oldR - ol || b - t != oldB - ot) view.post { refreshBottomBarApps() }
            }
        }
        refreshBottomBarApps()
        return holder
    }
}

/**
 * 启动台火箭图标自带浅灰圆形底色，单色 tint 会把底色和火箭压成一整块，
 * 因此这几个入口对它跳过 tint，其余图标保持原来的内容色。
 */
internal fun MainActivity.DesktopHost.applyEntryIconTint(image: ImageView, iconRes: Int, tint: Int) {
    with(hostActivity) {
        image.imageTintList = ColorStateList.valueOf(tint)
    }
}

private fun MainActivity.DesktopHost.taskbarButton(label: String, vertical: Boolean, scale: Float, iconRes: Int, onClick: (View) -> Unit): View = with(hostActivity) {
    LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = "androiddesktop-taskbar-$label"
            background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 104), dp(10))
            AppMotion.installPressFeedback(this)
            val size = dp((22 * scale).toInt().coerceAtLeast(18))
            val icon = ImageView(hostActivity).apply {
                setImageResource(iconRes)
                applyEntryIconTint(this, iconRes, Material3Tokens.OnSurface)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(icon, LinearLayout.LayoutParams(size, size))
            setOnClickListener { onClick(icon) }
            layoutParams = LinearLayout.LayoutParams(
                dp(((if (vertical) 38 else 42) * scale).toInt().coerceAtLeast(48)),
                dp(((if (vertical) 42 else 38) * scale).toInt().coerceAtLeast(48)),
            ).apply {
                if (vertical) bottomMargin = dp(3) else rightMargin = dp(3)
            }
        }
}

internal fun MainActivity.DesktopHost.refreshBottomBarApps() {
    with(barsState) {
        with(hostActivity) {
            val row = bottomBarAppsRow ?: return
            val snapshot = niriManager.snapshot()
            val focusedId = snapshot.focusedWindowId
            val focusedIdentity = focusedId.takeIf { it >= 0 }?.let { windowApps[it]?.instanceKey }
            val liveIds = snapshot.windows.map { it.windowId }.toHashSet()
            // 窗口和视图同时存在才计入；同一应用的多个窗口合并，包含最小化窗口。
            val grouped = windowApps.entries
                .filter { (id, app) ->
                    id in liveIds && id in columnViews && id !in closingWindowIds && app.packageName.isNotBlank() &&
                        !app.packageName.startsWith(internalDialogPackagePrefix)
                }
                .groupBy { it.value.instanceKey }
                .map { (_, entries) -> entries.first().value to entries.map { it.key } }
            val vertical = customization.bottomBarDirection.vertical
            val extent = if (vertical) rootLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                else rootLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val system = bottomBarSystemGroup
            val tray = bottomBarTrayGroup
            val fixed = if (vertical) (system?.height ?: 0) + (tray?.height ?: 0)
                else (system?.width ?: 0) + (tray?.width ?: 0)
            val itemExtent = dp((42 * customization.bottomBarSizePercent / 100f).toInt().coerceAtLeast(48) + 3)
            val slots = ((extent - fixed - dp(56)).coerceAtLeast(0) / itemExtent).coerceIn(0, 8)
            val maxVisible = if (grouped.size > slots) (slots - 1).coerceAtLeast(0) else slots
            val visible = grouped.take(maxVisible)
            val hidden = grouped.drop(maxVisible)
            val signature = grouped.map { (app, ids) ->
                "${app.instanceKey}:${app.label}:${ids.joinToString(",")}"
            } + listOf("capacity:$maxVisible") + if (hidden.isEmpty()) emptyList() else listOf("overflow:${hidden.sumOf { it.second.size }}")
            if (signature == bottomBarIdentitySignature && row.childCount == visible.size + hidden.size.coerceAtMost(1)) {
                visible.forEachIndexed { index, (app, _) ->
                    val item = row.getChildAt(index) as FrameLayout
                    val selected = app.instanceKey == focusedIdentity
                    if (item.isSelected != selected) setBottomBarFocus(item, selected, vertical)
                }
                return
            }
            bottomBarIdentitySignature = signature
            row.removeAllViews()
            val scale = customization.bottomBarSizePercent / 100f
            visible.forEach { (app, ids) ->
                val focused = focusedIdentity != null && focusedIdentity == app.instanceKey
                row.addView(bottomBarAppItem(app, ids, focused, vertical, scale))
            }
            if (hidden.isNotEmpty()) {
                val hiddenCount = hidden.sumOf { it.second.size }
                row.addView(TextView(this).apply {
                    text = "+$hiddenCount"
                    textSize = 11f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    gravity = Gravity.CENTER
                    background = Material3Tokens.ripple(
                        ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 96),
                        dp(10),
                    )
                    AppMotion.installPressFeedback(this)
                    contentDescription = "还有 $hiddenCount 个窗口"
                    setOnClickListener { anchor ->
                        showBottomBarWindowsMenu(anchor, hidden.flatMap { it.second })
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        dp(((if (vertical) 38 else 42) * scale).toInt().coerceAtLeast(48)),
                        dp(((if (vertical) 42 else 38) * scale).toInt().coerceAtLeast(48)),
                    ).apply {
                        if (vertical) bottomMargin = dp(3) else rightMargin = dp(3)
                    }
                })
            }
        }
    }
}

/** 底栏运行应用项：图标 + 运行/焦点指示，支持多窗口选择、长按固定和右键菜单。 */
private fun MainActivity.DesktopHost.bottomBarAppItem(
    app: DesktopApp,
    ids: List<Int>,
    focused: Boolean,
    vertical: Boolean,
    scale: Float,
): View {
    with(hostActivity) {
        val iconSize = ((22 * scale).toInt()).coerceIn(18, 32)
        val item = FrameLayout(this).apply {
            contentDescription = "androiddesktop-taskbar-running-${app.instanceKey}"
            AppMotion.installPressFeedback(this)
            setOnClickListener {
                if (ids.size > 1) {
                    showBottomBarWindowsMenu(this, ids)
                } else {
                    ids.firstOrNull()?.let(::focusColumn)
                }
            }
            setOnLongClickListener {
                togglePinnedDockApp(app)
                true
            }
            setOnContextClickListener {
                showBottomBarWindowsMenu(this, ids)
                true
            }
        }
        item.addView(
            iconView(app, iconSize).apply { (layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = 0 },
            FrameLayout.LayoutParams(dp(iconSize), dp(iconSize), Gravity.CENTER),
        )
        val barLong = dp(14)
        val barShort = dp(3)
        item.addView(
            View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(if (focused) Material3Tokens.Primary else ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 170))
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            FrameLayout.LayoutParams(
                if (vertical) barShort else barLong,
                if (vertical) barLong else barShort,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = dp(4) },
        )
        setBottomBarFocus(item, focused, vertical)
        item.layoutParams = LinearLayout.LayoutParams(
            dp(((if (vertical) 38 else 42) * scale).toInt().coerceAtLeast(48)),
            dp(((if (vertical) 42 else 38) * scale).toInt().coerceAtLeast(48)),
        ).apply {
            if (vertical) bottomMargin = dp(3) else rightMargin = dp(3)
        }
        return item
    }
}

private fun MainActivity.DesktopHost.setBottomBarFocus(item: FrameLayout, focused: Boolean, vertical: Boolean) {
    with(hostActivity) {
        item.isSelected = focused
        val color = if (focused) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainerHighest
        item.background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(color, 96), dp(10))
        val bar = item.getChildAt(1)
        val length = if (focused) 1f else 6f / 14f
        bar.scaleX = if (vertical) 1f else length
        bar.scaleY = if (vertical) length else 1f
        (bar.background as GradientDrawable).setColor(
            if (focused) Material3Tokens.Primary else ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 170),
        )
    }
}

private fun MainActivity.DesktopHost.showBottomBarWindowsMenu(anchor: View, ids: List<Int>) {
    with(hostActivity) {
        dockWindowMenu?.dismiss()
        val focusedId = niriManager.focusedId
        dockWindowMenu = PopupMenu(this, anchor).apply {
            ids.forEachIndexed { index, id ->
                val app = windowApps[id] ?: return@forEachIndexed
                val title = buildString {
                    append(app.label)
                    if (id in minimizedWindowIds) append(hostActivity.desktopText("（已最小化）"))
                    if (id == focusedId) append(hostActivity.desktopText(" · 当前"))
                }
                menu.add(Menu.NONE, id, index, title)
            }
            setOnMenuItemClickListener { item ->
                focusColumn(item.itemId)
                true
            }
            setOnDismissListener { dockWindowMenu = null }
            show()
        }
    }
}

internal fun MainActivity.DesktopHost.buildStartMenuPanel(): View {
    with(hostActivity) {
        val panel = ResizableLauncherLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            setPadding(dp(16), dp(14), dp(16), dp(16))
            elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 238),
                dp(20),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 116),
                1,
            )
            isClickable = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        content.addView(text(hostActivity.desktopText("开始"), 19f, bold = true, color = Material3Tokens.OnSurface))
        content.addView(text(
            if (customization.startMenuStyle == DesktopStartMenuStyle.Windows11) hostActivity.desktopText("固定的应用") else hostActivity.desktopText("磁贴"),
            10.5f,
            color = Material3Tokens.OnSurfaceVariant,
        ).apply { setPadding(0, dp(2), 0, dp(10)) })

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        barsState.startMenuBody = body
        barsState.startMenuAppsSignature = ""
        startMenuTiles = null
        startMenuTileSignature = ""
        content.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        refreshStartMenuTiles(animate = false)

        // 窄屏可滚：磁贴/固定应用超出可用高度时在菜单内部滚动，面板本身不越界。
        val scroll = StartMenuScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            maxHeightPx = startMenuContentMaxHeightPx()
            setOnScrollChangeListener { _, _, _, _, _ -> startMenuTiles?.refreshVisibleImages() }
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        applyStartMenuBounds(panel)
        return panel
    }
}

internal fun MainActivity.DesktopHost.applyStartMenuBounds(panel: View) {
    with(hostActivity) {
        val params = startMenuLayoutParams()
        val horizontal = dp(16).coerceAtMost(((params.width - dp(48)) / 2).coerceAtLeast(0))
        val screen = rootLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val gap = dp((56 * customization.bottomBarSizePercent / 100f).toInt() + 10)
        val topReserve = if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
        val usableHeight = (screen - gap - topReserve - desktopSafeInsets.top - desktopSafeInsets.bottom).coerceAtLeast(1)
        val topPadding = dp(14).coerceAtMost((usableHeight - 1) / 2)
        val bottomPadding = dp(16).coerceAtMost(usableHeight - 1 - topPadding)
        if (panel.paddingLeft != horizontal || panel.paddingRight != horizontal ||
            panel.paddingTop != topPadding || panel.paddingBottom != bottomPadding) {
            panel.setPadding(horizontal, topPadding, horizontal, bottomPadding)
        }
        ((panel as? ViewGroup)?.getChildAt(0) as? StartMenuScrollView)?.maxHeightPx = startMenuContentMaxHeightPx()
        panel.layoutParams = params
    }
}

private fun MainActivity.DesktopHost.startMenuContentMaxHeightPx(): Int {
    with(hostActivity) {
        val screen = rootLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        // 预留底栏高度 + 底栏间距 + 上下安全区，菜单内容再高也只滚动不顶出屏幕。
        val gap = dp((56 * customization.bottomBarSizePercent / 100f).toInt() + 10)
        val topReserve = if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
        val reserved = gap + dp(36) + topReserve + desktopSafeInsets.top + desktopSafeInsets.bottom
        return (screen - reserved).coerceAtLeast(1)
    }
}

/**
 * 刷新开始菜单的用户应用列表和磁贴。应用列表变化时重建主体；磁贴再按包名匹配
 * [DesktopNotificationRepository.snapshot]，有通知的应用升级为 2 列 span 并显示标题/正文预览
 * 与未读角标。内容变化走短动画，仅在开始菜单可见时刷新，隐藏时不轮播。
 */
private fun MainActivity.DesktopHost.refreshStartMenuTiles(animate: Boolean) {
    with(hostActivity) {
        val style = customization.startMenuStyle
        val availableApps = startMenuApps()
        val appsSignature = style.name + "|" + availableApps.joinToString("|") {
            "${it.instanceKey}:${it.label}"
        }
        if (appsSignature != barsState.startMenuAppsSignature) {
            barsState.startMenuAppsSignature = appsSignature
            rebuildStartMenuBody(availableApps)
        }
        if (style != DesktopStartMenuStyle.Tiles || availableApps.isEmpty()) return
        val board = startMenuTiles ?: return
        // 通知监听权限未授予时不使用任何缓存快照；只展示当前仍在通知栏的活跃通知。
        val listenerEnabled = androidx.core.app.NotificationManagerCompat
            .getEnabledListenerPackages(this)
            .contains(packageName)
        val notifications = if (listenerEnabled) {
            DesktopNotificationRepository.snapshot().filter {
                it.packageName.isNotBlank() &&
                    !it.packageName.startsWith(internalDialogPackagePrefix) &&
                    !it.isGroupSummary &&
                    it.packageName !in customization.notificationIslandBlockedPackages
            }
        } else {
            emptyList()
        }
        val byPackage = notifications.groupBy { it.packageName }
        // 通知应用优先，其余应用保持原顺序，均可通过纵向滚动访问。
        val notifiedApps = availableApps.filter { byPackage[it.packageName].orEmpty().isNotEmpty() }
        val notifiedPackages = notifiedApps.mapTo(HashSet()) { it.packageName }
        val apps = notifiedApps + availableApps.filter { it.packageName !in notifiedPackages }
        val tiles = apps.mapIndexed { index, app ->
            val entries = byPackage[app.packageName].orEmpty()
            val latest = entries.firstOrNull()
            val span = when {
                entries.isNotEmpty() -> 2
                index % 7 == 0 -> 2
                else -> 1
            }
            DesktopStartTile(
                app = app,
                span = span,
                notificationCount = entries.size,
                previewTitle = latest?.title.orEmpty(),
                previewText = latest?.text.orEmpty().ifBlank { latest?.title.orEmpty() },
            )
        }
        val signature = tiles.joinToString("|") {
            "${it.app.instanceKey}:${it.span}:${it.notificationCount}:${it.previewTitle}:${it.previewText}"
        }
        if (signature == startMenuTileSignature) return
        startMenuTileSignature = signature
        board.bind(tiles, animate = animate && board.isShown && startMenuPanel?.visibility == View.VISIBLE)
    }
}

/**
 * 开始菜单只列真实用户应用。内置设置、文件、浏览器、Office、媒体编辑器及其他 hosted tools
 * 都由桌面外壳直接提供，不应占用应用菜单。缓存未就绪时保持空状态，不以内置应用兜底。
 */
private fun MainActivity.DesktopHost.startMenuApps(): List<DesktopApp> = with(hostActivity) {
    launchableAppsCache.orEmpty()
        .filter { app ->
            app.packageName.isNotBlank() &&
                !app.packageName.startsWith(internalToolPackagePrefix) &&
                !isHostedToolApp(app)
        }
        .distinctBy { it.packageName }
}

private fun MainActivity.DesktopHost.rebuildStartMenuBody(apps: List<DesktopApp>) {
    with(hostActivity) {
        val body = barsState.startMenuBody ?: return
        body.removeAllViews()
        startMenuTiles = null
        startMenuTileSignature = ""
        if (apps.isEmpty()) {
            body.addView(
                buildStartMenuEmptyState(),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            return
        }
        when (customization.startMenuStyle) {
            DesktopStartMenuStyle.Tiles -> {
                val board = DesktopStartTileBoard(this).apply {
                    configure(
                        iconProvider = { app -> resolveAppIcon(app) },
                        imageStore = startTileImages,
                        onChooseImage = ::chooseStartTileImage,
                        onBeforeZoom = { toggleStartMenu(false) },
                        onTileClick = { tile, anchor -> openAppFromChrome(tile.app, anchor) },
                    )
                }
                startMenuTiles = board
                body.addView(
                    board,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
            DesktopStartMenuStyle.Windows11 -> {
                val grid = GridLayout(this).apply { columnCount = 5 }
                apps.take(10).forEach { app ->
                    grid.addView(menuTile(app, large = false), GridLayout.LayoutParams().apply {
                        width = dp(86)
                        height = dp(76)
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    })
                }
                // Win11 固定 5 列视觉不变；窄屏时横向滚动兜底，不把菜单撑宽。
                body.addView(
                    HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = View.OVER_SCROLL_NEVER
                        addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
        }
    }
}

private fun MainActivity.DesktopHost.buildStartMenuEmptyState(): View = with(hostActivity) {
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(26), dp(24), dp(28))
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(16))
        addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_material_apps_24)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                contentDescription = null
            },
            LinearLayout.LayoutParams(dp(30), dp(30)).apply { bottomMargin = dp(10) },
        )
        addView(
            text(hostActivity.desktopText("没有可用的应用"), 15f, bold = true, color = Material3Tokens.OnSurface).apply {
                gravity = Gravity.CENTER
            },
        )
        addView(
            text(hostActivity.desktopText("安装的第三方应用会显示在这里"), 11.5f, color = Material3Tokens.OnSurfaceVariant).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            },
        )
    }
}

/** 开始菜单可见期间的轻量刷新；Tiles 额外轮询通知，隐藏即停止，避免后台轮播开销。 */
internal fun MainActivity.DesktopHost.scheduleStartMenuTileRefresh(active: Boolean) {
    with(hostActivity) {
        startMenuTileNotifyRunnable?.let { startMenuPanel?.removeCallbacks(it) }
        if (!active) {
            startMenuTileNotifyRunnable = null
            return
        }
        val runnable = object : Runnable {
            override fun run() {
                if (startMenuPanel?.visibility != View.VISIBLE) return
                refreshStartMenuTiles(animate = true)
                startMenuPanel?.postDelayed(this, 1500L)
            }
        }
        startMenuTileNotifyRunnable = runnable
        startMenuPanel?.postDelayed(runnable, 1500L)
    }
}

private fun MainActivity.DesktopHost.menuTile(app: DesktopApp, large: Boolean): View = with(hostActivity) {
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(5), dp(6), dp(5))
        background = Material3Tokens.ripple(
            if (large) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainerHigh,
            dp(14),
        )
        AppMotion.installPressFeedback(this)
        val launchIcon = iconView(app, if (large) 30 else 26)
        setOnClickListener { openAppFromChrome(app, launchIcon) }
        addView(launchIcon)
        addView(text(app.label, 9.5f, bold = true, color = Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        })
    }
}

private fun MainActivity.DesktopHost.startMenuLayoutParams(): FrameLayout.LayoutParams {
    with(hostActivity) {
        val preferred = dp(
            if (customization.startMenuStyle == DesktopStartMenuStyle.Tiles) {
                START_MENU_TILE_WIDTH_DP
            } else {
                START_MENU_PINNED_WIDTH_DP
            },
        )
        val hostWidth = rootLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val safeStart = desktopSafeInsets.left.coerceIn(0, hostWidth - 1)
        val safeEnd = (hostWidth - desktopSafeInsets.right).coerceIn(safeStart + 1, hostWidth)
        val inset = dp(8).coerceAtMost((safeEnd - safeStart - 1) / 2)
        val direction = customization.bottomBarDirection
        val gap = dp((56 * customization.bottomBarSizePercent / 100f).toInt() + 10)
        val leftAnchor = (safeStart + gap).coerceAtMost(safeEnd - inset - 1)
        val rightAnchor = (safeEnd - gap).coerceAtLeast(safeStart + inset + 1)
        val available = when (direction) {
            DesktopBarDirection.Left -> safeEnd - inset - leftAnchor
            DesktopBarDirection.Right -> rightAnchor - safeStart - inset
            else -> safeEnd - safeStart - inset * 2
        }.coerceAtLeast(1)
        val width = preferred.coerceAtMost(available)
        return FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, when (direction) {
            DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.LEFT
            DesktopBarDirection.Top -> Gravity.TOP or Gravity.LEFT
            DesktopBarDirection.Left -> Gravity.LEFT or Gravity.CENTER_VERTICAL
            DesktopBarDirection.Right -> Gravity.RIGHT or Gravity.CENTER_VERTICAL
        }).apply {
            when (direction) {
                DesktopBarDirection.Bottom, DesktopBarDirection.Top -> {
                    leftMargin = safeStart + inset + (available - width) / 2
                    if (direction == DesktopBarDirection.Bottom) bottomMargin = gap + desktopSafeInsets.bottom
                    else topMargin = gap + desktopSafeInsets.top + if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
                }
                DesktopBarDirection.Left -> leftMargin = leftAnchor
                DesktopBarDirection.Right -> rightMargin = hostWidth - rightAnchor
            }
        }
    }
}

internal fun MainActivity.DesktopHost.clearStartMenuBackdrop() {
    with(barsState) {
        with(hostActivity) {
            startMenuBackdrop?.let { backdrop ->
                backdrop.animate().cancel()
                backdrop.dispose()
                (backdrop.parent as? ViewGroup)?.removeView(backdrop)
            }
            startMenuBackdrop = null
        }
    }
}

internal fun MainActivity.DesktopHost.installStartMenuBackdrop(panel: View): StartMenuAttachedBackdrop? {
    with(barsState) {
        with(hostActivity) {
            clearStartMenuBackdrop()
            val anchor = bottomBarSystemGroup?.getChildAt(0) ?: return null
            val bar = generateSequence(anchor) { it.parent as? View }.firstOrNull { it is BlurView } ?: anchor
            val backdrop = StartMenuAttachedBackdrop(this, rootLayer, panel, bar, customization.bottomBarDirection)
            backdrop.elevation = panel.elevation - dp(1)
            rootLayer.addView(backdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            panel.background = null
            startMenuBackdrop = backdrop
            return backdrop
        }
    }
}

internal fun MainActivity.DesktopHost.toggleStartMenu(show: Boolean? = null) {
    with(barsState) {
        with(hostActivity) {
            val panel = startMenuPanel ?: return
            val target = show ?: (panel.visibility != View.VISIBLE)
            if (target) {
                toggleLauncher(false)
                toggleToolsPanel(false)
                toggleScalePanel(false)
                toggleConsolePanel(false)
                applyStartMenuBounds(panel)
                panel.animate().cancel()
                panel.visibility = View.VISIBLE
                panel.translationY = 0f
                panel.scaleX = 1f
                panel.scaleY = 1f
                val backdrop = installStartMenuBackdrop(panel)
                if (AppMotion.reducedMotion(this)) {
                    panel.alpha = 1f
                    backdrop?.alpha = 1f
                } else {
                    panel.alpha = 0f
                    backdrop?.alpha = 0f
                    panel.animate().alpha(1f).setDuration(MotionTokens.DmsShortMs).start()
                    backdrop?.animate()?.alpha(1f)?.setDuration(MotionTokens.DmsShortMs)?.start()
                }
                refreshStartMenuTiles(animate = false)
                panel.post { startMenuTiles?.refreshVisibleImages() }
                scheduleStartMenuTileRefresh(true)
                panel.bringToFront()
            } else if (panel.visibility == View.VISIBLE) {
                scheduleStartMenuTileRefresh(false)
                panel.animate().cancel()
                if (AppMotion.reducedMotion(this)) {
                    panel.alpha = 0f
                    panel.visibility = View.GONE
                    clearStartMenuBackdrop()
                } else {
                    startMenuBackdrop?.animate()?.alpha(0f)?.setDuration(MotionTokens.DmsShorterMs)?.start()
                    panel.animate().alpha(0f).setDuration(MotionTokens.DmsShorterMs).withEndAction {
                        panel.visibility = View.GONE
                        clearStartMenuBackdrop()
                    }.start()
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.buildToolsPanel(): View {
    with(hostActivity) {
        val panel = ResizableLauncherLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(24),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 104),
                1
            )
            setPadding(dp(12), dp(10), dp(12), dp(12))
            elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
        }
        panel.layoutParams = FrameLayout.LayoutParams(
            dp(if (layoutMetrics.compactPhone) 312 else 360),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            rightMargin = dp(if (layoutMetrics.compactPhone) 8 else 18)
            bottomMargin = dp(if (layoutMetrics.compactPhone) 52 else 64)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            text(hostActivity.desktopText("工具"), if (layoutMetrics.compactPhone) 16f else 18f, bold = true, color = Material3Tokens.OnSurface),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(smallButton(hostActivity.desktopText("关闭")) { toggleToolsPanel(false) })
        panel.addView(header)

        val grid = GridLayout(this).apply {
            columnCount = 2
            rowCount = 4
        }
        val tileWidth = if (layoutMetrics.compactPhone) 140 else 164
        val tileHeight = if (layoutMetrics.compactPhone) 52 else 58
        fun addTool(label: String, glyph: String, action: () -> Unit) {
            grid.addView(toolTile(label, glyph, action), ViewGroup.LayoutParams(dp(tileWidth), dp(tileHeight)))
        }
        addTool(hostActivity.desktopText("核心"), "◆") {
            toggleToolsPanel(false)
            showDiagnosticConsole(corePlanner.principle())
        }
        addTool(hostActivity.desktopText("会话"), "▤") {
            toggleToolsPanel(false)
            showCoreSessionContract()
            showDiagnosticConsole()
        }
                addTool(hostActivity.desktopText("性能"), "⌁") {
            toggleToolsPanel(false)
            showPerformanceSnapshot()
        }
        addTool(hostActivity.desktopText("无线调试"), "⇄") {
            toggleToolsPanel(false)
            showWirelessDebugGuide()
        }
        addTool(hostActivity.desktopText("桌面角色"), "⌂") {
            toggleToolsPanel(false)
            requestHomeRole()
        }
        addTool(hostActivity.desktopText("复制脚本"), "⧉") {
            toggleToolsPanel(false)
            copyCoreCommands()
        }
        if (customization.displayMode == DesktopDisplayMode.Desktop) {
            addTool(hostActivity.desktopText("移动模式"), "▭") {
                toggleToolsPanel(false)
                openMobileWorkbenchMode()
            }
        }
        panel.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        return panel
    }
}

private fun MainActivity.DesktopHost.ensureToolsPanel() {
    with(hostActivity) {
        if (isToolsPanelInitialized) return
        toolsPanel = buildToolsPanel()
        rootLayer.addView(toolsPanel)
        applyDesktopSafeInsets()
    }
}

internal fun MainActivity.DesktopHost.toggleToolsPanel(forceVisible: Boolean? = null) {
    with(hostActivity) {
        val currentlyVisible = isToolsPanelInitialized && toolsPanel.visibility == View.VISIBLE
        val show = forceVisible ?: !currentlyVisible
        if (show) {
            ensureToolsPanel()
            toggleLauncher(false)
            toggleStartMenu(false)
            toggleScalePanel(false)
            toggleConsolePanel(false)
            toolsPanel.post { AppMotion.showPopover(toolsPanel, fromBottomStart = false) }
        } else if (currentlyVisible) {
            AppMotion.hidePopover(toolsPanel) { }
        }
    }
}

internal fun MainActivity.DesktopHost.buildScalePanel(): View {
    with(barsState) {
        with(hostActivity) {
            val panel = ResizableLauncherLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                alpha = 0f
                background = Material3Tokens.surface(
                    Material3Tokens.SurfaceContainerHigh,
                    dp(24),
                    ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 104),
                    1
                )
                setPadding(dp(14), dp(12), dp(14), dp(14))
                elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
            }
            panel.layoutParams = FrameLayout.LayoutParams(
                dp(if (layoutMetrics.compactPhone) 330 else 390),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                rightMargin = dp(if (layoutMetrics.compactPhone) 8 else 18)
                bottomMargin = dp(if (layoutMetrics.compactPhone) 52 else 64)
            }

            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                text(hostActivity.desktopText("当前模式缩放"), if (layoutMetrics.compactPhone) 16f else 18f, bold = true, color = Material3Tokens.OnSurface),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            header.addView(smallButton(hostActivity.desktopText("关闭")) { toggleScalePanel(false) })
            panel.addView(header)

            scaleValueView = text(
                GlobalUiScale.summary(this),
                if (layoutMetrics.compactPhone) 11f else 12f,
                bold = true,
                color = Material3Tokens.Primary
            ).apply {
                setPadding(0, dp(8), 0, dp(2))
            }
            panel.addView(scaleValueView)
            panel.addView(
                text(
                    hostActivity.desktopText("桌面与移动模式分别保存 DPI 和字号；Windows 桌面以 100% 逻辑像素为基准。"),
                    if (layoutMetrics.compactPhone) 9.5f else 10.5f,
                    color = Material3Tokens.OnSurfaceVariant
                )
            )

            val current = GlobalUiScale.percent(this)
            val slider = Slider(this).apply {
                valueFrom = GlobalUiScale.range(hostActivity).first.toFloat()
                valueTo = GlobalUiScale.range(hostActivity).last.toFloat()
                stepSize = GlobalUiScale.StepPercent.toFloat()
                value = current.toFloat()
                contentDescription = "androiddesktop-global-scale-slider"
                addOnChangeListener { _, sliderValue, fromUser ->
                    if (fromUser) scaleValueView.text = "${sliderValue.toInt()}% · 松手应用"
                }
                addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) = Unit
                    override fun onStopTrackingTouch(slider: Slider) {
                        applyGlobalScale(slider.value.toInt())
                    }
                })
            }
            panel.addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
            val presets = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            presets.addView(smallButton("−5%") {
                applyGlobalScale(GlobalUiScale.percent(this) - GlobalUiScale.StepPercent)
            }.apply { contentDescription = "androiddesktop-scale-minus" })
            presets.addView(smallButton(hostActivity.desktopText("模式默认")) {
                applyGlobalScale(GlobalUiScale.defaultPercent(this))
            }.apply { contentDescription = "androiddesktop-scale-desktop" })
            presets.addView(smallButton(hostActivity.desktopText("系统 100%")) {
                applyGlobalScale(GlobalUiScale.SystemPercent)
            }.apply { contentDescription = "androiddesktop-scale-system" })
            presets.addView(smallButton("+5%") {
                applyGlobalScale(GlobalUiScale.percent(this) + GlobalUiScale.StepPercent)
            }.apply { contentDescription = "androiddesktop-scale-plus" })
            panel.addView(presets, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
            return panel
        }
    }
}

private fun MainActivity.DesktopHost.ensureScalePanel() {
    with(hostActivity) {
        if (isScalePanelInitialized) return
        scalePanel = buildScalePanel()
        rootLayer.addView(scalePanel)
        applyDesktopSafeInsets()
    }
}

internal fun MainActivity.DesktopHost.toggleScalePanel(forceVisible: Boolean? = null) {
    with(barsState) {
        with(hostActivity) {
            val currentlyVisible = isScalePanelInitialized && scalePanel.visibility == View.VISIBLE
            val show = forceVisible ?: !currentlyVisible
            if (show) {
                ensureScalePanel()
                scaleValueView.text = GlobalUiScale.summary(this)
                toggleLauncher(false)
                toggleStartMenu(false)
                toggleToolsPanel(false)
                toggleConsolePanel(false)
                scalePanel.post { AppMotion.showPopover(scalePanel, fromBottomStart = false) }
            } else if (currentlyVisible) {
                AppMotion.hidePopover(scalePanel) { }
            }
        }
    }
}

private fun MainActivity.DesktopHost.applyGlobalScale(requestedPercent: Int) {
    with(barsState) {
        with(hostActivity) {
            val current = GlobalUiScale.percent(this)
            val target = GlobalUiScale.setPercent(this, requestedPercent)
            if (target == current) {
                if (isScaleValueViewInitialized) scaleValueView.text = GlobalUiScale.summary(this)
                return
            }
            applyDesktopCustomization(customization)
        }
    }
}

private fun MainActivity.DesktopHost.toolTile(label: String, glyph: String, onClick: () -> Unit): View = with(hostActivity) {
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Material3Tokens.ripple(Material3Tokens.Surface, dp(16))
        setPadding(dp(10), dp(4), dp(8), dp(4))
        contentDescription = automationId(label) ?: label
        AppMotion.installPressFeedback(this)

        setOnClickListener { onClick() }
        addView(text(glyph, 15f, bold = true, color = Material3Tokens.OnSurface), LinearLayout.LayoutParams(dp(28), LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(text(label, if (layoutMetrics.compactPhone) 10.5f else 11.5f, bold = true, color = Material3Tokens.OnSurface))
    }
}

internal fun MainActivity.DesktopHost.iconView(app: DesktopApp, sizeDp: Int): ImageView = with(hostActivity) {
    ImageView(this).apply {
        setImageDrawable(resolveAppIcon(app))
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = app.label
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { bottomMargin = dp(4) }
    }
}

internal fun MainActivity.DesktopHost.smallButton(label: String, onClick: () -> Unit): MaterialButton = with(hostActivity) {
    MaterialButton(this).apply {
        text = label
        textSize = if (layoutMetrics.compactPhone) 10.5f else 12f
        isAllCaps = false
        contentDescription = automationId(label) ?: label

        minHeight = dp(48)
        cornerRadius = dp(18)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
        setTextColor(Material3Tokens.OnSurface)
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
    }
}

internal fun MainActivity.DesktopHost.smallButton(label: String, onClick: () -> Unit, params: LinearLayout.LayoutParams): MaterialButton = with(hostActivity) { smallButton(label, onClick).apply { layoutParams = params } }

private fun MainActivity.DesktopHost.chip(label: String): TextView = with(hostActivity) {
    text(label, 9f, bold = true, color = Material3Tokens.OnSurface).apply {
        gravity = Gravity.CENTER
        background = Material3Tokens.surface(Material3Tokens.TertiaryContainer, dp(14))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(5) }
    }
}

internal fun MainActivity.DesktopHost.text(value: String, size: Float, bold: Boolean = false, color: Int): TextView = with(hostActivity) {
    TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        includeFontPadding = true
        DesktopTypography.bind(this, weight = if (bold) 700 else 400)
    }
}

internal fun MainActivity.DesktopHost.automationId(label: String): String? = with(hostActivity) {
    when (label) {
        hostActivity.desktopText("启动台") -> "androiddesktop-dock-launcher"
        hostActivity.desktopText("左移") -> "androiddesktop-dock-prev"
        hostActivity.desktopText("右移") -> "androiddesktop-dock-next"
                hostActivity.desktopText("工具") -> "androiddesktop-dock-tools"
        hostActivity.desktopText("缩放") -> "androiddesktop-dock-scale"
        hostActivity.desktopText("核心") -> "androiddesktop-tool-core"

        hostActivity.desktopText("会话") -> "androiddesktop-tool-session"
        hostActivity.desktopText("性能") -> "androiddesktop-tool-performance"
        hostActivity.desktopText("无线调试"), hostActivity.desktopText("无线导引") -> "androiddesktop-tool-wireless"
        hostActivity.desktopText("桌面角色"), hostActivity.desktopText("设为桌面") -> "androiddesktop-tool-home"
        hostActivity.desktopText("复制脚本"), hostActivity.desktopText("脚本") -> "androiddesktop-tool-script"
        hostActivity.desktopText("关闭") -> "androiddesktop-close"
        else -> null
    }
}

internal fun MainActivity.DesktopHost.dp(value: Int): Int = with(hostActivity) { (value * resources.displayMetrics.density).toInt() }
