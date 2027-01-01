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
        fun positive(description: String) = field(description, "integer").put("minimum", 1)
        fun paging(limit: Int) = JSONObject().put("offset", positive("起始行或条目，从 1 开始"))
            .put("limit", positive("返回数量，默认 $limit，输出最多 64 KiB"))
        val indentation = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject()
                .put("anchor_line", positive("定位行，默认使用 offset"))
                .put("max_levels", field("向外扩展的缩进层数，每层 4 列，默认 0 不限", "integer").put("minimum", 0))
                .put("include_siblings", field("包含同级代码，默认关闭", "boolean"))
                .put("include_header", field("包含上方注释，默认开启", "boolean"))
                .put("max_lines", positive("缩进模式行数上限，默认使用 limit")))
        tool("read_file", "按行或缩进块读取项目内的 UTF-8 文本，每行最多显示 500 字节。",
            paging(2000).put("file_path", field("项目内的相对或绝对文件路径"))
                .put("mode", field("默认 slice 按行读取，indentation 按缩进读取")
                    .put("enum", JSONArray(listOf("slice", "indentation"))))
                .put("indentation", indentation), "file_path")
        tool("list_dir", "按相对路径排序后分页列举项目目录，不跟随符号链接。",
            paging(25).put("dir_path", field("目录路径，默认 .")).put("depth", positive("默认 2，1 仅列直接子项")))
        tool("grep_files", "按最近修改时间检索匹配文件，每个文件返回首个匹配行，最多 2000 个文件。",
            paging(100).put("pattern", field("Rust 正则表达式")).put("path", field("文件或目录，默认 ."))
                .put("include", field("文件名或路径通配符，例如 *.kt 或 src/**/*.rs")), "pattern")
        tool("apply_patch", "用 Codex 补丁新增、修改、移动或删除项目文本文件。每个路径只能出现一次，不覆盖已有目标。",
            JSONObject().put("patch", field("以 *** Begin Patch 开始，*** End Patch 结束。使用 *** Add File:、*** Delete File: 或 *** Update File:，更新后可紧接 *** Move to:。路径须在授权根内，可用绝对路径或相对路径。用 @@ 或 @@ 定位行分块，空格、-、+ 分别表示上下文、删除、新增。*** End of File 要求匹配文件尾。")), "patch")
        return result
    }

    fun checkRoot(root: String) {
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
    }

    /** Host-only review. The caller supplies current read or write grants after confirmation. */
    fun review(sessionId: String, editId: String, roots: List<String>, undo: Boolean): JSONObject {
        return try {
            require(sessionId.isNotBlank() && editId.isNotBlank()) { "缺少会话或编辑编号" }
            check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "须在工作线程查看或撤销编辑" }
            val args = JSONObject().put("session", sessionId).put("edit_id", editId).put("undo", undo).toString()
            val root = HegimiCodexFilesNative.invoke("", "__edit_root", args)
            val path = File(root)
            if (root in roots) {
                checkRoot(root)
            } else {
                val guest = HegimiIdeTools.BASE + "/" + path.name
                require(guest in roots && HegimiIdeTools.validProject(HegimiIdeTools.workspace(bus), path)) {
                    "项目目录授权已失效"
                }
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            JSONObject(HegimiCodexFilesNative.invoke(root, "__edit_review", args))
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw error
        } catch (error: Exception) {
            JSONObject().put("ok", false).put("diff", "").put("error", error.message ?: "编辑记录不可用")
        }
    }

    fun invoke(name: String, args: JSONObject, folders: List<String>, sessionId: String = ""): String? {
        if (name !in names) return null
        return try {
            val root = args.optString("root").ifBlank { folders.firstOrNull().orEmpty() }
            require(root.isNotBlank() && root in folders) { "请先选择当前项目的实际目录" }
            checkRoot(root)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (name == "apply_patch") HegimiCodexFilesNative.edit(root, name, args, sessionId)
            else HegimiCodexFilesNative.invoke(root, name, args.toString())
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw error
        } catch (error: Exception) {
            JSONObject().put("ok", false).put("error", error.message ?: "项目文件操作失败").toString()
        }
    }

    private fun File.mapComponents() = path.lowercase().split(File.separatorChar)
}

internal object HegimiCodexFilesNative {
    fun edit(root: String, name: String, args: JSONObject, sessionId: String): String {
        val request = JSONObject(args.toString()).put("_session", sessionId)
            .put("_batch", java.util.UUID.randomUUID().toString())
        return invoke(root, name, request.toString())
    }

    init { System.loadLibrary("androiddesktop_core") }
    @JvmStatic external fun invoke(root: String, name: String, args: String): String
}
