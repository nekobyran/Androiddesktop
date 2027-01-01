package io.github.androiddesktop

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** ChatGPT-plan Responses SSE with the same namespaced tool dialect as AinaVol. */
internal class HegimiSiwcTurn(
    private val account: HegimiSiwcAccount,
    private val bus: ShellCommandBus,
    private val extensions: AgentEngine.ExtensionTools?,
    private val readImage: (String) -> AgentEngine.ImageView,
    private val config: AgentEngine.Config,
    private val onUsage: (AgentEngine.ContextUsage) -> Unit,
    private val emit: (AgentEngine.Step) -> Unit,
) {
    private val steps = ArrayList<AgentEngine.Step>()
    private val codex = account.isCodex()
    private val spec = account.config()
    private val responseSpec = spec.getJSONObject("responses")
    private val namespace = responseSpec.getJSONObject("namespace").getString("name")

    private fun record(step: AgentEngine.Step) { steps.add(step); emit(step) }
    private fun result(reply: String = "", error: String? = null) = AgentEngine.Result(reply, steps.toList(), error)

    fun run(history: List<AgentEngine.Step>, userMessage: String, instructions: String,
        images: List<AgentEngine.ImageView>, imageInspection: Boolean, maxRounds: Int = config.maxRounds): AgentEngine.Result {
        if (!account.pluginEnabled()) return result(error = "请先启用 OpenAI 供应商。")
        if (!account.isConnected()) return result(error = "请先连接 ChatGPT 并授权使用 ChatGPT 计划。")
        if (config.model.isBlank() || config.accountId != account.activeAccountId())
            return result(error = "请先从当前 ChatGPT 账号刷新并选择模型。")
        var input = JSONArray()
        val transientFrames = mutableListOf<JSONObject>()
        history.filter { it.role == "user" || it.role == "assistant" }.forEach { item ->
            input.put(message(item.role, item.text, if (config.imageInput && item.role == "user") item.images else emptyList()))
        }
        input.put(message("user", userMessage, images))
        // Both text and multimodal turns use the account's own tool dialect.
        val completedCalls = HashSet<String>()
        try {
            var round = 0
            while (maxRounds == 0 || round < maxRounds) {
                val controls = extensions?.controls()
                if (controls?.takeReset() == true) {
                    input = JSONArray().put(message("developer","已切换上下文。请等待新的用户指令，不要重放之前的操作。",emptyList()))
                }
                controls?.drain()?.forEach { input.put(message("user",it,emptyList())) }
                round++
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val tools = if (imageInspection) JSONArray() else toolDefinitions()
                val allowedTools = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }.toSet()
                val live=controls?.live?.takeUnless { imageInspection }?.read()
                val outgoing=live?.prepend(input) { message("user",it,emptyList()) } ?: input
                val request = JSONObject().put("model", config.model)
                    .put("instructions",listOfNotNull(instructions,live?.system).joinToString("\n\n"))
                    .put("input", outgoing).put("store", responseSpec.getBoolean("store"))
                    .put("stream", responseSpec.getBoolean("stream"))
                    .put("include", JSONArray().put("reasoning.encrypted_content"))
                if (config.reasoningEffort.isNotEmpty())
                    request.put("reasoning", JSONObject().put("effort", config.reasoningEffort))
                if (tools.length() > 0) request.put("parallel_tool_calls", true)
                if (codex) request.put("tools", tools)
                else if (tools.length() > 0) request.put("tools", JSONArray().put(JSONObject()
                    .put("type", "namespace").put("name", namespace)
                    .put("description", responseSpec.getJSONObject("namespace").getString("description"))
                    .put("tools", tools)))
                val response = HegimiRetry.request(emit) { forward -> execute(request, forward) }
                transientFrames.forEach { it.put("content", "已查看上一批窗口画面") }
                transientFrames.clear()
                if (imageInspection) record(AgentEngine.Step("image_views", "查看了 ${images.size} 张图片", images = images))
                account.clearResponseError()
                response.optJSONObject("usage")?.let { usage ->
                    val used = (usage.opt("total_tokens") as? Number)?.toLong()
                    if (used != null) onUsage(AgentEngine.ContextUsage(used, breakdown=HegimiTurnStats.breakdown(usage)))
                }
                val output = response.getJSONArray("output")
                val calls = ArrayList<JSONObject>()
                val texts = ArrayList<String>()
                for (i in 0 until output.length()) {
                    val item = output.getJSONObject(i)
                    when (item.optString("type")) {
                        "message" -> {
                            val content = item.optJSONArray("content") ?: JSONArray()
                            val text = (0 until content.length()).mapNotNull { index ->
                                content.optJSONObject(index)?.takeIf { it.optString("type") == "output_text" }
                                    ?.optString("text")?.takeIf { it.isNotBlank() }
                            }.joinToString("")
                            if (text.isNotBlank()) { texts.add(text); record(AgentEngine.Step("assistant", text, model = config.model)) }
                        }
                        "function_call" -> {
                            check(if (codex) item.optString("namespace").isBlank() else item.optString("namespace") == namespace) { "工具命名空间不匹配" }
                            calls.add(item)
                        }
                    }
                    input.put(item)
                }
                if (calls.isEmpty()) {
                    val text = texts.joinToString("\n")
                    return if (text.isNotBlank()) result(text) else result(error = "模型未返回文本。")
                }
                check(tools.length() > 0) { "本次请求未授权调用工具。" }
                val batch = calls.map { call ->
                    val name = call.getString("name")
                    val callId = call.getString("call_id")
                    check(callId.isNotBlank() && completedCalls.add(callId)) { "工具调用标识重复或为空" }
                    check(name in allowedTools) { "工具未声明或未启用" }
                    val arguments = call.optString("arguments", "{}")
                    val args = try { JSONObject(arguments) } catch (_: org.json.JSONException) { null }
                    HegimiParallelTools.Call(callId, name, arguments, args)
                }
                val completed = HegimiParallelTools.run(batch, bus, extensions, start = { call ->
                    record(AgentEngine.Step("tool", "调用 " + call.name, call.name,
                        call.raw.takeUnless { call.name == "view_image" }, callId = call.id))
                }, serial = { call ->
                    if (call.args == null) "错误：工具参数格式无效"
                    else invoke(call.name, call.args, call.images, call.id)
                }, finish = { call, value ->
                    record(AgentEngine.Step("tool_result", value, call.name, callId = call.id))
                    input.put(JSONObject().put("type", "function_call_output").put("namespace", namespace.takeUnless { codex })
                        .put("call_id", call.id).put("output", value))
                    val frames = HegimiWindowVision.frames(call.name, value, config, extensions)
                    if (frames.isNotEmpty()) {
                        val pictures = message("user", "目标窗口的最新画面", frames)
                        transientFrames.add(pictures)
                        input.put(pictures)
                    }
                    if (call.images.isNotEmpty()) {
                        record(AgentEngine.Step("image_views", "查看了 " + call.images.size + " 张图片", images = call.images))
                        input.put(message("user", "以下是刚才请求查看的图片。", call.images))
                    }
                })
                if (!completed) return result()
            }
            return result(error = "已达到工具调用轮数上限。")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return result(error = "已停止 ChatGPT 对话。")
        } catch (error: SiwcResponseFailure) {
            account.reportResponseError(error.code, error.message ?: "请求失败")
            return result(error = error.message ?: "ChatGPT 请求失败。")
        } catch (error: Exception) {
            return result(error = "ChatGPT 对话失败：" + (error.message ?: "未知错误"))
        }
    }

    private fun message(role: String, text: String, images: List<AgentEngine.ImageView>): JSONObject {
        val content = JSONArray()
        if (text.isNotBlank()) content.put(JSONObject().put("type", if (role == "assistant") "output_text" else "input_text").put("text", text))
        images.forEach { image ->
            content.put(JSONObject().put("type", "input_text").put("text", image.title))
            content.put(JSONObject().put("type", "input_image")
                .put("image_url", "data:image/jpeg;base64," + Base64.encodeToString(image.bytes, Base64.NO_WRAP)))
        }
        return JSONObject().put("type", "message").put("role", role).put("content", content)
    }

    private fun toolDefinitions(): JSONArray {
        val result = JSONArray()
        AgentToolBridge.tools.forEach { tool ->
            if (AgentEngine.toolEnabled(tool.name, config, extensions))
                result.put(JSONObject().put("type", "function").put("name", tool.name)
                    .put("description", tool.description).put("parameters", tool.parameters).put("strict", false))
        }
        extensions?.definitions()?.let { definitions ->
            val items = extensions.toolSearch()?.visible(definitions) ?: definitions
            for (i in 0 until items.length()) {
                val function = items.optJSONObject(i)?.optJSONObject("function") ?: continue
                result.put(JSONObject().put("type", "function").put("name", function.getString("name"))
                    .put("description", function.optString("description"))
                    .put("parameters", function.getJSONObject("parameters")).put("strict", false))
            }
        }
        return result
    }

    private fun invoke(name: String, args: JSONObject, viewed: MutableList<AgentEngine.ImageView>, callId: String): String {
        if (AgentToolBridge.findTool(name) != null && extensions?.nativeEnabled(name) == false)
            return "错误：所属官方插件已停用"
        if (AgentEngine.isImageTool(name)) {
            if (!config.imageInput) return "错误：当前模型未启用图片输入"
            if (!AgentEngine.toolEnabled(name, config, extensions)) return AgentEngine.DENIED
            val paths = AgentEngine.imagePaths(name, args) ?: return AgentEngine.imagePathError(name)
            if (!AgentEngine.validPaths(paths)) return AgentEngine.imagePathError(name)
            if (!AgentEngine.permitted(extensions, name, args)) return AgentEngine.DENIED
            val failures = ArrayList<String>()
            for (i in 0 until paths.length()) {
                try { viewed.add(readImage(paths.getString(i))) }
                catch (_: Exception) { failures.add("图片 " + (i + 1) + " 无法读取") }
            }
            return "已加载 " + viewed.size + " 张图片。" + if (failures.isEmpty()) "" else " " + failures.joinToString("；")
        }
        if (!AgentEngine.permitted(extensions, name, args)) return AgentEngine.DENIED
        return if (AgentToolBridge.findTool(name) != null) AgentToolBridge.invoke(bus, name, args) { progress ->
            record(AgentEngine.Step("tool", progress, name, callId = callId))
        } else extensions?.invoke(name, args) ?: "错误：未知工具 " + name
    }

    private fun execute(body: JSONObject, forward: (AgentEngine.Step) -> Unit): JSONObject {
        val conn = URL(if (codex) HegimiSiwcAccount.CODEX_RESPONSES else spec.getString("responses_endpoint")).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"; conn.connectTimeout = 20_000; conn.readTimeout = 120_000; conn.doOutput = true
            account.authorizeRequest(conn, config.accountId)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            account.updateUsageWindows(conn)
            HegimiRetry.checkStatus(conn, status)
            val requestId = conn.getHeaderField("x-request-id").orEmpty()
            if (status !in 200..299) {
                val raw = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(16_384) }.orEmpty()
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                val error = parsed?.optJSONObject("error")
                val code = error?.optString("code").orEmpty()
                val param = error?.optString("param").orEmpty()
                val detail = ((parsed?.opt("detail") as? String)
                    ?: (error?.opt("message") as? String)).orEmpty().take(500)
                val message = "ChatGPT 请求失败（HTTP " + status + ")" +
                    (if (code.isBlank()) "" else " · " + code) +
                    (if (param.isBlank()) "" else " · " + param) +
                    (if (detail.isBlank()) "" else " · " + detail) +
                    (if (requestId.isBlank()) "" else " · 请求 " + requestId)
                throw SiwcResponseFailure(code, message)
            }
            val finishedItems = JSONArray()
            var completed: JSONObject? = null
            conn.inputStream.readHegimiEvents { data ->
                val event = JSONObject(data)
                when (event.optString("type")) {
                    "codex.rate_limits" -> account.updateUsageEvent(conn, event)
                    "response.output_text.delta" -> {
                        val delta = event.getString("delta")
                        if (delta.isNotEmpty()) forward(AgentEngine.Step("assistant_delta", delta))
                    }
                    "response.output_item.done" -> if (codex) finishedItems.put(event.getJSONObject("item"))
                    "response.completed" -> {
                        val response = event.getJSONObject("response")
                        check(response.optString("status") == "completed") { "响应未完成" }
                        // Codex may finish the stream with usage only. Execute nothing before completion.
                        if (finishedItems.length() > 0 && (response.optJSONArray("output")?.length() ?: 0) == 0) {
                            response.put("output", finishedItems)
                        }
                        completed = response
                    }
                    "response.failed", "response.incomplete", "error" -> {
                        val response = event.optJSONObject("response")
                        val error = response?.optJSONObject("error") ?: event.optJSONObject("error")
                        val code = error?.optString("code").orEmpty()
                        val param = error?.optString("param").orEmpty()
                        val reason = response?.optJSONObject("incomplete_details")?.optString("reason").orEmpty()
                        val detail = (error?.opt("message") as? String).orEmpty().take(500)
                        throw SiwcResponseFailure(code, "ChatGPT 响应未完成" +
                            (if (detail.isBlank()) "" else " · " + detail) +
                            (if (code.isBlank()) "" else " · " + code) +
                            (if (param.isBlank()) "" else " · " + param) +
                            (if (reason.isBlank()) "" else " · " + reason) +
                            (if (requestId.isBlank()) "" else " · 请求 " + requestId))
                    }
                }
                completed != null
            }
            return completed ?: throw SiwcResponseFailure("stream_incomplete", "连接结束但未收到 response.completed。")
        } finally { account.finishRequest(conn); conn.disconnect() }
    }

    private class SiwcResponseFailure(val code: String, message: String) : Exception(message)
}
