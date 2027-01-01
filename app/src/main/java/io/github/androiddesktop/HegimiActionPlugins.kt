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
    private val changed: () -> Unit,
    private val host: android.widget.FrameLayout,
    browserFactory: HegimiBrowserFactory?,
) {
    companion object {
        const val ACCESS = "official-tool-access"
        const val BACKGROUND = "official-background-windows"
        const val WINDOWS = "official-window-check"
        const val LIBRARY = "official-references"
        const val JOURNAL = "official-run-journal"
        val plugins = listOf(
            Triple(ACCESS, "工具权限", "按会话选择计划、仅对话、只读或执行，按工具授权。停用不会放宽已保存的限制"),
            Triple(BACKGROUND, "后台窗口", "在当前会话创建、操作和关闭前台不可见的浏览器及独立应用窗口"),
            Triple(WINDOWS, "窗口核验", "查询 Androiddesktop 窗口授权、焦点和窗口状态，等待窗口出现或关闭"),
            Triple(LIBRARY, "会话资料", "仅搜索和读取你主动添加到当前会话的文字"),
            Triple(JOURNAL, "执行记录", "筛选工具结果，查看异常并整理交接草稿"),
        )
        private val readOnly = setOf(HegimiToolSearch.NAME, HegimiSidebar.NAME, "desktop_settings_get",
            "files_stat", "files_open", "get_goal", "get_context_remaining", "sleep", "wait_for_environment", "send_message_to_user_async",
            "request_user_input_async", "list_agents", HegimiPluginRequests.LIST,
            "settings_catalog", "settings_controls", HegimiSettingOwners.READ, "ide_read_file", "ide_build_result",
            "list_mcp_resources", "list_mcp_resource_templates",
            "read_mcp_resource", "clock", "request_user_input", "read_file", "list_dir", "grep_files",
            "delay", "wait", "wait_agent", "window_background_list", "app_list", "window_list", "desktop_observe", "desktop_permissions",
            "reference_list", "reference_search", "reference_read", "agent_skill_list", "agent_skill_read")
        private val lock = Any()
    }

    private val prefs = context.applicationContext.getSharedPreferences("hegimi_action_sessions", Context.MODE_PRIVATE)
    private val vault = HegimiCredentialVault("hegimi_user_references_v1")
    val policy = HegimiToolPolicy(context, changed)
    private val status = HegimiDesktopStatus(context)
    private val main = Handler(Looper.getMainLooper())
    private val schemas = context.assets.open("neko-agent/official-action-tools.json").bufferedReader().use {
        val items = JSONArray(it.readText())
        (0 until items.length()).associate { i ->
            val tool = items.getJSONObject(i)
            tool.getJSONObject("function").getString("name") to tool
        }
    }

    private val background = HegimiBackgroundWindows(context)
    private val hiddenBrowser = HegimiHiddenBrowser(host, browserFactory)

    private fun owner(name: String) = when {
        name.startsWith("window_background_") -> BACKGROUND
        name == "desktop_observe" || name == "desktop_permissions" -> WINDOWS
        else -> LIBRARY
    }

    fun sync() {
        if (!enabled(BACKGROUND) || !enabled("official-desktop")) {
            background.clear()
            hiddenBrowser.clear()
        } else if (!enabled(HegimiWorkspacePlugins.BROWSER)) hiddenBrowser.clear()
    }

    fun dispose() {
        background.dispose()
        hiddenBrowser.clear()
    }
    fun tools(id: String): List<String> = schemas.keys.filter { owner(it) == id }
    fun browserSurface(session: String) = if (enabled(BACKGROUND) && enabled(HegimiWorkspacePlugins.BROWSER))
        hiddenBrowser.surface(session) else null

    fun mode(session: String) = prefs.getString("mode:$session", "execute") ?: "execute"
    fun restriction(session: String, name: String): String? {
        if (name in HegimiOperationOverlay.tools && !enabled(HegimiOperationOverlay.ID)) return "窗口操作提示已停用"
        when (policy.rule(name)) {
            "deny" -> return "权限已拒绝"
            "ask" -> if (!enabled(ACCESS)) return "审批插件已停用"
        }
        return when (mode(session)) {
            "plan" -> if (name in readOnly || name == "update_plan") null else "计划模式限制"
            "execute" -> null
            "observe" -> if (name in readOnly) null else "只读模式限制"
            else -> "仅对话模式"
        }
    }

    fun allowed(session: String, name: String) = restriction(session, name) == null

    fun instructions(session: String): String? = when (mode(session)) {
        "plan" -> "本轮是计划模式。先查阅可用信息，再使用 update_plan 同步具体步骤与验收项。只制定计划，不操作设备、不安装或修改文件，等待用户切换至执行模式。"
        "chat" -> "本轮仅对话，不调用工具或声称已做设备操作。"
        "observe" -> "本轮只读。仅使用已提供的查询工具，不执行修改，不声称完成未执行的操作。"
        else -> null
    }

    fun unavailable(session: String, name: String): String? {
        restriction(session, name)?.let { return it }
        if (name !in schemas) return null
        val plugin = owner(name)
        if (!enabled(plugin)) return "插件已停用"
        if (plugin == BACKGROUND && name == "window_background_browser" && !enabled(HegimiWorkspacePlugins.BROWSER)) return "浏览器插件已停用"
        if ((plugin == WINDOWS || plugin == BACKGROUND) && !enabled("official-desktop")) return "桌面插件已停用"
        if (plugin == LIBRARY && !prefs.contains("docs:$session")) return "尚未添加资料"
        return null
    }

    private fun available(name: String, session: String) = unavailable(session, name) == null

    fun definitions(result: JSONArray) {
        schemas.values.forEach { result.put(it) }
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
    fun preview(session: String, display: Int): android.graphics.Bitmap {
        check(enabled(BACKGROUND)) { "后台窗口已停用" }
        check(host.context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false) { "请先解锁设备" }
        if (display > 0) return background.preview(session, display)
        check(enabled(HegimiWorkspacePlugins.BROWSER)) { "浏览器已停用" }
        return onMain { hiddenBrowser.preview(session) }
    }

    fun state(session: String, children: List<String> = emptyList()): JSONObject = synchronized(lock) {
        val state = JSONObject().put("mode", mode(session)).put("policy", policy.state(session, children))
            .put("defaultMode", prefs.getString("defaultMode", "execute"))
        if (enabled(BACKGROUND)) {
            state.put("backgroundWindows", background.tabs(session))
            if (enabled(HegimiWorkspacePlugins.BROWSER)) state.put("hiddenBrowser", hiddenBrowser.title(session))
        }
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

    fun initialize(target: String) {
        prefs.edit().putString("mode:$target", prefs.getString("defaultMode", "execute")).apply()
    }

    fun inherit(source: String, target: String) {
        prefs.edit().putString("mode:$target", mode(source)).apply()
    }

    fun remove(session: String) = synchronized(lock) {
        background.remove(session)
        hiddenBrowser.remove(session)
        policy.cancel(session)
        if (lastWindowSession == session) lastSnapshot = null
        if (previewSession == session) preview = null
        cachedKey = null
        cachedDocs = JSONArray()
        prefs.edit().remove("docs:$session").remove("mode:$session").apply()
    }

    fun handle(
        message: JSONObject, activeId: String, busy: Boolean, children: List<String> = emptyList(),
    ): String? = synchronized(lock) {
        val session = activeId
        val plugin = message.getString("plugin")
        require(message.optString("sessionId") == session && enabled(plugin)) { "会话已切换或插件已停用" }
        when (plugin) {
            ACCESS -> {
                if (message.optString("operation") == "decide") {
                    policy.decide(session, message, children)
                    return@synchronized null
                }
                require(!busy) { "请先停止当前任务再更改权限" }
                if (message.optString("operation") == "rule") {
                    policy.save(message.getString("key"), message.getString("value"))
                    return@synchronized null
                }
                val value = message.getString("mode")
                require(value in listOf("execute", "observe", "chat", "plan")) { "未知权限" }
                if (message.optString("operation") == "default") {
                    prefs.edit().putString("defaultMode", value).apply()
                } else {
                    val edit = prefs.edit().putString("mode:$session", value)
                    if (message.optBoolean("remember", true)) edit.putString("defaultMode", value)
                    edit.apply()
                }
                null
            }
            WINDOWS -> {
                require(enabled("official-desktop")) { "请先启用桌面与浏览器" }
                lastWindowSession = session
                val current = JSONObject().put("time", System.currentTimeMillis()).put("windows", snapshot())
                lastSnapshot = current
                main.postDelayed({
                    if (lastSnapshot === current && !current.has("permissions") && !current.has("probeError")) {
                        current.put("probeError", "授权检查超时，请重新查询")
                        changed()
                    }
                }, 12_000)
                CoreIoDispatcher.execute {
                    val data = runCatching { status.probe() }
                    main.post {
                        if (lastSnapshot === current && enabled(WINDOWS) && enabled("official-desktop")) {
                            data.fold({
                                current.remove("probeError")
                                current.put("permissions", it.put("desktopStarted", workspace.desktopStarted()))
                            }, { current.put("probeError", "授权检查失败，请检查服务后重试") })
                            changed()
                        }
                    }
                }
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

    private fun <T> onMain(block: () -> T): T {
        val request = FutureTask { block() }
        main.post(request)
        try {
            return request.get(5, TimeUnit.SECONDS)
        } finally {
            request.cancel(false)
        }
    }

    fun invoke(session: String, name: String, args: JSONObject): String? {
        if (name !in schemas) return null
        return try {
            check(available(name, session)) { "当前会话未授权该工具或尚无资料" }
            if (owner(name) == BACKGROUND) {
                if (name == "window_background_browser") {
                    val result = onMain {
                        check(available(name, session)) { "后台浏览器已停用" }
                        hiddenBrowser.perform(session, args)
                    }.get(25, TimeUnit.SECONDS)
                    changed()
                    return result.toString()
                }
                val response = background.invoke(session, name, args)
                if (name == "window_background_create" || name == "window_background_close") changed()
                if (name == "window_background_list") {
                    response.put("browser_open", onMain { hiddenBrowser.exists(session) })
                }
                return response.toString()
            }
            if (name == "desktop_permissions") {
                val data = status.probe()
                val started = FutureTask { workspace.desktopStarted() }
                main.post(started)
                data.put("desktopStarted", started.get(3, TimeUnit.SECONDS))
                check(available(name, session)) { "窗口核验已停用" }
                return data.put("ok", true).toString()
            }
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

internal object HegimiActionNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }
    @JvmStatic external fun query(input: String): String
}
