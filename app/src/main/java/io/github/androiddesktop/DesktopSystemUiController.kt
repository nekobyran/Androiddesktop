package io.github.androiddesktop

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityManager

import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable


import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState

import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider

import android.view.ViewGroup

import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView

import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnNextLayout

import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

import com.google.android.material.divider.MaterialDivider

import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView as BlurView

import java.io.File
import java.text.SimpleDateFormat

import java.util.Calendar

import java.util.Date
import java.util.Locale
import android.icu.util.ChineseCalendar

/**
 * Android / Material 3 desktop system chrome backed by Android's real platform state.
 * This class owns presentation/platform integration only; desktop/window state stays in MainActivity/Rust core.
 */
class DesktopSystemUiController(
    private val activity: Activity,
        private val blurTarget: BlurTarget,

    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun activeAppTitle(): String
        fun runningAppCount(): Int
        fun runningApps(): List<DesktopApp>
        fun focusedAppIdentity(): String?
        fun focusRunningApp(identity: String, anchor: View)
        fun resolveAppIcon(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable

        fun coreStatusLabel(): String
        fun coreStatusDescription(): String
        fun customization(): DesktopCustomization
        fun onTopBarHeightChanged(bar: View)
        fun showLauncher(focusSearch: Boolean)

        fun showDesktop()
                fun openSettings()
        fun openCoreSetup()
        fun openTools()
        fun openWorkbench()

        fun openPerformance()
        fun showDisplayOutput()

                fun pickWallpaper()
        fun addDesktopWidget(type: DesktopWidgetType)
        fun showAppWidgetPicker()
        fun createDesktopFolder()
        fun addAppToDesktop()
        fun arrangeDesktopItems()
        fun refreshDesktop()
        fun shortcutLabel(action: DesktopShortcutAction): String

        fun toggleTheme()

        fun requestNotificationPermission()
    }

    private val handler = Handler(Looper.getMainLooper())
        private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaSessionManager = activity.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val notificationListenerComponent = ComponentName(activity, DesktopNotificationListenerService::class.java)
    private val wifiManager = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var batteryView: View? = null
    private var wifiView: View? = null
    private var bluetoothView: View? = null
    private var soundView: View? = null
    private var coreView: View? = null
        private var clockView: TextView? = null
        private var runningAppsHost: LinearLayout? = null
    private var runningAppsRegion: View? = null
    private var runningAppsRail: FrameLayout? = null
    private var runningAppsFocusIndicator: View? = null
    private var runningAppsFocusLayoutListener: View.OnLayoutChangeListener? = null
    private var runningAppsOverflowButton: TextView? = null
    private var runningAppsMenu: PopupMenu? = null
    private var runningAppButtons = LinkedHashMap<String, MaterialButton>()
    private var compactRunningApps = false
    private var visibleRunningLimit = MAX_TOP_BAR_RUNNING_APPS
    private var runningAppsMerged = false
    private var runningStructureGeneration = 0
    private var mergedLauncherButton: View? = null
    private var renderedRunningCount = 0

    private var notificationAppsHost: LinearLayout? = null

    /** 左侧应用胶囊的承载容器（可见性跟随其内容）。 */
    private var leftClusterHost: FrameLayout? = null

    /** 中央时钟胶囊的承载容器。 */
    private var centerSlotHost: FrameLayout? = null

    /** 顶栏各胶囊之间的弹性空隙（权重 1，透明，直接透出桌面）。 */
    private fun flexibleSpacer(): View = View(activity).apply { setBackgroundColor(Color.TRANSPARENT) }

    /** 顶栏各胶囊之间的固定空隙（透明，直接透出桌面）。 */
    private fun fixedSpacer(widthDp: Int): View = View(activity).apply {
        setBackgroundColor(Color.TRANSPARENT)
        minimumWidth = dp(widthDp)
    }

    private var memoryView: TextView? = null
    private var cpuView: TextView? = null
        private var centerRegion: FrameLayout? = null
    private var centerRegionWidthAnimator: ValueAnimator? = null
    private var centerNaturalWidth = 0
    private var centerAvailableWidth = 0
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L
    private var lastTopBarAppsSignature = ""
    private var lastTopBarFocusedIdentity: String? = null
    private var lastNotificationAppsSignature = ""


    private var messageIslandView: LinearLayout? = null
    private var islandLeadingIcon: ImageView? = null
    private var islandTextView: TextView? = null
    private var islandMediaControls: LinearLayout? = null
    private var islandMediaPlayButton: MaterialButton? = null
    private var messageIslandEntry: DesktopNotificationRepository.Entry? = null
    private var mediaIslandController: MediaController? = null
    private var lastIslandNotificationRevision = 0L



    private var islandHideRunnable: Runnable? = null
    private var activePanelPopup: PopupWindow? = null
    private var activePanelContainer: LinearLayout? = null
    private var disposed = false
    private var desktopPointerX = Float.NaN
    private var desktopPointerY = Float.NaN


    private val ticker = object : Runnable {
        override fun run() {
            if (disposed) return
            refreshTopBarState()
            handler.postDelayed(this, 1_000L)
        }
    }

        fun dispose() {
                disposed = true
        handler.removeCallbacks(ticker)
        islandHideRunnable?.let(handler::removeCallbacks)
        islandHideRunnable = null
        centerRegionWidthAnimator?.cancel()
        centerRegionWidthAnimator = null
        runningAppsFocusLayoutListener?.let { runningAppsRail?.removeOnLayoutChangeListener(it) }
        runningAppsFocusLayoutListener = null
        runningAppsMenu?.dismiss()
        runningAppsMenu = null
        activePanelPopup?.dismiss()
        activePanelPopup = null
        activePanelContainer = null

    }

    fun buildTopBar(): View {
        disposed = false
        val config = callbacks.customization()
        val resourcesConfig = activity.resources.configuration
        val compactPortrait =
            resourcesConfig.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val compactChrome = compactPortrait || resourcesConfig.screenWidthDp < 900
        compactRunningApps = resourcesConfig.screenWidthDp < 600

        val bar = FrameLayout(activity).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            minimumHeight = dp(56)
            setBackgroundColor(Color.TRANSPARENT)
            elevation = 0f
            clipChildren = false
            clipToPadding = false
            contentDescription = "Android 桌面系统栏"
        }

        val systemRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = "Android Material 3 系统栏"
        }

        val leftCluster = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = "系统栏左侧：应用与运行任务"
        }
        // The compact capsule has no spare width while its contents change. Keep its measured
        // width in sync with the running entries instead of clipping them during layout changes.
        if (!compactRunningApps) AppMotion.installTopBarStructureMotion(leftCluster)
        val launcherButton = topBarIconButton(R.drawable.ic_launchpad_rocket_24, "应用启动器", leftCapsuleOnColor) { callbacks.showLauncher(false) }
        mergedLauncherButton = launcherButton
        val launcherWorkspace = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(launcherButton)
            if (config.workbenchEnabled && !compactPortrait) {
                addView(topBarIconButton(R.drawable.ic_workspace_24, "工作区概览", leftCapsuleOnColor) { callbacks.openWorkbench() })
            }
        }
        leftCluster.addView(launcherWorkspace, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val runningHost = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = "运行中的应用"
        }
        runningAppsHost = runningHost
        if (!compactRunningApps) AppMotion.installTopBarStructureMotion(runningHost)
        runningAppButtons.clear()
        runningAppsOverflowButton = null
        val focusIndicator = View(activity).apply {
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(leftCapsuleOnColor, 36),
                dp(12),
            )
            alpha = 0f
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            tag = "topbar-focus-indicator"
        }
        runningAppsFocusIndicator = focusIndicator
        runningAppsRail = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            tag = "topbar-running-region"
            addView(
                focusIndicator,
                FrameLayout.LayoutParams(
                    runningAppEntryWidthPx(),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.START or Gravity.CENTER_VERTICAL,
                ),
            )
            addView(
                runningHost,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }.also { rail ->
            runningAppsRegion = rail
            leftCluster.addView(
                rail,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
                },
            )
        }

        // 顶栏保留左、操作、通知三段 Material 表面；三段共用底色、描边和间距，
        // 中央时钟继续直接落在壁纸上，维持 niri 式轻量分组。
        val leftSlotHost = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = true
            addView(
                leftCluster,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL),
            )
        }
        leftClusterHost = leftSlotHost

        val centerLayer = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = true
            contentDescription = "系统栏中央：时间与实时通知"
        }
        clockView = label("--:--", 15f, true, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            contentDescription = "时间"
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(config.finderCornerRadiusDp))
            AppMotion.installPressFeedback(this)
            setOnClickListener { showDateTimePanel(this) }
        }
        // 中央时钟的宽度必须给足：WRAP_CONTENT 会按占位串 "--:--" 测量，随后 setText 换成
        // 真实时间时文字比内容区更宽而溢出，表现为"时钟偏右"。这里用固定宽度 + 居中，
        // 让任意时间格式（HH:mm / HH:mm:ss）都稳定居中。
        centerLayer.addView(clockView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        androidx.core.view.ViewCompat.postOnAnimationDelayed(centerLayer, {
            val cv = clockView
            if (cv != null) {
                val locCv = IntArray(2).also { cv.getLocationOnScreen(it) }
                val locLayer = IntArray(2).also { centerLayer.getLocationOnScreen(it) }
                val locBar = IntArray(2).also { bar.getLocationOnScreen(it) }
                val locRow = IntArray(2).also { systemRow.getLocationOnScreen(it) }
                val lay = cv.layout
                val glyphW = lay?.getLineWidth(0) ?: -1f
                android.util.Log.i(
                    "AdTopBarGeom",
                    "CLOCK text='${cv.text}' cvW=${cv.width} cvScreenL=${locCv[0]} cvLeftInLayer=${cv.left} " +
                        "| layerW=${centerLayer.width} layerScreenL=${locLayer[0]} layerScreenCx=${locLayer[0] + centerLayer.width / 2} layerPadL=${centerLayer.paddingLeft} " +
                        "| barW=${bar.width} barScreenL=${locBar[0]} barPadL=${bar.paddingLeft} barPadR=${bar.paddingRight} " +
                        "| rowW=${systemRow.width} rowScreenL=${locRow[0]} rowLeftInBar=${systemRow.left} " +
                        "| glyphW=$glyphW gravity=${cv.gravity} align=${lay?.alignment}",
                )
            }
        }, 1500L)
        messageIslandView = buildIslandView().also { island ->
            centerLayer.addView(island, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        }
        val centerPill = topBarRegion(centerLayer, config)
        centerPill.tag = "topbar-center-pill"
        centerLayer.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        centerPill.contentDescription = "系统栏中央：时间与实时通知"
        centerRegion = centerPill
        val centerHeight = maxOf(capsuleHeightPx(), dp(48), clockView!!.lineHeight + clockView!!.paddingTop + clockView!!.paddingBottom)
        bar.minimumHeight = maxOf(dp(TOP_BAR_MIN_HEIGHT_DP), centerHeight + dp(8))

        // 左端：应用胶囊（启动台 / 工作区 / 运行中的应用）。
        val capsuleHeight = capsuleHeightPx()
        val capsuleLp = { width: Int ->
            LinearLayout.LayoutParams(width, capsuleHeight).apply { gravity = Gravity.CENTER_VERTICAL }
        }
        val leftSurface = topBarRegion(leftSlotHost, config)
        systemRow.addView(
            leftSurface,
            capsuleLp(ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        // 左端胶囊之后放一个弹性空隙，把右侧整组胶囊推到最右。
        systemRow.addView(flexibleSpacer(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        val rightCluster = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            contentDescription = "系统栏右侧：通知与系统状态"
        }
        notificationAppsHost = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "通知中心"
            addView(topBarIconButton(R.drawable.ic_notifications_24, "通知中心", rightCapsuleOnColor) { anchor -> showNotificationCenter(anchor) })
        }
        rightCluster.addView(notificationAppsHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (!compactChrome) {
            if (config.finderShowCoreStatus) {
                coreView = topBarIconButton(R.drawable.ic_terminal_24, callbacks.coreStatusDescription(), controlsCapsuleOnColor) { callbacks.openCoreSetup() }.also(controls::addView)
            } else {
                coreView = null
            }
            wifiView = topBarIconButton(R.drawable.ic_wifi_24, "无线局域网", controlsCapsuleOnColor) { anchor -> showWifiPanel(anchor) }.also(controls::addView)
            bluetoothView = topBarIconButton(R.drawable.ic_bluetooth_24, "蓝牙", controlsCapsuleOnColor) { anchor -> showBluetoothPanel(anchor) }.also(controls::addView)
            soundView = topBarIconButton(R.drawable.ic_volume_up_24, "声音", controlsCapsuleOnColor) { anchor -> showSoundPanel(anchor) }.also(controls::addView)
            controls.addView(topBarIconButton(R.drawable.ic_speed_24, "系统性能", controlsCapsuleOnColor) { callbacks.openPerformance() })
        } else {
            coreView = null
            wifiView = null
            bluetoothView = null
            soundView = null
        }
        controls.addView(topBarIconButton(R.drawable.ic_tune_24, "控制中心", controlsCapsuleOnColor) { anchor -> showControlCenter(anchor) })
        val optionalControls = (0 until controls.childCount - 1).map { controls.getChildAt(it) }
        // 操作按钮单独成一枚胶囊，与右侧通知胶囊之间留出可见空隙。
        val controlsGap = fixedSpacer(TOP_BAR_CAPSULE_GAP_DP)
        systemRow.addView(controlsGap, LinearLayout.LayoutParams(dp(TOP_BAR_CAPSULE_GAP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        val controlsSurface = topBarRegion(controls, config)
        systemRow.addView(controlsSurface, capsuleLp(ViewGroup.LayoutParams.WRAP_CONTENT))

        // 右端最外侧：通知 / 托盘区。对照参考，它是与操作区分开的一枚独立胶囊。
        val notificationGap = fixedSpacer(TOP_BAR_CAPSULE_GAP_DP)
        systemRow.addView(notificationGap, LinearLayout.LayoutParams(dp(TOP_BAR_CAPSULE_GAP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        val notificationSurface = topBarRegion(rightCluster, config)
        systemRow.addView(notificationSurface, capsuleLp(ViewGroup.LayoutParams.WRAP_CONTENT))

        bar.addView(
            systemRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bar.minimumHeight, Gravity.TOP).apply {
                marginStart = dp(topBarEdgeInsetDp())
                marginEnd = dp(topBarEdgeInsetDp())
            },
        )

        // 中央文字尽量保持屏幕几何居中，并受左右胶囊和安全区的实际边界约束。
        val centerLp = FrameLayout.LayoutParams(
            dp(CENTER_TIME_WIDTH_DP),
            centerHeight,
            Gravity.TOP or Gravity.LEFT,
        ).apply {
            topMargin = (bar.minimumHeight - centerHeight).coerceAtLeast(0) / 2
        }
        bar.addView(centerPill, centerLp)
        var updating = false
        var masterMenu = false
        val updateBudget = {
            if (!updating && systemRow.width > 0) {
                updating = true
                val text = if (config.finderShowSeconds) "88:88:88" else "88:88"
                val clock = clockView!!
                val clockWidth = maxOf(dp(48), kotlin.math.ceil(clock.paint.measureText(text)).toInt() + clock.paddingLeft + clock.paddingRight + centerPill.paddingLeft + centerPill.paddingRight)
                val entryWidth = runningAppEntryWidthPx() + dp(TOP_BAR_BUTTON_SPACING_DP)
                val appCount = renderedRunningCount
                val launcherWidth = capsuleHeight + dp(TOP_BAR_BUTTON_SPACING_DP)
                val minimalLeft = launcherWidth + dp(topBarSurfacePaddingDp() * 2 + TOP_BAR_BUTTON_SPACING_DP)
                val fullGap = dp(TOP_BAR_CAPSULE_GAP_DP)
                val needsMaster = systemRow.width < minimalLeft + capsuleHeight + dp(topBarSurfacePaddingDp() * 2 + TOP_BAR_BUTTON_SPACING_DP) + clockWidth + fullGap * 4
                val gap = if (needsMaster) dp(2) else fullGap
                val baseControl = capsuleHeight + dp(topBarSurfacePaddingDp() * 2 + TOP_BAR_BUTTON_SPACING_DP) + gap * 2
                val notificationWidth = capsuleHeight + dp(topBarSurfacePaddingDp() * 2 + TOP_BAR_BUTTON_SPACING_DP)
                val twoRows = needsMaster && systemRow.width < minimalLeft + clockWidth + gap * 2
                val firstRowHeight = if (twoRows) maxOf(dp(TOP_BAR_MIN_HEIGHT_DP), capsuleHeight + dp(8)) else maxOf(dp(TOP_BAR_MIN_HEIGHT_DP), centerHeight + dp(8))
                val desiredHeight = if (twoRows) firstRowHeight + centerHeight + dp(4) else firstRowHeight
                if (bar.minimumHeight != desiredHeight) {
                    bar.minimumHeight = desiredHeight
                    callbacks.onTopBarHeightChanged(bar)
                }
                if (systemRow.layoutParams.height != firstRowHeight) {
                    systemRow.layoutParams = systemRow.layoutParams.apply { height = firstRowHeight }
                }
                controlsSurface.visibility = if (needsMaster) View.GONE else View.VISIBLE
                controlsGap.visibility = if (needsMaster) View.GONE else View.VISIBLE
                notificationGap.visibility = if (needsMaster) View.GONE else View.VISIBLE
                val showWorkbench = !needsMaster && systemRow.width >= minimalLeft + launcherWidth + baseControl + clockWidth + minimumRunningWidth(appCount, entryWidth) + gap * 2
                if (launcherWorkspace.childCount > 1) launcherWorkspace.getChildAt(1).visibility = if (showWorkbench) View.VISIBLE else View.GONE
                val baseLeft = minimalLeft + if (showWorkbench && launcherWorkspace.childCount > 1) launcherWidth else 0
                val separateNotification = !needsMaster && systemRow.width >= baseLeft + baseControl + notificationWidth + minimumRunningWidth(appCount, entryWidth) + clockWidth + gap * 2
                notificationSurface.visibility = if (separateNotification) View.VISIBLE else View.GONE
                val baseRight = if (needsMaster) 0 else baseControl + if (separateNotification) notificationWidth else 0
                val fullOptional = optionalControls.size * (capsuleHeight + dp(TOP_BAR_BUTTON_SPACING_DP))
                val minimumRunning = minimumRunningWidth(appCount, entryWidth)
                val showOptional = !needsMaster && systemRow.width >= baseLeft + baseRight + fullOptional + minimumRunning + clockWidth + gap * 2
                optionalControls.forEach { it.visibility = if (showOptional) View.VISIBLE else View.GONE }
                val notifications = notificationAppsHost!!
                val extraNotificationCount = (notifications.childCount - 1).coerceAtLeast(0)
                val available = (systemRow.width - baseLeft - baseRight - (if (showOptional) fullOptional else 0) - clockWidth - gap * 2).coerceAtLeast(0)
                val merged = needsMaster || (appCount > 0 && available < entryWidth)
                if (merged != runningAppsMerged || masterMenu != needsMaster) {
                    runningStructureGeneration++
                    runningAppsMerged = merged
                    masterMenu = needsMaster
                    launcherButton.contentDescription = if (masterMenu) "应用启动器与系统菜单" else if (merged) "应用启动器与运行应用" else "应用启动器"
                    launcherButton.setOnClickListener { anchor ->
                        if (runningAppsMerged) showLauncherAndRunningAppsMenu(anchor, masterMenu) else callbacks.showLauncher(false)
                    }
                    updateMergedLauncherFocus(lastTopBarFocusedIdentity)
                    runningAppsRegion?.visibility = if (appCount == 0 || merged) View.GONE else View.VISIBLE
                }
                val slots = available / entryWidth
                val nextLimit = if (appCount <= minOf(slots, MAX_TOP_BAR_RUNNING_APPS)) appCount
                    else (slots - 1).coerceIn(0, MAX_TOP_BAR_RUNNING_APPS)
                val runningSlots = appCount.coerceAtMost(nextLimit) + if (appCount > nextLimit) 1 else 0
                val showNotifications = available >= runningSlots * entryWidth + extraNotificationCount * (maxOf(dp(36), touchTargetPx()) + dp(1))
                for (index in 1 until notifications.childCount) {
                    notifications.getChildAt(index).visibility = if (showNotifications) View.VISIBLE else View.GONE
                }
                if (nextLimit != visibleRunningLimit) {
                    visibleRunningLimit = nextLimit
                    refreshRunningApps(force = true)
                }
                val rtl = systemRow.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val leftEdge = if (twoRows) systemRow.left else systemRow.left + (if (rtl && !needsMaster) controlsSurface.right else if (rtl) 0 else leftSurface.right) + gap
                val rightEdge = if (twoRows) systemRow.right else systemRow.left + (if (rtl) leftSurface.left else if (needsMaster) systemRow.width else controlsSurface.left) - gap
                val maxCenter = (rightEdge - leftEdge).coerceAtLeast(0)
                val lp = centerPill.layoutParams as FrameLayout.LayoutParams
                centerNaturalWidth = clockWidth
                centerAvailableWidth = maxCenter
                val wantedWidth = if (centerRegionWidthAnimator?.isRunning == true) lp.width else if (messageIslandView?.visibility == View.VISIBLE) minOf(dp(CENTER_ISLAND_WIDTH_DP), maxCenter) else clockWidth
                val width = minOf(wantedWidth, maxCenter)
                val idealLeft = (bar.width - width) / 2
                val clampedLeft = idealLeft.coerceIn(leftEdge, maxOf(leftEdge, rightEdge - width)) - bar.paddingLeft
                val top = if (twoRows) firstRowHeight else (firstRowHeight - centerHeight).coerceAtLeast(0) / 2
                if (lp.width != width || lp.leftMargin != clampedLeft || lp.topMargin != top) {
                    lp.width = width
                    lp.leftMargin = clampedLeft
                    lp.topMargin = top
                    centerPill.layoutParams = lp
                }
                updating = false
            }
        }
        val budgetListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateBudget() }
        bar.addOnLayoutChangeListener(budgetListener)
        systemRow.addOnLayoutChangeListener(budgetListener)
        leftSurface.addOnLayoutChangeListener(budgetListener)
        controlsSurface.addOnLayoutChangeListener(budgetListener)
        notificationSurface.addOnLayoutChangeListener(budgetListener)
        centerPill.addOnLayoutChangeListener(budgetListener)
        centerSlotHost = centerPill

        lastTopBarAppsSignature = ""
        lastTopBarFocusedIdentity = null
        refreshRunningApps(force = true)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        bar.alpha = 0f
        bar.translationY = -dp(4).toFloat()
        bar.post { if (!disposed) AppMotion.showTopBarChrome(bar) }
        return bar
    }

    /**
     * 生成一枚顶栏胶囊。高度由 [capsuleHeightPx] 决定（对照参考的细条比例），
     * 圆角取"全圆角 pill"＝高度的一半，配合参考里"大圆角"的观感。
     */
    private fun topBarRegion(
        content: View,
        config: DesktopCustomization,
    ): FrameLayout {
        val blurEnabled = config.finderSurfaceStyle == DesktopSurfaceStyle.Gaussian ||
            config.finderSurfaceStyle == DesktopSurfaceStyle.Acrylic
        val blurRadius = when (config.finderSurfaceStyle) {
            DesktopSurfaceStyle.Acrylic -> config.finderBlurRadiusDp * 1.25f
            else -> config.finderBlurRadiusDp.toFloat()
        }
        val heightPx = capsuleHeightPx()
        val heightDp = (heightPx / activity.resources.displayMetrics.density).toInt()
        // 参考条是全圆角 pill；这里取高度一半，夹住用户自定义圆角的合理区间。
        val shellRadiusDp = minOf(heightDp / 2, config.finderCornerRadiusDp.coerceIn(12, 24))
        val requestedAlpha = (255 * config.finderOpacityPercent / 100).coerceIn(235, 252)
        var materialColor = when (config.finderSurfaceStyle) {
            DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.94f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.96f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
            DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerHigh
        }

        val region: FrameLayout = if (blurEnabled) {
            try {
                BlurView(activity).apply {
                    setupWith(blurTarget)
                        .setOverlayColor(materialColor)
                        .setBlurEnabled(true)
                        .setBlurRadius(blurRadius)
                }
            } catch (error: RuntimeException) {
                android.util.Log.w("DesktopSystemUi", "BlurView unavailable; using Material top-bar fallback", error)
                materialColor = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, requestedAlpha)
                FrameLayout(activity)
            }
        } else {
            FrameLayout(activity)
        }

        return region.apply {
            clipToOutline = true
            clipChildren = false
            clipToPadding = false
            elevation = dp(Material3Tokens.ElevationLevel2Dp).toFloat()
            setPadding(
                dp(topBarSurfacePaddingDp()),
                0,
                dp(topBarSurfacePaddingDp()),
                0,
            )
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val requestedRadius = dp(shellRadiusDp).toFloat()
                    val maxRadius = (minOf(view.width, view.height).coerceAtLeast(1) * 0.5f)
                    outline.setRoundRect(0, 0, view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), minOf(requestedRadius, maxRadius))
                }
            }
            background = Material3Tokens.surface(
                materialColor,
                dp(shellRadiusDp),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, if (config.finderSurfaceStyle == DesktopSurfaceStyle.Solid) 112 else 72),
                1,
            )
            addView(
                content,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }
    private fun refreshRunningApps(force: Boolean = false) {
        val apps = callbacks.runningApps()
        val focusedIdentity = callbacks.focusedAppIdentity()
        val signature = apps.joinToString("|") { "${it.instanceKey}:${it.label}" }
        val appsChanged = force || signature != lastTopBarAppsSignature
        val focusChanged = force || focusedIdentity != lastTopBarFocusedIdentity
        if (!appsChanged && !focusChanged) return

        val host = runningAppsHost ?: return
        if (appsChanged) {
            renderedRunningCount = apps.size
            val structureGeneration = ++runningStructureGeneration
            lastTopBarAppsSignature = signature
            runningAppsRegion?.visibility = if (apps.isEmpty() || runningAppsMerged) View.GONE else View.VISIBLE
            val visibleCount = visibleRunningLimit
            val visibleApps = apps.take(visibleCount)
            val hiddenApps = apps.drop(visibleCount)
            val visibleIds = visibleApps.mapTo(HashSet()) { it.instanceKey }
            val animateCompact = compactRunningApps && !AppMotion.reducedMotion(activity) && host.isLaidOut
            val oldPositions = if (animateCompact) runningAppButtons.mapValues { (_, button) ->
                IntArray(2).also(button::getLocationOnScreen)[0]
            } else emptyMap()
            runningAppButtons.entries.filter { it.key !in visibleIds }.forEach { (_, button) ->
                host.removeView(button)
                if (animateCompact) {
                    host.overlay.add(button)
                    button.animate().alpha(0f).setDuration(MotionTokens.DmsShorterMs)
                        .withEndAction { host.overlay.remove(button) }.start()
                }
            }
            runningAppButtons.keys.retainAll(visibleIds)
            visibleApps.forEachIndexed { index, app ->
                val button = runningAppButtons[app.instanceKey] ?: topBarAppIconButton(app).also {
                    runningAppButtons[app.instanceKey] = it
                }
                button.contentDescription = topBarAppDescription(app, app.instanceKey == focusedIdentity)
                if (host.indexOfChild(button) != index) {
                    (button.parent as? ViewGroup)?.removeView(button)
                    host.addView(button, index, runningAppLayoutParams())
                }
            }
            updateRunningAppsOverflow(host, hiddenApps, visibleApps.size)
            if (animateCompact && oldPositions.keys != visibleIds) {
                host.doOnNextLayout {
                    if (disposed || structureGeneration != runningStructureGeneration || !host.isShown) return@doOnNextLayout
                    runningAppButtons.forEach { (id, button) ->
                        val oldX = oldPositions[id]
                        if (oldX == null) button.alpha = 0f else {
                            val x = IntArray(2).also(button::getLocationOnScreen)[0]
                            button.translationX += (oldX - x).toFloat()
                        }
                        button.animate().alpha(1f).translationX(0f).setDuration(MotionTokens.DmsShortMs)
                            .setInterpolator(MotionTokens.DmsEmphasizedDecel).start()
                    }
                }
            }
        }
        if (focusChanged) lastTopBarFocusedIdentity = focusedIdentity
        applyRunningAppsFocus(focusedIdentity, waitForLayout = appsChanged)
    }

    private fun runningAppLayoutParams() =
        LinearLayout.LayoutParams(runningAppEntryWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
        }

    private fun updateRunningAppsOverflow(
        host: LinearLayout,
        hiddenApps: List<DesktopApp>,
        visibleCount: Int,
    ) {
        val overflow = runningAppsOverflowButton ?: label("", 10.5f, true, leftCapsuleOnColor).apply {
            gravity = Gravity.CENTER
            background = Material3Tokens.ripple(
                ColorUtils.setAlphaComponent(leftCapsuleOnColor, 16),
                dp(12),
            )
            tag = "topbar-running-overflow"
            isFocusable = true
            AppMotion.installPressFeedback(this)
            expandTouchTargetToMinimum(TOP_BAR_BUTTON_HIT_DP)
        }.also { runningAppsOverflowButton = it }
        if (hiddenApps.isEmpty()) {
            overflow.visibility = View.GONE
            overflow.setOnClickListener(null)
            return
        }
        overflow.text = "+${hiddenApps.size}"
        val names = hiddenApps.joinToString("、") { it.label }
        overflow.contentDescription = "还有 ${hiddenApps.size} 个运行应用：$names。打开应用选择"
        overflow.visibility = View.VISIBLE
        overflow.setOnClickListener { showRunningAppsMenu(it, hiddenApps) }
        val targetIndex = visibleCount.coerceAtMost(host.childCount)
        if (host.indexOfChild(overflow) != targetIndex) {
            (overflow.parent as? ViewGroup)?.removeView(overflow)
            host.addView(
                overflow,
                targetIndex,
                LinearLayout.LayoutParams(
                    runningAppEntryWidthPx(),
                    maxOf(dp(if (compactRunningApps) 28 else 34), touchTargetPx()),
                ).apply {
                    marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
                },
            )
        }
    }

    private fun showRunningAppsMenu(anchor: View, hiddenApps: List<DesktopApp>) {
        runningAppsMenu?.dismiss()
        runningAppsMenu = PopupMenu(activity, anchor).apply {
            hiddenApps.forEachIndexed { index, app ->
                val item = menu.add(android.view.Menu.NONE, index, index, topBarAppMenuLabel(app))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    item.contentDescription = "切换到 ${app.label}"
                }
            }
            setOnMenuItemClickListener { item ->
                hiddenApps.getOrNull(item.itemId)?.let { app ->
                    callbacks.focusRunningApp(app.instanceKey, anchor)
                    refreshRunningApps()
                }
                true
            }
            setOnDismissListener { runningAppsMenu = null }
            show()
        }
    }

    private fun minimumRunningWidth(appCount: Int, entryWidth: Int): Int = if (appCount == 0) 0 else entryWidth

    private fun showLauncherAndRunningAppsMenu(anchor: View, includeSystem: Boolean) {
        runningAppsMenu?.dismiss()
        val apps = callbacks.runningApps()
        runningAppsMenu = PopupMenu(activity, anchor).apply {
            menu.add(android.view.Menu.NONE, 0, 0, "应用启动器")
            apps.forEachIndexed { index, app -> menu.add(android.view.Menu.NONE, index + 1, index + 1, topBarAppMenuLabel(app)) }
            if (includeSystem) {
                menu.add(android.view.Menu.NONE, apps.size + 1, apps.size + 1, "控制中心")
                menu.add(android.view.Menu.NONE, apps.size + 2, apps.size + 2, "通知中心")
            }
            setOnMenuItemClickListener { item ->
                if (item.itemId == 0) callbacks.showLauncher(false)
                else when (item.itemId) {
                    apps.size + 1 -> { if (includeSystem) showControlCenter(anchor) }
                    apps.size + 2 -> { if (includeSystem) showNotificationCenter(anchor) }
                    else -> apps.getOrNull(item.itemId - 1)?.let { callbacks.focusRunningApp(it.instanceKey, anchor) }
                }
                true
            }
            setOnDismissListener { runningAppsMenu = null }
            show()
        }
    }

    private fun topBarAppMenuLabel(app: DesktopApp): String {
        val currentUserId = android.os.Process.myUid() / 100_000
        return if (app.userId == currentUserId) app.label else "${app.label} · 用户 ${app.userId}"
    }

    private fun applyRunningAppsFocus(focusedIdentity: String?, waitForLayout: Boolean) {
        updateMergedLauncherFocus(focusedIdentity)
        val appsByIdentity = callbacks.runningApps().associateBy { it.instanceKey }
        runningAppButtons.forEach { (identity, button) ->
            val focused = identity == focusedIdentity
            button.isSelected = focused
            appsByIdentity[identity]?.let { button.contentDescription = topBarAppDescription(it, focused) }
        }
        val indicator = runningAppsFocusIndicator
        val host = runningAppsHost
        val rail = runningAppsRail
        if (indicator == null || host == null || rail == null) return
        runningAppsOverflowButton?.isSelected =
            focusedIdentity != null && focusedIdentity !in runningAppButtons
        runningAppsFocusLayoutListener?.let(rail::removeOnLayoutChangeListener)
        runningAppsFocusLayoutListener = null

        val positionIndicator = {
            rail.post {
                if (disposed) return@post
                val target = focusTarget(focusedIdentity)
                if (target == null) {
                    AppMotion.hideTopBarFocusIndicator(indicator)
                } else {
                    AppMotion.moveTopBarFocusIndicator(indicator, (host.left + target.left).toFloat())
                }
            }
        }
        if (waitForLayout && rail.isLayoutRequested) {
            val listener = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int,
                ) {
                    if (runningAppsFocusLayoutListener !== this) return
                    rail.removeOnLayoutChangeListener(this)
                    runningAppsFocusLayoutListener = null
                    positionIndicator()
                }
            }
            runningAppsFocusLayoutListener = listener
            rail.addOnLayoutChangeListener(listener)
        } else {
            positionIndicator()
        }
    }

    private fun updateMergedLauncherFocus(focusedIdentity: String?) {
        val launcher = mergedLauncherButton ?: return
        val selected = runningAppsMerged && focusedIdentity != null
        if (launcher.isSelected == selected) return
        launcher.isSelected = selected
        launcher.background = Material3Tokens.ripple(
            if (selected) ColorUtils.setAlphaComponent(leftCapsuleOnColor, 36) else Color.TRANSPARENT,
            capsuleHeightPx() / 2,
        )
    }

    private fun focusTarget(focusedIdentity: String?): View? {
        val host = runningAppsHost ?: return null
        val target = focusedIdentity?.let {
            runningAppButtons[it] ?: runningAppsOverflowButton?.takeIf { overflow ->
                overflow.visibility == View.VISIBLE
            }
        }
        return target?.takeIf { it.parent === host }
    }

    private fun topBarAppDescription(app: DesktopApp, focused: Boolean): String =
        if (focused) "${app.label}，当前焦点" else "切换到 ${app.label}"

        private fun refreshNotificationAppIcons(entries: List<DesktopNotificationRepository.Entry>) {
        val host = notificationAppsHost ?: return
        val latestByPackage = entries.distinctBy { it.packageName }.take(MAX_TOP_BAR_NOTIFICATION_APPS)
        val signature = latestByPackage.joinToString("|") { "${it.packageName}:${it.revision}" }
        if (signature == lastNotificationAppsSignature) return
        lastNotificationAppsSignature = signature
        while (host.childCount > 1) host.removeViewAt(host.childCount - 1)
        latestByPackage.forEach { entry ->
            host.addView(MaterialButton(activity).apply {
                text = ""
                icon = MonochromeIconTint.of(
                    "pkg:${entry.packageName}",
                    runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                        ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24),
                    rightCapsuleOnColor,
                    resources = activity.resources,
                )
                iconTint = null
                iconSize = dp(21)
                iconPadding = 0
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                minimumHeight = 0
                cornerRadius = dp(18)
                backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(rightCapsuleOnColor, 16))
                contentDescription = "${entry.appLabel} 有通知"
                AppMotion.installPressFeedback(this)
                setOnClickListener {
                    val opened = entry.contentIntent?.let { pending -> runCatching { pending.send() }.isSuccess } == true
                    if (!opened) showNotificationCenter(this)
                }
            }, LinearLayout.LayoutParams(maxOf(dp(36), touchTargetPx()), maxOf(dp(36), touchTargetPx())).apply { marginStart = dp(1) })
        }
    }

    private fun memoryPercent(): Int {
        val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        if (info.totalMem <= 0L) return 0
        return (((info.totalMem - info.availMem).coerceAtLeast(0L) * 100L) / info.totalMem).toInt().coerceIn(0, 100)
    }

    private fun cpuPercent(): Int {
        val line = runCatching { File("/proc/stat").useLines { lines -> lines.firstOrNull() } }.getOrNull() ?: return 0
        val values = line.trim().split(Regex("\\s+")).drop(1).mapNotNull(String::toLongOrNull)
        if (values.size < 4) return 0
        val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
        val total = values.sum()
        val deltaTotal = total - lastCpuTotal
        val deltaIdle = idle - lastCpuIdle
        lastCpuTotal = total
        lastCpuIdle = idle
        if (deltaTotal <= 0L) return 0
        return (((deltaTotal - deltaIdle).coerceAtLeast(0L) * 100L) / deltaTotal).toInt().coerceIn(0, 100)
    }

    private fun topBarAppIconButton(app: DesktopApp): MaterialButton = MaterialButton(activity).apply {
        text = ""
        // 应用图标保留自己的色彩；统一的 Material 表面只提供底衬与 focus 指示层。
        icon = callbacks.resolveAppIcon(app, leftCapsuleOnColor)
        iconTint = null
        iconSize = dp(22)
        iconPadding = 0
        insetTop = 0
        insetBottom = 0
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        minWidth = 0
        minimumWidth = 0
        minimumHeight = 0
        cornerRadius = dp(12)
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(leftCapsuleOnColor, 24))
        contentDescription = "切换到 ${app.label}"
        tag = "topbar-running-${app.instanceKey}"
        AppMotion.installPressFeedback(this)
        setOnClickListener {
            callbacks.focusRunningApp(app.instanceKey, this)
            refreshRunningApps()
        }

    }


    /**
     * 三段统一使用 SurfaceContainerHigh 后，所有图标都使用配对的 OnSurface，
     * 通过间距、圆角和 focus 指示层区分层级。
     */
    private val leftCapsuleOnColor: Int get() = Material3Tokens.OnSurface
    private val controlsCapsuleOnColor: Int get() = Material3Tokens.OnSurface
    private val rightCapsuleOnColor: Int get() = Material3Tokens.OnSurface

    /**
     * 启动台火箭图标自带浅灰圆形底色，单色 tint 会把底色和火箭压成一整块，
     * 因此这些入口对它跳过 tint（返回 null 即不染色），其余图标保持原样。
     */
    private fun entryIconTint(iconRes: Int, tint: Int): ColorStateList? =
        if (iconRes == R.drawable.ic_launchpad_rocket_24) null else ColorStateList.valueOf(tint)

    /**
     * 顶栏图标按钮。
     *
     * 保留现有 FrameLayout + ImageView 包装，让 Material 图标在细条胶囊中稳定居中；
     * 外观改为透明底衬和统一 ripple，不再叠出多个装饰圆。
     *
     * 底为**正圆**：按钮宽度＝胶囊高度（[TOP_BAR_BUTTON_WIDTH_RATIO] = 1.0），
     * 圆角取高度的一半（半径＝高度/2），任意胶囊高度下都恰好是内切圆而非圆角矩形。
     * 点击区用 [expandTouchTargetToMinimum] 扩到 48dp，满足 Material 3 最小触达尺寸。
     *
     * [contentColor] 是当前统一表面上的 OnSurface 内容色。
     */
    private fun topBarIconButton(
        iconRes: Int,
        description: String,
        contentColor: Int = Material3Tokens.OnSurface,
        onClick: (View) -> Unit,
    ): FrameLayout {
        val heightPx = capsuleHeightPx()
        val iconPx = (heightPx * 0.60f).toInt()
        val surfaceRadius = heightPx / 2
        val button = FrameLayout(activity).apply {
            background = Material3Tokens.ripple(Color.TRANSPARENT, surfaceRadius)
            clipChildren = false
            clipToPadding = false
            contentDescription = description
            isClickable = true
            isFocusable = true
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams((heightPx * TOP_BAR_BUTTON_WIDTH_RATIO).toInt(), heightPx).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
            }
            addView(
                ImageView(activity).apply {
                    setImageResource(iconRes)
                    entryIconTint(iconRes, contentColor)?.let { imageTintList = it }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER),
            )
            expandTouchTargetToMinimum(TOP_BAR_BUTTON_HIT_DP)
            if (DEBUG_TOPBAR_GEOMETRY) {
                addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                    android.util.Log.i(
                        "AdTopBarGeom",
                        "iconBtn desc=$description l=$l t=$t r=$r b=$b w=${r - l} h=${b - t} iconPx=$iconPx capsuleH=$heightPx",
                    )
                }
            }
        }
        return button
    }

    /**
     * 图标＋数值的状态按钮（例如参考里的 `☀ 28°`）：图标与文字同一行、整体居中，
     * 背景与图标按钮保持一致，取高度一半做全圆角药丸。
     */
    private fun topBarStatusButton(
        iconRes: Int,
        value: String,
        description: String,
        contentColor: Int = Material3Tokens.OnSurface,
        onClick: (View) -> Unit,
    ): FrameLayout {
        val heightPx = capsuleHeightPx()
        val iconPx = (heightPx * 0.52f).toInt()
        val surfaceRadius = heightPx / 2
        return FrameLayout(activity).apply {
            background = Material3Tokens.ripple(Color.TRANSPARENT, surfaceRadius)
            clipChildren = false
            clipToPadding = false
            contentDescription = description
            isClickable = true
            isFocusable = true
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, heightPx).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
            }
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(8), 0, dp(8), 0)
                addView(
                    ImageView(activity).apply {
                        setImageResource(iconRes)
                        imageTintList = entryIconTint(iconRes, contentColor)
                            ?: ColorStateList.valueOf(contentColor)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    LinearLayout.LayoutParams(iconPx, iconPx).apply { gravity = Gravity.CENTER_VERTICAL },
                )
                addView(
                    label(value, 10.5f, true, contentColor).apply { setPadding(dp(4), 0, 0, 0) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.CENTER_VERTICAL
                    },
                )
            }
            addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            expandTouchTargetToMinimum(TOP_BAR_BUTTON_HIT_DP)
        }
    }

        private fun compactHealthLabel(initial: String): TextView = label(initial, 10f, true, Material3Tokens.OnSurface).apply {
        gravity = Gravity.CENTER
        minWidth = dp(56)
        setPadding(dp(8), 0, dp(8), 0)
        background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 18), dp(TOP_BAR_BUTTON_CORNER_DP))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = dp(2) }
    }

    /**
     * 把视图的实际触达范围向外扩到至少 [minimumDp]（两个方向）。
     *
     * 顶栏胶囊对照参考做成细条后，单个按钮的可视高度只有 ~24–34dp，低于 Material 3
     * 建议的 48dp。这里保持视觉不变，只在测量后把命中矩形撑开，避免"看得见点不准"。
     */
    private fun View.expandTouchTargetToMinimum(minimumDp: Int) {
        val minimumPx = dp(minimumDp)
        addOnLayoutChangeListener { view, _, top, _, bottom, _, _, _, _ ->
            val height = bottom - top
            val width = view.width
            if (height <= 0 || width <= 0) return@addOnLayoutChangeListener
            val verticalSlack = ((minimumPx - height) / 2).coerceAtLeast(0)
            val horizontalSlack = ((minimumPx - width) / 2).coerceAtLeast(0)
            // 通过父级设置 TouchDelegate，把上下左右的缺口补进命中区。
            val parentView = view.parent as? View ?: return@addOnLayoutChangeListener
            val bounds = android.graphics.Rect(
                view.left - horizontalSlack,
                view.top - verticalSlack,
                view.right + horizontalSlack,
                view.bottom + verticalSlack,
            )
            parentView.touchDelegate = android.view.TouchDelegate(bounds, view)
        }
    }

    private fun buildIslandView(): LinearLayout {

        val mediaControls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        islandMediaControls = mediaControls
        mediaControls.addView(islandIconButton(R.drawable.ic_skip_previous_24, "上一曲") {
            mediaIslandController?.transportControls?.skipToPrevious()
        })
        islandMediaPlayButton = islandIconButton(R.drawable.ic_play_arrow_24, "播放或暂停") {
            mediaIslandController?.let(::toggleMediaPlayback)
        }.also(mediaControls::addView)
        mediaControls.addView(islandIconButton(R.drawable.ic_skip_next_24, "下一曲") {
            mediaIslandController?.transportControls?.skipToNext()
        })

        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
                        minimumHeight = dp(44)
            setPadding(dp(10), dp(4), dp(8), dp(4))
            background = Material3Tokens.ripple(
                Material3Tokens.SurfaceContainerHigh,
                dp(22),
            )
            elevation = dp(Material3Tokens.ElevationLevel3Dp).toFloat()
            islandLeadingIcon = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { addView(it, LinearLayout.LayoutParams(dp(24), dp(24))) }
            islandTextView = label("", 12f, true, Material3Tokens.OnSurface).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }.also {
                addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                    marginEnd = dp(4)
                })
            }
            addView(mediaControls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
            setOnClickListener {
                val entry = messageIslandEntry
                if (entry != null) {
                    val opened = entry.contentIntent?.let { pending -> runCatching { pending.send() }.isSuccess } == true
                    if (!opened) showNotificationCenter(this)
                    hideMessageIsland()
                } else {
                    mediaIslandController?.let(::toggleMediaPlayback)
                }
            }
            setOnLongClickListener {
                val controller = mediaIslandController
                if (messageIslandEntry == null && controller != null) showMediaIslandPanel(this, controller)
                else showNotificationCenter(this)
                true
            }
        }
    }

    private fun islandIconButton(iconRes: Int, description: String, onClick: () -> Unit): MaterialButton = MaterialButton(activity).apply {
        text = ""
        icon = ContextCompat.getDrawable(activity, iconRes)
        iconTint = ColorStateList.valueOf(Material3Tokens.OnSurface)
        iconSize = dp(18)
        iconPadding = 0
        insetTop = 0
        insetBottom = 0
        minWidth = 0
        minimumWidth = 0
        minimumHeight = 0
        cornerRadius = dp(10)
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        contentDescription = description
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
    }

    private fun updateIslandLeadingIcon(drawable: Drawable?) {
        islandLeadingIcon?.setImageDrawable(drawable)
    }

    internal fun updateDesktopPointer(x: Float, y: Float) {
        desktopPointerX = x
        desktopPointerY = y
    }

        fun installDesktopContextMenu(target: View) {
        target.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_MOVE,
                MotionEvent.ACTION_UP,
                -> {
                    desktopPointerX = event.x
                    desktopPointerY = event.y
                }
            }
            false
        }
        target.setOnGenericMotionListener { _, event ->

            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_MOVE,
                MotionEvent.ACTION_BUTTON_PRESS,
                -> {
                    desktopPointerX = event.x
                    desktopPointerY = event.y
                }
            }
            false
        }
                target.setOnLongClickListener {
            val x = desktopPointerX.takeIf { it.isFinite() } ?: target.width * 0.5f
            val y = desktopPointerY.takeIf { it.isFinite() } ?: target.height * 0.5f
            showDesktopMenu(target, x, y)
            true
        }

        target.setOnContextClickListener {
            val x = desktopPointerX.takeIf { it.isFinite() } ?: target.width * 0.5f
            val y = desktopPointerY.takeIf { it.isFinite() } ?: target.height * 0.5f
            showDesktopMenu(target, x, y)
            true
        }
    }


    private fun refreshTopBarState() {
        // 电量 / CPU / 内存读数已按用户要求从顶栏移除，这里不再刷新对应视图。

        val wifiEnabled = wifiManager.isWifiEnabled
        wifiView?.apply {
            alpha = if (wifiEnabled) 1f else 0.46f
            contentDescription = if (wifiEnabled) "无线局域网，已开启" else "无线局域网，已关闭"
        }
        val btEnabled = bluetoothEnabled()
        bluetoothView?.apply {
            alpha = if (btEnabled) 1f else 0.46f
            contentDescription = if (btEnabled) "蓝牙，已开启" else "蓝牙，已关闭"
        }
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        soundView?.apply {
            (this as? FrameLayout)?.getChildAt(0)?.let { iconHost ->
                (iconHost as? ImageView)?.setImageResource(
                    if (current > 0) R.drawable.ic_volume_up_24 else R.drawable.ic_volume_off_24,
                )
            }
            contentDescription = if (current > 0) "声音，媒体音量已开启" else "声音，静音"
        }
        coreView?.apply {
            contentDescription = callbacks.coreStatusDescription()
            alpha = if (callbacks.coreStatusLabel().contains("✓")) 1f else 0.64f
        }
        clockView?.text = buildClockText()
        refreshRunningApps()

        val notifications = DesktopNotificationRepository.snapshot()
        refreshNotificationAppIcons(notifications)
        val islandPolicy = callbacks.customization()
        val latest = notifications.firstOrNull { entry ->
            !islandPolicy.finderIslandAllowlistEnabled || entry.packageName in islandPolicy.finderIslandAllowedPackages
        }
        if (
            latest != null &&

            System.currentTimeMillis() - latest.updatedAtMs in 0L..15_000L &&
            latest.revision > lastIslandNotificationRevision
        ) {
            lastIslandNotificationRevision = latest.revision
            showMessageIsland(latest)
        } else if (messageIslandEntry == null && islandHideRunnable == null) {
            refreshMediaIsland()
        }
    }

    private fun collapsedCenterWidthDp(): Int {
        val config = activity.resources.configuration
        return when {
            config.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT -> 112
            config.screenWidthDp < 900 -> 136
            else -> CENTER_TIME_WIDTH_DP
        }
    }

    private fun animateCenterRegionWidth(expanded: Boolean) {
        val region = centerRegion ?: return
        val collapsedWidth = centerNaturalWidth.takeIf { it > 0 } ?: dp(collapsedCenterWidthDp())
        val current = region.layoutParams?.width?.takeIf { it > 0 } ?: collapsedWidth
        val widthBudget = centerAvailableWidth.takeIf { it > 0 } ?: collapsedWidth
        val target = if (expanded) minOf(dp(CENTER_ISLAND_WIDTH_DP), widthBudget) else minOf(collapsedWidth, widthBudget)
        if (current == target) return
        centerRegionWidthAnimator?.cancel()
        if (AppMotion.reducedMotion(activity)) {
            region.layoutParams = region.layoutParams.apply { width = target }
            return
        }
        centerRegionWidthAnimator = ValueAnimator.ofInt(current, target).apply {
            duration = MotionTokens.DmsMediumMs
            interpolator = MotionTokens.DmsEmphasizedDecel
            addUpdateListener { animator ->
                val nextWidth = animator.animatedValue as Int
                if (region.layoutParams.width != nextWidth) {
                    region.layoutParams = region.layoutParams.apply { width = nextWidth }
                }
            }
            start()
        }
    }

    private fun showMessageIsland(entry: DesktopNotificationRepository.Entry) {

        val island = messageIslandView ?: return
        messageIslandEntry = entry
        mediaIslandController = null
        islandHideRunnable?.let(handler::removeCallbacks)
        val detail = entry.text.trim().takeIf { it.isNotBlank() }
        islandTextView?.text = buildString {
            append(entry.appLabel)
            append(" · ")
            append(entry.title)
            if (detail != null && detail != entry.title) {
                append("  ·  ")
                append(detail)
            }
        }
        updateIslandLeadingIcon(
            MonochromeIconTint.of(
                "pkg:${entry.packageName}",
                runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                    ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24),
                Material3Tokens.OnSurface,
                resources = activity.resources,
            ),
        )
        islandMediaControls?.visibility = View.GONE
                island.contentDescription = "${entry.appLabel} 通知：${entry.title}。点击打开，长按查看通知中心"
        animateCenterRegionWidth(expanded = true)
        AppMotion.showTopBarIsland(clockView, island)

        val hide = Runnable { hideMessageIsland() }
        islandHideRunnable = hide
        handler.postDelayed(hide, 5_500L)
    }

    private fun refreshMediaIsland() {
        if (messageIslandEntry != null || islandHideRunnable != null) return
        val controller = activeMediaController()
        if (controller == null) {
            mediaIslandController = null
            hideMediaIsland()
            return
        }
        mediaIslandController = controller
        val metadata = controller.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?.takeIf(String::isNotBlank)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf(String::isNotBlank)
            ?: controller.packageName
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf(String::isNotBlank)
        val playing = isPlaying(controller.playbackState)
        val island = messageIslandView ?: return
        islandTextView?.text = buildString {
            append(title)
            if (artist != null) {
                append("  ·  ")
                append(artist)
            }
        }
        updateIslandLeadingIcon(
            MonochromeIconTint.of(
                "pkg:${controller.packageName}",
                runCatching { activity.packageManager.getApplicationIcon(controller.packageName) }.getOrNull()
                    ?: ContextCompat.getDrawable(activity, R.drawable.ic_music_note_24),
                Material3Tokens.OnSurface,
                resources = activity.resources,
            ),
        )
        islandMediaControls?.visibility = View.VISIBLE
        islandMediaPlayButton?.apply {
            icon = ContextCompat.getDrawable(activity, if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24)
            contentDescription = if (playing) "暂停" else "播放"
        }
                island.contentDescription = "媒体控制：$title。点击播放或暂停，长按打开完整媒体控制"
        if (island.visibility != View.VISIBLE) {
            animateCenterRegionWidth(expanded = true)
            AppMotion.showTopBarIsland(clockView, island)
        }

    }


    private fun activeMediaController(): MediaController? {
        if (activity.packageName !in NotificationManagerCompat.getEnabledListenerPackages(activity)) return null
        val controllers = runCatching { mediaSessionManager.getActiveSessions(notificationListenerComponent) }
            .getOrDefault(emptyList())
        return controllers.firstOrNull { isPlaying(it.playbackState) }
            ?: controllers.firstOrNull { controller ->
                val state = controller.playbackState?.state ?: PlaybackState.STATE_NONE
                controller.metadata != null && state != PlaybackState.STATE_NONE && state != PlaybackState.STATE_STOPPED
            }
    }

    private fun isPlaying(state: PlaybackState?): Boolean = when (state?.state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING -> true
        else -> false
    }

    private fun toggleMediaPlayback(controller: MediaController) {
        val controls = controller.transportControls
        if (isPlaying(controller.playbackState)) controls.pause() else controls.play()
        handler.postDelayed({ if (!disposed) refreshMediaIsland() }, 120L)
    }

    private fun showMediaIslandPanel(anchor: View, controller: MediaController) {
        val metadata = controller.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?.takeIf(String::isNotBlank)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf(String::isNotBlank)
            ?: controller.packageName
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf(String::isNotBlank) ?: ""
        showCompactPanel(anchor, "媒体") { body ->
            body.addView(infoRow("正在播放", title))
            if (artist.isNotBlank()) body.addView(infoRow("艺术家", artist))
            body.addView(infoRow("来源", controller.packageName))
            body.addView(divider())
            val controls = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            controls.addView(actionButton("上一曲") { controller.transportControls.skipToPrevious() })
            controls.addView(actionButton(if (isPlaying(controller.playbackState)) "暂停" else "播放") {
                toggleMediaPlayback(controller)
            })
            controls.addView(actionButton("下一曲") { controller.transportControls.skipToNext() })
            body.addView(controls)
            controller.sessionActivity?.let { pending ->
                body.addView(actionButton("打开播放器") { runCatching { pending.send() } })
            }
        }
    }

        private fun hideMediaIsland() {
        if (messageIslandEntry != null) return
        val island = messageIslandView
        if (island == null || island.visibility != View.VISIBLE) {
            AppMotion.restoreTopBarClock(clockView)
            return
        }
                AppMotion.hideTopBarIsland(clockView, island) {
            if (messageIslandEntry == null && mediaIslandController == null) {
                islandMediaControls?.visibility = View.GONE
                animateCenterRegionWidth(expanded = false)
            }
        }

    }

    private fun hideMessageIsland() {
        islandHideRunnable?.let(handler::removeCallbacks)
        islandHideRunnable = null
        messageIslandEntry = null
        val island = messageIslandView
        if (island == null || island.visibility != View.VISIBLE) {
            refreshMediaIsland()
            if (mediaIslandController == null) AppMotion.restoreTopBarClock(clockView)
            return
        }
        AppMotion.hideTopBarIsland(clockView, island) {
            refreshMediaIsland()
                        if (mediaIslandController == null) {
                islandMediaControls?.visibility = View.GONE
                animateCenterRegionWidth(expanded = false)
                AppMotion.restoreTopBarClock(clockView)
            }

        }
    }


    private fun showWifiPanel(anchor: View? = null) {
        val enabled = wifiManager.isWifiEnabled
        showCompactPanel(anchor, "无线局域网") { body ->
            body.addView(toggleStatusRow("已开启", enabled) { openInternetSettings() })
            body.addView(divider())
            body.addView(infoRow("当前网络", if (enabled) "无线局域网已开启" else "未连接"))
            body.addView(actionButton("网络设置…") { openInternetSettings() })
        }
    }

    private fun showBluetoothPanel(anchor: View? = null) {
        ensureBluetoothPermission()
        showCompactPanel(anchor, "蓝牙") { body ->
            body.addView(toggleStatusRow("已开启", bluetoothEnabled()) { openBluetoothSettings() })
            body.addView(divider())
            body.addView(infoRow("设备", "${bondedBluetoothDeviceCount()} 个已配对设备"))
            body.addView(actionButton("蓝牙设置…") { openBluetoothSettings() })
        }
    }

        private fun showSoundPanel(anchor: View? = null) {
        showCompactPanel(anchor, "声音") { body ->
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val value = label("媒体音量 ${current * 100 / max}%", 12f, false, Material3Tokens.OnSurfaceVariant)
            body.addView(value)
            body.addView(Slider(activity).apply {
                valueFrom = 0f
                valueTo = max.toFloat()
                stepSize = 1f
                this.value = current.toFloat()
                addOnChangeListener { _, next, fromUser ->
                    if (fromUser) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next.toInt(), 0)
                        value.text = "媒体音量 ${next.toInt() * 100 / max}%"
                        refreshTopBarState()
                    }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        }
    }

        private fun showBatteryPanel(anchor: View? = null) {
        showCompactPanel(anchor, "电池") { body ->
            val percent = batteryPercent()
            body.addView(label(if (percent >= 0) "$percent%" else "--", 30f, true, Material3Tokens.OnSurface))
            body.addView(infoRow("状态", batteryStatusText()))
            body.addView(infoRow("配件电量", "由 Android 输入设备与蓝牙系统报告"))
        }
    }

            private fun showDateTimePanel(anchor: View? = null) {
        showCompactPanel(anchor, "日期与时间", widthDp = 264) { body ->
            val now = Calendar.getInstance()
            body.addView(label(SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()), 34f, true, Material3Tokens.OnSurface))
            if (callbacks.customization().finderShowDate) {
                body.addView(label(SimpleDateFormat("yyyy年M月d日 EEEE", Locale.getDefault()).format(Date()), 13f, false, Material3Tokens.OnSurfaceVariant))
            }
            if (callbacks.customization().finderShowLunar) {

                body.addView(label(lunarDateText(now.timeInMillis), 12f, false, Material3Tokens.Primary))
            }
            body.addView(divider())
            val week = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            repeat(7) { index ->
                val day = Calendar.getInstance().apply {
                    firstDayOfWeek = Calendar.SUNDAY
                    set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
                    add(Calendar.DAY_OF_MONTH, index)
                }
                val selected = day.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) && day.get(Calendar.YEAR) == now.get(Calendar.YEAR)
                val cell = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    if (selected) background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(14))
                    addView(label(SimpleDateFormat("E", Locale.getDefault()).format(day.time), 10f, false, Material3Tokens.OnSurfaceVariant))
                    addView(label(day.get(Calendar.DAY_OF_MONTH).toString(), 13f, selected, Material3Tokens.OnSurface))
                }
                week.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            body.addView(week, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
    private fun showNotificationCenter(anchor: View? = null) {
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(activity).contains(activity.packageName)
        val entries = if (listenerEnabled) DesktopNotificationRepository.snapshot() else emptyList()
        showLargePanel(anchor, "通知中心", 520) { body ->
            if (!listenerEnabled) {
                body.gravity = Gravity.CENTER_HORIZONTAL
                body.addView(label("暂无通知", 20f, true, Material3Tokens.OnSurface))
                body.addView(label("开启通知使用权后，Androiddesktop 会在这里显示当前系统通知。", 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
                body.addView(actionButton("前往设置") {
                    activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                })
            } else if (entries.isEmpty()) {
                body.gravity = Gravity.CENTER_HORIZONTAL
                body.addView(label("暂无通知", 20f, true, Material3Tokens.OnSurface))
                body.addView(label("当前没有可显示的系统通知。", 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
            } else {
                                entries.take(12).forEach { entry ->
                    val card = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        setPadding(dp(12), dp(11), dp(14), dp(11))
                        background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(16))
                        addView(MaterialCardView(activity).apply {
                            radius = dp(22).toFloat()
                            cardElevation = 0f
                            setCardBackgroundColor(Material3Tokens.SurfaceContainerHigh)
                            addView(ImageView(activity).apply {
                                setImageDrawable(
                                    MonochromeIconTint.of(
                                        "pkg:${entry.packageName}",
                                        runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                                            ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24),
                                        Material3Tokens.OnSurface,
                                        resources = activity.resources,
                                    ),
                                )
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                setPadding(dp(8), dp(8), dp(8), dp(8))
                            }, FrameLayout.LayoutParams(dp(44), dp(44)))
                        }, LinearLayout.LayoutParams(dp(44), dp(44)))
                        addView(LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(label(entry.appLabel, 10.5f, true, Material3Tokens.Primary))
                            addView(label(entry.title, 13f, true, Material3Tokens.OnSurface), marginTop(3))
                            if (entry.text.isNotBlank()) addView(label(entry.text, 11.5f, false, Material3Tokens.OnSurfaceVariant), marginTop(3))
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                        if (entry.contentIntent != null) {
                            isClickable = true
                            isFocusable = true
                            background = Material3Tokens.ripple(Material3Tokens.SurfaceContainer, dp(16))
                            setOnClickListener {
                                runCatching { entry.contentIntent.send() }
                                    .onFailure { DesktopFeedback.show(activity.window.decorView, "通知已失效") }
                            }
                        }
                    }

                    body.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(7)
                    })
                }
            }
        }
    }

                private fun handoffFromActivePanel(action: () -> Unit) {
        val popup = activePanelPopup
        val container = activePanelContainer
        if (popup == null) {
            action()
            return
        }
        if (container == null || !container.isShown) {
            popup.dismiss()
            action()
            return
        }
        AppMotion.hidePopover(container) {
            popup.dismiss()
            action()
        }
    }

    private fun showControlCenter(anchor: View? = null) {
        showLargePanel(anchor, "控制中心", 420) { body ->
            body.addView(infoRow(SimpleDateFormat("M月d日 EEEE", Locale.getDefault()).format(Date()), "电量 ${batteryPercent().coerceAtLeast(0)}%"))
            val toggles = GridLayout(activity).apply { columnCount = 2 }
                                    toggles.addView(controlTile(if (wifiManager.isWifiEnabled) "无线局域网 · 开" else "无线局域网 · 关", R.drawable.ic_wifi_24) { showWifiPanel() })
            toggles.addView(controlTile(if (bluetoothEnabled()) "蓝牙 · 开" else "蓝牙 · 关", R.drawable.ic_bluetooth_24) { showBluetoothPanel() })
            toggles.addView(controlTile("领航工作台", R.drawable.ic_workspace_24) { handoffFromActivePanel { callbacks.openWorkbench() } })
            toggles.addView(controlTile("通知中心", R.drawable.ic_notifications_24) { showNotificationCenter() })

            body.addView(toggles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            body.addView(label("亮度", 11f, true, Material3Tokens.OnSurfaceVariant), marginTop(12))
            body.addView(brightnessSlider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            body.addView(label("音量", 11f, true, Material3Tokens.OnSurfaceVariant), marginTop(4))
            body.addView(volumeSlider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            if (!Settings.System.canWrite(activity)) {
                body.addView(actionButton("允许修改系统设置以控制真实亮度") { handoffFromActivePanel { requestWriteSettings() } }.apply {
                    setSingleLine(false)
                    maxLines = Int.MAX_VALUE
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8)
                    }
                })
            }

            val tiles = GridLayout(activity).apply { columnCount = 2 }
            listOf(
                Triple("浅色/深色", R.drawable.ic_dark_mode_24, { handoffFromActivePanel { callbacks.toggleTheme() } }),
                Triple("通知", R.drawable.ic_notifications_24, { showNotificationCenter() }),
                Triple("启动台", R.drawable.ic_launchpad_rocket_24, { handoffFromActivePanel { callbacks.showLauncher(false) } }),
                Triple("显示桌面", R.drawable.ic_desktop_24, { handoffFromActivePanel { callbacks.showDesktop() } }),
                Triple("搜索", R.drawable.ic_search_24, { handoffFromActivePanel { callbacks.showLauncher(true) } }),
                Triple("网络", R.drawable.ic_language_24, { handoffFromActivePanel { openInternetSettings() } }),
                Triple("设置", R.drawable.ic_settings_24, { handoffFromActivePanel { callbacks.openSettings() } }),
                Triple("工具", R.drawable.ic_terminal_24, { handoffFromActivePanel { callbacks.openTools() } }),
                Triple("系统性能", R.drawable.ic_speed_24, { handoffFromActivePanel { callbacks.openPerformance() } }),
                Triple("核心状态", R.drawable.ic_terminal_24, { handoffFromActivePanel { callbacks.openCoreSetup() } }),
            ).forEach { (name, iconRes, action) -> tiles.addView(controlTile(name, iconRes, action)) }
            body.addView(tiles, marginTop(10))
        }
    }

    private fun brightnessSlider(): Slider {
        val current = runCatching { Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128)
        return Slider(activity).apply {
            valueFrom = 1f
            valueTo = 255f
            value = current.coerceIn(1, 255).toFloat()
            addOnChangeListener { _, next, fromUser ->
                if (!fromUser) return@addOnChangeListener
                activity.window.attributes = activity.window.attributes.apply { screenBrightness = next / 255f }
                if (Settings.System.canWrite(activity)) {
                    Settings.System.putInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, next.toInt())
                }
            }
        }
    }

    private fun volumeSlider(): Slider {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return Slider(activity).apply {
            valueFrom = 0f
            valueTo = max.toFloat()
            stepSize = 1f
            value = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
            addOnChangeListener { _, next, fromUser ->
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next.toInt(), 0)
                    refreshTopBarState()
                }
            }
        }
    }

        private fun showDesktopMenu(target: View, x: Float, y: Float) {
        val host = target as? FrameLayout
        val menuAnchor = if (host != null) {
            View(activity).also { point ->
                val pointSize = dp(1).coerceAtLeast(1)
                host.addView(
                    point,
                    FrameLayout.LayoutParams(pointSize, pointSize).apply {
                        leftMargin = x.toInt().coerceIn(0, (host.width - pointSize).coerceAtLeast(0))
                        topMargin = y.toInt().coerceIn(0, (host.height - pointSize).coerceAtLeast(0))
                    },
                )
            }
        } else {
            target
        }
        val popup = Material3ActionMenu.show(
            anchor = menuAnchor,
            gravity = Gravity.START,
                        items = listOf(
                Material3ActionMenu.Item(1, "添加桌面组件", groupId = 1) { showWidgetPalette(menuAnchor) },
                Material3ActionMenu.Item(2, activity.getString(R.string.desktop_new_folder), groupId = 1) { callbacks.createDesktopFolder() },
                Material3ActionMenu.Item(3, activity.getString(R.string.desktop_add_app), groupId = 1) { callbacks.addAppToDesktop() },
                Material3ActionMenu.Item(4, activity.getString(R.string.desktop_arrange_items), groupId = 1) { callbacks.arrangeDesktopItems() },
                Material3ActionMenu.Item(5, activity.getString(R.string.desktop_refresh), groupId = 2) { callbacks.refreshDesktop() },
                Material3ActionMenu.Item(6, "更改壁纸…", groupId = 2) { callbacks.pickWallpaper() },
                Material3ActionMenu.Item(7, "显示启动台    ${callbacks.shortcutLabel(DesktopShortcutAction.ToggleLauncher)}", groupId = 3) { callbacks.showLauncher(false) },
                Material3ActionMenu.Item(8, "全局搜索    ${callbacks.shortcutLabel(DesktopShortcutAction.Search)}", groupId = 3) { callbacks.showLauncher(true) },
                Material3ActionMenu.Item(9, "领航工作台", groupId = 4) { callbacks.openWorkbench() },
                Material3ActionMenu.Item(11, "外接显示器…", groupId = 4) { callbacks.showDisplayOutput() },
                Material3ActionMenu.Item(10, "系统设置…", groupId = 5) { callbacks.openSettings() },
            ),
        )
        if (host != null) {
            popup.setOnDismissListener { host.removeView(menuAnchor) }
        }
    }


            private fun showWidgetPalette(anchor: View) {
        showCompactPanel(anchor, "添加桌面组件", widthDp = 320) { body ->
            body.addView(actionButton("时钟") { callbacks.addDesktopWidget(DesktopWidgetType.Clock) })
            body.addView(actionButton("电量") { callbacks.addDesktopWidget(DesktopWidgetType.Battery) })
            body.addView(actionButton("应用小组件…") { callbacks.showAppWidgetPicker() })
            body.addView(label("应用小组件由已安装应用提供，首次添加时系统会请求绑定授权。", 11f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
            body.addView(label("时钟与电量组件可拖动，长按可移除；应用小组件可在长按菜单中调整大小（由提供方支持时）。", 11f, false, Material3Tokens.OnSurfaceVariant), marginTop(4))
        }
    }

    private fun showCompactPanel(anchor: View?, title: String, widthDp: Int = 360, build: (LinearLayout) -> Unit) {

        showPanel(anchor, title, widthDp, build)
    }
    private fun showLargePanel(anchor: View?, title: String, widthDp: Int, build: (LinearLayout) -> Unit) {
        val topInset = dp(maxOf(callbacks.customization().finderHeightDp, TOP_BAR_MIN_HEIGHT_DP) + 16)
        val maxHeightPx = (activity.resources.displayMetrics.heightPixels - topInset - dp(8)).coerceAtLeast(dp(320))
        showPanel(anchor, title, widthDp, build, maxHeightPx)
    }
    private fun showPanel(anchor: View?, title: String, widthDp: Int, build: (LinearLayout) -> Unit, maxHeightPx: Int? = null) {
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(14))
        }
        build(body)

                lateinit var popup: PopupWindow
        lateinit var container: LinearLayout
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(2), dp(4))
            addView(
                label(title, 14f, true, Material3Tokens.OnSurface),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
                                    addView(
                islandIconButton(R.drawable.ic_close_24, "关闭$title") {
                    AppMotion.hidePopover(container) { popup.dismiss() }
                },
                LinearLayout.LayoutParams(dp(32), dp(32)),
            )
        }

                container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(18),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 112),
                1,
            )
            elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(divider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            addView(
                ScrollView(activity).apply {
                    isVerticalScrollBarEnabled = false
                    isFillViewport = false
                    addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                },
                if (maxHeightPx != null) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                } else {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                },
            )
        }
        val width = dp(widthDp).coerceAtMost(activity.resources.displayMetrics.widthPixels - dp(20))
        val popupHeight = if (maxHeightPx != null) {
            container.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST),
            )
            container.measuredHeight.coerceAtMost(maxHeightPx)
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        activePanelPopup?.dismiss()
        activePanelContainer = container
        popup = PopupWindow(container, width, popupHeight, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
            animationStyle = 0
        }
        activePanelPopup = popup
        popup.setOnDismissListener {
            if (activePanelPopup === popup) {
                activePanelPopup = null
                activePanelContainer = null
            }
        }
        if (anchor != null) {
            popup.showAsDropDown(anchor, 0, dp(4), Gravity.END)
        } else {
            popup.showAtLocation(
                activity.window.decorView,
                Gravity.TOP or Gravity.END,
                dp(10),
                                dp(maxOf(callbacks.customization().finderHeightDp, TOP_BAR_MIN_HEIGHT_DP) + 8),
                        )
        }
        container.post { AppMotion.showPopover(container, fromBottomStart = anchor != null) }
    }



        private fun controlTile(text: String, iconRes: Int, onClick: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = text
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: android.view.accessibility.AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.text = text
                    info.contentDescription = text
                    info.className = android.widget.Button::class.java.name
                    info.isClickable = true
                }
            }
            AppMotion.installPressFeedback(this)
            addView(MaterialCardView(activity).apply {
                radius = dp(24).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(Material3Tokens.SurfaceContainerHigh)
                strokeWidth = dp(1)
                strokeColor = ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 96)
                addView(ImageView(activity).apply {
                    setImageResource(iconRes)
                    imageTintList = entryIconTint(iconRes, Material3Tokens.OnSurface)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(dp(48), dp(48)))
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(label(text, 10f, false, Material3Tokens.OnSurfaceVariant).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            setOnClickListener { onClick() }
            layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = dp(78)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
        }


    private fun actionButton(text: String, onClick: () -> Unit): MaterialButton = MaterialButton(activity).apply {
        this.text = text
        isAllCaps = false
        minHeight = dp(48)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) }
    }

    private fun toggleStatusRow(text: String, checked: Boolean, onToggle: () -> Unit): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label(text, 13f, true, Material3Tokens.OnSurface), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialSwitch(activity).apply {
            isChecked = checked
            setOnClickListener { onToggle() }
        })
    }

    private fun infoRow(name: String, value: String): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, dp(8))
        addView(label(name, 12f, true, Material3Tokens.OnSurface), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(label(value, 11f, false, Material3Tokens.OnSurfaceVariant))
    }

    private fun divider(): View = MaterialDivider(activity).apply {
        dividerColor = Material3Tokens.Outline
    }

    private fun label(text: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(activity).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun marginTop(dpValue: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(dpValue)
    }

                private fun buildClockText(): String {
        val config = callbacks.customization()
        return SimpleDateFormat(
            if (config.finderShowSeconds) "HH:mm:ss" else "HH:mm",
            Locale.getDefault(),
        ).format(Date())
    }



    private fun lunarDateText(timeMs: Long): String {
        val calendar = ChineseCalendar().apply { timeInMillis = timeMs }
        val months = arrayOf("正月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "冬月", "腊月")
        val days = arrayOf(
            "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
            "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
            "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十",
        )
        val month = calendar.get(Calendar.MONTH).coerceIn(0, 11)
        val day = calendar.get(Calendar.DAY_OF_MONTH).coerceIn(1, 30)
        return "农历 ${months[month]}${days[day - 1]}"
    }

    private fun batteryPercent(): Int {
        val intent = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
    }

    private fun batteryStatusText(): String {
        val intent = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return "未知"
        return when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "正在充电"
            BatteryManager.BATTERY_STATUS_FULL -> "已充满"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "正在使用电池"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "未充电"
            else -> "未知"
        }
    }

    private fun bluetoothEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return runCatching { BluetoothAdapter.getDefaultAdapter()?.isEnabled == true }.getOrDefault(false)
    }

    private fun bondedBluetoothDeviceCount(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return 0
        }
        return runCatching { BluetoothAdapter.getDefaultAdapter()?.bondedDevices?.size ?: 0 }.getOrDefault(0)
    }

    private fun ensureBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), BLUETOOTH_PERMISSION_REQUEST)
        }
    }

    private fun openInternetSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIFI_SETTINGS)
        activity.startActivity(intent)
    }

    private fun openBluetoothSettings() {
        activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    private fun requestWriteSettings() {
        activity.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${activity.packageName}")))
    }

        private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

        private fun runningAppEntryWidthPx(): Int = maxOf(dp(if (compactRunningApps) 28 else 36), touchTargetPx())

        private fun touchTargetPx(): Int =
            if (activity.resources.configuration.touchscreen == android.content.res.Configuration.TOUCHSCREEN_FINGER) dp(TOP_BAR_BUTTON_HIT_DP) else 0

        private fun topBarEdgeInsetDp(): Int =
            if (compactRunningApps) COMPACT_TOP_BAR_EDGE_INSET_DP else TOP_BAR_EDGE_INSET_DP

        private fun topBarSurfacePaddingDp(): Int =
            if (compactRunningApps) COMPACT_TOP_BAR_SURFACE_PADDING_DP else TOP_BAR_SURFACE_PADDING_DP

        /**
         * 胶囊高度（px）：按屏幕短边的固定比例取，再夹到合理区间。
         * 用短边而非高度，保证横竖屏切换时顶栏粗细一致。
         */
        private fun capsuleHeightPx(): Int {
            val metrics = activity.resources.displayMetrics
            val shortSide = minOf(metrics.widthPixels, metrics.heightPixels).toFloat()
            val targetDp = (shortSide * TOP_BAR_CAPSULE_HEIGHT_RATIO / metrics.density)
                .toInt()
                .coerceIn(TOP_BAR_CAPSULE_HEIGHT_MIN_DP, TOP_BAR_CAPSULE_HEIGHT_MAX_DP)
            return maxOf(dp(targetDp), touchTargetPx())
        }

        private companion object {
                const val BLUETOOTH_PERMISSION_REQUEST = 4208
                const val TOP_BAR_MIN_HEIGHT_DP = 56

        /** 顶栏各 Material 表面之间的统一空隙（dp）。 */
        const val TOP_BAR_CAPSULE_GAP_DP = 6

        /** 顶栏整行相对屏幕两端的留白（dp），保证两端胶囊不贴边。 */
        const val TOP_BAR_EDGE_INSET_DP = 12

        /** 顶栏表面内部统一的水平内距（dp）。 */
        const val TOP_BAR_SURFACE_PADDING_DP = 4

        const val COMPACT_TOP_BAR_EDGE_INSET_DP = 8
        const val COMPACT_TOP_BAR_SURFACE_PADDING_DP = 2

        /**
         * 顶栏胶囊高度占屏幕短边的比例。对照 niri/quickshell 参考条测得：
         * 参考条内容高 ≈ 48px / 屏高 1093px ≈ 4.4%。取 4.4% 让观感对齐参考的"细条"。
         */
        const val TOP_BAR_CAPSULE_HEIGHT_RATIO = 0.044f

        /** 胶囊高度的下限 / 上限（dp），兜住极端分辨率，并保住内部图标的可读性。 */
        const val TOP_BAR_CAPSULE_HEIGHT_MIN_DP = 24
        const val TOP_BAR_CAPSULE_HEIGHT_MAX_DP = 34

        /** 胶囊内部按钮的点击区高度（dp）：满足 Material 3 最小 48dp 触达尺寸。 */
        const val TOP_BAR_BUTTON_HIT_DP = 48

        /** 单个图标按钮的可见宽度（dp）。实际宽度由胶囊高度 × [TOP_BAR_BUTTON_WIDTH_RATIO] 决定。 */
        const val TOP_BAR_BUTTON_WIDTH_DP = 30

        /**
         * 图标按钮的宽度相对胶囊高度的比例。
         * 取 1.0 让按钮**宽＝高**，配合 `圆角＝高度/2` 得到真正的圆形底，
         * 而不是参考里那种宽略大于高的圆角矩形。
         */
        const val TOP_BAR_BUTTON_WIDTH_RATIO = 1.0f

        /** 胶囊内部按钮的圆角（dp）：保持 12dp 的圆角量级，仅用于非圆形入口的提示文案。 */
        const val TOP_BAR_BUTTON_CORNER_DP = 12

        /** 统一表面内相邻按钮的紧凑间距（dp）。 */
        const val TOP_BAR_BUTTON_SPACING_DP = 2

        /** 临时几何排查开关：true 时打印顶栏按钮实测尺寸到 logcat（tag AdTopBarGeom）。 */
        const val DEBUG_TOPBAR_GEOMETRY = true
        const val MAX_TOP_BAR_RUNNING_APPS = 6
        const val MAX_TOP_BAR_NOTIFICATION_APPS = 4
        const val CENTER_TIME_WIDTH_DP = 190
        const val CENTER_ISLAND_WIDTH_DP = 420

    }
}
