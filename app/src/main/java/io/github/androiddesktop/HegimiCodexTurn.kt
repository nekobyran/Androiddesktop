package io.github.androiddesktop

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

/** A real app-server turn; client-executed hegimi tools return through item/tool/call. */
internal class HegimiCodexTurn(
    private val account: HegimiCodexAccount,
    private val bus: ShellCommandBus,
    private val extensions: AgentEngine.ExtensionTools?,
    private val readImage: (String) -> AgentEngine.ImageView,
    private val config: AgentEngine.Config,
    private val onUsage: (AgentEngine.ContextUsage) -> Unit,
    private val emit: (AgentEngine.Step) -> Unit,
) : HegimiCodexAccount.TurnHandler {
    companion object {
        private val toolWorkers = Executors.newCachedThreadPool { task ->
            Thread(task, "hegimi-codex-tool").apply { isDaemon = true }
        }
    }

    private val steps = ArrayList<AgentEngine.Step>()
    private val completed = CompletableFuture<JSONObject>()
    @Volatile private var turnId: String? = null

    fun run(
        history: List<AgentEngine.Step>,
        userMessage: String,
        instructions: String,
        images: List<AgentEngine.ImageView> = emptyList(),
    ): AgentEngine.Result {
        var threadId: String? = null
        var rpc: HegimiCodexAccount.Rpc? = null
        var startingTurn: CompletableFuture<JSONObject>? = null
        try {
            rpc = account.connection()
            val identity = rpc.request("account/read", JSONObject().put("refreshToken", false))
                .optJSONObject("account")
            if (identity?.optString("type") != "chatgpt")
                return result(error = "请先连接 hegimi 的 ChatGPT 账号。")

            val params = JSONObject().put("ephemeral", true).put("approvalPolicy", "never")
                .put("sandbox", "read-only").put("developerInstructions", instructions)
            if (config.model.isNotBlank()) params.put("model", config.model)
            if (config.contextTokens > 0) params.put("config", JSONObject().put("model_context_window", config.contextTokens))
            val tools = definitions()
            if (tools.length() > 0) params.put("dynamicTools", tools)
            threadId = rpc.request("thread/start", params).getJSONObject("thread").getString("id")
            account.registerTurn(threadId, this)

            val transcript = JSONArray()
            val priorImages = ArrayList<AgentEngine.ImageView>()
            history.filter { it.role == "user" || it.role == "assistant" }.forEach { step ->
                val entry = JSONObject().put("role", step.role).put("text", step.text)
                if (config.imageInput && step.role == "user" && step.images.isNotEmpty()) {
                    val indexes = JSONArray()
                    step.images.forEach { image -> priorImages.add(image); indexes.put(priorImages.size) }
                    entry.put("imageIndexes", indexes)
                }
                transcript.put(entry)
            }
            val prompt = if (transcript.length() == 0) userMessage else
                "以下是此前的对话记录，图片序号对应后续历史图片：\n$transcript\n\n当前用户请求：\n$userMessage"
            val input = JSONArray()
            if (prompt.isNotEmpty()) input.put(JSONObject().put("type", "text").put("text", prompt))
            priorImages.forEachIndexed { index, image ->
                input.put(JSONObject().put("type", "text").put("text", "历史图片 ${index + 1}：${image.title}"))
                input.put(JSONObject().put("type", "image")
                    .put("url", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}"))
            }
            images.forEach { image ->
                input.put(JSONObject().put("type", "image")
                    .put("url", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}"))
            }
            val currentRpc = rpc
            val currentThread = threadId
            startingTurn = CompletableFuture.supplyAsync({
                currentRpc.request("turn/start", JSONObject().put("threadId", currentThread).put("input", input))
            }, toolWorkers)
            turnId = startingTurn.get().getJSONObject("turn").getString("id")
            val finalTurn = completed.get()
            if (finalTurn.optString("status") != "completed")
                return result(error = "GPT 对话未完成，请检查网络和账号额度后重试。")
            val reply = result()
            return if (reply.reply.isBlank()) result(error = "GPT 未返回回复，请重试。") else reply
        } catch (_: InterruptedException) {
            val id = turnId
            val currentThread = threadId
            val currentRpc = rpc
            if (currentThread != null && currentRpc != null) {
                if (id != null) interrupt(currentRpc, currentThread, id)
                else startingTurn?.thenAccept { reply ->
                    val startedId = reply.getJSONObject("turn").getString("id")
                    interrupt(currentRpc, currentThread, startedId)
                }
            }
            Thread.currentThread().interrupt()
            return result(error = "已停止 GPT 对话。")
        } catch (_: Exception) {
            return result(error = "GPT 对话请求失败，请检查账号、网络及 Codex 运行环境。")
        } finally {
            threadId?.let { account.unregisterTurn(it) }
        }
    }

    private fun interrupt(rpc: HegimiCodexAccount.Rpc, threadId: String, turnId: String) {
        toolWorkers.execute {
            runCatching { rpc.request("turn/interrupt", JSONObject().put("threadId", threadId).put("turnId", turnId)) }
        }
    }

    private fun definitions(): JSONArray {
        val functions = JSONArray()
        AgentToolBridge.tools.forEach { tool ->
            if ((config.imageInput || tool.name != "view_images") && extensions?.nativeEnabled(tool.name) != false)
                functions.put(function(tool.name, tool.description, tool.parameters))
        }
        extensions?.definitions()?.let { definitions ->
            for (i in 0 until definitions.length()) {
                val definition = definitions.optJSONObject(i)?.optJSONObject("function") ?: continue
                functions.put(function(definition.getString("name"), definition.optString("description"),
                    definition.getJSONObject("parameters")))
            }
        }
        if (functions.length() == 0) return JSONArray()
        return JSONArray().put(JSONObject().put("type", "namespace").put("name", "hegimi")
            .put("description", "hegimi 的 Android 桌面、终端和扩展工具").put("tools", functions))
    }

    private fun function(name: String, description: String, schema: JSONObject): JSONObject =
        JSONObject().put("type", "function").put("name", name)
            .put("description", description).put("inputSchema", schema)

    override fun event(method: String, params: JSONObject) {
        when (method) {
            "turn/started" -> turnId = params.optJSONObject("turn")?.optString("id")
            "thread/tokenUsage/updated" -> {
                val usage = params.optJSONObject("tokenUsage") ?: return
                val last = usage.optJSONObject("last") ?: return
                val used = last.opt("totalTokens") as? Number ?: return
                val limit = (usage.opt("modelContextWindow") as? Number)?.toLong()
                    ?: config.contextTokens.toLong().takeIf { it > 0 }
                val input = last.opt("inputTokens") as? Number
                val output = last.opt("outputTokens") as? Number
                val source = if (used.toLong() > 0 && input?.toLong() == 0L && output?.toLong() == 0L)
                    "estimated" else "upstream"
                onUsage(AgentEngine.ContextUsage(used.toLong(), limit, source))
            }
            "item/completed" -> {
                val item = params.optJSONObject("item") ?: return
                if (item.optString("type") == "agentMessage") {
                    val text = item.optString("text")
                    if (text.isNotBlank()) record(AgentEngine.Step("assistant", text))
                }
            }
            "turn/completed" -> params.optJSONObject("turn")?.let { completed.complete(it) }
        }
    }

    override fun request(rpc: HegimiCodexAccount.Rpc, id: Any, method: String, params: JSONObject) {
        if (method != "item/tool/call" || params.optString("namespace") != "hegimi") {
            rpc.fail(id)
            return
        }
        toolWorkers.execute {
            val name = params.optString("tool")
            val args = params.optJSONObject("arguments")
            if (args == null) {
                rpc.reply(id, output("工具参数格式无效。", false))
                return@execute
            }
            record(AgentEngine.Step("tool", "调用 $name", name, args.toString()))
            try {
                if (name == "view_images" && !config.imageInput) {
                    record(AgentEngine.Step("tool_result", "错误：当前模型未启用图片输入。", name))
                    rpc.reply(id, output("当前模型未启用图片输入。", false))
                } else if (name == "view_images" && extensions?.nativeEnabled(name) != false) {
                    val paths = args.optJSONArray("paths")
                    if (paths == null || paths.length() !in 1..4) {
                        record(AgentEngine.Step("tool_result", "错误：paths 必须包含 1 至 4 个图片路径", name))
                        rpc.reply(id, output("paths 必须包含 1 至 4 个图片路径。", false))
                        return@execute
                    }
                    val images = ArrayList<AgentEngine.ImageView>()
                    val failures = ArrayList<String>()
                    for (i in 0 until paths.length()) {
                        runCatching { readImage(paths.getString(i)) }
                            .onSuccess { images.add(it) }
                            .onFailure { failures.add("图片 ${i + 1} 无法读取") }
                    }
                    val message = "已加载 ${images.size} 张图片。" +
                        if (failures.isEmpty()) "" else " " + failures.joinToString("；")
                    record(AgentEngine.Step("tool_result", message, name))
                    if (images.isNotEmpty()) record(AgentEngine.Step("image_views",
                        "查看了 ${images.size} 张图片", images = images))
                    val content = JSONArray().put(JSONObject().put("type", "inputText").put("text", message))
                    images.forEach { image ->
                        content.put(JSONObject().put("type", "inputImage")
                            .put("imageUrl", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}"))
                    }
                    rpc.reply(id, JSONObject().put("contentItems", content).put("success", images.isNotEmpty()))
                } else {
                    val knownNative = AgentToolBridge.findTool(name) != null
                    val value = if (knownNative && extensions?.nativeEnabled(name) == false) {
                        "错误：所属官方插件已停用"
                    } else if (knownNative) {
                        AgentToolBridge.invoke(bus, name, args) { progress ->
                            record(AgentEngine.Step("tool", progress, name))
                        }
                    } else extensions?.invoke(name, args) ?: "错误：未知工具 $name"
                    record(AgentEngine.Step("tool_result", value, name))
                    val success = !value.startsWith("错误") && (name != "web_app_action" ||
                        runCatching { JSONObject(value).optBoolean("ok", false) }.getOrDefault(false))
                    rpc.reply(id, output(value, success))
                }
            } catch (_: Exception) {
                record(AgentEngine.Step("tool_result", "工具调用失败。", name))
                runCatching { rpc.reply(id, output("工具调用失败。", false)) }
            }
        }
    }

    override fun stopped() { completed.completeExceptionally(IllegalStateException("Codex stopped")) }

    private fun output(text: String, success: Boolean): JSONObject = JSONObject()
        .put("contentItems", JSONArray().put(JSONObject().put("type", "inputText").put("text", text)))
        .put("success", success)

    private fun record(step: AgentEngine.Step) {
        synchronized(steps) { steps.add(step) }
        emit(step)
    }

    private fun result(error: String? = null): AgentEngine.Result {
        val snapshot = synchronized(steps) { steps.toList() }
        return AgentEngine.Result(snapshot.lastOrNull { it.role == "assistant" }?.text.orEmpty(), snapshot, error)
    }
}
