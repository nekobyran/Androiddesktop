package io.github.androiddesktop

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Session-scoped contributions. Only the host page can change permissions or grant a reference. */
internal class HegimiActionPlugins(
    context: Context,
    private val workspace: NekoAgentWorkspace,
    private val enabled: (String) -> Boolean,
) {
    companion object {
        const val ACCESS = "official-tool-access"
        const val WINDOWS = "official-window-check"
        const val LIBRARY = "official-references"
        const val JOURNAL = "official-run-journal"
        val plugins = listOf(
            Triple(ACCESS, "工具权限", "按会话选择仅对话、只读或执行。停用不会放宽已保存的限制"),
            Triple(WINDOWS, "窗口核验", "查询焦点、最小化与最大化状态，等待窗口出现或关闭"),
            Triple(LIBRARY, "会话资料", "仅搜索和读取你主动添加到当前会话的文字"),
            Triple(JOURNAL, "执行记录", "筛选工具结果，查看异常并整理交接草稿"),
        )
        private val readOnly = setOf("app_list", "window_list", "desktop_observe",
            "reference_list", "reference_search", "reference_read")
        private val lock = Any()
    }

    private val prefs = context.applicationContext.getSharedPreferences("hegimi_action_sessions", Context.MODE_PRIVATE)
    private val vault = HegimiCredentialVault("hegimi_user_references_v1")
    private val main = Handler(Looper.getMainLooper())
    private val schemas = context.assets.open("neko-agent/official-action-tools.json").bufferedReader().use {
        val items = JSONArray(it.readText())
        (0 until items.length()).associate { i ->
            val tool = items.getJSONObject(i)
            tool.getJSONObject("function").getString("name") to tool
        }
    }

    private fun owner(name: String) = if (name == "desktop_observe") WINDOWS else LIBRARY
    fun tools(id: String): List<String> = schemas.keys.filter { owner(it) == id }

    fun mode(session: String) = prefs.getString("mode:$session", "execute") ?: "execute"
    fun allowed(session: String, name: String): Boolean = when (mode(session)) {
        "execute" -> true
        "observe" -> name in readOnly
        else -> false
    }

    fun instructions(session: String): String? = when (mode(session)) {
        "chat" -> "本轮仅对话，不调用工具或声称已做设备操作。"
        "observe" -> "本轮只读。仅使用已提供的查询工具，不执行修改，不声称完成未执行的操作。"
        else -> null
    }

    private fun available(name: String, session: String): Boolean {
        if (!allowed(session, name) || !enabled(owner(name))) return false
        return if (owner(name) == WINDOWS) enabled("official-desktop") else prefs.contains("docs:$session")
    }

    fun definitions(session: String, result: JSONArray) {
        schemas.forEach { (name, schema) -> if (available(name, session)) result.put(schema) }
    }

    private var cachedKey: String? = null
    private var cachedDocs = JSONArray()
    private fun documents(session: String): JSONArray {
        val encoded = prefs.getString("docs:$session", null)
        if (encoded != cachedKey) {
            cachedDocs = if (encoded == null) JSONArray() else vault.decode(encoded).getJSONArray("items")
            cachedKey = encoded
        }
        return cachedDocs
    }

    private fun catalog(rows: JSONArray): JSONArray {
        val list = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            list.put(JSONObject().put("id", row.getString("id")).put("title", row.getString("title"))
                .put("lines", row.getInt("lines")).put("length", row.getInt("length")))
        }
        return list
    }

    private var previewSession: String? = null
    private var preview: JSONObject? = null
    private var lastWindowSession: String? = null
    private var lastSnapshot: JSONObject? = null
    fun state(session: String): JSONObject = synchronized(lock) {
        val state = JSONObject().put("mode", mode(session))
        if (enabled(LIBRARY)) {
            try {
                state.put("documents", catalog(documents(session)))
                if (previewSession == session) state.put("preview", preview)
            } catch (_: Exception) {
                state.put("error", "无法读取加密资料，请检查设备密钥。")
            }
        }
        if (lastWindowSession == session && enabled(WINDOWS) && enabled("official-desktop"))
            state.put("snapshot", lastSnapshot)
        state
    }

    fun inherit(source: String, target: String) {
        prefs.edit().putString("mode:$target", mode(source)).apply()
    }

    fun remove(session: String) = synchronized(lock) {
        if (lastWindowSession == session) lastSnapshot = null
        if (previewSession == session) preview = null
        cachedKey = null
        cachedDocs = JSONArray()
        prefs.edit().remove("docs:$session").remove("mode:$session").apply()
    }

    fun handle(message: JSONObject, session: String, busy: Boolean): String? = synchronized(lock) {
        val plugin = message.getString("plugin")
        require(message.optString("sessionId") == session && enabled(plugin)) { "会话已切换或插件已停用" }
        when (plugin) {
            ACCESS -> {
                require(!busy) { "请先停止当前任务再更改权限" }
                val value = message.getString("mode")
                require(value in listOf("execute", "observe", "chat")) { "未知权限" }
                prefs.edit().putString("mode:$session", value).apply()
                null
            }
            WINDOWS -> {
                require(enabled("official-desktop")) { "请先启用桌面与浏览器" }
                lastWindowSession = session
                lastSnapshot = JSONObject().put("time", System.currentTimeMillis()).put("windows", snapshot())
                null
            }
            LIBRARY -> {
                val old = documents(session)
                when (message.optString("operation")) {
                    "search", "read" -> {
                        val operation = message.getString("operation")
                        val args = message.getJSONObject("args")
                        preview = query("reference_$operation", args, old).put("request", args)
                        previewSession = session
                        return@synchronized null
                    }
                    "dismiss" -> {
                        preview = null
                        return@synchronized null
                    }
                }
                val next = JSONArray()
                val remove = message.optString("operation") == "remove"
                for (i in 0 until old.length()) {
                    val row = old.getJSONObject(i)
                    if (!remove || row.getString("id") != message.getString("id")) next.put(row)
                }
                if (remove) {
                    require(next.length() < old.length()) { "这份资料已移除" }
                } else {
                    require(message.optString("operation") == "add") { "未知资料操作" }
                    val title = message.getString("title").trim()
                    val text = message.getString("text").replace("\r\n", "\n")
                    require(title.length in 1..80 && text.isNotBlank() && text.length <= 24000) { "请填写标题和不超过 24000 字的正文" }
                    require(next.length() < 12) { "每个会话最多保存 12 份资料" }
                    next.put(JSONObject().put("id", UUID.randomUUID().toString()).put("title", title)
                        .put("text", text).put("length", text.length).put("lines", text.count { it == '\n' } + 1))
                }
                val key = "docs:$session"
                val edit = prefs.edit()
                val encoded = if (next.length() == 0) null else vault.encode(JSONObject().put("items", next))
                if (encoded == null) edit.remove(key) else edit.putString(key, encoded)
                check(edit.commit()) { "保存资料失败" }
                preview = null
                cachedKey = encoded
                cachedDocs = next
                if (remove) "已移除资料，既有对话记录不变" else "已加入当前会话资料"
            }
            else -> error("未知插件")
        }
    }

    private fun snapshot(): JSONArray {
        val rows = JSONArray()
        workspace.windowSnapshot().forEach { w ->
            val item = JSONObject().put("window_id", w.id).put("app", w.label)
                .put("package", w.packageName).put("focused", w.focused && w.visible)
                .put("visible", w.visible).put("minimized", w.minimized).put("maximized", w.maximized)
            w.bounds?.let { item.put("bounds", JSONArray(listOf(it.left, it.top, it.right, it.bottom))) }
            rows.put(item)
        }
        return rows
    }

    private fun query(name: String, args: JSONObject, rows: JSONArray): JSONObject {
        val input = JSONObject().put("name", name).put("args", args).put("rows", rows)
        return JSONObject(HegimiActionNative.query(input.toString()))
    }

    private fun observe(session: String, args: JSONObject): JSONObject {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(available("desktop_observe", session)) { "窗口核验已停用" }
            val task = FutureTask { snapshot() }
            main.post(task)
            val rows = task.get(3, TimeUnit.SECONDS)
            val result = query("desktop_observe", args, rows)
            val elapsed = SystemClock.elapsedRealtime() - start
            val limit = result.getLong("timeout_ms")
            if (result.getBoolean("matched") || elapsed >= limit) {
                check(available("desktop_observe", session)) { "窗口核验已停用" }
                val timeout = limit > 0 && !result.getBoolean("matched")
                return result.put("elapsed_ms", elapsed).put("timed_out", timeout).put("ok", !timeout)
            }
            Thread.sleep(minOf(180L, limit - elapsed))
        }
    }

    fun invoke(session: String, name: String, args: JSONObject): String? {
        if (name !in schemas) return null
        return try {
            check(available(name, session)) { "当前会话未授权该工具或尚无资料" }
            if (name == "desktop_observe") return observe(session, args).toString()
            val rows = synchronized(lock) { documents(session) }
            val result = if (name == "reference_list") JSONObject().put("ok", true).put("items", catalog(rows))
                else query(name, args, rows)
            check(available(name, session) && synchronized(lock) { documents(session) === rows }) { "资料已更改，请重新查询" }
            result.toString()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            val reason = if (e is IllegalArgumentException || e is IllegalStateException) e.message else "无法读取数据，请重试"
            JSONObject().put("ok", false).put("error", reason).toString()
        }
    }
}

private object HegimiActionNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }
    @JvmStatic external fun query(input: String): String
}
