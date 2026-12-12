package io.github.androiddesktop

/**
 * 内置模型提供者插件合同。宿主按 [id] 注册和启停，能力层只通过
 * [HegimiModelProviders] 分发，不在请求路径里按 UI 来源硬编码分支。
 */
internal interface HegimiModelProvider {
    val id: String
    val name: String

    /** 模型目录；停用时必须在任何网络或账号访问前失败。 */
    fun listModels(config: AgentEngine.Config, account: HegimiSiwcAccount): List<HegimiModels.Item>

    /** 执行一轮请求；停用时必须在任何网络或账号访问前返回错误。 */
    fun run(request: HegimiModelRequest, account: HegimiSiwcAccount): AgentEngine.Result
}

internal class HegimiModelRequest(
    val engine: AgentEngine,
    val bus: ShellCommandBus,
    val history: List<AgentEngine.Step>,
    val userMessage: String,
    val config: AgentEngine.Config,
    val maxRounds: Int,
    val skill: NekoAgentSkill?,
    val extensionTools: AgentEngine.ExtensionTools?,
    val profileInstructions: String?,
    val images: List<AgentEngine.ImageView>,
    val instructions: String,
    val onUsage: (AgentEngine.ContextUsage) -> Unit,
    val emit: (AgentEngine.Step) -> Unit,
)

internal object HegimiModelProviders {
    const val OFFICIAL_MODEL_PROVIDER = "official-model-provider"
    const val OFFICIAL_CHATGPT_ACCOUNT = "official-chatgpt-account"

    private val builtIns: List<HegimiModelProvider> = listOf(
        HegimiCompatibleModelProvider,
        HegimiChatGptModelProvider,
    )

    fun all(): List<HegimiModelProvider> = builtIns

    fun find(id: String): HegimiModelProvider? = builtIns.firstOrNull { it.id == id }

    /** 宿主查询当前对话来源对应的内置 Provider 插件 ID。 */
    fun id(chatgpt: Boolean): String =
        if (chatgpt) OFFICIAL_CHATGPT_ACCOUNT else OFFICIAL_MODEL_PROVIDER

    fun forConfig(config: AgentEngine.Config): HegimiModelProvider {
        val providerId = id(config.chatgpt)
        return find(providerId) ?: error("未注册模型提供者插件：$providerId")
    }

    fun requireEnabled(config: AgentEngine.Config) {
        check(config.providerEnabled) { "当前模型提供者插件已停用。" }
    }

    const val DISABLED_MESSAGE = "当前模型提供者插件已停用。"
}
