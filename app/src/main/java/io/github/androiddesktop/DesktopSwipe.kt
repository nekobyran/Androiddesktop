package io.github.androiddesktop

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

internal class DesktopSwipe {
    private data class Sample(val time: Long, val x: Float, val y: Float)
    private val history = ArrayDeque<Sample>()
    private lateinit var start: Sample
    private var fingers = 0
    private var splitAcrossApps = false
    val inProgress get() = fingers > 0
    private var density = 1f
    private var axis = 0
    private var before = false
    private var after = false
    private var span = 300f
    private var drag = 0f
    private var speed = 0f
    private var destination = 0
    private val columns = mutableListOf<View>()
    private var distance = 0f
    private val spaces = mutableListOf<Int>()
    private var index = 0
    private var overviewOpen = false
    private var overviewStart = 0f
    private var interactiveOverview: NiriOverview? = null

    fun dispatch(host: MainActivity.DesktopHost, event: MotionEvent, cancelChild: (MotionEvent) -> Unit): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            fingers = 0
            splitAcrossApps = false
        }
        if (splitAcrossApps) return false
        if (action == MotionEvent.ACTION_POINTER_DOWN && fingers >= 0 && event.pointerCount in 3..4 &&
            host.isNiriManagerInitialized && host.isWindowLayerInitialized &&
            host.customization.workspaceGestures && host.customization.displayMode == DesktopDisplayMode.Desktop &&
            (!host.hasDismissibleDesktopOverlay() || host.windowManagementState.spaces.overview != null)
        ) {
            if (fingers == 0) {
                if (host.windowManagementState.spaces.overview == null && independentAppTouches(host, event)) {
                    // Preserve Android's per-child streams until all pointers lift.
                    splitAcrossApps = true
                    return false
                }
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                cancelChild(cancel)
                cancel.recycle()
            } else {
                resetViews(host)
            }
            fingers = event.pointerCount
            density = host.hostActivity.resources.displayMetrics.density
            start = sample(event)
            history.clear()
            history.add(start)
            axis = 0
            drag = 0f
            overviewOpen = host.windowManagementState.spaces.overview?.openTarget == true
        }
        if (fingers == 0) return false
        when (action) {
            MotionEvent.ACTION_MOVE -> if (fingers == event.pointerCount) update(host, event)
            MotionEvent.ACTION_POINTER_UP -> if (fingers == event.pointerCount) {
                update(host, event)
                finish(host, cancelled = false)
                fingers = -1
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount > 4 && fingers > 0) {
                finish(host, cancelled = true)
                fingers = -1
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                if (fingers > 0) finish(host, cancelled = true)
                fingers = 0
            }
        }
        return true
    }

    private fun independentAppTouches(host: MainActivity.DesktopHost, event: MotionEvent): Boolean {
        if (host.fullscreenFront || host.embeddedSessions.size < event.pointerCount) return false
        val layer = host.windowLayer
        val bounds = Rect()
        val owners = HashSet<Int>(event.pointerCount)
        for (i in 0 until event.pointerCount) {
            val x = event.getX(i).toInt()
            val y = event.getY(i).toInt()
            for (index in layer.childCount - 1 downTo 0) {
                val frame = layer.getChildAt(index) as? BorderlessDesktopWindow ?: continue
                if (!frame.getGlobalVisibleRect(bounds) || !bounds.contains(x, y)) continue
                if (frame.windowId !in host.embeddedSessions || y < bounds.top + frame.contentTopInsetPx()) return false
                owners.add(frame.windowId)
                break
            }
            if (owners.size != i + 1) return false
        }
        return true
    }

    private fun sample(event: MotionEvent): Sample {
        var x = 0f
        var y = 0f
        for (i in 0 until event.pointerCount) {
            x += event.getX(i)
            y += event.getY(i)
        }
        return Sample(event.eventTime, x / event.pointerCount / density, y / event.pointerCount / density)
    }

    private fun begin(host: MainActivity.DesktopHost, horizontal: Boolean) = with(host) {
        val state = windowManagementState.spaces
        val snapshot = niriManager.snapshot()
        span = 300f
        when {
            fingers == 4 -> {
                axis = 4
                before = false
                after = true
                val overview = state.overview ?: createSpaceOverview()
                interactiveOverview = overview
                overviewStart = overview.beginGesture()
            }
            overviewOpen -> axis = -1
            horizontal -> {
                axis = 1
                val visible = snapshot.tiledWindows.filter { columnViews[it.windowId]?.visibility == View.VISIBLE }
                val ordered = visible.map { it.columnSeq }.distinct().sorted()
                val focused = snapshot.focusedWindow
                val i = focused?.let { ordered.indexOf(it.columnSeq) } ?: -1
                if (i < 0 || focused == null || focused.floating) {
                    axis = -1
                    return@with
                }
                before = i > 0
                after = i < ordered.lastIndex
                columns.addAll(visible.mapNotNull { columnViews[it.windowId] })
                distance = focused.bounds.width().toFloat() + snapshot.gap
                span = 1200f * distance / windowLayer.width.coerceAtLeast(1)
            }
            else -> {
                axis = 2
                spaces.clear()
                spaces.addAll(state.plan().drop(2))
                index = spaces.indexOf(state.current)
                before = index > 0
                after = index < spaces.lastIndex
                windowLayer.animate().cancel()
                state.slide.clear()
            }
        }
    }

    private fun update(host: MainActivity.DesktopHost, event: MotionEvent) {
        val now = sample(event)
        val dx = start.x - now.x
        val dy = start.y - now.y
        history.add(now)
        while (now.time - history.first().time > 150L) history.removeFirst()
        if (axis == 0) {
            if (dx * dx + dy * dy < 16f * 16f) return
            begin(host, abs(dx) > abs(dy))
        }
        if (axis < 0) return
        val oldest = history.first()
        val elapsed = now.time - oldest.time
        val delta = if (axis == 1) oldest.x - now.x else oldest.y - now.y
        val result = DesktopCoreNative.niriSwipe(
            when (axis) {
                1 -> dx
                4 -> overviewStart * span + dy
                else -> dy
            },
            if (elapsed == 0L) 0f else delta * 1000f / elapsed,
            span, if (before) -1f else 0f, if (after) 1f else 0f,
        )
        drag = result[0]
        destination = result[1].toInt()
        speed = result[2]
        if (AppMotion.reducedMotion(host.hostActivity)) return
        val state = host.windowManagementState.spaces
        when (axis) {
            1 -> columns.forEach { it.translationX = -drag * distance }
            2 -> {
                val neighbor = spaces.getOrNull(index + drag.compareTo(0f))
                state.slide.drag(host, neighbor, drag)
            }
            4 -> interactiveOverview?.applyProgress(drag)
        }
    }

    private fun resetViews(host: MainActivity.DesktopHost) {
        columns.forEach { it.translationX = 0f }
        columns.clear()
        if (axis == 2) host.windowManagementState.spaces.slide.clear()
    }

    private fun finish(host: MainActivity.DesktopHost, cancelled: Boolean) = with(host) {
        val step = if (cancelled) 0 else destination
        if (axis == 4) {
            val overview = interactiveOverview
            interactiveOverview = null
            if (overview != null && overview === windowManagementState.spaces.overview) {
                overview.settle(if (cancelled) overviewOpen else step == 1, if (cancelled) 0f else speed)
            }
        } else if (axis == 2) {
            if (step == 0) windowManagementState.spaces.slide.rebound(this, drag)
            else switchSpace(spaces[index + step], progress = drag, velocity = speed)
        } else {
            if (axis == 1 && step == 0 && !AppMotion.reducedMotion(hostActivity)) {
                val spring = NiriDesktopSpring(800.0)
                columns.forEach { it.animate().translationX(0f).setDuration(spring.durationMs).setInterpolator(spring).start() }
                columns.clear()
            }
            resetViews(this)
            if (step != 0) when (axis) {
                1 -> executeDesktopAction(if (step > 0) DesktopShortcutAction.FocusNext else DesktopShortcutAction.FocusPrevious)
                else -> Unit
            }
        }
        axis = 0
    }
}
