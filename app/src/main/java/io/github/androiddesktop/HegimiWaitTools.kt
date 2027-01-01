package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONObject

internal object HegimiWaitTools {
    const val ID = "official-wait-tools"
    const val MAX_MS = 3_600_000L

    fun clock(): String {
        val now = Date()
        val local = TimeZone.getDefault()
        fun format(zone: TimeZone, pattern: String): String =
            SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = zone }.format(now)
        return JSONObject()
            .put("current_time", format(TimeZone.getTimeZone("UTC"), "yyyy-MM-dd HH:mm:ss 'UTC'"))
            .put("local_time", format(local, "yyyy-MM-dd HH:mm:ss Z"))
            .put("timezone", local.id)
            .put("unix_ms", now.time)
            .toString()
    }

    // A null lookup means unknown. A known session with no worker is idle.
    data class Task(val worker: Thread?)

    private data class Binding(val owner: Thread, val resolve: (String) -> Task?)
    private val binding = ThreadLocal<Binding>()

    /** Bind on the actual tool thread, including Codex app-server pool workers. */
    fun bindTasks(owner: Thread = Thread.currentThread(), resolve: (String) -> Task?) {
        binding.set(Binding(owner, resolve))
    }

    fun takeWait(): (String, JSONObject) -> String {
        val context = binding.get()
        binding.remove()
        return { name, args ->
            if (context != null) binding.set(context)
            invoke(name, args)
        }
    }

    fun checkActive(owner: Thread) {
        if (Thread.currentThread().isInterrupted || owner.isInterrupted || !owner.isAlive) {
            throw InterruptedException("等待已取消")
        }
    }

    private fun millis(args: JSONObject, key: String): Long? {
        val value = args.opt(key) as? Number ?: return null
        val ms = value.toLong()
        return ms.takeIf { it in 0L..MAX_MS && value.toDouble() == it.toDouble() }
    }

    fun invoke(name: String, args: JSONObject): String {
        val context = binding.get()
        binding.remove()
        if (Looper.myLooper() === Looper.getMainLooper()) return "错误：等待工具只能在工作线程调用"
        val owner = context?.owner ?: Thread.currentThread()
        checkActive(owner)
        val start = SystemClock.elapsedRealtime()
        if (name == "delay") {
            val duration = millis(args, "duration_ms") ?: return "错误：duration_ms 必须是 0 至 $MAX_MS 的整数"
            if (owner === Thread.currentThread()) Thread.sleep(duration)
            else while (true) {
                checkActive(owner)
                val left = duration - (SystemClock.elapsedRealtime() - start)
                if (left <= 0) break
                owner.join(minOf(left, 100L))
            }
            checkActive(owner)
            return JSONObject().put("status", "completed")
                .put("elapsed_ms", SystemClock.elapsedRealtime() - start).toString()
        }

        val id = (args.opt("task_id") as? String)?.trim().orEmpty()
        if (id.isEmpty()) return "错误：请提供目标会话 task_id"
        val timeout = if (!args.has("timeout_ms")) 30_000L else
            millis(args, "timeout_ms") ?: return "错误：timeout_ms 必须是 0 至 $MAX_MS 的整数"
        val resolve = context?.resolve ?: return "错误：当前轮次没有任务查询接口"
        val snapshot = FutureTask<Task?> { resolve(id) }
        if (!Handler(Looper.getMainLooper()).post(snapshot)) return "错误：无法查询任务状态"
        var task: Task?
        try {
            val lookupLimit = if (timeout == 0L) 5_000L else timeout
            while (true) {
                checkActive(owner)
                val left = lookupLimit - (SystemClock.elapsedRealtime() - start)
                if (left <= 0 && !snapshot.isDone) return "错误：查询任务状态超时"
                try {
                    task = snapshot.get(minOf(left, 100L), TimeUnit.MILLISECONDS)
                    break
                } catch (_: TimeoutException) {
                    checkActive(owner)
                }
            }
        } finally {
            snapshot.cancel(false)
        }

        // Like openai/codex multi_agents/wait.rs, a timeout only ends the wait.
        // Capture one turn, never follow a replacement worker for the same session.
        val worker = task?.worker
        if ((worker === owner || worker === Thread.currentThread()) && timeout > 0) return "错误：不能等待当前任务自身结束"
        while (worker != null && worker.isAlive) {
            checkActive(owner)
            val left = timeout - (SystemClock.elapsedRealtime() - start)
            if (left <= 0) break
            // A pooled Codex tool is not interrupted directly when its turn stops.
            worker.join(if (owner === Thread.currentThread()) left else minOf(left, 100L))
        }
        checkActive(owner)
        val running = worker?.isAlive == true
        val status = when {
            task == null -> "not_found"
            running -> "running"
            else -> "finished"
        }
        return JSONObject().put("task_id", id).put("status", status)
            .put("finished", if (task == null) JSONObject.NULL else !running)
            .put("timed_out", running && timeout > 0)
            .put("elapsed_ms", SystemClock.elapsedRealtime() - start).toString()
    }
}
