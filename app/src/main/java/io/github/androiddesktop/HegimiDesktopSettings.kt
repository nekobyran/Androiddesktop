package io.github.androiddesktop

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import org.json.JSONArray
import org.json.JSONObject

internal class HegimiDesktopSettings(private val context: Context) {
    companion object {
        private const val GET = "desktop_settings_get"
        private const val SET = "desktop_settings_set"
        private val hosts = WeakHashMap<Context, WeakReference<MainActivity.DesktopHost>>()

        fun attach(host: MainActivity.DesktopHost) {
            hosts[host.hostActivity] = WeakReference(host)
        }
    }

    private class Field(
        val schema: JSONObject,
        val read: (DesktopCustomization) -> Any,
        val write: (DesktopCustomization, Any) -> DesktopCustomization,
    )

    private fun flag(
        read: (DesktopCustomization) -> Boolean,
        write: DesktopCustomization.(Boolean) -> DesktopCustomization,
    ) = Field(JSONObject().put("type", "boolean"), read) { state, value ->
        require(value is Boolean) { "需要布尔值" }
        state.write(value)
    }

    private fun number(
        range: IntRange,
        read: (DesktopCustomization) -> Int,
        write: DesktopCustomization.(Int) -> DesktopCustomization,
    ) = Field(JSONObject().put("type", "integer").put("minimum", range.first).put("maximum", range.last), read) { state, value ->
        require(value is Number && value.toInt() in range && value.toDouble() == value.toInt().toDouble()) {
            "需要 ${range.first} 到 ${range.last} 之间的整数"
        }
        state.write(value.toInt())
    }

    private fun <E : Enum<E>> choice(
        options: List<E>,
        read: (DesktopCustomization) -> E,
        write: DesktopCustomization.(E) -> DesktopCustomization,
    ): Field {
        val names = options.map { it.name }
        val schema = JSONObject().put("type", "string").put("enum", JSONArray(names))
        return Field(schema, { read(it).name }) { state, value ->
            val option = options.firstOrNull { it.name == value }
                ?: throw IllegalArgumentException("允许值为 ${names.joinToString()}")
            state.write(option)
        }
    }

    private val fields = linkedMapOf(
        "displayMode" to choice(DesktopDisplayMode.entries, { it.displayMode }) { copy(displayMode = it) },
        "androidLaunchStyle" to choice(AndroidAppLaunchStyle.entries, { it.androidLaunchStyle }) { copy(androidLaunchStyle = it) },
        "themeMode" to choice(DesktopThemeMode.entries, { it.themeMode }) { copy(themeMode = it) },
        "windowMode" to choice(DesktopWindowMode.entries, { it.windowMode }) { copy(windowMode = it) },
        "clockFormat" to choice(DesktopClockMode.entries, { it.clockFormat }) { copy(clockFormat = it) },
        "dockDirection" to choice(DesktopBarDirection.entries, { it.dockDirection }) { copy(dockDirection = it) },
        "dockSizePercent" to number(70..150, { it.dockSizePercent }) { copy(dockSizePercent = it) },
        "dockOpacityPercent" to number(12..100, { it.dockOpacityPercent }) { copy(dockOpacityPercent = it) },
        "desktopColumns" to number(3..24, { it.desktopColumns }) { copy(desktopColumns = it) },
        "desktopRows" to number(3..24, { it.desktopRows }) { copy(desktopRows = it) },
        "launcherColumns" to number(3..12, { it.launcherColumns }) { copy(launcherColumns = it) },
        "launcherRows" to number(2..8, { it.launcherRows }) { copy(launcherRows = it) },
        "launcherShowLabels" to flag({ it.launcherShowLabels }) { copy(launcherShowLabels = it) },
        "dockEnabled" to flag({ it.dockEnabled }) { copy(dockEnabled = it) },
        "autoHideDock" to flag({ it.autoHideDock }) { copy(autoHideDock = it) },
        "finderEnabled" to flag({ it.finderEnabled }) { copy(finderEnabled = it) },
        "finderShowSeconds" to flag({ it.finderShowSeconds }) { copy(finderShowSeconds = it) },
        "finderShowBattery" to flag({ it.finderShowBattery }) { copy(finderShowBattery = it) },
        "keepScreenOn" to flag({ it.keepScreenOn }) { copy(keepScreenOn = it) },
        "hideSystemStatusBar" to flag({ it.hideSystemStatusBar }) { copy(hideSystemStatusBar = it) },
        "lockLandscape" to flag({ it.lockLandscape }) { copy(lockLandscape = it) },
        "highRefreshRate" to flag({ it.highRefreshRate }) { copy(highRefreshRate = it) },
        "monochromeIcons" to flag({ it.monochromeIcons }) { copy(monochromeIcons = it) },
        "doubleClickOpen" to flag({ it.doubleClickOpen }) { copy(doubleClickOpen = it) },
        "workspaceGestures" to flag({ it.workspaceGestures }) { copy(workspaceGestures = it) },
    )

    fun handles(name: String) = name == GET || name == SET

    fun definitions(all: JSONArray) {
        fun add(name: String, description: String, properties: JSONObject) {
            val parameters = JSONObject().put("type", "object").put("properties", properties)
                .put("additionalProperties", false)
            val function = JSONObject().put("name", name).put("description", description).put("parameters", parameters)
            all.put(JSONObject().put("type", "function").put("function", function))
        }
        add(GET, "读取桌面模式与常用设置。displayMode 的 Android 表示移动模式，Desktop 表示桌面模式。", JSONObject())
        val properties = JSONObject()
        fields.forEach { (key, field) -> properties.put(key, field.schema) }
        add(SET, "仅传入要修改的字段。displayMode 为 Android 时离开桌面并停止后台桌面会话，Desktop 可能触发系统授权提示。返回保存后的设置。", properties)
    }

    fun invoke(name: String, args: JSONObject): String {
        val owner = Thread.currentThread()
        val task = FutureTask {
            HegimiWaitTools.checkActive(owner)
            require(handles(name)) { "未知桌面设置工具" }
            require(if (name == GET) args.length() == 0 else args.length() > 0) {
                "读取无需参数，写入至少需要一个设置项"
            }
            val host = checkNotNull(hosts[context]?.get()) { "桌面宿主已不可用" }
            check(!host.hostActivity.isFinishing && !host.hostActivity.isDestroyed) { "桌面宿主正在关闭" }
            val store = host.customizationStore
            val current = store.load()
            var next = current
            for (key in args.keys()) {
                val field = requireNotNull(fields[key]) { "未知桌面设置项 $key" }
                next = try {
                    field.write(next, args.get(key))
                } catch (error: IllegalArgumentException) {
                    throw IllegalArgumentException("$key ${error.message}", error)
                }
            }
            if (next != current) {
                HegimiWaitTools.checkActive(owner)
                if (current.displayMode == DesktopDisplayMode.Desktop && next.displayMode != current.displayMode) {
                    DesktopSessionService.stop(context)
                }
                store.save(next)
                next = store.load()
                host.notifyHegimiSettingsChanged(next)
            }
            val result = JSONObject()
            fields.forEach { (key, field) -> result.put(key, field.read(next)) }
            result.toString()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) task.run()
        else Handler(Looper.getMainLooper()).post(task)
        return try {
            task.get()
        } catch (error: ExecutionException) {
            val cause = error.cause
            if (cause is InterruptedException) throw cause
            "错误：${cause?.message ?: error.message}"
        } finally {
            task.cancel(false)
        }
    }
}
