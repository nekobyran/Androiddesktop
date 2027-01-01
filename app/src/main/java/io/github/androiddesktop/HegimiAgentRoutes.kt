package io.github.androiddesktop

import org.json.JSONObject

/** Resolves configurations only. The model turn owns retries and cancellation. */
internal object HegimiAgentRoutes {
    const val ASSISTANT_ID = "b75de904-7d1a-419f-88a4-3738fe27bc8c"
    const val WORKER_ID = "ae264621-1b06-4695-bd0f-27e2c5cb821a"

    fun templates() = listOf(
        NekoAgentProfile(
            ASSISTANT_ID, "辅助子代理", "subagent",
            "按主代理分配的范围查阅资料、核对实现或执行验收。报告结果、证据和未确认项，不自行扩大任务范围。",
        ),
        NekoAgentProfile(
            WORKER_ID, "并发子代理", "subagent",
            "在指定的独立范围内完成实现和必要验证。保留其他人的并行修改，向主代理报告改动、结果和风险。",
        ),
    )

    fun isTemplate(id: String) = id == ASSISTANT_ID || id == WORKER_ID

    fun matches(profile: NekoAgentProfile, type: String): Boolean {
        if (profile.kind != "subagent") return false
        val key = type.trim()
        return when (key) {
            "", "default" -> false
            "explorer", "test_assistant" -> profile.id == ASSISTANT_ID
            "worker", "cluster_worker" -> profile.id == WORKER_ID
            else -> key == profile.id || key == profile.name
        }
    }

    fun candidates(
        profile: NekoAgentProfile?,
        options: HegimiCodexAgents.SpawnOptions?,
        parent: AgentEngine.Config,
        providers: HegimiProviderCatalog,
    ): List<AgentEngine.Config> {
        require(parent.providerEnabled && parent.providerId.isNotBlank()) { "父会话供应商不可用" }
        val selectedModel = options?.model?.trim()?.takeIf { it.isNotEmpty() }
        val selectedEffort = options?.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }
        val routes = profile?.routes
        val candidates = mutableListOf<AgentEngine.Config>()
        val attempted = mutableSetOf<Pair<String, String>>()
        fun add(model: String, effort: String, inherit: Boolean = false) {
            if (model.isEmpty() || !attempted.add(model to effort)) return
            // taskConfig resolves against the live catalog and checks both connection and effort.
            val config = try {
                providers.taskConfig(JSONObject().put("providerId", parent.providerId)
                    .put("model", model).put("effort", effort))
            } catch (_: IllegalArgumentException) {
                // A removed or disabled model, or an unsupported effort, cannot serve this request.
                return
            }
            if (!config.providerEnabled || config.providerId != parent.providerId ||
                config.pluginId != parent.pluginId || config.accountId != parent.accountId ||
                config.endpoint != parent.endpoint || !providers.permits(parent.providerId, model)) return
            val resolved = when {
                inherit -> parent.copy(reasoningEffort=effort)
                effort.isBlank() && config.defaultReasoningEffort in config.reasoningEfforts ->
                    config.copy(reasoningEffort=config.defaultReasoningEffort)
                else -> config
            }
            if (candidates.none { it.model == model && it.reasoningEffort == resolved.reasoningEffort }) {
                candidates.add(resolved)
            }
        }
        if (selectedModel != null) {
            val effort = selectedEffort ?: if (selectedModel == parent.model) parent.reasoningEffort else ""
            add(selectedModel, effort)
            require(candidates.isNotEmpty()) { "明确指定的模型或档位不可用" }
            return candidates
        }
        if (routes == null || routes.length() == 0) {
            if (selectedModel == null) add(parent.model, selectedEffort ?: parent.reasoningEffort, inherit = true)
        } else {
            for (i in 0 until routes.length()) {
                val route = routes.optJSONObject(i) ?: continue
                if ((route.opt("providerId") as? String)?.trim() != parent.providerId) continue
                val model = (route.opt("model") as? String)?.trim() ?: continue
                val effort = selectedEffort ?: if (route.isNull("effort")) "" else
                    (route.opt("effort") as? String)?.trim() ?: continue
                add(model, effort)
            }
        }
        require(candidates.isNotEmpty()) { "父供应商没有可用的子代理候选，请检查模型启用状态和推理档位" }
        return candidates
    }
}
