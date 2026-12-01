package io.github.androiddesktop

import android.content.Context
import java.io.File
import java.util.UUID
import org.json.JSONObject

internal data class NekoAgentProfile(
    val id: String,
    val name: String,
    val kind: String,
    val markdown: String,
)

/** Each custom profile owns a Markdown file in app-private durable storage. */
internal class NekoAgentProfiles(context: Context) {
    private val root = File(context.applicationContext.filesDir, "neko-agent-profiles")

    fun list(): List<NekoAgentProfile> = listOf(DEFAULT) + root.listFiles().orEmpty()
        .filter { it.isDirectory }
        .mapNotNull { directory ->
            val metadata = File(directory, "metadata.json")
            if (!metadata.isFile) return@mapNotNull null
            val json = JSONObject(metadata.readText(Charsets.UTF_8))
            val kind = json.getString("kind")
            NekoAgentProfile(
                id = directory.name,
                name = json.getString("name"),
                kind = kind,
                markdown = File(directory, markdownFile(kind)).readText(Charsets.UTF_8),
            )
        }
        .sortedBy { it.name.lowercase() }

    fun save(profile: NekoAgentProfile) {
        require(profile.id.matches(ID_PATTERN)) { "无效的代理 id" }
        require(profile.name.isNotBlank()) { "代理名称不能为空" }
        val filename = markdownFile(profile.kind)
        val directory = File(root, profile.id)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建代理目录" }
        File(directory, filename).writeText(profile.markdown, Charsets.UTF_8)
        File(directory, "metadata.json").writeText(
            JSONObject().put("name", profile.name).put("kind", profile.kind).toString(),
            Charsets.UTF_8,
        )
        val previousFile = if (profile.kind == "primary") "subagent.md" else "agent.md"
        File(directory, previousFile).delete()
    }

    fun delete(id: String) {
        require(id.matches(ID_PATTERN)) { "无效的代理 id" }
        val directory = File(root, id)
        if (directory.exists()) check(directory.deleteRecursively()) { "无法删除代理" }
    }

    fun newId(): String = UUID.randomUUID().toString()

    private fun markdownFile(kind: String): String = when (kind) {
        "primary" -> "agent.md"
        "subagent" -> "subagent.md"
        else -> throw IllegalArgumentException("无效的代理类型")
    }

    private companion object {
        val ID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val DEFAULT = NekoAgentProfile("default", "系统默认", "primary", "")
    }
}
