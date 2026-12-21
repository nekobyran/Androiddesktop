package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Render the inactive side of a workspace transition without resuming its applications. */
internal class WorkspaceSlide {
    private var layer: FrameLayout? = null
    private var preview: FrameLayout? = null
    private var previewId: Int? = null
    private var relativeY = 0f
    private var animator: ValueAnimator? = null

    fun clear() {
        val running = animator
        animator = null
        running?.cancel()
        val host = layer ?: return
        preview?.let { scene ->
            for (i in 0 until scene.childCount) NiriWindowMotion.unbindPreview(scene.getChildAt(i) as ImageView)
            (host.parent as? android.view.ViewGroup)?.overlay?.remove(scene)
        }
        host.translationY = 0f
        preview = null
        previewId = null
        layer = null
    }

    private fun populate(host: MainActivity.DesktopHost, space: Int?, only: Set<Int>? = null) {
        if (only == null && layer === host.windowLayer && previewId == space && animator == null) return
        clear()
        val parent = host.windowLayer
        layer = parent
        previewId = space
        if (space == null) return
        val state = host.windowManagementState.spaces
        val snapshot = host.niriManager.snapshot()
        val scene = FrameLayout(host.hostActivity)
        val viewport = Rect(0, 0, parent.width, parent.height)
        for (window in snapshot.windows.sortedBy { it.floating }) {
            val id = window.windowId
            if (only != null && id !in only) continue
            if (state.space(id) != space || id in host.closingWindowIds || id in host.minimizedWindowIds) continue
            val selected = state.tabs[space to window.columnId]
            if (!window.floating && selected != null && selected != id) continue
            val view = host.columnViews[id] ?: continue
            val bounds = Rect(view.left, view.top, view.right, view.bottom)
            if (!Rect.intersects(viewport, bounds)) continue
            val image = ImageView(scene.context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
            if (!NiriWindowMotion.bindWindowPreview(view, image)) {
                image.scaleType = ImageView.ScaleType.CENTER
                image.background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, host.dp(16))
                image.setImageDrawable(host.resolveLauncherIconFast(window.app))
            }
            scene.addView(image, FrameLayout.LayoutParams(bounds.width(), bounds.height()).apply {
                leftMargin = bounds.left
                topMargin = bounds.top
            })
        }
        scene.measure(
            View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(parent.height, View.MeasureSpec.EXACTLY),
        )
        scene.layout(parent.left, parent.top, parent.right, parent.bottom)
        (parent.parent as android.view.ViewGroup).overlay.add(scene)
        preview = scene
    }

    private fun stride(parent: FrameLayout) = parent.height + (parent.height * 0.1f).roundToInt()

    fun drag(host: MainActivity.DesktopHost, neighbor: Int?, progress: Float) {
        populate(host, neighbor)
        val parent = host.windowLayer
        val offset = stride(parent)
        parent.translationY = -progress * offset
        relativeY = if (progress > 0) offset.toFloat() else -offset.toFloat()
        preview?.translationY = parent.translationY + relativeY
    }

    fun outgoing(host: MainActivity.DesktopHost, current: Int) = populate(host, current)

    fun send(host: MainActivity.DesktopHost, space: Int, moving: Set<Int>, direction: Int) {
        populate(host, space, moving)
        val scene = preview ?: return
        val distance = direction * stride(host.windowLayer)
        play(NiriDesktopSpring(800.0)) { progress ->
            scene.translationY = (distance * progress).toFloat()
        }
    }

    fun settle(host: MainActivity.DesktopHost, direction: Int, progress: Float, velocity: Float) {
        val parent = host.windowLayer
        val offset = stride(parent)
        relativeY = -direction * offset.toFloat()
        val from = direction - progress
        if (abs(from) < 0.001f || AppMotion.reducedMotion(host.hostActivity)) {
            clear()
            return
        }
        animate(parent, from, velocity / from)
    }

    fun rebound(host: MainActivity.DesktopHost, progress: Float) {
        if (progress == 0f || AppMotion.reducedMotion(host.hostActivity)) clear()
        else animate(host.windowLayer, -progress, 0f)
    }

    private fun animate(parent: FrameLayout, from: Float, speed: Float) {
        val spring = NiriDesktopSpring(1000.0, speed.toDouble())
        parent.translationY = stride(parent) * from
        preview?.translationY = parent.translationY + relativeY
        val startOffset = parent.translationY
        play(spring) { progress ->
            parent.translationY = (startOffset * (1.0 - progress)).toFloat()
            preview?.translationY = parent.translationY + relativeY
        }
    }

    private fun play(spring: NiriDesktopSpring, render: (Double) -> Unit) {
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = spring.durationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val ms = (it.animatedFraction * duration).roundToInt()
                render(spring.progressAtMillis(ms))
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animator === animation) {
                        animator = null
                        clear()
                    }
                }
            })
        }
        animator?.start()
    }
}
