package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import io.github.androiddesktop.Material3Tokens as M3

private val diagnosticsIo = Executors.newSingleThreadExecutor()

/** Attached to the log row, which stays mounted while the page scrolls. */
internal class SessionHistory(context: Context) : TextView(context) {
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var visible = false
    var sampling = false
        private set
    var usage = ShellUsage()
        private set
    var bindUsage: (ShellUsage) -> Unit = {}
    var refreshModules: () -> Unit = {}

    init {
        typeface = Typeface.MONOSPACE
        textSize = 12f
        setTextColor(M3.OnSurfaceVariant)
        setTextIsSelectable(true)
    }

    fun refreshLog() {
        text = ShellSession.recent(context).ifEmpty { "—" }
    }

    private val read = object : Runnable {
        override fun run() {
            val ticket = generation
            val previous = usage
            diagnosticsIo.execute {
                val result = previous.next()
                main.post {
                    if (ticket == generation) {
                        usage = result
                        bindUsage(result)
                        main.postDelayed(this, ShellDiagnostics.INTERVAL)
                    }
                }
            }
        }
    }

    private fun restart() {
        generation++
        main.removeCallbacks(read)
        usage = ShellUsage()
        bindUsage(usage)
        if (sampling && visible) read.run()
    }

    fun enable(value: Boolean) {
        sampling = value
        restart()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (visible == isVisible) return
        visible = isVisible
        if (visible) {
            refreshLog()
            refreshModules()
        }
        restart()
    }

    override fun onDetachedFromWindow() {
        visible = false
        restart()
        super.onDetachedFromWindow()
    }
}

internal fun DesktopSettingsPanel.buildDiagnostics(parent: LinearLayout, state: DesktopCustomization) {
    val density = context.resources.displayMetrics.density
    fun px(n: Int) = (n * density).toInt()
    fun group(name: String) = parent.addView(sectionHeader(ui(name)))
    fun valueRow(icon: Int, name: String, initial: String = "—"): TextView {
        val label = TextView(context).apply {
            text = ui(name)
            textSize = 14f
            includeFontPadding = false
            setTextColor(M3.OnSurface)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val value = TextView(context).apply {
            text = initial
            textSize = 14f
            includeFontPadding = false
            gravity = Gravity.END
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(M3.OnSurfaceVariant)
        }
        parent.addView(preferenceRow().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 0
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(M3.OnSurfaceVariant)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(px(24), px(24)))
            addView(label, LayoutParams(0, -2, 1f).apply {
                marginStart = px(8)
                marginEnd = px(8)
            })
            addView(value, LayoutParams(-2, -2))
            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) value.maxWidth = (right - left) / 2
            }
        })
        return value
    }

    group("模块与依赖")
    val stage = valueRow(R.drawable.ic_desktop_24, "启动阶段")
    val layout = valueRow(R.drawable.ic_view_grid_24, "窗口管理方式")
    val paper = valueRow(R.drawable.ic_wallpaper_24, "概览壁纸")
    val network = valueRow(R.drawable.ic_wifi_24, "网络")
    val bluetooth = valueRow(R.drawable.ic_bluetooth_24, "蓝牙")
    valueRow(R.drawable.ic_copy_24, "剪贴板历史", ui("未接入"))
    valueRow(R.drawable.ic_palette_24, "颜色选择器", ui("内置"))
    val monitor = valueRow(R.drawable.ic_speed_24, "系统监视器")

    group("会话日志")
    val history = SessionHistory(context)
    parent.addView(preferenceRow().apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply {
            text = ui("仅显示本次桌面会话最近 40 条事件，不记录窗口标题或文件名。")
            textSize = 12f
            setTextColor(M3.OnSurfaceVariant)
        })
        addView(history, LayoutParams(-1, -2).apply { topMargin = px(8) })
    })
    history.refreshModules = {
        val current = DesktopCustomizationStore(context).load()
        stage.text = ui(if (ShellSession.readyMs >= 0) "已就绪" else "正在启动")
        layout.text = ui(if (current.windowMode == DesktopWindowMode.Rules) "niri 滚动平铺" else "自由窗口")
        paper.text = ui(if (current.overviewPaper.enabled) "已开启" else "已关闭")
        network.text = ui(if (ShellDiagnostics.connected(context)) "已连接" else "已断开")
        bluetooth.text = ui(DesktopRadioState.bluetooth(context).label)
    }
    group("资源采样")
    val samples = mutableListOf<View>()
    fun enable(enabled: Boolean) {
        monitor.text = ui(if (enabled) "已开启" else "已关闭")
        samples.forEach { it.visibility = if (enabled) View.VISIBLE else View.GONE }
        history.enable(enabled)
    }
    parent.addView(toggleRow(ui("显示资源占用"), ui("只统计桌面进程。打开本页时每 5 秒采样，离开后停止。"),
        state.resourceSampling, false) { enabled ->
        update { copy(resourceSampling = enabled) }
        ShellSession.record(if (enabled) ShellEvent.SamplingOn else ShellEvent.SamplingOff)
        history.refreshLog()
        enable(enabled)
    })
    val cpu = valueRow(R.drawable.ic_memory_24, "CPU")
    val rss = valueRow(R.drawable.ic_storage_24, "内存（RSS）")
    val source = valueRow(R.drawable.ic_terminal_24, "采样来源", "/proc/self")
    val updated = valueRow(R.drawable.ic_schedule_24, "更新时间")
    samples.addAll(listOf(cpu, rss, source, updated).map { it.parent as View })
    history.bindUsage = { usage ->
        cpu.text = if (usage.cpu < 0) "—" else String.format(Locale.ROOT, "%.1f%%", usage.cpu)
        rss.text = if (usage.rssKb < 0) "—" else String.format(Locale.ROOT, "%.1f MB", usage.rssKb / 1024.0)
        updated.text = if (usage.time <= 0) "—" else SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(usage.time))
    }
    enable(state.resourceSampling)

    group("配置与路径")
    valueRow(R.drawable.ic_settings_24, "用户配置", "shared_prefs/androiddesktop.customization.v1.xml")
    valueRow(R.drawable.ic_storage_24, "会话状态", "shared_prefs/androiddesktop.workspaces.xml")
    valueRow(R.drawable.ic_folder_24, "数据目录", context.filesDir.path)
    valueRow(R.drawable.ic_folder_24, "缓存目录", context.cacheDir.path)

    group("诊断")
    val result = TextView(context).apply {
        setTextColor(M3.OnSurfaceVariant)
        textSize = 12f
        setTextIsSelectable(true)
        setPadding(px(20), px(8), px(20), px(8))
        visibility = View.GONE
    }
    var exportedText = ""
    val copy = actionRow(ui("复制诊断内容"), ui("仅复制刚刚导出的脱敏 JSON。"), R.drawable.ic_copy_24) {
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(
            android.content.ClipData.newPlainText(ui("系统状态与诊断"), exportedText)
        )
        DesktopFeedback.show(parent, ui("已复制诊断内容"))
    }.apply { visibility = View.GONE }
    parent.addView(actionRow(ui("导出脱敏诊断"), ui("写入私有缓存，不含配置内容、环境变量或会话日志。"),
        R.drawable.ic_download_24) {
        val report = ShellDiagnostics.report(context, DesktopCustomizationStore(context).load(), history.usage)
        val app = context.applicationContext
        diagnosticsIo.execute {
            val json = report.toString(2)
            val output = try {
                ShellDiagnostics.export(app, json)
            } catch (error: IOException) {
                android.util.Log.e("ShellDiagnostics", "Cannot export diagnostic file", error)
                null
            }
            Handler(Looper.getMainLooper()).post {
                val event = if (output == null) ShellEvent.ExportFailed else ShellEvent.Export
                ShellSession.record(event)
                if (result.isAttachedToWindow) {
                    history.refreshLog()
                    exportedText = if (output == null) "" else json
                    copy.visibility = if (output == null) View.GONE else View.VISIBLE
                    result.text = listOfNotNull(ui(event.label), output?.path).joinToString("\n")
                    result.visibility = View.VISIBLE
                }
            }
        }
    })
    parent.addView(copy)
    parent.addView(result)
}
