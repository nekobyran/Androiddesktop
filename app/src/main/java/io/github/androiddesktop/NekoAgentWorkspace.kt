package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Per-conversation artifacts are derived only from tools actually invoked by that conversation. */
class NekoAgentWorkspace(
    context: Context,
    private val windows: () -> List<Window>,
    private val capture: (Int, (Bitmap?) -> Unit) -> Unit,
    private val focus: (Int) -> Boolean,
) {
    data class Window(val id: Int, val title: String, val subtitle: String, val browser: Boolean, val packageName: String, val focused: Boolean)
    private data class Pending(val name: String, val artifactId: String?, val packageName: String, val priorWindows: Set<Int>)
    private val prefs = context.applicationContext.getSharedPreferences("neko_agent_workspace", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val runId = UUID.randomUUID().toString()
    private val artifacts = mutableMapOf<String, LinkedHashMap<String, JSONObject>>()
    init {
        val saved = runCatching { JSONObject(prefs.getString("artifacts", "{}")!!) }.getOrDefault(JSONObject())
        saved.keys().forEach { sessionId ->
            val list = saved.optJSONArray(sessionId) ?: return@forEach
            val map = linkedMapOf<String, JSONObject>()
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                map[item.getString("id")] = item
            }
            artifacts[sessionId] = map
        }
    }
    private val pending = mutableMapOf<String, Pending>()
    private val notes = runCatching { JSONArray(prefs.getString("notes", "[]")) }.getOrDefault(JSONArray())

    fun toolStart(sessionId: String, name: String, args: JSONObject) {
        val existing = windows()
        val windowId = args.optInt("window_id", -1)
        val window = existing.firstOrNull { it.id == windowId }
        val packageName = if (name == "app_launch") args.optString("package") else ""
        val commandTools = setOf("terminal_run", "shell", "asl_run", "linux_run", "neko_linux_run", "android_shell", "adb_shell", "adb_action", "ide", "agent_install", "asl_install", "opencode_install", "asw_install", "asw_install_pcl2", "open_pcl2")
        val artifact = when {
            window != null && (name.startsWith("browser_") || name.startsWith("computer_") || name.startsWith("window_")) -> windowArtifact(sessionId, window)
            name in commandTools -> JSONObject().put("id", "command:${UUID.randomUUID()}")
                .put("kind", "command").put("title", name)
                .put("subtitle", args.optString("command").ifBlank { args.toString() })
                .put("windowId", -1).also { entries(sessionId)[it.getString("id")] = it }
            else -> null
        }
        artifact?.put("status", "running")
        pending[sessionId] = Pending(name, artifact?.optString("id"), packageName, existing.map { it.id }.toSet())
        saveArtifacts()
    }

    fun toolResult(sessionId: String, name: String, output: String) {
        val call = pending.remove(sessionId) ?: return
        if (call.name != name) return
        var artifact = call.artifactId?.let { entries(sessionId)[it] }
        if (call.packageName.isNotBlank() && !output.startsWith("启动失败") && !output.startsWith("错误")) {
            val matching = windows().filter { it.packageName == call.packageName }
            val actualWindow = matching.lastOrNull { it.id !in call.priorWindows } ?: matching.firstOrNull { it.focused }
            if (actualWindow != null) artifact = windowArtifact(sessionId, actualWindow)
        }
        artifact?.put("status", if (output.startsWith("错误") || output.startsWith("启动失败")) "failed" else "completed")
        artifact?.put("output", output.take(12000))
        saveArtifacts()
    }

    /** Ends the pending artifact when a turn is cancelled or fails; this does not stop its underlying task. */
    fun finishTurn(sessionId: String, reason: String) {
        val call = pending.remove(sessionId) ?: return
        val artifact = call.artifactId?.let { entries(sessionId)[it] } ?: return
        artifact.put("status", "failed").put("output", reason)
        saveArtifacts()
    }

    fun state(sessionId: String): JSONObject {
        val current = windows().associateBy { it.id }
        val result = JSONArray()
        var changed = false
        entries(sessionId).values.forEach { artifact ->
            val item = JSONObject(artifact.toString())
            if (item.optInt("windowId", -1) >= 0) {
                val window = if (item.optString("id").startsWith("window:$runId:")) current[item.optInt("windowId")] else null
                if (window == null) item.put("status", "closed") else {
                    if (artifact.optString("title") != window.title || artifact.optString("subtitle") != window.subtitle) {
                        artifact.put("title", window.title).put("subtitle", window.subtitle)
                        changed = true
                    }
                    item.put("title", window.title).put("subtitle", window.subtitle)
                }
            }
            result.put(item)
        }
        if (changed) saveArtifacts()
        val sessionNotes = JSONArray()
        for (i in 0 until notes.length()) {
            val note = notes.getJSONObject(i)
            if (note.optString("sessionId") == sessionId) {
                val item = JSONObject(note.toString())
                val metadata = noteMetadata(sessionId, note, current)
                if (!item.has("noteTitle")) item.put("noteTitle", metadata.first)
                if (!item.has("noteUrl")) item.put("noteUrl", metadata.second)
                sessionNotes.put(item)
            }
        }
        return JSONObject().put("artifacts", result).put("notes", sessionNotes)
    }

    fun preview(sessionId: String, artifactId: String, done: (String, String) -> Unit) {
        val artifact = entries(sessionId)[artifactId]
        val windowId = artifact?.optInt("windowId", -1) ?: -1
        if (windowId < 0 || !artifactId.startsWith("window:$runId:") || windows().none { it.id == windowId }) {
            done("", "窗口不存在或该项目没有可捕获的画面")
            return
        }
        capture(windowId) { frame ->
            if (frame == null) { done("", "当前窗口没有可用画面，请打开窗口后重试"); return@capture }
            Thread {
                val scale = minOf(1f, 960f / maxOf(frame.width, frame.height))
                val image = if (scale < 1f) Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true) else frame
                val bytes = ByteArrayOutputStream()
                val success = image.compress(Bitmap.CompressFormat.JPEG, 70, bytes)
                if (image !== frame) image.recycle()
                frame.recycle()
                val data = if (success) "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP) else ""
                main.post { done(data, if (success) "" else "画面编码失败") }
            }.start()
        }
    }

    fun open(sessionId: String, artifactId: String): Boolean {
        val id = entries(sessionId)[artifactId]?.optInt("windowId", -1) ?: -1
        return id >= 0 && artifactId.startsWith("window:$runId:") && focus(id)
    }

    fun saveNote(sessionId: String, payload: JSONObject): Boolean {
        val artifactId = payload.optString("artifactId")
        val text = payload.optString("text").trim()
        val x = payload.optDouble("x", Double.NaN)
        val y = payload.optDouble("y", Double.NaN)
        if (!entries(sessionId).containsKey(artifactId) || text.isEmpty() || x !in 0.0..1.0 || y !in 0.0..1.0) return false
        val id = payload.optString("id").ifBlank { UUID.randomUUID().toString() }
        var note: JSONObject? = null
        for (i in 0 until notes.length()) {
            val candidate = notes.getJSONObject(i)
            if (candidate.optString("id") == id && candidate.optString("sessionId") == sessionId && candidate.optString("artifactId") == artifactId) note = candidate
        }
        if (note == null) {
            val artifact = entries(sessionId).getValue(artifactId)
            val current = windows().associateBy { it.id }
            val live = if (artifactId.startsWith("window:$runId:")) current[artifact.optInt("windowId", -1)] else null
            if (live != null) {
                artifact.put("title", live.title).put("subtitle", live.subtitle)
                saveArtifacts()
            }
            val metadata = artifactMetadata(artifact, current)
            note = JSONObject().put("id", id).put("sessionId", sessionId).put("artifactId", artifactId)
                .put("createdAt", System.currentTimeMillis()).put("noteTitle", metadata.first).put("noteUrl", metadata.second)
            notes.put(note)
        }
        note.put("text", text).put("x", x).put("y", y)
        saveNotes()
        return true
    }

    fun deleteNote(sessionId: String, id: String): Boolean {
        for (i in 0 until notes.length()) {
            val note = notes.getJSONObject(i)
            if (note.optString("id") == id && note.optString("sessionId") == sessionId) {
                notes.remove(i); saveNotes(); return true
            }
        }
        return false
    }

    fun noteText(sessionId: String, id: String): String? {
        for (i in 0 until notes.length()) {
            val note = notes.getJSONObject(i)
            if (note.optString("id") == id && note.optString("sessionId") == sessionId) {
                val metadata = noteMetadata(sessionId, note, windows().associateBy { it.id })
                val position = String.format(Locale.ROOT, "%.1f%%, %.1f%%", note.optDouble("x") * 100, note.optDouble("y") * 100)
                return buildString {
                    append("批注：").append(note.optString("text"))
                    append("\n对象：").append(metadata.first)
                    if (metadata.second.isNotBlank()) append("\n网址：").append(metadata.second)
                    append("\n位置：").append(position)
                }
            }
        }
        return null
    }

    private fun entries(sessionId: String) = artifacts.getOrPut(sessionId) { linkedMapOf() }
    private fun windowArtifact(sessionId: String, window: Window): JSONObject {
        val id = "window:$runId:${window.id}"
        return entries(sessionId).getOrPut(id) {
            JSONObject().put("id", id).put("kind", if (window.browser) "browser" else "window")
                .put("windowId", window.id).put("output", "")
        }.put("title", window.title).put("subtitle", window.subtitle)
    }
    private fun artifactMetadata(artifact: JSONObject, current: Map<Int, Window>): Pair<String, String> {
        val id = artifact.optString("id")
        val window = if (id.startsWith("window:$runId:")) current[artifact.optInt("windowId", -1)] else null
        val title = window?.title ?: artifact.optString("title")
        val subtitle = window?.subtitle ?: artifact.optString("subtitle")
        val url = if (artifact.optString("kind") == "browser" &&
            (subtitle.startsWith("https://") || subtitle.startsWith("http://"))) subtitle else ""
        return title to url
    }
    private fun noteMetadata(sessionId: String, note: JSONObject, current: Map<Int, Window>): Pair<String, String> {
        val artifact = entries(sessionId)[note.optString("artifactId")]
        val fallback = if (artifact != null) artifactMetadata(artifact, current) else ("" to "")
        return (if (note.has("noteTitle")) note.optString("noteTitle") else fallback.first) to
            (if (note.has("noteUrl")) note.optString("noteUrl") else fallback.second)
    }
    private fun saveArtifacts() {
        val data = JSONObject()
        artifacts.forEach { (sessionId, items) -> data.put(sessionId, JSONArray(items.values.toList())) }
        prefs.edit().putString("artifacts", data.toString()).apply()
    }
    private fun saveNotes() { prefs.edit().putString("notes", notes.toString()).apply() }
}
