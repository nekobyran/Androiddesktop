package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Compaction only changes the outbound view. Saved chat messages and branches stay intact. */
internal class HegimiHistoryPlugin(context: Context) {
    companion object { const val ID = "official-compaction" }
    private val prefs = context.applicationContext.getSharedPreferences("hegimi_compaction", Context.MODE_PRIVATE)

    fun state(id: String): JSONObject = JSONObject()
        .put("mode", prefs.getString(id, "default"))
        .put("auto", prefs.getBoolean("auto", true))
        .put("keep", prefs.getInt("keep", 4))
        .put("changed", prefs.getInt("count:$id", 0))

    fun configure(id: String, message: JSONObject) {
        val edit = prefs.edit()
        if (message.has("auto")) edit.putBoolean("auto", message.optBoolean("auto"))
        if (message.has("keep")) edit.putInt("keep", message.optInt("keep", 4).coerceIn(1, 20))
        when (message.optString("mode")) {
            "compact", "full" -> edit.putString(id, message.getString("mode"))
            "default" -> edit.remove(id)
        }
        edit.remove("count:$id").apply()
    }

    internal class MeasuredHistory(
        steps: List<AgentEngine.Step>,
        val used: Long,
    ) : List<AgentEngine.Step> by steps

    fun prepare(
        id: String,
        history: List<AgentEngine.Step>,
        config: AgentEngine.Config,
        used: Long = 0,
    ): List<AgentEngine.Step> {
        val options = state(id)
        val automatic = options.getString("mode") == "default"
        val original = if (used > 0) MeasuredHistory(history, used) else history
        if (options.getString("mode") == "full" || automatic && !options.getBoolean("auto")) return original
        val total = used.takeIf { it > 0 } ?: history.sumOf {
            if (it.role == "user" || it.role == "assistant") AgentEngine.estimateStep(it, config.imageInput) else 0L
        }
        val args = JSONObject().put("keep", options.getInt("keep")).put("auto", automatic)
            .put("budget", config.historyBudget).put("used", total)
        val input = JSONObject().put("name", "compact_local").put("args", args)
            .put("rows", JSONArray(history.map { JSONObject().put("role", it.role).put("text", it.text) }))
        val edits = JSONObject(HegimiActionNative.query(input.toString())).getJSONArray("changed")
        if (!Thread.currentThread().isInterrupted) prefs.edit().putInt("count:$id", edits.length()).apply()
        if (edits.length() == 0) return original
        val result = history.toMutableList()
        for (i in 0 until edits.length()) {
            val change = edits.getJSONObject(i)
            val index = change.getInt("index")
            result[index] = history[index].copy(text = change.getString("text"))
        }
        return if (used > 0 && used <= config.historyBudget) MeasuredHistory(result, used) else result
    }

    fun remove(id: String) = prefs.edit().remove(id).remove("count:$id").apply()
}
