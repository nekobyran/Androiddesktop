package io.github.androiddesktop

import android.content.Context
import org.json.JSONObject

/**
 * NEKO AGENT 的 LLM 配置持久化（endpoint / model / key）。
 *
 * 安全边界：key 仅保存在应用私有 SharedPreferences，不写日志、不上传。
 */
class NekoAgentConfigStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("neko_agent_config", Context.MODE_PRIVATE)

    fun load(): AgentEngine.Config {
        val chatgpt = prefs.getBoolean(KEY_CHATGPT, false)
        return withOptions(AgentEngine.Config(
            endpoint = prefs.getString(KEY_ENDPOINT, null) ?: AgentEngine.Config().endpoint,
            model = selectedModel(chatgpt),
            apiKey = prefs.getString(KEY_API_KEY, null).orEmpty(),
            chatgpt = chatgpt,
        ))
    }

    fun selectedModel(chatgpt: Boolean): String = if (chatgpt)
        prefs.getString(KEY_CHATGPT_MODEL, null).orEmpty()
    else prefs.getString(KEY_MODEL, null) ?: AgentEngine.Config().model

    private fun key(config: AgentEngine.Config): String =
        (if (config.chatgpt) "chatgpt" else "api:${config.endpoint}") + "\n" + config.model

    fun withOptions(config: AgentEngine.Config, defaultImage: Boolean = true): AgentEngine.Config {
        val all = JSONObject(prefs.getString(KEY_MODEL_OPTIONS, "{}") ?: "{}")
        val options = all.optJSONObject(key(config))
        return config.copy(contextTokens = options?.optInt("contextTokens", 0) ?: 0,
            imageInput = options?.optBoolean("imageInput", defaultImage) ?: defaultImage)
    }

    fun save(config: AgentEngine.Config) {
        val options = JSONObject(prefs.getString(KEY_MODEL_OPTIONS, "{}") ?: "{}")
        options.put(key(config), JSONObject().put("contextTokens", config.contextTokens).put("imageInput", config.imageInput))
        val edit = prefs.edit()
            .putString(KEY_ENDPOINT, config.endpoint)
            .putString(KEY_MODEL_OPTIONS, options.toString())
            .putString(KEY_API_KEY, config.apiKey)
            .putBoolean(KEY_CHATGPT, config.chatgpt)
        if (!config.chatgpt || config.model.isNotBlank())
            edit.putString(if (config.chatgpt) KEY_CHATGPT_MODEL else KEY_MODEL, config.model)
        edit.apply()
    }

    companion object {
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_MODEL = "model"
        private const val KEY_CHATGPT_MODEL = "chatgpt_model"
        private const val KEY_MODEL_OPTIONS = "model_options"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_CHATGPT = "chatgpt"
    }
}
