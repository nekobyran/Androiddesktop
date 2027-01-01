package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Panel-scoped adapter. The host opens the validated project and optional source on the main thread. */
internal class HegimiIdeTools(
    private val bus: ShellCommandBus,
    private val open: (OpenRequest) -> Unit,
) {
    companion object {
        const val ID = "official-ide-tools"
        const val BASE = "/asw/ide-workspace"
        fun workspace(bus: ShellCommandBus): File {
            val shared = bus.linuxEnvironment().aswDir()
            return File(checkNotNull(shared.parentFile).canonicalFile, "asw/ide-workspace")
        }

        fun validProject(base: File, project: File): Boolean =
            project.parentFile == base && !project.name.startsWith(".") && project.name.isNotBlank() &&
                project.isDirectory && project.canonicalFile == project
        val names = setOf("ide_open_project", "ide_open_file", "ide_read_file", "ide_write_file",
            "ide_build", "ide_build_result")
        private val targets = listOf("java", "kotlin", "android", "flutter-web", "flutter-apk")
    }

    class OpenRequest(
        val project: File,
        val file: File?,
        private val allowed: () -> Boolean,
    ) {
        internal val result = CompletableFuture<ShellCommandResult>()
        fun active() = !result.isDone && allowed()
        fun finish(success: Boolean, message: String) {
            result.complete(ShellCommandResult(success, message))
        }
    }

    private data class Build(val project: File, val target: String, val result: ShellCommandResult)
    private val builds = ConcurrentHashMap<String, Build>()
    private val main = Handler(Looper.getMainLooper())

    fun closeSession(sessionId: String) {
        builds.remove(sessionId)
    }

    // Android streams constructed with a FileDescriptor do not own that descriptor.
    private fun <T> withSource(file: File, flags: Int, use: (FileDescriptor) -> T): T {
        val fd = Os.open(file.path, flags or OsConstants.O_NOFOLLOW, 0x180)
        return try {
            use(fd)
        } finally {
            Os.close(fd)
        }
    }

    fun definitions(all: JSONArray) {
        fun text(description: String) = JSONObject().put("type", "string").put("description", description)
        fun tool(name: String, description: String, vararg fields: Pair<String, JSONObject>) {
            val properties = JSONObject().put("project", text("已获授权的 IDE 工程目录，例如 $BASE/demo"))
            val required = JSONArray().put("project")
            for ((key, schema) in fields) {
                properties.put(key, schema)
                required.put(key)
            }
            val parameters = JSONObject().put("type", "object").put("properties", properties)
                .put("required", required).put("additionalProperties", false)
            val function = JSONObject().put("name", name).put("description", description).put("parameters", parameters)
            all.put(JSONObject().put("type", "function").put("function", function))
        }
        val path = "path" to text("工程内的相对文件路径")
        tool("ide_open_project", "在内置 IDE 中打开已授权的工程。")
        tool("ide_open_file", "在内置 IDE 中打开工程源码文件。", path)
        tool("ide_read_file", "读取工程内的 UTF-8 源码文件。", path)
        tool("ide_write_file", "创建或覆盖工程内的 UTF-8 文件，父目录必须已存在。", path,
            "content" to text("完整文件内容"))
        tool("ide_build", "在内置 IDE 的 ASL 或 Ubuntu 环境执行工程构建，等待真实退出结果。Java 和 Kotlin 构建后会运行程序，构建脚本可执行代码。",
            "target" to text("IDE 构建目标").put("enum", JSONArray(targets)))
        tool("ide_build_result", "读取当前会话最近一次 IDE 构建的目标、退出码和输出，仅限同一工程。")
    }

    private fun openEditor(project: File, file: File?, owner: Thread, allowed: () -> Boolean): ShellCommandResult {
        val caller = Thread.currentThread()
        val request = OpenRequest(project, file) {
            owner.isAlive && !owner.isInterrupted && !caller.isInterrupted && allowed()
        }
        check(main.post {
            try {
                if (request.active()) open(request) else request.finish(false, "工程授权已失效")
            } catch (e: Exception) {
                request.finish(false, e.message ?: "无法打开 IDE 窗口")
            }
        }) { "无法访问 IDE 窗口" }
        try {
            while (true) {
                HegimiWaitTools.checkActive(owner)
                try {
                    return request.result.get(100, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    continue
                }
            }
        } finally {
            request.result.cancel(false)
        }
    }

    /** The extension's own authorization precedes this call. Reuse the underlying tool grants too. */
    fun invoke(
        name: String,
        args: JSONObject,
        sessionId: String,
        owner: Thread,
        roots: () -> List<String>,
        authorize: (String, JSONObject) -> Boolean,
    ): String {
        fun required(key: String): String {
            val value = args.opt(key)
            require(value is String && value.isNotBlank()) { "请提供 $key" }
            return value
        }
        try {
            require(name in names && sessionId.isNotBlank()) { "无效的 IDE 工具或会话" }
            check(Looper.myLooper() != main.looper) { "IDE 工具必须在工作线程执行" }
            HegimiWaitTools.checkActive(owner)
            val base = workspace(bus)
            val supplied = required("project")
            val relative = supplied.removePrefix("$BASE/")
            require('/' !in relative && relative.isNotBlank()) { "请指定具体 IDE 工程" }
            val project = File(base, relative)
            val guest = "$BASE/$relative"
            fun allowed(): Boolean {
                return guest in roots() && validProject(base, project)
            }
            require(allowed()) { "未获当前工程目录授权，或目录不存在、经过符号链接" }
            val file = if (name.endsWith("_file")) {
                val path = required("path")
                require(!File(path).isAbsolute) { "文件路径必须相对于工程目录" }
                File(project, path).also {
                    require(it != project && it.startsWith(project) && it.canonicalFile == it &&
                        it.parentFile?.isDirectory == true && (it.isFile || (name == "ide_write_file" && !it.exists()))) {
                        "文件路径无效、经过符号链接或不在工程内"
                    }
                }
            } else null
            val target = if (name == "ide_build") required("target").also {
                require(it in targets) { "不支持该 IDE 构建目标" }
            } else null
            val content = if (name == "ide_write_file") {
                requireNotNull(args.opt("content") as? String) { "请提供完整的 content 字符串" }
            } else null
            val approval = JSONObject(args.toString()).put("operation", name).put("project", guest)
            if (name != "ide_read_file" && name != "ide_build_result" && !authorize("ide", approval)) return AgentEngine.DENIED
            if (name == "ide_write_file" && !authorize("apply_patch", approval)) return AgentEngine.DENIED
            if (name == "ide_read_file" && !authorize("read_file", approval)) return AgentEngine.DENIED
            HegimiWaitTools.checkActive(owner)
            check(allowed() && (file == null || file.canonicalFile == file)) { "工程授权或文件路径已改变" }
            val response = JSONObject().put("project", guest)
            if (file != null) response.put("path", file.relativeTo(project).path)
            val result = when (name) {
                "ide_open_project", "ide_open_file" -> openEditor(project, file, owner) {
                    allowed() && (file == null || file.canonicalFile == file && file.isFile)
                }
                "ide_read_file" -> {
                    val source = withSource(checkNotNull(file), OsConstants.O_RDONLY) { fd ->
                        FileInputStream(fd).bufferedReader().use { it.readText() }
                    }
                    ShellCommandResult(true, source)
                }
                "ide_write_file" -> {
                    val write = JSONObject().put("path", checkNotNull(file).relativeTo(project).path)
                        .put("content", checkNotNull(content))
                    val receipt = JSONObject(HegimiCodexFilesNative.edit(project.path, "__ide_write", write, sessionId))
                    response.put("changed", receipt.getJSONArray("changed"))
                    if (!receipt.getBoolean("ok")) return response.put("ok", false)
                        .put("error", receipt.optString("error")).toString()
                    ShellCommandResult(true, "已保存文件")
                }
                "ide_build" -> {
                    val selected = checkNotNull(target)
                    val actual = bus.ideAction(listOf("build", relative, selected))
                    HegimiWaitTools.checkActive(owner)
                    check(allowed()) { "工程授权已失效" }
                    builds[sessionId] = Build(project, selected, actual)
                    response.put("target", selected)
                    actual
                }
                else -> {
                    val build = builds[sessionId]
                    require(build != null && build.project == project) { "当前会话没有该工程的最近构建结果" }
                    response.put("target", build.target)
                    build.result
                }
            }
            return response.put("ok", result.success).put("exit_code", result.exitCode)
                .put("output", result.output).toString()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            return JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString()
        }
    }
}
