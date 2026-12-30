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

    var defaultId: String?
        get() = prefs.getString("default_id", "androiddesktop")?.ifBlank { null }
        set(value) { prefs.edit().putString("default_id", value.orEmpty()).apply() }

    fun list(): List<NekoAgentSkill> {
        val custom = readCustom().filterNot { it.id in OFFICIAL_IDS }
        return OFFICIAL_IDS.mapNotNull(::readOfficial) + custom
    }

    fun save(skill: NekoAgentSkill) {
        require(skill.id.isNotBlank()) { "技能 id 不能为空" }
        require(skill.id !in OFFICIAL_IDS) { "官方技能不可覆盖" }
        writeCustom(readCustom().filterNot { it.id == skill.id } + skill.copy(official = false))
    }

    fun delete(id: String) {
        if (id in OFFICIAL_IDS) return
        if (defaultId == id) defaultId = null
        writeCustom(readCustom().filterNot { it.id == id })
    }

    fun newId(): String = UUID.randomUUID().toString()

    private fun readOfficial(id: String): NekoAgentSkill? {
        val text = runCatching {
            appContext.assets.open("agent-skills/$id/SKILL.md")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return null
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
        val OFFICIAL_IDS = listOf("androiddesktop", "neko-app-guide", "neko-window-control")
        val FRONTMATTER = Regex("\\A---\\r?\\n([\\s\\S]*?)\\r?\\n---\\r?\\n")
    }
}
