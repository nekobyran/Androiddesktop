package io.github.androiddesktop

/** OpenAI 兼容 API 的内置 Provider 插件。 */
internal class HegimiCompatibleModelProvider(
    override val id: String,
    override val name: String,
    private val local: Boolean,
    private val catalogVersion: String?,
) : HegimiModelProvider {

    override fun allowsTools(hasImages: Boolean) = true

    override fun cancel(thread: Thread) = HegimiChatTransport.cancel(thread)

    override fun listModels(config: AgentEngine.Config): List<HegimiModels.Item> {
        HegimiModelProviders.requireEnabled(config)
        require(local || config.apiKey.isNotBlank()) { "请先配置 API 密钥。" }
        return HegimiModels.compatible(config, catalogVersion)
    }

    override fun run(request: HegimiModelRequest): AgentEngine.Result {
        if (!request.config.providerEnabled) {
            return AgentEngine.Result("", emptyList(), HegimiModelProviders.DISABLED_MESSAGE)
        }
        if (!local && request.config.apiKey.isBlank()) {
            return AgentEngine.Result("", emptyList(), "请先为该供应商配置 API 密钥。")
        }
        return HegimiCompatibleTurn.run(request)
    }
}
