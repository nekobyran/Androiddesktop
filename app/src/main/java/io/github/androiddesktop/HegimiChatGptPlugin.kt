package io.github.androiddesktop

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/** ChatGPT account contribution. Only this trusted plugin receives the account holder. */
internal class HegimiChatGptPlugin(context: Context) : HegimiModelProvider {
    override val id = HegimiModelProviders.OPENAI
    override val name get() = if (account.isCodex()) "OpenAI · Codex" else "OpenAI · ChatGPT"
    private val account = HegimiSiwcAccount.get(context)

    // This display snapshot contains no credential. Account events, not every token, invalidate it.
    var state = account.stateJson()
        private set
    var activeAccountId = account.activeAccountId()
        private set
    val providerId get() = "chatgpt." + (activeAccountId ?: "guest")
    val enabled get() = account.pluginEnabled()
    val connected get() = enabled && state.optBoolean("connected")

    fun attach(listener: () -> Unit) {
        account.addListener(listener)
        if (enabled) account.refresh()
    }

    /** The host calls this only while the quota contribution is enabled. */
    fun refreshQuota(force: Boolean = true) {
        if (enabled) account.refreshQuota(force)
    }

    fun detach(listener: () -> Unit) = account.removeListener(listener)

    fun pluginChanged(enabled: Boolean) = account.pluginChanged(enabled)

    /** If this changes the routing identity, the host retires the old inventory and in-flight turn. */
    fun updateView(): String? {
        val previous = providerId
        val wasConnected = state.optBoolean("connected")
        val previousAccount = activeAccountId
        state = account.stateJson()
        activeAccountId = account.activeAccountId()
        return previous.takeIf { previous != providerId || wasConnected != connected || previousAccount != activeAccountId }
    }

    fun handle(
        message: JSONObject,
        select: (JSONObject) -> Unit,
        pickAuth: ((Uri) -> Unit) -> Unit,
        open: (Uri) -> Unit,
        notice: (String, Boolean) -> Unit,
    ) {
        if (!enabled) return notice("OpenAI 供应商未启用", true)
        val params = message.optJSONObject("params") ?: JSONObject()
        val target = params.optString("accountId").ifBlank { null }
        when (message.optString("operation")) {
            "chatgpt-connect" -> account.login(target, params.optBoolean("enablePlan", false), open)
            "chatgpt-import-file" -> runCatching { pickAuth(account::importAuthFile) }
                .onFailure { notice("无法打开授权文件选择器", true) }
            "chatgpt-cancel" -> account.cancel()
            "chatgpt-select-account" -> if (target != null) account.selectAccount(target) else notice("请选择账号", true)
            "chatgpt-disconnect" -> account.logout(target)
            "chatgpt-acknowledge-plan" -> runCatching { account.acknowledgePlan() }
                .onFailure { account.reportError("storage_error", "无法保存提示状态") }
            "chatgpt-refresh-models" -> select(JSONObject().put("operation", "refresh").put("provider", providerId))
            "chatgpt-select-model" -> select(JSONObject().put("operation", "select")
                .put("provider", providerId).put("model", params.optString("model")))
            "chatgpt-open-usage" -> runCatching { open(Uri.parse(account.config().getString("usage_url"))) }
                .onFailure { notice("无法打开 ChatGPT 用量页", true) }
            else -> notice("不支持的账号操作", true)
        }
    }

    override fun allowsTools(hasImages: Boolean) = true

    override fun cancel(thread: Thread) = account.cancelThread(thread)

    private fun instructions(request: HegimiModelRequest): String = buildString {
        val withTools = !request.imageInspection && allowsTools(request.images.isNotEmpty())
        val profile = request.profileInstructions
        val skill = request.skill
        when {
            withTools -> append(AgentEngine.SYSTEM_PROMPT).append(HegimiParallelTools.INSTRUCTIONS)
            request.images.isEmpty() -> append("只处理输入文本，不调用工具。")
            else -> append("请直接回答用户，不要声称执行了设备操作。")
        }
        if (withTools && !account.isCodex()) append("\n请使用 " + account.config().getJSONObject("responses").getJSONObject("namespace").getString("name") +
            " 命名空间中的工具操作 Android 桌面。")
        if (!profile.isNullOrBlank()) append("\n\n").append(profile)
        if (skill != null) append("\n\n默认加载的桌面技能《").append(skill.title).append("》：\n").append(skill.instructions)
    }

    override fun listModels(config: AgentEngine.Config): List<HegimiModels.Item> {
        HegimiModelProviders.requireEnabled(config)
        check(account.pluginEnabled()) { "OpenAI 供应商已停用。" }
        return HegimiModels.chatGpt(account, config.accountId)
    }

    override fun run(request: HegimiModelRequest): AgentEngine.Result {
        if (!request.config.providerEnabled) {
            return AgentEngine.Result("", emptyList(), HegimiModelProviders.DISABLED_MESSAGE)
        }
        if (!account.pluginEnabled()) {
            return AgentEngine.Result("", emptyList(), "OpenAI 供应商已停用。")
        }
        return HegimiSiwcTurn(
            account = account,
            bus = request.bus,
            extensions = request.extensionTools,
            readImage = { path -> request.engine.toolImage(path, request.extensionTools) },
            config = request.config,
            onUsage = request.onUsage,
            emit = request.emit,
        ).run(request.history, request.userMessage, instructions(request), request.images, request.imageInspection, request.maxRounds)
    }
}
