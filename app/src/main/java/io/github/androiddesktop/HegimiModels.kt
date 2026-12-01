package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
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

    fun fetch(config: AgentEngine.Config, account: HegimiSiwcAccount): List<Item> =
        if (config.chatgpt) siwc(account) else api(config)

    private fun api(config: AgentEngine.Config): List<Item> {
        require(config.apiKey.isNotBlank()) { "请先配置 API 密钥。" }
        val endpoint = URL(config.endpoint)
        val path = endpoint.path.trimEnd('/').removeSuffix("/chat/completions") + "/models"
        val connection = URL(endpoint.protocol, endpoint.host, endpoint.port, path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            val status = connection.responseCode
            check(status in 200..299) { "模型列表请求失败：HTTP $status" }
            val data = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getJSONArray("data")
            return (0 until data.length()).map { index ->
                val item = data.getJSONObject(index)
                val id = item.getString("id")
                Item(id, id)
            }
        } finally { connection.disconnect() }
    }

    private fun siwc(account: HegimiSiwcAccount): List<Item> {
        check(account.isConnected()) { "请先连接 ChatGPT 账号。" }
        val protocol = account.config()
        val catalog = protocol.getJSONObject("model_catalog")
        val data = account.getAuthorizedJson(protocol.getString("models_endpoint"))
            .getJSONArray(catalog.getString("items_field"))
        val models = ArrayList<Item>()
        for (index in 0 until data.length()) {
            val model = data.getJSONObject(index)
            if (model.optString(catalog.getString("visibility_field")) != catalog.getString("visible_value")) continue
            val id = model.getString(catalog.getString("id_field"))
            models.add(Item(id, model.optString(catalog.getString("label_field")).ifBlank { id },
                isDefault = models.isEmpty()))
        }
        return models
    }
}
