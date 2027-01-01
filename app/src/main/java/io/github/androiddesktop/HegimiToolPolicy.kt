package io.github.androiddesktop

import android.content.Context
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Device-local rules are applied after the session mode and plugin enablement. */
internal class HegimiToolPolicy(context: Context, private val changed: () -> Unit) {
    private val prefs = context.applicationContext.getSharedPreferences("hegimi_tool_policy", Context.MODE_PRIVATE)
    private data class Approval(
        val id: String, val name: String, val arguments: String, val result: CompletableFuture<Boolean>,
    )
    private val pending = ConcurrentHashMap<String, Approval>()

    fun group(name: String) = when {
        name == "window_background_browser" -> "browser"
        name in setOf("window_background_list", "app_list", "window_list", "desktop_observe", "desktop_permissions") -> "inspect"
        name.startsWith("reference_") -> "references"
        name == "update_plan" -> "plan"
        name.startsWith("browser_") || name == "web_app_action" -> "browser"
        name.startsWith("app_") || name.startsWith("window_") || name.startsWith("computer_") -> "desktop"
        name.startsWith("files_") || name in setOf("view_images", "office_info", "media_info") -> "files"
        name.startsWith("mcp_") -> "mcp"
        name.startsWith("plugin_") -> "plugins"
        name.startsWith("agent_skill_") || name.startsWith("agent_plugin_") || name.startsWith("agent_mcp_") -> "management"
        name.contains("shell") || name.startsWith("adb_") || name.startsWith("asl_") ||
            name.startsWith("linux_") || name.startsWith("agent_") || name.startsWith("opencode_") ||
            name.startsWith("asw_") || name in setOf("terminal_run", "ide", "open_pcl2") -> "terminal"
        else -> "system"
    }

    fun rule(name: String): String =
        prefs.getString("tool:$name", null) ?: prefs.getString("group:" + group(name), null) ?: "allow"

    fun save(key: String, value: String) {
        require(key.matches(Regex("(group|tool):[A-Za-z0-9_.-]{1,190}"))) { "工具标识无效" }
        require(value in setOf("allow", "ask", "deny", "inherit")) { "请选择有效的权限" }
        if (value == "inherit") prefs.edit().remove(key).apply() else prefs.edit().putString(key, value).apply()
        // Changing a policy must never grant a request already waiting for a decision.
        pending.values.forEach { it.result.complete(false) }
    }

    fun state(session: String): JSONObject {
        val result = JSONObject().put("rules", JSONObject(prefs.all))
        pending[session]?.let { approval ->
            result.put("approval", JSONObject().put("id", approval.id).put("name", approval.name)
                .put("arguments", approval.arguments))
        }
        return result
    }

    fun authorize(session: String, name: String, args: JSONObject): Boolean {
        when (rule(name)) {
            "deny" -> return false
            "allow" -> return true
        }
        val approval = Approval(UUID.randomUUID().toString(), name, args.toString(2), CompletableFuture())
        if (pending.putIfAbsent(session, approval) != null) return false
        try {
            changed()
            return approval.result.get(120, TimeUnit.SECONDS) && rule(name) == "ask"
        } catch (_: TimeoutException) {
            return false
        } finally {
            pending.remove(session, approval)
            changed()
        }
    }

    fun decide(session: String, request: JSONObject) {
        val approval = pending[session] ?: return
        if (approval.id == request.optString("requestId")) {
            approval.result.complete(request.optBoolean("allow", false))
        }
    }

    fun cancel(session: String) {
        pending[session]?.result?.complete(false)
    }
}
