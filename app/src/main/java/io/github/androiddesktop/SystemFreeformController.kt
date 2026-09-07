package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect

/**
 * Controls real display-0 Android tasks in system freeform mode.
 *
 * This backend is deliberately independent from the persistent ShellCoreMain/VirtualDisplay core.
 * Shizuku/Sui is the preferred transport because it can use ActivityTaskManager directly; the
 * app-local Wireless ADB transport remains a bounded shell fallback.
 */
class SystemFreeformController private constructor(context: Context) {
    enum class Transport {
        Auto,
        Shizuku,
        WirelessAdb,
    }

    data class LaunchResult(
        val success: Boolean,
        val backend: String,
        val transport: Transport,
        val taskId: Int?,
        val bounds: Rect?,
        val message: String,
    )

    data class ActionResult(
        val success: Boolean,
        val backend: String,
        val message: String,
    )

    private val appContext = context.applicationContext

    @Volatile private var lastStage: String = "idle"
    @Volatile private var lastDetail: String = "none"

    fun diagnosticSummary(): String = "stage=$lastStage detail=${lastDetail.take(700)}"

    fun launch(
        packageName: String,
        preferredWidth: Int,
        preferredHeight: Int,
        transport: Transport = Transport.Auto,
        multiple: Boolean = true,
    ): LaunchResult {
        lastStage = "launch-start"
        lastDetail = "package=$packageName size=${preferredWidth}x$preferredHeight transport=$transport multiple=$multiple"

        val attempts = when (transport) {
            Transport.Auto -> listOf(Transport.Shizuku, Transport.WirelessAdb)
            else -> listOf(transport)
        }
        val failures = ArrayList<String>(attempts.size)
        for (attempt in attempts) {
            val result = when (attempt) {
                Transport.Shizuku -> launchViaShizuku(packageName, preferredWidth, preferredHeight, multiple)
                Transport.WirelessAdb -> launchViaAdb(packageName, preferredWidth, preferredHeight, multiple)
                Transport.Auto -> error("Auto is expanded before launch")
            }
            if (result.success) {
                lastStage = "launch-ready-${result.backend}"
                lastDetail = result.message
                                return result

            }
            failures += "${result.backend}=${result.message}"
        }

        lastStage = "launch-failed"
        lastDetail = failures.joinToString(" | ").take(700)
        return LaunchResult(false, "none", transport, null, null, lastDetail)
    }

    fun resize(taskId: Int, bounds: Rect, transport: Transport): ActionResult =
        taskAction(taskId, transport, "resize") { attempt ->
            when (attempt) {
                Transport.Shizuku -> ShizukuCoreBridge.get(appContext).resizeFreeformTask(
                    taskId,
                    bounds.left,
                    bounds.top,
                    bounds.right,
                    bounds.bottom,
                ).let { ActionResult(it.success, "shizuku", it.message) }
                Transport.WirelessAdb -> AndroidAdbBridge.get(appContext).resizeFreeformTask(
                    taskId,
                    bounds.left,
                    bounds.top,
                    bounds.right,
                    bounds.bottom,
                ).let { ActionResult(it.success, "wireless-adb", it.output) }
                Transport.Auto -> error("Auto is expanded before resize")
            }
        }

    fun focus(taskId: Int, transport: Transport): ActionResult =
        taskAction(taskId, transport, "focus") { attempt ->
            when (attempt) {
                Transport.Shizuku -> ShizukuCoreBridge.get(appContext).focusFreeformTask(taskId)
                    .let { ActionResult(it.success, "shizuku", it.message) }
                Transport.WirelessAdb -> AndroidAdbBridge.get(appContext).focusFreeformTask(taskId)
                    .let { ActionResult(it.success, "wireless-adb", it.output) }
                Transport.Auto -> error("Auto is expanded before focus")
            }
        }

    fun minimize(taskId: Int, transport: Transport): ActionResult =
        taskAction(taskId, transport, "minimize") { attempt ->
            when (attempt) {
                Transport.Shizuku -> ShizukuCoreBridge.get(appContext).minimizeFreeformTask(taskId)
                    .let { ActionResult(it.success, "shizuku", it.message) }
                Transport.WirelessAdb -> AndroidAdbBridge.get(appContext).minimizeFreeformTask(taskId)
                    .let { ActionResult(it.success, "wireless-adb", it.output) }
                Transport.Auto -> error("Auto is expanded before minimize")
            }
        }

    fun close(taskId: Int, transport: Transport): ActionResult =
        taskAction(taskId, transport, "close") { attempt ->
            when (attempt) {
                Transport.Shizuku -> ShizukuCoreBridge.get(appContext).removeFreeformTask(taskId)
                    .let { ActionResult(it.success, "shizuku", it.message) }
                Transport.WirelessAdb -> AndroidAdbBridge.get(appContext).removeFreeformTask(taskId)
                    .let { ActionResult(it.success, "wireless-adb", it.output) }
                Transport.Auto -> error("Auto is expanded before close")
            }
        }

    fun queryBounds(taskId: Int, transport: Transport): Rect? {
        if (taskId < 0) return null
        val attempts = expanded(transport)
        for (attempt in attempts) {
            val raw = when (attempt) {
                Transport.Shizuku -> ShizukuCoreBridge.get(appContext).queryFreeformTask(taskId).message
                Transport.WirelessAdb -> AndroidAdbBridge.get(appContext).queryFreeformTask(taskId).output
                Transport.Auto -> ""
            }
            parseBounds(raw)?.let {
                lastStage = "query-ready-${attempt.name.lowercase()}"
                lastDetail = "task=$taskId bounds=$it"
                return it
            }
        }
        lastStage = "query-failed"
        lastDetail = "task=$taskId transport=$transport"
        return null
    }

    private fun launchViaShizuku(
        packageName: String,
        preferredWidth: Int,
        preferredHeight: Int,
        multiple: Boolean,
    ): LaunchResult {
        val result = ShizukuCoreBridge.get(appContext)
            .launchFreeform(packageName, preferredWidth, preferredHeight, multiple)
        return LaunchResult(
            success = result.success,
            backend = "shizuku",
            transport = Transport.Shizuku,
            taskId = result.taskId,
            bounds = parseBounds(result.message),
            message = result.message,
        )
    }

    private fun launchViaAdb(
        packageName: String,
        preferredWidth: Int,
        preferredHeight: Int,
        multiple: Boolean,
    ): LaunchResult {
        val result = AndroidAdbBridge.get(appContext)
            .launchFreeform(packageName, preferredWidth, preferredHeight, multiple)
        return LaunchResult(
            success = result.success,
            backend = "wireless-adb",
            transport = Transport.WirelessAdb,
            taskId = TASK_PATTERN.find(result.output)?.groupValues?.getOrNull(1)?.toIntOrNull(),
            bounds = parseBounds(result.output),
            message = result.output,
        )
    }

    private fun taskAction(
        taskId: Int,
        transport: Transport,
        action: String,
        invoke: (Transport) -> ActionResult,
    ): ActionResult {
        if (taskId < 0) return ActionResult(false, "none", "invalid taskId=$taskId")
        val failures = ArrayList<String>(2)
        for (attempt in expanded(transport)) {
            val result = invoke(attempt)
            if (result.success) {
                lastStage = "$action-ready-${result.backend}"
                lastDetail = "task=$taskId ${result.message}".take(700)
                return result
            }
            failures += "${result.backend}=${result.message}"
        }
        val failure = ActionResult(false, transport.name, "$action task=$taskId failed · ${failures.joinToString(" | ")}".take(700))
        lastStage = "$action-failed"
        lastDetail = failure.message
        return failure
    }

    private fun expanded(transport: Transport): List<Transport> = when (transport) {
        Transport.Auto -> listOf(Transport.Shizuku, Transport.WirelessAdb)
        else -> listOf(transport)
    }

    private fun parseBounds(text: String): Rect? {
        val match = BOUNDS_PATTERN.find(text) ?: return null
        val left = match.groupValues[1].toIntOrNull() ?: return null
        val top = match.groupValues[2].toIntOrNull() ?: return null
        val right = match.groupValues[3].toIntOrNull() ?: return null
        val bottom = match.groupValues[4].toIntOrNull() ?: return null
        if (right <= left || bottom <= top) return null
        return Rect(left, top, right, bottom)
    }

    companion object {
        private val TASK_PATTERN = Regex("taskId=(\\d+)")
        private val BOUNDS_PATTERN = Regex("bounds[= :]([0-9-]+),([0-9-]+),([0-9-]+),([0-9-]+)")

        @Volatile private var instance: SystemFreeformController? = null

        fun get(context: Context): SystemFreeformController = instance ?: synchronized(this) {
            instance ?: SystemFreeformController(context.applicationContext).also { instance = it }
        }
    }
}
