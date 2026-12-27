package io.github.androiddesktop

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import eightbitlab.com.blurview.CroppedBlurView as BlurView
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt
import io.github.androiddesktop.MainActivity.DockMagnificationItem

internal class DesktopActivityDockState {
    lateinit var feedback: DockFeedback
    lateinit var dockAppsRow: LinearLayout
        lateinit var dockContentBar: LinearLayout
    lateinit var dockPinnedDivider: View
    lateinit var dockRunningDivider: View
    lateinit var dockViewport: View
    lateinit var dockMinimizedRow: LinearLayout
    var dockHoverActive = false
    var edgeRevealed = false
    var dockMagnificationApplied = false
    var dockPreviewAnchor: View? = null
    var dockPreviewDismissing = false
    val isDockAppsRowInitialized get() = ::dockAppsRow.isInitialized
    val isDockContentBarInitialized get() = ::dockContentBar.isInitialized
    val isDockViewportInitialized get() = ::dockViewport.isInitialized
    val isDockMinimizedRowInitialized get() = ::dockMinimizedRow.isInitialized
}

internal fun MainActivity.DesktopHost.applyDebugDockHoverOverride() {
    with(dockState) {
        with(hostActivity) {
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
            val raw = intent?.getStringExtra("androiddesktop_debug_dock_hover_cell").orEmpty().trim()
            if (raw.isEmpty() || !isRootLayerInitialized) return
            val pointerCell = raw.toFloatOrNull() ?: error("Invalid debug Dock hover cell: $raw")
            rootLayer.postDelayed({
                if (isFinishing || isDestroyed || !isDockContentBarInitialized) return@postDelayed
                if (pointerCell < 0f) {
                    resetDockMagnification()
                } else {
                    val items = currentDockMagnificationItems()
                    if (items.isNotEmpty()) applyDockMagnification(items, pointerCell, animate = false)
                }
            }, 900L)
        }
    }
}

/**
 * 调试入口：无鼠标的真机上无法派发 ACTION_HOVER_*，设备验证靠这个 extra 直接驱动
 * Dock 窗口预览弹窗（与 [showDockWindowPreview] 完全同一条路径，含向上弹出动画）。
 * 传负数则收起预览。
 */
internal fun MainActivity.DesktopHost.applyDebugDockPreviewOverride() {
    with(dockState) {
        with(hostActivity) {
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
            val raw = intent?.getStringExtra("androiddesktop_debug_dock_preview_cell").orEmpty().trim()
            if (raw.isEmpty() || !isRootLayerInitialized) return
            val pointerCell = raw.toFloatOrNull() ?: error("Invalid debug Dock preview cell: $raw")
            rootLayer.postDelayed({
                if (isFinishing || isDestroyed || !isDockContentBarInitialized) return@postDelayed
                if (pointerCell < 0f) {
                    hideDockWindowPreview()
                } else {
                    val items = currentDockMagnificationItems()
                    val hovered = items.getOrNull(floor(pointerCell).toInt().coerceIn(0, items.lastIndex))
                    if (hovered != null && hovered.windowId >= 0) {
                        applyDockMagnification(items, pointerCell, animate = false)
                        showDockWindowPreview(hovered.container, hovered.windowId, hovered.label)
                    }
                }
            }, 900L)
        }
    }
}

internal fun MainActivity.DesktopHost.buildDock(): View {
    with(dockState) {
        with(hostActivity) {
            dockMagnificationItems.clear()
            dockHoverActive = false
            edgeRevealed = false
            dockMagnificationApplied = false
            runningDockViews.clear()
            pinnedDockViews.clear()
            previewDockViews.clear()
            dockMinimizedThumbs.values.forEach(NiriWindowMotion::unbindPreview)
            dockMinimizedThumbs.clear()
            dockSharedIconBitmaps.clear()
            dockLauncherIcon = null
            val vertical = customization.dockDirection.vertical
            val scale = customization.dockSizePercent / 100f
            fun scaled(value: Int): Int = dp((value * scale).toInt().coerceAtLeast(1))
            val style = customization.dockSurfaceStyle
            val effects = customization.surfaces
            val target = if (effects.wallpaperOnly) shellLayoutState.wallpaperBlurTarget else desktopBlurTarget
            val blurEnabled = effects.blurEnabled && (style == DesktopSurfaceStyle.Gaussian || style == DesktopSurfaceStyle.Acrylic)
            val requestedAlpha = effects.alpha(customization.dockOpacityPercent)
            val surfaceColor = when (style) {
                DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.52f).toInt().coerceIn(0, 255))
                DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, (requestedAlpha * 0.46f).toInt().coerceIn(0, 255))
                DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
                DesktopSurfaceStyle.Solid -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, effects.alpha())
            }
            val dockContentColor = resolveDockContentColor(surfaceColor)

            // 子视图会随磁吸动画切换 hover 目标；在 holder 层观察才能保持一次悬停连续。
            val holder = object : FrameLayout(this) {
                override fun dispatchHoverEvent(event: MotionEvent): Boolean {
                    handleDockMagnificationHover(event)
                    return super.dispatchHoverEvent(event) || dockHoverActive
                }
            }.apply {
                clipChildren = false
                clipToPadding = false
                contentDescription = if (customization.displayMode == DesktopDisplayMode.Android) {
                    hostActivity.desktopText("Android 桌面任务栏")
                } else {
                    hostActivity.desktopText("桌面 Dock")
                }
            }

                    dockContentBar = LinearLayout(this).apply {
                orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                setPadding(scaled(4), scaled(3), scaled(4), scaled(3))
            }

            dockContentBar.addView(
                dockButton(
                    hostActivity.desktopText("启动台"),
                    R.drawable.ic_launchpad_apps_24,
                    dockContentColor,
                    iconDrawable = SvgAppIconRenderer.launcherDrawable(),
                ) { toggleLauncher() },
            )

                    fun divider(): View = View(this).apply {
                val alpha = (255 * customization.dockSeparatorOpacityPercent / 100).coerceIn(0, 255)
                setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, alpha))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
            }

            fun dividerParams(): LinearLayout.LayoutParams {
                val thickness = dp(customization.dockSeparatorThicknessDp)
                val length = scaled((layoutMetrics.dockHeightDp * customization.dockSeparatorLengthPercent / 100f).roundToInt())
                val margin = scaled(customization.dockSeparatorMarginDp)
                return if (vertical) {
                    LinearLayout.LayoutParams(length, thickness).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = margin
                        bottomMargin = margin
                    }
                } else {
                    LinearLayout.LayoutParams(thickness, length).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        leftMargin = margin
                        rightMargin = margin
                    }
                }
            }


            dockPinnedDivider = divider()
            dockContentBar.addView(dockPinnedDivider, dividerParams())
                    pinnedDockAppsRow = LinearLayout(this).apply {
                orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                contentDescription = "androiddesktop-dock-pinned-apps"

                visibility = View.GONE
            }
            dockContentBar.addView(
                pinnedDockAppsRow,
                if (vertical) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
                },
            )

            dockRunningDivider = divider()
            dockContentBar.addView(dockRunningDivider, dividerParams())
                    dockAppsRow = LinearLayout(this).apply {
                orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                contentDescription = "androiddesktop-dock-running-apps"

                visibility = View.GONE
            }
            dockContentBar.addView(
                dockAppsRow,
                if (vertical) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
                },
            )

            // 最小化窗口预览：位于运行区分割线（黑线）右方，点击即可还原对应窗口。
            dockMinimizedRow = LinearLayout(this).apply {
                orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                contentDescription = "androiddesktop-dock-minimized-windows"

                visibility = View.GONE
            }
            dockContentBar.addView(
                dockMinimizedRow,
                if (vertical) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
                },
            )

            val viewport: View = if (vertical) {
                            ScrollView(this).apply {
                    isVerticalScrollBarEnabled = false
                    isFillViewport = false
                    clipChildren = false
                    clipToPadding = false
                    overScrollMode = View.OVER_SCROLL_NEVER

                    addView(
                        dockContentBar,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                }
            } else {
                            HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = false
                    clipChildren = false
                    clipToPadding = false
                    overScrollMode = View.OVER_SCROLL_NEVER

                    isHorizontalFadingEdgeEnabled = false
                    addView(
                        dockContentBar,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT),
                    )
                }
            }

            val radius = scaled(DesktopShape.RADIUS_DP)
            val borderColor = ColorUtils.setAlphaComponent(
                Material3Tokens.OutlineVariant,
                (requestedAlpha * 0.34f).toInt().coerceIn(18, 112),
            )
            var effectiveSurfaceColor = surfaceColor
            val liquid = if (blurEnabled) DesktopLiquidGlass.create(this, DesktopShape.RADIUS_DP) else null
            val dockSurface: FrameLayout = if (liquid != null) {
                FrameLayout(this).apply {
                    (liquid as? com.example.liquidglass.LiquidGlassView)?.backdropSource = target
                    addView(liquid, FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ))
                }
            } else if (blurEnabled) {
                try {
                    BlurView(this).apply {
                        setupWith(target)
                            .setOverlayColor(surfaceColor)
                            .setBlurEnabled(true)
                            .setBlurRadius(customization.dockBlurRadiusDp.toFloat())
                    }
                } catch (error: RuntimeException) {
                    Log.w("AndroiddesktopDock", "BlurView unavailable; using Material Dock fallback", error)
                    effectiveSurfaceColor = ColorUtils.setAlphaComponent(
                        Material3Tokens.SurfaceContainerHigh,
                        requestedAlpha,
                    )
                    FrameLayout(this)
                }
            } else {
                FrameLayout(this)
            }
            dockSurface.apply {
                background = Material3Tokens.surface(
                    if (this is BlurView) Color.TRANSPARENT else effectiveSurfaceColor,
                    0,
                )
            }
            dockGlass = DockMagnifyingSurface(
                dockSurface, customization.dockDirection, radius.toFloat(), borderColor,
                dockPinnedDivider, dockRunningDivider, pinnedDockAppsRow,
            ).apply {
                elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
            }
            dockViewport = viewport
            dockViewport.elevation = dockGlass.elevation + dp(1)


            val minimumMain = scaled(layoutMetrics.dockHeightDp + 12)
            val thickness = dockSurfaceThicknessPx()
            val dockParams = FrameLayout.LayoutParams(
                if (vertical) thickness else minimumMain,
                if (vertical) minimumMain else thickness,
                dockGravity(customization.dockDirection),
            )
            applyDockOffset(dockParams, customization.dockDirection, customization.dockOffsetDp)
            holder.addView(dockGlass, dockParams)
            holder.addView(dockViewport, FrameLayout.LayoutParams(dockParams))
            feedback = DockFeedback(holder, customization.dockDirection, dockMagnificationItems) {
                customization.notificationIslandBlockedPackages
            }



                    refreshPinnedDockApps()
            refreshDockLayout()
            dockGlass.post {
                dockGlass.post { refreshDockLauncherContentColor(effectiveSurfaceColor) }
            }
            return holder
        }
    }
}

private fun MainActivity.DesktopHost.dockGravity(direction: DesktopBarDirection): Int = with(hostActivity) {
    when (direction) {
        DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Top -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
        DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
    }
}

internal fun MainActivity.DesktopHost.topBarContentHeightPx(): Int = with(hostActivity) { maxOf(dp(maxOf(customization.finderHeightDp, 56)), finderBar?.minimumHeight ?: 0) }

internal fun MainActivity.DesktopHost.updateTopDockOffsets() {
    with(hostActivity) {
        if (customization.bottomBarDirection == DesktopBarDirection.Top) {
            val viewport = (bottomBar as? ViewGroup)?.getChildAt(0)
            val params = viewport?.layoutParams as? FrameLayout.LayoutParams
            val margin = dp(5) + if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
            if (viewport != null && params != null && params.topMargin != margin) {
                params.topMargin = margin
                viewport.layoutParams = params
            }
        }
        if (customization.dockDirection == DesktopBarDirection.Top) updateDockOffsets()
    }
}

internal fun MainActivity.DesktopHost.updateDockOffsets() {
    with(dockState) {
        with(hostActivity) {
            if (!isDockGlassInitialized || !isDockViewportInitialized) return
            val direction = customization.dockDirection
            for (view in listOf(dockGlass, dockViewport)) {
                val params = view.layoutParams as? FrameLayout.LayoutParams ?: continue
                if (applyDockOffset(params, direction, customization.dockOffsetDp)) view.layoutParams = params
            }
        }
    }
}

private fun MainActivity.DesktopHost.applyDockOffset(params: FrameLayout.LayoutParams, direction: DesktopBarDirection, offsetDp: Int): Boolean {
    with(hostActivity) {
        val topClearance = if (direction == DesktopBarDirection.Top && customization.finderEnabled) {
            topBarContentHeightPx() + dp(4)
        } else 0
        val offset = dp(offsetDp) + dp(customization.dockEdgeMarginDp.coerceIn(0, 120)) + topClearance
        val taskbar = if (direction == customization.bottomBarDirection) {
            (bottomBar as? ViewGroup)?.getChildAt(0)
        } else null
        val margin = DesktopChromeInsets.dockMargin(direction, offset, dockSurfaceThicknessPx(), taskbar, dp(8))
        if (DesktopChromeInsets.edgeMargin(params, direction) == margin) return false
        when (direction) {
            DesktopBarDirection.Bottom -> params.bottomMargin = margin
            DesktopBarDirection.Top -> params.topMargin = margin
            DesktopBarDirection.Left -> params.leftMargin = margin
            DesktopBarDirection.Right -> params.rightMargin = margin
        }
        return true
    }
}

internal fun MainActivity.DesktopHost.refreshDockLayout() {
    with(dockState) {
        with(hostActivity) {
            if (!isDockGlassInitialized || !isDockContentBarInitialized) return
            val hasPinned = isPinnedDockAppsRowInitialized && pinnedDockAppsRow.childCount > 0
            val hasRunning = isDockAppsRowInitialized && dockAppsRow.childCount > 0
            val hasMinimized = isDockMinimizedRowInitialized && dockMinimizedRow.childCount > 0

            val pinnedVisibility = if (hasPinned) View.VISIBLE else View.GONE
            val runningVisibility = if (hasRunning) View.VISIBLE else View.GONE
            val minimizedVisibility = if (hasMinimized) View.VISIBLE else View.GONE
            val dividerVisibility = if (hasRunning || hasMinimized) View.VISIBLE else View.GONE
            val changed = pinnedDockAppsRow.visibility != pinnedVisibility ||
                dockPinnedDivider.visibility != pinnedVisibility ||
                dockAppsRow.visibility != runningVisibility ||
                dockMinimizedRow.visibility != minimizedVisibility ||
                dockRunningDivider.visibility != dividerVisibility
            if (changed) {
                pinnedDockAppsRow.visibility = pinnedVisibility
                dockPinnedDivider.visibility = pinnedVisibility
                dockAppsRow.visibility = runningVisibility
                dockMinimizedRow.visibility = minimizedVisibility
                dockRunningDivider.visibility = dividerVisibility
                dockContentBar.requestLayout()
            }
            dockContentBar.post {
                if (!isDockGlassInitialized) return@post
                val vertical = customization.dockDirection.vertical
                val scale = customization.dockSizePercent / 100f
                val minimumMain = dp(((layoutMetrics.dockButtonWidthDp + 12) * scale).toInt().coerceAtLeast(1))
                val edgeBudget = dp(if (layoutMetrics.compactPhone) 20 else 42)
                            val params = dockGlass.layoutParams as? FrameLayout.LayoutParams ?: return@post
                val viewportParams = dockViewport.layoutParams as? FrameLayout.LayoutParams ?: return@post
                if (vertical) {
                    val containerHeight = rootLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                    val availableHeight = (containerHeight - edgeBudget).coerceAtLeast(minimumMain)
                    val targetHeight = dockContentBar.measuredHeight.coerceAtLeast(minimumMain).coerceAtMost(availableHeight)
                    if (params.height != targetHeight) {
                        params.height = targetHeight
                        viewportParams.height = targetHeight
                        dockGlass.layoutParams = params
                        dockViewport.layoutParams = viewportParams
                    }
                } else {
                    val containerWidth = rootLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                    val availableWidth = (containerWidth - edgeBudget).coerceAtLeast(minimumMain)
                    val targetWidth = dockContentBar.measuredWidth.coerceAtLeast(minimumMain).coerceAtMost(availableWidth)
                    if (params.width != targetWidth) {
                        params.width = targetWidth
                        viewportParams.width = targetWidth
                        dockGlass.layoutParams = params
                        dockViewport.layoutParams = viewportParams
                    }
                }
                applyDesktopItemChromeInsets()
            }
        }
    }
}

internal fun MainActivity.DesktopHost.findDockAnchor(identity: String): View? {
    with(dockState) {
        with(hostActivity) {
            fun findIn(row: LinearLayout): View? {
                val box = (0 until row.childCount)
                    .asSequence()
                    .map { row.getChildAt(it) }
                    .firstOrNull { child ->
                        val description = child.contentDescription?.toString().orEmpty()
                        description == "androiddesktop-dock-running-$identity" ||
                            description == "androiddesktop-dock-pinned-$identity"
                    }
                    ?: return null
            return dockMagnificationItems.firstOrNull { it.container === box }?.icon ?: box
            }

            if (isDockAppsRowInitialized) findIn(dockAppsRow)?.let { return it }
            if (isPinnedDockAppsRowInitialized) findIn(pinnedDockAppsRow)?.let { return it }
            return null
        }
    }
}

internal fun MainActivity.DesktopHost.dockWindowPlan(): DesktopDockModel {
    with(hostActivity) {
        val windows = windowApps.entries.filter { (id, app) -> columnViews.containsKey(id) &&
            id !in closingWindowIds && !app.packageName.startsWith(internalDialogPackagePrefix) }
        return DesktopDockModel.decode(DesktopCoreNative.dockWindowPlan(
            windows.map { it.key }.toIntArray(), windows.map { it.value.instanceKey }.toTypedArray(),
            windows.map { (id, app) -> (if (isHostedToolApp(app)) 1 else 0) or (if (id in minimizedWindowIds) 2 else 0) }.toIntArray(),
            niriManager.focusedId, pinnedDockIdentities.toTypedArray(), customization.dockMinimizeToAppIcon))
    }
}

/** Keep existing item Views while native policy changes their target or position. */
private fun MainActivity.DesktopHost.reconcileDockRow(row: LinearLayout, desired: List<View>) {
    with(hostActivity) {
        if (row.layoutTransition == null && !AppMotion.reducedMotion(this)) {
            row.layoutTransition = android.animation.LayoutTransition().apply {
                setDuration(180L)
                enableTransitionType(android.animation.LayoutTransition.CHANGING)
                enableTransitionType(android.animation.LayoutTransition.DISAPPEARING)
            }
        }
        (0 until row.childCount).map(row::getChildAt).filter { it !in desired }.forEach { child ->
            dockMagnificationItems.removeAll { it.container === child }
            row.removeView(child)
        }
        desired.forEachIndexed { index, child ->
            if (row.indexOfChild(child) != index) {
                (child.parent as? ViewGroup)?.removeView(child)
                row.addView(child, index)
            }
        }
    }
}

private fun MainActivity.DesktopHost.updateDockTarget(view: View, id: Int, label: String) {
    with(dockState) {
        with(hostActivity) {
            dockMagnificationItems.firstOrNull { it.container === view }?.let { item ->
                item.windowId = id
                item.label = label
            }
            if (id >= 0 && id == dockPreviewWindowId && view === dockPreviewAnchor) {
                dockPreviewTitle?.text = label
                dockPreviewPopup?.contentDescription = getString(R.string.bottom_bar_window_preview, label)
            }
            view.findViewWithTag<View>("dock-app-icon")?.contentDescription = label
            // A live tile already gives immediate feedback through its focus ring.
            // Do not stack 440 ms launch bounces across a row of running apps.
            val focusSwitch = embeddedSessions.size > 1 && id in embeddedSessions && id !in minimizedWindowIds
            if (view.isActivated != focusSwitch) {
                view.isActivated = focusSwitch
                if (focusSwitch) view.setOnTouchListener(null) else AppMotion.installPressFeedback(view)
                view.background = if (focusSwitch) null else Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            }
            val indicator = view.findViewWithTag<View>("dock-running-indicator")
            val focusedIdentity = niriManager.focusedId
                .takeIf { it >= 0 }?.let { windowApps[it]?.instanceKey }
            val focusIdentity = dockMagnificationItems.firstOrNull { it.container === view }
                ?.let { windowApps[it.windowId]?.instanceKey }
            val focused = focusIdentity != null && focusIdentity == focusedIdentity
            val desiredVisibility = if (id >= 0) View.VISIBLE else View.INVISIBLE
            if (indicator != null && indicator.visibility != desiredVisibility) {
                indicator.visibility = desiredVisibility
            }
            if (indicator != null) {
                val focusChanged = indicator.isSelected != focused
                if (focusChanged) {
                    indicator.isSelected = focused
                    (indicator.background as? GradientDrawable)?.let { drawable ->
                        drawable.cornerRadius = dp(2).toFloat()
                        drawable.setColor(
                            if (focused) Material3Tokens.Primary
                            else ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150),
                        )
                    }
                }
                // Scale within a fixed slot. Changing LayoutParams here used to
                // trigger LayoutTransition on the whole row on every focus switch.
                val vertical = customization.dockDirection.vertical
                val length = if (focused) 1f else 6f / 16f
                indicator.scaleX = if (vertical) 1f else length
                indicator.scaleY = if (vertical) length else 1f
            }
        }
    }
}

/** Dock 应用右键菜单：列出该应用所有窗口（可见/最小化），可切换或关闭。 */
private fun MainActivity.DesktopHost.showDockWindowMenu(anchor: View, app: DesktopApp) {
    with(hostActivity) {
        dockState.feedback.hide()
        dockPreviewTimers.cancelShow()
        dockWindowMenu?.dismiss()
        hideDockWindowPreview()
        val windows = windowApps.entries
            .filter { it.value.instanceKey == app.instanceKey && it.key !in closingWindowIds }
            .map { it.key to it.value.label }
        val focusedId = niriManager.focusedId
        dockWindowMenu = PopupMenu(this, anchor).apply {
            if (windows.isEmpty()) {
                menu.add(Menu.NONE, -2, 0, "打开 ${app.label}")
            }
            windows.forEachIndexed { index, (id, label) ->
                val minimized = id in minimizedWindowIds
                val title = buildString {
                    append(label)
                    if (minimized) append("（已最小化）")
                    if (id == focusedId) append(" · 当前")
                }
                menu.add(Menu.NONE, id, index, title)
            }
            menu.add(
                Menu.NONE,
                -1,
                windows.size + 1,
                if (app.instanceKey in pinnedDockIdentities) "取消固定" else "固定到任务栏",
            )
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    -2 -> {
                        dockState.feedback.bounce(anchor)
                        openAppFromChrome(app, anchor)
                    }
                    -1 -> togglePinnedDockApp(app)
                    else -> focusColumn(item.itemId)
                }
                true
            }
            setOnDismissListener {
                dockWindowMenu = null
                if (customization.autoHideDock) updateDockAutoVisibility()
            }
            show()
        }
    }
}

internal fun MainActivity.DesktopHost.refreshDockFocus(previous: Int, current: Int) {
    with(hostActivity) {
        desktopSystemUi?.refreshRunningFocus()
        if (!dockState.isDockAppsRowInitialized) return
        val oldKey = windowApps[previous]?.instanceKey
        val newKey = windowApps[current]?.instanceKey
        val sharedIcon = oldKey == newKey || windowApps.any { (id, app) ->
            id != previous && id != current && (app.instanceKey == oldKey || app.instanceKey == newKey)
        }
        if (!sharedIcon) {
            for (id in intArrayOf(previous, current)) {
                val app = windowApps[id] ?: continue
                val icon = runningDockViews[app.instanceKey] ?: pinnedDockViews[app.instanceKey] ?: continue
                updateDockTarget(icon, id, app.label)
            }
        } else {
            // Preserve native target selection for multiple instances sharing one icon.
            val plan = dockWindowPlan()
            for (id in plan.running) {
                val app = windowApps[id] ?: continue
                if (app.instanceKey != oldKey && app.instanceKey != newKey) continue
                runningDockViews[app.instanceKey]?.let { updateDockTarget(it, id, app.label) }
            }
            pinnedDockIdentities.forEachIndexed { index, key ->
                if (key == oldKey || key == newKey) {
                    val id = plan.pinnedTargets[index]
                    val app = windowApps[id] ?: return@forEachIndexed
                    pinnedDockViews[key]?.let { updateDockTarget(it, id, app.label) }
                }
            }
        }
        refreshBottomBarApps()
        updateDockAutoVisibility(knownVisibleWindow = true)
    }
}

internal fun MainActivity.DesktopHost.refreshDockApps() {
    with(dockState) {
        with(hostActivity) {
            desktopSystemUi?.refreshRunningApps()
            if (!isDockAppsRowInitialized) return
            val plan = dockWindowPlan()
            runningDockViews.keys.retainAll(plan.running.mapNotNull { windowApps[it]?.instanceKey }.toSet())
            val views = plan.running.mapNotNull { id ->
                val running = windowApps[id] ?: return@mapNotNull null
                val app = builtinDisplayApp(running)
                val view = runningDockViews.getOrPut(app.instanceKey) {
                    appDockButton(app, "running", id, onClick = {
                        // 单窗口直接聚焦；多窗口弹出选择列表（含最小化恢复），触摸与鼠标都能用。
                        val entries = windowApps.entries.filter {
                            it.value.instanceKey == app.instanceKey && it.key !in closingWindowIds
                        }
                        when {
                            entries.size > 1 -> showDockWindowMenu(
                                runningDockViews[app.instanceKey] ?: dockAppsRow,
                                app,
                            )
                            entries.size == 1 -> focusColumn(entries.first().key)
                        }
                    }, onLongClick = { togglePinnedDockApp(app) }, onSecondaryClick = {
                        showDockWindowMenu(runningDockViews[app.instanceKey] ?: dockAppsRow, app)
                    })
                }
                updateDockTarget(view, id, running.label)
                view
            }
            reconcileDockRow(dockAppsRow, views)
            refreshPinnedDockApps(plan)
            refreshDockMinimizedPreviews(plan = plan)
            refreshDockLayout()
            refreshBottomBarApps()
            updateDockAutoVisibility()
        }
    }
}

internal fun MainActivity.DesktopHost.refreshDockMinimizedPreviews(force: Boolean = false, plan: DesktopDockModel = dockWindowPlan()) {
    with(dockState) {
        with(hostActivity) {
            if (!isDockMinimizedRowInitialized) return
            val visible = plan.previews
            previewDockViews.keys.filter { it !in visible }.toList().forEach { id ->
                previewDockViews.remove(id)
                dockMinimizedThumbs.remove(id)?.let(NiriWindowMotion::unbindPreview)
            }
            val views = visible.mapNotNull { id ->
                val app = windowApps[id] ?: return@mapNotNull null
                previewDockViews.getOrPut(id) { dockMinimizedPreview(id, app) }.also { view ->
                    ViewCompat.setTooltipText(view, app.label)
                }
            }
            reconcileDockRow(dockMinimizedRow, views)
            if (force) visible.forEach { id ->
                dockMinimizedThumbs[id]?.let { bindDockPreview(id, it) }
            }
        }
    }
}

/** 最小化窗口所属应用当前是否还挂在 Dock 上（用于「将窗口最小化至应用程序图标」）。 */
private fun MainActivity.DesktopHost.findDockAnchorForWindow(id: Int): View? = with(hostActivity) { windowApps[id]?.instanceKey?.let { findDockAnchor(it) } }

/** 最小化窗口缩略图落点：优先用黑线右方的第一个预览格，其次用整条预览区。 */
private fun MainActivity.DesktopHost.minimizedDockAnchor(id: Int): View? {
    with(dockState) {
        with(hostActivity) {
            if (!isDockMinimizedRowInitialized) return null
            previewDockViews[id]?.let { return it }
            return dockMinimizedRow.takeIf { it.isAttachedToWindow }
        }
    }
}

internal fun MainActivity.DesktopHost.dockTransitionAnchor(id: Int): View? {
    with(hostActivity) {
        val appAnchor = findDockAnchorForWindow(id)
        val previewAnchor = minimizedDockAnchor(id)
        return if (customization.dockMinimizeToAppIcon) appAnchor ?: previewAnchor else previewAnchor ?: appAnchor
    }
}

internal fun MainActivity.DesktopHost.bindDockPreview(id: Int, thumb: ImageView) {
    with(hostActivity) {
        val view = columnViews[id]
        val fallback = windowApps[id]?.let { dockSharedIconBitmap(it, dp(64)) }
        val iconInset = minOf(dp(6), thumb.layoutParams.width / 4, thumb.layoutParams.height / 4).coerceAtLeast(0)
        if (view != null) {
            NiriWindowMotion.bindMinimizedPreview(view, thumb, fallback, iconInset)
        } else {
            NiriWindowMotion.unbindPreview(thumb)
            thumb.scaleType = ImageView.ScaleType.FIT_CENTER
            thumb.setPadding(iconInset, iconInset, iconInset, iconInset)
            thumb.setImageBitmap(fallback)
        }
    }
}

internal fun MainActivity.DesktopHost.dockMinimizedPreviewSize(): android.util.Size {
    with(dockState) {
        with(hostActivity) {
            val geometry = dockGeometry()
            val vertical = customization.dockDirection.vertical
            val padding = when {
                !isDockContentBarInitialized -> 0
                vertical -> dockContentBar.paddingLeft + dockContentBar.paddingRight
                else -> dockContentBar.paddingTop + dockContentBar.paddingBottom
            }
            val available = (dockSurfaceThicknessPx() - padding).coerceAtLeast(1)
            val preferredHeight = (geometry.iconSizePx * 1.15f).roundToInt().coerceAtLeast(dp(28))
            val maxHeight = if (vertical) (available / 1.6f).toInt().coerceAtLeast(1) else available
            val height = minOf(preferredHeight, maxHeight)
            val width = (height * 1.6f).roundToInt().coerceAtLeast(1)
            return android.util.Size(if (vertical) minOf(width, available) else width, height)
        }
    }
}

private fun MainActivity.DesktopHost.dockMinimizedPreview(id: Int, app: DesktopApp): View {
    with(hostActivity) {
        val size = dockMinimizedPreviewSize()
        val thumbHeight = size.height
        val thumbWidth = size.width
        val radius = dp(9)
        val holder = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = "androiddesktop-dock-preview-${app.instanceKey}-$id"
            ViewCompat.setTooltipText(this, app.label)
            AppMotion.installPressFeedback(this)
            setOnClickListener { focusColumn(id) }
        }
        val thumb = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(thumbWidth, thumbHeight, Gravity.CENTER)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = radius.toFloat()
                setColor(Material3Tokens.SurfaceContainerHigh)
                setStroke(dp(1), ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 120))
            }
            clipToOutline = true
            bindDockPreview(id, this)
        }
        holder.addView(thumb)
        // 最小化条目同时保留应用图标（小角标），缩略图负责显示窗口内容。
        val badgeSize = minOf(dp(18), thumbHeight / 2, thumbWidth / 2).coerceAtLeast(1)
        holder.addView(
            ImageView(this).apply {
                tag = "dock-minimized-badge"
                setImageBitmap(dockSharedIconBitmap(app, badgeSize))
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 235))
                    setStroke(dp(1), ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 140))
                }
                clipToOutline = true
                setPadding(dp(2), dp(2), dp(2), dp(2))
                contentDescription = app.label
            },
            FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.END or Gravity.BOTTOM).apply {
                rightMargin = dp(2)
                bottomMargin = dp(2)
            },
        )
        dockMinimizedThumbs[id] = thumb
        val spacing = dockGeometry().iconSpacingPx.coerceAtLeast(dp(2))
        holder.layoutParams = LinearLayout.LayoutParams(thumbWidth, thumbHeight).apply {
            if (customization.dockDirection.vertical) bottomMargin = spacing else marginEnd = spacing
        }
        if (!AppMotion.reducedMotion(this)) {
            holder.alpha = 0f
            holder.scaleX = 0.9f
            holder.scaleY = 0.9f
            holder.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(MotionTokens.DmsShortMs)
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
        return holder
    }
}

/** 悬浮窗口预览尺寸（宽、高、圆角），由 Rust 侧按 dp/密度归一化。 */
private fun MainActivity.DesktopHost.dockPreviewMetrics(): IntArray {
    with(hostActivity) {
        val values = DesktopCoreNative.dockPreviewSize(
            customization.dockPreviewWidthDp,
            customization.dockPreviewHeightDp,
            customization.dockPreviewRadiusDp,
            resources.displayMetrics.density,
        )
        return intArrayOf(
            values[0].roundToInt().coerceAtLeast(1),
            values[1].roundToInt().coerceAtLeast(1),
            values[2].roundToInt().coerceAtLeast(0),
        )
    }
}

/**
 * 鼠标悬停 Dock 图标时向上弹出的窗口预览。缩略图取窗口当前实时画面，
 * 最小化中的窗口回退到缓存帧。
 */
private fun MainActivity.DesktopHost.showDockWindowPreview(anchor: View, windowId: Int, label: String) {
    with(dockState) {
        with(hostActivity) {
            if (windowId in closingWindowIds || (niriManager.isFocused(windowId) && windowId !in minimizedWindowIds)) {
                hideDockWindowPreview()
                return
            }
            val window = columnViews[windowId]
            // 预览能否显示取决于「这个窗口是不是跑在桌面里的嵌入窗口」，而不是配置里的显示模式。
            // 之前用 displayMode == Android 直接 return，导致桌面窗口在该配置下永远没有悬停预览。
            if (window == null || !window.isAttachedToWindow) {
                hideDockWindowPreview()
                return
            }
            val popup = ensureDockPreviewPopup() ?: return
            val metrics = dockPreviewMetrics()
            val width = metrics[0]
            val height = metrics[1]
            val radius = metrics[2]
            feedback.hide()
            val changed = dockPreviewWindowId != windowId
            dockPreviewWindowId = windowId
            dockPreviewAnchor = anchor
            dockPreviewThumb?.let { thumb ->
                (thumb.background as? GradientDrawable)?.cornerRadius = radius.toFloat()
                thumb.clipToOutline = true
                val thumbParams = thumb.layoutParams as? FrameLayout.LayoutParams
                if (thumbParams != null && (thumbParams.width != width || thumbParams.height != height)) {
                    thumbParams.width = width
                    thumbParams.height = height
                    thumb.layoutParams = thumbParams
                }
            }
            positionDockPreviewPopup(popup, anchor, width, height)
            dockPreviewTimers.cancelHide()
            if (popup.visibility != View.VISIBLE || dockPreviewDismissing) {
                popup.animate().cancel()
                dockPreviewDismissing = false
                popup.visibility = View.VISIBLE
                if (AppMotion.reducedMotion(this)) popup.alpha = 1f
                else {
                    popup.alpha = 0f
                    popup.animate().alpha(1f).setDuration(customization.dockPreviewAnimationMs.coerceIn(0, 480).toLong()).start()
                }
            }
            dockPreviewTitle?.text = label
            popup.contentDescription = getString(R.string.bottom_bar_window_preview, label)
            if (!changed) return
            ++dockPreviewGeneration
            dockPreviewTimers.setLiveRefresh(null)
            val thumb = dockPreviewThumb ?: return
            NiriWindowMotion.unbindPreview(thumb)
            if (windowId in minimizedWindowIds) {
                bindDockPreview(windowId, thumb)
            } else {
                captureDockHoverFrame(windowId)
                scheduleDockPreviewRefresh()
            }
        }
    }
}

private fun MainActivity.DesktopHost.captureDockHoverFrame(windowId: Int): Boolean {
    with(dockState) {
        with(hostActivity) {
            val window = columnViews[windowId] ?: return false
            val target = dockPreviewThumb ?: return false
            if (dockPreviewWindowId != windowId || dockPreviewDismissing || !window.isShown ||
                windowId in minimizedWindowIds || windowId in closingWindowIds || niriManager.isFocused(windowId)) return false
            val generation = dockPreviewGeneration
            val fallback = windowApps[windowId]?.let { dockSharedIconBitmap(it, dp(64)) }
            NiriWindowMotion.captureHoverPreview(
                window, target, fallback, dp(6),
                isCurrent = {
                    generation == dockPreviewGeneration && dockPreviewWindowId == windowId &&
                        columnViews[windowId] === window && !niriManager.isFocused(windowId) &&
                        windowId !in minimizedWindowIds && windowId !in closingWindowIds
                },
            )
            return true
        }
    }
}

internal fun MainActivity.DesktopHost.scheduleDockPreviewRefresh() {
    with(hostActivity) {
        if (!isRootLayerInitialized) return
        val id = dockPreviewWindowId
        val canRefresh = customization.dockMinimizeLiveRefresh && id >= 0 && hasWindowFocus() &&
            id !in minimizedWindowIds && windowApps[id]?.let(::isHostedToolApp) == true && !windowFreezeController.isFrozen(id)
        if (canRefresh) {
            dockPreviewTimers.setLiveRefresh { hasWindowFocus() && !windowFreezeController.isFrozen(id) && captureDockHoverFrame(id) }
        } else dockPreviewTimers.setLiveRefresh(null)
    }
}

private fun MainActivity.DesktopHost.scheduleDockPreviewHide() {
    with(hostActivity) {
        dockPreviewTimers.hideAfter(240L, ::hideDockWindowPreview)
    }
}

internal fun MainActivity.DesktopHost.hideDockWindowPreview() {
    with(dockState) {
        with(hostActivity) {
            if (!isRootLayerInitialized) return
            dockPreviewTimers.clear()
            ++dockPreviewGeneration
            dockPreviewWindowId = -1
            dockPreviewAnchor = null
            val popup = dockPreviewPopup ?: return
            if (popup.visibility != View.VISIBLE) return
            popup.animate().cancel()
            dockPreviewDismissing = true
            fun finish() {
                dockPreviewDismissing = false
                popup.visibility = View.GONE
                dockPreviewThumb?.let(NiriWindowMotion::unbindPreview)
            }
            if (AppMotion.reducedMotion(this)) finish()
            else popup.animate().alpha(0f).setDuration(MotionTokens.ExitMs).withEndAction { finish() }.start()
        }
    }
}

private fun MainActivity.DesktopHost.ensureDockPreviewPopup(): AttachedBarCard? {
    with(hostActivity) {
        dockPreviewPopup?.let { if (it.parent === rootLayer) return it }
        if (!isRootLayerInitialized) return null
        val metrics = dockPreviewMetrics()
        val radius = metrics[2]
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = radius.toFloat()
                setColor(Material3Tokens.SurfaceContainerHigh)
            }
            clipToOutline = true
        }
        val title = TextView(this).apply {
            setTextColor(Material3Tokens.OnSurface)
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        val popup = AttachedBarCard(this).apply {
            visibility = View.GONE
            setOnClickListener {
                val id = dockPreviewWindowId
                hideDockWindowPreview()
                if (id >= 0) focusColumn(id)
            }
            setOnHoverListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                        dockPreviewTimers.cancelShow()
                        dockPreviewTimers.cancelHide()
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        if (dockHoverTerrainContains(event.rawX, event.rawY)) {
                            dockPreviewTimers.cancelHide()
                        } else {
                            handleDockMagnificationExit(event.rawX, event.rawY)
                        }
                    }
                }
                true
            }
        }
        val content = FrameLayout(this)
        content.addView(thumb, FrameLayout.LayoutParams(metrics[0], metrics[1], Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(4)
        })
        content.addView(
            title,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26), Gravity.BOTTOM),
        )
        popup.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dockPreviewThumb = thumb
        dockPreviewTitle = title
        dockPreviewPopup = popup
        rootLayer.addView(popup, FrameLayout.LayoutParams(1, 1))
        return popup
    }
}

private fun MainActivity.DesktopHost.positionDockPreviewPopup(popup: AttachedBarCard, anchor: View, thumbWidth: Int, thumbHeight: Int) {
    with(hostActivity) {
        val size = popup.attach(
            host = rootLayer,
            bar = dockGlass,
            anchor = anchor,
            direction = customization.dockDirection,
            requestedWidth = thumbWidth + dp(24),
            requestedHeight = thumbHeight + dp(34),
            barExpansion = (dockGlass as DockMagnifyingSurface).expansionPx,
        )
        val thumb = dockPreviewThumb ?: return
        val params = thumb.layoutParams as? FrameLayout.LayoutParams ?: return
        params.width = minOf(thumbWidth, (size.first - dp(24)).coerceAtLeast(1))
        params.height = minOf(thumbHeight, (size.second - dp(34)).coerceAtLeast(1))
        thumb.layoutParams = params
    }
}

internal fun MainActivity.DesktopHost.trackDockEdge(event: MotionEvent) {
    with(hostActivity) {
        if (!customization.dockEnabled || !isDockHolderInitialized || !customization.autoHideDock || chromeSuppressed ||
            customization.displayMode != DesktopDisplayMode.Desktop || dockWindowMenu != null
        ) return
        val vertical = customization.dockDirection.vertical
        val across = if (vertical) event.y else event.x
        val start = if (vertical) dockGlass.top else dockGlass.left
        val end = if (vertical) dockGlass.bottom else dockGlass.right
        val near = when (customization.dockDirection) {
            DesktopBarDirection.Bottom -> event.y >= dockGlass.top
            DesktopBarDirection.Top -> event.y <= dockGlass.bottom
            DesktopBarDirection.Left -> event.x <= dockGlass.right
            DesktopBarDirection.Right -> event.x >= dockGlass.left
        }
        val reveal = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT &&
            ((near && across >= start && across <= end) || dockHoverTerrainContains(event.rawX, event.rawY))
        if (dockState.edgeRevealed == reveal) return
        dockState.edgeRevealed = reveal
        updateDockAutoVisibility()
    }
}

internal fun MainActivity.DesktopHost.updateDockAutoVisibility(knownVisibleWindow: Boolean = false) {
    with(hostActivity) {
        if (!customization.dockEnabled || !isDockHolderInitialized) return
        if (chromeSuppressed) return
        val hasVisibleWindow = knownVisibleWindow || niriManager.snapshot().windows.any { column ->
            column.windowId !in minimizedWindowIds && columnViews[column.windowId]?.visibility == View.VISIBLE
        }
        val hide = customization.autoHideDock && hasVisibleWindow && !dockState.edgeRevealed &&
            dockWindowMenu == null && !dockHolder.hasFocus()
        val targetAlpha = if (hide) 0f else 1f
        dockIdleHideToken += 1
        dockHolder.animate().cancel()
        if (!hide && dockHolder.visibility == View.VISIBLE && dockHolder.alpha == 1f) return
        if (!hide) {
            dockHolder.visibility = View.VISIBLE
            dockHolder.animate()
                .alpha(targetAlpha)
                .setDuration(AppMotion.duration(this, 170L))
                .start()
            return
        }
        val token = dockIdleHideToken
        val delayMs = customization.dockIdleDelayMs.coerceIn(0, 8000).toLong()
        dockHolder.postDelayed({
            if (token != dockIdleHideToken || dockWindowMenu != null || dockHolder.hasFocus()) return@postDelayed
            dockHolder.animate()
                .alpha(targetAlpha)
                .setDuration(AppMotion.duration(hostActivity, 130L))
                .withEndAction { if (token == dockIdleHideToken) dockHolder.visibility = View.GONE }
                .start()
        }, delayMs)
    }
}

internal fun MainActivity.DesktopHost.ensureDefaultPinnedDockApps() {
    with(hostActivity) {
        if (dockPrefs.getBoolean("defaults_seeded_v3", false)) return
        // Fresh installs intentionally keep the middle Dock section empty.
        // Pinned apps appear only after an explicit user action; running apps live on the right.
        if (pinnedDockIdentities.isEmpty()) {
            persistPinnedDockIdentities()
        }
        dockPrefs.edit().putBoolean("defaults_seeded_v3", true).apply()
    }
}

internal fun MainActivity.DesktopHost.refreshPinnedDockApps(plan: DesktopDockModel = dockWindowPlan()) {
    with(hostActivity) {
        if (!isPinnedDockAppsRowInitialized) return
        pinnedDockViews.keys.retainAll(pinnedDockIdentities)
        val views = pinnedDockIdentities.mapIndexedNotNull { index, identity ->
            val app = resolveAppIdentity(identity) ?: return@mapIndexedNotNull null
            val view = pinnedDockViews.getOrPut(identity) {
                appDockButton(app, "pinned", plan.pinnedTargets[index], onClick = {
                    val entries = windowApps.entries.filter {
                        it.value.instanceKey == identity && it.key !in closingWindowIds
                    }
                    when {
                        entries.size > 1 -> showDockWindowMenu(
                            pinnedDockViews[identity] ?: pinnedDockAppsRow,
                            app,
                        )
                        entries.size == 1 -> focusColumn(entries.first().key)
                        else -> openAppFromChrome(app, findDockAnchor(identity))
                    }
                }, onLongClick = { togglePinnedDockApp(app) }, onSecondaryClick = {
                    showDockWindowMenu(pinnedDockViews[identity] ?: pinnedDockAppsRow, app)
                })
            }
            val targetId = plan.pinnedTargets[index]
            updateDockTarget(view, targetId, windowApps[targetId]?.label ?: app.label)
            view
        }
        reconcileDockRow(pinnedDockAppsRow, views)
        dockState.feedback.refreshBadges()
    }
}

internal fun MainActivity.DesktopHost.togglePinnedDockApp(app: DesktopApp) {
    with(hostActivity) {
        val pinned = if (pinnedDockIdentities.remove(app.instanceKey)) {
            false
        } else {
            pinnedDockIdentities.add(app.instanceKey)
            true
        }
        persistPinnedDockIdentities()
        refreshDockApps()
        DesktopFeedback.show(rootLayer, if (pinned) "已固定到任务栏" else "已从任务栏取消固定")
    }
}

private fun MainActivity.DesktopHost.persistPinnedDockIdentities() {
    with(hostActivity) {
        dockPrefs.edit().putString("pinned_identities_v2", pinnedDockIdentities.joinToString("\n")).apply()
    }
}

    /**
     * Dock item metrics resolved by the Rust core: the item pitch, the icon edge and the mirrored
     * reflection length all follow the configured Dock height, icon size and spacing.
     */
private class DockGeometry(
        val itemSizePx: Int,
        val iconSizePx: Int,
        val iconScaledSizePx: Int,
        val iconSpacingPx: Int,
        val iconInsetPx: Int,
        val reflectionGapPx: Int,
        val reflectionSizePx: Int,
        val reflectionAlpha: Float,
    ) {
        val hasReflection: Boolean = reflectionSizePx > 0 && reflectionAlpha > 0f
    }

private fun MainActivity.DesktopHost.dockGeometry(): DockGeometry {
    with(hostActivity) {
        val scale = customization.dockSizePercent / 100f
        val dockHeightDp = ((layoutMetrics.dockHeightDp * scale).roundToInt()).coerceIn(36, 120)
        val values = DesktopCoreNative.dockMetricLayout(
            dockHeightDp,
            customization.dockIconSizeDp,
            customization.dockIconScaledSizeDp,
            customization.dockIconSpacingDp,
            resources.displayMetrics.density,
        )
        val itemSizePx = values[0].roundToInt().coerceAtLeast(1)
        val iconSizePx = values[1].roundToInt().coerceAtLeast(1)
        val iconSpacingPx = values[3].roundToInt().coerceAtLeast(0)
        val iconInsetPx = dp(3)
        var reflectionGapPx = 0
        var reflectionSizePx = 0
        var reflectionAlpha = 0f
        if (customization.dockReflectionPercent > 0) {
            reflectionGapPx = dp(customization.dockReflectionGapDp)
            val reflection = DesktopCoreNative.dockReflectionLayout(
                iconSizePx.toFloat(),
                customization.dockReflectionPercent,
                reflectionGapPx.toFloat(),
            )
            val available = (itemSizePx - iconInsetPx - iconSizePx - reflectionGapPx).coerceAtLeast(0)
            reflectionSizePx = (reflection[0].roundToInt() - reflectionGapPx).coerceIn(0, available)
            reflectionAlpha = reflection[1]
        }
        return DockGeometry(
            itemSizePx = itemSizePx,
            iconSizePx = iconSizePx,
            iconScaledSizePx = values[2].roundToInt().coerceAtLeast(1),
            iconSpacingPx = iconSpacingPx,
            iconInsetPx = iconInsetPx,
            reflectionGapPx = reflectionGapPx,
            reflectionSizePx = reflectionSizePx,
            reflectionAlpha = reflectionAlpha,
        )
    }
}

/** Cross-axis Dock surface thickness in pixels. */
internal fun MainActivity.DesktopHost.dockSurfaceThicknessPx(): Int {
    with(hostActivity) {
        val scale = customization.dockSizePercent / 100f
        return dp(((layoutMetrics.dockHeightDp + 6) * scale).toInt().coerceAtLeast(1))
    }
}

private fun MainActivity.DesktopHost.dockItemGravity(): Int = with(hostActivity) {
    when (customization.dockDirection) {
        DesktopBarDirection.Bottom -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Top -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
        DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
    }
}

private fun MainActivity.DesktopHost.dockItemInset(params: FrameLayout.LayoutParams, insetPx: Int) {
    with(hostActivity) {
        when (customization.dockDirection) {
            DesktopBarDirection.Bottom -> params.topMargin = insetPx
            DesktopBarDirection.Top -> params.bottomMargin = insetPx
            DesktopBarDirection.Left -> params.leftMargin = insetPx
            DesktopBarDirection.Right -> params.rightMargin = insetPx
        }
    }
}

private fun MainActivity.DesktopHost.createDockGlow(iconSizeDp: Int): View {
    with(hostActivity) {
        val glowSizePx = dp((iconSizeDp * 1.42f).roundToInt().coerceAtLeast(iconSizeDp))
        val strength = (customization.dockIconBackgroundGlowPercent.coerceIn(0, 100)) / 100f
        val peak = (255f * strength).roundToInt().coerceIn(0, 255)
        val base = 0xFF000000.toInt() or (customization.dockIconBackgroundGlowColorRgb and 0x00FFFFFF)
        return View(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = glowSizePx * 0.5f
                colors = intArrayOf(
                    ColorUtils.setAlphaComponent(base, peak),
                    ColorUtils.setAlphaComponent(base, (peak * 0.44f).roundToInt()),
                    Color.TRANSPARENT,
                )
            }
        }
    }
}

/**
 * Dock 唯一的应用图标位图：按 instanceKey 缓存一份，运行区图标和最小化缩略图的角标共用同一 Bitmap，
 * 避免同一应用在 Dock 上存两份图标位图。
 */
private fun MainActivity.DesktopHost.dockSharedIconBitmap(app: DesktopApp, sizePx: Int): Bitmap = with(hostActivity) {
    dockSharedIconBitmaps.getOrPut(app.instanceKey) {
            val drawable = resolveAppIcon(app)
            val side = maxOf(sizePx, dp(48)).coerceAtMost(dp(96))
            Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { bitmap ->
                drawable.setBounds(0, 0, bitmap.width, bitmap.height)
                drawable.draw(Canvas(bitmap))
            }
        }
}

internal fun MainActivity.DesktopHost.refreshChangedDockIcons(keys: Set<String>) {
    if (keys.isEmpty()) return
    dockSharedIconBitmaps.keys.removeAll(keys)
    fun rebind(views: Map<String, View>) {
        for ((identity, view) in views) {
            if (identity !in keys) continue
            val app = resolveAppIdentity(identity) ?: windowApps.values.firstOrNull { it.instanceKey == identity } ?: continue
            val icon = view.findViewWithTag<ImageView>("dock-app-icon") ?: continue
            icon.setImageBitmap(dockSharedIconBitmap(app, icon.layoutParams.width))
        }
    }
    rebind(pinnedDockViews)
    rebind(runningDockViews)
    for ((id, view) in previewDockViews) {
        val app = windowApps[id] ?: continue
        if (app.instanceKey !in keys) continue
        val badge = view.findViewWithTag<ImageView>("dock-minimized-badge") ?: continue
        badge.setImageBitmap(dockSharedIconBitmap(app, badge.layoutParams.width))
    }
}

private fun MainActivity.DesktopHost.appDockButton(
    app: DesktopApp,
    automationGroup: String = "running",
    windowId: Int = -1,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onSecondaryClick: (() -> Unit)? = null,
): View {
    with(hostActivity) {
        val geometry = dockGeometry()
        val density = resources.displayMetrics.density
        val itemSize = geometry.itemSizePx
        val iconSizeDp = (geometry.iconSizePx / density).roundToInt().coerceAtLeast(1)
        val isRunning = windowApps.values.any { it.instanceKey == app.instanceKey }
                val box = FrameLayout(this).apply {
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            clipChildren = false
            clipToPadding = false
            contentDescription = "androiddesktop-dock-$automationGroup-${app.instanceKey}"

            AppMotion.installPressFeedback(this)
            setOnClickListener {
                if (it.isActivated) dockState.feedback.hide() else dockState.feedback.bounce(it)
                onClick()
            }
            if (onLongClick != null) {
                setOnLongClickListener {
                    onLongClick()
                    true
                }
            }
            if (onSecondaryClick != null) {
                // 桌面鼠标右键：打开该应用的多窗口/关闭菜单；触摸长按仍走固定/取消固定。
                setOnContextClickListener {
                    onSecondaryClick()
                    true
                }
            }
        }
                val glow = createDockGlow(iconSizeDp)
        val glowSizePx = dp((iconSizeDp * 1.42f).roundToInt().coerceAtLeast(iconSizeDp))
        box.addView(
            glow,
            FrameLayout.LayoutParams(glowSizePx, glowSizePx, dockItemGravity()).apply {
                dockItemInset(this, geometry.iconInsetPx - (glowSizePx - geometry.iconSizePx) / 2)
            },
        )
        val icon = DockAppIcon(this, app.packageName).apply {
            // 图标与最小化缩略图角标共用 [dockSharedIconBitmaps] 里的同一份位图，不再各存一张。
            setImageBitmap(dockSharedIconBitmap(app, geometry.iconSizePx))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = app.label
            tag = "dock-app-icon"
        }
        box.addView(
            icon,
            FrameLayout.LayoutParams(geometry.iconSizePx, geometry.iconSizePx, dockItemGravity()).apply {
                dockItemInset(this, geometry.iconInsetPx)
            },
        )
        // 任务指示：运行中 = 细胶囊；当前焦点 = 加宽高对比胶囊（Material Primary）。
        // 与 dash-to-dock 的 “running / focused” 区分一致，但绘制完全由本项目承担。
        run {
            val indicatorGravity = when (customization.dockDirection) {
                DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                DesktopBarDirection.Top -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
                DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
            }
            val verticalBar = customization.dockDirection.vertical
            val indicator = View(this).apply {
                tag = "dock-running-indicator"
                visibility = if (isRunning) View.VISIBLE else View.INVISIBLE
                background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150))
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            box.addView(
                indicator,
                FrameLayout.LayoutParams(
                    if (verticalBar) dp(3) else dp(16),
                    if (verticalBar) dp(16) else dp(3),
                    indicatorGravity,
                ).apply {
                    when (customization.dockDirection) {
                        DesktopBarDirection.Bottom -> bottomMargin = dp(1)
                        DesktopBarDirection.Top -> topMargin = dp(1)
                        DesktopBarDirection.Left -> leftMargin = dp(1)
                        DesktopBarDirection.Right -> rightMargin = dp(1)
                    }
                },
            )
        }
        box.layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
            val gap = geometry.iconSpacingPx.coerceAtLeast(dp(2))
            if (customization.dockDirection.vertical) bottomMargin = gap else rightMargin = gap
        }
        registerDockMagnificationItem(box, icon, glow, windowId, app.label)
        box.alpha = 0f
        box.scaleX = 0.88f
        box.scaleY = 0.88f
        box.postOnAnimation {
            if (box.isAttachedToWindow) {
                box.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
            }
        }
        return box
    }
}

private fun MainActivity.DesktopHost.dockButton(
    label: String,
    iconRes: Int,
    iconTint: Int,
    packageName: String = "",
    iconDrawable: Drawable? = null,
    onClick: () -> Unit,
): View {
    with(hostActivity) {
        val geometry = dockGeometry()
        val density = resources.displayMetrics.density
        val itemSize = geometry.itemSizePx
        val iconSizeDp = (geometry.iconSizePx / density).roundToInt().coerceAtLeast(1)
                val box = FrameLayout(this).apply {
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            clipChildren = false
            clipToPadding = false
            contentDescription = automationId(label) ?: label

            AppMotion.installPressFeedback(this)
            setOnClickListener {
                dockState.feedback.bounce(it)
                onClick()
            }
        }
                val glow = createDockGlow(iconSizeDp)
        val glowSizePx = dp((iconSizeDp * 1.42f).roundToInt().coerceAtLeast(iconSizeDp))
        box.addView(
            glow,
            FrameLayout.LayoutParams(glowSizePx, glowSizePx, dockItemGravity()).apply {
                dockItemInset(this, geometry.iconInsetPx - (glowSizePx - geometry.iconSizePx) / 2)
            },
        )
        val icon = ImageView(this).apply {
            if (iconDrawable != null) {
                // 启动台图标改为 SVG 渲染（SvgAppIconRenderer，Material 3 动态配色），
                // 本身带动态色底/前景，不能再叠加单色 tint。
                setImageDrawable(iconDrawable)
            } else {
                setImageResource(iconRes)
                applyEntryIconTint(this, iconRes, iconTint)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = label
        }
        if (label == hostActivity.desktopText("启动台") && iconDrawable == null) {
            dockLauncherIcon = icon
        }
        box.addView(
            icon,
            FrameLayout.LayoutParams(geometry.iconSizePx, geometry.iconSizePx, dockItemGravity()).apply {
                dockItemInset(this, geometry.iconInsetPx)
            },
        )
        // 启动台/设置/桌面这类系统入口不再画倒影，避免 Dock 底部出现一条深色竖条。
        box.layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
            val gap = geometry.iconSpacingPx.coerceAtLeast(dp(2))
            if (customization.dockDirection.vertical) bottomMargin = gap else rightMargin = gap
        }
                registerDockMagnificationItem(box, icon, glow, if (packageName.isEmpty()) -1 else dockWindowIdFor(DesktopCoreNative.desktopAppIdentity(packageName, android.os.Process.myUid() / 100_000)), label)
        return box
    }
}

/** 该包名当前打开的窗口 id，用于 Dock 悬停预览与点击还原；优先返回已最小化的窗口。 */
private fun MainActivity.DesktopHost.dockWindowIdFor(identity: String): Int {
    with(hostActivity) {
        val ids = windowApps.entries.filter { it.value.instanceKey == identity && it.key !in closingWindowIds }.map { it.key }
        return (if (customization.dockMinimizeToAppIcon) ids.lastOrNull { it in minimizedWindowIds } else null) ?: ids.lastOrNull() ?: -1
    }
}

private fun MainActivity.DesktopHost.refreshDockLauncherContentColor(surfaceColor: Int) {
    with(hostActivity) {
        val icon = dockLauncherIcon ?: return
        val wallpaperColor = sampleWallpaperColorBehind(dockGlass) ?: return
        val actualBackground = ColorUtils.compositeColors(surfaceColor, wallpaperColor)
        val onSurfaceContrast = ColorUtils.calculateContrast(Material3Tokens.OnSurface, actualBackground)
        val surfaceContrast = ColorUtils.calculateContrast(Material3Tokens.Surface, actualBackground)
        val resolved = if (onSurfaceContrast >= surfaceContrast) Material3Tokens.OnSurface else Material3Tokens.Surface
        icon.imageTintList = android.content.res.ColorStateList.valueOf(resolved)
        Log.i(
            "AndroiddesktopDock",
            "launcher tint sampled local wallpaper onSurface=${"%.2f".format(Locale.US, onSurfaceContrast)} surface=${"%.2f".format(Locale.US, surfaceContrast)}",
        )
    }
}

private fun MainActivity.DesktopHost.sampleWallpaperColorBehind(view: View): Int? {
    with(hostActivity) {
        if (!isWallpaperHostInitialized || view.width <= 0 || view.height <= 0 || wallpaperHost.width <= 0 || wallpaperHost.height <= 0) return null
        val viewLocation = IntArray(2)
        val wallpaperLocation = IntArray(2)
        view.getLocationInWindow(viewLocation)
        wallpaperHost.getLocationInWindow(wallpaperLocation)
        val left = (viewLocation[0] - wallpaperLocation[0]).coerceIn(0, wallpaperHost.width)
        val top = (viewLocation[1] - wallpaperLocation[1]).coerceIn(0, wallpaperHost.height)
        val right = (left + view.width).coerceAtMost(wallpaperHost.width)
        val bottom = (top + view.height).coerceAtMost(wallpaperHost.height)
        if (right <= left || bottom <= top) return null

        val bitmap = Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bitmap)
            canvas.translate(-left.toFloat(), -top.toFloat())
            wallpaperHost.draw(canvas)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            if (pixels.isEmpty()) return null
            var red = 0L
            var green = 0L
            var blue = 0L
            for (pixel in pixels) {
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
            }
            Color.rgb((red / pixels.size).toInt(), (green / pixels.size).toInt(), (blue / pixels.size).toInt())
        } finally {
            bitmap.recycle()
        }
    }
}

private fun MainActivity.DesktopHost.resolveDockContentColor(surfaceColor: Int): Int {
    with(hostActivity) {
        val wallpaperColor = ColorUtils.setAlphaComponent(customization.wallpaperColorSeedArgb, 255)
        val estimatedBackground = ColorUtils.compositeColors(surfaceColor, wallpaperColor)
        val onSurfaceContrast = ColorUtils.calculateContrast(Material3Tokens.OnSurface, estimatedBackground)
        val surfaceContrast = ColorUtils.calculateContrast(Material3Tokens.Surface, estimatedBackground)
        return if (onSurfaceContrast >= surfaceContrast) Material3Tokens.OnSurface else Material3Tokens.Surface
    }
}

private fun MainActivity.DesktopHost.registerDockMagnificationItem(
    container: View,
    icon: View,
    glow: View,
    windowId: Int,
    label: String,
) {
    with(hostActivity) {
        val item = DockMagnificationItem(container, icon, glow, windowId, label)
        dockMagnificationItems += item
        container.isFocusable = true
        container.setOnFocusChangeListener { _, focused ->
            if (customization.autoHideDock) container.post { updateDockAutoVisibility() }
            if (customization.displayMode != DesktopDisplayMode.Desktop || dockState.dockHoverActive) {
                return@setOnFocusChangeListener
            }
            if (!focused) {
                dockState.feedback.hide()
                resetDockMagnification()
                return@setOnFocusChangeListener
            }
            val items = currentDockMagnificationItems()
            val index = items.indexOf(item)
            if (index < 0) return@setOnFocusChangeListener
            dockState.feedback.show(item)
            if (customization.dockHoverStyle != DesktopDockHoverStyle.Disabled) {
                applyDockMagnification(items, index + 0.5f, animate = true)
            }
        }
    }
}

private fun MainActivity.DesktopHost.handleDockMagnificationHover(event: MotionEvent) {
    with(dockState) {
        with(hostActivity) {
            if (customization.displayMode == DesktopDisplayMode.Android) return
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_MOVE,
                -> {
                    if (dockWindowMenu != null) return
                    val tile = previewDockViews.entries.firstOrNull { dockViewContains(it.value, event.rawX, event.rawY) }
                    if (tile != null) {
                        feedback.hide()
                        dockHoverActive = true
                        resetDockMagnification()
                        val id = tile.key
                        val anchor = tile.value
                        queueDockPreview(anchor, id) { previewDockViews[id] === anchor }
                        return
                    }
                    val items = currentDockMagnificationItems()
                    val pointerCell = dockPointerCell(items, event.rawX, event.rawY)
                    if (pointerCell == null) {
                        feedback.hide()
                        dockHoverActive = false
                        dockPreviewTimers.cancelShow()
                        if (dockPreviewPopup?.let { dockViewContains(it, event.rawX, event.rawY) } == true) dockPreviewTimers.cancelHide()
                        else scheduleDockPreviewHide()
                        resetDockMagnification()
                        return
                    }
                    dockHoverActive = true
                    dockPreviewTimers.cancelHide()
                    if (customization.dockHoverStyle != DesktopDockHoverStyle.Disabled) {
                        applyDockMagnification(
                            items = items,
                            pointerCell = pointerCell,
                            animate = true,
                        )
                    }
                    // 悬停预览加短延迟：指针在多个图标上快速扫动时不建预览，
                    // 停留后才弹出，避免扫动期间的截图与弹窗开销。
                    val hoveredIndex = floor(pointerCell).toInt().coerceIn(0, items.lastIndex)
                    val hovered = items[hoveredIndex]
                    val id = hovered.windowId
                    if (id >= 0 && (!niriManager.isFocused(id) || id in minimizedWindowIds)) {
                        feedback.hide()
                        queueDockPreview(hovered.container, id) { hovered.windowId == id }
                    } else {
                        dockPreviewTimers.cancelShow()
                        hideDockWindowPreview()
                        feedback.show(hovered)
                    }
                }
                MotionEvent.ACTION_HOVER_EXIT -> handleDockMagnificationExit(event.rawX, event.rawY)
            }
        }
    }
}

private fun MainActivity.DesktopHost.queueDockPreview(anchor: View, id: Int, stillTarget: () -> Boolean) {
    with(dockState) {
        with(hostActivity) {
            val delay = customization.dockHoverAnimationMs.coerceIn(60, 400).toLong()
            dockPreviewTimers.select(id, anchor, dockPreviewWindowId, dockPreviewAnchor, delay) {
                val app = windowApps[id]
                if (app != null && anchor.isAttachedToWindow && stillTarget()) showDockWindowPreview(anchor, id, app.label)
            }
        }
    }
}

private fun MainActivity.DesktopHost.handleDockMagnificationExit(rawX: Float, rawY: Float) {
    with(dockState) {
        with(hostActivity) {
            if (dockHoverTerrainContains(rawX, rawY)) {
                if (dockPreviewPopup?.let { dockViewContains(it, rawX, rawY) } == true) dockPreviewTimers.cancelShow()
                dockPreviewTimers.cancelHide()
                return
            }
            if (!dockHoverActive) return
            feedback.hide()
            dockHoverActive = false
            scheduleDockPreviewHide()
            resetDockMagnification()
        }
    }
}

private fun MainActivity.DesktopHost.dockHoverTerrainContains(rawX: Float, rawY: Float): Boolean = with(hostActivity) {
    (isDockGlassInitialized && dockViewContains(dockGlass, rawX, rawY)) ||
            dockPreviewPopup?.let { dockViewContains(it, rawX, rawY) } == true
}

/** 磁吸命中使用布局边界，不受缩放/位移动画或当前 hover 子视图切换影响。 */
private fun MainActivity.DesktopHost.dockViewContains(view: View, rawX: Float, rawY: Float): Boolean {
    with(hostActivity) {
        if (!view.isShown) return false
        if (view is DockMagnifyingSurface && view.containsExpansion(rawX, rawY)) return true
        val bounds = Rect()
        if (!view.getGlobalVisibleRect(bounds)) return false
        val origin = IntArray(2)
        view.rootView.getLocationOnScreen(origin)
        bounds.offset(origin[0], origin[1])
        return rawX >= bounds.left && rawX < bounds.right &&
            rawY >= bounds.top && rawY < bounds.bottom
    }
}

private fun MainActivity.DesktopHost.dockPointerCell(
    items: List<DockMagnificationItem>,
    rawX: Float,
    rawY: Float,
): Float? {
    with(hostActivity) {
        if (items.isEmpty() || !isDockGlassInitialized || !dockViewContains(dockGlass, rawX, rawY)) return null
        val vertical = customization.dockDirection.vertical
        val pointer = if (vertical) rawY else rawX
        val location = IntArray(2)
        val centers = FloatArray(items.size)
        var hitsItem = (dockGlass as DockMagnifyingSurface).containsExpansion(rawX, rawY)
        items.forEachIndexed { index, item ->
            item.container.getLocationOnScreen(location)
            val visualStart = if (vertical) location[1].toFloat() else location[0].toFloat()
            val translation = if (vertical) item.container.translationY else item.container.translationX
            val extent = if (vertical) item.container.height else item.container.width
            if (extent <= 0) return null
            val start = visualStart - translation
            centers[index] = start + extent * 0.5f
            if (pointer >= start && pointer < start + extent) hitsItem = true
        }
        if (!hitsItem && pointer !in centers.first()..centers.last()) return null
        if (centers.size == 1) return 0.5f
        if (pointer <= centers.first()) return 0.5f
        if (pointer >= centers.last()) return centers.lastIndex + 0.5f
        for (index in 0 until centers.lastIndex) {
            val start = centers[index]
            val end = centers[index + 1]
            if (pointer <= end) {
                val span = (end - start).coerceAtLeast(1f)
                val fraction = ((pointer - start) / span).coerceIn(0f, 1f)
                return index + 0.5f + fraction
            }
        }
        return centers.lastIndex + 0.5f
    }
}

private fun MainActivity.DesktopHost.currentDockMagnificationItems(): List<DockMagnificationItem> {
    with(hostActivity) {
        dockMagnificationItems.removeAll { !it.container.isAttachedToWindow && it.container.parent == null }
        val vertical = customization.dockDirection.vertical
        val location = IntArray(2)
        return dockMagnificationItems
            .filter { it.container.isAttachedToWindow && it.container.visibility == View.VISIBLE }
            .sortedBy { item ->
                item.container.getLocationOnScreen(location)
                val visualStart = if (vertical) location[1].toFloat() else location[0].toFloat()
                val translation = if (vertical) item.container.translationY else item.container.translationX
                visualStart - translation
            }
    }
}

private fun MainActivity.DesktopHost.applyDockMagnification(
    items: List<DockMagnificationItem>,
    pointerCell: Float,
    animate: Boolean,
) {
    with(dockState) {
        with(hostActivity) {
            if (items.isEmpty()) return
            val vertical = customization.dockDirection.vertical
            val baseExtent = if (vertical) items.first().container.height else items.first().container.width
            if (baseExtent <= 0) return
            dockMagnificationApplied = true
            val scaledCapPercent = if (customization.dockIconSizeDp > 0) {
                (customization.dockIconScaledSizeDp * 100) / customization.dockIconSizeDp
            } else {
                customization.dockHoverScalePercent
            }
            val layout = DesktopCoreNative.dockInteractionLayout(
                count = items.size,
                pointerCell = pointerCell,
                cellSizePx = (baseExtent + dp(4)).toFloat(),
                style = customization.dockHoverStyle.ordinal,
                maxScalePercent = customization.dockHoverScalePercent.coerceAtMost(scaledCapPercent),
                radiusPercent = customization.dockHoverRadiusPercent,
                liftPercent = customization.dockHoverLiftPercent,
                glowPercent = (customization.dockHoverGlowPercent * customization.dockIconGlowPercent) / 100,
            )
            require(layout.size == items.size * 4) { "Rust dock interaction returned ${layout.size} values for ${items.size} items" }
            val duration = if (animate) customization.dockHoverAnimationMs.toLong() else 0L
            (dockGlass as DockMagnifyingSurface).move(items, layout, (baseExtent + dp(4)).toFloat(), duration)
        }
    }
}

private fun MainActivity.DesktopHost.resetDockMagnification() {
    with(dockState) {
        with(hostActivity) {
            if (!dockMagnificationApplied) return
            dockMagnificationApplied = false
            val items = currentDockMagnificationItems()
            val first = items.firstOrNull()?.container
            val extent = if (customization.dockDirection.vertical) first?.height else first?.width
            val rest = FloatArray(items.size * 4) { if (it % 4 == 0) 1f else 0f }
            (dockGlass as DockMagnifyingSurface).move(
                items, rest, ((extent ?: 0) + dp(4)).toFloat(), customization.dockHoverAnimationMs.toLong(),
            )
        }
    }
}
