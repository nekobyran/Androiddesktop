package io.github.androiddesktop

import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread
import kotlin.random.Random
import org.json.JSONObject

/**
 * Codex unified-exec wire semantics adapted from openai/codex (Apache-2.0),
 * rust-v0.169.0/codex-rs/core/src/unified_exec/process_manager.rs. Processes run only in ASL.
 */
internal object HegimiUnifiedExec {
    fun environmentHint(linux: LinuxEnvironment): String {
        val state = linux.setupState
        val status = when {
            state.stage == LinuxEnvironment.SetupStage.INSTALLING -> "正在安装"
            state.stage == LinuxEnvironment.SetupStage.VERIFYING -> "正在验证"
            !linux.isInstalled() -> "未部署"
            state.result?.success == false -> "验证失败"
            linux.prootPath() == null -> "缺少运行组件"
            else -> return "本轮 ASL 已部署。Android 操作仍使用原生工具，只有需要 Linux 时才用 ASL。"
        }
        return "本轮 ASL $status。不要调用 exec_command、asl_run 或 linux_run，直接使用已允许的 Android 兼容工具。"
    }

    private data class Binding(val session: String, val owner: Thread)
    private val bindings = mutableMapOf<Thread, Binding>()
    private const val MAX_JOBS = 64
    private const val PROTECTED_JOBS = 8
    private val jobs = linkedMapOf<Int, Job>()

    /** A numeric session_id can be reused. Looking up the registration never drains output. */
    fun registration(sessionId: String, processId: Int): String? = synchronized(jobs) {
        jobs[processId]?.takeIf { it.session == sessionId }?.registration
    }

    // Insertion order is recency order. Never displace a running or borrowed process.
    private fun reserve(session: String): Job {
        if (jobs.size >= MAX_JOBS) {
            val oldest = jobs.values.take(jobs.size - PROTECTED_JOBS)
            val victim = oldest.firstOrNull { !it.borrowed && it.finished }
                ?: error("执行会话已满，请先结束未完成进程并读取剩余输出")
            jobs.remove(victim.id)
        }
        var id: Int
        do {
            id = Random.nextInt(1000, 100000)
        } while (id in jobs)
        return Job(session, id).also { jobs[id] = it }
    }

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
        synchronized(jobs) { jobs.remove(job.id, job) }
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
            val caller = synchronized(jobs) {
                val grant = bindings.remove(Thread.currentThread())
                    ?: return "错误：执行工具未绑定已授权的会话"
                if (Looper.myLooper() === Looper.getMainLooper()) return "错误：执行工具不能占用主线程"
                HegimiWaitTools.checkActive(grant.owner)
                require(launch || name == "write_stdin") { "未知的执行工具" }
                val requested = number(args, "yield_time_ms", if (launch) 10000 else 250, 0..300000)
                val tokens = number(args, "max_output_tokens", 10000, 1..65536)
                val chars = if (launch || !args.has("chars")) "" else
                    args.opt("chars") as? String ?: error("chars 必须是字符串，空字符串仅轮询")
                val timeout = if (!launch && chars.isEmpty()) requested.coerceIn(5000, 300000)
                    else requested.coerceIn(250, 30000)
                val job = if (launch) {
                    reserve(grant.session)
                } else {
                    require(args.has("session_id")) { "缺少 session_id" }
                    val id = number(args, "session_id", 0, 1..Int.MAX_VALUE)
                    val existing = jobs[id]?.takeIf { it.session == grant.session }
                        ?: return "错误：当前会话中不存在该执行进程"
                    check(!existing.borrowed) { "已有调用正在读取此进程" }
                    jobs.remove(id)
                    jobs[id] = existing
                    existing
                }
                job.borrowed = true
                active = job
                Exchange(grant.owner, job, chars, timeout, tokens * 4)
            }
            val job = caller.job
            if (launch) {
                HegimiWaitTools.checkActive(caller.owner)
                job.start(linux, args)
            }
            val result = job.exchange(caller.owner, caller.chars, caller.timeout, caller.limit)
            if (!result.has("session_id")) synchronized(jobs) { jobs.remove(job.id, job) }
            return result.put("wall_time_seconds", (SystemClock.elapsedRealtime() - start) / 1000.0).toString()
        } catch (interrupted: InterruptedException) {
            if (launch) active?.let(::abort)
            throw interrupted
        } catch (error: Exception) {
            if (launch) active?.let(::abort)
            return "错误：ASL 执行失败，${error.message}"
        } finally {
            active?.let { job -> synchronized(jobs) { job.borrowed = false } }
        }
    }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    private data class Exchange(val owner: Thread, val job: Job, val chars: String, val timeout: Int, val limit: Int)

    // The collection limit and the per-call display budget are independent. Keep the
    // first half fixed and rotate the last half so long-running commands stay bounded.
    private class Capture {
        private val capacity = 1024 * 1024
        private var buffer = ByteArray(0)
        private var end = 0
        private var total = 0L
        private var newlines = 0L

        fun append(chunk: ByteArray) {
            total += chunk.size
            newlines += chunk.count { it == 10.toByte() }
            if (end + chunk.size > buffer.size && buffer.size < capacity) {
                buffer = buffer.copyOf(minOf(capacity, maxOf(buffer.size * 2, end + chunk.size)))
            }
            var start = 0
            while (start < chunk.size) {
                if (end == capacity) end = capacity / 2
                val count = minOf(chunk.size - start, capacity - end)
                chunk.copyInto(buffer, end, start, start + count)
                start += count
                end += count
            }
        }

        fun drain(limit: Int): JSONObject {
            val tokens = (total + 3) / 4
            val result = JSONObject()
                .put("chunk_id", Random.nextInt(0x1000000).toString(16).padStart(6, '0'))
                .put("original_token_count", tokens)
            if (total <= limit) {
                result.put("output", String(buffer, 0, end, Charsets.UTF_8))
            } else {
                val half = limit / 2
                var head = half
                while (head > 0 && buffer[head].toInt() and 0xc0 == 0x80) head--
                val tail = ByteArray(half)
                val wrapped = if (total > capacity) maxOf(0, half - (end - capacity / 2)) else 0
                if (wrapped > 0) buffer.copyInto(tail, 0, capacity - wrapped, capacity)
                buffer.copyInto(tail, wrapped, end - half + wrapped, end)
                var first = 0
                while (first < half && tail[first].toInt() and 0xc0 == 0x80) first++
                val omitted = total - head - (half - first)
                val lines = newlines + if (buffer[end - 1] == 10.toByte()) 0 else 1
                result.put("output_omitted_bytes", omitted)
                result.put("output", "Warning: truncated output (original token count: $tokens)\n" +
                    "Total output lines: $lines\n\n" + String(buffer, 0, head, Charsets.UTF_8) +
                    "\n... $omitted bytes omitted ...\n" + String(tail, first, half - first, Charsets.UTF_8))
            }
            end = 0
            total = 0
            newlines = 0
            return result
        }
    }

    private class Job(val session: String, val id: Int) {
        val registration = java.util.UUID.randomUUID().toString()
        var borrowed = false // Guarded by jobs, including the interval before exchange starts.
        @Volatile var finished = false
            private set
        private val lock = Object()
        private val output = Capture()
        private var exit: Int? = null
        private var failure: String? = null
        private var cancelled = false
        private var terminating = false
        private var writing = false
        private var process: Process? = null
        private var terminal: TerminalPty.Handle? = null

        fun start(linux: LinuxEnvironment, args: JSONObject) {
            synchronized(lock) { check(!cancelled) { "执行会话已取消" } }
            val cmd = args.opt("cmd") as? String
            require(!cmd.isNullOrBlank()) { "cmd 不能为空" }
            val cwd = if (args.isNull("workdir")) "" else args.opt("workdir") as? String
                ?: error("workdir 必须是字符串")
            require(!args.has("sandbox_permissions") || args.optString("sandbox_permissions") == "use_default") {
                "ASL 执行工具不支持提升权限"
            }
            val shell = if (args.isNull("shell")) "/bin/sh" else args.opt("shell") as? String
                ?: error("shell 必须是字符串")
            require(shell.startsWith("/") || shell in listOf("sh", "bash", "ash", "zsh")) { "请使用 ASL 内的 shell 路径" }
            fun flag(key: String, default: Boolean): Boolean {
                if (args.isNull(key)) return default
                return args.opt(key) as? Boolean ?: error("$key 必须是布尔值")
            }
            val flags = if (flag("login", true)) "-lc" else "-c"
            val directory = if (cwd.isEmpty()) "" else "cd ${quote(if (cwd.startsWith("-")) "./$cwd" else cwd)} && "
            val script = directory + "exec ${quote(shell)} $flags ${quote(cmd)}"
            require(!script.contains('\u0000')) { "命令参数不得包含空字符" }
            val input: InputStream
            val tty = flag("tty", false)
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
                synchronized(lock) {
                    process = child
                    if (cancelled) terminate() else child.outputStream.close()
                }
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
                    val chunk = CharArray(4097)
                    while (true) {
                        var count = reader.read(chunk, 0, chunk.size - 1)
                        if (count < 0) break
                        if (count == 0) continue
                        if (chunk[count - 1].isHighSurrogate()) {
                            val low = reader.read()
                            if (low < 0) throw IOException("输出字符不完整")
                            chunk[count++] = low.toChar()
                        }
                        synchronized(lock) {
                            output.append(String(chunk, 0, count).toByteArray(Charsets.UTF_8))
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
                    finished = !writing
                    lock.notifyAll()
                }
            }
        }

        private fun sendInput(chars: String) {
            check(process != null || terminal != null) { "进程尚未启动" }
            check(!writing) { "上一次输入尚未写完，请先轮询" }
            if (exit != null) return
            val handle = terminal
            if (handle == null) {
                check(chars == "\u0003") { "标准输入已关闭，需要交互请用 tty=true 启动命令" }
                terminate()
                return
            }
            writing = true
            thread(isDaemon = true, name = "hegimi-exec-write-$id") {
                try {
                    val bytes = chars.toByteArray(Charsets.UTF_8)
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = handle.write(if (offset == 0) bytes else bytes.copyOfRange(offset, bytes.size))
                        if (count <= 0) throw IOException("伪终端已关闭")
                        offset += count
                    }
                } catch (error: IOException) {
                    synchronized(lock) {
                        if (!cancelled && exit == null) failure = "写入失败，${error.message}"
                    }
                } finally {
                    synchronized(lock) {
                        writing = false
                        finished = exit != null
                        lock.notifyAll()
                    }
                }
            }
        }

        fun exchange(owner: Thread, chars: String, timeout: Int, limit: Int): JSONObject = synchronized(lock) {
            check(!cancelled) { "执行会话已取消" }
            HegimiWaitTools.checkActive(owner)
            if (chars.isNotEmpty()) sendInput(chars)
            val deadline = SystemClock.elapsedRealtime() + timeout
            while ((exit == null || writing) && failure == null && !cancelled) {
                HegimiWaitTools.checkActive(owner)
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0) break
                lock.wait(minOf(left, 100L))
            }
            HegimiWaitTools.checkActive(owner)
            check(!cancelled) { "执行会话已取消" }
            val result = output.drain(limit)
            failure?.let { result.put("error", it) }
            failure = null
            if (writing) result.put("stdin_pending", true)
            if (exit == null || writing) result.put("session_id", id)
            else result.put("exit_code", exit)
            result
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
