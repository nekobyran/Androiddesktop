package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.doOnNextLayout
import androidx.core.view.doOnPreDraw
import kotlin.math.roundToInt


internal class DesktopActivityWindowsState {
    val spaces = DesktopSpaces()
    val pointer = NiriPointerFocus()
    var pendingWorkspaceLayout: Runnable? = null
    var pendingWorkspaceOpeningWindowId: Int? = null
    val fullscreenTransitions = mutableMapOf<Int, Int>()
    var fullscreenTransitionSequence = 0
    /** 置顶显示（始终绘制在普通浮动窗口之上）的窗口；只影响绘制层级，不改变焦点归属。 */
    val pinnedWindows = mutableSetOf<Int>()
}

internal fun MainActivity.DesktopHost.buildWindowWorkspace(): View {
    with(hostActivity) {
        windowLayer = NiriWindowLayer(this).apply {
            clipChildren = false
            clipToPadding = false
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
                // 工作区尺寸变化（全屏切换/安全区/顶栏让位）后，可见全屏窗口按真实工作区重贴。
                refitFullscreenWindows()
                // 避免在布局过程中改 windowLayer 的 LayoutParams 触发递归布局，放到下一帧结算。
                post { refreshFullscreenFront() }
            }
        }
        return windowLayer
    }
}

internal fun MainActivity.DesktopHost.applyWindowWorkspaceChromeInsets() {
    with(hostActivity) {
        if (!isWindowLayerInitialized) return
        val desktopMode = customization.displayMode == DesktopDisplayMode.Desktop
        val topBarHeightPx = if (customization.finderEnabled) topBarContentHeightPx() else 0
        // dockHolder consumes the safe top inset; reserve only its content-relative bottom here.
        val topDockBottomPx = if (customization.dockEnabled &&
            customization.dockDirection == DesktopBarDirection.Top && !customization.autoHideDock) {
            dp(customization.dockOffsetDp) + dp(customization.dockEdgeMarginDp.coerceIn(0, 120)) +
                (if (customization.finderEnabled) topBarHeightPx + dp(4) else 0) + dockSurfaceThicknessPx()
        } else 0
        val desktopLayerTopDp = layoutMetrics.outerVerticalDp + desktopLayerVerticalMarginDp
        val reserved = if (!desktopMode) Rect() else {
            measureDesktopChromeInsets(desktopLayer, includeAutoHiddenDock = false).apply {
                top = maxOf(top, maxOf(topBarHeightPx, topDockBottomPx) - dp(desktopLayerTopDp))
            }
        }
        val workspaceHeight = desktopLayer.height - reserved.top - reserved.bottom
        // 给文件导航、至少一行文件和确认栏预留空间。子弹窗打开期间继续保留完整工作区。
        val expandPicker = desktopMode && filePickerDialogs.isNotEmpty() && desktopLayer.height > 0 &&
            workspaceHeight < dp(216) && (niriManager.snapshot().focusedWindowId in filePickerDialogs ||
                filePickerDialogs.any { it in closingWindowIds })
        if (expandPicker != compactPickerExpanded) {
            compactPickerExpanded = expandPicker
            filePickerDialogs.forEach { id ->
                (columnViews[id] as? BorderlessDesktopWindow)?.setDialogChromeVisible(!expandPicker)
            }
            if (expandPicker) desktopSystemUi?.dismissTopBarPanel()
            applyDesktopChromeSuppression()
        }
        val insets = when {
            expandPicker || fullscreenFront || customization.windowMode == DesktopWindowMode.Freeform -> Rect()
            else -> reserved
        }
        val params = windowLayer.layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin == insets.left && params.topMargin == insets.top &&
            params.rightMargin == insets.right && params.bottomMargin == insets.bottom) return
        params.setMargins(insets.left, insets.top, insets.right, insets.bottom)
        windowLayer.layoutParams = params
        windowLayer.doOnNextLayout { applyWindowManagementMode(animated = false) }
    }
}

/** 前台全屏窗口占据整个屏幕。还原时恢复桌面栏位。 */
internal fun MainActivity.DesktopHost.refreshFullscreenFront(force: Boolean = false) {
    with(hostActivity) {
        if (!isWindowLayerInitialized) return
        val focusedId = niriManager.focusedId
        val focusedFrame = columnViews[focusedId] as? BorderlessDesktopWindow
        val active = focusedFrame != null && focusedFrame.fullscreen &&
            focusedId !in minimizedWindowIds && focusedId !in closingWindowIds &&
            focusedFrame.visibility == View.VISIBLE
        val fullscreenChanged = force || active != fullscreenFront
        if (fullscreenChanged) {
            fullscreenFront = active
            applyFullscreenChromeState()
        }
        if (fullscreenChanged || filePickerDialogs.isNotEmpty() || compactPickerExpanded) {
            applyWindowWorkspaceChromeInsets()
        }
    }
}

/** Only the focused fullscreen window owns the edges. Keep the saved desktop geometry intact. */
private fun MainActivity.DesktopHost.applyFullscreenChromeState() {
    if (fullscreenFront) desktopSystemUi?.dismissTopBarPanel()
    applyShellContentInsets()
    applySystemBarVisibility(customization)
    applyDesktopChromeSuppression()
}

/** 工作区尺寸变化后把可见全屏窗口重新贴合到真实工作区，不污染 Niri 存储的还原几何。 */
internal fun MainActivity.DesktopHost.refitFullscreenWindows() {
    with(windowManagementState) {
        with(hostActivity) {
            if (!isWindowLayerInitialized) return
            val width = windowLayer.width
            val height = windowLayer.height
            if (width <= 0 || height <= 0) return
            columnViews.values.forEach { view ->
                val frame = view as? BorderlessDesktopWindow ?: return@forEach
                val id = frame.windowId
                if (!frame.fullscreen || id in minimizedWindowIds || id in closingWindowIds || id in fullscreenTransitions) return@forEach
                if (frame.visibility != View.VISIBLE) return@forEach
                val current = frame.currentBounds()
                if (current.left == 0 && current.top == 0 && current.width() == width && current.height() == height) return@forEach
                frame.applyWindowBounds(Rect(0, 0, width, height), notify = false)
            }
        }
    }
}

internal fun MainActivity.DesktopHost.animateWindowOpen(view: View, launchOriginRect: RectF?) {
    with(hostActivity) {
        val origin = launchOriginRect
        if (origin == null) {
            NiriWindowMotion.openWindow(view, customization.windowOpenAnimation, motion = customization.launchMotion)
            toggleLauncher(false)
            return
        }

        AppMotion.cancel(view)
        val id = view.tag as Int
        val generation = NiriWindowMotion.reserveOperation(view)
        view.alpha = 0f
        fun current(): Boolean = view.parent === windowLayer && columnViews[id] === view &&
            id !in closingWindowIds && id !in minimizedWindowIds &&
            NiriWindowMotion.isCurrentOperation(view, generation)
        fun open() {
            if (!current()) return
            if (id in mobileHostedWasFullscreen) {
                view.doOnPreDraw {
                    if (current()) MobileWindowMotion.open(view, origin, rootLayer, motion = customization.launchMotion)
                }
            } else {
                NiriWindowMotion.openFromAnchor(view, origin, rootLayer, customization.launchMotion)
            }
        }
        if (isLauncherPanelInitialized && launcherPanel.visibility == View.VISIBLE) {
            hideLauncher(onHidden = ::open, onCancelled = {
                if (current()) NiriWindowMotion.cancelWindowMotion(view)
            })
        } else {
            toggleLauncher(false)
            open()
        }
    }
}

/**
 * A detached tab reports the chip rectangle it was dragged from in screen coordinates. The
 * managed window animation works in root coordinates, so the root layer's screen origin is
 * subtracted here. A transfer that carries no rectangle uses the ordinary window animation.
 */
internal fun MainActivity.DesktopHost.launchOriginInRoot(origin: RectF?): RectF? {
    with(hostActivity) {
        if (origin == null || origin.width() <= 0f || origin.height() <= 0f) return null
        if (!isRootLayerInitialized || rootLayer.width <= 0 || rootLayer.height <= 0) return null
        val rootLocation = IntArray(2).also(rootLayer::getLocationOnScreen)
        return RectF(
            origin.left - rootLocation[0],
            origin.top - rootLocation[1],
            origin.right - rootLocation[0],
            origin.bottom - rootLocation[1],
        )
    }
}

/**
 * 存储用的枚举顺序（Suck/Genie/Scale）和 Rust 网格常量（Genie=0/Scale=1/Suck=2）不是同一个顺序，
 * 必须显式映射，不能直接传 ordinal。
 */
private fun MainActivity.DesktopHost.dockMinimizeMeshEffect(effect: DesktopDockMinimizeEffect): Int = with(hostActivity) {
    when (effect) {
        DesktopDockMinimizeEffect.Genie -> 0
        DesktopDockMinimizeEffect.Scale -> 1
        DesktopDockMinimizeEffect.Suck -> 2
    }
}

internal fun MainActivity.DesktopHost.minimizeWindow(id: Int) {
    with(hostActivity) {
        if (id in closingWindowIds) return
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        // 置顶随最小化取消；还原后需要重新置顶。
        windowManagementState.pinnedWindows.remove(id)
        if (!minimizedWindowIds.add(id)) return
        if (dockPreviewWindowId == id) hideDockWindowPreview()
        val generation = NiriWindowMotion.cancelWindowMotion(frame)
        frame.dismissActionMenu()
        val animateToDock = customization.dockMinimizeToDock && customization.dockMinimizeAnimationEnabled && !AppMotion.reducedMotion(this)
        val previewSize = dockMinimizedPreviewSize()
        val captureScale = if (animateToDock) null else NiriWindowMotion.minimizePreviewScale(frame, previewSize.width, previewSize.height)
        NiriWindowMotion.captureForMinimize(frame, generation, captureScale) { captured ->
            if (id !in minimizedWindowIds || id in closingWindowIds || frame.parent !== windowLayer ||
                columnViews[id] !== frame || !NiriWindowMotion.isCurrentOperation(frame, generation)) return@captureForMinimize
            embeddedSessions[id]?.setForeground(false, immediate = true)
            aswViews[id]?.setForeground(false)
            remoteHostViews[id]?.setForeground(false)
            browserPanels[id]?.setForeground(false)
            officePanels[id]?.setForeground(false)
            mediaPanels[id]?.setForeground(false)
            applyWorkspaceState(niriManager.snapshot())
            dockMinimizedThumbs[id]?.let { bindDockPreview(id, it) }
            if (!animateToDock) {
                frame.visibility = View.GONE
                refreshFullscreenFront()
                refreshDockMinimizedPreviews(force = true)
                refreshDockLayout()
                return@captureForMinimize
            }
            val profile = DesktopCoreNative.dockMinimizeProfile(
                speedPercent = customization.dockMinimizeAnimationSpeedPercent,
                frameWait = customization.dockMinimizeFrameWait,
                shiftHeld = customization.dockMinimizeShiftSlow && dockShiftSlowMinimize,
            )
            val durationMs = ((NiriWindowMotion.DOCK_GENIE_CLOSE_MS * 100L) / (profile and 0xFFFFFFFFL))
                .coerceIn(60L, 900L)
            val frameWait = ((profile ushr 32) and 0xFFFFFFFFL).toInt()
            val start = Runnable {
                if (id !in minimizedWindowIds || id in closingWindowIds || frame.parent !== windowLayer ||
                    columnViews[id] !== frame || !NiriWindowMotion.isCurrentOperation(frame, generation)) return@Runnable
                NiriWindowMotion.minimizeToDock(
                    view = frame,
                    dockAnchor = dockTransitionAnchor(id),
                    root = rootLayer,
                    durationMs = durationMs,
                    effect = dockMinimizeMeshEffect(customization.dockMinimizeEffect),
                    anchorOffsetPx = dp(customization.dockMinimizeIconOffsetDp),
                    capturedFrame = captured,
                    captureAlreadyAttempted = true,
                ) {
                    if (id !in minimizedWindowIds || frame.parent !== windowLayer) return@minimizeToDock
                    frame.visibility = View.GONE
                    refreshFullscreenFront()
                    refreshDockMinimizedPreviews(force = true)
                    refreshDockLayout()
                }
            }
            var remainingFrames = frameWait
            val waiter = object : Runnable {
                override fun run() {
                    if (remainingFrames-- > 0) {
                        rootLayer.postOnAnimation(this)
                    } else {
                        start.run()
                    }
                }
            }
            rootLayer.postOnAnimation(waiter)
        }
    }
}

internal fun MainActivity.DesktopHost.toggleFullscreenWindow(id: Int) {
    with(windowManagementState) {
        with(hostActivity) {
            val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
            frame.dismissActionMenu()
            focusColumn(id)
            val entering = !frame.fullscreen
            val from = frame.currentBounds()
            val originalOrigin = IntArray(2).also(windowLayer::getLocationInWindow)
            val previousFullscreenFront = fullscreenFront
            val restore = if (entering) {
                fullscreenRestoreBounds[id] = Rect(from)
                null
            } else {
                fullscreenRestoreBounds.remove(id) ?: defaultLandscapeWindowBounds(0)
            }
            val transition = ++fullscreenTransitionSequence
            fullscreenTransitions[id] = transition
            val previousExpansion = NiriWindowMotion.fullscreenAmount(frame)
            frame.setFullscreenState(entering)
            // Tiled focus can leave child order unchanged. Raise the expanding frame
            // before its first animation frame, even while the tiles still fit side by side.
            applyWindowStacking(niriManager.snapshot())
            refreshFullscreenFront()

            fun startTransition() {
                if (fullscreenTransitions[id] != transition) return
                if (frame.parent !== windowLayer || columnViews[id] !== frame || frame.fullscreen != entering ||
                    id in minimizedWindowIds || id in closingWindowIds) {
                    fullscreenTransitions.remove(id)
                    return
                }
                val origin = IntArray(2).also(windowLayer::getLocationInWindow)
                val window = if (entering) null else layoutWorkspace(niriManager.snapshot()).windows.firstOrNull { it.windowId == id }
                val tiled = window?.floating == false
                val target = when {
                    entering -> Rect(0, 0, windowLayer.width, windowLayer.height)
                    tiled -> Rect(requireNotNull(window).bounds)
                    else -> frame.constrainedWindowBounds(requireNotNull(restore))
                }
                NiriWindowMotion.animateBounds(
                    frame, from, target,
                    sourceOffsetX = originalOrigin[0] - origin[0],
                    sourceOffsetY = originalOrigin[1] - origin[1],
                    fullscreenFrom = previousExpansion,
                    onFinished = {
                        if (fullscreenTransitions[id] == transition) {
                            fullscreenTransitions.remove(id)
                            if (columnViews[id] === frame && id !in minimizedWindowIds && id !in closingWindowIds) {
                                if (frame.fullscreen) refitFullscreenWindows() else applyWindowManagementMode(animated = false)
                            }
                        }
                    },
                ) { bounds ->
                    if (tiled) frame.applyRuleBounds(bounds) else frame.applyWindowBounds(bounds, notify = false)
                }
            }

            if (previousFullscreenFront != fullscreenFront && windowLayer.isLayoutRequested) windowLayer.doOnNextLayout { startTransition() }
            else startTransition()
        }
    }
}

internal fun MainActivity.DesktopHost.focusColumn(id: Int, restoreOrigin: RectF? = null) {
    with(hostActivity) {
        if (id in closingWindowIds) return
        val view = columnViews[id] ?: return
        selectWindowSpace(id)
        val restoring = id in minimizedWindowIds
        if (restoring) forgetDockMinimize(id)
        val wasStillVisible = restoring && view.visibility == View.VISIBLE
        if (!restoring && niriManager.isFocused(id)) {
            if (windowManagementState.pointer.unraised == id) {
                windowManagementState.pointer.unraised = null
                applyWindowStacking(niriManager.snapshot())
            }
            var previousElevation = Float.NEGATIVE_INFINITY
            for (index in 0 until windowLayer.childCount) {
                val child = windowLayer.getChildAt(index)
                val childId = child.tag as? Int ?: continue
                if (columnViews[childId] !== child || child.visibility != View.VISIBLE ||
                    childId in minimizedWindowIds || childId in closingWindowIds) continue
                if (child.elevation < previousElevation) {
                    applyWindowStacking(niriManager.snapshot())
                    break
                }
                previousElevation = child.elevation
            }
            updateDockAutoVisibility(knownVisibleWindow = view.visibility == View.VISIBLE)
            return
        }
        val restoreRect = if (restoring && !wasStillVisible) {
            restoreOrigin ?: dockTransitionAnchor(id)?.let { anchor ->
                NiriWindowMotion.anchorRect(anchor, rootLayer)?.apply {
                    offset(dp(customization.dockMinimizeIconOffsetDp).toFloat(), 0f)
                }
            }
        } else {
            null
        }
        val restoreGeneration = if (restoring) NiriWindowMotion.cancelWindowMotion(view) else null
        if (restoring) {
            if (!wasStillVisible) view.alpha = 0f
            view.visibility = View.VISIBLE
            minimizedWindowIds.remove(id)
            refreshDockApps()
            layoutWorkspace(niriManager.snapshot())
        }
        val previous = niriManager.focusedId
        val focused = niriManager.focusWindow(id)
        val focusOnly = !restoring && updateStableFocus(focused, previous)
        if (!focusOnly) {
            // Restore owns the transition. Lay the other tiles out at their final
            // positions before they can intercept input intended for the returning app.
            applyWorkspaceState(focused, animateLayout = !restoring || id !in embeddedSessions)
        }
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            android.util.Log.i("AndroiddesktopFocus", "request=$id selected=" + niriManager.focusedId +
                " focusOnly=$focusOnly time=" + android.os.SystemClock.uptimeMillis())
        }
        if (restoring && !wasStillVisible) {
            AppMotion.cancel(view)
            view.alpha = 0f
            rootLayer.postOnAnimation {
                if (view.parent === windowLayer && columnViews[id] === view &&
                    id !in minimizedWindowIds && id !in closingWindowIds &&
                    NiriWindowMotion.isCurrentOperation(view, requireNotNull(restoreGeneration))) {
                    NiriWindowMotion.restoreFromDock(
                        view = view,
                        sourceRect = restoreRect,
                        root = rootLayer,
                        style = customization.windowRestoreAnimation,
                        interactive = id in embeddedSessions,
                    )
                }
            }
        }
    }
}

// For unchanged external windows, only overlapping freeform frames need restacking.
private fun MainActivity.DesktopHost.updateStableFocus(state: NiriWorkspaceState, previous: Int): Boolean {
    val focus = state.focusedWindow ?: return false
    val management = windowManagementState
    val floating = focus.floating
    if (!workspaceStarted || previous !in embeddedSessions ||
        (!floating && state.visibleTiledCount != state.windows.size) ||
        management.pendingWorkspaceLayout != null || management.fullscreenTransitions.isNotEmpty() ||
        management.spaces.tabs.isNotEmpty() || management.pointer.unraised != null ||
        minimizedWindowIds.isNotEmpty() || closingWindowIds.isNotEmpty() ||
        state.viewportWidth != windowLayer.width || state.viewportHeight != windowLayer.height ||
        (!floating && (state.gap <= 0 || state.scrollX != 0))
    ) return false
    for (tile in state.windows) {
        val frame = columnViews[tile.windowId] as? BorderlessDesktopWindow ?: return false
        if (tile.windowId !in embeddedSessions || tile.floating != floating || tile.maximizedToEdges ||
            frame.fullscreen || frame.visibility != View.VISIBLE || frame.currentBounds() != tile.bounds ||
            tile.bounds.left < 0 || tile.bounds.right > state.viewportWidth ||
            tile.bounds.top < 0 || tile.bounds.bottom > state.viewportHeight
        ) return false
    }
    if (floating) applyWindowStacking(state)
    else management.spaces.activeRows[management.spaces.current to focus.columnId] = focus.windowId
    syncFocusRing(state)
    if (dockPreviewWindowId == focus.windowId) hideDockWindowPreview()
    // The native budget is independent of focus. All tile bounds and visibility
    // were checked above, so only the previous and next policies can change.
    val thawing = windowFreezeController.isFrozen(focus.windowId)
    windowFreezeController.onFocusChanged(focus.windowId, focused = true)
    scheduleWindowFreezeCheck()
    if (thawing) applyWorkspaceResources(state)
    for (id in intArrayOf(previous, focus.windowId)) {
        val frame = columnViews[id] as BorderlessDesktopWindow
        val selected = id == focus.windowId
        if (!thawing) embeddedSessions[id]?.updateTiledFocus(selected)
        NiriWindowMotion.focusColumn(frame, selected, false)
    }
    refreshDockFocus(previous, focus.windowId)
    return true
}

internal fun MainActivity.DesktopHost.removeColumn(id: Int) {
    with(hostActivity) {
        officePanels[id]?.let { panel -> panel.confirmClose { closeColumnConfirmed(id) }; return }
        mediaPanels[id]?.let { panel -> if(panel.hasUnsavedChanges) { panel.confirmClose { closeColumnConfirmed(id) }; return } }
        closeColumnConfirmed(id)
    }
}

internal fun MainActivity.DesktopHost.closeColumnConfirmed(id: Int) {
    with(hostActivity) {
        if (!closingWindowIds.add(id)) return
        forgetDockMinimize(id)
        dockState.gallery?.removed(id)
        desktopDialogKeyCallbacks.remove(id)
        desktopDialogDismissRequestedCallbacks.remove(id)?.invoke()
        val frame = columnViews[id] as? BorderlessDesktopWindow
        if (frame == null) {
            removeColumnImmediate(id)
            return
        }
        frame.dismissActionMenu()
        applyWorkspaceState(niriManager.snapshot())
        NiriWindowMotion.closeWindow(frame, customization.windowCloseAnimation) {
            removeColumnImmediate(id)
        }
    }
}

internal fun MainActivity.DesktopHost.removeColumnImmediate(id: Int) {
    with(windowManagementState) {
        with(hostActivity) {
            mobileHostedWasFullscreen.remove(id)
            mobileHostedRestoreBounds.remove(id)
            desktopFileDropController.releaseWindow(id)
            // 需求 01：先解绑静态冻结覆盖，再让控制器回收位图，避免窗口关掉后仍绘制已回收位图。
            (columnViews[id] as? BorderlessDesktopWindow)?.clearFreezeOverlay()
            windowFreezeController.forget(id)
            if (wirelessGuideWindowId == id) {
                wirelessGuidePanel?.dispose()
                wirelessGuidePanel = null
                wirelessGuideWindowId = null
                onboardingOverlay.resumeAfterCoreSetup()
            }
                    archivePanels.remove(id)?.dispose()
                    fileManagerPanels.remove(id)?.dispose()
            settingsPanels.remove(id)
            browserPanels.remove(id)?.dispose()
            officePanels.remove(id)?.dispose()
            officeSourceKeys.remove(id)
            mediaPanels.remove(id)?.dispose()
            marketPanels.remove(id)?.dispose()
            terminalPanels.remove(id)
            agentPanels.remove(id)?.dispose()
            idePanels.remove(id)?.dispose()
            webAppPanels.remove(id)?.dispose()
            aswViews.remove(id)
            aswSessions.remove(id)?.close()
            pendingAswSessions.remove(id)?.close()
            remoteHostViews.remove(id)
            pendingRemoteWindows.remove(id)
            pendingWebAppEntries.remove(id)
            pendingMediaSources.remove(id)
            pendingOfficeSources.remove(id)
            pendingOfficeCreates.remove(id)
            pendingBrowserTabs.remove(id)
            embeddedSessions.remove(id)?.releaseSession()

            val removedView = columnViews.remove(id) as? BorderlessDesktopWindow
            removedView?.let { NiriWindowMotion.discardSnapshot(it) }
            removedView?.dismissActionMenu()
            if (removedView != null) {
                windowLayer.removeView(removedView)
            } else {
                windowLayer.findViewWithTag<View>(id)?.let { windowLayer.removeView(it) }
            }
            windowManagementState.spaces.remove(id)
            windowApps.remove(id)
            desktopWindows.remove(id)
            minimizedWindowIds.remove(id)
            closingWindowIds.remove(id)
            fullscreenRestoreBounds.remove(id)
            fullscreenTransitions.remove(id)
            windowManagementState.pinnedWindows.remove(id)
            filePickerDialogs.remove(id)
            desktopDialogDismissCallbacks.remove(id)?.invoke()
            refreshDockApps()
            applyWorkspaceState(niriManager.removeWindow(id))
            mobileThumbCache.remove(id)
            updateConsole(niriManager.describe())
        }
    }
}

internal fun MainActivity.DesktopHost.applyWorkspaceState(
    state: NiriWorkspaceState,
    openingWindowId: Int? = null,
    animateLayout: Boolean = true,
) {
    tileDrag.beforeLayout()
    with(windowManagementState) {
        with(hostActivity) {
            if (!isWindowLayerInitialized) return
            if (windowLayer.width <= 0 || windowLayer.height <= 0) {
                pendingWorkspaceOpeningWindowId = openingWindowId ?: pendingWorkspaceOpeningWindowId
                if (pendingWorkspaceLayout == null) {
                    val pending = object : Runnable {
                        override fun run() {
                            if (pendingWorkspaceLayout !== this) return
                            pendingWorkspaceLayout = null
                            if (isFinishing || isDestroyed) return
                            val pendingOpeningId = pendingWorkspaceOpeningWindowId
                            pendingWorkspaceOpeningWindowId = null
                            applyWorkspaceState(niriManager.snapshot(), pendingOpeningId)
                        }
                    }
                    pendingWorkspaceLayout = pending
                    windowLayer.post(pending)
                }
                return
            }
            pendingWorkspaceLayout?.let { pending ->
                windowLayer.removeCallbacks(pending)
                pendingWorkspaceLayout = null
                pendingWorkspaceOpeningWindowId = null
            }
            val laidOut = layoutWorkspace(state)
            syncFocusRing(laidOut)
            syncWindowFreezeFocus(laidOut)
            applyWorkspaceResources(laidOut)
            laidOut.windows.forEach { window ->
                val visible = workspaceStarted && columnViews[window.windowId]?.visibility == View.VISIBLE && window.windowId !in minimizedWindowIds && window.windowId !in closingWindowIds
                val unfrozen = !windowFreezeController.isFrozen(window.windowId)
                browserPanels[window.windowId]?.setForeground(visible && unfrozen && window.focused)
                officePanels[window.windowId]?.setForeground(visible && unfrozen && window.focused)
                mediaPanels[window.windowId]?.setForeground(visible && unfrozen && window.focused)
                if (window.windowId in closingWindowIds) return@forEach
                val view = columnViews[window.windowId] ?: return@forEach
                if (view.visibility == View.VISIBLE) {
                    NiriWindowMotion.focusColumn(
                        view,
                        window.focused,
                        window.app.packageName.startsWith(internalDialogPackagePrefix),
                    )
                    (view as? BorderlessDesktopWindow)?.enforceVisualPolicy()
                }
            }
            applyWindowLayout(laidOut, animated = workspaceStarted && animateLayout, immediateWindowId = openingWindowId)
            // 从最小化恢复的全屏窗口不参与普通布局，需按当前工作区重新贴合（尺寸相同则跳过）。
            refitFullscreenWindows()
            refreshFullscreenFront()
            refreshDockApps()
        }
    }
}

internal fun MainActivity.DesktopHost.syncFocusRing(state: NiriWorkspaceState) {
    val focused = state.focusedWindow
    val frame = if (customization.displayMode == DesktopDisplayMode.Desktop && focused != null &&
        !focused.maximizedToEdges && !focused.app.packageName.startsWith(internalDialogPackagePrefix) &&
        focused.windowId !in minimizedWindowIds && focused.windowId !in closingWindowIds
    ) columnViews[focused.windowId] as? BorderlessDesktopWindow else null
    (windowLayer as? NiriWindowLayer)?.bind(frame, customization.focusRing)
}

internal fun MainActivity.DesktopHost.applyWorkspaceResources(state: NiriWorkspaceState) {
    with(windowManagementState) {
        with(hostActivity) {
            if (!isWindowLayerInitialized || windowLayer.width <= 0 || windowLayer.height <= 0) return
            val viewport = Rect(0, 0, windowLayer.width, windowLayer.height)
            val windows = state.windows.map { window ->
                val id = window.windowId
                val frame = columnViews[id] as? BorderlessDesktopWindow
                val recording = DesktopCapturePanel.isRecording(id)
                val inWorkspace = workspaceStarted && frame?.visibility == View.VISIBLE &&
                    id !in minimizedWindowIds && id !in closingWindowIds
                val visible = inWorkspace && (recording || frame?.fullscreen == true ||
                    id in fullscreenTransitions || Rect.intersects(viewport, window.bounds))
                WindowResourceCoordinator.Window(
                    id, visible, workspaceResources.controls(id) && !windowFreezeController.isFrozen(id), recording,
                )
            }
            val refreshFps = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay)
                ?.refreshRate?.roundToInt() ?: 60
            workspaceResources.apply(windows, state.focusedWindowId, refreshFps, customization)
        }
    }
}

private fun MainActivity.DesktopHost.scheduleWorkspaceResourceRefresh() {
    with(hostActivity) {
        if (!workspaceStarted || !isRootLayerInitialized) return
        rootLayer.removeCallbacks(refreshWorkspaceResources)
        rootLayer.post(refreshWorkspaceResources)
    }
}

internal fun MainActivity.DesktopHost.applyWindowManagementMode(animated: Boolean = false, immediateWindowId: Int? = null) {
    with(hostActivity) {
        if (!isWindowLayerInitialized) return
        if (windowLayer.width <= 0 || windowLayer.height <= 0) {
            applyWorkspaceState(niriManager.snapshot(), immediateWindowId)
            return
        }
        val laidOut = layoutWorkspace(niriManager.snapshot())
        applyWorkspaceResources(laidOut)
        applyWindowLayout(laidOut, animated, immediateWindowId)
    }
}

private fun MainActivity.DesktopHost.layoutWorkspace(state: NiriWorkspaceState): NiriWorkspaceState {
    with(hostActivity) {
        syncSpaces(state)
        val visibleIds = state.windows
            .filter { window ->
                window.windowId !in minimizedWindowIds &&
                    window.windowId !in closingWindowIds &&
                    columnViews[window.windowId]?.visibility == View.VISIBLE
            }
            .map { it.windowId }
            .toIntArray()
        return niriManager.layout(visibleIds, windowLayer.width, windowLayer.height)
    }
}

private fun MainActivity.DesktopHost.applyWindowLayout(
    state: NiriWorkspaceState,
    animated: Boolean,
    immediateWindowId: Int? = null,
) {
    with(windowManagementState) {
        with(hostActivity) {
            val visible = state.windows.filter { window ->
                window.windowId !in minimizedWindowIds &&
                    window.windowId !in closingWindowIds &&
                    columnViews[window.windowId]?.visibility == View.VISIBLE
            }
            if (visible.isEmpty()) return
            // Hiding the top bar changes the workspace height. Do not resize every
            // covered virtual display twice on a round trip through fullscreen.
            val front = columnViews[state.focusedWindowId] as? BorderlessDesktopWindow
            if (front?.fullscreen == true && front.visibility == View.VISIBLE &&
                state.focusedWindowId !in minimizedWindowIds && state.focusedWindowId !in closingWindowIds &&
                visible.none { it.app.packageName.startsWith(internalDialogPackagePrefix) }
            ) {
                applyWindowStacking(state)
                return
            }
            val tabBounds = showTabIndicators(state)
            val tiled = visible.filterNot { it.floating }
            val floating = visible.filter { it.floating }
            tiled.forEach { tile ->
                val window = tabBounds[tile.windowId]?.let { tile.copy(bounds = it) } ?: tile
                val frame = columnViews[window.windowId] as? BorderlessDesktopWindow ?: return@forEach
                frame.setFreeformEnabled(false)
                if (frame.fullscreen || window.windowId in fullscreenTransitions) return@forEach
                val from = frame.currentBounds()
                if (immediateWindowId != null && window.windowId != immediateWindowId &&
                    (from.width() != window.bounds.width() || from.height() != window.bounds.height())
                ) {
                    embeddedSessions[window.windowId]?.deferGridResize()
                }
                if (animated && frame.isLaidOut && window.windowId != immediateWindowId && !AppMotion.reducedMotion(this)) {
                    NiriWindowMotion.animateBounds(frame, from, window.bounds) { bounds ->
                        frame.applyRuleBounds(bounds)
                    }
                } else {
                    if (!NiriWindowMotion.retargetOpeningBounds(frame, window.bounds, frame::applyRuleBounds)) {
                        NiriWindowMotion.cancelBounds(frame)
                        frame.applyRuleBounds(window.bounds)
                    }
                }
            }
            floating.forEach { window ->
                val frame = columnViews[window.windowId] as? BorderlessDesktopWindow ?: return@forEach
                frame.setFreeformEnabled(true)
                if (!frame.fullscreen && window.windowId !in fullscreenTransitions) {
                    if (!NiriWindowMotion.retargetOpeningBounds(frame, window.bounds) { frame.applyWindowBounds(it, notify = false) }) {
                        NiriWindowMotion.cancelBounds(frame)
                        if (frame.currentBounds().width() == window.bounds.width() &&
                            frame.currentBounds().height() == window.bounds.height()
                        ) {
                            frame.applyWindowPosition(window.bounds.left, window.bounds.top, notify = false)
                        } else {
                            frame.applyWindowBounds(window.bounds, notify = false)
                        }
                    }
                }
            }
            applyWindowStacking(state)
        }
    }
}

private fun MainActivity.DesktopHost.applyWindowStacking(state: NiriWorkspaceState) {
    val pointer = windowManagementState.pointer
    if (state.focusedWindowId == pointer.unraised) return
    pointer.unraised = null
    with(hostActivity) {
        val visible = state.windows.filter {
            it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds &&
                columnViews[it.windowId]?.visibility == View.VISIBLE
        }
        // 置顶只对仍是浮动状态的普通窗口有效：切回平铺、铺满边缘或关闭后自动取消。
        val floatingIds = state.windows
            .filter { it.floating && !it.maximizedToEdges && it.windowId !in closingWindowIds }
            .mapTo(HashSet()) { it.windowId }
        val pins = windowManagementState.pinnedWindows
        if (customization.windowPinEnabled) pins.retainAll(floatingIds) else pins.clear()
        if (!customization.windowAspectRatioEnabled) {
            columnViews.values.forEach { (it as? BorderlessDesktopWindow)?.setLockedAspect(null) }
        }
        val entries = visible.map { window ->
            val frame = columnViews[window.windowId] as? BorderlessDesktopWindow
            WindowStackOrder.Entry(
                id = window.windowId,
                focused = window.focused,
                dialog = window.app.packageName.startsWith(internalDialogPackagePrefix),
                fullscreen = frame?.fullscreen == true,
                pinned = window.windowId in pins,
            )
        }
        val ordered = WindowStackOrder.order(entries).mapNotNull { columnViews[it] }
        val hasFullscreen = ordered.any { it is BorderlessDesktopWindow && it.fullscreen }
        embeddedSessions.forEach { (id, output) ->
            output.setOverlapSurface(hasFullscreen && id == state.focusedWindowId)
        }
        if (ordered.size < 2) return
        val desiredIndex = HashMap<View, Int>(ordered.size)
        ordered.forEachIndexed { index, view -> desiredIndex[view] = index }
        val current = ArrayList<View>(ordered.size)
        for (index in 0 until windowLayer.childCount) {
            val child = windowLayer.getChildAt(index)
            if (child in desiredIndex) current += child
        }
        val bounds = ordered.associateWith { view ->
            when {
                view !is BorderlessDesktopWindow -> Rect(view.left, view.top, view.right, view.bottom)
                view.fullscreen -> Rect(0, 0, windowLayer.width, windowLayer.height)
                else -> view.currentBounds()
            }
        }
        // Non-overlapping tiled windows have no visible stacking order. Moving them
        // to the front only causes four relayouts on every focus change.
        val inversionVisible = current.indices.any { earlier ->
            val a = current[earlier]
            val aOrder = desiredIndex.getValue(a)
            (earlier + 1 until current.size).any { later ->
                val b = current[later]
                desiredIndex.getValue(b) < aOrder &&
                    Rect.intersects(bounds.getValue(a), bounds.getValue(b))
            }
        }
        if (inversionVisible) {
            // The longest already ordered prefix can stay where it is.
            var prefix = 0
            for (view in current) {
                if (view === ordered[prefix]) prefix++
            }
            for (index in prefix until ordered.size) ordered[index].bringToFront()
        }
    }
}

/** 需求 01：把 Niri 的焦点结果同步给冻结控制器（失焦窗口进入 Idle 计时）。 */
internal fun MainActivity.DesktopHost.syncWindowFreezeFocus(state: NiriWorkspaceState) {
    with(hostActivity) {
        val focusedId = state.focusedWindowId
        // Start checking older tiles when the grid reaches a second row.
        // Only a later load check can turn a display off.
        val crowded = workspaceStarted && state.visibleTiledCount >= 9 && state.windows.count {
            !it.floating && it.windowId in embeddedSessions && it.windowId !in minimizedWindowIds &&
                it.windowId !in closingWindowIds && columnViews[it.windowId]?.visibility == View.VISIBLE
        } >= 9
        val groupDelay = (customization.unfocusedWindowDelaySeconds * 1000L).coerceAtLeast(15_000L)
        state.windows.forEach { window ->
            val id = window.windowId
            val visible = workspaceStarted && columnViews[id]?.visibility == View.VISIBLE && id !in minimizedWindowIds && id !in closingWindowIds
            val early = crowded && !window.floating && id in embeddedSessions
            val delay = if (early) groupDelay else WindowFreezeController.DEFAULT_IDLE_TIMEOUT_MS
            windowFreezeController.onVisibilityChanged(id, visible, delay)
            windowFreezeController.onFocusChanged(id, focused = visible && id == focusedId)
        }
        scheduleWindowFreezeCheck()
    }
}

internal fun MainActivity.DesktopHost.scheduleWindowFreezeCheck() {
    with(hostActivity) {
        if (!isRootLayerInitialized) return
        rootLayer.removeCallbacks(windowFreezeCheck)
        if (!workspaceStarted) return
        windowFreezeController.nextIdleCheckDelayMs()?.let { delay ->
            rootLayer.postDelayed(windowFreezeCheck, delay)
        }
    }
}

/**
 * 需求 01：录制目标变化时解除其既有冻结覆盖，保证录到的是实时画面；
 * 先按「瞬时聚焦」解冻，再把真实焦点还给原窗口，避免打乱冻结计时。
 */
internal fun MainActivity.DesktopHost.onRecordingWindowChanged(windowId: Int?) {
    with(hostActivity) {
        applyWorkspaceResources(niriManager.snapshot())
        if (!windowFreezeControllerDelegate.isInitialized()) return
        if (windowId == null) {
            syncWindowFreezeFocus(niriManager.snapshot())
            return
        }
        embeddedSessions[windowId]?.resumeIdleOutput()
        if (!windowFreezeController.isFrozen(windowId)) return
        val actualFocused = niriManager.snapshot().focusedWindowId
        windowFreezeController.onFocusChanged(windowId, focused = true)
        if (actualFocused >= 0 && actualFocused != windowId) {
            // 真实焦点在别的窗口：把它当作刚聚焦，顺带把录制窗口转回 Idle 重新计时。
            windowFreezeController.onFocusChanged(actualFocused, focused = true)
        } else if (actualFocused < 0) {
            // 桌面本身聚焦：录制窗口仍是失焦态，立即恢复 Idle 计时。
            windowFreezeController.onFocusChanged(windowId, focused = false)
        }
        scheduleWindowFreezeCheck()
    }
}

/**
 * 需求 01：冻结宿主。截帧复用 NiriWindowMotion 的实时截图能力（内部走 PixelCopy/
 * EmbeddedAppSurfaceView.capturePreviewPixels），把最后一帧盖到窗口内容层上，并让内嵌
 * Surface 停止刷新；解冻时移除盖层、恢复前台上屏。
 */
internal fun MainActivity.DesktopHost.buildWindowFreezeTarget(): WindowFreezeController.FreezeTarget = with(hostActivity) {
    object : WindowFreezeController.FreezeTarget {
            override fun nextCaptureDelayMs(windowId: Int) =
                embeddedSessions[windowId]?.idleRetryDelayMs ?: WindowFreezeController.CAPTURE_RETRY_DELAY_MS

            override fun canCheckEarly(windowId: Int) =
                (columnViews[windowId] as? BorderlessDesktopWindow)?.fullscreen == false &&
                    embeddedSessions[windowId]?.canCheckEarly() == true

            override fun captureFrozenFrame(windowId: Int, callback: (android.graphics.Bitmap?) -> Unit) {
                // 已最小化/关闭的窗口不截帧：它们没有可见内容，冻结无意义。
                if (!workspaceStarted || windowId in minimizedWindowIds || windowId in closingWindowIds) {
                    callback(null)
                    return
                }
                // 需求 01：录制中的窗口必须保持实时，不进入冻结（下一 tick 再尝试，录完自然恢复）。
                if (DesktopCapturePanel.isRecording(windowId)) {
                    callback(null)
                    return
                }
                val window = columnViews[windowId]
                // 静态帧绘制在内容层；只截取该层，避免把标题栏再次缩放进内容区域。
                val view = (window as? BorderlessDesktopWindow)?.getChildAt(0) ?: window
                if (view == null || view.width <= 0 || view.height <= 0) {
                    callback(null)
                    return
                }
                NiriWindowMotion.captureIdleFreezeFrame(view) { frame ->
                    if (!workspaceStarted || DesktopCapturePanel.isRecording(windowId) ||
                        windowId in minimizedWindowIds || windowId in closingWindowIds) {
                        frame?.recycle()
                        callback(null)
                    } else callback(frame)
                }
            }

            override fun applyFrozenFrame(windowId: Int, frame: android.graphics.Bitmap) {
                val win = columnViews[windowId] as? BorderlessDesktopWindow ?: return
                // SurfaceView 会「挖洞」把内容画在窗口层之上，仅靠 ImageView 盖不住它；
                // 冻结时先把内嵌 Surface 隐藏，再由静态帧顶替，视觉上是一张定格的窗口画面。
                embeddedSessions[windowId]?.visibility = View.INVISIBLE
                // 需求 01：面板宿主（WebView / TextureView）也一并隐藏，避免冻结帧下透出仍在刷新的内容。
                browserPanels[windowId]?.visibility = View.INVISIBLE
                officePanels[windowId]?.visibility = View.INVISIBLE
                mediaPanels[windowId]?.visibility = View.INVISIBLE
                win.showFreezeOverlay(frame)
                embeddedSessions[windowId]?.setFrozen(true)
                aswViews[windowId]?.setFrozen(true)
                remoteHostViews[windowId]?.setFrozen(true)
                browserPanels[windowId]?.setForeground(false)
                officePanels[windowId]?.setForeground(false)
                mediaPanels[windowId]?.setForeground(false)
                scheduleWorkspaceResourceRefresh()
            }

            override fun clearFrozenFrame(windowId: Int, frame: android.graphics.Bitmap) {
                val win = columnViews[windowId] as? BorderlessDesktopWindow
                val embedded = embeddedSessions[windowId]
                browserPanels[windowId]?.visibility = View.VISIBLE
                officePanels[windowId]?.visibility = View.VISIBLE
                mediaPanels[windowId]?.visibility = View.VISIBLE
                val focused = workspaceStarted && windowId !in minimizedWindowIds &&
                    windowId !in closingWindowIds && niriManager.snapshot().focusedWindowId == windowId
                browserPanels[windowId]?.setForeground(focused)
                officePanels[windowId]?.setForeground(focused)
                mediaPanels[windowId]?.setForeground(focused)
                aswViews[windowId]?.setFrozen(false)
                remoteHostViews[windowId]?.setFrozen(false)
                val clearOverlay = {
                    if (columnViews[windowId] === win &&
                        (!windowFreezeController.isFrozen(windowId) || windowFreezeController.frozenBitmap(windowId) === frame)) {
                        win?.clearFreezeOverlay()
                    }
                    frame.recycle()
                }
                if (embedded != null && win != null) {
                    if (focused) embedded.updateTiledFocus(true)
                    embedded.visibility = View.VISIBLE
                    embedded.setFrozen(false, clearOverlay)
                } else clearOverlay()
                scheduleWorkspaceResourceRefresh()
            }
        }
}

internal fun MainActivity.DesktopHost.isTextNavigationShortcut(action: DesktopShortcutAction, event: KeyEvent): Boolean {
    with(hostActivity) {
        val focusedView = currentFocus
        return (action == DesktopShortcutAction.MovePrevious || action == DesktopShortcutAction.MoveNext) &&
            event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed &&
            event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT) &&
            (focusedView?.onCheckIsTextEditor() == true || focusedView is EmbeddedAppSurfaceView)
    }
}

internal fun MainActivity.DesktopHost.isRepeatableDesktopAction(action: DesktopShortcutAction): Boolean = with(hostActivity) {
    when (action) {
        DesktopShortcutAction.FocusPrevious, DesktopShortcutAction.FocusNext,
        DesktopShortcutAction.FocusUp, DesktopShortcutAction.FocusDown,
        DesktopShortcutAction.FocusWindowOrWorkspaceUp, DesktopShortcutAction.FocusWindowOrWorkspaceDown,
        DesktopShortcutAction.SwapWindowLeft, DesktopShortcutAction.SwapWindowRight,
        DesktopShortcutAction.SwapLeftStay, DesktopShortcutAction.SwapRightStay,
        DesktopShortcutAction.MovePrevious, DesktopShortcutAction.MoveNext,
        DesktopShortcutAction.GrowWidth, DesktopShortcutAction.ShrinkWidth,
        DesktopShortcutAction.GrowHeight, DesktopShortcutAction.ShrinkHeight,
        DesktopShortcutAction.MoveUp, DesktopShortcutAction.MoveDown -> true
        else -> false
    }
}

internal fun MainActivity.DesktopHost.buildWindowActionItems(windowId: Int): List<KotlinDesignActionMenu.Item> {
    with(hostActivity) {
        if (windowId in minimizedWindowIds || windowId in closingWindowIds) return emptyList()

        val window = niriManager.snapshot().windows.firstOrNull { it.windowId == windowId }
        val moveActionsEnabled = window != null &&
            (columnViews[windowId] as? BorderlessDesktopWindow)?.fullscreen != true
        val tiledActionsEnabled = moveActionsEnabled && window?.floating == false
        val frame = columnViews[windowId] as? BorderlessDesktopWindow
        // 置顶与内容比例只对普通浮动窗口开放；内部对话框保持原有模态层级。
        val windowOpsEnabled = window != null && frame?.canFitMedia == true && window.floating && !window.maximizedToEdges &&
            !window.app.packageName.startsWith(internalDialogPackagePrefix)
        val pinned = windowId in windowManagementState.pinnedWindows
        val aspectLocked = frame?.lockedAspect != null

        fun actionItem(
            action: DesktopShortcutAction,
            tiledOnly: Boolean = false,
        ): KotlinDesignActionMenu.Item =
            KotlinDesignActionMenu.Item(
                id = 10_000 + action.ordinal,
                label = getString(action.titleRes),
                iconRes = R.drawable.ic_workspace_24,
                enabled = tiledActionsEnabled || !tiledOnly,
                shortcut = shortcutLabel(action),
                onInvoke = { executeDesktopAction(action, windowId) },
            )

        val focusItems = listOf(
            columnMenu(windowId, ColumnRequest.Focus),
            columnMenu(windowId, ColumnRequest.Row),
            actionItem(DesktopShortcutAction.FocusFirst, tiledOnly = true),
            actionItem(DesktopShortcutAction.FocusLast, tiledOnly = true),
            actionItem(DesktopShortcutAction.CenterColumn, tiledOnly = true),
            actionItem(DesktopShortcutAction.CenterVisible, tiledOnly = true),
            actionItem(DesktopShortcutAction.FocusPrevious),
            actionItem(DesktopShortcutAction.FocusNext),
            actionItem(DesktopShortcutAction.FocusUp),
            actionItem(DesktopShortcutAction.FocusDown),
            actionItem(DesktopShortcutAction.FocusWindowOrWorkspaceUp),
            actionItem(DesktopShortcutAction.FocusWindowOrWorkspaceDown),
            actionItem(DesktopShortcutAction.SwitchFloatingTilingFocus),
        )
        val left = tiledActionsEnabled && swapNeighbor(windowId, false) != null
        val right = tiledActionsEnabled && swapNeighbor(windowId, true) != null
        val moveItems = listOf(
            actionItem(DesktopShortcutAction.SwapWindowLeft).copy(enabled = left),
            actionItem(DesktopShortcutAction.SwapWindowRight).copy(enabled = right),
            actionItem(DesktopShortcutAction.SwapLeftStay).copy(enabled = left),
            actionItem(DesktopShortcutAction.SwapRightStay).copy(enabled = right),
            columnMenu(windowId, ColumnRequest.Move),
            actionItem(DesktopShortcutAction.MoveFirst, tiledOnly = true),
            actionItem(DesktopShortcutAction.MoveLast, tiledOnly = true),
            actionItem(DesktopShortcutAction.ConsumeWindow, tiledOnly = true),
            actionItem(DesktopShortcutAction.ExpelWindow, tiledOnly = true),
            actionItem(DesktopShortcutAction.MovePrevious).copy(enabled = moveActionsEnabled),
            actionItem(DesktopShortcutAction.MoveNext).copy(enabled = moveActionsEnabled),
            actionItem(DesktopShortcutAction.MoveUp, tiledOnly = true),
            actionItem(DesktopShortcutAction.MoveDown, tiledOnly = true),
            KotlinDesignActionMenu.Item(
                id = 20_003,
                label = hostActivity.desktopText("贴左半屏"),
                iconRes = R.drawable.ic_flip_24,
                enabled = moveActionsEnabled && window?.floating == true && customization.windowSnappingEnabled,
                onInvoke = { snapWindowToHalf(windowId, left = true) },
            ),
            KotlinDesignActionMenu.Item(
                id = 20_004,
                label = hostActivity.desktopText("贴右半屏"),
                iconRes = R.drawable.ic_flip_24,
                enabled = moveActionsEnabled && window?.floating == true && customization.windowSnappingEnabled,
                onInvoke = { snapWindowToHalf(windowId, left = false) },
            ),
            actionItem(DesktopShortcutAction.ConsumeLeft, tiledOnly = true),
            actionItem(DesktopShortcutAction.ConsumeRight, tiledOnly = true),
        )
        val widthItems = listOf(
            DesktopShortcutAction.CycleWidth,
            DesktopShortcutAction.CycleWidthBack,
            DesktopShortcutAction.MaximizeColumn,
            DesktopShortcutAction.ExpandColumn,
            DesktopShortcutAction.GrowWidth,
            DesktopShortcutAction.ShrinkWidth,
            DesktopShortcutAction.ColumnThird,
            DesktopShortcutAction.ColumnHalf,
            DesktopShortcutAction.ColumnTwoThirds,
            DesktopShortcutAction.ColumnFull,
        ).map { actionItem(it, tiledOnly = true) }
        val heightItems = listOf(
            DesktopShortcutAction.CycleHeight,
            DesktopShortcutAction.ResetHeight,
            DesktopShortcutAction.GrowHeight,
            DesktopShortcutAction.ShrinkHeight,
            DesktopShortcutAction.HeightThird,
            DesktopShortcutAction.HeightHalf,
            DesktopShortcutAction.HeightTwoThirds,
            DesktopShortcutAction.HeightFull,
        ).map { actionItem(it, tiledOnly = true) }

        val keymap = embeddedSessions[windowId]?.keymapOverlay()
        return listOfNotNull(
            if (window?.floating == true && moveActionsEnabled && windowId in windowApps)
                KotlinDesignActionMenu.Item(30_018, hostActivity.desktopText("恢复默认大小"),
                    groupId = 1, iconRes = R.drawable.ic_refresh_24) { restoreDefaultWindowSize(windowId) }
            else null,
            keymap?.let {
                KotlinDesignActionMenu.Item(
                    id = 30_017,
                    label = hostActivity.desktopText("虚拟按键"),
                    groupId = 1,
                    iconRes = R.drawable.ic_gamepad_24,
                    onInvoke = it::configure,
                )
            },
            KotlinDesignActionMenu.Item(
                id = 30_001,
                label = getString(R.string.window_action_focus_menu),
                groupId = 1,
                iconRes = R.drawable.ic_workspace_24,
                children = focusItems,
            ),
            KotlinDesignActionMenu.Item(
                id = 30_002,
                label = getString(R.string.window_action_move_menu),
                groupId = 2,
                iconRes = R.drawable.ic_flip_24,
                enabled = moveActionsEnabled,
                children = moveItems,
            ),
            KotlinDesignActionMenu.Item(
                id = 30_003,
                label = getString(R.string.window_action_width_menu),
                groupId = 3,
                iconRes = R.drawable.ic_tune_24,
                enabled = tiledActionsEnabled,
                children = widthItems,
            ),
            KotlinDesignActionMenu.Item(
                id = 30_004,
                label = getString(R.string.window_action_height_menu),
                groupId = 4,
                iconRes = R.drawable.ic_sort_24,
                enabled = tiledActionsEnabled,
                children = heightItems,
            ),
            KotlinDesignActionMenu.Item(
                id = 30_005,
                label = hostActivity.desktopText("工作区"),
                groupId = 5,
                iconRes = R.drawable.ic_workspace_24,
                children = listOf(
                    actionItem(DesktopShortcutAction.WorkspaceUp),
                    actionItem(DesktopShortcutAction.WorkspaceDown),
                    actionItem(DesktopShortcutAction.MoveWorkspaceUp),
                    actionItem(DesktopShortcutAction.MoveWorkspaceDown),
                    workspaceMoveMenu(windowId, wholeColumn = false, enabled = moveActionsEnabled),
                    workspaceMoveMenu(windowId, wholeColumn = true, enabled = tiledActionsEnabled),
                    actionItem(DesktopShortcutAction.WorkspacePrevious),
                    actionItem(DesktopShortcutAction.Overview),
                    actionItem(DesktopShortcutAction.ToggleTabs, tiledOnly = true).copy(
                        label = if (window != null && (windowManagementState.spaces.current to window.columnId)
                            in windowManagementState.spaces.tabs) hostActivity.desktopText("切换为纵向平铺") else hostActivity.desktopText("切换为标签列"),
                    ),
                ),
            ),
            actionItem(DesktopShortcutAction.MaximizeEdges).copy(
                groupId = 5,
                label = if (window?.maximizedToEdges == true) hostActivity.desktopText("还原窗口") else hostActivity.desktopText("铺到工作区边缘"),
                enabled = moveActionsEnabled,
                iconRes = R.drawable.ic_fullscreen_24,
            ),
            actionItem(DesktopShortcutAction.ToggleFloating).copy(groupId = 5),
        ) + buildList {
            if (customization.windowPinEnabled) {
                add(
                    KotlinDesignActionMenu.Item(
                        id = 31_001,
                        label = desktopText(if (pinned) "取消置顶" else "置顶显示"),
                        groupId = 6,
                        iconRes = R.drawable.ic_pin_24,
                        enabled = windowOpsEnabled,
                        onInvoke = { toggleWindowPinned(windowId) },
                    ),
                )
            }
            if (customization.windowAspectRatioEnabled) {
                add(
                    KotlinDesignActionMenu.Item(
                        id = 31_002,
                        label = desktopText("窗口比例"),
                        groupId = 6,
                        iconRes = R.drawable.ic_crop_24,
                        enabled = windowOpsEnabled,
                        children = buildList {
                            WINDOW_ASPECT_PRESETS.forEachIndexed { index, (label, ratio) ->
                                add(
                                    KotlinDesignActionMenu.Item(
                                        id = 32_100 + index,
                                        label = label,
                                        groupId = 6,
                                        onInvoke = { applyWindowAspectPreset(windowId, ratio) },
                                    ),
                                )
                            }
                            add(
                                KotlinDesignActionMenu.Item(
                                    id = 32_200,
                                    label = desktopText(if (aspectLocked) "解除比例锁定" else "锁定当前比例"),
                                    groupId = 7,
                                    iconRes = R.drawable.ic_lock_24,
                                    onInvoke = { toggleWindowAspectLock(windowId) },
                                ),
                            )
                        },
                    ),
                )
            }
        }
    }
}

/** 浮动窗口的比例预设，参考 paperfly-stage 的 PC 多窗口比例菜单。 */
private val WINDOW_ASPECT_PRESETS = listOf(
    "9:16" to 9f / 16f,
    "3:4" to 3f / 4f,
    "1:1" to 1f,
    "4:3" to 4f / 3f,
    "16:9" to 16f / 9f,
)

private fun MainActivity.DesktopHost.floatingWindowForAction(windowId: Int): Pair<NiriWindowState, BorderlessDesktopWindow>? {
    with(hostActivity) {
        val frame = columnViews[windowId] as? BorderlessDesktopWindow ?: return null
        if (!frame.canFitMedia || windowId in minimizedWindowIds || windowId in closingWindowIds) return null
        val window = niriManager.snapshot().windows.firstOrNull { it.windowId == windowId } ?: return null
        if (!window.floating || window.maximizedToEdges ||
            window.app.packageName.startsWith(internalDialogPackagePrefix)
        ) return null
        return window to frame
    }
}

/**
 * 置顶显示：只改变绘制层级，不改变键盘焦点；最小化、关闭或退出浮动时自动取消。
 * 思路来自 paperfly-stage v2.3.0 的 DesktopSession.togglePin。
 */
internal fun MainActivity.DesktopHost.toggleWindowPinned(windowId: Int) {
    with(hostActivity) {
        if (!customization.windowPinEnabled) return
        floatingWindowForAction(windowId) ?: return
        val pins = windowManagementState.pinnedWindows
        if (!pins.remove(windowId)) pins.add(windowId)
        // 指针聚焦的未抬升优化会跳过重排，这里显式请求一次层级结算。
        windowManagementState.pointer.unraised = null
        applyWindowStacking(niriManager.snapshot())
    }
}

private fun MainActivity.DesktopHost.floatingGeometry(
    window: NiriWindowState,
    frame: BorderlessDesktopWindow,
    minimum: IntArray = frame.effectiveMinimum(),
): FloatingWindowGeometry.Frame {
    val bounds = frame.currentBounds()
    val parent = frame.parent as? View
    return FloatingWindowGeometry.Frame(
        bounds = FloatingWindowGeometry.Bounds(bounds.left, bounds.top, bounds.width(), bounds.height()),
        chromePx = frame.contentTopInsetPx(),
        parentWidth = parent?.width ?: window.bounds.width().coerceAtLeast(bounds.width()),
        parentHeight = parent?.height ?: window.bounds.height().coerceAtLeast(bounds.height()),
        minWidthPx = minimum[0],
        minHeightPx = minimum[1],
    )
}

/** 按预设比例适配浮动窗口：保留内容区中心与面积，短屏可放宽该窗的最小尺寸。 */
internal fun MainActivity.DesktopHost.applyWindowAspectPreset(windowId: Int, aspect: Float) {
    with(hostActivity) {
        if (!customization.windowAspectRatioEnabled) return
        val (window, frame) = floatingWindowForAction(windowId) ?: return
        // 预设重新按常规下限拟合；放不进工作区时再放宽该窗下限（paperfly applyAspect 先复位下限再 fitAspect）。
        val fitted = FloatingWindowGeometry.presetBounds(
            floatingGeometry(window, frame, frame.defaultMinimum()), aspect,
        )
        frame.relaxMinimumTo(fitted.width, fitted.height)
        if (frame.lockedAspect != null) {
            frame.setLockedAspect(FloatingWindowGeometry.contentAspect(fitted, frame.contentTopInsetPx()))
        }
        frame.applyWindowBounds(Rect(fitted.left, fitted.top, fitted.right, fitted.bottom))
    }
}

/** 锁定/解除当前内容区比例：锁定时拖动边角按比例等比缩放。 */
internal fun MainActivity.DesktopHost.toggleWindowAspectLock(windowId: Int) {
    with(hostActivity) {
        if (!customization.windowAspectRatioEnabled) return
        val (window, frame) = floatingWindowForAction(windowId) ?: return
        if (frame.lockedAspect != null) {
            frame.setLockedAspect(null)
        } else {
            val geometry = floatingGeometry(window, frame)
            frame.setLockedAspect(FloatingWindowGeometry.contentAspect(geometry.bounds, geometry.chromePx))
        }
    }
}

private fun MainActivity.DesktopHost.shortcutLabel(action: DesktopShortcutAction): String = with(hostActivity) {
    (shortcuts[action] ?: shortcutStore.defaultFor(action)).displayLabel(customization.superKeyStyle)
}

internal fun MainActivity.DesktopHost.executeDesktopAction(
    action: DesktopShortcutAction,
    targetWindowId: Int? = null,
): Boolean {
    with(hostActivity) {
        if (action == DesktopShortcutAction.Scratchpad) return toggleScratchpad()
        if (action == DesktopShortcutAction.ShortcutMap) {
            DesktopShortcutMap(this, shortcutStore.load(), customization.superKeyStyle).show()
            return true
        }
        if (action == DesktopShortcutAction.Search) {
            toggleLauncher(true)
            launcherPanel.post {
                launcherSearchInput.requestFocus()
                launcherSearchInput.selectAll()
            }
            return true
        }
        if (action == DesktopShortcutAction.ToggleLauncher) {
            toggleLauncher()
            return true
        }

        val before = niriManager.snapshot()
        val targetId = targetWindowId ?: before.focusedWindowId.takeIf { it >= 0 }
        if (targetId != null && (targetId in minimizedWindowIds || targetId in closingWindowIds)) return false

        when (action) {
            DesktopShortcutAction.ToggleFullscreen -> {
                targetId ?: return false
                toggleFullscreenWindow(targetId)
                return true
            }
            DesktopShortcutAction.MinimizeWindow -> {
                targetId ?: return false
                minimizeWindow(targetId)
                return true
            }
            DesktopShortcutAction.CloseWindow -> {
                targetId ?: return false
                removeColumn(targetId)
                return true
            }
            else -> Unit
        }

        if (targetId != null) {
            val targetWindow = before.windows.firstOrNull { it.windowId == targetId }
            val targetFrame = columnViews[targetId] as? BorderlessDesktopWindow
            if (requiresTiledWindow(action) && (targetWindow?.floating != false || targetFrame?.fullscreen == true)) {
                return false
            }
            if ((action == DesktopShortcutAction.MovePrevious || action == DesktopShortcutAction.MoveNext) &&
                targetFrame?.fullscreen == true
            ) return false
            if (before.focusedWindowId != targetId) niriManager.focusWindow(targetId)
        }
        if (targetId != null) {
            if (action == DesktopShortcutAction.FocusUp && stepTab(targetId, -1)) return true
            if (action == DesktopShortcutAction.FocusDown && stepTab(targetId, 1)) return true
        }
        val next = when (action) {
            DesktopShortcutAction.FocusWindowOrWorkspaceUp -> return focusWindowOrWorkspace(targetId, false)
            DesktopShortcutAction.FocusWindowOrWorkspaceDown -> return focusWindowOrWorkspace(targetId, true)
            DesktopShortcutAction.SwapWindowLeft -> return exchangeWindows(targetId ?: return false, false, true)
            DesktopShortcutAction.SwapWindowRight -> return exchangeWindows(targetId ?: return false, true, true)
            DesktopShortcutAction.SwapLeftStay -> return exchangeWindows(targetId ?: return false, false, false)
            DesktopShortcutAction.SwapRightStay -> return exchangeWindows(targetId ?: return false, true, false)
            DesktopShortcutAction.FocusFirst -> niriManager.focusEdge(false)
            DesktopShortcutAction.FocusLast -> niriManager.focusEdge(true)
            DesktopShortcutAction.MoveFirst -> niriManager.moveToEdge(false)
            DesktopShortcutAction.MoveLast -> niriManager.moveToEdge(true)
            DesktopShortcutAction.CenterColumn -> niriManager.centerColumn()
            DesktopShortcutAction.CenterVisible -> niriManager.centerVisibleColumns()
            DesktopShortcutAction.CycleWidth -> niriManager.cycleWidth(false)
            DesktopShortcutAction.CycleWidthBack -> niriManager.cycleWidth(true)
            DesktopShortcutAction.CycleHeight -> niriManager.cycleHeight()
            DesktopShortcutAction.ResetHeight -> niriManager.resetHeight()
            DesktopShortcutAction.MaximizeColumn -> niriManager.toggleMaximizeColumn()
            DesktopShortcutAction.ExpandColumn -> niriManager.expandColumn()
            DesktopShortcutAction.MaximizeEdges -> {
                targetId ?: return false
                val frame = columnViews[targetId] as? BorderlessDesktopWindow ?: return false
                if (frame.fullscreen) return false
                val window = before.windows.firstOrNull { it.windowId == targetId } ?: return false
                if (window.floating) niriManager.updateBounds(targetId, frame.currentBounds())
                val spaces = windowManagementState.spaces
                niriManager.toggleMaximizeToEdges((spaces.current to window.columnId) in spaces.tabs)
            }
            DesktopShortcutAction.GrowWidth -> niriManager.adjustWidth(10)
            DesktopShortcutAction.ShrinkWidth -> niriManager.adjustWidth(-10)
            DesktopShortcutAction.GrowHeight -> niriManager.adjustHeight(10)
            DesktopShortcutAction.ShrinkHeight -> niriManager.adjustHeight(-10)
            DesktopShortcutAction.ConsumeWindow -> niriManager.consumeWindow()
            DesktopShortcutAction.ExpelWindow -> niriManager.expelWindow()
            DesktopShortcutAction.ConsumeLeft -> niriManager.consume(NiriDirection.Left)
            DesktopShortcutAction.ConsumeRight -> niriManager.consume(NiriDirection.Right)
            DesktopShortcutAction.WorkspaceUp,
            DesktopShortcutAction.WorkspaceDown,
            DesktopShortcutAction.MoveWorkspaceUp,
            DesktopShortcutAction.MoveWorkspaceDown,
            DesktopShortcutAction.WorkspacePrevious,
            DesktopShortcutAction.Overview,
            DesktopShortcutAction.ToggleTabs -> return runWorkspaceAction(action, targetId)
            DesktopShortcutAction.FocusPrevious -> niriManager.focus(NiriDirection.Left)
            DesktopShortcutAction.FocusNext -> niriManager.focus(NiriDirection.Right)
            DesktopShortcutAction.FocusUp -> niriManager.focus(NiriDirection.Up)
            DesktopShortcutAction.FocusDown -> niriManager.focus(NiriDirection.Down)
            DesktopShortcutAction.MovePrevious -> niriManager.move(NiriDirection.Left, dp(50))
            DesktopShortcutAction.MoveNext -> niriManager.move(NiriDirection.Right, dp(50))
            DesktopShortcutAction.MoveUp -> niriManager.move(NiriDirection.Up)
            DesktopShortcutAction.MoveDown -> niriManager.move(NiriDirection.Down)
            DesktopShortcutAction.ColumnThird -> niriManager.setColumnWidth(NiriColumnWidth.Third)
            DesktopShortcutAction.ColumnHalf -> niriManager.setColumnWidth(NiriColumnWidth.Half)
            DesktopShortcutAction.ColumnTwoThirds -> niriManager.setColumnWidth(NiriColumnWidth.TwoThirds)
            DesktopShortcutAction.ColumnFull -> niriManager.setColumnWidth(NiriColumnWidth.Full)
            DesktopShortcutAction.HeightThird -> niriManager.setWindowHeight(NiriWindowHeight.Third)
            DesktopShortcutAction.HeightHalf -> niriManager.setWindowHeight(NiriWindowHeight.Half)
            DesktopShortcutAction.HeightTwoThirds -> niriManager.setWindowHeight(NiriWindowHeight.TwoThirds)
            DesktopShortcutAction.HeightFull -> niriManager.setWindowHeight(NiriWindowHeight.Full)
            DesktopShortcutAction.ToggleFloating -> {
                targetId ?: return false
                val frame = columnViews[targetId] as? BorderlessDesktopWindow ?: return false
                if (!frame.fullscreen && before.windows.firstOrNull { it.windowId == targetId }?.floating == true) {
                    niriManager.updateBounds(targetId, frame.currentBounds())
                }
                niriManager.toggleFloating(targetId)
            }
            DesktopShortcutAction.SwitchFloatingTilingFocus ->
                niriManager.switchFocusBetweenFloatingAndTiling()
            DesktopShortcutAction.Search,
            DesktopShortcutAction.ToggleLauncher,
            DesktopShortcutAction.ToggleFullscreen,
            DesktopShortcutAction.MinimizeWindow,
            DesktopShortcutAction.CloseWindow -> return false
            else -> return runNumberedWorkspace(action, targetId)
        }
        applyWorkspaceState(next)
        return true
    }
}

private fun MainActivity.DesktopHost.requiresTiledWindow(action: DesktopShortcutAction): Boolean = with(hostActivity) {
    when (action) {
        DesktopShortcutAction.FocusFirst,
        DesktopShortcutAction.FocusLast,
        DesktopShortcutAction.SwapWindowLeft,
        DesktopShortcutAction.SwapWindowRight,
        DesktopShortcutAction.SwapLeftStay,
        DesktopShortcutAction.SwapRightStay,
        DesktopShortcutAction.MoveFirst,
        DesktopShortcutAction.MoveLast,
        DesktopShortcutAction.CenterColumn,
        DesktopShortcutAction.CenterVisible,
        DesktopShortcutAction.CycleWidth,
        DesktopShortcutAction.CycleWidthBack,
        DesktopShortcutAction.CycleHeight,
        DesktopShortcutAction.ResetHeight,
        DesktopShortcutAction.MaximizeColumn,
        DesktopShortcutAction.ExpandColumn,
        DesktopShortcutAction.GrowWidth,
        DesktopShortcutAction.ShrinkWidth,
        DesktopShortcutAction.GrowHeight,
        DesktopShortcutAction.ShrinkHeight,
        DesktopShortcutAction.ConsumeWindow,
        DesktopShortcutAction.ExpelWindow,
        DesktopShortcutAction.ConsumeLeft,
        DesktopShortcutAction.ConsumeRight,
        DesktopShortcutAction.ToggleTabs,
        DesktopShortcutAction.MoveUp,
        DesktopShortcutAction.MoveDown,
        DesktopShortcutAction.ColumnThird,
        DesktopShortcutAction.ColumnHalf,
        DesktopShortcutAction.ColumnTwoThirds,
        DesktopShortcutAction.ColumnFull,
        DesktopShortcutAction.HeightThird,
        DesktopShortcutAction.HeightHalf,
        DesktopShortcutAction.HeightTwoThirds,
        DesktopShortcutAction.HeightFull -> true
        else -> false
    }
}

internal fun MainActivity.DesktopHost.shortcutMatches(action: DesktopShortcutAction, event: KeyEvent): Boolean = with(hostActivity) { (shortcuts[action] ?: shortcutStore.defaultFor(action)).matches(event) }
