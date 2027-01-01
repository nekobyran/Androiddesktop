package io.github.androiddesktop

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Turn-scoped control tools. Contracts follow openai/codex rust-v0.169.0, Apache-2.0. */
internal class HegimiTurnControls {
    companion object {
        const val ID = "official-turn-controls"
        const val MAX_SLEEP = 43_200_000L
        val questions = setOf("request_user_input_async","send_message_to_user_async")
        val names = questions + setOf("get_context_remaining","new_context","sleep","wait_for_environment",
            "request_permissions")
        fun definitions(all: JSONArray) {
            fun type(value: String) = JSONObject().put("type",value)
            fun text() = type("string")
            fun array(item: JSONObject) = type("array").put("items",item)
            fun obj(fields: JSONObject, vararg required: String) = type("object").put("properties",fields)
                .put("required",JSONArray(required.toList())).put("additionalProperties",false)
            fun add(name: String, description: String, fields: JSONObject = JSONObject(), vararg required: String) {
                val spec = JSONObject().put("name",name).put("description",description).put("parameters",obj(fields,*required))
                all.put(JSONObject().put("type","function").put("function",spec))
            }
            val question = obj(JSONObject().put("title",text()).put("options",array(text()).put("minItems",1)),"title")
            add("request_user_input_async","向用户提出可选回答的问题，不阻塞后续工作。回答到达后会作为用户消息送达。",
                JSONObject().put("questions",array(question).put("minItems",1)),"questions")
            add("send_message_to_user_async","立即显示重要消息，不等待回复。",JSONObject().put("message",text()),"message")
            add("get_context_remaining","读取模型剩余上下文 tokens_left，未知时返回 null。")
            add("new_context","从下一次模型请求开始使用新上下文。不总结、不删除本地聊天、文件或运行环境。")
            add("sleep","暂停至指定时长或收到当前轮次的新输入，返回实际耗时。",
                JSONObject().put("duration_ms",type("integer").put("minimum",1).put("maximum",MAX_SLEEP)),"duration_ms")
            add("wait_for_environment","等待已启动安装或验证的 ASL 环境就绪，不主动安装。",
                JSONObject().put("environment_id",text().put("enum",JSONArray().put("asl"))),"environment_id")
            val files = obj(JSONObject().put("read",array(text())).put("write",array(text())))
            val permissions = obj(JSONObject().put("file_system",files)
                .put("network",obj(JSONObject().put("enabled",type("boolean")))))
            add("request_permissions","申请本轮项目文件工具的额外目录。只授予经用户审批且桌面文件管理器已有权限的目录。不扩展终端、系统或网络权限。",
                JSONObject().put("reason",text()).put("permissions",permissions)
                    .put("environment_id",text().put("enum",JSONArray().put("project"))),"permissions")
        }
    }

    var live: HegimiLiveInstructions? = null
    private val inbox = LinkedBlockingDeque<String>()
    private val reset = AtomicBoolean()
    @Volatile var usage: AgentEngine.ContextUsage? = null
    private val readRoots = mutableSetOf<String>()
    private val writeRoots = mutableSetOf<String>()

    fun offer(text: String) { inbox.addLast(text) }
    fun poll(): String? = inbox.pollFirst()
    fun pending() = inbox.isNotEmpty()
    fun drain(): List<String> = ArrayList<String>().also { inbox.drainTo(it) }
    fun restore(text: String) { inbox.addFirst(text) }
    fun takeReset() = reset.getAndSet(false)
    fun reset() {
        usage = null
        reset.set(true)
    }

    fun remaining(config: AgentEngine.Config?): String {
        val measured = usage
        val limit = listOfNotNull(measured?.limit,config?.historyBudget?.toLong()).filter { it > 0 }.minOrNull()
        val left = if (measured == null || limit == null) null else (limit - measured.used).coerceAtLeast(0)
        return JSONObject().put("tokens_left",left ?: JSONObject.NULL).toString()
    }

    fun sleep(args: JSONObject): String {
        val raw = args.opt("duration_ms") as? Number
        val duration = raw?.toLong() ?: return "错误：请提供整数 duration_ms"
        if (duration !in 1..MAX_SLEEP || duration.toDouble()!=raw.toDouble()) return "错误：等待时间必须为 1 到 $MAX_SLEEP 毫秒"
        val start = SystemClock.elapsedRealtime()
        val input = inbox.pollFirst(duration,TimeUnit.MILLISECONDS)
        if (input != null) inbox.addFirst(input)
        return JSONObject().put("wall_time_seconds",(SystemClock.elapsedRealtime()-start)/1000.0)
            .put("interrupted",input != null).toString()
    }

    fun environment(args: JSONObject, linux: LinuxEnvironment): String {
        if (args.optString("environment_id") != "asl") return "错误：未知执行环境"
        val result = linux.awaitSetupResult(900_000L, cancel = { Thread.currentThread().isInterrupted })
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val ready = (result == null || result.success) && linux.isInstalled()
        return JSONObject().put("environment_id","asl").put("ready",ready)
            .put("error",if (ready) null else result?.output ?: "ASL 尚未安装或启动").toString()
    }

    @Synchronized fun extraRoots(write: Boolean) = if (write) writeRoots.toList() else (readRoots + writeRoots).toList()

    @Synchronized fun permissions(args: JSONObject, checkRoot: (String) -> Unit): String {
        if (args.optString("environment_id","project") != "project") return "错误：仅支持项目目录权限"
        val request = args.optJSONObject("permissions") ?: return "错误：缺少 permissions"
        val paths = request.optJSONObject("file_system")
        val granted = JSONObject()
        val files = JSONObject()
        for (key in listOf("read","write")) {
            val roots = paths?.optJSONArray(key) ?: continue
            val accepted = JSONArray()
            for (i in 0 until roots.length()) {
                val path = roots.optString(i)
                val dir = java.io.File(path)
                if (!dir.isAbsolute || dir.canonicalPath != path || path == "/") continue
                try {
                    checkRoot(path)
                } catch (_: IllegalArgumentException) {
                    continue
                }
                if (key == "write") writeRoots.add(path) else readRoots.add(path)
                accepted.put(path)
            }
            if (accepted.length() > 0) files.put(key,accepted)
        }
        if (files.length() > 0) granted.put("file_system",files)
        return JSONObject().put("permissions",granted).put("scope","turn").toString()
    }
}
