package io.github.androiddesktop

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONArray
import org.json.JSONObject

/** Host applies the per-tool policy before invoking this adapter. No new storage grants. */
internal class HegimiFileTools(
    context: Context,
    private val files: HegimiCodexFiles,
    private val workspace: NekoAgentWorkspace,
    private val publish: (JSONObject) -> Unit,
) {
    companion object {
        const val SCHEME = "hegimi-project"
        val readOnly = setOf("files_stat", "files_open")
        val names = readOnly + setOf("files_create_directory", "files_copy_file", "files_move", "files_rename")
    }

    private val preview = HegimiFilePreviewPlugin(context)
    private val main = Handler(Looper.getMainLooper())

    /** Workspace page changes run off the UI thread. A saved reference is not a storage grant. */
    fun readDocument(uri: Uri, page: Int, roots: () -> List<String>): JSONObject {
        require(uri.scheme == SCHEME) { "不是项目文件引用" }
        val root = requireNotNull(uri.getQueryParameter("root"))
        val path = requireNotNull(uri.path)
        require(root in roots()) { "该项目目录已不再授权" }
        files.checkRoot(root)
        require(root in roots()) { "该项目目录已不再授权" }
        val args = JSONObject().put("path", path)
        val result = JSONObject(HegimiFileToolsNative.invoke(root, "files_open", args.toString()))
        return render(result, page)
    }

    private fun render(result: JSONObject, page: Int): JSONObject =
        ParcelFileDescriptor.adoptFd(result.getInt("fd")).use { descriptor ->
            val file=File(result.getString("path"))
            if (io.github.androiddesktop.browser.BrowserLocalPage.matches(file.name)) {
                require(page==0) { "HTML 文档不支持分页" }
                return@use JSONObject().put("kind","html").put("title",file.name).put("pages",1)
                    .put("address",Uri.fromFile(file).toString())
            }
            val source = Uri.fromFile(File("/proc/self/fd/${descriptor.fd}"))
            preview.read(source, File(result.getString("path")).name, page)
        }

    fun definitions(all: JSONArray) {
        fun text(description: String) = JSONObject().put("type", "string").put("description", description)
        fun tool(name: String, description: String, extra: String? = null) {
            val fields = JSONObject().put("root", text("已授权的项目根目录，默认使用第一个可用目录"))
                .put("path", text("根目录内的相对或绝对路径"))
            val required = JSONArray().put("path")
            if (extra != null) {
                fields.put(extra, text(if (extra == "new_name") "不含路径的新文件名" else "同一根目录内的完整目标文件路径，父目录须已存在"))
                required.put(extra)
            }
            if (name == "files_open") fields.put("display", text("sidebar 在侧栏显示，background 仅在后台选取并登记，不显示窗口").put("enum",JSONArray(listOf("sidebar","background"))))
            if (name == "files_open") fields.put("page", JSONObject().put("type", "integer")
                .put("minimum", 0).put("description", "PDF 页码，从 0 开始"))
            val schema = JSONObject().put("type", "object").put("properties", fields)
                .put("required", required).put("additionalProperties", false)
            all.put(JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", name).put("description", description).put("parameters", schema)))
        }
        tool("files_stat", "查看项目文件或目录的名称、大小、修改时间与只读标记。")
        tool("files_open", "选择当前项目的文件。可在侧栏打开 HTML、文本、图片、PDF，也可用 display=background 无窗口选取。")
        tool("files_create_directory", "按 path 创建单层目录，不覆盖已有条目。")
        tool("files_copy_file", "复制普通文件到尚不存在的目标文件。", "destination")
        tool("files_move", "在同一项目中无覆盖移动普通文件，不支持跨文件系统。", "destination")
        tool("files_rename", "在原目录内重命名普通文件，不覆盖已有条目。", "new_name")
    }

    fun invoke(
        name: String,
        args: JSONObject,
        sessionId: String,
        owner: Thread,
        roots: (write: Boolean) -> List<String>,
        authorize: (String, JSONObject) -> Boolean,
        allowed: () -> Boolean,
    ): String {
        try {
            check(Looper.myLooper() != main.looper) { "文件工具须在工作线程执行" }
            require(name in names && sessionId.isNotBlank()) { "文件工具或会话无效" }
            val write = name !in readOnly
            val root = if (args.has("root")) args.opt("root") as? String else roots(write).firstOrNull()
            require(!root.isNullOrBlank() && root in roots(write)) { "请选择有相应权限的项目目录" }
            fun active() {
                HegimiWaitTools.checkActive(owner)
                check(allowed() && root in roots(write)) { "当前会话或目录授权已失效" }
            }
            active()
            val path = args.opt("path") as? String
            require(!path.isNullOrBlank()) { "请提供 path" }
            val action = when (name) {
                "files_stat" -> "files_list"
                "files_open" -> "read_file"
                "files_create_directory" -> "files_mkdir"
                "files_copy_file" -> "files_copy"
                else -> "apply_patch"
            }
            val details = JSONObject(args.toString()).put("root", root).put("operation", name)
            if (!authorize(action, details)) return AgentEngine.DENIED
            files.checkRoot(root)
            active()
            if (name != "files_open") return HegimiFileToolsNative.invoke(root, name, details.toString())
            val page = if (args.has("page")) {
                val value = args.opt("page")
                require(value is Number && value.toInt() >= 0 && value.toDouble() == value.toInt().toDouble()) {
                    "page 必须是从 0 开始的整数"
                }
                value.toInt()
            } else 0
            require(args.optString("display","sidebar") in setOf("background","sidebar")) { "显示方式无效" }
            val result = JSONObject(HegimiFileToolsNative.invoke(root, name, details.toString()))
            val file = File(result.getString("path"))
            val background=args.optString("display")=="background"
            val data = if(background) ParcelFileDescriptor.adoptFd(result.getInt("fd")).use {
                JSONObject().put("kind","reference").put("pages",1).put("title",file.name)
            } else render(result, page)
            val task = FutureTask {
                active()
                val kind = data.getString("kind")
                val pages = data.getInt("pages")
                val ref = Uri.Builder().scheme(SCHEME).authority("file").path(file.path)
                    .appendQueryParameter("root", root).build()
                val id = workspace.document(sessionId, ref, file.name, kind, pages)
                publish(data.put("event", "workspace-file").put("sessionId", sessionId)
                    .put("artifactId", id).put("show", !background))
                JSONObject().put("ok", true).put("artifactId", id).put("kind", kind)
                    .put("page", page).put("pages", pages).put("path", file.path).put("display",if(background)"background" else "sidebar").toString()
            }
            check(main.post(task)) { "无法访问工作区" }
            try {
                while (!task.isDone) {
                    HegimiWaitTools.checkActive(owner)
                    try {
                        task.get(100, TimeUnit.MILLISECONDS)
                    } catch (_: TimeoutException) {
                        continue
                    }
                }
                return task.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            } finally {
                task.cancel(false)
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            return JSONObject().put("ok", false).put("error", e.message ?: "文件操作失败").toString()
        }
    }
}

private object HegimiFileToolsNative {
    init { System.loadLibrary("androiddesktop_core") }
    @JvmStatic external fun invoke(root: String, op: String, args: String): String
}
