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

    private val recency = mutableMapOf<Int, Int>()
    private var sequence = 0
    private var previousFocus = -1

    data class Budget(val fps: Int, val workerCpuPercent: Int)

    fun update(
        windows: List<Window>, focusedId: Int, refreshFps: Int, localCodecPairs: Set<Int>,
    ): Map<Int, Budget> {
        val ids = windows.map { it.id }.toIntArray()
        recency.keys.retainAll(ids.toSet())
        val actualFocus = windows.firstOrNull { it.id == focusedId && it.visible }?.id ?: -1
        if (actualFocus != previousFocus) {
            if (actualFocus >= 0) recency[actualFocus] = ++sequence
            previousFocus = actualFocus
        }
        if (windows.isEmpty()) sequence = 0

        val flags = windows.map { window ->
            (if (window.visible) 1 else 0) or
                (if (window.id == actualFocus) 2 else 0) or
                (if (window.controlled) 4 else 0) or
                (if (window.protectedFromPause) 8 else 0) or
                (if (window.id in localCodecPairs) 16 else 0)
        }.toIntArray()
        val order = windows.map { recency[it.id] ?: 0 }.toIntArray()
        val plan = DesktopCoreNative.windowResourcePlan(
            ids, flags, order, Runtime.getRuntime().availableProcessors(), refreshFps,
        )
        check(plan.size == 2 + 2 * windows.size) { "Invalid native window resource plan" }
        return windows.indices.associate { index ->
            windows[index].id to Budget(plan[2 + index], plan[2 + windows.size + index])
        }
    }
}

/** Focused rate changes must not wait behind other windows' display I/O. */
internal object WindowFrameLimitDispatcher {
    private val focusExecutor = Executors.newSingleThreadExecutor { action ->
        Thread(action, "Androiddesktop-focused-frame-limit").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
        }
    }

    fun execute(focused: Boolean, action: () -> Unit) {
        if (focused) focusExecutor.execute(action) else CoreIoDispatcher.executeDisplay(action)
    }
}
