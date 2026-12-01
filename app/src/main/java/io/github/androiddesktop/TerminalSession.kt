package io.github.androiddesktop

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 本地 Shell 会话（需求 18）。
 *
 * 交互会话优先走 **pty**（[TerminalPty]，Rust `forkpty`）：
 *  - 子进程拿到真正的控制终端，于是 `top` / `vi` / `less` 能进入备用屏、读单键、
 *    查询行列数；按键以原始字节直接写入 master fd，方向键 / Ctrl+C / Esc 都是真信号。
 *  - 已安装 proot 容器时，pty 子进程直接 exec `proot … /bin/sh -i`，TUI 在容器内跑。
 *  - pty 不可用时降级为旧的 [ProcessBuilder] 管道（行输入、无终端语义），并在首行明说。
 *
 * [runOnce] 保持一次性命令走管道（带超时），非交互路径不引入 pty。
 */
class TerminalSession(
    context: Context,
    private val onOutput: (String) -> Unit,
    private val onExit: (Int) -> Unit = {},
    var appearance: TerminalAppearance = TerminalAppearance(),
    /** pty 原始字节输出；ANSI 序列必须按字节喂给终端网格，跨块 UTF-8 才不会碎。 */
    private val onOutputBytes: ((ByteArray) -> Unit)? = null,
    /** 已安装容器时传入，pty 会进容器内的 /bin/sh。 */
    private val linux: LinuxEnvironment? = null,
    /** 子进程（全屏 TUI）接管终端时回调 true，回到 shell 时 false。 */
    private val onForegroundChanged: ((Boolean) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private var process: Process? = null
    private var pty: TerminalPty.Handle? = null
    private var readerThread: Thread? = null
    private var alive = false
    private var cols = 80
    private var rows = 24
    @Volatile
    private var childForeground = false

    /** 本次会话是否跑在 pty 上（管道降级时为 false）。 */
    val usingPty: Boolean
        get() = pty != null

    /** pty 打不开的原因（降级提示用）。 */
    var ptyError: String? = null
        private set

    /** 终端输出展示字号（sp）。 */
    fun fontSize(): Float = appearance.normalizedFontSize

    /** 应用私有 HOME 目录，作为 shell 默认工作目录。 */
    fun homeDir(): File = File(appContext.filesDir, "home").apply { mkdirs() }

    /**
     * 需求 18「遵循 Bash 命令规范」：按 bash → ash → sh 顺序探测，
     * 都没有时回退 Android 自带的 /system/bin/sh（mksh，POSIX 兼容）。
     */
    private fun shellBinary(): String =
        listOf("/system/bin/bash", "/system/bin/ash", "/system/bin/sh")
            .firstOrNull { File(it).canExecute() } ?: "/system/bin/sh"

    /** bash 用 `--noprofile --norc -i`，其它 POSIX shell 用 `-i`。 */
    private fun interactiveArgv(): List<String> {
        val shell = shellBinary()
        return if (shell.endsWith("bash")) {
            listOf(shell, "--noprofile", "--norc", "-i")
        } else {
            listOf(shell, "-i")
        }
    }

    fun isRunning(): Boolean = alive && (pty != null || process?.let { CoreProcessLifecycle.isRunning(it) } == true)

    /** 启动常驻交互会话：pty 优先，失败降级管道。 */
    @Synchronized
    fun start(): Boolean {
        if (isRunning()) return true
        if (startPty()) return true
        onOutput("[neko] pty 不可用，回退管道模式：${ptyError ?: "未知原因"}\n")
        return startPipe()
    }

    /**
     * 交互 shell 的终端环境变量（TUI 程序靠 TERM / 行列数决定画法）。
     * pty 子进程走 execve，环境是整份传入的，所以从当前进程继承一份再覆盖。
     */
    private fun terminalEnv(): LinkedHashMap<String, String> =
        LinkedHashMap<String, String>(System.getenv()).apply {
            put("HOME", homeDir().absolutePath)
            put("TMPDIR", appContext.cacheDir.absolutePath)
            put("PATH", "/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin")
            put("TERM", "xterm-256color")
            put("COLORTERM", "truecolor")
            put("COLUMNS", cols.toString())
            put("LINES", rows.toString())
            put("LANG", "C.UTF-8")
            put("PS1", "\\u@\\h:\\w\\$ ")
            put("SHELL", shellBinary())
        }

    private fun startPty(): Boolean {
        val env = terminalEnv()
        val container = linux?.interactiveShell()
        val argv = if (container != null) {
            env.putAll(container.env)
            // 容器里必须用 Linux 的 PATH/HOME：继续沿用 Android 的 PATH 会让
            // ls / tar / wget 全部 not found，HOME 指向宿主路径则 `cd ~` 直接失败。
            env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            env["HOME"] = "/root"
            env["PWD"] = "/root"
            env["TERM"] = "xterm-256color"
            container.argv
        } else {
            interactiveArgv()
        }
        val handle = TerminalPty.open(argv, homeDir().absolutePath, env, cols, rows)
        if (handle == null) {
            ptyError = TerminalPty.lastError
            return false
        }
        pty = handle
        alive = true
        readerThread = Thread({ pumpPty(handle, container?.shellPath) }, "neko-terminal-pty").apply {
            isDaemon = true
            start()
        }
        val where = container?.let { "proot 容器 ${it.shellPath}" } ?: shellBinary()
        onOutput("[neko] pty 已连接（$where，${cols}x${rows}，TERM=xterm-256color）\n")
        return true
    }

    private fun pumpPty(handle: TerminalPty.Handle, containerShellPath: String?) {
        val buffer = ByteArray(8192)
        var shellGroup = 0
        while (true) {
            val read = handle.read(buffer)
            if (read <= 0) break
            val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
            onOutputBytes?.invoke(chunk) ?: onOutput(String(chunk, Charsets.UTF_8))
            shellGroup = refreshForeground(handle, containerShellPath, shellGroup)
        }
        val code = handle.waitExit()
        handle.close()
        if (pty === handle) pty = null
        alive = false
        childForeground = false
        onForegroundChanged?.invoke(false)
        onExit(code)
        onOutput("\n[neko] Shell 会话结束（exit=$code）\n")
    }

    /**
     * pty 前台进程组不是 shell 本身 → 有子进程（top/vi/less）正在独占终端。
     *
     * PRoot 会让交互 shell 成为 pty 的直接子进程组，因此不能只比较 [TerminalPty.Handle.pid]。
     * /proc/<pid>/stat 的字段 2 是括号内的 comm，字段 4 是 ppid（从最后一个 ')' 后解析）；
     * 仅当选中 shell 的 comm 与 ppid=PRoot pid 同时匹配时，缓存这个 shell 进程组。
     */
    private fun refreshForeground(
        handle: TerminalPty.Handle,
        containerShellPath: String?,
        cachedShellGroup: Int,
    ): Int {
        val pgrp = handle.foregroundPgrp()
        val shellGroup = cachedShellGroup.takeIf { it > 0 }
            ?: detectContainerShellGroup(handle, pgrp, containerShellPath)
        val busy = pgrp > 0 && pgrp != handle.pid && pgrp != shellGroup
        if (busy != childForeground) {
            childForeground = busy
            onForegroundChanged?.invoke(busy)
        }
        return shellGroup
    }

    private fun detectContainerShellGroup(
        handle: TerminalPty.Handle,
        pgrp: Int,
        shellPath: String?,
    ): Int {
        if (shellPath.isNullOrBlank() || pgrp <= 0 || pgrp == handle.pid) return 0
        val stat = runCatching { File("/proc/$pgrp/stat").readText() }.getOrNull() ?: return 0
        val open = stat.indexOf('(')
        val close = stat.lastIndexOf(')')
        if (open < 0 || close <= open) return 0
        val comm = stat.substring(open + 1, close)
        val ppid = stat.substring(close + 1).trim().split(' ').getOrNull(1)?.toIntOrNull() ?: return 0
        if (ppid != handle.pid) return 0
        val shell = shellPath.substringAfterLast('/')
        val isShell = comm == shell || (shell == "sh" && comm == "ash")
        return if (isShell) pgrp else 0
    }

    private fun startPipe(): Boolean = runCatching {
        val builder = ProcessBuilder(shellBinary())
        builder.directory(homeDir())
        builder.redirectErrorStream(true)
        builder.environment().apply {
            put("HOME", homeDir().absolutePath)
            put("TMPDIR", appContext.cacheDir.absolutePath)
            put("PATH", "/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin")
            put("PS1", "\\u@\\h:\\w\\$ ")
            put("LANG", "C.UTF-8")
        }
        val proc = builder.start()
        process = proc
        alive = true
        readerThread = Thread({ pumpOutput(proc) }, "neko-terminal-reader").apply {
            isDaemon = true
            start()
        }
        onOutput("[neko] 管道 Shell 已启动（${shellBinary()}，工作目录 ${homeDir().absolutePath}）\n")
        true
    }.getOrElse {
        alive = false
        onOutput("[neko] 启动 Shell 失败：${it.message}\n")
        false
    }

    private fun pumpOutput(proc: Process) {
        val buffer = ByteArray(4096)
        runCatching {
            proc.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val text = String(buffer, 0, read, Charsets.UTF_8)
                    onOutput(text)
                }
            }
        }
        val code = runCatching { proc.waitFor() }.getOrDefault(-1)
        alive = false
        onExit(code)
        onOutput("\n[neko] Shell 会话结束（exit=$code）\n")
    }

    /** 向常驻会话写入一行命令（pty 下等同敲回车）。 */
    @Synchronized
    fun execute(line: String): Boolean {
        if (!start()) return false
        return write((line + "\r").toByteArray(Charsets.UTF_8))
    }

    /** 原始字节写入：pty 直接进 master fd，管道写 stdin。 */
    @Synchronized
    fun write(bytes: ByteArray): Boolean {
        val handle = pty
        if (handle != null) return handle.write(bytes) >= 0
        val proc = process ?: return false
        return runCatching {
            proc.outputStream.write(bytes)
            proc.outputStream.flush()
            true
        }.getOrElse {
            onOutput("[neko] 写入命令失败：${it.message}\n")
            false
        }
    }

    /** 同步终端行列数（pty 会收到 SIGWINCH，TUI 立即重排）。 */
    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        if (newCols <= 0 || newRows <= 0) return
        if (newCols == cols && newRows == rows) return
        cols = newCols
        rows = newRows
        pty?.resize(cols, rows)
    }

    /** 一次性执行命令（带超时），返回合并后的输出。 */
    fun runOnce(
        command: String,
        timeoutMs: Long = 15_000,
        workDir: File? = null,
        extraEnv: Map<String, String> = emptyMap(),
    ): ShellCommandResult = runOnce(listOf(shellBinary(), "-c", command), timeoutMs, workDir, extraEnv)

    fun runOnce(
        argv: List<String>,
        timeoutMs: Long = 15_000,
        workDir: File? = null,
        extraEnv: Map<String, String> = emptyMap(),
    ): ShellCommandResult {
        val builder = ProcessBuilder(argv)
        val dir = workDir?.takeIf { it.isDirectory } ?: homeDir()
        builder.directory(dir)
        builder.redirectErrorStream(true)
        builder.environment().apply {
            put("HOME", homeDir().absolutePath)
            put("PWD", dir.absolutePath)
            put("TMPDIR", appContext.cacheDir.absolutePath)
            put("PATH", "/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin")
            putAll(extraEnv)
        }
        return runCatching {
            val proc = builder.start()
            val output = StringBuilder()
            val reader = Thread({
                runCatching {
                    proc.inputStream.bufferedReader().use { r -> output.append(r.readText()) }
                }
            }, "neko-terminal-once").apply { isDaemon = true; start() }
            val finished = CoreProcessLifecycle.waitForExit(proc, timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { proc.destroy() }
                reader.join(500)
                return ShellCommandResult(false, output.toString() + "\n[neko] 命令超时（${timeoutMs}ms）", 124)
            }
            reader.join(2_000)
            val code = proc.exitValue()
            ShellCommandResult(code == 0, output.toString(), code)
        }.getOrElse {
            ShellCommandResult(false, "[neko] 执行失败：${it.message}", 1)
        }
    }

    @Synchronized
    fun close() {
        alive = false
        // pty：先写 exit 让 shell 正常退出，再关 master fd（挂在里面的 TUI 会收到 SIGHUP）。
        runCatching { pty?.write("exit\r".toByteArray()) }
        runCatching { pty?.close() }
        pty = null
        runCatching { process?.outputStream?.write("exit\n".toByteArray()) }
        runCatching { process?.outputStream?.flush() }
        runCatching { process?.destroy() }
        process = null
        readerThread = null
    }
}
