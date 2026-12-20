package io.github.androiddesktop

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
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
import io.github.androiddesktop.WeatherInstrument.Kind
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
    private val sky = WeatherSky(context).apply { visibility = View.GONE }
    private val reveal = WeatherReveal(scroll)
    private val worker = Executors.newFixedThreadPool(2)
    private var airJob: Future<*>? = null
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
        DesktopTypography.bind(this, if (size >= 19) DesktopFontRole.Expressive else DesktopFontRole.Ui,
            if (size >= 16) 500 else 400)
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
        val frame = FrameLayout(context).apply {
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(30),
                Material3Tokens.OutlineVariant, dp(1))
            clipToOutline = true
            addView(sky, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            sky.scrollOffset(y)
            reveal.update()
        }
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> reveal.update() }
        content.clipChildren = false
        panel.setPadding(dp(18), dp(14), dp(18), dp(18))
        panel.isClickable = true
        panel.addView(header, line())
        scroll.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        val outer = object : FrameLayout(context) {
            override fun onMeasure(w: Int, h: Int) {
                frame.layoutParams.width = (MeasureSpec.getSize(w) - dp(24)).coerceIn(1, dp(560))
                frame.layoutParams.height = (MeasureSpec.getSize(h) - dp(32)).coerceIn(1, dp(820))
                super.onMeasure(w, h)
            }
        }
        outer.setOnClickListener { dismiss() }
        outer.addView(frame, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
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
        airJob?.cancel(true)
        airJob = null
        reveal.clear()
        job = null
    }

    private fun begin(title: String, edit: Boolean) {
        cancelRequest()
        header.removeAllViews()
        header.background = null
        header.setPadding(0, 0, 0, 0)
        sky.visibility = View.GONE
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
        content.addView(label("搜索时向 Open-Meteo 发送城市名，选择后发送该城市的坐标获取预报和空气质量。不读取设备位置。", 14))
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
        val airCard = metric(Kind.Air, "空气质量", "正在更新")
        airJob = worker.submit {
            val result = runCatching { DesktopWeatherData.air(app, city, force) }
            val air = result.getOrNull() ?: DesktopWeatherData.cachedAir(app, city)
            panel.post {
                if (serial != request) return@post
                airCard.removeAllViews()
                result.onFailure { android.util.Log.w("DesktopWeather", "Air quality update failed", it) }
                showAir(airCard, air, result.isFailure)
            }
        }
        job = worker.submit {
            val result = runCatching { DesktopWeatherData.forecast(app, city, force) }
            val report = result.getOrNull() ?: existing ?: DesktopWeatherData.cached(app, city)
            panel.post {
                if (serial != request) return@post
                content.removeAllViews()
                result.onFailure {
                    val suffix = if (report != null) "，显示上次保存的预报" else ""
                    content.addView(label("天气更新失败$suffix。${failureReason(it)}", 14).apply { plate() }, line(8))
                    content.addView(button("重试") { load(city, true) }, line(8))
                }
                if (report != null) {
                    lastReport = report
                    showReport(report, airCard)
                }
                attribution()
            }
        }
    }

    private fun weatherIcon(code: Int, size: Int, night: Boolean = false) = ImageView(context).apply {
        setImageResource(when (code) {
            0, 1 -> if (night) R.drawable.ic_night_light_24 else R.drawable.ic_wb_sunny_24
            2, 3, 45, 48 -> R.drawable.ic_cloud_24
            in 71..77, 85, 86 -> R.drawable.ic_ac_unit_24
            in 95..99 -> R.drawable.ic_flash_on_24
            else -> R.drawable.ic_grain_24
        })
        imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
        contentDescription = DesktopWeatherData.describe(code)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun View.plate() {
        val tint = (Material3Tokens.SurfaceContainerHigh and 0xffffff) or (224 shl 24)
        background = Material3Tokens.surface(tint, dp(22))
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun showReport(report: WeatherReport, airCard: WeatherInstrument) {
        sky.display(report)
        header.plate()
        header.setPadding(dp(16), 0, dp(4), 0)
        fun temp(value: Double) = preferences.temperature(value)
        fun rain(value: Int?) = value?.let { "$it%" } ?: "暂无"
        content.addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = Material3Tokens.surface((Material3Tokens.SurfaceContainerLow and 0xffffff) or (163 shl 24), dp(26))
            setPadding(dp(12), dp(14), dp(12), dp(16))
            addView(centered("当地时间  ${report.time.replace('T', ' ')}", 13))
            addView(label(DesktopWeatherData.describe(report.code), 24).apply { gravity = Gravity.CENTER })
            addView(row().apply {
                gravity = Gravity.CENTER
                addView(label(temp(report.celsius), 72).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        this, 24, 92, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
                }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(116)))
                addView(weatherIcon(report.code, 54, report.isDay == false).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = dp(12)
                })
            })
            addView(label("体感 ${temp(report.feels)}", 16).apply { gravity = Gravity.CENTER })
            report.days.firstOrNull()?.let {
                addView(label("最高 ${temp(it.high)}  ·  最低 ${temp(it.low)}", 15).apply { gravity = Gravity.CENTER })
            }
        }, line(14))
        if (report.hours.isNotEmpty()) {
            val hourly = column().apply { plate() }
            hourly.addView(label("逐小时预报", 18))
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
            hourly.addView(HorizontalScrollView(context).apply { addView(hours) }, line(10))
            content.addView(hourly, line(12))
        }
        val daily = column().apply { plate() }
        if (report.days.isNotEmpty()) {
            daily.addView(label("每日预报", 18))
            content.addView(daily, line(12))
        }
        report.days.forEach { day ->
            daily.addView(row().apply {
                minimumHeight = dp(48)
                addView(label(day.date.takeLast(5), 14), weight())
                addView(weatherIcon(day.code, 26))
                addView(label(rain(day.rainChance), 14, true).apply { gravity = Gravity.CENTER }, weight())
                addView(label("${temp(day.low)} – ${temp(day.high)}", 15))
            }, line())
        }
        val today = report.days.firstOrNull()
        val speed = preferences.wind
        val wind = listOfNotNull(report.windDirection?.let { WeatherDetails.direction(it) + "风" },
            report.gustKmh?.let { "阵风 " + speed.format(it) }).joinToString("  ")
        val cards = listOf(
            metric(Kind.Rain, "降水量", report.precipitationMm?.let { "$it mm" } ?: "暂无",
                report.cloudCover?.let { "云量 $it%" }),
            metric(Kind.Wind, "风速", speed.format(report.windKmh), wind).apply {
                reading(report.windDirection?.toDouble())
            },
            airCard,
            metric(Kind.Humidity, "湿度", "${report.humidity}%").apply { reading(report.humidity.toDouble()) },
            metric(Kind.Uv, "紫外线指数", report.uv?.toString() ?: "暂无").apply { reading(report.uv) },
            metric(Kind.Visibility, "能见度", report.visibilityMeters?.let { number(it / 1000) + " km" } ?: "暂无",
                report.visibilityMeters?.let { WeatherDetails.visibility(it) }).apply { reading(report.visibilityMeters) },
            metric(Kind.Pressure, "气压", number(report.pressure), "hPa").apply {
                reading(report.pressure, 0xff7ed0ff.toInt())
            },
            metric(Kind.Sun, "日出", today?.sunrise?.substringAfter('T') ?: "暂无",
                "日落  " + (today?.sunset?.substringAfter('T') ?: "暂无")),
        )
        val configuration = context.resources.configuration
        val narrow = minOf(560, configuration.screenWidthDp - 24) - 46 < 432 * configuration.fontScale
        cards.chunked(if (narrow) 1 else 2).forEach { pair ->
            val group = row().apply { clipChildren = false }
            pair.forEachIndexed { i, card ->
                group.addView(card, weight().apply {
                    if (i > 0) marginStart = dp(10)
                })
                reveal.register(group, card, i)
            }
            content.addView(group, line(10))
        }
    }

    private fun number(value: Double) = "%.1f".format(java.util.Locale.ROOT, value)

    private fun centered(value: String, size: Int) = label(value, size).apply {
        gravity = Gravity.CENTER
        if (size > 20) {
            maxLines = 1
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this, 15, size, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
    }

    private fun metric(kind: Kind, title: String, value: String, detail: String? = null) =
        WeatherInstrument(context, kind).apply {
            addView(centered(title, 16))
            addView(centered(value, if (kind == Kind.Wind) 26 else 36), line(6))
            if (!detail.isNullOrEmpty()) addView(centered(detail, 15), line(4))
        }

    private fun showAir(card: WeatherInstrument, air: WeatherAir?, stale: Boolean) = with(card) {
        addView(centered("空气质量", 16))
        if (air == null) {
            addView(centered("更新失败，请刷新天气重试", 14), line(6))
            return@with
        }
        val index = WeatherDetails.index(air)
        if (index != null) reading(index.toDouble(), WeatherDetails.color(index))
        addView(centered(index?.toString() ?: "暂无", 44), line(2))
        val level = index?.let { WeatherDetails.description(it) }.orEmpty()
        val us = air.usAqi?.let { "  ·  美标 AQI $it" }.orEmpty()
        addView(centered("Nyxuri $level$us", 13), line(2))
        val source = if (stale) "更新失败，沿用上次数据\n" else ""
        addView(centered(source + air.time.replace('T', ' '), 12), line(4))
    }

    private fun attribution() {
        content.addView(label("天气与空气质量由 Open-Meteo 和 CAMS ENSEMBLE 提供\n地名来自 GeoNames · CC BY 4.0", 12, true).apply {
            if (sky.visibility == View.VISIBLE) plate()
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
