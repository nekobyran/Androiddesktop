package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.graphics.ColorUtils
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout

import android.widget.LinearLayout
import android.widget.TextView


import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class DesktopWidgetType {
    Clock,
    Battery,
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

    private data class WidgetView(
        val record: Record,
        val root: View,
        val value: TextView,
        val supporting: TextView,
    )

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val views = linkedMapOf<Long, WidgetView>()
    private var disposed = false

    private val ticker = object : Runnable {
        override fun run() {
            if (disposed) return
            refreshValues()
            handler.postDelayed(this, 1_000L)
        }
    }

        fun restore() {
        views.values.forEach { host.removeView(it.root) }
        views.clear()
        records(DesktopCoreNative.desktopWidgetsNormalize(rawState())).forEach(::attach)
        startTicker()
    }

    fun onHostBoundsChanged() {
        views.values.forEach { clampIntoHost(it.record, it.root, persist = false) }
    }

    fun add(type: DesktopWidgetType) {
        val id = System.currentTimeMillis()
        val next = DesktopCoreNative.desktopWidgetsTransition(
            stateJson = rawState(),
            action = ACTION_ADD,
            id = id,
            widgetType = type.ordinal,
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
    }

    private fun startTicker() {
        disposed = false
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun attach(record: Record) {
        val value = text("--", 28f, true, Material3Tokens.OnSurface)
        val supporting = text("", 11f, false, Material3Tokens.OnSurfaceVariant)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 220),
                dp(18),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 92),
                1,
            )
                        elevation = dp(Material3Tokens.ElevationLevel4Dp).toFloat()

            contentDescription = when (record.type) {
                DesktopWidgetType.Clock -> "桌面时钟小组件"
                DesktopWidgetType.Battery -> "桌面电量小组件"
            }
            addView(value)
            addView(supporting, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            })
                }
        bindDrag(card, record)

        card.setOnLongClickListener {
            showWidgetMenu(card, record)
            true
        }
        card.setOnContextClickListener {
            showWidgetMenu(card, record)
            true
                }

        val params = FrameLayout.LayoutParams(dp(210), dp(92)).apply {

            leftMargin = record.leftPx
            topMargin = record.topPx
        }
        host.addView(card, params)
        views[record.id] = WidgetView(record, card, value, supporting)
        host.post { clampIntoHost(record, card, persist = false) }
        refreshValues()
    }

            private fun showWidgetMenu(anchor: View, record: Record) {

        KotlinDesignActionMenu.show(
            anchor = anchor,
            items = listOf(
                KotlinDesignActionMenu.Item(1, "删除组件", iconRes = R.drawable.ic_delete_24, destructive = true) { remove(record.id) },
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
            widgetType = widget.record.type.ordinal,
            value0 = 0,
            value1 = 0,
            value2 = 0,
        )
        host.removeView(widget.root)
        persistState(next)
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
                widgetType = record.type.ordinal,
                value0 = record.leftPx,
                value1 = record.topPx,
                value2 = 0,
            )
            persistState(next)
        }
    }


    private fun refreshValues() {
        val battery = batterySnapshot()
        val now = Date()
        views.values.forEach { widget ->
            when (widget.record.type) {
                DesktopWidgetType.Clock -> {
                    widget.value.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
                    widget.supporting.text = SimpleDateFormat("M月d日 EEEE", Locale.getDefault()).format(now)
                }
                DesktopWidgetType.Battery -> {
                    widget.value.text = if (battery.first >= 0) "${battery.first}%" else "--"
                    widget.supporting.text = battery.second
                }
            }
        }
    }

    private fun batterySnapshot(): Pair<Int, String> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1 to "电池状态不可用"
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        val status = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "正在充电"
            BatteryManager.BATTERY_STATUS_FULL -> "已充满"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "正在使用电池"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "未充电"
            else -> "电池"
        }
        return percent to status
    }

            private fun records(stateJson: String): List<Record> {
        val ids = DesktopCoreNative.desktopWidgetIds(stateJson)
        val data = DesktopCoreNative.desktopWidgetData(stateJson)
        require(data.size == ids.size * 3) { "Desktop widget state shape mismatch" }
        return List(ids.size) { index ->
            val offset = index * 3
            Record(
                id = ids[index],
                type = DesktopWidgetType.entries[data[offset]],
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
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

        private companion object {
        const val ACTION_ADD = 0
        const val ACTION_REMOVE = 1
        const val ACTION_MOVE = 2
        const val PREFS_NAME = "androiddesktop.desktop.widgets.v1"
        const val KEY_WIDGETS = "widgets"
    }

}
