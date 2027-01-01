package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject

internal object HegimiSessionStorage {
    fun attachmentsJson(items: List<NekoAgentImageViews.Attachment>): JSONArray = JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title)) }
    }

    fun readAttachments(array: JSONArray?): List<NekoAgentImageViews.Attachment> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isBlank()) null else NekoAgentImageViews.Attachment(id, item.optString("title"))
        }
    }

    fun encode(sessions:List<HegimiConversation>): JSONArray {
        val array = JSONArray()
        sessions.forEach { session ->
            val messages = JSONArray()
            session.messages.forEach { message ->
                messages.put(
                    JSONObject()
                        .put("role", message.role)
                        .put("text", message.text)
                        .put("attribution", message.attribution)
                        .put("createdAt", message.createdAt)
                        .put("toolName", message.toolName)
                        .put("toolArgs", message.toolArgs)
                        .put("callId", message.callId)
                        .put("attachments", attachmentsJson(message.attachments)),
                )
            }
            array.put(
                JSONObject()
                    .put("id", session.id)
                    .put("title", session.title)
                    .put("profileId", session.profileId)
                    .put("parentSessionId", session.parentSessionId ?: "")
                    .put("projectId", session.projectId)
                    .put("turnStats", session.meter.state())
                    .put("webAppSource", session.webAppSource?.let { source ->
                        JSONObject().put("windowId", source.windowId).put("instanceId", source.instanceId)
                            .put("title", source.title).put("url", source.url)
                    } ?: JSONObject.NULL)
                    .put("pendingImages", attachmentsJson(session.pendingImages))
                    .put("unfinished", session.unfinished)
                    .put("contextStart", session.contextStart)
                    .put("taskName",session.agentOptions?.taskName)
                    .put("agentModel",session.agentOptions?.model)
                    .put("agentEffort",session.agentOptions?.reasoningEffort)
                    .put("agentType",session.agentOptions?.agentType)
                    .put("lastAgentEffort",session.agentEffort)
                    .put("contextUsage", session.contextUsage?.let { usage ->
                        JSONObject().put("used", usage.used).put("limit", usage.limit ?: JSONObject.NULL)
                            .put("model", session.usageModel).put("source", session.usageSource).put("kind", usage.source)
                            .put("accountId", session.usageAccountId ?: JSONObject.NULL)
                    } ?: JSONObject.NULL)
                    .put("messages", messages),
            )
        }
        return array
    }
}
