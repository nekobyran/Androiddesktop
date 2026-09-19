package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import java.util.WeakHashMap
import kotlin.math.pow

/** Window motion for the desktop shell. */
object NiriWindowMotion {
    private const val NiriOpenMs = 150L
    private const val NiriCloseMs = 150L
        private val NiriWorkspaceSpring = SpringSpec(dampingRatio = 0.80, stiffness = 523.0, epsilon = 0.0001)
    private val NiriHorizontalSpring = SpringSpec(dampingRatio = 0.85, stiffness = 423.0, epsilon = 0.0001)
    private val NiriWindowMoveSpring = SpringSpec(dampingRatio = 0.75, stiffness = 323.0, epsilon = 0.0001)
    private val NiriWindowResizeSpring = SpringSpec(dampingRatio = 0.85, stiffness = 423.0, epsilon = 0.0001)
        private const val DockGenieOpenMs = 500L
    private const val DockGenieCloseMs = 500L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val operationGeneration = WeakHashMap<View, Int>()
    private val activeMorphs = WeakHashMap<View, ValueAnimator>()
    private val activeBounds = WeakHashMap<View, ValueAnimator>()
    private val minimizedSnapshots = WeakHashMap<View, Bitmap>()

    fun enterColumn(view: View, delayMs: Long = 0L) = openWindow(view, delayMs)

    fun openWindow(view: View, delayMs: Long = 0L) {
        AppMotion.cancel(view)
        cancelBounds(view)
        if (AppMotion.reducedMotion(view.context)) {
            resetTransform(view)
            return
        }
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
        val animator = ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f).apply {
            duration = NiriOpenMs
            startDelay = delayMs
            interpolator = android.animation.TimeInterpolator { input ->
                if (input >= 1f) 1f else (1.0 - 2.0.pow(-10.0 * input.toDouble())).toFloat()
            }
        }
        AppMotion.start(view, animator)
    }

    fun closeWindow(view: View, onClosed: () -> Unit) {
        beginOperation(view)
        AppMotion.cancel(view)
        cancelBounds(view)
        if (AppMotion.reducedMotion(view.context)) {
            onClosed()
            return
        }
        val animator = ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha.coerceIn(0f, 1f), 0f).apply {
            duration = NiriCloseMs
            interpolator = android.animation.TimeInterpolator { input ->
                1f - (1f - input) * (1f - input)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) onClosed()
                }
            })
        }
        AppMotion.start(view, animator)
    }

        fun animateBounds(view: View, from: Rect, to: Rect, apply: (Rect) -> Unit) {
        if (from == to) {
            apply(Rect(to))
            return
        }
        cancelBounds(view)
        if (AppMotion.reducedMotion(view.context)) {
            apply(Rect(to))
            return
        }
        val resized = from.width() != to.width() || from.height() != to.height()
        val spec = if (resized) NiriWindowResizeSpring else NiriWindowMoveSpring
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = spec.durationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { valueAnimator ->
                val p = spec.valueAt(valueAnimator.animatedFraction)
                fun lerp(a: Int, b: Int): Int = (a + (b - a) * p).toInt()
                apply(
                    Rect(
                        lerp(from.left, to.left),
                        lerp(from.top, to.top),
                        lerp(from.right, to.right),
                        lerp(from.bottom, to.bottom),
                    ),
                )
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    activeBounds.remove(view)
                }

                override fun onAnimationEnd(animation: Animator) {
                    activeBounds.remove(view)
                    if (!cancelled) apply(Rect(to))
                }
            })
        }
        activeBounds[view] = animator
        animator.start()
    }

    fun cancelBounds(view: View) {
        activeBounds.remove(view)?.cancel()
    }
    /** Returns an anchor rectangle in [root]'s local coordinate space. */
    fun anchorRect(anchor: View, root: View): RectF? {
        if (anchor.width <= 0 || anchor.height <= 0 || root.width <= 0 || root.height <= 0) return null
        val anchorLocation = IntArray(2)
        val rootLocation = IntArray(2)
        anchor.getLocationInWindow(anchorLocation)
        root.getLocationInWindow(rootLocation)
        return RectF(
            (anchorLocation[0] - rootLocation[0]).toFloat(),
            (anchorLocation[1] - rootLocation[1]).toFloat(),
            (anchorLocation[0] - rootLocation[0] + anchor.width).toFloat(),
            (anchorLocation[1] - rootLocation[1] + anchor.height).toFloat(),
        )
    }

    /**
          * Opens a newly created window from a launcher/Dock icon using the same Rust-owned Genie strip
     * warp as restore. The source is captured before this call so hiding the launcher cannot move it.

     */
    fun openFromAnchor(view: View, sourceRect: RectF, root: ViewGroup, onOpened: () -> Unit = {}) {
        val generation = beginOperation(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }
                // The owner hides the real window before the first screen frame so it cannot flash at full
        // size. Restore alpha only while drawing into the off-screen bitmap, then hide it again
        // before the compositor gets another frame.
        view.alpha = 1f
        val snapshot = captureViewSnapshot(view)
        view.alpha = 0f

        if (snapshot == null || generation != currentGeneration(view)) {
            snapshot?.recycle()
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }
        val destination = viewRectInRoot(view, root)
        if (destination == null) {
            snapshot.recycle()
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }
        AppMotion.cancel(view)
        view.alpha = 0f
        view.visibility = View.VISIBLE
        runDockGenie(
            view = view,
            root = root,
            bitmap = snapshot,
            windowRect = destination,
            dockRect = sourceRect,
            fromProgress = 1f,
            toProgress = 0f,
            durationMs = DockGenieOpenMs,
            generation = generation,
            recycleBitmap = true,
        ) {
            resetTransform(view)
            onOpened()
        }
    }

    /** Captures the current live window and collapses it into its real Dock icon. */
    fun minimizeToDock(view: View, dockAnchor: View?, root: ViewGroup, onMinimized: () -> Unit) {
        val generation = beginOperation(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.visibility = View.INVISIBLE
            onMinimized()
            return
        }
        val windowRect = viewRectInRoot(view, root)
        val dockRect = dockRect(dockAnchor, root)
        if (windowRect == null) {
            view.visibility = View.INVISIBLE
            onMinimized()
            return
        }
        captureLiveSnapshot(view) { snapshot ->
            if (generation != currentGeneration(view)) {
                snapshot?.recycle()
                return@captureLiveSnapshot
            }
            if (snapshot == null) {
                view.visibility = View.INVISIBLE
                onMinimized()
                return@captureLiveSnapshot
            }
            minimizedSnapshots.remove(view)?.recycle()
            minimizedSnapshots[view] = snapshot
            AppMotion.cancel(view)
            view.visibility = View.INVISIBLE
            runDockGenie(
                view = view,
                root = root,
                bitmap = snapshot,
                windowRect = windowRect,
                dockRect = dockRect,
                fromProgress = 0f,
                toProgress = 1f,
                durationMs = DockGenieCloseMs,
                generation = generation,
                recycleBitmap = false,
                onEnd = onMinimized,
            )
        }
    }

    /** Restores the cached pre-minimize frame from the Dock while the live Surface restarts behind it. */
        fun restoreFromDock(view: View, sourceDockRect: RectF?, root: ViewGroup, onRestored: () -> Unit = {}) {
        val generation = beginOperation(view)
        val snapshot = minimizedSnapshots.remove(view)
        if (AppMotion.reducedMotion(view.context) || snapshot == null) {
            snapshot?.recycle()
            view.visibility = View.VISIBLE
            resetTransform(view)
            onRestored()
            return
        }
        val windowRect = viewRectInRoot(view, root)
        if (windowRect == null) {
            snapshot.recycle()
            view.visibility = View.VISIBLE
            resetTransform(view)
            onRestored()
            return
        }
        AppMotion.cancel(view)
        view.alpha = 0f
        view.visibility = View.VISIBLE
        runDockGenie(
            view = view,
            root = root,
            bitmap = snapshot,
            windowRect = windowRect,
                        dockRect = sourceDockRect ?: dockRect(null, root),
            fromProgress = 1f,
            toProgress = 0f,
            durationMs = DockGenieOpenMs,
            generation = generation,
            recycleBitmap = true,
        ) {
            resetTransform(view)
            onRestored()
        }
    }

    /** Close uses a fresh live capture but does not retain it after the funnel reaches the Dock. */
    fun closeToDock(view: View, dockAnchor: View?, root: ViewGroup, onClosed: () -> Unit) {
        val generation = beginOperation(view)
        if (AppMotion.reducedMotion(view.context)) {
            onClosed()
            return
        }
        val windowRect = viewRectInRoot(view, root)
        val dockRect = dockRect(dockAnchor, root)
        if (windowRect == null) {
            onClosed()
            return
        }
        captureLiveSnapshot(view) { snapshot ->
            if (generation != currentGeneration(view)) {
                snapshot?.recycle()
                return@captureLiveSnapshot
            }
            if (snapshot == null) {
                onClosed()
                return@captureLiveSnapshot
            }
            AppMotion.cancel(view)
            view.visibility = View.INVISIBLE
            runDockGenie(
                view = view,
                root = root,
                bitmap = snapshot,
                windowRect = windowRect,
                dockRect = dockRect,
                fromProgress = 0f,
                toProgress = 1f,
                durationMs = DockGenieCloseMs,
                generation = generation,
                recycleBitmap = true,
                onEnd = onClosed,
            )
        }
    }

    fun discardSnapshot(view: View) {
        beginOperation(view)
        minimizedSnapshots.remove(view)?.recycle()
    }

        fun focusColumn(view: View, focused: Boolean) {
        // Focus must never change window geometry. Scaling an unfocused window made a click appear to
        // resize the window and also distorted the captured Genie source between focus transitions.
        AppMotion.cancel(view)
        view.scaleX = 1f
        view.scaleY = 1f
        view.alpha = 1f
        view.translationY = 0f
                view.elevation = if (focused) {
            dp(view, Material3Tokens.ElevationLevel4Dp).toFloat()
        } else {
            dp(view, Material3Tokens.ElevationLevel2Dp).toFloat()
        }

    }

        fun smoothScrollTo(scrollView: HorizontalScrollView, targetX: Int) {
        val boundedTarget = targetX.coerceAtLeast(0)
        if (AppMotion.reducedMotion(scrollView.context)) {
            scrollView.scrollTo(boundedTarget, 0)
            return
        }
        val start = scrollView.scrollX
        if (start == boundedTarget) return
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = NiriHorizontalSpring.durationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { valueAnimator ->
                val p = NiriHorizontalSpring.valueAt(valueAnimator.animatedFraction)
                scrollView.scrollTo((start + (boundedTarget - start) * p).toInt(), 0)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    scrollView.scrollTo(boundedTarget, 0)
                }
            })
        }
        AppMotion.start(scrollView, animator)
    }

    fun pulse(view: View) = AppMotion.settlePulse(view)

    private fun runDockGenie(
        view: View,
        root: ViewGroup,
        bitmap: Bitmap,
        windowRect: RectF,
        dockRect: RectF,
        fromProgress: Float,
        toProgress: Float,
        durationMs: Long,
        generation: Int,
        recycleBitmap: Boolean,
        onEnd: () -> Unit,
    ) {
        if (generation != currentGeneration(view)) {
            if (recycleBitmap && !bitmap.isRecycled) bitmap.recycle()
            return
        }
                val startedAt = SystemClock.elapsedRealtime()
        Log.d(
            "AndroiddesktopMotion",
            "dock-genie start window=${view.tag ?: "?"} from=$fromProgress to=$toProgress durationMs=$durationMs windowRect=$windowRect targetRect=$dockRect",
        )
                val overlay = DockWindowGenieOverlay(root.context).apply {
            configure(bitmap, windowRect, dockRect)
            setProgress(fromProgress)
        }


        root.addView(
            overlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val animator = ValueAnimator.ofFloat(fromProgress, toProgress).apply {
            duration = durationMs
                        // Rust owns the Genie strip geometry and local easing; keep the Android clock linear so
                        // restore/minimize remain exact geometric reverses without a second easing layer.
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { valueAnimator ->
                if (generation == currentGeneration(view)) {
                    overlay.setProgress(valueAnimator.animatedValue as Float)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                                        if (overlay.parent === root) root.removeView(overlay)
                    activeMorphs.remove(view)
                    if (recycleBitmap && !bitmap.isRecycled) bitmap.recycle()
                    Log.d(
                        "AndroiddesktopMotion",
                        "dock-genie end window=${view.tag ?: "?"} cancelled=$cancelled elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                    )
                    if (!cancelled && generation == currentGeneration(view)) onEnd()

                }
            })
        }
        activeMorphs[view] = animator
        animator.start()
    }

    private fun captureLiveSnapshot(view: View, callback: (Bitmap?) -> Unit) {
        if (view.width <= 0 || view.height <= 0) {
            callback(null)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            callback(captureViewSnapshot(view))
            return
        }
        val activity = view.context as? Activity
        if (activity == null) {
            callback(null)
            return
        }
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val source = Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(
            activity.window,
            source,
            bitmap,
            { result ->
                if (result == PixelCopy.SUCCESS) {
                    callback(maskRoundedCorners(bitmap, view.resources.displayMetrics.density * 18f))
                } else {
                    bitmap.recycle()
                    callback(null)
                }
            },
            mainHandler,
        )
    }

    private fun captureViewSnapshot(view: View): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        val raw = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(raw)
        view.draw(canvas)
        return maskRoundedCorners(raw, view.resources.displayMetrics.density * 18f)
    }

    private fun maskRoundedCorners(source: Bitmap, radiusPx: Float): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val path = Path().apply {
            addRoundRect(RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()), radiusPx, radiusPx, Path.Direction.CW)
        }
        canvas.clipPath(path)
        canvas.drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG))
        source.recycle()
        return output
    }

    private fun viewRectInRoot(view: View, root: View): RectF? {
        if (view.width <= 0 || view.height <= 0 || root.width <= 0 || root.height <= 0) return null
        val viewLocation = IntArray(2)
        val rootLocation = IntArray(2)
        view.getLocationInWindow(viewLocation)
        root.getLocationInWindow(rootLocation)
        return RectF(
            (viewLocation[0] - rootLocation[0]).toFloat(),
            (viewLocation[1] - rootLocation[1]).toFloat(),
            (viewLocation[0] - rootLocation[0] + view.width).toFloat(),
            (viewLocation[1] - rootLocation[1] + view.height).toFloat(),
        )
    }

    private fun dockRect(dockAnchor: View?, root: View): RectF {
        val exact = dockAnchor?.let { anchorRect(it, root) }
        if (exact != null) return exact
        val size = dp(root, 48).toFloat()
        val centerX = root.width / 2f
        return RectF(
            centerX - size / 2f,
            root.height - size,
            centerX + size / 2f,
            root.height.toFloat(),
        )
    }

    private fun beginOperation(view: View): Int {
        activeMorphs.remove(view)?.cancel()
        val next = (operationGeneration[view] ?: 0) + 1
        operationGeneration[view] = next
        return next
    }

        private fun currentGeneration(view: View): Int = operationGeneration[view] ?: 0

    private data class SpringSpec(
        val dampingRatio: Double,
        val stiffness: Double,
        val epsilon: Double,
    ) {
        private val omega0 = kotlin.math.sqrt(stiffness.coerceAtLeast(1.0))
        private val zeta = dampingRatio.coerceAtLeast(0.01)
        private val omegaD = omega0 * kotlin.math.sqrt((1.0 - zeta * zeta).coerceAtLeast(0.000001))
        private val durationSeconds = (
            -kotlin.math.ln(epsilon.coerceIn(0.000001, 0.1)) / (zeta * omega0)
        ).coerceIn(0.18, 0.90)
        val durationMs: Long = (durationSeconds * 1000.0).toLong().coerceAtLeast(1L)

        fun valueAt(fraction: Float): Float {
            if (fraction <= 0f) return 0f
            if (fraction >= 1f) return 1f
            val t = durationSeconds * fraction.toDouble()
            val value = if (zeta >= 1.0) {
                1.0 - (1.0 + omega0 * t) * kotlin.math.exp(-omega0 * t)
            } else {
                val envelope = kotlin.math.exp(-zeta * omega0 * t)
                val ratio = zeta / kotlin.math.sqrt((1.0 - zeta * zeta).coerceAtLeast(0.000001))
                1.0 - envelope * (kotlin.math.cos(omegaD * t) + ratio * kotlin.math.sin(omegaD * t))
            }
            return value.toFloat()
        }
    }

    private fun resetTransform(view: View) {
        view.visibility = View.VISIBLE
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.rotationY = 0f
    }

    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
}
