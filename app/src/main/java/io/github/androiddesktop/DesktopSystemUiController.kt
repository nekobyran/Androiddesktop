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
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView

import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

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
        fun showLauncher(focusSearch: Boolean)

        fun showDesktop()
                fun openSettings()
        fun openCoreSetup()
        fun openTools()
        fun openWorkbench()

        fun openPerformance()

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
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L
    private var lastTopBarAppsSignature = ""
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
        val launcherWorkspace = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(topBarIconButton(R.drawable.ic_launchpad_rocket_24, "应用启动器", leftCapsuleOnColor) { callbacks.showLauncher(false) })
            if (config.workbenchEnabled && !compactPortrait) {
                addView(topBarIconButton(R.drawable.ic_workspace_24, "工作区概览", leftCapsuleOnColor) { callbacks.openWorkbench() })
            }
        }
        leftCluster.addView(launcherWorkspace, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        runningAppsHost = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            contentDescription = "运行中的应用"
        }
        if (!compactChrome) {
            runningAppsRegion = runningAppsHost
            leftCluster.addView(
                runningAppsHost,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = dp(6) },
            )
        } else {
            runningAppsRegion = null
        }

        // 顶栏采用“多段独立胶囊”：左侧应用胶囊、中央时钟胶囊、右侧状态/操作胶囊各自独立成面，
        // 胶囊之间的空隙直接透出桌面（壁纸或启动台背景）。这里用「弹性空隙 + 固定空隙」的线性行排布，
        // 不再把整行塞进同一个填充宽度的表面里（那会退化成一条通栏任务栏）。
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
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(config.finderCornerRadiusDp))
            AppMotion.installPressFeedback(this)
            setOnClickListener { showDateTimePanel(this) }
        }
        // 中央时钟的宽度必须给足：WRAP_CONTENT 会按占位串 "--:--" 测量，随后 setText 换成
        // 真实时间时文字比内容区更宽而溢出，表现为"时钟偏右"。这里用固定宽度 + 居中，
        // 让任意时间格式（HH:mm / HH:mm:ss）都稳定居中。
        centerLayer.addView(clockView, FrameLayout.LayoutParams(dp(CENTER_TIME_WIDTH_DP), dp(46), Gravity.CENTER))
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
            centerLayer.addView(island, FrameLayout.LayoutParams(dp(CENTER_ISLAND_WIDTH_DP), dp(46), Gravity.CENTER))
        }
        centerRegion = centerLayer

        // 左端：应用胶囊（启动台 / 工作区 / 运行中的应用）。
        val capsuleHeight = capsuleHeightPx()
        val capsuleLp = { width: Int ->
            LinearLayout.LayoutParams(width, capsuleHeight).apply { gravity = Gravity.CENTER_VERTICAL }
        }
        systemRow.addView(
            topBarRegion(leftSlotHost, config, Material3Tokens.PrimaryContainer),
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
        // 操作按钮单独成一枚胶囊，与右侧通知胶囊之间留出可见空隙。
        systemRow.addView(fixedSpacer(TOP_BAR_CAPSULE_GAP_DP), LinearLayout.LayoutParams(dp(TOP_BAR_CAPSULE_GAP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        systemRow.addView(topBarRegion(controls, config, Material3Tokens.SecondaryContainer), capsuleLp(ViewGroup.LayoutParams.WRAP_CONTENT))

        // 右端最外侧：通知 / 托盘区。对照参考，它是与操作区分开的一枚独立胶囊。
        systemRow.addView(fixedSpacer(TOP_BAR_CAPSULE_GAP_DP), LinearLayout.LayoutParams(dp(TOP_BAR_CAPSULE_GAP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        systemRow.addView(topBarRegion(rightCluster, config, Material3Tokens.TertiaryContainer), capsuleLp(ViewGroup.LayoutParams.WRAP_CONTENT))

        bar.addView(
            systemRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER).apply {
                marginStart = dp(TOP_BAR_EDGE_INSET_DP)
                marginEnd = dp(TOP_BAR_EDGE_INSET_DP)
            },
        )

        // 中央时钟：对照 niri 参考，时钟是直接落在壁纸上的裸文字，不套胶囊背景。
        // 它被放在 bar 的独立居中覆盖层里，而不是 systemRow 里——因为 systemRow 用
        // 等权重弹性空隙时，中央块的"居中"只在左右两侧总宽相等时才成立；实测左右
        // 胶囊宽度差别很大，时钟会明显偏左/偏右。这里用 FrameLayout 的 Gravity.CENTER
        // 保证无论两端胶囊多宽，时钟都精确居中。
        //
        // 注意：bar 自身的左右 padding 由 MainActivity.applyDesktopSafeInsets() 覆写成
        // desktopSafeInsets.left/right。FrameLayout 的子节点用 MATCH_PARENT 时宽度取的是
        // 父的「内容区」（已扣 padding），Gravity.CENTER 也按内容区居中，于是时钟会跟着
        // 安全区一起偏移——实测右侧 padding 为 0 而左侧为 127px 时，时钟整整偏右 64px。
        // 参考里的时钟是相对整屏居中的，不该被安全区推开，所以这里用负 margin 把 bar 的
        // 左右 padding 抵消掉，让覆盖层始终铺满 bar 的完整宽度。
        val centerLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            capsuleHeight,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply {
            topMargin = dp(4) + (dp(TOP_BAR_MIN_HEIGHT_DP) - dp(4) * 2 - capsuleHeight).coerceAtLeast(0) / 2
        }
        syncCenterLayerInsets(bar, centerLayer, centerLp)
        bar.addView(centerLayer, centerLp)
        // bar 的 padding 是构建之后才被覆写的，这里在每次布局变化后重新同步一次负 margin，
        // 保证时钟在任何 inset 组合下都相对整屏居中。
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncCenterLayerInsets(bar, centerLayer, centerLayer.layoutParams as? FrameLayout.LayoutParams)
        }
        centerSlotHost = centerLayer

        lastTopBarAppsSignature = ""
        refreshRunningApps(force = true)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return bar
    }

    /**
     * 把 [centerLayer] 的左右外边距设为父容器 padding 的负值，抵消父容器的左右内缩。
     *
     * FrameLayout 给 MATCH_PARENT 子节点分配的宽度是父的「内容区」（已经扣掉 padding），
     * 并且 Gravity.CENTER_HORIZONTAL 也是相对内容区居中。顶栏的左右 padding 会被
     * MainActivity 覆写成 desktopSafeInsets.left/right（实测一侧 127px、另一侧 0），
     * 于是时钟会整体偏右 64px。这里用负 margin 把覆盖层撑回父容器的完整宽度，
     * 让它始终相对整屏居中。
     */
    private fun syncCenterLayerInsets(
        parent: View,
        layer: View,
        lp: FrameLayout.LayoutParams?,
    ) {
        lp ?: return
        val targetLeft = -parent.paddingLeft
        val targetRight = -parent.paddingRight
        if (lp.leftMargin == targetLeft && lp.rightMargin == targetRight) return
        lp.leftMargin = targetLeft
        lp.rightMargin = targetRight
        layer.layoutParams = lp
    }

    /**
     * 生成一枚顶栏胶囊。高度由 [capsuleHeightPx] 决定（对照参考的细条比例），
     * 圆角取"全圆角 pill"＝高度的一半，配合参考里"大圆角"的观感。
     */
    private fun topBarRegion(
        content: View,
        config: DesktopCustomization,
        accent: Int? = null,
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
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, (requestedAlpha * 0.96f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
            DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerHigh
        }
        // 对照参考：每枚胶囊带自己的容器色（左侧偏紫、状态偏绿、文字药丸偏红等），
        // 而不是整条统一底色。accent 由 Material3Tokens 的 *Container 令牌提供，
        // 保持与主题一致；透明度随用户设置的不透明度百分比缩放。
        if (accent != null) {
            val accentAlpha = (requestedAlpha * 0.92f).toInt().coerceIn(0, 255)
            materialColor = ColorUtils.setAlphaComponent(accent, accentAlpha)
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
            setPadding(dp(6), 0, dp(6), 0)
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
        val signature = apps.joinToString("|") { "${it.instanceKey}:${it.label}:${it.instanceKey == focusedIdentity}" }
        if (!force && signature == lastTopBarAppsSignature) return
        lastTopBarAppsSignature = signature

        val host = runningAppsHost ?: return
        runningAppsRegion?.visibility = if (apps.isEmpty()) View.GONE else View.VISIBLE

        host.removeAllViews()
        apps.take(MAX_TOP_BAR_RUNNING_APPS).forEach { item ->
            host.addView(
                topBarAppIconButton(item, item.instanceKey == focusedIdentity),
                LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(2) },
            )
        }
        if (apps.size > MAX_TOP_BAR_RUNNING_APPS) {
            host.addView(
                label("+${apps.size - MAX_TOP_BAR_RUNNING_APPS}", 10.5f, true, leftCapsuleOnColor).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "还有 ${apps.size - MAX_TOP_BAR_RUNNING_APPS} 个运行应用"
                    background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(leftCapsuleOnColor, 16), dp(12))
                    setOnClickListener { callbacks.openWorkbench() }
                },
                LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(2) },
            )
        }
    }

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
            }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(1) })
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

    private fun topBarAppIconButton(app: DesktopApp, focused: Boolean): MaterialButton = MaterialButton(activity).apply {
        text = ""
        // 纯色模式直接用左胶囊（PrimaryContainer）的内容色渲染渐变，避免 iconTint 把渐变重新压成单色。
        icon = callbacks.resolveAppIcon(app, leftCapsuleOnColor)
        iconTint = null
        iconSize = dp(22)
        iconPadding = 0
        insetTop = 0
        insetBottom = 0
        minWidth = 0
        minimumWidth = 0
        minimumHeight = 0
        cornerRadius = dp(12)
        // 胶囊内部只用本层级的内容色做深浅变化：选中＝更实、未选中＝更淡。
        backgroundTintList = ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(leftCapsuleOnColor, if (focused) 40 else 16),
        )
        contentDescription = if (focused) "${app.label}，当前焦点" else "切换到 ${app.label}"
        tag = "topbar-running-${app.instanceKey}"
        AppMotion.installPressFeedback(this)
                setOnClickListener { callbacks.focusRunningApp(app.instanceKey, this) }

    }


    /**
     * 三枚胶囊的内容色。顶栏是「左=PrimaryContainer / 中=SurfaceContainerHigh（时钟与通知岛）/
     * 操作=SecondaryContainer / 右=TertiaryContainer」的多层级面，按 Material 3 的配对规则，
     * 每个容器里的图标、文字、底衬都必须取配对的内容色，否则三个胶囊的图标会全挤在同一个
     * `OnSurface` 上，看起来只有底色在分层、内容没分层。
     */
    private val leftCapsuleOnColor: Int get() = Material3Tokens.OnPrimaryContainer
    private val controlsCapsuleOnColor: Int get() = Material3Tokens.OnSecondaryContainer
    private val rightCapsuleOnColor: Int get() = Material3Tokens.OnTertiaryContainer

    /**
     * 启动台火箭图标自带浅灰圆形底色，单色 tint 会把底色和火箭压成一整块，
     * 因此这些入口对它跳过 tint（返回 null 即不染色），其余图标保持原样。
     */
    private fun entryIconTint(iconRes: Int, tint: Int): ColorStateList? =
        if (iconRes == R.drawable.ic_launchpad_rocket_24) null else ColorStateList.valueOf(tint)

    /**
     * 顶栏图标按钮。
     *
     * 用 FrameLayout + ImageView 手工组装，而不是 MaterialButton：MaterialButton 的
     * inset / iconGravity / minWidth 会在细条胶囊（约 24~30dp 高）里把图标挤出背景、
     * 造成"图标被遮挡/切一半"。这里显式把图标居中在圆形底上，几何完全可控。
     *
     * 底为**正圆**：按钮宽度＝胶囊高度（[TOP_BAR_BUTTON_WIDTH_RATIO] = 1.0），
     * 圆角取高度的一半（半径＝高度/2），任意胶囊高度下都恰好是内切圆而非圆角矩形。
     * 点击区用 [expandTouchTargetToMinimum] 扩到 48dp，满足 Material 3 最小触达尺寸。
     *
     * [contentColor] 是**所在容器的内容色**：按 Material 3 规则，容器 `X Container` 里的图标
     * 必须用 `On X Container`，图标底衬取同一内容色的低透明度（同一层级内的深浅变化），
     * 这样左/中/右三个胶囊各自的图标才是各自的层级色，而不是全顶栏一个 `OnSurface`。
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
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(contentColor, 24),
                surfaceRadius,
            )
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
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(contentColor, 24),
                surfaceRadius,
            )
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
        val collapsedWidth = dp(collapsedCenterWidthDp())
        val current = region.layoutParams?.width?.takeIf { it > 0 } ?: collapsedWidth
        val widthBudget = (activity.resources.displayMetrics.widthPixels * 0.46f).toInt().coerceAtLeast(collapsedWidth)
        val target = if (expanded) minOf(dp(CENTER_ISLAND_WIDTH_DP), widthBudget) else collapsedWidth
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
                region.layoutParams = region.layoutParams.apply { width = animator.animatedValue as Int }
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
                                                                body.addView(actionButton("允许修改系统设置以控制真实亮度") { handoffFromActivePanel { requestWriteSettings() } })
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


    private fun actionButton(text: String, onClick: () -> Unit): View = MaterialButton(activity).apply {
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
            return dp(targetDp)
        }

        private companion object {
                const val BLUETOOTH_PERMISSION_REQUEST = 4208
                const val TOP_BAR_MIN_HEIGHT_DP = 56

        /** 顶栏各独立胶囊之间的可见空隙（dp）。 */
        const val TOP_BAR_CAPSULE_GAP_DP = 10

        /** 顶栏整行相对屏幕两端的留白（dp），保证两端胶囊不贴边。 */
        const val TOP_BAR_EDGE_INSET_DP = 14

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

        /** 胶囊内部相邻小按钮之间的间距（dp）：留出可见缝隙，避免按钮连成一整块。 */
        const val TOP_BAR_BUTTON_SPACING_DP = 6

        /** 临时几何排查开关：true 时打印顶栏按钮实测尺寸到 logcat（tag AdTopBarGeom）。 */
        const val DEBUG_TOPBAR_GEOMETRY = true
        const val MAX_TOP_BAR_RUNNING_APPS = 6
        const val MAX_TOP_BAR_NOTIFICATION_APPS = 4
        const val CENTER_TIME_WIDTH_DP = 190
        const val CENTER_ISLAND_WIDTH_DP = 420

    }
}
