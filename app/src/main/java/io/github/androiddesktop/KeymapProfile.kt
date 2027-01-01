package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 需求 17（新增）：桌面模式下按应用自定义键位映射。
 *
 * 思路来源：GitHub 上 Android 游戏按键映射类项目（Keymapper / Octopus 一类）的通用做法——
 * 「透明覆盖层 + 归一化坐标 + 触摸/按键注入」。这里不复制任何项目代码，全部独立实现：
 *  - 控件坐标一律归一化到 0..1（相对窗口内容区），与分辨率/缩放无关；
 *  - 覆盖层只拦截落在控件上的触摸，其余事件穿透给底下的内嵌应用；
 *  - 普通键与自定义宏共用 KeymapMacroEngine 和 KeymapTouchSender。
 */
data class KeymapControl(
    val id: String,
    val type: String,
    val label: String = "",
    val xRatio: Float = 0.5f,
    val yRatio: Float = 0.5f,
    val sizeRatio: Float = 0.12f,
    val opacity: Float = 0.55f,
    val keyCode: Int = 0,
    val outside: Boolean = false,
    val commands: String = "",
    val intervalMs: Int = 80,
    val count: Int = 3,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("label", label)
        put("x", xRatio.toDouble())
        put("y", yRatio.toDouble())
        put("size", sizeRatio.toDouble())
        put("opacity", opacity.toDouble())
        put("keyCode", keyCode)
        put("outside", outside)
        put("commands", commands)
        put("intervalMs", intervalMs)
        put("count", count)
    }

    companion object {
        const val TYPE_TAP = "TAP"
        const val TYPE_JOYSTICK = "JOYSTICK"
        const val TYPE_DPAD = "DPAD"
        const val TYPE_SWIPE_FIRE = "SWIPE_FIRE"
        const val TYPE_MOUSE_LOOK = "MOUSE_LOOK"

        const val TYPE_REPEAT = "REPEAT"
        const val TYPE_MULTI = "MULTI"
        const val TYPE_MACRO = "MACRO"

        val TYPES = listOf(
            TYPE_TAP, TYPE_JOYSTICK, TYPE_DPAD, TYPE_SWIPE_FIRE, TYPE_MOUSE_LOOK,
            TYPE_REPEAT, TYPE_MULTI, TYPE_MACRO,
        )

        fun fromJson(json: JSONObject): KeymapControl? {
            val id = json.optString("id").ifBlank { return null }
            val type = json.optString("type").ifBlank { TYPE_TAP }
            return KeymapControl(
                id = id,
                type = type,
                label = json.optString("label"),
                xRatio = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                yRatio = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                sizeRatio = json.optDouble("size", 0.12).toFloat().coerceIn(0.04f, 0.4f),
                opacity = json.optDouble("opacity", 0.55).toFloat().coerceIn(0.1f, 1f),
                keyCode = json.optInt("keyCode", 0),
                outside = json.optBoolean("outside", false),
                commands = json.optString("commands", ""),
                intervalMs = json.optInt("intervalMs", 80),
                count = json.optInt("count", 3),
            )
        }
    }
}

data class KeymapProfile(
    val packageName: String,
    val controls: List<KeymapControl> = emptyList(),
    val enabled: Boolean = true,
    val shared: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("enabled", enabled)
        put("shared", shared)
        put("width", width)
        put("height", height)
        put("controls", JSONArray().apply { controls.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(json: JSONObject): KeymapProfile? {
            val pkg = json.optString("packageName").ifBlank { return null }
            val array = json.optJSONArray("controls") ?: JSONArray()
            val list = ArrayList<KeymapControl>()
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { KeymapControl.fromJson(it) }?.let(list::add)
            }
            return KeymapProfile(
                pkg, list, json.optBoolean("enabled", true),
                shared = json.optBoolean("shared", false),
                width = json.optInt("width", 0),
                height = json.optInt("height", 0),
            )
        }
    }
}

object KeymapStore {
    private const val SHARED = "@shared"
    private const val SETTINGS = "@settings"

    private fun file(context: Context) = File(context.applicationContext.filesDir, "keymaps.json")

    private fun read(context: Context): JSONObject {
        val file = file(context)
        return if (file.isFile) JSONObject(file.readText()) else JSONObject()
    }

    private fun JSONObject.profile(pkg: String, shared: Boolean): KeymapProfile? {
        val source = optJSONObject(if (shared) SHARED else pkg) ?: return null
        val profile = KeymapProfile.fromJson(source) ?: return null
        val enabled = optJSONObject(SETTINGS)?.optJSONObject(pkg)?.optBoolean("enabled")
            ?: optJSONObject(pkg)?.optBoolean("enabled", true) ?: true
        return profile.copy(packageName = pkg, shared = shared, enabled = enabled)
    }

    private fun JSONObject.selected(pkg: String): KeymapProfile? {
        val shared = optJSONObject(SETTINGS)?.optJSONObject(pkg)?.optBoolean("shared") ?: false
        return profile(pkg, shared)
    }

    @Synchronized
    fun load(context: Context, packageName: String): KeymapProfile? = read(context).selected(packageName)

    @Synchronized
    fun loadScope(context: Context, pkg: String, shared: Boolean): KeymapProfile? =
        read(context).profile(pkg, shared)

    @Synchronized
    fun allProfiles(context: Context): List<KeymapProfile> {
        val root = read(context)
        val packages = root.keys().asSequence().filterNot { it.startsWith("@") }.toMutableSet()
        root.optJSONObject(SETTINGS)?.keys()?.forEach { packages.add(it) }
        return packages.mapNotNull { root.selected(it) }
    }

    @Synchronized
    fun save(context: Context, profile: KeymapProfile) {
        for (control in profile.controls) {
            if (control.type != KeymapControl.TYPE_MACRO) continue
            require(profile.width in 160..4096 && profile.height in 160..4096) { "宏需要绑定有效的窗口分辨率" }
            val error = KeymapMacroEngine.validate(control.commands, profile.width, profile.height)
            require(error == null) { error.orEmpty() }
        }
        val root = read(context)
        val pkg = profile.packageName
        root.put(if (profile.shared) SHARED else pkg, profile.toJson())
        val settings = root.optJSONObject(SETTINGS) ?: JSONObject()
        settings.put(pkg, JSONObject().put("shared", profile.shared).put("enabled", profile.enabled))
        root.put(SETTINGS, settings)
        file(context).writeText(root.toString())
    }

    @Synchronized
    fun delete(context: Context, packageName: String) {
        val root = read(context)
        root.remove(packageName)
        root.optJSONObject(SETTINGS)?.remove(packageName)
        file(context).writeText(root.toString())
    }
}
