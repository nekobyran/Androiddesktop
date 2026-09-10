package io.github.androiddesktop

import android.Manifest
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
import android.graphics.drawable.ColorDrawable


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
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View

import android.view.ViewGroup

import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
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
 * VoyageOS-inspired desktop system chrome backed by Android's real platform state.
 * This class owns presentation/platform integration only; desktop/window state stays in MainActivity/Rust core.
 */
class DesktopSystemUiController(
    private val activity: Activity,
    private val callbacks: Callbacks,
    private val blurTarget: BlurTarget,
) {
    interface Callbacks {
                fun activeAppTitle(): String
                fun runningAppCount(): Int
        fun runningApps(): List<DesktopApp>
        fun focusedAppPackage(): String?
                fun focusRunningApp(packageName: String, anchor: View)

        fun resolveAppIcon(app: DesktopApp): android.graphics.drawable.Drawable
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
    private val activityManager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val mediaSessionManager = activity.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val notificationListenerComponent = ComponentName(activity, DesktopNotificationListenerService::class.java)
    private val wifiManager = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        private var batteryView: TextView? = null
    private var wifiView: TextView? = null
    private var bluetoothView: TextView? = null
        private var soundView: TextView? = null
    private var coreView: TextView? = null
    private var clockView: TextView? = null
    private var runningAppsRow: LinearLayout? = null
    private var notificationPreviewRow: LinearLayout? = null
    private var lastRunningAppsKey = ""
    private var lastNotificationPreviewKey = ""
    private var lastCpuTotal = 0L
    private var lastCpuIdle = 0L
    private var lastCpuPercent = -1
        private var messageIslandView: TextView? = null
        private var messageIslandEntry: DesktopNotificationRepository.Entry? = null
    private var mediaIslandController: MediaController? = null
                private var lastIslandNotificationRevision = 0L


    private var islandHideRunnable: Runnable? = null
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
    }

    fun buildTopBar(): View {
        disposed = false
        val config = callbacks.customization()
        val sectionRadius = dp(config.finderCornerRadiusDp)
        val blurEnabled = config.finderSurfaceStyle == DesktopSurfaceStyle.Gaussian || config.finderSurfaceStyle == DesktopSurfaceStyle.Acrylic
        val blurRadius = when (config.finderSurfaceStyle) {
            DesktopSurfaceStyle.Acrylic -> config.finderBlurRadiusDp * 1.35f
            else -> config.finderBlurRadiusDp.toFloat()
        }
        val sectionOverlayColor = when (config.finderSurfaceStyle) {
            DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 118)
            DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 148)
            DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
            DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerHigh
        }
        val bar = FrameLayout(activity).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setBackgroundColor(Color.TRANSPARENT)
            elevation = 0f
            clipChildren = false
            clipToPadding = false
            contentDescription = "桌面顶栏"
        }
        val sections = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        bar.addView(sections, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fun cardContent(orientationValue: Int): LinearLayout = LinearLayout(activity).apply {
            orientation = orientationValue
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(5), dp(2), dp(5), dp(2))
            setBackgroundColor(Color.TRANSPARENT)
        }

        fun surfaceCard(content: View, fillWidth: Boolean = false): BlurView = BlurView(activity).apply {
            clipToOutline = true
            clipChildren = true
            clipToPadding = false
            background = Material3Tokens.surface(Color.TRANSPARENT, sectionRadius)
            val controller = setupWith(blurTarget)
                .setOverlayColor(sectionOverlayColor)
                .setBlurEnabled(blurEnabled)
            if (blurEnabled) controller.setBlurRadius(blurRadius)
            addView(
                content,
                FrameLayout.LayoutParams(
                    if (fillWidth) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        val leftZone = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            clipChildren = true
            clipToPadding = false
            contentDescription = "顶栏左段"
        }
        val launcherActions = cardContent(LinearLayout.HORIZONTAL).apply {
            addView(iconActionButton(R.drawable.ic_material_apps_24, "启动台") { callbacks.showLauncher(false) })
            addView(iconActionButton(R.drawable.ic_desktop_24, "领航工作台") { callbacks.openWorkbench() })
            if (config.finderShowCoreStatus) {
                coreView = iconActionButton(R.drawable.ic_tune_24, callbacks.coreStatusDescription()) { callbacks.openCoreSetup() }.also(::addView)
            } else {
                coreView = null
            }
        }
        leftZone.addView(
            surfaceCard(launcherActions),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(6)
            },
        )
        runningAppsRow = cardContent(LinearLayout.HORIZONTAL).apply {
            contentDescription = "运行中的应用"
        }
        leftZone.addView(
            surfaceCard(requireNotNull(runningAppsRow), fillWidth = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
        )
        sections.addView(leftZone, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) })

        val centerLayer = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = "顶栏中段"
            setBackgroundColor(Color.TRANSPARENT)
        }
        clockView = label("--:--", 15f, true, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            contentDescription = "居中时间"
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { showDateTimePanel(this) }
        }
        centerLayer.addView(clockView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        messageIslandView = label("", 13f, true, Material3Tokens.OnSurface).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(44)
            setPadding(dp(16), dp(7), dp(16), dp(7))
            background = Material3Tokens.surface(ColorUtils.setAlphaComponent(Material3Tokens.SecondaryContainer, 224), sectionRadius)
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
                if (messageIslandEntry == null && controller != null) showMediaIslandPanel(this, controller) else showNotificationCenter(this)
                true
            }
        }
        centerLayer.addView(messageIslandView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        sections.addView(
            surfaceCard(centerLayer, fillWidth = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.72f).apply {
                marginStart = dp(2)
                marginEnd = dp(8)
            },
        )

        val rightZone = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            clipChildren = true
            clipToPadding = false
            contentDescription = "顶栏右段"
        }
        notificationPreviewRow = cardContent(LinearLayout.HORIZONTAL).apply {
            contentDescription = "通知中心，显示最近有消息的应用"
            isClickable = true
            isFocusable = true
            setOnClickListener { showNotificationCenter(this) }
        }
        rightZone.addView(
            surfaceCard(requireNotNull(notificationPreviewRow)),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = dp(6) },
        )

        if (config.finderShowBattery) {
            batteryView = label("电量 -- · CPU -- · RAM --", 10.5f, true, Material3Tokens.OnSurface).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = Material3Tokens.ripple(Color.TRANSPARENT, sectionRadius)
                contentDescription = "电量、CPU 与内存占用"
                setOnClickListener { callbacks.openPerformance() }
            }
            rightZone.addView(
                surfaceCard(requireNotNull(batteryView)),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = dp(6) },
            )
        } else {
            batteryView = null
        }

        val actionCard = cardContent(LinearLayout.HORIZONTAL)
        wifiView = iconActionButton(R.drawable.ic_wifi_24, "无线局域网") { anchor -> showWifiPanel(anchor) }.also(actionCard::addView)
        bluetoothView = iconActionButton(R.drawable.ic_bluetooth_24, "蓝牙") { anchor -> showBluetoothPanel(anchor) }.also(actionCard::addView)
        soundView = iconActionButton(R.drawable.ic_volume_up_24, "声音") { anchor -> showSoundPanel(anchor) }.also(actionCard::addView)
        actionCard.addView(iconActionButton(R.drawable.ic_tune_24, "控制中心") { anchor -> showControlCenter(anchor) })
        rightZone.addView(surfaceCard(actionCard), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sections.addView(rightZone, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.28f))

        refreshRunningApps()
        refreshNotificationPreview()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return bar
    }
    fun installDesktopContextMenu(target: View) {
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
        target.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    desktopPointerX = event.x
                    desktopPointerY = event.y
                    Log.d("AndroiddesktopActionMenu", "desktop touchDown x=${event.x} y=${event.y}")
                }
                MotionEvent.ACTION_MOVE -> {
                    desktopPointerX = event.x
                    desktopPointerY = event.y
                }
            }
            false
        }
        target.setOnLongClickListener {
            val x = desktopPointerX.takeIf { it.isFinite() } ?: target.width * 0.5f
            val y = desktopPointerY.takeIf { it.isFinite() } ?: target.height * 0.5f
            Log.i("AndroiddesktopActionMenu", "desktop longPress x=$x y=$y target=${target.width}x${target.height}")
            showDesktopMenu(target, x, y)
            true
        }
        target.setOnContextClickListener {
            val x = desktopPointerX.takeIf { it.isFinite() } ?: target.width * 0.5f
            val y = desktopPointerY.takeIf { it.isFinite() } ?: target.height * 0.5f
            Log.i("AndroiddesktopActionMenu", "desktop contextClick x=$x y=$y target=${target.width}x${target.height}")
            showDesktopMenu(target, x, y)
            true
        }
    }

        private fun refreshTopBarState() {
        val battery = batteryPercent()
        val cpu = cpuPercent()
        val memory = memoryPercent()
        batteryView?.apply {
            text = buildString {
                append(if (battery >= 0) "电量 $battery%" else "电量 --")
                append(" · CPU ")
                append(if (cpu >= 0) "$cpu%" else "--")
                append(" · RAM ")
                append(if (memory >= 0) "$memory%" else "--")
            }
            contentDescription = text
        }

        wifiView?.contentDescription = if (wifiManager.isWifiEnabled) "无线局域网已开启" else "无线局域网已关闭"
        bluetoothView?.contentDescription = if (bluetoothEnabled()) "蓝牙已开启" else "蓝牙已关闭"
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        soundView?.contentDescription = if (current > 0) "声音" else "静音"
        coreView?.contentDescription = callbacks.coreStatusDescription()
        clockView?.text = buildClockText()
        refreshRunningApps()
        refreshNotificationPreview()

        val islandConfig = callbacks.customization()
        val latest = DesktopNotificationRepository.snapshot().firstOrNull { entry ->
            !islandConfig.finderIslandAllowlistEnabled || entry.packageName in islandConfig.finderIslandAllowedPackages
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
    private fun animateClockToIsland(island: View) {
        val clock = clockView
        island.animate().cancel()
        clock?.animate()?.cancel()
        if (AppMotion.reducedMotion(activity)) {
            clock?.apply {
                visibility = View.GONE
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
            }
            island.visibility = View.VISIBLE
            island.alpha = 1f
            island.scaleX = 1f
            island.scaleY = 1f
            return
        }
        island.visibility = View.VISIBLE
        island.alpha = 0f
        island.scaleX = 0.92f
        island.scaleY = 0.92f
        clock?.apply {
            visibility = View.VISIBLE
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            animate()
                .alpha(0f)
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(150L)
                .setInterpolator(MotionTokens.EaseInOut)
                .withEndAction {
                    visibility = View.GONE
                    alpha = 1f
                    scaleX = 1f
                    scaleY = 1f
                }
                .start()
        }
        island.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(190L)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }
    private fun showMessageIsland(entry: DesktopNotificationRepository.Entry) {
        Log.i("AndroiddesktopIsland", "show package=${entry.packageName} revision=${entry.revision}")
                val island = messageIslandView ?: return
        messageIslandEntry = entry
        mediaIslandController = null
        islandHideRunnable?.let(handler::removeCallbacks)
        val detail = entry.text.trim().takeIf { it.isNotBlank() }
        island.text = buildString {
            append(entry.appLabel)
            append(" · ")
            append(entry.title)
            if (detail != null && detail != entry.title) {
                append("  ")
                append(detail)
            }
        }
        animateClockToIsland(island)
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
        island.text = buildString {
            append(if (playing) "播放 · " else "暂停 · ")
            append(title)
            if (artist != null) {
                append("  ·  ")
                append(artist)
            }
        }
        island.contentDescription = "媒体控制，点击播放或暂停，长按打开完整媒体控制"
        if (island.visibility != View.VISIBLE) animateClockToIsland(island)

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
            clockView?.apply { visibility = View.VISIBLE; alpha = 1f }
            return
        }
        island.animate().cancel()
        island.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(140L)
            .withEndAction {
                if (messageIslandEntry == null && mediaIslandController == null) {
                    island.visibility = View.GONE
                    island.scaleX = 1f
                    island.scaleY = 1f
                    clockView?.apply {
                        visibility = View.VISIBLE
                        alpha = 0f
                        animate().alpha(1f).setDuration(AppMotion.duration(activity, 160L)).start()
                    }
                }
            }
            .start()
    }

        private fun hideMessageIsland() {
        islandHideRunnable?.let(handler::removeCallbacks)
        islandHideRunnable = null
        messageIslandEntry = null
        val island = messageIslandView
        if (island == null || island.visibility != View.VISIBLE) {
            refreshMediaIsland()
            if (mediaIslandController == null) clockView?.apply { visibility = View.VISIBLE; alpha = 1f }
            return
        }
        island.animate().cancel()
        island.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(140L)
            .withEndAction {
                island.visibility = View.GONE
                island.scaleX = 1f
                island.scaleY = 1f
                refreshMediaIsland()
                if (mediaIslandController == null) clockView?.apply {
                    visibility = View.VISIBLE
                    alpha = 0f
                    animate().alpha(1f).setDuration(AppMotion.duration(activity, 160L)).start()
                }
            }
            .start()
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
            body.addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    addView(notificationCenterOption(R.drawable.ic_notifications_24, "通知使用权", listenerEnabled) {
                        activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(notificationCenterOption(R.drawable.ic_material_apps_24, "上岛应用", callbacks.customization().finderIslandAllowlistEnabled) {
                        callbacks.openSettings()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(notificationCenterOption(R.drawable.ic_tune_24, "通知设置", false) {
                        activity.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                        )
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )

            if (!listenerEnabled) {
                body.gravity = Gravity.CENTER_HORIZONTAL
                body.addView(label("暂无通知", 20f, true, Material3Tokens.OnSurface), marginTop(12))
                body.addView(label("开启通知使用权后，Androiddesktop 会在这里显示当前系统通知。", 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
            } else if (entries.isEmpty()) {
                body.gravity = Gravity.CENTER_HORIZONTAL
                body.addView(label("暂无通知", 20f, true, Material3Tokens.OnSurface), marginTop(12))
                body.addView(label("当前没有可显示的系统通知。", 12f, false, Material3Tokens.OnSurfaceVariant), marginTop(8))
            } else {
                entries.take(12).forEach { entry ->
                    val card = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(12), dp(10), dp(14), dp(10))
                        background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(14))
                        addView(notificationAppIcon(entry.packageName, entry.appLabel), LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                            marginEnd = dp(10)
                        })
                        addView(LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(label(entry.appLabel, 10.5f, true, Material3Tokens.Primary))
                            addView(label(entry.title, 13f, true, Material3Tokens.OnSurface), marginTop(3))
                            if (entry.text.isNotBlank()) addView(label(entry.text, 11.5f, false, Material3Tokens.OnSurfaceVariant), marginTop(3))
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        if (entry.contentIntent != null) {
                            isClickable = true
                            isFocusable = true
                            background = Material3Tokens.ripple(Material3Tokens.SurfaceContainer, dp(14))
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

    private fun notificationCenterOption(iconRes: Int, text: String, active: Boolean, onClick: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = true
            contentDescription = text
            setPadding(dp(4), dp(4), dp(4), dp(6))
            val iconButton = MaterialButton(activity).apply {
                this.text = ""
                icon = ContextCompat.getDrawable(activity, iconRes)
                iconTint = ColorStateList.valueOf(if (active) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurface)
                iconSize = dp(24)
                iconPadding = 0
                minWidth = dp(56)
                minimumWidth = dp(56)
                minHeight = dp(56)
                minimumHeight = dp(56)
                insetTop = 0
                insetBottom = 0
                cornerRadius = dp(28)
                backgroundTintList = ColorStateList.valueOf(
                    if (active) Material3Tokens.SecondaryContainer else Material3Tokens.SurfaceContainerHighest
                )
                rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 30))
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(iconButton, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(label(text, 10.5f, active, Material3Tokens.OnSurface).apply {
                gravity = Gravity.CENTER
                maxLines = 1
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            })
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }
    private fun showControlCenter(anchor: View? = null) {
        showLargePanel(anchor, "控制中心", 420) { body ->
            body.addView(infoRow(SimpleDateFormat("M月d日 EEEE", Locale.getDefault()).format(Date()), "电量 ${batteryPercent().coerceAtLeast(0)}%"))
            val toggles = GridLayout(activity).apply { columnCount = 2 }
            toggles.addView(controlTile(if (wifiManager.isWifiEnabled) "无线局域网 · 开" else "无线局域网 · 关") { showWifiPanel() })
            toggles.addView(controlTile(if (bluetoothEnabled()) "蓝牙 · 开" else "蓝牙 · 关") { showBluetoothPanel() })
            toggles.addView(controlTile("领航工作台") { callbacks.openWorkbench() })
            toggles.addView(controlTile("勿扰/通知") { showNotificationCenter() })
            body.addView(toggles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            body.addView(label("亮度", 11f, true, Material3Tokens.OnSurfaceVariant), marginTop(12))
            body.addView(brightnessSlider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            body.addView(label("音量", 11f, true, Material3Tokens.OnSurfaceVariant), marginTop(4))
            body.addView(volumeSlider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            if (!Settings.System.canWrite(activity)) {
                body.addView(actionButton("允许修改系统设置以控制真实亮度") { requestWriteSettings() })
            }

            val tiles = GridLayout(activity).apply { columnCount = 2 }
            listOf(
                "浅色/深色" to { callbacks.toggleTheme() },
                "通知" to { showNotificationCenter() },
                "启动台" to { callbacks.showLauncher(false) },
                "显示桌面" to { callbacks.showDesktop() },
                "搜索" to { callbacks.showLauncher(true) },
                "网络" to { openInternetSettings() },
                "设置" to { callbacks.openSettings() },
                "工具" to { callbacks.openTools() },
            ).forEach { (name, action) -> tiles.addView(controlTile(name, action)) }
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
        val showMenu = {
            val popup = KotlinDesignActionMenu.show(
                anchor = menuAnchor,
                gravity = Gravity.START,
                items = listOf(
                    KotlinDesignActionMenu.Item(1, "添加桌面组件", groupId = 1, iconRes = R.drawable.ic_add_24) { showWidgetPalette(menuAnchor) },
                    KotlinDesignActionMenu.Item(2, activity.getString(R.string.desktop_new_folder), groupId = 1, iconRes = R.drawable.ic_folder_add_24) { callbacks.createDesktopFolder() },
                    KotlinDesignActionMenu.Item(3, activity.getString(R.string.desktop_add_app), groupId = 1, iconRes = R.drawable.ic_add_24) { callbacks.addAppToDesktop() },
                    KotlinDesignActionMenu.Item(4, activity.getString(R.string.desktop_arrange_items), groupId = 1, iconRes = R.drawable.ic_sort_24) { callbacks.arrangeDesktopItems() },
                    KotlinDesignActionMenu.Item(5, activity.getString(R.string.desktop_refresh), groupId = 2, iconRes = R.drawable.ic_refresh_24) { callbacks.refreshDesktop() },
                    KotlinDesignActionMenu.Item(6, "更改壁纸…", groupId = 2, iconRes = R.drawable.ic_wallpaper_24) { callbacks.pickWallpaper() },
                    KotlinDesignActionMenu.Item(7, "显示启动台", groupId = 3, iconRes = R.drawable.ic_material_apps_24, shortcut = callbacks.shortcutLabel(DesktopShortcutAction.ToggleLauncher)) { callbacks.showLauncher(false) },
                    KotlinDesignActionMenu.Item(8, "全局搜索", groupId = 3, iconRes = R.drawable.ic_search_24, shortcut = callbacks.shortcutLabel(DesktopShortcutAction.Search)) { callbacks.showLauncher(true) },
                    KotlinDesignActionMenu.Item(9, "领航工作台", groupId = 4, iconRes = R.drawable.ic_desktop_24) { callbacks.openWorkbench() },
                    KotlinDesignActionMenu.Item(10, "系统设置…", groupId = 5, iconRes = R.drawable.ic_tune_24) { callbacks.openSettings() },
                ),
            )
            if (host != null) popup.setOnDismissListener { host.removeView(menuAnchor) }
        }
        if (host != null) menuAnchor.post(showMenu) else showMenu()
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
        showPanel(anchor, title, widthDp, build)
    }

        private fun showPanel(anchor: View?, title: String, widthDp: Int, build: (LinearLayout) -> Unit) {
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(14))
        }
        build(body)

        lateinit var popup: PopupWindow
        val closeButton = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_close_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(18))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "关闭$title"
            minimumWidth = dp(36)
            minimumHeight = dp(36)
            AppMotion.installPressFeedback(this)
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(2), dp(4))
            addView(
                label(title, 14f, true, Material3Tokens.OnSurface),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(closeButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        val container = LinearLayout(activity).apply {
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
            addView(ScrollView(activity).apply {
                isVerticalScrollBarEnabled = false
                addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val width = dp(widthDp).coerceAtMost(activity.resources.displayMetrics.widthPixels - dp(20))
        popup = PopupWindow(container, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
        }
        closeButton.setOnClickListener { dismissPanelPopup(popup, container) }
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
        Log.i("AndroiddesktopPanel", "show title=$title anchored=${anchor != null} width=$width")
        animatePanelPopupIn(container)
    }

    private fun animatePanelPopupIn(container: View) {
        container.animate().cancel()
        if (AppMotion.reducedMotion(activity)) {
            container.alpha = 1f
            container.scaleX = 1f
            container.scaleY = 1f
            container.translationY = 0f
            return
        }
        container.alpha = 0f
        container.scaleX = 0.96f
        container.scaleY = 0.96f
        container.translationY = -dp(6).toFloat()
        container.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(AppMotion.duration(activity, 180L))
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    private fun dismissPanelPopup(popup: PopupWindow, container: View) {
        Log.i("AndroiddesktopPanel", "dismiss animated=${!AppMotion.reducedMotion(activity)}")
        container.animate().cancel()
        if (AppMotion.reducedMotion(activity)) {
            popup.dismiss()
            return
        }
        container.animate()
            .alpha(0f)
            .scaleX(0.97f)
            .scaleY(0.97f)
            .translationY(-dp(4).toFloat())
            .setDuration(AppMotion.duration(activity, 120L))
            .setInterpolator(MotionTokens.EaseInOut)
            .withEndAction {
                popup.dismiss()
                container.alpha = 1f
                container.scaleX = 1f
                container.scaleY = 1f
                container.translationY = 0f
            }
            .start()
    }
    private fun iconActionButton(iconRes: Int, description: String, onClick: (View) -> Unit): MaterialButton =
        MaterialButton(activity).apply {
            text = ""
            icon = ContextCompat.getDrawable(activity, iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurface)
            iconSize = dp(21)
            iconPadding = 0
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            minimumHeight = dp(48)
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(20)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 28))
            contentDescription = description
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }

    private fun runningAppButton(app: DesktopApp, focused: Boolean): View = FrameLayout(activity).apply {
        isClickable = true
        isFocusable = true
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        tag = "androiddesktop-top-running-${app.packageName}"
        contentDescription = if (focused) "${app.label}，当前窗口" else "${app.label}，运行中"
        background = Material3Tokens.ripple(
            if (focused) Material3Tokens.SecondaryContainer else Color.TRANSPARENT,
            dp(callbacks.customization().finderCornerRadiusDp.coerceIn(8, 32)),
        )
        val icon = ImageView(activity).apply {
            setImageDrawable(callbacks.resolveAppIcon(app))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(icon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        AppMotion.installPressFeedback(this)
                setOnClickListener { callbacks.focusRunningApp(app.packageName, this) }

        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(2) }
    }

    private fun notificationAppIcon(packageName: String, label: String): View = FrameLayout(activity).apply {
        minimumWidth = dp(42)
        minimumHeight = dp(42)
        contentDescription = "$label 有通知"
        val drawable = runCatching { activity.packageManager.getApplicationIcon(packageName) }
            .getOrElse { ContextCompat.getDrawable(activity, R.drawable.ic_notifications_24) }
        addView(ImageView(activity).apply {
            setImageDrawable(drawable)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
    }

    private fun refreshRunningApps() {
        val row = runningAppsRow ?: return
        val apps = callbacks.runningApps().take(5)
        val focusedPackage = callbacks.focusedAppPackage()
        val key = apps.joinToString("|") { it.packageName } + "#" + focusedPackage.orEmpty()
        if (key == lastRunningAppsKey) return
        lastRunningAppsKey = key
        row.removeAllViews()
        if (apps.isEmpty()) {
            row.addView(iconActionButton(R.drawable.ic_desktop_24, "没有运行中的应用") { callbacks.showDesktop() }.apply {
                isEnabled = false
                alpha = 0.48f
            })
            return
        }
        apps.forEach { app -> row.addView(runningAppButton(app, app.packageName == focusedPackage)) }
    }

    private fun refreshNotificationPreview() {
        val row = notificationPreviewRow ?: return
        val listenerEnabled = activity.packageName in NotificationManagerCompat.getEnabledListenerPackages(activity)
        val entries = if (listenerEnabled) {
            DesktopNotificationRepository.snapshot().distinctBy { it.packageName }.take(4)
        } else {
            emptyList()
        }
        val key = "$listenerEnabled#" + entries.joinToString("|") { it.packageName + ":" + it.revision }
        if (key == lastNotificationPreviewKey) return
        lastNotificationPreviewKey = key
        row.removeAllViews()
        if (entries.isEmpty()) {
            row.addView(iconActionButton(R.drawable.ic_notifications_24, if (listenerEnabled) "通知中心，无新通知" else "通知中心，需要通知使用权") {
                showNotificationCenter(row)
            })
        } else {
            entries.forEach { entry -> row.addView(notificationAppIcon(entry.packageName, entry.appLabel)) }
        }
    }

    private fun memoryPercent(): Int {
        val info = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)
        if (info.totalMem <= 0L) return -1
        return (((info.totalMem - info.availMem).coerceAtLeast(0L) * 100L) / info.totalMem).toInt().coerceIn(0, 100)
    }

    private fun cpuPercent(): Int {
        val line = runCatching { File("/proc/stat").useLines { lines -> lines.firstOrNull() } }.getOrNull() ?: return lastCpuPercent
        val values = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (values.size < 4) return lastCpuPercent
        val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
        val total = values.sum()
        if (lastCpuTotal > 0L && total > lastCpuTotal) {
            val totalDelta = total - lastCpuTotal
            val idleDelta = (idle - lastCpuIdle).coerceAtLeast(0L)
            lastCpuPercent = (((totalDelta - idleDelta).coerceAtLeast(0L) * 100L) / totalDelta).toInt().coerceIn(0, 100)
        }
        lastCpuTotal = total
        lastCpuIdle = idle
        return lastCpuPercent
    }
                                    private fun chip(text: String, description: String, onClick: (View) -> Unit): TextView {
        val iconOnly = text.codePointCount(0, text.length) <= 2
                val sizeSp = if (iconOnly) 24f else 15.5f
        return label(text, sizeSp, true, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(46)
            contentDescription = description
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = Material3Tokens.ripple(
                ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 20),
                dp(16),
            )
            AppMotion.installPressFeedback(this)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply {
                marginStart = dp(4)
            }
        }
    }


    private fun controlTile(text: String, onClick: () -> Unit): View = MaterialButton(activity).apply {
        this.text = text
        isAllCaps = false
        minHeight = dp(48)
        setOnClickListener { onClick() }
        layoutParams = GridLayout.LayoutParams().apply {
            width = 0
            height = dp(52)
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
    }
}
