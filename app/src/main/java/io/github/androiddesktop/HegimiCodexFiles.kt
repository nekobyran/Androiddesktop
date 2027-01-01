package io.github.androiddesktop

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Called after the host checks the file plugin, session mode and per-call approval. */
internal class HegimiCodexFiles(context: Context, private val bus: ShellCommandBus) {
    private val desktop = File(context.filesDir.canonicalFile, "documents/桌面")
    private val shared = Environment.getExternalStorageDirectory().absoluteFile

    companion object {
        val names = setOf("apply_patch", "read_file", "list_dir", "grep_files")
    }

    fun definitions(): JSONArray {
        val result = JSONArray()
        fun field(description: String, type: String = "string") =
            JSONObject().put("type", type).put("description", description)
        fun tool(name: String, description: String, properties: JSONObject, vararg required: String) {
            properties.put("root", field("当前项目已选目录的完整路径，默认使用第一个目录。文件路径以此目录为基准。"))
            val schema = JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray(required.toList())).put("additionalProperties", false)
            result.put(JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", name).put("description", description).put("parameters", schema)))
        }
        fun paging() = JSONObject().put("offset", field("起始行或条目，从 1 开始", "integer"))
            .put("limit", field("返回数量，最多 500", "integer"))
        tool("read_file", "按行读取项目内的 UTF-8 文本文件。",
            paging().put("file_path", field("文件路径")), "file_path")
        tool("list_dir", "列举项目目录，不跟随符号链接。",
            paging().put("dir_path", field("目录路径，默认 .")))
        tool("grep_files", "按正则表达式检索项目文本，返回文件、行号和匹配行。",
            paging().put("pattern", field("Rust 正则表达式")).put("path", field("起始目录，默认 ."))
                .put("include", field("可选的文件名通配符，如 *.kt")), "pattern")
        tool("apply_patch", "用 Codex 补丁新增、修改、移动或删除项目文本文件。每个路径只能出现一次，不覆盖已有目标。",
            JSONObject().put("patch", field("以 *** Begin Patch 开始，*** End Patch 结束。使用 *** Add File:、*** Delete File: 或 *** Update File:，可在更新后紧接 *** Move to:。用 @@ 分块，空格、-、+ 分别表示上下文、删除、新增。")), "patch")
        return result
    }

    fun invoke(name: String, args: JSONObject, folders: List<String>): String? {
        if (name !in names) return null
        return try {
            val root = args.optString("root").ifBlank { folders.firstOrNull().orEmpty() }
            require(root.isNotBlank() && root in folders) { "请先选择当前项目的实际目录" }
            val dir = File(root)
            require(dir.isAbsolute && dir.canonicalPath == root && dir.isDirectory) { "项目目录无效或经过符号链接" }
            val inShared = dir.startsWith(shared)
            require(inShared || dir.startsWith(desktop)) { "项目不在可授权的存储范围内" }
            if (inShared) {
                val parts = dir.relativeTo(shared).mapComponents()
                require(parts.none { it == ".androiddesktop-trash" } &&
                    parts.zipWithNext().none { (a, b) -> a == "android" && b in setOf("data", "obb") }) {
                    "不能访问受限存储或回收站"
                }
            }
            // Reuse the same file-manager authorization as files_list. Never request new grants.
            val listing = bus.filesAction("list", root)
            require(listing.success && JSONObject(listing.output).optString("path") == root) { "文件管理器未授权该目录" }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            HegimiCodexFilesNative.invoke(root, name, args.toString())
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw error
        } catch (error: Exception) {
            JSONObject().put("ok", false).put("error", error.message ?: "项目文件操作失败").toString()
        }
    }

    private fun File.mapComponents() = path.lowercase().split(File.separatorChar)
}

private object HegimiCodexFilesNative {
    init { System.loadLibrary("androiddesktop_core") }
    @JvmStatic external fun invoke(root: String, name: String, args: String): String
}
