package io.github.androiddesktop

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.net.Inet4Address
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** nativeId 与 androiddesktop-core 的 DesktopWidgetTypeCore 一一对应，勿重排。 */
enum class DesktopWidgetType(val nativeId: Int) {
    Clock(0),
    Battery(1),
    Calendar(2),
    Network(3),
    Storage(4),
    Memory(5),
}

/** 桌面小组件选择器展示名。 */
fun DesktopWidgetType.mobileLabel(): String = when (this) {
    DesktopWidgetType.Clock -> "时钟"
    DesktopWidgetType.Battery -> "电量"
    DesktopWidgetType.Calendar -> "日历"
    DesktopWidgetType.Network -> "网络"
    DesktopWidgetType.Storage -> "存储"
    DesktopWidgetType.Memory -> "内存"
}

/** Small persistent desktop widgets rendered below app windows and above the wallpaper. */
class DesktopWidgetHost(
    private val context: Context,
    private val host: FrameLayout,
) {
    private data class Record(
        val id: Long,
        val type: DesktopWidgetType,
        var leftPx: Int,
        var topPx: Int,
    )

    private data class WidgetUi(
        val root: LinearLayout,
        val icon: ImageView?,
        val value: TextView,
        val supporting: TextView,
        val detail: TextView?,
        val progress: LinearProgressIndicator?,
    )

    private data class WidgetView(
        val record: Record,
        val root: View,
        val icon: ImageView?,
        val value: TextView,
        val supporting: TextView,
        val detail: TextView?,
        val progress: LinearProgressIndicator?,
        var nextRefreshAt: Long = 0L,
    )

    private data class WidgetPosition(
        val left: Int,
        val top: Int,
    )

    private data class BatterySnapshot(
        val percent: Int,
        val status: String,
        val temperature: String?,
        val charging: Boolean,
    )

    private data class NetworkSnapshot(
        val title: String,
        val status: String,
        val detail: String,
        val iconRes: Int,
    )

    private data class StorageSnapshot(
        val percent: Int,
        val supporting: String,
        val detail: String,
    )

    private data class MemorySnapshot(
        val percent: Int,
        val supporting: String,
        val detail: String,
        val lowMemory: Boolean,
    )

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val views = linkedMapOf<Long, WidgetView>()
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private var disposed = false
    private var networkCallbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshNetworkWidgetsAsync()

        override fun onLost(network: Network) = refreshNetworkWidgetsAsync()

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            refreshNetworkWidgetsAsync()

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            refreshNetworkWidgetsAsync()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (disposed) return
            refreshDueWidgets()
            handler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    fun restore() {
        views.values.forEach { host.removeView(it.root) }
        views.clear()
        unregisterNetworkCallback()
        records(DesktopCoreNative.desktopWidgetsNormalize(rawState())).forEach(::attach)
        startTicker()
        host.post { if (!disposed) relayoutWidgets(persist = true) }
    }

    fun onHostBoundsChanged() {
        if (!disposed) relayoutWidgets(persist = true)
    }

    fun preview(type: DesktopWidgetType): android.graphics.Bitmap {
        val ui = buildWidgetUi(type)
        refreshWidget(WidgetView(Record(-1L, type, 0, 0), ui.root, ui.icon, ui.value, ui.supporting, ui.detail, ui.progress))
        val (w, h) = widgetSize(type)
        ui.root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        ui.root.layout(0, 0, w, h)
        return android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also {
            ui.root.draw(android.graphics.Canvas(it))
        }
    }

    fun add(type: DesktopWidgetType) {
        val existingIds = records(rawState()).mapTo(HashSet<Long>()) { it.id }
        var id = System.currentTimeMillis()
        while (!existingIds.add(id)) id++
        val next = DesktopCoreNative.desktopWidgetsTransition(
            stateJson = rawState(),
            action = ACTION_ADD,
            id = id,
            widgetType = type.nativeId,
            value0 = dp(24),
            value1 = dp(48),
            value2 = dp(18),
        )
        val record = records(next).single { it.id == id }
        attach(record)
        persistState(next)
        startTicker()
        if (hostContentSize() != null) {
            relayoutWidgets(persist = true, newId = id)
        } else {
            host.post { if (!disposed) relayoutWidgets(persist = true, newId = id) }
        }
    }

    fun dispose() {
        disposed = true
        handler.removeCallbacks(ticker)
        unregisterNetworkCallback()
    }

    private fun startTicker() {
        disposed = false
        handler.removeCallbacks(ticker)
        if (views.isNotEmpty()) handler.post(ticker)
    }

    private fun stopTicker() {
        handler.removeCallbacks(ticker)
    }

    private fun refreshDueWidgets() {
        val now = SystemClock.elapsedRealtime()
        views.values.toList().forEach { widget ->
            if (now >= widget.nextRefreshAt) refreshWidget(widget)
        }
    }

    private fun refreshWidget(widget: WidgetView) {
        val now = SystemClock.elapsedRealtime()
        val nowMillis = System.currentTimeMillis()
        when (widget.record.type) {
            DesktopWidgetType.Clock -> {
                widget.value.text = DesktopClockFormat.time(context, nowMillis)
                widget.supporting.text = DesktopClockFormat.date(context, nowMillis)
            }
            DesktopWidgetType.Battery -> {
                val battery = batterySnapshot()
                widget.value.text = if (battery.percent >= 0) "${battery.percent}%" else "--"
                widget.supporting.text = battery.status
                widget.detail?.text = battery.temperature?.let { "电池温度 $it" } ?: "本机电池"
                setProgress(
                    widget = widget,
                    percent = battery.percent,
                    warning = !battery.charging && battery.percent in 0..15,
                )
            }
            DesktopWidgetType.Calendar -> {
                val date = Date(nowMillis)
                widget.value.text = SimpleDateFormat("d", Locale.getDefault()).format(date)
                widget.supporting.text = DesktopClockFormat.date(context, nowMillis)
            }
            DesktopWidgetType.Network -> {
                val network = networkSnapshot()
                widget.icon?.setImageResource(network.iconRes)
                widget.value.text = network.title
                widget.supporting.text = network.status
                widget.detail?.text = network.detail
            }
            DesktopWidgetType.Storage -> {
                val storage = storageSnapshot()
                widget.value.text = if (storage.percent >= 0) "${storage.percent}%" else "--"
                widget.supporting.text = storage.supporting
                widget.detail?.text = storage.detail
                setProgress(widget = widget, percent = storage.percent, warning = storage.percent >= 92)
            }
            DesktopWidgetType.Memory -> {
                val memory = memorySnapshot()
                widget.value.text = if (memory.percent >= 0) "${memory.percent}%" else "--"
                widget.supporting.text = memory.supporting
                widget.detail?.text = memory.detail
                setProgress(
                    widget = widget,
                    percent = memory.percent,
                    warning = memory.lowMemory || memory.percent >= 92,
                )
            }
        }
        widget.nextRefreshAt = now + refreshIntervalMs(widget.record.type)
    }

    private fun setProgress(widget: WidgetView, percent: Int, warning: Boolean) {
        val progress = widget.progress ?: return
        if (percent >= 0) {
            progress.setProgressCompat(percent, false)
            progress.setIndicatorColor(if (warning) Material3Tokens.Error else Material3Tokens.Primary)
        } else {
            progress.setProgressCompat(0, false)
        }
    }

    private fun refreshIntervalMs(type: DesktopWidgetType): Long = when (type) {
        DesktopWidgetType.Clock -> 1_000L
        DesktopWidgetType.Battery -> 10_000L
        DesktopWidgetType.Calendar -> 30_000L
        DesktopWidgetType.Network -> 15_000L
        DesktopWidgetType.Storage -> 15_000L
        DesktopWidgetType.Memory -> 2_000L
    }

    private fun attach(record: Record) {
        val ui = buildWidgetUi(record.type)
        val card = ui.root
        card.contentDescription = "桌面${record.type.mobileLabel()}小组件"
        bindDrag(card, record)
        card.setOnLongClickListener {
            showWidgetMenu(card, record)
            true
        }
        card.setOnContextClickListener {
            showWidgetMenu(card, record)
            true
        }

        val (widthDp, heightDp) = widgetSize(record.type)
        val params = FrameLayout.LayoutParams(dp(widthDp), dp(heightDp)).apply {
            leftMargin = record.leftPx
            topMargin = record.topPx
        }
        host.addView(card, params)
        val widget = WidgetView(
            record = record,
            root = card,
            icon = ui.icon,
            value = ui.value,
            supporting = ui.supporting,
            detail = ui.detail,
            progress = ui.progress,
        )
        views[record.id] = widget
        refreshWidget(widget)
        if (record.type == DesktopWidgetType.Network) ensureNetworkCallback()
    }

    private fun buildWidgetUi(type: DesktopWidgetType): WidgetUi = when (type) {
        DesktopWidgetType.Clock,
        DesktopWidgetType.Calendar,
        -> buildHeroWidget(type)
        DesktopWidgetType.Battery -> buildInfoWidget(
            iconRes = R.drawable.ic_battery_24,
            withProgress = true,
            withDetail = true,
        )
        DesktopWidgetType.Network -> buildInfoWidget(
            iconRes = R.drawable.ic_wifi_24,
            withProgress = false,
            withDetail = true,
        )
        DesktopWidgetType.Storage -> buildInfoWidget(
            iconRes = R.drawable.ic_storage_24,
            withProgress = true,
            withDetail = true,
        )
        DesktopWidgetType.Memory -> buildInfoWidget(
            iconRes = R.drawable.ic_memory_24,
            withProgress = true,
            withDetail = true,
        )
    }

    private fun buildHeroWidget(type: DesktopWidgetType): WidgetUi {
        val value = text(
            value = "--",
            sizeSp = if (type == DesktopWidgetType.Calendar) 38f else 36f,
            bold = true,
            color = Material3Tokens.OnSurface,
        )
        val supporting = text("", 12f, false, Material3Tokens.OnSurfaceVariant)
        DesktopTypography.bind(value, DesktopFontRole.Numeric, 700)
        val card = newCard().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(value)
            addView(
                supporting,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) },
            )
        }
        return WidgetUi(card, null, value, supporting, null, null)
    }

    private fun buildInfoWidget(
        iconRes: Int,
        withProgress: Boolean,
        withDetail: Boolean,
    ): WidgetUi {
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = Material3Tokens.surface(Material3Tokens.PrimaryContainer, dp(21))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val value = text(
            value = "--",
            sizeSp = 25f,
            bold = true,
            color = Material3Tokens.OnSurface,
        )
        val supporting = text("", 11f, false, Material3Tokens.OnSurfaceVariant)
        if (withProgress) {
            DesktopTypography.bind(value, DesktopFontRole.Numeric, 700)
        }
        val detail = if (withDetail) {
            text(
                value = "",
                sizeSp = 10f,
                bold = false,
                color = ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 210),
            )
        } else {
            null
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(value)
            addView(
                supporting,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(1) },
            )
            if (detail != null) {
                addView(
                    detail,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(
                column,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                },
            )
        }
        val card = newCard().apply {
            addView(
                header,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val progress = if (withProgress) {
            LinearProgressIndicator(context).apply {
                isIndeterminate = false
                max = 100
                trackThickness = dp(5)
                trackCornerRadius = dp(3)
                trackColor = Material3Tokens.SurfaceContainer
                setIndicatorColor(Material3Tokens.Primary)
            }
        } else {
            null
        }
        if (progress != null) {
            card.addView(
                progress,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(10),
                ).apply { topMargin = dp(9) },
            )
        }
        return WidgetUi(card, icon, value, supporting, detail, progress)
    }

    private fun newCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 244),
            dp(20),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 96),
            1,
        )
        elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()
    }

    private fun widgetSize(type: DesktopWidgetType): Pair<Int, Int> = when (type) {
        DesktopWidgetType.Clock -> 216 to 96
        DesktopWidgetType.Calendar -> 216 to 108
        DesktopWidgetType.Battery -> 228 to 118
        DesktopWidgetType.Network -> 240 to 110
        DesktopWidgetType.Storage,
        DesktopWidgetType.Memory,
        -> 240 to 126
    }

    private fun showWidgetMenu(anchor: View, record: Record) {
        KotlinDesignActionMenu.show(
            anchor = anchor,
            items = listOf(
                KotlinDesignActionMenu.Item(
                    1,
                    "删除组件",
                    iconRes = R.drawable.ic_delete_24,
                    destructive = true,
                ) { remove(record.id) },
            ),
            gravity = Gravity.CENTER,
        )
    }

    private fun remove(id: Long) {
        val widget = views.remove(id) ?: return
        val next = DesktopCoreNative.desktopWidgetsTransition(
            stateJson = rawState(),
            action = ACTION_REMOVE,
            id = id,
            widgetType = widget.record.type.nativeId,
            value0 = 0,
            value1 = 0,
            value2 = 0,
        )
        host.removeView(widget.root)
        persistState(next)
        if (views.values.none { it.record.type == DesktopWidgetType.Network }) {
            unregisterNetworkCallback()
        }
        if (views.isEmpty()) stopTicker()
    }

    private fun bindDrag(view: View, record: Record) {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        var moved = false
        var longPressTriggered = false
        var visualDragging = false
        var startElevation = 0f
        val startPositions = linkedMapOf<Long, WidgetPosition>()
        val longPressRunnable = Runnable {
            if (!moved && view.isAttachedToWindow) {
                longPressTriggered = view.performLongClick()
            }
        }
        fun endVisualDrag() {
            if (visualDragging) {
                view.elevation = startElevation
                visualDragging = false
            }
        }
        fun restoreStartPositions() {
            val widgets = views.values.toList()
            if (widgets.isEmpty()) return
            val positions = IntArray(widgets.size * 2)
            widgets.forEachIndexed { index, widget ->
                val position = startPositions[widget.record.id]
                positions[index * 2] = position?.left ?: widget.record.leftPx
                positions[index * 2 + 1] = position?.top ?: widget.record.topPx
            }
            applyWidgetPositions(widgets, positions)
        }
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val params = target.layoutParams as FrameLayout.LayoutParams
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLeft = params.leftMargin
                    startTop = params.topMargin
                    moved = false
                    longPressTriggered = false
                    visualDragging = false
                    startPositions.clear()
                    views.values.forEach { widget ->
                        val widgetParams = widget.root.layoutParams as FrameLayout.LayoutParams
                        startPositions[widget.record.id] = WidgetPosition(
                            widgetParams.leftMargin,
                            widgetParams.topMargin,
                        )
                    }
                    target.removeCallbacks(longPressRunnable)
                    target.postDelayed(longPressRunnable, longPressTimeoutMs)
                    target.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!moved && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                        moved = true
                        target.removeCallbacks(longPressRunnable)
                        if (!longPressTriggered) {
                            startElevation = target.elevation
                            target.elevation = startElevation + dp(4)
                            target.bringToFront()
                            visualDragging = true
                        }
                    }
                    if (moved && !longPressTriggered) {
                        previewDrag(
                            widgets = views.values.toList(),
                            draggedId = record.id,
                            desiredLeft = startLeft + dx,
                            desiredTop = startTop + dy,
                            startPositions = startPositions,
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.removeCallbacks(longPressRunnable)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    when {
                        longPressTriggered -> Unit
                        moved -> {
                            val dx = (event.rawX - downRawX).roundToInt()
                            val dy = (event.rawY - downRawY).roundToInt()
                            val widgets = views.values.toList()
                            val hostSize = hostContentSize()
                            if (hostSize != null && widgets.isNotEmpty()) {
                                val (widths, heights) = widgetSizesPx(widgets)
                                val positions = resolveDragPositions(
                                    widgets = widgets,
                                    widths = widths,
                                    heights = heights,
                                    draggedId = record.id,
                                    desiredLeft = startLeft + dx,
                                    desiredTop = startTop + dy,
                                    hostSize = hostSize,
                                    startPositions = startPositions,
                                )
                                commitWidgetPositions(widgets, positions)
                            } else {
                                restoreStartPositions()
                            }
                            endVisualDrag()
                        }
                        else -> target.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    target.removeCallbacks(longPressRunnable)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    if (moved) restoreStartPositions()
                    endVisualDrag()
                    true
                }
                else -> false
            }
        }
    }

    private fun hostContentSize(): Pair<Int, Int>? {
        val width = host.width - host.paddingLeft - host.paddingRight
        val height = host.height - host.paddingTop - host.paddingBottom
        return if (width > 0 && height > 0) width to height else null
    }

    private fun widgetSizesPx(widgets: List<WidgetView>): Pair<IntArray, IntArray> {
        val widths = IntArray(widgets.size)
        val heights = IntArray(widgets.size)
        widgets.forEachIndexed { index, widget ->
            val (widthDp, heightDp) = widgetSize(widget.record.type)
            widths[index] = dp(widthDp)
            heights[index] = dp(heightDp)
        }
        return widths to heights
    }

    private fun clampedSnappedPositions(
        widgets: List<WidgetView>,
        widths: IntArray,
        heights: IntArray,
        hostSize: Pair<Int, Int>,
    ): IntArray {
        val step = dp(WIDGET_SNAP_STEP_DP)
        val positions = IntArray(widgets.size * 2)
        widgets.forEachIndexed { index, widget ->
            val snapped = DesktopWidgetNative.desktopWidgetsSnapPosition(
                left = widget.record.leftPx,
                top = widget.record.topPx,
                widgetWidth = widths[index],
                widgetHeight = heights[index],
                hostWidth = hostSize.first,
                hostHeight = hostSize.second,
                step = step,
            )
            positions[index * 2] = snapped[0]
            positions[index * 2 + 1] = snapped[1]
        }
        return positions
    }

    private fun applyWidgetPositions(widgets: List<WidgetView>, positions: IntArray) {
        require(positions.size == widgets.size * 2) { "Desktop widget positions shape mismatch" }
        widgets.forEachIndexed { index, widget ->
            val params = widget.root.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = positions[index * 2]
            params.topMargin = positions[index * 2 + 1]
            widget.root.layoutParams = params
        }
    }

    private fun commitWidgetPositions(widgets: List<WidgetView>, positions: IntArray) {
        require(positions.size == widgets.size * 2) { "Desktop widget positions shape mismatch" }
        var stateJson = rawState()
        var changed = false
        widgets.forEachIndexed { index, widget ->
            val left = positions[index * 2]
            val top = positions[index * 2 + 1]
            val params = widget.root.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = left
            params.topMargin = top
            widget.root.layoutParams = params
            if (widget.record.leftPx != left || widget.record.topPx != top) {
                stateJson = DesktopCoreNative.desktopWidgetsTransition(
                    stateJson = stateJson,
                    action = ACTION_MOVE,
                    id = widget.record.id,
                    widgetType = widget.record.type.nativeId,
                    value0 = left,
                    value1 = top,
                    value2 = 0,
                )
                widget.record.leftPx = left
                widget.record.topPx = top
                changed = true
            }
        }
        if (changed) persistState(stateJson)
    }

    private fun relayoutWidgets(
        persist: Boolean,
        newId: Long? = null,
        preferredId: Long = 0L,
    ) {
        val widgets = views.values.toList()
        if (widgets.isEmpty()) return
        val hostSize = hostContentSize() ?: return
        val (widths, heights) = widgetSizesPx(widgets)
        val gap = dp(WIDGET_COLLISION_GAP_DP)
        val step = dp(WIDGET_SNAP_STEP_DP)
        val positions = if (newId != null) {
            DesktopWidgetNative.desktopWidgetsPlaceNew(
                stateJson = rawState(),
                widths = widths,
                heights = heights,
                newId = newId,
                hostWidth = hostSize.first,
                hostHeight = hostSize.second,
                gap = gap,
                step = step,
            )
        } else {
            DesktopWidgetNative.desktopWidgetsResolveLayout(
                stateJson = rawState(),
                widths = widths,
                heights = heights,
                hostWidth = hostSize.first,
                hostHeight = hostSize.second,
                gap = gap,
                step = step,
                preferredId = preferredId,
            )
        }
        val resolved = if (positions.size == widgets.size * 2) {
            positions
        } else {
            clampedSnappedPositions(widgets, widths, heights, hostSize)
        }
        if (persist) {
            commitWidgetPositions(widgets, resolved)
        } else {
            applyWidgetPositions(widgets, resolved)
        }
    }

    private fun resolveDragPositions(
        widgets: List<WidgetView>,
        widths: IntArray,
        heights: IntArray,
        draggedId: Long,
        desiredLeft: Int,
        desiredTop: Int,
        hostSize: Pair<Int, Int>,
        startPositions: Map<Long, WidgetPosition>,
    ): IntArray {
        val gap = dp(WIDGET_COLLISION_GAP_DP)
        val step = dp(WIDGET_SNAP_STEP_DP)
        val preview = DesktopWidgetNative.desktopWidgetsDragPreview(
            stateJson = rawState(),
            widths = widths,
            heights = heights,
            draggedId = draggedId,
            draggedLeft = desiredLeft,
            draggedTop = desiredTop,
            hostWidth = hostSize.first,
            hostHeight = hostSize.second,
            gap = gap,
            step = step,
        )
        if (preview.size == widgets.size * 2) return preview
        val fallback = IntArray(widgets.size * 2)
        widgets.forEachIndexed { index, widget ->
            if (widget.record.id == draggedId) {
                val snapped = DesktopWidgetNative.desktopWidgetsSnapPosition(
                    left = desiredLeft,
                    top = desiredTop,
                    widgetWidth = widths[index],
                    widgetHeight = heights[index],
                    hostWidth = hostSize.first,
                    hostHeight = hostSize.second,
                    step = step,
                )
                fallback[index * 2] = snapped[0]
                fallback[index * 2 + 1] = snapped[1]
            } else {
                val start = startPositions[widget.record.id]
                fallback[index * 2] = start?.left ?: widget.record.leftPx
                fallback[index * 2 + 1] = start?.top ?: widget.record.topPx
            }
        }
        return fallback
    }

    private fun previewDrag(
        widgets: List<WidgetView>,
        draggedId: Long,
        desiredLeft: Int,
        desiredTop: Int,
        startPositions: Map<Long, WidgetPosition>,
    ) {
        val hostSize = hostContentSize() ?: return
        if (widgets.none { it.record.id == draggedId }) return
        val (widths, heights) = widgetSizesPx(widgets)
        val positions = resolveDragPositions(
            widgets = widgets,
            widths = widths,
            heights = heights,
            draggedId = draggedId,
            desiredLeft = desiredLeft,
            desiredTop = desiredTop,
            hostSize = hostSize,
            startPositions = startPositions,
        )
        applyWidgetPositions(widgets, positions)
    }

    private fun batterySnapshot(): BatterySnapshot {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return BatterySnapshot(-1, "电池状态不可用", null, false)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        val statusCode = intent.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN,
        )
        val status = when (statusCode) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "正在充电"
            BatteryManager.BATTERY_STATUS_FULL -> "已充满"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "正在使用电池"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "未充电"
            else -> "电池"
        }
        val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            .takeIf { it != Int.MIN_VALUE }
            ?.let { WeatherPreferences(context).hardwareTemperature(it / 10.0) }
        val charging = statusCode == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusCode == BatteryManager.BATTERY_STATUS_FULL
        return BatterySnapshot(percent, status, temperature, charging)
    }

    private fun networkSnapshot(): NetworkSnapshot {
        val manager = connectivity ?: return NetworkSnapshot(
            "未连接",
            "网络服务不可用",
            "系统未提供连接服务",
            R.drawable.ic_wifi_24,
        )
        val network = manager.activeNetwork ?: return NetworkSnapshot(
            "未连接",
            "没有可用网络",
            "打开系统设置连接网络",
            R.drawable.ic_wifi_24,
        )
        val capabilities = manager.getNetworkCapabilities(network) ?: return NetworkSnapshot(
            "未连接",
            "没有可用网络",
            "打开系统设置连接网络",
            R.drawable.ic_wifi_24,
        )
        val link = manager.getLinkProperties(network)
        val title: String
        val iconRes: Int
        when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
                title = "VPN"
                iconRes = R.drawable.ic_language_24
            }
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                title = "Wi-Fi"
                iconRes = R.drawable.ic_wifi_24
            }
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                title = "移动网络"
                iconRes = R.drawable.ic_language_24
            }
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                title = "以太网"
                iconRes = R.drawable.ic_desktop_24
            }
            else -> {
                title = "网络"
                iconRes = R.drawable.ic_language_24
            }
        }
        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val status = if (validated) "已连接 · 可上网" else "已连接 · 无互联网"
        val address = link?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?.address
            ?.hostAddress
        val interfaceName = link?.interfaceName
        val detail = when {
            address != null && interfaceName != null -> "$address · $interfaceName"
            address != null -> address
            interfaceName != null -> interfaceName
            else -> "网络已连接"
        }
        return NetworkSnapshot(title, status, detail, iconRes)
    }

    private fun storageSnapshot(): StorageSnapshot {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        val total = stat.totalBytes
        val available = stat.availableBytes
        val used = (total - available).coerceAtLeast(0)
        val percent = if (total > 0) (used * 100 / total).toInt() else -1
        return StorageSnapshot(
            percent = percent,
            supporting = "剩余 ${Formatter.formatFileSize(context, available)}",
            detail = "共 ${Formatter.formatFileSize(context, total)} · 内部存储",
        )
    }

    private fun memorySnapshot(): MemorySnapshot {
        val manager = activityManager ?: return MemorySnapshot(
            percent = -1,
            supporting = "内存状态不可用",
            detail = "系统未提供内存服务",
            lowMemory = false,
        )
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val used = (info.totalMem - info.availMem).coerceAtLeast(0)
        val percent = if (info.totalMem > 0) (used * 100 / info.totalMem).toInt() else -1
        return MemorySnapshot(
            percent = percent,
            supporting = "可用 ${Formatter.formatFileSize(context, info.availMem)}",
            detail = "共 ${Formatter.formatFileSize(context, info.totalMem)} · 运行内存",
            lowMemory = info.lowMemory,
        )
    }

    private fun refreshNetworkWidgetsAsync() {
        handler.post {
            if (!disposed) refreshNetworkWidgets()
        }
    }

    private fun refreshNetworkWidgets() {
        views.values
            .filter { it.record.type == DesktopWidgetType.Network }
            .forEach { refreshWidget(it) }
    }

    private fun ensureNetworkCallback() {
        if (networkCallbackRegistered) return
        val manager = connectivity ?: return
        manager.registerDefaultNetworkCallback(networkCallback)
        networkCallbackRegistered = true
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        connectivity?.unregisterNetworkCallback(networkCallback)
    }

    private fun records(stateJson: String): List<Record> {
        val ids = DesktopCoreNative.desktopWidgetIds(stateJson)
        val data = DesktopCoreNative.desktopWidgetData(stateJson)
        require(data.size == ids.size * 3) { "Desktop widget state shape mismatch" }
        return List(ids.size) { index ->
            val offset = index * 3
            val type = DesktopWidgetType.entries.firstOrNull { it.nativeId == data[offset] }
                ?: error("Unknown desktop widget type id: ${data[offset]}")
            Record(
                id = ids[index],
                type = type,
                leftPx = data[offset + 1],
                topPx = data[offset + 2],
            )
        }
    }

    private fun rawState(): String = prefs.getString(KEY_WIDGETS, "[]").orEmpty()

    private fun persistState(stateJson: String) {
        check(prefs.edit().putString(KEY_WIDGETS, stateJson).commit()) {
            "Failed to persist desktop widgets"
        }
    }

    private fun text(value: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(context).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        DesktopTypography.bind(this, weight = if (bold) 700 else 400)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private companion object {
        const val ACTION_ADD = 0
        const val ACTION_REMOVE = 1
        const val ACTION_MOVE = 2
        const val PREFS_NAME = "androiddesktop.desktop.widgets.v1"
        const val KEY_WIDGETS = "widgets"
        const val TICK_INTERVAL_MS = 1_000L
        const val WIDGET_COLLISION_GAP_DP = 8
        const val WIDGET_SNAP_STEP_DP = 8
    }
}
