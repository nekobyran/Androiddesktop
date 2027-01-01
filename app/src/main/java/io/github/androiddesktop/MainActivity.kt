package io.github.androiddesktop

import android.animation.ValueAnimator
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.net.Uri
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.OfficeFilePicker
import io.github.androiddesktop.office.SelfOfficeWindowPanel
import io.github.androiddesktop.files.FileApplicationRouter
import io.github.androiddesktop.files.BuiltinFileApplication
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.BuiltinMediaPanel
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.color.DynamicColors
import eightbitlab.com.blurview.BlurTarget
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserTabTransfer
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.TabbedFileManagerPanel
import io.github.androiddesktop.files.FileTabTransfer
import io.github.androiddesktop.files.RestrictedStorageShell
import io.github.androiddesktop.ide.IdePanel
import io.github.androiddesktop.ide.IdeWorkspace
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), DesktopMaterialDialogHost, DesktopOnboardingHost {
    /** Shared by the Activity-owned desktop features. The Activity retains its lifecycle and window state. */
    internal inner class DesktopHost {
        val hostActivity: MainActivity get() = this@MainActivity
        val shellLayoutState = DesktopActivityShellState()
        val barsState = DesktopActivityBarsState()
        val applicationsState = DesktopActivityAppsState()
        val servicesState = DesktopActivityServicesState()
        val windowManagementState = DesktopActivityWindowsState()
        val windowRecovery = DesktopWindowRecovery(this)
        val tileDrag = NiriTileDrag(this)
        val dockState = DesktopActivityDockState()
        val dockDrag = DockDrag(this)
        val launcherState = DesktopActivityLauncherState()
        var rootLayer by this@MainActivity::rootLayer
        val isRootLayerInitialized get() = this@MainActivity::rootLayer.isInitialized
        val desktopSafeInsets get() = this@MainActivity.desktopSafeInsets
        var desktopBlurTarget by this@MainActivity::desktopBlurTarget
        val isDesktopBlurTargetInitialized get() = this@MainActivity::desktopBlurTarget.isInitialized
        var shellContent by this@MainActivity::shellContent
        val isShellContentInitialized get() = this@MainActivity::shellContent.isInitialized
        val desktopLayerVerticalMarginDp get() = this@MainActivity.desktopLayerVerticalMarginDp
        var desktopLayer by this@MainActivity::desktopLayer
        val isDesktopLayerInitialized get() = this@MainActivity::desktopLayer.isInitialized
        var desktopItemLayer by this@MainActivity::desktopItemLayer
        val isDesktopItemLayerInitialized get() = this@MainActivity::desktopItemLayer.isInitialized
        var desktopItemHost by this@MainActivity::desktopItemHost
        val isDesktopItemHostInitialized get() = this@MainActivity::desktopItemHost.isInitialized
        val desktopFileDropController get() = this@MainActivity.desktopFileDropController
        var displayOutputStatus by this@MainActivity::displayOutputStatus
        val displayOutputController get() = this@MainActivity.displayOutputController
        var desktopWidgetLayer by this@MainActivity::desktopWidgetLayer
        val isDesktopWidgetLayerInitialized get() = this@MainActivity::desktopWidgetLayer.isInitialized
        var desktopWidgetHost by this@MainActivity::desktopWidgetHost
        val isDesktopWidgetHostInitialized get() = this@MainActivity::desktopWidgetHost.isInitialized
        var desktopAppWidgetController by this@MainActivity::desktopAppWidgetController
        var windowLayer by this@MainActivity::windowLayer
        val isWindowLayerInitialized get() = this@MainActivity::windowLayer.isInitialized
        var consolePanel by this@MainActivity::consolePanel
        val isConsolePanelInitialized get() = this@MainActivity::consolePanel.isInitialized
        var launcherPanel by this@MainActivity::launcherPanel
        val isLauncherPanelInitialized get() = this@MainActivity::launcherPanel.isInitialized
        var launcherPager by this@MainActivity::launcherPager
        val isLauncherPagerInitialized get() = this@MainActivity::launcherPager.isInitialized
        var launcherPagedAdapter by this@MainActivity::launcherPagedAdapter
        val isLauncherPagedAdapterInitialized get() = this@MainActivity::launcherPagedAdapter.isInitialized
        var launcherList by this@MainActivity::launcherList
        val isLauncherListInitialized get() = this@MainActivity::launcherList.isInitialized
        var launcherAlphabetNav by this@MainActivity::launcherAlphabetNav
        val isLauncherAlphabetNavInitialized get() = this@MainActivity::launcherAlphabetNav.isInitialized
        var launcherListAdapter by this@MainActivity::launcherListAdapter
        val isLauncherListAdapterInitialized get() = this@MainActivity::launcherListAdapter.isInitialized
        var launcherSearchInput by this@MainActivity::launcherSearchInput
        val isLauncherSearchInputInitialized get() = this@MainActivity::launcherSearchInput.isInitialized
        var launcherPageIndicator by this@MainActivity::launcherPageIndicator
        val isLauncherPageIndicatorInitialized get() = this@MainActivity::launcherPageIndicator.isInitialized
        var wallpaperHost by this@MainActivity::wallpaperHost
        val isWallpaperHostInitialized get() = this@MainActivity::wallpaperHost.isInitialized
        var wallpaperController by this@MainActivity::wallpaperController
        val isWallpaperControllerInitialized get() = this@MainActivity::wallpaperController.isInitialized
        var pinnedDockAppsRow by this@MainActivity::pinnedDockAppsRow
        val isPinnedDockAppsRowInitialized get() = this@MainActivity::pinnedDockAppsRow.isInitialized
        var dockGlass by this@MainActivity::dockGlass
        val isDockGlassInitialized get() = this@MainActivity::dockGlass.isInitialized
        var dockLauncherIcon by this@MainActivity::dockLauncherIcon
        var dockHolder by this@MainActivity::dockHolder
        val isDockHolderInitialized get() = this@MainActivity::dockHolder.isInitialized
        var finderBar by this@MainActivity::finderBar
        var desktopSystemUi by this@MainActivity::desktopSystemUi
        var voyageWorkbench by this@MainActivity::voyageWorkbench
        var bottomBar by this@MainActivity::bottomBar
        val launcherBlurChromeViews get() = this@MainActivity.launcherBlurChromeViews
        var chromeSuppressed by this@MainActivity::chromeSuppressed
        var compactPickerExpanded by this@MainActivity::compactPickerExpanded
        var fullscreenFront by this@MainActivity::fullscreenFront
        var launcherChromeSuppressed by this@MainActivity::launcherChromeSuppressed
        var bottomBarAppsRow by this@MainActivity::bottomBarAppsRow
        var bottomBarSystemGroup by this@MainActivity::bottomBarSystemGroup
        var bottomBarTrayGroup by this@MainActivity::bottomBarTrayGroup
        var bottomBarInfo by this@MainActivity::bottomBarInfo
        var startMenuPanel by this@MainActivity::startMenuPanel
        var startMenuTiles by this@MainActivity::startMenuTiles
        var startMenuTileSignature by this@MainActivity::startMenuTileSignature
        var startMenuTileNotifyRunnable by this@MainActivity::startMenuTileNotifyRunnable
        var dockWindowMenu by this@MainActivity::dockWindowMenu
        var finderClockView by this@MainActivity::finderClockView
        val onboardingOverlay get() = this@MainActivity.onboardingOverlay
        val runningDockViews get() = this@MainActivity.runningDockViews
        val pinnedDockViews get() = this@MainActivity.pinnedDockViews
        val previewDockViews get() = this@MainActivity.previewDockViews
        val dockMinimizedThumbs get() = this@MainActivity.dockMinimizedThumbs
        val dockSharedIconBitmaps get() = this@MainActivity.dockSharedIconBitmaps
        val dockShiftSlowMinimize get() = this@MainActivity.dockShiftSlowMinimize
        var dockIdleHideToken by this@MainActivity::dockIdleHideToken
        val dockMagnificationItems get() = this@MainActivity.dockMagnificationItems
        var dockPreviewPopup by this@MainActivity::dockPreviewPopup
        var dockPreviewWindowId by this@MainActivity::dockPreviewWindowId
        val dockPreviewTimers get() = this@MainActivity.dockPreviewTimers
        var toolsPanel by this@MainActivity::toolsPanel
        val isToolsPanelInitialized get() = this@MainActivity::toolsPanel.isInitialized
        var scalePanel by this@MainActivity::scalePanel
        val isScalePanelInitialized get() = this@MainActivity::scalePanel.isInitialized
        var wirelessGuidePanel by this@MainActivity::wirelessGuidePanel
        var wirelessGuideWindowId by this@MainActivity::wirelessGuideWindowId
        var pairingPermissionDialog by this@MainActivity::pairingPermissionDialog
        var pendingPairingEndpoint by this@MainActivity::pendingPairingEndpoint
        var topBarCoreStatusLabel by this@MainActivity::topBarCoreStatusLabel
        var topBarCoreStatusDescription by this@MainActivity::topBarCoreStatusDescription
        val notificationPermissionRequestCode get() = this@MainActivity.notificationPermissionRequestCode
        var coreGuideDismissedByUser by this@MainActivity::coreGuideDismissedByUser
        var pendingWirelessDebugSettingsReturn by this@MainActivity::pendingWirelessDebugSettingsReturn
        var coreStateReceiverRegistered by this@MainActivity::coreStateReceiverRegistered
        val coreStateReceiver get() = this@MainActivity.coreStateReceiver
        val shizukuCoreAvailabilityListener get() = this@MainActivity.shizukuCoreAvailabilityListener
        var shizukuAvailabilityListenerRegistered by this@MainActivity::shizukuAvailabilityListenerRegistered
        var shizukuRecoveryRunnable by this@MainActivity::shizukuRecoveryRunnable
        var layoutMetricsCache by this@MainActivity::layoutMetricsCache
        val appliedUiMetrics get() = this@MainActivity.appliedUiMetrics
        var appliedUiFontScale by this@MainActivity::appliedUiFontScale
        var appliedShellConfiguration by this@MainActivity::appliedShellConfiguration
        val workspaceStarted get() = this@MainActivity.workspaceStarted
        val layoutMetrics get() = this@MainActivity.layoutMetrics
        val onboardingPrefs get() = this@MainActivity.onboardingPrefs
        val desktopOnboardingDefaults get() = this@MainActivity.desktopOnboardingDefaults
        val dockPrefs get() = this@MainActivity.dockPrefs
        val customizationStore get() = this@MainActivity.customizationStore
        val desktopItemStore get() = this@MainActivity.desktopItemStore
        val shortcutStore get() = this@MainActivity.shortcutStore
        var shortcuts by this@MainActivity::shortcuts
        var customization by this@MainActivity::customization
        val pinnedDockIdentities get() = this@MainActivity.pinnedDockIdentities
        var lastTargetPackage by this@MainActivity::lastTargetPackage
        val corePlanner get() = this@MainActivity.corePlanner
        val niriManager get() = this@MainActivity.niriManager
        val isNiriManagerInitialized get() = this@MainActivity::niriManager.isInitialized
        var windowSeq by this@MainActivity::windowSeq
        val columnViews get() = this@MainActivity.columnViews
        val aswRuntime get() = this@MainActivity.aswRuntime
        val aswSessions get() = this@MainActivity.aswSessions
        val aswViews get() = this@MainActivity.aswViews
        val pendingAswSessions get() = this@MainActivity.pendingAswSessions
        val remoteHostViews get() = this@MainActivity.remoteHostViews
        val pendingRemoteWindows get() = this@MainActivity.pendingRemoteWindows
        val windowApps get() = this@MainActivity.windowApps
        val desktopWindows get() = this@MainActivity.desktopWindows
        val minimizedWindowIds get() = this@MainActivity.minimizedWindowIds
        val closingWindowIds get() = this@MainActivity.closingWindowIds
        val fullscreenRestoreBounds get() = this@MainActivity.fullscreenRestoreBounds
        val mobileHostedWasFullscreen get() = this@MainActivity.mobileHostedWasFullscreen
        val mobileHostedRestoreBounds get() = this@MainActivity.mobileHostedRestoreBounds
        val desktopDialogDismissCallbacks get() = this@MainActivity.desktopDialogDismissCallbacks
        val desktopDialogDismissRequestedCallbacks get() = this@MainActivity.desktopDialogDismissRequestedCallbacks
        val desktopDialogKeyCallbacks get() = this@MainActivity.desktopDialogKeyCallbacks
        val filePickerDialogs get() = this@MainActivity.filePickerDialogs
        val embeddedSessions get() = this@MainActivity.embeddedSessions
        val archivePanels = linkedMapOf<Int, io.github.androiddesktop.files.ArchivePanel>()
        val photoWidgets by lazy { DesktopPhotoWidgets(this) }
        private val pinnedStore by lazy {
            if (android.os.Build.VERSION.SDK_INT >= 26) PinnedShortcutStore(hostActivity) else null
        }
        @get:androidx.annotation.RequiresApi(26)
        val pinnedShortcutStore get() = checkNotNull(pinnedStore)
        val fileManagerPanels get() = this@MainActivity.fileManagerPanels
        val pendingFileTabs get() = this@MainActivity.pendingFileTabs
        val settingsPanels get() = this@MainActivity.settingsPanels
        val browserPanels get() = this@MainActivity.browserPanels
        val officePanels get() = this@MainActivity.officePanels
        val mediaPanels get() = this@MainActivity.mediaPanels
        val marketPanels get() = this@MainActivity.marketPanels
        val terminalPanels get() = this@MainActivity.terminalPanels
        val agentPanels get() = this@MainActivity.agentPanels
        val idePanels get() = this@MainActivity.idePanels
        val webAppPanels get() = this@MainActivity.webAppPanels
        val pendingWebAppEntries get() = this@MainActivity.pendingWebAppEntries
        val internalWebAppPackage get() = this@MainActivity.internalWebAppPackage
        val capturePackage get() = this@MainActivity.capturePackage
        val aswPackage get() = this@MainActivity.aswPackage
        val aswWindowPackage get() = this@MainActivity.aswWindowPackage
        val remoteHostPackage get() = this@MainActivity.remoteHostPackage
        val remoteWindowPackage get() = this@MainActivity.remoteWindowPackage
        val pendingMediaSources get() = this@MainActivity.pendingMediaSources
        val pendingOfficeSources get() = this@MainActivity.pendingOfficeSources
        val pendingOfficeCreates get() = this@MainActivity.pendingOfficeCreates
        val officeSourceKeys get() = this@MainActivity.officeSourceKeys
        val officeFilePicker get() = this@MainActivity.officeFilePicker
        val pendingBrowserTabs get() = this@MainActivity.pendingBrowserTabs
        val desktopFiles = DesktopFileActions(this)
        val fileManagerController get() = this@MainActivity.fileManagerController
        val fileApplicationRouter get() = this@MainActivity.fileApplicationRouter
        val internalSpreadsheetPackage get() = this@MainActivity.internalSpreadsheetPackage
        val internalIdePackage get() = this@MainActivity.internalIdePackage
        val internalDialogPackagePrefix get() = this@MainActivity.internalDialogPackagePrefix
        val internalToolPackagePrefix get() = this@MainActivity.internalToolPackagePrefix
        val mobileBuiltinVisibility get() = this@MainActivity.mobileBuiltinVisibility
        val launcherRepository get() = this@MainActivity.launcherRepository
        val desktopProfileApps get() = this@MainActivity.desktopProfileApps
        var launcherProfiles by this@MainActivity::launcherProfiles
        val appCloneController get() = this@MainActivity.appCloneController
        val iconCache get() = this@MainActivity.iconCache
        val iconPreloader get() = this@MainActivity.iconPreloader
        val shellCommandBus get() = this@MainActivity.shellCommandBus
        val agentWorkspace get() = this@MainActivity.agentWorkspace
        var launcherRecords by this@MainActivity::launcherRecords
        var launcherPackageReceiverRegistered by this@MainActivity::launcherPackageReceiverRegistered
        val startTileImages get() = this@MainActivity.startTileImages
        val homeRoleLauncher get() = this@MainActivity.homeRoleLauncher
        val launcherPackageReceiver get() = this@MainActivity.launcherPackageReceiver
        val desktopInstallReceiver get() = this@MainActivity.desktopInstallReceiver
        val launcherProfileStateReceiver get() = this@MainActivity.launcherProfileStateReceiver
        val launcherProfileCallback get() = this@MainActivity.launcherProfileCallback
        val launcherProfileRefresh get() = this@MainActivity.launcherProfileRefresh
        val launcherStateExecutor get() = this@MainActivity.launcherStateExecutor
        val launcherExecutor get() = this@MainActivity.launcherExecutor
        val windowFreezeControllerDelegate get() = this@MainActivity.windowFreezeControllerDelegate
        val windowFreezeController get() = this@MainActivity.windowFreezeController
        val displayClient by lazy { PrivilegedCoreClient(hostActivity.applicationContext) }
        val workspaceResources get() = this@MainActivity.workspaceResources
        val refreshWorkspaceResources get() = this@MainActivity.refreshWorkspaceResources
        val windowFreezeCheck get() = this@MainActivity.windowFreezeCheck
        var launchableAppsCache by this@MainActivity::launchableAppsCache
        var launcherQuery by this@MainActivity::launcherQuery
        var launcherRenderedGeneration by this@MainActivity::launcherRenderedGeneration
        var launcherRenderedQuery by this@MainActivity::launcherRenderedQuery
        var launcherSearchRunnable by this@MainActivity::launcherSearchRunnable
        var launcherBlurAnimator by this@MainActivity::launcherBlurAnimator
        val androidLaunchTransitionOverlays get() = this@MainActivity.androidLaunchTransitionOverlays
        val platformContext get() = this@MainActivity.platformContext
        val displayModeTransition get() = this@MainActivity.displayModeTransition
        var debugRoutePending by this@MainActivity::debugRoutePending
        val mobileThumbCache get() = this@MainActivity.mobileThumbCache
        val finderClockTicker get() = this@MainActivity.finderClockTicker
    }

    private val desktopHost = DesktopHost()
    internal val widgetOwner get() = desktopHost

    internal fun openCompression(request: io.github.androiddesktop.files.ArchiveLaunch) {
        desktopHost.addWindow(desktopHost.archiveApp(), DisplayMode.PlaceholderSurface, "压缩",
            allowDuplicate = true, archiveInitial = request)
    }

    internal val settingsOperations by lazy { HegimiSettingOwners(desktopHost) }
    internal fun agentFilePanel(preview:(java.io.File,String)->Unit, close: () -> Unit) = with(desktopHost) {
        io.github.androiddesktop.files.TabbedFileManagerPanel(
            activity = this@MainActivity, controller = fileManagerController, dialogHost = this@MainActivity,
            onCloseWindow = close, onMessage = { updateConsole(it) },
            inlineExtensions = HegimiFilePreviewPlugin.extensions,
            onOpenFile = { file, title, choose ->
                if(!choose && file.extension.lowercase() in HegimiFilePreviewPlugin.extensions) preview(file,title)
                else openFileDocument(file,title,choose)
            },
            onDetachTab = { transfer ->
                addWindow(requestedApp = fileManagerApp(), mode = DisplayMode.PlaceholderSurface,
                    note = "文件标签拖出工作台", allowDuplicate = true, fileInitialTab = transfer,
                    launchOriginRect = launchOriginInRoot(transfer.launchOriginRect))
            },
        )
    }
    private var backgroundWindowReceiver: BackgroundWindowReceiver? = null

        private lateinit var rootLayer: FrameLayout

    private val desktopSafeInsets = Rect()
    private lateinit var desktopBlurTarget: BlurTarget

        private lateinit var shellContent: LinearLayout

    private val desktopLayerVerticalMarginDp = 3

        private lateinit var desktopLayer: FrameLayout

        private lateinit var desktopItemLayer: BlurTarget

    private lateinit var desktopItemHost: DesktopItemHost
    private val desktopFileDropController by lazy {
        DesktopFileDropController(this, onOpenDesktopDocument = ::openDesktopDocument)
    }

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
    private lateinit var consolePanel: View

    private lateinit var launcherPanel: View
    private lateinit var launcherPager: ViewPager2

    private lateinit var launcherPagedAdapter: LauncherPagedGridAdapter
    private lateinit var launcherList: GridView

    private lateinit var launcherAlphabetNav: LinearLayout
    private lateinit var launcherListAdapter: LauncherListAdapter

    private lateinit var launcherSearchInput: EditText
    private lateinit var launcherPageIndicator: TextView

    private lateinit var wallpaperHost: FrameLayout

        private lateinit var wallpaperController: DesktopWallpaperController

    private lateinit var pinnedDockAppsRow: LinearLayout

        private lateinit var dockGlass: FrameLayout

    private var dockLauncherIcon: ImageView? = null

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
    private var chromeSuppressed = false

    private var compactPickerExpanded = false

    /** 当前前台是可见的全屏窗口：顶栏让位，窗口在真实工作区内铺满。 */
    private var fullscreenFront = false
    private var launcherChromeSuppressed = false

    private var bottomBarAppsRow: LinearLayout? = null
    private var bottomBarSystemGroup: LinearLayout? = null

    private var bottomBarTrayGroup: LinearLayout? = null
    private var bottomBarInfo: BottomBarInfo? = null

    private var startMenuPanel: View? = null
    private var startMenuTiles: DesktopStartTileBoard? = null

    private var startMenuTileSignature: String = ""
    private var startMenuTileNotifyRunnable: Runnable? = null

    private var dockWindowMenu: KotlinDesignActionMenu.Handle? = null
    private var finderClockView: TextView? = null

    /** 首次启动引导：选择默认模式 + 介绍基本组件，只出现一次。 */
    private val onboardingOverlay by lazy { DesktopOnboardingOverlay(this) }
    private var onboardingPermissions: DesktopOnboardingPermissions? = null

    private val runningDockViews = linkedMapOf<String, View>()
    private val pinnedDockViews = linkedMapOf<String, View>()

    private val previewDockViews = linkedMapOf<Int, View>()
    private val dockMinimizedThumbs = HashMap<Int, ImageView>()

    /** Dock 图标位图缓存：同一应用（instanceKey）只栅格化一份，运行区图标与最小化缩略图角标共用同一 Bitmap。 */
    private val dockSharedIconBitmaps = LinkedHashMap<String, Bitmap>()
    private var dockShiftSlowMinimize = false

    private var dockIdleHideToken = 0

        internal data class DockMagnificationItem(
        val container: View,
        val icon: View,
        val glow: View,
        var windowId: Int,
        var label: String,
    )

    private val dockMagnificationItems = mutableListOf<DockMagnificationItem>()
    private var dockPreviewPopup: AttachedBarCard? = null


    private var dockPreviewWindowId = -1

    private val dockPreviewTimers by lazy { DockPreviewTimers(rootLayer) }
    private lateinit var toolsPanel: View

        private lateinit var scalePanel: View

    private var wirelessGuidePanel: WirelessDebugGuidePanel? = null
    private var wirelessGuideWindowId: Int? = null

    private var pairingPermissionDialog: DesktopMaterialDialogHandle? = null
    private var pendingPairingEndpoint: AndroidAdbBridge.PairingEndpoint? = null

    private var topBarCoreStatusLabel = "…"
    private var topBarCoreStatusDescription = "CORE · 正在检测 shell core"

    private val notificationPermissionRequestCode = 4203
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
    private val desktopOnboardingDefaults by lazy { DesktopOnboardingDesktopDefaults(this) }

        private val dockPrefs by lazy { getSharedPreferences("androiddesktop.dock", Context.MODE_PRIVATE) }

        private val customizationStore by lazy { DesktopCustomizationStore(this) }

    private val desktopItemStore by lazy { DesktopItemStore(this) }
    private val shortcutStore by lazy { DesktopShortcutStore(this) }

    private var shortcuts: Map<DesktopShortcutAction, DesktopShortcut> = emptyMap()
    private val pressedDesktopShortcuts = mutableMapOf<Pair<Int, Int>, DesktopShortcutAction>()

        private var customization = DesktopCustomization.Default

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

    private var lastTargetPackage = "com.android.settings"
    private lateinit var corePlanner: ContainerCorePlanner

    private lateinit var niriManager: NiriStyleWindowManager
    private var windowSeq = 1

    private val columnViews = linkedMapOf<Int, View>()
    private val aswRuntime: AswRuntime by lazy { AswRuntime(this, shellCommandBus.linuxEnvironment()) }

    private val aswSessions = linkedMapOf<Int, AswSession>()
    private val aswViews = linkedMapOf<Int, AswRfbView>()

    /**
     * 需求 19：Agent 与 GUI 共用的 ASW 工具。延迟构造，首次执行 Agent 命令时才解析 aswRuntime，
     * 避免在 shellCommandBus 构造期读取 aswRuntime→linuxEnvironment 的自引用。
     */
    private val agentAswTools: AgentAswTools by lazy {
        AgentAswTools(
            runtime = aswRuntime,
            register = { app -> registerAswApp(app) },
            // openAswSession 无返回值：窗口宿主必然已在这个 Activity 内接受会话，成功返回 true。
            open = { session -> openAswSession(session); true },
        )
    }

    private val pendingAswSessions = linkedMapOf<Int, AswSession>()
    private val remoteHostViews = linkedMapOf<Int, RemoteHostWindowView>()

    private val pendingRemoteWindows = linkedMapOf<Int, RemoteHostWindows.Window>()
    private val windowApps = linkedMapOf<Int, DesktopApp>()

    private val desktopWindows = linkedMapOf<Int, DesktopWindow>()

        private val minimizedWindowIds = linkedSetOf<Int>()

    private val closingWindowIds = linkedSetOf<Int>()

        private val fullscreenRestoreBounds = linkedMapOf<Int, Rect>()

    private val mobileHostedWasFullscreen = mutableMapOf<Int, Boolean>()
    private val mobileHostedRestoreBounds = mutableMapOf<Int, Rect>()

    private val desktopDialogDismissCallbacks = linkedMapOf<Int, () -> Unit>()
    private val desktopDialogDismissRequestedCallbacks = linkedMapOf<Int, () -> Unit>()

    private val desktopDialogKeyCallbacks = linkedMapOf<Int, (Int, KeyEvent) -> Boolean>()
    private val filePickerDialogs = mutableSetOf<Int>()

                private val embeddedSessions = linkedMapOf<Int, EmbeddedAppSurfaceView>()

        private val fileManagerPanels = linkedMapOf<Int, TabbedFileManagerPanel>()

    private val pendingFileTabs = linkedMapOf<Int, FileTabTransfer>()
    private val settingsPanels = linkedMapOf<Int, DesktopSettingsPanel>()

    private val browserPanels = linkedMapOf<Int, AndroidDesktopBrowserPanel>()
    private val officePanels = linkedMapOf<Int, SelfOfficeWindowPanel>()

    private val mediaPanels = linkedMapOf<Int, BuiltinMediaPanel>()

    /** 需求 16 应用市场窗口面板。 */
    private val marketPanels = linkedMapOf<Int, AppMarketPanel>()

    /** 需求 18 终端窗口面板。 */
    private val terminalPanels = linkedMapOf<Int, TerminalPanel>()

    /** 需求 19 NEKO AGENT 窗口面板。 */
    private val agentPanels = linkedMapOf<Int, NekoAgentPanel>()
    private val idePanels = linkedMapOf<Int, IdePanel>()

    /** 需求 16 本地 Web 应用运行时窗口（自建 Web 应用一键运行）。 */
    private val webAppPanels = linkedMapOf<Int, WebAppRuntimePanel>()
    private val pendingWebAppEntries = HashMap<Int, String>()

    private val internalWebAppPackage = "io.github.androiddesktop.internal.webapp"
    private val capturePackage = "io.github.androiddesktop.internal.capture"

    private val aswPackage = "io.github.androiddesktop.internal.asw"
    private val aswWindowPackage = "io.github.androiddesktop.internal.aswwindow"

    private val remoteHostPackage = "io.github.androiddesktop.internal.remotehost"
    private val remoteWindowPackage = "io.github.androiddesktop.internal.remotewindow"

    private val pendingMediaSources = linkedMapOf<Int, Pair<Uri, String>>()
    private val pendingOfficeSources = linkedMapOf<Int, OfficeSource>()

    private val pendingOfficeCreates = linkedMapOf<Int, String>()
    private val officeSourceKeys = linkedMapOf<Int, String>()

    private val officeFilePicker by lazy { OfficeFilePicker(this, this, fileManagerController) }
    private val pendingBrowserTabs = linkedMapOf<Int, BrowserTabTransfer>()

    private val fileManagerControllerDelegate = lazy { AndroidFileManagerController(this, ::restrictedStorageShell) }
    private val fileManagerController by fileManagerControllerDelegate

    private val fileApplicationRouterDelegate = lazy {
        FileApplicationRouter(
            this, this,
            openSpecial = { _, uri, title ->
                val file = java.io.File(requireNotNull(uri.path))
                openCompression(io.github.androiddesktop.files.ArchiveLaunch(
                    fileManagerController.documentsRoot.path, archive = file, title = title))
            },
            useDesktopApkInstaller = { customization.displayMode == DesktopDisplayMode.Desktop },
            onOpenDesktopDocument = ::openDesktopDocument,
        ) { application, uri, title ->
            if (application == BuiltinFileApplication.Office || application == BuiltinFileApplication.Spreadsheet) openOfficeDocument(uri, title)
            else openBuiltinMedia(BuiltinMediaKind.valueOf(application.name), uri, title)
        }
    }

    private val fileApplicationRouter by fileApplicationRouterDelegate
    private val internalSpreadsheetPackage = "io.github.androiddesktop.internal.spreadsheet"

    /** 需求 16：从市场安装后注册到桌面的 Web 应用，包名带实例 id。 */
    private val internalWebAppPackagePrefix = "$internalWebAppPackage."
    private val internalIdePackage = "io.github.androiddesktop.internal.ide"

    private val internalDialogPackagePrefix = "io.github.androiddesktop.internal.dialog"

    /** Shared prefix for every hosted panel, including the media editors built as `internal.media.*`. */
    private val internalToolPackagePrefix = "io.github.androiddesktop.internal."
    private val mobileBuiltinVisibility by lazy { MobileBuiltinVisibility(this) }

    private val launcherRepository by lazy { LauncherAppRepository(this) }
    private val desktopProfileApps by lazy { DesktopProfileApps(applicationContext, launcherRepository::cloneApps) }

    @Volatile private var launcherProfiles = DesktopProfileApps.Snapshot(emptyList(), emptySet())

    private val appCloneController by lazy { AppCloneController(applicationContext, launcherRepository) }
    private val iconCache = ConcurrentHashMap<String, Drawable>()

    /** 需求 04：启动器图标并发预取器；结果写入 iconCache，命中后合并刷新。 */
    private val iconPreloaderDelegate = lazy {
        LauncherIconPreloader(
            launcherRepository, iconCache, ::scheduleLauncherIconRefresh,
            loadProfileIcon = desktopProfileApps::loadIcon,
            initialTheme = customization.iconTheme,
        )
    }

    private val iconPreloader by iconPreloaderDelegate
    private val ideWorkspace by lazy {
        IdeWorkspace(applicationContext, shellCommandBus) { name, entry ->
            val open = java.util.concurrent.FutureTask {
                check(!isFinishing && !isDestroyed) { "桌面不可用" }
                openWebAppWindow(name, entry)
            }
            runOnUiThread(open)
            try {
                open.get(10, java.util.concurrent.TimeUnit.SECONDS)
            } catch (error: java.util.concurrent.TimeoutException) {
                open.cancel(false)
                throw error
            } catch (error: InterruptedException) {
                open.cancel(false)
                Thread.currentThread().interrupt()
                throw error
            }
        }
    }

    /**
     * 需求 18 / 19：命令行与 AI Agent 共用的系统命令总线。
     * 窗口、应用、截图、点击真实委托到本 Activity 的窗口状态；system 操作在下方实现。
     */
    private val shellCommandBus: ShellCommandBus by lazy {
        val bus = ShellCommandBus(this, ShellHostAdapter(
            listAppsFn = {
                val running = windowApps.values.map { it.packageName }.toSet()
                (builtinDesktopApps() + launcherRecords.values.map { launcherRepository.appWithOverrides(it) }).map { app ->
                    ShellAppEntry(app.label, app.packageName, app.packageName in running)
                }
            },
            launchAppFn = { packageName ->
                val app = resolveAppIdentity(DesktopCoreNative.desktopAppIdentity(packageName, android.os.Process.myUid() / 100_000))
                    ?: launcherRecords[packageName]?.let { launcherRepository.appWithOverrides(it) }
                when {
                    app == null -> false
                    !workspaceStarted -> desktopHost.openBackgroundWindow(app) != null
                    else -> {
                        openAppFromChrome(app)
                        true
                    }
                }
            },
            listWindowsFn = {
                niriManager.snapshot().windows.map { state ->
                    val app = windowApps[state.windowId]
                    val frame = columnViews[state.windowId] as? BorderlessDesktopWindow
                    val boundsText = frame?.let { f ->
                        val b = f.currentBounds()
                        "(${b.left},${b.top},${b.right},${b.bottom})"
                    }.orEmpty()
                    ShellWindowInfo(
                        windowId = state.windowId,
                        title = app?.label ?: "",
                        packageName = app?.packageName ?: "",
                        focused = state.focused,
                        bounds = boundsText,
                    )
                }
            },
            focusWindowFn = { id -> if (columnViews.containsKey(id)) { focusColumn(id); true } else false },
            closeWindowFn = { id ->
                if (columnViews.containsKey(id)) {
                    removeColumn(id)
                    true
                } else false
            },
            minimizeWindowFn = { id ->
                if (columnViews.containsKey(id) && id !in minimizedWindowIds) {
                    minimizeWindow(id)
                    true
                } else false
            },
            maximizeWindowFn = { id ->
                if (columnViews.containsKey(id)) {
                    toggleFullscreenWindow(id)
                    true
                } else false
            },
            captureWindowFn = ::captureWindowForCommand,
            screenshotWindowFn = { id, path -> WindowCapture.captureToFile(path) { captureWindowForCommand(id, it) } },
            tapWindowFn = { id, x, y ->
                val frame = columnViews[id] as? BorderlessDesktopWindow
                if (frame == null) false else {
                    // 需求 18：应用内容坐标需先换算为窗口 View 本地坐标（补偿标题栏 chromeHeight 与 contentHost 内边距）。
                    val point = frame.contentPointToLocal(x, y)
                    val down = android.view.MotionEvent.obtain(
                        android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(),
                        android.view.MotionEvent.ACTION_DOWN, point.x, point.y, 0,
                    )
                    val up = android.view.MotionEvent.obtain(
                        android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis() + 40,
                        android.view.MotionEvent.ACTION_UP, point.x, point.y, 0,
                    )
                    val handled = frame.dispatchTouchEvent(down) or frame.dispatchTouchEvent(up)
                    down.recycle(); up.recycle(); handled
                }
            },
            browserActionFn = { id, action, selector, value, done ->
                if (action == "search_web") {
                    if (browserPanels.isEmpty()) addWindow(browserApp(), DisplayMode.PlaceholderSurface, "Agent 网页搜索")
                    val entry = browserPanels.entries.firstOrNull()
                    if (entry == null) done(ShellCommandResult(false, "无法打开内置浏览器"))
                    else {
                        val url = entry.value.searchInNewTab(value)
                        done(ShellCommandResult(true, JSONObject().put("windowId", entry.key).put("url", url).toString()))
                    }
                } else {
                    val browser = browserPanels[id]
                    if (browser == null) done(ShellCommandResult(false, "目标不是内置浏览器窗口"))
                    else browser.agentAction(action, selector, value, done)
                }
            },
            windowActionFn = ::runWindowAutomation,
            filesActionFn = { action, path, query, done ->
                if (action == "list") fileManagerController.listDirectory(path, callback = done)
                else fileManagerController.search(path, query, callback = done)
            },
            createFolderFn = { parentPath, name, done ->
                fileManagerController.createFolder(parentPath, name, checkSharedAccess = true, callback = done)
            },
            copyFileFn = { source, destination, done -> fileManagerController.copyFileForApi(source, destination, done) },
            resolveInfoFileFn = { path, done -> fileManagerController.resolveDesktopReference(path, done) },
            ideActionFn = { args -> ideWorkspace.execute(args) },
            systemFn = { op, args -> runShellSystemOperation(op, args) },
        ))
        // 需求 18 / 19：Agent 的 ASW 控制延迟到真正执行时才创建 tools。这里绝不能读 aswRuntime：
        // aswRuntime 依赖 shellCommandBus.linuxEnvironment()，构造期直接取会形成自引用。
        bus.agentAswAction = { operation ->
            val canonical = when (operation) {
                "asw_install" -> "install"
                "asw_status" -> "status"
                "asw_install_pcl2" -> "pcl2"
                "asw_pcl2_status" -> "pcl2 status"
                "open_pcl2" -> "pcl2 open"
                else -> operation
            }
            agentAswTools.execute(canonical)
        }
        bus
    }

    private val agentWorkspace by lazy {
        NekoAgentWorkspace(
            context = this,
            desktopStarted = { workspaceStarted },
            operationRoot = { rootLayer },
            operationTarget = { id -> columnViews[id] as? BorderlessDesktopWindow },
            operationPoint = { id, x, y, display ->
                val frame = columnViews[id] as? BorderlessDesktopWindow
                val point = if (display) embeddedSessions[id]?.displayPointToContent(x, y) else null
                frame?.contentPointToLocal(point?.x ?: x, point?.y ?: y)
                    ?: android.graphics.PointF(x.toFloat(), y.toFloat())
            },
            windows = {
                niriManager.snapshot().windows.map { state ->
                    val app = windowApps[state.windowId]
                    val browser = browserPanels[state.windowId]
                    val page = browser?.agentWorkspacePage()
                    val frame = columnViews[state.windowId] as? BorderlessDesktopWindow
                    val minimized = state.windowId in minimizedWindowIds
                    NekoAgentWorkspace.Window(
                        state.windowId, page?.first?.ifBlank { app?.label.orEmpty() } ?: app?.label.orEmpty(),
                        page?.second?.ifBlank { app?.packageName.orEmpty() } ?: app?.packageName.orEmpty(),
                        browser != null, app?.packageName.orEmpty(), state.focused,
                        minimized = minimized, maximized = frame?.fullscreen == true,
                        visible = !minimized && frame?.isShown == true && state.windowId !in closingWindowIds,
                        bounds = frame?.currentBounds(), label = app?.label.orEmpty(),
                    )
                }
            },
            capture = { id, done ->
                val browser = browserPanels[id]
                if (browser != null && id !in minimizedWindowIds && windowFreezeController.frozenBitmap(id) == null && columnViews[id]?.isShown == true) {
                    browser.captureAgentPreview({ callback -> captureWindowForCommand(id, callback) }, done)
                } else captureWindowForCommand(id, done)
            },
            focus = { id -> if (columnViews.containsKey(id)) { focusColumn(id); true } else false },
        )
    }

    private var launcherRecords: Map<String, LauncherAppRepository.Record> = emptyMap()
    private var launcherPackageReceiverRegistered = false

    private val startTileImages by lazy { DesktopStartTileImages(this) }
    private val homeRoleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        refreshHomeRoleStatus()
        fileManagerPanels.values.toList().forEach { it.onHostResume() }
        updateConsole(
            HomeRoleController.userGuide(this) +
                "\nroleRequestResult=${if (result.resultCode == RESULT_OK) "granted" else "not-granted"}"
        )
    }

    private val launcherPackageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val packageName = intent?.data?.schemeSpecificPart?.trim().orEmpty()
            if (packageName.isBlank()) return
            handleLauncherPackageEvent(
                intent?.action.orEmpty(),
                packageName,
                intent?.getBooleanExtra(Intent.EXTRA_REPLACING, false) == true,
            )
        }
    }

    private val desktopInstallReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val installed = DesktopAppPackageEvents.installedPackage(intent)
            if (installed != null) handleLauncherPackageEvent(Intent.ACTION_PACKAGE_ADDED, installed, replacing = false)
            else loadLauncherAppsAsync(refreshAfterCurrentScan = true)
        }
    }

    private val launcherProfileStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            scheduleLauncherProfileRefresh()
            if (intent.action == Intent.ACTION_MANAGED_PROFILE_REMOVED || intent.action == Intent.ACTION_PROFILE_REMOVED) {
                refreshManagedCloneCatalog(force = true)
            }
        }
    }

    private val launcherProfileCallback by lazy {
        desktopProfileApps.packageCallback { change ->
            if (change.replacing) return@packageCallback
            iconPreloader.invalidatePackages(listOf(change.packageName), change.userId)
            if (change.kind == DesktopProfileApps.ChangeKind.Removed) {
                closeUninstalledAppWindows(change.packageName, change.userId)
                refreshManagedCloneCatalog(force = true)
            }
            scheduleLauncherProfileRefresh()
        }
    }

    private val launcherProfileRefresh = Runnable {
        if (isFinishing || isDestroyed || launcherStateExecutor.isShutdown) return@Runnable
        launcherStateExecutor.execute {
            val profiles = desktopProfileApps.loadSnapshot()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                applyLauncherProfiles(profiles)
                val originals = launcherRecords.values.map(launcherRepository::appWithOverrides).sortedBy { it.label.lowercase() }
                publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "profile")
            }
        }
    }

    private val launcherStateExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AndroiddesktopLauncherState").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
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

    /**
     * 需求 01：伪窗口冻结控制器。失焦 5 分钟后把窗口冻结为最后一帧静态截图并停止 Surface 刷新；
     * 重新聚焦立刻解冻。集成见 [buildWindowFreezeTarget]。
     */
    private val windowFreezeControllerDelegate = lazy { WindowFreezeController(target = buildWindowFreezeTarget()) }
    private val windowFreezeController by windowFreezeControllerDelegate

    private val workspaceResources by lazy {
        DesktopWorkspaceResources(embeddedSessions, aswViews, remoteHostViews) {
            if (!isFinishing && !isDestroyed) applyWorkspaceResources(niriManager.snapshot())
        }
    }
    private val refreshWorkspaceResources = Runnable {
        if (!isFinishing && !isDestroyed) {
            applyWorkspaceResources(niriManager.snapshot())
            if (dockPreviewWindowId >= 0) scheduleDockPreviewRefresh()
        }
    }

    private val windowFreezeCheck = Runnable {
        // Schedule after asynchronous sampling releases the queue.
        windowFreezeController.onTick { scheduleWindowFreezeCheck() }
    }

    private val launcherStartup = Runnable {
        if (onboardingPrefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)) detectCoreOnStartup()
        loadLauncherAppsAsync()
    }

    private var launchableAppsCache: List<DesktopApp>? = null
    private var launcherQuery = ""

    private var launcherRenderedGeneration = -1
    private var launcherRenderedQuery = ""

        private var launcherSearchRunnable: Runnable? = null

        private var launcherBlurAnimator: ValueAnimator? = null

    private val androidLaunchTransitionOverlays = linkedSetOf<View>()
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
        if (value.colorSource == DesktopColorSource.System) {
            DynamicColors.applyToActivityIfAvailable(this)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val seed = if (value.colorSource == DesktopColorSource.Wallpaper) {
                value.wallpaperColorSeedArgb
            } else value.customColorSeedArgb
            value.colorScheme.applyTo(this, seed)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::niriManager.isInitialized) {
            desktopHost.windowRecovery.save(outState)
            val focused = niriManager.snapshot().focusedWindowId
            settingsPanels[focused]?.visiblePage()?.let { outState.putString("desktop_settings_page", it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ShellSession.start()
        desktopOnboardingDefaults.captureFreshEligibility()
        applyDebugWindowRouteOverride(preserveExistingIfAbsent = true)
        // 旋转/重建不是用户主动打开应用的请求，不重复自动跳转调试目标。
        if (savedInstanceState != null) debugRoutePending = false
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
        desktopHost.windowManagementState.spaces.restore(this, customization.workspaceAboveFirst)
        applyMaterialDynamicColors(customization)
        runCatching { Material3Tokens.applyPackAccent(Material3Tokens.readPackAccent(this)) }
        Material3Tokens.bind(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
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
        desktopHost.prepareWallpaper()
        corePlanner = ContainerCorePlanner(packageName, GlobalUiScale.effectiveDensityDpi(this))

        val columns = customization.columnLayout
        niriManager = NiriStyleWindowManager(dp(columns.gap)).apply {
            configure(columns, dp(columns.gap))
        }

                registerCoreStateReceiver()
        registerLauncherPackageReceiver()
        desktopHost.windowRecovery.prepare(savedInstanceState)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Material3Tokens.Background))
        setContentView(buildDesktopShell())
        rootLayer.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                rootLayer.viewTreeObserver.removeOnPreDrawListener(this)
                ShellSession.frameReady()
                return true
            }
        })
        savedInstanceState?.getString("desktop_settings_page")?.let { page ->
            rootLayer.post { desktopHost.openSettingsPage(page) }
        }
        backgroundWindowReceiver = BackgroundWindowReceiver(desktopHost).also { it.register(this) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (dismissTopmostDesktopOverlay()) return
                if (desktopItemHost.endMobileSelection()) return
                // 全屏前台时 Back 作为逃逸入口，先还原窗口而不是退出桌面。
                val focusedId = niriManager.snapshot().focusedWindowId
                if (focusedId !in minimizedWindowIds && focusedId !in closingWindowIds &&
                    columnViews[focusedId]?.isShown == true) {
                    if (usesDesktopWindows && windowApps[focusedId]?.packageName?.startsWith(internalDialogPackagePrefix) == true) {
                        removeColumn(focusedId)
                        return
                    }
                    if (webAppPanels[focusedId]?.handleBack() == true) return
                    if (browserPanels[focusedId]?.handleBack() == true) return
                    if (settingsPanels[focusedId]?.handleBack() == true) return
                    if (customization.displayMode == DesktopDisplayMode.Android && focusedId in mobileHostedWasFullscreen) {
                        val embedded = embeddedSessions[focusedId]
                        if (embedded != null) {
                            val now = android.os.SystemClock.uptimeMillis()
                            if (embedded.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))) {
                                embedded.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
                                return
                            }
                        }
                        if (columnViews[focusedId]?.consumeBuiltinBack() == true) return
                        removeColumn(focusedId)
                        return
                    }
                    val escapeFrame = columnViews[focusedId] as? BorderlessDesktopWindow
                    if (escapeFrame?.fullscreen == true) {
                        toggleFullscreenWindow(focusedId)
                        return
                    }
                }
                // Falling through at HOME backgrounds our own launcher and immediately brings it back.
                if (HomeRoleController.status(this@MainActivity).isDefaultHome) return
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
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 26 &&
            intent.action == LauncherApps.ACTION_CONFIRM_PIN_SHORTCUT) {
            val request = intent
            desktopLayer.post { desktopHost.confirmShortcut(request) }
        }
        // 需求 06：冷启动同样识别外部文件意图（分享/打开文件进入桌面）。
        intent?.takeIf { io.github.androiddesktop.files.DesktopFileIntent.isFileIntent(it) }?.let { incoming ->
            desktopLayer.postDelayed({ if (!isFinishing && !isDestroyed) handleExternalFileIntent(incoming) }, 700L)
        }
        desktopLayer.postDelayed({
            if (!isFinishing && !isDestroyed) ensureLauncherPanel()
        }, 180L)
        // 首次启动直接显示引导，授权只由引导中的明确操作触发。
        desktopLayer.post {
            if (!isFinishing && !isDestroyed) maybeShowOnboarding()
        }


    }

    override fun onStart() {
        super.onStart()
        ShellSession.record(ShellEvent.Foreground)
        workspaceStarted = true
        desktopHost.windowRecovery.reconnect()
        desktopSystemUi?.setWorkspaceVisible(true)
        finderClockView?.removeCallbacks(finderClockTicker)
        finderClockView?.post(finderClockTicker)
        if (columnViews.isNotEmpty()) applyWorkspaceState(niriManager.snapshot())
        syncCoreWorkspaceVisibility()
        desktopAppWidgetController?.onStart()
        desktopHost.photoWidgets.start()
    }

    override fun onStop() {
        ShellSession.record(ShellEvent.Background)
        workspaceStarted = false
        desktopSystemUi?.setWorkspaceVisible(false)
        finderClockView?.removeCallbacks(finderClockTicker)
        if (windowFreezeControllerDelegate.isInitialized()) syncWindowFreezeFocus(niriManager.snapshot())
        syncCoreWorkspaceVisibility()
        embeddedSessions.values.forEach { it.setForeground(false, immediate = true) }
        aswViews.values.forEach { it.setForeground(false) }
        remoteHostViews.values.forEach { it.setForeground(false) }
        browserPanels.values.forEach { it.setForeground(false) }
        officePanels.values.forEach { it.setForeground(false) }
        mediaPanels.values.forEach { it.setForeground(false) }
        desktopAppWidgetController?.onStop()
        desktopHost.photoWidgets.stop()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (Build.VERSION.SDK_INT >= 26 && intent.action == LauncherApps.ACTION_CONFIRM_PIN_SHORTCUT) {
            desktopHost.confirmShortcut(intent)
            return
        }
        applyDebugWindowRouteOverride()
        applyDebugDockHoverOverride()
        applyDebugDockPreviewOverride()
        // 需求 06：外部「打开/分享文件」意图必须先走文件路由器，
        // 否则会被下面的 debug/启动分支当成「启动应用」。
        if (io.github.androiddesktop.files.DesktopFileIntent.isFileIntent(intent)) {
            handleExternalFileIntent(intent)
            return
        }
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

    private fun applyDebugDockHoverOverride() = desktopHost.applyDebugDockHoverOverride()

    private fun applyDebugDockPreviewOverride() = desktopHost.applyDebugDockPreviewOverride()

    private fun applyDebugWindowRouteOverride(preserveExistingIfAbsent: Boolean = false) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            debugRoutePending = false
            DebugWindowRouteOverride.clear()
            return
        }
        val hasRouteExtra = intent?.hasExtra("androiddesktop_debug_window_route") == true
        val hasTargetExtra = intent?.hasExtra("androiddesktop_debug_window_target") == true
        if (!hasRouteExtra && !hasTargetExtra) {
            debugRoutePending = false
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
        // 只有当前 Intent 明确携带调试目标时才允许启动后自动打开，避免上一次调试目标
        // 常驻内存后在用户点开桌面应用时抢前台。
        debugRoutePending = target != null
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

    private var debugRoutePending = false

    private fun debugWindowRouteTarget(): String? = desktopHost.debugWindowRouteTarget()

                private fun buildDesktopShell(): View = desktopHost.buildDesktopShell()

    private fun applyDesktopSafeInsets() = desktopHost.applyDesktopSafeInsets()

    private fun rebuildDesktopChrome() = desktopHost.rebuildDesktopChrome()

    private fun restoreTransientSurfaceImmediately(view: View?, visible: Boolean) = desktopHost.restoreTransientSurfaceImmediately(view, visible)

    private fun rebuildAdaptiveTransientSurfaces() = desktopHost.rebuildAdaptiveTransientSurfaces()

    /** 需求 11：工作台移动模式的窗口缩略图缓存，窗口关闭或内存回收时清理。 */
    private val mobileThumbCache = MobileWorkbenchThumbnails()

    private fun setDesktopChromeSuppressed(suppressed: Boolean) = desktopHost.setDesktopChromeSuppressed(suppressed)

    private val finderClockTicker = object : Runnable {
        override fun run() {
            if (!workspaceStarted) return
            val clock = finderClockView ?: return
            val text = currentFinderClockText()
            if (clock.text.toString() != text) clock.text = text
            clock.postDelayed(this, if (customization.finderShowSeconds) 1000L else 15_000L)
        }
    }

    private fun currentFinderClockText(): String = desktopHost.currentFinderClockText()

    private fun scheduleStartMenuTileRefresh(active: Boolean) = desktopHost.scheduleStartMenuTileRefresh(active)

    private fun clearStartMenuBackdrop() = desktopHost.clearStartMenuBackdrop()

    private fun installStartMenuBackdrop(panel: View): StartMenuAttachedBackdrop? = desktopHost.installStartMenuBackdrop(panel)

    private fun toggleStartMenu(show: Boolean? = null) = desktopHost.toggleStartMenu(show)

    private fun openAppFromChrome(app: DesktopApp, launchAnchor: View? = null) = desktopHost.openAppFromChrome(app, launchAnchor)

    private fun openAppInDesktopWindow(app: DesktopApp, launchAnchor: View?, builtIn: Boolean) = desktopHost.openAppInDesktopWindow(app, launchAnchor, builtIn)

        private fun handleExternalFileIntent(intent: Intent) = desktopHost.handleExternalFileIntent(intent)

    private fun desktopWindowModeActive(): Boolean = desktopHost.desktopWindowModeActive()

    private fun edgeResizeAllowed(): Boolean = desktopHost.edgeResizeAllowed()

    private fun scheduleDockPreviewRefresh() = desktopHost.scheduleDockPreviewRefresh()

    private fun seedOnboardingDesktopIfPending() = desktopHost.seedOnboardingDesktopIfPending()

    private fun refreshPinnedDockApps(plan: DesktopDockModel = desktopHost.dockWindowPlan()) = desktopHost.refreshPinnedDockApps(plan)

    private fun resolveAppIdentity(identity: String): DesktopApp? = desktopHost.resolveAppIdentity(identity)

    private fun togglePinnedDockApp(app: DesktopApp) = desktopHost.togglePinnedDockApp(app)

    /**
     * 开始菜单内容滚动容器：高度上限由可用屏幕高度决定。
     * 窄屏 2 列磁贴会排成较多行，超出部分滚动而不是把面板顶出屏幕。
     */
    internal inner class StartMenuScrollView(context: Context) : ScrollView(context) {
        var maxHeightPx = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (maxHeightPx > 0) {
                val parentLimit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxHeightPx
                } else {
                    minOf(maxHeightPx, View.MeasureSpec.getSize(heightMeasureSpec))
                }
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(parentLimit, View.MeasureSpec.AT_MOST))
            } else {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    internal inner class ResizableLauncherLayout(context: Context) : LinearLayout(context) {
        private val resizeHitPx = dp(28)
        private var resizeEdges = 0
        private var resizeDownRawX = 0f
        private var resizeDownRawY = 0f
        private var resizeStartBounds = Rect()

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            if (scaleX == scaleY) return super.dispatchDraw(canvas)
            // The frame opens independently on each axis. Keep its content isotropic.
            val zoom = minOf(scaleX, scaleY)
            val saved = canvas.save()
            canvas.scale(zoom / scaleX, zoom / scaleY, width * .5f, height * .5f)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(saved)
        }

        override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): android.view.PointerIcon? {
            if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE && !launcherIsFullscreen() &&
                customization.launcherPresentation == DesktopLauncherPresentation.Window && edgeResizeAllowed()) {
                val edges = detectLauncherResizeEdges(event.getX(pointerIndex), event.getY(pointerIndex))
                resizePointer(context, edges and 1 != 0, edges and 4 != 0, edges and 2 != 0, edges and 8 != 0)
                    ?.let { return it }
            }
            return super.onResolvePointerIcon(event, pointerIndex)
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (launcherIsFullscreen() || customization.launcherPresentation != DesktopLauncherPresentation.Window) {
                resizeEdges = 0
                return super.onInterceptTouchEvent(event)
            }
            if (!edgeResizeAllowed()) {
                // 当前窗口不允许改尺寸时，边缘交给内部 View 正常点击/滚动。
                if (resizeEdges != 0) {
                    resizeEdges = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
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
            if (launcherIsFullscreen() || customization.launcherPresentation != DesktopLauncherPresentation.Window || resizeEdges == 0) {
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

    private fun openAswSession(session: AswSession) = desktopHost.openAswSession(session)

    private fun registerAswApp(app: AswApp): Boolean = desktopHost.registerAswApp(app)

    private fun settingsApp(): DesktopApp = desktopHost.settingsApp()

    internal fun settingsForAgent(open: Boolean): DesktopSettingsPanel? {
        if (open) openAppFromChrome(settingsApp())
        return settingsPanels.values.lastOrNull { it.isAttachedToWindow }
    }

    internal fun ideForAgent(): IdePanel? {
        openAppFromChrome(builtinDesktopApps().first { desktopHost.isIdeApp(it) })
        return idePanels.values.lastOrNull { it.isAttachedToWindow }
    }

    private fun fileManagerApp(): DesktopApp = desktopHost.fileManagerApp()

    private fun browserApp(): DesktopApp = desktopHost.browserApp()

    private fun spreadsheetApp(): DesktopApp = desktopHost.spreadsheetApp()

    private fun openWebAppWindow(name: String, entryPath: String) = desktopHost.openWebAppWindow(name, entryPath)

    private fun openWebAppWindow(name: String, entryPath: String, origin: RectF?) = desktopHost.openWebAppWindow(name, entryPath, origin)

    private fun restrictedStorageShell(): RestrictedStorageShell? = desktopHost.restrictedStorageShell()

    private fun runWindowAutomation(id: Int, action: String, args: JSONObject, done: (ShellCommandResult) -> Unit) = desktopHost.runWindowAutomation(id, action, args, done)

    private fun captureWindowForCommand(id: Int, done: (Bitmap?) -> Unit) = desktopHost.captureWindowForCommand(id, done)

    private fun runShellSystemOperation(op: String, args: List<String>): String = desktopHost.runShellSystemOperation(op, args)

    fun openOfficeDocument(uri: Uri, title: String) = desktopHost.openOfficeDocument(uri, title)

    fun openBuiltinMedia(kind: BuiltinMediaKind, source: Uri, title: String) = desktopHost.openBuiltinMedia(kind, source, title)

    fun openFileDocument(file: java.io.File, title: String = file.name, choose: Boolean = false) = desktopHost.openFileDocument(file, title, choose)

    private fun openDesktopDocument(request: DesktopDocumentRequest): Boolean = desktopHost.openDesktopDocument(request)

    private fun updateBuiltinWindowTitle(id: Int, title: String) = desktopHost.updateBuiltinWindowTitle(id, title)

    private fun builtinDesktopApps(): List<DesktopApp> = desktopHost.builtinDesktopApps()

    private fun withInternalLauncherApps(systemApps: List<DesktopApp>): List<DesktopApp> = desktopHost.withInternalLauncherApps(systemApps)

    private fun loadLauncherAppsAsync(refreshAfterCurrentScan: Boolean = false) = desktopHost.loadLauncherAppsAsync(refreshAfterCurrentScan)

    private fun publishLauncherSnapshot(
        apps: List<DesktopApp>,
        records: Map<String, LauncherAppRepository.Record>,
        source: String,
    ) = desktopHost.publishLauncherSnapshot(apps, records, source)

    private fun launcherAlphabetKey(app: DesktopApp): Char = desktopHost.launcherAlphabetKey(app)

    private fun rebuildLauncherAlphabetNav() = desktopHost.rebuildLauncherAlphabetNav()

    internal inner class LauncherListAdapter : BaseAdapter() {
        private var apps: List<DesktopApp> = emptyList()
        fun submit(value: List<DesktopApp>) {
            apps = value.sortedWith(compareBy<DesktopApp>({ launcherAlphabetKey(it) }, { it.label.lowercase() }))
            notifyDataSetChanged()
            if (::launcherAlphabetNav.isInitialized && customization.displayMode != DesktopDisplayMode.Android) rebuildLauncherAlphabetNav()
        }
        fun alphabet(): List<Char> = apps.map(::launcherAlphabetKey).distinct()
        fun positionForLetter(initial: Char): Int = apps.indexOfFirst { launcherAlphabetKey(it) == initial }
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): DesktopApp = apps[position]
        override fun getItemId(position: Int): Long = getItem(position).packageName.hashCode().toLong()
        override fun hasStableIds(): Boolean = true
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            if (customization.displayMode == DesktopDisplayMode.Android) {
                return (convertView as? MobileLauncherTileView ?: MobileLauncherTileView()).apply { bind(getItem(position)) }
            }
            return (convertView as? LauncherListRowView ?: LauncherListRowView()).apply { bind(getItem(position)) }
        }
    }

    private inner class MobileLauncherTileView : LinearLayout(this@MainActivity) {
        private val icon = roundedLauncherIconView(56)
        private val label = text("", 12f, color = Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            val height = maxOf(dp(108), dp(72) + 2 * label.lineHeight)
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
            addView(icon, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }

        fun bind(app: DesktopApp) {
            label.text = app.label
            contentDescription = "启动 ${app.label} · androiddesktop-launch-app-${app.packageName}"
            icon.setImageDrawable(resolveLauncherIconFast(app))
            bindLauncherActions(this, app, icon)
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

    internal inner class LauncherTileView : LinearLayout(this@MainActivity), LauncherCompactTile {
        private var compactSpacing = false
        private val icon = LauncherTileIconView()
        private val labelView = DesktopIconLabel(this@MainActivity).apply {
            textSize = 12f
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            maxLines = 1
        }
        init {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val hover = SpringState(1f)
            var hoverAnimator: android.animation.ValueAnimator? = null
            icon.setOnHoverListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                    event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
                    hoverAnimator?.cancel()
                    val goal = if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER) 1.06f else 1f
                    if (!AppMotion.reducedMotion(context)) {
                        var last = 0L
                        hoverAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                            duration = 500L
                            addUpdateListener {
                                val now = it.currentPlayTime
                                val active = hover.advance(goal, ((now - last) * 0.001f).coerceIn(0.0005f, 0.05f), 24f, 0.68f, 0.0005f)
                                last = now
                                icon.scaleX = hover.position
                                icon.scaleY = hover.position
                                if (!active) it.cancel()
                            }
                            start()
                        }
                    }
                }
                false
            }
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = null
            AppMotion.installPressFeedback(this)
            val gap = if (customization.launcherShowLabels) dp(12) else 0
            labelView.visibility = if (customization.launcherShowLabels) View.VISIBLE else View.GONE
            addView(icon, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = gap })
            addView(labelView)
        }
        override fun setCompactSpacing(compact: Boolean) {
            if (compactSpacing == compact) return
            compactSpacing = compact
            val verticalPadding = dp(if (compact) 2 else 5)
            setPadding(dp(6), verticalPadding, dp(6), verticalPadding)
            (icon.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                val gap = if (customization.launcherShowLabels) dp(if (compact) 2 else 12) else 0
                if (params.bottomMargin != gap) {
                    params.bottomMargin = gap
                    icon.requestLayout()
                }
            }
        }
        fun bind(app: DesktopApp) {
            contentDescription = "启动 ${app.label} · androiddesktop-launch-app-${app.packageName}"
            val showLabels = customization.launcherShowLabels
            labelView.visibility = if (showLabels) View.VISIBLE else View.GONE
            (icon.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                val gap = if (showLabels) dp(if (compactSpacing) 2 else 12) else 0
                if (params.bottomMargin != gap) {
                    params.bottomMargin = gap
                    icon.requestLayout()
                }
            }
            labelView.text = app.label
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

        fun updateIcon(app: DesktopApp) {
            icon.setImageDrawable(resolveLauncherIconFast(app))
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

    private fun roundedLauncherIconView(sizeDp: Int): ImageView = desktopHost.roundedLauncherIconView(sizeDp)

            private fun bindLauncherActions(target: View, app: DesktopApp, launchAnchor: View) = desktopHost.bindLauncherActions(target, app, launchAnchor)

    private fun ensureLauncherPanel() = desktopHost.ensureLauncherPanel()

        private fun toggleToolsPanel(forceVisible: Boolean? = null) = desktopHost.toggleToolsPanel(forceVisible)

    private fun toggleScalePanel(forceVisible: Boolean? = null) = desktopHost.toggleScalePanel(forceVisible)

    private fun applyRuntimeCustomization(value: DesktopCustomization) = desktopHost.applyRuntimeCustomization(value)

    private fun applyUiDisplayProfile(profile: GlobalUiScale.Profile) = desktopHost.applyUiDisplayProfile(profile)

    private fun applySystemBarVisibility(value: DesktopCustomization) = desktopHost.applySystemBarVisibility(value)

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
        if (startMenuWasVisible) {
            startMenuPanel?.let(::installStartMenuBackdrop)
            scheduleStartMenuTileRefresh(true)
        }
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
        if (!hasFocus && desktopHost.dockDrag.active) desktopHost.dockDrag.cancel()
        if (!hasFocus) {
            desktopHost.windowManagementState.pointer.reset()
            desktopHost.tileDrag.cancel()
        }
        if (hasFocus) {
            applySystemBarVisibility(customization)
            scheduleShizukuCoreRecovery("window-focus-regained")
        }
        scheduleDockPreviewRefresh()
    }

    private fun applyDesktopCustomization(updated: DesktopCustomization) = desktopHost.applyDesktopCustomization(updated)

    private fun applyDesktopCustomization(updated: DesktopCustomization, requestDesktopAuthorization: Boolean) = desktopHost.applyDesktopCustomization(updated, requestDesktopAuthorization)

    private fun addWindow(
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
    ) = desktopHost.addWindow(requestedApp, mode, note, allowDuplicate, browserInitialTab, launchOriginRect, fileInitialTab, officeInitial, officeCreate, mediaInitial, webAppEntry, initialDocument)

    internal val usesDesktopWindows get() = customization.displayMode == DesktopDisplayMode.Desktop

    override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle = desktopHost.showDesktopMaterialDialog(spec)

    private fun minimizeWindow(id: Int) = desktopHost.minimizeWindow(id)

    private fun toggleFullscreenWindow(id: Int) = desktopHost.toggleFullscreenWindow(id)

    private fun focusColumn(id: Int, restoreOrigin: RectF? = null) = desktopHost.focusColumn(id, restoreOrigin)

    private fun removeColumn(id: Int) = desktopHost.removeColumn(id)

    private fun closeColumnConfirmed(id: Int) = desktopHost.closeColumnConfirmed(id)

    private fun removeColumnImmediate(id: Int) = desktopHost.removeColumnImmediate(id)

    private fun applyWorkspaceState(state: NiriWorkspaceState, openingWindowId: Int? = null) = desktopHost.applyWorkspaceState(state, openingWindowId)

    private fun applyWorkspaceResources(state: NiriWorkspaceState) = desktopHost.applyWorkspaceResources(state)

    private fun applyWindowManagementMode(animated: Boolean = false, immediateWindowId: Int? = null) = desktopHost.applyWindowManagementMode(animated, immediateWindowId)

    private fun syncWindowFreezeFocus(state: NiriWorkspaceState) = desktopHost.syncWindowFreezeFocus(state)

    private fun scheduleWindowFreezeCheck() = desktopHost.scheduleWindowFreezeCheck()

    private fun buildWindowFreezeTarget(): WindowFreezeController.FreezeTarget = desktopHost.buildWindowFreezeTarget()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (::rootLayer.isInitialized && HegimiOperationOverlay.dispatch(rootLayer, event)) return true
        if (::rootLayer.isInitialized) (rootLayer as? DesktopPointerRoot)?.motion(event)
        if (desktopHost.windowManagementState.spaces.swipe.dispatch(desktopHost, event) { cancel -> super.dispatchTouchEvent(cancel) }) return true
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (::rootLayer.isInitialized && HegimiOperationOverlay.dispatch(rootLayer, event)) return true
        if (::rootLayer.isInitialized) (rootLayer as? DesktopPointerRoot)?.motion(event)
        desktopHost.trackOverviewCorner(event)
        if (desktopHost.workspaceScroll(event)) return true
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE ||
            event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
            event.actionMasked == MotionEvent.ACTION_HOVER_EXIT
        ) desktopHost.trackDockEdge(event)
        if (customization.pointerFocus.enabled && customization.displayMode == DesktopDisplayMode.Desktop) {
            val pointer = desktopHost.windowManagementState.pointer
            if (pointer.begin(event)) {
                val handled = super.dispatchGenericMotionEvent(event)
                pointer.finish(desktopHost, event)
                return handled
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::niriManager.isInitialized) {
            val id = niriManager.focusedId
            if (embeddedSessions[id]?.keymapOverlay()?.handleKey(event) == true) {
                if (event.action == KeyEvent.ACTION_DOWN) workspaceResources.onInputAttempt(id)
                return true
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && desktopHost.dockDrag.active) {
            if (event.action == KeyEvent.ACTION_DOWN) desktopHost.dockDrag.cancel()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && desktopHost.tileDrag.active) {
            if (event.action == KeyEvent.ACTION_DOWN) desktopHost.tileDrag.cancel()
            return true
        }
        if (::rootLayer.isInitialized) (rootLayer as? DesktopPointerRoot)?.key(event)
        if (event.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || event.keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            dockShiftSlowMinimize = event.action == KeyEvent.ACTION_DOWN
        }
        val key = event.deviceId to event.keyCode
        if (event.action == KeyEvent.ACTION_UP && pressedDesktopShortcuts.remove(key) != null) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0) {
            pressedDesktopShortcuts[key]?.let { action ->
                if (isRepeatableDesktopAction(action) && (shortcutMatches(action, event) || desktopHost.niriAlias(event) == action) && !isTextNavigationShortcut(action, event)) {
                    executeDesktopAction(action)
                }
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) pressedDesktopShortcuts.remove(key)
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && hasDismissibleDesktopOverlay()) {
            if (event.action == KeyEvent.ACTION_UP) dismissTopmostDesktopOverlay()
            return true
        }
        val overview = desktopHost.windowManagementState.spaces.overview
        if (overview != null && !event.isAltPressed && !event.isMetaPressed &&
            event.keyCode in listOf(
                KeyEvent.KEYCODE_F2,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER,
            )
        ) return overview.dispatchKeyEvent(event)
        if (desktopDialogKeyCallbacks.isNotEmpty() && ::niriManager.isInitialized && !hasDismissibleDesktopOverlay()) {
            val focusedId = niriManager.snapshot().focusedWindowId
            if (focusedId !in minimizedWindowIds && focusedId !in closingWindowIds) {
                desktopDialogKeyCallbacks[focusedId]?.let { onKey ->
                    return onKey(event.keyCode, event) || super.dispatchKeyEvent(event)
                }
            }
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (event.repeatCount > 0) return super.dispatchKeyEvent(event)

        val action = DesktopShortcutAction.entries.firstOrNull { shortcutMatches(it, event) }
            ?: desktopHost.niriAlias(event)
        if (action != null && !isTextNavigationShortcut(action, event) && executeDesktopAction(action)) {
            pressedDesktopShortcuts[key] = action
            return true
        }
        // Clicking a desktop title handle focuses the host rather than its children.
        // Deliver app shortcuts to the active window even with no text field focused.
        if ((event.isCtrlPressed || event.isAltPressed || event.keyCode == KeyEvent.KEYCODE_F5) &&
            ::niriManager.isInitialized && customization.displayMode == DesktopDisplayMode.Desktop &&
            !hasDismissibleDesktopOverlay()) {
            val id = niriManager.snapshot().focusedWindowId
            val target: View? = fileManagerPanels[id] ?: idePanels[id]
            if (target != null && target.isShown && !target.hasFocus() &&
                id !in minimizedWindowIds && id !in closingWindowIds && target.dispatchKeyEvent(event)) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isTextNavigationShortcut(action: DesktopShortcutAction, event: KeyEvent): Boolean = desktopHost.isTextNavigationShortcut(action, event)

    private fun isRepeatableDesktopAction(action: DesktopShortcutAction): Boolean = desktopHost.isRepeatableDesktopAction(action)

    private fun maybeShowOnboarding() {
        if (onboardingPrefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)) return
        if (isFinishing || isDestroyed) return
        if (!::rootLayer.isInitialized || onboardingOverlay.isShowing()) return
        onboardingOverlay.show()
    }

    override val onboardingActivity: Activity get() = this

    override val onboardingContentLayer: FrameLayout get() = findViewById(android.R.id.content)

    override val onboardingDesktopLayer: View get() = rootLayer

    override val onboardingBlurTarget: BlurTarget?
        get() = desktopHost.shellLayoutState.wallpaperBlurTarget

    override val onboardingAnchor: View? get() = dockLauncherIcon

    override val onboardingSelectedMode: DesktopDisplayMode
        get() = pendingOnboardingDisplayMode ?: customization.displayMode

    /** 选择只保存在内存，最后确认时才提交。 */
    override fun onboardingSelectDisplayMode(mode: DesktopDisplayMode) {
        if (onboardingSelectedMode == mode) return
        pendingOnboardingDisplayMode = mode
    }

    override fun onboardingMarkComplete() {
        val selected = pendingOnboardingDisplayMode ?: customization.displayMode
        pendingOnboardingDisplayMode = null
        val updated = customizationStore.load(selected)
        customizationStore.save(updated)
        desktopOnboardingDefaults.markComplete(selected)
        applyDesktopCustomization(updated, requestDesktopAuthorization = false)
        seedOnboardingDesktopIfPending()
    }

    private fun onboardingPermissionAdapter(): DesktopOnboardingPermissions =
        onboardingPermissions ?: DesktopOnboardingPermissions(
            activity = this,
            files = fileManagerController,
            channel = { customization.privilegeChannel },
            openCoreSetup = {
                onboardingOverlay.suspendForCoreSetup()
                try {
                    toggleWirelessGuide(true)
                    check(wirelessGuideWindowId != null) { "无法打开特权通道窗口" }
                } catch (error: Exception) {
                    onboardingOverlay.resumeAfterCoreSetup()
                    throw error
                }
            },
            onChanged = { onboardingOverlay.permissionsChanged(it) },
        ).also { onboardingPermissions = it }

    override fun onboardingPermissionState(): JSONObject = onboardingPermissionAdapter().snapshot()

    override fun onboardingRefreshPermissions() = onboardingPermissionAdapter().refresh()

    override fun onboardingRequestPermission(permission: String): Result<Unit> = onboardingPermissionAdapter().request(permission)

    override fun onboardingCloseCoreSetup() {
        if (wirelessGuideWindowId != null) toggleWirelessGuide(false)
        else onboardingOverlay.resumeAfterCoreSetup()
    }

    override fun onboardingDismissed() {
        onboardingPermissions?.dispose()
        onboardingPermissions = null
    }

    private fun hasDismissibleDesktopOverlay(): Boolean = desktopHost.hasDismissibleDesktopOverlay()

    private fun dismissTopmostDesktopOverlay(): Boolean = desktopHost.dismissTopmostDesktopOverlay()

    private fun buildWindowActionItems(windowId: Int): List<KotlinDesignActionMenu.Item> = desktopHost.buildWindowActionItems(windowId)

    private fun executeDesktopAction(
        action: DesktopShortcutAction,
        targetWindowId: Int? = null,
    ): Boolean = desktopHost.executeDesktopAction(action, targetWindowId)

    private fun shortcutMatches(action: DesktopShortcutAction, event: KeyEvent): Boolean = desktopHost.shortcutMatches(action, event)

    private fun launcherIsFullscreen(): Boolean = desktopHost.launcherIsFullscreen()

        private fun toggleLauncher(forceVisible: Boolean? = null) = desktopHost.toggleLauncher(forceVisible)

    private fun refreshHomeRoleStatus() = desktopHost.refreshHomeRoleStatus()

                private fun showWirelessDebugGuide(required: Boolean = false, refresh: Boolean = true) = desktopHost.showWirelessDebugGuide(required, refresh)

    private fun toggleWirelessGuide(show: Boolean, refresh: Boolean = true) = desktopHost.toggleWirelessGuide(show, refresh)

    private fun detectCoreOnStartup() = desktopHost.detectCoreOnStartup()

    private fun probeCoreOnly(resetGuideDismissal: Boolean = false) = desktopHost.probeCoreOnly(resetGuideDismissal)

    private fun markCoreReady(message: String, channel: String = "CORE") = desktopHost.markCoreReady(message, channel)

    private fun refreshManagedCloneCatalog(force: Boolean = false) = desktopHost.refreshManagedCloneCatalog(force)

    private fun markAdbShellReady(message: String) = desktopHost.markAdbShellReady(message)

    private fun autoCopyCoreFailure(message: String, force: Boolean = false) = desktopHost.autoCopyCoreFailure(message, force)

        private fun updateCoreStatusUi(ready: Boolean?, detail: String, channel: String = "CORE") = desktopHost.updateCoreStatusUi(ready, detail, channel)

    private fun registerShizukuCoreAvailabilityListener() = desktopHost.registerShizukuCoreAvailabilityListener()

    private fun scheduleShizukuCoreRecovery(reason: String) = desktopHost.scheduleShizukuCoreRecovery(reason)

    private fun registerCoreStateReceiver() = desktopHost.registerCoreStateReceiver()

    private fun registerLauncherPackageReceiver() = desktopHost.registerLauncherPackageReceiver()

    private fun scheduleLauncherProfileRefresh() = desktopHost.scheduleLauncherProfileRefresh()

    private fun applyLauncherProfiles(profiles: DesktopProfileApps.Snapshot) = desktopHost.applyLauncherProfiles(profiles)

    private fun handleLauncherPackageEvent(action: String, packageName: String, replacing: Boolean) = desktopHost.handleLauncherPackageEvent(action, packageName, replacing)

    private fun packageName(): String = desktopHost.packageName()

    private fun closeUninstalledAppWindows(packageName: String, userId: Int) = desktopHost.closeUninstalledAppWindows(packageName, userId)

    private fun postPairingNotification(endpoint: AndroidAdbBridge.PairingEndpoint) = desktopHost.postPairingNotification(endpoint)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onboardingPermissions?.onRequestPermissionsResult(requestCode)
        if (requestCode == 4208 || requestCode == 4210) {
            settingsPanels.values.toList().forEach { it.onBluetoothPermissionResult(requestCode) }
        }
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

            private fun updateConsole(value: String) = desktopHost.updateConsole(value)

    private fun showDiagnosticConsole(value: String? = null) = desktopHost.showDiagnosticConsole(value)

    private fun scheduleLauncherIconRefresh() = desktopHost.scheduleLauncherIconRefresh()

    private fun resolveLauncherIconFast(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable = desktopHost.resolveLauncherIconFast(app, tint)

    private fun text(value: String, size: Float, bold: Boolean = false, color: Int): TextView = desktopHost.text(value, size, bold, color)

    private fun buildNiriIntro(): String = desktopHost.buildNiriIntro()

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (desktopAppWidgetController?.onActivityResult(requestCode, resultCode, data) == true) return
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
                super.onResume()
        fileApplicationRouter.onResume()
        desktopAppWidgetController?.onResume()
        fileManagerPanels.values.toList().forEach { it.onHostResume() }
        webAppPanels.values.toList().forEach { it.onHostResume() }
        applyRuntimeCustomization(customization)
        refreshHomeRoleStatus()
        val returnedFromWirelessDebugSettings = pendingWirelessDebugSettingsReturn
        pendingWirelessDebugSettingsReturn = false
        onboardingPermissions?.onResume()
        if (onboardingPrefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)) {
            probeCoreOnly(resetGuideDismissal = returnedFromWirelessDebugSettings)
        }
        applyWorkspaceState(niriManager.snapshot())
        // 需求 17：桌面可见时恢复视频 / HTML 壁纸播放。
        if (::wallpaperController.isInitialized) wallpaperController.onResume()
    }

    override fun onPause() {
        fileApplicationRouter.onPause()
        webAppPanels.values.toList().forEach { it.onHostPause() }
        if (::rootLayer.isInitialized) dockPreviewTimers.clear()
        // 需求 17：不可见时释放视频解码器、暂停 HTML 壁纸时钟。
        if (::wallpaperController.isInitialized) wallpaperController.onPause()
        super.onPause()
    }

    private fun syncCoreWorkspaceVisibility() = desktopHost.syncCoreWorkspaceVisibility()

    override fun onDestroy() {
        backgroundWindowReceiver?.let { unregisterReceiver(it) }
        if (!isChangingConfigurations) DesktopSessionService.stop(this)
        clearStartMenuBackdrop()
        onboardingOverlay.dismiss(complete = false)
        onboardingPermissions?.dispose()
        onboardingPermissions = null
        webAppPanels.values.toList().forEach { it.dispose() }
        webAppPanels.clear()
        agentPanels.values.toList().forEach { it.dispose() }
        agentPanels.clear()
        aswSessions.values.toList().forEach { it.close() }
        aswSessions.clear()
        pendingAswSessions.values.toList().forEach { it.close() }
        pendingAswSessions.clear()
        desktopHost.windowManagementState.spaces.slide.clear()
        WorkbenchBridge.clear()
        mobileThumbCache.clear()
        desktopFileDropController.dispose()
        if (::rootLayer.isInitialized) {
            rootLayer.removeCallbacks(windowFreezeCheck)
            rootLayer.removeCallbacks(refreshWorkspaceResources)
            rootLayer.removeCallbacks(launcherProfileRefresh)
        }
        if (windowFreezeControllerDelegate.isInitialized()) windowFreezeController.release()
        if (iconPreloaderDelegate.isInitialized()) iconPreloader.dispose()
        if (displayOutputControllerDelegate.isInitialized()) displayOutputController.dispose()
        desktopLayer.removeCallbacks(launcherStartup)
        desktopHost.dockState.gallery?.clear()
        dockPreviewWindowId = -1
        dockMinimizedThumbs.values.forEach(NiriWindowMotion::unbindPreview)
        NiriWindowMotion.clearPreviews(cancelAnimations = true)
        if (::rootLayer.isInitialized) dockPreviewTimers.clear()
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
        androidLaunchTransitionOverlays.toList().forEach { overlay ->
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }
        androidLaunchTransitionOverlays.clear()
        if (::wallpaperController.isInitialized) wallpaperController.dispose()
        desktopSystemUi?.dispose()
        desktopSystemUi = null
        voyageWorkbench?.release()
        voyageWorkbench = null
        desktopAppWidgetController?.dispose()
        desktopHost.photoWidgets.dispose()
        desktopAppWidgetController = null
        if (::desktopWidgetHost.isInitialized) desktopWidgetHost.dispose()

        finderClockView?.removeCallbacks(finderClockTicker)
        launcherStateExecutor.shutdownNow()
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
        idePanels.values.toList().forEach { it.dispose() }
        idePanels.clear()
        desktopHost.archivePanels.values.forEach { it.dispose() }
        desktopHost.archivePanels.clear()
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
            unregisterReceiver(desktopInstallReceiver)
            unregisterReceiver(launcherProfileStateReceiver)
            getSystemService(LauncherApps::class.java)?.unregisterCallback(launcherProfileCallback)
            launcherPackageReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (level) {
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                WindowFrameCache.clear(); NiriWindowMotion.clearPreviews()
                // 需求 11：内存紧张时释放移动模式缩略图缓存。
                mobileThumbCache.clear()
            }
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE -> { WindowFrameCache.trim(); NiriWindowMotion.trimPreviews() }
        }
    }

    private fun dp(value: Int): Int = desktopHost.dp(value)
}
