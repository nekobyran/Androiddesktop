package io.github.androiddesktop

import io.github.androiddesktop.NekoAgentPanel.Message

/** Keep recent receipts with their turn, without replaying arguments or forwarding to another account. */
internal object HegimiToolHistory {
    fun collect(items: List<Message>, session: HegimiConversation, config: AgentEngine.Config): List<Message> {
        val same = session.usageModel == config.model && session.usageSource == config.providerId &&
            session.usagePlugin == config.pluginId && session.usageAccountId == config.accountId
        val turn = items.indexOfLast { it.role == "user" }
        var remaining = 16000
        val history = ArrayList<Message>()
        for (index in items.indices.reversed()) {
            val item = items[index]
            if (item.role == "user" || item.role == "assistant") history.add(item)
            if (!same || turn < 0 || index <= turn || item.role != "tool_result" ||
                item.callId.isBlank() || item.toolName.isBlank() || remaining <= 0) continue
            val size = minOf(item.text.length, 4000, remaining)
            val text = if (size == item.text.length) item.text else item.text.take(size) + "\n[结果已截短]"
            history.add(item.copy(text = text))
            remaining -= size
        }
        return history.asReversed()
    }
}
