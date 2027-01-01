package io.github.androiddesktop

import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Codex unified-exec wire semantics adapted from openai/codex (Apache-2.0),
 * codex-rs/core/src/tools/handlers/unified_exec.rs. Processes run only in ASL.
 */
internal object HegimiUnifiedExec {
    private data class Binding(val session: String, val owner: Thread)
    private val bindings = mutableMapOf<Thread, Binding>()
    private val nextId = AtomicInteger(1)
    private val jobs = mutableMapOf<Int, Job>()

    /** One authorization, one call, on the thread actually invoking the tool. */
    fun bind(sessionId: String, owner: Thread? = null) {
        require(sessionId.isNotBlank())
        val worker = Thread.currentThread()
        synchronized(jobs) { bindings[worker] = Binding(sessionId, owner ?: worker) }
    }

    fun closeSession(sessionId: String) = closeMatching(sessionId)
    fun closeAll() = closeMatching(null)

    private fun closeMatching(sessionId: String?) {
        val removed = synchronized(jobs) {
            bindings.values.removeAll { sessionId == null || it.session == sessionId }
            jobs.values.filter { sessionId == null || it.session == sessionId }
                .also { list -> list.forEach { jobs.remove(it.id) } }
        }
        removed.forEach { it.cancel() }
    }

    private fun abort(job: Job) {
        synchronized(jobs) { jobs.remove(job.id) }
        job.cancel()
    }

    private fun number(args: JSONObject, key: String, default: Int, range: IntRange): Int {
        if (!args.has(key)) return default
        val value = args.opt(key) as? Number
        require(value != null && value.toInt() in range && value.toDouble() == value.toInt().toDouble()) {
            "$key 必须是 ${range.first} 到 ${range.last} 之间的整数"
        }
        return value.toInt()
    }

    fun invoke(linux: LinuxEnvironment, name: String, args: JSONObject): String {
        val start = SystemClock.elapsedRealtime()
        val launch = name == "exec_command"
        var active: Job? = null
        try {
            // Cleanup must revoke pending grants as well as processes. Register the
            // job under the same lock so a closed session cannot launch it later.
            val caller = synchronized(jobs) {
                val grant = bindings.remove(Thread.currentThread())
                    ?: return "错误：执行工具未绑定已授权的会话"
                if (Looper.myLooper() === Looper.getMainLooper()) return "错误：执行工具不能占用主线程"
                HegimiWaitTools.checkActive(grant.owner)
                if (launch) {
                    require(jobs.size < 64) { "执行会话已满，请先结束未完成进程并读取剩余输出" }
                    val created = Job(grant.session, nextId.getAndIncrement())
                    jobs[created.id] = created
                    active = created
                }
                grant
            }
            val timeout = number(args, "yield_time_ms", if (launch) 10000 else 1000, 0..300000)
            val tokens = number(args, "max_output_tokens", 10000, 1..65536)
            val chars = if (launch) "" else {
                args.opt("chars") as? String ?: return "错误：chars 必须是字符串，空字符串仅轮询"
            }
            val job = if (launch) {
                val created = checkNotNull(active)
                HegimiWaitTools.checkActive(caller.owner)
                created.start(linux, args)
                created
            } else {
                val id = number(args, "session_id", 0, 1..Int.MAX_VALUE)
                synchronized(jobs) { jobs[id]?.takeIf { it.session == caller.session } }
                    ?: return "错误：当前会话中不存在该执行进程"
            }
            active = job
            val result = job.exchange(caller.owner, chars, timeout, tokens * 4)
            if (!result.has("session_id")) synchronized(jobs) { jobs.remove(job.id) }
            return result.put("wall_time_seconds", (SystemClock.elapsedRealtime() - start) / 1000.0).toString()
        } catch (interrupted: InterruptedException) {
            active?.let(::abort)
            throw interrupted
        } catch (error: Exception) {
            if (launch) active?.let(::abort)
            return "错误：ASL 执行失败，${error.message}"
        }
    }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    private class Job(val session: String, val id: Int) {
        private val lock = Object()
        private val output = StringBuilder()
        private var discarded = 0L
        private var exit: Int? = null
        private var failure: String? = null
        private var cancelled = false
        private var terminating = false
        private var writing = false
        private var reading = false
        private var process: Process? = null
        private var terminal: TerminalPty.Handle? = null

        fun start(linux: LinuxEnvironment, args: JSONObject) {
            synchronized(lock) { check(!cancelled) { "执行会话已取消" } }
            val cmd = args.opt("cmd") as? String
            require(!cmd.isNullOrBlank()) { "cmd 不能为空" }
            val cwd = args.optString("workdir")
            require(!args.has("sandbox_permissions") || args.optString("sandbox_permissions") == "use_default") {
                "ASL 执行工具不支持提升权限"
            }
            val shell = args.optString("shell", "/bin/sh")
            require(shell.startsWith("/") || shell in listOf("sh", "bash", "ash", "zsh")) { "请使用 ASL 内的 shell 路径" }
            val flags = if (args.optBoolean("login", false)) "-lc" else "-c"
            val directory = if (cwd.isEmpty()) "" else "cd ${quote(if (cwd.startsWith("-")) "./$cwd" else cwd)} && "
            val script = directory + "exec ${quote(shell)} $flags ${quote(cmd)}"
            require(!script.contains('\u0000')) { "命令参数不得包含空字符" }
            val input: InputStream
            val tty = args.optBoolean("tty", false)
            if (tty) {
                val container = linux.interactiveShell() ?: error("ASL 环境未就绪")
                val argv = container.argv.takeWhile { it != container.shellPath } + listOf("/bin/sh", "-c", script)
                val env = container.env + mapOf("HOME" to "/root", "PWD" to "/root", "TERM" to "xterm-256color",
                    "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
                val handle = TerminalPty.open(argv, linux.homeDir().absolutePath, env, 100, 30)
                    ?: error(TerminalPty.lastError ?: "无法打开 ASL 伪终端")
                synchronized(lock) { terminal = handle }
                input = object : InputStream() {
                    override fun read(): Int {
                        val one = ByteArray(1)
                        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
                    }

                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        if (length == 0) return 0
                        val buffer = if (length == bytes.size) bytes else ByteArray(length)
                        val count = handle.read(buffer)
                        if (count <= 0) return -1
                        if (buffer !== bytes) buffer.copyInto(bytes, offset, 0, count)
                        return count
                    }
                }
            } else {
                val child = linux.startCommand(script)
                synchronized(lock) { process = child }
                input = child.inputStream
            }
            synchronized(lock) {
                if (cancelled) terminate()
            }
            thread(isDaemon = true, name = "hegimi-exec-read-$id") { pump(input) }
        }

        private fun pump(input: InputStream) {
            try {
                input.reader(Charsets.UTF_8).use { reader ->
                    val chunk = CharArray(4096)
                    while (true) {
                        val count = reader.read(chunk)
                        if (count < 0) break
                        synchronized(lock) {
                            output.append(chunk, 0, count)
                            if (output.length > 262144) {
                                var trim = output.length - 196608
                                if (output[trim].isLowSurrogate()) trim++
                                discarded += trim
                                output.delete(0, trim)
                            }
                            lock.notifyAll()
                        }
                    }
                }
            } catch (error: IOException) {
                synchronized(lock) {
                    if (!cancelled) {
                        failure = "读取输出失败，${error.message}"
                        terminate()
                    }
                }
            } finally {
                val code = process?.waitFor() ?: terminal!!.waitExit()
                synchronized(lock) {
                    terminal?.close()
                    exit = code
                    lock.notifyAll()
                }
            }
        }

        private fun sendInput(chars: String) {
            check(process != null || terminal != null) { "进程尚未启动" }
            check(!writing) { "上一次输入尚未写完，请先轮询" }
            check(exit == null) { "进程已退出，请传空字符串读取剩余输出" }
            writing = true
            thread(isDaemon = true, name = "hegimi-exec-write-$id") {
                try {
                    val bytes = chars.toByteArray(Charsets.UTF_8)
                    val handle = terminal
                    if (handle != null) {
                        var offset = 0
                        while (offset < bytes.size) {
                            val count = handle.write(if (offset == 0) bytes else bytes.copyOfRange(offset, bytes.size))
                            if (count <= 0) throw IOException("伪终端已关闭")
                            offset += count
                        }
                    } else {
                        val stdin = process!!.outputStream
                        stdin.write(bytes)
                        stdin.flush()
                    }
                } catch (error: IOException) {
                    synchronized(lock) { failure = "写入失败，${error.message}" }
                } finally {
                    synchronized(lock) {
                        writing = false
                        lock.notifyAll()
                    }
                }
            }
        }

        fun exchange(owner: Thread, chars: String, timeout: Int, limit: Int): JSONObject = synchronized(lock) {
            check(!reading) { "已有调用正在读取此进程" }
            check(!cancelled) { "执行会话已取消" }
            HegimiWaitTools.checkActive(owner)
            reading = true
            try {
                if (chars.isNotEmpty()) sendInput(chars)
                val deadline = SystemClock.elapsedRealtime() + timeout
                while (exit == null && failure == null && output.length < limit && !cancelled) {
                    HegimiWaitTools.checkActive(owner)
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left <= 0) break
                    lock.wait(minOf(left, 100L))
                }
                HegimiWaitTools.checkActive(owner)
                check(!cancelled) { "执行会话已取消" }
                var end = minOf(output.length, limit)
                if (end > 0 && output[end - 1].isHighSurrogate()) end--
                val result = JSONObject().put("output", output.substring(0, end))
                output.delete(0, end)
                if (discarded > 0) result.put("discarded_chars", discarded)
                discarded = 0
                failure?.let { result.put("error", it) }
                failure = null
                if (exit != null && output.isEmpty() && !writing) result.put("exit_code", exit)
                if (output.isNotEmpty()) result.put("more_output", true)
                if (writing) result.put("stdin_pending", true)
                if (exit == null || output.isNotEmpty() || writing) result.put("session_id", id)
                result
            } finally {
                reading = false
            }
        }

        fun cancel() = synchronized(lock) {
            if (!cancelled) {
                cancelled = true
                if (exit == null) terminate()
                lock.notifyAll()
            }
        }

        private fun terminate() {
            if (terminating || (terminal == null && process == null)) return
            terminating = true
            terminal?.let { handle ->
                android.os.Process.killProcess(handle.pid)
                handle.close()
            }
            process?.let { child ->
                thread(isDaemon = true, name = "hegimi-exec-close-$id") { child.destroy() }
            }
        }
    }
}
