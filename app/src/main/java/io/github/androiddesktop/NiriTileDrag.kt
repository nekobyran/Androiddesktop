package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** One grab per desktop. Only the final drop writes to the canonical layout. */
internal class NiriTileDrag(private val host: MainActivity.DesktopHost) {
    private val spaces get() = host.windowManagementState.spaces
    private val layer get() = host.windowLayer
    private val density get() = layer.resources.displayMetrics.density
    private val origin = IntArray(2)
    private var grab: Grab? = null
    val active get() = grab != null

    fun move(frame: BorderlessDesktopWindow, rawX: Float, rawY: Float, dx: Float, dy: Float): Boolean {
        if (grab == null) {
            if (!host.customization.tiledDrag.enabled || host.customization.displayMode != DesktopDisplayMode.Desktop ||
                host.hasDismissibleDesktopOverlay() || spaces.swipe.inProgress ||
                frame.windowId in host.windowManagementState.fullscreenTransitions) return false
            val focused = host.niriManager.snapshot().focusedWindow ?: return false
            if (focused.windowId != frame.windowId || focused.floating || focused.maximizedToEdges) return false
            NiriWindowMotion.cancelWindowMotion(frame)
            grab = Grab(frame)
        }
        val current = requireNotNull(grab)
        if (current.frame !== frame) return false
        current.motion(rawX, rawY, dx, dy)
        return true
    }

    fun drop(frame: BorderlessDesktopWindow, rawX: Float, rawY: Float) {
        val current = grab ?: return
        if (frame !== current.frame) return
        if (current.lifted) current.locate(rawX, rawY)
        val destination = current.destination
        val releaseAlpha = frame.alpha
        beforeLayout()
        val manager = host.niriManager
        if (destination == null) {
            host.applyWorkspaceState(manager.snapshot())
            return
        }
        val state = manager.placeWindow(frame.windowId, destination[0], destination[1])
        val target = state.focusedWindow
        if (target != null && destination[1] >= 2) {
            spaces.tabs.replace(spaces.current to target.columnId, target.windowId)
        }
        host.applyWorkspaceState(state)
        if (releaseAlpha < 1f && !AppMotion.reducedMotion(frame.context)) {
            val spring = NiriDesktopSpring(800.0)
            val fade = ValueAnimator.ofFloat(releaseAlpha, 1f).apply {
                duration = spring.durationMs
                interpolator = spring
                addUpdateListener { frame.alpha = it.animatedValue as Float }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        frame.alpha = 1f
                    }
                })
            }
            AppMotion.start(frame, fade)
        }
    }

    fun beforeLayout() {
        val current = grab ?: return
        grab = null
        current.release()
    }

    fun cancel() {
        if (!active) return
        beforeLayout()
        host.applyWorkspaceState(host.niriManager.snapshot())
    }

    fun detach(frame: BorderlessDesktopWindow) {
        if (grab?.frame === frame) beforeLayout()
    }

    private inner class Grab(val frame: BorderlessDesktopWindow) : Runnable {
        private val start = frame.currentBounds()
        private val initialZ = frame.translationZ
        private val options = host.customization.tiledDrag
        private var indicator: NiriTabIndicator? = null
        private val hint = View(layer.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                setColor(0x807fc8ff.toInt())
                cornerRadius = frame.visibleCornerRadius()
            }
        }
        private val neighbors = linkedMapOf<BorderlessDesktopWindow, Rect>()
        private var replacement: BorderlessDesktopWindow? = null
        private var motion: ValueAnimator? = null
        private var catchX = 0f
        private var catchY = 0f
        private var moveX = 0f
        private var moveY = 0f
        private var px = 0f
        private var py = 0f
        private var edge = 0f
        private var offset = 0f
        private var minScroll = 0f
        private var maxScroll = 0f
        private var lastTick = 0L
        private var rows = intArrayOf()
        private var gap = 0
        var lifted = false
            private set
        var destination: IntArray? = null
            private set

        fun motion(x: Float, y: Float, dx: Float, dy: Float) {
            moveX = dx
            moveY = dy
            if (!lifted) {
                val threshold = 256.0 * density
                val ratio = (dx.toDouble() * dx + dy.toDouble() * dy) / (threshold * threshold)
                val resistance = (ratio / (1.0 + 2.0 * ratio)).toFloat()
                frame.translationX = dx * resistance
                frame.translationY = dy * resistance
                if (ratio < 1.0) return
                lift()
            }
            if (lifted) {
                frame.translationX = dx + catchX
                frame.translationY = dy + catchY
                locate(x, y)
            }
        }

        private fun lift() {
            val state = host.niriManager.snapshot()
            val source = requireNotNull(state.focusedWindow)
            val other = state.windows.filter {
                val id = it.windowId
                id != frame.windowId && spaces.space(id) == spaces.current &&
                    id !in host.closingWindowIds && id !in host.minimizedWindowIds
            }
            val visible = other.filter { it.windowId !in spaces.hidden }.map { it.windowId }.toMutableSet()
            val sourceKey = spaces.current to source.columnId
            if (sourceKey in spaces.tabs) {
                val sibling = other.filter { it.columnId == source.columnId && !it.floating }
                    .minByOrNull { abs(it.rowIndex - source.rowIndex) }
                if (sibling != null) {
                    visible.add(sibling.windowId)
                    replacement = host.columnViews[sibling.windowId] as? BorderlessDesktopWindow
                    replacement?.visibility = View.VISIBLE
                }
            }
            if (other.none { !it.floating && it.windowId in visible }) return
            val preview = host.niriManager.previewWithout(visible.toIntArray())
            gap = preview.gap
            val tiles = preview.tiledWindows.filter { it.windowId in visible }
                .sortedWith(compareBy({ it.columnSeq }, { it.rowIndex }))
            rows = IntArray(tiles.size * 7)
            val style = host.customization.tabStyle
            for ((i, tile) in tiles.withIndex()) {
                val view = host.columnViews[tile.windowId] as BorderlessDesktopWindow
                val key = spaces.current to tile.columnId
                val tabbed = key in spaces.tabs
                val bounds = if (tabbed && style.visible(other.count { !it.floating && it.columnId == tile.columnId })) {
                    style.content(tile.bounds, density, layer.width, layer.height)
                } else tile.bounds
                neighbors[view] = Rect(bounds)
                val at = i * 7
                rows[at] = tile.windowId
                rows[at + 1] = tile.columnId
                rows[at + 2] = bounds.left
                rows[at + 3] = bounds.top
                rows[at + 4] = bounds.right
                rows[at + 5] = bounds.bottom
                rows[at + 6] = if (tabbed) 1 else 0
                NiriWindowMotion.animateBounds(view, view.currentBounds(), bounds, apply = view::applyRuleBounds)
            }
            minScroll = (tiles.first().bounds.left - layer.width).toFloat()
            maxScroll = tiles.last().bounds.right.toFloat()
            lifted = true
            indicator = spaces.indicators[sourceKey]?.also { it.dragged = true }
            hint.elevation = frame.z + density
            if (options.hint) layer.addView(hint, FrameLayout.LayoutParams(1, 1))
            frame.translationZ = initialZ + 2f * density
            if (AppMotion.reducedMotion(frame.context)) {
                frame.alpha = 0.75f
                return
            }
            val startX = frame.translationX - moveX
            val startY = frame.translationY - moveY
            val spring = NiriDesktopSpring(800.0)
            motion = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = spring.durationMs
                interpolator = spring
                addUpdateListener {
                    val remaining = 1f - (it.animatedValue as Float)
                    catchX = startX * remaining
                    catchY = startY * remaining
                    frame.translationX = moveX + catchX
                    frame.translationY = moveY + catchY
                    frame.alpha = 0.75f + 0.25f * remaining
                }
                start()
            }
        }

        fun locate(rawX: Float, rawY: Float) {
            layer.getLocationOnScreen(origin)
            px = rawX - origin[0]
            py = rawY - origin[1]
            showDestination()
            val zone = minOf(options.edge * density, layer.width / 2f)
            if (zone == 0f) return
            val x = px.coerceIn(0f, layer.width.toFloat())
            val next = when {
                x < zone -> (x - zone) / zone
                x > layer.width - zone -> (x + zone - layer.width) / zone
                else -> 0f
            }
            if (next == 0f) layer.removeCallbacks(this)
            else if (edge == 0f) {
                lastTick = SystemClock.uptimeMillis() + options.delay
                layer.postDelayed(this, options.delay.toLong())
            }
            edge = next
        }

        private fun showDestination() {
            val next = DesktopCoreNative.niriDropTarget(rows, px, py, offset.roundToInt(),
                layer.width, layer.height, gap, density)
            // A nearest gap always exists, even far out on empty desktop. Only commit inside its hit area.
            val row = rows.indices.step(7).first { rows[it] == next[0] }
            val x = px + offset
            val reach = 32f * density + gap * 0.5f
            val near = when (next[1]) {
                0 -> abs(x - rows[row + 2]) <= reach || (row == 0 && px <= 20f * density)
                1 -> abs(x - rows[row + 4]) <= reach || layer.width - px <= 20f * density
                2 -> x in rows[row + 2].toFloat()..rows[row + 4].toFloat() && abs(py - rows[row + 3]) <= reach
                else -> x in rows[row + 2].toFloat()..rows[row + 4].toFloat() && abs(py - rows[row + 5]) <= reach
            }
            if (!near || px !in 0f..layer.width.toFloat() || py !in 0f..layer.height.toFloat()) {
                destination = null
                hint.visibility = View.INVISIBLE
                return
            }
            if (next.contentEquals(destination)) return
            hint.visibility = View.VISIBLE
            destination = next
            if (!options.hint) return
            val params = hint.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = next[2]
            params.topMargin = next[3]
            params.width = next[4] - next[2]
            params.height = next[5] - next[3]
            params.gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
            hint.layoutParams = params
        }

        override fun run() {
            if (grab !== this || edge == 0f) return
            val now = SystemClock.uptimeMillis()
            val change = edge * density * options.speed * (now - lastTick).coerceAtLeast(0) / 1000f
            lastTick = now
            val next = (offset + change).coerceIn(minScroll, maxScroll)
            if (next == offset && change != 0f) return
            offset = next
            for ((view, rect) in neighbors) {
                NiriWindowMotion.cancelBounds(view)
                view.applyRuleBounds(Rect(rect).apply { offset(-this@Grab.offset.roundToInt(), 0) })
            }
            showDestination()
            layer.postOnAnimation(this)
        }

        fun release() {
            layer.removeCallbacks(this)
            motion?.cancel()
            frame.cancelTiledPress()
            if (lifted) {
                indicator?.dragged = false
                if (options.hint) layer.removeView(hint)
                replacement?.visibility = View.INVISIBLE
                frame.translationZ = initialZ
                frame.alpha = 1f
            }
            val visual = Rect(start).apply {
                offset(frame.translationX.roundToInt(), frame.translationY.roundToInt())
            }
            frame.translationX = 0f
            frame.translationY = 0f
            frame.applyRuleBounds(visual)
        }
    }
}
