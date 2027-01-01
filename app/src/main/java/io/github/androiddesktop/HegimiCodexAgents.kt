package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Tool protocol: https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/handlers/multi_agents_spec.rs */
internal class HegimiCodexAgents {
    data class Input(val text: String, val images: List<String> = emptyList(),
        val submissionId: String = UUID.randomUUID().toString())
    data class SpawnOptions(
        val agentType: String?,
        val model: String?,
        val reasoningEffort: String?,
        val forkContext: Boolean,
    )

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
    private val interrupted = mutableSetOf<Pair<String, String>>()
    private val queues = mutableMapOf<Pair<String, String>, ArrayDeque<() -> String>>()
    private val errors = mutableMapOf<Pair<String, String>, String>()
    private val descriptions = mapOf(
        "spawn_agent" to "创建当前会话的子代理并开始任务。agent_type 为子代理角色名称或 ID，省略时使用默认角色。",
        "send_input" to "向直属子代理提交任务。忙碌时排队，interrupt 为 true 时中断当前任务并立即处理。",
        "wait_agent" to "等待指定直属子代理中任意一个结束，返回真实结果。超时不停止任务。",
        "close_agent" to "停止并关闭直属子代理，保留对话记录。",
        "resume_agent" to "重新开放已关闭的直属子代理，使用 send_input 继续对话。",
    )

    fun handles(name: String) = name in descriptions

    fun dispose() {
        queues.clear()
    }

    fun definitions(all: JSONArray, spawnOptions: Boolean = false, images: Boolean = false) {
        for ((name, description) in descriptions) {
            val properties = JSONObject()
            val required = JSONArray()
            fun field(key: String, type: String, mandatory: Boolean = false): JSONObject {
                val schema = JSONObject().put("type", type)
                properties.put(key, schema)
                if (mandatory) required.put(key)
                return schema
            }
            if (name == "spawn_agent" || name == "send_input") {
                field("message", "string").put("description", "必须在 message 和 items 中任选一项。")
                val types = JSONArray().put("text").put("skill").put("mention")
                val string = JSONObject().put("type", "string")
                val fields = JSONObject().put("type", JSONObject().put("type", "string").put("enum", types))
                    .put("text", string).put("name", string).put("path", string)
                if (images) {
                    types.put("image").put("local_image")
                    fields.put("image_url", string)
                }
                field("items", "array").put("minItems", 1)
                    .put("description", "文本使用 text，技能和提及使用 name 和 path。图片仅使用当前会话的 attachment:// 引用。")
                    .put("items", JSONObject().put("type", "object").put("properties", fields)
                        .put("required", JSONArray().put("type")).put("additionalProperties", false))
            }
            when (name) {
                "spawn_agent" -> {
                    field("agent_type", "string")
                    if (spawnOptions) {
                        field("model", "string")
                        field("reasoning_effort", "string")
                        field("fork_context", "boolean")
                    }
                }
                "send_input" -> {
                    field("id", "string", true)
                    field("interrupt", "boolean")
                }
                "wait_agent" -> {
                    field("ids", "array", true).put("minItems", 1)
                        .put("items", JSONObject().put("type", "string"))
                    field("timeout_ms", "integer").put("minimum", 1)
                        .put("description", "默认等待 30000 毫秒，实际等待范围为 10000 至 3600000 毫秒。")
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
        "running", "interrupted", "shutdown", "pending_init", "not_found" -> child.status
        else -> error("无法识别子会话状态")
    }

    private fun nonempty(value: Any?, key: String): String {
        require(value is String && value.isNotBlank()) { "请提供非空的 $key" }
        return value
    }

    private fun input(args: JSONObject): Input {
        require(args.isNull("message") != args.isNull("items")) { "必须在 message 和 items 中任选一项" }
        if (!args.isNull("message")) {
            val message = nonempty(args.opt("message"), "message")
            require(!message.trimStart().startsWith("/tool ", true)) { "子代理任务必须是普通请求" }
            return Input(message)
        }
        val items = args.optJSONArray("items")
        require(items != null && items.length() > 0) { "items 必须是非空数组" }
        val text = mutableListOf<String>()
        val images = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: error("items[$i] 必须是对象")
            fun value(key: String) = nonempty(item.opt(key), "items[$i].$key")
            when (val type = value("type")) {
                "text" -> text.add(value("text"))
                "mention", "skill" -> {
                    val prefix = if (type == "skill") "$" else "@"
                    text.add("[$prefix${value("name")}](${value("path")})")
                }
                "image", "local_image" -> {
                    val ref = value(if (type == "image") "image_url" else "path")
                    require(ref.startsWith("attachment://")) { "只支持当前会话的图片附件" }
                    images.add(nonempty(ref.removePrefix("attachment://"), "attachment"))
                }
                else -> error("不支持的子代理输入类型 $type")
            }
        }
        val task = text.joinToString("\n")
        require(!task.trimStart().startsWith("/tool ", true)) { "子代理任务必须是普通请求" }
        return Input(task, images)
    }

    private fun enqueue(key: Pair<String, String>, lookup: () -> Child?, id: String, submit: () -> String): String {
        val queue = queues.getOrPut(key) { ArrayDeque() }
        queue.addLast(submit)
        if (queue.size == 1) {
            val drain = object : Runnable {
                override fun run() {
                    if (queues[key] !== queue) return
                    val child = lookup()
                    if (child == null || child.parentId != key.first || child.status == "shutdown") {
                        queues.remove(key)
                        return
                    }
                    if (child.status != "running" && child.status != "pending_init") {
                        try {
                            check(queue.removeFirst().invoke().isNotBlank()) { "子会话没有接受输入" }
                        } catch (failure: Exception) {
                            errors[key] = failure.message ?: "子代理排队任务提交失败"
                            queues.remove(key)
                            return
                        }
                    }
                    if (queue.isEmpty()) queues.remove(key) else main.postDelayed(this, 100L)
                }
            }
            main.postDelayed(drain, 100L)
        }
        return id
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
        spawnConfigured: (SpawnOptions, Input) -> Child,
        sendInput: (String, Input, Boolean) -> String,
        stop: (String) -> Unit,
        resume: ((String) -> Unit)? = null,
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
        fun flag(key: String): Boolean {
            if (args.isNull(key)) return false
            val value = args.opt(key)
            require(value is Boolean) { "$key 必须是布尔值" }
            return value
        }
        fun snapshot(item: Child): Any {
            val key = parentId to item.id
            if (key in closed) return "shutdown"
            if (key in queues) return "running"
            if (item.status == "running" || item.status == "pending_init") {
                interrupted.remove(key)
                errors.remove(key)
            }
            errors[key]?.let { return JSONObject().put("errored", it) }
            if (key in interrupted) return "interrupted"
            return status(item)
        }
        try {
            require(parentId.isNotBlank() && handles(name)) { "无效的子代理调用" }
            if (name == "wait_agent") {
                val ids = args.optJSONArray("ids")
                require(ids != null && ids.length() > 0) { "ids 必须是非空数组" }
                val targets = (0 until ids.length()).map { nonempty(ids.opt(it), "id") }.distinct()
                val timeout = if (args.isNull("timeout_ms")) 30_000L else {
                    val ms = args.opt("timeout_ms")
                    require(ms is Number && ms.toLong() > 0 && ms.toDouble() == ms.toLong().toDouble()) {
                        "timeout_ms 必须是正整数"
                    }
                    ms.toLong().coerceIn(10_000L, 3_600_000L)
                }
                val start = SystemClock.elapsedRealtime()
                while (true) {
                    val results = onPanel(owner, allowed) {
                        val states = JSONObject()
                        for (id in targets) {
                            val item = lookup(id)
                            val state = if (item != null && item.id == id && id != parentId && item.parentId == parentId)
                                snapshot(item) else "not_found"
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
                    fun option(key: String) = if (args.isNull(key)) null else nonempty(args.opt(key), key)
                    val options = SpawnOptions(option("agent_type"), option("model"), option("reasoning_effort"), flag("fork_context"))
                    val task = input(args)
                    val created = spawnConfigured(options, task)
                    check(created.parentId == parentId && created.id.isNotBlank() && created.id != parentId) {
                        "未创建直属子会话"
                    }
                    return@onPanel reply.put("agent_id", created.id).put("nickname", created.nickname)
                }
                val id = nonempty(args.opt("id"), "id")
                val previous = snapshot(child(id))
                val key = parentId to id
                when (name) {
                    "send_input" -> {
                        check(previous != "shutdown" && previous != "not_found") { "请先调用 resume_agent 恢复子代理" }
                        val interrupt = flag("interrupt")
                        val task = input(args)
                        fun submit(): String {
                            check(owner.isAlive && !owner.isInterrupted && allowed()) { "父轮次已结束或子代理权限已撤销" }
                            return sendInput(id, task, interrupt)
                        }
                        val submission = if (!interrupt && (previous == "running" || previous == "pending_init")) {
                            enqueue(key, { lookup(id) }, task.submissionId, ::submit)
                        } else submit()
                        check(submission.isNotBlank()) { "子会话没有接受输入" }
                        errors.remove(key)
                        interrupted.remove(key)
                        reply.put("submission_id", submission)
                    }
                    "close_agent" -> {
                        if (previous != "shutdown") stop(id)
                        queues.remove(key)
                        if (previous == "running" || previous == "pending_init") interrupted.add(key)
                        closed.add(key)
                        reply.put("previous_status", previous)
                    }
                    "resume_agent" -> {
                        if (previous == "shutdown" || previous == "not_found") {
                            resume?.invoke(id)
                            val restored = child(id)
                            check(restored.status != "shutdown" && restored.status != "not_found") { "子代理恢复失败" }
                            closed.remove(key)
                            reply.put("status", snapshot(restored))
                        } else reply.put("status", previous)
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
