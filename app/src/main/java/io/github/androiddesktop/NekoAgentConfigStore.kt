package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Private Android persistence. Public catalogs never contain bearer credentials. */
class NekoAgentConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("neko_agent_config", Context.MODE_PRIVATE)
    private val vault = HegimiCredentialVault("hegimi_provider_credentials_v1")

    init {
        if (!prefs.contains(PREFERENCES)) migrate(HegimiSiwcAccount.get(context))
    }

    internal fun records() = JSONObject(prefs.getString(RECORDS, "{}")!!)
    internal fun preferences() = JSONObject(prefs.getString(PREFERENCES, "{}")!!)
    internal fun hasKey(id: String) = prefs.contains("credential.$id")

    internal fun apiKey(id: String): String {
        val encrypted = prefs.getString("credential.$id", null) ?: return ""
        return vault.decode(encrypted).getString("key")
    }

    internal fun put(id: String, record: JSONObject, secret: String? = null, resetOptions: Boolean = false) {
        val edit = prefs.edit().putString(RECORDS, records().put(id, record).toString())
        if (resetOptions) edit.putString(OPTIONS, modelOptions().apply { remove(id) }.toString())
        if (secret != null) edit.putString("credential.$id", vault.encode(JSONObject().put("key", secret)))
        edit.apply()
    }

    internal fun forget(id: String, preferences: JSONObject) {
        val next = records().apply { remove(id) }
        val options = modelOptions().apply { remove(id) }
        prefs.edit().remove("credential.$id").putString(RECORDS, next.toString())
            .putString(OPTIONS, options.toString()).putString(PREFERENCES, preferences.toString()).apply()
    }

    internal fun setPreferences(value: JSONObject) {
        prefs.edit().putString(PREFERENCES, value.toString()).apply()
    }

    private fun modelOptions() = JSONObject(prefs.getString(OPTIONS, "{}")!!)

    internal fun withOptions(config: AgentEngine.Config, item: JSONObject): AgentEngine.Config {
        val value = modelOptions().optJSONObject(config.providerId)?.optJSONObject(config.model)
        val limit = value?.optInt("contextTokens") ?: 0
        val nominal = item.optInt("contextTokens", 0).coerceAtLeast(0)
        val requested = limit.takeIf { it > 0 } ?: AgentEngine.DEFAULT_CONTEXT
        val levels = item.optJSONArray("reasoningEfforts") ?: JSONArray()
        val efforts = (0 until levels.length()).mapNotNull { levels.opt(it) as? String }
        return config.copy(
            contextTokens = if (nominal > 0) minOf(requested, nominal) else requested,
            contextOverride = limit,
            contextLimit = nominal,
            reasoningEffort = value?.optString("reasoningEffort")?.takeIf { it in efforts }.orEmpty(),
            reasoningEfforts = efforts,
            defaultReasoningEffort = (item.opt("defaultReasoningEffort") as? String)?.takeIf { it in efforts }.orEmpty(),
            reserveTokens = value?.optInt("reserveTokens") ?: 0,
            maxRounds = value?.let {
                val rounds = it.optInt("maxRounds", 0)
                // 旧版自动写入 12，只有新版明确保存的 12 才是用户上限。
                if (rounds == 12 && !it.optBoolean("maxRoundsExplicit")) 0 else rounds
            } ?: 0,
            historyTurns = value?.optInt("historyTurns") ?: 0,
            streamReplies = config.chatgpt || value?.optBoolean("streamReplies", true) != false,
            imageInput = item.optBoolean("imageInput", true) && (value?.optBoolean("imageInput", true) ?: true),
        )
    }

    internal fun saveOptions(config: AgentEngine.Config, changes: JSONObject? = null) {
        val all = modelOptions()
        val provider = all.optJSONObject(config.providerId) ?: JSONObject()
        val options = provider.optJSONObject(config.model) ?: JSONObject()
        val update = changes ?: JSONObject().put("contextTokens", config.contextOverride)
            .put("reasoningEffort", config.reasoningEffort)
            .put("reserveTokens", config.reserveTokens)
            .put("maxRounds", config.maxRounds)
            .put("historyTurns", config.historyTurns)
            .put("imageInput", config.imageInput)
            .put("streamReplies", config.streamReplies)
        update.keys().forEach { key -> options.put(key, update.get(key)) }
        if (update.has("maxRounds")) options.put("maxRoundsExplicit", true)
        provider.put(config.model, options)
        prefs.edit().putString(OPTIONS, all.put(config.providerId, provider).toString()).apply()
    }

    /** Host configuration import, also used by local instrumentation. */
    fun save(config: AgentEngine.Config) {
        val id = config.providerId
        if (config.apiKey.isBlank()) {
            forget(id, JSONObject())
            return
        }
        put(id, JSONObject().put("plugin", config.pluginId).put("name", "自定义 API")
            .put("endpoint", config.endpoint)
            .put("manual", JSONArray().put(config.model)), config.apiKey)
        saveOptions(config)
        setPreferences(JSONObject().put("selected", selection(id, config.model)))
    }

    fun load(): AgentEngine.Config {
        val selected = preferences().optJSONObject("selected") ?: return AgentEngine.Config(model = "")
        val id = selected.getString("provider")
        val record = records().optJSONObject(id) ?: return AgentEngine.Config(model = "")
        val model = selected.getString("model")
        return withOptions(AgentEngine.Config(providerId = id, pluginId = record.getString("plugin"),
            endpoint = record.optString("endpoint"), model = model, apiKey = apiKey(id)), JSONObject())
    }

    private fun selection(id: String, model: String) = JSONObject().put("provider", id).put("model", model)

    private fun migrate(account: HegimiSiwcAccount) {
        val records = JSONObject()
        val next = JSONObject()
        val edit = prefs.edit()
        val secret = prefs.getString("api_key", null).orEmpty()
        val endpoint = prefs.getString("endpoint", null) ?: AgentEngine.Config().endpoint
        val apiModel = prefs.getString("model", null) ?: AgentEngine.Config().model
        val accountId = account.activeAccountId()
        if (secret.isNotBlank()) {
            val manual = JSONArray()
            if (MODEL_ID.matches(apiModel)) {
                manual.put(apiModel)
                if (!prefs.getBoolean("chatgpt", false)) next.put("selected", selection("custom", apiModel))
            }
            records.put("custom", JSONObject().put("name", "自定义 API")
                .put("plugin", HegimiModelProviders.OFFICIAL_MODEL_PROVIDER)
                .put("endpoint", endpoint).put("manual", manual))
            edit.putString("credential.custom", vault.encode(JSONObject().put("key", secret)))
        }
        if (accountId != null && prefs.getBoolean("chatgpt", false)) {
            val model = account.legacyModel() ?: prefs.getString("chatgpt_model", null).orEmpty()
            if (MODEL_ID.matches(model)) next.put("selected", selection("chatgpt.$accountId", model))
        }
        val old = JSONObject(prefs.getString("model_options", "{}")!!)
        val options = JSONObject()
        old.keys().forEach { key ->
            val provider = when (key.substringBefore('\n')) {
                "chatgpt" -> accountId?.let { "chatgpt.$it" }
                "api:$endpoint" -> "custom"
                else -> null
            } ?: return@forEach
            val entry = options.optJSONObject(provider) ?: JSONObject()
            options.put(provider, entry.put(key.substringAfter('\n'), old.get(key)))
        }
        listOf("endpoint", "api_key", "model", "chatgpt_model", "chatgpt", "model_options").forEach { edit.remove(it) }
        edit.putString(RECORDS, records.toString()).putString(PREFERENCES, next.toString())
            .putString(OPTIONS, options.toString()).apply()
    }

    internal companion object {
        private const val RECORDS = "providers"
        private const val PREFERENCES = "picker"
        private const val OPTIONS = "provider_options"
        val MODEL_ID = Regex("[A-Za-z0-9._:/-]{1,128}")
    }
}
