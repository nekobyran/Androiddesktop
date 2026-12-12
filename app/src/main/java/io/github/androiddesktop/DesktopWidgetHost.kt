package io.github.androiddesktop

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Typeface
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
import android.text.format.DateFormat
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
    }

    fun onHostBoundsChanged() {
        views.values.forEach { clampIntoHost(it.record, it.root, persist = false) }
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
        when (widget.record.type) {
            DesktopWidgetType.Clock -> {
                val date = Date()
                val is24Hour = DateFormat.is24HourFormat(context)
                val timePattern = if (is24Hour) "HH:mm" else "h:mm"
                val datePattern = if (is24Hour) "M月d日 EEEE" else "a · M月d日 EEEE"
                widget.value.text = SimpleDateFormat(timePattern, Locale.getDefault()).format(date)
                widget.supporting.text = SimpleDateFormat(datePattern, Locale.getDefault()).format(date)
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
                val date = Date()
                widget.value.text = SimpleDateFormat("d", Locale.getDefault()).format(date)
                widget.supporting.text = SimpleDateFormat("yyyy年M月 · EEEE", Locale.getDefault()).format(date)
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
        host.post { clampIntoHost(record, card, persist = false) }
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
        val longPressRunnable = Runnable {
            if (!moved && view.isAttachedToWindow) {
                longPressTriggered = view.performLongClick()
            }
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
                    }
                    if (moved && !longPressTriggered) {
                        val params = target.layoutParams as FrameLayout.LayoutParams
                        params.leftMargin = startLeft + dx
                        params.topMargin = startTop + dy
                        target.layoutParams = params
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.removeCallbacks(longPressRunnable)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    when {
                        longPressTriggered -> Unit
                        moved -> clampIntoHost(record, target, persist = true)
                        else -> target.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    target.removeCallbacks(longPressRunnable)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
    }

    private fun clampIntoHost(record: Record, view: View, persist: Boolean) {
        if (host.width <= 0 || host.height <= 0) return
        val params = view.layoutParams as FrameLayout.LayoutParams
        val position = DesktopCoreNative.desktopWidgetClampPosition(
            left = params.leftMargin,
            top = params.topMargin,
            hostWidth = (host.width - host.paddingLeft - host.paddingRight).coerceAtLeast(1),
            hostHeight = (host.height - host.paddingTop - host.paddingBottom).coerceAtLeast(1),
            widgetWidth = view.width,
            widgetHeight = view.height,
        )
        params.leftMargin = position[0]
        params.topMargin = position[1]
        view.layoutParams = params
        record.leftPx = position[0]
        record.topPx = position[1]
        if (persist) {
            val next = DesktopCoreNative.desktopWidgetsTransition(
                stateJson = rawState(),
                action = ACTION_MOVE,
                id = record.id,
                widgetType = record.type.nativeId,
                value0 = record.leftPx,
                value1 = record.topPx,
                value2 = 0,
            )
            persistState(next)
        }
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
            .takeIf { it != Int.MIN_VALUE && it > 0 }
            ?.let { String.format(Locale.getDefault(), "%.1f°C", it / 10f) }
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
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private companion object {
        const val ACTION_ADD = 0
        const val ACTION_REMOVE = 1
        const val ACTION_MOVE = 2
        const val PREFS_NAME = "androiddesktop.desktop.widgets.v1"
        const val KEY_WIDGETS = "widgets"
        const val TICK_INTERVAL_MS = 1_000L
    }
}
