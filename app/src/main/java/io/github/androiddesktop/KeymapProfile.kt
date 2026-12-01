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
 *  - 真正的输入注入由宿主提供（[KeymapOverlayView.Injector]），本工程接到 PrivilegedCoreClient。
 */
data class KeymapControl(
    val id: String,
    /** TAP / JOYSTICK / DPAD / SWIPE_FIRE / MOUSE_LOOK */
    val type: String,
    val label: String = "",
    val xRatio: Float = 0.5f,
    val yRatio: Float = 0.5f,
    val sizeRatio: Float = 0.12f,
    val opacity: Float = 0.55f,
    val keyCode: Int = 0,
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
    }

    companion object {
        const val TYPE_TAP = "TAP"
        const val TYPE_JOYSTICK = "JOYSTICK"
        const val TYPE_DPAD = "DPAD"
        const val TYPE_SWIPE_FIRE = "SWIPE_FIRE"
        const val TYPE_MOUSE_LOOK = "MOUSE_LOOK"

        val TYPES = listOf(TYPE_TAP, TYPE_JOYSTICK, TYPE_DPAD, TYPE_SWIPE_FIRE, TYPE_MOUSE_LOOK)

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
            )
        }
    }
}

data class KeymapProfile(
    val packageName: String,
    val controls: List<KeymapControl> = emptyList(),
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("enabled", enabled)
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
            return KeymapProfile(pkg, list, json.optBoolean("enabled", true))
        }
    }
}

/** 键位配置持久化：一个应用一份 profile，存应用私有目录。 */
object KeymapStore {
    private const val FILE_NAME = "keymaps.json"

    private fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    private fun loadAll(context: Context): MutableMap<String, KeymapProfile> {
        val result = linkedMapOf<String, KeymapProfile>()
        val f = file(context)
        if (!f.isFile) return result
        runCatching {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            root.keys().forEach { key ->
                root.optJSONObject(key)?.let { KeymapProfile.fromJson(it) }?.let { result[it.packageName] = it }
            }
        }
        return result
    }

    @Synchronized
    fun load(context: Context, packageName: String): KeymapProfile? = loadAll(context)[packageName]

    @Synchronized
    fun allProfiles(context: Context): List<KeymapProfile> = loadAll(context).values.toList()

    @Synchronized
    fun save(context: Context, profile: KeymapProfile) {
        val all = loadAll(context)
        all[profile.packageName] = profile
        val root = JSONObject()
        all.forEach { (key, value) -> root.put(key, value.toJson()) }
        runCatching { file(context).writeText(root.toString(), Charsets.UTF_8) }
    }

    @Synchronized
    fun delete(context: Context, packageName: String) {
        val all = loadAll(context)
        if (all.remove(packageName) == null) return
        val root = JSONObject()
        all.forEach { (key, value) -> root.put(key, value.toJson()) }
        runCatching { file(context).writeText(root.toString(), Charsets.UTF_8) }
    }
}
