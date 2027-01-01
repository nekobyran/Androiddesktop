package io.github.androiddesktop

import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.provider.Settings
import android.net.Uri
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.OfficeFamily
import io.github.androiddesktop.office.SelfOfficeFormats
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.MediaStartPanel
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.doOnPreDraw
import io.github.androiddesktop.files.RestrictedShellResult
import io.github.androiddesktop.files.RestrictedStorageShell
import org.json.JSONObject


internal class DesktopActivityAppsState {
    var drawerLibrary: MobileDrawerLibrary? = null
    val stageEntry = DesktopStageEntry()
        val internalFileManagerPackage = "io.github.androiddesktop.internal.files"
                val internalSettingsPackage = "io.github.androiddesktop.internal.settings"
    val internalBrowserPackage = "io.github.androiddesktop.internal.browser"
    val internalOfficePackage = "io.github.androiddesktop.internal.office"
    /** 需求 16：自有应用市场。 */
    val internalMarketPackage = "io.github.androiddesktop.internal.market"
    /** 需求 18：独立终端应用。 */
    val internalTerminalPackage = "io.github.androiddesktop.internal.terminal"
    /** 需求 19：NEKO AGENT 智能体应用。 */
    val internalAgentPackage = "io.github.androiddesktop.internal.nekoagent"
}

internal val MainActivity.DesktopHost.mobileLibrary: MobileDrawerLibrary
    get() = applicationsState.drawerLibrary ?: MobileDrawerLibrary(this).also {
        applicationsState.drawerLibrary = it
    }

internal const val STAGE_PACKAGE = "io.github.androiddesktop.internal.stage"

internal fun MainActivity.DesktopHost.openAppFromChrome(app: DesktopApp, launchAnchor: View? = null) {
    if (Build.VERSION.SDK_INT >= 26 && PinnedShortcutStore.isShortcut(app.packageName)) {
        runCatching { pinnedShortcutStore.launch(app) }.onFailure {
            DesktopFeedback.show(rootLayer, "快捷方式不可用，请检查默认桌面或应用状态", true)
        }
        return
    }
    if (customization.displayMode == DesktopDisplayMode.Android) mobileLibrary.recordLaunch(app)
    with(hostActivity) {
        if (app.packageName == STAGE_PACKAGE) {
            applicationsState.stageEntry.open(this@openAppFromChrome, app, launchAnchor)
            toggleStartMenu(false)
            return
        }
        if (app.userId != android.os.Process.myUid() / 100_000) {
            if (!desktopWindowModeActive() && app.userId in launcherProfiles.knownProfileIds) {
                toggleLauncher(false)
                launcherExecutor.execute {
                    val opened = runCatching { desktopProfileApps.startNative(app) }
                        .onFailure { Log.w("AndroiddesktopLauncher", "Profile app launch failed", it) }
                        .getOrDefault(false)
                    if (!opened) runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            DesktopFeedback.show(rootLayer, getString(R.string.android_app_launch_failed, app.label))
                        }
                    }
                }
            } else {
                openAppInDesktopWindow(app, launchAnchor, builtIn = false)
            }
            toggleStartMenu(false)
            return
        }
        // A hosted tool owns its own panel inside this window; only a real Android app goes through
        // the external launch strategies. Listing three tools here made Office and the media editors
        // fall through to the external path, where no such package exists to start.
        val builtIn = isHostedToolApp(app)
        val displayMode = if (desktopWindowModeActive()) DesktopDisplayMode.Desktop else customization.displayMode
        val strategy = DesktopCoreNative.desktopAppLaunchStrategy(
            displayMode.ordinal,
            customization.androidLaunchStyle.ordinal,
            builtIn,
        )
        Log.i(
            "AndroiddesktopLaunch",
            "target=${app.packageName} mode=$displayMode style=${customization.androidLaunchStyle} builtIn=$builtIn strategy=$strategy debugRoute=${DebugWindowRouteOverride.route}",
        )
        when (strategy) {
            0 -> openAppInDesktopWindow(app, launchAnchor, builtIn)
            1 -> launchAndroidApp(app, launchAnchor, pseudoDirect = false)
            2 -> launchAndroidApp(app, launchAnchor, pseudoDirect = true)
        }
        toggleStartMenu(false)
    }
}

internal fun MainActivity.DesktopHost.openAppInDesktopWindow(app: DesktopApp, launchAnchor: View?, builtIn: Boolean) {
    with(hostActivity) {
        val origin = launchAnchor?.let { NiriWindowMotion.anchorRect(it, rootLayer) }
        addWindow(
            app,
            if (builtIn) DisplayMode.PlaceholderSurface else DisplayMode.PrivilegedVirtualDisplay,
            if (builtIn) "Androiddesktop 内建应用。" else "从桌面模式创建 VirtualDisplay 会话。",
            launchOriginRect = origin,
        )
    }
}

internal fun MainActivity.DesktopHost.createLaunchOverlay(app: DesktopApp): FrameLayout = with(hostActivity) {
    FrameLayout(this).apply {
        alpha = 0f
        translationZ = ((0 until rootLayer.childCount).maxOfOrNull { rootLayer.getChildAt(it).z } ?: 0f) + 1f
        // 不拦截触摸：快速连点 A/B/C 时后一次点击必须能落到下一个图标上。
        isClickable = false
        isFocusable = false
        val look = regionLook(SurfaceArea.Startup, customization)
        val enabled = customization.surfaces.blurEnabled && look.blur
        if (look.image != null) {
            background = wallpaperLayer(look, Material3Tokens.Background, enabled)
        } else if (enabled) {
            val blur = eightbitlab.com.blurview.CroppedBlurView(context)
            blur.setupWith(desktopBlurTarget, 1f, false)
                .setOverlayColor(androidx.core.graphics.ColorUtils.setAlphaComponent(Material3Tokens.Background, 85))
                .setBlurRadius(dp(look.radiusDp).toFloat())
            addView(blur, FrameLayout.LayoutParams(-1, -1))
        } else setBackgroundColor(Material3Tokens.Background)
        contentDescription = "${app.label} 开屏动画"
        addView(
            roundedLauncherIconView(112).apply {
                setImageDrawable(resolveLauncherIconFast(app))
                contentDescription = app.label
            },
            FrameLayout.LayoutParams(dp(112), dp(112), Gravity.CENTER),
        )
    }
}

internal fun MainActivity.DesktopHost.launchAndroidApp(app: DesktopApp, launchAnchor: View?, pseudoDirect: Boolean) {
    with(hostActivity) {
        val intent = if (app.packageName == STAGE_PACKAGE) {
            Intent(hostActivity, StageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else resolveAndroidLauncherIntent(app.packageName)
        if (intent == null) {
            DesktopFeedback.show(rootLayer, getString(R.string.android_app_launch_failed, app.label))
            return
        }
        val mobile = customization.displayMode == DesktopDisplayMode.Android
        if (mobile) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            androidLaunchTransitionOverlays.forEach { overlay ->
                AppMotion.cancel(overlay)
                rootLayer.removeView(overlay)
            }
            androidLaunchTransitionOverlays.clear()
        }
        if ((!mobile && !pseudoDirect) || AppMotion.reducedMotion(this)) {
            toggleLauncher(false)
            startActivity(intent)
            return
        }

        val origin = launchAnchor?.let { NiriWindowMotion.anchorRect(it, rootLayer) }
            ?: findDockAnchor(app.instanceKey)?.let { NiriWindowMotion.anchorRect(it, rootLayer) }
        if (origin == null) {
            toggleLauncher(false)
            startActivity(intent)
            return
        }

        val overlay = createLaunchOverlay(app)
        androidLaunchTransitionOverlays += overlay
        rootLayer.addView(
            overlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        toggleLauncher(false)
        toggleStartMenu(false)
        val launch: () -> Unit = launch@{
            if (overlay.parent !== rootLayer) return@launch
            startActivity(intent, android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
            rootLayer.postDelayed({
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                androidLaunchTransitionOverlays -= overlay
            }, 180L)
        }
        if (mobile) {
            overlay.doOnPreDraw {
                if (overlay.parent === rootLayer) {
                    MobileWindowMotion.open(overlay, origin, rootLayer, overlay.getChildAt(overlay.childCount - 1), customization.launchMotion, launch)
                }
            }
        } else {
            rootLayer.postOnAnimation {
                if (overlay.parent === rootLayer) NiriWindowMotion.openFromAnchor(overlay, origin, rootLayer, customization.launchMotion, launch)
            }
        }
    }
}

    /**
     * 需求 06：把外部传入的文件意图路由到桌面内的文件应用。
     * 冷启动与 onNewIntent 共用；choose=true 表示让用户挑选打开方式。
     */
internal fun MainActivity.DesktopHost.handleExternalFileIntent(intent: Intent) {
    with(hostActivity) {
            val uris = io.github.androiddesktop.files.DesktopFileIntent.extractUris(intent)
            if (uris.isEmpty()) return
            val open = {
                uris.forEach { uri ->
                    fileApplicationRouter.openSystemDocument(uri, intent.type, choose = uris.size == 1)
                }
            }
            if (isRootLayerInitialized) rootLayer.post { if (!isFinishing && !isDestroyed) open() } else open()
    }
}

private fun MainActivity.DesktopHost.resolveAndroidLauncherIntent(packageName: String): Intent? {
    with(hostActivity) {
        packageManager.getLaunchIntentForPackage(packageName)?.let { return it }
        val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = packageManager.queryIntentActivities(launcherQuery, 0)
            .firstOrNull { it.activityInfo?.packageName == packageName }
            ?: return null
        val activity = resolved.activityInfo ?: return null
        return Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(activity.packageName, activity.name)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }
}

internal fun MainActivity.DesktopHost.desktopWindowModeActive(): Boolean = with(hostActivity) { customization.displayMode == DesktopDisplayMode.Desktop || customization.mobileCoreWindows || DebugWindowRouteOverride.route != null }

/** 自由窗口在两种显示模式下都允许四边/四角拖动改尺寸；规则布局窗口由自身状态拒绝。 */
internal fun MainActivity.DesktopHost.edgeResizeAllowed(): Boolean = true

internal fun MainActivity.DesktopHost.seedOnboardingDesktopIfPending() {
    with(hostActivity) {
        desktopOnboardingDefaults.seedIfPending(desktopItemStore.profile) {
            desktopItemHost.seedIfEmpty(builtinDesktopApps())
        }
    }
}

/** 桌面显示模式对应的桌面存储档：移动模式与桌面模式各一份，互不影响。 */
internal fun MainActivity.DesktopHost.desktopItemProfile(mode: DesktopDisplayMode): String = with(hostActivity) {
    if (mode == DesktopDisplayMode.Desktop) {
            DesktopItemStore.PROFILE_DESKTOP
        } else {
            DesktopItemStore.PROFILE_MOBILE
        }
}

internal fun MainActivity.DesktopHost.resolveAppIdentity(identity: String): DesktopApp? {
    with(hostActivity) {
        if (Build.VERSION.SDK_INT >= 26 && PinnedShortcutStore.isShortcut(identity)) {
            val key = identity.substringBeforeLast('@')
            val user = identity.substringAfterLast('@').toInt()
            val item = desktopItemStore.load().firstOrNull { it.packageName == key && it.userId == user } ?: return null
            return DesktopApp(item.title, key, item.title.take(1), "固定快捷方式", user)
        }
        if (identity.startsWith(internalToolPackagePrefix)) {
            builtinDesktopApps().firstOrNull { it.instanceKey == identity }?.let { return it }
        }
        windowApps.values.firstOrNull { it.instanceKey == identity }?.let { return it }
        launchableAppsCache?.firstOrNull { it.instanceKey == identity }?.let { return it }
        // Clone entries carry their own durable label in the launcher catalog, so resolve them
        // before the PackageManager fallback (which only knows the current user's app name).
        val packageName = identity.substringBeforeLast('@')
        val userId = identity.substringAfterLast('@').toInt()
        if (userId != android.os.Process.myUid() / 100_000) {
            if (userId in launcherProfiles.knownProfileIds) return null
            return launcherRepository.cloneApps().firstOrNull { it.instanceKey == identity }
        }
        return runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getApplicationInfo(packageName, 0)
            val label = info.loadLabel(packageManager).toString()
            DesktopApp(label, packageName, label.firstOrNull()?.toString().orEmpty(), packageName, userId)
        }.getOrNull()
    }
}

private fun MainActivity.DesktopHost.captureApp() = with(hostActivity) { DesktopApp(hostActivity.desktopText("截图与录屏"), capturePackage, "", hostActivity.desktopText("桌面截图和窗口录制")) }

private fun MainActivity.DesktopHost.aswApp() = with(hostActivity) { DesktopApp(hostActivity.desktopText("Windows 应用"), aswPackage, "", hostActivity.desktopText("共享 Linux 环境中的 Windows 应用")) }

private fun MainActivity.DesktopHost.remoteHostApp() = with(hostActivity) { DesktopApp(hostActivity.desktopText("电脑窗口"), remoteHostPackage, "", hostActivity.desktopText("查看连接电脑共享的窗口")) }

internal fun MainActivity.DesktopHost.openAswPath(path: String) {
    with(hostActivity) {
        val waiting = showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = getString(R.string.desktop_windows_launch_title),
            message = getString(R.string.desktop_windows_launch_waiting),
            content = com.google.android.material.progressindicator.LinearProgressIndicator(this).apply {
                isIndeterminate = true
            },
            negativeAction = DesktopMaterialDialogAction("hide", getString(R.string.desktop_windows_launch_hide)),
            preferredHeightDp = 240,
        ))
        aswRuntime.launch(path) { session, error ->
            if (isFinishing || isDestroyed) {
                session?.close()
            } else {
                waiting.dismiss()
                if (session == null) DesktopFeedback.show(rootLayer, error ?: "Windows 应用启动失败")
                else openAswSession(session)
            }
        }
    }
}

internal fun MainActivity.DesktopHost.openAswSession(session: AswSession) {
    with(hostActivity) {
        val id = windowSeq
        pendingAswSessions[id] = session
        addWindow(DesktopApp(session.title, aswWindowPackage, "", "Windows 应用"), DisplayMode.PlaceholderSurface, session.title, allowDuplicate = true)
    }
}

/**
 * 手动与安装后自动注册共用：先落桌面项，再异步从 EXE 提取真实图标；已有自定义图标不覆盖。
 * 返回是否成功创建/复用桌面项，供 Agent 的 PCL2 安装回执判断「桌面入口」是否真的落成。
 */
internal fun MainActivity.DesktopHost.registerAswApp(app: AswApp): Boolean {
    with(hostActivity) {
        val id = if (isDesktopItemHostInitialized) desktopItemHost.addAswFileReference(app.path, app.name) else null
        DesktopFeedback.show(rootLayer, if (id != null) "已添加到桌面：${app.name}" else "添加到桌面失败")
        if (id == null || desktopItemStore.hasIcon(id)) return id != null
        val profile = desktopItemStore.profile
        Thread({
            val bitmap = aswRuntime.iconBitmap(app.path)
            if (bitmap != null) runOnUiThread {
                if (isDesktopItemHostInitialized && desktopItemStore.profile == profile && !desktopItemStore.hasIcon(id)) {
                    desktopItemStore.saveIcon(id, bitmap)
                    desktopItemHost.refreshIcons()
                }
            }
        }, "asw-icon").apply { isDaemon = true }.start()
        return true
    }
}

internal fun MainActivity.DesktopHost.openRemoteWindow(target: RemoteHostWindows.Window) {
    with(hostActivity) {
        remoteHostViews.entries.firstOrNull { it.value.remoteId == target.id && it.key !in closingWindowIds }?.let {
            focusColumn(it.key)
            return
        }
        val id = windowSeq
        pendingRemoteWindows[id] = target
        addWindow(DesktopApp(target.title, remoteWindowPackage, "", target.id), DisplayMode.PlaceholderSurface, target.id, allowDuplicate = true)
    }
}

internal fun MainActivity.DesktopHost.openSettingsPage(page: String, anchor: String? = null) {
    openAppFromChrome(settingsApp())
    val id = niriManager.snapshot().focusedWindowId
    settingsPanels[id]?.openPage(page, anchor)
}

internal fun MainActivity.DesktopHost.settingsApp(): DesktopApp = with(applicationsState) {
    with(hostActivity) {
        DesktopApp(
            hostActivity.desktopText("设置"),
            internalSettingsPackage,
            "⚙",
            hostActivity.desktopText("Androiddesktop 桌面外观与行为设置"),
        )
    }
}

internal fun MainActivity.DesktopHost.isSettingsApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalSettingsPackage } }

internal const val ARCHIVE_PACKAGE = "io.github.androiddesktop.internal.archive"

internal fun MainActivity.DesktopHost.archiveApp() =
    DesktopApp(hostActivity.desktopText("压缩"), ARCHIVE_PACKAGE, "▤", hostActivity.desktopText("创建、浏览与解压文件"))

internal fun MainActivity.DesktopHost.fileManagerApp(): DesktopApp = with(applicationsState) {
    with(hostActivity) {
        DesktopApp(
            hostActivity.desktopText("文件管理"),
            internalFileManagerPackage,
            "▰",
            hostActivity.desktopText("Androiddesktop 内建文件管理器 · 共享存储与 Android/data"),
        )
    }
}

internal fun MainActivity.DesktopHost.isFileManagerApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalFileManagerPackage } }

internal fun MainActivity.DesktopHost.browserApp(): DesktopApp = with(applicationsState) {
    with(hostActivity) {
        DesktopApp(
            hostActivity.desktopText("浏览器"),
            internalBrowserPackage,
            "◎",
            hostActivity.desktopText("Androiddesktop 内建浏览器 · 原生主页 / 系统 WebView / 多标签窗口"),
        )
    }
}

internal fun MainActivity.DesktopHost.isBrowserApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalBrowserPackage } }

private fun MainActivity.DesktopHost.officeApp(): DesktopApp = with(applicationsState) { with(hostActivity) { DesktopApp(hostActivity.desktopText("文档"), internalOfficePackage, "▤", hostActivity.desktopText("自研本地 DOCX / ODT 文本编辑")) } }

internal fun MainActivity.DesktopHost.spreadsheetApp(): DesktopApp = with(hostActivity) { DesktopApp(hostActivity.desktopText("表格"), internalSpreadsheetPackage, "▦", hostActivity.desktopText("自研本地 XLSX 表格编辑")) }

internal fun MainActivity.DesktopHost.isOfficeApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalOfficePackage || app.packageName == internalSpreadsheetPackage } }

/** 需求 16：自有应用市场入口。 */
private fun MainActivity.DesktopHost.marketApp(): DesktopApp = with(applicationsState) { with(hostActivity) { DesktopApp(hostActivity.desktopText("应用市场"), internalMarketPackage, "◫", hostActivity.desktopText("自有应用市场 · 静态仓库一键安装")) } }

internal fun MainActivity.DesktopHost.isMarketApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalMarketPackage } }

/** 需求 18：独立命令行 / 终端应用。 */
internal fun MainActivity.DesktopHost.terminalApp(): DesktopApp = with(applicationsState) { with(hostActivity) { DesktopApp(hostActivity.desktopText("终端"), internalTerminalPackage, "❯", hostActivity.desktopText("命令行终端 · Shell 与 neko 系统命令")) } }

internal fun MainActivity.DesktopHost.isTerminalApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalTerminalPackage } }

/** 需求 19：NEKO AGENT 智能体应用。 */
internal fun MainActivity.DesktopHost.agentApp(): DesktopApp = with(applicationsState) { with(hostActivity) { DesktopApp("hegimi", internalAgentPackage, "✳", hostActivity.desktopText("AI 智能体 · 桌面操作与应用/窗口控制")) } }

internal fun MainActivity.DesktopHost.isAgentApp(app: DesktopApp): Boolean = with(applicationsState) { with(hostActivity) { app.packageName == internalAgentPackage } }

private fun MainActivity.DesktopHost.ideApp() = with(hostActivity) { DesktopApp("Android IDE", internalIdePackage, "", hostActivity.desktopText("工程开发、代码编辑与内置终端")) }

internal fun MainActivity.DesktopHost.isIdeApp(app: DesktopApp): Boolean = with(hostActivity) { app.packageName == internalIdePackage }

internal fun MainActivity.DesktopHost.searchWebForPlugin(query: String, done: (Result<JSONObject>) -> Unit) {
    with(hostActivity) {
        shellCommandBus.browserActionAsync(0, "search_web", "", query) { result ->
            if (!result.success) done(Result.failure(IllegalStateException(result.output)))
            else done(runCatching { JSONObject(result.output) })
        }
    }
}

/** 需求 16：从应用市场“一键运行”本地 Web 应用，开一个 WebView 运行时窗口。 */
internal fun MainActivity.DesktopHost.openWebAppWindow(name: String, entryPath: String) {
    with(hostActivity) {
        openWebAppWindow(name, entryPath, null)
    }
}

internal fun MainActivity.DesktopHost.openWebAppWindow(name: String, entryPath: String, origin: RectF?) {
    with(hostActivity) {
        val app = DesktopApp(name, internalWebAppPackage, "◈", "本地 Web 应用 · 内置 WebView 运行时")
        // windowId 只能由 addWindow 分配一次；这里之前预先 windowSeq++ 会让
        // pendingWebAppEntries 的 key 与实际窗口 id 错位，导致入口永远为空。
        addWindow(app, DisplayMode.PlaceholderSurface, name, allowDuplicate = true, launchOriginRect = origin, webAppEntry = entryPath)
    }
}

internal fun MainActivity.DesktopHost.withWebAgent(action: (NekoAgentPanel) -> Unit): Result<Unit> = with(hostActivity) {
    runCatching {
        addWindow(agentApp(), DisplayMode.PlaceholderSurface, "Web 应用与 hegimi")
        val panel = agentPanels.entries.firstOrNull { it.key !in closingWindowIds && columnViews.containsKey(it.key) }?.value
            ?: error("无法打开 hegimi")
        action(panel)
    }
}

internal fun MainActivity.DesktopHost.openIdeAgent(project: String, kind: String) {
    with(hostActivity) {
        addWindow(agentApp(), DisplayMode.PlaceholderSurface, "IDE 智能体")
        if (project.isNotBlank()) {
            agentPanels.values.firstOrNull()?.showDraft(
                "请协助开发当前项目。\n项目路径：/asw/ide-workspace/$project\n项目类型：$kind\n"
            )
        }
    }
}

internal fun MainActivity.DesktopHost.openIdePermissionSettings(key: String) {
    with(hostActivity) {
        if (key in setOf("wireless", "shizuku", "root")) {
            toggleWirelessGuide(true)
            return
        }
        val packageUri = Uri.fromParts("package", packageName, null)
        val intent = when (key) {
            "install" -> Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            else -> return
        }
        runCatching { startActivity(intent) }
            .onFailure { DesktopFeedback.show(rootLayer, "此设备没有对应的系统授权页面") }
    }
}

internal fun MainActivity.DesktopHost.restrictedStorageShell(): RestrictedStorageShell? {
    with(hostActivity) {
        val adb = AndroidAdbBridge.get(applicationContext)
        val allowedRoot = RootCoreBridge.isAuthorized(applicationContext)
        val channel = when (customization.privilegeChannel) {
            DesktopPrivilegeChannel.Auto -> {
                val shizuku = ShizukuCoreBridge.get(this).status()
                when {
                    shizuku.permissionGranted && shizuku.privileged -> DesktopPrivilegeChannel.ShizukuSui
                    allowedRoot -> DesktopPrivilegeChannel.Root
                    adb.isConnected() -> DesktopPrivilegeChannel.WirelessAdb
                    else -> DesktopPrivilegeChannel.ShizukuSui
                }
            }
            else -> customization.privilegeChannel
        }
        return when (channel) {
            DesktopPrivilegeChannel.Root -> RestrictedStorageShell("Root", allowedRoot) { command ->
                val result = TerminalSession(applicationContext, onOutput = {}).runOnce(listOf("su", "-c", command), timeoutMs = 30_000L)
                RestrictedShellResult(result.success, result.output)
            }
            DesktopPrivilegeChannel.WirelessAdb -> RestrictedStorageShell("无线 ADB", adb.isConnected()) { command ->
                val result = adb.runShellChecked(command, timeoutMs = 30_000L)
                RestrictedShellResult(result.success, result.output)
            }
            else -> null
        }
    }
}

internal fun MainActivity.DesktopHost.windowAccessError(): String? = with(hostActivity) {
    when {
        !workspaceStarted && !DesktopSessionService.requested -> "请先在桌面设置中开启后台桌面会话"
        getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked -> "设备已锁定，桌面会话已暂停"
        else -> null
    }
}

internal fun MainActivity.DesktopHost.runWindowAutomation(id: Int, action: String, args: JSONObject, done: (ShellCommandResult) -> Unit) {
    with(hostActivity) {
        windowAccessError()?.let {
            done(ShellCommandResult(false, it))
            return
        }
        val operation = action.lowercase()
        if (id == 0) {
            if (operation == "observe") {
                if (!isRootLayerInitialized) {
                    done(ShellCommandResult(false, "错误：桌面视图尚未就绪"))
                    return
                }
                done(DesktopWindowAutomation.observe(rootLayer, JSONObject()
                    .put("kind", "desktop")
                    .put("window_id", 0)
                    .put("workspace_started", workspaceStarted)
                    .put("automation_scope", "app_local")
                    .put("physical_display", false)))
            } else {
                done(ShellCommandResult(false, "错误：桌面窗口 0 仅支持观察和截图，不向物理屏注入输入"))
            }
            return
        }
        if (id < 0) {
            done(ShellCommandResult(false, "错误：窗口 id 无效"))
            return
        }
        val frame = columnViews[id] as? BorderlessDesktopWindow
        if (frame == null || id in closingWindowIds) {
            done(ShellCommandResult(false, "窗口 $id 已关闭或不存在"))
            return
        }
        val embedded = embeddedSessions[id]
        val minimized = id in minimizedWindowIds
        val frozen = windowFreezeController.isFrozen(id)
        val displayCapture = embedded != null && (!workspaceStarted || !frame.isShown ||
            minimized || windowFreezeController.frozenBitmap(id) != null)
        if (operation == "screenshot_tap") {
            DesktopWindowAutomation.tapScreenshot(frame, embedded, displayCapture, args, done)
        } else if (operation == "observe") {
            val state = JSONObject()
                .put("window_id", id)
                .put("package", windowApps[id]?.packageName.orEmpty())
                .put("focused", niriManager.isFocused(id))
                .put("minimized", minimized)
                .put("frozen", frozen)
                .put("external_surface", embedded != null || aswViews.containsKey(id) || remoteHostViews.containsKey(id))
                .put("workspace_started", workspaceStarted)
                .put("automation_scope", if (embedded != null) "embedded_virtual_display" else "app_local")
                .put("physical_display", false)
            if (embedded == null) {
                done(DesktopWindowAutomation.observe(frame, state))
                return
            }
            if (!displayCapture) {
                val origin = IntArray(2).also(frame::getLocationInWindow)
                val surface = IntArray(2).also(embedded::getLocationInWindow)
                state.put("surface_x", surface[0] - origin[0]).put("surface_y", surface[1] - origin[1])
                    .put("surface_width", embedded.width).put("surface_height", embedded.height)
            }
            state.put("display_capture", displayCapture)
            embedded.observeAutomation { result ->
                val observation = runCatching { JSONObject(result.output) }.getOrNull()
                if (observation == null) {
                    done(result)
                } else {
                    val observedState = observation.optJSONObject("state") ?: JSONObject()
                    for (key in state.keys()) observedState.put(key, state.get(key))
                    observation.put("state", observedState)
                    done(result.copy(output = observation.toString()))
                }
            }
        } else if (embedded != null) {
            // Core input is scoped to this window's virtual display; it does not focus the host or touch Display 0.
            embedded.performAutomation(operation, args, done)
        } else {
            // Built-in windows are application-owned Views. Synthetic events stay inside that View tree.
            done(DesktopWindowAutomation.interact(frame, operation, args))
        }
    }
}

internal fun MainActivity.DesktopHost.captureWindowForCommand(id: Int, done: (Bitmap?) -> Unit) {
    with(hostActivity) {
        windowAccessError()?.let {
            WindowCapture.reportFailure(id, it)
            done(null)
            return
        }
        if ((window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            WindowCapture.reportFailure(
                id,
                "错误：截图被拒绝。Androiddesktop 宿主窗口启用了 FLAG_SECURE，不读取受保护画面；不会回退到物理屏幕。",
            )
            done(null)
            return
        }
        if (id == 0) {
            captureDesktopForCommand(done)
            return
        }
        val window = columnViews[id]
        if (window == null || id in closingWindowIds) {
            done(null)
            return
        }
        val minimized = id in minimizedWindowIds
        val frozenFrame = windowFreezeController.frozenBitmap(id)
        val embedded = embeddedSessions[id]
        val hostBackground = !workspaceStarted || !window.isShown
        if (embedded != null) {
            if (hostBackground || minimized || frozenFrame != null) {
                embedded.captureAutomationFrame { bitmap, _ -> done(bitmap) }
            } else {
                NiriWindowMotion.captureWindowScreenshot(window, done)
            }
        } else if (hostBackground) {
            DesktopWindowAutomation.captureLocal(window, done)
        } else if (minimized || frozenFrame != null) {
            val cached = frozenFrame ?: mobileThumbCache[id]
            done(cached?.takeUnless(Bitmap::isRecycled)?.copy(Bitmap.Config.ARGB_8888, false))
        } else {
            NiriWindowMotion.captureWindowScreenshot(window, done)
        }
    }
}

private fun MainActivity.DesktopHost.captureDesktopForCommand(done: (Bitmap?) -> Unit) {
    with(hostActivity) {
        if (!isRootLayerInitialized) {
            done(null)
            return
        }
        if (!isWindowLayerInitialized) {
            DesktopWindowAutomation.captureLocal(rootLayer, done)
            return
        }
        val layers = ArrayList<DesktopCompositeCapture.Layer>(windowLayer.childCount)
        for (index in 0 until windowLayer.childCount) {
            val frame = windowLayer.getChildAt(index) as? BorderlessDesktopWindow ?: continue
            val id = frame.windowId
            if (columnViews[id] !== frame || id in closingWindowIds) continue
            if (frame.visibility != View.VISIBLE || frame.alpha <= 0f) continue
            layers.add(DesktopCompositeCapture.Layer(frame, embeddedSessions[id]))
        }
        layers.sortWith(compareBy<DesktopCompositeCapture.Layer> { it.frame.z }
            .thenBy { windowLayer.indexOfChild(it.frame) })
        DesktopCompositeCapture.capture(
            root = rootLayer,
            windowLayer = windowLayer,
            layers = layers,
            done = done,
        )
    }
}

/**
 * 需求 18：`neko system <op>` 的系统操作实现。
 * 只做应用自身权限内可安全完成的操作，需要系统权限的项返回说明而不是伪造成功。
 */
internal fun MainActivity.DesktopHost.runShellSystemOperation(op: String, args: List<String>): String = with(hostActivity) {
    when (op) {
        "open" -> {
            val path = args.firstOrNull()
            val file = path?.let { java.io.File(it) }
            if (file == null || !file.isAbsolute || !file.isFile || !file.canRead()) {
                "错误：请指定一个当前可读取的绝对文件路径"
            } else {
                openFileDocument(file, choose = args.getOrNull(1) == "choose")
                "已交给文件打开服务：${file.name}"
            }
        }
        "info" -> buildString {
            append("设备: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
            append("Android: ").append(android.os.Build.VERSION.RELEASE).append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
            append("屏幕: ").append(resources.displayMetrics.widthPixels).append('x').append(resources.displayMetrics.heightPixels).append('\n')
            append("桌面窗口: ").append(niriManager.snapshot().windows.size)
        }
        "brightness" -> {
            val percent = args.firstOrNull()?.toIntOrNull()
            if (percent == null) {
                "当前亮度: ${android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, -1)}"
            } else if (!android.provider.Settings.System.canWrite(this)) {
                "错误：需要 WRITE_SETTINGS 授权（设置 → 特殊应用权限 → 修改系统设置）"
            } else {
                val value = (255 * percent.coerceIn(0, 100) / 100)
                android.provider.Settings.System.putInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, value)
                "亮度已设为 $percent%($value/255)"
            }
        }
        "volume" -> {
            val audio = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val percent = args.firstOrNull()?.toIntOrNull()
            if (percent == null) {
                "当前媒体音量: ${audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}/${audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)}"
            } else {
                val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                val target = (max * percent.coerceIn(0, 100) / 100)
                audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, target, 0)
                "媒体音量已设为 $percent%($target/$max)"
            }
        }
        "wifi" -> "Wi-Fi 状态查询受平台限制，请使用系统设置面板"
        "notify" -> {
            val text = args.joinToString(" ").ifBlank { "NEKO 通知" }
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    return@runCatching null
                }
                val manager = androidx.core.app.NotificationManagerCompat.from(this)
                val channelId = "neko_shell"
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).createNotificationChannel(
                        android.app.NotificationChannel(channelId, "NEKO 命令通知", android.app.NotificationManager.IMPORTANCE_DEFAULT),
                    )
                }
                manager.notify(
                    (System.currentTimeMillis() % 100000).toInt(),
                    androidx.core.app.NotificationCompat.Builder(this, channelId)
                        .setSmallIcon(R.drawable.ic_desktop_24)
                        .setContentTitle("NEKO 终端")
                        .setContentText(text)
                        .setAutoCancel(true)
                        .build(),
                )
                true
            }.getOrNull()?.let { "已发送通知：$text" } ?: "错误：缺少通知权限"
        }
        else -> "错误：未支持的系统操作 $op（可用：info / open / brightness / volume / wifi / notify）"
    }
}

/**
 * Every hosted tool lives in one package namespace: settings, files, browser, documents, the four
 * builtin media editors, the wireless guide and the Material dialogs. One prefix test decides
 * whether a launch is a hosted panel or a real Android app, so a new tool cannot silently fall
 * through to the external-app path the way Office and the media editors previously did.
 */
internal fun MainActivity.DesktopHost.isHostedToolApp(app: DesktopApp): Boolean = with(hostActivity) { app.packageName.startsWith(internalToolPackagePrefix) }

internal fun MainActivity.DesktopHost.isManagedImportCopy(uri: Uri): Boolean = with(hostActivity) {
    uri.scheme == "file" &&
        uri.path?.startsWith(java.io.File(cacheDir, "file_manager_open").absolutePath + java.io.File.separator) == true
}

internal fun MainActivity.DesktopHost.openOfficeDocument(uri: Uri, title: String) {
    with(hostActivity) {
        val source = OfficeSource(uri, title)
        if (!SelfOfficeFormats.supports(source)) {
            showDesktopMaterialDialog(
                DesktopMaterialDialogSpec(
                    title = "当前不能编辑此文档",
                    message = SelfOfficeFormats.unsupportedMessage(source),
                    positiveAction = DesktopMaterialDialogAction("close", "关闭"),
                ),
            )
            return
        }
        val sourceKey = SelfOfficeFormats.sourceKey(source)
        val existingWindowId = officeSourceKeys.entries.firstOrNull { (id, key) ->
            key == sourceKey && columnViews.containsKey(id) && id !in closingWindowIds
        }?.key.takeUnless { isManagedImportCopy(uri) }
        if (existingWindowId != null) {
            focusColumn(existingWindowId)
            toggleLauncher(false)
            updateConsole("复用已打开的文档 · windowId=$existingWindowId · uri=$uri")
            return
        }
        val app = if (SelfOfficeFormats.family(requireNotNull(SelfOfficeFormats.extension(source))) == OfficeFamily.Spreadsheet) spreadsheetApp() else officeApp()
        addWindow(app.copy(label=title), DisplayMode.PlaceholderSurface, title, allowDuplicate=true, officeInitial=source)
    }
}

internal fun MainActivity.DesktopHost.mediaApp(kind: BuiltinMediaKind): DesktopApp = with(hostActivity) {
    DesktopApp(
        label = when (kind) { BuiltinMediaKind.Audio -> "音乐"; BuiltinMediaKind.Video -> "视频"; BuiltinMediaKind.Image -> "图片"; BuiltinMediaKind.Text -> "文本" },
        packageName = "io.github.androiddesktop.internal.media.${kind.name.lowercase()}",
        glyph = when (kind) { BuiltinMediaKind.Audio -> "♫"; BuiltinMediaKind.Video -> "▶"; BuiltinMediaKind.Image -> "▧"; BuiltinMediaKind.Text -> "≡" },
        description = "Androiddesktop 内置程序",
    )
}

internal fun MainActivity.DesktopHost.mediaKind(app: DesktopApp) = with(hostActivity) { BuiltinMediaKind.entries.firstOrNull { mediaApp(it).packageName == app.packageName } }

internal fun MainActivity.DesktopHost.openBuiltinMedia(kind: BuiltinMediaKind, source: Uri, title: String) {
    with(hostActivity) {
        addWindow(mediaApp(kind).copy(label=title), DisplayMode.PlaceholderSurface, title, allowDuplicate=true,
            mediaInitial=source to title)
    }
}

internal fun MainActivity.DesktopHost.openFileDocument(file: java.io.File, title: String = file.name, choose: Boolean = false) = with(hostActivity) { fileApplicationRouter.open(file, title, choose) }

internal fun MainActivity.DesktopHost.installDesktopApkIfDesktop(file: java.io.File): Boolean {
    with(hostActivity) {
        if (customization.displayMode != DesktopDisplayMode.Desktop) return false
        fileApplicationRouter.installDesktopApk(file)
        return true
    }
}

internal fun MainActivity.DesktopHost.openDesktopDocument(request: DesktopDocumentRequest): Boolean {
    with(hostActivity) {
        if (!desktopWindowModeActive()) return false
        val packageName = request.packageName
        val userId = android.os.Process.myUid() / 100_000
        val app = launchableAppsCache?.firstOrNull { it.packageName == packageName && it.userId == userId }
            ?: DesktopApp(request.appLabel, packageName, request.appLabel.take(1), packageName, userId)
        addWindow(
            app, DisplayMode.PrivilegedVirtualDisplay, request.title,
            allowDuplicate = true, initialDocument = request,
        )
        return true
    }
}

internal fun MainActivity.DesktopHost.openInstalledMarketApp(packageName: String) {
    with(hostActivity) {
        val userId = android.os.Process.myUid() / 100_000
        val cached = launchableAppsCache?.firstOrNull { it.packageName == packageName && it.userId == userId }
        if (cached != null) {
            openAppFromChrome(cached)
            return
        }
        launcherStateExecutor.execute {
            val app = launcherRepository.resolvePackage(packageName)?.let(launcherRepository::appWithOverrides)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (app != null) openAppFromChrome(app)
                else DesktopFeedback.show(rootLayer, getString(R.string.android_app_launch_failed, packageName))
            }
        }
    }
}

internal fun MainActivity.DesktopHost.refreshInterfaceLanguage(previous: List<DesktopApp>) {
    val old = previous.associateBy { it.instanceKey }
    val localized = builtinDesktopApps().associateBy { it.instanceKey }
    fun localize(app: DesktopApp): DesktopApp {
        val initial = old[app.instanceKey] ?: return app
        val next = localized[app.instanceKey] ?: return app
        if (app.label != initial.label) return app
        return app.copy(label = next.label)
    }
    launchableAppsCache = launchableAppsCache?.map(::localize)
    windowApps.entries.toList().forEach { (id, app) ->
        val next = localize(app)
        if (next.label != app.label) {
            updateBuiltinWindowTitle(id, next.label)
            niriManager.updateAppLabel(id, next.label)
        }
        (columnViews[id] as? BorderlessDesktopWindow)?.refreshLanguage()
    }
    if (isDesktopItemHostInitialized) desktopItemHost.refresh(animate = false)
}

internal fun MainActivity.DesktopHost.windowTitle(app: DesktopApp): String {
    val name = builtinDisplayApp(app).label
    return if (app.label == name || app.label.isBlank()) name else "$name · ${app.label}"
}

internal fun MainActivity.DesktopHost.updateBuiltinWindowTitle(id: Int, title: String) {
    with(hostActivity) {
        val app = windowApps[id]?.copy(label=title) ?: return
        windowApps[id] = app
        desktopWindows[id]?.let { desktopWindows[id] = it.copy(app=app) }
        (columnViews[id] as? BorderlessDesktopWindow)?.updateTitle(windowTitle(app))
        (mediaPanels[id] as? MediaStartPanel)?.updateTitle(title)
        dockState.gallery?.updateTitle(id, title)
        refreshDockApps()
    }
}

/**
 * A launcher snapshot can carry a new label for a package that is already open (a renamed
 * clone, for example). Non-built-in windows take that label so the top bar, Dock and window
 * chrome stop showing the previous name; built-in windows keep their file/document title.
 */
internal fun MainActivity.DesktopHost.syncRunningAppLabels(apps: List<DesktopApp>) {
    with(hostActivity) {
        val byIdentity = apps.associateBy { it.instanceKey }
        windowApps.entries.toList().forEach { (id, running) ->
            if (isHostedToolApp(running)) return@forEach
            val current = byIdentity[running.instanceKey] ?: return@forEach
            if (current.label == running.label) return@forEach
            updateBuiltinWindowTitle(id, current.label)
        }
    }
}

/** 内置自有应用（设置/文件/浏览器/文档/表格/市场/终端/Agent/四个媒体编辑器），顺序固定。 */
internal fun MainActivity.DesktopHost.defaultBuiltinDesktopApps(): List<DesktopApp> = with(hostActivity) {
    listOf(settingsApp(), fileManagerApp(), archiveApp(), browserApp(), officeApp(), spreadsheetApp(), marketApp(), terminalApp(), agentApp(), ideApp(), captureApp(), aswApp(), remoteHostApp()) +
            BuiltinMediaKind.entries.map(::mediaApp) +
            if (Build.VERSION.SDK_INT >= 29 && customization.displayMode == DesktopDisplayMode.Android) {
                listOf(DesktopApp(desktopText("台前调度"), STAGE_PACKAGE, "▤", desktopText("多任务平铺、连排分屏与多窗口")))
            } else emptyList()
}

internal fun MainActivity.DesktopHost.builtinDesktopApps(): List<DesktopApp> = with(hostActivity) {
    defaultBuiltinDesktopApps().map { app ->
        app.copy(label = launcherRepository.labelOverride(app.packageName).ifBlank { app.label })
    }
}

internal fun MainActivity.DesktopHost.builtinDisplayApp(app: DesktopApp): DesktopApp {
    // A running Android app already has its label. Building the entire tool
    // catalog per tile also crosses JNI for every tool's instance identity.
    if (!isHostedToolApp(app)) return app
    return builtinDesktopApps().firstOrNull { it.instanceKey == app.instanceKey } ?: app
}

internal fun MainActivity.DesktopHost.withInternalLauncherApps(systemApps: List<DesktopApp>): List<DesktopApp> {
    with(hostActivity) {
        val profiles = launcherProfiles
        val managedClones = launcherRepository.cloneApps().associateBy { it.instanceKey }
        val visibleProfiles = profiles.apps.map { managedClones[it.instanceKey] ?: it }
        val privateClones = managedClones.values.filter { it.userId !in profiles.knownProfileIds }
        return builtinDesktopApps() + systemApps + visibleProfiles + privateClones
    }
}

internal fun MainActivity.DesktopHost.mobileAppVisible(app: DesktopApp): Boolean = with(hostActivity) {
    customization.displayMode != DesktopDisplayMode.Android ||
            !isHostedToolApp(app) || mobileBuiltinVisibility.isVisible(app.packageName)
}

internal fun MainActivity.DesktopHost.refreshMobileBuiltinVisibility() {
    with(hostActivity) {
        launcherRenderedGeneration = -1
        launchableAppsCache?.let { renderLauncherApps(it, launcherQuery) }
        if (isDesktopItemHostInitialized) desktopItemHost.refresh(animate = false)
        refreshDockApps()
    }
}


@androidx.annotation.RequiresApi(26)
internal fun MainActivity.DesktopHost.confirmShortcut(intent: Intent) {
    val request = runCatching { pinnedShortcutStore.pending(intent) }.getOrElse {
        DesktopFeedback.show(rootLayer, "请求已失效或当前应用不是默认桌面", true)
        return
    }
    val info = requireNotNull(request.shortcutInfo)
    hostActivity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
        title = "添加到当前桌面",
        message = "${info.shortLabel}\n${info.`package`}",
        positiveAction = DesktopMaterialDialogAction("add", "添加") {
            runCatching {
                val previous = pinnedShortcutStore.existing(request, desktopItemStore)
                val point = if (previous == null) desktopItemHost.firstFreeDesktopCell() else 0 to 0
                if (point == null) {
                    DesktopFeedback.show(rootLayer, R.string.desktop_grid_full)
                } else {
                    val app = pinnedShortcutStore.acceptConfirmed(request, desktopItemStore, point.first, point.second)
                    iconPreloader.invalidate(listOf(iconPreloader.cacheKey(app)))
                    desktopItemHost.refresh()
                    desktopItemHost.refreshIcons()
                }
            }.onFailure { DesktopFeedback.show(rootLayer, "无法固定快捷方式，系统请求已失效或权限不足", true) }
        },
        negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
    ))
}
