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
import android.widget.AbsListView
import android.widget.BaseAdapter

import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView

import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.color.DynamicColors
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout


import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerPanel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors




class MainActivity : Activity() {
    private lateinit var rootLayer: FrameLayout
    private lateinit var shellContent: LinearLayout
    private lateinit var desktopLayer: FrameLayout
    private lateinit var windowLayer: FrameLayout
    private lateinit var console: TextView
    private lateinit var consolePanel: View
    private lateinit var launcherPanel: View
    private lateinit var launcherGrid: GridView
    private lateinit var launcherAdapter: LauncherAdapter
        private lateinit var launcherSearchInput: TextInputEditText
    private lateinit var launcherCountView: TextView
    private lateinit var pinnedDockAppsRow: LinearLayout
    private lateinit var dockAppsRow: LinearLayout
        private lateinit var dockGlass: FrameLayout
    private lateinit var dockContentBar: LinearLayout
    private lateinit var dockPinnedDivider: View

    private lateinit var dockRunningDivider: View
        private lateinit var dockHolder: View
    private var finderBar: View? = null
        private var bottomBar: View? = null
    private var bottomBarAppsRow: LinearLayout? = null
    private var startMenuPanel: View? = null
    private var finderClockView: TextView? = null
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
    private var coreGuideDismissedByUser = false
    private var pendingWirelessDebugSettingsReturn = false
    private var coreStateReceiverRegistered = false
    private val coreStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != WirelessPairingNotification.ACTION_CORE_STATE_CHANGED) return
            val coreReady = intent.getBooleanExtra(WirelessPairingNotification.EXTRA_CORE_READY, false)
            val adbReady = intent.getBooleanExtra(WirelessPairingNotification.EXTRA_ADB_READY, false)
            val message = intent.getStringExtra(WirelessPairingNotification.EXTRA_MESSAGE).orEmpty()
            when {
                coreReady -> markCoreReady(message.ifBlank { "shell core 已认证并运行" })
                adbReady -> markAdbShellReady(message.ifBlank { "无线 ADB 可用，但 persistent core 未就绪" })
                else -> {
                    onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                                        autoCopyCoreFailure(message, force = true)
                    updateCoreStatusUi(false, message.ifBlank { "shell core 与无线 ADB shell 尚未就绪" })
                    updateConsole("${buildNiriIntro()}\n\n$message")
                    if (!coreGuideDismissedByUser) showWirelessDebugGuide(required = true)
                    wirelessGuidePanel?.refreshStatus()
                }
            }
        }
    }
        private val layoutMetrics by lazy { AdaptiveDesktopMetrics.from(this) }
    private val onboardingPrefs by lazy { getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE) }
        private val dockPrefs by lazy { getSharedPreferences("androiddesktop.dock", Context.MODE_PRIVATE) }
    private val customizationStore by lazy { DesktopCustomizationStore(this) }
    private var customization = DesktopCustomization.Default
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

        private data class ExternalTaskSession(
        val windowId: Int,
        val app: DesktopApp,
        val taskId: Int,
        val transport: SystemFreeformController.Transport,
        val backend: String,
        var bounds: Rect,
        var minimized: Boolean = false,
    )

    private var windowSeq = 1
    private val columnViews = linkedMapOf<Int, View>()
    private val windowApps = linkedMapOf<Int, DesktopApp>()
        private val desktopWindows = linkedMapOf<Int, DesktopWindow>()
    private val externalTaskSessions = linkedMapOf<Int, ExternalTaskSession>()
        private val minimizedWindowIds = linkedSetOf<Int>()
    private val closingWindowIds = linkedSetOf<Int>()
    private val fullscreenRestoreBounds = linkedMapOf<Int, Rect>()
        private val embeddedSessions = linkedMapOf<Int, EmbeddedAppSurfaceView>()
    private val fileManagerPanels = linkedMapOf<Int, FileManagerPanel>()
    private val fileManagerControllerDelegate = lazy { AndroidFileManagerController(this) }
    private val fileManagerController by fileManagerControllerDelegate
        private val internalFileManagerPackage = "io.github.androiddesktop.internal.files"
    private val internalSettingsPackage = "io.github.androiddesktop.internal.settings"
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private val launcherExecutor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "AndroiddesktopLauncher").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val launcherIconLoadsInFlight = ConcurrentHashMap.newKeySet<String>()

    private var launchableAppsCache: List<DesktopApp>? = null
    private var launcherAppsLoading = false
    private var launcherQuery = ""
    private var launcherDataGeneration = 0
    private var launcherRenderedGeneration = -1
    private var launcherRenderedQuery = ""
        private var launcherSearchRunnable: Runnable? = null
        private var launcherIconRefreshPosted = false
    private var launcherBlurRunnable: Runnable? = null

        private var lastCopiedCoreFailure = ""
    private var lastCopiedCoreFailureAtMs = 0L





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
                DynamicColors.applyToActivityIfAvailable(this)
        Material3Tokens.bind(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (VrRuntimeDetector.shouldUseVr(this)) {
            startActivity(Intent(this, VrDesktopActivity::class.java))
            finish()
            return
        }
                corePlanner = ContainerCorePlanner(packageName, GlobalUiScale.effectiveDensityDpi(this))

                niriManager = NiriStyleWindowManager(dp(18), dp(560), dp(320))

        registerCoreStateReceiver()
                customization = customizationStore.load()
        setContentView(buildDesktopShell())
        updateConsole(buildNiriIntro())
                updateCoreStatusUi(null, "正在检测 shell core")
        desktopLayer.post {
            detectCoreOnStartup()
            loadLauncherAppsAsync()
        }
        desktopLayer.postDelayed({
            if (!isFinishing && !isDestroyed) ensureLauncherPanel()
        }, 180L)


    }

        private fun buildDesktopShell(): View {
                val root = FrameLayout(this).apply {
            background = DesktopWallpaperDrawable()
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val safe = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        ViewCompat.requestApplyInsets(root)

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
        customization = customizationStore.load()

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
                                rebuildDesktopChrome()

        // Heavy hidden surfaces are created on first use. This keeps startup
        // focused on the visible desktop and measurably reduces the initial
        // view tree / package-icon work.
                return root
    }
    private fun rebuildDesktopChrome() {
        customization = customizationStore.load()

        finderBar?.let { if (it.parent === rootLayer) rootLayer.removeView(it) }
        if (::dockHolder.isInitialized && dockHolder.parent === rootLayer) rootLayer.removeView(dockHolder)
        bottomBar?.let { if (it.parent === rootLayer) rootLayer.removeView(it) }
        startMenuPanel?.let { if (it.parent === rootLayer) rootLayer.removeView(it) }
        finderClockView?.removeCallbacks(finderClockTicker)
        finderBar = null
                bottomBar = null
        bottomBarAppsRow = null
        startMenuPanel = null
        finderClockView = null

        if (customization.finderEnabled) {
            val bar = buildTopBar()
            finderBar = bar
            rootLayer.addView(
                bar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    dp(customization.finderHeightDp),
                    Gravity.TOP,
                ).apply {
                    leftMargin = dp(layoutMetrics.outerHorizontalDp)
                    rightMargin = dp(layoutMetrics.outerHorizontalDp)
                    topMargin = dp(2)
                },
            )
            scheduleFinderClockTick()
        }

        dockHolder = buildDock()
        rootLayer.addView(
            dockHolder,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )

        if (customization.bottomBarEnabled) {
            bottomBar = buildBottomBar().also { rootLayer.addView(it) }
            startMenuPanel = buildStartMenuPanel().also { rootLayer.addView(it) }
        }
        refreshDockApps()
        refreshPinnedDockApps()
    }

    private fun buildTopBar(): View {
        val alpha = customization.finderOpacityPercent.coerceIn(20, 100)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), 0, dp(7), 0)
                        background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainer, 255 * alpha / 100),
                dp(12),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 54),
                1,
            )
            elevation = dp(8).toFloat()
        }

        fun actionChip(glyph: String, description: String, onClick: () -> Unit): TextView =
            text(glyph, 9.5f, bold = true, color = Material3Tokens.OnSurface).apply {
                gravity = Gravity.CENTER
                contentDescription = description
                setPadding(dp(7), dp(2), dp(7), dp(2))
                                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(10))
                AppMotion.installPressFeedback(this)
                setOnClickListener { onClick() }
            }

        bar.addView(
            text("Androiddesktop", 10.5f, bold = true, color = Material3Tokens.OnSurface),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        bar.addView(actionChip("⋯", "androiddesktop-top-tools") { toggleToolsPanel() })
        coreStatusChip = actionChip("…", "androiddesktop-core-status") { showWirelessDebugGuide(required = false) }
        if (customization.finderShowCoreStatus) bar.addView(coreStatusChip)
        homeStatusChip = actionChip("⌂", "设置 Androiddesktop 为桌面主屏幕应用") { requestHomeRole() }
        bar.addView(homeStatusChip)

        if (customization.finderShowBattery) {
            bar.addView(text(currentBatteryText(), 9f, color = Material3Tokens.OnSurfaceVariant).apply {
                setPadding(dp(7), 0, dp(3), 0)
            })
        }
        finderClockView = text(currentFinderClockText(), 9.5f, bold = true, color = Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(2), 0)
        }
        bar.addView(finderClockView)
        refreshHomeRoleStatus()
        return bar
    }

    private val finderClockTicker = object : Runnable {
        override fun run() {
            val clock = finderClockView ?: return
            clock.text = currentFinderClockText()
            clock.postDelayed(this, if (customization.finderShowSeconds) 1000L else 15_000L)
        }
    }

    private fun scheduleFinderClockTick() {
        val clock = finderClockView ?: return
        clock.removeCallbacks(finderClockTicker)
        finderClockTicker.run()
    }

    private fun currentFinderClockText(): String {
        val pattern = buildString {
            if (customization.finderShowDate) append("M月d日 ")
            append(if (customization.finderShowSeconds) "HH:mm:ss" else "HH:mm")
        }
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
    }

    private fun currentBatteryText(): String {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra("level", -1) ?: -1
        val scale = battery?.getIntExtra("scale", 100) ?: 100
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        return if (percent >= 0) "电量 $percent%" else "电量 --"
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
        val vertical = customization.dockDirection.vertical
        val scale = customization.dockSizePercent / 100f
        fun scaled(value: Int): Int = dp((value * scale).toInt().coerceAtLeast(1))

        val holder = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }

        dockContentBar = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(scaled(4), scaled(3), scaled(4), scaled(3))
        }
        dockContentBar.addView(dockButton("启动台", R.drawable.ic_material_apps_24) { toggleLauncher() })

        fun divider(): View = View(this).apply {
                        setBackgroundColor(Color.argb(46, 31, 31, 31))
            visibility = View.GONE
        }

        fun dividerParams(): LinearLayout.LayoutParams = if (vertical) {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                leftMargin = scaled(8)
                rightMargin = scaled(8)
                topMargin = scaled(3)
                bottomMargin = scaled(3)
            }
        } else {
            LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = scaled(8)
                bottomMargin = scaled(8)
                leftMargin = scaled(3)
                rightMargin = scaled(3)
            }
        }

        dockPinnedDivider = divider()
        dockContentBar.addView(dockPinnedDivider, dividerParams())
        pinnedDockAppsRow = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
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

        val viewport: View = if (vertical) {
            ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = false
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
                overScrollMode = View.OVER_SCROLL_NEVER
                isHorizontalFadingEdgeEnabled = false
                addView(
                    dockContentBar,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
        }

        val radius = scaled(22)
        dockGlass = FrameLayout(this).apply {
            background = Material3Tokens.surface(Color.TRANSPARENT, radius)
            clipToOutline = true
            clipChildren = true
            elevation = dp(14).toFloat()
        }

        val style = customization.dockSurfaceStyle
        if (style == DesktopSurfaceStyle.Blur || style == DesktopSurfaceStyle.Acrylic) {
            dockGlass.addView(
                View(this).apply {
                    background = DesktopWallpaperDrawable()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRenderEffect(
                            RenderEffect.createBlurEffect(
                                scaled(if (style == DesktopSurfaceStyle.Acrylic) 24 else 18).toFloat(),
                                scaled(if (style == DesktopSurfaceStyle.Acrylic) 24 else 18).toFloat(),
                                Shader.TileMode.CLAMP,
                            ),
                        )
                    }
                },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }

        val requestedAlpha = (255 * customization.dockOpacityPercent / 100).coerceIn(0, 255)
        val surfaceColor = when (style) {
            DesktopSurfaceStyle.Blur -> Color.argb((requestedAlpha * 0.62f).toInt(), 255, 255, 255)
            DesktopSurfaceStyle.Acrylic -> Color.argb((requestedAlpha * 0.72f).toInt(), 255, 255, 255)
            DesktopSurfaceStyle.Transparent -> Color.argb((requestedAlpha * 0.28f).toInt(), 255, 255, 255)
            DesktopSurfaceStyle.Solid -> Color.argb((requestedAlpha * 0.88f).toInt(), 255, 255, 255)
        }
        dockGlass.addView(
            View(this).apply {
                background = Material3Tokens.surface(
                    surfaceColor,
                    radius,
                    Color.argb((requestedAlpha * 0.42f).toInt().coerceIn(18, 130), 255, 255, 255),
                    1,
                )
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dockGlass.addView(
            viewport,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        val minimumMain = scaled(layoutMetrics.dockHeightDp + 12)
        val thickness = scaled(layoutMetrics.dockHeightDp + 6)
        val dockParams = FrameLayout.LayoutParams(
            if (vertical) thickness else minimumMain,
            if (vertical) minimumMain else thickness,
            dockGravity(customization.dockDirection),
        )
        applyDockOffset(dockParams, customization.dockDirection, customization.dockOffsetDp)
        holder.addView(dockGlass, dockParams)

        refreshPinnedDockApps()
        refreshDockLayout()
        return holder
    }

    private fun dockGravity(direction: DesktopBarDirection): Int = when (direction) {
        DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Top -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
        DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
    }

    private fun applyDockOffset(params: FrameLayout.LayoutParams, direction: DesktopBarDirection, offsetDp: Int) {
        val offset = dp(offsetDp)
        when (direction) {
            DesktopBarDirection.Bottom -> params.bottomMargin = offset
            DesktopBarDirection.Top -> params.topMargin = offset + if (customization.finderEnabled) dp(customization.finderHeightDp + 4) else 0
            DesktopBarDirection.Left -> params.leftMargin = offset
            DesktopBarDirection.Right -> params.rightMargin = offset
        }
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
            val vertical = customization.dockDirection.vertical
            val scale = customization.dockSizePercent / 100f
            val minimumMain = dp(((layoutMetrics.dockButtonWidthDp + 12) * scale).toInt().coerceAtLeast(1))
            val edgeBudget = dp(if (layoutMetrics.compactPhone) 20 else 42)
            val params = dockGlass.layoutParams as? FrameLayout.LayoutParams ?: return@post
            if (vertical) {
                val containerHeight = rootLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                val availableHeight = (containerHeight - edgeBudget).coerceAtLeast(minimumMain)
                val targetHeight = dockContentBar.measuredHeight.coerceAtLeast(minimumMain).coerceAtMost(availableHeight)
                if (params.height != targetHeight) {
                    params.height = targetHeight
                    dockGlass.layoutParams = params
                }
            } else {
                val containerWidth = rootLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val availableWidth = (containerWidth - edgeBudget).coerceAtLeast(minimumMain)
                val targetWidth = dockContentBar.measuredWidth.coerceAtLeast(minimumMain).coerceAtMost(availableWidth)
                if (params.width != targetWidth) {
                    params.width = targetWidth
                    dockGlass.layoutParams = params
                }
            }
        }
    }

        private fun buildBottomBar(): View {
        val vertical = customization.bottomBarDirection.vertical
        val scale = customization.bottomBarSizePercent / 100f
        fun scaled(value: Int): Int = dp((value * scale).toInt().coerceAtLeast(1))

        val holder = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            clipChildren = false
        }
        val content = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(scaled(5), scaled(4), scaled(5), scaled(4))
        }
        content.addView(taskbarButton("开始", "⊞", vertical, scale) { toggleStartMenu() })
        content.addView(taskbarButton("启动台", "◉", vertical, scale) { toggleLauncher() })
        content.addView(taskbarButton("设置", "⚙", vertical, scale) { openAppFromChrome(settingsApp()) })
        bottomBarAppsRow = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        content.addView(bottomBarAppsRow)

        val glass = FrameLayout(this).apply {
            clipToOutline = true
            clipChildren = true
            elevation = dp(16).toFloat()
        }
        glass.addView(
            View(this).apply {
                background = DesktopWallpaperDrawable()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(
                        RenderEffect.createBlurEffect(scaled(22).toFloat(), scaled(22).toFloat(), Shader.TileMode.CLAMP),
                    )
                }
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val alpha = (255 * customization.bottomBarOpacityPercent / 100).coerceIn(0, 255)
        glass.addView(
            View(this).apply {
                background = Material3Tokens.surface(
                    Color.argb((alpha * 0.78f).toInt(), 25, 31, 39),
                    scaled(15),
                    Color.argb((alpha * 0.35f).toInt().coerceIn(24, 110), 255, 255, 255),
                    1,
                )
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        glass.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )

        val thickness = scaled(48)
        val params = FrameLayout.LayoutParams(
            if (vertical) thickness else ViewGroup.LayoutParams.WRAP_CONTENT,
            if (vertical) ViewGroup.LayoutParams.WRAP_CONTENT else thickness,
            dockGravity(customization.bottomBarDirection),
        ).apply {
            val margin = dp(5)
            when (customization.bottomBarDirection) {
                DesktopBarDirection.Bottom -> bottomMargin = margin
                DesktopBarDirection.Top -> topMargin = margin + if (customization.finderEnabled) dp(customization.finderHeightDp + 4) else 0
                DesktopBarDirection.Left -> leftMargin = margin
                DesktopBarDirection.Right -> rightMargin = margin
            }
        }
        holder.addView(glass, params)
        refreshBottomBarApps()
        return holder
    }

    private fun taskbarButton(label: String, glyph: String, vertical: Boolean, scale: Float, onClick: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = "androiddesktop-taskbar-$label"
            background = Material3Tokens.ripple(Color.argb(56, 76, 87, 101), dp(10))
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
            addView(text(glyph, 15f, bold = true, color = Material3Tokens.OnSurface))
            layoutParams = LinearLayout.LayoutParams(
                dp(((if (vertical) 38 else 42) * scale).toInt().coerceAtLeast(30)),
                dp(((if (vertical) 42 else 38) * scale).toInt().coerceAtLeast(30)),
            ).apply {
                if (vertical) bottomMargin = dp(3) else rightMargin = dp(3)
            }
        }

    private fun refreshBottomBarApps() {
        val row = bottomBarAppsRow ?: return
        row.removeAllViews()
        val vertical = customization.bottomBarDirection.vertical
        val scale = customization.bottomBarSizePercent / 100f
        windowApps.entries
            .filter { it.value.packageName.isNotBlank() }
            .takeLast(12)
            .forEach { (windowId, app) ->
                val instance = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    contentDescription = "androiddesktop-taskbar-running-${app.packageName}-$windowId"
                    background = Material3Tokens.ripple(Color.argb(52, 76, 87, 101), dp(10))
                    AppMotion.installPressFeedback(this)
                    setOnClickListener { focusColumn(windowId) }
                    setOnLongClickListener {
                        showWindowActions(windowId, app)
                        true
                    }
                    addView(iconView(app, ((22 * scale).toInt()).coerceIn(18, 32)))
                    addView(text("${windowId}", 8f, bold = true, color = Material3Tokens.OnSurfaceVariant).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                    })
                    layoutParams = LinearLayout.LayoutParams(
                        dp(((if (vertical) 38 else 42) * scale).toInt().coerceAtLeast(30)),
                        dp(((if (vertical) 42 else 38) * scale).toInt().coerceAtLeast(30)),
                    ).apply {
                        if (vertical) bottomMargin = dp(3) else rightMargin = dp(3)
                    }
                }
                row.addView(instance)
            }
    }

    private fun showWindowActions(windowId: Int, app: DesktopApp) {
        val external = externalTaskSessions[windowId]
        val backendText = if (external != null) {
            "${external.backend} · task ${external.taskId}"
        } else {
            "TRUSTED/内部窗口"
        }
                val actions = mutableListOf("聚焦", "最小化", "最大化 / 恢复")
        if (external != null) actions += "移动 / 调整大小"
        actions += "关闭"
        if (customization.multiInstanceEnabled && app.packageName.isNotBlank()) actions += "再开一个实例"

        MaterialAlertDialogBuilder(this)
            .setTitle("${app.label} · 窗口 $windowId")
            .setMessage(backendText)
            .setItems(actions.toTypedArray()) { dialog, which ->
                when (actions[which]) {
                    "聚焦" -> focusColumn(windowId)
                    "最小化" -> minimizeWindow(windowId)
                                        "最大化 / 恢复" -> toggleFullscreenWindow(windowId)
                    "移动 / 调整大小" -> externalTaskSessions[windowId]?.let { showExternalTaskLayoutDialog(windowId, it) }
                    "关闭" -> removeColumn(windowId)

                    "再开一个实例" -> addWindow(app, DisplayMode.PrivilegedVirtualDisplay, "从窗口操作菜单创建独立实例。")
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }
        private fun showExternalTaskLayoutDialog(windowId: Int, session: ExternalTaskSession) {
        val labels = arrayOf("左半屏", "右半屏", "居中 70%", "级联窗口")
        MaterialAlertDialogBuilder(this)
            .setTitle("移动 / 调整大小 · Task ${session.taskId}")
            .setMessage("${session.app.label} · ${session.backend}\n当前 ${session.bounds.flattenToString()}")
            .setItems(labels) { dialog, which ->
                val target = externalTaskPresetBounds(which, windowId)
                applyExternalTaskBounds(windowId, session, target, labels[which])
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun externalTaskPresetBounds(preset: Int, windowId: Int): Rect {
        val width = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val height = resources.displayMetrics.heightPixels.coerceAtLeast(320)
        val inset = dp(12).coerceAtMost((minOf(width, height) / 8).coerceAtLeast(1))
        val gap = dp(8).coerceAtLeast(4)
        val usableWidth = (width - inset * 2).coerceAtLeast(220)
        val usableHeight = (height - inset * 2).coerceAtLeast(220)
        return when (preset) {
            0 -> Rect(inset, inset, (width / 2 - gap).coerceAtLeast(inset + 220), height - inset)
            1 -> Rect((width / 2 + gap).coerceAtMost(width - inset - 220), inset, width - inset, height - inset)
            2 -> {
                val targetWidth = (usableWidth * 0.70f).toInt().coerceIn(220, usableWidth)
                val targetHeight = (usableHeight * 0.72f).toInt().coerceIn(220, usableHeight)
                val left = ((width - targetWidth) / 2).coerceAtLeast(0)
                val top = ((height - targetHeight) / 2).coerceAtLeast(0)
                Rect(left, top, left + targetWidth, top + targetHeight)
            }
            else -> {
                val targetWidth = (usableWidth * 0.68f).toInt().coerceIn(220, usableWidth)
                val targetHeight = (usableHeight * 0.72f).toInt().coerceIn(220, usableHeight)
                val cascade = dp(28) * (windowId % 5)
                val left = (inset + cascade).coerceIn(0, (width - targetWidth).coerceAtLeast(0))
                val top = (inset + cascade / 2).coerceIn(0, (height - targetHeight).coerceAtLeast(0))
                Rect(left, top, left + targetWidth, top + targetHeight)
            }
        }
    }

    private fun applyExternalTaskBounds(
        windowId: Int,
        session: ExternalTaskSession,
        target: Rect,
        label: String,
    ) {
        CoreIoDispatcher.execute {
            val result = SystemFreeformController.get(this).resize(session.taskId, target, session.transport)
            runOnUiThread {
                val live = externalTaskSessions[windowId]
                if (live?.taskId != session.taskId) return@runOnUiThread
                if (result.success) {
                    live.bounds = Rect(target)
                    live.minimized = false
                    fullscreenRestoreBounds.remove(windowId)
                    updateConsole(
                        "System Freeform layout=$label windowId=$windowId taskId=${session.taskId} " +
                            "bounds=${target.flattenToString()} via=${result.backend}"
                    )
                } else {
                    updateConsole(
                        "System Freeform layout failed windowId=$windowId taskId=${session.taskId}: ${result.message}"
                    )
                }
                refreshDockApps()
            }
        }
    }

    private fun buildStartMenuPanel(): View {

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            setPadding(dp(16), dp(14), dp(16), dp(16))
            elevation = dp(26).toFloat()
            background = Material3Tokens.surface(
                Color.argb(238, 30, 35, 43),
                dp(20),
                Color.argb(84, 255, 255, 255),
                1,
            )
            isClickable = true
        }
        panel.addView(text("开始", 19f, bold = true, color = Material3Tokens.OnSurface))
        panel.addView(text(
            if (customization.startMenuStyle == DesktopStartMenuStyle.Windows11) "固定的应用" else "磁贴",
            10.5f,
            color = Material3Tokens.OnSurfaceVariant,
        ).apply { setPadding(0, dp(2), 0, dp(10)) })

        val apps = (launchableAppsCache ?: listOf(settingsApp(), fileManagerApp()))
            .distinctBy { it.packageName }
            .take(if (customization.startMenuStyle == DesktopStartMenuStyle.Windows11) 10 else 12)
        if (customization.startMenuStyle == DesktopStartMenuStyle.Tiles) {
            val grid = GridLayout(this).apply { columnCount = 3 }
            apps.forEachIndexed { index, app ->
                grid.addView(menuTile(app, large = index % 5 == 0), GridLayout.LayoutParams().apply {
                    width = dp(if (index % 5 == 0) 150 else 112)
                    height = dp(if (index % 5 == 0) 82 else 70)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            panel.addView(grid)
        } else {
            val grid = GridLayout(this).apply { columnCount = 5 }
            apps.forEach { app ->
                grid.addView(menuTile(app, large = false), GridLayout.LayoutParams().apply {
                    width = dp(86)
                    height = dp(76)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            panel.addView(grid)
        }

        panel.layoutParams = startMenuLayoutParams()
        return panel
    }

    private fun menuTile(app: DesktopApp, large: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(5), dp(6), dp(5))
        background = Material3Tokens.ripple(
            if (large) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainerHigh,
            dp(14),
        )
        AppMotion.installPressFeedback(this)
        setOnClickListener { openAppFromChrome(app) }
        addView(iconView(app, if (large) 30 else 26))
        addView(text(app.label, 9.5f, bold = true, color = Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        })
    }

    private fun startMenuLayoutParams(): FrameLayout.LayoutParams {
        val width = dp(if (customization.startMenuStyle == DesktopStartMenuStyle.Tiles) 390 else 480)
        val direction = customization.bottomBarDirection
        return FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, when (direction) {
            DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            DesktopBarDirection.Top -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
            DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
        }).apply {
            val gap = dp((56 * customization.bottomBarSizePercent / 100f).toInt() + 10)
            when (direction) {
                DesktopBarDirection.Bottom -> bottomMargin = gap
                DesktopBarDirection.Top -> topMargin = gap + if (customization.finderEnabled) dp(customization.finderHeightDp + 4) else 0
                DesktopBarDirection.Left -> leftMargin = gap
                DesktopBarDirection.Right -> rightMargin = gap
            }
        }
    }

    private fun toggleStartMenu(show: Boolean? = null) {
        val panel = startMenuPanel ?: return
        val target = show ?: (panel.visibility != View.VISIBLE)
        if (target) {
            panel.visibility = View.VISIBLE
            panel.animate().cancel()
            panel.animate().alpha(1f).setDuration(150L).start()
        } else if (panel.visibility == View.VISIBLE) {
            panel.animate().cancel()
            panel.animate().alpha(0f).setDuration(110L).withEndAction { panel.visibility = View.GONE }.start()
        }
    }

    private fun openAppFromChrome(app: DesktopApp) {
        val builtIn = isFileManagerApp(app) || isSettingsApp(app)
        addWindow(
            app,
            if (builtIn) DisplayMode.PlaceholderSurface else DisplayMode.PrivilegedVirtualDisplay,
            if (builtIn) "Androiddesktop 内建应用。" else "从桌面栏创建 VirtualDisplay 会话。",
        )
        toggleStartMenu(false)
    }

    private fun findDockAnchor(packageName: String): View? {
        fun findIn(row: LinearLayout): View? = (0 until row.childCount)
            .asSequence()
            .map { row.getChildAt(it) }
            .firstOrNull { child ->
                val description = child.contentDescription?.toString().orEmpty()
                description == "androiddesktop-dock-running-$packageName" ||
                    description == "androiddesktop-dock-pinned-$packageName"
            }

        if (::dockAppsRow.isInitialized) findIn(dockAppsRow)?.let { return it }
        if (::pinnedDockAppsRow.isInitialized) findIn(pinnedDockAppsRow)?.let { return it }
        return null
    }

    private fun animateWindowOpen(view: View, app: DesktopApp) {
        view.alpha = 0f
        rootLayer.postOnAnimation {
            rootLayer.postOnAnimation {
                if (view.parent === windowLayer) {
                    NiriWindowMotion.openFromDock(view, findDockAnchor(app.packageName), rootLayer)
                }
            }
        }
    }

    private fun refreshDockApps() {
        if (!::dockAppsRow.isInitialized) return
        val running = windowApps.values
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
        val packages = running.map { it.packageName }
        if (packages == lastRunningDockPackages) {
            refreshBottomBarApps()
            return
        }
        lastRunningDockPackages = packages

        dockAppsRow.removeAllViews()
        running.forEach { app ->
            dockAppsRow.addView(
                appDockButton(
                    app = app,
                    automationGroup = "running",
                    onClick = {
                        val id = windowApps.entries.lastOrNull { it.value.packageName == app.packageName }?.key
                        if (id != null) focusColumn(id)
                    },
                    onLongClick = if (customization.multiInstanceEnabled) {
                        { addWindow(app, DisplayMode.PrivilegedVirtualDisplay, "从 Dock 长按创建同应用独立实例。") }
                    } else null,
                )
            )
        }
        refreshDockLayout()
        refreshBottomBarApps()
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
                            if (id != null) {
                                focusColumn(id)
                            } else {
                                addWindow(app, DisplayMode.PrivilegedVirtualDisplay, "从常驻 Dock 创建窗口会话。")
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
                if (packageName == internalSettingsPackage) return settingsApp()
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
                ColorUtils.setAlphaComponent(Material3Tokens.Surface, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 214 else 246)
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
        titleBlock.addView(text("启动台", if (layoutMetrics.compactPhone) 24f else 30f, bold = true, color = Material3Tokens.OnSurface))
        launcherCountView = text("正在读取系统应用…", if (layoutMetrics.compactPhone) 10f else 12f, color = Material3Tokens.OnSurfaceVariant)
        titleBlock.addView(launcherCountView)
        header.addView(titleBlock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(smallButton("关闭") { toggleLauncher(false) })
        panel.addView(header)

        val searchLayout = TextInputLayout(this).apply {
            hint = "搜索应用"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            val radius = dp(22).toFloat()
            setBoxCornerRadii(radius, radius, radius, radius)
        }
        launcherSearchInput = TextInputEditText(this).apply {
            setSingleLine(true)
            contentDescription = "androiddesktop-launchpad-search"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val query = s?.toString().orEmpty()
                    launcherSearchRunnable?.let { launcherSearchInput.removeCallbacks(it) }
                    val task = Runnable { refreshLauncherApps(query) }
                    launcherSearchRunnable = task
                    launcherSearchInput.postDelayed(task, 24L)
                }

                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        searchLayout.addView(
            launcherSearchInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        panel.addView(
            searchLayout,
            LinearLayout.LayoutParams(dp(if (layoutMetrics.compactPhone) 330 else 430), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
                bottomMargin = dp(10)
            },
        )
                        launcherAdapter = LauncherAdapter()
        launcherGrid = GridView(this).apply {
            numColumns = launcherColumnCount()
            columnWidth = dp(launcherTileWidthDp())
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(if (layoutMetrics.compactPhone) 2 else 4)
            verticalSpacing = dp(if (layoutMetrics.compactPhone) 2 else 4)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = false
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            adapter = launcherAdapter
        }
        panel.addView(launcherGrid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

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

        private fun settingsApp(): DesktopApp = DesktopApp(
        "设置",
        internalSettingsPackage,
        "⚙",
        "Androiddesktop 桌面外观与行为设置",
    )

    private fun isSettingsApp(app: DesktopApp): Boolean = app.packageName == internalSettingsPackage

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
                return listOf(settingsApp(), fileManagerApp()) + systemApps
    }

            private fun refreshLauncherApps(query: String = "") {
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
        launcherExecutor.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val apps = runCatching { queryLaunchableApps() }.getOrDefault(emptyList())
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            Log.i("AndroiddesktopPerf", "launcherQueryMs=${"%.2f".format(elapsedMs)} apps=${apps.size}")
            runOnUiThread {
                launcherAppsLoading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                                launchableAppsCache = apps
                launcherDataGeneration++
                renderLauncherApps(apps, launcherQuery)

            }
        }
    }

        private fun renderLauncherApps(allApps: List<DesktopApp>, query: String) {
        if (!::launcherAdapter.isInitialized) return
        val normalized = query.trim().lowercase()
        if (launcherRenderedGeneration == launcherDataGeneration && launcherRenderedQuery == normalized) return
        launcherAdapter.submit(allApps, normalized)
        launcherRenderedGeneration = launcherDataGeneration
        launcherRenderedQuery = normalized
    }

    private inner class LauncherAdapter : BaseAdapter() {
        private var source: List<DesktopApp> = emptyList()
        private var visibleApps: List<DesktopApp> = emptyList()
        private var normalizedQuery: String = ""

        fun submit(apps: List<DesktopApp>, query: String) {
            val normalized = query.trim().lowercase()
            if (source === apps && normalizedQuery == normalized) return
            source = apps
            normalizedQuery = normalized
            visibleApps = if (normalized.isEmpty()) {
                apps
            } else {
                apps.filter { app ->
                    app.label.lowercase().contains(normalized) || app.packageName.lowercase().contains(normalized)
                }
            }
            if (::launcherCountView.isInitialized) {
                launcherCountView.text = if (normalized.isEmpty()) {
                    "${source.size} 个可启动应用"
                } else {
                    "${visibleApps.size} / ${source.size} 个应用"
                }
            }
            notifyDataSetChanged()
        }

        override fun getCount(): Int = visibleApps.size
        override fun getItem(position: Int): DesktopApp = visibleApps[position]
        override fun getItemId(position: Int): Long = getItem(position).packageName.hashCode().toLong()
        override fun hasStableIds(): Boolean = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tile = convertView as? LauncherTileView ?: LauncherTileView()
            tile.bind(getItem(position))
            return tile
        }
    }

    private inner class LauncherTileView : LinearLayout(this@MainActivity) {
        private val icon = ImageView(this@MainActivity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                dp(if (layoutMetrics.compactPhone) 44 else 58),
                dp(if (layoutMetrics.compactPhone) 44 else 58)
            ).apply { bottomMargin = dp(4) }
        }
        private val labelView = text(
            "",
            if (layoutMetrics.compactPhone) 10f else 11.5f,
            bold = true,
            color = Color.WHITE
        ).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }

        init {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = null
            layoutParams = AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(if (layoutMetrics.compactPhone) 82 else 104)
            )
            AppMotion.installPressFeedback(this)
            addView(icon)
            addView(labelView)
        }

        fun bind(app: DesktopApp) {
            contentDescription = "启动 ${app.label} · androiddesktop-launch-app-${app.packageName}"
            labelView.text = app.label
            icon.contentDescription = app.label
            icon.setImageDrawable(resolveLauncherIconFast(app))
            setOnClickListener {
                                val builtIn = isFileManagerApp(app) || isSettingsApp(app)
                val mode = if (builtIn) DisplayMode.PlaceholderSurface else DisplayMode.PrivilegedVirtualDisplay
                val note = when {
                    isSettingsApp(app) -> "Androiddesktop 内建设置。"
                    isFileManagerApp(app) -> "Androiddesktop 内建文件管理器。"
                    else -> "从真实启动台创建 VirtualDisplay 会话。"
                }
                addWindow(app, mode, note)
            }
            setOnLongClickListener {
                togglePinnedDockApp(app)
                true
            }
        }
    }

    private fun ensureLauncherPanel() {

        if (::launcherPanel.isInitialized) return
        launcherPanel = buildLauncherPanel()
        rootLayer.addView(launcherPanel)
        launchableAppsCache?.let { renderLauncherApps(it, launcherQuery) }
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
        val slider = Slider(this).apply {
            valueFrom = GlobalUiScale.MinPercent.toFloat()
            valueTo = GlobalUiScale.MaxPercent.toFloat()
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
        onClose = {
            coreGuideDismissedByUser = true
            toggleWirelessGuide(false)
        },
        onSetupComplete = {
            markCoreReady("特权 CORE 已认证并运行")
        },
        onWirelessDebugSettingsOpened = {
            pendingWirelessDebugSettingsReturn = true
        },
        onPairingServiceDiscovered = { endpoint ->
            ensurePairingNotificationPermission()
            val posted = WirelessPairingNotification.showPairingPrompt(this, endpoint)
            if (!posted) {
                updateConsole("已检测到本机配对服务 ${endpoint.host}:${endpoint.port}；通知权限未授权，请在无线调试窗口输入六位配对码。")
            }
        },
                onMessage = { message ->
            updateConsole(message)
            autoCopyCoreFailure(message)
        }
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
        val builtInSettings = isSettingsApp(app)
        val builtIn = builtInFiles || builtInSettings
        if (!builtIn) lastTargetPackage = app.packageName

        if (!builtIn && !customization.multiInstanceEnabled) {
            val existingId = windowApps.entries.lastOrNull { it.value.packageName == app.packageName }?.key
            if (existingId != null) {
                focusColumn(existingId)
                toggleLauncher(false)
                return
            }
        }

        val id = windowSeq++
        if (!builtIn) {
            when (customization.windowBackend) {
                DesktopWindowBackend.Auto,
                DesktopWindowBackend.SystemFreeform,
                DesktopWindowBackend.ShizukuFreeform,
                DesktopWindowBackend.WirelessAdbFreeform -> {
                    launchExternalFreeformWindow(id, app, note, customization.windowBackend)
                    toggleLauncher(false)
                    return
                }
                DesktopWindowBackend.TrustedVirtualDisplay,
                DesktopWindowBackend.PersistentCore -> Unit
            }
        }

        addManagedWindow(id, app, mode, note, builtInFiles, builtInSettings)
        toggleLauncher(false)
    }

    private fun launchExternalFreeformWindow(
        id: Int,
        app: DesktopApp,
        note: String,
        backendPreference: DesktopWindowBackend,
    ) {
        val transport = when (backendPreference) {
            DesktopWindowBackend.ShizukuFreeform -> SystemFreeformController.Transport.Shizuku
            DesktopWindowBackend.WirelessAdbFreeform -> SystemFreeformController.Transport.WirelessAdb
            else -> SystemFreeformController.Transport.Auto
        }
        val desiredBounds = defaultExternalTaskBounds(externalTaskSessions.size)
        updateConsole(
            "== System Freeform launch ==\nwindowId=$id\ntarget=${app.packageName}\nbackend=$backendPreference\ntransport=$transport\nmultiple=${customization.multiInstanceEnabled}\n$note"
        )
        CoreIoDispatcher.execute {
            val controller = SystemFreeformController.get(this)
            val result = controller.launch(
                packageName = app.packageName,
                preferredWidth = desiredBounds.width(),
                preferredHeight = desiredBounds.height(),
                transport = transport,
                multiple = customization.multiInstanceEnabled,
            )
            if (result.success && result.taskId != null) {
                val resize = controller.resize(result.taskId, desiredBounds, transport)
                val finalBounds = if (resize.success) desiredBounds else result.bounds ?: desiredBounds
                runOnUiThread {
                    if (externalTaskSessions.containsKey(id)) return@runOnUiThread
                    externalTaskSessions[id] = ExternalTaskSession(
                        windowId = id,
                        app = app,
                        taskId = result.taskId,
                                                transport = transport,
                        backend = "${result.backend}/${result.transport.name.lowercase()}",

                        bounds = Rect(finalBounds),
                    )
                    windowApps[id] = app
                    refreshDockApps()
                    updateConsole(
                        "== System Freeform ready ==\nwindowId=$id\ntarget=${app.packageName}\ntaskId=${result.taskId}\nbackend=${result.backend}\ntransport=$transport\nbounds=${finalBounds.flattenToString()}\nresize=${resize.message}\nlaunch=${result.message}"
                    )
                }
                return@execute
            }

            if (backendPreference == DesktopWindowBackend.Auto) {
                runOnUiThread {
                    updateConsole(
                        "System Freeform 自动路径失败，回退 TRUSTED VirtualDisplay：${result.message}"
                    )
                    addManagedWindow(
                        id = id,
                        app = app,
                        mode = DisplayMode.PrivilegedVirtualDisplay,
                        note = "$note\nAuto Freeform failed: ${result.message}",
                        builtInFiles = false,
                        builtInSettings = false,
                    )
                }
            } else {
                runOnUiThread {
                    val message = "${backendPreference.name} 启动失败：${result.message}"
                    updateConsole(message)
                    autoCopyCoreFailure("Window backend failure: $message", force = true)
                }
            }
        }
    }

    private fun addManagedWindow(
        id: Int,
        app: DesktopApp,
        mode: DisplayMode,
        note: String,
        builtInFiles: Boolean,
        builtInSettings: Boolean,
    ) {
        val builtIn = builtInFiles || builtInSettings
        val state = niriManager.addWindow(id, app)
        val bounds = when {
            builtInSettings -> Rect(0, 0, dp(780), dp(520))
            builtInFiles -> Rect(0, 0, dp(760), dp(460))
            else -> Rect(0, 0, dp(560), dp(320))
        }
        val effectiveMode = if (builtIn) DisplayMode.PlaceholderSurface else mode
        val window = DesktopWindow(id, app, bounds, effectiveMode, note)
        desktopWindows[id] = window
        windowApps[id] = app
        val view = buildColumnView(window)
        attachManagedWindow(id, view)
        if (builtIn) {
            view.post {
                if (view.parent === windowLayer) view.applyWindowBounds(defaultFileManagerWindowBounds(columnViews.size - 1))
            }
        }
        refreshDockApps()
        applyWorkspaceState(state)
        animateWindowOpen(view, app)
        updateConsole(
            when {
                builtInSettings -> "== 设置 ==\nwindowId=$id\nDock / DockFinder / Start menu / taskbar / window backend customization\n\n${niriManager.describe()}"
                builtInFiles -> "== 文件管理器 ==\nwindowId=$id\nAndroid/data backend=Shizuku/Sui restricted user-service\n\n${niriManager.describe()}"
                else -> corePlanner.sessionBlueprint(app.packageName, bounds) + "\n" + niriManager.describe()
            }
        )
    }

    private fun defaultExternalTaskBounds(index: Int): Rect {
        val screenWidth = resources.displayMetrics.widthPixels.coerceAtLeast(640)
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
        val margin = dp(20).coerceAtLeast(12)
        val maxWidth = (screenWidth - margin * 2).coerceAtLeast(320)
        val maxHeight = (screenHeight - margin * 2).coerceAtLeast(320)
        val width = (screenWidth * 0.68f).toInt().coerceIn(320, maxWidth)
        val height = (screenHeight * 0.72f).toInt().coerceIn(320, maxHeight)
        val cascade = dp(28) * (index % 5)
        val left = (((screenWidth - width) / 2) + cascade).coerceIn(0, (screenWidth - width).coerceAtLeast(0))
        val top = (((screenHeight - height) / 2) + cascade / 2).coerceIn(0, (screenHeight - height).coerceAtLeast(0))
        return Rect(left, top, left + width, top + height)
    }
    private fun buildColumnView(window: DesktopWindow): BorderlessDesktopWindow {
        val surface = FrameLayout(this).apply {
            background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
            clipToOutline = true
        }
                val targetPackage = window.app.packageName.trim()
        if (isSettingsApp(window.app)) {
            val panel = DesktopSettingsPanel(this, customizationStore) { updated ->
                customization = updated
                rootLayer.post { rebuildDesktopChrome() }
            }
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (isFileManagerApp(window.app)) {
            val panel = FileManagerPanel(this, fileManagerController) { message -> updateConsole(message) }
            fileManagerPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (targetPackage.isNotEmpty()) {
                        val corePolicy = if (customization.windowBackend == DesktopWindowBackend.PersistentCore) {
                EmbeddedAppSurfaceView.CorePolicy.ExistingOnly
            } else {
                EmbeddedAppSurfaceView.CorePolicy.RecoverIfNeeded
            }
            val embedded = EmbeddedAppSurfaceView(
                context = this,
                targetPackage = targetPackage,
                corePolicy = corePolicy,
                multiInstance = customization.multiInstanceEnabled,
            ) { state ->
                if (state.launched && ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE) {
                    toggleLauncher(false)
                }
                if (state.terminalFailure) {
                    autoCopyCoreFailure("Embedded launch failure: ${state.message}", force = true)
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
        onCloseRequested = {
            if (it == wirelessGuideWindowId) coreGuideDismissedByUser = true
            removeColumn(it)
        },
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
        externalTaskSessions[id]?.let { session ->
            if (session.minimized) return
            session.minimized = true
            CoreIoDispatcher.execute {
                val result = SystemFreeformController.get(this).minimize(session.taskId, session.transport)
                runOnUiThread {
                    if (!result.success) {
                        session.minimized = false
                        updateConsole("System Freeform minimize failed windowId=$id taskId=${session.taskId}: ${result.message}")
                    } else {
                        updateConsole("System Freeform minimized windowId=$id taskId=${session.taskId} via=${result.backend}")
                    }
                    refreshDockApps()
                }
            }
            return
        }

        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        if (!minimizedWindowIds.add(id)) return
        frame.dismissActionMenu()
        val anchor = windowApps[id]?.packageName?.takeIf { it.isNotBlank() }?.let { findDockAnchor(it) }
        NiriWindowMotion.closeToDock(frame, anchor, rootLayer) {
            if (id !in minimizedWindowIds || frame.parent !== windowLayer) return@closeToDock
            frame.visibility = View.GONE
            val next = niriManager.snapshot().columns.lastOrNull {
                it.windowId != id && it.windowId !in minimizedWindowIds && columnViews[it.windowId]?.visibility == View.VISIBLE
            }
            if (next != null) applyWorkspaceState(niriManager.focusWindow(next.windowId))
        }
    }

    private fun toggleFullscreenWindow(id: Int) {
        externalTaskSessions[id]?.let { session ->
            val controller = SystemFreeformController.get(this)
            CoreIoDispatcher.execute {
                val current = controller.queryBounds(session.taskId, session.transport) ?: Rect(session.bounds)
                val fullscreen = fullscreenRestoreBounds[id] == null
                val target = if (fullscreen) {
                    fullscreenRestoreBounds[id] = Rect(current)
                    Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                } else {
                    fullscreenRestoreBounds.remove(id) ?: Rect(session.bounds)
                }
                val result = controller.resize(session.taskId, target, session.transport)
                runOnUiThread {
                    if (result.success) {
                        session.bounds = Rect(target)
                        session.minimized = false
                        updateConsole("System Freeform ${if (fullscreen) "maximize" else "restore"} windowId=$id taskId=${session.taskId} bounds=${target.flattenToString()} via=${result.backend}")
                    } else {
                        if (fullscreen) fullscreenRestoreBounds.remove(id) else fullscreenRestoreBounds[id] = Rect(current)
                        updateConsole("System Freeform resize failed windowId=$id taskId=${session.taskId}: ${result.message}")
                    }
                }
            }
            return
        }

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
        externalTaskSessions[id]?.let { session ->
            CoreIoDispatcher.execute {
                val result = SystemFreeformController.get(this).focus(session.taskId, session.transport)
                runOnUiThread {
                    if (result.success) {
                        session.minimized = false
                        updateConsole("System Freeform focused windowId=$id taskId=${session.taskId} via=${result.backend}")
                    } else {
                        updateConsole("System Freeform focus failed windowId=$id taskId=${session.taskId}: ${result.message}")
                    }
                    refreshDockApps()
                }
            }
            return
        }

        val view = columnViews[id] ?: return
        val restoring = id in minimizedWindowIds
        if (restoring) {
            minimizedWindowIds.remove(id)
            view.visibility = View.VISIBLE
        }
        view.bringToFront()
        applyWorkspaceState(niriManager.focusWindow(id))
        if (restoring) {
            view.alpha = 0f
            rootLayer.postOnAnimation {
                if (view.parent === windowLayer) {
                    val anchor = windowApps[id]?.packageName?.takeIf { it.isNotBlank() }?.let { findDockAnchor(it) }
                    NiriWindowMotion.openFromDock(view, anchor, rootLayer)
                }
            }
        }
    }

    private fun removeColumn(id: Int) {
        externalTaskSessions[id]?.let { session ->
            if (!closingWindowIds.add(id)) return
            CoreIoDispatcher.execute {
                val result = SystemFreeformController.get(this).close(session.taskId, session.transport)
                runOnUiThread {
                    if (result.success) {
                        removeExternalTaskSessionLocal(id)
                        updateConsole("System Freeform closed windowId=$id taskId=${session.taskId} via=${result.backend}")
                    } else {
                        closingWindowIds.remove(id)
                        updateConsole("System Freeform close failed windowId=$id taskId=${session.taskId}: ${result.message}")
                    }
                }
            }
            return
        }

        if (!closingWindowIds.add(id)) return
        val frame = columnViews[id] as? BorderlessDesktopWindow
        if (frame == null) {
            removeColumnImmediate(id)
            return
        }
        frame.dismissActionMenu()
        val anchor = windowApps[id]?.packageName?.takeIf { it.isNotBlank() }?.let { findDockAnchor(it) }
        NiriWindowMotion.closeToDock(frame, anchor, rootLayer) {
            removeColumnImmediate(id)
        }
    }

    private fun removeExternalTaskSessionLocal(id: Int) {
        externalTaskSessions.remove(id)
        windowApps.remove(id)
        minimizedWindowIds.remove(id)
        closingWindowIds.remove(id)
        fullscreenRestoreBounds.remove(id)
        refreshDockApps()
    }

    private fun removeColumnImmediate(id: Int) {
        if (externalTaskSessions.containsKey(id)) {
            removeExternalTaskSessionLocal(id)
            return
        }
        if (wirelessGuideWindowId == id) {
            wirelessGuidePanel?.dispose()
            wirelessGuidePanel = null
            wirelessGuideWindowId = null
        }
        fileManagerPanels.remove(id)?.dispose()
        embeddedSessions.remove(id)?.releaseSession()
        val removedView = columnViews.remove(id) as? BorderlessDesktopWindow
        removedView?.dismissActionMenu()
        if (removedView != null) {
            windowLayer.removeView(removedView)
        } else {
            windowLayer.findViewWithTag<View>(id)?.let { windowLayer.removeView(it) }
        }
        windowApps.remove(id)
        desktopWindows.remove(id)
        minimizedWindowIds.remove(id)
        closingWindowIds.remove(id)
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
        val started = SystemClock.elapsedRealtimeNanos()
        val currentlyVisible = ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE
        val show = forceVisible ?: !currentlyVisible
        if (show) {
            ensureLauncherPanel()
            toggleToolsPanel(false)
            toggleScalePanel(false)
            toggleConsolePanel(false)
            refreshLauncherApps(launcherSearchInput.text?.toString().orEmpty())
            applyLauncherBlur(true)
            AppMotion.showLaunchpad(launcherPanel)
            launcherPanel.postOnAnimation {
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                Log.i("AndroiddesktopPerf", "launcherFirstVisibleFrameMs=${"%.2f".format(elapsedMs)} cached=${launchableAppsCache != null}")
            }
        } else if (currentlyVisible) {
            AppMotion.hideLaunchpad(launcherPanel) { applyLauncherBlur(false) }
        } else if (!show) {
            applyLauncherBlur(false)
        }
    }

    private fun applyLauncherBlur(enabled: Boolean) {
        if (!::shellContent.isInitialized) return
        launcherBlurRunnable?.let { shellContent.removeCallbacks(it) }
        launcherBlurRunnable = null
        if (!enabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) shellContent.setRenderEffect(null)
            shellContent.alpha = 1f
            return
        }

        // Make the launchpad visible first; defer the expensive full-workspace blur until after
        // the first visible frame so opening latency is independent from RenderThread blur work.
        shellContent.alpha = 0.96f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val task = Runnable {
                if (::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE) {
                    shellContent.setRenderEffect(
                        RenderEffect.createBlurEffect(
                            dp(18).toFloat(),
                            dp(18).toFloat(),
                            Shader.TileMode.CLAMP
                        )
                    )
                    shellContent.alpha = 1f
                }
            }
            launcherBlurRunnable = task
            shellContent.postDelayed(task, MotionTokens.LaunchpadEnterMs + 48L)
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

                private fun showWirelessDebugGuide(required: Boolean = false, refresh: Boolean = true) {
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
        rootLayer.post {
            if (!isFinishing && !isDestroyed) ensurePairingNotificationPermission()
        }
    }

    private fun toggleWirelessGuide(show: Boolean, refresh: Boolean = true) {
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

    private fun wirelessPairingCompletedBefore(): Boolean =
        onboardingPrefs.getBoolean("wireless_pairing_complete_v1", false)

    private data class CoreRecoveryResult(
        val coreStarted: Boolean,
        val directShellReady: Boolean,
        val channel: String,
        val message: String,
    )

    private fun recoverCorePreferred(): CoreRecoveryResult {
        val token = runCatching { CoreAuthTokenStore(this).ensureToken() }.getOrElse {
            return CoreRecoveryResult(false, false, "NONE", "无法创建本机 core token：${it.javaClass.simpleName}: ${it.message}")
        }

        val shizuku = ShizukuCoreBridge.get(this).bootstrapCore(token, 4_000L)
                if (shizuku.coreStarted) {
            return CoreRecoveryResult(true, false, "SHIZUKU", shizuku.message)
        }
        if (shizuku.permissionRequired) {
            return CoreRecoveryResult(false, false, "SHIZUKU", shizuku.message)
        }

        val adbBridge = AndroidAdbBridge.get(this)
        val shellProbe = runCatching { adbBridge.probeShell(2_500L) }.getOrNull()
        if (shellProbe?.shellReady == true) {
            val bootstrap = adbBridge.bootstrapCore(packageName, token)
            if (bootstrap.coreStarted) {
                return CoreRecoveryResult(true, false, "CORE", "Wireless ADB CORE_READY · ${bootstrap.message}")
            }
            return CoreRecoveryResult(
                false,
                true,
                "ADB",
                "ADB shell uid=2000 已验证，但 persistent CORE 启动失败：${bootstrap.message} · Shizuku=${shizuku.message}",
            )
        }
        if (shellProbe?.transportConnected == true) {
            return CoreRecoveryResult(
                false,
                false,
                "ADB",
                "ADB transport 已连接，但 shell 验证失败：${shellProbe.message} · Shizuku=${shizuku.message}",
            )
        }

        val pairingHistory = if (wirelessPairingCompletedBefore()) "曾完成配对" else "未完成过配对"
        return CoreRecoveryResult(
            false,
            false,
            "NONE",
            "Shizuku=${shizuku.message}；Wireless ADB 当前 transport 未连接（$pairingHistory）。无线调试开关关闭后再开启会重建 adbd transport，历史配对不等于当前连接。",
        )
    }

    private fun detectCoreOnStartup() {
        if (coreCheckInFlight) return
        coreGuideDismissedByUser = false
        coreCheckInFlight = true
        updateCoreStatusUi(null, "正在检测特权 CORE")
        CoreIoDispatcher.execute {
            val initialPing = PrivilegedCoreClient(this).ping(350)
            if (initialPing.success) {
                runOnUiThread {
                    coreCheckInFlight = false
                    markCoreReady("检测到已运行的特权 CORE")
                }
                return@execute
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                    updateCoreStatusUi(null, "CORE 未运行，优先恢复 Shizuku/Sui")
                }
            }

            val recovery = recoverCorePreferred()
            runOnUiThread {
                coreCheckInFlight = false
                when {
                    recovery.coreStarted -> markCoreReady(recovery.message, recovery.channel)
                    recovery.directShellReady -> markAdbShellReady(recovery.message)
                    else -> {
                        onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                        updateCoreStatusUi(false, recovery.message, recovery.channel)
                        updateConsole("${buildNiriIntro()}\n\n${recovery.message}")
                        autoCopyCoreFailure(recovery.message, force = true)
                        if (!coreGuideDismissedByUser) showWirelessDebugGuide(required = true)
                    }
                }
            }
        }
    }

    private fun probeCoreOnly(resetGuideDismissal: Boolean = false) {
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

            val recovery = recoverCorePreferred()
            runOnUiThread {
                coreCheckInFlight = false
                when {
                    recovery.coreStarted -> markCoreReady(recovery.message, recovery.channel)
                    recovery.directShellReady -> markAdbShellReady(recovery.message)
                    else -> {
                        onboardingPrefs.edit().putBoolean("core_setup_complete_v2", false).apply()
                        updateCoreStatusUi(false, recovery.message, recovery.channel)
                        updateConsole("${buildNiriIntro()}\n\n${recovery.message}")
                        autoCopyCoreFailure(recovery.message, force = true)
                        if (!coreGuideDismissedByUser) showWirelessDebugGuide(required = true)
                    }
                }
            }
        }
    }
    private fun markCoreReady(message: String, channel: String = "CORE") {
        onboardingPrefs.edit()
            .putBoolean("core_setup_complete_v2", true)
            .apply()
        updateCoreStatusUi(true, message, channel)
        WirelessPairingNotification.cancel(this)
        updateConsole("${buildNiriIntro()}\n\n$message")
        closeWirelessGuideAfterReady()
    }

    private fun markAdbShellReady(message: String) {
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

    private fun autoCopyCoreFailure(message: String, force: Boolean = false) {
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
                        val shizukuBridge = ShizukuCoreBridge.get(this@MainActivity)
            val shizuku = shizukuBridge.status()
            appendLine("shizukuBinderAlive=${shizuku.binderAlive} shizukuPermissionGranted=${shizuku.permissionGranted} shizukuUid=${shizuku.uid ?: "none"}")
                        appendLine("shizukuCore=${shizukuBridge.diagnosticSummary()}")
            appendLine("windowBackendPref=${customization.windowBackend} multiInstance=${customization.multiInstanceEnabled}")

            appendLine("systemFreeform=${SystemFreeformController.get(this@MainActivity).diagnosticSummary()}")
            appendLine("adbCore=${AndroidAdbBridge.get(this@MainActivity).coreBootstrapDiagnostic()}")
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
            Toast.makeText(this, "Core 错误已自动复制", Toast.LENGTH_SHORT).show()
        }

    }

    private fun looksLikeCoreFailure(message: String): Boolean {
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
    private fun closeWirelessGuideAfterReady() {
        if (wirelessGuideWindowId != null) {
            rootLayer.postDelayed({ if (wirelessGuideWindowId != null) toggleWirelessGuide(false) }, 350L)
        }
    }

    private fun updateCoreStatusUi(ready: Boolean?, detail: String, channel: String = "CORE") {
        if (!::coreStatusChip.isInitialized) return
        coreStatusChip.text = when {
            ready == true && channel == "SHIZUKU" -> "Shz"
            ready == true && channel == "ADB" -> "ADB"
            ready == true -> "✓"
            ready == false && channel == "SHIZUKU" -> "Shz!"
            ready == false && channel == "ADB" -> "ADB!"
            ready == false -> "!"
            else -> "…"
        }

        coreStatusChip.background = Material3Tokens.ripple(
            when {
                ready == true && channel == "SHIZUKU" -> Material3Tokens.PrimaryContainer
                ready == true && channel == "ADB" -> Material3Tokens.PrimaryContainer
                ready == true -> Material3Tokens.TertiaryContainer
                else -> Material3Tokens.SecondaryContainer
            },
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
    private fun appDockButton(
        app: DesktopApp,
        automationGroup: String = "running",
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null
    ): View {
        val dockScale = customization.dockSizePercent / 100f
        val itemSize = dp((layoutMetrics.dockHeightDp * dockScale).toInt().coerceAtLeast(1))
        val iconSizeDp = (layoutMetrics.dockIconDp * dockScale).toInt().coerceAtLeast(16)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Material3Tokens.ripple(Color.argb(18, 255, 255, 255), dp(18))
            setPadding(dp(3), dp(2), dp(3), dp(2))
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
        box.addView(iconView(app, iconSizeDp))
        box.addView(text(app.label, layoutMetrics.dockLabelSp, color = Color.argb(220, 31, 31, 31)).apply {
            maxLines = 1
            gravity = Gravity.CENTER
        })
        box.layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
            if (customization.dockDirection.vertical) bottomMargin = dp(4) else rightMargin = dp(4)
        }
        return box
    }

    private fun dockButton(label: String, iconRes: Int, onClick: () -> Unit): View {
        val dockScale = customization.dockSizePercent / 100f
        val itemSize = dp((layoutMetrics.dockHeightDp * dockScale).toInt().coerceAtLeast(1))
        val iconSizeDp = (layoutMetrics.dockIconDp * dockScale).toInt().coerceAtLeast(16)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Material3Tokens.ripple(Color.argb(18, 255, 255, 255), dp(18))
            setPadding(dp(3), dp(2), dp(3), dp(2))
            contentDescription = automationId(label) ?: label
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }
        box.addView(ImageView(this).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = label
        }, LinearLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp)).apply {
            bottomMargin = dp(4)
        })
        box.addView(text(label, layoutMetrics.dockLabelSp, color = Color.argb(220, 31, 31, 31)).apply {
            maxLines = 1
            gravity = Gravity.CENTER
        })
        box.layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
            if (customization.dockDirection.vertical) bottomMargin = dp(4) else rightMargin = dp(4)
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

    private fun resolveLauncherIconFast(app: DesktopApp): Drawable {
        val key = app.packageName.ifEmpty { "fallback:${app.label}:${app.glyph}" }
        iconCache[key]?.let { return it }
        val fallback = DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
                if (app.packageName.isEmpty() || isFileManagerApp(app) || isSettingsApp(app)) return fallback
        if (launcherIconLoadsInFlight.add(key)) {
            launcherExecutor.execute {
                val resolved = runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull()
                if (resolved != null) iconCache[key] = resolved
                launcherIconLoadsInFlight.remove(key)
                if (resolved != null) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && ::launcherGrid.isInitialized && !launcherIconRefreshPosted) {
                            launcherIconRefreshPosted = true
                            launcherGrid.postOnAnimation {
                                launcherIconRefreshPosted = false
                                launcherGrid.invalidateViews()
                            }
                        }
                    }
                }
            }
        }
        return fallback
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

                        private fun smallButton(label: String, onClick: () -> Unit): MaterialButton = MaterialButton(this).apply {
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


    private fun smallButton(label: String, onClick: () -> Unit, params: LinearLayout.LayoutParams): MaterialButton = smallButton(label, onClick).apply { layoutParams = params }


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
        val returnedFromWirelessDebugSettings = pendingWirelessDebugSettingsReturn
        pendingWirelessDebugSettingsReturn = false
        probeCoreOnly(resetGuideDismissal = returnedFromWirelessDebugSettings)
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
        launcherSearchRunnable?.let { task ->
            if (::launcherSearchInput.isInitialized) launcherSearchInput.removeCallbacks(task)
        }
        launcherBlurRunnable?.let { task ->
            if (::shellContent.isInitialized) shellContent.removeCallbacks(task)
        }
                finderClockView?.removeCallbacks(finderClockTicker)
        launcherExecutor.shutdownNow()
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
