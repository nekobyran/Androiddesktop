package io.github.androiddesktop

import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/** Persistent local shell for terminal_run. The command channel is never a command's stdin. */
object AgentTerminal {
    private const val OUTPUT_LIMIT = 1024 * 1024
    private const val EXIT_DRAIN_MS = 250L
    private val commands = ReentrantLock(true)
    private val lifecycle = Any()
    @Volatile private var session: Session? = null

    @Volatile var homeDir: File? = null

    val alive: Boolean
        get() = session?.let { CoreProcessLifecycle.isRunning(it.process) } == true

    private class Session(val process: Process) {
        val lock = Object()
        val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
        val text = StringBuilder()
        var omitted = 0L
        var failure: String? = null
        var closed = false
        var cancelled = false
        var exit: Int? = null
        var drainStarted: Long? = null

        init {
            thread(name = "neko-agent-terminal", isDaemon = true) {
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val chunk = CharArray(4096)
                        while (true) {
                            val count = reader.read(chunk)
                            if (count < 0) break
                            synchronized(lock) {
                                text.append(chunk, 0, count)
                                if (text.length > OUTPUT_LIMIT) {
                                    var start = OUTPUT_LIMIT / 2
                                    var end = text.length - OUTPUT_LIMIT / 4
                                    if (text[start].isLowSurrogate()) start--
                                    if (text[end].isLowSurrogate()) end++
                                    text.delete(start, end)
                                    omitted += end - start
                                }
                                lock.notifyAll()
                            }
                        }
                    }
                } catch (e: IOException) {
                    synchronized(lock) { if (!cancelled) failure = "读取命令输出失败，${e.message}" }
                } finally {
                    synchronized(lock) {
                        closed = true
                        if (drainStarted == null) drainStarted = SystemClock.elapsedRealtime()
                        lock.notifyAll()
                    }
                }
            }
            // A grandchild can retain the write end after the shell has exited.
            thread(name = "neko-agent-terminal-exit", isDaemon = true) {
                val code = process.waitFor()
                synchronized(lock) {
                    exit = code
                    if (drainStarted == null) drainStarted = SystemClock.elapsedRealtime()
                    lock.notifyAll()
                }
            }
        }

        fun stop() {
            synchronized(lock) {
                if (cancelled) return
                cancelled = true
                lock.notifyAll()
            }
            // Closing a full pipe may wait behind a blocked writer. Never do it on
            // the UI thread or on the caller that just reached its deadline.
            thread(name = "neko-agent-terminal-close", isDaemon = true) {
                process.destroy()
            }
        }

        fun output(): String {
            if (omitted > 0) {
                var split = OUTPUT_LIMIT / 2
                if (text[split].isLowSurrogate()) split--
                text.insert(split, "\n…省略 $omitted 个字符…\n")
            }
            return text.toString().trimEnd().ifBlank { "(no output)" }
        }
    }

    private fun current(): Session = synchronized(lifecycle) {
        session?.takeIf { CoreProcessLifecycle.isRunning(it.process) } ?: run {
            val home = homeDir ?: File("/")
            val process = ProcessBuilder("/system/bin/sh").apply {
                directory(home)
                redirectErrorStream(true)
                environment().apply {
                    put("PATH", "/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin")
                    put("TERM", "dumb")
                    put("PS1", "")
                    put("HOME", home.absolutePath)
                    put("PWD", home.absolutePath)
                }
            }.start()
            Session(process).also { session = it }
        }
    }

    private fun retire(target: Session) {
        synchronized(lifecycle) { if (session === target) session = null }
        target.stop()
    }

    fun reset() {
        synchronized(lifecycle) { session.also { session = null } }?.stop()
    }

    fun run(command: String, timeoutMs: Long = 120_000): String {
        if (command.isBlank() || '\u0000' in command) return "错误：命令为空或包含空字符"
        if (timeoutMs <= 0) return "错误：超时时间必须大于零"
        val start = SystemClock.elapsedRealtime()
        var active: Session? = null
        var acquired = false
        try {
            acquired = commands.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
            if (!acquired) return "错误：等待终端超时，未执行命令"
            if (Thread.interrupted()) throw InterruptedException()
            if (SystemClock.elapsedRealtime() - start >= timeoutMs) return "错误：等待终端超时，未执行命令"
            val shell = current()
            active = shell
            val marker = "__NEKO_EXIT_${UUID.randomUUID()}__"
            val quoted = command.replace("'", "'\\''")
            val script = "command eval '$quoted' </dev/null\ncommand printf '$marker%d\\n' \"$?\"\n"
            synchronized(shell.lock) {
                if (shell.cancelled) return "错误：终端已重置，未执行命令"
                if (Thread.interrupted()) throw InterruptedException()
                if (SystemClock.elapsedRealtime() - start >= timeoutMs) return "错误：启动终端超时，未执行命令"
                shell.text.setLength(0)
                shell.omitted = 0
            }
            thread(name = "neko-agent-terminal-write", isDaemon = true) {
                try {
                    shell.writer.write(script)
                    shell.writer.flush()
                } catch (e: IOException) {
                    synchronized(shell.lock) {
                        shell.failure = "写入命令失败，${e.message}"
                        shell.lock.notifyAll()
                    }
                }
            }
            var reusable = false
            val result = synchronized(shell.lock) {
                var code: Int? = null
                var error: String? = null
                var searchFrom = 0
                while (true) {
                    if (Thread.interrupted()) throw InterruptedException()
                    if (shell.cancelled) {
                        error = "终端已重置"
                        break
                    }
                    val index = shell.text.indexOf(marker, searchFrom)
                    if (index >= 0) {
                        val end = shell.text.indexOf("\n", index)
                        if (end >= 0) {
                            code = shell.text.substring(index + marker.length, end).toIntOrNull()
                            if (code == null) {
                                // Shell tracing can print the printf format before the actual status.
                                searchFrom = end + 1
                                continue
                            }
                            shell.text.setLength(index)
                            reusable = !shell.closed && shell.exit == null
                            break
                        }
                    }
                    searchFrom = (shell.text.length - marker.length - 16).coerceIn(0, OUTPUT_LIMIT / 2)
                    val now = SystemClock.elapsedRealtime()
                    val left = timeoutMs - (now - start)
                    val drain = shell.drainStarted?.let { EXIT_DRAIN_MS - (now - it) }
                    if (shell.failure != null) {
                        error = shell.failure
                        break
                    }
                    if (drain != null && (shell.closed && shell.exit != null || drain <= 0 || left <= 0)) {
                        code = shell.exit
                        if (code == null) error = "输出已关闭，未取得退出码，会话已重置"
                        break
                    }
                    if (left <= 0) {
                        error = "命令超时（${timeoutMs}ms），会话已重置"
                        break
                    }
                    shell.lock.wait(if (drain == null) left else minOf(left, drain))
                }
                val output = shell.output()
                when {
                    error != null -> "错误：$error\n$output"
                    code == 0 -> output
                    else -> "错误(exit=$code)：$output"
                }
            }
            if (!reusable) retire(shell)
            return result
        } catch (e: InterruptedException) {
            active?.let(::retire)
            Thread.currentThread().interrupt()
            return if (active == null) "错误：等待终端已中断，未执行命令" else "错误：命令已中断，会话已重置"
        } catch (e: IOException) {
            return "错误：无法启动 shell 会话，${e.message}"
        } finally {
            if (acquired) commands.unlock()
        }
    }
}
