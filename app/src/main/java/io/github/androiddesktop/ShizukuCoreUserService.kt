package io.github.androiddesktop

import android.content.Context
import android.os.Process
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku/Sui UserService with two independent privilege surfaces:
 * - one-shot system task/freeform control;
 * - optional long-lived ShellCoreMain trusted-display service.
 *
 * Window control must remain usable even when the persistent CORE cannot start.
 */
@Keep
class ShizukuCoreUserService() : IShizukuCoreService.Stub() {
    @Keep
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    private val startLock = Any()

    @Volatile private var coreThread: Thread? = null
    @Volatile private var lastCoreError: String = ""
    @Volatile private var coreStage: String = "created"

    override fun getUid(): Int = Process.myUid()

    override fun getCoreState(): String = buildString {
        append("stage=").append(coreStage)
        append(" uid=").append(Process.myUid())
        append(" threadAlive=").append(coreThread?.isAlive == true)
        append(" error=").append(lastCoreError.ifBlank { "none" })
    }.take(1400)

    override fun startCore(token: String): String = synchronized(startLock) {
        val currentUid = Process.myUid()
        coreStage = "start-request"
        if (!isPrivilegedUid(currentUid)) {
            coreStage = "invalid-uid"
            return@synchronized "ERR Shizuku UserService uid=$currentUid; expected shell(2000) or root(0)"
        }

        probeCore(token, 250)?.let {
            coreStage = "ready-existing"
            return@synchronized "OK existing $it via=shizuku uid=$currentUid"
        }

        val running = coreThread
        if (running?.isAlive == true) {
            coreStage = "thread-alive-no-auth-ping"
            return@synchronized "ERR core thread alive but authenticated ping unavailable uid=$currentUid error=${lastCoreError.ifBlank { "none" }}"
        }

        lastCoreError = ""
        coreStage = "thread-starting"
        val thread = Thread(
            {
                try {
                    coreStage = "shell-core-main"
                    ShellCoreMain.main(arrayOf(token))
                    coreStage = "shell-core-returned"
                } catch (error: Throwable) {
                    lastCoreError = errorChain(error)
                    coreStage = "shell-core-error"
                }
            },
            "Androiddesktop-shizuku-core",
        ).apply {
            isDaemon = false
            priority = Thread.NORM_PRIORITY
        }
        coreThread = thread
        thread.start()

        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            probeCore(token, 180)?.let {
                coreStage = "ready-started"
                return@synchronized "OK started $it via=shizuku uid=$currentUid"
            }
            if (!thread.isAlive) {
                coreStage = "thread-exited"
                return@synchronized "ERR core exited uid=$currentUid ${lastCoreError.ifBlank { "without diagnostic" }}"
            }
            try {
                Thread.sleep(60L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                coreStage = "start-interrupted"
                return@synchronized "ERR interrupted while waiting for core"
            }
        }
        coreStage = "start-timeout"
        "ERR core start timeout uid=$currentUid threadAlive=${thread.isAlive} error=${lastCoreError.ifBlank { "none" }}"
    }

    override fun launchFreeform(packageName: String, width: Int, height: Int, multiple: Boolean): String {
        val currentUid = Process.myUid()
        if (!isPrivilegedUid(currentUid)) return "ERR freeform uid=$currentUid expected shell/root"
        val safePackage = packageName.trim().takeIf { PACKAGE_PATTERN.matches(it) }
            ?: return "ERR invalid package"

        return runCatching {
            val component = resolveLauncherComponent(safePackage)
                ?: return@runCatching "ERR launcher activity not found package=$safePackage"
            val preparation = prepareFreeformEnvironment()
            val before = queryStackList()
            val existingTaskIds = FreeformTaskParser.findFreeformTasks(before, safePackage).map { it.taskId }.toSet()
            val (screenWidth, screenHeight) = readDisplaySize()
            val bounds = computeBounds(screenWidth, screenHeight, width, height)
            val flags = if (multiple) MULTI_INSTANCE_FLAGS else SINGLE_INSTANCE_FLAGS
            val launch = execShell(
                "am start -W --user current --windowingMode 5 -f $flags -n ${shellQuote(component)}",
                5_000L,
            )
            if (!launch.success) return@runCatching "ERR freeform launch ${launch.output.take(500)}"

                        var tasks = emptyList<FreeformTaskParser.TaskInfo>()
            for (attempt in 0 until 8) {
                tasks = FreeformTaskParser.findFreeformTasks(queryStackList(), safePackage)
                val candidate = if (multiple) tasks.firstOrNull { it.taskId !in existingTaskIds } else tasks.firstOrNull()
                if (candidate != null) break
                if (attempt < 7) Thread.sleep(90L)
            }

            val task = if (multiple) {
                tasks.firstOrNull { it.taskId !in existingTaskIds }
                    ?: return@runCatching "ERR multi-instance-rejected package=$safePackage existing=${existingTaskIds.sorted()} after=${tasks.map { it.taskId }.sorted()}"
            } else {
                tasks.firstOrNull()
                    ?: return@runCatching "ERR freeform task not found package=$safePackage launch=${launch.output.take(240)}"
            }

            val resize = resizeTask(task.taskId, bounds[0], bounds[1], bounds[2], bounds[3])
            if (!resize.startsWith("OK")) return@runCatching "ERR freeform task=${task.taskId} resize $resize"
            val refreshed = queryTask(task.taskId)
            "OK freeform taskId=${task.taskId} component=$component bounds=${bounds.joinToString(",")} multiple=$multiple uid=$currentUid prep=$preparation query=${refreshed.take(260)}"
        }.getOrElse { error ->
            "ERR freeform ${errorChain(error)}"
        }
    }

    override fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): String {
        val currentUid = Process.myUid()
        if (!isPrivilegedUid(currentUid)) return "ERR resize uid=$currentUid"
        if (taskId < 0 || right <= left || bottom <= top) return "ERR invalid resize args"
        val result = execShell(
            "am task resize $taskId ${left.coerceAtLeast(0)} ${top.coerceAtLeast(0)} ${right.coerceAtLeast(1)} ${bottom.coerceAtLeast(1)}",
            3_000L,
        )
        return if (result.success) {
            "OK taskId=$taskId bounds=${left.coerceAtLeast(0)},${top.coerceAtLeast(0)},${right.coerceAtLeast(1)},${bottom.coerceAtLeast(1)}"
        } else {
            "ERR taskId=$taskId ${result.output.take(500)}"
        }
    }

    override fun focusTask(taskId: Int): String {
        val currentUid = Process.myUid()
        if (!isPrivilegedUid(currentUid) || taskId < 0) return "ERR focus uid=$currentUid taskId=$taskId"
        invokeActivityTaskManager("moveTaskToFront", taskId)?.let { success ->
            if (success) return "OK taskId=$taskId via=ActivityTaskManager"
        }
        val fallback = execShell(
            "am task lock $taskId >/dev/null 2>&1 || true; am task lock stop >/dev/null 2>&1 || true",
            2_500L,
        )
        val info = queryTaskInfo(taskId)
        return if (fallback.success && info?.visible == true) {
            "OK taskId=$taskId via=am-task-lock-focus"
        } else {
            "ERR focus taskId=$taskId ${fallback.output.take(260)} query=${formatTaskInfo(info)}"
        }
    }

    override fun moveTaskToBack(taskId: Int): String {
        val currentUid = Process.myUid()
        if (!isPrivilegedUid(currentUid) || taskId < 0) return "ERR minimize uid=$currentUid taskId=$taskId"
        return if (invokeActivityTaskManager("moveTaskToBack", taskId) == true) {
            "OK taskId=$taskId via=ActivityTaskManager"
        } else {
            "ERR minimize taskId=$taskId ActivityTaskManager.moveTaskToBack unavailable/rejected"
        }
    }

    override fun removeTask(taskId: Int): String {
        val currentUid = Process.myUid()
        if (!isPrivilegedUid(currentUid) || taskId < 0) return "ERR remove uid=$currentUid taskId=$taskId"
        invokeActivityTaskManager("removeTask", taskId)?.let { success ->
            if (success) return "OK taskId=$taskId via=ActivityTaskManager"
        }
        val info = queryTaskInfo(taskId)
        if (info == null || !info.freeform || info.tasksInRoot != 1) {
            return "ERR remove taskId=$taskId unsafe-root query=${formatTaskInfo(info)}"
        }
        val fallback = execShell("am stack remove ${info.rootTaskId}", 2_500L)
        return if (fallback.success && queryTaskInfo(taskId) == null) {
            "OK taskId=$taskId rootTaskId=${info.rootTaskId} via=am-stack-remove"
        } else {
            "ERR remove taskId=$taskId rootTaskId=${info.rootTaskId} ${fallback.output.take(320)}"
        }
    }

    override fun queryTask(taskId: Int): String {
        val currentUid = Process.myUid()
        if (!isPrivilegedUid(currentUid) || taskId < 0) return "ERR query uid=$currentUid taskId=$taskId"
        val info = queryTaskInfo(taskId) ?: return "ERR taskId=$taskId not-found"
        return "OK ${formatTaskInfo(info)}"
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun probeCore(token: String, timeoutMs: Int): String? = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(PrivilegedCoreClient.LOOPBACK_HOST, PrivilegedCoreClient.PORT), timeoutMs)
            socket.soTimeout = timeoutMs
            OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8).use { writer ->
                writer.write(token)
                writer.write("|ping\n")
                writer.flush()
                BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                    .readLine().orEmpty().takeIf { it.startsWith("OK") }
            }
        }
    }.getOrNull()

    private data class ExecResult(val success: Boolean, val output: String)

    private fun execShell(command: String, timeoutMs: Long): ExecResult {
        val process = ProcessBuilder("/system/bin/sh", "-c", command)
            .redirectErrorStream(true)
            .start()
        val reader = FutureTask {
            process.inputStream.bufferedReader().use { it.readText() }
        }
        Thread(reader, "Androiddesktop-shizuku-shell-reader").apply { isDaemon = true }.start()
        val finished = process.waitFor(timeoutMs.coerceIn(250L, 6_000L), TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroy()
            if (process.isAlive) process.destroyForcibly()
            reader.cancel(true)
            return ExecResult(false, "timeout ${timeoutMs}ms")
        }
        val output = runCatching { reader.get(700L, TimeUnit.MILLISECONDS) }.getOrDefault("").trim()
        return ExecResult(process.exitValue() == 0, output.ifBlank { "exit=${process.exitValue()}" })
    }

    private fun resolveLauncherComponent(packageName: String): String? {
        val quoted = shellQuote(packageName)
        val commands = listOf(
            "cmd package resolve-activity --brief --user current -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $quoted",
            "pm resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $quoted",
        )
        for (command in commands) {
            val output = execShell(command, 2_000L)
            if (!output.success) continue
            output.output.lineSequence().map(String::trim)
                .firstOrNull { COMPONENT_PATTERN.matches(it) }
                ?.let { return it }
        }
        return null
    }

    private fun prepareFreeformEnvironment(): String {
        val keys = listOf(
            "enable_freeform_support",
            "force_resizable_activities",
            "enable_non_resizable_multi_window",
        )
        return keys.joinToString(",") { key ->
            val current = execShell("settings get global $key", 1_000L).output.trim()
            if (current == "1") {
                "$key=already-1"
            } else {
                val set = execShell("settings put global $key 1", 1_500L)
                "$key=${if (set.success) "enabled" else set.output.take(80)}"
            }
        }
    }

    private fun queryStackList(): String = execShell("am stack list", 3_500L).output

    private fun queryTaskInfo(taskId: Int): FreeformTaskParser.TaskInfo? =
        FreeformTaskParser.findTask(queryStackList(), taskId)

        private fun readDisplaySize(): Pair<Int, Int> {
        val currentDisplay = execShell("dumpsys window displays", 2_000L)
        if (currentDisplay.success) {
            CURRENT_DISPLAY_SIZE_PATTERN.find(currentDisplay.output)?.let { match ->
                val width = match.groupValues.getOrNull(1)?.toIntOrNull()
                val height = match.groupValues.getOrNull(2)?.toIntOrNull()
                if (width != null && height != null && width >= 320 && height >= 320) {
                    return width to height
                }
            }
        }
        val output = execShell("wm size", 1_500L).output
        val match = DISPLAY_SIZE_PATTERN.findAll(output).lastOrNull()
        val width = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1080
        val height = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 1920
        return width.coerceAtLeast(320) to height.coerceAtLeast(320)
    }


    private fun computeBounds(screenWidth: Int, screenHeight: Int, preferredWidth: Int, preferredHeight: Int): IntArray {
        val width = preferredWidth.coerceIn(320, screenWidth)
        val height = preferredHeight.coerceIn(320, screenHeight)
        val left = ((screenWidth - width) / 2).coerceAtLeast(0)
        val top = ((screenHeight - height) / 2).coerceAtLeast(0)
        return intArrayOf(left, top, (left + width).coerceAtMost(screenWidth), (top + height).coerceAtMost(screenHeight))
    }

    /** Returns null when the hidden method is absent, false when it explicitly rejects the task. */
    private fun invokeActivityTaskManager(operation: String, taskId: Int): Boolean? = runCatching {
        val atmClass = Class.forName("android.app.ActivityTaskManager")
        val getService = atmClass.getDeclaredMethod("getService").apply { isAccessible = true }
        val service = getService.invoke(null) ?: return@runCatching null
        val candidates = service.javaClass.methods.filter { it.name == operation }
        for (method in candidates) {
            val types = method.parameterTypes
            val args: Array<Any?> = when (operation) {
                "moveTaskToFront" -> buildMoveTaskToFrontArgs(types, taskId) ?: continue
                "moveTaskToBack" -> if (types.size == 2 && isInt(types[0]) && isBoolean(types[1])) {
                    arrayOf(taskId, false)
                } else continue
                "removeTask" -> if (types.size == 1 && isInt(types[0])) arrayOf(taskId) else continue
                else -> continue
            }
            method.isAccessible = true
            val reply = method.invoke(service, *args)
            return@runCatching if (reply is Boolean) reply else true
        }
        null
    }.getOrNull()

    private fun buildMoveTaskToFrontArgs(types: Array<Class<*>>, taskId: Int): Array<Any?>? {
        if (types.size !in 5..6) return null
        val args = arrayOfNulls<Any>(types.size)
        var intIndex = 0
        var stringIndex = 0
        for (index in types.indices) {
            val type = types[index]
            when {
                isInt(type) -> {
                    args[index] = if (intIndex++ == 0) taskId else 0
                }
                type == String::class.java -> {
                    args[index] = if (stringIndex++ == 0) SHELL_PACKAGE else null
                }
                type.name == "android.os.Bundle" -> args[index] = null
                type.name.contains("IApplicationThread") -> args[index] = null
                else -> return null
            }
        }
        return args
    }

    private fun formatTaskInfo(info: FreeformTaskParser.TaskInfo?): String {
        if (info == null) return "not-found"
        val bounds = info.bounds?.let { "${it.left},${it.top},${it.right},${it.bottom}" } ?: "unknown"
        return "taskId=${info.taskId} rootTaskId=${info.rootTaskId} package=${info.packageName ?: "unknown"} bounds=$bounds freeform=${info.freeform} visible=${info.visible ?: "unknown"} rootTasks=${info.tasksInRoot}"
    }

    private fun isInt(type: Class<*>): Boolean = type == Int::class.javaPrimitiveType || type == Int::class.javaObjectType
    private fun isBoolean(type: Class<*>): Boolean = type == Boolean::class.javaPrimitiveType || type == Boolean::class.javaObjectType
    private fun isPrivilegedUid(uid: Int): Boolean = uid == Process.SHELL_UID || uid == 0
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun errorChain(error: Throwable): String {
        val parts = ArrayList<String>(4)
        var current: Throwable? = error
        repeat(4) {
            val item = current ?: return@repeat
            parts += buildString {
                append(item.javaClass.simpleName)
                item.message?.takeIf(String::isNotBlank)?.let { append(": ").append(it) }
            }
            current = item.cause
        }
        return parts.joinToString(" <- ").take(1200)
    }

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        const val SINGLE_INSTANCE_FLAGS = "0x10000000"
        const val MULTI_INSTANCE_FLAGS = "0x18080000" // NEW_TASK | MULTIPLE_TASK | NEW_DOCUMENT
        val PACKAGE_PATTERN = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
        val COMPONENT_PATTERN = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+")
                val CURRENT_DISPLAY_SIZE_PATTERN = Regex("\\bcur=(\\d+)x(\\d+)\\b")
        val DISPLAY_SIZE_PATTERN = Regex("(\\d+)x(\\d+)")

    }
}
