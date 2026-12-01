package io.github.androiddesktop

/** Applies the Rust allocation to the frame producers owned by this workspace. */
internal class DesktopWorkspaceResources(
    private val embedded: Map<Int, EmbeddedAppSurfaceView>,
    private val rfb: Map<Int, AswRfbView>,
    private val remote: Map<Int, RemoteHostWindowView>,
) {
    private val coordinator = WindowResourceCoordinator()

    fun controls(windowId: Int): Boolean = windowId in embedded || windowId in rfb || windowId in remote

    fun apply(
        windows: List<WindowResourceCoordinator.Window>,
        focusedId: Int,
        refreshFps: Int,
        settings: DesktopCustomization,
    ) {
        val budgets = coordinator.update(windows, focusedId, refreshFps, embedded.keys)
        val idleFps = settings.unfocusedWindowFps
        val idleDelayMs = settings.unfocusedWindowDelaySeconds * 1000L
        val releaseDelayMs = settings.minimizedWindowReleaseSeconds * 1000L

        fun applyWindow(window: WindowResourceCoordinator.Window) {
            val id = window.id
            val budget = budgets.getValue(id)
            val active = window.visible && budget.fps != 0
            val focused = active && id == focusedId
            embedded[id]?.apply {
                setWindowResourcePolicy(focused, idleFps, idleDelayMs, releaseDelayMs, budget.fps, budget.workerCpuPercent)
                setForeground(active, immediate = !active)
            }
            rfb[id]?.apply {
                setWindowResourcePolicy(focused, idleFps, idleDelayMs, budget.fps, budget.workerCpuPercent)
                setForeground(active)
            }
            remote[id]?.apply {
                setWindowResourcePolicy(focused, idleFps, idleDelayMs, budget.fps, budget.workerCpuPercent)
                setForeground(active)
            }
        }

        windows.firstOrNull { it.id == focusedId }?.let(::applyWindow)
        windows.forEach { if (it.id != focusedId) applyWindow(it) }
    }
}
