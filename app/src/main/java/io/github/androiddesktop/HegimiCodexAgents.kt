package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Tool protocol: https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/handlers/multi_agents_spec.rs */
internal class HegimiCodexAgents {
    data class Child(
        val id: String,
        val parentId: String,
        val status: String,
        val result: String = "",
        val nickname: String = "",
    )

    private val main = Handler(Looper.getMainLooper())
    // Accessed only on the panel thread. Closing retains the session and its history.
    private val closed = mutableSetOf<Pair<String, String>>()
    private val descriptions = mapOf(
        "spawn_agent" to "创建当前会话的子代理并开始任务。agent_type 为子代理角色名称或 ID，省略时使用默认角色。",
        "send_input" to "向直属子代理提交后续任务。interrupt 为 true 时先停止当前任务。",
        "wait_agent" to "等待指定直属子代理中任意一个结束，返回真实结果。超时不停止任务。",
        "close_agent" to "停止并关闭直属子代理，保留对话记录。",
        "resume_agent" to "重新开放已关闭的直属子代理，使用 send_input 继续对话。",
    )

    fun handles(name: String) = name in descriptions

    fun definitions(all: JSONArray) {
        for ((name, description) in descriptions) {
            val properties = JSONObject()
            val required = JSONArray()
            fun field(key: String, type: String, mandatory: Boolean = false): JSONObject {
                val schema = JSONObject().put("type", type)
                properties.put(key, schema)
                if (mandatory) required.put(key)
                return schema
            }
            when (name) {
                "spawn_agent" -> {
                    field("agent_type", "string")
                    field("message", "string", true)
                }
                "send_input" -> {
                    field("id", "string", true)
                    field("message", "string", true)
                    field("interrupt", "boolean")
                }
                "wait_agent" -> {
                    field("ids", "array", true).put("minItems", 1)
                        .put("items", JSONObject().put("type", "string"))
                    field("timeout_ms", "integer").put("minimum", 0)
                        .put("description", "默认等待 30000 毫秒，0 立即查询。")
                }
                else -> field("id", "string", true)
            }
            val schema = JSONObject().put("type", "object").put("properties", properties)
                .put("required", required).put("additionalProperties", false)
            val function = JSONObject().put("name", name).put("description", description).put("parameters", schema)
            all.put(JSONObject().put("type", "function").put("function", function))
        }
    }

    private fun status(child: Child): Any = when (child.status) {
        "completed" -> JSONObject().put("completed", child.result)
        "failed", "errored" -> JSONObject().put("errored", child.result)
        "idle" -> JSONObject().put("completed", JSONObject.NULL)
        "running", "interrupted", "shutdown", "pending_init" -> child.status
        else -> error("无法识别子会话状态")
    }

    private fun checkActive(owner: Thread, caller: Thread) {
        if (!owner.isAlive || owner.isInterrupted || caller.isInterrupted) {
            throw InterruptedException("父会话已停止")
        }
    }

    // The caller can be a pooled tool worker rather than the turn's own thread.
    private fun onPanel(owner: Thread, allowed: () -> Boolean, action: () -> JSONObject): JSONObject {
        val caller = Thread.currentThread()
        checkActive(owner, caller)
        val task = FutureTask {
            checkActive(owner, caller)
            check(allowed()) { "父轮次已结束或无权调用子代理" }
            action()
        }
        check(main.post(task)) { "无法访问会话面板" }
        try {
            while (true) {
                checkActive(owner, caller)
                try {
                    return task.get(100, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    continue
                } catch (error: ExecutionException) {
                    throw error.cause ?: error
                }
            }
        } finally {
            task.cancel(false)
        }
    }

    /** Called after normal tool authorization. All host callbacks run on the main thread. */
    fun invoke(
        name: String,
        args: JSONObject,
        parentId: String,
        owner: Thread,
        allowed: () -> Boolean,
        lookup: (String) -> Child?,
        spawn: (String, String) -> Child,
        sendInput: (String, String, Boolean) -> String,
        stop: (String) -> Unit,
    ): String {
        fun failure(reason: String?) = JSONObject().put("error", reason ?: "子代理操作失败").toString()
        if (Looper.myLooper() == main.looper) return failure("子代理工具必须在工作线程调用")
        fun child(id: String): Child {
            val item = lookup(id)
            require(item != null && item.id == id && id != parentId && item.parentId == parentId) {
                "目标不是当前会话的直属子代理"
            }
            return item
        }
        fun nonempty(value: Any?, key: String): String {
            require(value is String && value.isNotBlank()) { "请提供非空的 $key" }
            return value
        }
        fun snapshot(id: String): Any {
            val item = child(id)
            return if ((parentId to id) in closed) "shutdown" else status(item)
        }
        try {
            require(parentId.isNotBlank() && handles(name)) { "无效的子代理调用" }
            if (name == "wait_agent") {
                val ids = args.optJSONArray("ids")
                require(ids != null && ids.length() > 0) { "ids 必须是非空数组" }
                val targets = (0 until ids.length()).map { nonempty(ids.opt(it), "id") }.distinct()
                val timeout = if (!args.has("timeout_ms")) 30_000L else {
                    val ms = args.opt("timeout_ms")
                    require(ms is Number && ms.toLong() >= 0 && ms.toDouble() == ms.toLong().toDouble()) {
                        "timeout_ms 必须是非负整数"
                    }
                    ms.toLong()
                }
                val start = SystemClock.elapsedRealtime()
                while (true) {
                    val results = onPanel(owner, allowed) {
                        val states = JSONObject()
                        for (id in targets) {
                            val state = snapshot(id)
                            if (state != "running" && state != "pending_init") states.put(id, state)
                        }
                        states
                    }
                    val left = timeout - (SystemClock.elapsedRealtime() - start)
                    if (results.length() > 0 || left <= 0) {
                        return JSONObject().put("status", results).put("timed_out", results.length() == 0).toString()
                    }
                    Thread.sleep(minOf(left, 100L))
                }
            }
            return onPanel(owner, allowed) {
                val reply = JSONObject()
                if (name == "spawn_agent") {
                    val type = if (args.has("agent_type")) nonempty(args.opt("agent_type"), "agent_type") else "default"
                    val created = spawn(type, nonempty(args.opt("message"), "message"))
                    check(created.parentId == parentId && created.id.isNotBlank() && created.id != parentId) {
                        "未创建直属子会话"
                    }
                    return@onPanel reply.put("agent_id", created.id).put("nickname", created.nickname)
                }
                val id = nonempty(args.opt("id"), "id")
                val previous = snapshot(id)
                val key = parentId to id
                when (name) {
                    "send_input" -> {
                        check(previous != "shutdown") { "请先调用 resume_agent 恢复子代理" }
                        val interrupt = if (args.has("interrupt")) args.opt("interrupt") else false
                        require(interrupt is Boolean) { "interrupt 必须是布尔值" }
                        val submission = sendInput(id, nonempty(args.opt("message"), "message"), interrupt)
                        check(submission.isNotBlank()) { "子会话没有接受输入" }
                        reply.put("submission_id", submission)
                    }
                    "close_agent" -> {
                        if (previous != "shutdown") stop(id)
                        closed.add(key)
                        reply.put("previous_status", previous)
                    }
                    "resume_agent" -> {
                        closed.remove(key)
                        reply.put("status", snapshot(id))
                    }
                    else -> error("未知的子代理工具")
                }
            }.toString()
        } catch (error: IllegalArgumentException) {
            return failure(error.message)
        } catch (error: IllegalStateException) {
            if (error is java.util.concurrent.CancellationException) throw error
            return failure(error.message)
        }
    }
}
