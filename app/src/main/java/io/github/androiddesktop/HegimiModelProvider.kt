package io.github.androiddesktop

/**
 * 内置模型提供者插件合同。宿主按 [id] 注册和启停，能力层只通过
 * [HegimiModelProviders] 分发，不在请求路径里按 UI 来源硬编码分支。
 */
internal interface HegimiModelProvider {
    val id: String
    val name: String

    /** 模型目录；停用时必须在任何网络或账号访问前失败。 */
    fun listModels(config: AgentEngine.Config): List<HegimiModels.Item>

    fun allowsTools(hasImages: Boolean): Boolean

    fun cancel(thread: Thread)

    /** 执行一轮请求；停用时必须在任何网络或账号访问前返回错误。 */
    fun run(request: HegimiModelRequest): AgentEngine.Result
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
    val imageInspection: Boolean,
    val onUsage: (AgentEngine.ContextUsage) -> Unit,
    val emit: (AgentEngine.Step) -> Unit,
)

internal object HegimiModelProviders {
    const val OFFICIAL_MODEL_PROVIDER = "official-model-provider"
    const val OFFICIAL_CHATGPT_ACCOUNT = "official-chatgpt-account"

    /** Only the host registers the ChatGPT account plugin. Descriptors cannot opt into its credentials. */
    fun declared(id: String, name: String, declaration: org.json.JSONObject): HegimiModelProvider {
        require(declaration.getString("protocol") == "openai-compatible") { "不支持的模型协议。" }
        return HegimiCompatibleModelProvider(id, name,
            local = declaration.optBoolean("local"),
            catalogVersion = declaration.optString("anthropicCatalogVersion").ifBlank { null })
    }

    fun requireEnabled(config: AgentEngine.Config) {
        check(config.providerEnabled) { "当前模型提供者插件已停用。" }
    }

    const val DISABLED_MESSAGE = "当前模型提供者插件已停用。"
}
