package io.github.androiddesktop

import kotlin.math.roundToInt

import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.net.Uri
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.OfficeFamily
import io.github.androiddesktop.office.SelfOfficeFormats
import io.github.androiddesktop.office.SelfOfficeWindowPanel
import io.github.androiddesktop.files.FileFormatRegistry
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.BuiltinMediaPanels
import io.github.androiddesktop.media.MediaStartPanel
import io.github.androiddesktop.media.NativeTextEditorPanel
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.androiddesktop.browser.BrowserTabTransfer
import io.github.androiddesktop.files.TabbedFileManagerPanel
import io.github.androiddesktop.files.FileTabTransfer
import io.github.androiddesktop.ide.IdePanel
import org.json.JSONObject


internal fun MainActivity.DesktopHost.addWindow(
    requestedApp: DesktopApp,
    mode: DisplayMode,
    note: String,
    allowDuplicate: Boolean = false,
    browserInitialTab: BrowserTabTransfer? = null,
    launchOriginRect: RectF? = null,
    fileInitialTab: FileTabTransfer? = null,
    officeInitial: OfficeSource? = null,
    officeCreate: String? = null,
    mediaInitial: Pair<Uri, String>? = null,
    webAppEntry: String? = null,
    initialDocument: DesktopDocumentRequest? = null,
    scratchpad: Boolean = false,
    restored: RestoredSurface? = null,
    archiveInitial: io.github.androiddesktop.files.ArchiveLaunch? = null,
) {
    with(hostActivity) {
        val openRequestedAt = SystemClock.uptimeMillis()
        val app = if (officeInitial == null && officeCreate == null && mediaInitial == null) {
            builtinDisplayApp(requestedApp)
        } else requestedApp
        if (app.packageName.isBlank()) return
        val builtInFiles = isFileManagerApp(app)
        val builtInSettings = isSettingsApp(app)
        val builtInBrowser = isBrowserApp(app)
        val builtInOffice = isOfficeApp(app)
        val builtInMedia = mediaKind(app) != null
        // The per-tool flags above select the panel; this one decides hosted-window versus external
        // app. Keeping them separate means a tool added later is hosted by prefix without also
        // needing a line in a hand-written list.
        val builtIn = isHostedToolApp(app)
        if (!builtIn) lastTargetPackage = app.packageName

        val existingWindowId = if (allowDuplicate) {
            null
        } else {
            val openWindows = buildString {
                windowApps.forEach { (id, existingApp) ->
                    if (columnViews.containsKey(id) && id !in closingWindowIds && id != windowManagementState.spaces.scratchpadId) {
                        append(id).append('\t').append(existingApp.instanceKey).append('\n')
                    }
                }
            }
            DesktopCoreNative.desktopSingleInstanceWindowId(app.instanceKey, openWindows).takeIf { it > 0 }
        }
        if (existingWindowId != null) {
            focusColumn(existingWindowId)
            toggleLauncher(false)
            updateConsole("复用已打开应用 · package=${app.packageName} · windowId=$existingWindowId")
            return
        }


        val id = windowSeq++
        val fitMedia = mediaInitial != null && customization.displayMode == DesktopDisplayMode.Desktop &&
            (mediaKind(app) == BuiltinMediaKind.Image || mediaKind(app) == BuiltinMediaKind.Video)
        val cascadeIndex = columnViews.size
        val tornBounds = browserInitialTab?.dragBounds ?: fileInitialTab?.dragBounds
        val initialBounds = tornBounds ?: restored?.floatingBounds ?: if (scratchpad) {
            windowManagementState.spaces.scratchpadId = id
            val inset = windowLayer.width / 10
            Rect(inset, dp(12), windowLayer.width - inset, windowLayer.height * 3 / 5)
        } else if (customization.displayMode == DesktopDisplayMode.Desktop &&
            (fitMedia || customization.windowMode == DesktopWindowMode.Freeform)) {
            preferredWindowBounds(app, cascadeIndex)
        } else defaultInitialFloatingBounds(app, cascadeIndex)
        val state = niriManager.addWindow(
            id = id,
            app = app,
            initialFloatingBounds = initialBounds,
            openFloating = tornBounds != null || fitMedia || scratchpad || restored?.floatingBounds != null || customization.windowMode == DesktopWindowMode.Freeform,
            // Keep settings in the narrowest preset that still fits the 800dp Nexus layout.
            width = when {
                customization.windowMode != DesktopWindowMode.Rules -> null
                isAgentApp(app) -> NiriColumnWidth.Full
                builtInSettings -> {
                    val available = windowLayer.width - dp(18)
                    val minimum = dp(800 + 18)
                    when {
                        available / 2 >= minimum -> NiriColumnWidth.Half
                        available * 2 / 3 >= minimum -> NiriColumnWidth.TwoThirds
                        else -> NiriColumnWidth.Full
                    }
                }
                else -> NiriColumnWidth.Half
            },
        )
        val effectiveMode = if (builtIn) DisplayMode.PlaceholderSurface else mode
        val window = DesktopWindow(id, app, Rect(initialBounds), effectiveMode, note)
                desktopWindows[id] = window
        windowApps[id] = app
        if (builtInBrowser && browserInitialTab != null) pendingBrowserTabs[id] = browserInitialTab
        if (builtInFiles && fileInitialTab != null) pendingFileTabs[id] = fileInitialTab
        if (builtInOffice && officeInitial != null) {
            pendingOfficeSources[id] = officeInitial
            if (!isManagedImportCopy(officeInitial.uri)) officeSourceKeys[id] = SelfOfficeFormats.sourceKey(officeInitial)
        }
        if (builtInMedia && mediaInitial != null) pendingMediaSources[id] = mediaInitial
        if (builtInOffice && officeCreate != null) pendingOfficeCreates[id] = officeCreate
        // 需求 16：本地 Web 应用入口必须挂在 addWindow 真正分配的 id 上。
        if (webAppEntry != null) pendingWebAppEntries[id] = webAppEntry
        val view = buildColumnView(window, initialDocument, openRequestedAt, restored, archiveInitial)
        attachManagedWindow(id, view, initialBounds)
        if (customization.displayMode == DesktopDisplayMode.Android && (builtIn || customization.mobileCoreWindows)) {
            setMobileHostedFullscreen(id, view, true)
        }
        if (restored != null) return

        // applyWorkspaceState updates the dock once, after the final geometry is known.
        // Opening motion cancels bounds motion, so settle this new frame before animating its entrance.
        applyWorkspaceState(state, openingWindowId = id)
        if (workspaceStarted && tornBounds == null) animateWindowOpen(view, launchOriginRect)

        updateConsole(
            when {
                builtInSettings -> "== 设置 ==\nwindowId=$id\nDock / DockFinder / Start menu / taskbar customization\n\n${niriManager.describe()}"
                                builtInFiles -> "== 文件管理器 ==\nwindowId=$id\nAndroid/data backend=Shizuku/Sui restricted user-service\n\n${niriManager.describe()}"
                builtInBrowser -> "== 浏览器 ==\nwindowId=$id\nAndroid system WebView · native home · isolated tabs\n\n${niriManager.describe()}"
                else -> corePlanner.sessionBlueprint(app.packageName, initialBounds) + "\n" + niriManager.describe()
            }
        )
    }
}

internal fun EmbeddedAppSurfaceView.keymapOverlay(): KeymapOverlayView? {
    val surface = parent as? FrameLayout ?: return null
    return (0 until surface.childCount).firstNotNullOfOrNull { surface.getChildAt(it) as? KeymapOverlayView }
}

internal fun MainActivity.DesktopHost.reloadKeymaps() {
    embeddedSessions.values.forEach { it.keymapOverlay()?.reload() }
}

internal fun MainActivity.DesktopHost.notifyHegimiSettingsChanged(updated: DesktopCustomization) {
    applyDesktopCustomization(updated)
    settingsPanels.values.toList().forEach { it.refreshFromStore() }
}

private fun MainActivity.DesktopHost.buildColumnView(
    window: DesktopWindow,
    initialDocument: DesktopDocumentRequest?,
    openRequestedAt: Long,
    restored: RestoredSurface?,
    archiveInitial: io.github.androiddesktop.files.ArchiveLaunch?,
): BorderlessDesktopWindow {
    with(hostActivity) {
        val surface = HostedAppSurface(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Material3Tokens.Surface) }
            clipToOutline = true
        }
                val targetPackage = window.app.packageName.trim()
        if (isSettingsApp(window.app)) {
            surface.background.alpha = 0
            val panel = DesktopSettingsPanel(
                context = this,
                store = customizationStore,
                onCustomizationChanged = { updated -> applyDesktopCustomization(updated) },
                onCursorPreview = { (rootLayer as? DesktopPointerRoot)?.configure(it) },
                onPickWallpaper = { pickDesktopWallpaper() },
                onAddWallpaper = { pickDesktopWallpaper(append = true) },
                onExtractWallpaper = { wallpaperController.currentImageSeed() },
                onManageWorkspaces = { showWorkspaceManager(this, windowManagementState.spaces) },
                onWindowAdaptation = ::updateWindowAdaptation,
                onManagePlugins = {
                    withWebAgent { it.showPluginManager() }.onFailure {
                        DesktopFeedback.show(rootLayer, desktopText("无法打开插件管理器"))
                    }
                },
                onSelectPlugin = { selected ->
                    officeFilePicker.open(desktopText("选择插件包"), setOf("json", "zip")) { source ->
                        selected(source.uri, source.title)
                    }
                },
                onPluginHost = {
                    runCatching {
                        agentPanels.entries.firstOrNull {
                            it.key !in closingWindowIds && columnViews.containsKey(it.key)
                        }?.value ?: run {
                            lateinit var opened: NekoAgentPanel
                            withWebAgent { opened = it }.getOrThrow()
                            opened
                        }
                    }
                },
                onAddDesktopWidget = { type -> desktopWidgetHost.add(type) },
                onShowAppWidgetPicker = { desktopAppWidgetController?.showPicker() },
                shortcutStore = shortcutStore,
                onShortcutsChanged = {
                    shortcuts = shortcutStore.load()
                    rebuildDesktopChrome()
                },
                dialogHost = this,
                onManageFileApplications = fileApplicationRouter::addSettings,
                onPickAvatar = { deliver ->
                    officeFilePicker.open("选择头像", BuiltinMediaKind.Image.extensions) { image -> deliver(image.uri.toString()) }
                },
                mobileBuiltinApps = ::builtinDesktopApps,
                onMobileBuiltinVisibilityChanged = ::refreshMobileBuiltinVisibility,
                onAddMobileBuiltin = ::addLauncherAppToDesktop,
            )
            settingsPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (window.app.packageName == ARCHIVE_PACKAGE) {
            val panel = io.github.androiddesktop.files.ArchivePanel(
                this, fileManagerController, archiveInitial, ::openFileDocument,
            )
            archivePanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (isFileManagerApp(window.app)) {
            val panel = TabbedFileManagerPanel(
                activity = this,
                controller = fileManagerController,
                dialogHost = this,
                initialTab = pendingFileTabs.remove(window.id),
                onDetachTab = { transfer ->
                    addWindow(requestedApp = fileManagerApp(), mode = DisplayMode.PlaceholderSurface,
                        note = "文件标签拖出窗口", allowDuplicate = true, fileInitialTab = transfer,
                        launchOriginRect = launchOriginInRoot(transfer.launchOriginRect))
                },
                onCloseWindow = { removeColumn(window.id) },
                onMessage = { message -> updateConsole(message) },
                onOpenFile = ::openFileDocument,
            )
            surface.background.alpha = 0
            fileManagerPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
                } else if (isBrowserApp(window.app)) {
            val panel = createDesktopBrowser(
                window.id, pendingBrowserTabs.remove(window.id),
                share = { source -> withWebAgent { it.showWebAppDraft(source) } },
                manage = { withWebAgent { it.showPluginManager() } },
                invalidate = { id, instance ->
                    agentPanels.values.toList().forEach { it.invalidateWebAppSource(id, instance) }
                },
                close = { removeColumn(window.id) },
            )
            browserPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (isOfficeApp(window.app)) {
            val source = pendingOfficeSources.remove(window.id)
            val family = if (window.app.packageName == internalSpreadsheetPackage) OfficeFamily.Spreadsheet else OfficeFamily.Text
            val panel = SelfOfficeWindowPanel(this, this, source,
                onOpen = { officeFilePicker.open("打开文档", if (family == OfficeFamily.Spreadsheet) SelfOfficeFormats.spreadsheetExtensions else SelfOfficeFormats.textExtensions) { source -> openOfficeDocument(source.uri, source.title) } },
                onSaveAs = { editor, file, title ->
                    officeFilePicker.save(title, file.extension, cancelled={ editor.cancelExport(file) }) { target -> editor.completeExport(file, target) }
                },
                onPickImage = { _, done -> officeFilePicker.open(
                    "插入图片",
                    setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg"),
                    cancelled = { done(null) },
                ) { source -> done(source.uri) } },
                onSourceChanged = { source, title ->
                    if (source == null) officeSourceKeys.remove(window.id)
                    else officeSourceKeys[window.id] = SelfOfficeFormats.sourceKey(source)
                    updateBuiltinWindowTitle(window.id, title)
                },
                initialImportCopy = source?.uri?.let(::isManagedImportCopy) == true,
                family = family,
                initialCreate = pendingOfficeCreates.remove(window.id),
                onOtherFamilyCreate = { format -> addWindow(spreadsheetApp(), DisplayMode.PlaceholderSurface, "表格", allowDuplicate = true, officeCreate = format) },
                onOtherFamilyOpen = { selected -> openOfficeDocument(selected.uri, selected.title) })
            officePanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (mediaKind(window.app) != null) {
            val kind = requireNotNull(mediaKind(window.app))
            val source = pendingMediaSources.remove(window.id)
            val panel = if (source == null) MediaStartPanel(
                this,
                kind,
                window.app.label,
                dialogs = this,
                onOpen = {
                    // 需求 09：文本应用同时可选 Office/PDF，文本进文本编辑器，其余交给统一文件路由。
                    val document = kind == BuiltinMediaKind.Text
                    val extensions = if (document) kind.extensions + FileFormatRegistry.readableDocumentExtensions else kind.extensions
                    officeFilePicker.open("打开${mediaApp(kind).label}", extensions) { selected ->
                        if (document && FileFormatRegistry.extension(selected.title) !in kind.extensions) {
                            fileApplicationRouter.open(selected.uri, selected.title)
                        } else {
                            openBuiltinMedia(kind, selected.uri, selected.title)
                        }
                    }
                },
            ) else BuiltinMediaPanels.create(this, this, source.first, source.second, kind,
                onSaveAs = { editor, name -> officeFilePicker.save(name, cancelled={ editor.cancelSaveAs() }) { target -> editor.completeSaveAs(target) } },
                onSaveImageCopy = { editor, name ->
                    officeFilePicker.save(name, cancelled={ editor.cancelSaveCopySelection() }) { target -> editor.completeSaveCopy(target) }
                },
                onPickVideoClip = { selected ->
                    officeFilePicker.open(getString(R.string.media_pick_video_clip), BuiltinMediaKind.Video.extensions) { clip ->
                        selected(clip.uri, clip.title)
                    }
                },
                onPickVideoExportTarget = { name, selected ->
                    officeFilePicker.save(name, cancelled={
                        (mediaPanels[window.id] as? io.github.androiddesktop.media.NativeMediaPlayerPanel)?.cancelExportSelection()
                    }, selected=selected)
                })
            if (panel is NativeTextEditorPanel) {
                panel.onSourceChanged = { title -> updateBuiltinWindowTitle(window.id, title) }
                if (source != null && isManagedImportCopy(source.first)) panel.requireSaveAs()
            }
            mediaPanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage == capturePackage) {
            surface.addView(DesktopCapturePanel(
                this,
                rootLayer,
                windows = {
                    columnViews.entries.asSequence().filter { it.key !in minimizedWindowIds && it.key !in closingWindowIds && it.value.visibility == View.VISIBLE }
                        .sortedWith(compareBy<Map.Entry<Int, View>> { it.value.z }.thenBy { windowLayer.indexOfChild(it.value) })
                        .map { (id, view) -> DesktopCapturePanel.WindowTarget(id, windowApps[id]?.label.orEmpty(), view) }.toList()
                },
                onRecordingTargetChanged = { status ->
                    val recordings = barsState.recordings
                    if (status == null) recordings.remove(window.id) else recordings[window.id] = status
                    desktopSystemUi?.updateRecording(recordings.values.lastOrNull())
                    onRecordingWindowChanged(status?.targetId)
                },
            ), FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage == aswPackage) {
            surface.addView(AswPanel(this, aswRuntime, onOpen = ::openAswSession,
                onRegister = { app -> registerAswApp(app) },
                onPickInstaller = { deliver ->
                    officeFilePicker.open("选择 Windows 安装文件", setOf("exe", "msi")) { source ->
                        deliver(source.uri)
                    }
                }), FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage == aswWindowPackage) {
            val session = requireNotNull(pendingAswSessions.remove(window.id))
            aswSessions[window.id] = session
            session.onExit { if (!isFinishing && !isDestroyed && window.id in columnViews && window.id !in closingWindowIds) removeColumn(window.id) }
            val view = AswRfbView(this, session)
            aswViews[window.id] = view
            surface.addView(view, FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage == remoteHostPackage) {
            surface.addView(RemoteHostPanel(this, ::openRemoteWindow), FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage == remoteWindowPackage) {
            val remote = requireNotNull(pendingRemoteWindows.remove(window.id))
            val view = RemoteHostWindowView(this, remote.id)
            remoteHostViews[window.id] = view
            surface.addView(view, FrameLayout.LayoutParams(-1, -1))
        } else if (isMarketApp(window.app)) {
            // 需求 16：自有应用市场（静态仓库 index.json → 本地解析 → 一键安装）。
            val panel = AppMarketPanel(
                context = this,
                onStatus = { message -> updateConsole(message) },
                onOpenWebApp = { name, entry -> openWebAppWindow(name, entry) },
                onInstallApk = ::installDesktopApkIfDesktop,
                onOpenAndroidApp = ::openInstalledMarketApp,
                // 需求 16：市场“已安装”区可把 Web 应用真正添加到桌面。
                onRequestRegisterDesktopApp = { name, entryPath ->
                    val added = if (isDesktopItemHostInitialized) {
                        desktopItemHost.addFileReference(entryPath, name)
                    } else false
                    DesktopFeedback.show(
                        rootLayer,
                        if (added) "已添加到桌面：$name" else "添加到桌面失败：桌面网格已满",
                    )
                },
            )
            marketPanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (isTerminalApp(window.app)) {
            // 需求 18：独立命令行 / 终端应用。
            val panel = TerminalPanel(
                context = this,
                bus = shellCommandBus,
                initialAppearance = customization.terminalAppearance(),
            )
            terminalPanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
            // The managed frame applies the terminal tint once both background layers exist.
        } else if (isAgentApp(window.app)) {
            HegimiDesktopSettings.attach(this@buildColumnView)
            // 需求 19：NEKO AGENT 智能体应用（工具链复用终端命令总线）。
            val panel = NekoAgentPanel(
                openConversation = { thread ->
                    val before = agentPanels.keys.toSet()
                    addWindow(agentApp(), DisplayMode.PlaceholderSurface, "独立对话窗口", allowDuplicate = true)
                    val opened = agentPanels.entries.firstOrNull { it.key !in before }?.value
                    checkNotNull(opened) { "无法创建独立的对话窗口" }.openThread(thread)
                },
                context = this,
                bus = shellCommandBus,
                configStore = NekoAgentConfigStore(this),
                browserFactory = HegimiBrowserFactory { close, share, manage, invalidate ->
                    createDesktopBrowser(window.id, null, share, manage, invalidate, close)
                },
                workspace = agentWorkspace,
                onStatus = { message -> updateConsole(message) },
                onPickVideo = { deliver ->
                    officeFilePicker.open("选择 MP4 视频壁纸", setOf("mp4"),
                        cancelled = { deliver(null, null) }) { video -> deliver(video.uri, video.title) }
                },
                onPickImage = { deliver ->
                    officeFilePicker.open("选择图片", BuiltinMediaKind.Image.extensions,
                        cancelled = { deliver(null, null) }) { image -> deliver(image.uri, image.title) }
                },
                onPickFile = { deliver ->
                    officeFilePicker.open("选择预览文件", HegimiFilePreviewPlugin.extensions,
                        cancelled = { deliver(null, null) }) { file -> deliver(file.uri, file.title) }
                },
                onPickPlugin = { deliver ->
                    runCatching {
                        officeFilePicker.open("选择插件", setOf("json", "zip")) { source ->
                            deliver(source.uri)
                        }
                    }.onFailure {
                        updateConsole("无法打开插件文件选择器：${it.message}")
                    }
                },
                onPickChatgptAuth = { deliver ->
                    officeFilePicker.open("选择 ChatGPT 授权文件", setOf("json")) { source -> deliver(source.uri) }
                },
                onWebAppAction = { webId, instance, action, args, done ->
                    runOnUiThread {
                        val web = webAppPanels[webId]
                        val browser = browserPanels[webId]
                        when {
                            webId !in closingWindowIds && web != null && web.instanceId == instance ->
                                web.agentAction(instance, action, args, done)
                            webId !in closingWindowIds && web == null && browser != null ->
                                browser.agentAction(instance, action, args, done)
                            else -> done(JSONObject().put("ok", false).put("action", action)
                                .put("windowId", webId).put("error", "Web 窗口已关闭或来源已改变"))
                        }
                    }
                },
                onWebAppAgentResult = { webId, instance, result ->
                    runOnUiThread {
                        if (webId !in closingWindowIds) {
                            webAppPanels[webId]?.agentResult(instance, result)
                            browserPanels[webId]?.agentResult(instance, result)
                        }
                    }
                },
            )
            agentPanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage == internalIdePackage) {
            val panel = IdePanel(
                this, shellCommandBus, ::openWebAppWindow, ::openIdePermissionSettings, ::openIdeAgent,
                onInstallApk = ::installDesktopApkIfDesktop,
            )
            idePanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (window.app.packageName == internalWebAppPackage) {
            // 需求 16：本地 Web 应用运行时。入口路径在 addWindow 后已缓存。
            val entry = pendingWebAppEntries.remove(window.id).orEmpty()
            val panel = WebAppRuntimePanel(
                context = this,
                windowId = window.id,
                isMobile = { customization.displayMode == DesktopDisplayMode.Android },
                onStatus = { message -> updateConsole(message) },
                onRequestRegisterDesktopApp = { name, entryPath ->
                    // 需求 16：真正写入桌面快捷方式，而不是只弹一个“已注册”的假提示。
                    val added = if (isDesktopItemHostInitialized) {
                        desktopItemHost.addFileReference(entryPath, name)
                    } else false
                    DesktopFeedback.show(
                        rootLayer,
                        if (added) "已添加到桌面：$name" else "添加到桌面失败：桌面网格已满",
                    )
                    added
                },
                onReturnToDesktop = { removeColumn(window.id) },
                onSendToAgent = { source -> withWebAgent { it.showWebAppDraft(source) } },
                onManagePlugins = { withWebAgent { it.showPluginManager() } },
                onPluginSearch = ::searchWebForPlugin,
                onSourceInvalidated = { id, instance ->
                    agentPanels.values.toList().forEach { it.invalidateWebAppSource(id, instance) }
                },
            )
            // 需求 16：按应用清单里声明的 backend 启动真实后端（routes / linux-script）。
            val backendSpec = runCatching { AppMarketRepository(this).backendForEntry(entry) }
                .getOrDefault(AppBackendSpec.none())
            panel.loadLocalApp(window.app.label, entry, backendSpec)
            webAppPanels[window.id] = panel
            surface.addView(panel, FrameLayout.LayoutParams(-1, -1))
        } else if (targetPackage.isNotEmpty()) {
            val route = effectiveWindowRoute()
            var launchFailurePresented = false
            var firstCommitPending = true
            val displayProfile = GlobalUiScale.profile(platformContext, customization.displayMode)
            val embedded = EmbeddedAppSurfaceView(
                this, targetPackage, route, customization.privilegeChannel, window.app.userId,
                initialDensityDpi = displayProfile.densityDpi,
                initialFontScale = displayProfile.fontScale,
                coreClient = displayClient,
                startupIcon = resolveAppIcon(window.app),
                onAutomationInput = { workspaceResources.onInputAttempt(window.id) },
                onDirectResize = {
                    if (windowFreezeController.onSurfaceReady(window.id, resized = true)) scheduleWindowFreezeCheck()
                },
                initialLaunch = initialDocument?.let { request ->
                    { displayId: Int -> desktopFileDropController.launchDocument(window.id, request, displayId, window.app.userId) }
                },
            ) { state ->
                Log.i("AndroiddesktopRoute", "embedded windowId=${window.id} target=$targetPackage route=$route displayId=${state.displayId ?: -1} core=${state.coreConnected} launched=${state.launched} terminal=${state.terminalFailure} message=${state.message.take(480)}")
                if (state.launched && windowFreezeController.onSurfaceReady(window.id)) {
                    scheduleWindowFreezeCheck()
                }
                if (firstCommitPending && state.launched && state.sessionReadyMs != null &&
                    android.os.Build.VERSION.SDK_INT >= 29 && windowLayer.isHardwareAccelerated
                ) {
                    firstCommitPending = false
                    // Include view creation and layout, not just the virtual display session.
                    windowLayer.viewTreeObserver.registerFrameCommitCallback {
                        val elapsed = SystemClock.uptimeMillis() - openRequestedAt
                        Log.i("AndroiddesktopPerf", "windowFirstCommit display=${state.displayId} " +
                            "target=$targetPackage startMs=$openRequestedAt elapsedMs=$elapsed")
                    }
                    // A late Surface frame can arrive after its placeholder has
                    // already been removed, leaving the host otherwise idle.
                    windowLayer.invalidate()
                }
                // The originating launch already closed its own panel. A later frame
                // or resize must not dismiss a search opened for the next window.
                if (state.terminalFailure && !launchFailurePresented) {
                    if (!workspaceStarted) {
                        launchFailurePresented = true
                        windowLayer.post {
                            if (desktopWindows.containsKey(window.id)) removeColumnImmediate(window.id)
                        }
                        return@EmbeddedAppSurfaceView
                    }
                    autoCopyCoreFailure(state.message, force = true)
                    if (!state.coreConnected) {
                        windowLayer.post {
                            if (desktopWindows.containsKey(window.id) && !isFinishing && !isDestroyed) {
                                toggleWirelessGuide(true)
                                wirelessGuidePanel?.setRequiredSetup(true)
                                wirelessGuidePanel?.refreshStatus()
                            }
                        }
                    } else {
                        launchFailurePresented = true
                        windowLayer.post {
                            if (desktopWindows.containsKey(window.id)) removeColumn(window.id)
                            showAppLaunchFailureDialog(window.app)
                        }
                    }
                }
                wirelessGuidePanel?.refreshStatus()
            }
            if (restored != null) embedded.adoptSurface(restored.info, restored.portrait)
            embedded.setDensityPreservationEnabled(customization.windowDensityPreservedOnExpansion)
            embedded.fastWindowRestore = customization.fastWindowRestore
            embeddedSessions[window.id] = embedded
            embedded.configureStartup(this@buildColumnView, window.id)
            surface.addView(
                embedded,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            surface.addView(
                KeymapOverlayView(this, window.app, embedded, windowLayer,
                    { niriManager.isFocused(window.id) }, ::reloadKeymaps),
                FrameLayout.LayoutParams(-1, -1),
            )
        } else {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            body.addView(iconView(window.app, 62))
            body.addView(text("请输入有效包名后再创建窗口", 12f, color = Material3Tokens.Warning))
            surface.addView(
                body,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
        }
        return createManagedWindow(window.id, surface)
    }
}

internal fun MainActivity.DesktopHost.showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
    with(hostActivity) {
        val handle = DesktopMaterialDialogHandle()
        val desktop = usesDesktopWindows
        val content = buildDesktopMaterialDialogContent(this, spec, handle, desktop)
        val ownerId = niriManager.snapshot().windows.firstOrNull { it.focused }?.windowId
        val id = windowSeq++
        val followsFilePicker = spec.compactFullscreen || (ownerId != null && ownerId in filePickerDialogs)
        if (followsFilePicker) filePickerDialogs += id
        val app = DesktopApp(
            label = spec.title.toString(),
            packageName = "$internalDialogPackagePrefix.$id",
            glyph = "▣",
            description = "Material 3 弹窗窗口",
        )
        val parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val fillCompact = !desktop && spec.compactFullscreen && (parentWidth < dp(720) || parentHeight < dp(620))
        val titleBarHeight = if (spec.compactFullscreen && !fillCompact &&
            customization.windowChromeStyle == DesktopWindowChromeStyle.TitleBar) {
            dp(customization.windowTitleBarHeightDp.coerceIn(32, 72))
        } else 0
        val finalBounds = DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = parentWidth,
            parentHeight = parentHeight,
            inset = if (fillCompact) 0 else if (spec.compactFullscreen) dp(24) else dp(12),
            preferredWidth = if (fillCompact) parentWidth else dp(spec.preferredWidthDp),
            preferredHeight = if (fillCompact) parentHeight else dp(spec.preferredHeightDp) + titleBarHeight,
            cascadeIndex = if (spec.compactFullscreen || desktop) 0 else columnViews.size,
            cascadeStep = dp(10),
        )
        spec.onHostSize?.invoke(parentWidth, parentHeight, finalBounds.width(), finalBounds.height())
        val state = niriManager.addWindow(
            id = id,
            app = app,
            initialFloatingBounds = finalBounds,
            openFloating = true,
        )
        desktopWindows[id] = DesktopWindow(id, app, Rect(finalBounds), DisplayMode.PlaceholderSurface, "Material 3 弹窗窗口")
        windowApps[id] = app

        val frame = BorderlessDesktopWindow(
            context = this,
            windowId = id,
            onFocusRequested = { focusColumn(it) },
            onMinimizeRequested = { minimizeWindow(it) },
            onFullscreenRequested = { },
            onCloseRequested = { handle.dismiss() },
            onBoundsChanged = { windowId, bounds ->
                desktopWindows[windowId]?.bounds?.set(bounds)
                niriManager.updateBounds(windowId, bounds)
            },
            onMoveFinished = { _, _ -> },
            onResizeFinished = { _, _ -> },
            dialogStyle = true,
            keepDesktopMargin = desktop,
            title = app.label,
            icon = resolveLauncherIconFast(app),
            chromeStyle = if (fillCompact) DesktopWindowChromeStyle.Handle else customization.windowChromeStyle,
            titleBarHeightDp = customization.windowTitleBarHeightDp,
            edgeResizeAllowed = ::edgeResizeAllowed,
        ).apply {
            tag = id
            if (fillCompact) {
                clipToOutline = false
                setBackgroundColor(Material3Tokens.Surface)
            }
            setContent(content)
            bindWindowBackdrop(this, content, dialog = true)
        }

        attachManagedWindow(id, frame, finalBounds)
        if (spec.compactFullscreen) {
            val workspace = windowLayer
            val workspaceListener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    workspace.post {
                        if (columnViews[id] !== frame || frame.parent !== workspace) return@post
                        val width = workspace.width
                        val height = workspace.height
                        if (width <= 0 || height <= 0) return@post
                        val compact = !desktop && (width < dp(720) || height < dp(620))
                        val bounds = if (compact) Rect(0, 0, width, height) else DesktopCoreNative.defaultCenteredWindowBounds(
                            parentWidth = width,
                            parentHeight = height,
                            inset = dp(24),
                            preferredWidth = dp(spec.preferredWidthDp),
                            preferredHeight = dp(spec.preferredHeightDp) + titleBarHeight,
                            cascadeIndex = 0,
                            cascadeStep = dp(10),
                        )
                        desktopWindows[id]?.bounds?.set(bounds)
                        niriManager.updateBounds(id, bounds)
                        if (!NiriWindowMotion.retargetOpeningBounds(frame, bounds) { frame.applyWindowBounds(it, notify = false) }) {
                            frame.applyWindowBounds(bounds, notify = false)
                        }
                        spec.onHostSize?.invoke(width, height, bounds.width(), bounds.height())
                    }
                }
            }
            workspace.addOnLayoutChangeListener(workspaceListener)
            frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) {
                    workspace.removeOnLayoutChangeListener(workspaceListener)
                    view.removeOnAttachStateChangeListener(this)
                }
            })
        }
        spec.onDismiss?.let { desktopDialogDismissCallbacks[id] = it }
        spec.onDismissRequested?.let { desktopDialogDismissRequestedCallbacks[id] = it }
        spec.onKey?.let { onKey -> desktopDialogKeyCallbacks[id] = { keyCode, event -> onKey(handle, keyCode, event) } }
        handle.bindDismiss {
            if (niriManager.isFocused(id) && ownerId != null && ownerId !in minimizedWindowIds &&
                ownerId !in closingWindowIds && columnViews[ownerId]?.visibility == View.VISIBLE) {
                niriManager.focusWindow(ownerId)
            }
            removeColumn(id)
        }
        refreshDockApps()
        applyWorkspaceState(state)
                NiriWindowMotion.openWindow(frame, customization.windowOpenAnimation)
        return handle
    }
}

private fun MainActivity.DesktopHost.bindWindowBackdrop(
    frame: BorderlessDesktopWindow,
    panel: View,
    surface: FrameLayout? = null,
    dialog: Boolean = false,
) {
    val backdrop = SettingsBackdrop(frame, shellLayoutState.wallpaperBlurTarget, desktopItemLayer, windowLayer, frame.windowId) { embeddedSessions[it]?.isStarting() == true }
    val store = WindowAppearanceStore(frame.context)
    val packageName = when (panel) {
        is AswRfbView -> aswPackage
        is RemoteHostWindowView -> remoteHostPackage
        else -> windowApps.getValue(frame.windowId).packageName
    }
    val panelAlpha = panel.background?.alpha
    val frameAlpha = frame.background.alpha
    val update: (DesktopCustomization) -> Unit = { state ->
        val style = state.surfaces
        val look = if (dialog) store.region(SurfaceArea.Dialog, state) else store.resolve(packageName)
        val blur = style.blurEnabled && (dialog || style.globalBlurAll) && look.blur
        val radius = look.radiusDp
        val enabled = look.image != null || blur
        val opacity = style.backgroundOpacity.coerceAtMost(78)
        val alpha = opacity * 255 / 100
        val terminal = state.terminalAppearance()
        val blurredTerminal = terminal.copy(
            transparentBackground = true,
            backgroundOpacity = minOf(terminal.normalizedOpacity, opacity),
        )
        val clearHost = panel is TerminalPanel && terminal.transparentBackground
        frame.background.alpha = if (clearHost) 0 else frameAlpha
        backdrop.apply(look.image, blur, radius, style.wallpaperOnly)
        surface?.background?.alpha = when {
            clearHost -> 0
            !enabled -> 255
            panelAlpha == null && panel !is TabbedFileManagerPanel -> alpha
            else -> 0
        }
        if (panelAlpha != null && panel !is NekoAgentPanel) {
            panel.background?.alpha = when {
                !enabled -> panelAlpha
                panel is IdePanel -> 0
                else -> minOf(panelAlpha, alpha)
            }
        }
        when (panel) {
            is TabbedFileManagerPanel -> panel.setPageBackgroundAlpha(if (enabled) alpha else 255)
            is SelfOfficeWindowPanel -> panel.setWindowBackdrop(enabled)
            is NekoAgentPanel -> panel.setWindowBackdrop(enabled, alpha, look.image)
            is AswRfbView -> panel.showWindowBackdrop = enabled
            is TerminalPanel -> panel.updateAppearance(if (enabled) blurredTerminal else terminal)
            is IdePanel -> panel.setWindowBackdrop(enabled, if (enabled) blurredTerminal else TerminalAppearance())
        }
    }
    frame.updateBackdrop = update
    update(customization)
}

internal fun MainActivity.DesktopHost.createManagedWindow(id: Int, content: View): BorderlessDesktopWindow = with(hostActivity) {
    BorderlessDesktopWindow(
        context = this,
        windowId = id,
        onPointerHover = windowManagementState.pointer::offer,
        onInputAttempt = workspaceResources::onInputAttempt,
        onSecondaryWake = if (id in embeddedSessions) { windowId ->
            windowFreezeController.wakeForInput(windowId)
            scheduleWindowFreezeCheck()
        } else null,
        onFocusRequested = { focusColumn(it) },
        onMinimizeRequested = { minimizeWindow(it) },
        onFullscreenRequested = { toggleFullscreenWindow(it) },
        onCloseRequested = {
            if (it == wirelessGuideWindowId) coreGuideDismissedByUser = true
            removeColumn(it)
        },
        onBoundsChanged = { windowId, bounds ->
            desktopWindows[windowId]?.bounds?.set(bounds)
            if (niriManager.snapshot().windows.firstOrNull { it.windowId == windowId }?.floating == true) {
                niriManager.updateBounds(windowId, bounds)
            }

                },
        onMoveFinished = { _, _ -> },
        onResizeFinished = { windowId, bounds ->
            if (customization.displayMode == DesktopDisplayMode.Desktop &&
                niriManager.snapshot().windows.any { it.windowId == windowId && it.floating }) {
                windowApps[windowId]?.let { DesktopWindowPreferences.remember(this, it, bounds) }
            }
            remoteHostViews[windowId]?.let { remote ->
                val frame = columnViews[windowId] as? BorderlessDesktopWindow
                val chromeHeight = frame?.contentTopInsetPx() ?: 0
                remote.requestRemoteResize(bounds.width(), (bounds.height() - chromeHeight).coerceAtLeast(1), finished = true)
            }
            finishWindowResize(windowId)
        },
        onInteractiveResizeStart = { windowId ->
            if (customization.windowInteractiveResizePreview) embeddedSessions[windowId]?.beginInteractiveResize()
        },
        onInteractiveResizeEnd = { windowId -> embeddedSessions[windowId]?.endInteractiveResize() },
        fastDragTranslation = { customization.windowFastDragTranslation },
        onUserResize = { windowId, width, height -> remoteHostViews[windowId]?.requestRemoteResize(width, height) },
        edgeResizeAllowed = ::edgeResizeAllowed,
        windowActionItems = ::buildWindowActionItems,
        title = windowApps[id]?.let(::windowTitle).orEmpty(),
        icon = windowApps[id]?.let(::resolveLauncherIconFast),
        chromeStyle = customization.windowChromeStyle,
        titleBarHeightDp = customization.windowTitleBarHeightDp,
    ).apply {
        tag = id
        tiledMove = tileDrag
        embeddedSessions[id]?.let { session ->
            val orientation = WindowAppOrientation.detect(hostActivity, windowApps.getValue(id))
            onFloatingChanged = { floating ->
                session.setWindowAdaptation(DesktopWindowPreferences.adaptive(hostActivity), floating, orientation)
            }
            onFloatingChanged?.invoke(niriManager.snapshot().windows.firstOrNull { it.windowId == id }?.floating == true)
        }
        content.applyBuiltinDisplayMode(customization.displayMode)
        setContent(content)
        setWindowCorners(customization.windowRadiusDp)
        val settings = settingsPanels[id]
        val files = fileManagerPanels[id]
        if (settings != null) {
            background.alpha = 0
            val backdrop = SettingsBackdrop(this, shellLayoutState.wallpaperBlurTarget, desktopItemLayer, windowLayer, id) { embeddedSessions[it]?.isStarting() == true }
            settings.onBackdrop = { style ->
                val look = WindowAppearanceStore(context).resolve(windowApps.getValue(id).packageName)
                backdrop.apply(look.image, style.blurEnabled && style.globalBlurAll && look.blur, look.radiusDp, style.wallpaperOnly)
            }
            settings.applyBackdrop(customization.surfaces)
        } else if (files != null) {
            background.alpha = 0
            val backdrop = SettingsBackdrop(this, shellLayoutState.wallpaperBlurTarget, desktopItemLayer, windowLayer, id) { embeddedSessions[it]?.isStarting() == true }
            val appearance = WindowAppearanceStore(context)
            val packageName = windowApps.getValue(id).packageName
            files.installBackdrop(customization.surfaces) { style ->
                val look = appearance.resolve(packageName)
                val blur = style.blurEnabled && style.globalBlurAll && look.blur && look.radiusDp > 0
                backdrop.apply(look.image, blur, look.radiusDp, style.wallpaperOnly)
                io.github.androiddesktop.files.FileWindowStyle(style, look.image != null || blur)
            }
        } else if (content is WirelessDebugGuidePanel) {
            bindWindowBackdrop(this, content)
        } else if (content is FrameLayout && id !in embeddedSessions) {
            bindWindowBackdrop(this, content.getChildAt(0), content)
        }
        mediaPanels[id]?.let { panel ->
            val kind = windowApps[id]?.let(::mediaKind)
            if (kind == BuiltinMediaKind.Image || kind == BuiltinMediaKind.Video) {
                val bench = panel.workbench
                setMediaToolsVisible(bench?.toolsVisible == true)
                if (bench != null) {
                    bindMediaWindow(bench, { DesktopWindowPreferences.hasSize(hostActivity, windowApps.getValue(id)) }) {
                        niriManager.isFocused(id)
                    }
                } else if (panel is MediaStartPanel) {
                    panel.setOnClickListener { setMediaToolsVisible(contentTopInsetPx() == 0) }
                }
            }
        }
    }
}

private fun MainActivity.DesktopHost.setMobileHostedFullscreen(id: Int, frame: BorderlessDesktopWindow, enabled: Boolean) {
    with(hostActivity) {
        if (enabled) {
            if (id !in mobileHostedWasFullscreen) {
                mobileHostedWasFullscreen[id] = frame.fullscreen
                if (!frame.fullscreen) mobileHostedRestoreBounds[id] = frame.currentBounds()
            }
            frame.setMobileFullscreenMode(true)
            frame.applyMobileInsets(mobileContentInsets())
            frame.setFullscreenState(true)
            if (windowLayer.width > 0 && windowLayer.height > 0) {
                frame.applyWindowBounds(Rect(0, 0, windowLayer.width, windowLayer.height), notify = false)
            }
        } else {
            val wasFullscreen = mobileHostedWasFullscreen.remove(id) ?: return
            frame.setMobileFullscreenMode(false)
            frame.setFullscreenState(wasFullscreen)
            mobileHostedRestoreBounds.remove(id)?.let { frame.applyWindowBounds(it, notify = false) }
        }
    }
}

internal fun MainActivity.DesktopHost.updateMobileHostedWindows(enabled: Boolean) {
    with(hostActivity) {
        columnViews.forEach { (id, view) ->
            val app = windowApps[id]
            if (app == null || app.packageName.startsWith(internalDialogPackagePrefix)) return@forEach
            val builtIn = isHostedToolApp(app)
            if (builtIn) view.applyBuiltinDisplayMode(customization.displayMode)
            (view as? BorderlessDesktopWindow)?.let {
                setMobileHostedFullscreen(id, it, enabled && (builtIn || customization.mobileCoreWindows))
            }
        }
        windowLayer.post {
            refitFullscreenWindows()
            refreshFullscreenFront(force = true)
        }
    }
}

internal fun MainActivity.DesktopHost.attachManagedWindow(id: Int, frame: BorderlessDesktopWindow, initialBounds: Rect) {
    with(hostActivity) {
        windowManagementState.spaces.apply { assigned[id] = current }
        columnViews[id] = frame
        frame.applyWindowRegions(customization)
        windowLayer.addView(
            frame,
            FrameLayout.LayoutParams(initialBounds.width(), initialBounds.height()).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                leftMargin = initialBounds.left
                topMargin = initialBounds.top
            },
        )
        frame.applyWindowBounds(initialBounds, notify = false)
        WorkbenchBridge.windowsChanged()
    }
}

internal fun MainActivity.DesktopHost.preferredWindowBounds(app: DesktopApp, index: Int): Rect {
    val defaults = defaultInitialFloatingBounds(app, index)
    val orientation = WindowAppOrientation.detect(hostActivity, app)
    if (windowLayer.width == 0 || windowLayer.height == 0) return defaults
    if (!DesktopWindowPreferences.hasSize(hostActivity, app) &&
        (orientation == WindowAppOrientation.Auto || !DesktopWindowPreferences.adaptive(hostActivity))) return defaults
    return DesktopWindowPreferences.bounds(hostActivity, app, defaults, windowLayer.width, windowLayer.height, orientation)
}

internal fun MainActivity.DesktopHost.restoreDefaultWindowSize(id: Int) {
    val app = windowApps[id] ?: return
    val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
    DesktopWindowPreferences.clear(hostActivity, app)
    NiriWindowMotion.cancelBounds(frame)
    frame.applyWindowBounds(preferredWindowBounds(app, 0))
    frame.refitMedia?.invoke()
}

private fun MainActivity.DesktopHost.updateWindowAdaptation() {
    val adaptive = DesktopWindowPreferences.adaptive(hostActivity)
    niriManager.snapshot().windows.forEach { window ->
        val frame = columnViews[window.windowId] as? BorderlessDesktopWindow ?: return@forEach
        frame.onFloatingChanged?.invoke(window.floating)
        if (adaptive && window.floating && !frame.fullscreen && frame.onFloatingChanged != null &&
            !DesktopWindowPreferences.hasSize(hostActivity, window.app) &&
            WindowAppOrientation.detect(hostActivity, window.app) != WindowAppOrientation.Auto) {
            frame.applyWindowBounds(preferredWindowBounds(window.app, 0))
        }
    }
}

private fun MainActivity.DesktopHost.defaultInitialFloatingBounds(app: DesktopApp, index: Int): Rect = with(hostActivity) {
    val settingsHeight = maxOf(dp(500), (resources.displayMetrics.heightPixels * 0.7f).roundToInt())
    when {
        isSettingsApp(app) -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 }
                ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(240)),
            inset = dp(8),
            preferredWidth = maxOf(dp(800), (settingsHeight * 16f / 9f).roundToInt()),
            preferredHeight = settingsHeight,
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
                isFileManagerApp(app) || app.packageName == ARCHIVE_PACKAGE -> defaultFileManagerWindowBounds(index)
        isBrowserApp(app) -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 }
                ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(300)),
            inset = dp(8),
            preferredWidth = dp(if (layoutMetrics.compactPhone) 860 else 1060),
            preferredHeight = dp(if (layoutMetrics.compactPhone) 500 else 640),
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
        isOfficeApp(app) -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            inset = dp(12),
            preferredWidth = dp(1120),
            preferredHeight = dp(760),
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
        mediaKind(app) != null -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            inset = dp(12), preferredWidth = dp(960), preferredHeight = dp(660), cascadeIndex = index, cascadeStep = dp(12),
        )
        // 需求 19：NEKO AGENT 需要多栏布局，默认宽度给足 1120–1360dp（实际仍受屏幕/工作区约束）。
        isAgentApp(app) -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            inset = dp(10),
            preferredWidth = dp(if (layoutMetrics.compactPhone) 1120 else 1280),
            preferredHeight = dp(if (layoutMetrics.compactPhone) 520 else 720),
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
        // 需求 16 / 18：应用市场、终端使用居中大窗。
        isMarketApp(app) || isTerminalApp(app) -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            inset = dp(10),
            preferredWidth = dp(if (layoutMetrics.compactPhone) 820 else 1020),
            preferredHeight = dp(if (layoutMetrics.compactPhone) 480 else 660),
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
        else -> defaultLandscapeWindowBounds(index)
    }
}

internal fun MainActivity.DesktopHost.defaultLandscapeWindowBounds(index: Int): Rect {
    with(hostActivity) {
        val parentWidth = windowLayer.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        val parentHeight = windowLayer.height.takeIf { it > 0 }
            ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(180))
        return DesktopCoreNative.defaultLandscapeWindowBounds(
            parentWidth = parentWidth,
            parentHeight = parentHeight,
            inset = dp(8),
            preferredHeight = dp(if (layoutMetrics.compactPhone) 280 else 360),
            cascadeIndex = index,
            cascadeStep = dp(14),
        )
    }
}

private fun MainActivity.DesktopHost.finishWindowResize(id: Int) {
    with(hostActivity) {
        if (customization.windowMode != DesktopWindowMode.Rules) return
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        if (frame.fullscreen) return
        if (niriManager.snapshot().windows.firstOrNull { it.windowId == id }?.floating == false) {
            niriManager.updateBounds(id, frame.currentBounds())
        }
        applyWindowManagementMode(animated = true)
    }
}

internal fun MainActivity.DesktopHost.snapWindowToHalf(id: Int, left: Boolean) {
    with(hostActivity) {
        if (!customization.windowSnappingEnabled || customization.windowMode != DesktopWindowMode.Freeform) return
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        val parentWidth = windowLayer.width.takeIf { it > 0 } ?: return
        val parentHeight = windowLayer.height.takeIf { it > 0 } ?: return
        val middle = parentWidth / 2
        frame.setFullscreenState(false)
        fullscreenRestoreBounds.remove(id)
        frame.applyWindowBounds(Rect(if (left) 0 else middle, 0, if (left) middle else parentWidth, parentHeight))
        refreshFullscreenFront()
    }
}

private fun MainActivity.DesktopHost.defaultFileManagerWindowBounds(index: Int): Rect {
    with(hostActivity) {
        val parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentHeight = windowLayer.height.takeIf { it > 0 }
            ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(220))
        return DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = parentWidth,
            parentHeight = parentHeight,
            inset = dp(8),
            preferredWidth = dp(if (layoutMetrics.compactPhone) 680 else 780),
            preferredHeight = dp(if (layoutMetrics.compactPhone) 390 else 470),
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
    }
}
