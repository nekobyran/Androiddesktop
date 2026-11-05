package io.github.androiddesktop

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader



import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.net.Uri
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.OfficeFamily
import io.github.androiddesktop.office.OfficeFilePicker
import io.github.androiddesktop.office.SelfOfficeFormats
import io.github.androiddesktop.office.SelfOfficeWindowPanel
import io.github.androiddesktop.files.FileApplicationRouter
import io.github.androiddesktop.files.BuiltinFileApplication
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.BuiltinMediaPanel
import io.github.androiddesktop.media.BuiltinMediaPanels
import io.github.androiddesktop.media.MediaStartPanel
import io.github.androiddesktop.media.NativeTextEditorPanel

import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager

import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter

import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView

import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.EditText
import android.widget.ListView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.CompositePageTransformer
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2

import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.google.android.material.slider.Slider
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView as BlurView


import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserTabTransfer
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.TabbedFileManagerPanel
import io.github.androiddesktop.files.DesktopFileDrag
import io.github.androiddesktop.files.FileTabTransfer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt




/** 桌面图标「首次自动铺排」是否已执行，写在 androiddesktop.onboarding 里。 */
private const val KEY_DESKTOP_SEEDED = "desktop_items_seeded_v1"

class MainActivity : AppCompatActivity(), DesktopMaterialDialogHost, DesktopOnboardingHost {
        private lateinit var rootLayer: FrameLayout
    private val desktopSafeInsets = Rect()
    private lateinit var desktopBlurTarget: BlurTarget
    /** 只包住壁纸的模糊目标。拖动图标时模糊它，图标层不在其中，因此被拖动的那一枚仍然清晰。 */
    private lateinit var wallpaperBlurTarget: BlurTarget

        private lateinit var shellContent: LinearLayout
    private val desktopLayerVerticalMarginDp = 3
        private lateinit var desktopLayer: FrameLayout

        private lateinit var desktopItemLayer: FrameLayout
    private lateinit var desktopItemHost: DesktopItemHost
    private var desktopSelectionController: DesktopSelectionController? = null
    private val desktopFileDropController by lazy { DesktopFileDropController(this) }
    private var displayOutputStatus = "桌面输出已停止"
    private val displayOutputControllerDelegate = lazy {
        DisplayOutputController(this) { status ->
            displayOutputStatus = status
            if (::rootLayer.isInitialized) DesktopFeedback.show(rootLayer, status)
        }
    }
    private val displayOutputController by displayOutputControllerDelegate
    private lateinit var desktopWidgetLayer: FrameLayout
    private lateinit var desktopWidgetHost: DesktopWidgetHost
    private var desktopAppWidgetController: DesktopAppWidgetController? = null
    private lateinit var windowLayer: FrameLayout
    private lateinit var console: TextView
    private lateinit var consolePanel: View
    private lateinit var launcherPanel: View
    private lateinit var launcherContentHost: FrameLayout
    private lateinit var launcherPager: ViewPager2
    private lateinit var launcherPagedAdapter: LauncherPagedGridAdapter
    private lateinit var launcherList: GridView
    private lateinit var launcherAlphabetNav: LinearLayout
    private lateinit var launcherAlphabetScroll: ScrollView
    private lateinit var launcherListAdapter: LauncherListAdapter
    private lateinit var launcherSearchInput: EditText
    private lateinit var launcherCountView: TextView
    private lateinit var launcherPageIndicator: TextView
    private lateinit var wallpaperHost: FrameLayout
        private lateinit var wallpaperController: DesktopWallpaperController
    private lateinit var pinnedDockAppsRow: LinearLayout
    private lateinit var dockAppsRow: LinearLayout
        private lateinit var dockGlass: FrameLayout
        private lateinit var dockContentBar: LinearLayout
    private lateinit var dockPinnedDivider: View

    private lateinit var dockRunningDivider: View
    private lateinit var dockViewport: View
    private lateinit var dockMinimizedRow: LinearLayout
    private var dockLauncherIcon: ImageView? = null
    private var dockLauncherIconSelfColored = false
        private lateinit var dockHolder: View

        private var finderBar: View? = null
    private var desktopSystemUi: DesktopSystemUiController? = null
    private var voyageWorkbench: VoyageWorkbenchView? = null
        private var bottomBar: View? = null

    /**
     * 启动台全屏时，顶栏是 desktopBlurTarget 的兄弟视图（不是它的子视图），因此不会被该
     * BlurTarget 的 RenderEffect 影响。这里对这些“桌面 chrome”单独施加同样的模糊与透明度，
     * 让顶栏和底部 Dock 与启动台背板一起虚化，而不是浮在模糊背景之上保持锐利。
     * 注意：不能把顶栏移入 desktopBlurTarget —— 它会成为自己模糊目标的一部分，导致递归/自模糊。
     */
    private val launcherBlurChromeViews = mutableListOf<View>()
    private var launcherChromeBlurAnimator: ValueAnimator? = null
    private var chromeSuppressed = false
    private var launcherChromeSuppressed = false
    private var bottomBarAppsRow: LinearLayout? = null
    private var startMenuPanel: View? = null
    private var finderClockView: TextView? = null
    /** 首次启动引导：选择默认模式 + 介绍基本组件，只出现一次。 */
    private val onboardingOverlay by lazy { DesktopOnboardingOverlay(this) }
    private val runningDockViews = linkedMapOf<String, View>()
    private val pinnedDockViews = linkedMapOf<String, View>()
    private val previewDockViews = linkedMapOf<Int, View>()
    private val dockMinimizedThumbs = HashMap<Int, ImageView>()
    private val DOCK_LIVE_REFRESH_MS = 700L
    private var dockShiftSlowMinimize = false
    private var dockIdleHideToken = 0
        private data class DockMagnificationItem(
        val container: View,
        val icon: View,
        val glow: View,
        var windowId: Int,
        var label: String,
    )

    private val dockMagnificationItems = mutableListOf<DockMagnificationItem>()
    private var dockHoverGeneration = 0
    private var dockPreviewPopup: FrameLayout? = null
    private var dockPreviewThumb: ImageView? = null
    private var dockPreviewTitle: TextView? = null
    private var dockPreviewWindowId = -1
    private var dockPreviewGeneration = 0
    private var dockPreviewDismissing = false

    private lateinit var toolsPanel: View
        private lateinit var scalePanel: View
    private lateinit var scaleValueView: TextView
    private var wirelessGuidePanel: WirelessDebugGuidePanel? = null
    private var wirelessGuideWindowId: Int? = null
    private var pairingPermissionDialog: DesktopMaterialDialogHandle? = null
    private var pendingPairingEndpoint: AndroidAdbBridge.PairingEndpoint? = null

        private lateinit var homeStatusChip: TextView
    private var topBarCoreStatusLabel = "…"
    private var topBarCoreStatusDescription = "CORE · 正在检测 shell core"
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
                    wirelessGuidePanel?.setRequiredSetup(true)
                    wirelessGuidePanel?.refreshStatus()
                }
            }
        }
    }
    private val shizukuCoreAvailabilityListener = ShizukuCoreBridge.AvailabilityListener { reason ->
        runOnUiThread {
            if (reason == "core-start-failed") {
                val bridge = ShizukuCoreBridge.get(this)
                if (!::rootLayer.isInitialized || isFinishing || isDestroyed || !bridge.coreStartFailed()) return@runOnUiThread
                val detail = "Shizuku CORE 启动失败 · ${bridge.diagnosticSummary()}"
                updateCoreStatusUi(false, detail, "SHIZUKU")
                updateConsole("${buildNiriIntro()}\n\n$detail")
                embeddedSessions.values.toList().forEach { it.onCoreStartupFailed(detail) }
            } else scheduleShizukuCoreRecovery(reason)
        }
    }
    private var shizukuAvailabilityListenerRegistered = false
    private var shizukuRecoveryRunnable: Runnable? = null
    private var layoutMetricsCache: AdaptiveDesktopMetrics? = null
    private val appliedUiMetrics = android.util.DisplayMetrics()
    private var appliedUiFontScale = 1f
    private var appliedShellConfiguration: Configuration? = null
    private var workspaceStarted = false
    private var pendingOnboardingDisplayMode: DesktopDisplayMode? = null
    private val layoutMetrics: AdaptiveDesktopMetrics
        get() = layoutMetricsCache ?: AdaptiveDesktopMetrics.from(this).also { layoutMetricsCache = it }

    private val onboardingPrefs by lazy { getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE) }
        private val dockPrefs by lazy { getSharedPreferences("androiddesktop.dock", Context.MODE_PRIVATE) }
        private val customizationStore by lazy { DesktopCustomizationStore(this) }
    private val desktopItemStore by lazy { DesktopItemStore(this) }
    private val shortcutStore by lazy { DesktopShortcutStore(this) }
    private var shortcuts: Map<DesktopShortcutAction, DesktopShortcut> = emptyMap()
        private var customization = DesktopCustomization.Default
    private var wallpaperThemeRecreatePosted = false
    private val pinnedDockIdentities: LinkedHashSet<String> by lazy {
        if (!dockPrefs.contains("pinned_identities_v2")) {
            val migrated = dockPrefs.getString("pinned_packages_v1", "").orEmpty().lineSequence()
                .filter { it.isNotBlank() }.map { DesktopCoreNative.desktopAppIdentity(it.trim(), android.os.Process.myUid() / 100_000) }
                .toList()
            check(dockPrefs.edit().putString("pinned_identities_v2", migrated.joinToString("\n"))
                .remove("pinned_packages_v1").commit())
        }
        LinkedHashSet(dockPrefs.getString("pinned_identities_v2", "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList())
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
    private val closingWindowIds = linkedSetOf<Int>()
    private var pendingWorkspaceLayout: Runnable? = null
    private var pendingWorkspaceOpeningWindowId: Int? = null
        private val fullscreenRestoreBounds = linkedMapOf<Int, Rect>()
    private val desktopDialogDismissCallbacks = linkedMapOf<Int, () -> Unit>()
                private val embeddedSessions = linkedMapOf<Int, EmbeddedAppSurfaceView>()

        private val fileManagerPanels = linkedMapOf<Int, TabbedFileManagerPanel>()
    private val pendingFileTabs = linkedMapOf<Int, FileTabTransfer>()
    private val settingsPanels = linkedMapOf<Int, DesktopSettingsPanel>()
    private val browserPanels = linkedMapOf<Int, AndroidDesktopBrowserPanel>()
    private val officePanels = linkedMapOf<Int, SelfOfficeWindowPanel>()
    private val mediaPanels = linkedMapOf<Int, BuiltinMediaPanel>()
    private val pendingMediaSources = linkedMapOf<Int, Pair<Uri, String>>()
    private val pendingOfficeSources = linkedMapOf<Int, OfficeSource>()
    private val pendingOfficeCreates = linkedMapOf<Int, String>()
    private val officeSourceKeys = linkedMapOf<Int, String>()
    private val officeFilePicker by lazy { OfficeFilePicker(this, this, fileManagerController) }
    private val pendingBrowserTabs = linkedMapOf<Int, BrowserTabTransfer>()
    private val fileManagerControllerDelegate = lazy { AndroidFileManagerController(this) }
    private val fileManagerController by fileManagerControllerDelegate
    private val fileApplicationRouterDelegate = lazy {
        FileApplicationRouter(this, this) { application, uri, title ->
            if (application == BuiltinFileApplication.Office || application == BuiltinFileApplication.Spreadsheet) openOfficeDocument(uri, title)
            else openBuiltinMedia(BuiltinMediaKind.valueOf(application.name), uri, title)
        }
    }
    private val fileApplicationRouter by fileApplicationRouterDelegate
        private val internalFileManagerPackage = "io.github.androiddesktop.internal.files"
                private val internalSettingsPackage = "io.github.androiddesktop.internal.settings"
    private val internalBrowserPackage = "io.github.androiddesktop.internal.browser"
    private val internalOfficePackage = "io.github.androiddesktop.internal.office"
    private val internalSpreadsheetPackage = "io.github.androiddesktop.internal.spreadsheet"
    private val internalWirelessPackage = "io.github.androiddesktop.internal.wireless"
    private val internalDialogPackagePrefix = "io.github.androiddesktop.internal.dialog"
    /** Shared prefix for every hosted panel, including the media editors built as `internal.media.*`. */
    private val internalToolPackagePrefix = "io.github.androiddesktop.internal."
    private val launcherRepository by lazy { LauncherAppRepository(this) }
    private val appCloneController by lazy { AppCloneController(applicationContext, launcherRepository) }
    private var cloneCatalogLoaded = false
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private var launcherRecords: Map<String, LauncherAppRepository.Record> = emptyMap()
    private var launcherPackageReceiverRegistered = false
    private var pendingLauncherIconPackage: String? = null

    private val homeRoleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        refreshHomeRoleStatus()
        fileManagerPanels.values.toList().forEach { it.onHostResume() }
        updateConsole(
            HomeRoleController.userGuide(this) +
                "\nroleRequestResult=${if (result.resultCode == RESULT_OK) "granted" else "not-granted"}"
        )
    }

    private val wallpaperPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val selectedWallpaperUris = uris.map(Uri::toString).distinct()
            val activeWallpaper = customization.wallpaperActiveUri.takeIf { it in selectedWallpaperUris }
                ?: selectedWallpaperUris.first()
            val updated = customization.copy(
                wallpaperMode = DesktopWallpaperMode.Local,
                wallpaperUris = selectedWallpaperUris,
                wallpaperActiveUri = activeWallpaper,
                wallpaperRotationUris = selectedWallpaperUris,
                wallpaperDayUris = customization.wallpaperDayUris.filter { it in selectedWallpaperUris },
                wallpaperNightUris = customization.wallpaperNightUris.filter { it in selectedWallpaperUris },
            )
            customizationStore.save(updated)
            applyDesktopCustomization(updated)
            settingsPanels.values.toList().forEach { it.refreshFromStore() }
        }
    }

    private val launcherIconPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetPackage = pendingLauncherIconPackage
        pendingLauncherIconPackage = null
        if (uri != null && !targetPackage.isNullOrBlank()) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            launcherRepository.setIconOverride(targetPackage, uri)
            iconCache.remove(targetPackage)
            if (::launcherPagedAdapter.isInitialized) launcherPagedAdapter.notifyDataSetChanged()
            if (::launcherListAdapter.isInitialized) launcherListAdapter.notifyDataSetChanged()
            refreshPinnedDockApps()
            refreshDockLayout()
        }
    }
    private val launcherPackageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val packageName = intent?.data?.schemeSpecificPart?.trim().orEmpty()
            if (packageName.isBlank()) return
            handleLauncherPackageEvent(intent?.action.orEmpty(), packageName)
        }
    }
    private val launcherExecutor = Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    ) { runnable ->
        Thread(runnable, "AndroiddesktopLauncher").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val launcherIconLoadsInFlight = ConcurrentHashMap.newKeySet<String>()
    private val launcherStartup = Runnable {
        detectCoreOnStartup()
        loadLauncherAppsAsync()
    }

    private var launchableAppsCache: List<DesktopApp>? = null
    private var launcherAppsLoading = false
    private var launcherQuery = ""
    private var launcherDataGeneration = 0
    private var launcherRenderedGeneration = -1
    private var launcherRenderedQuery = ""
        private var launcherSearchRunnable: Runnable? = null
        private var launcherIconRefreshPosted = false
        private var launcherBlurAnimator: ValueAnimator? = null
    private var androidLaunchTransitionOverlay: View? = null

        private var lastCopiedCoreFailure = ""
    private var lastCopiedCoreFailureAtMs = 0L





    private lateinit var platformContext: Context
    private val displayModeTransition by lazy { DesktopModeTransition(window, rootLayer) }

    override fun attachBaseContext(newBase: Context) {
        platformContext = newBase
        val wrapped = GlobalUiScale.wrap(newBase)
        Log.i(
            "AndroiddesktopScale",
            "attach baseDpi=${newBase.resources.configuration.densityDpi} wrapped=${GlobalUiScale.summary(wrapped)}"
        )
        super.attachBaseContext(wrapped)
    }


        private fun applyMaterialDynamicColors(value: DesktopCustomization) {
        when (value.colorSource) {
            DesktopColorSource.System -> DynamicColors.applyToActivityIfAvailable(this)
            DesktopColorSource.Wallpaper -> DynamicColors.applyToActivityIfAvailable(
                this,
                DynamicColorsOptions.Builder()
                    .setContentBasedSource(value.wallpaperColorSeedArgb)
                    .build(),
            )
            DesktopColorSource.Custom -> DynamicColors.applyToActivityIfAvailable(
                this,
                DynamicColorsOptions.Builder()
                    .setContentBasedSource(value.customColorSeedArgb)
                    .build(),
            )
        }
    }

        override fun onCreate(savedInstanceState: Bundle?) {
        applyDebugWindowRouteOverride(preserveExistingIfAbsent = true)
        customization = customizationStore.load()
        shortcuts = shortcutStore.load()
        AppCompatDelegate.setDefaultNightMode(
            when (customization.themeMode) {
                DesktopThemeMode.System -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                DesktopThemeMode.Light -> AppCompatDelegate.MODE_NIGHT_NO
                DesktopThemeMode.Dark -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
                super.onCreate(savedInstanceState)
        applyMaterialDynamicColors(customization)
        Material3Tokens.bind(this)

                WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
                applyRuntimeCustomization(customization)
        if (VrRuntimeDetector.shouldUseVr(this)) {
            startActivity(Intent(this, VrDesktopActivity::class.java))
            finish()
            return
        }
                corePlanner = ContainerCorePlanner(packageName, GlobalUiScale.effectiveDensityDpi(this))

                niriManager = NiriStyleWindowManager(dp(18))

                registerCoreStateReceiver()
        registerLauncherPackageReceiver()
        customization = customizationStore.load()
        setContentView(buildDesktopShell())
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (dismissTopmostDesktopOverlay()) return
                isEnabled = false
                try {
                    this@MainActivity.onBackPressedDispatcher.onBackPressed()
                } finally {
                    isEnabled = true
                }
            }
        })
        registerShizukuCoreAvailabilityListener()
        applyDebugDockHoverOverride()
        updateConsole(buildNiriIntro())
        updateCoreStatusUi(
            if (desktopWindowModeActive()) null else true,
            if (desktopWindowModeActive()) "正在检测 shell core" else getString(R.string.android_desktop_core_not_required),
            if (desktopWindowModeActive()) "CORE" else "ANDROID",
        )
        val debugRouteTarget = debugWindowRouteTarget()
        debugRouteTarget?.let { targetPackage ->
            desktopLayer.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    resolveAppIdentity(DesktopCoreNative.desktopAppIdentity(targetPackage, android.os.Process.myUid() / 100_000))?.let { app ->
                        openAppFromChrome(app)
                        scheduleDebugWindowResizeOverride()
                    } ?: updateConsole("debug route target not launchable: $targetPackage")
                }
            }, 650L)
        }
        desktopLayer.post(launcherStartup)
        desktopLayer.postDelayed({
            if (!isFinishing && !isDestroyed) ensureLauncherPanel()
        }, 180L)
        // 首次启动：等外壳（含 desktopBlurTarget 与底栏启动台入口）布局完成后再做容器形变入场。
        desktopLayer.postDelayed({
            if (!isFinishing && !isDestroyed) maybeShowOnboarding()
        }, 620L)


    }

    override fun onStart() {
        super.onStart()
        workspaceStarted = true
        syncCoreWorkspaceVisibility()
        desktopAppWidgetController?.onStart()
    }

    override fun onStop() {
        workspaceStarted = false
        syncCoreWorkspaceVisibility()
        embeddedSessions.values.forEach { it.setForeground(false, immediate = true) }
        browserPanels.values.forEach { it.setForeground(false) }
        officePanels.values.forEach { it.setForeground(false) }
        mediaPanels.values.forEach { it.setForeground(false) }
        desktopAppWidgetController?.onStop()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyDebugWindowRouteOverride()
        applyDebugDockHoverOverride()
        applyDebugDockPreviewOverride()
        val targetPackage = debugWindowRouteTarget() ?: return
        customization = customizationStore.load()
        if (!::rootLayer.isInitialized) return
        rootLayer.post {
            if (!isFinishing && !isDestroyed) {
                resolveAppIdentity(DesktopCoreNative.desktopAppIdentity(targetPackage, android.os.Process.myUid() / 100_000))?.let { app ->
                    openAppFromChrome(app)
                    scheduleDebugWindowResizeOverride()
                } ?: updateConsole("debug route target not launchable: $targetPackage")
            }
        }
    }
    private fun applyDebugDockHoverOverride() {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val raw = intent?.getStringExtra("androiddesktop_debug_dock_hover_cell").orEmpty().trim()
        if (raw.isEmpty() || !::rootLayer.isInitialized) return
        val pointerCell = raw.toFloatOrNull() ?: error("Invalid debug Dock hover cell: $raw")
        rootLayer.postDelayed({
            if (isFinishing || isDestroyed || !::dockContentBar.isInitialized) return@postDelayed
            if (pointerCell < 0f) {
                resetDockMagnification()
            } else {
                val items = currentDockMagnificationItems()
                if (items.isNotEmpty()) applyDockMagnification(items, pointerCell, animate = false)
            }
        }, 900L)
    }
    /**
     * 调试入口：无鼠标的真机上无法派发 ACTION_HOVER_*，设备验证靠这个 extra 直接驱动
     * Dock 窗口预览弹窗（与 [showDockWindowPreview] 完全同一条路径，含向上弹出动画）。
     * 传负数则收起预览。
     */
    private fun applyDebugDockPreviewOverride() {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val raw = intent?.getStringExtra("androiddesktop_debug_dock_preview_cell").orEmpty().trim()
        if (raw.isEmpty() || !::rootLayer.isInitialized) return
        val pointerCell = raw.toFloatOrNull() ?: error("Invalid debug Dock preview cell: $raw")
        rootLayer.postDelayed({
            if (isFinishing || isDestroyed || !::dockContentBar.isInitialized) return@postDelayed
            if (pointerCell < 0f) {
                hideDockWindowPreview()
            } else {
                val items = currentDockMagnificationItems()
                val hovered = items.getOrNull(floor(pointerCell).toInt().coerceIn(0, items.lastIndex))
                if (hovered != null && hovered.windowId >= 0) {
                    applyDockMagnification(items, pointerCell, animate = false)
                    showDockWindowPreview(hovered)
                }
            }
        }, 900L)
    }

    private fun applyDebugWindowRouteOverride(preserveExistingIfAbsent: Boolean = false) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            DebugWindowRouteOverride.clear()
            return
        }
        val hasRouteExtra = intent?.hasExtra("androiddesktop_debug_window_route") == true
        val hasTargetExtra = intent?.hasExtra("androiddesktop_debug_window_target") == true
        if (!hasRouteExtra && !hasTargetExtra) {
            if (!preserveExistingIfAbsent) DebugWindowRouteOverride.clear()
            return
        }
        val routeRaw = intent?.getStringExtra("androiddesktop_debug_window_route").orEmpty().trim()
        val targetRaw = intent?.getStringExtra("androiddesktop_debug_window_target").orEmpty().trim()
        val route = if (routeRaw.isEmpty()) {
            null
        } else {
            DesktopWindowRoute.entries.firstOrNull { it.name.equals(routeRaw, ignoreCase = true) }
                ?: error("Invalid debug window route: $routeRaw")
        }
        val target = targetRaw.takeIf(String::isNotEmpty)?.also { value ->
            require(DesktopCoreNative.adbValidPackage(value)) {
                "Invalid debug window target: $value"
            }
        }
        DebugWindowRouteOverride.route = route
        DebugWindowRouteOverride.targetPackage = target
        if (route != null || target != null) {
            Log.i("AndroiddesktopRoute", "debug override route=${route ?: "none"} target=${target ?: "none"}")
        }
    }

    private fun scheduleDebugWindowResizeOverride() {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val requestedWidth = intent?.getIntExtra("androiddesktop_debug_window_width_px", 0) ?: 0
        val requestedHeight = intent?.getIntExtra("androiddesktop_debug_window_height_px", 0) ?: 0
        if (requestedWidth <= 0 || requestedHeight <= 0) return
        rootLayer.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val id = columnViews.keys.maxOrNull() ?: return@postDelayed
            val frame = columnViews[id] as? BorderlessDesktopWindow ?: return@postDelayed
            val current = frame.currentBounds()
            val parentWidth = windowLayer.width.coerceAtLeast(requestedWidth)
            val parentHeight = windowLayer.height.coerceAtLeast(requestedHeight)
            val left = (current.centerX() - requestedWidth / 2).coerceIn(0, (parentWidth - requestedWidth).coerceAtLeast(0))
            val top = (current.centerY() - requestedHeight / 2).coerceIn(0, (parentHeight - requestedHeight).coerceAtLeast(0))
            frame.applyWindowBounds(Rect(left, top, left + requestedWidth, top + requestedHeight))
            Log.i("AndroiddesktopRoute", "debug resize windowId=$id bounds=${frame.currentBounds()}")
        }, 1_200L)
    }

    private fun debugWindowRouteTarget(): String? = DebugWindowRouteOverride.targetPackage
    private fun effectiveWindowRoute(): DesktopWindowRoute = DebugWindowRouteOverride.route ?: customization.windowRoute
                private fun buildDesktopShell(): View {
                val root = FrameLayout(this).apply {
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val safe = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                if (
                    desktopSafeInsets.left != safe.left ||
                    desktopSafeInsets.top != safe.top ||
                    desktopSafeInsets.right != safe.right ||
                    desktopSafeInsets.bottom != safe.bottom
                ) {
                    desktopSafeInsets.set(safe.left, safe.top, safe.right, safe.bottom)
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
        desktopBlurTarget.addView(
            wallpaperBlurTarget,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        // 壁纸只能有一份：DesktopWallpaperController 自己就会把 default_wallpaper 画进 wallpaperHost。
        // 这里以前还额外挂了一张 default_wallpaper 的 ImageView，等于同一张壁纸叠了两层，
        // 换成自定义壁纸时下面那张内置壁纸会透出来。
        wallpaperHost = FrameLayout(this)
        wallpaperBlurTarget.addView(
            wallpaperHost,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        wallpaperController = DesktopWallpaperController(this, wallpaperHost, ::onWallpaperMonetSeedChanged)
        wallpaperController.apply(customization)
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
        customization = customizationStore.load()
        // 纯色模式必须在解析任何图标之前生效，否则首帧还是彩色图标。
        MonochromeIconTint.setEnabled(customization.monochromeIcons)

        desktopLayer = FrameLayout(this).apply {
            // The desktop is the wallpaper/workspace itself, not a giant card.
            // Window surfaces provide their own hierarchy and elevation.
            clipToPadding = false
            setPadding(0, 0, 0, 0)
        }
                main.addView(desktopLayer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(desktopLayerVerticalMarginDp)
            bottomMargin = dp(desktopLayerVerticalMarginDp)
        })
                                desktopItemLayer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                if (::desktopItemHost.isInitialized) {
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
            availableApps = { launchableAppsCache ?: listOf(settingsApp(), fileManagerApp()) },
            // The host passes the joined identity straight through, so a desktop entry keeps the
            // exact package@userId it was created for instead of collapsing to the current user.
            resolveApp = ::resolveAppIdentity,
            resolveIcon = ::resolveLauncherIconFast,
            launchApp = { app, anchor -> openAppFromChrome(app, anchor) },
            launchFile = { path, _, choose ->
                fileManagerController.resolveDesktopReference(path) { result ->
                    result.onSuccess { openFileDocument(it, it.name, choose) }
                        .onFailure { showDesktopFileError(it) }
                }
            },
            dialogHost = this,
            gridColumns = { customization.desktopColumns },
            gridRows = { customization.desktopRows },
        ).also {
            // 移动模式与桌面模式的桌面分开存储：先切到当前模式对应的那档，再渲染。
            it.switchProfile(desktopItemProfile(customization.displayMode))
            it.refresh()
        }
        installDesktopFileDrop()

                        desktopWidgetLayer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        desktopLayer.addView(
            desktopWidgetLayer,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        desktopWidgetHost = DesktopWidgetHost(this, desktopWidgetLayer).also { it.restore() }
        desktopAppWidgetController = DesktopAppWidgetController(this, desktopWidgetLayer, this).also { it.restore() }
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

    private fun installDesktopFileDrop() {
        val desktopOrigin = IntArray(2)
        val dragOrigin = IntArray(2)
        val coveredBounds = Rect()
        var revealedSource: View? = null
        // A top-level drag target keeps editable fields in a covering file window from taking the
        // native drag before it reaches the desktop. It has no touch or accessibility actions.
        val dragTarget = View(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        rootLayer.addView(dragTarget, FrameLayout.LayoutParams(-1, -1))
        dragTarget.setOnDragListener { target, event ->
            val source = event.localState as? DesktopFileDrag ?: return@setOnDragListener false
            when (event.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> {
                    if (event.clipDescription?.hasMimeType(DesktopFileDrag.MIME_TYPE) != true) return@setOnDragListener false
                    val frame = source.sourceWindowId?.let(columnViews::get)
                    if (frame != null && frame.width >= target.width * 0.8f && frame.height >= target.height * 0.75f) {
                        revealedSource = frame
                        frame.animate().alpha(0.08f).setDuration(AppMotion.duration(this, 120))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    target.post { target.bringToFront() }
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
                    val targetWindow = columnViews.entries.filter { (_, frame) ->
                        frame !== revealedSource && frame.isShown &&
                            frame.getGlobalVisibleRect(coveredBounds) && coveredBounds.contains(screenX, screenY)
                    }.maxWithOrNull(compareBy({ it.value.z }, { windowLayer.indexOfChild(it.value) }))
                    if (targetWindow != null) {
                        val id = targetWindow.key
                        val app = windowApps[id]
                        val displayId = embeddedSessions[id]?.currentState?.displayId
                        val filePanel = fileManagerPanels[id]
                        if (filePanel != null) {
                            filePanel.receiveDroppedFile(source.path)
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
                    val profile = desktopItemStore.profile
                    fileManagerController.resolveDesktopReference(source.path) { result ->
                        result.onSuccess { file ->
                            if (desktopItemStore.profile != profile) {
                                showDesktopFileError(IllegalStateException("桌面模式已切换，请重新拖放文件"))
                            } else {
                                desktopItemHost.acceptFileDrop(file.absolutePath, source.title, x, y)
                            }
                        }.onFailure { showDesktopFileError(it) }
                    }
                    true
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> {
                    Log.i("AndroiddesktopDesktopFiles", "dragEnd accepted=${event.result}")
                    revealedSource?.let { frame ->
                        frame.animate().alpha(1f).setDuration(AppMotion.duration(this, 160))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    revealedSource = null
                    true
                }
                else -> true
            }
        }
    }

    private fun showDesktopFileError(error: Throwable) {
        showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "桌面文件引用不可用",
            message = error.message ?: "文件已移动或不可访问",
            negativeAction = DesktopMaterialDialogAction("close", "关闭"),
            preferredWidthDp = 440,
            preferredHeightDp = 250,
        ))
    }

    private fun applyDesktopSafeInsets() {
        if (::rootLayer.isInitialized) rootLayer.setPadding(0, 0, 0, 0)

        if (::shellContent.isInitialized) {
            shellContent.setPadding(
                dp(layoutMetrics.outerHorizontalDp) + desktopSafeInsets.left,
                dp(layoutMetrics.outerVerticalDp) + desktopSafeInsets.top,
                dp(layoutMetrics.outerHorizontalDp) + desktopSafeInsets.right,
                dp(layoutMetrics.outerVerticalDp) + desktopSafeInsets.bottom,
            )
        }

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
        applyWindowWorkspaceTopBarInset()

        if (::dockHolder.isInitialized) {
            dockHolder.setPadding(
                desktopSafeInsets.left,
                desktopSafeInsets.top,
                desktopSafeInsets.right,
                desktopSafeInsets.bottom,
            )
        }
        bottomBar?.setPadding(
            desktopSafeInsets.left,
            desktopSafeInsets.top,
            desktopSafeInsets.right,
            desktopSafeInsets.bottom,
        )
        startMenuPanel?.layoutParams = startMenuLayoutParams()

        if (::launcherPanel.isInitialized) {
            launcherPanelPadding(launcherPanel)
            launcherPanel.layoutParams = launcherPanelLayoutParams()
        }

        if (::toolsPanel.isInitialized) {
            (toolsPanel.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.rightMargin = dp(if (layoutMetrics.compactPhone) 8 else 18) + desktopSafeInsets.right
                params.bottomMargin = dp(if (layoutMetrics.compactPhone) 52 else 64) + desktopSafeInsets.bottom
                toolsPanel.layoutParams = params
            }
        }
        if (::scalePanel.isInitialized) {
            (scalePanel.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.rightMargin = dp(if (layoutMetrics.compactPhone) 8 else 18) + desktopSafeInsets.right
                params.bottomMargin = dp(if (layoutMetrics.compactPhone) 52 else 64) + desktopSafeInsets.bottom
                scalePanel.layoutParams = params
            }
        }
        applyDesktopItemChromeInsets()
    }

    /**
     * 桌面图标网格避让顶部系统栏和底部 Dock。
     * desktopItemLayer 之前是零内边距，实测第一行图标被顶栏压住约 100px、最后一行被 Dock 压住，
     * 而 applyWindowWorkspaceTopBarInset() 只让位给 windowLayer，网格没份。
     * 这里按两者的实际屏幕位置算出内边距，网格度量会自动按可用高度重新分格。
     */
    private fun applyDesktopItemChromeInsets() {
        fun applyToLayer(layer: FrameLayout, label: String, onChanged: () -> Unit) {
            layer.post {
                if (layer.height == 0) return@post
                val layerLoc = IntArray(2).also { layer.getLocationOnScreen(it) }
                val layerTop = layerLoc[1]
                val layerBottom = layerTop + layer.height
                val bar = finderBar
                val barBottom = if (bar != null && bar.parent != null && bar.isShown) {
                    IntArray(2).also { bar.getLocationOnScreen(it) }[1] + bar.height
                } else {
                    layerTop
                }
                val dockTop = if (::dockContentBar.isInitialized && dockContentBar.parent != null && dockContentBar.isShown) {
                    IntArray(2).also { dockContentBar.getLocationOnScreen(it) }[1]
                } else {
                    layerBottom
                }
                val top = (barBottom - layerTop).coerceAtLeast(0)
                val bottom = (layerBottom - dockTop).coerceAtLeast(0)
                if (layer.paddingTop == top && layer.paddingBottom == bottom) return@post
                layer.setPadding(0, top, 0, bottom)
                onChanged()
                Log.i("AndroiddesktopChromeInsets", "$label top=$top bottom=$bottom")
            }
        }
        if (::desktopItemLayer.isInitialized) {
            applyToLayer(desktopItemLayer, "item") {
                if (::desktopItemHost.isInitialized) desktopItemHost.onChromeInsetsChanged()
            }
        }
        if (::desktopWidgetLayer.isInitialized) {
            applyToLayer(desktopWidgetLayer, "appWidget") {
                if (::desktopWidgetHost.isInitialized) desktopWidgetHost.onHostBoundsChanged()
                desktopAppWidgetController?.onHostBoundsChanged()
            }
        }
    }

    // 启动台内边距（含安全区）：全屏展示时顶部收紧到 6dp（搜索栏顶部约 1.7% 屏高，参考实测 1.76%）。
    // 构建与安全区刷新必须走同一份计算，否则安全区刷新会把顶部内边距覆盖回 30dp。
    private fun launcherPanelPadding(panel: View) {
        val fullscreen = customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen
        val horizontal = dp(if (layoutMetrics.compactPhone) 28 else 54)
        val top = dp(if (fullscreen) 6 else if (layoutMetrics.compactPhone) 18 else 30)
        val bottom = dp(if (layoutMetrics.compactPhone) 18 else 30)
        panel.setPadding(
            horizontal + desktopSafeInsets.left,
            top + desktopSafeInsets.top,
            horizontal + desktopSafeInsets.right,
            bottom + desktopSafeInsets.bottom,
        )
    }

    private fun rebuildDesktopChrome() {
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
                                                                                dp(maxOf(customization.finderHeightDp, 56)),
                    Gravity.TOP,
                ),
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
        refreshLauncherBlurChromeViews()
        refreshDockApps()
        applyDesktopSafeInsets()
        if (::launcherPanel.isInitialized && launcherPanel.parent === rootLayer && launcherPanel.visibility == View.VISIBLE) {
            launcherPanel.bringToFront()
            if (launcherChromeSuppressed) setDesktopChromeSuppressed(true)
            Log.i("AndroiddesktopLauncher", "zOrderAfterChrome index=${rootLayer.indexOfChild(launcherPanel)} childCount=${rootLayer.childCount}")
        }
    }

    /**
     * 重新登记参与“启动台全屏模糊”的桌面 chrome 视图（顶栏 + 底部 Dock）。
     * chrome 重建后必须重跑，否则会持有已从视图树移除的旧实例。
     */
    private fun refreshLauncherBlurChromeViews() {
        launcherBlurChromeViews.clear()
        finderBar?.let { launcherBlurChromeViews += it }
        dockHolder.takeIf { it.parent != null }?.let { launcherBlurChromeViews += it }
    }

    /**
     * `RenderEffect.createBlurEffect` returns a null native handle (surfacing as
     * "nativePtr is null") when either radius is 0, so a zero radius must clear the
     * effect instead of building one. Animated blur ramps start at fraction 0.
     */
    private fun applyLauncherChromeBlur(radius: Float?, alpha: Float) {
        launcherBlurChromeViews.forEach { view ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val effective = radius?.takeIf { it > 0f }
                view.setRenderEffect(
                    effective?.let { RenderEffect.createBlurEffect(it, it, Shader.TileMode.CLAMP) }
                )
            }
            view.alpha = alpha
        }
    }


    private fun restoreTransientSurfaceImmediately(view: View?, visible: Boolean) {
        view ?: return
        view.visibility = if (visible) View.VISIBLE else View.GONE
        view.alpha = if (visible) 1f else 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationY = 0f
        if (visible) view.bringToFront()
    }

    private fun rebuildAdaptiveTransientSurfaces() {
        if (::launcherPanel.isInitialized) {
            val wasVisible = launcherPanel.visibility == View.VISIBLE
            val page = if (::launcherPager.isInitialized) launcherPager.currentItem else 0
            launcherSearchRunnable?.let { runnable ->
                if (::launcherSearchInput.isInitialized) launcherSearchInput.removeCallbacks(runnable)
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

        if (::toolsPanel.isInitialized) {
            val wasVisible = toolsPanel.visibility == View.VISIBLE
            (toolsPanel.parent as? ViewGroup)?.removeView(toolsPanel)
            toolsPanel = buildToolsPanel()
            rootLayer.addView(toolsPanel)
            restoreTransientSurfaceImmediately(toolsPanel, wasVisible)
        }

        if (::scalePanel.isInitialized) {
            val wasVisible = scalePanel.visibility == View.VISIBLE
            (scalePanel.parent as? ViewGroup)?.removeView(scalePanel)
            scalePanel = buildScalePanel()
            rootLayer.addView(scalePanel)
            restoreTransientSurfaceImmediately(scalePanel, wasVisible)
        }

        if (::consolePanel.isInitialized) {
            val wasVisible = consolePanel.visibility == View.VISIBLE
            (consolePanel.parent as? ViewGroup)?.removeView(consolePanel)
            consolePanel = buildConsolePanel()
            desktopLayer.addView(consolePanel)
            restoreTransientSurfaceImmediately(consolePanel, wasVisible)
        }
    }
    private fun buildTopBar(): View {
        desktopSystemUi?.dispose()
                val controller = DesktopSystemUiController(
            activity = this,
            blurTarget = desktopBlurTarget,
            callbacks = object : DesktopSystemUiController.Callbacks {
                                override fun activeAppTitle(): String {
                    val focusedId = niriManager.snapshot().focusedWindowId
                    return focusedId?.let { windowApps[it]?.label } ?: "Androiddesktop"
                }
                                override fun runningAppCount(): Int = niriManager.snapshot().windows.size
                override fun runningApps(): List<DesktopApp> = windowApps.values
                    .filter { it.packageName.isNotBlank() }
                    .distinctBy { it.instanceKey }
                override fun focusedAppIdentity(): String? = niriManager.snapshot().focusedWindowId.takeIf { it >= 0 }?.let { windowApps[it]?.instanceKey }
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

                override fun openWorkbench() = toggleWorkbench(true)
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
                    (shortcuts[action] ?: shortcutStore.defaultFor(action)).displayLabel()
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
        selection.install(controller::updateDesktopPointer)
        return controller.buildTopBar()
    }

    private fun showDisplayOutputDialog() {
        val controller = displayOutputController
        val displays = controller.availableDisplays()
        val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("外接显示器\n$displayOutputStatus")
            .setNegativeButton("关闭", null)
            .setNeutralButton("停止输出") { _, _ ->
                controller.stop()
                displayOutputStatus = "桌面输出已停止"
                DesktopFeedback.show(rootLayer, displayOutputStatus)
            }
        if (displays.isNotEmpty()) {
            builder.setItems(displays.map { it.name }.toTypedArray()) { _, index ->
                controller.start(displays[index].displayId)
            }
        } else {
            builder.setMessage("未发现可用显示器")
        }
        builder.show()
    }
    private fun toggleWorkbench(forceVisible: Boolean? = null) {
        if (!customization.workbenchEnabled) {
            DesktopFeedback.show(rootLayer, "领航工作台已在设置中关闭")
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

    private fun setDesktopChromeSuppressed(suppressed: Boolean) {
        chromeSuppressed = suppressed
        if (suppressed) {
            startMenuPanel?.visibility = View.GONE
            desktopChromeViews().forEach { view ->
                view.animate().cancel()
                view.animate()
                    .alpha(0f)
                    .setDuration(AppMotion.duration(this, 160L))
                    .withEndAction { if (chromeSuppressed) view.visibility = View.INVISIBLE }
                    .start()
            }
            return
        }
        desktopChromeViews().forEach { view ->
            view.animate().cancel()
            view.alpha = 1f
        }
        finderBar?.visibility = if (customization.finderEnabled) View.VISIBLE else View.GONE
        bottomBar?.visibility = if (customization.bottomBarEnabled) View.VISIBLE else View.GONE
        updateDockAutoVisibility()
    }

    private fun desktopChromeViews(): List<View> = listOfNotNull(
        finderBar,
        if (::dockHolder.isInitialized) dockHolder else null,
        bottomBar,
    )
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
        }
        return windowLayer
    }

    private fun applyWindowWorkspaceTopBarInset() {
        if (!::windowLayer.isInitialized) return
        val topBarHeightPx = if (customization.finderEnabled) topBarContentHeightPx() else 0
        // dockHolder consumes the safe top inset; reserve only its content-relative bottom here.
        val topDockBottomPx = if (customization.dockDirection == DesktopBarDirection.Top && !customization.autoHideDock) {
            dp(customization.dockOffsetDp) + dp(customization.dockEdgeMarginDp.coerceIn(0, 120)) +
                (if (customization.finderEnabled) topBarHeightPx + dp(4) else 0) + dockSurfaceThicknessPx()
        } else 0
        val desktopLayerTopDp = layoutMetrics.outerVerticalDp + desktopLayerVerticalMarginDp
        val topMargin = (maxOf(topBarHeightPx, topDockBottomPx) - dp(desktopLayerTopDp)).coerceAtLeast(0)
        val params = windowLayer.layoutParams as FrameLayout.LayoutParams
        if (params.topMargin == topMargin) return
        params.topMargin = topMargin
        windowLayer.layoutParams = params
        windowLayer.post { applyWindowManagementMode(animated = false) }
    }

    private fun buildDock(): View {
        dockMagnificationItems.clear()
        runningDockViews.clear()
        pinnedDockViews.clear()
        previewDockViews.clear()
        dockMinimizedThumbs.values.forEach(NiriWindowMotion::unbindPreview)
        dockMinimizedThumbs.clear()
        dockLauncherIcon = null
        dockLauncherIconSelfColored = false
        val vertical = customization.dockDirection.vertical
        val scale = customization.dockSizePercent / 100f
        fun scaled(value: Int): Int = dp((value * scale).toInt().coerceAtLeast(1))
        val style = customization.dockSurfaceStyle
        val blurEnabled = style == DesktopSurfaceStyle.Gaussian || style == DesktopSurfaceStyle.Acrylic
        val requestedAlpha = (255 * customization.dockOpacityPercent / 100).coerceIn(0, 255)
        val surfaceColor = when (style) {
            DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.52f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, (requestedAlpha * 0.46f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
            DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerHigh
        }
        val dockContentColor = resolveDockContentColor(surfaceColor)

        val holder = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = if (customization.displayMode == DesktopDisplayMode.Android) {
                "Android 桌面任务栏"
            } else {
                "桌面 Dock"
            }
        }

                dockContentBar = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            setPadding(scaled(4), scaled(3), scaled(4), scaled(3))
        }

        dockContentBar.addView(dockButton("启动台", R.drawable.ic_launchpad_rocket_24, dockContentColor) { toggleLauncher() })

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

        val radius = scaled(if (customization.displayMode == DesktopDisplayMode.Android) 28 else 24)
        val borderColor = ColorUtils.setAlphaComponent(
            Material3Tokens.OutlineVariant,
            (requestedAlpha * 0.34f).toInt().coerceIn(18, 112),
        )
        var effectiveSurfaceColor = surfaceColor
        val dockSurface: FrameLayout = if (blurEnabled) {
            try {
                BlurView(this).apply {
                    setupWith(desktopBlurTarget)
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
            clipToOutline = true
            elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
            background = Material3Tokens.surface(
                if (this is BlurView) Color.TRANSPARENT else effectiveSurfaceColor,
                radius,
                borderColor,
                1,
            )
        }
        dockGlass = dockSurface
        dockViewport = viewport
        dockViewport.elevation = dockGlass.elevation + dp(1)
        installDockMagnificationHover(dockViewport)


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



                refreshPinnedDockApps()
        refreshDockLayout()
        dockGlass.post {
            dockGlass.post { refreshDockLauncherContentColor(effectiveSurfaceColor) }
        }
        return holder
    }

    private fun dockGravity(direction: DesktopBarDirection): Int = when (direction) {
        DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Top -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
        DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
    }

    private fun topBarContentHeightPx(): Int =
        maxOf(dp(maxOf(customization.finderHeightDp, 56)), finderBar?.minimumHeight ?: 0)

    private fun updateTopDockOffsets() {
        if (customization.dockDirection == DesktopBarDirection.Top && ::dockGlass.isInitialized && ::dockViewport.isInitialized) {
            listOf(dockGlass, dockViewport).forEach { view ->
                val params = view.layoutParams as? FrameLayout.LayoutParams ?: return@forEach
                applyDockOffset(params, DesktopBarDirection.Top, customization.dockOffsetDp)
                view.layoutParams = params
            }
        }
        if (customization.bottomBarDirection == DesktopBarDirection.Top) {
            val glass = (bottomBar as? ViewGroup)?.getChildAt(0)
            val params = glass?.layoutParams as? FrameLayout.LayoutParams
            if (params != null) {
                params.topMargin = dp(5) + if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
                glass?.layoutParams = params
            }
        }
    }

    private fun applyDockOffset(params: FrameLayout.LayoutParams, direction: DesktopBarDirection, offsetDp: Int) {
        val offset = dp(offsetDp) + dp(customization.dockEdgeMarginDp.coerceIn(0, 120))
        when (direction) {
            DesktopBarDirection.Bottom -> params.bottomMargin = offset
            DesktopBarDirection.Top -> params.topMargin = offset + if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
            DesktopBarDirection.Left -> params.leftMargin = offset
            DesktopBarDirection.Right -> params.rightMargin = offset
        }
    }

    private fun refreshDockLayout() {
        if (!::dockGlass.isInitialized || !::dockContentBar.isInitialized) return
        val hasPinned = ::pinnedDockAppsRow.isInitialized && pinnedDockAppsRow.childCount > 0
        val hasRunning = ::dockAppsRow.isInitialized && dockAppsRow.childCount > 0
        val hasMinimized = ::dockMinimizedRow.isInitialized && dockMinimizedRow.childCount > 0

        pinnedDockAppsRow.visibility = if (hasPinned) View.VISIBLE else View.GONE
        dockPinnedDivider.visibility = if (hasPinned) View.VISIBLE else View.GONE
        dockAppsRow.visibility = if (hasRunning) View.VISIBLE else View.GONE
        dockMinimizedRow.visibility = if (hasMinimized) View.VISIBLE else View.GONE
        dockRunningDivider.visibility = if (hasRunning || hasMinimized) View.VISIBLE else View.GONE

        dockContentBar.requestLayout()
        dockContentBar.post {
            if (!::dockGlass.isInitialized) return@post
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
        content.addView(taskbarButton("开始", vertical, scale, R.drawable.ic_material_apps_24) { toggleStartMenu() })
        content.addView(taskbarButton("启动台", vertical, scale, R.drawable.ic_launchpad_rocket_24) { toggleLauncher() })
        content.addView(taskbarButton("设置", vertical, scale, R.drawable.ic_settings_24) { anchor -> openAppFromChrome(settingsApp(), anchor) })
        bottomBarAppsRow = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        content.addView(bottomBarAppsRow)

        val style = customization.bottomBarSurfaceStyle
        val blurEnabled = style == DesktopSurfaceStyle.Gaussian || style == DesktopSurfaceStyle.Acrylic
        val requestedAlpha = (255 * customization.bottomBarOpacityPercent / 100).coerceIn(0, 255)
        val surfaceColor = when (style) {
            DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.58f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, (requestedAlpha * 0.52f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
            DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerHigh
        }
        val borderColor = if (style == DesktopSurfaceStyle.Transparent) {
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 40)
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, (requestedAlpha * 0.35f).toInt().coerceIn(24, 110))
        }
        val glass = BlurView(this).apply {
            clipToOutline = true
            clipChildren = true
            elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
            background = Material3Tokens.surface(Color.TRANSPARENT, scaled(15), borderColor, 1)
            val blurController = setupWith(desktopBlurTarget)
                .setOverlayColor(surfaceColor)
                .setBlurEnabled(blurEnabled)
            if (blurEnabled) {
                blurController.setBlurRadius(scaled(if (style == DesktopSurfaceStyle.Acrylic) 30 else 22).toFloat())
            }
            addView(
                content,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
            )
        }
        val thickness = scaled(if (vertical) 58 else 56).coerceAtLeast(dp(if (vertical) 58 else 56))
        val params = FrameLayout.LayoutParams(
            if (vertical) thickness else ViewGroup.LayoutParams.WRAP_CONTENT,
            if (vertical) ViewGroup.LayoutParams.WRAP_CONTENT else thickness,
            dockGravity(customization.bottomBarDirection),
        ).apply {
            val margin = dp(5)
            when (customization.bottomBarDirection) {
                DesktopBarDirection.Bottom -> bottomMargin = margin
                DesktopBarDirection.Top -> topMargin = margin + if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
                DesktopBarDirection.Left -> leftMargin = margin
                DesktopBarDirection.Right -> rightMargin = margin
            }
        }
        holder.addView(glass, params)
        refreshBottomBarApps()
        return holder
    }

    /**
     * 启动台火箭图标自带浅灰圆形底色，单色 tint 会把底色和火箭压成一整块，
     * 因此这几个入口对它跳过 tint，其余图标保持原来的内容色。
     */
    private fun applyEntryIconTint(image: ImageView, iconRes: Int, tint: Int) {
        image.imageTintList =
            if (iconRes == R.drawable.ic_launchpad_rocket_24) null else ColorStateList.valueOf(tint)
    }

    private fun taskbarButton(label: String, vertical: Boolean, scale: Float, iconRes: Int, onClick: (View) -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = "androiddesktop-taskbar-$label"
            background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 104), dp(10))
            AppMotion.installPressFeedback(this)
            val size = dp((22 * scale).toInt().coerceAtLeast(18))
            val icon = ImageView(this@MainActivity).apply {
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

    private fun refreshBottomBarApps() {
        val row = bottomBarAppsRow ?: return
        val apps = windowApps.values.filter { it.packageName.isNotBlank() && !it.packageName.startsWith(internalDialogPackagePrefix) }
            .distinctBy { it.instanceKey }.take(8)
        val signature = apps.map { "${it.instanceKey}:${it.label}" }
        if (signature == bottomBarIdentitySignature && row.childCount == apps.size) return
        bottomBarIdentitySignature = signature
        row.removeAllViews()
        val vertical = customization.bottomBarDirection.vertical
        val scale = customization.bottomBarSizePercent / 100f
        apps
            .forEach { app ->
                row.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    contentDescription = "androiddesktop-taskbar-running-${app.instanceKey}"
                    background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 96), dp(10))
                    AppMotion.installPressFeedback(this)
                    setOnClickListener {
                        val id = windowApps.entries.lastOrNull { it.value.instanceKey == app.instanceKey }?.key
                        if (id != null && columnViews.containsKey(id)) focusColumn(id)
                    }
                    addView(iconView(app, ((22 * scale).toInt()).coerceIn(18, 32)))
                    layoutParams = LinearLayout.LayoutParams(
                        dp(((if (vertical) 38 else 42) * scale).toInt().coerceAtLeast(48)),
                        dp(((if (vertical) 42 else 38) * scale).toInt().coerceAtLeast(48)),
                    ).apply {
                        if (vertical) bottomMargin = dp(3) else rightMargin = dp(3)
                    }
                })
            }
    }

    private fun buildStartMenuPanel(): View {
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
        val launchIcon = iconView(app, if (large) 30 else 26)
        setOnClickListener { openAppFromChrome(app, launchIcon) }
        addView(launchIcon)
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
                DesktopBarDirection.Bottom -> bottomMargin = gap + desktopSafeInsets.bottom
                DesktopBarDirection.Top -> topMargin = gap + desktopSafeInsets.top + if (customization.finderEnabled) topBarContentHeightPx() + dp(4) else 0
                DesktopBarDirection.Left -> leftMargin = gap + desktopSafeInsets.left
                DesktopBarDirection.Right -> rightMargin = gap + desktopSafeInsets.right
            }

        }
    }

    private fun toggleStartMenu(show: Boolean? = null) {
        val panel = startMenuPanel ?: return
        val target = show ?: (panel.visibility != View.VISIBLE)
        if (target) {
            toggleLauncher(false)
            toggleToolsPanel(false)
            toggleScalePanel(false)
            toggleConsolePanel(false)
            panel.visibility = View.VISIBLE
            panel.animate().cancel()
            panel.animate().alpha(1f).setDuration(150L).start()
        } else if (panel.visibility == View.VISIBLE) {
            panel.animate().cancel()
            panel.animate().alpha(0f).setDuration(110L).withEndAction { panel.visibility = View.GONE }.start()
        }
    }

    private fun openAppFromChrome(app: DesktopApp, launchAnchor: View? = null) {
        if (app.userId != android.os.Process.myUid() / 100_000) {
            openAppInDesktopWindow(app, launchAnchor, builtIn = false)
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

    private fun openAppInDesktopWindow(app: DesktopApp, launchAnchor: View?, builtIn: Boolean) {
        val origin = launchAnchor?.let { NiriWindowMotion.anchorRect(it, rootLayer) }
        addWindow(
            app,
            if (builtIn) DisplayMode.PlaceholderSurface else DisplayMode.PrivilegedVirtualDisplay,
            if (builtIn) "Androiddesktop 内建应用。" else "从桌面模式创建 VirtualDisplay 会话。",
            launchOriginRect = origin,
        )
    }

    private fun launchAndroidApp(app: DesktopApp, launchAnchor: View?, pseudoDirect: Boolean) {
        val intent = resolveAndroidLauncherIntent(app.packageName)
        if (intent == null) {
            DesktopFeedback.show(rootLayer, getString(R.string.android_app_launch_failed, app.label))
            return
        }
        if (!pseudoDirect || AppMotion.reducedMotion(this)) {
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

        androidLaunchTransitionOverlay?.let { previous ->
            (previous.parent as? ViewGroup)?.removeView(previous)
        }
        val overlay = FrameLayout(this).apply {
            alpha = 0f
            isClickable = true
            setBackgroundColor(Material3Tokens.Background)
            contentDescription = "${app.label} 开屏动画"
            addView(
                roundedLauncherIconView(112).apply {
                    setImageDrawable(resolveLauncherIconFast(app))
                    contentDescription = app.label
                },
                FrameLayout.LayoutParams(dp(112), dp(112), Gravity.CENTER),
            )
        }
        androidLaunchTransitionOverlay = overlay
        rootLayer.addView(
            overlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        toggleLauncher(false)
        toggleStartMenu(false)
        rootLayer.postOnAnimation {
            if (androidLaunchTransitionOverlay !== overlay || overlay.parent !== rootLayer) return@postOnAnimation
            NiriWindowMotion.openFromAnchor(overlay, origin, rootLayer) {
                if (androidLaunchTransitionOverlay !== overlay) return@openFromAnchor
                startActivity(intent, android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
                rootLayer.postDelayed({
                    if (androidLaunchTransitionOverlay === overlay) {
                        (overlay.parent as? ViewGroup)?.removeView(overlay)
                        androidLaunchTransitionOverlay = null
                    }
                }, 180L)
            }
        }
    }

        private fun resolveAndroidLauncherIntent(packageName: String): Intent? {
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

    private fun desktopWindowModeActive(): Boolean =
        customization.displayMode == DesktopDisplayMode.Desktop || DebugWindowRouteOverride.route != null


    private fun findDockAnchor(identity: String): View? {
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

        if (::dockAppsRow.isInitialized) findIn(dockAppsRow)?.let { return it }
        if (::pinnedDockAppsRow.isInitialized) findIn(pinnedDockAppsRow)?.let { return it }
        return null
    }
    private fun animateWindowOpen(view: View, launchOriginRect: RectF?) {
        val origin = launchOriginRect
        if (origin == null) {
            NiriWindowMotion.openWindow(view, customization.windowOpenAnimation)
            return
        }

        AppMotion.cancel(view)
        val id = view.tag as Int
        val generation = NiriWindowMotion.reserveOperation(view)
        view.alpha = 0f
        rootLayer.postOnAnimation {
            rootLayer.postOnAnimation {
                if (view.parent === windowLayer && columnViews[id] === view &&
                    id !in closingWindowIds && id !in minimizedWindowIds &&
                    NiriWindowMotion.isCurrentOperation(view, generation)) {
                    NiriWindowMotion.openFromAnchor(view, origin, rootLayer)
                }
            }
        }
    }

    /**
     * A detached tab reports the chip rectangle it was dragged from in screen coordinates. The
     * managed window animation works in root coordinates, so the root layer's screen origin is
     * subtracted here. A transfer that carries no rectangle uses the ordinary window animation.
     */
    private fun launchOriginInRoot(origin: RectF?): RectF? {
        if (origin == null || origin.width() <= 0f || origin.height() <= 0f) return null
        if (!::rootLayer.isInitialized || rootLayer.width <= 0 || rootLayer.height <= 0) return null
        val rootLocation = IntArray(2).also(rootLayer::getLocationOnScreen)
        return RectF(
            origin.left - rootLocation[0],
            origin.top - rootLocation[1],
            origin.right - rootLocation[0],
            origin.bottom - rootLocation[1],
        )
    }


    private fun dockWindowPlan(): DesktopDockModel {
        val windows = windowApps.entries.filter { (id, app) -> columnViews.containsKey(id) &&
            id !in closingWindowIds && !app.packageName.startsWith(internalDialogPackagePrefix) }
        return DesktopDockModel.decode(DesktopCoreNative.dockWindowPlan(
            windows.map { it.key }.toIntArray(), windows.map { it.value.instanceKey }.toTypedArray(),
            windows.map { (id, app) -> (if (isHostedToolApp(app)) 1 else 0) or (if (id in minimizedWindowIds) 2 else 0) }.toIntArray(),
            niriManager.snapshot().focusedWindowId, pinnedDockIdentities.toTypedArray(), customization.dockMinimizeToAppIcon))
    }

    /** Keep existing item Views while native policy changes their target or position. */
    private fun reconcileDockRow(row: LinearLayout, desired: List<View>) {
        if (row.layoutTransition == null && !AppMotion.reducedMotion(this)) {
            row.layoutTransition = android.animation.LayoutTransition().apply {
                setDuration(180L)
                enableTransitionType(android.animation.LayoutTransition.CHANGING)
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

    private fun updateDockTarget(view: View, id: Int, label: String) {
        dockMagnificationItems.firstOrNull { it.container === view }?.let { item ->
            item.windowId = id
            item.label = label
        }
        ViewCompat.setTooltipText(view, label)
        view.findViewWithTag<View>("dock-app-icon")?.contentDescription = label
        view.findViewWithTag<View>("dock-running-indicator")?.visibility = if (id >= 0) View.VISIBLE else View.INVISIBLE
    }

    private fun refreshDockApps() {
        desktopSystemUi?.refreshRunningApps()
        if (!::dockAppsRow.isInitialized) return
        val plan = dockWindowPlan()
        val identities = plan.running.mapNotNull { windowApps[it]?.instanceKey }.toSet()
        runningDockViews.keys.retainAll(identities)
        val views = plan.running.mapNotNull { id ->
            val app = windowApps[id] ?: return@mapNotNull null
            val view = runningDockViews.getOrPut(app.instanceKey) {
                appDockButton(app, "running", id, onClick = {
                    dockWindowIdFor(app.instanceKey).takeIf { it >= 0 }?.let { focusColumn(it) }
                }, onLongClick = { togglePinnedDockApp(app) })
            }
            updateDockTarget(view, id, app.label)
            view
        }
        reconcileDockRow(dockAppsRow, views)
        refreshPinnedDockApps(plan)
        refreshDockMinimizedPreviews(plan = plan)
        refreshDockLayout()
        refreshBottomBarApps()
        updateDockAutoVisibility()
    }

    private fun refreshDockMinimizedPreviews(force: Boolean = false, plan: DesktopDockModel = dockWindowPlan()) {
        if (!::dockMinimizedRow.isInitialized) return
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
        scheduleDockLiveRefresh(visible.isNotEmpty())
    }

    /** 最小化窗口所属应用当前是否还挂在 Dock 上（用于「将窗口最小化至应用程序图标」）。 */
    private fun findDockAnchorForWindow(id: Int): View? =
        windowApps[id]?.instanceKey?.let { findDockAnchor(it) }

    /** 最小化窗口缩略图落点：优先用黑线右方的第一个预览格，其次用整条预览区。 */
    private fun minimizedDockAnchor(id: Int): View? {
        if (!::dockMinimizedRow.isInitialized) return null
        previewDockViews[id]?.let { return it }
        return dockMinimizedRow.takeIf { it.isAttachedToWindow }
    }

    private fun dockTransitionAnchor(id: Int): View? {
        val appAnchor = findDockAnchorForWindow(id)
        val previewAnchor = minimizedDockAnchor(id)
        return if (customization.dockMinimizeToAppIcon) appAnchor ?: previewAnchor else previewAnchor ?: appAnchor
    }

    /**
     * 每隔 [DOCK_LIVE_REFRESH_MS] 轮流刷新未最小化的后台内置窗口缩略图；
     * 最小化窗口复用最后捕获的画面。
     */
    private fun scheduleDockLiveRefresh(active: Boolean) {
        if (!::dockMinimizedRow.isInitialized) return
        dockMinimizedRow.removeCallbacks(dockLiveRefreshRunnable)
        if (!active || !customization.dockMinimizeLiveRefresh || !hasWindowFocus()) return
        dockMinimizedRow.postDelayed(dockLiveRefreshRunnable, DOCK_LIVE_REFRESH_MS)
    }

    private var dockPreviewRefreshIndex = 0
    private var bottomBarIdentitySignature: List<String> = emptyList()
    private fun bindDockPreview(id: Int, thumb: ImageView) {
        val view = columnViews[id]
        thumb.scaleType = ImageView.ScaleType.CENTER_CROP
        val bound = view != null && if (id in minimizedWindowIds) {
            NiriWindowMotion.bindMinimizedPreview(view, thumb)
        } else {
            NiriWindowMotion.bindWindowPreview(view, thumb)
        }
        if (!bound) {
            thumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
            NiriWindowMotion.unbindPreview(thumb)
            windowApps[id]?.let { thumb.setImageDrawable(resolveAppIcon(it)) }
        }
    }

    private val dockLiveRefreshRunnable = object : Runnable {
        override fun run() {
            if (!customization.dockMinimizeLiveRefresh || dockMinimizedThumbs.isEmpty()) return
            if (!::dockMinimizedRow.isInitialized || !dockMinimizedRow.isAttachedToWindow) return
            if (!hasWindowFocus()) return
            val candidates = dockMinimizedThumbs.keys.filter { it !in minimizedWindowIds }
            if (candidates.isNotEmpty()) {
                val id = candidates[dockPreviewRefreshIndex++ % candidates.size]
                val thumb = dockMinimizedThumbs[id]
                if (thumb != null) bindDockPreview(id, thumb)
            }
            dockMinimizedRow.postDelayed(this, DOCK_LIVE_REFRESH_MS)
        }
    }

    private fun dockMinimizedPreview(id: Int, app: DesktopApp): View {
        val geometry = dockGeometry()
        val thumbHeight = geometry.iconSizePx.coerceAtLeast(dp(24))
        val thumbWidth = (thumbHeight * 1.62f).roundToInt().coerceAtLeast(dp(32))
        val radius = dp(10)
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
        dockMinimizedThumbs[id] = thumb
        val spacing = geometry.iconSpacingPx.coerceAtLeast(dp(2))
        holder.layoutParams = if (customization.dockDirection.vertical) {
            LinearLayout.LayoutParams(thumbWidth, thumbHeight + spacing).apply { bottomMargin = spacing }
        } else {
            LinearLayout.LayoutParams(thumbWidth + spacing, thumbHeight).apply { rightMargin = spacing }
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

    /** 悬浮窗口预览尺寸（宽、高、圆角），由 Rust 侧按 dp/密度归一化。 */
    private fun dockPreviewMetrics(): IntArray {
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

    /**
     * 鼠标悬停 Dock 图标时向上弹出的窗口预览。缩略图取窗口当前实时画面，
     * 最小化中的窗口回退到缓存帧。
     */
    private fun showDockWindowPreview(item: DockMagnificationItem) {
        val windowId = item.windowId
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
        val changed = dockPreviewWindowId != windowId
        dockPreviewWindowId = windowId
        dockPreviewThumb?.let { thumb ->
            (thumb.background as? GradientDrawable)?.cornerRadius = radius.toFloat()
            thumb.clipToOutline = true
            thumb.scaleType = ImageView.ScaleType.CENTER_CROP
            val thumbParams = thumb.layoutParams as? FrameLayout.LayoutParams
            if (thumbParams != null && (thumbParams.width != width || thumbParams.height != height)) {
                thumbParams.width = width
                thumbParams.height = height
                thumb.layoutParams = thumbParams
            }
        }
        positionDockPreviewPopup(popup, item, width)
        if (popup.visibility != View.VISIBLE || dockPreviewDismissing) {
            dockPreviewDismissing = false
            AppMotion.showPopover(
                popup,
                fromBottomStart = false,
                durationMs = customization.dockPreviewAnimationMs.coerceIn(0, 480),
            )
        }
        if (!changed) return
        dockPreviewTitle?.text = item.label
        val thumb = dockPreviewThumb ?: return
        NiriWindowMotion.unbindPreview(thumb)
        if (windowId in minimizedWindowIds && NiriWindowMotion.bindMinimizedPreview(window, thumb)) return
        windowApps[windowId]?.let { app -> thumb.setImageDrawable(resolveAppIcon(app)) }
        if (windowId in minimizedWindowIds) return
        val generation = ++dockPreviewGeneration
        NiriWindowMotion.captureHoverPreview(window, thumb,
            isCurrent = { generation == dockPreviewGeneration && dockPreviewWindowId == windowId },
            onUnavailable = { windowApps[windowId]?.let { thumb.setImageDrawable(resolveAppIcon(it)) } })
    }

    private fun hideDockWindowPreview() {
        ++dockPreviewGeneration
        dockPreviewWindowId = -1
        val popup = dockPreviewPopup ?: return
        if (popup.visibility != View.VISIBLE) return
        dockPreviewDismissing = true
        AppMotion.hidePopover(popup) {
            dockPreviewDismissing = false
            dockPreviewThumb?.let(NiriWindowMotion::unbindPreview)
        }
    }

    private fun ensureDockPreviewPopup(): FrameLayout? {
        dockPreviewPopup?.let { if (it.parent === rootLayer) return it }
        if (!::rootLayer.isInitialized) return null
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
        val popup = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Material3Tokens.SurfaceContainer)
                setStroke(dp(1), ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 140))
            }
            elevation = dp(12).toFloat()
            visibility = View.GONE
            isClickable = true
            setOnClickListener { if (dockPreviewWindowId >= 0) focusColumn(dockPreviewWindowId) }
        }
        popup.addView(thumb, FrameLayout.LayoutParams(metrics[0], metrics[1], Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        popup.addView(
            title,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(26),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ),
        )
        dockPreviewThumb = thumb
        dockPreviewTitle = title
        dockPreviewPopup = popup
        rootLayer.addView(
            popup,
            FrameLayout.LayoutParams(dp(customization.dockPreviewWidthDp + 24), ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        return popup
    }

    private fun positionDockPreviewPopup(popup: FrameLayout, item: DockMagnificationItem, thumbWidth: Int) {
        val popupParams = popup.layoutParams as? FrameLayout.LayoutParams ?: return
        val popupWidth = (thumbWidth + dp(24)).coerceAtLeast(dp(120))
        if (popupParams.width != popupWidth) popupParams.width = popupWidth
        val itemLocation = IntArray(2)
        val rootLocation = IntArray(2)
        item.container.getLocationInWindow(itemLocation)
        rootLayer.getLocationInWindow(rootLocation)
        val centerX = itemLocation[0] - rootLocation[0] + item.container.width * 0.5f
        val dockTop = itemLocation[1] - rootLocation[1]
        val margin = dp(10)
        val targetLeft = (centerX - popupWidth * 0.5f).roundToInt()
            .coerceIn(margin, (rootLayer.width - popupWidth - margin).coerceAtLeast(margin))
        popupParams.gravity = Gravity.TOP or Gravity.START
        popupParams.leftMargin = targetLeft
        val popupHeight = popup.measuredHeight.takeIf { it > 0 } ?: dp(customization.dockPreviewHeightDp + 30)
        val targetTop = when (customization.dockDirection) {
            DesktopBarDirection.Top -> (dockTop + item.container.height + margin)
            else -> (dockTop - popupHeight - margin)
        }.coerceAtLeast(margin)
        popupParams.topMargin = targetTop
        popup.layoutParams = popupParams
    }

    private fun updateDockAutoVisibility(knownVisibleWindow: Boolean = false) {
        if (!::dockHolder.isInitialized) return
        if (chromeSuppressed) return
        val hasVisibleWindow = knownVisibleWindow || niriManager.snapshot().windows.any { column ->
            column.windowId !in minimizedWindowIds && columnViews[column.windowId]?.visibility == View.VISIBLE
        }
        val hide = customization.autoHideDock && hasVisibleWindow
        val targetAlpha = if (hide) 0f else 1f
        dockHolder.animate().cancel()
        dockIdleHideToken += 1
        if (!hide) {
            dockHolder.visibility = View.VISIBLE
            dockHolder.animate()
                .alpha(targetAlpha)
                .setDuration(170L)
                .start()
            return
        }
        val token = dockIdleHideToken
        val delayMs = customization.dockIdleDelayMs.coerceIn(0, 8000).toLong()
        dockHolder.postDelayed({
            if (token != dockIdleHideToken) return@postDelayed
            dockHolder.animate()
                .alpha(targetAlpha)
                .setDuration(130L)
                .withEndAction { if (token == dockIdleHideToken) dockHolder.visibility = View.GONE }
                .start()
        }, delayMs)
    }

    private fun ensureDefaultPinnedDockApps() {
        if (dockPrefs.getBoolean("defaults_seeded_v3", false)) return
        // Fresh installs intentionally keep the middle Dock section empty.
        // Pinned apps appear only after an explicit user action; running apps live on the right.
        if (pinnedDockIdentities.isEmpty()) {
            persistPinnedDockIdentities()
        }
        dockPrefs.edit().putBoolean("defaults_seeded_v3", true).apply()
    }
    /**
     * 全新安装后桌面是空的，移动模式下看起来不像常规启动器。
     * 这里只做一次性的初始铺排；用户之后增删图标、整理桌面都不再受影响。
     *
     * 注意：启动后的第一份快照只是广播触发的部分列表（常常只有几个包），
     * 因此必须等 [fullSnapshot] 为真的那次再播种，否则只会铺出两三个图标。
     */
    private fun seedDesktopItemsOnce(apps: List<DesktopApp>, fullSnapshot: Boolean) {
        if (onboardingPrefs.getBoolean(KEY_DESKTOP_SEEDED, false)) return
        if (!fullSnapshot) return
        // 桌面模式默认不显示图标：它的桌面与移动模式分开，进来就是干净的空桌面，
        // 只有移动模式才做首次铺排。
        if (customization.displayMode == DesktopDisplayMode.Desktop) return
        val seeded = runCatching { desktopItemHost.seedIfEmpty(apps) }
            .onFailure { Log.e("AndroiddesktopDesktop", "desktop item seeding failed", it) }
            .getOrDefault(false)
        if (seeded) {
            onboardingPrefs.edit().putBoolean(KEY_DESKTOP_SEEDED, true).apply()
            Log.i("AndroiddesktopDesktop", "desktop items seeded of ${apps.size} available apps")
        }
    }

    /** 桌面显示模式对应的桌面存储档：移动模式与桌面模式各一份，互不影响。 */
    private fun desktopItemProfile(mode: DesktopDisplayMode): String =
        if (mode == DesktopDisplayMode.Desktop) {
            DesktopItemStore.PROFILE_DESKTOP
        } else {
            DesktopItemStore.PROFILE_MOBILE
        }

    private fun refreshPinnedDockApps(plan: DesktopDockModel = dockWindowPlan()) {
        if (!::pinnedDockAppsRow.isInitialized) return
        pinnedDockViews.keys.retainAll(pinnedDockIdentities)
        val views = pinnedDockIdentities.mapIndexedNotNull { index, identity ->
            val app = resolveAppIdentity(identity) ?: return@mapIndexedNotNull null
            val view = pinnedDockViews.getOrPut(identity) {
                appDockButton(app, "pinned", plan.pinnedTargets[index], onClick = {
                    val id = dockWindowIdFor(identity)
                    if (id >= 0) focusColumn(id) else openAppFromChrome(app, findDockAnchor(identity))
                }, onLongClick = { togglePinnedDockApp(app) })
            }
            updateDockTarget(view, plan.pinnedTargets[index], app.label)
            view
        }
        reconcileDockRow(pinnedDockAppsRow, views)
    }

    private fun resolveAppIdentity(identity: String): DesktopApp? {
        windowApps.values.firstOrNull { it.instanceKey == identity }?.let { return it }
        launchableAppsCache?.firstOrNull { it.instanceKey == identity }?.let { return it }
        // Clone entries carry their own durable label in the launcher catalog, so resolve them
        // before the PackageManager fallback (which only knows the current user's app name).
        launcherRepository.cloneApps().firstOrNull { it.instanceKey == identity }?.let { return it }
        val packageName = identity.substringBeforeLast('@')
        val userId = identity.substringAfterLast('@').toInt()
        val builtin = listOf(settingsApp(), fileManagerApp(), browserApp(), officeApp(), spreadsheetApp()) + BuiltinMediaKind.entries.map(::mediaApp)
        builtin.firstOrNull { it.instanceKey == identity }?.let { return it }
        return runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getApplicationInfo(packageName, 0)
            val label = info.loadLabel(packageManager).toString()
            DesktopApp(label, packageName, label.firstOrNull()?.toString().orEmpty(), packageName, userId)
        }.getOrNull()
    }

    private fun togglePinnedDockApp(app: DesktopApp) {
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

    private fun persistPinnedDockIdentities() {
        dockPrefs.edit().putString("pinned_identities_v2", pinnedDockIdentities.joinToString("\n")).apply()
    }

    private inner class ResizableLauncherLayout(context: Context) : LinearLayout(context) {
        private val resizeHitPx = dp(20)
        private var resizeEdges = 0
        private var resizeDownRawX = 0f
        private var resizeDownRawY = 0f
        private var resizeStartBounds = Rect()

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (customization.launcherPresentation != DesktopLauncherPresentation.Window) {
                resizeEdges = 0
                return super.onInterceptTouchEvent(event)
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val edges = detectLauncherResizeEdges(event.x, event.y)
                if (edges != 0) {
                    resizeEdges = edges
                    resizeDownRawX = event.rawX
                    resizeDownRawY = event.rawY
                    resizeStartBounds = Rect(left, top, right, bottom)
                    val params = layoutParams as? FrameLayout.LayoutParams
                    if (params != null) {
                        params.gravity = Gravity.TOP or Gravity.START
                        params.leftMargin = left
                        params.topMargin = top
                        params.width = width
                        params.height = height
                        layoutParams = params
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            return resizeEdges != 0
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (customization.launcherPresentation != DesktopLauncherPresentation.Window || resizeEdges == 0) {
                return super.onTouchEvent(event)
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> return true
                MotionEvent.ACTION_MOVE -> {
                    applyLauncherResize(event.rawX - resizeDownRawX, event.rawY - resizeDownRawY)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    persistLauncherWindowSize()
                    resizeEdges = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    resizeEdges = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return true
        }

        private fun detectLauncherResizeEdges(x: Float, y: Float): Int {
            var result = 0
            if (x <= resizeHitPx) result = result or 1
            if (x >= width - resizeHitPx) result = result or 2
            if (y <= resizeHitPx) result = result or 4
            if (y >= height - resizeHitPx) result = result or 8
            return result
        }

        private fun applyLauncherResize(deltaX: Float, deltaY: Float) {
            val parentView = parent as? View ?: return
            val parentWidth = parentView.width.coerceAtLeast(1)
            val parentHeight = parentView.height.coerceAtLeast(1)
            val minWidth = dp(420).coerceAtMost(parentWidth)
            val minHeight = dp(320).coerceAtMost(parentHeight)
            var newLeft = resizeStartBounds.left
            var newTop = resizeStartBounds.top
            var newRight = resizeStartBounds.right
            var newBottom = resizeStartBounds.bottom
            if (resizeEdges and 1 != 0) {
                newLeft = (resizeStartBounds.left + deltaX).roundToInt().coerceIn(0, (resizeStartBounds.right - minWidth).coerceAtLeast(0))
            }
            if (resizeEdges and 2 != 0) {
                newRight = (resizeStartBounds.right + deltaX).roundToInt().coerceIn((resizeStartBounds.left + minWidth).coerceAtMost(parentWidth), parentWidth)
            }
            if (resizeEdges and 4 != 0) {
                newTop = (resizeStartBounds.top + deltaY).roundToInt().coerceIn(0, (resizeStartBounds.bottom - minHeight).coerceAtLeast(0))
            }
            if (resizeEdges and 8 != 0) {
                newBottom = (resizeStartBounds.bottom + deltaY).roundToInt().coerceIn((resizeStartBounds.top + minHeight).coerceAtMost(parentHeight), parentHeight)
            }
            val params = layoutParams as? FrameLayout.LayoutParams ?: return
            params.gravity = Gravity.TOP or Gravity.START
            params.leftMargin = newLeft
            params.topMargin = newTop
            params.width = (newRight - newLeft).coerceAtLeast(minWidth)
            params.height = (newBottom - newTop).coerceAtLeast(minHeight)
            layoutParams = params
        }

        private fun persistLauncherWindowSize() {
            val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
            val normalized = customizationStore.normalizedLauncherWindowSize(
                (width / density).roundToInt(),
                (height / density).roundToInt(),
            )
            val updated = customization.copy(
                launcherWindowWidthDp = normalized.first,
                launcherWindowHeightDp = normalized.second,
            )
            customization = updated
            customizationStore.save(updated)
            Log.i("AndroiddesktopLauncher", "windowResize widthDp=${normalized.first} heightDp=${normalized.second}")
        }
    }
    private fun buildLauncherPanel(): View {
        val panel = ResizableLauncherLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            val surfaceColor = when (customization.launcherSurfaceStyle) {
                DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.Surface, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 72 else 196)
                DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 108 else 220)
                DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
                DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerHigh
            }
            background = if (customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen) {
                android.graphics.drawable.ColorDrawable(ColorUtils.setAlphaComponent(Material3Tokens.Surface, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 34 else 118))
            } else {
                Material3Tokens.surface(
                    surfaceColor,
                    dp(30),
                    ColorUtils.setAlphaComponent(Material3Tokens.Outline, 72),
                    1,
                )
            }
            launcherPanelPadding(this)
            isClickable = true
            elevation = if (customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen) 0f else dp(30).toFloat()
        }
        panel.layoutParams = launcherPanelLayoutParams()

        val fullscreenLauncher = customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen
        val header = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        launcherCountView = text("正在读取应用缓存…", if (layoutMetrics.compactPhone) 10f else 12f, color = Material3Tokens.OnSurfaceVariant).apply {
            visibility = if (fullscreenLauncher) View.GONE else View.VISIBLE
        }
        header.addView(launcherCountView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(6)
        })
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close_24)
            imageTintList = ColorStateList.valueOf(if (fullscreenLauncher) Color.WHITE else Material3Tokens.OnSurface)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(22))
            setPadding(dp(11), dp(11), dp(11), dp(11))
            contentDescription = "关闭启动台"
            minimumWidth = dp(44)
            minimumHeight = dp(44)
            alpha = if (fullscreenLauncher) 0.68f else 1f
            AppMotion.installPressFeedback(this)
            setOnClickListener { toggleLauncher(false) }
        }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(2) })
        panel.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(if (fullscreenLauncher) 0 else 8)
            // 参考图：胶囊底边到首行图标约为 30dp（y 50→90px @2513x1309），卡片顶部相对胶囊底边 22.5dp，
            // 与参考 22.1dp 对齐；再大就会把整块网格整体压低 1.5%H 以上。
            bottomMargin = dp(if (fullscreenLauncher) 6 else 8)
        })

        val panelWidthDp = if (fullscreenLauncher) {
            resources.displayMetrics.widthPixels / resources.displayMetrics.density
        } else {
            customization.launcherWindowWidthDp.toFloat()
        }
        val pillWidthDp = (panelWidthDp * 0.125f).coerceIn(if (layoutMetrics.compactPhone) 148f else 170f, 340f)
        val pillFillColor = if (fullscreenLauncher) {
            ColorUtils.setAlphaComponent(Color.WHITE, 26)
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 150)
        }
        val pillStrokeColor = if (fullscreenLauncher) {
            ColorUtils.setAlphaComponent(Color.WHITE, 118)
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 140)
        }
        val pillTextColor = if (fullscreenLauncher) Color.WHITE else Material3Tokens.OnSurface
        val pillHintColor = if (fullscreenLauncher) {
            ColorUtils.setAlphaComponent(Color.WHITE, 198)
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 205)
        }

        val searchPill = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(7).toFloat()
                setColor(pillFillColor)
                setStroke(dp(1).coerceAtLeast(1), pillStrokeColor)
            }
            isClickable = true
            contentDescription = "Launchpad 搜索"
        }
        val searchGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchGroup.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search_24)
            setColorFilter(pillHintColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(if (layoutMetrics.compactPhone) 16 else 17), dp(if (layoutMetrics.compactPhone) 16 else 17)))
        launcherSearchInput = EditText(this).apply {
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = null
            hint = "搜索"
            textSize = if (layoutMetrics.compactPhone) 14f else 15f
            includeFontPadding = false
            minHeight = 0
            minimumHeight = 0
            gravity = Gravity.CENTER
            setTextColor(pillTextColor)
            setHintTextColor(pillHintColor)
            setPadding(dp(6), 0, dp(2), 0)
            maxWidth = dp((pillWidthDp - 46f).toInt().coerceAtLeast(72))
            contentDescription = "androiddesktop-launchpad-search"
            if (launcherQuery.isNotEmpty()) {
                setText(launcherQuery)
                setSelection(text?.length ?: 0)
            }
        }
        launcherSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString().orEmpty()
                launcherSearchInput.gravity = if (query.isEmpty()) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
                launcherSearchRunnable?.let { task -> launcherSearchInput.removeCallbacks(task) }
                val task = Runnable { refreshLauncherApps(query) }
                launcherSearchRunnable = task
                launcherSearchInput.postDelayed(task, 24L)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        searchGroup.addView(launcherSearchInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        searchPill.addView(searchGroup, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        searchPill.setOnClickListener {
            launcherSearchInput.requestFocus()
            getSystemService(InputMethodManager::class.java)?.showSoftInput(launcherSearchInput, InputMethodManager.SHOW_IMPLICIT)
        }
        // 对照参考做成细条后，胶囊只有 ~22dp 高，这里把整条 header（44dp）也变成搜索热区。
        header.isClickable = true
        header.setOnClickListener {
            launcherSearchInput.requestFocus()
            getSystemService(InputMethodManager::class.java)?.showSoftInput(launcherSearchInput, InputMethodManager.SHOW_IMPLICIT)
        }
        header.addView(searchPill, FrameLayout.LayoutParams(dp(pillWidthDp.toInt()), dp(if (layoutMetrics.compactPhone) 24 else 22), Gravity.CENTER))

        launcherContentHost = FrameLayout(this)
        launcherPagedAdapter = LauncherPagedGridAdapter(
            rowsProvider = { customization.launcherRows },
            columnsProvider = { customization.launcherColumns },
            surfaceStyleProvider = { customization.launcherSurfaceStyle },
            fullscreenProvider = { customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen },
            tileFactory = { app, existing ->
                (existing as? LauncherTileView)?.also { it.bind(app) } ?: LauncherTileView().apply { bind(app) }
            },
        )
        launcherPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_HORIZONTAL
            offscreenPageLimit = 1
            adapter = launcherPagedAdapter
            (getChildAt(0) as? RecyclerView)?.apply {
                clipToPadding = false
                setPadding(dp(18), dp(6), dp(18), dp(6))
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            val pageTransformer = CompositePageTransformer().apply {
                addTransformer(MarginPageTransformer(dp(12)))
                if (!AppMotion.reducedMotion(this@MainActivity)) {
                    addTransformer { page, position ->
                        val distance = abs(position).coerceIn(0f, 1f)
                        val scale = 1f - 0.035f * distance
                        page.scaleX = scale
                        page.scaleY = scale
                        page.alpha = 1f - 0.12f * distance
                    }
                }
            }
            setPageTransformer(pageTransformer)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updateLauncherPageIndicator(position)
                    Log.i("AndroiddesktopLauncher", "pageSelected position=$position pages=${launcherPagedAdapter.itemCount}")
                }
            })
        }
        launcherListAdapter = LauncherListAdapter()
        launcherList = GridView(this).apply {
            numColumns = customization.launcherColumns.coerceIn(1, 12)
            horizontalSpacing = dp(6)
            verticalSpacing = dp(4)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            gravity = Gravity.TOP
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, 0, dp(52), 0)
            adapter = launcherListAdapter
        }
        launcherAlphabetNav = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        launcherAlphabetScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            background = Material3Tokens.surface(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 148), dp(22))
            addView(launcherAlphabetNav, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val alphabeticalLayer = FrameLayout(this).apply {
            addView(launcherList, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(launcherAlphabetScroll, FrameLayout.LayoutParams(dp(48), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            })
        }
        launcherContentHost.addView(launcherPager, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        launcherContentHost.addView(alphabeticalLayer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        panel.addView(launcherContentHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        launcherPageIndicator = text("", 10f, color = Material3Tokens.OnSurfaceVariant).apply { gravity = Gravity.CENTER }
        panel.addView(launcherPageIndicator, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        panel.addView(
            text("点击打开 · 长按：卸载 / 重命名 / 更换图标 / 添加到 Dock", if (layoutMetrics.compactPhone) 9f else 10.5f, color = Material3Tokens.OnSurfaceVariant).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) },
        )
        updateLauncherLayoutMode()
        return panel
    }

    private fun launcherPanelLayoutParams(): FrameLayout.LayoutParams {
        if (customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen) {
            return FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        }
        val availableWidth = resources.displayMetrics.widthPixels - dp(48)
        val availableHeight = resources.displayMetrics.heightPixels - dp(48)
        return FrameLayout.LayoutParams(
            dp(customization.launcherWindowWidthDp).coerceAtMost(availableWidth),
            dp(customization.launcherWindowHeightDp).coerceAtMost(availableHeight),
            Gravity.CENTER,
        )
    }

    private fun updateLauncherLayoutMode() {
        if (!::launcherPager.isInitialized || !::launcherList.isInitialized) return
        val grid = customization.launcherLayoutMode == DesktopLauncherLayoutMode.PagedGrid
        launcherPager.visibility = if (grid) View.VISIBLE else View.GONE
        launcherList.numColumns = customization.launcherColumns.coerceIn(1, 12)
        launcherList.visibility = if (grid) View.GONE else View.VISIBLE
        if (::launcherAlphabetScroll.isInitialized) launcherAlphabetScroll.visibility = if (grid) View.GONE else View.VISIBLE
        if (!grid) rebuildLauncherAlphabetNav()
        if (::launcherPageIndicator.isInitialized) launcherPageIndicator.visibility = if (grid) View.VISIBLE else View.GONE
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

    private fun browserApp(): DesktopApp = DesktopApp(
        "浏览器",
        internalBrowserPackage,
        "◎",
        "Androiddesktop 内建浏览器 · 原生主页 / 系统 WebView / 多标签窗口",
    )

    private fun isBrowserApp(app: DesktopApp): Boolean = app.packageName == internalBrowserPackage
    private fun officeApp(): DesktopApp = DesktopApp("文档", internalOfficePackage, "▤", "自研本地 DOCX / ODT 文本编辑")
    private fun spreadsheetApp(): DesktopApp = DesktopApp("表格", internalSpreadsheetPackage, "▦", "自研本地 XLSX 表格编辑")
    private fun isOfficeApp(app: DesktopApp): Boolean = app.packageName == internalOfficePackage || app.packageName == internalSpreadsheetPackage

    /**
     * Every hosted tool lives in one package namespace: settings, files, browser, documents, the four
     * builtin media editors, the wireless guide and the Material dialogs. One prefix test decides
     * whether a launch is a hosted panel or a real Android app, so a new tool cannot silently fall
     * through to the external-app path the way Office and the media editors previously did.
     */
    private fun isHostedToolApp(app: DesktopApp): Boolean =
        app.packageName.startsWith(internalToolPackagePrefix)
    private fun isManagedImportCopy(uri: Uri): Boolean = uri.scheme == "file" &&
        uri.path?.startsWith(java.io.File(cacheDir, "file_manager_open").absolutePath + java.io.File.separator) == true

    fun openOfficeDocument(uri: Uri, title: String) {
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
    private fun mediaApp(kind: BuiltinMediaKind): DesktopApp = DesktopApp(
        label = when (kind) { BuiltinMediaKind.Audio -> "音乐"; BuiltinMediaKind.Video -> "视频"; BuiltinMediaKind.Image -> "图片"; BuiltinMediaKind.Text -> "文本" },
        packageName = "io.github.androiddesktop.internal.media.${kind.name.lowercase()}",
        glyph = when (kind) { BuiltinMediaKind.Audio -> "♫"; BuiltinMediaKind.Video -> "▶"; BuiltinMediaKind.Image -> "▧"; BuiltinMediaKind.Text -> "≡" },
        description = "Androiddesktop 内置程序",
    )
    private fun mediaKind(app: DesktopApp) = BuiltinMediaKind.entries.firstOrNull { mediaApp(it).packageName == app.packageName }
    fun openBuiltinMedia(kind: BuiltinMediaKind, source: Uri, title: String) {
        addWindow(mediaApp(kind).copy(label=title), DisplayMode.PlaceholderSurface, title, allowDuplicate=true,
            mediaInitial=source to title)
    }
    fun openFileDocument(file: java.io.File, title: String = file.name, choose: Boolean = false) = fileApplicationRouter.open(file, title, choose)
    private fun updateBuiltinWindowTitle(id: Int, title: String) {
        val app = windowApps[id]?.copy(label=title) ?: return
        windowApps[id] = app
        desktopWindows[id]?.let { desktopWindows[id] = it.copy(app=app) }
        (columnViews[id] as? BorderlessDesktopWindow)?.updateTitle(title)
        if (dockPreviewWindowId == id) dockPreviewTitle?.text = title
        refreshDockApps()
    }

    /**
     * A launcher snapshot can carry a new label for a package that is already open (a renamed
     * clone, for example). Non-built-in windows take that label so the top bar, Dock and window
     * chrome stop showing the previous name; built-in windows keep their file/document title.
     */
    private fun syncRunningAppLabels(apps: List<DesktopApp>) {
        val byIdentity = apps.associateBy { it.instanceKey }
        windowApps.entries.toList().forEach { (id, running) ->
            if (isHostedToolApp(running)) return@forEach
            val current = byIdentity[running.instanceKey] ?: return@forEach
            if (current.label == running.label) return@forEach
            updateBuiltinWindowTitle(id, current.label)
        }
    }

    private fun withInternalLauncherApps(systemApps: List<DesktopApp>): List<DesktopApp> =
        listOf(settingsApp(), fileManagerApp(), browserApp(), officeApp(), spreadsheetApp()) + BuiltinMediaKind.entries.map(::mediaApp) + systemApps + launcherRepository.cloneApps()

    private fun refreshLauncherApps(query: String = "") {
        launcherQuery = query
        val cached = launchableAppsCache
        if (cached == null) {
            if (::launcherCountView.isInitialized) launcherCountView.text = "正在读取应用缓存…"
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
                        val cached = launcherRepository.loadCached()
            if (cached.apps.isNotEmpty()) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) publishLauncherSnapshot(withInternalLauncherApps(cached.apps), cached.records, "cache")
                }
            }
            val fresh = runCatching { launcherRepository.reconcileAll(cached.records) }
                .onFailure { Log.e("AndroiddesktopLauncher", "Launcher reconciliation failed", it) }
                .getOrElse { cached }
                        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            Log.i("AndroiddesktopPerf", "launcherReconcileMs=${"%.2f".format(elapsedMs)} apps=${fresh.apps.size} cached=${cached.apps.size}")
            runOnUiThread {
                launcherAppsLoading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                publishLauncherSnapshot(withInternalLauncherApps(fresh.apps), fresh.records, "reconcile")
            }
        }
    }



    private fun publishLauncherSnapshot(
        apps: List<DesktopApp>,
        records: Map<String, LauncherAppRepository.Record>,
        source: String,
    ) {
        launchableAppsCache = apps
        syncRunningAppLabels(apps)
        ensureDefaultPinnedDockApps()
        launcherRecords = records
        launcherDataGeneration++
        launcherRenderedGeneration = -1
        renderLauncherApps(apps, launcherQuery)
        refreshPinnedDockApps()
        refreshDockLayout()
        if (::desktopItemHost.isInitialized) {
            desktopItemHost.refresh()
            seedDesktopItemsOnce(apps, fullSnapshot = source == "reconcile")
        }
        prewarmLauncherIcons(apps)
        Log.d("AndroiddesktopLauncher", "launcher snapshot source=$source generation=$launcherDataGeneration apps=${apps.size}")
    }

    private fun renderLauncherApps(allApps: List<DesktopApp>, query: String) {
        if (!::launcherPagedAdapter.isInitialized || !::launcherListAdapter.isInitialized) return
        val normalized = query.trim().lowercase()
        if (launcherRenderedGeneration == launcherDataGeneration && launcherRenderedQuery == normalized) return
        val visible = if (normalized.isEmpty()) allApps else allApps.filter { app ->
            app.label.lowercase().contains(normalized) || app.packageName.lowercase().contains(normalized)
        }
        launcherPagedAdapter.submit(visible)
        launcherListAdapter.submit(visible)
        launcherRenderedGeneration = launcherDataGeneration
        launcherRenderedQuery = normalized
        launcherCountView.text = if (normalized.isEmpty()) "${allApps.size} 个可启动应用" else "${visible.size} / ${allApps.size} 个应用"
        updateLauncherLayoutMode()
        if (::launcherPager.isInitialized) launcherPager.setCurrentItem(0, false)
        updateLauncherPageIndicator(0)
    }

    private fun updateLauncherPageIndicator(page: Int) {
        if (!::launcherPageIndicator.isInitialized || !::launcherPagedAdapter.isInitialized) return
        val pages = launcherPagedAdapter.itemCount
        val selected = page.coerceIn(0, (pages - 1).coerceAtLeast(0))
        launcherPageIndicator.text = if (pages <= 1) "" else (0 until pages).joinToString("  ") { if (it == selected) "●" else "○" }
        launcherPageIndicator.contentDescription = if (pages <= 1) "单页启动台" else "启动台第 ${selected + 1} 页，共 $pages 页"
    }

    private fun launcherAlphabetKey(app: DesktopApp): Char {
        val labelInitial = app.label.trim().firstOrNull()?.uppercaseChar()
        if (labelInitial != null && labelInitial in 'A'..'Z') return labelInitial
        val packageInitial = app.packageName.substringAfterLast('.').firstOrNull()?.uppercaseChar()
        return packageInitial?.takeIf { it in 'A'..'Z' } ?: '#'
    }

    private fun rebuildLauncherAlphabetNav() {
        if (!::launcherAlphabetNav.isInitialized || !::launcherListAdapter.isInitialized || !::launcherList.isInitialized) return
        launcherAlphabetNav.removeAllViews()
                val alphabet = launcherListAdapter.alphabet()
        alphabet.forEach { initial ->
            launcherAlphabetNav.addView(text(initial.toString(), 11f, bold = true, color = Material3Tokens.OnSurfaceVariant).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                contentDescription = "跳转到 $initial"
                isClickable = true
                isFocusable = true
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(18))
                AppMotion.installPressFeedback(this)
                setOnClickListener {
                    val position = launcherListAdapter.positionForLetter(initial)
                                        if (position >= 0) {
                        Log.i("AndroiddesktopLauncher", "alphabetJump letter=$initial position=$position")
                        launcherList.smoothScrollToPosition(position)
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
                }

    }
    private inner class LauncherListAdapter : BaseAdapter() {
        private var apps: List<DesktopApp> = emptyList()
        fun submit(value: List<DesktopApp>) {
            apps = value.sortedWith(compareBy<DesktopApp>({ launcherAlphabetKey(it) }, { it.label.lowercase() }))
            notifyDataSetChanged()
            if (::launcherAlphabetNav.isInitialized) rebuildLauncherAlphabetNav()
        }
        fun alphabet(): List<Char> = apps.map(::launcherAlphabetKey).distinct()
        fun positionForLetter(initial: Char): Int = apps.indexOfFirst { launcherAlphabetKey(it) == initial }
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): DesktopApp = apps[position]
        override fun getItemId(position: Int): Long = getItem(position).packageName.hashCode().toLong()
        override fun hasStableIds(): Boolean = true
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? LauncherListRowView ?: LauncherListRowView()
            row.bind(getItem(position))
            return row
        }
    }

    private inner class LauncherListRowView : LinearLayout(this@MainActivity) {
        private val icon = roundedLauncherIconView(44)
        private val label = text("", 12f, bold = true, color = Material3Tokens.OnSurface)
        private val pkg = text("", 9.5f, color = Material3Tokens.OnSurfaceVariant)
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = null
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64))
            AppMotion.installPressFeedback(this)
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = VERTICAL
                addView(label)
                addView(pkg)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        fun bind(app: DesktopApp) {
            label.text = app.label
            pkg.text = app.packageName
            icon.apply {
                alpha = 1f
                visibility = View.VISIBLE
                background = null
                imageTintList = null
                clearColorFilter()
                setImageDrawable(resolveLauncherIconFast(app))
            }
                        bindLauncherActions(this, app, icon)
        }
    }

    private inner class LauncherTileView : LinearLayout(this@MainActivity) {
        private val icon = LauncherTileIconView()
        private val labelView = text("", if (layoutMetrics.compactPhone) 11f else 11.5f, bold = false, color = Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }
        init {
            orientation = LinearLayout.VERTICAL
            // 参考图实测：每行图标贴行顶，行内富余留白在下方（行间距 233px 而图标+文字仅占 169px）。
            // 若用 CENTER，网格会被行内居中向下推 ~18dp（平板）/ ~78dp（1080p 短面板），与参考不符。
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = null
            AppMotion.installPressFeedback(this)
            val gap = if (customization.launcherShowLabels) dp(12) else 0
            labelView.visibility = if (customization.launcherShowLabels) View.VISIBLE else View.GONE
            addView(icon, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = gap })
            addView(labelView)
        }
        fun bind(app: DesktopApp) {
            contentDescription = "启动 ${app.label} · androiddesktop-launch-app-${app.packageName}"
            val showLabels = customization.launcherShowLabels
            labelView.visibility = if (showLabels) View.VISIBLE else View.GONE
            (icon.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                val gap = if (showLabels) dp(12) else 0
                if (params.bottomMargin != gap) {
                    params.bottomMargin = gap
                    icon.requestLayout()
                }
            }
            labelView.text = app.label
            if (customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen) {
                labelView.setTextColor(Color.WHITE)
                labelView.setShadowLayer(dp(1).toFloat(), 0f, dp(1).toFloat(), ColorUtils.setAlphaComponent(Color.BLACK, 180))
            } else {
                labelView.setTextColor(Material3Tokens.OnSurface)
                labelView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }
            icon.contentDescription = app.label
            icon.apply {
                alpha = 1f
                visibility = View.VISIBLE
                background = null
                imageTintList = null
                clearColorFilter()
                setImageDrawable(resolveLauncherIconFast(app))
            }
            bindLauncherActions(this, app, icon)
        }
    }

    private inner class LauncherTileIconView : androidx.appcompat.widget.AppCompatImageView(this@MainActivity) {
        init {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = false
            clipToOutline = false
            background = null
            imageTintList = null
            alpha = 1f
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val requested = dp(customization.launcherIconSizeDp)
            val side = minOf(measuredWidth, measuredHeight, requested).coerceAtLeast(1)
            setMeasuredDimension(side, side)
        }
    }

    private fun roundedLauncherIconView(sizeDp: Int): ImageView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        clipToOutline = false
        background = null
        imageTintList = null
        alpha = 1f
        setPadding(dp(2), dp(2), dp(2), dp(2))
    }

            private fun bindLauncherActions(target: View, app: DesktopApp, launchAnchor: View) {
        var lastClickAt = 0L
        target.setOnClickListener {
            if (customization.doubleClickOpen) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastClickAt > 420L) {
                    lastClickAt = now
                    return@setOnClickListener
                }
                lastClickAt = 0L
            }
            openAppFromChrome(app, launchAnchor)

        }
        target.setOnLongClickListener {
            showLauncherItemMenu(app, target)
            true
        }
    }

    private fun showLauncherItemMenu(app: DesktopApp, anchor: View) {
        val builtIn = isHostedToolApp(app)
        val clone = app.userId != android.os.Process.myUid() / 100_000
        val items = mutableListOf<KotlinDesignActionMenu.Item>()
        items += KotlinDesignActionMenu.Item(1, if (app.instanceKey in pinnedDockIdentities) "从 Dock 移除" else "添加到 Dock", iconRes = R.drawable.ic_pin_24) { togglePinnedDockApp(app) }
        if (!builtIn) {
            items += KotlinDesignActionMenu.Item(5, getString(R.string.clone_create), iconRes = R.drawable.ic_copy_24) { createAppClone(app) }
            items += KotlinDesignActionMenu.Item(2, "重命名", iconRes = R.drawable.ic_edit_24) { renameLauncherApp(app) }
            if (!clone) {
                items += KotlinDesignActionMenu.Item(3, "更换图标", iconRes = R.drawable.ic_wallpaper_24) { pickLauncherIcon(app) }
                items += KotlinDesignActionMenu.Item(4, "卸载", iconRes = R.drawable.ic_delete_24, destructive = true) { uninstallLauncherApp(app) }
            }
        }
        KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER)
    }

    private fun createAppClone(app: DesktopApp) {
        val count = launcherRepository.cloneApps().count { it.packageName == app.packageName }
        val defaultLabel = getString(R.string.clone_default_name, launcherRecords[app.packageName]?.label ?: app.label, count + 1)
        val field = createDesktopMaterialTextField(this, getString(R.string.clone_name), defaultLabel)
        showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = getString(R.string.clone_create_title, app.label),
            message = getString(R.string.clone_create_message), content = field.layout,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("create", "创建", dismissAfterClick = false) { handle ->
                val label = field.input.text?.toString()?.trim().orEmpty().ifEmpty { defaultLabel }
                handle.setActionEnabled("create", false); handle.setActionEnabled("cancel", false)
                field.input.isEnabled = false
                DesktopFeedback.show(rootLayer, getString(R.string.clone_creating))
                appCloneController.create(app, label) { result ->
                        if (isFinishing || isDestroyed) return@create
                        handle.dismiss()
                        result.fold(onSuccess = { cloned ->
                            val originals = launchableAppsCache.orEmpty().filter { it.userId == android.os.Process.myUid() / 100_000 && !it.packageName.startsWith("io.github.androiddesktop.internal.") }
                            publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "clone-created")
                            openAppInDesktopWindow(cloned, null, builtIn = false)
                        }, onFailure = { error ->
                            showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                                title = getString(R.string.clone_create_failed), message = error.message,
                                positiveAction = DesktopMaterialDialogAction("close", "关闭"), preferredHeightDp = 320,
                            ))
                        })
                }
            }, preferredWidthDp = 460, preferredHeightDp = 380,
        ))
    }

    private fun showAppLaunchFailureDialog(app: DesktopApp) {
        showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "${app.label}应用启动失败",
                message = "Androiddesktop 无法创建该应用窗口。请检查特权授权或应用状态后重试。",
                positiveAction = DesktopMaterialDialogAction("close", "关闭"),
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
    }
    private fun renameLauncherApp(app: DesktopApp) {
        val field = createDesktopMaterialTextField(this, "名称", app.label)
        field.input.contentDescription = "重命名 ${app.label}"
        showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "重命名启动台项目",
                content = field.layout,
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("save", "保存") {
                    if (app.userId != android.os.Process.myUid() / 100_000) {
                        val name = field.input.text?.toString()?.trim().orEmpty().ifEmpty { app.label }
                        appCloneController.rename(app, name) { renamed ->
                                if (isFinishing || isDestroyed) return@rename
                                if (renamed.isSuccess) {
                                    val originals = launchableAppsCache.orEmpty().filter { it.userId == android.os.Process.myUid() / 100_000 && !it.packageName.startsWith("io.github.androiddesktop.internal.") }
                                    publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "clone-renamed")
                                } else DesktopFeedback.show(rootLayer, renamed.exceptionOrNull()?.message ?: "重命名失败", longDuration = true)
                        }
                        return@DesktopMaterialDialogAction
                    }
                    launcherRepository.setLabelOverride(app.packageName, field.input.text?.toString().orEmpty())
                    val record = launcherRecords[app.packageName]
                    if (record != null) publishLauncherSnapshot(
                        withInternalLauncherApps(launcherRecords.values.map(launcherRepository::appWithOverrides).sortedBy { it.label.lowercase() }),
                        launcherRecords,
                        "rename",
                    )
                },
                preferredWidthDp = 420,
                preferredHeightDp = 250,
            ),
        )
    }

    private fun pickLauncherIcon(app: DesktopApp) {
        pendingLauncherIconPackage = app.packageName
        launcherIconPicker.launch(arrayOf("image/*"))
    }

    private fun uninstallLauncherApp(app: DesktopApp) {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}")))
    }

    private fun ensureLauncherPanel() {
        if (::launcherPanel.isInitialized && launcherPanel.parent != null) return
        launcherPanel = buildLauncherPanel()
        rootLayer.addView(launcherPanel)
        applyDesktopSafeInsets()
        launchableAppsCache?.let { renderLauncherApps(it, launcherQuery) }

    }

    private fun buildToolsPanel(): View {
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
        applyDesktopSafeInsets()

    }

        private fun toggleToolsPanel(forceVisible: Boolean? = null) {
        val currentlyVisible = ::toolsPanel.isInitialized && toolsPanel.visibility == View.VISIBLE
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

    private fun buildScalePanel(): View {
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
            text("当前模式缩放", if (layoutMetrics.compactPhone) 16f else 18f, bold = true, color = Material3Tokens.OnSurface),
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
                "桌面与移动模式分别保存 DPI 和字号；Windows 桌面以 100% 逻辑像素为基准。",
                if (layoutMetrics.compactPhone) 9.5f else 10.5f,
                color = Material3Tokens.OnSurfaceVariant
            )
        )

        val current = GlobalUiScale.percent(this)
        val slider = Slider(this).apply {
            valueFrom = GlobalUiScale.range(this@MainActivity).first.toFloat()
            valueTo = GlobalUiScale.range(this@MainActivity).last.toFloat()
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
        presets.addView(smallButton("模式默认") {
            applyGlobalScale(GlobalUiScale.defaultPercent(this))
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
        applyDesktopSafeInsets()

    }

    private fun toggleScalePanel(forceVisible: Boolean? = null) {
        val currentlyVisible = ::scalePanel.isInitialized && scalePanel.visibility == View.VISIBLE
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

    private fun applyGlobalScale(requestedPercent: Int) {
        val current = GlobalUiScale.percent(this)
        val target = GlobalUiScale.setPercent(this, requestedPercent)
        if (target == current) {
            if (::scaleValueView.isInitialized) scaleValueView.text = GlobalUiScale.summary(this)
            return
        }
        applyDesktopCustomization(customization)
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
            val resumed = embeddedSessions.values.count { it.retryAfterCoreReady() }
            if (resumed > 0) {
                updateConsole("特权 CORE 已就绪 · 已继续启动 $resumed 个等待授权的应用窗口")
            }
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

    private fun ensureWirelessGuidePanel() {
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

    private fun applyRuntimeCustomization(value: DesktopCustomization) {
        applyUiDisplayProfile(GlobalUiScale.profile(platformContext, value.displayMode))
        requestedOrientation = if (value.lockLandscape) {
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

    @Suppress("DEPRECATION")
    private fun applyUiDisplayProfile(profile: GlobalUiScale.Profile) {
        val config = resources.configuration
        val before = android.util.DisplayMetrics().apply { setTo(appliedUiMetrics) }
        if (config.densityDpi != profile.densityDpi || config.fontScale != profile.fontScale) {
            resources.updateConfiguration(GlobalUiScale.configuration(platformContext, profile), resources.displayMetrics)
        }
        val densityChanged = before.densityDpi != resources.displayMetrics.densityDpi
        val fontScaleChanged = appliedUiFontScale != resources.configuration.fontScale
        if (::rootLayer.isInitialized && (densityChanged || fontScaleChanged)) {
            UiDpiUpdater.update(rootLayer, before, resources.displayMetrics, listOf(windowLayer))
            browserPanels.values.forEach { it.updateInactiveDisplayMetrics(before, resources.displayMetrics) }
            fileManagerPanels.values.forEach { it.updateInactiveDisplayMetrics(before, resources.displayMetrics) }
        }
        appliedUiMetrics.setTo(resources.displayMetrics)
        appliedUiFontScale = profile.fontScale
        appliedShellConfiguration = Configuration(resources.configuration)
        layoutMetricsCache = AdaptiveDesktopMetrics.from(this)
        embeddedSessions.values.forEach { it.updateDisplayProfile(profile.densityDpi, profile.fontScale) }
        if (densityChanged || fontScaleChanged) officePanels.values.forEach { it.refreshDisplayProfile() }
        if (densityChanged || fontScaleChanged) desktopAppWidgetController?.onConfigurationChanged()
        Log.i("AndroiddesktopScale", "profile=${profile.mode} density=${profile.densityDpi} fontScale=${profile.fontScale} activityRetained=true")
    }

    private fun applySystemBarVisibility(value: DesktopCustomization) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
            if (value.hideSystemStatusBar) {
                hide(WindowInsetsCompat.Type.statusBars())
            } else {
                show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        val profile = GlobalUiScale.profile(platformContext, customization.displayMode)
        val effective = GlobalUiScale.configuration(platformContext, profile)
        val changes = appliedShellConfiguration?.diff(effective) ?: -1
        // Dispatch the selected profile to children: global task font changes must not
        // reintroduce the profile captured when this Activity was first attached.
        applyUiDisplayProfile(profile)
        super.onConfigurationChanged(effective)
        layoutMetricsCache = AdaptiveDesktopMetrics.from(this)
        if (!::rootLayer.isInitialized || isFinishing || isDestroyed) return
        Log.i("AndroiddesktopScale", "configuration mode=${customization.displayMode} incomingDpi=${newConfig.densityDpi} incomingFont=${newConfig.fontScale} effectiveDpi=${profile.densityDpi} effectiveFont=${profile.fontScale} reflow=${changes != 0}")
        if (changes == 0) return

        val startMenuWasVisible = startMenuPanel?.visibility == View.VISIBLE
        rebuildDesktopChrome()
        restoreTransientSurfaceImmediately(startMenuPanel, startMenuWasVisible)
        rebuildAdaptiveTransientSurfaces()
        applyDesktopSafeInsets()
        ViewCompat.requestApplyInsets(rootLayer)
        if (::windowLayer.isInitialized) {
            windowLayer.post {
                if (!isFinishing && !isDestroyed) applyWindowManagementMode(animated = false)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applySystemBarVisibility(customization)
            scheduleShizukuCoreRecovery("window-focus-regained")
            scheduleDockLiveRefresh(dockMinimizedThumbs.isNotEmpty())
        }
    }

    private fun onWallpaperMonetSeedChanged(seedArgb: Int) {
        if (customization.wallpaperColorSeedArgb == seedArgb) return
        customization = customization.copy(wallpaperColorSeedArgb = seedArgb)
        customizationStore.save(customization)
        if (customization.colorSource != DesktopColorSource.Wallpaper || wallpaperThemeRecreatePosted || isFinishing || isDestroyed) return
        wallpaperThemeRecreatePosted = true
        rootLayer.post {
            if (!isFinishing && !isDestroyed) recreate()
        }
    }

    private fun applyDesktopCustomization(updated: DesktopCustomization) {
        val profile = GlobalUiScale.profile(platformContext, updated.displayMode)
        if (::rootLayer.isInitialized && (appliedUiMetrics.densityDpi != profile.densityDpi || appliedUiFontScale != profile.fontScale)) {
            displayModeTransition.change { applyUiDisplayProfile(profile); applyDesktopCustomizationNow(updated) }
        } else {
            // A newer change can return to the currently applied profile while an
            // older PixelCopy request is still pending. Invalidate that old apply.
            if (::rootLayer.isInitialized) displayModeTransition.dispose()
            applyDesktopCustomizationNow(updated)
        }
    }

    private fun applyDesktopCustomizationNow(updated: DesktopCustomization) {
        val previous = customization
        val colorSchemeChanged = previous.themeMode != updated.themeMode ||
            previous.colorSource != updated.colorSource ||
            (updated.colorSource == DesktopColorSource.Custom && previous.customColorSeedArgb != updated.customColorSeedArgb)
                        val displayModeChanged = previous.displayMode != updated.displayMode
        val windowModeChanged = previous.windowMode != updated.windowMode
        val wallpaperChanged = previous.wallpaperMode != updated.wallpaperMode ||
            previous.wallpaperUris != updated.wallpaperUris ||
            previous.wallpaperUrl != updated.wallpaperUrl ||
            previous.wallpaperRefreshMinutes != updated.wallpaperRefreshMinutes ||
            previous.wallpaperCrossfadeMs != updated.wallpaperCrossfadeMs
                val launcherChanged = previous.launcherPresentation != updated.launcherPresentation ||
            previous.launcherLayoutMode != updated.launcherLayoutMode ||
            previous.launcherColumns != updated.launcherColumns ||
            previous.launcherRows != updated.launcherRows ||
            previous.launcherIconSizeDp != updated.launcherIconSizeDp ||
            previous.launcherShowLabels != updated.launcherShowLabels ||
            previous.launcherSurfaceStyle != updated.launcherSurfaceStyle ||
            previous.launcherBlurRadiusDp != updated.launcherBlurRadiusDp ||
            previous.launcherWindowWidthDp != updated.launcherWindowWidthDp ||
            previous.launcherWindowHeightDp != updated.launcherWindowHeightDp
        val launcherWasVisible = launcherChanged && ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE
        val launcherPageBeforeRebuild = if (launcherChanged && ::launcherPager.isInitialized) launcherPager.currentItem else 0
        val launcherListPositionBeforeRebuild = if (launcherChanged && ::launcherList.isInitialized) launcherList.firstVisiblePosition else 0
        val desktopGridChanged = previous.desktopColumns != updated.desktopColumns ||
            previous.desktopRows != updated.desktopRows
        // 全图标纯色模式：所有图标解析器读同一个全局开关，切换后由下方 post 重刷一遍图标。
        val iconStyleChanged = MonochromeIconTint.setEnabled(updated.monochromeIcons) ||
            previous.monochromeIcons != updated.monochromeIcons
        customization = updated
        if (displayModeChanged) {
            if (::desktopItemHost.isInitialized) {
                desktopItemHost.switchProfile(desktopItemProfile(updated.displayMode))
            }
            if (updated.displayMode == DesktopDisplayMode.Desktop) {
                rootLayer.post { requestDesktopModeAuthorization() }
            } else {
                toggleWirelessGuide(false, refresh = false)
                updateCoreStatusUi(true, getString(R.string.android_desktop_core_not_required), "ANDROID")
            }
        }
        if (windowModeChanged) {
            niriManager.setAllFloating(updated.windowMode == DesktopWindowMode.Freeform)
        }
        if (colorSchemeChanged) wallpaperThemeRecreatePosted = true
        applyRuntimeCustomization(updated)
        if (workspaceStarted) syncCoreWorkspaceVisibility()
        if (wallpaperChanged && ::wallpaperController.isInitialized) {
            wallpaperController.apply(updated)
        }
        if (colorSchemeChanged) {
            recreate()
            return
        }
        rootLayer.post {
            rebuildDesktopChrome()
            applyWindowManagementMode(animated = true)
            if (iconStyleChanged) {
                iconCache.clear()
                launcherIconLoadsInFlight.clear()
                scheduleLauncherIconRefresh()
            }
            if (desktopGridChanged && ::desktopItemHost.isInitialized) {
                desktopItemHost.applyGrid()
            }
                        if (launcherChanged) {
                launcherRenderedGeneration = -1
                launcherRenderedQuery = ""
                if (::launcherPanel.isInitialized && launcherPanel.parent === rootLayer) {
                    rootLayer.removeView(launcherPanel)
                }
                ensureLauncherPanel()
                if (::launcherPager.isInitialized && launcherPagedAdapter.itemCount > 0) {
                    launcherPager.setCurrentItem(
                        launcherPageBeforeRebuild.coerceIn(0, launcherPagedAdapter.itemCount - 1),
                        false,
                    )
                }
                if (::launcherList.isInitialized && launcherListAdapter.count > 0) {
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

    private fun pickDesktopWallpaper() {
        wallpaperPicker.launch(arrayOf("image/*"))
    }
    private fun addWindow(
        app: DesktopApp,
        mode: DisplayMode,
        note: String,
        allowDuplicate: Boolean = false,
        browserInitialTab: BrowserTabTransfer? = null,
        launchOriginRect: RectF? = null,
        fileInitialTab: FileTabTransfer? = null,
        officeInitial: OfficeSource? = null,
        officeCreate: String? = null,
        mediaInitial: Pair<Uri, String>? = null,
    ) {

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
                    if (columnViews.containsKey(id) && id !in closingWindowIds) {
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
        val cascadeIndex = columnViews.size
        val initialBounds = defaultInitialFloatingBounds(app, cascadeIndex)
        val state = niriManager.addWindow(
            id = id,
            app = app,
            initialFloatingBounds = initialBounds,
            openFloating = customization.windowMode == DesktopWindowMode.Freeform,
            width = if (customization.windowMode == DesktopWindowMode.Rules) NiriColumnWidth.Half else null,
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
        val view = buildColumnView(window)
        attachManagedWindow(id, view, initialBounds)

        refreshDockApps()
        // Opening motion cancels bounds motion, so settle this new frame before animating its entrance.
        applyWorkspaceState(state, openingWindowId = id)
        animateWindowOpen(view, launchOriginRect)

        updateConsole(
            when {
                builtInSettings -> "== 设置 ==\nwindowId=$id\nDock / DockFinder / Start menu / taskbar customization\n\n${niriManager.describe()}"
                                builtInFiles -> "== 文件管理器 ==\nwindowId=$id\nAndroid/data backend=Shizuku/Sui restricted user-service\n\n${niriManager.describe()}"
                builtInBrowser -> "== 浏览器 ==\nwindowId=$id\nAndroid system WebView · native home · isolated tabs\n\n${niriManager.describe()}"
                else -> corePlanner.sessionBlueprint(app.packageName, initialBounds) + "\n" + niriManager.describe()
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
        if (isSettingsApp(window.app)) {
            val panel = DesktopSettingsPanel(
                context = this,
                store = customizationStore,
                                onCustomizationChanged = { updated -> applyDesktopCustomization(updated) },
                                onPickWallpaper = { pickDesktopWallpaper() },
                onAddDesktopWidget = { type -> desktopWidgetHost.add(type) },
                onShowAppWidgetPicker = { desktopAppWidgetController?.showPicker() },
                shortcutStore = shortcutStore,
                onShortcutsChanged = {
                    shortcuts = shortcutStore.load()
                    rebuildDesktopChrome()
                },
                dialogHost = this,
                onManageFileApplications = { fileApplicationRouter.showSettings() },
            )
            settingsPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (isFileManagerApp(window.app)) {
            val panel = TabbedFileManagerPanel(
                activity = this,
                controller = fileManagerController,
                dialogHost = this,
                initialTab = pendingFileTabs.remove(window.id),
                onDetachTab = { transfer ->
                    addWindow(app = fileManagerApp(), mode = DisplayMode.PlaceholderSurface,
                        note = "文件标签拖出窗口", allowDuplicate = true, fileInitialTab = transfer,
                        launchOriginRect = launchOriginInRoot(transfer.launchOriginRect))
                },
                onCloseWindow = { removeColumn(window.id) },
                onMessage = { message -> updateConsole(message) },
                onOpenFile = ::openFileDocument,
            )
            fileManagerPanels[window.id] = panel
            surface.addView(
                panel,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
                } else if (isBrowserApp(window.app)) {
            val panel = AndroidDesktopBrowserPanel(
                context = this,
                dialogHost = this,
                onOpenDownloadedFile = { file -> fileApplicationRouter.open(file.uri, file.fileName, file.mimeType) },
                initialTab = pendingBrowserTabs.remove(window.id),
                onDetachTab = { snapshot ->
                    addWindow(
                        app = browserApp(),
                        mode = DisplayMode.PlaceholderSurface,
                        note = "浏览器标签拖出窗口",
                        allowDuplicate = true,
                        browserInitialTab = snapshot,
                        launchOriginRect = launchOriginInRoot(snapshot.launchOriginRect),
                    )
                },
                onOpenNewWindow = {
                    addWindow(
                        app = browserApp(),
                        mode = DisplayMode.PlaceholderSurface,
                        note = "浏览器新窗口",
                        allowDuplicate = true,
                    )
                },
                onCloseWindow = { removeColumn(window.id) },
                onStatus = { message -> updateConsole(message) },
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
            val panel = if (source == null) MediaStartPanel(this, kind) {
                officeFilePicker.open("打开${mediaApp(kind).label}", kind.extensions) { selected -> openBuiltinMedia(kind, selected.uri, selected.title) }
            } else BuiltinMediaPanels.create(this, this, source.first, source.second, kind,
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
        } else if (targetPackage.isNotEmpty()) {
            val route = effectiveWindowRoute()
            var launchFailurePresented = false
            val displayProfile = GlobalUiScale.profile(platformContext, customization.displayMode)
            val embedded = EmbeddedAppSurfaceView(this, targetPackage, route, customization.privilegeChannel, window.app.userId,
                initialDensityDpi = displayProfile.densityDpi, initialFontScale = displayProfile.fontScale) { state ->
                Log.i("AndroiddesktopRoute", "embedded windowId=${window.id} target=$targetPackage route=$route displayId=${state.displayId ?: -1} core=${state.coreConnected} launched=${state.launched} terminal=${state.terminalFailure} message=${state.message.take(480)}")
                if (state.launched && ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE) {
                    toggleLauncher(false)
                }
                if (state.terminalFailure && !launchFailurePresented) {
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
            embeddedSessions[window.id] = embedded
            surface.addView(
                embedded,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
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

    override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
        val handle = DesktopMaterialDialogHandle()
        val content = buildDesktopMaterialDialogContent(this, spec, handle)
        val ownerId = niriManager.snapshot().windows.firstOrNull { it.focused }?.windowId
        val id = windowSeq++
        val app = DesktopApp(
            label = spec.title.toString(),
            packageName = "$internalDialogPackagePrefix.$id",
            glyph = "▣",
            description = "Material 3 弹窗窗口",
        )
        val finalBounds = DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            inset = dp(12),
            preferredWidth = dp(spec.preferredWidthDp),
            preferredHeight = dp(spec.preferredHeightDp),
            cascadeIndex = columnViews.size,
            cascadeStep = dp(10),
        )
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
            title = app.label,
            icon = resolveLauncherIconFast(app),
            chromeStyle = customization.windowChromeStyle,
            titleBarHeightDp = customization.windowTitleBarHeightDp,
        ).apply {
            tag = id
            setContent(content)
        }

        attachManagedWindow(id, frame, finalBounds)
        spec.onDismiss?.let { desktopDialogDismissCallbacks[id] = it }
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
            if (niriManager.snapshot().windows.firstOrNull { it.windowId == windowId }?.floating == true) {
                niriManager.updateBounds(windowId, bounds)
            }

                },
        onMoveFinished = { windowId, bounds -> snapWindowAfterMove(windowId, bounds) },
        onResizeFinished = { windowId, _ -> finishWindowResize(windowId) },
        windowActionItems = ::buildWindowActionItems,
        title = windowApps[id]?.label.orEmpty(),
        icon = windowApps[id]?.let(::resolveLauncherIconFast),
        chromeStyle = if (desktopWindowModeActive()) DesktopWindowChromeStyle.TitleBar else customization.windowChromeStyle,
        titleBarHeightDp = customization.windowTitleBarHeightDp,
    ).apply {
        tag = id
        setContent(content)
    }

    private fun attachManagedWindow(id: Int, frame: BorderlessDesktopWindow, initialBounds: Rect) {
        columnViews[id] = frame
        windowLayer.addView(
            frame,
            FrameLayout.LayoutParams(initialBounds.width(), initialBounds.height()).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                leftMargin = initialBounds.left
                topMargin = initialBounds.top
            },
        )
        frame.applyWindowBounds(initialBounds, notify = false)
    }

    private fun defaultInitialFloatingBounds(app: DesktopApp, index: Int): Rect = when {
        isSettingsApp(app) -> DesktopCoreNative.defaultCenteredWindowBounds(
            parentWidth = windowLayer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            parentHeight = windowLayer.height.takeIf { it > 0 }
                ?: (resources.displayMetrics.heightPixels - dp(layoutMetrics.dockHeightDp + 64)).coerceAtLeast(dp(240)),
            inset = dp(8),
            preferredWidth = dp(if (layoutMetrics.compactPhone) 760 else 900),
            preferredHeight = dp(if (layoutMetrics.compactPhone) 440 else 560),
            cascadeIndex = index,
            cascadeStep = dp(12),
        )
                isFileManagerApp(app) -> defaultFileManagerWindowBounds(index)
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
        else -> defaultLandscapeWindowBounds(index)
    }
    private fun defaultLandscapeWindowBounds(index: Int): Rect {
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
        private fun finishWindowResize(id: Int) {
        if (customization.windowMode != DesktopWindowMode.Rules) return
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        if (frame.fullscreen) return
        if (niriManager.snapshot().windows.firstOrNull { it.windowId == id }?.floating == false) {
            niriManager.updateBounds(id, frame.currentBounds())
        }
        applyWindowManagementMode(animated = true)
    }

    private fun snapWindowAfterMove(id: Int, bounds: Rect) {
        if (!customization.windowSnappingEnabled || customization.windowMode != DesktopWindowMode.Freeform) return
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        val parentWidth = windowLayer.width.takeIf { it > 0 } ?: return
        val parentHeight = windowLayer.height.takeIf { it > 0 } ?: return
        val target = DesktopCoreNative.snapWindowTarget(bounds, parentWidth, parentHeight, dp(28)) ?: return
        when (target.kind) {
            DesktopCoreNative.WINDOW_SNAP_FULLSCREEN -> {
                if (!frame.fullscreen) fullscreenRestoreBounds[id] = Rect(bounds)
                frame.setFullscreenState(true)
            }
            DesktopCoreNative.WINDOW_SNAP_LEFT,
            DesktopCoreNative.WINDOW_SNAP_RIGHT -> {
                frame.setFullscreenState(false)
                fullscreenRestoreBounds.remove(id)
            }
            else -> error("Unknown Rust snap target kind: ${target.kind}")
        }
        frame.applyWindowBounds(target.bounds)
    }
    private fun defaultFileManagerWindowBounds(index: Int): Rect {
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
    /**
     * 存储用的枚举顺序（Suck/Genie/Scale）和 Rust 网格常量（Genie=0/Scale=1/Suck=2）不是同一个顺序，
     * 必须显式映射，不能直接传 ordinal。
     */
    private fun dockMinimizeMeshEffect(effect: DesktopDockMinimizeEffect): Int = when (effect) {
        DesktopDockMinimizeEffect.Genie -> 0
        DesktopDockMinimizeEffect.Scale -> 1
        DesktopDockMinimizeEffect.Suck -> 2
    }

    private fun minimizeWindow(id: Int) {
        if (id in closingWindowIds) return
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
        if (!minimizedWindowIds.add(id)) return
        val generation = NiriWindowMotion.cancelWindowMotion(frame)
        frame.dismissActionMenu()
        val animateToDock = customization.dockMinimizeToDock && customization.dockMinimizeAnimationEnabled && !AppMotion.reducedMotion(this)
        val geometry = dockGeometry()
        val previewHeight = geometry.iconSizePx.coerceAtLeast(dp(24))
        val previewWidth = (previewHeight * 1.62f).roundToInt().coerceAtLeast(dp(32))
        val captureScale = if (animateToDock) null else NiriWindowMotion.minimizePreviewScale(frame, previewWidth, previewHeight)
        NiriWindowMotion.captureForMinimize(frame, generation, captureScale) { captured ->
            if (id !in minimizedWindowIds || id in closingWindowIds || frame.parent !== windowLayer ||
                columnViews[id] !== frame || !NiriWindowMotion.isCurrentOperation(frame, generation)) return@captureForMinimize
            embeddedSessions[id]?.setForeground(false, immediate = true)
            browserPanels[id]?.setForeground(false)
            officePanels[id]?.setForeground(false)
            mediaPanels[id]?.setForeground(false)
            applyWorkspaceState(niriManager.snapshot())
            dockMinimizedThumbs[id]?.let { bindDockPreview(id, it) }
            if (!animateToDock) {
                frame.visibility = View.GONE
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
                ) {
                    if (id !in minimizedWindowIds || frame.parent !== windowLayer) return@minimizeToDock
                    frame.visibility = View.GONE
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

    private fun toggleFullscreenWindow(id: Int) {
        val frame = columnViews[id] as? BorderlessDesktopWindow ?: return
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

    private fun focusColumn(id: Int, restoreOrigin: RectF? = null) {
        if (id in closingWindowIds) return
        val view = columnViews[id] ?: return
        val restoring = id in minimizedWindowIds
        val wasStillVisible = restoring && view.visibility == View.VISIBLE
        if (!restoring && niriManager.isFocused(id)) {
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
        applyWorkspaceState(niriManager.focusWindow(id))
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
                    )
                }
            }
        }
    }

    private fun removeColumn(id: Int) {
        officePanels[id]?.let { panel -> panel.confirmClose { closeColumnConfirmed(id) }; return }
        mediaPanels[id]?.let { panel -> if(panel.hasUnsavedChanges) { panel.confirmClose { closeColumnConfirmed(id) }; return } }
        closeColumnConfirmed(id)
    }

    private fun closeColumnConfirmed(id: Int) {
        if (!closingWindowIds.add(id)) return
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

    private fun removeColumnImmediate(id: Int) {
        desktopFileDropController.releaseWindow(id)
        if (wirelessGuideWindowId == id) {
            wirelessGuidePanel?.dispose()
            wirelessGuidePanel = null
            wirelessGuideWindowId = null
        }
                fileManagerPanels.remove(id)?.dispose()
        settingsPanels.remove(id)
        browserPanels.remove(id)?.dispose()
        officePanels.remove(id)?.dispose()
        officeSourceKeys.remove(id)
        mediaPanels.remove(id)?.dispose()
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
        windowApps.remove(id)
        desktopWindows.remove(id)
        minimizedWindowIds.remove(id)
        closingWindowIds.remove(id)
        fullscreenRestoreBounds.remove(id)
        desktopDialogDismissCallbacks.remove(id)?.invoke()
        refreshDockApps()
        applyWorkspaceState(niriManager.removeWindow(id))
        updateConsole(niriManager.describe())
    }

    private fun applyWorkspaceState(state: NiriWorkspaceState, openingWindowId: Int? = null) {
        if (!::windowLayer.isInitialized) return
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
        laidOut.windows.forEach { window ->
            embeddedSessions[window.windowId]?.setForeground(window.focused && window.windowId !in minimizedWindowIds)
            browserPanels[window.windowId]?.setForeground(window.focused && window.windowId !in minimizedWindowIds)
            officePanels[window.windowId]?.setForeground(window.focused && window.windowId !in minimizedWindowIds)
            mediaPanels[window.windowId]?.setForeground(window.focused && window.windowId !in minimizedWindowIds)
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
        applyWindowLayout(laidOut, animated = true, immediateWindowId = openingWindowId)
        refreshDockApps()
    }

    private fun applyWindowManagementMode(animated: Boolean = false, immediateWindowId: Int? = null) {
        if (!::windowLayer.isInitialized) return
        if (windowLayer.width <= 0 || windowLayer.height <= 0) {
            applyWorkspaceState(niriManager.snapshot(), immediateWindowId)
            return
        }
        applyWindowLayout(layoutWorkspace(niriManager.snapshot()), animated, immediateWindowId)
    }

    private fun layoutWorkspace(state: NiriWorkspaceState): NiriWorkspaceState {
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

    private fun applyWindowLayout(
        state: NiriWorkspaceState,
        animated: Boolean,
        immediateWindowId: Int? = null,
    ) {
        val visible = state.windows.filter { window ->
            window.windowId !in minimizedWindowIds &&
                window.windowId !in closingWindowIds &&
                columnViews[window.windowId]?.visibility == View.VISIBLE
        }
        if (visible.isEmpty()) return
        val tiled = visible.filterNot { it.floating }
        val floating = visible.filter { it.floating }
        tiled.forEach { window ->
            val frame = columnViews[window.windowId] as? BorderlessDesktopWindow ?: return@forEach
            frame.setFreeformEnabled(false)
            if (frame.fullscreen) return@forEach
            val from = frame.currentBounds()
            if (animated && window.windowId != immediateWindowId && !AppMotion.reducedMotion(this)) {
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
            if (!frame.fullscreen) {
                if (!NiriWindowMotion.retargetOpeningBounds(frame, window.bounds) { frame.applyWindowBounds(it, notify = false) }) {
                    NiriWindowMotion.cancelBounds(frame)
                    frame.applyWindowBounds(window.bounds, notify = false)
                }
            }
        }
        applyWindowStacking(state)
    }

    private fun applyWindowStacking(state: NiriWorkspaceState) {
        val visible = state.windows.filter {
            it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds &&
                columnViews[it.windowId]?.visibility == View.VISIBLE
        }
        val ordinary = visible.filterNot { it.app.packageName.startsWith(internalDialogPackagePrefix) }
        val dialogs = visible.filter { it.app.packageName.startsWith(internalDialogPackagePrefix) }
        val ordered = (ordinary.filterNot { it.focused } + ordinary.filter { it.focused } +
            dialogs.filterNot { it.focused } + dialogs.filter { it.focused })
            .mapNotNull { columnViews[it.windowId] }
        val indices = ordered.map(windowLayer::indexOfChild)
        if (indices.zipWithNext().any { (a, b) -> a > b }) {
            ordered.forEach(View::bringToFront)
        }
    }
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || event.keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            dockShiftSlowMinimize = event.action == KeyEvent.ACTION_DOWN
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && hasDismissibleDesktopOverlay()) {
            if (event.action == KeyEvent.ACTION_UP) dismissTopmostDesktopOverlay()
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        val action = DesktopShortcutAction.entries.firstOrNull { shortcutMatches(it, event) }
        if (action != null && executeDesktopAction(action)) return true
        return super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------------ 启动引导

    private fun maybeShowOnboarding() {
        if (onboardingPrefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)) return
        if (isFinishing || isDestroyed) return
        if (!::rootLayer.isInitialized || onboardingOverlay.isShowing()) return
        onboardingOverlay.show()
    }

    override val onboardingActivity: Activity get() = this
    override val onboardingRootLayer: FrameLayout get() = rootLayer
    override val onboardingBlurTarget: BlurTarget?
        get() = if (::desktopBlurTarget.isInitialized) desktopBlurTarget else null
    override val onboardingAnchor: View? get() = dockLauncherIcon
    override val onboardingSelectedMode: DesktopDisplayMode
        get() = pendingOnboardingDisplayMode ?: customization.displayMode

    /**
     * 引导里只记录选择，不立刻 [applyDesktopCustomization] —— 否则还没退出引导，
     * 桌面模式的授权引导与 CORE 探测就会在面板底下弹出来。
     */
    override fun onboardingSelectDisplayMode(mode: DesktopDisplayMode) {
        if (onboardingSelectedMode == mode) return
        pendingOnboardingDisplayMode = mode
        customizationStore.save(customization.copy(displayMode = mode))
        Log.i("AndroiddesktopOnboarding", "persistDefaultMode mode=$mode")
    }

    override fun onboardingMarkComplete() {
        onboardingPrefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        val selected = pendingOnboardingDisplayMode ?: customization.displayMode
        pendingOnboardingDisplayMode = null
        applyDesktopCustomization(customization.copy(displayMode = selected))
    }

    private fun hasDismissibleDesktopOverlay(): Boolean =
        onboardingOverlay.isShowing() ||
            voyageWorkbench?.isOpen() == true ||
            (::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE) ||
            (::toolsPanel.isInitialized && toolsPanel.visibility == View.VISIBLE) ||
            (::scalePanel.isInitialized && scalePanel.visibility == View.VISIBLE) ||
            (::consolePanel.isInitialized && consolePanel.visibility == View.VISIBLE) ||
            startMenuPanel?.visibility == View.VISIBLE

    private fun dismissTopmostDesktopOverlay(): Boolean {
        when {
            onboardingOverlay.isShowing() -> onboardingOverlay.back()
            voyageWorkbench?.isOpen() == true -> voyageWorkbench?.close()
            ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE -> toggleLauncher(false)
            ::toolsPanel.isInitialized && toolsPanel.visibility == View.VISIBLE -> toggleToolsPanel(false)
            ::scalePanel.isInitialized && scalePanel.visibility == View.VISIBLE -> toggleScalePanel(false)
            ::consolePanel.isInitialized && consolePanel.visibility == View.VISIBLE -> toggleConsolePanel(false)
            startMenuPanel?.visibility == View.VISIBLE -> toggleStartMenu(false)
            else -> return false
        }
        return true
    }

    private fun buildWindowActionItems(windowId: Int): List<KotlinDesignActionMenu.Item> {
        if (windowId in minimizedWindowIds || windowId in closingWindowIds) return emptyList()

        val window = niriManager.snapshot().windows.firstOrNull { it.windowId == windowId }
        val tiledActionsEnabled = window?.floating == false &&
            (columnViews[windowId] as? BorderlessDesktopWindow)?.fullscreen != true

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
            actionItem(DesktopShortcutAction.FocusPrevious),
            actionItem(DesktopShortcutAction.FocusNext),
            actionItem(DesktopShortcutAction.FocusUp),
            actionItem(DesktopShortcutAction.FocusDown),
            actionItem(DesktopShortcutAction.SwitchFloatingTilingFocus),
        )
        val moveItems = listOf(
            actionItem(DesktopShortcutAction.MovePrevious, tiledOnly = true),
            actionItem(DesktopShortcutAction.MoveNext, tiledOnly = true),
            actionItem(DesktopShortcutAction.MoveUp, tiledOnly = true),
            actionItem(DesktopShortcutAction.MoveDown, tiledOnly = true),
            KotlinDesignActionMenu.Item(
                id = 20_001,
                label = getString(R.string.window_action_consume_left),
                iconRes = R.drawable.ic_flip_24,
                enabled = tiledActionsEnabled,
                onInvoke = { consumeWindowColumn(windowId, NiriDirection.Left) },
            ),
            KotlinDesignActionMenu.Item(
                id = 20_002,
                label = getString(R.string.window_action_consume_right),
                iconRes = R.drawable.ic_flip_24,
                enabled = tiledActionsEnabled,
                onInvoke = { consumeWindowColumn(windowId, NiriDirection.Right) },
            ),
        )
        val widthItems = listOf(
            DesktopShortcutAction.ColumnThird,
            DesktopShortcutAction.ColumnHalf,
            DesktopShortcutAction.ColumnTwoThirds,
            DesktopShortcutAction.ColumnFull,
        ).map { actionItem(it, tiledOnly = true) }
        val heightItems = listOf(
            DesktopShortcutAction.HeightThird,
            DesktopShortcutAction.HeightHalf,
            DesktopShortcutAction.HeightTwoThirds,
            DesktopShortcutAction.HeightFull,
        ).map { actionItem(it, tiledOnly = true) }

        return listOf(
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
                enabled = tiledActionsEnabled,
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
            actionItem(DesktopShortcutAction.ToggleFloating).copy(groupId = 5),
        )
    }

    private fun shortcutLabel(action: DesktopShortcutAction): String =
        (shortcuts[action] ?: shortcutStore.defaultFor(action)).displayLabel()

    private fun executeDesktopAction(
        action: DesktopShortcutAction,
        targetWindowId: Int? = null,
    ): Boolean {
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
            if (before.focusedWindowId != targetId) niriManager.focusWindow(targetId)
        }
        val next = when (action) {
            DesktopShortcutAction.FocusPrevious -> niriManager.focus(NiriDirection.Left)
            DesktopShortcutAction.FocusNext -> niriManager.focus(NiriDirection.Right)
            DesktopShortcutAction.FocusUp -> niriManager.focus(NiriDirection.Up)
            DesktopShortcutAction.FocusDown -> niriManager.focus(NiriDirection.Down)
            DesktopShortcutAction.MovePrevious -> niriManager.move(NiriDirection.Left)
            DesktopShortcutAction.MoveNext -> niriManager.move(NiriDirection.Right)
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
        }
        applyWorkspaceState(next)
        return true
    }

    private fun requiresTiledWindow(action: DesktopShortcutAction): Boolean = when (action) {
        DesktopShortcutAction.MovePrevious,
        DesktopShortcutAction.MoveNext,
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

    private fun consumeWindowColumn(windowId: Int, direction: NiriDirection) {
        if (windowId in minimizedWindowIds || windowId in closingWindowIds) return
        val state = niriManager.snapshot()
        val window = state.windows.firstOrNull { it.windowId == windowId } ?: return
        if (window.floating || (columnViews[windowId] as? BorderlessDesktopWindow)?.fullscreen == true) return
        if (state.focusedWindowId != windowId) niriManager.focusWindow(windowId)
        applyWorkspaceState(niriManager.consume(direction))
    }

    private fun shortcutMatches(action: DesktopShortcutAction, event: KeyEvent): Boolean =
        (shortcuts[action] ?: shortcutStore.defaultFor(action)).matches(event)
        private fun toggleLauncher(forceVisible: Boolean? = null) {
        val started = SystemClock.elapsedRealtimeNanos()
        val currentlyVisible = ::launcherPanel.isInitialized && launcherPanel.visibility == View.VISIBLE
        val show = forceVisible ?: !currentlyVisible
        if (show) {
            ensureLauncherPanel()
            launcherPanel.bringToFront()
            Log.i("AndroiddesktopLauncher", "zOrderOnShow index=${rootLayer.indexOfChild(launcherPanel)} childCount=${rootLayer.childCount}")
            toggleStartMenu(false)
            toggleToolsPanel(false)
            toggleScalePanel(false)
            toggleConsolePanel(false)
            refreshLauncherApps(launcherSearchInput.text?.toString().orEmpty())
            applyLauncherBlur(true)
            if (customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen) {
                launcherChromeSuppressed = true
                setDesktopChromeSuppressed(true)
            }
                        AppMotion.showLaunchpad(launcherPanel)
            animateLauncherContentIn()

            launcherPanel.postOnAnimation {
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                Log.i("AndroiddesktopPerf", "launcherFirstVisibleFrameMs=${"%.2f".format(elapsedMs)} cached=${launchableAppsCache != null}")
                launcherPanel.postDelayed({
                    if (customization.launcherLayoutMode == DesktopLauncherLayoutMode.AlphabeticalList && ::launcherAlphabetScroll.isInitialized) {
                        val location = IntArray(2)
                        launcherAlphabetScroll.getLocationOnScreen(location)
                        val itemHeight = launcherAlphabetNav.getChildAt(0)?.height ?: 0
                        Log.i(
                            "AndroiddesktopLauncher",
                            "alphabetNav x=${location[0]} y=${location[1]} width=${launcherAlphabetScroll.width} height=${launcherAlphabetScroll.height} itemHeight=$itemHeight count=${launcherAlphabetNav.childCount}",
                        )
                    }
                }, 220L)
            }
        } else if (currentlyVisible) {
            restoreDesktopChromeAfterLauncher()
            AppMotion.hideLaunchpad(launcherPanel) { applyLauncherBlur(false) }
        } else if (!show) {
            restoreDesktopChromeAfterLauncher()
            applyLauncherBlur(false)
        }
    }

    private fun restoreDesktopChromeAfterLauncher() {
        if (!launcherChromeSuppressed) return
        launcherChromeSuppressed = false
        if (voyageWorkbench?.isOpen() != true) setDesktopChromeSuppressed(false)
    }

    private fun applyLauncherBlur(enabled: Boolean) {
        if (!::desktopBlurTarget.isInitialized) return

        launcherBlurAnimator?.cancel()
        launcherBlurAnimator = null
        launcherChromeBlurAnimator?.cancel()
        launcherChromeBlurAnimator = null
        val launcherStyle = customization.launcherSurfaceStyle
        val wantsBlur = enabled &&
            launcherStyle != DesktopSurfaceStyle.Transparent &&
            launcherStyle != DesktopSurfaceStyle.Solid
        // 顶栏 / Dock 是 desktopBlurTarget 的兄弟视图，必须单独模糊，否则会锐利地浮在模糊背板之上。
        refreshLauncherBlurChromeViews()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            desktopBlurTarget.alpha = if (wantsBlur) 0.90f else 1f
            applyLauncherChromeBlur(null, if (wantsBlur) 0.90f else 1f)
            return
        }
        if (!wantsBlur) {
            desktopBlurTarget.setRenderEffect(null)
            desktopBlurTarget.alpha = 1f
            applyLauncherChromeBlur(null, 1f)
            return
        }
        val styleScale = if (launcherStyle == DesktopSurfaceStyle.Acrylic) 1.35f else 1f
        val radius = (dp(customization.launcherBlurRadiusDp).toFloat() * styleScale).coerceAtLeast(1f)
        desktopBlurTarget.alpha = 1f
        desktopBlurTarget.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        val chromeTargetAlpha = if (launcherStyle == DesktopSurfaceStyle.Acrylic) 0.92f else 0.94f
        if (AppMotion.reducedMotion(this)) {
            applyLauncherChromeBlur(radius, chromeTargetAlpha)
            return
        }
        // 与背板同节奏地渐入，避免开关启动台时顶栏“瞬间糊掉”。
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = AppMotion.duration(this@MainActivity, 220L)
            interpolator = MotionTokens.EaseOut
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                applyLauncherChromeBlur(radius * fraction, 1f - (1f - chromeTargetAlpha) * fraction)
            }
        }
        launcherChromeBlurAnimator = animator
        animator.start()
    }
    private fun animateLauncherContentIn() {
        if (!::launcherContentHost.isInitialized) return
        val host = launcherContentHost
        host.animate().cancel()
        if (AppMotion.reducedMotion(this)) {
            host.alpha = 1f
            host.scaleX = 1f
            host.scaleY = 1f
            return
        }
        host.alpha = 0f
        host.scaleX = 1.10f
        host.scaleY = 1.10f
        host.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(72L)
            .setDuration(210L)
            .setInterpolator(MotionTokens.EaseOut)
            .withLayer()
            .start()
    }
    private fun showCoreSessionContract() {
        val targetPackage = lastTargetPackage
        updateConsole(corePlanner.sessionBlueprint(targetPackage, Rect(dp(80), dp(80), dp(920), dp(720))) + "\n" + niriManager.describe())
    }

                private fun showPerformanceSnapshot() {
        val sessionCount = embeddedSessions.size
        val sessions = embeddedSessions.entries.joinToString("\n") { (id, session) ->
            val state = session.currentState
            "window=$id display=${state.displayId ?: "-"} launched=${state.launched} createMs=${state.displayCreateMs?.let { "%.2f".format(it) } ?: "-"} initialReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) } ?: "-"} resumeMs=${state.foregroundResumeMs?.let { "%.2f".format(it) } ?: "-"}"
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
            homeRoleLauncher.launch(request)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
        }
        updateConsole(HomeRoleController.userGuide(this))
        DesktopFeedback.show(rootLayer, "请在 Android 系统界面中选择主屏幕应用")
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
        DesktopFeedback.show(rootLayer, "无线调试/核心脚本已复制")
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

    private fun recoverCorePreferred(reason: String): PrivilegedCoreRecovery.Result =
        PrivilegedCoreRecovery.recover(
            context = this,
            privilegeChannel = customization.privilegeChannel,
            reason = reason,
        )
    private fun requestDesktopModeAuthorization() {
        if (!desktopWindowModeActive()) return
        val bridge = ShizukuCoreBridge.get(this)
        val status = bridge.status()
        val wantsShizuku = (customization.privilegeChannel == DesktopPrivilegeChannel.Auto && !RootCoreBridge.isAuthorized(this)) ||
            customization.privilegeChannel == DesktopPrivilegeChannel.ShizukuSui
        if (wantsShizuku && status.binderAlive && !status.permissionGranted && !status.permissionDeniedPermanently) {
            toggleWirelessGuide(true)
            if (bridge.requestPermission()) {
                DesktopFeedback.show(rootLayer, getString(R.string.desktop_mode_authorization_requested))
                updateCoreStatusUi(false, getString(R.string.desktop_mode_authorization_requested), "SHIZUKU")
                return
            }
        }
        if (wantsShizuku && (!status.permissionGranted || !status.privileged)) {
            toggleWirelessGuide(true)
            DesktopFeedback.show(rootLayer, getString(R.string.desktop_mode_authorization_required))
        }
        probeCoreOnly(resetGuideDismissal = true)
    }

    private fun detectCoreOnStartup() {
        if (!desktopWindowModeActive()) {
            updateCoreStatusUi(true, getString(R.string.android_desktop_core_not_required), "ANDROID")
            return
        }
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

    private fun probeCoreOnly(resetGuideDismissal: Boolean = false) {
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
    private fun markCoreReady(message: String, channel: String = "CORE") {
        syncCoreWorkspaceVisibility()
        onboardingPrefs.edit()
            .putBoolean("core_setup_complete_v2", true)
            .apply()
        updateCoreStatusUi(true, message, channel)
        WirelessPairingNotification.cancel(this)
        updateConsole("${buildNiriIntro()}\n\n$message")
        if (!cloneCatalogLoaded) {
            cloneCatalogLoaded = true
            appCloneController.refresh { refreshed ->
                if (!isFinishing && !isDestroyed) {
                    refreshed.onSuccess {
                        val originals = launchableAppsCache.orEmpty().filter {
                            it.userId == android.os.Process.myUid() / 100_000 && !it.packageName.startsWith("io.github.androiddesktop.internal.")
                        }
                        publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "clone-catalog-restored")
                    }.onFailure { error ->
                        cloneCatalogLoaded = false
                        Log.w("AndroiddesktopClones", "catalog refresh failed: ${error.message}")
                    }
                }
            }
        }
        embeddedSessions.values.toList().forEach { it.retryAfterCoreReady() }
        wirelessGuidePanel?.refreshStatus()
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
            DesktopFeedback.show(rootLayer, "Core 错误已自动复制")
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

        private fun updateCoreStatusUi(ready: Boolean?, detail: String, channel: String = "CORE") {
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

    private fun registerShizukuCoreAvailabilityListener() {
        if (shizukuAvailabilityListenerRegistered) return
        ShizukuCoreBridge.get(this).addAvailabilityListener(shizukuCoreAvailabilityListener)
        shizukuAvailabilityListenerRegistered = true
    }

    private fun scheduleShizukuCoreRecovery(reason: String) {
        if (!::rootLayer.isInitialized || isFinishing || isDestroyed) return
        shizukuRecoveryRunnable?.let(rootLayer::removeCallbacks)
        val task = Runnable {
            shizukuRecoveryRunnable = null
            if (isFinishing || isDestroyed) return@Runnable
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

    private fun registerLauncherPackageReceiver() {
        if (launcherPackageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, launcherPackageReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        launcherPackageReceiverRegistered = true
    }

    private fun handleLauncherPackageEvent(action: String, packageName: String) {
        if (packageName == packageName()) return
        launcherExecutor.execute {
            val next = LinkedHashMap(launcherRecords)
            if (action == Intent.ACTION_PACKAGE_REMOVED) {
                next.remove(packageName)
                iconCache.remove(packageName)
                launcherRepository.clearOverrides(packageName)
            } else {
                val record = launcherRepository.resolvePackage(packageName)
                if (record == null) {
                    next.remove(packageName)
                    iconCache.remove(packageName)
                } else {
                    next[packageName] = record
                    launcherRepository.refreshSystemIcon(packageName)?.let { iconCache[packageName] = it }
                }
            }
            launcherRepository.persistRecords(next.values)
            val systemApps = next.values.map(launcherRepository::appWithOverrides).sortedBy { it.label.lowercase() }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) publishLauncherSnapshot(withInternalLauncherApps(systemApps), next, "package:$action")
            }
        }
    }

    private fun packageName(): String = this.packageName

    private fun handlePairingServiceDiscovered(endpoint: AndroidAdbBridge.PairingEndpoint) {
        pendingPairingEndpoint = endpoint
        ensurePairingNotificationPermission(endpoint)
    }

    private fun ensurePairingNotificationPermission(endpoint: AndroidAdbBridge.PairingEndpoint? = null) {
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

    private fun postPairingNotification(endpoint: AndroidAdbBridge.PairingEndpoint) {
        val posted = WirelessPairingNotification.showPairingPrompt(this, endpoint)
        if (!posted) {
            updateConsole("已检测到本机配对服务 ${endpoint.host}:${endpoint.port}；通知不可用，请在无线调试窗口输入六位配对码。")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationPermissionRequestCode) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted) {
                pendingPairingEndpoint?.let { endpoint ->
                    pendingPairingEndpoint = null
                    postPairingNotification(endpoint)
                }
            } else {
                pendingPairingEndpoint = null
                DesktopFeedback.show(rootLayer, "未授权通知：仍可在无线调试窗口输入配对码")
            }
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
        toggleStartMenu(false)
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

    private fun dockGeometry(): DockGeometry {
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

    /** Cross-axis Dock surface thickness in pixels, including the shelf room reserved for reflections. */
    private fun dockSurfaceThicknessPx(): Int {
        val scale = customization.dockSizePercent / 100f
        val base = dp(((layoutMetrics.dockHeightDp + 6) * scale).toInt().coerceAtLeast(1))
        return base + if (dockGeometry().hasReflection) dp(6) else 0
    }

    private fun dockItemGravity(): Int = when (customization.dockDirection) {
        DesktopBarDirection.Bottom -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Top -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
        DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
    }

    private fun dockItemInset(params: FrameLayout.LayoutParams, insetPx: Int) {
        when (customization.dockDirection) {
            DesktopBarDirection.Bottom -> params.topMargin = insetPx
            DesktopBarDirection.Top -> params.bottomMargin = insetPx
            DesktopBarDirection.Left -> params.leftMargin = insetPx
            DesktopBarDirection.Right -> params.rightMargin = insetPx
        }
    }

    /**
     * Mirrors [icon] underneath (or beside) the Dock icon so the shelf keeps a faded copy of it.
     * The mirrored copy is clipped to the room the Rust metrics reserved, which keeps the Dock
     * height stable no matter how strong the reflection is.
     */
    private fun addDockReflection(box: FrameLayout, geometry: DockGeometry, icon: Drawable?) {
        if (!geometry.hasReflection) return
        val vertical = customization.dockDirection.vertical
        val fadeFromStart = when (customization.dockDirection) {
            DesktopBarDirection.Bottom, DesktopBarDirection.Left -> true
            DesktopBarDirection.Top, DesktopBarDirection.Right -> false
        }
        val reflection = DockReflectionView(this)
        reflection.bind(icon, geometry.iconSizePx, geometry.reflectionAlpha, !vertical, fadeFromStart)
        val params = if (vertical) {
            FrameLayout.LayoutParams(geometry.reflectionSizePx, geometry.iconSizePx, dockItemGravity())
        } else {
            FrameLayout.LayoutParams(geometry.iconSizePx, geometry.reflectionSizePx, dockItemGravity())
        }
        dockItemInset(params, geometry.iconInsetPx + geometry.iconSizePx + geometry.reflectionGapPx)
        box.addView(reflection, params)
    }

        private fun createDockGlow(iconSizeDp: Int): View {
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

    private fun appDockButton(


        app: DesktopApp,
        automationGroup: String = "running",
        windowId: Int = -1,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null,
    ): View {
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

            ViewCompat.setTooltipText(this, app.label)
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
            if (onLongClick != null) {
                setOnLongClickListener {
                    onLongClick()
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
        val icon = iconView(app, iconSizeDp).apply { tag = "dock-app-icon" }
        val iconArtwork = icon.drawable
        box.addView(
            icon,
            FrameLayout.LayoutParams(geometry.iconSizePx, geometry.iconSizePx, dockItemGravity()).apply {
                dockItemInset(this, geometry.iconInsetPx)
            },
        )
        addDockReflection(box, geometry, iconArtwork)
        run {
            val indicatorSize = dp(4)
            val indicatorGravity = when (customization.dockDirection) {
                DesktopBarDirection.Bottom -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                DesktopBarDirection.Top -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
                DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
            }
            box.addView(
                View(this).apply {
                    tag = "dock-running-indicator"
                    visibility = if (isRunning) View.VISIBLE else View.INVISIBLE
                    background = Material3Tokens.surface(
                        Color.BLACK,
                        indicatorSize / 2,
                    )
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(indicatorSize, indicatorSize, indicatorGravity).apply {
                    val edgeInset = dp(1)
                    when (customization.dockDirection) {
                        DesktopBarDirection.Bottom -> bottomMargin = edgeInset
                        DesktopBarDirection.Top -> topMargin = edgeInset
                        DesktopBarDirection.Left -> leftMargin = edgeInset
                        DesktopBarDirection.Right -> rightMargin = edgeInset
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

    private fun dockButton(
        label: String,
        iconRes: Int,
        iconTint: Int,
        packageName: String = "",
        onClick: () -> Unit,
    ): View {
        val geometry = dockGeometry()
        val density = resources.displayMetrics.density
        val itemSize = geometry.itemSizePx
        val iconSizeDp = (geometry.iconSizePx / density).roundToInt().coerceAtLeast(1)
                val box = FrameLayout(this).apply {
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            clipChildren = false
            clipToPadding = false
            contentDescription = automationId(label) ?: label

            ViewCompat.setTooltipText(this, label)
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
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
                        setImageResource(iconRes)
            applyEntryIconTint(this, iconRes, iconTint)

            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = label
        }
        if (label == "启动台") {
            dockLauncherIcon = icon
            dockLauncherIconSelfColored = iconRes == R.drawable.ic_launchpad_rocket_24
        }
        box.addView(
            icon,
            FrameLayout.LayoutParams(geometry.iconSizePx, geometry.iconSizePx, dockItemGravity()).apply {
                dockItemInset(this, geometry.iconInsetPx)
            },
        )
        addDockReflection(box, geometry, icon.drawable)
        box.layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
            val gap = geometry.iconSpacingPx.coerceAtLeast(dp(2))
            if (customization.dockDirection.vertical) bottomMargin = gap else rightMargin = gap
        }
                registerDockMagnificationItem(box, icon, glow, if (packageName.isEmpty()) -1 else dockWindowIdFor(DesktopCoreNative.desktopAppIdentity(packageName, android.os.Process.myUid() / 100_000)), label)
        return box
    }

    /** 该包名当前打开的窗口 id，用于 Dock 悬停预览与点击还原；优先返回已最小化的窗口。 */
    private fun dockWindowIdFor(identity: String): Int {
        val ids = windowApps.entries.filter { it.value.instanceKey == identity && it.key !in closingWindowIds }.map { it.key }
        return (if (customization.dockMinimizeToAppIcon) ids.lastOrNull { it in minimizedWindowIds } else null) ?: ids.lastOrNull() ?: -1
    }

    private fun refreshDockLauncherContentColor(surfaceColor: Int) {
        val icon = dockLauncherIcon ?: return
        if (dockLauncherIconSelfColored) return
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

    private fun sampleWallpaperColorBehind(view: View): Int? {
        if (!::wallpaperHost.isInitialized || view.width <= 0 || view.height <= 0 || wallpaperHost.width <= 0 || wallpaperHost.height <= 0) return null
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

    private fun resolveDockContentColor(surfaceColor: Int): Int {
        val wallpaperColor = ColorUtils.setAlphaComponent(customization.wallpaperColorSeedArgb, 255)
        val estimatedBackground = ColorUtils.compositeColors(surfaceColor, wallpaperColor)
        val onSurfaceContrast = ColorUtils.calculateContrast(Material3Tokens.OnSurface, estimatedBackground)
        val surfaceContrast = ColorUtils.calculateContrast(Material3Tokens.Surface, estimatedBackground)
        return if (onSurfaceContrast >= surfaceContrast) Material3Tokens.OnSurface else Material3Tokens.Surface
    }

    private fun registerDockMagnificationItem(
        container: View,
        icon: View,
        glow: View,
        windowId: Int,
        label: String,
    ) {
        dockMagnificationItems += DockMagnificationItem(container, icon, glow, windowId, label)
    }

    private fun installDockMagnificationHover(surface: View) {
        if (
            customization.displayMode == DesktopDisplayMode.Android ||
            customization.dockHoverStyle == DesktopDockHoverStyle.Disabled
        ) {
            surface.setOnHoverListener(null)
            return
        }
        surface.setOnHoverListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_MOVE,
                -> {
                    ++dockHoverGeneration
                    val items = currentDockMagnificationItems()
                    val pointerCell = dockPointerCell(items, event.rawX, event.rawY)
                    if (pointerCell != null) {
                        if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER) {
                            Log.i("AndroiddesktopDock", "hover enter")
                        }
                        applyDockMagnification(
                            items = items,
                            pointerCell = pointerCell,
                            animate = event.actionMasked == MotionEvent.ACTION_HOVER_ENTER,
                        )
                        val hovered = items[floor(pointerCell).toInt().coerceIn(0, items.lastIndex)]
                        if (hovered.windowId >= 0) {
                            showDockWindowPreview(hovered)
                        } else {
                            hideDockWindowPreview()
                        }
                    }
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    val generation = ++dockHoverGeneration
                    Log.i("AndroiddesktopDock", "hover exit")
                    hideDockWindowPreview()
                    surface.postDelayed({
                        if (generation == dockHoverGeneration) resetDockMagnification()
                    }, 70L)
                }
            }
            false
        }
    }

    private fun dockPointerCell(
        items: List<DockMagnificationItem>,
        rawX: Float,
        rawY: Float,
    ): Float? {
        if (items.isEmpty()) return null
        val vertical = customization.dockDirection.vertical
        val pointer = if (vertical) rawY else rawX
        val location = IntArray(2)
        val centers = FloatArray(items.size)
        items.forEachIndexed { index, item ->
            item.container.getLocationOnScreen(location)
            val visualStart = if (vertical) location[1].toFloat() else location[0].toFloat()
            val translation = if (vertical) item.container.translationY else item.container.translationX
            val extent = if (vertical) item.container.height else item.container.width
            if (extent <= 0) return null
            centers[index] = visualStart - translation + extent * 0.5f
        }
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

    private fun currentDockMagnificationItems(): List<DockMagnificationItem> {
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

    private fun applyDockMagnification(
        items: List<DockMagnificationItem>,
        pointerCell: Float,
        animate: Boolean,
    ) {
        if (items.isEmpty()) return
        val vertical = customization.dockDirection.vertical
        val baseExtent = if (vertical) items.first().container.height else items.first().container.width
        if (baseExtent <= 0) return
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
        items.forEachIndexed { index, item ->
            val scale = layout[index * 4]
            val mainOffset = layout[index * 4 + 1]
            val lift = layout[index * 4 + 2]
            val glowAlpha = layout[index * 4 + 3]
            val containerX = if (vertical) 0f else mainOffset
            val containerY = if (vertical) mainOffset else 0f
            val (liftX, liftY) = when (customization.dockDirection) {
                DesktopBarDirection.Bottom -> 0f to -lift
                DesktopBarDirection.Top -> 0f to lift
                DesktopBarDirection.Left -> lift to 0f
                DesktopBarDirection.Right -> -lift to 0f
            }
            when (customization.dockDirection) {
                DesktopBarDirection.Bottom -> {
                    item.icon.pivotX = item.icon.width * 0.5f
                    item.icon.pivotY = item.icon.height.toFloat()
                }
                DesktopBarDirection.Top -> {
                    item.icon.pivotX = item.icon.width * 0.5f
                    item.icon.pivotY = 0f
                }
                DesktopBarDirection.Left -> {
                    item.icon.pivotX = 0f
                    item.icon.pivotY = item.icon.height * 0.5f
                }
                DesktopBarDirection.Right -> {
                    item.icon.pivotX = item.icon.width.toFloat()
                    item.icon.pivotY = item.icon.height * 0.5f
                }
            }
            item.container.animate().cancel()
            item.icon.animate().cancel()
            item.glow.animate().cancel()
            if (duration == 0L) {
                item.container.translationX = containerX
                item.container.translationY = containerY
                item.icon.scaleX = scale
                item.icon.scaleY = scale
                item.icon.translationX = liftX
                item.icon.translationY = liftY
                item.icon.translationZ = dp(6) * glowAlpha
                item.glow.alpha = glowAlpha
                item.glow.translationX = liftX
                item.glow.translationY = liftY
                item.glow.scaleX = 0.86f + 0.14f * scale
                item.glow.scaleY = 0.86f + 0.14f * scale
            } else {
                item.container.animate()
                    .translationX(containerX)
                    .translationY(containerY)
                    .setDuration(duration)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
                item.icon.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .translationX(liftX)
                    .translationY(liftY)
                    .translationZ(dp(6) * glowAlpha)
                    .setDuration(duration)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
                item.glow.animate()
                    .alpha(glowAlpha)
                    .translationX(liftX)
                    .translationY(liftY)
                    .scaleX(0.86f + 0.14f * scale)
                    .scaleY(0.86f + 0.14f * scale)
                    .setDuration(duration)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
            }
        }
    }

    private fun resetDockMagnification() {
        val duration = customization.dockHoverAnimationMs.toLong()
        val items = currentDockMagnificationItems()
        Log.i("AndroiddesktopDock", "hover reset items=${items.size} durationMs=$duration")
        items.forEach { item ->
            item.container.animate().cancel()
            item.icon.animate().cancel()
            item.glow.animate().cancel()
            if (duration == 0L) {
                item.container.translationX = 0f
                item.container.translationY = 0f
                item.icon.scaleX = 1f
                item.icon.scaleY = 1f
                item.icon.translationX = 0f
                item.icon.translationY = 0f
                item.icon.translationZ = 0f
                item.glow.alpha = 0f
                item.glow.translationX = 0f
                item.glow.translationY = 0f
                item.glow.scaleX = 1f
                item.glow.scaleY = 1f
            } else {
                item.container.animate()
                    .translationX(0f)
                    .translationY(0f)
                    .setDuration(duration)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
                item.icon.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationX(0f)
                    .translationY(0f)
                    .translationZ(0f)
                    .setDuration(duration)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
                item.glow.animate()
                    .alpha(0f)
                    .translationX(0f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(duration)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
            }
        }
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

    private fun prewarmLauncherIcons(apps: List<DesktopApp>) {
        val pageSize = (customization.launcherRows * customization.launcherColumns).coerceAtLeast(1)
        val head = apps.take((pageSize * 3).coerceAtLeast(24))
        if (head.isEmpty()) return
        launcherExecutor.execute {
            var loaded = 0
            head.forEach { app ->
                val key = app.packageName.ifEmpty { "fallback:${app.label}:${app.glyph}" }
                if (iconCache.containsKey(key)) return@forEach
                if (loadLauncherIconBlocking(app) != null) loaded++
            }
            Log.i("AndroiddesktopPerf", "launcherIconPrewarm requested=${head.size} loaded=$loaded cached=${iconCache.size}")
            if (loaded > 0) scheduleLauncherIconRefresh()
        }
    }

    /** Blocking icon load shared by the launcher, the Dock and the background prewarm. */
    private fun loadLauncherIconBlocking(app: DesktopApp): Drawable? {
        if (app.packageName.isEmpty() || isFileManagerApp(app) || isSettingsApp(app)) return null
        val key = app.packageName.ifEmpty { "fallback:${app.label}:${app.glyph}" }
        if (!launcherIconLoadsInFlight.add(key)) return null
        val resolved = runCatching {
            launcherRepository.loadCachedIcon(app.packageName)
                ?: launcherRepository.refreshSystemIcon(app.packageName)
        }.getOrNull()
        if (resolved != null) iconCache[key] = resolved
        launcherIconLoadsInFlight.remove(key)
        return resolved
    }

    /** Coalesced full refresh after new icons land: at most one rebind per frame. */
    private fun scheduleLauncherIconRefresh() {
        runOnUiThread {
            if (isFinishing || isDestroyed || launcherIconRefreshPosted) return@runOnUiThread
            launcherIconRefreshPosted = true
            rootLayer.postOnAnimation {
                launcherIconRefreshPosted = false
                if (isFinishing || isDestroyed) return@postOnAnimation
                if (::launcherPagedAdapter.isInitialized) launcherPagedAdapter.notifyDataSetChanged()
                if (::launcherListAdapter.isInitialized) launcherListAdapter.notifyDataSetChanged()
                pinnedDockViews.forEach { (identity, view) ->
                    resolveAppIdentity(identity)?.let { app -> view.findViewWithTag<ImageView>("dock-app-icon")?.setImageDrawable(resolveAppIcon(app)) }
                }
                voyageWorkbench?.refreshIcons()
                if (::desktopItemHost.isInitialized) desktopItemHost.refreshIcons()
            }
        }
    }

    /** 全图标纯色模式的统一出口：按当前资源返回独立实例，共享缓存中的图标像素。 */
    private fun monochromeIcon(key: String, source: Drawable, tint: Int = Material3Tokens.Primary): Drawable =
        MonochromeIconTint.of(key, source, tint, resources) ?: source

    private fun resolveLauncherIconFast(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable {
        val key = app.packageName.ifEmpty { "fallback:${app.label}:${app.glyph}" }
        iconCache[key]?.let { return monochromeIcon(key, it, tint) }
        val fallback = DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
        if (app.packageName.isEmpty() || isFileManagerApp(app) || isSettingsApp(app)) {
            return monochromeIcon(key, fallback, tint)
        }
        if (isFinishing || isDestroyed) return monochromeIcon(key, fallback, tint)
        launcherExecutor.execute {
            if (loadLauncherIconBlocking(app) != null) scheduleLauncherIconRefresh()
        }
        return monochromeIcon(key, fallback, tint)
    }
    private fun resolveAppIcon(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable {

        val key = app.packageName.ifEmpty { "fallback:${app.label}:${app.glyph}" }
        iconCache[key]?.let { return monochromeIcon(key, it, tint) }
        val resolved = if (app.packageName.isNotEmpty()) {
            runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull()
        } else null
        val drawable = resolved ?: DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
        if (iconCache.size >= 24) iconCache.remove(iconCache.keys.firstOrNull())
        iconCache[key] = drawable
        return monochromeIcon(key, drawable, tint)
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
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (desktopAppWidgetController?.onActivityResult(requestCode, resultCode, data) == true) return
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
                super.onResume()
        desktopAppWidgetController?.onResume()
        fileManagerPanels.values.toList().forEach { it.onHostResume() }
        applyRuntimeCustomization(customization)
        refreshHomeRoleStatus()
        val returnedFromWirelessDebugSettings = pendingWirelessDebugSettingsReturn
        pendingWirelessDebugSettingsReturn = false
        probeCoreOnly(resetGuideDismissal = returnedFromWirelessDebugSettings)
        applyWorkspaceState(niriManager.snapshot())
    }

    override fun onPause() {
        if (::dockMinimizedRow.isInitialized) dockMinimizedRow.removeCallbacks(dockLiveRefreshRunnable)
        super.onPause()
    }

    private fun syncCoreWorkspaceVisibility() {
        val visible = workspaceStarted && desktopWindowModeActive()
        val fontScale = appliedUiFontScale
        CoreIoDispatcher.executeDisplay {
            val result = PrivilegedCoreClient(applicationContext).setWorkspaceVisible(visible, fontScale)
            Log.i("AndroiddesktopScale", "workspace visible=$visible fontScale=$fontScale result=${result.response}")
        }
    }

    override fun onDestroy() {
        desktopFileDropController.dispose()
        if (displayOutputControllerDelegate.isInitialized()) displayOutputController.dispose()
        desktopLayer.removeCallbacks(launcherStartup)
        ++dockPreviewGeneration
        dockPreviewWindowId = -1
        dockMinimizedThumbs.values.forEach(NiriWindowMotion::unbindPreview)
        dockPreviewThumb?.let(NiriWindowMotion::unbindPreview)
        NiriWindowMotion.clearPreviews(cancelAnimations = true)
        if (::dockMinimizedRow.isInitialized) dockMinimizedRow.removeCallbacks(dockLiveRefreshRunnable)
        if (::rootLayer.isInitialized) displayModeTransition.dispose()
        launcherSearchRunnable?.let { task ->
            if (::launcherSearchInput.isInitialized) launcherSearchInput.removeCallbacks(task)
        }
        shizukuRecoveryRunnable?.let { task ->
            if (::rootLayer.isInitialized) rootLayer.removeCallbacks(task)
        }
        shizukuRecoveryRunnable = null
        if (shizukuAvailabilityListenerRegistered) {
            ShizukuCoreBridge.get(this).removeAvailabilityListener(shizukuCoreAvailabilityListener)
            shizukuAvailabilityListenerRegistered = false
        }
        launcherBlurAnimator?.cancel()
        launcherBlurAnimator = null
        androidLaunchTransitionOverlay?.let { overlay -> (overlay.parent as? ViewGroup)?.removeView(overlay) }
        androidLaunchTransitionOverlay = null
        if (::wallpaperController.isInitialized) wallpaperController.dispose()
        desktopSystemUi?.dispose()
        desktopSystemUi = null
        voyageWorkbench?.release()
        voyageWorkbench = null
        desktopAppWidgetController?.dispose()
        desktopAppWidgetController = null
        if (::desktopWidgetHost.isInitialized) desktopWidgetHost.dispose()

        finderClockView?.removeCallbacks(finderClockTicker)
        launcherExecutor.shutdownNow()
        wirelessGuidePanel?.dispose()
        fileManagerPanels.values.toList().forEach { it.dispose() }
        fileManagerPanels.clear()
        pendingFileTabs.clear()
        browserPanels.values.toList().forEach { it.dispose() }
        officePanels.values.toList().forEach { it.dispose() }
        mediaPanels.values.toList().forEach { it.dispose() }
        mediaPanels.clear()
        pendingMediaSources.clear()
        officePanels.clear()
        officeSourceKeys.clear()
        pendingOfficeSources.clear()
        pendingOfficeCreates.clear()
        browserPanels.clear()
        pendingBrowserTabs.clear()
        settingsPanels.clear()
        if (fileManagerControllerDelegate.isInitialized()) fileManagerController.dispose()
        if (fileApplicationRouterDelegate.isInitialized()) fileApplicationRouter.dispose()
        embeddedSessions.values.toList().forEach { it.releaseSession() }
        embeddedSessions.clear()

        if (coreStateReceiverRegistered) {
            unregisterReceiver(coreStateReceiver)
            coreStateReceiverRegistered = false
        }
        if (launcherPackageReceiverRegistered) {
            unregisterReceiver(launcherPackageReceiver)
            launcherPackageReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (level) {
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> { WindowFrameCache.clear(); NiriWindowMotion.clearPreviews() }
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE -> { WindowFrameCache.trim(); NiriWindowMotion.trimPreviews() }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}


