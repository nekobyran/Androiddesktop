package io.github.androiddesktop

/** OpenAI 兼容 API 的内置 Provider 插件。 */
internal object HegimiCompatibleModelProvider : HegimiModelProvider {
    override val id: String = HegimiModelProviders.OFFICIAL_MODEL_PROVIDER
    override val name: String = "兼容 API"

    override fun listModels(
        config: AgentEngine.Config,
        account: HegimiSiwcAccount,
    ): List<HegimiModels.Item> {
        HegimiModelProviders.requireEnabled(config)
        return HegimiModels.compatible(config)
    }

    override fun run(
        request: HegimiModelRequest,
        account: HegimiSiwcAccount,
    ): AgentEngine.Result {
        if (!request.config.providerEnabled) {
            return AgentEngine.Result("", emptyList(), HegimiModelProviders.DISABLED_MESSAGE)
        }
        return request.engine.runCompatibleTurn(request)
    }
}

/** ChatGPT 账号与计划额度的内置 Provider 插件。 */
internal object HegimiChatGptModelProvider : HegimiModelProvider {
    override val id: String = HegimiModelProviders.OFFICIAL_CHATGPT_ACCOUNT
    override val name: String = "ChatGPT 账号"

    override fun listModels(
        config: AgentEngine.Config,
        account: HegimiSiwcAccount,
    ): List<HegimiModels.Item> {
        HegimiModelProviders.requireEnabled(config)
        check(account.pluginEnabled()) { "ChatGPT 账号插件已停用。" }
        return HegimiModels.chatGpt(account)
    }

    override fun run(
        request: HegimiModelRequest,
        account: HegimiSiwcAccount,
    ): AgentEngine.Result {
        if (!request.config.providerEnabled) {
            return AgentEngine.Result("", emptyList(), HegimiModelProviders.DISABLED_MESSAGE)
        }
        if (!account.pluginEnabled()) {
            return AgentEngine.Result("", emptyList(), "ChatGPT 账号插件已停用。")
        }
        return HegimiSiwcTurn(
            account = account,
            bus = request.bus,
            extensions = request.extensionTools,
            readImage = request.engine::readImage,
            config = request.config,
            onUsage = request.onUsage,
            emit = request.emit,
        ).run(request.history, request.userMessage, request.instructions, request.images)
    }
}
