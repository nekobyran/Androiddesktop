package io.github.androiddesktop

/** Applies the Rust allocation to the frame producers owned by this workspace. */
internal class DesktopWorkspaceResources(
    private val embedded: Map<Int, EmbeddedAppSurfaceView>,
    private val rfb: Map<Int, AswRfbView>,
    private val remote: Map<Int, RemoteHostWindowView>,
    private val refresh: () -> Unit,
) {
    private val coordinator = WindowResourceCoordinator()

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var interactionId = -1
    private var expiresAt = 0L
    private var priorityDurationMs = 2500L
    private val expire = object : Runnable {
        override fun run() {
            if (android.os.SystemClock.uptimeMillis() < expiresAt) {
                handler.postAtTime(this, expiresAt)
                return
            }
            interactionId = -1
            refresh()
        }
    }

    fun onInputAttempt(id: Int) {
        if (!controls(id)) return
        expiresAt = android.os.SystemClock.uptimeMillis() + priorityDurationMs
        if (interactionId == id) return
        if (interactionId < 0) handler.postAtTime(expire, expiresAt)
        interactionId = id
        embedded[id]?.prioritizeInteraction()
        refresh()
    }

    fun controls(windowId: Int): Boolean = windowId in embedded || windowId in rfb || windowId in remote

    fun apply(
        windows: List<WindowResourceCoordinator.Window>,
        focusedId: Int,
        refreshFps: Int,
        settings: DesktopCustomization,
    ) {
        if (interactionId >= 0 && windows.none { it.id == interactionId && it.visible }) {
            handler.removeCallbacks(expire)
            interactionId = -1
        }
        val budgets = coordinator.update(windows, interactionId, refreshFps)
        val idleFps = settings.unfocusedWindowFps
        val idleDelayMs = settings.unfocusedWindowDelaySeconds * 1000L
        // Retain the last input owner across pauses in typing. A different
        // target always preempts it immediately, even before focus changes.
        priorityDurationMs = idleDelayMs.coerceIn(2500L, 15_000L)
        val releaseDelayMs = settings.minimizedWindowReleaseSeconds * 1000L

        fun applyWindow(window: WindowResourceCoordinator.Window) {
            val id = window.id
            val budget = budgets.getValue(id)
            val active = window.visible
            val focused = active && id == focusedId
            val interacting = active && id == interactionId
            embedded[id]?.apply {
                setWindowResourcePolicy(focused, idleFps, idleDelayMs, releaseDelayMs, budget.fps, budget.workerCpuPercent, interacting)
                setForeground(active, immediate = !active)
            }
            rfb[id]?.apply {
                setWindowResourcePolicy(focused || interacting, idleFps, idleDelayMs, budget.fps, budget.workerCpuPercent)
                setForeground(active)
            }
            remote[id]?.apply {
                setWindowResourcePolicy(focused || interacting, idleFps, idleDelayMs, budget.fps, budget.workerCpuPercent)
                setForeground(active)
            }
        }

        windows.firstOrNull { it.id == interactionId }?.let(::applyWindow)
        windows.forEach { if (it.id != interactionId) applyWindow(it) }
    }
}
