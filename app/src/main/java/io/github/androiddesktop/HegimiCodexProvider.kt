package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Separate CLI-owned ChatGPT login. No API key or SIWC account is used here. */
internal class HegimiCodexProvider(context: Context, linux: LinuxEnvironment) : HegimiModelProvider {
    companion object {
        const val ID = "official-codex-cli"
    }

    override val id = ID
    override val name = "OpenAI · Codex CLI"
    private val prefs = context.applicationContext.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
    private val account = HegimiCodexAccount.get(linux)
    val enabled get() = prefs.getBoolean(ID, true)
    val connected get() = enabled && account.isConnected()
    val state get() = account.stateJson().put("enabled", enabled)
    @Volatile internal var models: List<HegimiModels.Item> = emptyList()
    @Volatile private var searchableModels: Set<String> = emptySet()

    fun attach(listener: () -> Unit) = account.addListener(listener)
    fun detach(listener: () -> Unit) = account.removeListener(listener)
    fun login() { if (enabled) account.login() }
    fun cancelLogin() { if (enabled) account.cancel() }
    fun logout() { if (enabled) account.logout() }
    fun refresh() { if (enabled) account.refresh() }
    fun verificationUrl(): String? = if (enabled) account.verificationUrl() else null

    fun pluginChanged(enabled: Boolean) {
        if (!enabled) {
            models = emptyList()
            searchableModels = emptySet()
            account.stop()
        }
    }

    override fun allowsTools(hasImages: Boolean) = true
    override fun cancel(thread: Thread) = thread.interrupt()

    private fun available(config: AgentEngine.Config) =
        config.providerEnabled && config.providerId == ID && config.pluginId == ID && connected

    // v0.169.0 app-server v2 ModelListResponse, including cursor pagination.
    override fun listModels(config: AgentEngine.Config): List<HegimiModels.Item> {
        check(available(config)) { "请先连接 Codex CLI 账号。" }
        val rpc = account.connection()
        val result = mutableListOf<HegimiModels.Item>()
        val searchable = mutableSetOf<String>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        do {
            check(available(config) && !Thread.currentThread().isInterrupted)
            val params = JSONObject().put("modelProvider", "openai").put("includeHidden", false)
            cursor?.let { params.put("cursor", it) }
            val page = rpc.request("model/list", params)
            val data = page.getJSONArray("data")
            for (i in 0 until data.length()) {
                val entry = data.getJSONObject(i)
                if (entry.optBoolean("hidden")) continue
                val model = (entry.opt("model") as? String)?.takeIf { it.isNotBlank() } ?: continue
                val levels = entry.optJSONArray("supportedReasoningEfforts") ?: JSONArray()
                if (entry.optBoolean("supportsSearchTool")) searchable.add(model)
                val efforts = (0 until levels.length()).mapNotNull {
                    levels.optJSONObject(it)?.opt("reasoningEffort") as? String
                }.distinct()
                val modalities = entry.optJSONArray("inputModalities")
                result.add(HegimiModels.Item(
                    id = model,
                    name = (entry.opt("displayName") as? String)?.takeIf { it.isNotBlank() } ?: model,
                    imageInput = modalities != null && (0 until modalities.length()).any { modalities.optString(it) == "image" },
                    isDefault = entry.optBoolean("isDefault"),
                    reasoningEfforts = JSONArray(efforts),
                    defaultReasoningEffort = entry.opt("defaultReasoningEffort") as? String,
                ))
            }
            cursor = (page.opt("nextCursor") as? String)?.takeIf { it.isNotBlank() }
            cursor?.let { check(cursors.add(it)) { "Codex 模型分页重复。" } }
        } while (cursor != null)
        searchableModels = searchable
        return result
    }

    override fun run(request: HegimiModelRequest): AgentEngine.Result {
        if (!available(request.config)) return AgentEngine.Result("", emptyList(), "Codex CLI 未连接或已停用。")
        if (models.none { it.id == request.config.model })
            return AgentEngine.Result("", emptyList(), "请刷新并选择 Codex CLI 返回的模型。")
        val tools = request.extensionTools.takeUnless { request.imageInspection }
        val instructions = buildString {
            if (tools == null) append("请直接回答用户，不调用工具。")
            else {
                append(AgentEngine.SYSTEM_PROMPT).append(HegimiParallelTools.INSTRUCTIONS)
                append("\n设备操作仅使用 hegimi 命名空间中已授权的工具。")
                if (tools.hostedToolEnabled(HegimiCodexTurn.CODE_MODE)) append("\n可使用 Codex 代码模式组合已授权的工具。")
                if (tools.hostedToolEnabled(HegimiCodexTurn.WEB_SEARCH)) append("\n可使用 Codex 联网搜索。")
            }
            request.profileInstructions?.let { append("\n\n").append(it) }
            request.skill?.let { append("\n\n").append(it.title).append("\n").append(it.instructions) }
        }
        return HegimiCodexTurn(account, request.bus, tools,
            { path -> request.engine.toolImage(path, tools) }, request.config, request.onUsage, request.emit,
            request.config.model in searchableModels)
            .run(request.history, request.userMessage, instructions, request.images)
    }
}
