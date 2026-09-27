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
import android.widget.Toast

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
import eightbitlab.com.blurview.BlurView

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
        fun focusedAppPackage(): String?
        fun focusRunningApp(packageName: String, anchor: View)
        fun resolveAppIcon(app: DesktopApp): Drawable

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
            private var batteryView: MaterialButton? = null
    private var wifiView: MaterialButton? = null
    private var bluetoothView: MaterialButton? = null
    private var soundView: MaterialButton? = null
    private var coreView: MaterialButton? = null
        private var clockView: TextView? = null
        private var runningAppsHost: LinearLayout? = null
    private var runningAppsRegion: View? = null

    private var notificationAppsHost: LinearLayout? = null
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
            setPadding(dp(8), dp(6), dp(8), dp(6))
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
            addView(topBarIconButton(R.drawable.ic_material_apps_24, "应用启动器") { callbacks.showLauncher(false) })
            if (config.workbenchEnabled && !compactPortrait) {
                addView(topBarIconButton(R.drawable.ic_workspace_24, "工作区概览") { callbacks.openWorkbench() })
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

        val leftSlot = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = true
            addView(
                leftCluster,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL),
            )
        }
        systemRow.addView(leftSlot, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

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
        centerLayer.addView(clockView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46), Gravity.CENTER))
        messageIslandView = buildIslandView().also { island ->
            centerLayer.addView(island, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46), Gravity.CENTER))
        }
        centerRegion = centerLayer
        systemRow.addView(centerLayer, LinearLayout.LayoutParams(dp(collapsedCenterWidthDp()), ViewGroup.LayoutParams.MATCH_PARENT))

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
            addView(topBarIconButton(R.drawable.ic_notifications_24, "通知中心") { anchor -> showNotificationCenter(anchor) })
        }
        rightCluster.addView(notificationAppsHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        if (!compactChrome) {
            val healthModules = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (config.finderShowBattery) {
                batteryView = topBarStatusButton(R.drawable.ic_battery_24, "--%", "电池状态") { anchor -> showBatteryPanel(anchor) }.also(healthModules::addView)
            } else {
                batteryView = null
            }
            memoryView = compactHealthLabel("RAM --")
            cpuView = compactHealthLabel("CPU --")
            healthModules.addView(requireNotNull(memoryView))
            healthModules.addView(requireNotNull(cpuView))
            rightCluster.addView(
                healthModules,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = dp(4) },
            )
        } else {
            batteryView = null
            memoryView = null
            cpuView = null
        }

        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (!compactChrome) {
            if (config.finderShowCoreStatus) {
                coreView = topBarIconButton(R.drawable.ic_terminal_24, callbacks.coreStatusDescription()) { callbacks.openCoreSetup() }.also(controls::addView)
            } else {
                coreView = null
            }
            wifiView = topBarIconButton(R.drawable.ic_wifi_24, "无线局域网") { anchor -> showWifiPanel(anchor) }.also(controls::addView)
            bluetoothView = topBarIconButton(R.drawable.ic_bluetooth_24, "蓝牙") { anchor -> showBluetoothPanel(anchor) }.also(controls::addView)
            soundView = topBarIconButton(R.drawable.ic_volume_up_24, "声音") { anchor -> showSoundPanel(anchor) }.also(controls::addView)
            controls.addView(topBarIconButton(R.drawable.ic_speed_24, "系统性能") { callbacks.openPerformance() })
        } else {
            coreView = null
            wifiView = null
            bluetoothView = null
            soundView = null
        }
        controls.addView(topBarIconButton(R.drawable.ic_tune_24, "控制中心") { anchor -> showControlCenter(anchor) })
        rightCluster.addView(
            controls,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = dp(4) },
        )

        val rightSlot = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = true
            addView(
                rightCluster,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL),
            )
        }
        systemRow.addView(rightSlot, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        bar.addView(
            topBarRegion(systemRow, config, fillWidth = true),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )

        lastTopBarAppsSignature = ""
        refreshRunningApps(force = true)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return bar
    }

    private fun topBarRegion(content: View, config: DesktopCustomization, fillWidth: Boolean = false): FrameLayout {
        val blurEnabled = config.finderSurfaceStyle == DesktopSurfaceStyle.Gaussian ||
            config.finderSurfaceStyle == DesktopSurfaceStyle.Acrylic
        val blurRadius = when (config.finderSurfaceStyle) {
            DesktopSurfaceStyle.Acrylic -> config.finderBlurRadiusDp * 1.25f
            else -> config.finderBlurRadiusDp.toFloat()
        }
        val shellRadiusDp = config.finderCornerRadiusDp.coerceIn(18, 24)
        val requestedAlpha = (255 * config.finderOpacityPercent / 100).coerceIn(235, 252)
        var materialColor = when (config.finderSurfaceStyle) {
            DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, (requestedAlpha * 0.94f).toInt().coerceIn(0, 255))
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, (requestedAlpha * 0.96f).toInt().coerceIn(0, 255))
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
            setPadding(dp(3), 0, dp(3), 0)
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
                    if (fillWidth) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }
    private fun refreshRunningApps(force: Boolean = false) {
        val apps = callbacks.runningApps()
        val focusedPackage = callbacks.focusedAppPackage()
        val signature = apps.joinToString("|") { "${it.packageName}:${it.label}:${it.packageName == focusedPackage}" }
        if (!force && signature == lastTopBarAppsSignature) return
        lastTopBarAppsSignature = signature

        val host = runningAppsHost ?: return
        runningAppsRegion?.visibility = if (apps.isEmpty()) View.GONE else View.VISIBLE

        host.removeAllViews()
        apps.take(MAX_TOP_BAR_RUNNING_APPS).forEach { item ->
            host.addView(
                topBarAppIconButton(item, item.packageName == focusedPackage),
                LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(2) },
            )
        }
        if (apps.size > MAX_TOP_BAR_RUNNING_APPS) {
            host.addView(
                label("+${apps.size - MAX_TOP_BAR_RUNNING_APPS}", 10.5f, true, Material3Tokens.OnSurfaceVariant).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "还有 ${apps.size - MAX_TOP_BAR_RUNNING_APPS} 个运行应用"
                    background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 12), dp(12))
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
                icon = runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                    ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24)
                iconTint = null
                iconSize = dp(21)
                iconPadding = 0
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                minimumHeight = 0
                cornerRadius = dp(18)
                backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 8))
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
        icon = callbacks.resolveAppIcon(app)
        iconTint = null
        iconSize = dp(22)
        iconPadding = 0
        insetTop = 0
        insetBottom = 0
        minWidth = 0
        minimumWidth = 0
        minimumHeight = 0
        cornerRadius = dp(12)
        backgroundTintList = ColorStateList.valueOf(
            if (focused) Material3Tokens.SecondaryContainer else ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 26),
        )
        contentDescription = if (focused) "${app.label}，当前焦点" else "切换到 ${app.label}"
        AppMotion.installPressFeedback(this)
                setOnClickListener { callbacks.focusRunningApp(app.packageName, this) }

    }


    private fun topBarIconButton(iconRes: Int, description: String, onClick: (View) -> Unit): MaterialButton =
        MaterialButton(activity).apply {
            text = ""
            icon = ContextCompat.getDrawable(activity, iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurface)
            iconSize = dp(21)
            iconPadding = 0
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minimumWidth = 0
            minimumHeight = 0
            cornerRadius = dp(18)
            backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 20))
            contentDescription = description
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(2) }
        }

    private fun topBarStatusButton(iconRes: Int, value: String, description: String, onClick: (View) -> Unit): MaterialButton =
        MaterialButton(activity).apply {
            text = value
            textSize = 11.5f
            isAllCaps = false
            icon = ContextCompat.getDrawable(activity, iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurface)
            iconSize = dp(19)
            iconPadding = dp(4)
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minimumWidth = 0
            minimumHeight = 0
            cornerRadius = dp(18)
            setTextColor(Material3Tokens.OnSurface)
            backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 20))
            contentDescription = description
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(2) }
        }

        private fun compactHealthLabel(initial: String): TextView = label(initial, 10.5f, true, Material3Tokens.OnSurface).apply {
        gravity = Gravity.CENTER
        minWidth = dp(62)
        setPadding(dp(8), 0, dp(8), 0)
        background = Material3Tokens.ripple(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 18), dp(18))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(2) }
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
        val battery = batteryPercent()
        batteryView?.apply {
            text = if (battery >= 0) "$battery%" else "--%"
            contentDescription = if (battery >= 0) "电池 $battery%，${batteryStatusText()}" else "电池状态未知"
        }

        val wifiEnabled = wifiManager.isWifiEnabled
        wifiView?.apply {
            text = ""
            alpha = if (wifiEnabled) 1f else 0.46f
            contentDescription = if (wifiEnabled) "无线局域网，已开启" else "无线局域网，已关闭"
        }
        val btEnabled = bluetoothEnabled()
        bluetoothView?.apply {
            text = ""
            alpha = if (btEnabled) 1f else 0.46f
            contentDescription = if (btEnabled) "蓝牙，已开启" else "蓝牙，已关闭"
        }
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        soundView?.apply {
            text = ""
            icon = ContextCompat.getDrawable(activity, if (current > 0) R.drawable.ic_volume_up_24 else R.drawable.ic_volume_off_24)
            contentDescription = if (current > 0) "声音，媒体音量已开启" else "声音，静音"
        }
        coreView?.apply {
            text = ""
            contentDescription = callbacks.coreStatusDescription()
            alpha = if (callbacks.coreStatusLabel().contains("✓")) 1f else 0.64f
        }
                clockView?.text = buildClockText()
        refreshRunningApps()
        memoryView?.text = "RAM ${memoryPercent()}%"
        cpuView?.text = "CPU ${cpuPercent()}%"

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
            runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24),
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
            runCatching { activity.packageManager.getApplicationIcon(controller.packageName) }.getOrNull()
                ?: ContextCompat.getDrawable(activity, R.drawable.ic_music_note_24),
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
                                    runCatching { activity.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                                        ?: ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24),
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
                                    .onFailure { Toast.makeText(activity, "通知已失效", Toast.LENGTH_SHORT).show() }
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
                Triple("启动台", R.drawable.ic_material_apps_24, { handoffFromActivePanel { callbacks.showLauncher(false) } }),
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
            body.addView(label("组件可在桌面拖动；长按组件可移除。", 11f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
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
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurface)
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

        private companion object {
                const val BLUETOOTH_PERMISSION_REQUEST = 4208
                const val TOP_BAR_MIN_HEIGHT_DP = 56
        const val MAX_TOP_BAR_RUNNING_APPS = 6
        const val MAX_TOP_BAR_NOTIFICATION_APPS = 4
        const val CENTER_TIME_WIDTH_DP = 190
        const val CENTER_ISLAND_WIDTH_DP = 420

    }
}
