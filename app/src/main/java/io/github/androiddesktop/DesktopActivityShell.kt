package io.github.androiddesktop

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.net.Uri
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.SelfOfficeFormats
import io.github.androiddesktop.media.BuiltinMediaKind
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.IconWallpaper
import eightbitlab.com.blurview.CroppedBlurView as BlurView
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.DesktopFileDrag
import java.util.Locale
import kotlin.math.roundToInt


internal class DesktopActivityShellState {
    /** 只包住壁纸的模糊目标。拖动图标时模糊它，图标层不在其中，因此被拖动的那一枚仍然清晰。 */
    lateinit var wallpaperBlurTarget: BlurTarget
    var wallpaperThemeRecreatePosted = false
    var wallpaperPickerGeneration = 0
    var windowAppearanceRevision = -1L
    var launcherLook: WindowLook? = null
}

/** 调试目标只消费一次：启动后自动打开一次，后续点击桌面图标不再被它抢前台。 */
internal fun MainActivity.DesktopHost.debugWindowRouteTarget(): String? {
    with(hostActivity) {
        if (!debugRoutePending) return null
        debugRoutePending = false
        return DebugWindowRouteOverride.targetPackage.also { DebugWindowRouteOverride.targetPackage = null }
    }
}

internal fun MainActivity.DesktopHost.effectiveWindowRoute(): DesktopWindowRoute = with(hostActivity) { DebugWindowRouteOverride.route ?: customization.windowRoute }

internal fun MainActivity.DesktopHost.prepareWallpaper() {
    with(hostActivity) {
        wallpaperHost = FrameLayout(this).apply { setBackgroundColor(Material3Tokens.Background) }
        wallpaperController = DesktopWallpaperController(this, wallpaperHost, ::onWallpaperMonetSeedChanged)
        wallpaperController.apply(customization, customization.wallpaperRenderSettings())
    }
}

internal fun MainActivity.DesktopHost.buildDesktopShell(): View {
    with(shellLayoutState) {
        with(hostActivity) {
            val root = DesktopPointerRoot(this, customization.cursor).apply {
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    val safe = insets.getInsets(
                        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                    )
                    val safeBottom = if (customization.takeOverNavigation) {
                        maxOf(safe.bottom, insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom)
                    } else safe.bottom
                    if (
                        desktopSafeInsets.left != safe.left ||
                        desktopSafeInsets.top != safe.top ||
                        desktopSafeInsets.right != safe.right ||
                        desktopSafeInsets.bottom != safeBottom
                    ) {
                        desktopSafeInsets.set(safe.left, safe.top, safe.right, safeBottom)
                        applyDesktopSafeInsets()
                    }
                    // The physical desktop surface must remain edge-to-edge. Insets are
                    // distributed only to interactive/content layers below.
                    view.setPadding(0, 0, 0, 0)
                    insets
                }
            }
            ViewCompat.requestApplyInsets(root)


            rootLayer = root
            appliedUiMetrics.setTo(resources.displayMetrics)
            appliedUiFontScale = resources.configuration.fontScale
            appliedShellConfiguration = Configuration(resources.configuration)
            desktopBlurTarget = BlurTarget(this).apply {
                clipChildren = false
                clipToPadding = false
            }
            root.addView(
                desktopBlurTarget,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            // 壁纸单独占一个 BlurTarget：拖动图标时只模糊壁纸这一层，图标层在它之外，被拖动的那一枚因此保持清晰。
            // 任何 BlurView 都不能落在它自己模糊的 BlurTarget 里 —— BlurTarget 会把自己的整棵子树录进
            // renderNode，自引用会让 HWUI 的 prepareTreeImpl 无限递归，RenderThread 直接栈溢出 SIGSEGV。
            wallpaperBlurTarget = BlurTarget(this).apply {
                clipChildren = false
                clipToPadding = false
            }
            rootLayer.setTag(R.id.icon_wallpaper, IconWallpaper(wallpaperBlurTarget))
            desktopBlurTarget.addView(
                wallpaperBlurTarget,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            // 只让壁纸控制器绘制背景，避免自选壁纸下透出默认波浪。
            wallpaperBlurTarget.addView(
                wallpaperHost,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            val main = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    dp(layoutMetrics.outerHorizontalDp),
                    dp(layoutMetrics.outerVerticalDp),
                    dp(layoutMetrics.outerHorizontalDp),
                    dp(layoutMetrics.outerVerticalDp)
                )
            }
            shellContent = main

            desktopBlurTarget.addView(main, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            // 纯色模式必须在解析任何图标之前生效，否则首帧还是彩色图标。
            DesktopAppearance.apply(customization)
            MonochromeIconTint.setEnabled(customization.monochromeIcons, customization.contentOnlyIcons)
            Material3Tokens.surfaces = customization.surfaces
            DesktopTypography.configure(customization.fonts)

            desktopLayer = MobileHomeGestureLayout(
                context = this,
                enabled = ::mobileHomeGestureAllowed,
                onSelect = { desktopItemHost.beginMobileSelection() },
                onSearch = ::openMobileSearch,
                onStart = ::beginMobileDrawerGesture,
                onProgress = ::setMobileDrawerProgress,
                onEnd = ::finishMobileDrawerGesture,
            ).apply {
                isClickable = customization.displayMode == DesktopDisplayMode.Android
                // The desktop is the wallpaper/workspace itself, not a giant card.
                // Window surfaces provide their own hierarchy and elevation.
                clipToPadding = false
                setPadding(0, 0, 0, 0)
            }
                    main.addView(desktopLayer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(desktopLayerVerticalMarginDp)
                bottomMargin = dp(desktopLayerVerticalMarginDp)
            })
            desktopItemLayer = BlurTarget(this).apply {
                clipChildren = false
                clipToPadding = false
                addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                    // Temporary fullscreen bounds must not rearrange the saved desktop.
                    if (isDesktopItemHostInitialized && !fullscreenFront) {
                        desktopItemHost.onLayerSizeChanged(right - left, bottom - top)
                    }
                }
            }
            desktopLayer.addView(
                desktopItemLayer,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            desktopItemHost = DesktopItemHost(
                context = this,
                layer = desktopItemLayer,
                overlayLayer = rootLayer,
                blurTarget = desktopBlurTarget,
                wallpaperBlurTarget = wallpaperBlurTarget,
                store = desktopItemStore,
                dockDrop = dockDrag::desktop,
                availableApps = {
                    val fallback = if (customization.displayMode == DesktopDisplayMode.Android) {
                        listOf(settingsApp(), agentApp())
                    } else listOf(settingsApp(), fileManagerApp())
                    (launchableAppsCache ?: fallback).filter(::mobileAppVisible)
                },
                // The host passes the joined identity straight through, so a desktop entry keeps the
                // exact package@userId it was created for instead of collapsing to the current user.
                resolveApp = ::resolveAppIdentity,
                resolveIcon = ::resolveLauncherIconFast,
                launchApp = { app, anchor -> openAppFromChrome(app, anchor) },
                launchFile = { path, _, choose ->
                    val webShortcut = if (choose) null else WebAppShortcutResolver.resolve(this, path)
                    when {
                        webShortcut != null -> webShortcut.onSuccess { app ->
                            val record = desktopItemStore.load().firstOrNull {
                                it.kind == DesktopItemKind.File && it.filePath == path
                            }
                            val anchor = record?.let { desktopItemHost.selectionViews()[it.parentFolderId ?: it.id] }
                            val origin = anchor?.takeIf { it.isAttachedToWindow && it.isShown }
                                ?.let { NiriWindowMotion.anchorRect(it, rootLayer) }
                            openWebAppWindow(app.name, app.entry, origin)
                        }.onFailure(::showDesktopFileError)
                        path.startsWith("/asw/") && !choose -> openAswPath(path)
                        else -> fileManagerController.resolveDroppedEntry(path) { result ->
                            result.onSuccess { entry ->
                                if (entry.isDirectory) addWindow(fileManagerApp(), DisplayMode.PlaceholderSurface,
                                    entry.name, allowDuplicate = true,
                                    fileInitialTab = io.github.androiddesktop.files.FileTabTransfer(entry.path))
                                else openFileDocument(java.io.File(entry.path), entry.name, choose)
                            }
                                .onFailure(::showDesktopFileError)
                        }
                    }
                },
                launchFileWithApp = { path, title, packageName ->
                    fileManagerController.resolveDesktopReference(path) { result ->
                        result.onSuccess { file ->
                            val tool = builtinDesktopApps().firstOrNull { it.packageName == packageName }
                            val kind = tool?.let(::mediaKind)
                            when {
                                packageName in setOf("com.tencent.mm", "com.tencent.mobileqq") ->
                                    io.github.androiddesktop.files.FileShareTargets.send(this, listOf(path), packageName)
                                tool == null -> desktopFileDropController.openWithPackage(file, title, packageName)
                                    .onFailure(::showDesktopFileError)
                                tool.packageName == ARCHIVE_PACKAGE -> openCompression(
                                    io.github.androiddesktop.files.ArchiveLaunch(fileManagerController.documentsRoot.path, listOf(path)))
                                isFileManagerApp(tool) -> {
                                    val destination = fileManagerPanels.entries.lastOrNull { (id, panel) ->
                                        id !in filePickerDialogs && id !in closingWindowIds && panel.activeDesktopFolderId == null
                                    }
                                    if (destination != null) {
                                        focusColumn(destination.key)
                                        destination.value.receiveDroppedFile(path, -1f, -1f) { moved ->
                                            updateMovedDesktopFile(path, moved)
                                        }
                                    } else {
                                        addWindow(tool, DisplayMode.PlaceholderSurface, title, allowDuplicate = true,
                                            fileInitialTab = io.github.androiddesktop.files.FileTabTransfer(requireNotNull(file.parent)))
                                    }
                                }
                                kind != null && BuiltinMediaKind.detect(title) == kind ->
                                    openBuiltinMedia(kind, Uri.fromFile(file), title)
                                isOfficeApp(tool) -> openOfficeDocument(Uri.fromFile(file), title)
                                isAgentApp(tool) -> {
                                    openAppFromChrome(tool)
                                    if (agentPanels.values.lastOrNull()?.receiveDroppedFile(file, title) != true) {
                                        DesktopFeedback.show(rootLayer, "hegimi 只接收图片附件")
                                    }
                                }
                                else -> DesktopFeedback.show(rootLayer, "该应用不支持此文件")
                            }
                        }.onFailure(::showDesktopFileError)
                    }
                },
                // 桌面文件菜单「打开方式」统一走应用内 4 列卡片选择器。
                onOpenWithChooser = { path, title ->
                    fileManagerController.resolveDesktopReference(path) { result ->
                        result.onSuccess { file -> openFileDocument(file, title, choose = true) }
                            .onFailure { showDesktopFileError(it) }
                    }
                },
                dialogHost = this,
                onProperties = ::showDesktopItemProperties,
                openHomeSettings = { page, anchor -> openSettingsPage(page, anchor) },
                setDockHidden = { hidden ->
                    // 只隐藏桌面 Dock。切换系统导航栏会改变可用宽度，取消正在进行的长按。
                    barsState.mobileHomeFocus = hidden
                    if (customization.mobileDockActive) {
                        applyDesktopChromeSuppression()
                    } else bottomBar?.let { bar ->
                        bar.animate().cancel()
                        if (!hidden) bar.visibility = View.VISIBLE
                        bar.animate().alpha(if (hidden) 0f else 1f)
                            .setDuration(AppMotion.duration(this, 200L))
                            .withEndAction { if (hidden) bar.visibility = View.INVISIBLE }.start()
                    }
                },
                gridColumns = { customization.desktopColumns },
                gridRows = { customization.desktopRows },
                visibleItem = { record ->
                    customization.displayMode != DesktopDisplayMode.Android ||
                        record.kind != DesktopItemKind.App ||
                        !record.packageName.startsWith(internalToolPackagePrefix) ||
                        mobileBuiltinVisibility.isVisible(record.packageName)
                },
                mobileDrag = { !desktopWindowModeActive() },
                onAddMobileWidget = { showMobileWidgetPicker() },
                onOpenDesktopFolder = ::openDesktopFolder,
                onOpenTrash = ::openDesktopTrash,
                onTrashChanged = { fileManagerController.directoryChanged(fileManagerController.trashRoot.path) },
                onArchiveDesktopFiles = desktopFiles::archive,
            ).also {
                fileManagerController.desktopTrash = io.github.androiddesktop.files.DesktopTrashSource(
                    it::recycledItems, it::showRecycleEntryActions, it::confirmEmptyRecycleBin,
                )
                // 移动模式与桌面模式的桌面分开存储：先切到当前模式对应的那档，再渲染。
                it.switchProfile(desktopItemProfile(customization.displayMode))
                it.refresh()
            }
            desktopFiles.installMenu()
            seedOnboardingDesktopIfPending()
            installDesktopFileDrop()
            // 需求 11：独立任务里的移动模式需要读取本 Activity 的实时窗口快照。
            WorkbenchBridge.register(
                provider = ::buildMobileWindows,
                handler = ::onMobileSwitchRequest,
                onChanged = { voyageWorkbench?.refreshMobileWindows() },
            )
            desktopWidgetLayer = FrameLayout(this).apply {
                visibility = if (customization.desktopCardsEnabled) View.VISIBLE else View.GONE
                clipChildren = false
                clipToPadding = false
            }
            desktopLayer.addView(
                desktopWidgetLayer,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            desktopWidgetHost = DesktopWidgetHost(this, desktopWidgetLayer).also { it.restore() }
            photoWidgets.restore()
            desktopAppWidgetController = DesktopAppWidgetController(this, desktopWidgetLayer, this).also { it.restore() }
            desktopLayer.addView(buildWindowWorkspace(), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            desktopLayer.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                    applyDesktopItemChromeInsets()
                }
            }
                                    rebuildDesktopChrome()

            // Heavy hidden surfaces are created on first use. This keeps startup
            // focused on the visible desktop and measurably reduces the initial
            // view tree / package-icon work.
                                    return root
        }
    }
}

private fun MainActivity.DesktopHost.updateMovedDesktopFile(path: String, moved: String) {
    desktopItemStore.retargetFile(path, moved, "", java.io.File(moved).name)
    desktopItemHost.refresh()
    fileManagerPanels.values.forEach { it.refreshDesktopFolder() }
}

private fun MainActivity.DesktopHost.installDesktopFileDrop() {
    with(hostActivity) {
        val desktopOrigin = IntArray(2)
        val dragOrigin = IntArray(2)
        val coveredBounds = Rect()
        var revealedSource: View? = null
        fun revealDesktop(frame: View?) {
            if (frame == null || frame.width < rootLayer.width * 0.8f || frame.height < rootLayer.height * 0.75f) return
            revealedSource = frame
            frame.animate().alpha(0.08f).setDuration(AppMotion.duration(this, 120))
                .setInterpolator(MotionTokens.EaseOut).start()
        }
        fun restoreSource() {
            revealedSource?.animate()?.alpha(1f)?.setDuration(AppMotion.duration(this, 160))
                ?.setInterpolator(MotionTokens.EaseOut)?.start()
            revealedSource = null
        }
        fun windowAt(x: Int, y: Int) = columnViews.entries.filter { (id, frame) ->
            frame.isShown && frame.getGlobalVisibleRect(coveredBounds) && coveredBounds.contains(x, y) &&
                (frame !== revealedSource || fileManagerPanels[id]?.hitsDirectory(x, y) == true)
        }.maxWithOrNull(compareBy({ it.value.z }, { windowLayer.indexOfChild(it.value) }))
        fun refreshFolders() = fileManagerPanels.values.forEach { it.refreshDesktopFolder() }
        desktopItemHost.shortcutWindowDrop = drop@{ items, x, y ->
            val window = windowAt(x.roundToInt(), y.roundToInt()) ?: return@drop false
            val pane = fileManagerPanels[window.key]?.paneAt(x.toInt(), y.toInt())
            val folder = pane?.activeDesktopFolderId
            if (folder == null || items.any { it.kind == DesktopItemKind.Folder }) {
                DesktopFeedback.show(rootLayer, "应用快捷方式可移入桌面文件夹，不能复制到实际文件目录")
                return@drop true
            }
            items.forEach { desktopItemHost.dropShortcut(it.id, 0f, 0f, folder) }
            refreshFolders()
            focusColumn(window.key)
            true
        }
        val dragTarget = rootLayer as DesktopPointerRoot
        dragTarget.fileDrop = View.OnDragListener setOnDragListener@{ target, event ->
            val appDrag = event.localState as? MobileDrawerDrag
            val fileDrag = event.localState as? DesktopFileDrag
            if (event.action == android.view.DragEvent.ACTION_DRAG_ENDED ||
                event.action == android.view.DragEvent.ACTION_DRAG_EXITED) dockDrag.endExternal()
            if (event.action == android.view.DragEvent.ACTION_DRAG_LOCATION ||
                event.action == android.view.DragEvent.ACTION_DROP) {
                target.getLocationOnScreen(dragOrigin)
                val sx = event.x + dragOrigin[0]
                val sy = event.y + dragOrigin[1]
                if (dockDrag.overBar(sx, sy)) {
                    if (appDrag != null) desktopItemHost.highlightDrawerTarget(null)
                    val commit = event.action == android.view.DragEvent.ACTION_DROP
                    if (fileDrag != null && handleDockFileTarget(fileDrag, sx, sy, commit)) {
                        return@setOnDragListener !commit || fileDrag.desktopRecordId != null
                    }
                    val entry = appDrag?.app ?: fileDrag?.let { dockFile(it.path, it.title, commit) }
                    if (entry != null) return@setOnDragListener dockDrag.external(entry.instanceKey, sx, sy, commit, entry, appDrag)
                } else dockDrag.endExternal()
            }
            if (appDrag != null) {
                return@setOnDragListener when (event.action) {
                    android.view.DragEvent.ACTION_DRAG_STARTED -> {
                        desktopItemHost.beginDrawerDrop()
                        target.post { target.bringToFront() }
                        true
                    }
                    android.view.DragEvent.ACTION_DRAG_EXITED -> {
                        desktopItemHost.highlightDrawerTarget(null)
                        true
                    }
                    android.view.DragEvent.ACTION_DRAG_LOCATION, android.view.DragEvent.ACTION_DROP -> {
                        desktopItemLayer.getLocationOnScreen(desktopOrigin)
                        val sx = event.x + dragOrigin[0]
                        val sy = event.y + dragOrigin[1]
                        val x = sx - desktopOrigin[0]
                        val y = sy - desktopOrigin[1]
                        val window = windowAt(sx.roundToInt(), sy.roundToInt())
                        val folder = window?.let { fileManagerPanels[it.key]?.paneAt(sx.roundToInt(), sy.roundToInt())?.desktopFolderAt(sx.roundToInt(), sy.roundToInt()) }
                        val inside = x >= desktopItemLayer.paddingLeft && y >= desktopItemLayer.paddingTop &&
                            x < desktopItemLayer.width - desktopItemLayer.paddingRight &&
                            y < desktopItemLayer.height - desktopItemLayer.paddingBottom
                        if (event.action == android.view.DragEvent.ACTION_DRAG_LOCATION) {
                            if (window == null && inside) desktopItemHost.previewDrawerDrop(appDrag.app, x, y)
                            else desktopItemHost.highlightDrawerTarget(null)
                            return@setOnDragListener true
                        }
                        desktopItemHost.highlightDrawerTarget(null)
                        if (folder == null && (window != null || !inside)) return@setOnDragListener false
                        desktopItemHost.acceptAppDrop(appDrag.app, x, y, folder, fromDrawer = true)
                            .also { if (it && folder != null) refreshFolders() }
                    }
                    android.view.DragEvent.ACTION_DRAG_ENDED -> {
                        desktopItemHost.endDrawerDrop()
                        launcherPanel.animate().cancel()
                        if (customization.displayMode == DesktopDisplayMode.Desktop) {
                            dockState.edgeRevealed = false
                            if (!event.result && launcherIsFullscreen()) {
                                desktopItemLayer.visibility = View.INVISIBLE
                                launcherChromeSuppressed = true
                                setDesktopChromeSuppressed(true)
                            }
                            updateDockAutoVisibility()
                        }
                        if (event.result) {
                            launcherPanel.visibility = View.GONE
                            applyLauncherBlur(false, animate = false)
                        } else {
                            launcherPanel.alpha = 1f
                            if (launcherPanel.isShown) {
                                if (customization.displayMode == DesktopDisplayMode.Android && launcherIsFullscreen()) {
                                    launcherChromeSuppressed = true
                                    setDesktopChromeSuppressed(true)
                                }
                                applyLauncherBlur(true)
                            }
                        }
                        true
                    }
                    else -> true
                }
            }
            val shortcut = event.localState as? DesktopItemRecord
            if (shortcut?.kind == DesktopItemKind.App) {
                return@setOnDragListener when (event.action) {
                    android.view.DragEvent.ACTION_DRAG_STARTED -> {
                        val sourceId = fileManagerPanels.entries.firstOrNull {
                            it.value.activeDesktopFolderId == shortcut.parentFolderId
                        }?.key
                        revealDesktop(sourceId?.let(columnViews::get))
                        true
                    }
                    android.view.DragEvent.ACTION_DROP -> {
                        target.getLocationOnScreen(dragOrigin)
                        desktopItemLayer.getLocationOnScreen(desktopOrigin)
                        val sx = event.x + dragOrigin[0]
                        val sy = event.y + dragOrigin[1]
                        val window = windowAt(sx.roundToInt(), sy.roundToInt())
                        val folder = window?.let { fileManagerPanels[it.key]?.paneAt(sx.toInt(), sy.toInt())?.activeDesktopFolderId }
                        val x = sx - desktopOrigin[0]
                        val y = sy - desktopOrigin[1]
                        if (window != null && folder == null) {
                            DesktopFeedback.show(rootLayer, "请把应用拖到桌面图标或桌面文件夹")
                            return@setOnDragListener false
                        }
                        if (folder == null && (x < desktopItemLayer.paddingLeft || y < desktopItemLayer.paddingTop ||
                            x >= desktopItemLayer.width - desktopItemLayer.paddingRight ||
                            y >= desktopItemLayer.height - desktopItemLayer.paddingBottom)) return@setOnDragListener false
                        desktopItemHost.dropShortcut(shortcut.id, x, y, folder).also { if (it) refreshFolders() }
                    }
                    android.view.DragEvent.ACTION_DRAG_ENDED -> {
                        restoreSource()
                        true
                    }
                    else -> true
                }
            }
            val source = event.localState as? DesktopFileDrag ?: return@setOnDragListener false
            when (event.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> {
                    if (event.clipDescription?.hasMimeType(DesktopFileDrag.MIME_TYPE) != true) return@setOnDragListener false
                    if (source.desktopRecordId != null) desktopItemHost.setMobileRecycleBinVisible(true)
                    val split = source.sourceWindowId?.let { fileManagerPanels[it]?.splitVisible } == true
                    if (!split) revealDesktop(source.sourceWindowId?.let(columnViews::get))
                    Log.i("AndroiddesktopDesktopFiles", "dragStart sourceWindow=${source.sourceWindowId} revealed=${revealedSource != null}")
                    true
                }
                android.view.DragEvent.ACTION_DROP -> {
                    desktopItemLayer.getLocationOnScreen(desktopOrigin)
                    target.getLocationOnScreen(dragOrigin)
                    val x = event.x + dragOrigin[0] - desktopOrigin[0]
                    val y = event.y + dragOrigin[1] - desktopOrigin[1]
                    val screenX = (dragOrigin[0] + event.x).roundToInt()
                    val screenY = (dragOrigin[1] + event.y).roundToInt()
                    val targetWindow = windowAt(screenX, screenY)
                    if (targetWindow != null) {
                        val id = targetWindow.key
                        val app = windowApps[id]
                        val displayId = embeddedSessions[id]?.currentState?.displayId
                        val paths = source.items.map { it.path }
                        val messenger = app?.packageName in setOf("com.tencent.mobileqq", "com.tencent.mm")
                        if (app != null && (messenger || paths.size > 1 && !isHostedToolApp(app)) &&
                            app.userId != android.os.Process.myUid() / 100000) {
                            DesktopFeedback.show(rootLayer, "当前资料不能向其他用户的应用分享文件")
                            return@setOnDragListener false
                        }
                        if (messenger) {
                            io.github.androiddesktop.files.FileShareTargets.send(hostActivity, paths, app?.packageName)
                            return@setOnDragListener true
                        }
                        archivePanels[id]?.let { archive ->
                            paths.forEach(archive::addSource)
                            focusColumn(id)
                            return@setOnDragListener true
                        }
                        val filePanel = fileManagerPanels[id]?.paneAt(screenX, screenY)
                        if (paths.size > 1 && filePanel == null) {
                            if (app != null && !isHostedToolApp(app)) {
                                io.github.androiddesktop.files.FileShareTargets.send(hostActivity, paths, app.packageName)
                                return@setOnDragListener true
                            }
                            DesktopFeedback.show(rootLayer, "此窗口一次只能接收一个文件")
                            return@setOnDragListener false
                        }
                        val agentPanel = agentPanels[id]
                        val mediaPanel = mediaPanels[id]
                        val folder = filePanel?.activeDesktopFolderId
                        if (filePanel != null && folder != null) {
                            val child = filePanel.folderChildAt(screenX, screenY)
                            dropFileReferences(source, x, y, folder, child)
                            focusColumn(id)
                        } else if (filePanel != null) {
                            val receiver = filePanel.fileAt(screenX, screenY)
                            if (paths.size > 1 && receiver != null) {
                                receiver.receiveBatch(paths, screenX.toFloat(), screenY.toFloat()) { path, moved ->
                                    updateMovedDesktopFile(path, moved)
                                    fileManagerController.directoryChanged(java.io.File(path).parent.orEmpty())
                                }
                            } else filePanel.receiveDroppedFile(source.path, screenX.toFloat(), screenY.toFloat()) { moved ->
                                updateMovedDesktopFile(source.path, moved)
                                fileManagerController.directoryChanged(java.io.File(source.path).parent.orEmpty())
                            }
                            focusColumn(id)
                        } else if (agentPanel != null) {
                            Log.i("AndroiddesktopDesktopFiles", "drop target=agent window=$id")
                            val accepted = agentPanel.receiveDroppedFile(java.io.File(source.path), source.title)
                            if (accepted) {
                                focusColumn(id)
                            } else {
                                val isImage = BuiltinMediaKind.detect(source.title) == BuiltinMediaKind.Image
                                DesktopFeedback.show(
                                    dragTarget,
                                    if (isImage) "hegimi 暂时无法接收该图片" else "hegimi 只接收图片附件",
                                    longDuration = true,
                                )
                            }
                        } else if (mediaPanel is io.github.androiddesktop.media.NativeMediaPlayerPanel &&
                            mediaPanel.receiveDroppedFile(java.io.File(source.path), source.title)
                        ) {
                            Log.i("AndroiddesktopDesktopFiles", "drop target=media window=$id")
                            focusColumn(id)
                        } else if (app == null || (isHostedToolApp(app) && officePanels[id] == null && mediaPanels[id] == null) ||
                            (!isHostedToolApp(app) && (displayId == null || displayId <= 0))) {
                            showDesktopFileError(IllegalStateException("此窗口不支持接收拖放文件"))
                        } else {
                            val entry = AndroidFileManagerController.FileEntry(
                                path = source.path, name = source.title, isDirectory = false,
                                size = null, modifiedAt = null, hidden = false, readOnly = true,
                            )
                            fileManagerController.prepareForOpen(entry) { result ->
                                if (isFinishing || isDestroyed || id in closingWindowIds || !columnViews.containsKey(id)) return@prepareForOpen
                                result.onSuccess { file ->
                                    val office = officePanels[id]
                                    val mediaKind = mediaKind(app)
                                    val importCopy = isManagedImportCopy(Uri.fromFile(file))
                                    when {
                                        office != null -> {
                                            val dropped = OfficeSource(Uri.fromFile(file), source.title)
                                            val extension = SelfOfficeFormats.extension(dropped)
                                            if (extension != null && SelfOfficeFormats.family(extension) != office.family) {
                                                openOfficeDocument(dropped.uri, dropped.title)
                                            } else {
                                                office.receiveDroppedFile(file, source.title, importCopy)
                                                focusColumn(id)
                                            }
                                        }
                                        mediaKind != null && BuiltinMediaKind.detect(source.title) == mediaKind -> {
                                            openBuiltinMedia(mediaKind, Uri.fromFile(file), source.title)
                                        }
                                        mediaKind != null -> showDesktopFileError(IllegalArgumentException("文件类型与目标应用不匹配"))
                                        else -> desktopFileDropController.openInPackage(
                                            id, file, source.title, app.packageName, requireNotNull(displayId), app.userId,
                                        ) { outcome ->
                                            outcome.onSuccess { if (columnViews.containsKey(id)) focusColumn(id) }
                                                .onFailure(::showDesktopFileError)
                                        }
                                    }
                                }.onFailure(::showDesktopFileError)
                            }
                        }
                        return@setOnDragListener true
                    }
                    val covered = columnViews.values.any { frame ->
                        frame !== revealedSource && frame.isShown && frame.getGlobalVisibleRect(coveredBounds) && coveredBounds.contains(screenX, screenY)
                    } || (0 until desktopWidgetLayer.childCount).any { index ->
                        val widget = desktopWidgetLayer.getChildAt(index)
                        widget.isShown && widget.getGlobalVisibleRect(coveredBounds) && coveredBounds.contains(screenX, screenY)
                    }
                    val inside = x >= desktopItemLayer.paddingLeft && x < desktopItemLayer.width - desktopItemLayer.paddingRight &&
                        y >= desktopItemLayer.paddingTop && y < desktopItemLayer.height - desktopItemLayer.paddingBottom
                    Log.i("AndroiddesktopDesktopFiles", "drop inside=$inside covered=$covered")
                    if (covered || !inside) return@setOnDragListener false
                    val desktopRecordId = source.desktopRecordId
                    if (source.items.size == 1 && desktopRecordId != null &&
                        desktopItemHost.moveDesktopFileToRecycleBinIfHit(
                            desktopRecordId,
                            source.path,
                            screenX.toFloat(),
                            screenY.toFloat(),
                        )
                    ) {
                        return@setOnDragListener true
                    }
                    dropFileReferences(source, x, y)
                    true
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> {
                    desktopItemHost.setMobileRecycleBinVisible(false)
                    Log.i("AndroiddesktopDesktopFiles", "dragEnd accepted=${event.result}")
                    restoreSource()
                    true
                }
                else -> true
            }
        }
    }
}

internal fun MainActivity.DesktopHost.showDesktopFileError(error: Throwable) {
    with(hostActivity) {
        showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "桌面文件引用不可用",
            message = error.message ?: "文件已移动或不可访问",
            negativeAction = DesktopMaterialDialogAction("close", "关闭"),
            preferredWidthDp = 440,
            preferredHeightDp = 250,
        ))
    }
}

internal fun MainActivity.DesktopHost.applyShellContentInsets() {
    with(hostActivity) {
        if (isShellContentInitialized) {
            // A hosted mobile frame paints under the bars. Only its controls need safe insets.
            val immersive = fullscreenFront
            val contentInsets = mobileContentInsets()
            columnViews.values.forEach { (it as? BorderlessDesktopWindow)?.applyMobileInsets(contentInsets) }
            val edgeToEdge = fullscreenFront || customization.displayMode == DesktopDisplayMode.Android
            val horizontal = if (edgeToEdge) 0 else dp(layoutMetrics.outerHorizontalDp)
            val vertical = if (edgeToEdge) 0 else dp(layoutMetrics.outerVerticalDp)
            shellContent.setPadding(
                if (immersive) 0 else horizontal + desktopSafeInsets.left,
                if (immersive) 0 else vertical + desktopSafeInsets.top,
                if (immersive) 0 else horizontal + desktopSafeInsets.right,
                if (immersive) 0 else vertical + desktopSafeInsets.bottom,
            )
            (if (isDesktopLayerInitialized) desktopLayer.layoutParams as? LinearLayout.LayoutParams else null)?.let { params ->
                val margin = if (edgeToEdge) 0 else dp(desktopLayerVerticalMarginDp)
                if (params.topMargin != margin || params.bottomMargin != margin) {
                    params.topMargin = margin
                    params.bottomMargin = margin
                    desktopLayer.layoutParams = params
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.applyDesktopSafeInsets() {
    with(hostActivity) {
        if (isRootLayerInitialized) rootLayer.setPadding(0, 0, 0, 0)

        applyShellContentInsets()

                finderBar?.let { bar ->
            bar.setPadding(desktopSafeInsets.left, desktopSafeInsets.top, desktopSafeInsets.right, 0)
            (bar.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                val targetHeight = maxOf(dp(maxOf(customization.finderHeightDp, 56)), bar.minimumHeight) + desktopSafeInsets.top
                if (params.height != targetHeight) {
                    params.height = targetHeight
                    bar.layoutParams = params
                }
            }
        }
        applyWindowWorkspaceChromeInsets()

        barsState.navigation?.insets()
        if (isDockHolderInitialized) {
            dockHolder.setPadding(
                desktopSafeInsets.left,
                desktopSafeInsets.top,
                desktopSafeInsets.right,
                desktopSafeInsets.bottom + navigationHeight(),
            )
        }
        bottomBar?.setPadding(
            desktopSafeInsets.left,
            desktopSafeInsets.top,
            desktopSafeInsets.right,
            desktopSafeInsets.bottom,
        )
        startMenuPanel?.let(::applyStartMenuBounds)

        if (isLauncherPanelInitialized) {
            launcherPanelPadding(launcherPanel)
            launcherPanel.layoutParams = launcherPanelLayoutParams()
        }

        if (isToolsPanelInitialized) {
            (toolsPanel.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.rightMargin = dp(if (layoutMetrics.compactPhone) 8 else 18) + desktopSafeInsets.right
                params.bottomMargin = dp(if (layoutMetrics.compactPhone) 52 else 64) + desktopSafeInsets.bottom
                toolsPanel.layoutParams = params
            }
        }
        if (isScalePanelInitialized) {
            (scalePanel.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.rightMargin = dp(if (layoutMetrics.compactPhone) 8 else 18) + desktopSafeInsets.right
                params.bottomMargin = dp(if (layoutMetrics.compactPhone) 52 else 64) + desktopSafeInsets.bottom
                scalePanel.layoutParams = params
            }
        }
        applyDesktopItemChromeInsets()
    }
}

/**
 * 桌面图标/挂件让位给顶栏、Dock 和底栏实际占用的栏容器/岛。
 * Dock/底栏的 holder 都是 MATCH_PARENT 透明容器，不能拿 holder 边距算，否则整屏留空；
 * 这里取栏容器/岛的静止屏幕矩形，并按各自方向（含 gap、offset）换算内边距；
 * 全屏、工作台和 Dock 自动隐藏只是临时隐藏，不改变预留。
 * 网格、拖放和回收站都读同一份 layer padding。
 */
internal fun MainActivity.DesktopHost.applyDesktopItemChromeInsets() {
    with(hostActivity) {
        fun applyToLayer(layer: FrameLayout, onChanged: () -> Unit) {
            layer.post {
                if (fullscreenFront || layer.height == 0) return@post
                val insets = measureDesktopChromeInsets(layer, includeAutoHiddenDock = true)
                if (layer.paddingLeft == insets.left && layer.paddingTop == insets.top &&
                    layer.paddingRight == insets.right && layer.paddingBottom == insets.bottom) {
                    return@post
                }
                layer.setPadding(insets.left, insets.top, insets.right, insets.bottom)
                onChanged()
            }
        }
        if (isDesktopItemLayerInitialized) {
            applyToLayer(desktopItemLayer) {
                if (isDesktopItemHostInitialized) desktopItemHost.onChromeInsetsChanged()
            }
        }
        if (isDesktopWidgetLayerInitialized) {
            applyToLayer(desktopWidgetLayer) {
                if (isDesktopWidgetHostInitialized) desktopWidgetHost.onHostBoundsChanged()
                desktopAppWidgetController?.onHostBoundsChanged()
                photoWidgets.layout()
            }
        }
        if (isDesktopLayerInitialized) desktopLayer.post { applyWindowWorkspaceChromeInsets() }
    }
}

internal fun MainActivity.DesktopHost.measureDesktopChromeInsets(layer: View, includeAutoHiddenDock: Boolean): Rect {
    with(hostActivity) {
        val bars = buildList {
            finderBar?.let { add(it to DesktopBarDirection.Top) }
            barsState.navigation?.let { add(it.bar to DesktopBarDirection.Bottom) }
            if (customization.activeDockEnabled && isDockGlassInitialized && (includeAutoHiddenDock || !customization.autoHideDock)) {
                add(dockGlass to customization.activeDockDirection)
            }
            (bottomBar as? ViewGroup)?.let { holder ->
                for (index in 0 until holder.childCount) {
                    add(holder.getChildAt(index) to customization.bottomBarDirection)
                }
            }
        }
        return DesktopChromeInsets.measure(layer, bars)
    }
}

// 启动台内边距（含安全区）：全屏展示时顶部收紧到 6dp（搜索栏顶部约 1.7% 屏高，参考实测 1.76%）。
// 构建与安全区刷新必须走同一份计算，否则安全区刷新会把顶部内边距覆盖回 30dp。
internal fun MainActivity.DesktopHost.launcherPanelPadding(panel: View) {
    with(hostActivity) {
        val fullscreen = launcherIsFullscreen()
        val horizontal = dp(if (customization.displayMode == DesktopDisplayMode.Android) 12 else if (layoutMetrics.compactPhone) 28 else 54)
        val top = dp(if (fullscreen) 6 else if (layoutMetrics.compactPhone) 18 else 30)
        val bottom = dp(if (layoutMetrics.compactPhone) 18 else 30)
        panel.setPadding(
            horizontal + desktopSafeInsets.left,
            top + desktopSafeInsets.top,
            horizontal + desktopSafeInsets.right,
            bottom + desktopSafeInsets.bottom,
        )
    }
}

internal fun MainActivity.DesktopHost.rebuildDesktopChrome() {
    with(hostActivity) {
        clearStartMenuBackdrop()
        bottomBarInfo?.dismiss()
        hideDockWindowPreview()
        dockState.gallery?.clear()
        dockState.gallery = null
        dockPreviewPopup?.let {
            it.animate().cancel()
            if (it.parent === rootLayer) rootLayer.removeView(it)
        }
        dockPreviewPopup = null
        finderBar?.let { if (it.parent === rootLayer) rootLayer.removeView(it) }
        if (isDockHolderInitialized && dockHolder.parent === rootLayer) rootLayer.removeView(dockHolder)
        barsState.navigation?.let { rootLayer.removeView(it.bar) }
        barsState.navigation = null
        bottomBar?.let { if (it.parent === rootLayer) rootLayer.removeView(it) }
        startMenuPanel?.let { if (it.parent === rootLayer) rootLayer.removeView(it) }
        finderClockView?.removeCallbacks(finderClockTicker)
        finderBar = null
                bottomBar = null
        bottomBarAppsRow = null
        bottomBarSystemGroup = null
        bottomBarTrayGroup = null
        bottomBarInfo = null
        startMenuTileNotifyRunnable?.let { startMenuPanel?.removeCallbacks(it) }
        startMenuTileNotifyRunnable = null
        startMenuPanel = null
        barsState.startSurface = null
        barsState.startMenuBody = null
        startMenuTiles = null
        startMenuTileSignature = ""
        finderClockView = null

        if (customization.displayMode == DesktopDisplayMode.Desktop && customization.finderEnabled) {
            val bar = buildTopBar()
            finderBar = bar
            rootLayer.addView(
                bar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                                                                                dp(maxOf(customization.finderHeightDp, 56)),
                    Gravity.TOP,
                ),
            )
            scheduleFinderClockTick()
        }

        dockHolder = buildDock()
        if (customization.takeOverNavigation) {
            barsState.navigation = MobileNavigation(this@rebuildDesktopChrome).also { rootLayer.addView(it.bar) }
        }
        if (customization.activeDockEnabled) {
            rootLayer.addView(
                dockHolder,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        }

        if (customization.displayMode == DesktopDisplayMode.Desktop && customization.bottomBarEnabled) {
            bottomBar = buildBottomBar().also { rootLayer.addView(it) }
            startMenuPanel = buildStartMenuPanel().also { rootLayer.addView(it) }
        }
        refreshLauncherBlurChromeViews()
        refreshDockApps()
        ViewCompat.requestApplyInsets(rootLayer)
        applyDesktopSafeInsets()
        // 重建会换上新顶栏，必须把当前全屏前台状态重新应用到新实例。
        refreshFullscreenFront(force = true)
        if (compactPickerExpanded) applyDesktopChromeSuppression()
        if (isLauncherPanelInitialized && launcherPanel.parent === rootLayer && launcherPanel.visibility == View.VISIBLE) {
            launcherPanel.bringToFront()
            if (launcherChromeSuppressed) setDesktopChromeSuppressed(true)
            Log.i("AndroiddesktopLauncher", "zOrderAfterChrome index=${rootLayer.indexOfChild(launcherPanel)} childCount=${rootLayer.childCount}")
        }
    }
}

/**
 * 重新登记参与“启动台全屏模糊”的桌面 chrome 视图（顶栏 + 底部 Dock）。
 * chrome 重建后必须重跑，否则会持有已从视图树移除的旧实例。
 */
internal fun MainActivity.DesktopHost.refreshLauncherBlurChromeViews() {
    with(hostActivity) {
        launcherBlurChromeViews.clear()
        finderBar?.let { launcherBlurChromeViews += it }
        dockHolder.takeIf { it.parent != null }?.let { launcherBlurChromeViews += it }
    }
}

/**
 * `RenderEffect.createBlurEffect` returns a null native handle (surfacing as
 * "nativePtr is null") when either radius is 0, so a zero radius must clear the
 * effect instead of building one. Animated blur ramps start at fraction 0.
 */
internal fun MainActivity.DesktopHost.applyLauncherChromeBlur(radius: Float?) {
    with(hostActivity) {
        launcherBlurChromeViews.forEach { view ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val effective = radius?.takeIf { it > 0f }
                view.setRenderEffect(
                    effective?.let { RenderEffect.createBlurEffect(it, it, Shader.TileMode.CLAMP) }
                )
            }
        }
    }
}

internal fun MainActivity.DesktopHost.restoreTransientSurfaceImmediately(view: View?, visible: Boolean) {
    with(hostActivity) {
        view ?: return
        view.visibility = if (visible) View.VISIBLE else View.GONE
        view.alpha = if (visible) 1f else 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationY = 0f
        if (visible) view.bringToFront()
    }
}

internal fun MainActivity.DesktopHost.rebuildAdaptiveTransientSurfaces() {
    with(hostActivity) {
        if (isLauncherPanelInitialized) {
            val wasVisible = launcherPanel.visibility == View.VISIBLE
            val page = if (isLauncherPagerInitialized) launcherPager.currentItem else 0
            launcherSearchRunnable?.let { runnable ->
                if (isLauncherSearchInputInitialized) launcherSearchInput.removeCallbacks(runnable)
            }
            launcherSearchRunnable = null
            (launcherPanel.parent as? ViewGroup)?.removeView(launcherPanel)
            launcherPanel = buildLauncherPanel()
            rootLayer.addView(launcherPanel)
            launcherRenderedGeneration = -1
            launchableAppsCache?.let { renderLauncherApps(it, launcherQuery) }
            restoreTransientSurfaceImmediately(launcherPanel, wasVisible)
            if (
                wasVisible &&
                customization.launcherLayoutMode == DesktopLauncherLayoutMode.PagedGrid &&
                launcherPagedAdapter.itemCount > 0
            ) {
                launcherPager.setCurrentItem(page.coerceIn(0, launcherPagedAdapter.itemCount - 1), false)
            }
        }

        if (isToolsPanelInitialized) {
            val wasVisible = toolsPanel.visibility == View.VISIBLE
            (toolsPanel.parent as? ViewGroup)?.removeView(toolsPanel)
            toolsPanel = buildToolsPanel()
            rootLayer.addView(toolsPanel)
            restoreTransientSurfaceImmediately(toolsPanel, wasVisible)
        }

        if (isScalePanelInitialized) {
            val wasVisible = scalePanel.visibility == View.VISIBLE
            (scalePanel.parent as? ViewGroup)?.removeView(scalePanel)
            scalePanel = buildScalePanel()
            rootLayer.addView(scalePanel)
            restoreTransientSurfaceImmediately(scalePanel, wasVisible)
        }

        if (isConsolePanelInitialized) {
            val wasVisible = consolePanel.visibility == View.VISIBLE
            (consolePanel.parent as? ViewGroup)?.removeView(consolePanel)
            consolePanel = buildConsolePanel()
            desktopLayer.addView(consolePanel)
            restoreTransientSurfaceImmediately(consolePanel, wasVisible)
        }
    }
}

internal fun MainActivity.DesktopHost.applyRuntimeCustomization(value: DesktopCustomization) {
    with(hostActivity) {
        applyUiDisplayProfile(GlobalUiScale.profile(platformContext, value.displayMode))
        webAppPanels.values.toList().forEach { it.refreshHostState() }
        requestedOrientation = if (value.displayMode == DesktopDisplayMode.Desktop && value.lockLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
                if (value.keepScreenOn) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        applySystemBarVisibility(value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val attributes = window.attributes
            attributes.preferredDisplayModeId = if (value.highRefreshRate) {
                windowManager.defaultDisplay.supportedModes.maxByOrNull { it.refreshRate }?.modeId ?: 0
            } else {
                0
            }
            window.attributes = attributes
        }
    }
}

@Suppress("DEPRECATION")
internal fun MainActivity.DesktopHost.applyUiDisplayProfile(profile: GlobalUiScale.Profile) {
    with(hostActivity) {
        val config = resources.configuration
        val before = android.util.DisplayMetrics().apply { setTo(appliedUiMetrics) }
        if (config.densityDpi != profile.densityDpi || config.fontScale != profile.fontScale ||
            config.locales[0] != customization.interfaceLanguage.locale) {
            resources.updateConfiguration(GlobalUiScale.configuration(platformContext, profile), resources.displayMetrics)
        }
        val densityChanged = before.densityDpi != resources.displayMetrics.densityDpi
        val fontScaleChanged = appliedUiFontScale != resources.configuration.fontScale
        if (isRootLayerInitialized && (densityChanged || fontScaleChanged)) {
            UiDpiUpdater.update(rootLayer, before, resources.displayMetrics, listOf(windowLayer))
            browserPanels.values.forEach { it.updateInactiveDisplayMetrics(before, resources.displayMetrics) }
            fileManagerPanels.values.forEach { it.updateInactiveDisplayMetrics(before, resources.displayMetrics) }
        }
        appliedUiMetrics.setTo(resources.displayMetrics)
        appliedUiFontScale = profile.fontScale
        appliedShellConfiguration = Configuration(resources.configuration)
        layoutMetricsCache = AdaptiveDesktopMetrics.from(this)
        embeddedSessions.values.forEach { it.updateDisplayProfile(profile.densityDpi, profile.fontScale) }
        browserPanels.values.toList().forEach { it.updateDisplayProfile(profile) }
        webAppPanels.values.toList().forEach { it.updateDisplayProfile(profile) }
        if (densityChanged || fontScaleChanged) officePanels.values.forEach { it.refreshDisplayProfile() }
        if (densityChanged || fontScaleChanged) agentPanels.values.forEach { it.refreshDisplayProfile() }
        if (densityChanged || fontScaleChanged) desktopAppWidgetController?.onConfigurationChanged()
        Log.i("AndroiddesktopScale", "profile=${profile.mode} density=${profile.densityDpi} fontScale=${profile.fontScale} activityRetained=true")
    }
}

internal fun MainActivity.DesktopHost.applySystemBarVisibility(value: DesktopCustomization) {
    with(hostActivity) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            if (fullscreenFront && value.displayMode == DesktopDisplayMode.Desktop) {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
                return@apply
            }
            if (value.displayMode == DesktopDisplayMode.Android) {
                if (value.takeOverNavigation && !barsState.chromeSuppressedByShell) {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    show(WindowInsetsCompat.Type.statusBars())
                    hide(WindowInsetsCompat.Type.navigationBars())
                } else {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                    show(WindowInsetsCompat.Type.systemBars())
                }
                return@apply
            }
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
            if (value.hideSystemStatusBar) {
                hide(WindowInsetsCompat.Type.statusBars())
            } else {
                show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }
}

private fun MainActivity.DesktopHost.onWallpaperMonetSeedChanged(seedArgb: Int) {
    with(shellLayoutState) {
        with(hostActivity) {
            if (customization.displayMode != customizationStore.displayMode() || customization.wallpaperColorSeedArgb == seedArgb) return
            customization = customization.copy(wallpaperColorSeedArgb = seedArgb)
            customizationStore.save(customization)
            if (customization.colorSource != DesktopColorSource.Wallpaper || wallpaperThemeRecreatePosted || isFinishing || isDestroyed) return
            wallpaperThemeRecreatePosted = true
            rootLayer.post {
                if (!isFinishing && !isDestroyed) recreate()
            }
        }
    }
}

internal fun MainActivity.DesktopHost.applyDesktopCustomization(updated: DesktopCustomization) = with(hostActivity) { applyDesktopCustomization(updated, true) }

internal fun MainActivity.DesktopHost.applyDesktopCustomization(updated: DesktopCustomization, requestDesktopAuthorization: Boolean) {
    with(hostActivity) {
        val profile = GlobalUiScale.profile(platformContext, updated.displayMode)
        if (isRootLayerInitialized && (appliedUiMetrics.densityDpi != profile.densityDpi || appliedUiFontScale != profile.fontScale)) {
            displayModeTransition.change { applyUiDisplayProfile(profile); applyDesktopCustomizationNow(updated, requestDesktopAuthorization) }
        } else {
            // A newer change can return to the currently applied profile while an
            // older PixelCopy request is still pending. Invalidate that old apply.
            if (isRootLayerInitialized) displayModeTransition.dispose()
            applyDesktopCustomizationNow(updated, requestDesktopAuthorization)
        }
    }
}

private fun MainActivity.DesktopHost.applyDesktopCustomizationNow(updated: DesktopCustomization, requestDesktopAuthorization: Boolean) {
    with(shellLayoutState) {
        with(hostActivity) {
            val previous = customization
            DesktopAppearance.apply(updated)
            Material3Tokens.surfaces = updated.surfaces
            DesktopTypography.configure(updated.fonts)
            val colorSchemeChanged = previous.themeMode != updated.themeMode ||
                previous.colorScheme != updated.colorScheme ||
                (updated.colorSource == DesktopColorSource.Wallpaper && previous.wallpaperColorSeedArgb != updated.wallpaperColorSeedArgb) ||
                previous.colorSource != updated.colorSource ||
                (updated.colorSource == DesktopColorSource.Custom && previous.customColorSeedArgb != updated.customColorSeedArgb)
                            val displayModeChanged = previous.displayMode != updated.displayMode
            val windowModeChanged = previous.windowMode != updated.windowMode
            val titleBarEffectsChanged = previous.windowChromeStyle != updated.windowChromeStyle ||
                previous.windowTitleBarHeightDp != updated.windowTitleBarHeightDp ||
                previous.windowTitleBarBlurEnabled != updated.windowTitleBarBlurEnabled ||
                previous.windowTitleBarBlurRadiusDp != updated.windowTitleBarBlurRadiusDp ||
                previous.windowTitleBarReflectionEnabled != updated.windowTitleBarReflectionEnabled
            val wallpaperChanged = previous.wallpaperMode != updated.wallpaperMode ||
                previous.wallpaperUris != updated.wallpaperUris ||
                previous.wallpaperActiveUri != updated.wallpaperActiveUri ||
                previous.wallpaperRotationEnabled != updated.wallpaperRotationEnabled ||
                previous.wallpaperRotationUris != updated.wallpaperRotationUris ||
                previous.wallpaperDayNightEnabled != updated.wallpaperDayNightEnabled ||
                previous.wallpaperDayUris != updated.wallpaperDayUris ||
                previous.wallpaperNightUris != updated.wallpaperNightUris ||
                previous.wallpaperDayStartHour != updated.wallpaperDayStartHour ||
                previous.wallpaperNightStartHour != updated.wallpaperNightStartHour ||
                previous.wallpaperUrl != updated.wallpaperUrl ||
                previous.wallpaperRefreshMinutes != updated.wallpaperRefreshMinutes
            val wallpaperRenderingChanged = previous.wallpaperVideoNativeRate != updated.wallpaperVideoNativeRate ||
                previous.wallpaperTargetFps != updated.wallpaperTargetFps ||
                previous.wallpaperAntiAlias != updated.wallpaperAntiAlias ||
                previous.wallpaperBlurRadiusDp != updated.wallpaperBlurRadiusDp ||
                previous.wallpaperScaleMode != updated.wallpaperScaleMode
            val languageChanged = previous.interfaceLanguage != updated.interfaceLanguage
            val previousBuiltins = if (languageChanged) builtinDesktopApps() else emptyList()
            val nextLauncher = WindowAppearanceStore(hostActivity).region(SurfaceArea.Launcher, updated)
            val launcherChanged = nextLauncher != launcherLook || languageChanged || displayModeChanged || previous.launcherPresentation != updated.launcherPresentation ||
                previous.launcherLayoutMode != updated.launcherLayoutMode ||
                previous.launcherColumns != updated.launcherColumns ||
                previous.launcherRows != updated.launcherRows ||
                previous.launcherIconSizeDp != updated.launcherIconSizeDp ||
                previous.launcherShowLabels != updated.launcherShowLabels ||
                previous.launcherSurfaceStyle != updated.launcherSurfaceStyle ||
                previous.surfaces.backgroundOpacity != updated.surfaces.backgroundOpacity ||
                previous.surfaces.blurEnabled != updated.surfaces.blurEnabled ||
                previous.surfaces.wallpaperOnly != updated.surfaces.wallpaperOnly ||
                previous.launcherBlurRadiusDp != updated.launcherBlurRadiusDp ||
                previous.launcherWindowWidthDp != updated.launcherWindowWidthDp ||
                previous.launcherWindowHeightDp != updated.launcherWindowHeightDp
            launcherLook = nextLauncher
            val launcherWasVisible = launcherChanged && isLauncherPanelInitialized && launcherPanel.visibility == View.VISIBLE
            val launcherPageBeforeRebuild = if (launcherChanged && isLauncherPagerInitialized) launcherPager.currentItem else 0
            val launcherListPositionBeforeRebuild = if (launcherChanged && isLauncherListInitialized) launcherList.firstVisiblePosition else 0
            val desktopGridChanged = previous.desktopColumns != updated.desktopColumns ||
                previous.desktopRows != updated.desktopRows
            // 全图标纯色模式：所有图标解析器读同一个全局开关，切换后由下方 post 重刷一遍图标。
            val iconStyleChanged = MonochromeIconTint.setEnabled(updated.monochromeIcons, updated.contentOnlyIcons) ||
                previous.monochromeIcons != updated.monochromeIcons ||
                previous.contentOnlyIcons != updated.contentOnlyIcons || previous.appIconShape != updated.appIconShape
            if (iconStyleChanged) dockSharedIconBitmaps.clear()
            val iconThemeChanged = previous.iconTheme != updated.iconTheme
            customization = updated
            if (previous.resizeTrigger != updated.resizeTrigger) {
                columnViews.values.forEach { (it as? BorderlessDesktopWindow)?.applyWindowRegions(updated) }
                if (previous.copy(resizeTrigger = updated.resizeTrigger) == updated) return
            }
            if (previous.launcherScrollBlurSuspensionEnabled && !updated.launcherScrollBlurSuspensionEnabled) {
                restoreLauncherScrollBlur()
            }
            if (previous.windowPinEnabled && !updated.windowPinEnabled) windowManagementState.pinnedWindows.clear()
            if (previous.windowAspectRatioEnabled && !updated.windowAspectRatioEnabled) {
                columnViews.values.forEach { (it as? BorderlessDesktopWindow)?.setLockedAspect(null) }
            }
            if (previous.windowInteractiveResizePreview && !updated.windowInteractiveResizePreview) {
                embeddedSessions.values.forEach { it.endInteractiveResize() }
            }
            if (previous.windowDensityPreservedOnExpansion != updated.windowDensityPreservedOnExpansion) {
                embeddedSessions.values.forEach { it.setDensityPreservationEnabled(updated.windowDensityPreservedOnExpansion) }
            }
            if (previous.fastWindowRestore != updated.fastWindowRestore) {
                embeddedSessions.values.forEach { it.fastWindowRestore = updated.fastWindowRestore }
            }
            windowManagementState.spaces.setLeadingEmpty(updated.workspaceAboveFirst)
            if (!updated.workbenchEnabled && previous.workbenchEnabled) voyageWorkbench?.close()
            if (previous.desktopCardsEnabled != updated.desktopCardsEnabled && isDesktopWidgetLayerInitialized) {
                desktopWidgetLayer.visibility = if (updated.desktopCardsEnabled) View.VISIBLE else View.GONE
            }
            if (colorSchemeChanged) {
                wallpaperHost.setBackgroundColor(Material3Tokens.Background)
                ShellSession.record(ShellEvent.Theme)
            }
            if (windowModeChanged || previous.columnLayout != updated.columnLayout) ShellSession.record(ShellEvent.Layout)
            if (wallpaperChanged) ShellSession.record(ShellEvent.Wallpaper)
            if (iconThemeChanged) applyIconTheme()
            if (isRootLayerInitialized) (rootLayer as? DesktopPointerRoot)?.configure(updated.cursor)
            val revision = WindowAppearanceStore(hostActivity).revision()
            val backdropChanged = previous.surfaces != updated.surfaces || colorSchemeChanged || revision != windowAppearanceRevision
            windowAppearanceRevision = revision
            if (backdropChanged) {
                fileManagerPanels.values.forEach { it.applyBackdrop(updated.surfaces) }
                (desktopLayer.getChildAt(0) as? DesktopSelectionBackdrop)?.refreshStyle()
                settingsPanels.values.forEach { it.applyBackdrop(updated.surfaces) }
            }
            if (backdropChanged || previous.terminalAppearance() != updated.terminalAppearance()) {
                columnViews.values.forEach { (it as? BorderlessDesktopWindow)?.updateBackdrop?.invoke(updated) }
            }
            if (previous.dockMinimizeLiveRefresh != updated.dockMinimizeLiveRefresh) scheduleDockPreviewRefresh()
            if (isNiriManagerInitialized && (previous.unfocusedWindowFps != updated.unfocusedWindowFps ||
                previous.unfocusedWindowDelaySeconds != updated.unfocusedWindowDelaySeconds ||
                previous.minimizedWindowReleaseSeconds != updated.minimizedWindowReleaseSeconds)
            ) {
                applyWorkspaceResources(niriManager.snapshot())
            }
            if (!displayModeChanged && previous.mobileCoreWindows != updated.mobileCoreWindows) {
                updateMobileHostedWindows(updated.displayMode == DesktopDisplayMode.Android)
                if (updated.mobileCoreWindows) rootLayer.post { requestDesktopModeAuthorization() }
                else updateCoreStatusUi(true, getString(R.string.android_desktop_core_not_required), "ANDROID")
            }
            if (displayModeChanged) {
                shortcuts = shortcutStore.load()
                eightbitlab.com.blurview.StudioProfile.switchMode(hostActivity)
                if (isDesktopItemHostInitialized) desktopItemHost.endMobileSelection()
                desktopLayer.isClickable = updated.displayMode == DesktopDisplayMode.Android
                if (updated.displayMode == DesktopDisplayMode.Android) voyageWorkbench?.close()
                if (isToolsPanelInitialized) {
                    (toolsPanel.parent as? ViewGroup)?.removeView(toolsPanel)
                    toolsPanel = buildToolsPanel()
                    rootLayer.addView(toolsPanel)
                }
                updateMobileHostedWindows(updated.displayMode == DesktopDisplayMode.Android)
                if (isDesktopItemHostInitialized) {
                    desktopItemHost.switchProfile(desktopItemProfile(updated.displayMode))
                    if (updated.displayMode == DesktopDisplayMode.Desktop) seedOnboardingDesktopIfPending()
                }
                if ((updated.displayMode == DesktopDisplayMode.Desktop || updated.mobileCoreWindows) && requestDesktopAuthorization) {
                    rootLayer.post { requestDesktopModeAuthorization() }
                } else if (updated.displayMode == DesktopDisplayMode.Android && !updated.mobileCoreWindows) {
                    toggleWirelessGuide(false, refresh = false)
                    updateCoreStatusUi(true, getString(R.string.android_desktop_core_not_required), "ANDROID")
                }
            }
            if (windowModeChanged) {
                niriManager.setAllFloating(updated.windowMode == DesktopWindowMode.Freeform)
            }
            if (colorSchemeChanged) wallpaperThemeRecreatePosted = true
            applyRuntimeCustomization(updated)
            if (isNiriManagerInitialized && isWindowLayerInitialized &&
                (previous.focusRing != updated.focusRing || displayModeChanged || colorSchemeChanged)) {
                syncFocusRing(niriManager.snapshot())
                windowLayer.invalidate()
            }
            if (previous.pointerFocus != updated.pointerFocus || displayModeChanged) {
                windowManagementState.pointer.reset()
            }
            if (isNiriManagerInitialized && previous.columnLayout != updated.columnLayout) {
                val layout = updated.columnLayout
                niriManager.configure(layout, dp(layout.gap))
                windowManagementState.spaces.viewportOffsets.clear()
                if (isWindowLayerInitialized && columnViews.isNotEmpty()) {
                    applyWorkspaceState(niriManager.snapshot())
                }
            }
            if (languageChanged) {
                refreshInterfaceLanguage(previousBuiltins)
                settingsPanels.values.toList().forEach { it.refreshFromStore() }
            }
            if (previous.mobileFileSplit != updated.mobileFileSplit) {
                fileManagerPanels.values.forEach { it.applySplitPreference(updated.mobileFileSplit) }
            }
            if (previous.windowRadiusDp != updated.windowRadiusDp) {
                columnViews.values.filterIsInstance<BorderlessDesktopWindow>().forEach {
                    it.setWindowCorners(updated.windowRadiusDp)
                }
                if (isNiriManagerInitialized) syncFocusRing(niriManager.snapshot())
            }
            if (backdropChanged || previous.launchBackgroundBlur != updated.launchBackgroundBlur) {
                embeddedSessions.values.forEach { it.updateStartupBlur(updated.surfaces.blurEnabled) }
            }
            if (titleBarEffectsChanged || backdropChanged) {
                columnViews.values.forEach { view ->
                    if (view !is BorderlessDesktopWindow) return@forEach
                    view.setWindowChrome(updated.windowChromeStyle, updated.windowTitleBarHeightDp)
                    view.applyWindowRegions(updated)
                }
            }
            if (workspaceStarted) syncCoreWorkspaceVisibility()
            if (wallpaperChanged && isWallpaperControllerInitialized) {
                wallpaperController.apply(updated, updated.wallpaperRenderSettings())
            } else if (wallpaperRenderingChanged && isWallpaperControllerInitialized) {
                wallpaperController.setRenderSettings(updated.wallpaperRenderSettings())
            }
            if (!wallpaperChanged && isWallpaperControllerInitialized && (previous.wallpaperCrossfadeMs != updated.wallpaperCrossfadeMs ||
                    previous.wallpaperTransitions != updated.wallpaperTransitions)) {
                wallpaperController.updateTransitions(updated)
            }
            if (colorSchemeChanged) {
                recreate()
                return
            }
            rootLayer.post {
                rebuildDesktopChrome()
                applyWindowManagementMode(animated = true)
                if (iconStyleChanged && !iconThemeChanged) {
                    iconPreloader.invalidate(iconCache.keys.toList())
                    scheduleLauncherIconRefresh()
                }
                if (desktopGridChanged && isDesktopItemHostInitialized) {
                    desktopItemHost.applyGrid()
                }
                            if (launcherChanged) {
                    launcherRenderedGeneration = -1
                    launcherRenderedQuery = ""
                    if (isLauncherPanelInitialized && launcherPanel.parent === rootLayer) {
                        rootLayer.removeView(launcherPanel)
                    }
                    ensureLauncherPanel()
                    if (isLauncherPagerInitialized && launcherPagedAdapter.itemCount > 0) {
                        launcherPager.setCurrentItem(
                            launcherPageBeforeRebuild.coerceIn(0, launcherPagedAdapter.itemCount - 1),
                            false,
                        )
                    }
                    if (isLauncherListInitialized && launcherListAdapter.count > 0) {
                        launcherList.setSelection(launcherListPositionBeforeRebuild.coerceIn(0, launcherListAdapter.count - 1))
                    }
                    if (launcherWasVisible) {
                        launcherPanel.visibility = View.VISIBLE
                        launcherPanel.alpha = 1f
                        launcherPanel.scaleX = 1f
                        launcherPanel.scaleY = 1f
                        applyLauncherBlur(true)
                    }
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.pickDesktopWallpaper(append: Boolean = false) {
    with(shellLayoutState) {
        with(hostActivity) {
            val formats = if (append) BuiltinMediaKind.Image.extensions else BuiltinMediaKind.Image.extensions +
                setOf("mp4", "webm", "mkv", "mov", "m4v", "3gp", "avi", "html", "htm", "xhtml")
            officeFilePicker.openMultiple(getString(R.string.app_file_picker_wallpaper_title), formats, allowEmpty = !append) { sources ->
                if (isFinishing || isDestroyed) return@openMultiple
                fun accept(uris: List<String>) {
                    if (!append) return applyWallpaperSelection(uris)
                    val updated = customization.copy(wallpaperUris = (customization.wallpaperUris + uris).distinct())
                    customizationStore.save(updated)
                    applyDesktopCustomization(updated)
                    settingsPanels.values.toList().forEach { it.refreshFromStore() }
                }
                val request = ++wallpaperPickerGeneration
                if (sources.none { isManagedImportCopy(it.uri) }) {
                    accept(sources.map { it.uri.toString() })
                    return@openMultiple
                }
                CoreIoDispatcher.execute {
                    val imports = mutableListOf<java.io.File>()
                    val result = runCatching {
                        sources.map { source ->
                            if (!isManagedImportCopy(source.uri)) {
                                source.uri.toString()
                            } else {
                                val directory = java.io.File(filesDir, "wallpaper/imports")
                                check(directory.isDirectory || directory.mkdirs()) { "无法创建壁纸目录" }
                                val extension = source.title.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                val target = java.io.File.createTempFile("wallpaper_", ".$extension", directory)
                                imports.add(target)
                                val input = contentResolver.openInputStream(source.uri) ?: error("无法读取 ${source.title}")
                                input.use { stream -> target.outputStream().use { stream.copyTo(it) } }
                                Uri.fromFile(target).toString()
                            }
                        }
                    }
                    if (result.isFailure) imports.forEach { it.delete() }
                    runOnUiThread {
                        if (request != wallpaperPickerGeneration || isFinishing || isDestroyed) {
                            if (result.isSuccess) CoreIoDispatcher.execute { imports.forEach { it.delete() } }
                            return@runOnUiThread
                        }
                        result.onSuccess(::accept).onFailure {
                            DesktopFeedback.show(rootLayer, getString(R.string.app_file_picker_wallpaper_import_failed, it.message.orEmpty()))
                        }
                    }
                }
            }
        }
    }
}

private fun MainActivity.DesktopHost.applyWallpaperSelection(uris: List<String>) {
    with(hostActivity) {
        val otherMode = DesktopDisplayMode.entries.first { it != customization.displayMode }
        val retained = customizationStore.load(otherMode).wallpaperUris
        val removed = customization.wallpaperUris.filterNot { it in uris || it in retained }
        val empty = uris.isEmpty()
        val updated = customization.copy(
            wallpaperMode = if (empty) DesktopWallpaperMode.BuiltIn else DesktopWallpaperMode.Local,
            wallpaperUris = uris,
            wallpaperActiveUri = if (empty) BUILT_IN_WALLPAPER_ID else
                customization.wallpaperActiveUri.takeIf { it in uris } ?: uris.first(),
            wallpaperRotationEnabled = !empty && customization.wallpaperRotationEnabled,
            wallpaperRotationUris = uris,
            wallpaperDayNightEnabled = !empty && customization.wallpaperDayNightEnabled,
            wallpaperDayUris = customization.wallpaperDayUris.filter { it in uris },
            wallpaperNightUris = customization.wallpaperNightUris.filter { it in uris },
        )
        customizationStore.save(updated)
        applyDesktopCustomization(updated)
        settingsPanels.values.toList().forEach { it.refreshFromStore() }
        if (removed.isNotEmpty()) CoreIoDispatcher.execute {
            val directory = java.io.File(filesDir, "wallpaper/imports").canonicalFile
            removed.forEach { value ->
                val uri = Uri.parse(value)
                if (uri.scheme == "file") uri.path?.let { path ->
                    val file = java.io.File(path).canonicalFile
                    if (file.parentFile == directory) file.delete()
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.chooseStartTileImage() {
    with(hostActivity) {
        val prefs = getSharedPreferences("start_tile_images", Context.MODE_PRIVATE)
        val key = prefs.getString("pending", null)
        officeFilePicker.open(
            getString(R.string.start_tile_choose_image),
            BuiltinMediaKind.Image.extensions,
            cancelled = { startTileImages.finishPick(null) },
        ) { source ->
            if (key.isNullOrBlank()) {
                startTileImages.finishPick(null)
                DesktopFeedback.show(rootLayer, getString(R.string.start_tile_image_error))
                return@open
            }
            CoreIoDispatcher.execute {
                val result = runCatching { copyStartTileImage(key, source, prefs) }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    result.onSuccess { startMenuTiles?.refreshImage(it) }
                        .onFailure { DesktopFeedback.show(rootLayer, getString(R.string.start_tile_image_error)) }
                }
            }
        }
    }
}

private fun MainActivity.DesktopHost.copyStartTileImage(
    key: String,
    source: OfficeSource,
    prefs: android.content.SharedPreferences,
): String {
    with(hostActivity) {
        try {
            val directory = java.io.File(filesDir, "start_tile_images")
            check(directory.isDirectory || directory.mkdirs()) { "无法创建磁贴图片目录" }
            val safeKey = key.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.').take(80).ifBlank { "tile" }
            val target = java.io.File(directory, "$safeKey.img")
            val input = contentResolver.openInputStream(source.uri) ?: error("无法读取所选图片")
            input.use { stream -> target.outputStream().use { stream.copyTo(it) } }
            check(target.length() > 0L) { "所选图片为空" }
            check(prefs.edit().putString("$key.uri", Uri.fromFile(target).toString()).remove("pending").commit()) {
                "无法保存磁贴图片"
            }
            return key
        } catch (error: Exception) {
            prefs.edit().remove("pending").apply()
            throw error
        }
    }
}

internal fun MainActivity.DesktopHost.hasDismissibleDesktopOverlay(): Boolean = with(hostActivity) {
    windowManagementState.spaces.overview != null || onboardingOverlay.isShowing() ||
            desktopSystemUi?.hasOpenTopBarPanel() == true ||
            voyageWorkbench?.isOpen() == true ||
            (isLauncherPanelInitialized && launcherPanel.visibility == View.VISIBLE) ||
            (isToolsPanelInitialized && toolsPanel.visibility == View.VISIBLE) ||
            (isScalePanelInitialized && scalePanel.visibility == View.VISIBLE) ||
            (isConsolePanelInitialized && consolePanel.visibility == View.VISIBLE) ||
            startMenuPanel?.visibility == View.VISIBLE
}

internal fun MainActivity.DesktopHost.dismissTopmostDesktopOverlay(): Boolean {
    with(hostActivity) {
        when {
            windowManagementState.spaces.overview != null -> windowManagementState.spaces.overview?.dismiss()
            onboardingOverlay.isShowing() -> onboardingOverlay.back()
            desktopSystemUi?.dismissTopBarPanel() == true -> return true
            voyageWorkbench?.isOpen() == true -> voyageWorkbench?.close()
            isLauncherPanelInitialized && launcherPanel.visibility == View.VISIBLE -> toggleLauncher(false)
            isToolsPanelInitialized && toolsPanel.visibility == View.VISIBLE -> toggleToolsPanel(false)
            isScalePanelInitialized && scalePanel.visibility == View.VISIBLE -> toggleScalePanel(false)
            isConsolePanelInitialized && consolePanel.visibility == View.VISIBLE -> toggleConsolePanel(false)
            startMenuPanel?.visibility == View.VISIBLE -> toggleStartMenu(false)
            else -> return false
        }
        return true
    }
}
