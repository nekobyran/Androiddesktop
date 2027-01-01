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

    @JvmStatic external fun weightedGroupLayout(width: Int, height: Int, density: Float, focus: Int,
        scroll: Int, groups: IntArray, weights: FloatArray, axes: IntArray): IntArray

    @JvmStatic external fun freeGroupLayout(width: Int, height: Int, density: Float, focus: Int,
        scroll: Int, groups: IntArray, weights: FloatArray, axes: IntArray, placements: FloatArray): IntArray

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

// Group state follows PaperFly Stage v2.3.0 WorkspaceCard and SplitWeights.
// Copyright 2026 businiaoyo, LicenseRef-MITNC-1.0, see project/stage/LICENSE.
/** Persist window identity and proportions independently of viewport pixels. */
internal class StageViewport {
    var mode = StageMode.Stage
    var template = -1
    var scroll = 0
    var overview = false
    val splits = FloatArray(5) { Float.NaN }
    val camera = FloatArray(3)
    private val groups = mutableMapOf<String, Int>()
    private val groupAxes = mutableMapOf<Int, Int>()
    private val paneWeights = mutableMapOf<String, Float>()
    private val widths = mutableMapOf<String, Float>()

    // PaperFly WindowPlacement.initial/bounded. Coordinates include the title bar.
    private val freeGroups = mutableSetOf<Int>()
    private val placements = mutableMapOf<String, FloatArray>()
    private val cardBounds = mutableMapOf<Int, Rect>()
    private val stacking = mutableMapOf<String, Int>()

    private fun initialPlacement(index: Int): FloatArray {
        val offset = 0.025f + index % 5 * 0.055f
        return floatArrayOf(offset, offset, 0.70f, 0.70f)
    }

    fun isFreeGroup(id: String): Boolean = groups[id]?.let { it in freeGroups } == true

    fun freeGroupBounds(id: String): Rect? = groups[id]?.let { cardBounds[it] }?.let { Rect(it) }

    fun freeGroupOrder(id: String): Int = stacking[id] ?: 0

    fun toggleFreeGroup(ids: List<String>, rects: List<Rect>) {
        if (ids.size < 2) return
        val key = groups[ids.first()] ?: return
        if (freeGroups.remove(key)) {
            cardBounds.remove(key)
            return
        }
        freeGroups.add(key)
        cardBounds[key] = Rect().apply { rects.forEach { union(it) } }
        val ordered = ids + (members(key) - ids.toSet())
        ordered.forEachIndexed { index, id ->
            placements.getOrPut(id) { initialPlacement(index) }
            stacking.getOrPut(id) { index }
        }
    }

    fun moveFreeGroupPane(id: String, bounds: Rect, groupBounds: Rect) {
        if (!isFreeGroup(id) || groupBounds.isEmpty) return
        val width = groupBounds.width().toFloat()
        val height = groupBounds.height().toFloat()
        val w = (bounds.width() / width).coerceIn(0.15f, 1f)
        val h = (bounds.height() / height).coerceIn(0.15f, 1f)
        val x = ((bounds.left - groupBounds.left) / width).coerceIn(0f, 1f - w)
        val y = ((bounds.top - groupBounds.top) / height).coerceIn(0f, 1f - h)
        placements[id] = floatArrayOf(x, y, w, h)
    }

    private fun raiseMember(id: String) {
        val key = groups[id] ?: return
        if (key !in freeGroups) return
        val ordered = members(key).sortedBy { freeGroupOrder(it) }
        if (ordered.last() == id) return
        (ordered - id + id).forEachIndexed { index, member -> stacking[member] = index }
    }

    private fun forgetPlacement(id: String) {
        placements.remove(id)
        stacking.remove(id)
    }

    fun sameGroup(a: String, b: String): Boolean = a == b || groups[a]?.let { it == groups[b] } == true
    fun grouped(id: String) = groups[id]?.let { group -> groups.values.count { it == group } > 1 } == true

    private fun members(group: Int) = groups.filterValues { it == group }.keys.toList()

    // PaperFly WorkspaceCard.axis: 1 is a horizontal row with vertical dividers.
    fun groupVertical(id: String, width: Int, height: Int): Boolean = when (groups[id]?.let { groupAxes[it] }) {
        1 -> true
        2 -> false
        else -> width >= height
    }

    fun flipGroupAxis(id: String, width: Int, height: Int) {
        val key = groups[id] ?: return
        freeGroups.remove(key)
        cardBounds.remove(key)
        groupAxes[key] = if (groupVertical(id, width, height)) 2 else 1
    }

    // SplitWeights.reconcile retains the relative shares of surviving members.
    fun groupWeights(ids: List<String>): FloatArray {
        if (ids.isEmpty()) return FloatArray(0)
        var kept = 0
        var total = 0f
        for (id in ids) {
            val value = paneWeights[id] ?: continue
            kept++
            total += value
        }
        val retained = kept.toFloat() / ids.size
        return FloatArray(ids.size) { i ->
            paneWeights[ids[i]]?.let { it / total * retained } ?: (1f / ids.size)
        }
    }

    fun setGroupWeights(ids: List<String>, weights: FloatArray) {
        require(ids.size == weights.size && weights.all { it.isFinite() && it > 0f })
        val total = weights.sum()
        ids.forEachIndexed { i, id -> paneWeights[id] = weights[i] / total }
    }

    private fun reconcile(group: Int) {
        val ids = members(group)
        if (ids.size <= 1) {
            groupAxes.remove(group)
            cardBounds.remove(group)
            freeGroups.remove(group)
            ids.forEach {
                groups.remove(it)
                forgetPlacement(it)
                paneWeights.remove(it)
            }
        } else {
            setGroupWeights(ids, groupWeights(ids))
            if (group in freeGroups) {
                ids.forEachIndexed { index, id ->
                    placements.getOrPut(id) { initialPlacement(index) }
                    stacking.getOrPut(id) { index }
                }
            }
        }
    }

    fun join(main: String, other: String): Boolean {
        if (sameGroup(main, other)) return true
        val key = groups.getOrPut(main) { (groups.values.maxOrNull() ?: 0) + 1 }
        if (groups.values.count { it == key } >= 4) return false
        separate(other)
        groups[other] = key
        reconcile(key)
        return true
    }

    fun separate(id: String) {
        val old = groups.remove(id) ?: return
        paneWeights.remove(id)
        forgetPlacement(id)
        reconcile(old)
    }

    fun splitGroup(id: String, fraction: Float) {
        val group = groups[id] ?: return
        val ids = members(group)
        if (ids.size < 2) return
        val first = if (fraction.isFinite()) fraction.coerceIn(0.2f, 0.8f) else 1f / ids.size
        for (member in ids) {
            paneWeights[member] = if (member == id) first else (1f - first) / (ids.size - 1)
        }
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
        freeGroups.clear()
        placements.clear()
        stacking.clear()
        cardBounds.clear()
        paneWeights.clear()
        groupAxes.clear()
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

    fun ribbonWidth(id: String): Float? = widths[id]

    fun restoreRibbonWidth(id: String, width: Float?) {
        if (width == null) widths.remove(id) else resizeRibbon(id, width)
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
            groups[id]?.let { group ->
                data.put("group", group)
                if (group in freeGroups) data.put("freeform", true)
                placements[id]?.let { data.put("placement", numbers(it)) }
                stacking[id]?.let { data.put("order", it) }
                groupAxes[group]?.let { data.put("axis", it) }
                paneWeights[id]?.let { data.put("weight", it.toDouble()) }
            }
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
        groups.clear()
        freeGroups.clear()
        placements.clear()
        stacking.clear()
        cardBounds.clear()
        groupAxes.clear()
        paneWeights.clear()
        widths.clear()
        val legacy = mutableMapOf<Int, Float>()
        for (id in ids) {
            val data = json.optJSONObject(id) ?: continue
            if (data.has("group")) {
                val group = data.getInt("group")
                groups[id] = group
                if (data.optBoolean("freeform")) freeGroups.add(group)
                data.optJSONArray("placement")?.let { placements[id] = it.floats(4) }
                if (data.has("order")) stacking[id] = data.getInt("order")
                if (data.has("axis")) groupAxes[group] = data.getInt("axis")
                val weight = data.optDouble("weight").toFloat()
                if (weight.isFinite() && weight > 0f) paneWeights[id] = weight
                if (data.has("split")) legacy[group] = data.getDouble("split").toFloat()
            }
            if (data.has("width")) widths[id] = data.getDouble("width").toFloat()
            data.optJSONArray("desktop")?.let { floating[id] = it.floats(4) }
            data.optJSONArray("spatial")?.let { spatial[id] = it.floats(4) }
        }
        for (group in groups.values.toSet()) {
            val first = members(group).first()
            if (first !in paneWeights) legacy[group]?.let { splitGroup(first, it) }
            reconcile(group)
        }
    }

    fun frames(ids: List<String>, focus: Int, w: Int, h: Int, density: Float): List<Rect> {
        val n = ids.size
        if (mode == StageMode.Stage) {
            val keys = IntArray(n) { groups[ids[it]] ?: (Int.MAX_VALUE - it) }
            val weights = FloatArray(n) { paneWeights[ids[it]] ?: 1f }
            val axes = IntArray(n) { groupAxes[keys[it]] ?: 0 }
            if (freeGroups.isEmpty()) {
                return unpack(StageGeometry.weightedGroupLayout(w, h, density, focus, scroll, keys, weights, axes))
            }
            ids.getOrNull(focus)?.let(::raiseMember)
            val poses = FloatArray(n * 4)
            ids.forEachIndexed { i, id ->
                if (keys[i] in freeGroups) placements.getValue(id).copyInto(poses, i * 4)
            }
            val result = StageGeometry.freeGroupLayout(w, h, density, focus, scroll, keys, weights, axes, poses)
            cardBounds.clear()
            for (i in ids.indices) {
                if (keys[i] !in freeGroups || keys[i] in cardBounds) continue
                val j = (n + i) * 4
                cardBounds[keys[i]] = Rect(result[j], result[j + 1], result[j + 2], result[j + 3])
            }
            return unpack(result, n)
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

    private fun unpack(result: IntArray, count: Int = result.size / 4): List<Rect> {
        return List(count) { i ->
            val offset = 4 * i
            Rect(result[offset], result[offset + 1], result[offset + 2], result[offset + 3])
        }
    }
}
