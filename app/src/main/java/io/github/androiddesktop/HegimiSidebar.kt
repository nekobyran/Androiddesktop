package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The visible workbench owns the tabs. A tool result must come from that workbench. */
internal class HegimiSidebar(private val emit: (JSONObject) -> Unit) {
    companion object {
        const val NAME = "manage_sidebar"
        const val PLUGIN = "official-chat-layout"
    }

    private data class Request(val session: String, val reply: CompletableFuture<String>)
    private val pending = ConcurrentHashMap<String, Request>()

    fun definition(): JSONObject {
        fun choice(vararg values: String) = JSONObject().put("type", "string").put("enum", JSONArray(values.toList()))
        val fields = JSONObject()
            .put("action", choice("list", "open", "collapse", "create", "select", "close"))
            .put("side", choice("left", "right").put("description", "默认右侧工作区。左侧会话列表支持展开、收起和查看状态。"))
            .put("kind", choice("blank", "terminal", "browser", "files", "agents", "goals", "objects", "notes", "journal", "references", "windows"))
            .put("tab_id", JSONObject().put("type", "string").put("description", "从 list 结果取得，选择和关闭标签时必填"))
            .put("title", JSONObject().put("type", "string").put("description", "新标签标题"))
        val parameters = JSONObject().put("type", "object").put("properties", fields)
            .put("required", JSONArray().put("action")).put("additionalProperties", false)
        val tool = JSONObject().put("name", NAME).put("parameters", parameters)
            .put("description", "管理当前会话侧边栏。open 展开，collapse 收起，create 新建并显示标签，select 切换，close 关闭。不会执行命令或访问网址。")
        return JSONObject().put("type", "function").put("function", tool)
    }

    fun invoke(session: String, args: JSONObject): String {
        val id = UUID.randomUUID().toString()
        val request = Request(session, CompletableFuture())
        pending[id] = request
        return try {
            emit(JSONObject().put("event", "sidebar-action").put("sessionId", session)
                .put("requestId", id).put("args", args))
            request.reply.get(10, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            "错误：未收到侧边栏的执行结果"
        } finally {
            pending.remove(id)
        }
    }

    fun receive(message: JSONObject) {
        val request = pending[message.optString("requestId")] ?: return
        if (request.session != message.optString("sessionId")) return
        val result = message.optJSONObject("result") ?: return
        request.reply.complete(if (result.has("error")) "错误：" + result.optString("error") else result.toString())
    }
}
