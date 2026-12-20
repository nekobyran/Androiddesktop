package io.github.androiddesktop

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt

/** Android dashboard for the Nyxuri weather entry. A city is always chosen explicitly. */
internal class DesktopWeatherDialog(context: Context) : Dialog(context) {
    private val preferences = WeatherPreferences(context)
    private val header = row()
    private val content = column()
    private val scroll = ScrollView(context)
    private val panel = column()
    private val worker = Executors.newSingleThreadExecutor()
    private var job: Future<*>? = null
    private var request = 0
    private var lastReport: WeatherReport? = null

    private fun dp(value: Int) = (context.resources.displayMetrics.density * value).roundToInt()
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun line(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)

    private fun label(value: String, size: Int, accent: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        includeFontPadding = false
        setTextColor(if (accent) Material3Tokens.Primary else Material3Tokens.OnSurface)
        if (size >= 16) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun button(value: String, action: () -> Unit) = label(value, 15, true).apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(46)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = Material3Tokens.ripple(Material3Tokens.SecondaryContainer, dp(24))
        setTextColor(Material3Tokens.OnSecondaryContainer)
        setOnClickListener { action() }
    }

    private fun icon(id: Int, name: String, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(id)
        setColorFilter(Material3Tokens.OnSurface)
        contentDescription = name
        background = Material3Tokens.ripple(Color.TRANSPARENT, dp(22))
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { action() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        panel.background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(30),
            Material3Tokens.OutlineVariant, dp(1))
        panel.setPadding(dp(18), dp(14), dp(18), dp(18))
        panel.isClickable = true
        panel.addView(header, line())
        scroll.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        val outer = object : FrameLayout(context) {
            override fun onMeasure(w: Int, h: Int) {
                panel.layoutParams.width = (MeasureSpec.getSize(w) - dp(24)).coerceIn(1, dp(560))
                panel.layoutParams.height = (MeasureSpec.getSize(h) - dp(32)).coerceIn(1, dp(820))
                super.onMeasure(w, h)
            }
        }
        outer.setOnClickListener { dismiss() }
        outer.addView(panel, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        setContentView(outer)
        window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        val city = preferences.city
        if (city == null) showEditor() else load(city, false)
    }

    override fun onStop() {
        cancelRequest()
        worker.shutdownNow()
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_DOWN) dismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun cancelRequest() {
        request++
        job?.cancel(true)
        job = null
    }

    private fun begin(title: String, edit: Boolean) {
        cancelRequest()
        header.removeAllViews()
        content.removeAllViews()
        scroll.scrollTo(0, 0)
        header.addView(label(title, 20).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, weight())
        if (!edit) {
            header.addView(icon(R.drawable.ic_edit_24, "编辑天气位置", ::showEditor))
            header.addView(icon(R.drawable.ic_refresh_24, "刷新天气") { preferences.city?.let { load(it, true) } })
        }
        header.addView(icon(R.drawable.ic_close_24, "关闭天气", ::dismiss))
    }

    private fun showEditor() {
        begin("天气位置", true)
        val previous = preferences.city
        val input = EditText(context).apply {
            hint = "输入城市名"
            contentDescription = "天气城市"
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setText(previous?.label?.substringBefore(',').orEmpty())
            selectAll()
        }
        val results = column()
        fun search() {
            val query = input.text.toString().trim()
            if (query.isBlank()) {
                input.error = "请输入城市名"
                return
            }
            cancelRequest()
            hideKeyboard(input)
            results.removeAllViews()
            results.addView(progress(), line(12))
            val serial = request
            job = worker.submit {
                val response = runCatching { DesktopWeatherData.search(query) }
                panel.post {
                    if (serial != request) return@post
                    results.removeAllViews()
                    response.onSuccess { cities ->
                        if (cities.isEmpty()) results.addView(label("没有找到该城市，请换一个名称", 14), line(12))
                        cities.forEach { city ->
                            results.addView(button(city.label) {
                                preferences.city = city
                                load(city, false)
                            }, line(8))
                        }
                    }.onFailure { results.addView(label("城市搜索失败。${failureReason(it)}", 14), line(12)) }
                }
            }
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) search()
            action == EditorInfo.IME_ACTION_SEARCH
        }
        content.addView(label("搜索时向 Open-Meteo 发送城市名，选择后发送该城市的坐标获取预报。不读取设备位置。", 14))
        content.addView(row().apply {
            addView(input, weight())
            addView(button("搜索", ::search))
        }, line(12))
        content.addView(results, line())
        if (previous != null) {
            content.addView(button("返回 ${previous.label}") {
                hideKeyboard(input)
                load(previous, false)
            }, line(16))
            content.addView(button("清除天气位置") {
                preferences.city = null
                lastReport = null
                hideKeyboard(input)
                showEditor()
            }, line(8))
        }
        attribution()
    }

    private fun hideKeyboard(input: EditText) {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    private fun progress() = LinearProgressIndicator(context).apply { isIndeterminate = true }

    private fun failureReason(error: Throwable): String {
        android.util.Log.w("DesktopWeather", "Weather request failed", error)
        return when (error) {
            is java.io.IOException -> "无法连接天气服务，请检查网络或稍后重试。"
            is IllegalArgumentException -> "天气服务暂未返回完整数据，请稍后重试。"
            else -> "天气服务暂不可用。"
        }
    }

    private fun load(city: WeatherCity, force: Boolean) {
        begin(city.label, false)
        content.addView(progress(), line(8))
        content.addView(label("正在更新天气", 14), line(12))
        val serial = request
        val app = context.applicationContext
        val existing = lastReport?.takeIf { it.city == city }
        job = worker.submit {
            val result = runCatching { DesktopWeatherData.forecast(app, city, force) }
            val report = result.getOrNull() ?: existing ?: DesktopWeatherData.cached(app, city)
            panel.post {
                if (serial != request) return@post
                content.removeAllViews()
                result.onFailure {
                    val suffix = if (report != null) "，显示上次保存的预报" else ""
                    content.addView(label("天气更新失败$suffix。${failureReason(it)}", 14), line(8))
                    content.addView(button("重试") { load(city, true) }, line(8))
                }
                if (report != null) {
                    lastReport = report
                    showReport(report)
                }
                attribution()
            }
        }
    }

    private fun weatherIcon(code: Int, size: Int) = ImageView(context).apply {
        setImageResource(when (code) {
            0, 1 -> R.drawable.ic_wb_sunny_24
            2, 3, 45, 48 -> R.drawable.ic_cloud_24
            in 71..77, 85, 86 -> R.drawable.ic_ac_unit_24
            in 95..99 -> R.drawable.ic_flash_on_24
            else -> R.drawable.ic_grain_24
        })
        imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
        contentDescription = DesktopWeatherData.describe(code)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun showReport(report: WeatherReport) {
        fun temp(value: Double) = preferences.temperature(value)
        fun rain(value: Int?) = value?.let { "$it%" } ?: "暂无"
        content.addView(label("当地时间  ${report.time.replace('T', ' ')}", 13).apply { gravity = Gravity.CENTER }, line(6))
        content.addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(26))
            setPadding(dp(12), dp(14), dp(12), dp(16))
            addView(label(DesktopWeatherData.describe(report.code), 24).apply { gravity = Gravity.CENTER })
            addView(row().apply {
                gravity = Gravity.CENTER
                addView(label(temp(report.celsius), 56).apply { setTextColor(Material3Tokens.OnSecondaryContainer) })
                addView(weatherIcon(report.code, 54).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = dp(12)
                })
            })
            addView(label("体感 ${temp(report.feels)}", 16).apply { gravity = Gravity.CENTER })
            report.days.firstOrNull()?.let {
                addView(label("最高 ${temp(it.high)}  ·  最低 ${temp(it.low)}", 15).apply { gravity = Gravity.CENTER })
            }
        }, line(14))
        if (report.hours.isNotEmpty()) {
            content.addView(label("逐小时预报", 18), line(16))
            val hours = row()
            report.hours.take(24).forEach { hour ->
                hours.addView(column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(20))
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                    addView(label(hour.time.substringAfter('T').take(5), 13).apply { gravity = Gravity.CENTER })
                    addView(weatherIcon(hour.code, 30))
                    addView(label(temp(hour.celsius), 16).apply { gravity = Gravity.CENTER })
                    addView(label(rain(hour.rainChance), 13, true).apply {
                        gravity = Gravity.CENTER
                        contentDescription = "降水概率 ${rain(hour.rainChance)}"
                    })
                }, LinearLayout.LayoutParams(dp(84), WRAP_CONTENT).apply { marginEnd = dp(8) })
            }
            content.addView(HorizontalScrollView(context).apply { addView(hours) }, line(10))
        }
        if (report.days.isNotEmpty()) content.addView(label("每日预报", 18), line(14))
        report.days.forEach { day ->
            content.addView(row().apply {
                minimumHeight = dp(48)
                addView(label(day.date.takeLast(5), 14), weight())
                addView(weatherIcon(day.code, 26))
                addView(label(rain(day.rainChance), 14, true).apply { gravity = Gravity.CENTER }, weight())
                addView(label("${temp(day.low)} – ${temp(day.high)}", 15))
            }, line())
        }
        val today = report.days.firstOrNull()
        fun metric(title: String, value: String) = column().apply {
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(22))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(label(title, 14, true))
            addView(label(value, 19))
        }
        listOf(
            "湿度" to "${report.humidity}%", "风速" to preferences.wind.format(report.windKmh),
            "气压" to "${report.pressure.roundToInt()} hPa", "紫外线指数" to (report.uv?.toString() ?: "暂无"),
            "日出" to (today?.sunrise?.substringAfter('T') ?: "暂无"), "日落" to (today?.sunset?.substringAfter('T') ?: "暂无"),
        ).chunked(2).forEach { pair ->
            content.addView(row().apply {
                pair.forEachIndexed { i, (name, value) ->
                    addView(metric(name, value), weight().apply { if (i > 0) marginStart = dp(10) })
                }
            }, line(10))
        }
    }

    private fun attribution() {
        content.addView(label("天气数据由 Open-Meteo 提供 · 地名来自 GeoNames", 12, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setOnClickListener {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"))
                try {
                    context.startActivity(intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    DesktopFeedback.show(this, "请在浏览器中打开 open-meteo.com")
                }
            }
        }, line(8))
    }
}
