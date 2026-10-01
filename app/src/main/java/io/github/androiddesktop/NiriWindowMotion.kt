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
        private const val NiriSpringMs = 420L
    private val NiriHorizontalSpring = SpringSpec(dampingRatio = 0.85, stiffness = 423.0, epsilon = 0.0001)
        private const val DockGenieOpenMs = 450L
    private const val DockGenieCloseMs = 450L

    /** Baseline Dock minimize duration before the user-configured speed multiplier. */
    const val DOCK_GENIE_CLOSE_MS = DockGenieCloseMs

    private val mainHandler = Handler(Looper.getMainLooper())
    private val operationGeneration = WeakHashMap<View, Int>()
    private val activeMorphs = WeakHashMap<View, ValueAnimator>()
    private val activeBounds = WeakHashMap<View, ValueAnimator>()
    private val minimizedSnapshots = WeakHashMap<View, Bitmap>()

    /** The minimize effect each window used, so restore replays the exact same mesh. */
    private val minimizedEffects = WeakHashMap<View, Int>()
    fun openWindow(
        view: View,
        style: DesktopWindowTransitionStyle,
        delayMs: Long = 0L,
    ) {
        AppMotion.cancel(view)
        cancelBounds(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.clipBounds = null
            resetTransform(view)
            return
        }
        if (view.width <= 0 || view.height <= 0) {
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.post { if (view.parent != null) openWindow(view, style, delayMs) }
            return
        }
        Log.i("AndroiddesktopMotion", "open style=${style.name} tag=${view.tag}")
        view.visibility = View.VISIBLE
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        when (style) {
            DesktopWindowTransitionStyle.OvershootScale -> {
                view.clipBounds = null
                view.alpha = 0f
                view.scaleX = 1.085f
                view.scaleY = 1.085f
                view.translationX = 0f
                view.translationY = 0f
                val animator = AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f),
                        ObjectAnimator.ofFloat(view, View.SCALE_X, 1.085f, 1f),
                        ObjectAnimator.ofFloat(view, View.SCALE_Y, 1.085f, 1f),
                    )
                    duration = 260L
                    startDelay = delayMs
                    interpolator = MotionTokens.EaseOut
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) = resetTransform(view)
                    })
                }
                AppMotion.start(view, animator)
            }
            DesktopWindowTransitionStyle.CenterReveal -> {
                resetTransform(view)
                view.alpha = 1f
                val width = view.width.coerceAtLeast(1)
                val height = view.height.coerceAtLeast(1)
                val centerX = width / 2
                val centerY = height / 2
                val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 280L
                    startDelay = delayMs
                    interpolator = MotionTokens.EaseOut
                    addUpdateListener { valueAnimator ->
                        val p = valueAnimator.animatedValue as Float
                        val left = (centerX * (1f - p)).toInt()
                        val top = (centerY * (1f - p)).toInt()
                        val right = (centerX + (width - centerX) * p).toInt().coerceAtLeast(left + 1)
                        val bottom = (centerY + (height - centerY) * p).toInt().coerceAtLeast(top + 1)
                        view.clipBounds = Rect(left, top, right, bottom)
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) { view.clipBounds = null }
                        override fun onAnimationCancel(animation: Animator) { view.clipBounds = null }
                    })
                }
                AppMotion.start(view, animator)
            }
            DesktopWindowTransitionStyle.VerticalReveal -> {
                resetTransform(view)
                view.alpha = 1f
                val width = view.width.coerceAtLeast(1)
                val height = view.height.coerceAtLeast(1)
                val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 260L
                    startDelay = delayMs
                    interpolator = MotionTokens.EaseOut
                    addUpdateListener { valueAnimator ->
                        val p = valueAnimator.animatedValue as Float
                        view.clipBounds = Rect(0, 0, width, (height * p).toInt().coerceAtLeast(1))
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) { view.clipBounds = null }
                        override fun onAnimationCancel(animation: Animator) { view.clipBounds = null }
                    })
                }
                AppMotion.start(view, animator)
            }
        }
    }

    fun closeWindow(
        view: View,
        style: DesktopWindowTransitionStyle,
        onClosed: () -> Unit,
    ) {
        beginOperation(view)
        AppMotion.cancel(view)
        cancelBounds(view)
        val reduced = AppMotion.reducedMotion(view.context)
        Log.i("AndroiddesktopMotion", "close requested style=${style.name} tag=${view.tag} reduced=$reduced")
        if (reduced) {
            onClosed()
            return
        }
        if (view.width <= 0 || view.height <= 0) {
            onClosed()
            return
        }
        Log.i("AndroiddesktopMotion", "close style=${style.name} tag=${view.tag}")
        fun finishAnimator(animator: Animator) {
            animator.addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    view.clipBounds = null
                    if (!cancelled) onClosed()
                }
            })
            AppMotion.start(view, animator)
        }
        when (style) {
            DesktopWindowTransitionStyle.OvershootScale -> {
                view.clipBounds = null
                val animator = AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha.coerceIn(0f, 1f), 0f),
                        ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1.085f),
                        ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 1.085f),
                    )
                    duration = 220L
                    interpolator = MotionTokens.EaseOut
                }
                finishAnimator(animator)
            }
            DesktopWindowTransitionStyle.CenterReveal -> {
                resetTransform(view)
                val width = view.width.coerceAtLeast(1)
                val height = view.height.coerceAtLeast(1)
                val centerX = width / 2
                val centerY = height / 2
                val animator = ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = 240L
                    interpolator = MotionTokens.EaseOut
                    addUpdateListener { valueAnimator ->
                        val p = valueAnimator.animatedValue as Float
                        val left = (centerX * (1f - p)).toInt()
                        val top = (centerY * (1f - p)).toInt()
                        val right = (centerX + (width - centerX) * p).toInt().coerceAtLeast(left + 1)
                        val bottom = (centerY + (height - centerY) * p).toInt().coerceAtLeast(top + 1)
                        view.clipBounds = Rect(left, top, right, bottom)
                    }
                }
                finishAnimator(animator)
            }
            DesktopWindowTransitionStyle.VerticalReveal -> {
                resetTransform(view)
                val width = view.width.coerceAtLeast(1)
                val height = view.height.coerceAtLeast(1)
                val animator = ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = 220L
                    interpolator = MotionTokens.EaseOut
                    addUpdateListener { valueAnimator ->
                        val p = valueAnimator.animatedValue as Float
                        view.clipBounds = Rect(0, 0, width, (height * p).toInt().coerceAtLeast(1))
                    }
                }
                finishAnimator(animator)
            }
        }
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
        val omega = kotlin.math.sqrt(800.0)
        val durationSeconds = NiriSpringMs / 1000.0
        fun springAt(fraction: Float): Float {
            if (fraction >= 1f) return 1f
            val seconds = durationSeconds * fraction.toDouble()
            val raw = 1.0 - (1.0 + omega * seconds) * kotlin.math.exp(-omega * seconds)
            val end = 1.0 - (1.0 + omega * durationSeconds) * kotlin.math.exp(-omega * durationSeconds)
            return (raw / end).coerceIn(0.0, 1.0).toFloat()
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = NiriSpringMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { valueAnimator ->
                val p = springAt(valueAnimator.animatedFraction)
                fun lerp(a: Int, b: Int): Int = (a + (b - a) * p).toInt()
                apply(Rect(lerp(from.left, to.left), lerp(from.top, to.top), lerp(from.right, to.right), lerp(from.bottom, to.bottom)))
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

        fun openFromAnchor(view: View, sourceRect: RectF, root: ViewGroup, onOpened: () -> Unit = {}) {
        val generation = beginOperation(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }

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

    private fun openScaleMoveFromAnchor(
        view: View,
        sourceRect: RectF,
        root: ViewGroup,
        onOpened: () -> Unit,
    ) {
        val generation = beginOperation(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }
        val destination = viewRectInRoot(view, root)
        if (destination == null || destination.width() <= 0f || destination.height() <= 0f) {
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }
        AppMotion.cancel(view)
        view.visibility = View.VISIBLE
        view.clipBounds = null
        view.pivotX = 0f
        view.pivotY = 0f
        val startScaleX = (sourceRect.width() / destination.width()).coerceIn(0.08f, 1.4f)
        val startScaleY = (sourceRect.height() / destination.height()).coerceIn(0.08f, 1.4f)
        val startTranslationX = sourceRect.left - destination.left
        val startTranslationY = sourceRect.top - destination.top
        view.alpha = 0.72f
        view.scaleX = startScaleX
        view.scaleY = startScaleY
        view.translationX = startTranslationX
        view.translationY = startTranslationY
        val animator = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, 0.72f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, startScaleX, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, startScaleY, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_X, startTranslationX, 0f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, startTranslationY, 0f),
            )
            duration = 360L
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (generation == currentGeneration(view)) resetTransform(view)
                    if (!cancelled) onOpened()
                }
            })
        }
        AppMotion.start(view, animator)
    }
    /** Captures the current live window and collapses it into its real Dock icon. */
    fun minimizeToDock(
        view: View,
        dockAnchor: View?,
        root: ViewGroup,
        durationMs: Long = DockGenieCloseMs,
        effect: Int = 0,
        anchorOffsetPx: Int = 0,
        onMinimized: () -> Unit,
    ) {
        val generation = beginOperation(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.visibility = View.INVISIBLE
            onMinimized()
            return
        }
        val windowRect = viewRectInRoot(view, root)
        val dockRect = dockRect(dockAnchor, root, anchorOffsetPx)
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
            minimizedEffects[view] = effect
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
                durationMs = durationMs,
                generation = generation,
                recycleBitmap = false,
                effect = effect,
                onEnd = onMinimized,
            )
        }
    }

    /**
     * The pre-minimize frame cached while a window sits in the Dock, or null when the window is
     * not minimized. The Dock uses it to draw the minimized-window preview without re-capturing.
     */
    fun minimizedSnapshot(view: View): Bitmap? = minimizedSnapshots[view]

    /** Live frame of a visible window, used by the Dock hover preview. */
    fun captureThumbnail(view: View, callback: (Bitmap?) -> Unit) = captureLiveSnapshot(view, callback)

    /**
     * 最小化时动态刷新窗口内容：窗口此时是 INVISIBLE，PixelCopy 抓不到它的画面，所以这里直接
     * 用 View 软件绘制重新渲染一帧，替换 Dock 里缓存的那张缩略图。返回新的位图供 Dock 立即换图。
     */
    fun refreshMinimizedSnapshot(view: View): Bitmap? {
        if (!minimizedSnapshots.containsKey(view)) return null
        val fresh = captureViewSnapshot(view) ?: return null
        val previous = minimizedSnapshots.put(view, fresh)
        if (previous != null && previous !== fresh && !previous.isRecycled) previous.recycle()
        return fresh
    }

    /** Restores the cached pre-minimize frame from the Dock while the live Surface restarts behind it. */
    fun restoreFromDock(
        view: View,
        sourceRect: RectF?,
        root: ViewGroup,
        style: DesktopWindowRestoreStyle,
        onRestored: () -> Unit = {},
    ) {
        val snapshot = minimizedSnapshots.remove(view)
        val restoreEffect = minimizedEffects.remove(view) ?: 0
        val reduced = AppMotion.reducedMotion(view.context)
        Log.i("AndroiddesktopMotion", "restore style=${style.name} tag=${view.tag} sourceRect=$sourceRect reduced=$reduced")
        if (reduced) {
            snapshot?.recycle()
            view.visibility = View.VISIBLE
            resetTransform(view)
            onRestored()
            return
        }
        when (style) {
            DesktopWindowRestoreStyle.Genie -> {
                if (snapshot == null) {
                    view.visibility = View.VISIBLE
                    resetTransform(view)
                    onRestored()
                    return
                }
                val generation = beginOperation(view)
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
                    dockRect = sourceRect ?: dockRect(null, root),
                    fromProgress = 1f,
                    toProgress = 0f,
                    durationMs = DockGenieOpenMs,
                    generation = generation,
                    recycleBitmap = true,
                    effect = restoreEffect,
                ) {
                    resetTransform(view)
                    onRestored()
                }
            }
            DesktopWindowRestoreStyle.ContinuousScaleMove -> {
                snapshot?.recycle()
                val source = sourceRect ?: dockRect(null, root)
                view.visibility = View.VISIBLE
                view.alpha = 1f
                openScaleMoveFromAnchor(view, source, root, onRestored)
            }
        }
    }

    fun discardSnapshot(view: View) {
        beginOperation(view)
        minimizedEffects.remove(view)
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
        effect: Int = 0,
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
            configure(bitmap, windowRect, dockRect, effect)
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
                    Log.w("AndroiddesktopMotion", "PixelCopy failed result=$result tag=${view.tag}; using View snapshot")
                    callback(captureViewSnapshot(view))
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

    private fun dockRect(dockAnchor: View?, root: View, offsetPx: Int = 0): RectF {
        val exact = dockAnchor?.let { anchorRect(it, root) }
        if (exact != null) {
            if (offsetPx != 0) exact.offset(offsetPx.toFloat(), 0f)
            return exact
        }
        val size = dp(root, 48).toFloat()
        val centerX = root.width / 2f + offsetPx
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
