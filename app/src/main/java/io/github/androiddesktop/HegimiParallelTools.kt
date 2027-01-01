package io.github.androiddesktop

import org.json.JSONObject
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Like openai/codex core/src/tools/parallel.rs, only opted-in reads can overlap.
 * A serial call drains the preceding readers before it runs on the turn thread.
 */
internal object HegimiParallelTools {
    const val INSTRUCTIONS = "\n相互独立的文件查询、文档信息和资料读取可在同一轮发起。依赖前一步结果时请等待结果。"
    private val reads = setOf("read_file", "list_dir", "grep_files", "clock",
        "files_list", "files_search", "office_info", "media_info",
        "reference_list", "reference_search", "reference_read")
    private const val WIDTH = 4
    private val pool = Executors.newFixedThreadPool(WIDTH) { task ->
        Thread(task, "hegimi-tool-read").apply { isDaemon = true }
    }

    class Call(val id: String, val name: String, val raw: String, val args: JSONObject?) {
        val images = ArrayList<AgentEngine.ImageView>()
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
            if (end - index < 2) {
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
                    pending.add(pool.submit<String> {
                        active()
                        if (native) {
                            if (tools?.nativeEnabled(call.name) == false) AgentEngine.DENIED
                            else AgentToolBridge.invoke(bus, call.name, args)
                        } else tools?.invoke(call.name, args) ?: "错误：未知工具 ${call.name}"
                    })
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
            } finally {
                pending.forEach { it.cancel(true) }
            }
        }
        return true
    }
}
