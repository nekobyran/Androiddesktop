package io.github.androiddesktop

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Writer

/**
 * 需求 18/19：Agent 使用的常驻 shell 会话。
 *
 * 与 UI 终端共用同一套命令语义，区别只在输入输出走管道而不是 pty：
 * stdin 常开，因此 `cd`、`export`、`alias` 这类状态会在后续命令里继续生效，
 * Agent 可以像人一样「先进入目录，再执行命令」，而不是每条命令各自重启 shell。
 *
 * 命令结束用 `echo "__NEKO_EXIT__$?"` 收尾，读线程以该标记判定本次输出结束。
 */
object AgentTerminal {

    private const val EXIT_MARK = "__NEKO_EXIT__"

    private var process: Process? = null
    private var writer: Writer? = null
    private var readerThread: Thread? = null
    private val lock = Object()
    private class OutputBuffer {
        val lock = Object()
        val text = StringBuilder()
    }
    private var outputBuffer: OutputBuffer? = null

    /** 会话的初始工作目录；由 [ShellCommandBus] 注入应用的 home 目录。 */
    @Volatile
    var homeDir: java.io.File? = null

    /** 会话是否仍存活。 */
    val alive: Boolean
        get() = process?.let { CoreProcessLifecycle.isRunning(it) } == true

    private fun start(): Boolean {
        val home = homeDir ?: java.io.File("/")
        val p = runCatching {
            ProcessBuilder("/system/bin/sh").apply {
                directory(home)
                redirectErrorStream(true)
                environment().apply {
                    put("PATH", "/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin")
                    put("TERM", "dumb")
                    put("PS1", "")
                    // 不注入 HOME 时子 shell 里 `cd ~`、`cd` 都会落到 `/cache` 之类不可写的目录。
                    put("HOME", home.absolutePath)
                    put("PWD", home.absolutePath)
                }
            }.start()
        }.getOrNull() ?: return false
        process = p
        writer = p.outputStream.bufferedWriter()
        val output = OutputBuffer()
        outputBuffer = output
        val reader = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
        readerThread = Thread({
            val chunk = CharArray(4096)
            while (true) {
                val n = runCatching { reader.read(chunk) }.getOrDefault(-1)
                if (n <= 0) break
                synchronized(output.lock) {
                    output.text.append(chunk, 0, n)
                    output.lock.notifyAll()
                }
            }
            synchronized(output.lock) {
                output.text.append("\n$EXIT_MARK-1\n")
                output.lock.notifyAll()
            }
        }, "neko-agent-terminal").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun ensureStarted(): Boolean = alive || start()

    /** 重启会话（清掉 cd / 环境变量残留）。 */
    fun reset() {
        synchronized(lock) {
            runCatching { process?.destroy() }
            runCatching { writer?.close() }
            process = null
            writer = null
            readerThread = null
            outputBuffer = null
        }
    }

    /**
     * 在常驻会话里执行一条命令，返回去掉回显后的输出（含退出码）。
     * 超时或调用线程中断后关闭当前会话，下次调用创建新会话。
     */
    fun run(command: String, timeoutMs: Long = 120_000): String {
        synchronized(lock) {
            if (Thread.currentThread().isInterrupted) {
                reset()
                return "错误：命令已中断，会话已重置"
            }
            if (!ensureStarted()) return "错误：无法启动 shell 会话"
            val out = writer ?: return "错误：shell 会话不可写"
            val output = outputBuffer ?: return "错误：shell 会话不可读"
            synchronized(output.lock) { output.text.setLength(0) }
            val script = buildString {
                append(command).append('\n')
                // $? 必须紧跟命令取值，否则会被下一句覆盖。
                append("echo \"").append(EXIT_MARK).append("$?\"\n")
            }
            runCatching { out.write(script); out.flush() }.getOrElse {
                reset()
                return "错误：写入 shell 失败 ${it.message}"
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val text: String
            var exitCode: Int? = null
            var timedOut = false
            var interrupted = false
            synchronized(output.lock) {
                while (true) {
                    val idx = output.text.indexOf(EXIT_MARK)
                    if (idx >= 0) {
                        val lineEnd = output.text.indexOf("\n", idx)
                        if (lineEnd > 0) {
                            text = output.text.substring(0, idx)
                            exitCode = output.text.substring(idx + EXIT_MARK.length, lineEnd).trim().toIntOrNull()
                            break
                        }
                    }
                    val wait = deadline - System.currentTimeMillis()
                    if (wait <= 0) {
                        text = output.text.toString()
                        timedOut = true
                        break
                    }
                    try {
                        output.lock.wait(minOf(wait, 200L))
                    } catch (_: InterruptedException) {
                        text = output.text.toString()
                        interrupted = true
                        break
                    }
                }
            }
            if (timedOut || interrupted) reset()
            if (interrupted) Thread.currentThread().interrupt()
            val result = text.trimEnd().ifBlank { "(no output)" }
            return when (val code = exitCode) {
                null -> when {
                    interrupted -> "错误：命令已中断，会话已重置\n$result"
                    timedOut -> "错误：超时 ${timeoutMs / 1000}s，会话已重置\n$result"
                    else -> "错误：未取得退出码\n$result"
                }
                0 -> result
                else -> "错误(exit=$code)：$result"
            }
        }
    }
}
