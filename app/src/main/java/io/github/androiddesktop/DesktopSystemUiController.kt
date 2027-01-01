package io.github.androiddesktop

import android.Manifest
import android.app.Activity
import android.app.ActivityManager

import android.bluetooth.BluetoothAdapter
import android.content.Context

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable


import android.media.AudioManager
import android.media.AudioDeviceInfo

import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View

import android.view.ViewGroup

import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView

import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnNextLayout

import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

import com.google.android.material.divider.MaterialDivider

import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView as BlurView

import java.io.File
import java.util.Calendar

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
        fun spaceIds(): List<Int>
        fun currentSpace(): Int
        fun activateSpace(id: Int)
        fun closeTask(identity: String)
        fun runningApps(): List<DesktopApp>
        fun focusedAppIdentity(): String?
        fun focusRunningApp(identity: String, anchor: View)
        fun resolveAppIcon(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable

        fun coreStatusLabel(): String
        fun coreStatusDescription(): String
        fun customization(): DesktopCustomization
        fun keepAwake(enabled: Boolean)
        fun onTopBarHeightChanged(bar: View)
        fun showLauncher(focusSearch: Boolean)

        fun showDesktop()
                fun openSettings()
        fun openCoreSetup()
        fun openTools()
        fun openWorkbench()
        fun workspaceAction(action: DesktopShortcutAction)
        /** 需求 11：直接进入工作台的移动模式（独立应用形态）。 */
        fun openMobileWorkbench()
        /** 需求 17：按应用配置桌面模式下的键位映射。 */
        fun openKeymapEditor()

        fun openPerformance()
        fun showDisplayOutput()

                fun pickWallpaper()
        fun shortcutLabel(action: DesktopShortcutAction): String

        fun toggleTheme()

        fun requestNotificationPermission()
    }

    private val handler = Handler(Looper.getMainLooper())
        private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val wifiManager = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var batteryView: View? = null
    private var wifiView: View? = null
    private var bluetoothView: View? = null
    private var soundView: FrameLayout? = null
    private val readouts = mutableMapOf<BarWidget, NyxuriBarHover>()
    private var mediaShortcut: View? = null
    private var audioInput: FrameLayout? = null
    private var batteryReadout: NyxuriBarHover? = null
    private var volumeGlyph = 0
    private var singleTaskOverflow = false
    private var taskbarEnabled = true
    private var taskOverflow: List<DesktopApp> = emptyList()
    private var mediaAvailable = false
    private var spaceStrip: LinearLayout? = null
    private var spaceKeys: List<Int> = emptyList()
    private var activeSpace = -1
    private var coreView: View? = null
    private var clockView: NyxuriBarClock? = null
        private var runningAppsHost: LinearLayout? = null
    private var focusedAppLabel: TextView? = null
    private var runningAppsRegion: View? = null
    private var runningAppsRail: FrameLayout? = null
    private var runningAppsFocusIndicator: View? = null
    private var runningAppsFocusLayoutListener: View.OnLayoutChangeListener? = null
    private var runningAppsOverflowButton: TextView? = null
    private var runningAppsMenu: PopupMenu? = null
    private var runningAppButtons = LinkedHashMap<String, ImageButton>()
    private var compactRunningApps = false
    private var visibleRunningLimit = MAX_TOP_BAR_RUNNING_APPS
    private var runningAppsMerged = false
    private var runningStructureGeneration = 0
    private var mergedLauncherButton: View? = null
    private var renderedRunningCount = 0
    private var notificationAppsHost: LinearLayout? = null

    /** 左侧应用胶囊的承载容器（可见性跟随其内容）。 */
    private var leftClusterHost: FrameLayout? = null

    /** 顶栏各胶囊之间的弹性空隙（权重 1，透明，直接透出桌面）。 */
    private fun flexibleSpacer(): View = View(activity).apply { setBackgroundColor(Color.TRANSPARENT) }

    /** 顶栏各胶囊之间的固定空隙（透明，直接透出桌面）。 */
    private fun fixedSpacer(widthDp: Int): View = View(activity).apply {
        setBackgroundColor(Color.TRANSPARENT)
        minimumWidth = dp(widthDp)
    }

    private var memoryView: TextView? = null
    private var cpuView: TextView? = null
    private val notificationChanged: () -> Unit = {
        if (workspaceVisible && !disposed) refreshTopBarNotifications()
    }
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L
    private var lastTopBarAppsSignature = ""
    private var lastTopBarFocusedIdentity: String? = null
    private var visibleRunningApps = emptyMap<String, DesktopApp>()
    private var lastNotificationAppsSignature = ""


    private var liveIsland: DesktopLiveIsland? = null
    private var dateTimeDashView: DmsDashView? = null
    internal var dmsBarSurface: View? = null
        private set
    /** 整个顶栏布局（DesktopTopBarLayout），供弹层按段解析衔接底沿与边界。 */
    private var dmsBarLayout: View? = null
    internal var dmsBarColor: Int = Material3Tokens.SurfaceContainer
        private set
    private var activePanelAnchor: View? = null
    private var activePanelTitle: String? = null
    private val topBarPopout by lazy {
        DmsConnectedPopout(activity) {
            activePanelAnchor = null
            activePanelTitle = null
            dateTimeDashView = null
        }
    }
    private var disposed = false
    private var workspaceVisible = true

    internal fun setWorkspaceVisible(visible: Boolean) {
        workspaceVisible = visible
        handler.removeCallbacks(ticker)
        if (visible && !disposed) handler.post(ticker)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (disposed || !workspaceVisible) return
            refreshTopBarState()
            refreshDashMediaIfVisible()
            handler.postDelayed(this, 1_000L)
        }
    }

        fun dispose() {
                disposed = true
        handler.removeCallbacks(ticker)
        liveIsland?.dispose()
        liveIsland = null
        dmsBarSurface = null
        dmsBarLayout = null
        DesktopNotificationRepository.stopObserving(notificationChanged)
        runningAppsFocusLayoutListener?.let { runningAppsRail?.removeOnLayoutChangeListener(it) }
        runningAppsFocusLayoutListener = null
        runningAppsMenu?.dismiss()
        runningAppsMenu = null
        topBarPopout.dismiss(animate = false)
        activePanelAnchor = null
        activePanelTitle = null
        dateTimeDashView = null

    }

    fun buildTopBar(): View {
        disposed = false
        val config = callbacks.customization()
        val resourcesConfig = activity.resources.configuration
        taskbarEnabled = config.barWidgets.enabled(BarWidget.Tasks)
        compactRunningApps = resourcesConfig.screenWidthDp < 600

        val bar = DesktopTopBarLayout(activity).apply {
            minimumHeight = dp(48)
            setBackgroundColor(Color.TRANSPARENT)
            elevation = 0f
            clipChildren = true
            clipToPadding = true
            contentDescription = activity.desktopText("Android 桌面系统栏")
        }

        val style = config.finderSurfaceStyle
        val tripleSection = config.finderLayoutStyle == DesktopTopBarLayoutStyle.TripleSection
        val cornerDp = when (config.finderLayoutStyle) {
            DesktopTopBarLayoutStyle.TripleSection, DesktopTopBarLayoutStyle.Floating -> 20
            DesktopTopBarLayoutStyle.Framed -> 0
            DesktopTopBarLayoutStyle.FullWidth -> config.finderCornerRadiusDp
        }
        val opacity = config.surfaces.alpha(config.finderOpacityPercent)
        dmsBarColor = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainer, when (style) {
            DesktopSurfaceStyle.Transparent -> 0
            DesktopSurfaceStyle.Solid -> config.surfaces.alpha()
            DesktopSurfaceStyle.Liquid -> opacity / 8
            DesktopSurfaceStyle.Gaussian -> (opacity * 0.52f).toInt()
            DesktopSurfaceStyle.Acrylic -> (opacity * 0.46f).toInt()
        })
        val makeSurface = {
            val corner = dp(cornerDp)
            val view = if (config.surfaces.blurEnabled && style.blurred) {
                BlurView(activity).apply {
                    if (style == DesktopSurfaceStyle.Liquid) {
                        lensRadius = corner.toFloat()
                        glassScope = eightbitlab.com.blurview.GlassScope.TopBar
                        studioOpacity = opacity / 255f
                    }
                    val radius = dp(config.finderBlurRadiusDp) * if (style == DesktopSurfaceStyle.Acrylic) 1.25f else 1f
                    setupWith(blurTarget, 1f, style == DesktopSurfaceStyle.Acrylic)
                        .setOverlayColor(dmsBarColor).setBlurRadius(radius)
                }
            } else FrameLayout(activity)
            view.apply {
                background = Material3Tokens.surface(if (this is BlurView) Color.TRANSPARENT else dmsBarColor, corner)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                clipToOutline = true
            }
        }
        // 全宽用带材质的整条面；三段式下整条面退化为透明几何锚点（避免整宽模糊/底色），
        // 视觉由下面三块独立材质承担。
        val barSurface: FrameLayout = if (tripleSection) {
            FrameLayout(activity).apply { setBackgroundColor(Color.TRANSPARENT) }
        } else makeSurface()
        dmsBarSurface = barSurface
        dmsBarLayout = bar
        bar.surface = barSurface
        bar.layoutStyle = config.finderLayoutStyle
        bar.sectionCornerRadius = dp(cornerDp).toFloat()
        bar.addView(barSurface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
        if (tripleSection) {
            val startSurface = makeSurface()
            val centerSurface = makeSurface()
            val endSurface = makeSurface()
            bar.surfaceStart = startSurface
            bar.surfaceCenter = centerSurface
            bar.surfaceEnd = endSurface
            listOf(startSurface, centerSurface, endSurface).forEach {
                bar.addView(it, FrameLayout.LayoutParams(0, 0))
            }
        }

        val systemRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = activity.desktopText("Android Material 3 系统栏")
        }

        val leftCluster = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = activity.desktopText("系统栏左侧：应用与运行任务")
        }
        // The compact capsule has no spare width while its contents change. Keep its measured
        // width in sync with the running entries instead of clipping them during layout changes.
        if (!compactRunningApps) AppMotion.installTopBarStructureMotion(leftCluster)
        val launcherButton = topBarIconButton(R.drawable.ic_launchpad_apps_24, activity.desktopText("应用启动器"), leftCapsuleOnColor) { callbacks.showLauncher(false) }
        mergedLauncherButton = launcherButton
        val launcherWorkspace = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(topBarRegion(launcherButton, config), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
            val strip = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = activity.desktopText("工作区概览")
                tag = "topbar-workspaces"
            }
            spaceStrip = strip
            addView(topBarRegion(strip, config), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
            refreshBarSpaces()
        }
        leftCluster.addView(launcherWorkspace, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val runningHost = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = activity.desktopText("运行中的应用")
        }
        runningAppsHost = runningHost
        if (!compactRunningApps) AppMotion.installTopBarStructureMotion(runningHost)
        runningAppButtons.clear()
        runningAppsOverflowButton = null
        val focusIndicator = View(activity).apply {
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(leftCapsuleOnColor, 36),
                capsuleHeightPx() / 2,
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
                    capsuleHeightPx(),
                    // The indicator follows physical child.left coordinates in both layout directions.
                    Gravity.LEFT or Gravity.CENTER_VERTICAL,
                ),
            )
            addView(
                runningHost,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }.also { rail ->
            val runningSurface = topBarRegion(rail, config)
            runningAppsRegion = runningSurface
            leftCluster.addView(
                runningSurface,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
                },
            )
        }
        val mediaButton = topBarIconButton(R.drawable.ic_music_note_24, activity.desktopText("媒体"), leftCapsuleOnColor) { liveIsland?.showBarMedia() }
        mediaShortcut = topBarRegion(mediaButton, config).also { leftCluster.addView(it, LinearLayout.LayoutParams(dp(36), dp(28)).apply { marginStart = dp(4) }) }
        focusedAppLabel = label("", 12f, true, leftCapsuleOnColor).apply {
            DmsTypography.apply(this, 600)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }
        val focusedTitleSurface = topBarRegion(focusedAppLabel!!, config).also { surface ->
            // 顶栏入口统一为圆形按钮；当前应用名不再占一条宽胶囊。
            surface.visibility = View.GONE
            leftCluster.addView(surface, LinearLayout.LayoutParams(dp(108), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(4)
            })
        }

        // 所有 widget 共用连续底面，各组只绘制轻量的内部底衬。
        val leftSlotHost = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = true
            addView(
                leftCluster,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL),
            )
        }
        leftClusterHost = leftSlotHost

        val clock = NyxuriBarClock(activity).apply {
            configure(compactRunningApps, config)
        }
        clockView = clock
        liveIsland?.dispose()
        var notificationCenterAnchor: View = clock
        val island = DesktopLiveIsland(activity, clock, tripleSection || config.finderLayoutStyle == DesktopTopBarLayoutStyle.Floating) {
            if (!topBarPopout.isShowing || activePanelTitle != activity.desktopText("通知中心")) {
                showNotificationCenter(notificationCenterAnchor.takeIf { it.isShown } ?: clock)
            }
        }
        liveIsland = island
        DesktopNotificationRepository.observe(notificationChanged)
        val centerPill = island.view
        centerPill.setOnClickListener { showDateTimePanel(it) }
        clock.setOnClickListener { centerPill.performClick() }
        val centerHeight = dp((config.finderHeightDp - 20).coerceIn(36, 52))
        bar.minimumHeight = dp(48)

        // 左端：应用胶囊（启动台 / 工作区 / 运行中的应用）。
        val capsuleHeight = capsuleHeightPx()
        val capsuleLp = { width: Int ->
            LinearLayout.LayoutParams(width, capsuleHeight).apply { gravity = Gravity.CENTER_VERTICAL }
        }
        val leftSurface = leftSlotHost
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
            contentDescription = activity.desktopText("系统栏右侧：通知与系统状态")
        }
        notificationAppsHost = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = activity.desktopText("应用通知托盘")
            // The first child reserves the existing dynamic notification list's anchor slot.
            addView(View(activity).apply { visibility = View.GONE })
        }
        lastNotificationAppsSignature = ""
        val traySurface = topBarRegion(notificationAppsHost!!, config).apply { visibility = View.GONE }
        rightCluster.addView(traySurface, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
        val widgets = config.barWidgets
        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        readouts.clear()
        lateinit var overflow: FrameLayout
        val buttons = linkedMapOf<BarWidget, FrameLayout>()
        fun item(key: BarWidget, icon: Int, click: (View) -> Unit): FrameLayout? {
            if (!widgets.enabled(key)) return null
            val button = topBarIconButton(icon, activity.desktopText(key.title), controlsCapsuleOnColor, onClick = { click(if (it.isShown) it else overflow) })
            button.tag = "topbar-${key.name}"
            buttons[key] = button
            if (widgets[key] != BarReadout.Icon) readouts[key] = NyxuriBarHover(button, widgets[key])
            controls.addView(button)
            return button
        }
        coreView = if (config.finderShowCoreStatus) {
            topBarIconButton(R.drawable.ic_terminal_24, callbacks.coreStatusDescription(), controlsCapsuleOnColor) { callbacks.openCoreSetup() }.also(controls::addView)
        } else null
        item(BarWidget.Performance, R.drawable.ic_speed_24) { callbacks.openPerformance() }
        volumeGlyph = R.drawable.ic_volume_up_24
        soundView = item(BarWidget.Volume, volumeGlyph) { showSoundPanel(it) }
        soundView?.setOnGenericMotionListener { _, event ->
            when {
                event.actionMasked == android.view.MotionEvent.ACTION_SCROLL -> {
                    val wheel = event.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL)
                    if (wheel != 0f) {
                        val stream = AudioManager.STREAM_MUSIC
                        val step = (audioManager.getStreamMaxVolume(stream) * 0.05f).toInt().coerceAtLeast(1)
                        audioManager.setStreamVolume(stream, audioManager.getStreamVolume(stream) + if (wheel > 0) step else -step, 0)
                        refreshTopBarState()
                    }
                    wheel != 0f
                }
                event.actionMasked == android.view.MotionEvent.ACTION_BUTTON_PRESS &&
                    event.actionButton == android.view.MotionEvent.BUTTON_TERTIARY -> {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
                    refreshTopBarState()
                    true
                }
                else -> false
            }
        }
        audioInput = item(BarWidget.Microphone, R.drawable.ic_mic_24) {
            showCompactPanel(it, activity.desktopText("音频输入"), build = ::fillAudioInputPanel)
        }
        item(BarWidget.Keyboard, R.drawable.ic_keyboard_24) {
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker()
        }
        wifiView = item(BarWidget.Network, R.drawable.ic_wifi_24) { showWifiPanel(it) }
        bluetoothView = if (activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_BLUETOOTH)) {
            item(BarWidget.Bluetooth, R.drawable.ic_bluetooth_24) { showBluetoothPanel(it) }
        } else null
        batteryReadout = null
        batteryView = if (config.finderShowBattery) {
            topBarIconButton(R.drawable.ic_battery_24, activity.desktopText("电量"), controlsCapsuleOnColor) { showBatteryPanel(it) }.also {
                batteryReadout = NyxuriBarHover(it, BarReadout.Always)
                controls.addView(it)
            }
        } else null
        item(BarWidget.Notifications, R.drawable.ic_notifications_24) { showNotificationCenter(it) }?.let {
            notificationCenterAnchor = it
        }
        item(BarWidget.ControlCenter, R.drawable.ic_tune_24) { showControlCenter(it) }
        item(BarWidget.Power, R.drawable.ic_power_settings_new_24) { anchor ->
            showCompactPanel(anchor, activity.desktopText("电源菜单")) { body ->
                body.addView(infoRow(activity.desktopText("电量"), "${batteryPercent()}%"))
                body.addView(infoRow(activity.desktopText("状态"), batteryStatusText()))
                body.addView(actionButton(activity.desktopText("省电模式")) {
                    handoffFromActivePanel { activity.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
                })
            }
        }
        overflow = topBarIconButton(R.drawable.ic_more_horiz_24, activity.desktopText("更多")) { anchor ->
            PopupMenu(activity, anchor).apply {
                for (button in listOfNotNull(coreView, batteryView) + buttons.values) {
                    if (button.visibility == View.GONE) {
                        menu.add(button.contentDescription).setOnMenuItemClickListener {
                            button.performClick()
                            true
                        }
                    }
                }
                show()
            }
        }
        overflow.tag = "topbar-status-overflow"
        controls.addView(overflow)
        val priority = listOfNotNull(
            buttons[BarWidget.Notifications], buttons[BarWidget.Network], buttons[BarWidget.Bluetooth],
            buttons[BarWidget.Volume], batteryView, buttons[BarWidget.ControlCenter], buttons[BarWidget.Power],
            buttons[BarWidget.Microphone], buttons[BarWidget.Keyboard], buttons[BarWidget.Performance], coreView,
        )
        val controlsSurface = topBarRegion(controls, config)
        val trayParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, capsuleHeight)
        systemRow.addView(rightCluster, trayParams)
        val notificationGap = fixedSpacer(TOP_BAR_CAPSULE_GAP_DP)
        systemRow.addView(notificationGap, capsuleLp(dp(4)))
        val controlsGap = fixedSpacer(TOP_BAR_CAPSULE_GAP_DP).apply { visibility = View.GONE }
        systemRow.addView(controlsGap, capsuleLp(dp(4)))
        systemRow.addView(controlsSurface, capsuleLp(ViewGroup.LayoutParams.WRAP_CONTENT))
        bar.addView(systemRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, capsuleHeight))
        bar.addView(centerPill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, centerHeight))
        bar.row = systemRow
        bar.startPill = leftSurface
        bar.controlsPill = controlsSurface
        bar.controlsGap = controlsGap
        bar.notificationsPill = rightCluster
        bar.notificationsGap = notificationGap
        bar.center = centerPill
        bar.edgeForWidth = { safeWidth ->
            val compact = safeWidth < dp(600)
            compactRunningApps = compact
            dp(when (config.finderLayoutStyle) {
                DesktopTopBarLayoutStyle.TripleSection -> config.finderSideInsetDp
                DesktopTopBarLayoutStyle.Framed -> 8
                else -> 4
            })
        }
        bar.gap = dp(if (tripleSection) config.finderSectionGapDp else TOP_BAR_CAPSULE_GAP_DP)
        bar.onContentHeight = { callbacks.onTopBarHeightChanged(bar) }
        bar.budget = { width ->
            val compact = bar.compact
            compactRunningApps = compact
            clock.configure(compact, config)
            val idleWidth = clock.preferredWidth()
            val gap = bar.gap
            val entryWidth = runningAppEntryWidthPx() + dp(TOP_BAR_BUTTON_SPACING_DP)
            val appCount = if (taskbarEnabled) renderedRunningCount else 0
            val reserve = minOf(island.preferredWidth(idleWidth), (width - dp(96) - gap * 2).coerceAtLeast(0))
            val side = ((width - reserve - gap * 2) / 2).coerceAtLeast(0)
            val slots = ((side - dp(8)).coerceAtLeast(0) / entryWidth)
            val taskSlots = minOf(appCount, slots, MAX_TOP_BAR_RUNNING_APPS + 1)
            var leftSpace = (side - if (taskSlots > 0) taskSlots * entryWidth + dp(8) else 0).coerceAtLeast(0)
            val merged = appCount > 0 && taskSlots == 0
            fun showLeft(view: View?, enabled: Boolean, cost: Int) {
                if (view == null) return
                val shown = enabled && leftSpace >= cost
                view.visibility = if (shown) View.VISIBLE else View.GONE
                if (shown) leftSpace -= cost
            }
            val spaceCount = minOf(spaceKeys.size, ((leftSpace - dp(8)) / dp(28)).coerceAtLeast(0))
            val firstSpace = (spaceKeys.indexOf(activeSpace) - spaceCount + 1).coerceAtLeast(0)
            spaceStrip?.let { strip ->
                for (i in 0 until strip.childCount) {
                    strip.getChildAt(i).visibility = if (i in firstSpace until firstSpace + spaceCount) View.VISIBLE else View.GONE
                }
            }
            showLeft(launcherWorkspace.getChildAt(1), widgets.enabled(BarWidget.Workspace) && !merged && spaceCount > 0, dp(8 + 28 * spaceCount))
            showLeft(launcherWorkspace.getChildAt(0), widgets.enabled(BarWidget.Launcher) || merged, dp(36))
            showLeft(mediaShortcut, widgets.enabled(BarWidget.Media) && island.hasBarMedia(), dp(40))
            if (merged != runningAppsMerged) {
                runningAppsMerged = merged
                launcherButton.contentDescription = activity.desktopText(if (merged) "应用启动器与运行应用" else "应用启动器")
                launcherButton.setOnClickListener { anchor ->
                    if (runningAppsMerged) showLauncherAndRunningAppsMenu(anchor, false) else callbacks.showLauncher(false)
                }
                updateMergedLauncherFocus(lastTopBarFocusedIdentity)
            }
            runningAppsRegion?.visibility = if (taskSlots > 0) View.VISIBLE else View.GONE
            val single = taskSlots == 1 && appCount > 1
            val nextLimit = when {
                single -> 1
                appCount > taskSlots || appCount > MAX_TOP_BAR_RUNNING_APPS -> (taskSlots - 1).coerceAtLeast(0)
                else -> taskSlots
            }
            if (nextLimit != visibleRunningLimit || single != singleTaskOverflow) {
                singleTaskOverflow = single
                visibleRunningLimit = nextLimit
                bar.post { if (!disposed && dmsBarLayout === bar) refreshRunningApps(force = true) }
            }
            var rightSpace = (side - dp(8)).coerceAtLeast(0)
            fun cost(view: View) = view.layoutParams.width + dp(TOP_BAR_BUTTON_SPACING_DP)
            val needsOverflow = priority.sumOf { cost(it) } > rightSpace
            overflow.visibility = if (needsOverflow) View.VISIBLE else View.GONE
            if (needsOverflow) rightSpace -= cost(overflow)
            for (view in priority) {
                val fits = cost(view) <= rightSpace
                view.visibility = if (fits) View.VISIBLE else View.GONE
                if (fits) rightSpace -= cost(view)
            }
            controlsSurface.visibility = if (priority.isEmpty()) View.GONE else View.VISIBLE
            val notifications = notificationAppsHost!!
            val count = if (widgets.enabled(BarWidget.Tray)) ((rightSpace - dp(12)).coerceAtLeast(0) / dp(29)) else 0
            val trayVisible = count > 0 && notifications.childCount > 1
            rightCluster.visibility = if (trayVisible) View.VISIBLE else View.GONE
            traySurface.visibility = rightCluster.visibility
            notificationGap.visibility = if (trayVisible && priority.isNotEmpty()) View.VISIBLE else View.GONE
            for (index in 1 until notifications.childCount) {
                notifications.getChildAt(index).visibility = if (index <= count) View.VISIBLE else View.GONE
            }
            DesktopTopBarLayout.Budget(centerHeight, centerHeight, island.preferredWidth(idleWidth), false)
        }
        lastTopBarAppsSignature = ""
        lastTopBarFocusedIdentity = null
        refreshRunningApps(force = true)
        setWorkspaceVisible(workspaceVisible)
        return bar
    }

    /** DMS widgets sit on the shared bar, with their own subtle rounded face. */
    private fun topBarRegion(
        content: View,
        config: DesktopCustomization,
        faceHeight: Int = dp(TOP_BAR_FACE_HEIGHT_DP),
        regionHeight: Int = capsuleHeightPx(),
        statusCapsule: Boolean = false,
    ): FrameLayout = FrameLayout(activity).apply {
        clipChildren = true
        clipToPadding = false
        val horizontalPadding = if (statusCapsule) 0 else dp(TOP_BAR_SURFACE_PADDING_DP)
        setPadding(horizontalPadding, 0, horizontalPadding, 0)
        val inset = ((regionHeight - faceHeight) / 2).coerceAtLeast(0)
        if (config.barWidgets.face == BarFace.Fused) background = android.graphics.drawable.InsetDrawable(
            Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 150),
                if (statusCapsule || config.finderLayoutStyle == DesktopTopBarLayoutStyle.TripleSection)
                    faceHeight / 2 else dp(DesktopShape.RADIUS_DP),
            ), 0, inset, 0, inset,
        )
        val contentWidth = if (statusCapsule) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        addView(content, FrameLayout.LayoutParams(contentWidth, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    internal fun refreshRunningIcons(keys: Set<String>) {
        if (disposed || keys.isEmpty()) return
        for (app in callbacks.runningApps()) {
            if (app.instanceKey in keys) {
                runningAppButtons[app.instanceKey]?.setImageDrawable(callbacks.resolveAppIcon(app, leftCapsuleOnColor))
            }
        }
    }

    internal fun refreshRunningApps(force: Boolean = false) {
        if (disposed) return
        val apps = if (taskbarEnabled) callbacks.runningApps() else emptyList()
        val focusedIdentity = callbacks.focusedAppIdentity()
        val signature = apps.joinToString("|") { "${it.instanceKey}:${it.label}" }
        val appsChanged = force || signature != lastTopBarAppsSignature ||
            (focusedIdentity != lastTopBarFocusedIdentity && apps.size > visibleRunningLimit)
        val focusChanged = force || focusedIdentity != lastTopBarFocusedIdentity
        if (!appsChanged && !focusChanged) return

        val host = runningAppsHost ?: return
        if (appsChanged) {
            if (apps.size != renderedRunningCount) dmsBarLayout?.requestLayout()
            renderedRunningCount = apps.size
            val structureGeneration = ++runningStructureGeneration
            lastTopBarAppsSignature = signature
            runningAppsRegion?.visibility = if (apps.isEmpty() || runningAppsMerged) View.GONE else View.VISIBLE
            val visibleCount = visibleRunningLimit
            val focused = apps.firstOrNull { it.instanceKey == focusedIdentity }
            val visibleApps = if (visibleCount > 0 && focused != null && focused !in apps.take(visibleCount)) {
                apps.take(visibleCount - 1) + focused
            } else apps.take(visibleCount)
            val hiddenApps = apps.filterNot { it in visibleApps }
            taskOverflow = hiddenApps
            visibleRunningApps = visibleApps.associateBy { it.instanceKey }
            val visibleIds = visibleRunningApps.keys
            val animateCompact = compactRunningApps && !AppMotion.reducedMotion(activity) && host.isLaidOut
            val oldPositions = if (animateCompact) runningAppButtons.mapValues { (_, button) ->
                IntArray(2).also(button::getLocationOnScreen)[0]
            } else emptyMap()
            runningAppButtons.entries.filter { it.key !in visibleIds }.forEach { (_, button) ->
                host.removeView(button)
                if (animateCompact) {
                    host.overlay.add(button)
                    button.animate().alpha(0f).setDuration(DesktopCapsuleControls.STATE_LAYER_MS)
                        .setInterpolator(DesktopCapsuleControls.FastEffectsEase)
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
            updateRunningAppsOverflow(host, if (singleTaskOverflow) emptyList() else hiddenApps, visibleApps.size)
            if (animateCompact && oldPositions.keys != visibleIds) {
                host.doOnNextLayout {
                    if (disposed || structureGeneration != runningStructureGeneration || !host.isShown) return@doOnNextLayout
                    runningAppButtons.forEach { (id, button) ->
                        val oldX = oldPositions[id]
                        if (oldX == null) button.alpha = 0f else {
                            val x = IntArray(2).also(button::getLocationOnScreen)[0]
                            button.translationX += (oldX - x).toFloat()
                        }
                        if (oldX == null) {
                            button.animate().alpha(1f).setDuration(DesktopCapsuleControls.STATE_LAYER_MS)
                                .setInterpolator(DesktopCapsuleControls.FastEffectsEase).start()
                        } else {
                            button.animate().translationX(0f).setDuration(NyxuriBarMotion.FAST_MS)
                                .setInterpolator(NyxuriBarMotion.fast).start()
                        }
                    }
                }
            }
        }
        lastTopBarFocusedIdentity = focusedIdentity
        applyRunningAppsFocus(focusedIdentity, waitForLayout = appsChanged)
    }

    internal fun refreshRunningFocus() {
        if (disposed) return
        val identity = callbacks.focusedAppIdentity()
        if (identity == lastTopBarFocusedIdentity) return
        if (taskbarEnabled && renderedRunningCount > visibleRunningLimit) {
            refreshRunningApps(force = true)
            return
        }
        lastTopBarFocusedIdentity = identity
        applyRunningAppsFocus(identity, waitForLayout = false)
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
                capsuleHeightPx() / 2,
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
                    capsuleHeightPx(),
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
                    refreshRunningFocus()
                }
                true
            }
            setOnDismissListener { runningAppsMenu = null }
            show()
        }
    }


    private fun showLauncherAndRunningAppsMenu(anchor: View, includeSystem: Boolean) {
        runningAppsMenu?.dismiss()
        val apps = callbacks.runningApps()
        runningAppsMenu = PopupMenu(activity, anchor).apply {
            menu.add(android.view.Menu.NONE, 0, 0, activity.desktopText("应用启动器"))
            apps.forEachIndexed { index, app -> menu.add(android.view.Menu.NONE, index + 1, index + 1, topBarAppMenuLabel(app)) }
            if (includeSystem) {
                menu.add(android.view.Menu.NONE, apps.size + 1, apps.size + 1, activity.desktopText("控制中心"))
                menu.add(android.view.Menu.NONE, apps.size + 2, apps.size + 2, activity.desktopText("通知中心"))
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
        runningAppButtons.forEach { (identity, button) ->
            val focused = identity == focusedIdentity
            if (button.isSelected != focused) {
                button.isSelected = focused
                visibleRunningApps[identity]?.let { button.contentDescription = topBarAppDescription(it, focused) }
            }
        }
        val indicator = runningAppsFocusIndicator
        val host = runningAppsHost
        val rail = runningAppsRail
        if (indicator == null || host == null || rail == null) return
        runningAppsOverflowButton?.isSelected =
            focusedIdentity != null && focusedIdentity !in runningAppButtons
        runningAppsFocusLayoutListener?.let(rail::removeOnLayoutChangeListener)
        runningAppsFocusLayoutListener = null

        fun positionIndicator() {
            if (disposed) return
            val animateChrome = rail.isLaidOut && rail.isShown
            val target = focusTarget(focusedIdentity)
            if (target == null) {
                AppMotion.hideTopBarFocusIndicator(indicator, animateChrome)
            } else {
                AppMotion.moveTopBarFocusIndicator(indicator, (host.left + target.left).toFloat(), animateChrome)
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
        } else if (waitForLayout || rail.isLayoutRequested) {
            rail.post { positionIndicator() }
        } else {
            positionIndicator()
        }
    }

    private fun updateMergedLauncherFocus(focusedIdentity: String?) {
        val launcher = mergedLauncherButton ?: return
        val selected = runningAppsMerged && focusedIdentity != null
        if (launcher.isSelected == selected) return
        launcher.isSelected = selected
        val inset = ((capsuleHeightPx() - dp(32)) / 2).coerceAtLeast(0)
        launcher.background = android.graphics.drawable.InsetDrawable(Material3Tokens.ripple(
            if (selected) ColorUtils.setAlphaComponent(leftCapsuleOnColor, 36) else Color.TRANSPARENT,
            dp(16),
        ), 0, inset, 0, inset)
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
        if (focused) app.label + activity.desktopText("，当前焦点") else activity.desktopText("切换到") + " " + app.label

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
                icon = MonochromeIconTint.appIcon(
                    "pkg:${entry.packageName}",
                    runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                        ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24),
                    rightCapsuleOnColor,
                    resources = activity.resources,
                )
                iconTint = null
                iconSize = dp(16)
                iconPadding = 0
                insetTop = 0
                insetBottom = 0
                setPadding(0, 0, 0, 0)
                gravity = Gravity.CENTER
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                shapeAppearanceModel = shapeAppearanceModel.withCornerSize(com.google.android.material.shape.RelativeCornerSize(0.5f))
                backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(rightCapsuleOnColor, 16))
                contentDescription = "${entry.appLabel} 有通知"
                AppMotion.installPressFeedback(this)
                setOnClickListener {
                    val opened = entry.contentIntent?.let { pending -> runCatching { pending.send() }.isSuccess } == true
                    if (!opened) showNotificationCenter(this)
                }
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(1) })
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

    private fun topBarAppIconButton(app: DesktopApp): ImageButton = ImageButton(activity).apply {
        // 应用图标保留自己的色彩；统一的 Material 表面只提供底衬与 focus 指示层。
        setImageDrawable(callbacks.resolveAppIcon(app, leftCapsuleOnColor))
        scaleType = ImageView.ScaleType.FIT_CENTER
        minimumWidth = 0
        minimumHeight = 0
        val inset = (capsuleHeightPx() - dp(16)) / 2
        setPadding(inset, inset, inset, inset)
        elevation = 0f
        stateListAnimator = null
        background = DesktopCapsuleControls.capsuleRipple(activity, Color.TRANSPARENT, capsuleHeightPx())
        contentDescription = "切换到 ${app.label}"
        tag = "topbar-running-${app.instanceKey}"
        setOnGenericMotionListener { _, event ->
            val middle = event.actionMasked == android.view.MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == android.view.MotionEvent.BUTTON_TERTIARY
            if (middle) callbacks.closeTask(app.instanceKey)
            middle
        }
        AppMotion.installPressFeedback(this)
        setOnClickListener {
            if (singleTaskOverflow && taskOverflow.isNotEmpty()) {
                showRunningAppsMenu(this, listOf(app) + taskOverflow)
                return@setOnClickListener
            }
            callbacks.focusRunningApp(app.instanceKey, this)
            refreshRunningFocus()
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
     * 内部功能图标统一是纯单色 Material 矢量（[ic_launchpad_apps_24] 等），
     * 底色一律透明、颜色只由 tint 决定，因此这里对所有入口统一染色。
     */
    private fun entryIconTint(iconRes: Int, tint: Int): ColorStateList? =
        ColorStateList.valueOf(tint)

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
        widthRatio: Float = TOP_BAR_BUTTON_WIDTH_RATIO,
        sizePx: Int = capsuleHeightPx(),
        onClick: (View) -> Unit,
    ): FrameLayout {
        val heightPx = sizePx
        val iconPx = dp(18)
        val buttonWidth = (heightPx * widthRatio).toInt().coerceAtLeast(heightPx)
        val button = FrameLayout(activity).apply {
            val fill = if (callbacks.customization().barWidgets.face == BarFace.Capsule) Material3Tokens.SurfaceContainerHigh else Color.TRANSPARENT
            background = DesktopCapsuleControls.capsuleRipple(activity, fill, heightPx)
            minimumWidth = buttonWidth
            clipChildren = false
            clipToPadding = false
            contentDescription = description
            isClickable = true
            isFocusable = true
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(buttonWidth, heightPx).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = dp(TOP_BAR_BUTTON_SPACING_DP)
            }
            setPadding(0, 0, 0, 0)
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

    private fun topBarStatusButton(
        iconRes: Int,
        value: String,
        description: String,
        contentColor: Int = Material3Tokens.OnSurface,
        onClick: (View) -> Unit,
    ): FrameLayout {
        val heightPx = capsuleHeightPx()
        val iconPx = (heightPx * 0.52f).toInt()
        return FrameLayout(activity).apply {
            background = DesktopCapsuleControls.capsuleRipple(activity, Color.TRANSPARENT, heightPx)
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
     * 建议的 48dp。这里保持视觉不变，只在测量后把命中矩形撑开，避免activity.desktopText("看得见点不准")。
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

    private fun islandIconButton(iconRes: Int, description: String, onClick: () -> Unit): MaterialButton = MaterialButton(activity).apply {
        text = ""
        icon = ContextCompat.getDrawable(activity, iconRes)
        iconTint = ColorStateList.valueOf(Material3Tokens.OnSurface)
        iconSize = dp(18)
        iconPadding = 0
        insetTop = 0
        insetBottom = 0
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        shapeAppearanceModel = shapeAppearanceModel.withCornerSize(com.google.android.material.shape.RelativeCornerSize(0.5f))
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        contentDescription = description
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
    }

    private fun refreshBarSpaces() {
        val strip = spaceStrip ?: return
        val ids = callbacks.spaceIds()
        val active = callbacks.currentSpace()
        if (ids == spaceKeys && active == activeSpace && strip.childCount == ids.size) return
        spaceKeys = ids
        activeSpace = active
        strip.removeAllViews()
        for ((index, id) in ids.withIndex()) {
            val selected = id == active
            val color = if (selected) Material3Tokens.OnPrimary else Material3Tokens.OnSurface
            strip.addView(label((index + 1).toString(), 12f, selected, color).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                isSelected = selected
                contentDescription = activity.desktopText("工作区") + " " + (index + 1)
                val fill = if (selected) Material3Tokens.Primary else Color.TRANSPARENT
                background = DesktopCapsuleControls.capsuleRipple(activity, fill, dp(28))
                setOnClickListener {
                    if (selected) callbacks.workspaceAction(DesktopShortcutAction.Overview)
                    else callbacks.activateSpace(id)
                }
                setOnLongClickListener {
                    callbacks.workspaceAction(DesktopShortcutAction.Overview)
                    true
                }
                AppMotion.installPressFeedback(this)
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
        }
    }

    private fun refreshTopBarState() {
        refreshBarSpaces()
        // 电量 / CPU / 内存读数已按用户要求从顶栏移除，这里不再刷新对应视图。

        val wifi = DesktopRadioState.wifi(wifiManager)
        wifiView?.apply {
            readouts[BarWidget.Network]?.update(activity.desktopText(wifi.label))
            val glyph = if (wifi == DesktopRadioState.Off) R.drawable.ic_signal_wifi_off_24 else R.drawable.ic_wifi_24
            ((this as FrameLayout).getChildAt(0) as ImageView).setImageResource(glyph)
            contentDescription = activity.desktopText("无线局域网") + " · " + activity.desktopText(wifi.label)
        }
        bluetoothView?.apply {
            val bluetooth = DesktopRadioState.bluetooth(activity)
            readouts[BarWidget.Bluetooth]?.update(activity.desktopText(bluetooth.label))
            val glyph = if (bluetooth == DesktopRadioState.Off) R.drawable.ic_bluetooth_disabled_24 else R.drawable.ic_bluetooth_24
            ((this as FrameLayout).getChildAt(0) as ImageView).setImageResource(glyph)
            contentDescription = activity.desktopText("蓝牙") + " · " + activity.desktopText(bluetooth.label)
        }
        audioInput?.apply {
            val muted = audioManager.isMicrophoneMute
            (getChildAt(0) as ImageView).setImageResource(if (muted) R.drawable.ic_mic_off_24 else R.drawable.ic_mic_24)
            val status = activity.desktopText(if (muted) "静音" else "已开启")
            readouts[BarWidget.Microphone]?.update(status)
            contentDescription = activity.desktopText("麦克风") + " · " + status
        }
        readouts[BarWidget.Keyboard]?.let {
            val manager = (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            val subtype = manager.currentInputMethodSubtype
            val language = subtype?.languageTag?.takeIf { tag -> tag.isNotBlank() } ?: subtype?.locale.orEmpty()
            it.update(language.substringBefore('-').substringBefore('_').uppercase().ifEmpty { activity.desktopText("默认") })
        }
        batteryView?.apply {
            val value = batteryPercent()
            val status = if (value < 0) activity.desktopText("未知") else "$value%"
            batteryReadout?.update(status)
            contentDescription = activity.desktopText("电量") + " · " + status
        }
        soundView?.apply {
            val volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val muted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
            val status = if (muted) activity.desktopText("静音") else "${volume * 100 / maximum}%"
            readouts[BarWidget.Volume]?.update(status)
            val glyph = when {
                muted -> R.drawable.ic_volume_off_24
                volume == 0 -> R.drawable.ic_volume_mute_24
                volume * 2 < maximum -> R.drawable.ic_volume_down_24
                else -> R.drawable.ic_volume_up_24
            }
            if (volumeGlyph != glyph) {
                volumeGlyph = glyph
                (getChildAt(0) as ImageView).setImageResource(glyph)
            }
            contentDescription = activity.desktopText("声音") + " · " + status
        }
        val hasMedia = liveIsland?.hasBarMedia() == true
        if (hasMedia != mediaAvailable) {
            mediaAvailable = hasMedia
            dmsBarLayout?.requestLayout()
        }
        coreView?.apply {
            contentDescription = callbacks.coreStatusDescription()
            alpha = if (callbacks.coreStatusLabel().contains("✓")) 1f else 0.64f
        }
        clockView?.tick(System.currentTimeMillis())
        liveIsland?.refreshLevels()
        // Open, close, rename and layout changes refresh the app list directly.
        // The status ticker only needs to reconcile focus, even in a large grid.
        refreshRunningApps()
        focusedAppLabel?.let { title ->
            val text = callbacks.activeAppTitle()
            if (title.text.toString() != text) title.text = text
        }

        refreshTopBarNotifications()
    }

    internal fun updateRecording(status: DesktopCapturePanel.RecordingStatus?) {
        liveIsland?.updateRecording(status)
    }

    private fun refreshTopBarNotifications() {
        val notifications = DesktopNotificationRepository.snapshot()
        readouts[BarWidget.Notifications]?.update(notifications.size.toString())
        refreshNotificationAppIcons(notifications)
        val islandPolicy = callbacks.customization()
        liveIsland?.update(notifications) { entry ->
            entry.packageName !in islandPolicy.notificationIslandBlockedPackages &&
                (!islandPolicy.finderIslandAllowlistEnabled || entry.packageName in islandPolicy.finderIslandAllowedPackages)
        }
    }

    /** 控制中心内联展开的四个二级详情；与顶栏独立面板共用同一份真实数据填充逻辑。 */
    private enum class ControlCenterDetail(val label: String) {
        Wifi("无线局域网"),
        Bluetooth("蓝牙"),
        AudioOutput("音频输出"),
        AudioInput("音频输入"),
    }

    internal fun openCornerPanel(action: CornerAction) {
        when (action) {
            CornerAction.Info -> showDateTimePanel()
            CornerAction.Settings -> showControlCenter()
            CornerAction.Network -> showControlCenter(expanded = ControlCenterDetail.Wifi)
            CornerAction.Bluetooth -> showControlCenter(expanded = ControlCenterDetail.Bluetooth)
            CornerAction.Audio -> showControlCenter(expanded = ControlCenterDetail.AudioOutput)
            CornerAction.Microphone -> showControlCenter(expanded = ControlCenterDetail.AudioInput)
            CornerAction.Idle -> showIdlePanel()
            CornerAction.Night -> showNightPanel()
            else -> error(activity.desktopText("该动作不属于控制中心"))
        }
    }

    private fun showIdlePanel() {
        showCompactPanel(null, activity.desktopText("休眠管理")) { body ->
            val enabled = callbacks.customization().keepScreenOn
            val status = label(if (enabled) activity.desktopText("桌面运行时保持唤醒") else activity.desktopText("按系统设置休眠"),
                13f, false, Material3Tokens.OnSurfaceVariant)
            val toggle = SettingsSwitch(activity).apply {
                contentDescription = activity.desktopText("保持屏幕常亮")
                isChecked = enabled
                setOnCheckedChangeListener { _, checked ->
                    status.text = if (checked) activity.desktopText("桌面运行时保持唤醒") else activity.desktopText("按系统设置休眠")
                    callbacks.keepAwake(checked)
                }
            }
            body.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                addView(label(activity.desktopText("保持屏幕常亮"), 16f, true, Material3Tokens.OnSurface),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(toggle)
                setOnClickListener { toggle.performClick() }
            })
            body.addView(status)
            val timeout = Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, -1)
            body.addView(infoRow(activity.desktopText("系统休眠时间"), if (timeout > 0) "${timeout / 1000} 秒" else activity.desktopText("由系统管理")), marginTop(12))
            body.addView(actionButton(activity.desktopText("显示和休眠设置")) {
                handoffFromActivePanel { activity.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }
            }, marginTop(12))
        }
    }

    private fun showNightPanel() {
        showCompactPanel(null, activity.desktopText("夜间护眼")) { body ->
            val supported = nightLightSupported()
            body.addView(infoRow(activity.desktopText("护眼模式"), when {
                !supported -> activity.desktopText("请在系统显示设置中查看")
                nightLightEnabled() -> activity.desktopText("已开启")
                else -> activity.desktopText("已关闭")
            }))
            body.addView(actionButton(if (supported) activity.desktopText("调整护眼强度和时间") else activity.desktopText("打开显示设置")) {
                handoffFromActivePanel(::openNightLightSettings)
            }, marginTop(12))
        }
    }

    private fun showWifiPanel(anchor: View? = null) {
        showCompactPanel(anchor, activity.desktopText("无线局域网")) { body -> fillWifiPanel(body) }
    }

    private fun fillWifiPanel(body: LinearLayout) {
        val state = DesktopRadioState.wifi(wifiManager)
        body.addView(radioStatusRow(activity.desktopText("无线局域网"), state) { handoffFromActivePanel(::openInternetSettings) })
        body.addView(divider())
        if (state.checked != null) body.addView(infoRow(activity.desktopText("当前网络"), if (state.checked) activity.desktopText("无线局域网已开启") else activity.desktopText("未连接")))
        body.addView(actionButton(activity.desktopText("网络设置…")) { handoffFromActivePanel(::openInternetSettings) })
    }

    private fun showBluetoothPanel(anchor: View? = null) {
        showCompactPanel(anchor, activity.desktopText("蓝牙")) { body -> fillBluetoothPanel(body) }
    }

    private fun fillBluetoothPanel(body: LinearLayout) {
        val state = DesktopRadioState.bluetooth(activity)
        body.addView(radioStatusRow(activity.desktopText("蓝牙"), state) { handoffFromActivePanel(::openBluetoothSettings) })
        body.addView(divider())
        if (state == DesktopRadioState.NearbyPermission) {
            body.addView(actionButton(activity.desktopText("授予附近设备权限")) { handoffFromActivePanel(::ensureBluetoothPermission) })
        } else if (state.checked != null) {
            val count = bondedBluetoothDeviceCount()
            body.addView(infoRow(activity.desktopText("设备"), count?.let { "$it 个已配对设备" } ?: activity.desktopText("无法读取已配对设备")))
        }
        body.addView(actionButton(activity.desktopText("蓝牙设置…")) { handoffFromActivePanel(::openBluetoothSettings) })
    }

    private fun showSoundPanel(anchor: View? = null) {
        showCompactPanel(anchor, activity.desktopText("声音")) { body -> fillSoundPanel(body) }
    }

    private fun fillSoundPanel(body: LinearLayout) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val value = label("媒体音量 ${current * 100 / max}%", 12f, false, Material3Tokens.OnSurfaceVariant)
        body.addView(value)
        val volumeSlider = Slider(activity).apply {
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
        }
        DesktopCapsuleControls.styleCapsuleSlider(volumeSlider)
        body.addView(volumeSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
    }

        private fun showBatteryPanel(anchor: View? = null) {
        showCompactPanel(anchor, activity.desktopText("电池")) { body ->
            val percent = batteryPercent()
            body.addView(label(if (percent >= 0) "$percent%" else "--", 30f, true, Material3Tokens.OnSurface))
            body.addView(infoRow(activity.desktopText("状态"), batteryStatusText()))
            body.addView(infoRow(activity.desktopText("配件电量"), activity.desktopText("由 Android 输入设备与蓝牙系统报告")))
        }
    }

    private fun fillAudioInputPanel(body: LinearLayout) {
        val inputs = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        }.getOrDefault(emptyList())
        if (inputs.isEmpty()) {
            body.addView(label(activity.desktopText("暂无可用输入设备"), 13f, false, Material3Tokens.OnSurfaceVariant))
        } else {
            inputs.forEach { device ->
                body.addView(infoRow(deviceLabel(device), activity.desktopText("输入")))
            }
        }
        body.addView(divider())
        body.addView(actionButton(activity.desktopText("麦克风隐私设置…")) {
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_PRIVACY_SETTINGS))
            }.onFailure {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        })
    }

    private fun audioInputSummary(): String {
        val inputs = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        }.getOrDefault(emptyArray())
        return when (inputs.size) {
            0 -> activity.desktopText("无输入设备")
            1 -> deviceLabel(inputs[0])
            else -> "${inputs.size} 个输入设备"
        }
    }

    private fun deviceLabel(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> activity.desktopText("内置麦克风")
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> activity.desktopText("蓝牙麦克风")
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> activity.desktopText("有线耳麦")
        AudioDeviceInfo.TYPE_USB_DEVICE -> activity.desktopText("USB 音频")
        AudioDeviceInfo.TYPE_USB_HEADSET -> activity.desktopText("USB 耳麦")
        else -> device.productName?.toString()?.takeIf { it.isNotBlank() } ?: activity.desktopText("音频输入")
    }

    /** 夜间/护眼显示是否有系统实现；无实现时回退到显示设置，避免伪造开启状态。 */
    private fun nightLightSupported(): Boolean =
        runCatching {
            activity.packageManager.resolveActivity(
                Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS),
                PackageManager.MATCH_DEFAULT_ONLY,
            )
        }.getOrNull() != null

    private fun nightLightEnabled(): Boolean =
        runCatching {
            Settings.Secure.getInt(activity.contentResolver, "night_display_activated", 0) == 1
        }.getOrDefault(false)

    private fun openNightLightSettings() {
        val intent = if (nightLightSupported()) {
            Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS)
        } else {
            Intent(Settings.ACTION_DISPLAY_SETTINGS)
        }
        runCatching { activity.startActivity(intent) }.onFailure {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun showDateTimePanel(anchor: View? = null) {
        showCompactPanel(anchor, activity.desktopText("日期与时间"), widthDp = 700) { body ->
            // 上游 DmsDashView 自身不含外圈留白，这里统一用 16dp 有效边距，去掉旧的内层重复内缩。
            body.setPadding(dp(16), dp(16), dp(16), dp(16))
            val now = Calendar.getInstance()
            val dash = DmsDashView(
                activity,
                onOpenSettings = { handoffFromActivePanel { callbacks.openSettings() } },
                onOpenWallpaper = { handoffFromActivePanel { callbacks.pickWallpaper() } },
                onTogglePlayback = { liveIsland?.toggleDashMedia() },
                onPrevious = { liveIsland?.previousDashMedia() },
                onNext = { liveIsland?.nextDashMedia() },
                onSeek = { liveIsland?.seekDashMedia(it) },
            )
            dateTimeDashView = dash
            dash.updateMedia(liveIsland?.dashMedia())
            body.addView(dash, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            body.addView(actionButton(activity.desktopText("天气")) {
                handoffFromActivePanel { DesktopWeatherDialog(activity).show() }
            }, marginTop(12))
            if (callbacks.customization().finderShowLunar) {
                body.addView(label(lunarDateText(now.timeInMillis), 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(4))
            }
        }
    }

    /** 顶栏 ticker 每秒调用；仅当日期面板可见时刷新媒体快照，关闭后不做额外轮询。 */
    private fun refreshDashMediaIfVisible() {
        val dash = dateTimeDashView ?: return
        if (activePanelTitle != activity.desktopText("日期与时间") || !dash.isShown) return
        val media = liveIsland?.dashMedia()
        dash.updateMedia(media)
    }
    private fun showNotificationCenter(anchor: View? = null) {
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(activity).contains(activity.packageName)
        val entries = if (listenerEnabled) DesktopNotificationRepository.snapshot() else emptyList()
        showLargePanel(anchor, activity.desktopText("通知中心"), 416) { body ->
            if (!listenerEnabled) {
                body.gravity = Gravity.CENTER_HORIZONTAL
                body.addView(label(activity.desktopText("暂无通知"), 20f, true, Material3Tokens.OnSurface))
                body.addView(label(activity.desktopText("开启通知使用权后，Androiddesktop 会在这里显示当前系统通知。"), 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
                body.addView(actionButton(activity.desktopText("前往设置")) {
                    activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                })
            } else if (entries.isEmpty()) {
                body.gravity = Gravity.CENTER_HORIZONTAL
                body.addView(label(activity.desktopText("暂无通知"), 20f, true, Material3Tokens.OnSurface))
                body.addView(label(activity.desktopText("当前没有可显示的系统通知。"), 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
            } else {
                                entries.take(12).forEach { entry ->
                    val card = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        setPadding(dp(12), dp(11), dp(14), dp(11))
                        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(12))
                        addView(MaterialCardView(activity).apply {
                            radius = dp(2).toFloat()
                            cardElevation = 0f
                            setCardBackgroundColor(Material3Tokens.SurfaceContainerHighest)
                            addView(ImageView(activity).apply {
                                setImageDrawable(
                                    MonochromeIconTint.appIcon(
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
                            val detail = entry.bigText.ifBlank { entry.text }
                            if (detail.isNotBlank()) addView(label(detail, 11.5f, false, Material3Tokens.OnSurfaceVariant), marginTop(3))
                            if (entry.subText.isNotBlank()) {
                                addView(label(entry.subText, 10f, false, Material3Tokens.OnSurfaceVariant), marginTop(3))
                            }
                            val status = buildList {
                                add(android.text.format.DateUtils.getRelativeTimeSpanString(
                                    entry.postedAtMs, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                                ).toString())
                                if (entry.groupKey != null) add(activity.getString(R.string.live_island_group))
                                if (entry.isOngoing) add(activity.getString(R.string.live_island_ongoing))
                            }.joinToString(" · ")
                            addView(label(status, 10f, false, Material3Tokens.OnSurfaceVariant), marginTop(3))
                            if (entry.progressMax > 0 || entry.progressIndeterminate) {
                                addView(android.widget.ProgressBar(
                                    activity,
                                    null,
                                    android.R.attr.progressBarStyleHorizontal,
                                ).apply {
                                    isIndeterminate = entry.progressIndeterminate
                                    max = entry.progressMax.coerceAtLeast(1)
                                    progress = entry.progress.coerceIn(0, max)
                                    progressTintList = ColorStateList.valueOf(Material3Tokens.Primary)
                                    progressBackgroundTintList = ColorStateList.valueOf(
                                        ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 48),
                                    )
                                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply {
                                    topMargin = dp(6)
                                })
                            }
                            val actions = entry.actions.filter { it.title?.toString()?.isNotBlank() == true }.take(3)
                            if (actions.isNotEmpty()) {
                                addView(LinearLayout(activity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    actions.forEachIndexed { index, action ->
                                        addView(actionButton(action.title.toString()) {
                                            val intent = action.actionIntent
                                            if (intent == null) {
                                                DesktopFeedback.show(activity.window.decorView, activity.getString(R.string.live_island_action_unavailable))
                                            } else {
                                                runCatching { intent.send() }.onFailure {
                                                    DesktopFeedback.show(activity.window.decorView, activity.getString(R.string.live_island_open_failed))
                                                }
                                            }
                                        }.apply {
                                            textSize = 11f
                                            minWidth = 0
                                            minimumWidth = 0
                                            maxLines = 1
                                            ellipsize = TextUtils.TruncateAt.END
                                            insetTop = 0
                                            insetBottom = 0
                                            setPadding(dp(4), 0, dp(4), 0)
                                        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                                            if (index > 0) marginStart = dp(4)
                                        })
                                    }
                                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    topMargin = dp(6)
                                })
                            }
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                        if (entry.contentIntent != null) {
                            isClickable = true
                            isFocusable = true
                            background = Material3Tokens.ripple(Material3Tokens.SurfaceContainerHigh, dp(12))
                            setOnClickListener {
                                runCatching { entry.contentIntent.send() }
                                    .onFailure { DesktopFeedback.show(activity.window.decorView, activity.desktopText("通知已失效")) }
                            }
                        }
                    }

                    body.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8)
                    })
                }
            }
        }
    }

    private fun handoffFromActivePanel(action: () -> Unit) {
        topBarPopout.dismiss(animate = false)
        action()
    }

    private fun showControlCenter(anchor: View? = null, expanded: ControlCenterDetail? = null) {
        showLargePanel(anchor, activity.desktopText("控制中心"), 550) { body ->
            val wifi = DesktopRadioState.wifi(wifiManager)
            val bluetooth = DesktopRadioState.bluetooth(activity)
            val darkMode = (activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val nightLightSupported = nightLightSupported()
            val nightLightOn = nightLightSupported && nightLightEnabled()
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / maxVolume
            val brightness = runCatching { Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128) * 100f / 255f
            // 亮度权限请求收进滑块左图标，滑动仅在允许时写系统亮度，否则保留窗口亮度。
            val brightnessControl = DmsPanelCards.controlCenterSlider(
                activity, R.drawable.ic_brightness_24, activity.desktopText("亮度"), brightness,
                onIconClick = if (!Settings.System.canWrite(activity)) {
                    { handoffFromActivePanel(::requestWriteSettings) }
                } else null,
            ) { value, fromUser ->
                if (fromUser) {
                    val next = (value * 255 / 100).coerceIn(1, 255)
                    activity.window.attributes = activity.window.attributes.apply { screenBrightness = next / 255f }
                    liveIsland?.showBrightness(next)
                    if (Settings.System.canWrite(activity)) Settings.System.putInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, next)
                }
            }
            val volumeControl = DmsPanelCards.controlCenterSlider(
                activity, R.drawable.ic_volume_up_24, activity.desktopText("音量"), volume,
            ) { value, fromUser ->
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, value * maxVolume / 100, 0)
                    refreshTopBarState()
                }
            }
            body.addView(DmsPanelCards.sliderPair(activity, brightnessControl, volumeControl))
            // 二列分组：网络 2 片、音频 2 片、显示与主题 2 片；详情在所属分组下就地展开。
            fun toggle(detail: ControlCenterDetail) {
                showControlCenter(expanded = if (expanded == detail) null else detail)
            }
            val networkTiles = listOf(
                DmsPanelCards.TileSpec(
                    R.drawable.ic_wifi_24, activity.desktopText("无线局域网"), wifi.label, wifi.checked == true, compound = wifi.checked != null,
                    onToggle = { handoffFromActivePanel(::openInternetSettings) }, onClick = { toggle(ControlCenterDetail.Wifi) },
                ),
                DmsPanelCards.TileSpec(
                    R.drawable.ic_bluetooth_24, activity.desktopText("蓝牙"), bluetooth.label, bluetooth.checked == true, compound = bluetooth.checked != null,
                    onToggle = if (bluetooth.checked != null) ({ handoffFromActivePanel(::openBluetoothSettings) }) else null,
                    onClick = { toggle(ControlCenterDetail.Bluetooth) },
                ),
            )
            val audioTiles = listOf(
                DmsPanelCards.TileSpec(
                    R.drawable.ic_volume_up_24, activity.desktopText("音频输出"), "媒体音量 ${volume.toInt()}%", volume > 0,
                    onClick = { toggle(ControlCenterDetail.AudioOutput) },
                ),
                DmsPanelCards.TileSpec(
                    R.drawable.ic_mic_24, activity.desktopText("音频输入"), audioInputSummary(), false,
                    onClick = { toggle(ControlCenterDetail.AudioInput) },
                ),
            )
            val displayTiles = listOf(
                DmsPanelCards.TileSpec(
                    R.drawable.ic_night_light_24,
                    if (nightLightSupported) activity.desktopText("护眼模式") else activity.desktopText("显示设置"),
                    active = nightLightOn,
                    compound = false,
                    onClick = { handoffFromActivePanel(::openNightLightSettings) },
                ),
                DmsPanelCards.TileSpec(
                    R.drawable.ic_dark_mode_24, activity.desktopText("深色模式"), active = darkMode, compound = false,
                    onClick = { handoffFromActivePanel { callbacks.toggleTheme() } },
                ),
            )
            body.addView(DmsPanelCards.tileGrid(activity, networkTiles), marginTop(12))
            when (expanded) {
                ControlCenterDetail.Wifi ->
                    body.addView(controlCenterDetailCard(ControlCenterDetail.Wifi) { fillWifiPanel(it) }, marginTop(8))
                ControlCenterDetail.Bluetooth ->
                    body.addView(controlCenterDetailCard(ControlCenterDetail.Bluetooth) { fillBluetoothPanel(it) }, marginTop(8))
                else -> Unit
            }
            body.addView(DmsPanelCards.tileGrid(activity, audioTiles), marginTop(8))
            when (expanded) {
                ControlCenterDetail.AudioOutput ->
                    body.addView(controlCenterDetailCard(ControlCenterDetail.AudioOutput) { fillSoundPanel(it) }, marginTop(8))
                ControlCenterDetail.AudioInput ->
                    body.addView(controlCenterDetailCard(ControlCenterDetail.AudioInput) { fillAudioInputPanel(it) }, marginTop(8))
                else -> Unit
            }
            body.addView(DmsPanelCards.tileGrid(activity, displayTiles), marginTop(8))
        }
    }

    /** 控制中心二列分组下的内联详情卡；复用顶栏独立面板的真实数据填充。 */
    private fun controlCenterDetailCard(
        detail: ControlCenterDetail,
        fill: (LinearLayout) -> Unit,
    ): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(12))
        background = DmsPanelCards.cardBackground(activity)
        addView(label(activity.desktopText(detail.label), 12f, true, Material3Tokens.OnSurfaceVariant))
        fill(this)
    }

    /** 头部「桌面操作」PopupMenu：承载原本 12 个操作磁贴入口，避免面板主体堆叠。 */
    private fun showDesktopActionsMenu(anchor: View?) {
        val target = anchor ?: dmsBarSurface ?: activity.window.decorView
        val items = listOf(
            activity.desktopText("领航工作台") to { handoffFromActivePanel { callbacks.openWorkbench() } },
            activity.desktopText("移动模式") to { handoffFromActivePanel { callbacks.openMobileWorkbench() } },
            activity.desktopText("投屏与显示") to { handoffFromActivePanel { callbacks.showDisplayOutput() } },
            activity.desktopText("通知设置") to { handoffFromActivePanel { activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } },
            activity.desktopText("启动台") to { handoffFromActivePanel { callbacks.showLauncher(false) } },
            activity.desktopText("显示桌面") to { handoffFromActivePanel { callbacks.showDesktop() } },
            activity.desktopText("搜索") to { handoffFromActivePanel { callbacks.showLauncher(true) } },
            activity.desktopText("网络设置") to { handoffFromActivePanel { openInternetSettings() } },
            activity.desktopText("设置") to { handoffFromActivePanel { callbacks.openSettings() } },
            activity.desktopText("工具") to { handoffFromActivePanel { callbacks.openTools() } },
            activity.desktopText("系统性能") to { handoffFromActivePanel { callbacks.openPerformance() } },
            activity.desktopText("核心状态") to { handoffFromActivePanel { callbacks.openCoreSetup() } },
        )
        PopupMenu(activity, target).apply {
            items.forEachIndexed { index, (label, action) ->
                menu.add(0, index, index, label).setOnMenuItemClickListener {
                    action()
                    true
                }
            }
            show()
        }
    }

    fun hasOpenTopBarPanel(): Boolean = topBarPopout.isShowing

    fun dismissTopBarPanel(): Boolean {
        if (!topBarPopout.isShowing) return false
        topBarPopout.dismiss()
        return true
    }

    private fun showCompactPanel(anchor: View?, title: String, widthDp: Int = 360, build: (LinearLayout) -> Unit) {
        showPanel(anchor, title, widthDp, build)
    }

    private fun showLargePanel(anchor: View?, title: String, widthDp: Int, build: (LinearLayout) -> Unit) {
        showPanel(anchor, title, widthDp, build)
    }

    private fun showPanel(anchor: View?, title: String, widthDp: Int, build: (LinearLayout) -> Unit) {
        val barSurface = dmsBarSurface ?: return
        if (anchor != null && topBarPopout.isShowing && activePanelAnchor === anchor && activePanelTitle == title) {
            topBarPopout.dismiss()
            return
        }
        val targetAnchor = anchor ?: activePanelAnchor ?: barSurface
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        build(body)
        val header: View? = if (title == activity.desktopText("日期与时间")) null else if (title == activity.desktopText("控制中心")) FrameLayout(activity).apply {
            setPadding(dp(16), dp(16), dp(16), 0)
            addView(DmsPanelCards.controlCenterHeader(
                activity, DmsPanelCards.deviceDisplayName(activity), DmsPanelCards.sessionUptimeText(activity),
                listOf(
                    DmsPanelCards.HeaderAction(R.drawable.ic_desktop_24, activity.desktopText("桌面操作")) { showDesktopActionsMenu(barSurface) },
                    DmsPanelCards.HeaderAction(R.drawable.ic_settings_24, activity.desktopText("设置")) { handoffFromActivePanel { callbacks.openSettings() } },
                    DmsPanelCards.HeaderAction(R.drawable.ic_close_24, "关闭$title") { dismissTopBarPanel() },
                ),
            ), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        } else LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(4))
            addView(label(title, 16f, true, Material3Tokens.OnSurface).apply { DmsTypography.apply(this, 600) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (title == activity.desktopText("通知中心")) {
                addView(islandIconButton(R.drawable.ic_settings_24, activity.desktopText("通知设置")) {
                    handoffFromActivePanel { activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                })
            }
            addView(islandIconButton(R.drawable.ic_close_24, "关闭$title") { dismissTopBarPanel() })
        }
        val content = LinearLayout(activity).apply {
            tag = "topbar-panel"
            orientation = LinearLayout.VERTICAL
            header?.let { addView(it) }
            addView(ScrollView(activity).apply {
                tag = "topbar-panel-body"
                isVerticalScrollBarEnabled = false
                addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // 传入整个顶栏布局，让 popout 能按锚点所属段解析衔接用的底沿与边界；
        // 全宽模式退化回整条连续面，行为与之前一致。
        topBarPopout.show(dmsBarLayout ?: barSurface, targetAnchor, content, widthDp, dmsBarColor,
            connectedRadiusDp = callbacks.customization().finderConnectedRadiusDp)
        activePanelAnchor = targetAnchor
        activePanelTitle = title
    }

    private fun actionButton(text: String, onClick: () -> Unit): MaterialButton = MaterialButton(activity).apply {
        this.text = text
        isAllCaps = false
        setSingleLine(false)
        minHeight = dp(48)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
    }

    private fun radioStatusRow(name: String, state: DesktopRadioState, onToggle: () -> Unit): View {
        val checked = state.checked ?: return infoRow(name, state.label)
        return LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(state.label, 13f, true, Material3Tokens.OnSurface), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(MaterialSwitch(activity).apply {
                contentDescription = name
                isChecked = checked
                setOnClickListener { onToggle() }
            })
        }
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
        DmsTypography.apply(this, if (bold) 600 else 400)
    }

    private fun marginTop(dpValue: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(dpValue)
    }

    private fun lunarDateText(timeMs: Long): String {
        val calendar = ChineseCalendar().apply { timeInMillis = timeMs }
        val months = arrayOf(activity.desktopText("正月"), activity.desktopText("二月"), activity.desktopText("三月"), activity.desktopText("四月"), activity.desktopText("五月"), activity.desktopText("六月"), activity.desktopText("七月"), activity.desktopText("八月"), activity.desktopText("九月"), activity.desktopText("十月"), activity.desktopText("冬月"), activity.desktopText("腊月"))
        val days = arrayOf(
            activity.desktopText("初一"), activity.desktopText("初二"), activity.desktopText("初三"), activity.desktopText("初四"), activity.desktopText("初五"), activity.desktopText("初六"), activity.desktopText("初七"), activity.desktopText("初八"), activity.desktopText("初九"), activity.desktopText("初十"),
            activity.desktopText("十一"), activity.desktopText("十二"), activity.desktopText("十三"), activity.desktopText("十四"), activity.desktopText("十五"), activity.desktopText("十六"), activity.desktopText("十七"), activity.desktopText("十八"), activity.desktopText("十九"), activity.desktopText("二十"),
            activity.desktopText("廿一"), activity.desktopText("廿二"), activity.desktopText("廿三"), activity.desktopText("廿四"), activity.desktopText("廿五"), activity.desktopText("廿六"), activity.desktopText("廿七"), activity.desktopText("廿八"), activity.desktopText("廿九"), activity.desktopText("三十"),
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
        val intent = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return activity.desktopText("未知")
        return when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> activity.desktopText("正在充电")
            BatteryManager.BATTERY_STATUS_FULL -> activity.desktopText("已充满")
            BatteryManager.BATTERY_STATUS_DISCHARGING -> activity.desktopText("正在使用电池")
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> activity.desktopText("未充电")
            else -> activity.desktopText("未知")
        }
    }

    private fun bondedBluetoothDeviceCount(): Int? = try {
        BluetoothAdapter.getDefaultAdapter()?.bondedDevices?.size
    } catch (_: SecurityException) { null }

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

        /** 运行中应用入口与其它顶栏按钮一致，按胶囊高度取正方形。 */
        private fun runningAppEntryWidthPx(): Int = capsuleHeightPx()

        private fun touchTargetPx(): Int =
            dp(TOP_BAR_BUTTON_HIT_DP)

        private fun topBarEdgeInsetDp(): Int =
            if (compactRunningApps) COMPACT_TOP_BAR_EDGE_INSET_DP else TOP_BAR_EDGE_INSET_DP

        /**
         * 胶囊高度（px）：按屏幕短边的固定比例取，再夹到合理区间。
         * 用短边而非高度，保证横竖屏切换时顶栏粗细一致。
         */
        private fun capsuleHeightPx(): Int {
            return dp(28)
        }

        private companion object {
                const val BLUETOOTH_PERMISSION_REQUEST = 4208
                const val TOP_BAR_MIN_HEIGHT_DP = 56

        /** 顶栏各 Material 表面之间的统一空隙（dp）。 */
        const val TOP_BAR_CAPSULE_GAP_DP = 4

        /** 顶栏整行相对屏幕两端的留白（dp），保证两端胶囊不贴边。 */
        const val TOP_BAR_EDGE_INSET_DP = 12

        /** 顶栏表面内部统一的水平内距（dp）。 */
        const val TOP_BAR_SURFACE_PADDING_DP = 4

        /** 顶栏药丸可见面的高度（dp）：通知正圆的直径与之相同，保证圆与药丸等高。 */
        const val TOP_BAR_FACE_HEIGHT_DP = 28

        const val COMPACT_TOP_BAR_EDGE_INSET_DP = 8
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

        /** 右上独立状态按钮的外轮廓宽高比。 */
        const val TOP_BAR_CAPSULE_WIDTH_RATIO = 1.0f

        /** 胶囊内部按钮的圆角（dp）：保持 12dp 的圆角量级，仅用于非圆形入口的提示文案。 */
        const val TOP_BAR_BUTTON_CORNER_DP = 12

        /** 统一表面内相邻按钮的紧凑间距（dp）。 */
        const val TOP_BAR_BUTTON_SPACING_DP = 4

        /** 临时几何排查开关：true 时打印顶栏按钮实测尺寸到 logcat（tag AdTopBarGeom）。 */
        const val DEBUG_TOPBAR_GEOMETRY = false
        const val MAX_TOP_BAR_RUNNING_APPS = 6
        const val MAX_TOP_BAR_NOTIFICATION_APPS = 4

    }
}
