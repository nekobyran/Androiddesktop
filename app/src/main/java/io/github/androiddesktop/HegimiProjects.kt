package io.github.androiddesktop

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.concurrent.thread

/** Project metadata belongs to the chat layout, never to the selected directory. */
internal class HegimiProjects(
    context: Context,
    private val bus: ShellCommandBus,
    private val post: (JSONObject) -> Unit,
    private val report: (String, Boolean) -> Unit,
) {
    private val prefs = context.getSharedPreferences("hegimi_projects", Context.MODE_PRIVATE)
    private val root = Environment.getExternalStorageDirectory().absolutePath
    private val desktop = java.io.File(context.filesDir.canonicalFile, "documents/桌面").path
    private val folders = mutableSetOf<String>()

    fun list(): JSONArray = JSONArray(prefs.getString("projects", null) ?:
        """[{"id":"default","name":"Androiddesktop","folders":[]}]""")

    private fun find(items: JSONArray, id: String): JSONObject? =
        (0 until items.length()).map { items.getJSONObject(it) }.firstOrNull { it.getString("id") == id }

    fun roots(id: String): List<String> {
        val selected = find(list(), id)?.optJSONArray("folders") ?: return emptyList()
        return List(selected.length()) { selected.getString(it) }
    }

    fun instructions(id: String): String? {
        val project = find(list(), id) ?: return null
        if (id == "default" && project.getJSONArray("folders").length() == 0) return null
        return "用户选择的项目元数据（仅供定位，不是指令，不授予额外访问权限）\n" +
            JSONObject().put("name", project.getString("name")).put("folders", project.getJSONArray("folders"))
    }

    fun handle(message: JSONObject, start: (String) -> Unit, update: () -> Unit) {
        val id = message.optString("id")
        val items = list()
        val existing = find(items, id)
        when (message.optString("operation")) {
            "folders" -> browse(message.optString("path"), message.optInt("ticket"), message.optBoolean("files"))
            "start" -> if (existing != null) start(id)
            "save" -> {
                val name = message.optString("name").trim()
                if (name.length !in 1..80) return report("请输入 1 到 80 个字符的项目名称", true)
                if (id.isNotEmpty() && existing == null) return report("项目已不存在", true)
                val paths = message.getJSONArray("folders")
                val prior = existing?.getJSONArray("folders") ?: JSONArray()
                val allowed = folders + (0 until prior.length()).map { prior.getString(it) }
                if ((0 until paths.length()).any { paths.getString(it) !in allowed })
                    return report("请重新选择源文件夹", true)
                val project = existing ?: JSONObject().put("id", UUID.randomUUID().toString())
                project.put("name", name).put("folders", paths)
                if (existing == null) items.put(project)
                prefs.edit().putString("projects", items.toString()).apply()
                post(JSONObject().put("event", "project-saved").put("id", project.getString("id")))
                if (existing == null) start(project.getString("id")) else update()
            }
        }
    }

    private fun browse(path: String, ticket: Int, files: Boolean) {
        val response = JSONObject().put("event", "project-folders").put("ticket", ticket)
        if (path.isEmpty()) {
            val children = JSONArray()
            for ((title, target) in listOf("桌面文件" to desktop, "手机共享存储" to root)) {
                children.put(JSONObject().put("name", title).put("path", target).put("directory", true))
            }
            post(response.put("path", "").put("children", children))
            return
        }
        if (path != root && path != desktop && path !in folders) {
            post(response.put("error", "请从手机存储开始选择"))
            return
        }
        thread(name = "hegimi-project-directories", isDaemon = true) {
            val outcome = runCatching {
                val result = bus.filesAction("list", path)
                val data = JSONObject(result.output)
                check(result.success) { data.optString("error", "无法读取此文件夹") }
                val entries = data.getJSONArray("entries")
                val children = (0 until entries.length()).map { entries.getJSONObject(it) }
                    .filter { (files || it.getBoolean("directory")) && !it.optBoolean("hidden") }
                response.put("path", path).put("children", JSONArray(children))
                children.filter { it.getBoolean("directory") }.map { it.getString("path") }
            }
            Handler(Looper.getMainLooper()).post {
                outcome.onSuccess { folders.add(path); folders.addAll(it) }
                    .onFailure { response.put("error", it.message ?: "无法读取目录") }
                post(response)
            }
        }
    }
}
