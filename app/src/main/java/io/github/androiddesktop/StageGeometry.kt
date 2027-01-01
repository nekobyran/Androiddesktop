package io.github.androiddesktop

import android.graphics.Rect
import kotlin.math.roundToInt

internal object StageGeometry {
    init { System.loadLibrary("androiddesktop_core") }

    @JvmStatic external fun layoutWithFractions(
        mode: Int, template: Int, width: Int, height: Int, density: Float,
        focus: Int, scroll: Int, count: Int, fractions: FloatArray,
    ): IntArray

    @JvmStatic external fun groupLayout(width: Int, height: Int, density: Float, focus: Int,
        scroll: Int, groups: IntArray, split: FloatArray): IntArray

    val presets = listOf("左右双分", "上下双分", "左一右二", "左二右一", "上一下二", "上二下一",
        "三列并排", "四宫格", "上三下一", "上一下三", "左一右三", "左三右一")
}

internal enum class StageMode(val title: String, val summary: String, val limit: Int = Int.MAX_VALUE) {
    Stage("台前调度", "侧栏切换，主窗聚焦"),
    Tiles("多任务平铺", "分隔条调节比例，十二种布局", 4),
    Ribbon("连排分屏", "横向滑动，拖动分隔条调宽"),
    Panorama("全景屏", "点按边缘切换主窗", 3),
    Desktop("PC 多窗口", "拖动标题栏，调整大小和置顶"),
    Infinite("无限屏", "双指缩放，拖动画布"),
    Classic("怀旧服", "顶栏快启，侧边活窗", 6),
}

/** Gesture state is transient. The Rust policy maps it into physical window frames. */
internal class StageViewport {
    var mode = StageMode.Stage
    var template = -1
    var scroll = 0
    var overview = false
    val splits = FloatArray(5) { Float.NaN }
    val camera = FloatArray(3)
    private val groups = mutableMapOf<String, Int>()
    private val groupSplits = mutableMapOf<Int, Float>()
    private val widths = mutableMapOf<String, Float>()

    fun sameGroup(a: String, b: String): Boolean = a == b || groups[a]?.let { it == groups[b] } == true
    fun grouped(id: String) = groups[id]?.let { group -> groups.values.count { it == group } > 1 } == true

    fun join(main: String, other: String): Boolean {
        val key = groups.getOrPut(main) { (groups.values.maxOrNull() ?: 0) + 1 }
        if (groups.values.count { it == key } >= 4) return false
        groups[other] = key
        groupSplits.remove(key)
        return true
    }

    fun separate(id: String) {
        val old = groups.remove(id) ?: return
        groupSplits.remove(old)
        if (groups.values.count { it == old } == 1) groups.entries.removeAll { it.value == old }
    }

    fun splitGroup(id: String, fraction: Float) {
        groups[id]?.let { groupSplits[it] = fraction.coerceIn(0.2f, 0.8f) }
    }

    fun effectiveTemplate(count: Int, portrait: Boolean): Int {
        if (template in StageGeometry.presets.indices && capacity(template) == count) return template
        return when (count) {
            2 -> if (portrait) 1 else 0
            3 -> if (portrait) 4 else 2
            4 -> 7
            else -> -1
        }
    }

    fun capacity(index: Int) = if (index < 2) 2 else if (index < 7) 3 else 4
    private val floating = mutableMapOf<String, FloatArray>()
    private val spatial = mutableMapOf<String, FloatArray>()

    fun select(next: StageMode) {
        mode = next
        scroll = if (mode == StageMode.Ribbon) -1 else 0
        overview = false
        camera.fill(0f)
    }

    fun reset() {
        select(mode)
        template = -1
        splits.fill(Float.NaN)
        groups.clear()
        groupSplits.clear()
        widths.clear()
        floating.clear()
        spatial.clear()
    }

    fun forget(id: String) {
        separate(id)
        widths.remove(id)
        floating.remove(id)
        spatial.remove(id)
    }

    fun resizeRibbon(id: String, fraction: Float) {
        widths[id] = fraction.coerceIn(0.24f, 0.95f)
    }

    fun floating(id: String, bounds: Rect, width: Int, height: Int) {
        if (mode == StageMode.Infinite) {
            val scale = minOf(width, height) * 0.001f * camera[2]
            spatial[id] = floatArrayOf(
                camera[0] + (bounds.exactCenterX() - width / 2f) / scale,
                camera[1] + (bounds.exactCenterY() - height / 2f) / scale,
                bounds.width() / scale, bounds.height() / scale,
            )
        } else {
            floating[id] = floatArrayOf(bounds.left.toFloat() / width, bounds.top.toFloat() / height,
                bounds.width().toFloat() / width, bounds.height().toFloat() / height)
        }
    }

    fun startCamera(id: String, first: Rect, w: Int, h: Int) {
        if (camera[2] > 0f || first.isEmpty) return
        val tile = spatial[id]
        val worldWidth = tile?.get(2) ?: (785f * minOf(1f, w.toFloat() / h))
        val scale = first.width() / worldWidth
        camera[0] = (tile?.get(0) ?: 0f) + (w / 2f - first.exactCenterX()) / scale
        camera[1] = (tile?.get(1) ?: 0f) + (h / 2f - first.exactCenterY()) / scale
        camera[2] = scale / (minOf(w, h) * 0.001f)
    }

    fun panZoom(dx: Float, dy: Float, factor: Float, x: Float, y: Float, w: Int, h: Int) {
        if (camera[2] <= 0f) return
        val unit = minOf(w, h) * 0.001f
        val before = camera[2] * unit
        camera[2] = (camera[2] * factor).coerceIn(0.06f, 5f)
        val after = camera[2] * unit
        camera[0] += (x - w / 2f - dx) / before - (x - w / 2f) / after
        camera[1] += (y - h / 2f - dy) / before - (y - h / 2f) / after
    }

    fun saveState(ids: List<String>): String {
        val json = org.json.JSONObject()
        fun numbers(values: FloatArray) = org.json.JSONArray().apply {
            for (value in values) put(if (value.isFinite()) value.toDouble() else org.json.JSONObject.NULL)
        }
        json.put("splits", numbers(splits)).put("camera", numbers(camera))
            .put("scroll", scroll).put("overview", overview)
        for (id in ids) {
            val data = org.json.JSONObject()
            groups[id]?.let { data.put("group", it); groupSplits[it]?.let { f -> data.put("split", f.toDouble()) } }
            widths[id]?.let { data.put("width", it.toDouble()) }
            floating[id]?.let { data.put("desktop", numbers(it)) }
            spatial[id]?.let { data.put("spatial", numbers(it)) }
            json.put(id, data)
        }
        return json.toString()
    }

    fun restoreState(ids: List<String>, saved: String?) {
        if (saved.isNullOrEmpty()) return
        val json = org.json.JSONObject(saved)
        fun org.json.JSONArray.floats(n: Int) = FloatArray(n) { optDouble(it, Double.NaN).toFloat() }
        json.getJSONArray("splits").floats(5).copyInto(splits)
        json.getJSONArray("camera").floats(3).copyInto(camera)
        scroll = json.optInt("scroll")
        overview = json.optBoolean("overview")
        for (id in ids) {
            val data = json.optJSONObject(id) ?: continue
            if (data.has("group")) {
                val group = data.getInt("group")
                groups[id] = group
                if (data.has("split")) groupSplits[group] = data.getDouble("split").toFloat()
            }
            if (data.has("width")) widths[id] = data.getDouble("width").toFloat()
            data.optJSONArray("desktop")?.let { floating[id] = it.floats(4) }
            data.optJSONArray("spatial")?.let { spatial[id] = it.floats(4) }
        }
    }

    fun frames(ids: List<String>, focus: Int, w: Int, h: Int, density: Float): List<Rect> {
        val n = ids.size
        if (mode == StageMode.Stage) {
            val keys = IntArray(n) { groups[ids[it]] ?: (Int.MAX_VALUE - it) }
            val result = StageGeometry.groupLayout(w, h, density, focus, scroll, keys,
                FloatArray(n) { groupSplits[keys[it]] ?: Float.NaN })
            return unpack(result)
        }
        val parameters = when (mode) {
            StageMode.Tiles -> splits
            StageMode.Ribbon -> FloatArray(n) { widths[ids[it]] ?: Float.NaN }
            StageMode.Desktop -> FloatArray(n * 4).also { out ->
                ids.forEachIndexed { i, id -> floating[id]?.copyInto(out, 4 * i) }
            }
            StageMode.Infinite -> FloatArray(3 + n * 4).also { out ->
                camera.copyInto(out)
                ids.forEachIndexed { i, id -> spatial[id]?.copyInto(out, 3 + 4 * i) }
            }
            else -> FloatArray(0)
        }
        val result = StageGeometry.layoutWithFractions(mode.ordinal, template, w, h, density,
            if (mode == StageMode.Infinite && overview) -1 else focus, scroll, n, parameters)
        return unpack(result)
    }

    private fun unpack(result: IntArray): List<Rect> {
        return List(result.size / 4) { i ->
            val offset = 4 * i
            Rect(result[offset], result[offset + 1], result[offset + 2], result[offset + 3])
        }
    }
}
