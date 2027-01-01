package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import io.github.androiddesktop.files.AndroidFileManagerController
import org.json.JSONObject
import java.util.concurrent.CountDownLatch

/** 单条命令执行结果。 */
data class ShellCommandResult(
    val success: Boolean,
    val output: String,
    val exitCode: Int = if (success) 0 else 1,
) {
    fun asDisplay(): String = output.trimEnd()
}

/** 桌面侧提供的能力回调（由主代理的 MainActivity 接线）。 */
interface ShellHost {
    /** 已安装/可启动的应用列表。 */
    fun listApps(): List<ShellAppEntry> = emptyList()

    /** 启动应用（包名）。 */
    fun launchApp(packageName: String): Boolean = false

    /** 当前桌面窗口列表。 */
    fun listWindows(): List<ShellWindowInfo> = emptyList()

    /** 聚焦指定窗口 id。 */
    fun focusWindow(windowId: Int): Boolean = false

    /** 关闭指定窗口（需求 18：窗口管理）。 */
    fun closeWindow(windowId: Int): Boolean = false

    /** 最小化指定窗口。 */
    fun minimizeWindow(windowId: Int): Boolean = false

    /** 最大化 / 还原指定窗口。 */
    fun maximizeWindow(windowId: Int): Boolean = false

    /** 截取指定窗口到文件路径（PNG），返回是否成功。 */
    fun screenshotWindow(windowId: Int, targetPath: String): Boolean = false

    fun captureWindow(windowId: Int, done: (Bitmap?) -> Unit) = done(null)

    /** 在指定窗口坐标系内点击。 */
    fun tapWindow(windowId: Int, x: Int, y: Int): Boolean = false

    /** Browser callbacks are invoked on the UI thread; completion can be asynchronous. */
    fun browserAction(windowId: Int, action: String, selector: String, value: String, done: (ShellCommandResult) -> Unit) {
        done(ShellCommandResult(false, "错误：浏览器操作未接线"))
    }

    /** Structured native-window operations; only supported by the owning host. */
    fun windowAction(windowId: Int, action: String, args: JSONObject, done: (ShellCommandResult) -> Unit) {
        done(ShellCommandResult(false, "错误：窗口操作未接线"))
    }

    /** File-manager operations complete asynchronously on the controller's callback. */
    fun filesAction(action: String, path: String, query: String, done: (Result<AndroidFileManagerController.DirectoryListing>) -> Unit) {
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    }

    /** Create one folder through the file manager's existing naming and authorization rules. */
    fun createFolder(parentPath: String, name: String, done: (Result<Unit>) -> Unit) {
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    }

    /** Copy one file through the file manager's authorization and transfer path. */
    fun copyFile(source: String, destination: String, done: (Result<String>) -> Unit) {
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    }

    /** Resolve a directly readable file under the file manager's existing roots. */
    fun resolveInfoFile(path: String, done: (Result<java.io.File>) -> Unit) {
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    }

    /** IDE operations may block and therefore run on the caller's worker thread. */
    fun ideAction(args: List<String>): ShellCommandResult = ShellCommandResult(false, "错误：IDE 未接线")

    /** 系统操作：返回可读结果，失败返回以 "错误" 开头的文本。 */
    fun systemOperation(op: String, args: List<String>): String = "错误：系统操作 $op 未接线"
}

data class ShellAppEntry(val label: String, val packageName: String, val running: Boolean = false)

data class ShellWindowInfo(
    val windowId: Int,
    val title: String,
    val packageName: String,
    val focused: Boolean = false,
    val bounds: String = "",
)

/**
 * 自有命令总线（需求 18 / 19）。
 *
 * 命令面是无前缀的普通命令（`neko` 前缀只作静默兼容别名，不在帮助与提示里出现）：
 *  - `help`
 *  - `app list` / `app launch <package>`
 *  - `window list|focus|close|minimize|maximize|shot|tap ...`
 *  - `sys info` / `brightness <0-255>` / `volume <0-100>` / `notify <text>`
 *  - `linux status|install|run|verify ...`
 *  - `tool list`
 *
 * 只有「首词命中内置命令 且 整行不含 shell 元字符」才走内建分发，其余整行交给真实
 * shell（`ls | grep`、`cat > f` 不会被抢），pty 里的 TUI 按键也不会被行首拦截。
 */
class ShellCommandBus(
    context: Context,
    private val host: ShellHost?,
    private val linux: LinuxEnvironment = LinuxEnvironment(context),
) {
    private val appContext = context.applicationContext

    /**
     * ASW（Windows 应用运行时）控制器钩子：主线程由 MainActivity 绑定
     * `AgentAswTools::execute`。operation 取值：
     * `asw_install` / `asw_status` / `asw_install_pcl2` / `asw_pcl2_status` / `open_pcl2`。
     *
     * 约定：同步执行到真实结果；`success=true` 只表示真 ready（ASW 已通过
     * wine --version / Proton probe 等校验；PCL2 已导入并建好桌面入口）。
     * 调用方只读 success，不解析输出文本。未接线时返回失败，不伪造成功。
     */
    @Volatile
    var agentAswAction: ((operation: String) -> ShellCommandResult)? = null

    /** 安装编排的取消标记：`agent cancel` 置位，编排在下一个检查点退出。 */
    @Volatile
    private var agentInstallCancelled = false

    /** 安装编排（ASL → OpenCode → ASW → 可信 PCL2），懒加载，避免终端启动时触网。 */
    private val runtimeSetup by lazy {
        AgentRuntimeSetup(linux) { operation -> aswAction(operation) }
    }

    private val session by lazy {
        TerminalSession(appContext, onOutput = { }, onExit = { })
    }
    /** 当前工作目录（支持 cd 记忆，弥补 runOnce 无状态）。 */
    @Volatile
    private var currentDir: java.io.File = session.homeDir()
    init {
        // Agent 的常驻会话与应用终端共用同一个 home，避免 `cd ~` 落进不可写目录。
        AgentTerminal.homeDir = currentDir
    }
    /**
     * 需求 18：`export FOO=bar` 必须在后续命令中继续生效。
     * 每次 runOnce 都是新进程，所以由总线持有导出的环境变量并注入。
     */
    private val exportedEnv = LinkedHashMap<String, String>()

    fun linuxEnvironment(): LinuxEnvironment = linux

    fun currentDir(): java.io.File = currentDir

    /**
     * Agent 多目标安装入口。进度回调在调用线程同步触发（调用方负责后台线程与 UI 切换）。
     * 例：runAgentInstall(listOf("asl", "opencode", "asw", "pcl2"))。
     */
    fun runAgentInstall(targets: List<String>, emit: (String) -> Unit = {}): ShellCommandResult {
        agentInstallCancelled = false
        return runtimeSetup.install(targets, emit) { agentInstallCancelled }
    }

    /** 取消进行中的安装编排：下一个检查点退出，未完成目标不写已安装标记。 */
    fun cancelAgentInstall() {
        agentInstallCancelled = true
        runtimeSetup.cancel()
    }

    private fun aswAction(operation: String): ShellCommandResult {
        val action = agentAswAction
            ?: return ShellCommandResult(
                false,
                "错误：ASW 控制器未接线（MainActivity 绑定 AgentAswTools 后可用）",
                3,
            )
        return runCatching { action(operation) }
            .getOrElse {
                if (it is InterruptedException) Thread.currentThread().interrupt()
                ShellCommandResult(false, "ASW 操作失败：${it.message ?: it.javaClass.simpleName}", 1)
            }
    }

    /**
     * 需求 18：终端 / Agent 都在后台线程执行命令，而 [ShellHost] 的应用启动、窗口聚焦、
     * 关闭、点击都会直接操作 View 与窗口容器，必须在主线程执行，否则触发
     * CalledFromWrongThreadException。截图链路自带主线程调度，故不走这里。
     */
    private fun <T> onMainThread(fallback: T, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrDefault(fallback)
        val handler = Handler(Looper.getMainLooper())
        val latch = CountDownLatch(1)
        var result = fallback
        handler.post {
            result = runCatching(block).getOrDefault(fallback)
            latch.countDown()
        }
        return if (latch.await(5, java.util.concurrent.TimeUnit.SECONDS)) result else fallback
    }

    fun browserAction(windowId: Int, action: String, selector: String, value: String): ShellCommandResult {
        val target = host ?: return ShellCommandResult(false, "错误：浏览器宿主未接线")
        if (Looper.myLooper() == Looper.getMainLooper()) return ShellCommandResult(false, "错误：浏览器操作须在后台线程调用")
        val latch = CountDownLatch(1)
        var result = ShellCommandResult(false, "错误：浏览器操作超时")
        Handler(Looper.getMainLooper()).post {
            try {
                target.browserAction(windowId, action, selector, value) { result = it; latch.countDown() }
            } catch (e: Exception) {
                result = ShellCommandResult(false, "错误：浏览器操作失败 ${e.message}")
                latch.countDown()
            }
        }
        latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
        return result
    }

    /** Browser operation initiated on the UI thread with an asynchronous result. */
    fun browserActionAsync(windowId: Int, action: String, selector: String, value: String, done: (ShellCommandResult) -> Unit) {
        val target = host ?: return done(ShellCommandResult(false, "错误：浏览器宿主未接线"))
        try {
            target.browserAction(windowId, action, selector, value, done)
        } catch (error: Exception) {
            done(ShellCommandResult(false, "错误：浏览器操作失败 ${error.message}"))
        }
    }

    fun windowAction(windowId: Int, action: String, args: JSONObject): ShellCommandResult {
        val target = host ?: return ShellCommandResult(false, "错误：窗口宿主未接线")
        if (Looper.myLooper() == Looper.getMainLooper()) return ShellCommandResult(false, "错误：窗口操作须在后台线程调用")
        val latch = CountDownLatch(1)
        var result = ShellCommandResult(false, "错误：窗口操作超时")
        Handler(Looper.getMainLooper()).post {
            try {
                target.windowAction(windowId, action, args) { result = it; latch.countDown() }
            } catch (e: Exception) {
                result = ShellCommandResult(false, "错误：窗口操作失败 ${e.message}")
                latch.countDown()
            }
        }
        latch.await(if (action == "observe") 28L else 10L, java.util.concurrent.TimeUnit.SECONDS)
        return result
    }

    private fun filesFailure(message: String, code: Int) = ShellCommandResult(false,
        JSONObject().put("ok", false).put("exitCode", code).put("error", message).toString(), code)

    /** Controller I/O is asynchronous; JSON serialization runs on this caller's worker. */
    fun filesAction(action: String, path: String, query: String = ""): ShellCommandResult {
        if (action !in setOf("list", "search") || !path.startsWith("/") || (action == "search" && query.isBlank()))
            return filesFailure("用法：neko files list <绝对路径> | neko files search <绝对路径> <关键词>", 2)
        val target = host ?: return filesFailure("文件管理器宿主未接线", 1)
        if (Looper.myLooper() == Looper.getMainLooper()) return filesFailure("文件操作须在后台线程调用", 1)
        val latch = CountDownLatch(1)
        var outcome: Result<AndroidFileManagerController.DirectoryListing>? = null
        Handler(Looper.getMainLooper()).post {
            try {
                target.filesAction(action, path, query) { outcome = it; latch.countDown() }
            } catch (error: Exception) {
                outcome = Result.failure(error)
                latch.countDown()
            }
        }
        if (!latch.await(60, java.util.concurrent.TimeUnit.SECONDS)) return filesFailure("文件操作超时", 124)
        return outcome!!.fold(onSuccess = { listing ->
            val entries = org.json.JSONArray()
            listing.entries.forEach { entry ->
                entries.put(JSONObject().put("name", entry.name).put("path", entry.path)
                    .put("directory", entry.isDirectory).put("size", entry.size ?: JSONObject.NULL)
                    .put("modifiedAt", entry.modifiedAt ?: JSONObject.NULL)
                    .put("hidden", entry.hidden).put("readOnly", entry.readOnly))
            }
            ShellCommandResult(true, JSONObject().put("ok", true).put("exitCode", 0)
                .put("path", listing.path).put("parentPath", listing.parentPath ?: JSONObject.NULL)
                .put("searchedNodes", listing.searchedNodes ?: JSONObject.NULL)
                .put("applicationDocuments", listing.applicationDocuments).put("entries", entries).toString())
        }, onFailure = { error ->
            filesFailure(error.message ?: error.javaClass.simpleName, if (error is SecurityException) 13 else 1)
        })
    }

    /** Create one child folder through the same controller used by the file manager UI. */
    fun createFolder(parentPath: String, name: String): ShellCommandResult {
        val trimmedName = name.trim()
        if (!parentPath.startsWith("/") || trimmedName.isBlank())
            return filesFailure("用法：neko files mkdir <绝对父目录> <名称>", 2)
        val target = host ?: return filesFailure("文件管理器宿主未接线", 1)
        if (Looper.myLooper() == Looper.getMainLooper()) return filesFailure("文件操作须在后台线程调用", 1)
        val latch = CountDownLatch(1)
        var outcome: Result<Unit>? = null
        Handler(Looper.getMainLooper()).post {
            try {
                target.createFolder(parentPath, name) { outcome = it; latch.countDown() }
            } catch (error: Exception) {
                outcome = Result.failure(error)
                latch.countDown()
            }
        }
        if (!latch.await(60, java.util.concurrent.TimeUnit.SECONDS)) return filesFailure("文件操作超时", 124)
        return outcome!!.fold(onSuccess = {
            ShellCommandResult(true, JSONObject().put("ok", true).put("exitCode", 0)
                .put("path", java.io.File(parentPath, trimmedName).absolutePath).toString())
        }, onFailure = { error ->
            val code = when (error) {
                is IllegalArgumentException -> 2
                is SecurityException -> 13
                else -> 1
            }
            filesFailure(error.message ?: error.javaClass.simpleName, code)
        })
    }

    /** Report success only after the file manager completes the copy. */
    fun copyFile(source: String, destination: String): ShellCommandResult {
        if (!source.startsWith("/") || !destination.startsWith("/"))
            return filesFailure("用法：neko files copy <绝对源文件> <绝对目标目录>", 2)
        val target = host ?: return filesFailure("文件管理器宿主未接线", 1)
        if (Looper.myLooper() == Looper.getMainLooper()) return filesFailure("文件操作须在后台线程调用", 1)
        val latch = CountDownLatch(1)
        var outcome: Result<String>? = null
        Handler(Looper.getMainLooper()).post {
            try {
                target.copyFile(source, destination) { outcome = it; latch.countDown() }
            } catch (error: Exception) {
                outcome = Result.failure(error)
                latch.countDown()
            }
        }
        if (!latch.await(60, java.util.concurrent.TimeUnit.SECONDS)) return filesFailure("复制超时，操作可能仍在进行，请先检查目标目录", 124)
        return outcome!!.fold(onSuccess = { path ->
            ShellCommandResult(true, JSONObject().put("ok", true).put("exitCode", 0).put("path", path).toString())
        }, onFailure = { error ->
            val code = when (error) {
                is IllegalArgumentException -> 2
                is SecurityException -> 13
                else -> 1
            }
            filesFailure(error.message ?: error.javaClass.simpleName, code)
        })
    }

    /** Terminal and agent readers share the file manager's directly readable roots. */
    private fun fileInfo(path: String, subject: String, reader: (java.io.File, String) -> JSONObject): ShellCommandResult {
        if (!path.startsWith("/")) return filesFailure("用法：neko ${subject.lowercase()} info <绝对文件路径>", 2)
        val target = host ?: return filesFailure("文件管理器宿主未接线", 1)
        if (Looper.myLooper() == Looper.getMainLooper()) return filesFailure("文件操作须在后台线程调用", 1)
        val latch = CountDownLatch(1)
        var outcome: Result<java.io.File>? = null
        Handler(Looper.getMainLooper()).post {
            try {
                target.resolveInfoFile(path) { outcome = it; latch.countDown() }
            } catch (error: Exception) {
                outcome = Result.failure(error)
                latch.countDown()
            }
        }
        if (!latch.await(60, java.util.concurrent.TimeUnit.SECONDS)) return filesFailure("文件操作超时", 124)
        return outcome!!.fold(onSuccess = { file ->
            try {
                ShellCommandResult(true, reader(file, path).toString())
            } catch (error: Exception) {
                filesFailure("无法读取${subject}信息：${error.message ?: error.javaClass.simpleName}", if (error is SecurityException) 13 else 1)
            }
        }, onFailure = { error ->
            filesFailure(error.message ?: error.javaClass.simpleName, if (error is SecurityException) 13 else 1)
        })
    }

    fun mediaInfo(path: String): ShellCommandResult = fileInfo(path, "Media", MediaFileInfo::read)
    fun officeInfo(path: String): ShellCommandResult = fileInfo(path, "Office", OfficeFileInfo::read)

    /** Blocking. The caller owns the returned bitmap. */
    fun captureAutomationWindow(id: Int): Bitmap {
        require(id >= 0) { "无效的窗口编号" }
        val target = checkNotNull(host) { "窗口宿主未接线" }
        WindowCapture.clearFailure(id)
        return WindowCapture.awaitFrame { target.captureWindow(id, it) }
            ?: error(WindowCapture.takeFailure(id) ?: "窗口 $id 无法截图，请检查窗口和显示会话")
    }

    /** Raw pixels of the original window screenshot. Call off the main thread. */
    fun tapScreenshot(
        windowId: Int, x: Int, y: Int, screenshotWidth: Int, screenshotHeight: Int,
    ): ShellCommandResult {
        if (windowId <= 0) return ShellCommandResult(false, "请选择可点击的应用窗口")
        if (x !in 0 until screenshotWidth || y !in 0 until screenshotHeight) {
            return ShellCommandResult(false, "点击坐标超出截图范围")
        }
        return windowAction(windowId, "screenshot_tap", JSONObject()
            .put("x", x).put("y", y)
            .put("screenshot_width", screenshotWidth).put("screenshot_height", screenshotHeight))
    }

    fun screenshotWindow(windowId: Int, path: String): ShellCommandResult {
        val target = host ?: return ShellCommandResult(false, "错误：窗口宿主未接线")
        if (windowId < 0) return ShellCommandResult(false, "错误：窗口 id 无效")
        if (windowId != 0 && target.listWindows().none { it.windowId == windowId }) {
            return ShellCommandResult(false, "错误：窗口 $windowId 不存在（用 window list 查看可用窗口）")
        }
        if (path.isBlank()) return ShellCommandResult(false, "错误：截图路径不能为空")
        val absolutePath = resolvePath(path)
        WindowCapture.clearFailure(windowId)
        if (target.screenshotWindow(windowId, absolutePath)) {
            return ShellCommandResult(true, "截图已保存：$absolutePath")
        }
        return ShellCommandResult(
            false,
            WindowCapture.takeFailure(windowId) ?: if (windowId == 0) {
                "错误：桌面截图失败。当前可见内嵌窗口的虚拟显示帧或本地视图不可用，或路径不可写；不会回退到物理屏幕。"
            } else {
                "错误：截图失败。目标窗口没有可用的虚拟显示或应用本地视图，或路径不可写；不会回退到物理屏幕。"
            },
        )
    }

    fun ideAction(args: List<String>): ShellCommandResult = host?.ideAction(args) ?: ShellCommandResult(false, "错误：IDE 未接线")

    fun nativeShell(command: String): ShellCommandResult = session.runOnce(command, workDir = currentDir, extraEnv = exportedEnv)
    fun adbShell(command: String): ShellCommandResult {
        val result = AndroidAdbBridge.get(appContext).runShellChecked(command)
        return ShellCommandResult(result.success, result.output)
    }

    /** Shared by the terminal and Agent; arguments are already separated, never re-parsed as shell. */
    fun adbAction(args: List<String>, shellCommand: String = ""): ShellCommandResult {
        val bridge = AndroidAdbBridge.get(appContext)
        val result = when (args.firstOrNull()?.lowercase()) {
            "devices" -> if (args.size == 1) bridge.connectedDevices() else return usage("adb devices")
            "get-state" -> if (args.size == 1) bridge.connectedDeviceState() else return usage("adb get-state")
            "shell" -> if (shellCommand.isNotBlank()) return adbShell(shellCommand) else return usage("adb shell <command>")
            "push" -> if (args.size == 3) bridge.transferFile(true, resolvePath(args[1]), args[2]) else return usage("adb push <local-file> <remote-path>")
            "pull" -> if (args.size == 3) bridge.transferFile(false, resolvePath(args[2]), args[1]) else return usage("adb pull <remote-file> <local-path>")
            else -> return usage("adb devices|get-state|shell|push|pull")
        }
        return ShellCommandResult(result.success, result.output)
    }

    /** 执行一行命令；自定义命令走总线，其余交给 shell。 */
    fun execute(line: String, sessionOutput: (String) -> Unit = {}): ShellCommandResult {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return ShellCommandResult(true, "")
        return if (isBuiltinCommand(trimmed)) {
            dispatch(trimmed, sessionOutput)
        } else if (isShellBuiltin(trimmed)) {
            handleBuiltin(trimmed)
        } else {
            session.runOnce(trimmed, workDir = currentDir, extraEnv = exportedEnv)
        }
    }

    private fun isShellBuiltin(line: String): Boolean {
        val first = line.substringBefore(' ').lowercase()
        if (first != "cd" && first != "pwd" && first != "export" && first != "unset") return false
        // 只接管单条内建命令；带管道/重定向/串联的复合命令仍交给 sh -c 执行。
        val compound = line.any { it == '|' || it == ';' || it == '&' || it == '<' || it == '>' || it == '`' }
        return !compound && !line.contains("\$(")
    }

    private fun handleBuiltin(line: String): ShellCommandResult {
        val first = line.substringBefore(' ').lowercase()
        return when (first) {
            "pwd" -> ShellCommandResult(true, currentDir.absolutePath)
            "cd" -> {
                val target = line.substringAfter(' ', "").trim().ifBlank { session.homeDir().absolutePath }
                val resolved = resolvePath(target)
                val dir = java.io.File(resolved)
                if (dir.isDirectory) {
                    currentDir = dir
                    ShellCommandResult(true, "")
                } else {
                    ShellCommandResult(false, "cd: 目录不存在：$resolved", 1)
                }
            }
            "export" -> {
                val assignment = line.substringAfter(' ', "").trim()
                if (assignment.isEmpty()) {
                    ShellCommandResult(true, exportedEnv.entries.joinToString("\n") { "export ${it.key}=${it.value}" })
                } else {
                    // 用与 neko 命令一致的拆分规则，`export GREETING="hello world"` 不会被空格截断。
                    val tokens = splitArgs(assignment)
                    val invalid = tokens.firstOrNull { token ->
                        val name = token.substringBefore('=')
                        name.isBlank() || !name.all { it.isLetterOrDigit() || it == '_' }
                    }
                    if (invalid != null) {
                        ShellCommandResult(false, "export: 非法变量名：${invalid.substringBefore('=')}", 1)
                    } else {
                        tokens.forEach { token ->
                            // 支持 `export PATH=$PATH:/data/local/bin` 这类引用已导出变量的写法。
                            val value = Regex("\\\$\\{?([A-Za-z_][A-Za-z0-9_]*)\\}?").replace(
                                token.substringAfter('=', ""),
                            ) { match ->
                                val key = match.groupValues[1]
                                exportedEnv[key] ?: System.getenv(key) ?: match.value
                            }
                            exportedEnv[token.substringBefore('=')] = value
                        }
                        ShellCommandResult(true, "")
                    }
                }
            }
            "unset" -> {
                splitArgs(line.substringAfter(' ', "").trim())
                    .forEach { exportedEnv.remove(it) }
                ShellCommandResult(true, "")
            }
            else -> ShellCommandResult(false, "未知内置命令", 2)
        }
    }

    /** 内置命令首词（无前缀命令面）。 */
    private val builtinVerbs = setOf(
        "help", "app", "window", "win", "sys", "system", "linux", "asl", "agent",
        "brightness", "volume", "notify", "tool", "tools", "echo", "ide",
    )

    /** 出现这些字符就说明用户在写 shell 组合命令，整行必须交给真实 shell。 */
    private val shellMetaChars = setOf(
        '|', '>', '<', ';', '&', '$', '(', ')', '`', '\\', '\n',
    )

    /** Only unquoted operators belong to the real shell; quoted file names may contain them. */
    private fun filesHasShellOperators(line: String): Boolean {
        var quote: Char? = null
        var escaped = false
        for (ch in line) {
            if (escaped) { escaped = false; continue }
            if (ch == '\\' && quote != '\'') { escaped = true; continue }
            if (quote != null && ch == quote) { quote = null; continue }
            if (quote == null && (ch == '\'' || ch == '"')) { quote = ch; continue }
            if (quote == null && ch in shellMetaChars) return true
            if (quote == '"' && (ch == '$' || ch == '`')) return true
        }
        return false
    }

    /**
     * 是否走内建分发：首词命中已知命令，且整行不含 shell 元字符。
     * `neko` 是静默兼容别名（老脚本还能跑），但不再出现在帮助 / 提示里。
     */
    fun isBuiltinCommand(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return false
        // 容器命令的元字符由容器内 shell 解释。
        if (Regex("^(?:neko\\s+)?(?:asl|linux)\\s+(?:run|shell|enter)(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) return true
        if (Regex("^(?:neko\\s+)?(?:android|adb)\\s+shell(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) return true
        if (Regex("^(?:neko\\s+)?adb(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) return true
        if (Regex("^(?:neko\\s+)?ide\\s+(?:run|ubuntu)(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) return true
        if (Regex("^neko\\s+(?:files|media|office)(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) {
            return !filesHasShellOperators(trimmed)
        }
        if (trimmed.any { it in shellMetaChars }) return false
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        val first = words.firstOrNull()?.lowercase().orEmpty()
        if (first == "neko") return true
        // 裸 `opencode` 是真实 CLI 的 TUI 入口，必须交给交互 shell；管理子命令仍走总线。
        if (first == "opencode" && words.size == 1) return false
        // `opencode` / `asw` 只接管已知的管理子命令。
        if (first == "opencode" || first == "asw") {
            val sub = words.getOrNull(1)?.lowercase().orEmpty()
            return sub in setOf(
                "", "help", "status", "info", "install", "setup", "verify", "check",
                "version", "--version", "-v",
                "install-pcl2", "install_pcl2", "pcl2", "pcl2-status", "pcl2_status",
                "open-pcl2", "open_pcl2", "launch-pcl2",
            )
        }
        return first in builtinVerbs
    }

    private fun dispatch(line: String, out: (String) -> Unit): ShellCommandResult {
        val trimmed = line.trim()
        // 兼容别名：`neko app list` 等价于 `app list`。
        val command = trimmed.replaceFirst(Regex("^neko(?:\\s+|$)", RegexOption.IGNORE_CASE), "").trim()
        if (command.isEmpty()) return ShellCommandResult(true, helpText())
        val parts = splitArgs(command)
        val group = parts.firstOrNull()?.lowercase().orEmpty()
        val rest = parts.drop(1)
        return when (group) {
            "help", "--help", "-h" -> ShellCommandResult(true, helpText())
            "app" -> appCommand(rest)
            "files" -> {
                val args = try { splitAdbArgs(rawAfterGroup(command, group)) }
                catch (error: IllegalArgumentException) { return filesFailure(error.message ?: "参数无效", 2) }
                val operation = args.firstOrNull()?.lowercase().orEmpty()
                if (operation == "list" && args.size == 2) filesAction(operation, args[1])
                else if (operation == "search" && args.size == 3) filesAction(operation, args[1], args[2])
                else if (operation == "mkdir" && args.size == 3) createFolder(args[1], args[2])
                else if (operation == "copy" && args.size == 3) copyFile(args[1], args[2])
                else filesFailure("用法：neko files list <绝对路径> | neko files search <绝对路径> <关键词> | neko files mkdir <绝对父目录> <名称> | neko files copy <绝对源文件> <绝对目标目录>", 2)
            }
            "media" -> {
                val args = try { splitAdbArgs(rawAfterGroup(command, group)) }
                catch (error: IllegalArgumentException) { return filesFailure(error.message ?: "参数无效", 2) }
                if (args.size == 2 && args[0].equals("info", ignoreCase = true)) mediaInfo(args[1])
                else filesFailure("用法：neko media info <绝对文件路径>", 2)
            }
            "office" -> {
                val args = try { splitAdbArgs(rawAfterGroup(command, group)) }
                catch (error: IllegalArgumentException) { return filesFailure(error.message ?: "参数无效", 2) }
                if (args.size == 2 && args[0].equals("info", ignoreCase = true)) officeInfo(args[1])
                else filesFailure("用法：neko office info <绝对文件路径>", 2)
            }
            "window", "win" -> windowCommand(rest)
            "sys", "system" -> systemCommand(rest)
            "brightness" -> brightnessCommand(rest)
            "volume" -> systemCommand(listOf("volume") + rest)
            "notify" -> systemCommand(listOf("notify") + rest)
            // linux run 需要保留原始引号与管道，不能走 splitArgs 后再拼接。
            "linux", "asl" -> linuxCommand(rest, out, rawAfterGroup(command, group), group)
            "asw" -> aswCommand(rest)
            "opencode" -> openCodeCommand(rest)
            "agent" -> agentCommand(rest, out)
            "ide" -> {
                // Preserve the project command exactly, including shell quotes and pipelines.
                val run = Regex("^ide\\s+(run|ubuntu)\\s+(\"[^\"]+\"|'[^']+'|\\S+)\\s+([\\s\\S]+)$", RegexOption.IGNORE_CASE).matchEntire(command)
                val ideArgs = if (run != null) listOf(run.groupValues[1].lowercase(), splitArgs(run.groupValues[2]).first(), run.groupValues[3]) else rest
                ideAction(ideArgs)
            }
            "android", "adb" -> {
                if (group == "adb") {
                    val raw = rawAfterGroup(command, group)
                    val shell = Regex("^shell(?:\\s+|$)", RegexOption.IGNORE_CASE).find(raw)
                    if (shell != null) return adbAction(listOf("shell"), raw.substring(shell.range.last + 1))
                    val args = try { splitAdbArgs(raw) } catch (error: IllegalArgumentException) {
                        return ShellCommandResult(false, "adb: ${error.message}", 2)
                    }
                    return adbAction(args)
                }
                if (rest.firstOrNull()?.lowercase() != "shell") usage("$group shell <command>")
                else {
                    val commandText = rawAfterGroup(command, group).replaceFirst(Regex("^shell\\s*", RegexOption.IGNORE_CASE), "")
                    if (commandText.isBlank()) usage("$group shell <command>")
                    else nativeShell(commandText)
                }
            }
            "tool", "tools" -> ShellCommandResult(true, AgentToolBridge.describeAll())
            "echo" -> ShellCommandResult(true, rest.joinToString(" "))
            else -> ShellCommandResult(false, "未知命令：$group\n\n${helpText()}", 2)
        }
    }

    /** `brightness <0-255>`：宿主按百分比落库，这里把 0-255 换算成百分比。 */
    private fun brightnessCommand(args: List<String>): ShellCommandResult {
        val raw = args.firstOrNull()?.toIntOrNull() ?: return systemCommand(listOf("brightness"))
        val percent = raw.coerceIn(0, 255) * 100 / 255
        return systemCommand(listOf("brightness", percent.toString()))
    }

    private fun appCommand(args: List<String>): ShellCommandResult {
        val sub = args.firstOrNull()?.lowercase().orEmpty()
        val target = args.getOrNull(1)
        val h = host ?: return ShellCommandResult(false, "错误：应用控制未接线（ShellHost=null）")
        return when (sub) {
            "list", "ls" -> {
                val apps = h.listApps()
                if (apps.isEmpty()) return ShellCommandResult(true, "（没有可用应用）")
                val text = buildString {
                    appendLine("已安装应用（${apps.size}）：")
                    apps.forEach { a ->
                        append("  ").append(if (a.running) "* " else "  ")
                        append(a.packageName).append("  ").append(a.label).appendLine()
                    }
                }
                ShellCommandResult(true, text)
            }
            "launch", "open", "start" -> {
                if (target.isNullOrBlank()) return usage("app launch <package>")
                val ok = onMainThread(false) { h.launchApp(target) }
                ShellCommandResult(ok, if (ok) "已受理 $target 的启动请求，请用 window list 查看窗口" else "无法启动 $target，请检查后台会话和应用可用性")
            }
            else -> usage("app list | app launch <package>")
        }
    }

    private fun windowCommand(args: List<String>): ShellCommandResult {
        val sub = args.firstOrNull()?.lowercase().orEmpty()
        val h = host ?: return ShellCommandResult(false, "错误：窗口控制未接线（ShellHost=null）")
        return when (sub) {
            "list", "ls" -> {
                val reported = h.listWindows()
                val desktop = reported.firstOrNull { it.windowId == 0 }
                    ?: ShellWindowInfo(0, "桌面", "", focused = reported.none { it.focused })
                val windows = listOf(desktop) + reported.filterNot { it.windowId == 0 }
                val text = buildString {
                    appendLine("桌面窗口（${windows.size}）：")
                    windows.forEach { w ->
                        append("  ").append(if (w.focused) "*" else " ").append(" [").append(w.windowId).append("] ")
                        append(w.title).append("  ").append(w.packageName)
                        if (w.bounds.isNotBlank()) append("  ").append(w.bounds)
                        appendLine()
                    }
                }
                ShellCommandResult(true, text)
            }
            "focus" -> {
                val id = args.getOrNull(1)?.toIntOrNull() ?: return usage("window focus <id>")
                if (id == 0) return ShellCommandResult(false, "错误：桌面窗口 0 不支持聚焦，仅支持观察和截图", 1)
                val ok = onMainThread(false) { h.focusWindow(id) }
                ShellCommandResult(ok, if (ok) "已聚焦窗口 $id" else "聚焦失败：窗口 $id 不存在")
            }
            "close", "kill" -> {
                val id = args.getOrNull(1)?.toIntOrNull() ?: return usage("window close <id>")
                if (id == 0) return ShellCommandResult(false, "错误：桌面窗口 0 不支持关闭，仅支持观察和截图", 1)
                if (h.listWindows().none { it.windowId == id }) {
                    return ShellCommandResult(false, "关闭失败：窗口 $id 不存在（用 window list 查看可用窗口）", 1)
                }
                val ok = onMainThread(false) { h.closeWindow(id) }
                ShellCommandResult(ok, if (ok) "已关闭窗口 $id" else "关闭失败：窗口 $id 未响应（ShellHost.closeWindow 未接线）")
            }
            "minimize", "min" -> {
                val id = args.getOrNull(1)?.toIntOrNull() ?: return usage("window minimize <id>")
                if (id == 0) return ShellCommandResult(false, "错误：桌面窗口 0 不支持最小化，仅支持观察和截图", 1)
                if (h.listWindows().none { it.windowId == id }) {
                    return ShellCommandResult(false, "最小化失败：窗口 $id 不存在", 1)
                }
                val ok = onMainThread(false) { h.minimizeWindow(id) }
                ShellCommandResult(ok, if (ok) "已最小化窗口 $id" else "最小化失败：窗口 $id 未响应（ShellHost.minimizeWindow 未接线）")
            }
            "maximize", "max", "fullscreen", "restore" -> {
                val id = args.getOrNull(1)?.toIntOrNull() ?: return usage("window maximize <id>")
                if (id == 0) return ShellCommandResult(false, "错误：桌面窗口 0 不支持最大化，仅支持观察和截图", 1)
                if (h.listWindows().none { it.windowId == id }) {
                    return ShellCommandResult(false, "最大化失败：窗口 $id 不存在", 1)
                }
                val ok = onMainThread(false) { h.maximizeWindow(id) }
                ShellCommandResult(ok, if (ok) "已切换窗口 $id 最大化状态" else "最大化失败：窗口 $id 未响应（ShellHost.maximizeWindow 未接线）")
            }
            "screenshot", "shot" -> {
                val id = args.getOrNull(1)?.toIntOrNull() ?: return usage("window screenshot <id> <path>")
                val rawPath = args.getOrNull(2) ?: return usage("window screenshot <id> <path>")
                if (id < 0 || (id != 0 && h.listWindows().none { it.windowId == id })) {
                    return ShellCommandResult(false, "截图失败：窗口 $id 不存在（用 window list 查看可用窗口）", 1)
                }
                val path = resolvePath(rawPath)
                val parent = java.io.File(path).parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                if (parent != null && !parent.canWrite()) {
                    return ShellCommandResult(false, "截图失败：路径不可写 $path（换一个可写目录，如应用 home）", 1)
                }
                WindowCapture.clearFailure(id)
                val ok = h.screenshotWindow(id, path)
                val saved = ok && java.io.File(path).let { it.isFile && it.length() > 0 }
                val failure = WindowCapture.takeFailure(id)
                ShellCommandResult(
                    saved,
                    if (saved) "已保存窗口 $id 截图：$path"
                    else failure ?: "截图失败：窗口 $id 未能渲染到 $path（窗口可能已关闭或路径不可写）",
                )
            }
            "tap" -> {
                val id = args.getOrNull(1)?.toIntOrNull() ?: return usage("window tap <id> <x> <y>")
                if (id == 0) return ShellCommandResult(false, "错误：桌面窗口 0 不支持点击，不会向物理屏注入输入", 1)
                val x = args.getOrNull(2)?.toIntOrNull() ?: return usage("window tap <id> <x> <y>")
                val y = args.getOrNull(3)?.toIntOrNull() ?: return usage("window tap <id> <x> <y>")
                if (h.listWindows().none { it.windowId == id }) {
                    return ShellCommandResult(false, "点击失败：窗口 $id 不存在（用 window list 查看可用窗口）", 1)
                }
                val result = windowAction(
                    id,
                    "tap",
                    JSONObject().put("x", x).put("y", y),
                )
                ShellCommandResult(
                    result.success,
                    if (result.success) "已在窗口 $id ($x,$y) 点击" else result.output,
                    result.exitCode,
                )
            }
            else -> usage(
                "window list（0 为桌面） | focus <id> | close <id> | minimize <id> | maximize <id> | " +
                    "screenshot <id> <path>（0 为桌面） | tap <id> <x> <y>",
            )
        }
    }

    /** Preserve structured argument boundaries; host system operations are dispatched on the UI thread. */
    fun systemAction(op: String, args: List<String>): ShellCommandResult {
        if (op.isBlank()) return usage("system <op> [args...]")
        val h = host ?: return ShellCommandResult(false, "错误：系统操作未接线（ShellHost=null）")
        val text = onMainThread("错误：系统操作失败或超时") { h.systemOperation(op.lowercase(), args) }
        return ShellCommandResult(!text.startsWith("错误"), text)
    }

    private fun systemCommand(args: List<String>): ShellCommandResult {
        val op = args.firstOrNull() ?: return usage(
            "sys <op> [args...]\n可用 op：info / brightness <0-100> / volume <0-100> / wifi / notify <text> / open <path> [choose]",
        )
        return systemAction(op, args.drop(1))
    }

    /** `agent install [asl|opencode|asw|pcl2|all]`：按依赖顺序安装并等待真实校验。 */
    private fun agentCommand(args: List<String>, out: (String) -> Unit): ShellCommandResult {
        return when (args.firstOrNull()?.lowercase().orEmpty()) {
            "install", "setup", "add" -> {
                val raw = args.drop(1).joinToString(" ")
                val targets = if (raw.isBlank() || raw.equals("all", true)) {
                    AgentRuntimeSetup.ALL_TARGETS
                } else {
                    raw.split(Regex("[,\\s]+")).filter { it.isNotBlank() }
                }
                runtimeSetup.install(targets, out)
            }
            "status", "info" -> runtimeSetup.status()
            "cancel", "stop" -> {
                cancelAgentInstall()
                ShellCommandResult(true, "已请求取消安装；已完成并通过校验的目标保持已安装。")
            }
            else -> usage("agent install [asl|opencode|asw|pcl2|all] | agent status | agent cancel")
        }
    }

    private fun openCodeCommand(args: List<String>): ShellCommandResult {
        return when (args.firstOrNull()?.lowercase().orEmpty()) {
            "", "help" -> usage(
                "opencode status | install | verify | version\n" +
                    "TUI：先进入 ASL 交互终端，再直接运行 opencode。",
            )
            "status", "info" -> runtimeSetup.openCodeStatus()
            "install", "setup" -> runtimeSetup.install(listOf("opencode"))
            "verify", "check", "version", "--version", "-v" -> runtimeSetup.openCodeVerify()
            else -> usage("opencode status | install | verify")
        }
    }

    /** `asw status|install|install-pcl2|open-pcl2`：全部转发给 MainActivity 绑定的控制器。 */
    private fun aswCommand(args: List<String>): ShellCommandResult {
        return when (args.firstOrNull()?.lowercase().orEmpty()) {
            "", "status", "info" -> aswAction("asw_status")
            "install", "setup" -> aswAction("asw_install")
            "install-pcl2", "install_pcl2", "pcl2" -> aswAction("asw_install_pcl2")
            "pcl2-status", "pcl2_status" -> aswAction("asw_pcl2_status")
            "open-pcl2", "open_pcl2", "launch-pcl2" -> aswAction("open_pcl2")
            else -> usage("asw status | install | install-pcl2 | pcl2-status | open-pcl2")
        }
    }

    private fun linuxCommand(args: List<String>, out: (String) -> Unit, rawTail: String, group: String): ShellCommandResult {
        val sub = args.firstOrNull()?.lowercase().orEmpty()
        return when (sub) {
            "status" -> {
                val state = linux.setupState
                val progress = when (state.stage) {
                    LinuxEnvironment.SetupStage.IDLE -> "未运行安装任务"
                    LinuxEnvironment.SetupStage.INSTALLING -> "安装中"
                    LinuxEnvironment.SetupStage.VERIFYING -> "验证中"
                    LinuxEnvironment.SetupStage.FINISHED -> if (state.result?.success == true) "验证成功" else "安装或验证失败"
                }
                ShellCommandResult(true, "ASL：$progress\n${state.result?.output.orEmpty()}\n${linux.statusText()}")
            }
            "install", "setup" -> {
                val archive = args.getOrNull(1)
                if (group == "asl" && archive == null) {
                    linux.startBundledSetup()
                    ShellCommandResult(true, "ASL 安装或验证已启动；使用 asl status 查看状态。")
                } else {
                    linux.installAsync(archive, out)
                    ShellCommandResult(true, "开始安装 Linux rootfs（archive=${archive ?: "自动查找"}）")
                }
            }
            "run", "shell", "enter" -> {
                val rawCommand = rawTail.replaceFirst(Regex("^\\S+\\s*"), "")
                // `linux run "ls -l"` 这种整条命令被引号包裹时去掉最外层引号。
                val command = if (group == "linux" && rawCommand.length >= 2 &&
                    rawCommand.first() == rawCommand.last() &&
                    (rawCommand.first() == '"' || rawCommand.first() == '\'')
                ) rawCommand.substring(1, rawCommand.length - 1) else rawCommand
                if (command.isEmpty()) return usage("$group run <cmd>")
                val r = linux.runCommand(command)
                ShellCommandResult(r.success, r.output, r.exitCode)
            }
            "verify" -> {
                val r = linux.verify()
                ShellCommandResult(r.success, r.output, r.exitCode)
            }
            else -> usage("$group status | install [rootfs.tar.gz] | run <cmd> | verify")
        }
    }

    /** 取 `<group>` 之后的原始文本（保留引号 / 管道 / 重定向）。 */
    private fun rawAfterGroup(line: String, group: String): String {
        return line.substring(group.length).trimStart()
    }

    /** 相对路径以当前工作目录解析。 */
    internal fun resolvePath(path: String): String = when {
        path == "~" -> currentDir.absolutePath
        path.startsWith("~/") -> java.io.File(currentDir, path.removePrefix("~/")).absolutePath
        path.startsWith("/") -> path
        else -> java.io.File(currentDir, path).absolutePath
    }

    private fun usage(text: String) = ShellCommandResult(false, "用法：$text", 2)

    fun helpText(): String = """
        |NEKO 终端 · 内置命令
        |  help                              显示这份清单
        |  app list                          列出应用
        |  app launch <package>              启动应用
        |  neko files list <绝对路径>       列出文件管理器目录（JSON）
        |  neko files search <绝对路径> <关键词>  按名称搜索（JSON）
        |  neko files mkdir <绝对父目录> <名称>  创建文件夹（JSON）
        |  neko files copy <绝对源文件> <绝对目标目录>  复制普通文件（JSON）
        |  neko media info <绝对文件路径>    读取媒体信息（JSON）
        |  neko office info <绝对文件路径>   读取办公文档信息（JSON）
        |  window list                       列出桌面窗口（id 0 为桌面）
        |  window focus <id>                 聚焦窗口
        |  window close <id>                 关闭窗口
        |  window minimize <id>              最小化窗口
        |  window maximize <id>              最大化 / 还原窗口
        |  window shot <id> <path>           截取窗口或桌面（id 0）
        |  window tap <id> <x> <y>           点击指定窗口坐标
        |  sys info                          设备信息
        |  system open '/path/file with spaces' [choose]  打开文件（可选选择应用）
        |  brightness <0-255>                屏幕亮度
        |  volume <0-100>                    媒体音量
        |  notify <text>                     发系统通知
        |  asl status                        查看 ASL 环境与 proot 来源
        |  asl install                       安装随包 Alpine 并验证
        |  asl run <cmd>                     在 ASL 内执行命令
        |  asl verify                        验证 ASL 环境
        |  opencode status|install|verify    查看 / 安装 / 校验 OpenCode CLI
        |  asw status|install|install-pcl2   Windows 兼容层与可信 PCL2（需 UI 绑定）
        |  agent install [目标...]           顺序安装 ASL→OpenCode→ASW→PCL2
        |  android shell <cmd>               在 Android 应用沙箱内运行原生 shell 命令
        |  adb devices|get-state             查看已连接的本机 ADB
        |  adb shell <cmd>                   通过已连接的本机 ADB 执行命令
        |  adb push <local> <remote>         推送单个文件到本机 adbd
        |  adb pull <remote> <local>         从本机 adbd 拉取单个文件
        |  ide <操作>                        操作内置 IDE 工作区
        |  agent status                     查看四项目标的聚合状态
        |  agent cancel                     取消进行中的安装编排
        |  linux status                      查看 Linux 环境与 proot 来源
        |  linux install [rootfs.tar.gz]     展开随包 Alpine rootfs（或导入指定归档）
        |  linux run <cmd>                   在 rootfs 内执行命令
        |  linux verify                      验证容器可用性
        |  tool list                         AI Agent 工具清单
        |其余输入按 shell 语法交给终端里的真实 shell 执行。
        |说明：以上是内置命令，可带普通参数，但不支持管道 / 重定向组合
        |     （`app list | grep x` 会整行交给 shell）；需要管道时用系统命令，
        |     或 `asl run ls | head`（管道在 ASL 内执行）。
        |边界：普通应用无法访问其他应用私有目录，无 root 时不能 chroot/挂载；
        |     Linux 环境依赖 proot（随包 jniLibs/<abi>/libproot.so 或私有/系统路径）。
        |     window shot/tap 会对窗口不存在、路径不可写给出明确失败原因。
    """.trimMargin()

    /** 轻量参数拆分，支持双引号包裹含空格参数。 */
    companion object {
        fun splitAdbArgs(line: String): List<String> {
            val args = ArrayList<String>()
            val value = StringBuilder()
            var quote: Char? = null
            var started = false
            var index = 0
            while (index < line.length) {
                val ch = line[index++]
                when {
                    ch == '\\' && quote != '\'' -> {
                        require(index < line.length) { "末尾反斜杠没有转义字符" }
                        val next = line[index++]
                        if (quote == '"' && next !in charArrayOf('"', '\\', '$', '`')) value.append('\\')
                        value.append(next)
                        started = true
                    }
                    quote != null && ch == quote -> quote = null
                    quote == null && (ch == '\'' || ch == '"') -> { quote = ch; started = true }
                    quote == null && ch.isWhitespace() -> if (started) { args.add(value.toString()); value.clear(); started = false }
                    else -> { value.append(ch); started = true }
                }
            }
            require(quote == null) { "引号未闭合" }
            if (started) args.add(value.toString())
            return args
        }

        fun splitArgs(line: String): List<String> {
            val result = ArrayList<String>()
            val sb = StringBuilder()
            var inQuote = false
            var quoteChar = ' '
            for (ch in line) {
                when {
                    inQuote -> if (ch == quoteChar) inQuote = false else sb.append(ch)
                    ch == '"' || ch == '\'' -> { inQuote = true; quoteChar = ch }
                    ch.isWhitespace() -> if (sb.isNotEmpty()) { result.add(sb.toString()); sb.clear() }
                    else -> sb.append(ch)
                }
            }
            if (sb.isNotEmpty()) result.add(sb.toString())
            return result
        }
    }
}
