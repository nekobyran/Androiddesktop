package io.github.androiddesktop

import android.content.Context
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class NekoAgentSkill(
    val id: String,
    val title: String,
    val description: String,
    val instructions: String,
    val official: Boolean = false,
)

/** 官方技能随包存放在 assets/agent-skills，自定义技能存应用私有 SharedPreferences。 */
internal class NekoAgentSkillLibrary(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val official by lazy {
        appContext.assets.list("agent-skills").orEmpty().sorted()
            .filter { "SKILL.md" in appContext.assets.list("agent-skills/$it").orEmpty() }
            .mapNotNull(::readOfficial)
            .associateBy { it.id }
    }

    fun builtIn(): NekoAgentSkill = official.getValue("androiddesktop")

    fun enabled(id: String) = prefs.getBoolean("enabled.$id", true)

    fun setEnabled(id: String, value: Boolean) {
        if (list().any { it.id == id }) prefs.edit().putBoolean("enabled.$id", value).apply()
    }

    fun catalog(): JSONArray = JSONArray().apply {
        list().filter { enabled(it.id) }.forEach { skill ->
            put(JSONObject().put("id", skill.id).put("title", skill.title)
                .put("description", skill.description.ifBlank { skill.title }))
        }
    }

    fun list(): List<NekoAgentSkill> =
        official.values + readCustom().filterNot { it.id in official }

    fun save(skill: NekoAgentSkill) {
        require(skill.id.isNotBlank()) { "技能 id 不能为空" }
        require(skill.id !in official) { "官方技能不可覆盖" }
        writeCustom(readCustom().filterNot { it.id == skill.id } + skill.copy(official = false))
    }

    fun delete(id: String) {
        if (id in official) return
        writeCustom(readCustom().filterNot { it.id == id })
        prefs.edit().remove("enabled.$id").apply()
    }

    fun newId(): String = UUID.randomUUID().toString()

    private fun readOfficial(id: String): NekoAgentSkill? {
        val text = appContext.assets.open("agent-skills/$id/SKILL.md")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val block = FRONTMATTER.find(text) ?: return null
        val fields = block.groupValues[1].lines().mapNotNull { line ->
            val split = line.indexOf(':')
            if (split <= 0) null else line.take(split).trim() to line.drop(split + 1).trim().trim('"')
        }.toMap()
        return NekoAgentSkill(
            id = id,
            title = fields["title"] ?: fields["name"] ?: id,
            description = fields["description"].orEmpty(),
            instructions = text.substring(block.range.last + 1).trim(),
            official = true,
        )
    }

    private fun readCustom(): List<NekoAgentSkill> {
        val raw = prefs.getString(KEY_CUSTOM, null) ?: return emptyList()
        val array = JSONArray(raw)
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            NekoAgentSkill(
                id = item.getString("id"),
                title = item.getString("title"),
                description = item.optString("description"),
                instructions = item.getString("instructions"),
            )
        }
    }

    private fun writeCustom(skills: List<NekoAgentSkill>) {
        val array = JSONArray()
        skills.forEach { skill ->
            array.put(
                JSONObject()
                    .put("id", skill.id)
                    .put("title", skill.title)
                    .put("description", skill.description)
                    .put("instructions", skill.instructions)
            )
        }
        prefs.edit().putString(KEY_CUSTOM, array.toString()).apply()
    }

    private companion object {
        const val PREFS = "neko_agent_skills"
        const val KEY_CUSTOM = "custom"
        val FRONTMATTER = Regex("\\A---\\r?\\n([\\s\\S]*?)\\r?\\n---\\r?\\n")
    }
}
