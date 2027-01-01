package io.github.androiddesktop

import io.github.androiddesktop.NekoAgentPanel.Message
import org.json.JSONObject

internal class HegimiConversation(
    val id: String,
    var title: String,
    val messages: MutableList<Message> = ArrayList(),
    var profileId: String = "default",
    val parentSessionId: String? = null,
    var projectId: String = "default",
) {
    val meter = HegimiTurnStats()
    var owner: NekoAgentPanel? = null
    var webAppSource: NekoWebAppSource? = null
    var controls: HegimiTurnControls? = null
    var contextStart = 0

    fun receive(text: String) {
        messages.add(Message("user",text))
        if (busy) controls?.offer(text)
    }

    fun fork(turns: Int?): List<Message> {
        val history = messages.drop(contextStart).filter { it.role == "user" || it.role == "assistant" }
        val start = if (turns == null) 0 else history.indices.filter { history[it].role == "user" }
            .takeLast(turns).firstOrNull() ?: 0
        return history.drop(start).map { it.copy(attachments=emptyList()) }
    }
    var agentEffort = ""
    var agentOptions: HegimiCodexAgents.SpawnOptions? = null
    var submissionId: String? = null
    var unfinished: JSONObject? = null
    @Volatile var turnToken = 0
    val pendingImages = ArrayList<NekoAgentImageViews.Attachment>()
    var pendingImageLoading = false
    var contextUsage: AgentEngine.ContextUsage? = null
    var usageModel = ""
    var usageSource = ""
    var usagePlugin = ""
    val partial = StringBuilder()
    var frameScheduled = false
    var delivered = 0
    fun clearPartial() {
        partial.setLength(0)
        delivered = 0
        frameScheduled = false
    }
    var usageAccountId: String? = null
    var busy = false
    var turnThread: Thread? = null
    var turnDriver: HegimiModelProvider? = null

    fun cancelRequest() {
        owner = null
        controls = null
        turnThread?.let { thread ->
            thread.interrupt()
            turnDriver?.cancel(thread)
        }
        turnDriver = null
        turnThread = null
        busy = false
    }
}
