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
import org.json.JSONArray
import org.json.JSONObject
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
        host.removeAllViews()
        views.clear()
        val raw = prefs.getString(KEY_WIDGETS, "[]").orEmpty()
        val array = JSONArray(raw)
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val record = Record(
                id = item.getLong("id"),
                type = DesktopWidgetType.valueOf(item.getString("type")),
                leftPx = item.getInt("leftPx"),
                topPx = item.getInt("topPx"),
            )
            attach(record)
        }
        startTicker()
    }

    fun add(type: DesktopWidgetType) {
        val offset = dp(18) * views.size
        val record = Record(
            id = System.currentTimeMillis(),
            type = type,
            leftPx = dp(24) + offset,
            topPx = dp(48) + offset,
        )
        attach(record)
        persist()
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
            elevation = dp(10).toFloat()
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

        Material3ActionMenu.show(
            anchor = anchor,
            items = listOf(
                Material3ActionMenu.Item(1, "删除组件") { remove(record.id) },
            ),
            gravity = Gravity.CENTER,
        )
    }

    private fun remove(id: Long) {
        val widget = views.remove(id) ?: return
        host.removeView(widget.root)
        persist()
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
        params.leftMargin = params.leftMargin.coerceIn(0, (host.width - view.width).coerceAtLeast(0))
        params.topMargin = params.topMargin.coerceIn(0, (host.height - view.height).coerceAtLeast(0))
        view.layoutParams = params
        record.leftPx = params.leftMargin
        record.topPx = params.topMargin
        if (persist) persist()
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

    private fun persist() {
        val array = JSONArray()
        views.values.forEach { widget ->
            array.put(JSONObject().apply {
                put("id", widget.record.id)
                put("type", widget.record.type.name)
                put("leftPx", widget.record.leftPx)
                put("topPx", widget.record.topPx)
            })
                }
        check(prefs.edit().putString(KEY_WIDGETS, array.toString()).commit()) {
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
        const val PREFS_NAME = "androiddesktop.desktop.widgets.v1"
        const val KEY_WIDGETS = "widgets"
    }
}
