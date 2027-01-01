package io.github.androiddesktop

import org.json.JSONObject
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Like openai/codex core/src/tools/parallel.rs, only opted-in reads can overlap.
 * A serial call drains the preceding readers before it runs on the turn thread.
 */
internal object HegimiParallelTools {
    const val INSTRUCTIONS = "\n相互独立的文件查询、资料读取、延迟和任务等待可在同一轮并行发起。需要先延迟再执行时，请在下一轮发起后续操作。"
    private val reads = setOf("read_file", "list_dir", "grep_files", "clock",
        "files_list", "files_search", "office_info", "media_info",
        "reference_list", "reference_search", "reference_read", "delay", "wait", "wait_agent")
    private const val WIDTH = 4
    private val controls = setOf("send_input", "close_agent", "resume_agent", "interrupt_agent", "send_message", "followup_task")
    fun independent(name: String) = name in reads
    private val pool = Executors.newFixedThreadPool(WIDTH) { task ->
        Thread(task, "hegimi-tool-read").apply { isDaemon = true }
    }
    // A parent waiting for a child must not occupy the worker that child needs.
    private val waiters = Executors.newCachedThreadPool { task ->
        Thread(task, "hegimi-tool-wait").apply { isDaemon = true }
    }

    private fun executor(name: String) = when (name) {
        "delay", "wait", "wait_agent" -> waiters
        else -> pool
    }

    class Call(val id: String, val name: String, val raw: String, val args: JSONObject?) {
        val images = ArrayList<AgentEngine.ImageView>()
    }

    class Stream {
        private val readers = ArrayList<Future<*>>()
        private val agentWaits = ArrayList<Future<*>>()

        fun launch(name: String, action: () -> Unit) {
            val pending = if (name == "wait_agent") agentWaits else readers
            pending.removeAll {
                if (!it.isDone) false else {
                    it.get()
                    true
                }
            }
            pending.add(executor(name).submit(Runnable(action)))
        }

        fun activeReads() = readers.any { !it.isDone } || agentWaits.any { !it.isDone }

        fun drain(before: String) {
            readers.forEach { it.get() }
            readers.clear()
            if (before !in controls) {
                agentWaits.forEach { it.get() }
                agentWaits.clear()
            }
        }

        fun cancel() {
            readers.forEach { it.cancel(true) }
            agentWaits.forEach { it.cancel(true) }
            readers.clear()
            agentWaits.clear()
        }
    }

    private fun active() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    // Authorization and all transcript mutations stay on the owning turn thread.
    fun run(
        calls: List<Call>,
        bus: ShellCommandBus,
        tools: AgentEngine.ExtensionTools?,
        start: (Call) -> Unit,
        serial: (Call) -> String,
        finish: (Call, String) -> Unit,
    ): Boolean {
        var index = 0
        while (index < calls.size) {
            active()
            var end = index
            while (end < calls.size && end - index < WIDTH &&
                calls[end].name in reads && calls[end].args != null) end++
            val controlAfterWait = end > index && calls.getOrNull(end)?.name in controls &&
                (index until end).all { calls[it].name == "wait_agent" }
            if (end - index < 2 && !controlAfterWait) {
                val call = calls[index++]
                start(call)
                val output = serial(call)
                active()
                finish(call, output)
                if (output == AgentEngine.DENIED) return false
                continue
            }

            val pending = ArrayList<Future<String>>()
            try {
                for (i in index until end) {
                    active()
                    val call = calls[i]
                    start(call)
                    val args = checkNotNull(call.args)
                    val native = AgentToolBridge.findTool(call.name) != null
                    if (native && tools?.nativeEnabled(call.name) == false ||
                        !AgentEngine.permitted(tools, call.name, args)) {
                        active()
                        break
                    }
                    val wait = if (call.name == "delay" || call.name == "wait") HegimiWaitTools.takeWait() else null
                    pending.add(executor(call.name).submit<String> {
                        active()
                        if (native) {
                            if (tools?.nativeEnabled(call.name) == false) AgentEngine.DENIED
                            else if (wait != null) wait(call.name, args)
                            else AgentToolBridge.invoke(bus, call.name, args)
                        } else tools?.invoke(call.name, args) ?: "错误：未知工具 ${call.name}"
                    })
                }
                if (controlAfterWait && pending.size == end - index) {
                    val control = calls[end]
                    start(control)
                    val output = serial(control)
                    finish(control, output)
                    if (output == AgentEngine.DENIED) return false
                }
                for (job in pending) {
                    val output = try {
                        job.get()
                    } catch (error: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw error
                    } catch (error: ExecutionException) {
                        throw error.cause ?: error
                    }
                    active()
                    finish(calls[index++], output)
                    if (output == AgentEngine.DENIED) return false
                }
                if (index < end) {
                    finish(calls[index], AgentEngine.DENIED)
                    return false
                }
                if (controlAfterWait) index++
            } finally {
                pending.forEach { it.cancel(true) }
            }
        }
        return true
    }
}
