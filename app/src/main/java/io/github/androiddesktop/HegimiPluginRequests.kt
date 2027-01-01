package io.github.androiddesktop

import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** One instance per NekoExtensionTools. Codex rust-v0.169.0 discoverable plugin presentation. */
internal class HegimiPluginRequests(
    private val market: AppMarketRepository,
    private val store: NekoAgentPluginStore,
    private val questions: HegimiQuestions,
    private val transaction: (() -> NekoAgentPluginStore.Candidate) -> NekoAgentPlugin,
) {
    companion object {
        const val ID = "official-plugin-requests"
        const val LIST = "list_available_plugins_to_install"
        const val REQUEST = "request_plugin_install"
        val names = setOf(LIST, REQUEST)
        private const val ACCEPT = "确认安装"
    }

    private data class Entry(
        val id: String,
        val name: String,
        val version: String,
        val url: String,
        val description: String,
    )

    @Volatile private var listed = emptyMap<String, Entry>()
    private val requesting = AtomicBoolean()

    fun definitions(all: JSONArray) {
        fun tool(name: String, description: String, fields: JSONObject, vararg required: String) {
            val parameters = JSONObject().put("type", "object").put("properties", fields)
                .put("required", JSONArray(required.toList())).put("additionalProperties", false)
            val function = JSONObject().put("name", name).put("description", description).put("parameters", parameters)
            all.put(JSONObject().put("type", "function").put("function", function))
        }
        fun text(description: String) = JSONObject().put("type", "string").put("description", description)
        tool(LIST, "用户明确要求使用某个尚不可用的插件时，列出市场中可安装的插件。", JSONObject())
        tool(REQUEST, "仅请求安装刚刚由 $LIST 列出且与用户明确要求完全匹配的插件。必须单独调用，等待用户确认。",
            JSONObject().put("tool_type", text("候选类型").put("enum", JSONArray().put("plugin")))
                .put("action_type", text("安装操作").put("enum", JSONArray().put("install")))
                .put("tool_id", text("列表中原样返回的 id"))
                .put("suggest_reason", text("用一行说明该插件如何满足用户要求")),
            "tool_type", "action_type", "tool_id", "suggest_reason")
    }

    private fun available(owner: Thread): Map<String, Entry> {
        val pending = CompletableFuture<Pair<String?, String?>>()
        market.fetchCatalogJson { raw, failure -> pending.complete(raw to failure) }
        while (!pending.isDone) {
            HegimiWaitTools.checkActive(owner)
            try {
                pending.get(200, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                continue
            }
        }
        val (raw, failure) = pending.get()
        if (failure != null) error(failure)
        val items = JSONObject(checkNotNull(raw) { "市场目录为空" }).optJSONArray("agentPlugins") ?: JSONArray()
        val installed = store.committedList().mapTo(mutableSetOf()) { it.id }
        val entries = mutableMapOf<String, Entry>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val id = (item.opt("id") as? String)?.trim() ?: continue
            if (!NekoAgentPluginStore.ID_RE.matches(id) || id.startsWith("official-") || id in installed) continue
            val version = (item.opt("version") as? String)?.trim().orEmpty()
            val name = (item.opt("name") as? String)?.trim().orEmpty()
            val source = (item.opt("url") as? String)?.trim().orEmpty()
            if (version.isBlank() || name.isBlank() || source.isBlank()) continue
            val url = market.resolveCatalogUrl(source)
            if (!url.startsWith("https://", true)) continue
            val location = URI(url)
            if (location.host == null || location.userInfo != null) continue
            val description = item.optString("description")
            val end = description.offsetByCodePoints(0, minOf(240, description.codePointCount(0, description.length)))
            check(id !in entries) { "市场目录中插件 $id 存在重复条目" }
            entries[id] = Entry(id, name, version, url, description.substring(0, end))
        }
        return entries
    }

    private fun confirmation(entry: Entry, reason: String): JSONObject {
        fun option(label: String, description: String) = JSONObject().put("label", label).put("description", description)
        val prompt = "是否允许安装并启用市场插件？\n插件 ${JSONObject.quote(entry.name)}（${entry.id}）" +
            "\n版本 ${JSONObject.quote(entry.version)}\n来源 ${URI(entry.url).host}\n代理说明 ${JSONObject.quote(reason)}"
        val question = JSONObject().put("id", "install").put("header", "插件安装")
            .put("question", prompt).put("options", JSONArray()
                .put(option("不安装", "不下载或执行插件"))
                .put(option(ACCEPT, "下载插件并执行初始化，成功后启用")))
        return JSONObject().put("questions", JSONArray().put(question))
    }

    /** The caller must apply its normal authorization to LIST/REQUEST before dispatch. */
    fun invoke(
        name: String,
        args: JSONObject,
        sessionId: String,
        owner: Thread,
        authorize: (String, JSONObject) -> Boolean,
        exposed: (String) -> Boolean,
    ): String {
        var reply: JSONObject? = null
        var acquired = false
        try {
            check(Looper.myLooper() != Looper.getMainLooper()) { "插件市场工具须在工作线程执行" }
            HegimiWaitTools.checkActive(owner)
            check(name in names && exposed(name)) { "当前会话没有插件市场工具权限" }
            if (name == LIST) {
                listed = emptyMap()
                val candidates = available(owner)
                HegimiWaitTools.checkActive(owner)
                check(exposed(LIST)) { "市场列表权限已失效" }
                val tools = JSONArray()
                for (item in candidates.values.sortedWith(compareBy<Entry> { it.name }.thenBy { it.id })) {
                    tools.put(JSONObject().put("id", item.id).put("name", item.name)
                        .put("description", item.description).put("tool_type", "plugin")
                        .put("has_skills", false).put("mcp_server_names", JSONArray()).put("app_connector_ids", JSONArray()))
                }
                listed = candidates
                return JSONObject().put("tools", tools).toString()
            }
            require(args.opt("tool_type") == "plugin" && args.opt("action_type") == "install") {
                "当前市场仅支持安装 plugin"
            }
            val reason = (args.opt("suggest_reason") as? String)?.trim().orEmpty()
            require(reason.isNotEmpty() && '\n' !in reason && '\r' !in reason) { "请提供一行非空安装理由" }
            val entry = listed[args.optString("tool_id")] ?: error("请先调用 $LIST 并选择其中的插件")
            acquired = requesting.compareAndSet(false, true)
            check(acquired) { "已有插件安装请求正在处理" }
            fun checkPermissions() {
                HegimiWaitTools.checkActive(owner)
                check(exposed(REQUEST) && exposed(LIST) && exposed("agent_plugin_install") &&
                    exposed("request_user_input") && listed[entry.id] == entry) { "插件候选或安装授权已失效" }
            }
            checkPermissions()
            val details = JSONObject().put("id", entry.id).put("name", entry.name)
                .put("version", entry.version).put("source", URI(entry.url).host).put("suggest_reason", reason)
            if (!authorize("agent_plugin_install", details)) return AgentEngine.DENIED
            val prompt = confirmation(entry, reason)
            if (!authorize("request_user_input", prompt)) return AgentEngine.DENIED
            checkPermissions()
            val result = JSONObject().put("completed", false).put("user_confirmed", false)
                .put("tool_type", "plugin").put("action_type", "install").put("tool_id", entry.id)
                .put("tool_name", entry.name).put("suggest_reason", reason)
            reply = result
            val answer = questions.invoke(sessionId, prompt)
            if (!answer.startsWith("{")) return result.put("error", answer).toString()
            val choices = JSONObject(answer).getJSONObject("answers").getJSONObject("install").getJSONArray("answers")
            if (choices.length() != 1 || choices.opt(0) != ACCEPT) return result.toString()
            result.put("user_confirmed", true)
            checkPermissions()
            check(available(owner)[entry.id] == entry) { "市场条目已变化或已安装，请重新查询" }
            checkPermissions()
            val candidate = openHttpsStream(entry.url).use { store.prepare(it, entry.id to entry.version) }
            check(candidate.original == null) { "该插件已安装，不能通过安装请求覆盖" }
            checkPermissions()
            val installed = transaction {
                checkPermissions()
                candidate
            }
            check(installed.id == entry.id && installed.version == entry.version && installed.enabled) {
                "安装事务未返回已启用的目标插件"
            }
            listed = listed - entry.id
            return result.put("completed", true).toString()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            return (reply ?: JSONObject()).put("error", e.message ?: "插件市场操作失败").toString()
        } finally {
            if (acquired) requesting.set(false)
        }
    }
}
