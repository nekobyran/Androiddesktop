package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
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
    internal val desktopStarted: () -> Boolean = { false },
    internal val operationRoot: () -> android.widget.FrameLayout? = { null },
    internal val operationTarget: (Int) -> BorderlessDesktopWindow? = { null },
    internal val operationPoint: (Int, Int, Int, Boolean) -> android.graphics.PointF =
        { _, x, y, _ -> android.graphics.PointF(x.toFloat(), y.toFloat()) },
) {
    data class Window(val id: Int, val title: String, val subtitle: String, val browser: Boolean, val packageName: String, val focused: Boolean,
        val minimized: Boolean = false, val maximized: Boolean = false, val visible: Boolean = false,
        val bounds: android.graphics.Rect? = null, val label: String = title,
    )

    internal fun windowSnapshot(): List<Window> = windows()

    private data class Pending(
        val name: String,
        val artifactId: String?,
        val packageName: String,
        val priorWindows: Set<Int>,
        val callId: String,
    )
    private val prefs = context.applicationContext.getSharedPreferences("neko_agent_workspace", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val runId = UUID.randomUUID().toString()
    private val artifacts = mutableMapOf<String, LinkedHashMap<String, JSONObject>>()
    private val processes = mutableMapOf<String, MutableMap<Int, String>>()
    init {
        val saved = runCatching { JSONObject(prefs.getString("artifacts", "{}")!!) }.getOrDefault(JSONObject())
        var changed = false
        saved.keys().forEach { sessionId ->
            val list = saved.optJSONArray(sessionId) ?: return@forEach
            val map = linkedMapOf<String, JSONObject>()
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                if (item.optString("kind") == "command" && item.optString("status") in setOf("running", "waiting")) {
                    val exit = item.opt("exitCode") as? Number
                    val status = when {
                        exit != null -> if (exit.toInt() == 0) "completed" else "failed"
                        registered(sessionId, item) -> {
                            processes.getOrPut(sessionId) { mutableMapOf() }[item.getInt("processId")] = item.getString("id")
                            "waiting"
                        }
                        else -> {
                            forgetProcess(sessionId, item)
                            "unknown"
                        }
                    }
                    if (status != item.optString("status")) {
                        item.put("status", status)
                        changed = true
                    }
                }
                map[item.getString("id")] = item
            }
            artifacts[sessionId] = map
        }
        if (changed) saveArtifacts()
    }
    private val pending = mutableMapOf<String, MutableList<Pending>>()

    private fun registered(sessionId: String, item: JSONObject): Boolean {
        val token = item.opt("processRegistration") as? String ?: return false
        return HegimiUnifiedExec.registration(sessionId, item.optInt("processId", -1)) == token
    }

    private fun forgetProcess(sessionId: String, item: JSONObject) {
        processes[sessionId]?.remove(item.optInt("processId", -1), item.getString("id"))
        item.remove("processRegistration")
        item.remove("processId")
    }
    private val notes = runCatching { JSONArray(prefs.getString("notes", "[]")) }.getOrDefault(JSONArray())
    private val commandTools = setOf(
        "exec_command", "write_stdin", "terminal_run", "shell", "asl_run", "linux_run", "neko_linux_run",
        "android_shell", "adb_shell", "adb_action", "ide", "agent_install", "asl_install", "opencode_install",
        "asw_install", "asw_install_pcl2", "open_pcl2",
    )

    /** Capture the process identity before a final poll retires it. View work stays on the main queue. */
    fun startRecord(sessionId:String, step:AgentEngine.Step): (() -> Unit)? {
        if(step.role != "tool" || step.toolArgs.isNullOrBlank()) return null
        val name=step.toolName ?: return null
        if(name !in commandTools && name!="app_launch" && !name.startsWith("window_") &&
            !name.startsWith("computer_") && !name.startsWith("browser_")) return null
        val args=runCatching { JSONObject(step.toolArgs) }.getOrDefault(JSONObject())
        val registration=if(name=="write_stdin") HegimiUnifiedExec.registration(sessionId,args.optInt("session_id",-1)) else null
        return { toolStart(sessionId,name,args,step.callId,registration) }
    }

    fun toolStart(sessionId: String, name: String, args: JSONObject, callId: String = "", registration:String?=null) {
        val calls = pending.getOrPut(sessionId) { mutableListOf() }
        if (callId.isNotEmpty() && calls.any { it.callId == callId && it.name == name }) return
        val windowId = args.optInt("window_id", -1)
        val existing = if(windowId>0 || name=="app_launch") windows() else emptyList()
        val window = existing.firstOrNull { it.id == windowId }
        val packageName = if (name == "app_launch") args.optString("package") else ""
        val processId = if (name == "write_stdin") args.optInt("session_id", -1) else -1
        val previous = processes[sessionId]?.get(processId)?.let { entries(sessionId)[it] }
            ?.takeIf { item ->
                val token = registration ?: HegimiUnifiedExec.registration(sessionId, processId)
                if (token != null) token == item.opt("processRegistration")
                else !item.has("processRegistration") || calls.any { it.artifactId == item.optString("id") }
            }
        val artifact = when {
            previous != null -> previous
            window != null && (name.startsWith("browser_") || name.startsWith("computer_") || name.startsWith("window_")) -> windowArtifact(sessionId, window)
            name in commandTools -> {
                val subtitle = when (name) {
                    "exec_command" -> args.optString("cmd")
                    "write_stdin" -> "session_id=$processId"
                    else -> args.optString("command").ifBlank { args.toString() }
                }
                JSONObject().put("id", "command:${UUID.randomUUID()}")
                    .put("kind", "command").put("title", name).put("subtitle", subtitle)
                    .put("windowId", -1).also { entries(sessionId)[it.getString("id")] = it }
            }
            else -> null
        }
        artifact?.put("status", "running")
        calls.add(Pending(name, artifact?.optString("id"), packageName,
            if (packageName.isEmpty()) emptySet() else existing.map { it.id }.toSet(), callId))
        if (artifact != null) saveArtifacts()
    }

    private fun resultObject(output: String): JSONObject? {
        if (!output.startsWith('{')) return null
        return try {
            JSONObject(output)
        } catch (_: org.json.JSONException) {
            // Shell output can be arbitrary text beginning with a brace.
            null
        }
    }

    private fun appendOutput(artifact: JSONObject, text: String) {
        val joined = artifact.optString("output") + text
        val start = (joined.length - 12000).coerceAtLeast(0)
        artifact.put("output", joined.substring(if (start > 0 && joined[start].isLowSurrogate()) start + 1 else start))
    }

    fun toolResult(sessionId: String, name: String, output: String, callId: String = "") {
        val calls = pending[sessionId] ?: return
        val index = calls.indexOfFirst { it.name == name && it.callId == callId }
        if (index < 0) return
        val call = calls.removeAt(index)
        if (calls.isEmpty()) pending.remove(sessionId)
        var target = call.artifactId?.let { entries(sessionId)[it] }
        val text = output.trimStart()
        val result = resultObject(text)
        val unified = name == "exec_command" || name == "write_stdin"
        val exit = (result?.opt("exit_code") as? Number ?: result?.opt("exitCode") as? Number)?.toInt()
        val error = result?.takeUnless { it.isNull("error") }?.optString("error").orEmpty()
        val failed = text.startsWith("错误") || text.startsWith("启动失败") ||
            text.startsWith("已取消") || text.startsWith("已停止") || text.startsWith("插件调用已取消") ||
            error.isNotBlank() || result?.opt("ok") == false || result?.opt("success") == false ||
            (exit != null && exit != 0) || result?.optString("status") in setOf("failed", "cancelled", "canceled", "stopped", "interrupted")
        if (call.packageName.isNotBlank() && !failed) {
            val matching = windows().filter { it.packageName == call.packageName }
            val actualWindow = matching.lastOrNull { it.id !in call.priorWindows } ?: matching.firstOrNull { it.focused }
            if (actualWindow != null) target = windowArtifact(sessionId, actualWindow)
        }
        val artifact = target ?: return
        val id = artifact.getString("id")
        // A rejected concurrent poll may arrive after the successful reader delivered the exit code.
        if (unified && artifact.has("exitCode")) return
        val continuation = if (unified && exit == null) result?.optInt("session_id", -1)?.takeIf { it > 0 } else null
        if (unified) {
            if (continuation != null) {
                val token = HegimiUnifiedExec.registration(sessionId, continuation)
                artifact.put("processId", continuation).put("processRegistration", token)
                processes.getOrPut(sessionId) { mutableMapOf() }[continuation] = id
            }
            if (exit != null) {
                forgetProcess(sessionId, artifact)
                artifact.put("exitCode", exit)
            }
            appendOutput(artifact, result?.optString("output", output) ?: output)
            if (error.isNotBlank() && result?.has("output") == true) appendOutput(artifact, "\n$error")
        } else {
            artifact.put("output", output.take(12000))
        }
        val status = when {
            unified && exit != null -> if (failed) "failed" else "completed"
            calls.any { it.artifactId == id } -> "running"
            continuation != null || unified && registered(sessionId, artifact) -> "waiting"
            unified && artifact.has("processId") -> "unknown"
            failed -> "failed"
            unified -> "unknown"
            else -> "completed"
        }
        if (status == "unknown") forgetProcess(sessionId, artifact)
        artifact.put("status", status)
        saveArtifacts()
    }

    /** A failed model turn is not evidence that a background command exited. */
    fun finishTurn(sessionId: String, reason: String) {
        val ids = pending.remove(sessionId).orEmpty().mapNotNull { it.artifactId }.toMutableSet()
        ids.addAll(processes[sessionId].orEmpty().values)
        if (ids.isEmpty()) return
        for (id in ids) {
            val artifact = entries(sessionId)[id] ?: continue
            if (artifact.optString("status") !in setOf("running", "waiting")) continue
            if (registered(sessionId, artifact)) {
                artifact.put("status", "waiting")
                continue
            }
            forgetProcess(sessionId, artifact)
            artifact.put("status", if (artifact.optString("kind") == "command") "unknown" else "failed")
            appendOutput(artifact, if (artifact.optString("output").isEmpty()) reason else "\n$reason")
        }
        saveArtifacts()
    }

    fun state(sessionId: String): JSONObject {
        val current = windows().associateBy { it.id }
        val result = JSONArray()
        var changed = false
        entries(sessionId).values.forEach { artifact ->
            if (artifact.optString("status") == "waiting" && artifact.has("processRegistration") &&
                !registered(sessionId, artifact)) {
                forgetProcess(sessionId, artifact)
                artifact.put("status", "unknown")
                changed = true
            }
            val item = JSONObject(artifact.toString()).apply {
                remove("uri")
                remove("processRegistration")
            }
            val notice = when (item.optString("status")) {
                "waiting" -> "等待读取结果（session_id=${item.getInt("processId")}）"
                "unknown" -> "命令状态未知，未取得退出码"
                else -> null
            }
            if (notice != null) {
                item.put("subtitle", "$notice · ${item.optString("subtitle")}")
                val output = item.optString("output")
                item.put("output", if (output.isBlank()) notice else "$output\n$notice")
            }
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

    /** Opaque references keep document URIs in the host and scoped to the choosing session. */
    internal fun document(sessionId: String, uri: Uri, title: String, type: String, pages: Int): String {
        val items = entries(sessionId)
        val existing = items.values.firstOrNull { it.optString("uri") == uri.toString() }
        val id = existing?.getString("id") ?: "file:" + UUID.randomUUID()
        items[id] = JSONObject().put("id", id).put("kind", "file").put("title", title)
            .put("uri", uri.toString()).put("format", type).put("pages", pages)
            .put("subtitle", if (type == "pdf") "PDF · $pages 页" else if (type == "text") "文本" else if (type=="html") "网页" else if(type=="reference") "项目文件" else "图片")
        saveArtifacts()
        return id
    }

    internal fun document(sessionId: String, id: String): Pair<Uri, String>? {
        val file = entries(sessionId)[id]?.takeIf { it.optString("kind") == "file" } ?: return null
        return Uri.parse(file.getString("uri")) to file.getString("title")
    }

    internal fun hasSnapshot(sessionId: String, id: String) = entries(sessionId)[id]?.optBoolean("snapshot") == true

    internal fun page(sessionId: String, id: String, title: String, url: String) {
        entries(sessionId)[id] = JSONObject().put("id", id).put("kind", "browser").put("snapshot", true)
            .put("title", title.ifBlank { "网页" }).put("subtitle", url).put("windowId", -1)
        saveArtifacts()
    }

    internal fun removeSession(sessionId: String) {
        artifacts.remove(sessionId)
        pending.remove(sessionId)
        processes.remove(sessionId)
        for (i in notes.length() - 1 downTo 0) {
            if (notes.getJSONObject(i).optString("sessionId") == sessionId) notes.remove(i)
        }
        saveArtifacts()
        saveNotes()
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
            encode(frame, done)
        }
    }

    internal fun encode(frame: Bitmap, done: (String, String) -> Unit) {
        Thread({
            val data = try {
                val bytes = ByteArrayOutputStream()
                if (frame.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                    "data:image/png;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                else ""
            } finally { frame.recycle() }
            main.post { done(data, if (data.isNotEmpty()) "" else "画面编码失败") }
        }, "hegimi-preview").start()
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
            if (payload.optString("id").isNotBlank()) return false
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
            val page = payload.optInt("page", 0)
            if (page !in 0 until artifact.optInt("pages", 1)) return false
            note.put("page", page)
            if (artifact.optString("format") == "text") {
                note.put("quote", payload.optString("quote").take(4000))
                note.put("line", payload.optInt("line").coerceAtLeast(1))
            }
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
                    append("批注 · ").append(note.optString("text"))
                    append("\n对象 · ").append(metadata.first)
                    if (metadata.second.isNotBlank()) append("\n网页 · ").append(metadata.second)
                    if (note.has("line")) append("\n第 ").append(note.getInt("line")).append(" 行")
                    else {
                        if (entries(sessionId)[note.optString("artifactId")]?.optString("format") == "pdf")
                            append("\n第 ").append(note.optInt("page") + 1).append(" 页")
                        append("\n位置 · ").append(position)
                    }
                    if (note.optString("quote").isNotBlank()) append("\n摘录\n").append(note.getString("quote"))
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
