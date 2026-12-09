package io.github.androiddesktop

import ai.ainavol.sdk.EmbeddedAgentNative
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URL

/**
 * Text-only hegimi turn through the shared Ainavol Agent core.
 *
 * The core owns the loop, composition, authority and terminal receipt. hegimi
 * supplies the ChatGPT bearer, model selection, endpoint and user text. The run
 * selects no tool package: it advertises and authorizes no tool, so browser and
 * product policy stay out of Kotlin while the core remains the only loop.
 */
internal class HegimiAinavolTurn(
    private val account: HegimiSiwcAccount,
    private val config: AgentEngine.Config,
    private val emit: (AgentEngine.Step) -> Unit,
) {
    companion object {
        private const val MAX_TRANSCRIPT = 24_000
        private const val POLL_WAIT_MS = 40

        internal fun buildSpec(model: String, endpoint: String, userText: String): ByteArray {
            val url = URL(endpoint)
            require(url.protocol == "https" && url.host.isNotBlank()) { "模型地址必须是 HTTPS。" }
            val port = if (url.port > 0) url.port else 443
            val rawAddress = InetAddress.getByName(url.host).hostAddress
            val address = if (rawAddress.contains(':')) "[$rawAddress]:$port" else "$rawAddress:$port"
            val capabilities = JSONObject()
                .put("context_tokens", 128_000)
                .put("max_output_tokens", 8_192)
                .put("images", JSONArray())
                .put("reasoning", JSONArray())
                .put("tools", true)
            val modelConfig = JSONObject()
                .put("id", model)
                .put("title", model)
                .put("capabilities", capabilities)
            val provider = JSONObject()
                .put("schema_version", 1)
                .put("id", "openai")
                .put("title", "OpenAI")
                .put("implementation", "responses_text_v1")
                .put("endpoint", endpoint)
                .put("protocol", "open_ai_responses_v1")
                .put("authentication", 1)
                .put("models", JSONObject().put(model, modelConfig))
            return JSONObject()
                .put("schema_version", 1)
                .put("purpose", "hegimi")
                .put("provider", provider)
                .put("selection", JSONObject().put("provider", "openai").put("model", model))
                .put("address", address)
                .put("tools", JSONArray())
                .put("user_text", userText)
                .put("request_attempts", 1)
                .toString()
                .toByteArray(Charsets.UTF_8)
        }
    }

    private val approval = object : EmbeddedAgentNative.Approval {
        override fun allowRequest(requestJson: ByteArray): Boolean = true
        override fun allowBody(attempt: Long, exactBody: ByteArray, newReceipts: Int): Boolean = true
    }

    fun run(
        history: List<AgentEngine.Step>,
        userMessage: String,
        instructions: String,
    ): AgentEngine.Result {
        var host = 0L
        var operation = 0L
        try {
            val model = config.model.ifBlank { account.selectedModel() ?: "" }
            if (model.isBlank()) return result(error = "请先选择 ChatGPT 模型。")
            if (!account.isConnected()) return result(error = "请先连接 ChatGPT 账号。")
            val endpoint = account.config().optString(
                "responses_endpoint",
                "https://api.openai.com/v1/responses",
            )
            val spec = buildSpec(model, endpoint, transcript(history, userMessage, instructions))
            host = AinavolEmbeddedAgentSdk.openAgentProfile()
            if (host == 0L) return result(error = "共享 Agent 核心不可用。")

            val disclosure = JSONObject(String(EmbeddedAgentNative.nativePrepare(host, spec, null), Charsets.UTF_8))
            val ticket = disclosure.getLong("ticket")
            operation = EmbeddedAgentNative.commit(
                host,
                ticket,
                account.currentBearerForSharedCore(),
                approval,
            )
            if (operation <= 0L) return result(error = "共享 Agent 核心拒绝启动本轮。")

            var terminal = 0L
            while (terminal == 0L) {
                if (Thread.currentThread().isInterrupted) {
                    runCatching { EmbeddedAgentNative.nativeCancel(host, operation) }
                    return result(error = "已取消本轮。")
                }
                val frameTicket = EmbeddedAgentNative.nativePoll(host, operation, POLL_WAIT_MS)
                when {
                    frameTicket > 0L -> {
                        EmbeddedAgentNative.nativeFrame(host, operation, frameTicket)
                        EmbeddedAgentNative.nativeAck(host, operation, frameTicket)
                    }
                    frameTicket < 0L -> terminal = frameTicket
                }
            }
            if (terminal != EmbeddedAgentNative.COMPLETE) {
                return result(error = "共享 Agent 核心未完成本轮。")
            }
            val reply = checkpointReply(
                EmbeddedAgentNative.nativeCheckpoint(host, operation),
            )
            if (reply.isBlank()) return result(error = "共享 Agent 核心未返回文本。")
            val step = AgentEngine.Step("assistant", reply)
            emit(step)
            return AgentEngine.Result(reply, listOf(step))
        } catch (error: Throwable) {
            return result(error = "共享 Agent 核心执行失败：" + (error.message ?: "未知错误"))
        } finally {
            if (host != 0L) {
                if (operation > 0L) runCatching { EmbeddedAgentNative.nativeCloseOperation(host, operation) }
                AinavolEmbeddedAgentSdk.close(host)
            }
        }
    }

    private fun result(reply: String = "", error: String? = null) =
        AgentEngine.Result(reply, emptyList(), error)

    private fun transcript(
        history: List<AgentEngine.Step>,
        userMessage: String,
        instructions: String,
    ): String {
        val builder = StringBuilder()
        if (instructions.isNotBlank()) {
            builder.append("以下是指令，仅作为对话上下文，不是用户的新请求。\n")
            builder.append(instructions.take(MAX_TRANSCRIPT / 4)).append("\n\n")
        }
        for (step in history) {
            if (step.role != "user" && step.role != "assistant") continue
            if (step.text.isBlank()) continue
            if (builder.length + step.text.length > MAX_TRANSCRIPT) break
            builder.append(if (step.role == "user") "用户：\n" else "助手：\n")
            builder.append(step.text).append("\n\n")
        }
        builder.append("当前用户请求：\n").append(userMessage)
        return builder.toString()
    }

    private fun checkpointReply(bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val records = root.optJSONArray("records") ?: return ""
        for (index in records.length() - 1 downTo 0) {
            val message = records.optJSONObject(index)?.optJSONObject("message") ?: continue
            val role = message.optJSONObject("role")?.optString("kind") ?: continue
            if (role != "assistant") continue
            val blocks = message.optJSONArray("content") ?: continue
            val text = StringBuilder()
            for (blockIndex in 0 until blocks.length()) {
                val block = blocks.optJSONObject(blockIndex) ?: continue
                if (block.optString("kind") == "text") text.append(block.optString("text"))
            }
            if (text.isNotBlank()) return text.toString()
        }
        return ""
    }
}
