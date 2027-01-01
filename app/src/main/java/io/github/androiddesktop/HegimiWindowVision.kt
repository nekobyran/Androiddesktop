package io.github.androiddesktop

import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class HegimiWindowVision(
    private val bus: ShellCommandBus,
    private val active: () -> Boolean
) {
    companion object {
        const val NAME = "window_vision"
        private val expiry = Executors.newSingleThreadScheduledExecutor()

        fun definition() = JSONObject("""
            {"type":"function","function":{
              "name":"window_vision",
              "description":"优先用 locate 识别窗口内控件中心和截图。tap_batch 按原图像素点击，逐项传入原图宽高。不同窗口并行，同窗按顺序执行，失败停止该窗。每窗返回操作后画面，附件保留两分钟。调整窗口后重新定位。",
              "parameters":{"type":"object","required":["action"],"properties":{
                "action":{"type":"string","enum":["locate","tap_batch"]},
                "window_id":{"type":"integer","description":"locate 的目标窗口"},
                "query":{"type":"string","description":"可选控件文字或资源名"},
                "taps":{"type":"array","minItems":1,"maxItems":16,"items":{
                  "type":"object","required":["window_id","x","y","width","height"],
                  "properties":{"window_id":{"type":"integer"},"x":{"type":"integer"},"y":{"type":"integer"},
                    "width":{"type":"integer"},"height":{"type":"integer"}}}}
              }}
            }}
        """)

        fun frames(name: String, result: String, config: AgentEngine.Config,
                   tools: AgentEngine.ExtensionTools?): List<AgentEngine.ImageView> {
            if (name != NAME || !config.imageInput || tools == null || !result.startsWith("{")) return emptyList()
            val response = JSONObject(result)
            val windows = response.optJSONArray("windows") ?: JSONArray().put(response)
            val paths = JSONArray()
            for (i in 0 until windows.length()) {
                val path = windows.getJSONObject(i).optString("attachment")
                if (path.startsWith("attachment://")) paths.put(path)
            }
            if (paths.length() == 0 || !tools.nativeEnabled("view_images") ||
                !AgentEngine.permitted(tools, "view_images", JSONObject().put("paths", paths))) return emptyList()
            return (0 until paths.length()).mapNotNull {
                tools.recallImage(paths.getString(it).removePrefix("attachment://"))
            }
        }
    }

    private val images = LinkedHashMap<String, AgentEngine.ImageView>()
    fun image(id: String) = synchronized(images) { images[id] }

    private fun capture(id: Int, result: JSONObject) {
        check(active()) { "操作已停止" }
        val bitmap = bus.captureAutomationWindow(id)
        val bytes = try {
            result.put("width", bitmap.width).put("height", bitmap.height)
            val stream = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)) { "截图编码失败" }
            stream.toByteArray()
        } finally {
            bitmap.recycle()
        }
        val key = "window-" + UUID.randomUUID()
        synchronized(images) {
            val previous = images.values.lastOrNull { it.title == "窗口 $id" }
            if (previous != null) result.put("changed", !previous.bytes.contentEquals(bytes))
            if (images.size == 8) images.remove(images.keys.first())
            images[key] = AgentEngine.ImageView("窗口 $id", bytes, temporary = true)
        }
        expiry.schedule({ synchronized(images) { images.remove(key) } }, 2, TimeUnit.MINUTES)
        result.put("attachment", "attachment://$key").put("coordinate_space", "screenshot")
    }

    private fun locate(id: Int, query: String): JSONObject {
        require(id > 0) { "请选择应用窗口" }
        val result = JSONObject().put("window_id", id)
        capture(id, result)
        val targets = JSONArray()
        result.put("targets", targets)
        val observed = bus.windowAction(id, "observe", JSONObject())
        if (!observed.success) return result.put("observation_error", observed.output)
        val tree = JSONObject(observed.output)
        val accessibility = tree.optJSONObject("accessibility")
        if (accessibility != null && !accessibility.optBoolean("available")) {
            return result.put("hint", accessibility.optString("reason", "未获得控件信息，请按截图定位"))
        }
        val nodes = (accessibility ?: tree).getJSONArray("nodes")
        val state = tree.getJSONObject("state")
        val surface = accessibility != null && !state.getBoolean("display_capture")
        fun horizontal(value: Int) = if (!surface) value else state.getInt("surface_x") +
            (value.toLong() * state.getInt("surface_width") / state.getInt("display_width_px")).toInt()
        fun vertical(value: Int) = if (!surface) value else state.getInt("surface_y") +
            (value.toLong() * state.getInt("surface_height") / state.getInt("display_height_px")).toInt()
        for (i in 0 until nodes.length()) {
            val node = nodes.getJSONObject(i)
            if (!node.optBoolean("visible", true) || !node.optBoolean("enabled") || node.optBoolean("password")) continue
            val label = listOf("text", "description", "id", "resource_id", "hint")
                .map { node.optString(it) }.filter { it.isNotBlank() }.joinToString(" ")
            if (!label.contains(query, true) || (query.isBlank() && !node.optBoolean("clickable"))) continue
            val rect = node.getJSONObject("bounds")
            val left = maxOf(0, horizontal(rect.getInt("left")))
            val top = maxOf(0, vertical(rect.getInt("top")))
            val right = minOf(result.getInt("width"), horizontal(rect.getInt("right")))
            val bottom = minOf(result.getInt("height"), vertical(rect.getInt("bottom")))
            if (left >= right || top >= bottom) continue
            targets.put(JSONObject().put("label", label.take(120)).put("x", (left + right) / 2)
                .put("y", (top + bottom) / 2).put("bounds", JSONArray(listOf(left, top, right, bottom))))
            if (targets.length() == 48) break
        }
        return result
    }

    private fun click(id: Int, taps: List<JSONObject>): JSONObject {
        val result = JSONObject().put("window_id", id).put("completed", 0)
        try {
            for ((index, tap) in taps.withIndex()) {
                check(active() && !Thread.currentThread().isInterrupted) { "已停止" }
                val reply = bus.tapScreenshot(id, tap.getInt("x"), tap.getInt("y"),
                    tap.getInt("width"), tap.getInt("height"))
                if (!reply.success) return result.put("error", reply.output)
                result.put("completed", index + 1)
            }
            val drawn = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                val choreographer = android.view.Choreographer.getInstance()
                choreographer.postFrameCallback { choreographer.postFrameCallback { drawn.countDown() } }
            }
            if (!drawn.await(180, TimeUnit.MILLISECONDS)) result.put("frame_pending", true)
            capture(id, result)
        } catch (e: Exception) {
            result.put("error", e.message ?: e.javaClass.simpleName)
        }
        return result
    }

    private fun batch(taps: JSONArray): JSONObject {
        require(taps.length() in 1..16) { "每批需要 1 至 16 个坐标" }
        val groups = (0 until taps.length()).map { taps.getJSONObject(it) }.groupBy { tap ->
            val id = tap.getInt("window_id")
            require(id > 0 && tap.getInt("x") in 0 until tap.getInt("width") &&
                tap.getInt("y") in 0 until tap.getInt("height")) { "窗口或截图坐标无效" }
            id
        }
        require(groups.size <= 4) { "每批最多四个窗口" }
        val pool = Executors.newFixedThreadPool(groups.size)
        try {
            val pending = groups.map { (id, points) -> pool.submit<JSONObject> { click(id, points) } }
            val windows = pending.map { it.get() }
            return JSONObject().put("ok", windows.none { it.has("error") }).put("windows", JSONArray(windows))
        } finally {
            pool.shutdownNow()
        }
    }

    fun invoke(args: JSONObject): String = try {
        when (args.getString("action")) {
            "locate" -> locate(args.getInt("window_id"), args.optString("query"))
            "tap_batch" -> batch(args.getJSONArray("taps"))
            else -> error("未知窗口操作")
        }.toString()
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        "错误，操作已中断"
    } catch (e: Exception) {
        "错误，${e.message ?: e.javaClass.simpleName}"
    }
}
