package io.github.androiddesktop

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/** Both HTTP plugins consume UTF-8 event data. The specific protocol decides when a turn is complete. */
internal fun InputStream.readHegimiEvents(receive: (String) -> Boolean) {
    bufferedReader(Charsets.UTF_8).use { reader ->
        val data = StringBuilder()
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val line = reader.readLine()
            if (line.isNullOrEmpty()) {
                if (data.isNotEmpty() && receive(data.toString())) return
                data.setLength(0)
                if (line == null) return
            } else if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substring(5).removePrefix(" "))
            }
        }
    }
}

/** Chat Completions adapter for declared providers. No account token or ChatGPT endpoint is available here. */
internal object HegimiChatTransport {
    private val requests = ConcurrentHashMap<Thread, HttpURLConnection>()

    fun cancel(thread: Thread) {
        thread.interrupt()
        val connection = requests.remove(thread) ?: return
        Thread({ connection.disconnect() }, "hegimi-provider-cancel").start()
    }

    fun paymentMessage(endpoint: URL): String = when {
        !endpoint.host.equals("opencode.ai", true) -> "供应商拒绝计费，请检查账户余额与套餐（HTTP 402）"
        endpoint.path.startsWith("/inference/go/") ->
            "OpenCode Go 拒绝请求（HTTP 402）。请检查密钥所属工作区的订阅、使用限额及模型权限。未切换到按量计费。"
        else -> "OpenCode 按量计费请求被拒绝（HTTP 402）。订阅用户请在供应商中连接 OpenCode Go 并选用该连接下的模型。按量用户请检查工作区余额与支出限制。"
    }

    fun models(endpoint: URL, key: String, anthropicVersion: String?): JSONArray {
        val thread = Thread.currentThread()
        val connection = endpoint.openConnection() as HttpURLConnection
        requests[thread] = connection
        try {
            if (thread.isInterrupted) throw InterruptedException()
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            if (key.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $key")
            if (anthropicVersion != null) connection.setRequestProperty("anthropic-version", anthropicVersion)
            val status = connection.responseCode
            if (status == 402) error(paymentMessage(endpoint))
            check(status in 200..299) { "模型列表请求失败（HTTP $status）" }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()).getJSONArray("data") }
        } finally {
            requests.remove(thread, connection)
            connection.disconnect()
        }
    }

    fun post(config: AgentEngine.Config, body: JSONObject, emit: (AgentEngine.Step) -> Unit): JSONObject =
        HegimiRetry.request(emit) { forward -> exchange(config, body, forward) }

    private fun exchange(config: AgentEngine.Config, body: JSONObject, emit: (AgentEngine.Step) -> Unit): JSONObject {
        if (config.streamReplies) {
            body.put("stream", true).put("stream_options", JSONObject().put("include_usage", true))
        }
        val endpoint = URL(HegimiModels.chatEndpoint(config.endpoint))
        val thread = Thread.currentThread()
        while (true) {
            val connection = (endpoint.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 90_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", if (body.has("stream")) "text/event-stream, application/json" else "application/json")
                if (config.pluginId == "official-opencode-go") {
                    setRequestProperty("x-opencode-session", config.conversationId)
                }
                if (config.apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            requests[thread] = connection
            try {
                if (thread.isInterrupted) throw InterruptedException()
                val payload = body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                HegimiRetry.checkStatus(connection, status)
                if (status in 200..299) {
                    val type = connection.contentType?.substringBefore(';')?.trim()
                    if (type.equals("text/event-stream", ignoreCase = true)) {
                        return readCompletion(connection.inputStream) { text -> emit(AgentEngine.Step("assistant_delta", text)) }
                    }
                    return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
                }
                if (status == 402) error(paymentMessage(endpoint))
                if (status == 400 || status == 422) {
                    val rejection = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    if (removeUnsupportedOption(body, rejection)) continue
                }
                val reason = when (status) {
                    401, 403 -> "请检查当前供应商的密钥和模型访问权限"
                    404 -> "请检查当前供应商的地址和模型 ID"
                    429 -> "当前供应商暂时限流或额度不足"
                    else -> "模型服务请求失败"
                }
                error("$reason（HTTP $status）")
            } finally {
                requests.remove(thread, connection)
                connection.disconnect()
            }
        }
    }

    // Only an explicit option rejection permits retry. Never replay partial replies or change the route.
    private fun removeUnsupportedOption(body: JSONObject, rejection: String): Boolean {
        val error = runCatching { JSONObject(rejection).optJSONObject("error") }.getOrNull()
        val detail = listOf(error?.optString("param"), error?.optString("code"),
            error?.optString("message") ?: rejection).joinToString(" ").lowercase()
        if (!Regex("unsupported|not support|not allowed|not available|unknown parameter|unrecognized|不支持").containsMatchIn(detail))
            return false
        when {
            "parallel_tool_calls" in detail && body.has("parallel_tool_calls") -> body.remove("parallel_tool_calls")
            "stream_options" in detail && body.has("stream_options") -> body.remove("stream_options")
            "stream" in detail && body.has("stream") -> {
                body.remove("stream")
                body.remove("stream_options")
            }
            "tool" in detail && body.has("tools") -> {
                val messages = body.getJSONArray("messages")
                if ((0 until messages.length()).any { messages.getJSONObject(it).has("tool_calls") }) return false
                body.remove("tools")
                body.remove("tool_choice")
                body.remove("parallel_tool_calls")
            }
            else -> return false
        }
        return true
    }

    private class FunctionCall {
        private var id = ""
        private val name = StringBuilder()
        private val arguments = StringBuilder()

        fun append(part: JSONObject) {
            val next = part.opt("id") as? String
            if (!next.isNullOrBlank()) {
                check(id.isEmpty() || id == next) { "工具调用的标识发生变化。" }
                id = next
            }
            val function = part.optJSONObject("function") ?: return
            (function.opt("name") as? String)?.let { name.append(it) }
            (function.opt("arguments") as? String)?.let { arguments.append(it) }
        }

        fun json(): JSONObject {
            check(id.isNotBlank() && name.isNotBlank()) { "模型未返回完整的工具名称或标识。" }
            val function = JSONObject().put("name", name.toString()).put("arguments", arguments.toString())
            return JSONObject().put("id", id).put("type", "function").put("function", function)
        }
    }

    private fun readCompletion(input: InputStream, delta: (String) -> Unit): JSONObject {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = sortedMapOf<Int, FunctionCall>()
        val result = JSONObject()
        var finish: String? = null
        var done = false
        input.readHegimiEvents { data ->
            if (data.trim() == "[DONE]") {
                done = true
                return@readHegimiEvents true
            }
            val chunk = JSONObject(data)
            check(!chunk.has("error") || chunk.isNull("error")) { "供应商报告流式回复中断。" }
            chunk.optJSONObject("usage")?.let { result.put("usage", it) }
            val choice = chunk.optJSONArray("choices")?.optJSONObject(0) ?: return@readHegimiEvents false
            check(finish == null && choice.optInt("index", 0) == 0) { "收到意外的模型回复片段。" }
            finish = choice.opt("finish_reason") as? String
            val part = choice.optJSONObject("delta") ?: return@readHegimiEvents false
            (part.opt("content") as? String)?.takeIf { it.isNotEmpty() }?.let {
                text.append(it)
                delta(it)
            }
            (part.opt("reasoning_content") as? String)?.let { reasoning.append(it) }
            val fragments = part.optJSONArray("tool_calls") ?: return@readHegimiEvents false
            for (i in 0 until fragments.length()) {
                val fragment = fragments.getJSONObject(i)
                calls.getOrPut(fragment.getInt("index")) { FunctionCall() }.append(fragment)
            }
            false
        }
        check(done && finish != null) { "流式回复提前结束。未保存不完整的回答，也未执行工具。" }
        val message = JSONObject().put("role", "assistant").put("content", text.toString())
        if (calls.isNotEmpty()) {
            check(finish == "tool_calls") { "模型未完成工具调用。" }
            if (reasoning.isNotEmpty()) message.put("reasoning_content", reasoning.toString())
            message.put("tool_calls", JSONArray(calls.values.map { it.json() }))
        }
        val choice = JSONObject().put("message", message).put("finish_reason", finish)
        return result.put("choices", JSONArray().put(choice))
    }
}
