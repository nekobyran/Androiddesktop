package io.github.androiddesktop

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class ShellEvent(val label: String) {
    Start("启动桌面"),
    Frame("首帧准备完成"),
    Foreground("进入前台"),
    Background("进入后台"),
    Theme("主题已更改"),
    Layout("窗口布局已更改"),
    Wallpaper("壁纸设置已更改"),
    SamplingOn("资源采样已开启"),
    SamplingOff("资源采样已关闭"),
    Export("诊断已导出"),
    ExportFailed("诊断导出失败"),
}

/** Only fixed event identifiers enter the session history. No app names or user input. */
internal object ShellSession {
    private val entries = ArrayDeque<Pair<Long, ShellEvent>>()
    private var started = -1L
    var readyMs = -1L
        private set
    val uptime get() = if (started < 0) 0L else SystemClock.elapsedRealtime() - started

    fun start() {
        if (started >= 0) return
        started = SystemClock.elapsedRealtime()
        record(ShellEvent.Start)
    }

    fun frameReady() {
        if (readyMs >= 0) return
        readyMs = uptime
        record(ShellEvent.Frame)
    }

    fun record(event: ShellEvent) {
        if (entries.size == 40) entries.removeFirst()
        entries.addLast(System.currentTimeMillis() to event)
    }

    fun recent(context: Context): String {
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        return entries.joinToString("\n") { (at, event) ->
            time.format(Date(at)) + "  " + context.desktopText(event.label)
        }
    }
}

internal data class ShellUsage(
    val cpu: Double = -1.0,
    val rssKb: Long = -1,
    val ticks: Long = -1,
    val time: Long = 0,
) {
    fun next(): ShellUsage {
        val values = DesktopCoreNative.shellSample(ticks, time)
        return ShellUsage(values[0], values[1].toLong(), values[2].toLong(), values[3].toLong())
    }
}

internal object ShellDiagnostics {
    const val INTERVAL = 5000L

    fun connected(context: Context) =
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    fun report(context: Context, state: DesktopCustomization, usage: ShellUsage): JSONObject {
        val ready = ShellSession.readyMs >= 0
        val radio = DesktopRadioState.bluetooth(context)
        val network = connected(context)
        val modules = JSONArray()
        val dependencies = JSONArray()
        fun module(id: String, enabled: Boolean) {
            modules.put(JSONObject().put("id", id).put("enabled", enabled))
        }
        fun dependency(id: String, available: Boolean, probed: Boolean = true) {
            dependencies.put(JSONObject().put("id", id).put("available", available).put("probed", probed))
        }
        module("scrolling-layout", state.windowMode == DesktopWindowMode.Rules)
        module("overview-wallpaper", state.overviewPaper.enabled)
        dependency("network", network)
        dependency("bluetooth", radio.checked == true, radio.checked != null || radio == DesktopRadioState.NoBluetooth)
        val errors = JSONArray()
        if (usage.time > 0 && (usage.rssKb < 0 || usage.ticks < 0)) {
            errors.put(JSONObject().put("source", "procfs").put("message", "sample unavailable"))
        }
        return JSONObject()
            .put("schemaVersion", 1)
            .put("generatedAtMs", System.currentTimeMillis())
            .put("shell", JSONObject().put("stage", if (ready) "ready" else "starting")
                .put("uptimeMs", ShellSession.uptime).put("readyMs", ShellSession.readyMs)
                .put("firstFrameMs", -1).put("ipcReadyMs", -1))
            .put("compositor", JSONObject().put("present", false).put("connected", false).put("reconnecting", false))
            .put("modules", modules).put("dependencies", dependencies).put("errors", errors)
            .put("sampling", JSONObject().put("enabled", state.resourceSampling)
                .put("intervalMs", INTERVAL).put("cpuPercent", usage.cpu)
                .put("rssKb", usage.rssKb).put("lastSampleMs", usage.time))
            .put("paths", JSONObject().put("config", "shared_prefs").put("data", "files")
                .put("state", "shared_prefs").put("cache", "cache").put("diagnostics", "cache/diagnostics"))
    }

    fun export(context: Context, json: String): File {
        val dir = File(context.cacheDir, "diagnostics")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create diagnostics directory")
        val name = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss-SSS", Locale.ROOT).format(Date())
        val target = AtomicFile(File(dir, "androiddesktop-$name.json"))
        val stream = target.startWrite()
        try {
            stream.write(json.toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (failure: IOException) {
            target.failWrite(stream)
            throw failure
        }
        return target.baseFile
    }
}
