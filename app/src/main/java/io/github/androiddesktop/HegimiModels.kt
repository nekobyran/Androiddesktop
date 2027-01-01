package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/** Model discovery uses the same native credentials as requests; keys never enter page state. */
internal object HegimiModels {
    data class Item(
        val id: String,
        val name: String,
        val contextTokens: Int? = null,
        val imageInput: Boolean? = null,
        val isDefault: Boolean = false,
        val reasoningEfforts: JSONArray = JSONArray(),
        val defaultReasoningEffort: String? = null,
    ) {
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name)
            .put("contextTokens", contextTokens ?: JSONObject.NULL)
            .put("imageInput", imageInput ?: JSONObject.NULL)
            .put("isDefault", isDefault).put("reasoningEfforts", reasoningEfforts)
            .put("defaultReasoningEffort", defaultReasoningEffort ?: JSONObject.NULL)
    }

    val standardEfforts = listOf("none", "minimal", "low", "medium", "high", "xhigh")

    private fun levels(model: JSONObject): JSONArray {
        val values = model.optJSONArray("supported_reasoning_levels")
            ?: model.optJSONArray("supported_reasoning_efforts")
            ?: model.optJSONArray("reasoning_efforts")
            ?: model.optJSONObject("capabilities")?.optJSONObject("reasoning")?.optJSONArray("effort")
            ?: return JSONArray()
        return JSONArray((0 until values.length()).mapNotNull { index ->
            when (val value = values.opt(index)) {
                is String -> value
                is JSONObject -> value.opt("effort") as? String ?: value.opt("level") as? String
                else -> null
            }?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct())
    }

    private fun defaultLevel(model: JSONObject): String? =
        model.opt("default_reasoning_level") as? String ?: model.opt("default_reasoning_effort") as? String

    internal fun chatGpt(account: HegimiSiwcAccount, accountId: String?): List<Item> = siwc(account, accountId)

    fun chatEndpoint(value: String): String {
        val url = URL(value)
        val path = url.path.trimEnd('/')
        val suffix = when {
            path.isEmpty() -> "/v1/chat/completions"
            path.endsWith("/chat/completions") -> path
            else -> "$path/chat/completions"
        }
        return URL(url.protocol, url.host, url.port, suffix + (url.query?.let { "?$it" } ?: "")).toString()
    }

    private val nonChatTypes = setOf("embedding", "image", "transcription", "video", "decision", "speech", "realtime")

    internal fun compatible(config: AgentEngine.Config, catalogVersion: String?): List<Item> {
        val endpoint = URL(chatEndpoint(config.endpoint))
        val path = endpoint.path.trimEnd('/').removeSuffix("/chat/completions") + "/models" + (endpoint.query?.let { "?$it" } ?: "")
        val data = HegimiChatTransport.models(URL(endpoint.protocol, endpoint.host, endpoint.port, path), config.apiKey, catalogVersion)
        val openCode = endpoint.host.equals("opencode.ai", ignoreCase = true)
        return (0 until data.length()).mapNotNull { index ->
            val item = data.getJSONObject(index)
            val id = item.getString("id")
            if (item.optString("type") in nonChatTypes) return@mapNotNull null
            val formats = item.optJSONObject("api")
            if (openCode && (item.optString("type") != "chat" || id.endsWith("-free"))) return@mapNotNull null
            if (!openCode && formats != null && !formats.has("chat-completions")) return@mapNotNull null
            val architecture = item.optJSONObject("architecture")
            val inputs = architecture?.optJSONArray("input_modalities")
                ?: item.optJSONObject("modalities")?.optJSONArray("input")
            val output = architecture?.optJSONArray("output_modalities")
            if (output != null && (0 until output.length()).none { output.optString(it) == "text" })
                return@mapNotNull null
            val context = item.optInt("context_length").takeIf { it > 0 }
                ?: item.optInt("context_window").takeIf { it > 0 }
                ?: item.optInt("max_input_tokens").takeIf { it > 0 }
                ?: item.optJSONObject("limit")?.optInt("context")?.takeIf { it > 0 }
            Item(id, item.optString("name").ifBlank { item.optString("display_name").ifBlank { id } }, contextTokens = context,
                reasoningEfforts = levels(item), defaultReasoningEffort = defaultLevel(item),
                imageInput = inputs?.let { modes -> (0 until modes.length()).any { modes.optString(it) == "image" || modes.optString(it).startsWith("image/") } })
        }
    }

    private fun siwc(account: HegimiSiwcAccount, accountId: String?): List<Item> {
        check(account.isConnected()) { "请先连接 ChatGPT 账号。" }
        val protocol = account.config()
        val catalog = protocol.getJSONObject("model_catalog")
        val endpoint = if (account.isCodex()) HegimiSiwcAccount.CODEX_MODELS else protocol.getString("models_endpoint")
        val data = account.getAuthorizedJson(endpoint, accountId)
            .getJSONArray(catalog.getString("items_field"))
        val models = ArrayList<Item>()
        for (index in 0 until data.length()) {
            val model = data.getJSONObject(index)
            if (model.optString(catalog.getString("visibility_field")) != catalog.getString("visible_value")) continue
            val id = model.getString(catalog.getString("id_field"))
            models.add(Item(id, model.optString(catalog.getString("label_field")).ifBlank { id },
                contextTokens = model.optInt("context_window").takeIf { it > 0 },
                imageInput = model.optJSONArray("input_modalities")?.let { modes ->
                    (0 until modes.length()).any { modes.optString(it) == "image" }
                },
                reasoningEfforts = levels(model), defaultReasoningEffort = defaultLevel(model),
                isDefault = models.isEmpty()))
        }
        return models
    }
}
