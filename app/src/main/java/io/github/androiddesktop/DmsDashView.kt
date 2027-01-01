package io.github.androiddesktop

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import com.google.android.material.button.MaterialButton
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * DMS v1.5.3 DankDash Overview 的 Android 视图移植。
 *
 * 对应上游：
 * - `Modules/DankDash/DankDashPopout.qml` 的 16dp 内容边距 / 48dp Tab / 4dp 行距
 * - `Modules/DankDash/OverviewTab.qml` 的 20% / 60% / 20% 矩形布局
 * - `Overview/ClockCard.qml`、`UserInfoCard.qml`、`SystemMonitorCard.qml`、
 *   `CalendarOverviewCard.qml`、`MediaOverviewCard.qml`
 * - `Widgets/DankTabBar.qml`
 *
 * Upstream: https://github.com/AvengeMedia/DankMaterialShell
 * MIT License, Copyright (c) 2025 Avenge Media LLC.
 *
 * Android 接线：
 * ```
 * val dash = DmsDashView(
 *     context = activity,
 *     onOpenSettings = { callbacks.openSettings() },
 *     onOpenWallpaper = { callbacks.pickWallpaper() },
 *     onTogglePlayback = { toggleActiveMedia() },
 *     onPrevious = { previousMedia() },
 *     onNext = { nextMedia() },
 *     onSeek = { positionMs -> seekActiveMedia(positionMs) },
 * )
 * dash.updateStatus(DmsDashStatus(...))       // 可选；null 字段回退 Android 实时值
 * dash.updateMedia(DmsDashMedia(...))         // null 显示“暂无媒体”，绝不伪造曲目
 * body.addView(dash) // body 已有 16dp 横向 padding 时与本结构对齐
 * ```
 */
internal class DmsDashView @JvmOverloads constructor(
    context: Context,
    private val onOpenSettings: (() -> Unit)? = null,
    private val onOpenWallpaper: (() -> Unit)? = null,
    private val onTogglePlayback: (() -> Unit)? = null,
    private val onPrevious: (() -> Unit)? = null,
    private val onNext: (() -> Unit)? = null,
    private val onSeek: ((Long) -> Unit)? = null,
) : LinearLayout(context) {

    companion object {
        const val WideBreakpointDp = 620
        const val TabHeightDp = 48
        const val CardRadiusDp = DesktopShape.RADIUS_DP
        const val PanelGapDp = 8
        const val HorizontalGapDp = 12
        const val WidePageHeightDp = 424
        const val CompactPageHeightDp = 826
    }

    private enum class Page { Overview, Media, Wallpaper }

    private val tabBar: DmsDashTabBar
    private val pageHost: DmsDashPageHost
    private val overview: DmsDashOverviewBoard
    private val mediaPage: DmsDashMediaCard
    private val overviewMediaCard: DmsDashMediaCard
    private val wallpaperPage: DmsDashWallpaperPage

    private val handler = Handler(Looper.getMainLooper())
    private var injectedStatus: DmsDashStatus? = null
    private var lastCpuTotal = 0L
    private var lastCpuIdle = 0L

    private val systemTicker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            refreshPlatformState()
            handler.postDelayed(this, 5_000L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false

        tabBar = DmsDashTabBar(context).apply {
            setTabs(
                listOf(
                    DmsDashTab(R.drawable.ic_dashboard_24, "概览"),
                    DmsDashTab(R.drawable.ic_music_note_24, "媒体"),
                    DmsDashTab(R.drawable.ic_wallpaper_24, "壁纸"),
                    DmsDashTab(R.drawable.ic_settings_24, "设置", action = true),
                ),
            )
            onSelected = { index ->
                when (index) {
                    0 -> selectPage(Page.Overview)
                    1 -> selectPage(Page.Media)
                    2 -> selectPage(Page.Wallpaper)
                }
            }
            onAction = { index ->
                if (index == 3) onOpenSettings?.invoke()
            }
        }
        addView(tabBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dmsDashDp(context, TabHeightDp),
        ))
        addView(
            View(context),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dmsDashDp(context, 4)),
        )

        overviewMediaCard = DmsDashMediaCard(
            context = context,
            onOpen = { selectPage(Page.Media) },
            onTogglePlayback = onTogglePlayback,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeek = onSeek,
        )
        overview = DmsDashOverviewBoard(context, overviewMediaCard, mergedStatus())
        mediaPage = DmsDashMediaCard(
            context = context,
            onOpen = null,
            onTogglePlayback = onTogglePlayback,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeek = onSeek,
        )
        wallpaperPage = DmsDashWallpaperPage(
            context = context,
            onOpenWallpaper = onOpenWallpaper,
            onOpenSettings = onOpenSettings,
        )
        mediaPage.visibility = View.GONE
        wallpaperPage.visibility = View.GONE
        pageHost = DmsDashPageHost(context).apply {
            addView(overview, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ))
            addView(
                mediaPage,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                wallpaperPage,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        addView(pageHost, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        refreshPlatformState()
        bindMedia(null)
    }

    /** 更新真实状态；未提供的字段会回退到 Android 平台读数。传 null 恢复全平台读数。 */
    fun updateStatus(status: DmsDashStatus?) {
        injectedStatus = status
        refreshPlatformState()
    }

    /** 更新当前媒体会话；null 表示没有可展示媒体。 */
    fun updateMedia(media: DmsDashMedia?) {
        bindMedia(media)
    }

    /** 外部顶栏 ticker 可调用；内部仅在可见时每 5 秒做一次系统资源读数。 */
    fun refreshPlatformState() {
        val merged = mergedStatus()
        bindStatus(merged)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pageHost.doOnPreDraw {
            if (tabBar.selectedIndex == 0 && !AppMotion.isRunning(pageHost)) {
                showPage(0, initial = true)
            }
        }
        refreshPlatformState()
        handler.removeCallbacks(systemTicker)
        handler.postDelayed(systemTicker, 5_000L)
    }

    override fun onDetachedFromWindow() {
        AppMotion.cancel(pageHost)
        settlePage(tabBar.selectedIndex)
        handler.removeCallbacks(systemTicker)
        super.onDetachedFromWindow()
    }

    private fun selectPage(page: Page) {
        if (page.ordinal != tabBar.selectedIndex) showPage(page.ordinal)
    }

    private fun showPage(index: Int, initial: Boolean = false) {
        val direction = index.compareTo(tabBar.selectedIndex)
        AppMotion.cancel(pageHost)
        tabBar.selectedIndex = index
        if (AppMotion.reducedMotion(context) || pageHost.width == 0) {
            settlePage(index)
            return
        }
        val target = pageHost.getChildAt(index) as ViewGroup
        val fresh = initial || target.visibility != VISIBLE
        val distance = pageHost.width * 0.48f
        if (fresh) {
            target.alpha = 0f
            target.translationX = direction * distance
            target.visibility = VISIBLE
        }
        val startTab = tabBar.indicatorPosition
        val pages = (0 until pageHost.childCount).map(pageHost::getChildAt).filter { it.visibility == VISIBLE }
        val positions = pages.map { it.translationX }
        val opacity = pages.map { it.alpha }
        val parts = pageParts(target)
        val rise = dmsDashDp(context, 24).toFloat()
        val offsets = parts.map { if (fresh) rise else it.translationY }
        fun drawFrame(t: Float) {
            val slide = MotionTokens.Underdamped.getInterpolation(t * (0.65f + 0.35f * t))
            val fade = slide.coerceAtMost(1f)
            tabBar.indicatorPosition = startTab + (index - startTab) * slide
            pages.forEachIndexed { i, view ->
                val endX = if (view === target) 0f else -direction * distance
                view.translationX = positions[i] + (endX - positions[i]) * slide
                view.alpha = opacity[i] + ((if (view === target) 1f else 0f) - opacity[i]) * fade
            }
            parts.forEachIndexed { i, part ->
                val phase = ((t - i * 0.065f) / 0.72f).coerceIn(0f, 1f)
                val y = offsets[i] * (1f - MotionTokens.Underdamped.getInterpolation(phase))
                part.translationY = y
                part.scaleX = 1f - 0.08f * y / rise
                part.scaleY = part.scaleX
            }
        }
        drawFrame(0f)
        AppMotion.start(pageHost, ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 440L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                drawFrame(it.animatedFraction)
                if (it.animatedFraction == 1f) settlePage(index)
            }
        })
    }

    private fun pageParts(page: ViewGroup): List<View> {
        val items = (0 until page.childCount).map(page::getChildAt).filter { it.visibility == VISIBLE }
        val single = items.singleOrNull() as? LinearLayout ?: return items
        return (0 until single.childCount).map(single::getChildAt)
    }

    private fun settlePage(index: Int) {
        tabBar.indicatorPosition = index.toFloat()
        for (i in 0 until pageHost.childCount) {
            val page = pageHost.getChildAt(i) as ViewGroup
            page.visibility = if (i == index) VISIBLE else GONE
            page.alpha = 1f
            page.translationX = 0f
            pageParts(page).forEach {
                it.translationY = 0f
                it.scaleX = 1f
                it.scaleY = 1f
            }
        }
    }

    private fun bindStatus(status: DmsDashStatus) {
        overview.bindStatus(status)
    }

    private fun bindMedia(media: DmsDashMedia?) {
        overviewMediaCard.bind(media)
        mediaPage.bind(media)
    }

    private fun mergedStatus(): DmsDashStatus {
        val platform = readPlatformStatus()
        val injected = injectedStatus ?: return platform
        return DmsDashStatus(
            userName = injected.userName ?: platform.userName,
            deviceName = injected.deviceName ?: platform.deviceName,
            uptimeText = injected.uptimeText ?: platform.uptimeText,
            batteryPercent = injected.batteryPercent ?: platform.batteryPercent,
            volumePercent = injected.volumePercent ?: platform.volumePercent,
            brightnessPercent = injected.brightnessPercent ?: platform.brightnessPercent,
            cpuPercent = injected.cpuPercent ?: platform.cpuPercent,
            memoryPercent = injected.memoryPercent ?: platform.memoryPercent,
            memoryUsedBytes = injected.memoryUsedBytes ?: platform.memoryUsedBytes,
            memoryTotalBytes = injected.memoryTotalBytes ?: platform.memoryTotalBytes,
            temperatureC = injected.temperatureC ?: platform.temperatureC,
            avatar = injected.avatar ?: platform.avatar,
        )
    }

    private fun readPlatformStatus(): DmsDashStatus {
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) {
            (level * 100 / scale).coerceIn(0, 100)
        } else {
            null
        }
        val temperatureC = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }
            ?.let { it / 10f }

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volumePercent = audio?.let {
            val maxVolume = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            (it.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / maxVolume).coerceIn(0, 100)
        }
        val brightnessPercent = runCatching {
            val value = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            (value * 100 / 255).coerceIn(0, 100)
        }.getOrNull()

        val memory = readMemory()
        val userName = DmsPanelCards.profileName(context) ?: "Android"
        val device = listOf(Build.MANUFACTURER, Build.MODEL)
            .filterNot { it.isNullOrBlank() }
            .joinToString(" ")
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        val uptime = formatUptime(SystemClock.elapsedRealtime())

        return DmsDashStatus(
            userName = userName,
            deviceName = device,
            uptimeText = uptime,
            batteryPercent = batteryPercent,
            volumePercent = volumePercent,
            brightnessPercent = brightnessPercent,
            cpuPercent = readCpuPercent(),
            memoryPercent = memory.first,
            memoryUsedBytes = memory.second,
            memoryTotalBytes = memory.third,
            temperatureC = temperatureC,
        )
    }

    private fun readMemory(): Triple<Int?, Long?, Long?> {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(info)
        if (info.totalMem <= 0L) return Triple(null, null, null)
        val used = (info.totalMem - info.availMem).coerceAtLeast(0L)
        return Triple((used * 100L / info.totalMem).toInt().coerceIn(0, 100), used, info.totalMem)
    }

    private fun readCpuPercent(): Int? {
        val line = runCatching {
            java.io.File("/proc/stat").useLines { lines -> lines.firstOrNull() }
        }.getOrNull() ?: return null
        val values = line.trim().split(Regex("\\s+")).drop(1).mapNotNull(String::toLongOrNull)
        if (values.size < 4) return null
        val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
        val total = values.sum()
        if (total <= 0L) return null
        val hadSample = lastCpuTotal > 0L
        val deltaTotal = total - lastCpuTotal
        val deltaIdle = idle - lastCpuIdle
        lastCpuTotal = total
        lastCpuIdle = idle
        if (!hadSample) return (((total - idle).coerceAtLeast(0L) * 100L) / total).toInt().coerceIn(0, 100)
        if (deltaTotal <= 0L) return null
        return (((deltaTotal - deltaIdle).coerceAtLeast(0L) * 100L) / deltaTotal)
            .toInt()
            .coerceIn(0, 100)
    }

    private fun formatUptime(elapsedMs: Long): String {
        val totalMinutes = (elapsedMs / 60_000L).toInt()
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes / 60) % 24
        val minutes = totalMinutes % 60
        val parts = ArrayList<String>(3)
        if (days > 0) parts += context.getString(R.string.dms_uptime_days, days)
        if (hours > 0 || days > 0) parts += context.getString(R.string.dms_uptime_hours, hours)
        parts += context.getString(R.string.dms_uptime_minutes, minutes)
        return context.getString(R.string.dms_uptime_prefix) + " " + parts.joinToString(" ")
    }
}

/** 可注入的 Android 真实状态；null 字段回退平台读数。 */
internal data class DmsDashStatus(
    val userName: String? = null,
    val deviceName: String? = null,
    val uptimeText: String? = null,
    val batteryPercent: Int? = null,
    val volumePercent: Int? = null,
    val brightnessPercent: Int? = null,
    val cpuPercent: Int? = null,
    val memoryPercent: Int? = null,
    val memoryUsedBytes: Long? = null,
    val memoryTotalBytes: Long? = null,
    val temperatureC: Float? = null,
    val avatar: Drawable? = null,
)

/** 当前系统媒体会话快照，由 DesktopLiveIsland / MediaSession 适配层注入。 */
internal data class DmsDashMedia(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val canSeek: Boolean = durationMs > 0L,
    val canSkipPrevious: Boolean = true,
    val canSkipNext: Boolean = true,
    val artwork: Drawable? = null,
)

private class DmsDashPageHost(context: Context) : FrameLayout(context) {
    override fun onInterceptTouchEvent(event: android.view.MotionEvent): Boolean =
        AppMotion.isRunning(this) || super.onInterceptTouchEvent(event)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = dmsDashDp(
            context,
            if (width >= dmsDashDp(context, DmsDashView.WideBreakpointDp)) {
                DmsDashView.WidePageHeightDp
            } else {
                DmsDashView.CompactPageHeightDp
            },
        )
        setMeasuredDimension(width, height)
        val exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val exactHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility != View.GONE) child.measure(exactWidth, exactHeight)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility != View.GONE) child.layout(0, 0, right - left, bottom - top)
        }
    }
}

private data class DmsDashTab(
    val iconRes: Int,
    val label: String,
    val action: Boolean = false,
)

private class DmsDashTabBar(context: Context) : ViewGroup(context) {
    private val items = ArrayList<DashTabItem>()
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Material3Tokens.Primary
        style = Paint.Style.FILL
    }
    private val indicatorRect = RectF()
    private val itemSpacing = dmsDashDp(context, DmsDashView.PanelGapDp)
    private val indicatorWidth = dmsDashDp(context, 60)
    private val indicatorHeight = dmsDashDp(context, 3)
    private var pendingSelectedIndex = 0
    var indicatorPosition = 0f
        set(value) {
            field = value
            invalidate()
        }

    var onSelected: ((Int) -> Unit)? = null
    var onAction: ((Int) -> Unit)? = null

    var selectedIndex: Int
        get() = pendingSelectedIndex
        set(value) {
            pendingSelectedIndex = value.coerceIn(0, (items.size - 1).coerceAtLeast(0))
            items.forEachIndexed { index, item -> item.setActive(index == pendingSelectedIndex) }
            invalidate()
        }

    init {
        setWillNotDraw(false)
        minimumHeight = dmsDashDp(context, DmsDashView.TabHeightDp)
    }

    fun setTabs(tabs: List<DmsDashTab>) {
        removeAllViews()
        items.clear()
        tabs.forEachIndexed { index, tab ->
            val item = DashTabItem(context, tab.iconRes, tab.label).apply {
                isClickable = true
                isFocusable = true
                contentDescription = tab.label
                setOnClickListener {
                    if (tab.action) onAction?.invoke(index) else onSelected?.invoke(index)
                }
            }
            items += item
            addView(item)
        }
        selectedIndex = pendingSelectedIndex
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = dmsDashDp(context, DmsDashView.TabHeightDp)
        setMeasuredDimension(width, height)
        if (items.isEmpty()) return
        val itemWidth = ((width - itemSpacing * (items.size - 1)) / items.size).coerceAtLeast(1)
        items.forEach {
            it.measure(
                MeasureSpec.makeMeasureSpec(itemWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (items.isEmpty()) return
        val width = right - left
        val height = bottom - top
        val itemWidth = ((width - itemSpacing * (items.size - 1)) / items.size).coerceAtLeast(1)
        var x = 0
        items.forEach {
            it.layout(x, 0, x + itemWidth, height)
            x += itemWidth + itemSpacing
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val item = items.firstOrNull() ?: return
        val centerX = item.left + item.width / 2f + indicatorPosition * (item.width + itemSpacing)
        val left = (centerX - indicatorWidth / 2f).coerceIn(0f, max(0f, width - indicatorWidth.toFloat()))
        val top = height - indicatorHeight
        indicatorRect.set(left, top.toFloat(), left + indicatorWidth, height.toFloat())
        canvas.drawRoundRect(
            indicatorRect,
            indicatorHeight.toFloat(),
            indicatorHeight.toFloat(),
            indicatorPaint,
        )
    }

    private class DashTabItem(context: Context, iconRes: Int, label: String) : FrameLayout(context) {
        private val iconView = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val labelView = dmsDashText(context, label, 13.5f, 500, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(iconView, LinearLayout.LayoutParams(dmsDashDp(context, 24), dmsDashDp(context, 24)))
            addView(labelView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dmsDashDp(context, 4) })
        }

        init {
            background = dmsDashRipple(
                context,
                Color.TRANSPARENT,
                dmsDashDp(context, DmsDashView.CardRadiusDp).toFloat(),
                Material3Tokens.Primary,
            )
            addView(
                content,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
            AppMotion.installPressFeedback(this)
        }

        fun setActive(active: Boolean) {
            val color = if (active) Material3Tokens.Primary else Material3Tokens.OnSurface
            iconView.imageTintList = ColorStateList.valueOf(color)
            labelView.setTextColor(color)
        }
    }
}

private class DmsDashOverviewBoard(
    context: Context,
    private val mediaCardView: DmsDashMediaCard,
    initialStatus: DmsDashStatus,
) : ViewGroup(context) {

    private val clockCard = DmsClockCard(context).apply {
        background = dmsDashCardBackground(context)
    }
    private val userCard = DmsDashUserCard(context)
    private val systemCard = DmsDashSystemMonitorCard(context)
    private val calendarCard = DmsCalendarCard(context).apply {
        background = dmsDashCardBackground(context)
    }

    init {
        addView(clockCard)
        addView(userCard)
        addView(systemCard)
        addView(calendarCard)
        addView(mediaCardView)
        bindStatus(initialStatus)
    }

    fun bindStatus(status: DmsDashStatus) {
        userCard.bind(status)
        systemCard.bind(status)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1)
        setMeasuredDimension(width, height)
        val compact = width < dmsDashDp(context, DmsDashView.WideBreakpointDp)
        if (compact) {
            val clockWidth = ((width - dmsDashDp(context, DmsDashView.PanelGapDp)) * 0.42f)
                .roundToInt()
                .coerceAtLeast(dmsDashDp(context, 132))
            measureExact(userCard, width, dmsDashDp(context, 96))
            measureExact(clockCard, clockWidth, dmsDashDp(context, 180))
            measureExact(
                systemCard,
                (width - clockWidth - dmsDashDp(context, DmsDashView.PanelGapDp)).coerceAtLeast(1),
                dmsDashDp(context, 180),
            )
            measureExact(calendarCard, width, dmsDashDp(context, 316))
            measureExact(mediaCardView, width, dmsDashDp(context, 210))
        } else {
            val clockWidth = (width * 0.2f).roundToInt() - dmsDashDp(context, 24)
            val leftWidth = (width * 0.2f).roundToInt() - dmsDashDp(context, 24)
            measureExact(clockCard, clockWidth.coerceAtLeast(1), dmsDashDp(context, 180))
            measureExact(
                userCard,
                (width * 0.8f).roundToInt().coerceAtLeast(1),
                dmsDashDp(context, 100),
            )
            measureExact(systemCard, leftWidth.coerceAtLeast(1), dmsDashDp(context, 220))
            measureExact(
                calendarCard,
                (width * 0.6f).roundToInt(),
                dmsDashDp(context, 316),
            )
            measureExact(
                mediaCardView,
                (width - (width * 0.8f).roundToInt()).coerceAtLeast(1),
                dmsDashDp(context, 300),
            )
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val compact = width < dmsDashDp(context, DmsDashView.WideBreakpointDp)
        if (compact) {
            val gap = dmsDashDp(context, DmsDashView.PanelGapDp)
            var y = 0
            place(userCard, 0, y, width, y + dmsDashDp(context, 96))
            y += dmsDashDp(context, 96) + gap
            val clockWidth = clockCard.measuredWidth
            place(clockCard, 0, y, clockWidth, y + dmsDashDp(context, 180))
            place(
                systemCard,
                clockWidth + gap,
                y,
                clockWidth + gap + systemCard.measuredWidth,
                y + dmsDashDp(context, 180),
            )
            y += dmsDashDp(context, 180) + gap
            place(calendarCard, 0, y, width, y + dmsDashDp(context, 316))
            y += dmsDashDp(context, 316) + gap
            place(mediaCardView, 0, y, width, y + dmsDashDp(context, 210))
        } else {
            val fifth = (width * 0.2f).roundToInt()
            val gap = dmsDashDp(context, DmsDashView.PanelGapDp)
            val horizontalGap = dmsDashDp(context, DmsDashView.HorizontalGapDp)
            place(clockCard, 0, 0, clockCard.measuredWidth, dmsDashDp(context, 180))
            place(
                userCard,
                fifth - horizontalGap,
                0,
                fifth - horizontalGap + userCard.measuredWidth,
                dmsDashDp(context, 100),
            )
            place(
                systemCard,
                0,
                dmsDashDp(context, 180) + gap,
                systemCard.measuredWidth,
                dmsDashDp(context, 180) + gap + dmsDashDp(context, 220),
            )
            place(
                calendarCard,
                fifth - horizontalGap,
                dmsDashDp(context, 100) + gap,
                fifth - horizontalGap + calendarCard.measuredWidth,
                dmsDashDp(context, 100) + gap + dmsDashDp(context, 316),
            )
            place(
                mediaCardView,
                (width * 0.8f).roundToInt(),
                dmsDashDp(context, 100) + gap,
                (width * 0.8f).roundToInt() + mediaCardView.measuredWidth,
                dmsDashDp(context, 100) + gap + dmsDashDp(context, 300),
            )
        }
    }

    private fun measureExact(view: View, width: Int, height: Int) {
        view.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

    private fun place(view: View, l: Int, t: Int, r: Int, b: Int) {
        view.layout(l, t, r, b)
    }
}

private class DmsDashUserCard(context: Context) : FrameLayout(context) {
    private val avatarHost = FrameLayout(context)
    private val nameView = dmsDashText(context, "", 16f, 500, Material3Tokens.OnSurface).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val platformView = dmsDashText(context, "", 12f, 400, Material3Tokens.OnSurfaceVariant).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val uptimeView = dmsDashText(context, "", 12f, 400, Material3Tokens.OnSurfaceVariant).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val uptimeRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_schedule_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dmsDashDp(context, 14), dmsDashDp(context, 14)).apply {
            marginEnd = dmsDashDp(context, 5)
        })
        addView(uptimeView, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
        ))
    }
    private val statusRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val infoColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(nameView)
        addView(platformView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 1) })
        addView(uptimeRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 1) })
        addView(statusRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 5) })
    }
    private var lastStatusSignature = ""

    init {
        background = dmsDashCardBackground(context)
        setPadding(dmsDashDp(context, 12), 0, dmsDashDp(context, 12), 0)
        addView(
            avatarHost,
            FrameLayout.LayoutParams(
                dmsDashDp(context, 72),
                dmsDashDp(context, 72),
                Gravity.START or Gravity.CENTER_VERTICAL,
            ),
        )
        addView(
            infoColumn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL,
            ).apply { marginStart = dmsDashDp(context, 84); marginEnd = dmsDashDp(context, 4) },
        )
    }

    fun bind(status: DmsDashStatus) {
        nameView.text = status.userName?.takeIf { it.isNotBlank() } ?: "Android"
        val platform = status.deviceName?.takeIf { it.isNotBlank() } ?: "Android"
        platformView.text = platform
        uptimeView.text = status.uptimeText?.takeIf { it.isNotBlank() } ?: ""
        uptimeRow.visibility = if (uptimeView.text.isNullOrBlank()) View.GONE else View.VISIBLE

        val signature = listOf(status.userName, status.avatar, status.batteryPercent, status.volumePercent, status.brightnessPercent)
            .joinToString("|")
        if (signature == lastStatusSignature) return
        lastStatusSignature = signature

        avatarHost.removeAllViews()
        avatarHost.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Material3Tokens.PrimaryContainer)
        }
        avatarHost.clipToOutline = true
        val avatar = status.avatar
        if (avatar != null) {
            avatarHost.addView(ImageView(context).apply {
                setImageDrawable(avatar)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "用户头像"
            }, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        } else {
            val initial = status.userName?.trim()?.firstOrNull()?.toString()?.uppercase(Locale.getDefault())
            if (!initial.isNullOrBlank()) {
                avatarHost.addView(
                    dmsDashText(context, initial, 24f, 600, Material3Tokens.OnPrimaryContainer).apply {
                        gravity = Gravity.CENTER
                    },
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            } else {
                avatarHost.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_person_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(
                    dmsDashDp(context, 30),
                    dmsDashDp(context, 30),
                    Gravity.CENTER,
                ))
            }
        }

        statusRow.removeAllViews()
        addStatusItem(R.drawable.ic_battery_24, status.batteryPercent, "电量")
        addStatusItem(R.drawable.ic_volume_up_24, status.volumePercent, "音量")
        addStatusItem(R.drawable.ic_brightness_24, status.brightnessPercent, "亮度")
        statusRow.visibility = if (statusRow.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun addStatusItem(iconRes: Int, percent: Int?, description: String) {
        if (percent == null) return
        if (statusRow.childCount > 0) {
            statusRow.addView(View(context), LinearLayout.LayoutParams(
                dmsDashDp(context, 12),
                1,
            ))
        }
        val item = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "$description $percent%"
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dmsDashDp(context, 14), dmsDashDp(context, 14)))
            addView(dmsDashText(context, "$percent%", 11f, 500, Material3Tokens.OnSurfaceVariant).apply {
                maxLines = 1
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dmsDashDp(context, 4) })
        }
        statusRow.addView(item)
    }
}

private class DmsDashSystemMonitorCard(context: Context) : LinearLayout(context) {
    private val cpuGauge = GaugeBar(context)
    private val tempGauge = GaugeBar(context)
    private val memoryGauge = GaugeBar(context)
    private val cpuColumn = column(context, cpuGauge, R.drawable.ic_speed_24)
    private val tempColumn = column(context, tempGauge, R.drawable.ic_device_thermostat_24)
    private val memoryColumn = column(context, memoryGauge, R.drawable.ic_memory_24)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dmsDashDp(context, 8), dmsDashDp(context, 8), dmsDashDp(context, 8), dmsDashDp(context, 8))
        background = dmsDashCardBackground(context)
        addView(cpuColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(tempColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dmsDashDp(context, 12)
        })
        addView(memoryColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dmsDashDp(context, 12)
        })
    }

    fun bind(status: DmsDashStatus) {
        cpuGauge.setValue(status.cpuPercent, 100f, "CPU")
        tempGauge.setValue(status.temperatureC?.roundToInt(), 100f, "电池温度")
        memoryGauge.setValue(status.memoryPercent, 100f, "内存")
        cpuColumn.contentDescription = status.cpuPercent?.let { "CPU $it%" } ?: "CPU 不可用"
        tempColumn.contentDescription =
            status.temperatureC?.let { "电池温度 " + WeatherPreferences(context).hardwareTemperature(it.toDouble()) }
                ?: "电池温度不可用"
        tempGauge.contentDescription = tempColumn.contentDescription
        memoryColumn.contentDescription = status.memoryPercent?.let { "内存 $it%" } ?: "内存不可用"
        (cpuColumn.getChildAt(1) as? ImageView)?.imageTintList =
            ColorStateList.valueOf(gaugeColor(status.cpuPercent))
        (tempColumn.getChildAt(1) as? ImageView)?.imageTintList =
            ColorStateList.valueOf(gaugeColor(status.temperatureC?.roundToInt()))
        (memoryColumn.getChildAt(1) as? ImageView)?.imageTintList =
            ColorStateList.valueOf(gaugeColor(status.memoryPercent))
    }

    private fun gaugeColor(value: Int?): Int = when {
        value == null -> Material3Tokens.Primary
        value >= 85 -> Material3Tokens.Error
        value >= 70 -> Material3Tokens.Warning
        else -> Material3Tokens.Primary
    }

    private fun column(context: Context, gauge: GaugeBar, iconRes: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(gauge, LinearLayout.LayoutParams(
                dmsDashDp(context, 8),
                0,
                1f,
            ))
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dmsDashDp(context, 16), dmsDashDp(context, 16)).apply {
                topMargin = dmsDashDp(context, 8)
            })
        }
}

private class GaugeBar(context: Context) : View(context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x33)
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Material3Tokens.Primary
        style = Paint.Style.FILL
    }
    private var value: Int? = null
    private var maxValue: Float = 100f
    private val rect = RectF()

    fun setValue(next: Int?, max: Float, description: String) {
        value = next
        maxValue = max.coerceAtLeast(1f)
        contentDescription = if (next == null) "$description 不可用" else "$description $next"
        val ratio = next?.let { (it / maxValue).coerceIn(0f, 1f) } ?: 0f
        fillPaint.color = when {
            ratio >= 0.85f -> Material3Tokens.Error
            ratio >= 0.7f -> Material3Tokens.Warning
            else -> Material3Tokens.Primary
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val barWidth = min(width.toFloat(), dmsDashDp(context, 8).toFloat())
        val barLeft = (width - barWidth) / 2f
        rect.set(barLeft, 0f, barLeft + barWidth, height.toFloat())
        canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, trackPaint)
        val ratio = value?.let { (it / maxValue).coerceIn(0f, 1f) } ?: 0f
        if (ratio <= 0f) return
        val fillTop = height * (1f - ratio)
        rect.set(barLeft, fillTop, barLeft + barWidth, height.toFloat())
        canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, fillPaint)
    }
}

private class DmsDashMediaCard(
    context: Context,
    private val onOpen: (() -> Unit)?,
    private val onTogglePlayback: (() -> Unit)?,
    private val onPrevious: (() -> Unit)?,
    private val onNext: (() -> Unit)?,
    private val onSeek: ((Long) -> Unit)?,
) : FrameLayout(context) {

    private enum class Mode { Narrow, Wide, Large }

    private val artHost = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = Float.MAX_VALUE
            setColor(Material3Tokens.PrimaryContainer)
        }
        clipToOutline = true
    }
    private val artworkView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
    }
    private val artFallback = ImageView(context).apply {
        setImageResource(R.drawable.ic_music_note_24)
        imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private val titleView = dmsDashText(context, "", 12f, 500, Material3Tokens.OnSurface).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val artistView = dmsDashText(context, "", 11f, 400, Material3Tokens.OnSurfaceVariant).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val seekBar = SeekBar(context).apply {
        max = SEEK_MAX
        splitTrack = false
        progressTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        progressBackgroundTintList = ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x38),
        )
        thumbTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        setPadding(0, 0, 0, 0)
        thumbOffset = 0
        contentDescription = "播放进度"
    }
    private val transport = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
    }
    private val previousButton = transportButton(context, R.drawable.ic_skip_previous_24, "上一首")
    private val playButton = transportButton(context, R.drawable.ic_play_arrow_24, "播放", primary = true)
    private val nextButton = transportButton(context, R.drawable.ic_skip_next_24, "下一首")
    private val emptyView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_music_note_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dmsDashDp(context, 32), dmsDashDp(context, 32)))
        addView(dmsDashText(context, "暂无媒体", 12f, 500, Material3Tokens.OnSurfaceVariant).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 8) })
        addView(dmsDashText(context, "系统当前媒体会话会显示在这里", 10.5f, 400, Material3Tokens.OnSurfaceVariant).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 3) })
    }
    private var media: DmsDashMedia? = null
    private var tracking = false
    private var bindingSeek = false
    private var mode = Mode.Narrow
    private val artRect = RectF()
    private val titleRect = RectF()
    private val artistRect = RectF()
    private val seekRect = RectF()
    private val transportRect = RectF()

    init {
        background = dmsDashCardBackground(context)
        addView(artHost)
        artHost.addView(
            artworkView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        artHost.addView(
            artFallback,
            FrameLayout.LayoutParams(
                dmsDashDp(context, 30),
                dmsDashDp(context, 30),
                Gravity.CENTER,
            ),
        )
        addView(titleView)
        addView(artistView)
        addView(seekBar)
        addView(transport)
        transport.addView(previousButton.holder, LinearLayout.LayoutParams(
            dmsDashDp(context, 28),
            dmsDashDp(context, 28),
        ))
        transport.addView(playButton.holder, LinearLayout.LayoutParams(
            dmsDashDp(context, 32),
            dmsDashDp(context, 32),
        ).apply {
            marginStart = dmsDashDp(context, 8)
            marginEnd = dmsDashDp(context, 8)
        })
        transport.addView(nextButton.holder, LinearLayout.LayoutParams(
            dmsDashDp(context, 28),
            dmsDashDp(context, 28),
        ))
        addView(emptyView)

        val open = onOpen
        if (open != null) {
            artHost.isClickable = true
            artHost.isFocusable = true
            artHost.contentDescription = "打开媒体"
            artHost.setOnClickListener { open() }
            titleView.isClickable = true
            titleView.setOnClickListener { open() }
        }

        previousButton.holder.setOnClickListener { onPrevious?.invoke() }
        playButton.holder.setOnClickListener { onTogglePlayback?.invoke() }
        nextButton.holder.setOnClickListener { onNext?.invoke() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || bindingSeek || tracking) return
                val duration = media?.durationMs ?: 0L
                if (duration > 0L) onSeek?.invoke(duration * progress / SEEK_MAX)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                tracking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                tracking = false
                val duration = media?.durationMs ?: 0L
                if (duration > 0L) onSeek?.invoke(duration * (seekBar?.progress ?: 0) / SEEK_MAX)
            }
        })
        bind(null)
    }

    fun bind(next: DmsDashMedia?) {
        media = next

        if (next == null) {
            emptyView.visibility = View.VISIBLE
            artHost.visibility = View.GONE
            titleView.visibility = View.GONE
            artistView.visibility = View.GONE
            seekBar.visibility = View.GONE
            transport.visibility = View.GONE
            contentDescription = "暂无媒体"
            return
        }

        emptyView.visibility = View.GONE
        artHost.visibility = View.VISIBLE
        titleView.visibility = View.VISIBLE
        artistView.visibility = View.VISIBLE
        seekBar.visibility = View.VISIBLE
        transport.visibility = View.VISIBLE

        titleView.text = next.title.ifBlank { "未知曲目" }
        artistView.text = listOf(next.artist, next.album)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { "未知艺术家" }
        contentDescription = "${titleView.text}，${artistView.text}"

        val art = next.artwork
        artworkView.setImageDrawable(art)
        artworkView.visibility = if (art != null) View.VISIBLE else View.GONE
        artFallback.visibility = if (art == null) View.VISIBLE else View.GONE

        playButton.icon.setImageResource(
            if (next.isPlaying) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24,
        )
        playButton.holder.contentDescription = if (next.isPlaying) "暂停" else "播放"

        previousButton.holder.isEnabled = onPrevious != null && next.canSkipPrevious
        previousButton.holder.alpha = if (previousButton.holder.isEnabled) 1f else 0.38f
        nextButton.holder.isEnabled = onNext != null && next.canSkipNext
        nextButton.holder.alpha = if (nextButton.holder.isEnabled) 1f else 0.38f
        playButton.holder.isEnabled = onTogglePlayback != null
        playButton.holder.alpha = if (playButton.holder.isEnabled) 1f else 0.38f
        seekBar.isEnabled = onSeek != null && next.canSeek && next.durationMs > 0L
        seekBar.alpha = if (seekBar.isEnabled) 1f else 0.38f
        updateSeekProgress()
    }

    private fun updateSeekProgress() {
        if (tracking) return
        val current = media ?: return
        val duration = current.durationMs.coerceAtLeast(1L)
        val progress = (current.positionMs.coerceIn(0L, duration) * SEEK_MAX / duration).toInt()
        if (seekBar.progress != progress) {
            bindingSeek = true
            seekBar.progress = progress
            bindingSeek = false
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1)
        setMeasuredDimension(width, height)
        mode = when {
            height >= dmsDashDp(context, 360) -> Mode.Large
            width >= dmsDashDp(context, 280) -> Mode.Wide
            else -> Mode.Narrow
        }
        measureMetrics(width, height)

        if (emptyView.visibility == View.VISIBLE) {
            emptyView.measure(
                MeasureSpec.makeMeasureSpec(width - dmsDashDp(context, 16), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(height - dmsDashDp(context, 16), MeasureSpec.AT_MOST),
            )
        }
        measureExact(artHost, artRect.width().roundToInt(), artRect.height().roundToInt())
        measureExact(artworkView, artRect.width().roundToInt(), artRect.height().roundToInt())
        measureExact(artFallback, dmsDashDp(context, 30), dmsDashDp(context, 30))
        measureExact(titleView, titleRect.width().roundToInt(), titleRect.height().roundToInt())
        measureExact(artistView, artistRect.width().roundToInt(), artistRect.height().roundToInt())
        measureExact(seekBar, seekRect.width().roundToInt(), seekRect.height().roundToInt())
        measureExact(transport, transportRect.width().roundToInt(), transportRect.height().roundToInt())
    }

    private fun measureMetrics(width: Int, height: Int) {
        when (mode) {
            Mode.Narrow -> {
                val artWidth = min(dmsDashDp(context, 82), width - dmsDashDp(context, 16)).coerceAtLeast(1)
                val artHeight = dmsDashDp(context, 70)
                val block = artHeight + dmsDashDp(context, 10) + dmsDashDp(context, 18) +
                    dmsDashDp(context, 18) + dmsDashDp(context, 24) + dmsDashDp(context, 36)
                val top = max(dmsDashDp(context, 8), (height - block) / 2)
                val artLeft = (width - artWidth) / 2f
                artRect.set(artLeft, top.toFloat(), artLeft + artWidth, (top + artHeight).toFloat())
                val titleTop = top + artHeight + dmsDashDp(context, 10)
                titleRect.set(
                    dmsDashDp(context, 8).toFloat(),
                    titleTop.toFloat(),
                    (width - dmsDashDp(context, 8)).toFloat(),
                    (titleTop + dmsDashDp(context, 18)).toFloat(),
                )
                val artistTop = titleTop + dmsDashDp(context, 18)
                artistRect.set(
                    dmsDashDp(context, 8).toFloat(),
                    artistTop.toFloat(),
                    (width - dmsDashDp(context, 8)).toFloat(),
                    (artistTop + dmsDashDp(context, 18)).toFloat(),
                )
                val seekTop = artistTop + dmsDashDp(context, 18)
                seekRect.set(
                    dmsDashDp(context, 6).toFloat(),
                    seekTop.toFloat(),
                    (width - dmsDashDp(context, 6)).toFloat(),
                    (seekTop + dmsDashDp(context, 24)).toFloat(),
                )
                val transportTop = seekTop + dmsDashDp(context, 24)
                val transportWidth = dmsDashDp(context, 28 + 32 + 28 + 16)
                transportRect.set(
                    ((width - transportWidth) / 2f),
                    transportTop.toFloat(),
                    ((width + transportWidth) / 2f),
                    (transportTop + dmsDashDp(context, 36)).toFloat(),
                )
            }

            Mode.Wide -> {
                val pad = dmsDashDp(context, 16)
                val art = min(dmsDashDp(context, 96), height - pad * 2).coerceAtLeast(1)
                val block = dmsDashDp(context, 18 + 20 + 18 + 12 + 24 + 8 + 36)
                val top = max(pad, (height - block) / 2)
                artRect.set(
                    pad.toFloat(),
                    ((height - art) / 2f),
                    (pad + art).toFloat(),
                    ((height + art) / 2f),
                )
                val textLeft = pad + art + pad
                val textRight = (width - pad).toFloat()
                titleRect.set(textLeft.toFloat(), top.toFloat(), textRight, (top + dmsDashDp(context, 18)).toFloat())
                val artistTop = top + dmsDashDp(context, 20)
                artistRect.set(
                    textLeft.toFloat(),
                    artistTop.toFloat(),
                    textRight,
                    (artistTop + dmsDashDp(context, 18)).toFloat(),
                )
                val seekTop = artistTop + dmsDashDp(context, 18) + dmsDashDp(context, 6)
                seekRect.set(textLeft.toFloat(), seekTop.toFloat(), textRight, (seekTop + dmsDashDp(context, 24)).toFloat())
                val transportTop = seekTop + dmsDashDp(context, 24) + dmsDashDp(context, 8)
                transportRect.set(
                    textLeft.toFloat(),
                    transportTop.toFloat(),
                    textRight,
                    (transportTop + dmsDashDp(context, 36)).toFloat(),
                )
            }

            Mode.Large -> {
                val artWidth = min(dmsDashDp(context, 168), width - dmsDashDp(context, 32)).coerceAtLeast(1)
                val artHeight = dmsDashDp(context, 150)
                val block = artHeight + dmsDashDp(context, 12 + 22 + 4 + 18 + 12 + 24 + 10 + 40)
                val top = max(dmsDashDp(context, 12), (height - block) / 2)
                artRect.set(
                    (width - artWidth) / 2f,
                    top.toFloat(),
                    (width + artWidth) / 2f,
                    (top + artHeight).toFloat(),
                )
                val titleTop = top + artHeight + dmsDashDp(context, 12)
                titleRect.set(
                    dmsDashDp(context, 16).toFloat(),
                    titleTop.toFloat(),
                    (width - dmsDashDp(context, 16)).toFloat(),
                    (titleTop + dmsDashDp(context, 22)).toFloat(),
                )
                val artistTop = titleTop + dmsDashDp(context, 22) + dmsDashDp(context, 4)
                artistRect.set(
                    dmsDashDp(context, 16).toFloat(),
                    artistTop.toFloat(),
                    (width - dmsDashDp(context, 16)).toFloat(),
                    (artistTop + dmsDashDp(context, 18)).toFloat(),
                )
                val seekTop = artistTop + dmsDashDp(context, 18) + dmsDashDp(context, 8)
                seekRect.set(
                    dmsDashDp(context, 24).toFloat(),
                    seekTop.toFloat(),
                    (width - dmsDashDp(context, 24)).toFloat(),
                    (seekTop + dmsDashDp(context, 24)).toFloat(),
                )
                val transportTop = seekTop + dmsDashDp(context, 24) + dmsDashDp(context, 10)
                val transportWidth = dmsDashDp(context, 28 + 32 + 28 + 16)
                transportRect.set(
                    (width - transportWidth) / 2f,
                    transportTop.toFloat(),
                    (width + transportWidth) / 2f,
                    (transportTop + dmsDashDp(context, 40)).toFloat(),
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (emptyView.visibility == View.VISIBLE) {
            emptyView.layout(
                (width - emptyView.measuredWidth) / 2,
                (height - emptyView.measuredHeight) / 2,
                (width + emptyView.measuredWidth) / 2,
                (height + emptyView.measuredHeight) / 2,
            )
        }
        place(artHost, artRect)
        artworkView.layout(0, 0, artHost.width, artHost.height)
        artFallback.layout(
            (artHost.width - artFallback.measuredWidth) / 2,
            (artHost.height - artFallback.measuredHeight) / 2,
            (artHost.width + artFallback.measuredWidth) / 2,
            (artHost.height + artFallback.measuredHeight) / 2,
        )
        place(titleView, titleRect)
        place(artistView, artistRect)
        place(seekBar, seekRect)
        place(transport, transportRect)
    }

    private fun place(view: View, rect: RectF) {
        view.layout(
            rect.left.roundToInt(),
            rect.top.roundToInt(),
            rect.right.roundToInt(),
            rect.bottom.roundToInt(),
        )
    }

    private fun measureExact(view: View, width: Int, height: Int) {
        view.measure(
            MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), MeasureSpec.EXACTLY),
        )
    }

    private class TransportButton(
        val holder: FrameLayout,
        val icon: ImageView,
    )

    private fun transportButton(
        context: Context,
        iconRes: Int,
        description: String,
        primary: Boolean = false,
    ): TransportButton {
        val background = if (primary) {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Material3Tokens.Primary)
            }
        } else {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
            }
        }
        val holder = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            contentDescription = description
            this.background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 40)),
                background,
                null,
            )
            AppMotion.installPressFeedback(this)
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(
                if (primary) Material3Tokens.OnPrimary else Material3Tokens.OnSurface,
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        holder.addView(
            icon,
            FrameLayout.LayoutParams(
                dmsDashDp(context, if (primary) 16 else 14),
                dmsDashDp(context, if (primary) 16 else 14),
                Gravity.CENTER,
            ),
        )
        return TransportButton(holder, icon)
    }

    private companion object {
        const val SEEK_MAX = 1000
    }
}

private class DmsDashWallpaperPage(
    context: Context,
    private val onOpenWallpaper: (() -> Unit)?,
    private val onOpenSettings: (() -> Unit)?,
) : FrameLayout(context) {
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(
            dmsDashDp(context, 24),
            dmsDashDp(context, 24),
            dmsDashDp(context, 24),
            dmsDashDp(context, 24),
        )
        background = dmsDashCardBackground(context)
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_wallpaper_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dmsDashDp(context, 40), dmsDashDp(context, 40)))
        addView(dmsDashText(context, "壁纸", 20f, 500, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 12) })
        addView(dmsDashText(
            context,
            "调用系统文件选择器，为桌面更换图片、视频或 HTML 壁纸。",
            12f,
            400,
            Material3Tokens.OnSurfaceVariant,
        ).apply {
            gravity = Gravity.CENTER
            maxLines = 3
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDashDp(context, 6) })
        addView(
            dmsDashActionButton(context, "选择壁纸…", primary = true) { onOpenWallpaper?.invoke() }.apply {
                isEnabled = onOpenWallpaper != null
                alpha = if (isEnabled) 1f else 0.38f
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dmsDashDp(context, 44)).apply {
                topMargin = dmsDashDp(context, 18)
            },
        )
        addView(
            dmsDashActionButton(context, "打开桌面设置…", primary = false) { onOpenSettings?.invoke() }.apply {
                isEnabled = onOpenSettings != null
                alpha = if (isEnabled) 1f else 0.38f
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dmsDashDp(context, 44)).apply {
                topMargin = dmsDashDp(context, 8)
            },
        )
    }

    init {
        addView(card)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1)
        setMeasuredDimension(width, height)
        val cardWidth = min(dmsDashDp(context, 380), width - dmsDashDp(context, 32)).coerceAtLeast(1)
        card.measure(
            MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height - dmsDashDp(context, 32), MeasureSpec.AT_MOST),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top
        val w = card.measuredWidth
        val h = card.measuredHeight
        card.layout((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }
}

private fun dmsDashDp(context: Context, value: Int): Int =
    (value * context.resources.displayMetrics.density).toInt()

private fun dmsDashText(
    context: Context,
    text: String,
    sizeSp: Float,
    weight: Int,
    color: Int,
): TextView = TextView(context).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    includeFontPadding = false
    DmsTypography.apply(this, weight)
}

private fun dmsDashCardBackground(context: Context): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Material3Tokens.SurfaceContainerHigh)
        cornerRadius = dmsDashDp(context, DmsDashView.CardRadiusDp).toFloat()
    }

private fun dmsDashRipple(
    context: Context,
    fill: Int,
    radiusPx: Float,
    rippleColor: Int,
): RippleDrawable {
    val content = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radiusPx
    }
    return RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(rippleColor, 40)),
        content,
        null,
    )
}

private fun dmsDashActionButton(
    context: Context,
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
): MaterialButton = MaterialButton(context).apply {
    this.text = text
    isAllCaps = false
    shapeAppearanceModel = shapeAppearanceModel.withCornerSize(com.google.android.material.shape.RelativeCornerSize(0.5f))
    minHeight = 0
    minimumHeight = 0
    insetTop = 0
    insetBottom = 0
    backgroundTintList = ColorStateList.valueOf(
        if (primary) Material3Tokens.Primary else Material3Tokens.SurfaceContainerHighest,
    )
    setTextColor(if (primary) Material3Tokens.OnPrimary else Material3Tokens.OnSurface)
    DmsTypography.apply(this, 500)
    setOnClickListener { onClick() }
}
