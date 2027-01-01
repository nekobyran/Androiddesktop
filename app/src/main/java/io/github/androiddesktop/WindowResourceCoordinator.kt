package io.github.androiddesktop

import java.util.concurrent.Executors

/** Main-thread adapter from workspace state to the Rust-owned resource plan. */
internal class WindowResourceCoordinator {
    data class Window(
        val id: Int,
        val visible: Boolean,
        val controlled: Boolean,
        val protectedFromPause: Boolean = false,
    )

    data class Budget(val fps: Int, val workerCpuPercent: Int)

    fun update(
        windows: List<Window>, interactionId: Int, refreshFps: Int,
    ): Map<Int, Budget> {
        val ids = windows.map { it.id }.toIntArray()
        val flags = windows.map { window ->
            (if (window.visible) 1 else 0) or
                (if (window.controlled) 4 else 0) or
                (if (window.protectedFromPause) 8 else 0)
        }.toIntArray()
        val plan = DesktopCoreNative.windowResourcePlan(
            ids, flags, interactionId, Runtime.getRuntime().availableProcessors(), refreshFps,
        )
        check(plan.size == 2 + 2 * windows.size) { "Invalid native window resource plan" }
        return windows.indices.associate { index ->
            windows[index].id to Budget(plan[2 + index], plan[2 + windows.size + index])
        }
    }
}

/** A user action must not queue behind background display I/O. */
internal object WindowFrameLimitDispatcher {
    private val inputExecutor = Executors.newSingleThreadExecutor { action ->
        Thread(action, "Androiddesktop-input-frame-limit").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
        }
    }

    fun execute(interactive: Boolean, action: () -> Unit) {
        if (interactive) inputExecutor.execute(action) else CoreIoDispatcher.executeDisplay(action)
    }
}
