package io.github.androiddesktop

import android.view.View
import androidx.core.view.doOnPreDraw
import io.github.androiddesktop.MainActivity.DockMagnificationItem

internal fun View.dockMotionKey(): Any = (tag as? DesktopApp)?.instanceKey ?: this

/** Snapshot before the drag gap closes or a running tile moves into the pinned row. */
internal class DockArrival(private val host: MainActivity.DesktopHost) {
    private data class Icon(val x: Float, val y: Float, val side: Float)
    private val glass = host.dockGlass as DockMagnifyingSurface
    private val point = IntArray(2)
    private fun DockMagnificationItem.key(): Any = container.dockMotionKey()
    private val dragVelocity = mutableMapOf<Any, Float>()

    fun carry(view: View, speed: Float) {
        dragVelocity[view.dockMotionKey()] = speed
    }
    private val trim = listOf(host.dockState.dockRunningDivider, host.dockState.dockMinimizedRow)
        .filter { it.isShown }.associateWith { view -> IntArray(2).also(view::getLocationOnScreen) }
    private val previous = host.dockMagnificationItems.filter { it.icon.isShown && it.icon.width > 0 }.associate { item ->
        val icon = item.icon
        icon.getLocationOnScreen(point)
        val side = icon.width * icon.scaleX
        item.key() to Icon(point[0] + side / 2, point[1] + side / 2, side)
    }.toMutableMap()

    fun fromPointer(key: String, x: Float, y: Float, side: Float) {
        previous[key] = Icon(x, y, side)
    }

    fun schedule() {
        glass.doOnPreDraw {
            val state = host.dockState
            if (state.arrival !== this) return@doOnPreDraw
            state.arrival = null
            if (glass !== host.dockGlass || host.dockDrag.active || !glass.isShown) return@doOnPreDraw
            val items = host.currentDockMagnificationItems()
            val offsets = mutableMapOf<View, DockSlide>()
            for ((view, old) in trim) {
                if (!view.isShown) continue
                view.getLocationOnScreen(point)
                offsets[view] = DockSlide(old[0] - point[0] + view.translationX, old[1] - point[1] + view.translationY)
            }
            for (item in items) {
                val box = item.container
                val icon = item.icon
                val old = previous[item.key()]
                box.getLocationOnScreen(point)
                val x = point[0] - box.translationX + icon.x + icon.width / 2f
                val y = point[1] - box.translationY + icon.y + icon.height / 2f
                val scale = if (old == null) .3f else old.side / icon.width.coerceAtLeast(1)
                icon.scaleX = scale
                icon.scaleY = scale
                if (old != null) {
                    val edge = (scale - 1f) * icon.width / 2
                    val dx = when (host.customization.activeDockDirection) {
                        DesktopBarDirection.Left -> edge
                        DesktopBarDirection.Right -> -edge
                        else -> 0f
                    }
                    val dy = when (host.customization.activeDockDirection) {
                        DesktopBarDirection.Top -> edge
                        DesktopBarDirection.Bottom -> -edge
                        else -> 0f
                    }
                    offsets[box] = DockSlide(old.x - x - dx, old.y - y - dy)
                }
            }
            for ((view, slide) in offsets) {
                val velocity = dragVelocity[view.dockMotionKey()] ?: continue
                if (host.customization.activeDockDirection.vertical) slide.dy.velocity = velocity
                else slide.dx.velocity = velocity
            }
            glass.arrive(items, offsets, host.customization.mobileDockActive, state.dockMinimizedRow)
        }
    }
}

internal class DockSlide(x: Float, y: Float) {
    val dx = SpringState(x)
    val dy = SpringState(y)
}

internal fun MainActivity.DesktopHost.prepareDockArrival(): DockArrival? {
    dockState.arrival?.let { return it }
    if (!isDockGlassInitialized || !dockGlass.isLaidOut || !dockGlass.isShown ||
        AppMotion.reducedMotion(hostActivity)) return null
    return DockArrival(this).also {
        dockState.arrival = it
        it.schedule()
    }
}
