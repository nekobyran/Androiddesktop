package io.github.androiddesktop

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.MainActivity.ResizableLauncherLayout

internal class DesktopActivityServicesState {
    lateinit var console: TextView
        lateinit var homeStatusChip: TextView
    var coreCheckInFlight = false
    var lastConsoleText = ""
    val internalWirelessPackage = "io.github.androiddesktop.internal.wireless"
    var cloneCatalogLoaded = false
    var cloneCatalogRefreshing = false
        var lastCopiedCoreFailure = ""
    var lastCopiedCoreFailureAtMs = 0L
    val isConsoleInitialized get() = ::console.isInitialized
    val isHomeStatusChipInitialized get() = ::homeStatusChip.isInitialized
}

private fun MainActivity.DesktopHost.buildWirelessGuidePanel(): WirelessDebugGuidePanel = with(hostActivity) {
    WirelessDebugGuidePanel(
        host = this,
        hostPackage = packageName,
        targetPackageProvider = { lastTargetPackage },
        sessionSummaryProvider = { sessionSummary() },
        initialPrivilegeChannel = customization.privilegeChannel,
        onPrivilegeChannelChanged = ::applyPrivilegeChannelChoice,
        onClose = {
            coreGuideDismissedByUser = true
            applicationsState.stageEntry.cancelPending()
            toggleWirelessGuide(false)
        },
        onSetupComplete = {
            markCoreReady("特权 CORE 已认证并运行")
            val resumed = embeddedSessions.values.count { it.retryAfterCoreReady() }
            if (resumed > 0) {
                updateConsole("特权 CORE 已就绪 · 已继续启动 $resumed 个等待授权的应用窗口")
            }
            if (onboardingOverlay.isCoreSetupVisible()) toggleWirelessGuide(false)
        },
        onWirelessDebugSettingsOpened = {
            pendingWirelessDebugSettingsReturn = true
        },
        onPairingServiceDiscovered = { endpoint ->
            handlePairingServiceDiscovered(endpoint)
        },
        onMessage = { message ->
            updateConsole(message)
            autoCopyCoreFailure(message)
        }
    )
}

private fun MainActivity.DesktopHost.ensureWirelessGuidePanel() {
    with(servicesState) {
        with(hostActivity) {
            val existingId = wirelessGuideWindowId
            if (wirelessGuidePanel != null && existingId != null && columnViews.containsKey(existingId)) return

            val id = windowSeq++
            val app = DesktopApp("无线调试", internalWirelessPackage, "⇄", "本机 ADB TLS 配对与 shell core 状态")
            val initialBounds = DesktopCoreNative.defaultCenteredWindowBounds(
                parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
                parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
                inset = dp(8),
                preferredWidth = dp(700),
                preferredHeight = dp(460),
                cascadeIndex = columnViews.size,
                cascadeStep = dp(12),
            )
            val state = niriManager.addWindow(
                id = id,
                app = app,
                initialFloatingBounds = initialBounds,
                openFloating = customization.windowMode == DesktopWindowMode.Freeform,
                width = if (customization.windowMode == DesktopWindowMode.Rules) NiriColumnWidth.Half else null,
            )
            desktopWindows[id] = DesktopWindow(id, app, Rect(initialBounds), DisplayMode.PlaceholderSurface, "无线调试与特权 CORE")
            windowApps[id] = app
            val panel = buildWirelessGuidePanel()
            val frame = createManagedWindow(id, panel)
            wirelessGuideWindowId = id
            wirelessGuidePanel = panel
            attachManagedWindow(id, frame, initialBounds)
            refreshDockApps()
            applyWorkspaceState(state)
            NiriWindowMotion.openWindow(frame, customization.windowOpenAnimation)
        }
    }
}

internal fun MainActivity.DesktopHost.showCoreSessionContract() {
    with(hostActivity) {
        val targetPackage = lastTargetPackage
        updateConsole(corePlanner.sessionBlueprint(targetPackage, Rect(dp(80), dp(80), dp(920), dp(720))) + "\n" + niriManager.describe())
    }
}

internal fun MainActivity.DesktopHost.showPerformanceSnapshot() {
    with(hostActivity) {
        val sessionCount = embeddedSessions.size
        val sessions = embeddedSessions.entries.joinToString("\n") { (id, session) ->
            val state = session.currentState
            "window=$id display=${state.displayId ?: "-"} launched=${state.launched} createMs=${state.displayCreateMs?.let { "%.2f".format(it) } ?: "-"} initialReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) } ?: "-"} resumeMs=${state.foregroundResumeMs?.let { "%.2f".format(it) } ?: "-"}"
        }
        showDiagnosticConsole("正在后台采样 PSS / heap / refresh rate…")
        CoreIoDispatcher.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val snapshot = PerformanceDiagnostics.snapshot(hostActivity, sessionCount)
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            val report = snapshot.toHumanReport() +
                if (sessions.isNotEmpty()) "\n$sessions" else ""
            Log.i("AndroiddesktopPerf", "diagnosticsSnapshotMs=${"%.2f".format(elapsedMs)}")
            runOnUiThread {
                if (!isFinishing && !isDestroyed) updateConsole(report)
            }
        }
    }
}

internal fun MainActivity.DesktopHost.requestHomeRole() {
    with(hostActivity) {
        val before = HomeRoleController.status(this)
        if (before.isDefaultHome) {
            showDiagnosticConsole(HomeRoleController.userGuide(this))
            refreshHomeRoleStatus()
            return
        }
        val request = HomeRoleController.requestIntent(this)
        val launched = runCatching {
            homeRoleLauncher.launch(request)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
        }
        updateConsole(HomeRoleController.userGuide(this))
        DesktopFeedback.show(rootLayer, "请在 Android 系统界面中选择主屏幕应用")
    }
}

internal fun MainActivity.DesktopHost.refreshHomeRoleStatus() {
    with(servicesState) {
        with(hostActivity) {
            if (!isHomeStatusChipInitialized) return
            val status = HomeRoleController.status(this)
                    homeStatusChip.text = "⌂"

            homeStatusChip.contentDescription = if (status.isDefaultHome) {
                "Androiddesktop 当前已是桌面主屏幕应用"
            } else {
                "设置 Androiddesktop 为桌面主屏幕应用"
            }
        }
    }
}

private fun MainActivity.DesktopHost.sessionSummary(): String {
    with(hostActivity) {
        val total = embeddedSessions.size
        val ready = embeddedSessions.values.count { it.currentState.launched }
        return when {
            total == 0 -> "尚未创建窗口"
            ready == total -> "$ready/$total 会话已就绪"
            else -> "$ready/$total 会话已就绪 · 其余等待 core"
        }
    }
}

internal fun MainActivity.DesktopHost.copyCoreCommands() {
    with(hostActivity) {
        val targetPackage = lastTargetPackage
        val commands = corePlanner.coreLaunchScript(targetPackage, Rect(dp(80), dp(80), dp(920), dp(720)))
        copyText("Androiddesktop privileged core bootstrap", commands)
        updateConsole(commands)
        DesktopFeedback.show(rootLayer, "无线调试/核心脚本已复制")
    }
}

internal fun MainActivity.DesktopHost.showWirelessDebugGuide(required: Boolean = false, refresh: Boolean = true) {
    with(hostActivity) {
        if (!required) coreGuideDismissedByUser = false
        ensureWirelessGuidePanel()
        wirelessGuidePanel?.setRequiredSetup(required)
        updateConsole(
            if (required) {
                "需要恢复特权 CORE。优先启动并授权 Shizuku/Sui；没有 Shizuku 时再使用内置 Wireless ADB 配对。该窗口可以随时关闭。"
            } else {
                "特权通道窗口已打开：优先检测 Shizuku/Sui 的运行、授权和 UID；Wireless ADB/mDNS/TLS 仅作为备用通道。"
            }
        )
        toggleWirelessGuide(true, refresh)
        // 只有自动/无线调试通道才需要配对通知权限；显式 Root / Shizuku 不在打开窗口时索要。
        if (customization.privilegeChannel == DesktopPrivilegeChannel.Auto ||
            customization.privilegeChannel == DesktopPrivilegeChannel.WirelessAdb) {
            rootLayer.post {
                if (!isFinishing && !isDestroyed) ensurePairingNotificationPermission()
            }
        }
    }
}

/**
 * 授权弹窗里切换特权通道：只持久化偏好供后续 bootstrap/恢复使用，
 * 不关闭重建引导窗口、不立即拉起权限、也不终止已运行的核心。
 */
private fun MainActivity.DesktopHost.applyPrivilegeChannelChoice(channel: DesktopPrivilegeChannel) {
    with(hostActivity) {
        if (customization.privilegeChannel == channel) return
        customization = customization.copy(privilegeChannel = channel)
        customizationStore.save(customization)
        updateConsole("特权通道已切换为 ${DesktopCoreNative.privilegeChannelLabelNative(channel.ordinal)} · 已运行核心保持不动")
    }
}

internal fun MainActivity.DesktopHost.toggleWirelessGuide(show: Boolean, refresh: Boolean = true) {
    with(hostActivity) {
        if (show) {
            ensureWirelessGuidePanel()
            val panel = wirelessGuidePanel ?: return
            val id = wirelessGuideWindowId ?: return
            toggleLauncher(false)
            toggleToolsPanel(false)
            toggleConsolePanel(false)
            if (refresh) panel.refreshStatus()
            applyWorkspaceState(niriManager.focusWindow(id))
        } else {
            val id = wirelessGuideWindowId ?: return
            WirelessPairingNotification.cancel(this)
            removeColumn(id)
        }
    }
}

private fun MainActivity.DesktopHost.wirelessPairingCompletedBefore(): Boolean = with(hostActivity) { onboardingPrefs.getBoolean("wireless_pairing_complete_v1", false) }

private fun MainActivity.DesktopHost.recoverCorePreferred(reason: String): PrivilegedCoreRecovery.Result = with(hostActivity) {
    PrivilegedCoreRecovery.recover(
            context = this,
            privilegeChannel = customization.privilegeChannel,
            reason = reason,
        )
}

internal fun MainActivity.DesktopHost.requestDesktopModeAuthorization() {
    with(hostActivity) {
        if (!desktopWindowModeActive()) return
        val bridge = ShizukuCoreBridge.get(this)
        val status = bridge.status()
        val rootAuthorized = RootCoreBridge.isAuthorized(this)
        val shizukuReady = status.permissionGranted && status.privileged
        // 已有明确授权的通道：静默恢复，不弹选择窗。
        val authorized = when (customization.privilegeChannel) {
            DesktopPrivilegeChannel.Root -> rootAuthorized
            DesktopPrivilegeChannel.ShizukuSui -> shizukuReady
            DesktopPrivilegeChannel.Auto -> rootAuthorized || shizukuReady
            else -> false
        }
        if (authorized) {
            probeCoreOnly(resetGuideDismissal = true)
            return
        }
        // 未授权时先展示通道选择，由用户在弹窗里显式选择并授权；
        // 不在进入桌面/首次启动时自动弹出 Shizuku 权限请求。
        toggleWirelessGuide(true)
        DesktopFeedback.show(rootLayer, getString(R.string.desktop_mode_authorization_required))
    }
}

internal fun MainActivity.DesktopHost.detectCoreOnStartup() {
    if (windowRecovery.waitingForService) return
    with(servicesState) {
        with(hostActivity) {
            if (!desktopWindowModeActive()) {
                updateCoreStatusUi(true, getString(R.string.android_desktop_core_not_required), "ANDROID")
                return
            }
            if (coreCheckInFlight) return
            coreGuideDismissedByUser = false
            coreCheckInFlight = true
            updateCoreStatusUi(null, "正在检测特权 CORE")
            CoreIoDispatcher.execute {
                val initialPing = displayClient.ping(350)
                if (initialPing.success) {
                    // A surviving shell socket does not attach the local Surface service
                    // to a newly created desktop process.
                    val channel = customization.privilegeChannel
                    if (channel == DesktopPrivilegeChannel.Auto || channel == DesktopPrivilegeChannel.ShizukuSui) {
                        ShizukuCoreBridge.get(applicationContext).reconnectSurfaceService()
                    }
                    runOnUiThread {
                        coreCheckInFlight = false
                        markCoreReady("检测到已运行的特权 CORE")
                    }
                    return@execute
                }

                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                        updateCoreStatusUi(null, "CORE 未运行，正在恢复已授权的特权通道")
                    }
                }

                val recovery = recoverCorePreferred("startup")
                runOnUiThread {
                    coreCheckInFlight = false
                    when {
                        recovery.coreStarted -> markCoreReady(recovery.message, recovery.channel)
                        recovery.directShellReady -> markAdbShellReady(recovery.message)
                        ShizukuCoreBridge.get(this).coreStartPending() -> {
                            updateCoreStatusUi(null, "CORE 启动仍在继续 · ${recovery.message}", "SHIZUKU")
                            updateConsole("${buildNiriIntro()}\n\n${recovery.message}")
                        }
                        else -> {
                            onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                            updateCoreStatusUi(false, recovery.message, recovery.channel)
                            updateConsole("${buildNiriIntro()}\n\n${recovery.message}")
                            autoCopyCoreFailure(recovery.message, force = true)
                            if (embeddedSessions.isEmpty() && !coreGuideDismissedByUser && !isFinishing && !isDestroyed) {
                                Log.i("AndroiddesktopCoreRecovery", "reason=startup opening-required-guide zeroAppSessions=true")
                                showWirelessDebugGuide(required = true, refresh = true)
                            } else {
                                wirelessGuidePanel?.setRequiredSetup(true)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.probeCoreOnly(resetGuideDismissal: Boolean = false) {
    if (windowRecovery.waitingForService) return
    with(servicesState) {
        with(hostActivity) {
            if (!desktopWindowModeActive()) {
                updateCoreStatusUi(true, getString(R.string.android_desktop_core_not_required), "ANDROID")
                return
            }
            if (coreCheckInFlight) return
            if (resetGuideDismissal) coreGuideDismissedByUser = false
            coreCheckInFlight = true
            CoreIoDispatcher.execute {
                val ping = PrivilegedCoreClient(this).ping(350)
                if (ping.success) {
                    runOnUiThread {
                        coreCheckInFlight = false
                        markCoreReady("特权 CORE 已认证并运行")
                    }
                    return@execute
                }

                val recovery = recoverCorePreferred("probe")
                runOnUiThread {
                    coreCheckInFlight = false
                    when {
                        recovery.coreStarted -> markCoreReady(recovery.message, recovery.channel)
                        recovery.directShellReady -> markAdbShellReady(recovery.message)
                        ShizukuCoreBridge.get(this).coreStartPending() -> {
                            updateCoreStatusUi(null, recovery.message, "SHIZUKU")
                            updateConsole("${buildNiriIntro()}\n\n${recovery.message}")
                        }
                        else -> {
                            onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                            updateCoreStatusUi(false, recovery.message, recovery.channel)
                            updateConsole("${buildNiriIntro()}\n\n${recovery.message}")
                            autoCopyCoreFailure(recovery.message, force = true)
                            wirelessGuidePanel?.setRequiredSetup(true)
                        }
                    }
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.markCoreReady(message: String, channel: String = "CORE") {
    with(hostActivity) {
        windowRecovery.reconnect()
        syncCoreWorkspaceVisibility()
        onboardingPrefs.edit()
            .putBoolean("core_setup_complete_v2", true)
            .apply()
        updateCoreStatusUi(true, message, channel)
        applicationsState.stageEntry.resumePending(this@markCoreReady)
        WirelessPairingNotification.cancel(this)
        updateConsole("${buildNiriIntro()}\n\n$message")
        refreshManagedCloneCatalog()
        embeddedSessions.values.toList().forEach { it.retryAfterCoreReady() }
        wirelessGuidePanel?.refreshStatus()
    }
}

internal fun MainActivity.DesktopHost.refreshManagedCloneCatalog(force: Boolean = false) {
    with(servicesState) {
        with(hostActivity) {
            if (cloneCatalogRefreshing || (force != cloneCatalogLoaded)) return
            cloneCatalogRefreshing = true
            appCloneController.refresh { refreshed ->
                cloneCatalogRefreshing = false
                cloneCatalogLoaded = refreshed.isSuccess
                if (isFinishing || isDestroyed) return@refresh
                refreshed.onSuccess {
                    val active = launcherRepository.cloneApps().mapTo(HashSet()) { it.instanceKey }
                    val currentUserId = android.os.Process.myUid() / 100_000
                    windowApps.values.filter { it.userId != currentUserId &&
                        it.userId !in launcherProfiles.knownProfileIds && it.instanceKey !in active }
                        .forEach { closeUninstalledAppWindows(it.packageName, it.userId) }
                    scheduleLauncherProfileRefresh()
                }.onFailure { error -> Log.w("AndroiddesktopClones", "catalog refresh failed: ${error.message}") }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.markAdbShellReady(message: String) {
    with(hostActivity) {
        onboardingPrefs.edit()
            .putBoolean("wireless_pairing_complete_v1", true)
            .putBoolean("core_setup_complete_v2", false)
            .apply()
        updateCoreStatusUi(true, message, "ADB")
        WirelessPairingNotification.cancel(this)
        updateConsole("${buildNiriIntro()}\n\n$message")
                            autoCopyCoreFailure(message, force = true)
        wirelessGuidePanel?.refreshStatus()
    }
}

internal fun MainActivity.DesktopHost.autoCopyCoreFailure(message: String, force: Boolean = false) {
    with(servicesState) {
        with(hostActivity) {
            val detail = message.trim()
            if (detail.isEmpty() || (!force && !looksLikeCoreFailure(detail))) return
            val now = SystemClock.elapsedRealtime()
            if (detail == lastCopiedCoreFailure && now - lastCopiedCoreFailureAtMs < 4_000L) return
            val versionName = runCatching {

                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrNull().orEmpty().ifBlank { "unknown" }
            val report = buildString {
                appendLine("Androiddesktop CORE ERROR")
                appendLine("package=$packageName version=$versionName")
                appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")

                            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}")
                            val shizukuBridge = ShizukuCoreBridge.get(hostActivity)
                val shizuku = shizukuBridge.status()
                appendLine("shizukuBinderAlive=${shizuku.binderAlive} shizukuPermissionGranted=${shizuku.permissionGranted} shizukuUid=${shizuku.uid ?: "none"}")
                            appendLine("shizukuCore=${shizukuBridge.diagnosticSummary()}")
                appendLine("adbCore=${AndroidAdbBridge.get(hostActivity).coreBootstrapDiagnostic()}")
                appendLine("wirelessPairingCompletedBefore=${wirelessPairingCompletedBefore()}")

                append(detail)
            }
                    val copied = runCatching {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Androiddesktop core error", report))
            }.isSuccess
            if (copied) {
                lastCopiedCoreFailure = detail
                lastCopiedCoreFailureAtMs = now
                DesktopFeedback.show(rootLayer, "Core 错误已自动复制")
            }
        }
    }
}

private fun MainActivity.DesktopHost.looksLikeCoreFailure(message: String): Boolean {
    with(hostActivity) {
        val lower = message.lowercase()
        if (!lower.contains("core")) return false
        return message.contains("失败") ||
            message.contains("异常") ||
            message.contains("未就绪") ||
            message.contains("未运行") ||
            message.contains("未启动") ||
            message.contains("清单") ||
            lower.contains("persistent core")
    }
}

internal fun MainActivity.DesktopHost.updateCoreStatusUi(ready: Boolean?, detail: String, channel: String = "CORE") {
    with(hostActivity) {
        topBarCoreStatusLabel = when {
            ready == true && channel == "SHIZUKU" -> "Shz"
            ready == true && channel == "ADB" -> "ADB"
            ready == true -> "CORE"
            ready == false && channel == "SHIZUKU" -> "Shz!"
            ready == false && channel == "ADB" -> "ADB!"
            ready == false -> "CORE!"
            else -> "…"
        }
        topBarCoreStatusDescription = "androiddesktop-core-status · $channel · $detail"
    }
}

internal fun MainActivity.DesktopHost.registerShizukuCoreAvailabilityListener() {
    with(hostActivity) {
        if (shizukuAvailabilityListenerRegistered) return
        ShizukuCoreBridge.get(this).addAvailabilityListener(shizukuCoreAvailabilityListener)
        shizukuAvailabilityListenerRegistered = true
    }
}

internal fun MainActivity.DesktopHost.scheduleShizukuCoreRecovery(reason: String) {
    with(servicesState) {
        with(hostActivity) {
            if (!isRootLayerInitialized || isFinishing || isDestroyed) return
            // A reconnect uses the already authorized daemon. It need not wait
            // behind an unrelated wireless ADB attempt or a full core probe.
            windowRecovery.reconnect()
            shizukuRecoveryRunnable?.let(rootLayer::removeCallbacks)
            val task = Runnable {
                shizukuRecoveryRunnable = null
                if (isFinishing || isDestroyed) return@Runnable
                if (!onboardingPrefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false) && !onboardingOverlay.isCoreSetupVisible()) return@Runnable
                val channel = customizationStore.load().privilegeChannel
                val plan = DesktopCoreNative.privilegeChannelPlan(channel.ordinal).toList()
                if (PrivilegedCoreRecovery.BACKEND_SHIZUKU_SUI !in plan) return@Runnable
                val shizuku = ShizukuCoreBridge.get(this).status()
                Log.i(
                    "AndroiddesktopShizuku",
                    "lifecycle reason=$reason binder=${shizuku.binderAlive} permission=${shizuku.permissionGranted} uid=${shizuku.uid ?: -1} coreCheckInFlight=$coreCheckInFlight plan=${plan.joinToString()}",
                )
                wirelessGuidePanel?.refreshStatus()
                if (!coreCheckInFlight) probeCoreOnly(resetGuideDismissal = false)
            }
            shizukuRecoveryRunnable = task
            rootLayer.postDelayed(task, 180L)
        }
    }
}

internal fun MainActivity.DesktopHost.registerCoreStateReceiver() {
    with(hostActivity) {
        if (coreStateReceiverRegistered) return
        val filter = IntentFilter(WirelessPairingNotification.ACTION_CORE_STATE_CHANGED)
        ContextCompat.registerReceiver(
            this,
            coreStateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        coreStateReceiverRegistered = true
    }
}

internal fun MainActivity.DesktopHost.registerLauncherPackageReceiver() {
    with(hostActivity) {
        if (launcherPackageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, launcherPackageReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(
            this, desktopInstallReceiver, DesktopAppPackageEvents.installSucceededFilter(),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val profileFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
            addAction(Intent.ACTION_PROFILE_ADDED)
            addAction(Intent.ACTION_PROFILE_REMOVED)
        }
        ContextCompat.registerReceiver(this, launcherProfileStateReceiver, profileFilter, ContextCompat.RECEIVER_EXPORTED)
        getSystemService(LauncherApps::class.java)?.registerCallback(launcherProfileCallback)
        launcherPackageReceiverRegistered = true
    }
}

internal fun MainActivity.DesktopHost.scheduleLauncherProfileRefresh() {
    with(hostActivity) {
        if (!isRootLayerInitialized) return
        rootLayer.removeCallbacks(launcherProfileRefresh)
        rootLayer.post(launcherProfileRefresh)
    }
}

internal fun MainActivity.DesktopHost.applyLauncherProfiles(profiles: DesktopProfileApps.Snapshot) {
    with(hostActivity) {
        val available = profiles.apps.mapTo(HashSet()) { it.instanceKey }
        val removed = launcherProfiles.apps.filter { it.instanceKey !in available }
        launcherProfiles = profiles
        removed.forEach { app -> closeUninstalledAppWindows(app.packageName, app.userId) }
    }
}

internal fun MainActivity.DesktopHost.handleLauncherPackageEvent(action: String, packageName: String, replacing: Boolean) {
    with(hostActivity) {
        if (packageName == packageName()) return
        if (isFinishing || isDestroyed || launcherStateExecutor.isShutdown) return
        launcherStateExecutor.execute {
            if (action == Intent.ACTION_PACKAGE_REMOVED && replacing) return@execute
            // Read the committed snapshot inside the serialized state worker. The UI copy of
            // launcherRecords is intentionally not the source of truth: its publish is delayed.
            val next = LinkedHashMap(launcherRepository.loadCached().records)
            // Replace/delete the committed image before the snapshot and memory generation
            // advance, otherwise a concurrent render can cache the old PNG under the new epoch.
            if (action == Intent.ACTION_PACKAGE_REMOVED) {
                next.remove(packageName)
                launcherRepository.removePackage(packageName)
            } else {
                val record = launcherRepository.resolvePackage(packageName)
                if (record == null) {
                    next.remove(packageName)
                } else {
                    next[packageName] = record
                    launcherRepository.refreshSystemIcon(packageName)
                }
            }
            launcherRepository.persistRecords(next.values)
            iconPreloader.invalidatePackages(listOf(packageName))
            val systemApps = next.values.map(launcherRepository::appWithOverrides).sortedBy { it.label.lowercase() }
            iconPreloader.preloadAll(systemApps.filter { it.packageName == packageName })
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    if (customization.iconTheme == packageName) applyIconTheme(reload = true)
                    settingsPanels.values.forEach { it.refreshIconThemes() }
                    publishLauncherSnapshot(
                        withInternalLauncherApps(systemApps),
                        next,
                        "package:$action",
                    )
                    if (action == Intent.ACTION_PACKAGE_REMOVED) {
                        val userId = android.os.Process.myUid() / 100_000
                        closeUninstalledAppWindows(packageName, userId)
                    }
                }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.packageName(): String = with(hostActivity) { this.packageName }

internal fun MainActivity.DesktopHost.closeUninstalledAppWindows(packageName: String, userId: Int) {
    with(hostActivity) {
        windowApps.filterValues { it.packageName == packageName && it.userId == userId }
            .keys.forEach(::closeColumnConfirmed)
    }
}

private fun MainActivity.DesktopHost.handlePairingServiceDiscovered(endpoint: AndroidAdbBridge.PairingEndpoint) {
    with(hostActivity) {
        pendingPairingEndpoint = endpoint
        ensurePairingNotificationPermission(endpoint)
    }
}

internal fun MainActivity.DesktopHost.ensurePairingNotificationPermission(endpoint: AndroidAdbBridge.PairingEndpoint? = null) {
    with(hostActivity) {
        endpoint?.let { pendingPairingEndpoint = it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            pendingPairingEndpoint?.let { discovered ->
                pendingPairingEndpoint = null
                postPairingNotification(discovered)
            }
            return
        }
        if (pairingPermissionDialog != null) return

        pairingPermissionDialog = showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "无线调试通知权限",
                message = "允许通知后，Androiddesktop 可以在发现本机无线调试配对服务时显示 6 位配对码快捷输入。即使不允许，也仍可在无线调试窗口内手动输入配对码。",
                negativeAction = DesktopMaterialDialogAction("not_now", "暂不允许") {
                    pendingPairingEndpoint = null
                    updateConsole("无线调试通知权限暂未授予；仍可在无线调试窗口手动输入配对码。")
                },
                positiveAction = DesktopMaterialDialogAction("allow", "允许通知") {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationPermissionRequestCode)
                },
                preferredWidthDp = 500,
                preferredHeightDp = 300,
                onDismiss = { pairingPermissionDialog = null },
            ),
        )
    }
}

internal fun MainActivity.DesktopHost.postPairingNotification(endpoint: AndroidAdbBridge.PairingEndpoint) {
    with(hostActivity) {
        val posted = WirelessPairingNotification.showPairingPrompt(this, endpoint)
        if (!posted) {
            updateConsole("已检测到本机配对服务 ${endpoint.host}:${endpoint.port}；通知不可用，请在无线调试窗口输入六位配对码。")
        }
    }
}

internal fun MainActivity.DesktopHost.updateConsole(value: String) {
    with(servicesState) {
        with(hostActivity) {
            lastConsoleText = value
            if (isConsoleInitialized && console.text.toString() != value) {
                console.text = value
            }
        }
    }
}

internal fun MainActivity.DesktopHost.buildConsolePanel(): View {
    with(servicesState) {
        with(hostActivity) {
            val panel = ResizableLauncherLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                alpha = 0f
                background = Material3Tokens.surface(
                    Material3Tokens.SurfaceContainerHigh,
                    dp(18),
                    ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 88),
                    1
                )
                setPadding(dp(10), dp(8), dp(10), dp(10))
                elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                text("诊断", if (layoutMetrics.compactPhone) 13f else 14f, bold = true, color = Material3Tokens.OnSurface),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            header.addView(smallButton("关闭") { toggleConsolePanel(false) })
            panel.addView(header)

            console = TextView(this).apply {
                setTextColor(Material3Tokens.OnSurfaceVariant)
                textSize = if (layoutMetrics.compactPhone) 9.5f else 11f
                setTextIsSelectable(true)
                alpha = 1f
                text = lastConsoleText
            }
            val scroll = ScrollView(this).apply {
                isFillViewport = true
                addView(console)
            }
            panel.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(6)
            })
            panel.layoutParams = FrameLayout.LayoutParams(
                dp(layoutMetrics.consoleWidthDp),
                dp(layoutMetrics.consoleHeightDp),
                Gravity.BOTTOM or Gravity.END
            ).apply {
                rightMargin = dp(if (layoutMetrics.compactPhone) 6 else 10)
                bottomMargin = dp(if (layoutMetrics.compactPhone) 6 else 10)
            }
            return panel
        }
    }
}

private fun MainActivity.DesktopHost.ensureConsolePanel() {
    with(hostActivity) {
        if (isConsolePanelInitialized) return
        consolePanel = buildConsolePanel()
        desktopLayer.addView(consolePanel)
    }
}

internal fun MainActivity.DesktopHost.showDiagnosticConsole(value: String? = null) {
    with(servicesState) {
        with(hostActivity) {
            if (value != null) updateConsole(value)
            if (lastConsoleText.isBlank()) updateConsole(buildNiriIntro())
            ensureConsolePanel()
            if (console.text.toString() != lastConsoleText) console.text = lastConsoleText
            toggleToolsPanel(false)
            toggleLauncher(false)
            toggleStartMenu(false)
            if (consolePanel.visibility != View.VISIBLE) {
                consolePanel.post { AppMotion.showPopover(consolePanel, fromBottomStart = false) }
            }
        }
    }
}

internal fun MainActivity.DesktopHost.toggleConsolePanel(show: Boolean) {
    with(hostActivity) {
        if (!isConsolePanelInitialized) return
        if (show) {
            showDiagnosticConsole()
        } else if (consolePanel.visibility == View.VISIBLE) {
            AppMotion.hidePopover(consolePanel) { }
        }
    }
}

private fun MainActivity.DesktopHost.copyText(label: String, value: String) {
    with(hostActivity) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    }
}

internal fun MainActivity.DesktopHost.buildNiriIntro(): String = with(hostActivity) {
    buildString {
        appendLine("== Androiddesktop borderless freeform target ==")
        appendLine("1. Every app and utility window uses borderless freeform chrome with no title bar or permanent close button.")
        appendLine("2. The translucent top-center handle moves the window directly and opens minimize/fullscreen/close actions on click.")
        appendLine("3. Invisible edge and corner hit targets resize windows continuously; embedded VirtualDisplay follows the surface size.")
        appendLine("4. New windows default to a centered landscape aspect and cascade slightly without forcing existing windows to resize.")
        appendLine("5. VR UI remains isolated in VrDesktopActivity and only opens on VR/XR-capable devices.")
        appendLine("6. Launchpad reads real launcher activities from PackageManager; Dock mirrors currently open app windows, including minimized ones.")
        appendLine("7. Wireless debugging pairs locally inside Androiddesktop; the user only confirms Android's system Wireless debugging UI.")
        appendLine()
        append(niriManager.describe())
    }
}

internal fun MainActivity.DesktopHost.syncCoreWorkspaceVisibility() {
    with(hostActivity) {
        val visible = workspaceStarted && desktopWindowModeActive()
        val fontScale = appliedUiFontScale
        CoreIoDispatcher.executeDisplay {
            val result = PrivilegedCoreClient(applicationContext).setWorkspaceVisible(visible, fontScale)
            Log.i("AndroiddesktopScale", "workspace visible=$visible fontScale=$fontScale result=${result.response}")
        }
    }
}
