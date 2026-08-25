package io.github.androiddesktop

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager

import android.graphics.Color
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader


import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock

import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerPanel


class MainActivity : Activity() {
    private lateinit var rootLayer: FrameLayout
    private lateinit var shellContent: LinearLayout
    private lateinit var desktopLayer: FrameLayout
    private lateinit var windowLayer: FrameLayout
    private lateinit var console: TextView
    private lateinit var consolePanel: View
    private lateinit var launcherPanel: View
    private lateinit var launcherGrid: GridLayout
    private lateinit var launcherSearchInput: EditText
        private lateinit var launcherCountView: TextView
    private lateinit var pinnedDockAppsRow: LinearLayout
    private lateinit var dockAppsRow: LinearLayout
        private lateinit var dockGlass: FrameLayout
    private lateinit var dockContentBar: LinearLayout
    private lateinit var dockPinnedDivider: View

    private lateinit var dockRunningDivider: View
    private var lastRunningDockPackages: List<String> = emptyList()

    private lateinit var toolsPanel: View
        private lateinit var scalePanel: View
    private lateinit var scaleValueView: TextView
    private var wirelessGuidePanel: WirelessDebugGuidePanel? = null
    private var wirelessGuideWindowId: Int? = null

    private lateinit var homeStatusChip: TextView
    private lateinit var coreStatusChip: TextView
    private val homeRoleRequestCode = 4102
    private val notificationPermissionRequestCode = 4203
    private var coreCheckInFlight = false
    private var coreStateReceiverRegistered = false
    private val coreStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != WirelessPairingNotification.ACTION_CORE_STATE_CHANGED) return
            val ready = intent.getBooleanExtra(WirelessPairingNotification.EXTRA_CORE_READY, false)
            val message = intent.getStringExtra(WirelessPairingNotification.EXTRA_MESSAGE).orEmpty()
            if (ready) {
                markCoreReady(message.ifBlank { "shell core 已认证并运行" })
            } else if (message.contains("ADB", ignoreCase = true)) {
                markAdbShellReady(message.ifBlank { "无线 ADB 可用，但 persistent core 未就绪" })
            } else {
                updateCoreStatusUi(false, message.ifBlank { "shell core 与无线 ADB shell 尚未就绪" })
                updateConsole("${buildNiriIntro()}\n\n$message")
                wirelessGuidePanel?.refreshStatus()
            }
        }
    }
        private val layoutMetrics by lazy { AdaptiveDesktopMetrics.from(this) }
    private val onboardingPrefs by lazy { getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE) }
    private val dockPrefs by lazy { getSharedPreferences("androiddesktop.dock", Context.MODE_PRIVATE) }
    private val pinnedDockPackages: LinkedHashSet<String> by lazy {
        LinkedHashSet<String>().apply {
            dockPrefs.getString("pinned_packages_v1", "").orEmpty()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { add(it) }
        }
    }
    private var lastConsoleText = ""
    private var lastTargetPackage = "com.android.settings"

    private lateinit var corePlanner: ContainerCorePlanner
    private lateinit var niriManager: NiriStyleWindowManager

    private var windowSeq = 1
    private val columnViews = linkedMapOf<Int, View>()
    private val windowApps = linkedMapOf<Int, DesktopApp>()
    private val desktopWindows = linkedMapOf<Int, DesktopWindow>()
    private val minimizedWindowIds = linkedSetOf<Int>()
    private val fullscreenRestoreBounds = linkedMapOf<Int, Rect>()
        private val embeddedSessions = linkedMapOf<Int, EmbeddedAppSurfaceView>()
    private val fileManagerPanels = linkedMapOf<Int, FileManagerPanel>()
    private val fileManagerControllerDelegate = lazy { AndroidFileManagerController(this) }
    private val fileManagerController by fileManagerControllerDelegate
    private val internalFileManagerPackage = "io.github.androiddesktop.internal.files"
    private val iconCache = linkedMapOf<String, Drawable>()
    private var launchableAppsCache: List<DesktopApp>? = null
    private var launcherAppsLoading = false
    private var launcherQuery = ""


            override fun attachBaseContext(newBase: Context) {
        val wrapped = GlobalUiScale.wrap(newBase)
        Log.i(
            "AndroiddesktopScale",
            "attach baseDpi=${newBase.resources.configuration.densityDpi} wrapped=${GlobalUiScale.summary(wrapped)}"
        )
        super.attachBaseContext(wrapped)
    }


    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (VrRuntimeDetector.shouldUseVr(this)) {
            startActivity(Intent(this, VrDesktopActivity::class.java))
            finish()
            return
        }
                corePlanner = ContainerCorePlanner(packageName, GlobalUiScale.effectiveDensityDpi(this))

                niriManager = NiriStyleWindowManager(dp(18), dp(560), dp(320))

        registerCoreStateReceiver()
        setContentView(buildDesktopShell())
        updateConsole(buildNiriIntro())
        updateCoreStatusUi(null, "正在检测 shell core")
        desktopLayer.post { detectCoreOnStartup() }

    }

        private fun buildDesktopShell(): View {
        val root = FrameLayout(this).apply { background = DesktopWallpaperDrawable() }
        rootLayer = root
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

        root.addView(main, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        main.addView(buildTopBar())
                desktopLayer = FrameLayout(this).apply {
            // The desktop is the wallpaper/workspace itself, not a giant card.
            // Window surfaces provide their own hierarchy and elevation.
            clipToPadding = false
            setPadding(0, 0, 0, 0)
        }
        main.addView(desktopLayer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(3)
            bottomMargin = dp(3)
        })
                desktopLayer.addView(buildWindowWorkspace(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
                main.addView(buildDock())
        // Heavy hidden surfaces are created on first use. This keeps startup
        // focused on the visible desktop and measurably reduces the initial
        // view tree / package-icon work.
                return root
    }



            private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (layoutMetrics.compactPhone) 36 else 44)
        }

        fun actionChip(glyph: String, description: String, onClick: () -> Unit): TextView = chip(glyph).apply {
            contentDescription = description
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

        if (layoutMetrics.compactPhone) {
            bar.addView(
                text("Androiddesktop · 桌面容器", layoutMetrics.topTitleSp, bold = true, color = Material3Tokens.OnSurface),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        } else {
            val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            titleBlock.addView(text("Androiddesktop", layoutMetrics.topTitleSp, bold = true, color = Material3Tokens.OnSurface))
            titleBlock.addView(
                text(
                    "桌面容器 · 50%–125% 全局缩放（当前 ${GlobalUiScale.percent(this)}%）· 无线调试 · 可设为主屏幕",
                    9f,
                    color = Material3Tokens.OnSurfaceVariant
                )
            )
            bar.addView(titleBlock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        bar.addView(actionChip("⋯", "androiddesktop-top-tools") { toggleToolsPanel() })
        coreStatusChip = actionChip("…", "androiddesktop-core-status") { showWirelessDebugGuide(required = false) }
        bar.addView(coreStatusChip)
        if (!layoutMetrics.compactPhone) {
            bar.addView(actionChip("↔", "androiddesktop-top-scale") { toggleScalePanel() })
        }

        val homeStatus = HomeRoleController.status(this)
        homeStatusChip = actionChip(
            "⌂",
            if (homeStatus.isDefaultHome) "Androiddesktop 当前已是桌面主屏幕应用" else "设置 Androiddesktop 为桌面主屏幕应用"
        ) { requestHomeRole() }.apply {
            background = Material3Tokens.ripple(Material3Tokens.TertiaryContainer, dp(14))
        }
        bar.addView(homeStatusChip)
        return bar
    }



    private fun buildWindowWorkspace(): View {
        windowLayer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        return windowLayer
    }

            private fun buildDock(): View {
        val holder = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        holder.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(layoutMetrics.dockHeightDp + 16)
        )

        dockContentBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        dockContentBar.addView(dockButton("启动台", "◉") { toggleLauncher() })

        fun divider(): View = View(this).apply {
            setBackgroundColor(Color.argb(46, 255, 255, 255))
            visibility = View.GONE
        }

        dockPinnedDivider = divider()
        dockContentBar.addView(
            dockPinnedDivider,
            LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        )
        pinnedDockAppsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "androiddesktop-dock-pinned-apps"
            visibility = View.GONE
        }
        dockContentBar.addView(
            pinnedDockAppsRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        dockRunningDivider = divider()
        dockContentBar.addView(
            dockRunningDivider,
            LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        )
        dockAppsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "androiddesktop-dock-running-apps"
            visibility = View.GONE
        }
        dockContentBar.addView(
            dockAppsRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val viewport = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isHorizontalFadingEdgeEnabled = false
            addView(
                dockContentBar,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }

        dockGlass = FrameLayout(this).apply {
            background = Material3Tokens.surface(Color.TRANSPARENT, dp(24))
            clipToOutline = true
            clipChildren = true
        }

        val blurLayer = View(this).apply {
            background = DesktopWallpaperDrawable()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(
                    RenderEffect.createBlurEffect(
                        dp(18).toFloat(),
                        dp(18).toFloat(),
                        Shader.TileMode.CLAMP
                    )
                )
            }
        }
        dockGlass.addView(
            blurLayer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        dockGlass.addView(
            View(this).apply {
                background = Material3Tokens.surface(
                    Color.argb(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 126 else 218, 31, 35, 41),
                    dp(24),
                    Color.argb(82, 255, 255, 255),
                    1
                )
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        dockGlass.addView(
            viewport,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        holder.addView(
            dockGlass,
            FrameLayout.LayoutParams(
                dp(layoutMetrics.dockButtonWidthDp + 12),
                dp(layoutMetrics.dockHeightDp + 6),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(10) }
        )

        refreshPinnedDockApps()
                refreshDockLayout()
        return holder
    }

    private fun refreshDockLayout() {
        if (!::dockGlass.isInitialized || !::dockContentBar.isInitialized) return
        val hasPinned = ::pinnedDockAppsRow.isInitialized && pinnedDockAppsRow.childCount > 0
        val hasRunning = ::dockAppsRow.isInitialized && dockAppsRow.childCount > 0

        pinnedDockAppsRow.visibility = if (hasPinned) View.VISIBLE else View.GONE
        dockPinnedDivider.visibility = if (hasPinned) View.VISIBLE else View.GONE
        dockAppsRow.visibility = if (hasRunning) View.VISIBLE else View.GONE
        dockRunningDivider.visibility = if (hasRunning) View.VISIBLE else View.GONE

        dockContentBar.requestLayout()
        dockContentBar.post {
            if (!::dockGlass.isInitialized) return@post
            val minimumWidth = dp(layoutMetrics.dockButtonWidthDp + 12)
            val containerWidth = rootLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val edgeBudget = dp(if (layoutMetrics.compactPhone) 16 else 36)
            val availableWidth = (containerWidth - edgeBudget).coerceAtLeast(minimumWidth)
            val targetWidth = dockContentBar.measuredWidth
                .coerceAtLeast(minimumWidth)
                .coerceAtMost(availableWidth)
            val params = dockGlass.layoutParams as? FrameLayout.LayoutParams ?: return@post
            if (params.width != targetWidth) {
                params.width = targetWidth
                dockGlass.layoutParams = params
            }
        }
    }

    private fun refreshDockApps() {

        if (!::dockAppsRow.isInitialized) return
        val running = windowApps.values
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
        val packages = running.map { it.packageName }
        if (packages == lastRunningDockPackages) return
        lastRunningDockPackages = packages

        dockAppsRow.removeAllViews()
                running.forEach { app ->
            dockAppsRow.addView(
                appDockButton(
                    app = app,
                    automationGroup = "running",
                    onClick = {
                        val id = windowApps.entries.lastOrNull { it.value.packageName == app.packageName }?.key
                        if (id != null && columnViews.containsKey(id)) focusColumn(id)
                    }
                )
            )
        }
        refreshDockLayout()
    }


    private fun refreshPinnedDockApps() {
        if (!::pinnedDockAppsRow.isInitialized) return
        pinnedDockAppsRow.removeAllViews()
        val stalePackages = mutableListOf<String>()
        pinnedDockPackages.forEach { packageName ->
            val app = resolveDockApp(packageName)
            if (app == null) {
                stalePackages += packageName
            } else {
                pinnedDockAppsRow.addView(
                    appDockButton(
                        app = app,
                        automationGroup = "pinned",
                        onClick = {
                            val id = windowApps.entries.lastOrNull { it.value.packageName == app.packageName }?.key
                            if (id != null && columnViews.containsKey(id)) {
                                focusColumn(id)
                            } else {
                                addWindow(app, DisplayMode.PrivilegedVirtualDisplay, "从常驻 Dock 创建 VirtualDisplay 会话。")
                            }
                        },
                        onLongClick = { togglePinnedDockApp(app) }
                    )
                )
            }
        }
                if (stalePackages.isNotEmpty()) {
            pinnedDockPackages.removeAll(stalePackages.toSet())
            persistPinnedDockPackages()
        }
        refreshDockLayout()
    }


    private fun resolveDockApp(packageName: String): DesktopApp? {
        if (packageName == internalFileManagerPackage) return fileManagerApp()
        launchableAppsCache?.firstOrNull { it.packageName == packageName }?.let { return it }
        if (runCatching { packageManager.getLaunchIntentForPackage(packageName) }.getOrNull() == null) return null
        return runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getApplicationInfo(packageName, 0)
            val label = info.loadLabel(packageManager).toString().trim().ifBlank { packageName.substringAfterLast('.') }
            DesktopApp(label, packageName, label.firstOrNull()?.toString() ?: "●", packageName)
        }.getOrNull()
    }

    private fun togglePinnedDockApp(app: DesktopApp) {
        val pinned = if (pinnedDockPackages.remove(app.packageName)) {
            false
        } else {
            pinnedDockPackages.add(app.packageName)
            true
        }
        persistPinnedDockPackages()
        refreshPinnedDockApps()
        Toast.makeText(this, if (pinned) "已固定到 Dock" else "已从 Dock 取消固定", Toast.LENGTH_SHORT).show()
    }

    private fun persistPinnedDockPackages() {
        dockPrefs.edit().putString("pinned_packages_v1", pinnedDockPackages.joinToString("\n")).apply()
    }

    private fun buildLauncherPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            setBackgroundColor(
                Color.argb(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 112 else 218, 8, 12, 20)
            )

            setPadding(
                dp(if (layoutMetrics.compactPhone) 28 else 54),
                dp(if (layoutMetrics.compactPhone) 18 else 34),
                dp(if (layoutMetrics.compactPhone) 28 else 54),
                dp(if (layoutMetrics.compactPhone) 20 else 38)
            )
            isClickable = true
            elevation = dp(30).toFloat()
        }
        panel.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        )

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBlock.addView(text("启动台", if (layoutMetrics.compactPhone) 24f else 30f, bold = true, color = Color.WHITE))
        launcherCountView = text("正在读取系统应用…", if (layoutMetrics.compactPhone) 10f else 12f, color = Color.argb(196, 255, 255, 255))
        titleBlock.addView(launcherCountView)
        header.addView(titleBlock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(smallButton("关闭") { toggleLauncher(false) })
        panel.addView(header)

        launcherSearchInput = EditText(this).apply {
            hint = "搜索应用"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(164, 255, 255, 255))
            background = Material3Tokens.surface(Color.argb(152, 42, 47, 58), dp(22), Color.argb(72, 255, 255, 255), 1)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            contentDescription = "androiddesktop-launchpad-search"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    refreshLauncherApps(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        panel.addView(
            launcherSearchInput,
            LinearLayout.LayoutParams(dp(if (layoutMetrics.compactPhone) 330 else 430), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
                bottomMargin = dp(10)
            }
        )

                launcherGrid = GridLayout(this).apply {
            columnCount = launcherColumnCount()
            alignmentMode = GridLayout.ALIGN_BOUNDS
            useDefaultMargins = false
        }
        val gridScroll = ScrollView(this).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(launcherGrid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(gridScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        panel.addView(
                        text("点击打开 · 长按固定到 Dock 中间常驻区 · 来自 Android PackageManager 的真实可启动 Activity", if (layoutMetrics.compactPhone) 9f else 10.5f, color = Color.argb(176, 255, 255, 255)).apply {
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        )
        return panel
    }

    private fun launcherColumnCount(): Int {
        val width = resources.configuration.screenWidthDp
        return when {
            width >= 1200 -> 9
            width >= 1000 -> 8
            width >= 780 -> 7
            else -> 6
        }
    }

    private fun launcherTileWidthDp(): Int {
        val columns = launcherColumnCount()
        val width = resources.configuration.screenWidthDp - if (layoutMetrics.compactPhone) 72 else 126
        return (width / columns).coerceIn(82, 132)
    }

    private fun fileManagerApp(): DesktopApp = DesktopApp(
        "文件管理",
        internalFileManagerPackage,
        "▰",
        "Androiddesktop 内建文件管理器 · 共享存储与 Android/data",
    )

    private fun isFileManagerApp(app: DesktopApp): Boolean = app.packageName == internalFileManagerPackage

    private fun queryLaunchableApps(): List<DesktopApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = packageManager.queryIntentActivities(intent, 0)
        val systemApps = resolved.asSequence()
            .filter { it.activityInfo?.packageName?.isNotBlank() == true }
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { info ->
                val pkg = info.activityInfo.packageName
                val label = runCatching { info.loadLabel(packageManager).toString().trim() }
                    .getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }
                val glyph = label.firstOrNull()?.toString() ?: "●"
                DesktopApp(label, pkg, glyph, pkg)
            }
            .sortedBy { it.label.lowercase() }
            .toList()
        return listOf(fileManagerApp()) + systemApps
    }

        private fun refreshLauncherApps(query: String = "") {
        if (!::launcherGrid.isInitialized) return
        launcherQuery = query
        val cached = launchableAppsCache
        if (cached == null) {
            if (::launcherCountView.isInitialized) launcherCountView.text = "正在读取系统应用…"
            loadLauncherAppsAsync()
            return
        }
        renderLauncherApps(cached, query)
    }

    private fun loadLauncherAppsAsync() {
        if (launcherAppsLoading) return
        launcherAppsLoading = true
        CoreIoDispatcher.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val apps = runCatching { queryLaunchableApps() }.getOrDefault(emptyList())
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            Log.i("AndroiddesktopPerf", "launcherQueryMs=${"%.2f".format(elapsedMs)} apps=${apps.size}")
            runOnUiThread {
                launcherAppsLoading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                launchableAppsCache = apps
                if (::launcherGrid.isInitialized) renderLauncherApps(apps, launcherQuery)
            }
        }
    }

    private fun renderLauncherApps(allApps: List<DesktopApp>, query: String) {
        val normalized = query.trim().lowercase()
        val apps = if (normalized.isEmpty()) allApps else allApps.filter {
            it.label.lowercase().contains(normalized) || it.packageName.lowercase().contains(normalized)
        }
        launcherGrid.removeAllViews()
        launcherGrid.columnCount = launcherColumnCount()
        val tileWidth = dp(launcherTileWidthDp())
        val tileHeight = dp(if (layoutMetrics.compactPhone) 82 else 104)
        apps.forEach { app ->
            launcherGrid.addView(launcherTile(app), ViewGroup.LayoutParams(tileWidth, tileHeight))
        }
        if (::launcherCountView.isInitialized) {
            launcherCountView.text = if (normalized.isEmpty()) "${allApps.size} 个可启动应用" else "${apps.size} / ${allApps.size} 个应用"
        }
    }


    private fun ensureLauncherPanel() {
        if (::launcherPanel.isInitialized) return
        launcherPanel = buildLauncherPanel()
        rootLayer.addView(launcherPanel)
    }

    private fun buildToolsPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(24),
                Color.argb(70, 255, 255, 255),
                1
            )
            setPadding(dp(12), dp(10), dp(12), dp(12))
            elevation = dp(16).toFloat()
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
            text("工具", if (layoutMetrics.compactPhone) 16f else 18f, bold = true, color = Material3Tokens.OnSurface),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(smallButton("关闭") { toggleToolsPanel(false) })
        panel.addView(header)

        val grid = GridLayout(this).apply {
            columnCount = 2
            rowCount = 3
        }
        val tileWidth = if (layoutMetrics.compactPhone) 140 else 164
        val tileHeight = if (layoutMetrics.compactPhone) 52 else 58
        fun addTool(label: String, glyph: String, action: () -> Unit) {
            grid.addView(toolTile(label, glyph, action), ViewGroup.LayoutParams(dp(tileWidth), dp(tileHeight)))
        }
        addTool("核心", "◆") {
            toggleToolsPanel(false)
            showDiagnosticConsole(corePlanner.principle())
        }
        addTool("会话", "▤") {
            toggleToolsPanel(false)
            showCoreSessionContract()
            showDiagnosticConsole()
        }
                addTool("性能", "⌁") {
            toggleToolsPanel(false)
            showPerformanceSnapshot()
        }
        addTool("无线调试", "⇄") {
            toggleToolsPanel(false)
            showWirelessDebugGuide()
        }
        addTool("桌面角色", "⌂") {
            toggleToolsPanel(false)
            requestHomeRole()
        }
        addTool("复制脚本", "⧉") {
            toggleToolsPanel(false)
            copyCoreCommands()
        }
        panel.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        return panel
    }

    private fun ensureToolsPanel() {
        if (::toolsPanel.isInitialized) return
        toolsPanel = buildToolsPanel()
        rootLayer.addView(toolsPanel)
    }

        private fun toggleToolsPanel(forceVisible: Boolean? = null) {
        val currentlyVisible = ::toolsPanel.isInitialized && toolsPanel.visibility == View.VISIBLE
        val show = forceVisible ?: !currentlyVisible
        if (show) {
            ensureToolsPanel()
            toggleLauncher(false)
            toggleScalePanel(false)
            toggleConsolePanel(false)
            toolsPanel.post { AppMotion.showPopover(toolsPanel, fromBottomStart = false) }
        } else if (currentlyVisible) {
            AppMotion.hidePopover(toolsPanel) { }
        }
    }

    private fun buildScalePanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(24),
                Color.argb(70, 255, 255, 255),
                1
            )
            setPadding(dp(14), dp(12), dp(14), dp(14))
            elevation = dp(16).toFloat()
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
            text("全局缩放", if (layoutMetrics.compactPhone) 16f else 18f, bold = true, color = Material3Tokens.OnSurface),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(smallButton("关闭") { toggleScalePanel(false) })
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
                "改变的是 Androiddesktop 的逻辑 DPI，不修改系统 DPI；桌面壳和 VirtualDisplay 会统一缩放。",
                if (layoutMetrics.compactPhone) 9.5f else 10.5f,
                color = Material3Tokens.OnSurfaceVariant
            )
        )

        val current = GlobalUiScale.percent(this)
        val slider = SeekBar(this).apply {
            max = (GlobalUiScale.MaxPercent - GlobalUiScale.MinPercent) / GlobalUiScale.StepPercent
            progress = (current - GlobalUiScale.MinPercent) / GlobalUiScale.StepPercent
            contentDescription = "androiddesktop-global-scale-slider"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val value = GlobalUiScale.MinPercent + progress * GlobalUiScale.StepPercent
                    scaleValueView.text = "$value% · 松手应用"
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val value = GlobalUiScale.MinPercent + (seekBar?.progress ?: 0) * GlobalUiScale.StepPercent
                    applyGlobalScale(value)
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
        presets.addView(smallButton("桌面 60%") {
            applyGlobalScale(GlobalUiScale.DesktopPresetPercent)
        }.apply { contentDescription = "androiddesktop-scale-desktop" })
        presets.addView(smallButton("系统 100%") {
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

    private fun ensureScalePanel() {
        if (::scalePanel.isInitialized) return
        scalePanel = buildScalePanel()
        rootLayer.addView(scalePanel)
    }

    private fun toggleScalePanel(forceVisible: Boolean? = null) {
        val currentlyVisible = ::scalePanel.isInitialized && scalePanel.visibility == View.VISIBLE
        val show = forceVisible ?: !currentlyVisible
        if (show) {
            ensureScalePanel()
            scaleValueView.text = GlobalUiScale.summary(this)
            toggleLauncher(false)
            toggleToolsPanel(false)
            toggleConsolePanel(false)
            scalePanel.post { AppMotion.showPopover(scalePanel, fromBottomStart = false) }
        } else if (currentlyVisible) {
            AppMotion.hidePopover(scalePanel) { }
        }
    }

    private fun applyGlobalScale(requestedPercent: Int) {
        val current = GlobalUiScale.percent(this)
        val target = GlobalUiScale.setPercent(this, requestedPercent)
        if (target == current) {
            if (::scaleValueView.isInitialized) scaleValueView.text = GlobalUiScale.summary(this)
            return
        }
        Toast.makeText(this, "全局缩放 $target% · 正在按新 DPI 重建桌面", Toast.LENGTH_SHORT).show()
        recreate()
    }

        private fun buildWirelessGuidePanel(): WirelessDebugGuidePanel = WirelessDebugGuidePanel(
        host = this,
        hostPackage = packageName,
        targetPackageProvider = { lastTargetPackage },
        sessionSummaryProvider = { sessionSummary() },
        onClose = { toggleWirelessGuide(false) },
        onSetupComplete = {
            onboardingPrefs.edit().putBoolean("wireless_pairing_complete_v1", true).apply()
            updateCoreStatusUi(true, "shell core 已认证并运行")
            WirelessPairingNotification.cancel(this)
            updateConsole("无线调试已完成本机配对，shell core 已就绪。")
        },
        onPairingServiceDiscovered = { endpoint ->
            ensurePairingNotificationPermission()
            val posted = WirelessPairingNotification.showPairingPrompt(this, endpoint)
            if (!posted) {
                updateConsole("已检测到本机配对服务 ${endpoint.host}:${endpoint.port}；通知权限未授权，请在无线调试窗口输入六位配对码。")
            }
        },
        onMessage = { updateConsole(it) }
    )

    private fun ensureWirelessGuidePanel() {
        val existingId = wirelessGuideWindowId
        if (wirelessGuidePanel != null && existingId != null && columnViews.containsKey(existingId)) return

        val id = windowSeq++
        val app = DesktopApp("无线调试", "", "⇄", "本机 ADB TLS 配对与 shell core 状态")
        val state = niriManager.addWindow(id, app)
        val panel = buildWirelessGuidePanel()
        val frame = createManagedWindow(id, panel)
        wirelessGuideWindowId = id
        wirelessGuidePanel = panel
        attachManagedWindow(id, frame)
        NiriWindowMotion.enterColumn(frame)
        applyWorkspaceState(state)
    }

        private fun addWindow(app: DesktopApp, mode: DisplayMode, note: String) {
        if (app.packageName.isBlank()) return
        val builtInFiles = isFileManagerApp(app)
        if (!builtInFiles) lastTargetPackage = app.packageName
        val id = windowSeq++
        val state = niriManager.addWindow(id, app)
        val bounds = if (builtInFiles) Rect(0, 0, dp(760), dp(460)) else Rect(0, 0, dp(560), dp(320))
        val effectiveMode = if (builtInFiles) DisplayMode.PlaceholderSurface else mode
        val window = DesktopWindow(id, app, bounds, effectiveMode, note)
        desktopWindows[id] = window
        windowApps[id] = app
        val view = buildColumnView(window)
        attachManagedWindow(id, view)
        if (builtInFiles) {
            view.post {
                if (view.parent === windowLayer) view.applyWindowBounds(defaultFileManagerWindowBounds(columnViews.size - 1))
            }
        }
        refreshDockApps()
        NiriWindowMotion.enterColumn(view)
        applyWorkspaceState(state)
        updateConsole(
            if (builtInFiles) {
                "== 文件管理器 ==\nwindowId=$id\nAndroid/data backend=Shizuku/Sui restricted user-service\n\n${niriManager.describe()}"
            } else {
                corePlanner.sessionBlueprint(app.packageName, bounds) + "\n" + niriManager.describe()
            }
        )
        toggleLauncher(false)
    }

    private fun buildColumnView(window: DesktopWindow): BorderlessDesktopWindow {
        val surface = FrameLayout(this).apply {
            background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
            clipToOutline = true
        }
                val targetPackage = window.app.packageName.trim()
        if (isFileManagerApp(window.app)) {
            val panel = FileManagerPanel(this, fileManagerController) { message -> updateConsole(message) }
            fileManagerPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (targetPackage.isNotEmpty()) {
            val embedded = EmbeddedAppSurfaceView(this, targetPackage) { state ->
                if (state.launched && ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE) {
                    toggleLauncher(false)
                }
                wirelessGuidePanel?.refreshStatus()
                updateConsole(buildString {
                    appendLine("== Embedded display session ==")
                    appendLine("windowId=${window.id}")
                    appendLine("target=$targetPackage")
                    appendLine("displayId=${state.displayId ?: "<none>"}")
                    appendLine("coreConnected=${state.coreConnected}")
                    appendLine("launched=${state.launched}")
                    appendLine("displayCreateMs=${state.displayCreateMs?.let { "%.2f".format(it) } ?: "<pending>"}")
                    appendLine("sessionReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) } ?: "<pending>"}")
                    appendLine("message=${state.message}")
                    appendLine()
                    append(corePlanner.readinessReport().toHumanReport())
                })
            }
            embeddedSessions[window.id] = embedded
            surface.addView(
                embedded,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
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

    private fun createManagedWindow(id: Int, content: View): BorderlessDesktopWindow = BorderlessDesktopWindow(
        context = this,
        windowId = id,
        onFocusRequested = { focusColumn(it) },
        onMinimizeRequested = { minimizeWindow(it) },
        onFullscreenRequested = { toggleFullscreenWindow(it) },
        onCloseRequested = { removeColumn(it) },
        onBoundsChanged = { windowId, bounds ->
            desktopWindows[windowId]?.bounds?.set(bounds)
            niriManager.updateBounds(windowId, bounds)
        }
    ).apply {
        tag = id
        setContent(content)
    }

    private fun attachManagedWindow(id: Int, frame: BorderlessDesktopWindow) {
        val cascadeIndex = columnViews.size
        columnViews[id] = frame
        windowLayer.addView(
            frame,
            FrameLayout.LayoutParams(dp(560), dp(320))
        )
        windowLayer.post {
            if (frame.parent === windowLayer) {
                frame.applyWindowBounds(defaultLandscapeWindowBounds(cascadeIndex))
            }
        }
    }

    private fun defaultLandscapeWindowBounds(index: Int): Rect {
        val parentWidth = windowLayer.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        val parentHeight = windowLayer.height.takeIf { it > 0 }
            ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(180))
        val inset = dp(8)
        val widthLimit = (parentWidth - inset * 2).coerceAtLeast(1)
        val heightLimit = (parentHeight - inset * 2).coerceAtLeast(1)
        var height = dp(if (layoutMetrics.compactPhone) 280 else 360).coerceAtMost(heightLimit)
        var width = (height * 16) / 10
        if (width > widthLimit) {
            width = widthLimit
            height = ((width * 10) / 16).coerceAtMost(heightLimit)
        }
        val cascade = dp(14) * (index % 4)
        val maxLeft = (parentWidth - width).coerceAtLeast(0)
        val maxTop = (parentHeight - height).coerceAtLeast(0)
        val left = ((parentWidth - width) / 2 + cascade).coerceIn(0, maxLeft)
        val top = ((parentHeight - height) / 2 + cascade / 2).coerceIn(0, maxTop)
        return Rect(left, top, left + width, top + height)
    }

    private fun defaultFileManagerWindowBounds(index: Int): Rect {
        val parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentHeight = windowLayer.height.takeIf { it > 0 }
            ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(220))
        val inset = dp(8)
        val width = dp(if (layoutMetrics.compactPhone) 680 else 780).coerceAtMost((parentWidth - inset * 2).coerceAtLeast(1))
        val height = dp(if (layoutMetrics.compactPhone) 390 else 470).coerceAtMost((parentHeight - inset * 2).coerceAtLeast(1))
        val cascade = dp(12) * (index % 4)
        val left = ((parentWidth - width) / 2 + cascade).coerceIn(0, (parentWidth - width).coerceAtLeast(0))
        val top = ((parentHeight - height) / 2 + cascade / 2).coerceIn(0, (parentHeight - height).coerceAtLeast(0))
        return Rect(left, top, left + width, top + height)
    }

    private fun minimizeWindow(id: Int) {
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        frame.dismissActionMenu()
        minimizedWindowIds += id
        frame.visibility = View.GONE
        val next = niriManager.snapshot().columns.lastOrNull {
            it.windowId != id && it.windowId !in minimizedWindowIds && columnViews[it.windowId]?.visibility == View.VISIBLE
        }
        if (next != null) applyWorkspaceState(niriManager.focusWindow(next.windowId))
    }

    private fun toggleFullscreenWindow(id: Int) {
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        minimizedWindowIds.remove(id)
        frame.visibility = View.VISIBLE
        frame.dismissActionMenu()
        focusColumn(id)
        if (!frame.fullscreen) {
            fullscreenRestoreBounds[id] = frame.currentBounds()
            frame.setFullscreenState(true)
            frame.applyWindowBounds(Rect(0, 0, windowLayer.width, windowLayer.height))
        } else {
            val restore = fullscreenRestoreBounds.remove(id) ?: defaultLandscapeWindowBounds(0)
            frame.setFullscreenState(false)
            frame.applyWindowBounds(restore)
        }
    }

    private fun focusColumn(id: Int) {
        val view = columnViews[id] ?: return
        if (id in minimizedWindowIds) {
            minimizedWindowIds.remove(id)
            view.visibility = View.VISIBLE
            NiriWindowMotion.enterColumn(view)
        }
        view.bringToFront()
        applyWorkspaceState(niriManager.focusWindow(id))
    }

    private fun removeColumn(id: Int) {
                if (wirelessGuideWindowId == id) {
            wirelessGuidePanel?.dispose()
            wirelessGuidePanel = null
            wirelessGuideWindowId = null
        }
        fileManagerPanels.remove(id)?.dispose()
        embeddedSessions.remove(id)?.releaseSession()
        (columnViews.remove(id) as? BorderlessDesktopWindow)?.dismissActionMenu()
        windowLayer.findViewWithTag<View>(id)?.let { windowLayer.removeView(it) }
        windowApps.remove(id)
        desktopWindows.remove(id)
        minimizedWindowIds.remove(id)
        fullscreenRestoreBounds.remove(id)
        refreshDockApps()
        applyWorkspaceState(niriManager.removeWindow(id))
        updateConsole(niriManager.describe())
    }

    private fun focusNextColumn() {
        focusAdjacentWindow(forward = true)
    }

    private fun focusPreviousColumn() {
        focusAdjacentWindow(forward = false)
    }

    private fun focusAdjacentWindow(forward: Boolean) {
        val visible = niriManager.snapshot().columns.filter {
            it.windowId !in minimizedWindowIds && columnViews[it.windowId]?.visibility == View.VISIBLE
        }
        if (visible.isEmpty()) return
        val currentId = niriManager.snapshot().focusedColumn?.windowId
        val currentIndex = visible.indexOfFirst { it.windowId == currentId }.coerceAtLeast(0)
        val targetIndex = if (forward) {
            (currentIndex + 1).coerceAtMost(visible.lastIndex)
        } else {
            (currentIndex - 1).coerceAtLeast(0)
        }
        focusColumn(visible[targetIndex].windowId)
    }

    private fun applyWorkspaceState(state: NiriWorkspaceState) {
        state.columns.forEach { column ->
            val view = columnViews[column.windowId] ?: return@forEach
            if (view.visibility == View.VISIBLE) {
                NiriWindowMotion.focusColumn(view, column.focused)
                if (column.focused) view.bringToFront()
            }
        }
    }

    private fun toggleLauncher(forceVisible: Boolean? = null) {
        val currentlyVisible = ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE
        val show = forceVisible ?: !currentlyVisible
        if (show) {
            ensureLauncherPanel()
            toggleToolsPanel(false)
            toggleScalePanel(false)
            toggleConsolePanel(false)
            refreshLauncherApps(launcherSearchInput.text?.toString().orEmpty())
            applyLauncherBlur(true)
            launcherPanel.post { AppMotion.showLaunchpad(launcherPanel) }
        } else if (currentlyVisible) {
            AppMotion.hideLaunchpad(launcherPanel) { applyLauncherBlur(false) }
        } else if (!show) {
            applyLauncherBlur(false)
        }
    }

            private fun applyLauncherBlur(enabled: Boolean) {
        if (!::shellContent.isInitialized) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            shellContent.setRenderEffect(
                if (enabled) {
                    RenderEffect.createBlurEffect(
                        dp(18).toFloat(),
                        dp(18).toFloat(),
                        Shader.TileMode.CLAMP
                    )
                } else {
                    null
                }
            )
            shellContent.alpha = 1f
        } else {
            // RenderEffect is Android 12+; older devices retain the translucent fallback.
            shellContent.alpha = if (enabled) 0.88f else 1f
        }
    }





    private fun showCoreSessionContract() {
        val targetPackage = lastTargetPackage
        updateConsole(corePlanner.sessionBlueprint(targetPackage, Rect(dp(80), dp(80), dp(920), dp(720))) + "\n" + niriManager.describe())
    }

                private fun showPerformanceSnapshot() {
        val sessionCount = embeddedSessions.size
        val sessions = embeddedSessions.entries.joinToString("\n") { (id, session) ->
            val state = session.currentState
            "window=$id display=${state.displayId ?: "-"} launched=${state.launched} createMs=${state.displayCreateMs?.let { "%.2f".format(it) } ?: "-"} readyMs=${state.sessionReadyMs?.let { "%.2f".format(it) } ?: "-"}"
        }
        showDiagnosticConsole("正在后台采样 PSS / heap / refresh rate…")
        CoreIoDispatcher.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val snapshot = PerformanceDiagnostics.snapshot(this@MainActivity, sessionCount)
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            val report = snapshot.toHumanReport() +
                if (sessions.isNotEmpty()) "\n$sessions" else ""
            Log.i("AndroiddesktopPerf", "diagnosticsSnapshotMs=${"%.2f".format(elapsedMs)}")
            runOnUiThread {
                if (!isFinishing && !isDestroyed) updateConsole(report)
            }
        }
    }

        private fun requestHomeRole() {
        val before = HomeRoleController.status(this)
        if (before.isDefaultHome) {
            showDiagnosticConsole(HomeRoleController.userGuide(this))
            refreshHomeRoleStatus()
            return
        }
        val request = HomeRoleController.requestIntent(this)
        val launched = runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(request, homeRoleRequestCode)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
        }
        updateConsole(HomeRoleController.userGuide(this))
        Toast.makeText(this, "请在 Android 系统界面中选择主屏幕应用", Toast.LENGTH_SHORT).show()
    }

    private fun refreshHomeRoleStatus() {
        if (!::homeStatusChip.isInitialized) return
        val status = HomeRoleController.status(this)
                homeStatusChip.text = "⌂"

        homeStatusChip.contentDescription = if (status.isDefaultHome) {
            "Androiddesktop 当前已是桌面主屏幕应用"
        } else {
            "设置 Androiddesktop 为桌面主屏幕应用"
        }
    }



    private fun sessionSummary(): String {
        val total = embeddedSessions.size
        val ready = embeddedSessions.values.count { it.currentState.launched }
        return when {
            total == 0 -> "尚未创建窗口"
            ready == total -> "$ready/$total 会话已就绪"
            else -> "$ready/$total 会话已就绪 · 其余等待 core"
        }
    }

    private fun copyCoreCommands() {

        val targetPackage = lastTargetPackage
        val commands = corePlanner.coreLaunchScript(targetPackage, Rect(dp(80), dp(80), dp(920), dp(720)))
        copyText("Androiddesktop privileged core bootstrap", commands)
        updateConsole(commands)
        Toast.makeText(this, "无线调试/核心脚本已复制", Toast.LENGTH_SHORT).show()
    }

                private fun showWirelessDebugGuide(required: Boolean = false) {
        ensurePairingNotificationPermission()
        ensureWirelessGuidePanel()
        wirelessGuidePanel?.setRequiredSetup(required)
        updateConsole(
            if (required) {
                "需要完成无线调试配对或恢复 shell core。该窗口可以随时关闭；检测到配对服务后也可直接在通知中输入六位配对码。"
            } else {
                "无线调试窗口已打开：Androiddesktop 会检测 mDNS 配对服务、TLS 配对、ADB 连接与 shell core 状态。"
            }
        )
        toggleWirelessGuide(true)
    }

    private fun toggleWirelessGuide(show: Boolean) {
        if (show) {
            ensureWirelessGuidePanel()
            val panel = wirelessGuidePanel ?: return
            val id = wirelessGuideWindowId ?: return
            toggleLauncher(false)
            toggleToolsPanel(false)
            toggleConsolePanel(false)
            panel.refreshStatus()
            applyWorkspaceState(niriManager.focusWindow(id))
        } else {
            val id = wirelessGuideWindowId ?: return
            WirelessPairingNotification.cancel(this)
            removeColumn(id)
        }
    }

    private fun wirelessSetupComplete(): Boolean =
        onboardingPrefs.getBoolean("wireless_pairing_complete_v1", false)

    private fun detectCoreOnStartup() {
        if (coreCheckInFlight) return
        coreCheckInFlight = true
        updateCoreStatusUi(null, "正在检测 shell core")
        CoreIoDispatcher.execute {
            val initialPing = PrivilegedCoreClient(this).ping(350)
            if (initialPing.success) {
                runOnUiThread {
                    coreCheckInFlight = false
                    markCoreReady("检测到已运行的 shell core")
                }
                return@execute
            }

            val bridge = AndroidAdbBridge.get(this)
            val adbConnected = runCatching { bridge.connect(2_500L) }.getOrDefault(false)
            if (adbConnected) {
                val token = runCatching { CoreAuthTokenStore(this).ensureToken() }.getOrNull()
                val result = token?.let { bridge.bootstrapCore(packageName, it) }
                runOnUiThread {
                    coreCheckInFlight = false
                    if (result?.coreStarted == true) {
                        markCoreReady(result.message)
                    } else {
                        val detail = result?.message ?: "持久 core 未启动"
                        markAdbShellReady("无线 ADB shell 已连接；$detail")
                    }
                }
                return@execute
            }

            runOnUiThread {
                coreCheckInFlight = false
                val message = if (wirelessSetupComplete()) {
                    "无线 ADB 未连接，无法恢复特权通道"
                } else {
                    "尚未完成无线调试配对"
                }
                updateCoreStatusUi(false, message)
                updateConsole("${buildNiriIntro()}\n\n$message")
                showWirelessDebugGuide(required = true)
            }
        }
    }

    private fun probeCoreOnly() {
        if (coreCheckInFlight) return
        coreCheckInFlight = true
        CoreIoDispatcher.execute {
            val ping = PrivilegedCoreClient(this).ping(350)
            val adbConnected = if (ping.success) false else runCatching {
                AndroidAdbBridge.get(this).connect(1_500L)
            }.getOrDefault(false)
            runOnUiThread {
                coreCheckInFlight = false
                when {
                    ping.success -> markCoreReady("shell core 已认证并运行")
                    adbConnected -> markAdbShellReady("持久 core 未运行，但无线 ADB shell 特权通道可用")
                    else -> updateCoreStatusUi(false, "shell core 与无线 ADB shell 均未就绪")
                }
            }
        }
    }

    private fun markCoreReady(message: String) {
        onboardingPrefs.edit().putBoolean("wireless_pairing_complete_v1", true).apply()
        updateCoreStatusUi(true, message, "CORE")
        WirelessPairingNotification.cancel(this)
        updateConsole("${buildNiriIntro()}\n\n$message")
        closeWirelessGuideAfterReady()
    }

    private fun markAdbShellReady(message: String) {
        onboardingPrefs.edit().putBoolean("wireless_pairing_complete_v1", true).apply()
        updateCoreStatusUi(false, message, "ADB")
        updateConsole("${buildNiriIntro()}\n\n$message")
        if (wirelessGuideWindowId == null) showWirelessDebugGuide(required = false)
        wirelessGuidePanel?.refreshStatus()
    }

    private fun closeWirelessGuideAfterReady() {
        if (wirelessGuideWindowId != null) {
            rootLayer.postDelayed({ if (wirelessGuideWindowId != null) toggleWirelessGuide(false) }, 350L)
        }
    }

    private fun updateCoreStatusUi(ready: Boolean?, detail: String, channel: String = "CORE") {
        if (!::coreStatusChip.isInitialized) return
        coreStatusChip.text = when {
            ready == true -> "✓"
            ready == false && channel == "ADB" -> "ADB!"
            ready == false -> "!"
            else -> "…"
        }

        coreStatusChip.background = Material3Tokens.ripple(
            if (ready == true) Material3Tokens.TertiaryContainer else Material3Tokens.SecondaryContainer,
            dp(14)
        )
        coreStatusChip.contentDescription = "androiddesktop-core-status · $channel · $detail"

    }
    private fun registerCoreStateReceiver() {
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

    private fun ensurePairingNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationPermissionRequestCode)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationPermissionRequestCode &&
            grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "未授权通知：仍可在无线调试窗口输入配对码", Toast.LENGTH_SHORT).show()
        }
        if (requestCode == AndroidFileManagerController.REQUEST_SHARED_STORAGE_PERMISSION) {
            fileManagerPanels.values.forEach { it.onHostResume() }
        }
    }



            private fun updateConsole(value: String) {
        lastConsoleText = value
        if (::console.isInitialized && console.text.toString() != value) {
            console.text = value
        }
    }

    private fun buildConsolePanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(18),
                Color.argb(50, 255, 255, 255),
                1
            )
            setPadding(dp(10), dp(8), dp(10), dp(10))
            elevation = dp(14).toFloat()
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

    private fun ensureConsolePanel() {
        if (::consolePanel.isInitialized) return
        consolePanel = buildConsolePanel()
        desktopLayer.addView(consolePanel)
    }

    private fun showDiagnosticConsole(value: String? = null) {
        if (value != null) updateConsole(value)
        if (lastConsoleText.isBlank()) updateConsole(buildNiriIntro())
        ensureConsolePanel()
        if (console.text.toString() != lastConsoleText) console.text = lastConsoleText
        toggleToolsPanel(false)
        toggleLauncher(false)
        if (consolePanel.visibility != View.VISIBLE) {
            consolePanel.post { AppMotion.showPopover(consolePanel, fromBottomStart = false) }
        }
    }

    private fun toggleConsolePanel(show: Boolean) {
        if (!::consolePanel.isInitialized) return
        if (show) {
            showDiagnosticConsole()
        } else if (consolePanel.visibility == View.VISIBLE) {
            AppMotion.hidePopover(consolePanel) { }
        }
    }



    private fun launcherTile(app: DesktopApp): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
                        background = null

                        contentDescription = "启动 ${app.label} · androiddesktop-launch-app-${app.packageName}"
                        AppMotion.installPressFeedback(this)
            setOnClickListener {
                val mode = if (isFileManagerApp(app)) DisplayMode.PlaceholderSurface else DisplayMode.PrivilegedVirtualDisplay
                val note = if (isFileManagerApp(app)) "Androiddesktop 内建文件管理器。" else "从真实启动台创建 VirtualDisplay 会话。"
                addWindow(app, mode, note)
            }
            setOnLongClickListener {
                togglePinnedDockApp(app)
                true
            }
        }
        tile.addView(iconView(app, if (layoutMetrics.compactPhone) 44 else 58))
        tile.addView(text(app.label, if (layoutMetrics.compactPhone) 10f else 11.5f, bold = true, color = Color.WHITE).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        })
        return tile
    }


                private fun appDockButton(
        app: DesktopApp,
        automationGroup: String = "running",
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null
    ): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Material3Tokens.ripple(Material3Tokens.SecondaryContainer, dp(18))
            setPadding(dp(if (layoutMetrics.compactPhone) 3 else 5), dp(2), dp(if (layoutMetrics.compactPhone) 3 else 5), dp(2))
            contentDescription = "androiddesktop-dock-$automationGroup-${app.packageName}"
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
            if (onLongClick != null) {
                setOnLongClickListener {
                    onLongClick()
                    true
                }
            }
        }
        box.addView(iconView(app, layoutMetrics.dockIconDp))
        box.addView(text(app.label, layoutMetrics.dockLabelSp, color = Material3Tokens.OnSurfaceVariant))
        box.layoutParams = LinearLayout.LayoutParams(dp(layoutMetrics.dockAppWidthDp), dp(layoutMetrics.dockHeightDp)).apply {
            rightMargin = dp(if (layoutMetrics.compactPhone) 3 else 5)
        }
        return box
    }

        private fun dockButton(label: String, glyph: String, onClick: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Material3Tokens.ripple(Material3Tokens.SecondaryContainer, dp(18))
            setPadding(dp(if (layoutMetrics.compactPhone) 3 else 6), dp(2), dp(if (layoutMetrics.compactPhone) 3 else 6), dp(2))
            contentDescription = automationId(label) ?: label
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

        box.addView(text(glyph, if (layoutMetrics.compactPhone) 15f else 16f, bold = true, color = Material3Tokens.OnSurface))
        box.addView(text(label, layoutMetrics.dockLabelSp, color = Material3Tokens.OnSurfaceVariant))
        box.layoutParams = LinearLayout.LayoutParams(dp(layoutMetrics.dockButtonWidthDp), dp(layoutMetrics.dockHeightDp)).apply {
            rightMargin = dp(if (layoutMetrics.compactPhone) 3 else 5)
        }
        return box
    }

        private fun toolTile(label: String, glyph: String, onClick: () -> Unit): View = LinearLayout(this).apply {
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


    private fun iconView(app: DesktopApp, sizeDp: Int): ImageView = ImageView(this).apply {
        setImageDrawable(resolveAppIcon(app))
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = app.label
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { bottomMargin = dp(4) }
    }

            private fun resolveAppIcon(app: DesktopApp): Drawable {
        val key = app.packageName.ifEmpty { "fallback:${app.label}:${app.glyph}" }
        iconCache[key]?.let { return it }
        val resolved = if (app.packageName.isNotEmpty()) {
            runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull()
        } else null
        val drawable = resolved ?: DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
        if (iconCache.size >= 24) iconCache.remove(iconCache.keys.firstOrNull())
        iconCache[key] = drawable
        return drawable
    }


    private fun resolveLauncherPackage(vararg candidates: String): String =
        candidates.firstOrNull { candidate ->
            runCatching { packageManager.getLaunchIntentForPackage(candidate) != null }.getOrDefault(false)
        } ?: candidates.firstOrNull().orEmpty()

            private fun smallButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = if (layoutMetrics.compactPhone) 10.5f else 12f
        isAllCaps = false
        contentDescription = automationId(label) ?: label

        setTextColor(Material3Tokens.OnSurface)
        background = Material3Tokens.ripple(Material3Tokens.PrimaryContainer, dp(18))
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
    }


    private fun smallButton(label: String, onClick: () -> Unit, params: LinearLayout.LayoutParams): Button = smallButton(label, onClick).apply { layoutParams = params }


        private fun chip(label: String): TextView = text(label, 9f, bold = true, color = Material3Tokens.OnSurface).apply {
        gravity = Gravity.CENTER
        background = Material3Tokens.surface(Material3Tokens.TertiaryContainer, dp(14))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(5) }
    }

    private fun text(value: String, size: Float, bold: Boolean = false, color: Int): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        includeFontPadding = true
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

        private fun automationId(label: String): String? = when (label) {
        "启动台" -> "androiddesktop-dock-launcher"
        "左移" -> "androiddesktop-dock-prev"
        "右移" -> "androiddesktop-dock-next"
                "工具" -> "androiddesktop-dock-tools"
        "缩放" -> "androiddesktop-dock-scale"
        "核心" -> "androiddesktop-tool-core"

        "会话" -> "androiddesktop-tool-session"
        "性能" -> "androiddesktop-tool-performance"
        "无线调试", "无线导引" -> "androiddesktop-tool-wireless"
        "桌面角色", "设为桌面" -> "androiddesktop-tool-home"
        "复制脚本", "脚本" -> "androiddesktop-tool-script"
        "关闭" -> "androiddesktop-close"
        else -> null
    }

    private fun copyText(label: String, value: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    }


    private fun buildNiriIntro(): String = buildString {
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

        override fun onResume() {
        super.onResume()
        refreshHomeRoleStatus()
        val wirelessPanel = wirelessGuidePanel
        if (wirelessPanel != null && wirelessPanel.visibility == View.VISIBLE) {
            wirelessPanel.refreshStatus()
        } else {
            probeCoreOnly()
        }
    }


    @Deprecated("Legacy Activity result callback is required for the platform RoleManager consent intent.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == homeRoleRequestCode) {
            refreshHomeRoleStatus()
        fileManagerPanels.values.toList().forEach { it.onHostResume() }
            updateConsole(
                HomeRoleController.userGuide(this) +
                    "\nroleRequestResult=${if (resultCode == RESULT_OK) "granted" else "not-granted"}"
            )
        }
    }

        override fun onDestroy() {
        wirelessGuidePanel?.dispose()
        fileManagerPanels.values.toList().forEach { it.dispose() }
        fileManagerPanels.clear()
        if (fileManagerControllerDelegate.isInitialized()) fileManagerController.dispose()
        embeddedSessions.values.toList().forEach { it.releaseSession() }
        embeddedSessions.clear()
        if (coreStateReceiverRegistered) {
            runCatching { unregisterReceiver(coreStateReceiver) }
            coreStateReceiverRegistered = false
        }
        super.onDestroy()
    }


    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
