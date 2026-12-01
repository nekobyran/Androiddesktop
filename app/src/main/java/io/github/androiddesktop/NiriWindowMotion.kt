package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import java.util.WeakHashMap
import java.lang.ref.WeakReference
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Window motion for the desktop shell. */
object NiriWindowMotion {
    private const val NiriOpenMs = 150L
    private const val NiriCloseMs = 150L
    private const val NiriSpringStiffness = 800.0
    private const val NiriSpringEpsilon = 0.0001
    private val NiriHorizontalSpring = SpringSpec(
        dampingRatio = 1.0,
        stiffness = NiriSpringStiffness,
        epsilon = NiriSpringEpsilon,
    )
    private val NiriOpenEasing = TimeInterpolator { fraction ->
        val x = fraction.coerceIn(0f, 1f)
        ((1.0 - 2.0.pow(-10.0 * x)) / (1.0 - 2.0.pow(-10.0))).toFloat()
    }
    private val NiriCloseEasing = TimeInterpolator { fraction ->
        val x = fraction.coerceIn(0f, 1f)
        (1.0 - (1.0 - x) * (1.0 - x)).toFloat()
    }
        private const val DockGenieOpenMs = 450L
    private const val DockGenieCloseMs = 450L

    /** Baseline Dock minimize duration before the user-configured speed multiplier. */
    const val DOCK_GENIE_CLOSE_MS = DockGenieCloseMs

    private val operationGeneration = WeakHashMap<View, Int>()
    private val activeMorphs = WeakHashMap<View, ValueAnimator>()
    private val activeBounds = WeakHashMap<View, BoundsMotion>()
    /** Per-window minimized frames are owned by [previewStore] under a stable identity string. */
    private val minimizedSnapshots = WeakHashMap<View, String>()

    /**
     * Budgeted frames owned by this module for Dock previews: the minimized-window frame and the live
     * hover frame. Charging both to one budget keeps a window from holding an unlimited number of
     * full-window ARGB frames. This is a second, independent 8 MiB budget; WindowFrameCache keeps its
     * own 8 MiB budget for embedded-launch placeholders, so the whole app is not a single 8 MiB pool.
     */
    private const val PREVIEW_BUDGET_BYTES = 8 * 1024 * 1024
    private const val MINIMIZED_SNAPSHOT_IDENTITY_PREFIX = "niri-minimized:"
    private const val HOVER_PREVIEW_IDENTITY_PREFIX = "niri-hover:"
    private val previewStore = WindowFrameStore(PREVIEW_BUDGET_BYTES)
    private val hoverSnapshots = WeakHashMap<View, String>()
    private data class HoverRequest(val source: WeakReference<View>, val generation: Int)
    private val hoverRequests = WeakHashMap<ImageView, HoverRequest>()
    private val previewGenerations = WeakHashMap<ImageView, Int>()

    /**
     * Temporary frames currently owned by a running Dock-genie morph. They are recorded apart from
     * the store budget and released exactly when the morph ends, so an in-flight animation is never
     * counted as reclaimed while the overlay still draws it.
     */
    private val morphFrames = HashMap<ValueAnimator, Bitmap>()

    /** The minimize effect each window used, so restore replays the exact same mesh. */
    private val minimizedEffects = WeakHashMap<View, Int>()
    private class AnchorOpening(val generation: Int, val deadlineMs: Long, val onOpened: () -> Unit)
    private val anchorOpenings = WeakHashMap<View, AnchorOpening>()
    fun reserveOperation(view: View): Int = beginOperation(view)

    fun isCurrentOperation(view: View, generation: Int): Boolean = generation == currentGeneration(view)

    fun cancelWindowMotion(view: View): Int {
        val generation = beginOperation(view)
        AppMotion.cancel(view)
        cancelBounds(view)
        view.clipBounds = null
        resetTransform(view)
        return generation
    }

    fun openWindow(
        view: View,
        style: DesktopWindowTransitionStyle,
        delayMs: Long = 0L,
    ) {
        openWindow(view, style, delayMs, beginOperation(view))
    }

    private fun openWindow(
        view: View,
        style: DesktopWindowTransitionStyle,
        delayMs: Long,
        generation: Int,
    ) {
        if (generation != currentGeneration(view)) return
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
            view.post {
                if (view.parent != null && generation == currentGeneration(view)) {
                    openWindow(view, style, delayMs, generation)
                }
            }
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
            DesktopWindowTransitionStyle.Niri -> {
                resetTransform(view)
                view.alpha = 0f
                view.pivotX = view.width / 2f
                view.pivotY = view.height / 2f
                view.scaleX = 0.5f
                view.scaleY = 0.5f
                val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = NiriOpenMs
                    startDelay = delayMs
                    interpolator = NiriOpenEasing
                    addUpdateListener { valueAnimator ->
                        val progress = valueAnimator.animatedValue as Float
                        val scale = 0.5f + progress * 0.5f
                        view.alpha = progress
                        view.scaleX = scale
                        view.scaleY = scale
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            view.alpha = 1f
                            view.scaleX = 1f
                            view.scaleY = 1f
                        }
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
            DesktopWindowTransitionStyle.Niri -> {
                resetTransform(view)
                view.pivotX = view.width / 2f
                view.pivotY = view.height / 2f
                val animator = ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = NiriCloseMs
                    interpolator = NiriCloseEasing
                    addUpdateListener { valueAnimator ->
                        val progress = valueAnimator.animatedValue as Float
                        val scale = 0.8f + progress * 0.2f
                        view.alpha = progress
                        view.scaleX = scale
                        view.scaleY = scale
                    }
                }
                finishAnimator(animator)
            }
        }
    }

    fun animateBounds(
        view: View,
        from: Rect,
        to: Rect,
        sourceOffsetX: Int = 0,
        sourceOffsetY: Int = 0,
        onFinished: (() -> Unit)? = null,
        apply: (Rect) -> Unit,
    ) {
        if (onFinished == null && activeBounds[view] == null && from == to && AppMotion.isRunning(view)) return
        val opening = anchorOpenings[view]
        if (onFinished == null && opening != null && isCurrentOperation(view, opening.generation)) {
            retargetAnchorOpening(view, to, apply, opening)
            return
        }
        val interruptedVisual = if (onFinished != null && activeBounds[view] == null && AppMotion.isRunning(view)) {
            val base = layoutBounds(view)
            val left = base.left + view.translationX + view.pivotX * (1f - view.scaleX)
            val top = base.top + view.translationY + view.pivotY * (1f - view.scaleY)
            VisualBounds(left, top, left + base.width() * view.scaleX, top + base.height() * view.scaleY)
        } else null
        if (onFinished != null) anchorOpenings.remove(view)
        AppMotion.cancel(view)
        if (onFinished != null) {
            view.clipBounds = null
            view.alpha = 1f
            view.rotationY = 0f
        }
        val nowMs = SystemClock.uptimeMillis().toDouble()
        val timeScale = animationTimeScale(view)
        val previous = activeBounds.remove(view)
        val previousVisual = previous?.valueAtReal(nowMs)
        val previousVelocity = previous?.velocityAtReal(nowMs)
        val velocityScale = if (previous == null) 1.0 else previous.timeScale / timeScale
        previous?.animator?.cancel()

        if (previous == null && interruptedVisual == null && from == to && sourceOffsetX == 0 && sourceOffsetY == 0) {
            resetBoundsTransform(view)
            apply(Rect(to))
            onFinished?.invoke()
            return
        }
        if (AppMotion.reducedMotion(view.context)) {
            resetBoundsTransform(view)
            apply(Rect(to))
            onFinished?.invoke()
            return
        }
        val visualFrom = (previousVisual ?: interruptedVisual ?: VisualBounds.from(from)).offset(sourceOffsetX, sourceOffsetY)
        val layoutBefore = layoutBounds(view)
        val sizeChanges = layoutBefore.width() != to.width() || layoutBefore.height() != to.height()
        if (sizeChanges) apply(Rect(to))
        val base = if (sizeChanges) Rect(to) else layoutBefore
        val velocity = previousVelocity?.times(velocityScale) ?: BoundsVelocity.ZERO
        val motion = BoundsMotion(
            view = view,
            base = base,
            target = Rect(to),
            apply = apply,
            onFinished = onFinished,
            timeScale = timeScale,
            x = DampedAxis(visualFrom.left.toDouble(), velocity.x, to.left.toDouble(), nowMs * timeScale),
            y = DampedAxis(visualFrom.top.toDouble(), velocity.y, to.top.toDouble(), nowMs * timeScale),
            right = DampedAxis(visualFrom.right.toDouble(), velocity.right, to.right.toDouble(), nowMs * timeScale),
            bottom = DampedAxis(visualFrom.bottom.toDouble(), velocity.bottom, to.bottom.toDouble(), nowMs * timeScale),
        )
        val durationMs = motion.settleDurationMs().coerceAtLeast(1L)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                if (activeBounds[view] === motion) {
                    motion.applyAtReal(SystemClock.uptimeMillis().toDouble())
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || activeBounds[view] !== motion) return
                    activeBounds.remove(view)
                    resetBoundsTransform(view)
                    apply(Rect(to))
                    onFinished?.invoke()
                }
            })
        }
        motion.animator = animator
        motion.applyAtReal(nowMs)
        activeBounds[view] = motion
        animator.start()
    }

    fun retargetOpeningBounds(view: View, target: Rect, apply: (Rect) -> Unit): Boolean {
        val opening = anchorOpenings[view] ?: return false
        if (!isCurrentOperation(view, opening.generation)) return false
        if (layoutBounds(view) != target) retargetAnchorOpening(view, target, apply, opening)
        return true
    }

    fun cancelBounds(view: View) {
        val motion = activeBounds.remove(view) ?: return
        motion.animator?.cancel()
        motion.applyAtReal(SystemClock.uptimeMillis().toDouble())
        motion.apply(motion.currentBounds().toRect())
        resetBoundsTransform(view)
        motion.onFinished?.invoke()
    }
    /** Returns an anchor rectangle in [root]'s local coordinate space. */
    fun anchorRect(anchor: View, root: View): RectF? {
        if (anchor.width <= 0 || anchor.height <= 0 || root.width <= 0 || root.height <= 0) return null
        val anchorBounds = Rect()
        val rootLocation = IntArray(2)
        if (!anchor.getGlobalVisibleRect(anchorBounds)) return null
        root.getLocationOnScreen(rootLocation)
        return RectF(
            (anchorBounds.left - rootLocation[0]).toFloat(),
            (anchorBounds.top - rootLocation[1]).toFloat(),
            (anchorBounds.right - rootLocation[0]).toFloat(),
            (anchorBounds.bottom - rootLocation[1]).toFloat(),
        )
    }

    fun openFromAnchor(view: View, sourceRect: RectF, root: ViewGroup, onOpened: () -> Unit = {}) {
        val generation = beginOperation(view)
        startAnchorOpening(view, sourceRect, root, generation, onOpened)
    }

    private fun startAnchorOpening(view: View, sourceRect: RectF, root: ViewGroup, generation: Int, onOpened: () -> Unit) {
        if (view.width <= 0 || view.height <= 0 || root.width <= 0 || root.height <= 0) {
            val parent = view.parent
            view.postOnAnimation {
                if (parent != null && view.parent === parent && view.visibility == View.VISIBLE &&
                    isCurrentOperation(view, generation)) {
                    startAnchorOpening(view, sourceRect, root, generation, onOpened)
                }
            }
            return
        }
        val bounds = activeBounds.remove(view)
        if (bounds != null) {
            bounds.animator?.cancel()
            bounds.apply(Rect(bounds.target))
            resetBoundsTransform(view)
            bounds.onFinished?.invoke()
            val parent = view.parent
            view.postOnAnimation {
                if (parent != null && view.parent === parent && view.visibility == View.VISIBLE &&
                    isCurrentOperation(view, generation)) {
                    startAnchorOpening(view, sourceRect, root, generation, onOpened)
                }
            }
            return
        }
        val deadline = SystemClock.uptimeMillis() + (150.0 / animationTimeScale(view)).toLong()
        anchorOpenings[view] = AnchorOpening(generation, deadline, onOpened)
        openScaleMoveFromAnchor(view, sourceRect, root, generation, onOpened, durationMs = 150L)
    }

    private fun openScaleMoveFromAnchor(
        view: View,
        sourceRect: RectF,
        root: ViewGroup,
        generation: Int,
        onOpened: () -> Unit,
        durationMs: Long = 360L,
    ) {
        if (AppMotion.reducedMotion(view.context)) {
            anchorOpenings.remove(view)
            view.visibility = View.VISIBLE
            resetTransform(view)
            onOpened()
            return
        }
        val destination = viewRectInRoot(view, root)
        if (destination == null || destination.width() <= 0f || destination.height() <= 0f) {
            anchorOpenings.remove(view)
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
        val startScaleX = sourceRect.width() / destination.width()
        val startScaleY = sourceRect.height() / destination.height()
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
            duration = durationMs
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    val opening = anchorOpenings[view]
                    if (opening?.generation == generation) anchorOpenings.remove(view)
                    if (!cancelled && generation == currentGeneration(view)) {
                        resetTransform(view)
                        onOpened()
                    }
                }
            })
        }
        AppMotion.start(view, animator)
    }

    private fun retargetAnchorOpening(view: View, target: Rect, apply: (Rect) -> Unit, opening: AnchorOpening) {
        val base = layoutBounds(view)
        val visualLeft = base.left + view.translationX
        val visualTop = base.top + view.translationY
        val visualWidth = base.width() * view.scaleX
        val visualHeight = base.height() * view.scaleY
        val alpha = view.alpha
        anchorOpenings.remove(view)
        AppMotion.cancel(view)
        apply(Rect(target))
        view.pivotX = 0f
        view.pivotY = 0f
        view.translationX = visualLeft - target.left
        view.translationY = visualTop - target.top
        view.scaleX = visualWidth / target.width().coerceAtLeast(1)
        view.scaleY = visualHeight / target.height().coerceAtLeast(1)
        view.alpha = alpha
        val remaining = ((opening.deadlineMs - SystemClock.uptimeMillis()) * animationTimeScale(view)).toLong()
        if (remaining <= 0 || AppMotion.reducedMotion(view.context)) {
            resetTransform(view)
            opening.onOpened()
            return
        }
        anchorOpenings[view] = opening
        val animator = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, alpha, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_X, view.translationX, 0f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, 0f),
            )
            duration = remaining
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (anchorOpenings[view] === opening) anchorOpenings.remove(view)
                    if (!cancelled && isCurrentOperation(view, opening.generation)) {
                        resetTransform(view)
                        opening.onOpened()
                    }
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
        capturedFrame: Bitmap? = null,
        captureAlreadyAttempted: Boolean = false,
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
        fun useSnapshot(snapshot: Bitmap?) {
            if (generation != currentGeneration(view)) {
                if (snapshot !== capturedFrame) snapshot?.recycle()
                return
            }
            if (snapshot == null) {
                view.visibility = View.INVISIBLE
                onMinimized()
                return
            }
            val identity = minimizedIdentity(view)
            previewStore.put(identity, snapshot)
            minimizedSnapshots[view] = identity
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
        if (capturedFrame != null || captureAlreadyAttempted) useSnapshot(capturedFrame)
        else captureLiveSnapshot(view, callback = ::useSnapshot)
    }

    fun minimizePreviewScale(view: View, width: Int, height: Int): Float = minOf(
        snapshotScale(view),
        maxOf(width.toFloat() / view.width.coerceAtLeast(1), height.toFloat() / view.height.coerceAtLeast(1)),
    )

    fun captureForMinimize(view: View, generation: Int, scale: Float?, callback: (Bitmap?) -> Unit) {
        val embedded = findEmbeddedSurface(view) != null
        val parent = view.parent
        captureLiveSnapshot(view, scale ?: snapshotScale(view)) { frame ->
            val publish = Runnable {
                if (parent == null || view.parent !== parent || !isCurrentOperation(view, generation)) {
                    frame?.recycle()
                    return@Runnable
                }
                if (frame != null) {
                    val identity = minimizedIdentity(view)
                    previewStore.put(identity, frame)
                    minimizedSnapshots[view] = identity
                }
                callback(frame)
            }
            if (embedded) {
                if (parent == null || !view.post(publish)) frame?.recycle()
            } else {
                publish.run()
            }
        }
    }

    /**
     * Binds a Dock minimized-window ImageView to the window's cached preview frame. The store keeps
     * the View weakly and repoints or clears it on replacement, eviction and clear, so the View never
     * pins a frame the store no longer owns. Returns true when a minimized frame exists.
     */
    fun bindMinimizedPreview(view: View, target: ImageView): Boolean {
        invalidatePreviewRequest(target)
        val identity = minimizedSnapshots[view] ?: run {
            previewStore.dropBinding(target)
            return false
        }
        if (previewStore.get(identity) == null) {
            minimizedSnapshots.remove(view)
            minimizedEffects.remove(view)
            previewStore.dropBinding(target)
            return false
        }
        previewStore.bind(identity, target)
        return true
    }

    /** Keep the window's icon visible whenever its frame is missing or evicted. */
    fun bindMinimizedPreview(view: View, target: ImageView, fallback: Bitmap?, iconInsetPx: Int): Boolean {
        invalidatePreviewRequest(target)
        val identity = minimizedSnapshots[view] ?: minimizedIdentity(view)
        previewStore.bind(identity, target, fallback = WindowFrameStore.IconFallback(fallback, iconInsetPx))
        return previewStore.get(identity) != null
    }

    /**
     * Captures the live frame of a visible window into the preview budget and binds [target] to it.
     * [isCurrent] guards against a hover that moved to another window while the capture was pending;
     * [onUnavailable] lets a caller provide its own icon if the window has no usable frame.
     */
    fun captureHoverPreview(
        view: View,
        target: ImageView,
        isCurrent: () -> Boolean,
        onUnavailable: () -> Unit,
    ) = captureHoverPreviewInternal(view, target, null, isCurrent, onUnavailable)

    fun captureHoverPreview(
        view: View,
        target: ImageView,
        fallback: Bitmap?,
        iconInsetPx: Int,
        isCurrent: () -> Boolean,
    ) = captureHoverPreviewInternal(
        view, target, WindowFrameStore.IconFallback(fallback, iconInsetPx), isCurrent, null,
    )

    private fun captureHoverPreviewInternal(
        view: View,
        target: ImageView,
        fallback: WindowFrameStore.IconFallback?,
        isCurrent: () -> Boolean,
        onUnavailable: (() -> Unit)?,
    ) {
        if (hoverRequests[target]?.source?.get() === view) return
        val generation = invalidatePreviewRequest(target)
        hoverRequests[target] = HoverRequest(WeakReference(view), generation)
        val identity = hoverSnapshots.getOrPut(view) { previewIdentity(view, HOVER_PREVIEW_IDENTITY_PREFIX) }
        val captureScale = previewTargetScale(view, target, ImageView.ScaleType.CENTER_CROP)
        previewStore.bind(identity, target, fallback = fallback)
        captureLiveSnapshot(view, captureScale) { frame ->
            val currentRequest = hoverRequests[target]
            if (currentRequest == null || currentRequest.generation != generation ||
                currentRequest.source.get() !== view || !isCurrent()
            ) {
                if (currentRequest?.generation == generation) hoverRequests.remove(target)
                frame?.recycle()
                return@captureLiveSnapshot
            }
            hoverRequests.remove(target)
            if (frame != null) previewStore.put(identity, frame)
            if (onUnavailable != null && previewStore.get(identity) == null) onUnavailable()
        }
    }

    /** Restores the cached pre-minimize frame from the Dock while the live Surface restarts behind it. */
    fun restoreFromDock(
        view: View,
        sourceRect: RectF?,
        root: ViewGroup,
        style: DesktopWindowRestoreStyle,
        onRestored: () -> Unit = {},
    ) {
        // A pending PixelCopy from minimize must never hide a window after it is restored.
        val generation = beginOperation(view)
        val identity = minimizedSnapshots.remove(view)
        val snapshot = identity?.let { previewStore.remove(it) }
        val restoreEffect = minimizedEffects.remove(view) ?: 0
        val reduced = AppMotion.reducedMotion(view.context)
        Log.i("AndroiddesktopMotion", "restore style=${style.name} tag=${view.tag} sourceRect=$sourceRect reduced=$reduced")
        if (reduced) {
            view.visibility = View.VISIBLE
            resetTransform(view)
            onRestored()
            return
        }
        when (style) {
            DesktopWindowRestoreStyle.Genie -> {
                if (snapshot == null) {
                    openScaleMoveFromAnchor(view, sourceRect ?: dockRect(null, root), root, generation, onRestored)
                    return
                }
                val windowRect = viewRectInRoot(view, root)
                if (windowRect == null) {
                    openScaleMoveFromAnchor(view, sourceRect ?: dockRect(null, root), root, generation, onRestored)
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
                    recycleBitmap = false,
                    effect = restoreEffect,
                ) {
                    resetTransform(view)
                    onRestored()
                }
            }
            DesktopWindowRestoreStyle.ContinuousScaleMove -> {
                val source = sourceRect ?: dockRect(null, root)
                view.visibility = View.VISIBLE
                view.alpha = 1f
                openScaleMoveFromAnchor(view, source, root, generation, onRestored)
            }
        }
    }

    fun discardSnapshot(view: View) {
        beginOperation(view)
        minimizedEffects.remove(view)
        val minimizedIdentity = minimizedSnapshots.remove(view)
            ?: previewIdentitySeq[view]?.let { MINIMIZED_SNAPSHOT_IDENTITY_PREFIX + it }
        minimizedIdentity?.let { previewStore.remove(it) }
        hoverSnapshots.remove(view)?.let { previewStore.remove(it) }
        hoverRequests.entries.filter { it.value.source.get() === view }.map { it.key }
            .forEach { invalidatePreviewRequest(it) }
    }

    /** Software draw keeps background builtin previews free of overlapping foreground windows. */
    fun bindWindowPreview(view: View, target: ImageView): Boolean {
        invalidatePreviewRequest(target)
        val identity = minimizedSnapshots[view] ?: minimizedIdentity(view)
        if (view.visibility == View.VISIBLE && findEmbeddedSurface(view) == null) {
            val frame = captureViewSnapshot(view, previewTargetScale(view, target)) ?: return false
            previewStore.put(identity, frame)
            minimizedSnapshots[view] = identity
        }
        if (previewStore.get(identity) == null) return false
        previewStore.bind(identity, target)
        return true
    }

    fun unbindPreview(target: ImageView) {
        invalidatePreviewRequest(target)
        previewStore.dropBinding(target)
    }

    private fun invalidatePreviewRequest(target: ImageView): Int {
        val next = (previewGenerations[target] ?: 0) + 1
        previewGenerations[target] = next
        hoverRequests.remove(target)
        return next
    }
    /**
     * 需求 01：抓取窗口当前可见画面，作为冻结时的静态帧。走与 Dock 预览相同的
     * captureLiveSnapshot 路径（内嵌 Surface 用 PixelCopy，普通窗口用软件绘制），
     * 失败时返回 null 由控制器跳过本轮。
     */
    fun captureIdleFreezeFrame(view: View, callback: (Bitmap?) -> Unit) {
        if (view.width <= 0 || view.height <= 0) { callback(null); return }
        val embedded = findEmbeddedSurface(view)
        if (embedded != null && !embedded.hasConfirmedSurface()) { callback(null); return }
        val longest = maxOf(view.width, view.height).coerceAtLeast(1)
        val scale = minOf(1f, SNAPSHOT_MAX_EDGE_PX.toFloat() / longest)
        captureLiveSnapshot(view, scale, liveOnly = true, callback = callback)
    }

    /**
     * 需求 18：`neko window screenshot` 用的整窗截图。
     * 与冻结/预览同一条抓帧链路（内嵌 Surface 走 PixelCopy，普通窗口软件绘制），
     * 但保留原始分辨率，避免 SurfaceView 窗口截出空白图。
     */
    fun captureWindowScreenshot(view: View, callback: (Bitmap?) -> Unit) {
        if (view.width <= 0 || view.height <= 0) { callback(null); return }
        captureLiveSnapshot(view, 1f, fullResolution = true, callback = callback)
    }

    fun trimPreviews() { previewStore.trim() }
    fun clearPreviews(cancelAnimations: Boolean = false) {
        if (cancelAnimations) operationGeneration.keys.toList().forEach { beginOperation(it) }
        previewStore.clear()
        hoverRequests.clear()
        hoverSnapshots.clear()
        minimizedSnapshots.clear()
        minimizedEffects.clear()
    }

    private var previewIdentityCounter = 0L
    private val previewIdentitySeq = WeakHashMap<View, Long>()

    private fun minimizedIdentity(view: View): String = previewIdentity(view, MINIMIZED_SNAPSHOT_IDENTITY_PREFIX)

    private fun previewIdentity(view: View, prefix: String): String =
        prefix + previewIdentitySeq.getOrPut(view) { ++previewIdentityCounter }

    fun focusColumn(view: View, focused: Boolean, modal: Boolean) {
        // Focus must never interrupt window movement or change its geometry.
        val elevationDp = when {
            modal -> Material3Tokens.ElevationLevel5Dp + if (focused) 1 else 0
            focused -> Material3Tokens.ElevationLevel4Dp
            else -> Material3Tokens.ElevationLevel2Dp
        }
        view.elevation = dp(view, elevationDp).toFloat()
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
                    morphFrames.remove(animation as ValueAnimator)
                    // Published overlay frames are reclaimed by GC after display-list references clear.
                    Log.d(
                        "AndroiddesktopMotion",
                        "dock-genie end window=${view.tag ?: "?"} cancelled=$cancelled elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                    )
                    if (!cancelled && generation == currentGeneration(view)) onEnd()

                }
            })
        }
        activeMorphs[view] = animator
        morphFrames[animator] = bitmap
        animator.start()
    }

    /** All frames stay within 640px; an embedded Surface is copied without Activity-window overlap. */
    private const val SNAPSHOT_MAX_EDGE_PX = 640
    private const val SNAPSHOT_CORNER_RADIUS_DP = 18f

    private fun snapshotScale(view: View): Float {
        val longest = maxOf(view.width, view.height).coerceAtLeast(1)
        return minOf(1f, SNAPSHOT_MAX_EDGE_PX.toFloat() / longest)
    }

    private fun snapshotSize(view: View, scale: Float): Pair<Int, Int> {
        val width = (view.width * scale).toInt().coerceAtLeast(1)
        val height = (view.height * scale).toInt().coerceAtLeast(1)
        return width to height
    }

    /**
     * Dock and hover previews render into a bounded ImageView, so a capture larger than what that
     * target can display only wastes memory and software-draw time. The required scale follows the
     * target scale type: FIT_CENTER fits both edges (min), CENTER_CROP must cover both edges (max),
     * otherwise the long edge governs. Padding shrinks the drawable area. The result never exceeds
     * the animation source cap. An unmeasured target uses its declared layout size, else the cap.
     */
    private fun previewTargetScale(
        view: View,
        target: ImageView,
        frameScaleType: ImageView.ScaleType? = null,
    ): Float {
        val sourceWidth = view.width.coerceAtLeast(1)
        val sourceHeight = view.height.coerceAtLeast(1)
        val params = target.layoutParams
        val layoutWidth = if (target.width > 0) target.width else params?.width ?: 0
        val layoutHeight = if (target.height > 0) target.height else params?.height ?: 0
        val horizontalPadding = if (frameScaleType == null) target.paddingLeft + target.paddingRight else 0
        val verticalPadding = if (frameScaleType == null) target.paddingTop + target.paddingBottom else 0
        val targetWidth = (layoutWidth - horizontalPadding).coerceAtLeast(1)
        val targetHeight = (layoutHeight - verticalPadding).coerceAtLeast(1)
        val sourceCap = snapshotScale(view)
        if (layoutWidth <= 0 || layoutHeight <= 0) return sourceCap
        val widthScale = targetWidth.toFloat() / sourceWidth
        val heightScale = targetHeight.toFloat() / sourceHeight
        val needed = when (frameScaleType ?: target.scaleType) {
            ImageView.ScaleType.CENTER_CROP -> maxOf(widthScale, heightScale)
            ImageView.ScaleType.CENTER_INSIDE -> minOf(widthScale, heightScale)
            ImageView.ScaleType.FIT_CENTER,
            ImageView.ScaleType.FIT_START,
            ImageView.ScaleType.FIT_END,
            -> minOf(widthScale, heightScale)
            else -> maxOf(widthScale, heightScale)
        }
        return minOf(sourceCap, needed).coerceAtLeast(1f / maxOf(sourceWidth, sourceHeight))
    }

    private fun captureLiveSnapshot(
        view: View,
        scale: Float = snapshotScale(view),
        fullResolution: Boolean = false,
        liveOnly: Boolean = false,
        callback: (Bitmap?) -> Unit,
    ) {
        if (view.width <= 0 || view.height <= 0) {
            callback(null)
            return
        }
        val embedded = findEmbeddedSurface(view)?.takeIf { it.visibility == View.VISIBLE }
        if (embedded == null) {
            callback(captureViewSnapshot(view, scale))
            return
        }
        val windowWidth = view.width
        val windowHeight = view.height
        val contentWidth = embedded.width
        val contentHeight = embedded.height
        val density = view.resources.displayMetrics.density
        val windowLocation = IntArray(2).also(view::getLocationInWindow)
        val contentLocation = IntArray(2).also(embedded::getLocationInWindow)
        val left = contentLocation[0] - windowLocation[0]
        val top = contentLocation[1] - windowLocation[1]
        val contentBounds = Rect(left, top, left + contentWidth, top + contentHeight)
        val appWidth = (contentWidth * scale).toInt().coerceAtLeast(1)
        val appHeight = (contentHeight * scale).toInt().coerceAtLeast(1)
        embedded.capturePreviewPixels(appWidth, appHeight, fullResolution = fullResolution, liveOnly = liveOnly) { pixels ->
            val currentWindowLocation = IntArray(2).also(view::getLocationInWindow)
            val currentContentLocation = IntArray(2).also(embedded::getLocationInWindow)
            if (view.width != windowWidth || view.height != windowHeight ||
                embedded.width != contentWidth || embedded.height != contentHeight ||
                !windowLocation.contentEquals(currentWindowLocation) ||
                !contentLocation.contentEquals(currentContentLocation) ||
                view.resources.displayMetrics.density != density
            ) {
                if (pixels?.callerOwned == true) pixels.bitmap.recycle()
                callback(null)
                return@capturePreviewPixels
            }
            if (pixels == null) {
                callback(null)
                return@capturePreviewPixels
            }
            val bitmap = requireNotNull(captureViewSnapshot(view, scale))
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            canvas.drawBitmap(
                pixels.bitmap,
                null,
                contentBounds,
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            maskRoundedCornersInPlace(bitmap, scale, density)
            if (pixels.callerOwned) pixels.bitmap.recycle()
            callback(bitmap)
        }
    }

    private fun findEmbeddedSurface(view: View): EmbeddedAppSurfaceView? {
        if (view is EmbeddedAppSurfaceView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findEmbeddedSurface(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun captureViewSnapshot(view: View, scale: Float = snapshotScale(view)): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        val (width, height) = snapshotSize(view, scale)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        view.draw(canvas)
        // TextureView deliberately omits its GPU layer from a software Canvas. Our media controls
        // are outside the video area, so compose each bounded texture into that same local area.
        drawTextureSnapshots(view, view, canvas, scale)
        maskRoundedCornersInPlace(bitmap, scale, view.resources.displayMetrics.density)
        return bitmap
    }

    private fun drawTextureSnapshots(root: View, view: View, canvas: Canvas, scale: Float) {
        if (view.visibility != View.VISIBLE) return
        if (view is TextureView && view.isAvailable && view.width > 0 && view.height > 0) {
            val width = (view.width * scale).toInt().coerceIn(1, SNAPSHOT_MAX_EDGE_PX)
            val height = (view.height * scale).toInt().coerceIn(1, SNAPSHOT_MAX_EDGE_PX)
            val pixels = view.getBitmap(width, height) ?: return
            try {
                val rootAt = IntArray(2).also(root::getLocationInWindow)
                val textureAt = IntArray(2).also(view::getLocationInWindow)
                val left = textureAt[0] - rootAt[0]
                val top = textureAt[1] - rootAt[1]
                canvas.drawBitmap(pixels, null, Rect(left, top, left + view.width, top + view.height), Paint(Paint.FILTER_BITMAP_FLAG))
            } finally {
                pixels.recycle()
            }
        } else if (view is ViewGroup) {
            for (index in 0 until view.childCount) drawTextureSnapshots(root, view.getChildAt(index), canvas, scale)
        }
    }

    /**
     * Clears the pixels outside the rounded rectangle in place. The path uses an inverse fill so a
     * CLEAR paint removes the four corners the round rect does not cover; the radius follows the
     * capture scale so curvature matches the on-screen 18dp corner.
     */
    private fun maskRoundedCornersInPlace(source: Bitmap, scale: Float, density: Float) {
        val radius = SNAPSHOT_CORNER_RADIUS_DP * density * scale
        val path = Path().apply {
            fillType = Path.FillType.INVERSE_WINDING
            addRoundRect(RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()), radius, radius, Path.Direction.CW)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        Canvas(source).drawPath(path, paint)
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
        anchorOpenings.remove(view)
        val next = (operationGeneration[view] ?: 0) + 1
        operationGeneration[view] = next
        return next
    }

        private fun currentGeneration(view: View): Int = operationGeneration[view] ?: 0

    private data class VisualBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        fun offset(dx: Int, dy: Int) = VisualBounds(left + dx, top + dy, right + dx, bottom + dy)

        fun toRect(): Rect = Rect(
            left.roundToInt(),
            top.roundToInt(),
            right.roundToInt(),
            bottom.roundToInt(),
        )

        companion object {
            fun from(rect: Rect): VisualBounds = VisualBounds(
                rect.left.toFloat(),
                rect.top.toFloat(),
                rect.right.toFloat(),
                rect.bottom.toFloat(),
            )
        }
    }

    private data class BoundsVelocity(
        val x: Double,
        val y: Double,
        val right: Double,
        val bottom: Double,
    ) {
        fun times(scale: Double): BoundsVelocity =
            BoundsVelocity(x * scale, y * scale, right * scale, bottom * scale)

        companion object {
            val ZERO = BoundsVelocity(0.0, 0.0, 0.0, 0.0)
        }
    }

    private class DampedAxis(
        startValue: Double,
        initialVelocity: Double,
        private val target: Double,
        private val startMs: Double,
    ) {
        private val omega = sqrt(NiriSpringStiffness)
        private val displacement = startValue - target
        private val velocityFactor = initialVelocity + omega * displacement

        fun valueAt(nowMs: Double): Double {
            val elapsedSeconds = ((nowMs - startMs) / 1000.0).coerceAtLeast(0.0)
            return target + (displacement + velocityFactor * elapsedSeconds) *
                exp(-omega * elapsedSeconds)
        }

        fun velocityAt(nowMs: Double): Double {
            val elapsedSeconds = ((nowMs - startMs) / 1000.0).coerceAtLeast(0.0)
            return (velocityFactor - omega * (displacement + velocityFactor * elapsedSeconds)) *
                exp(-omega * elapsedSeconds)
        }

        fun settleTimeSeconds(): Double {
            if (kotlin.math.abs(displacement) <= NiriSpringEpsilon &&
                kotlin.math.abs(velocityFactor - omega * displacement) <= NiriSpringEpsilon
            ) {
                return 0.0
            }
            var high = 0.05
            while (envelopeAt(high) > NiriSpringEpsilon && high < 4.0) high *= 2.0
            var low = 0.0
            repeat(24) {
                val middle = (low + high) / 2.0
                if (envelopeAt(middle) > NiriSpringEpsilon) low = middle else high = middle
            }
            return high
        }

        private fun envelopeAt(elapsedSeconds: Double): Double =
            (kotlin.math.abs(displacement) + kotlin.math.abs(velocityFactor) * elapsedSeconds) *
                exp(-omega * elapsedSeconds)
    }

    private class BoundsMotion(
        private val view: View,
        private val base: Rect,
        val target: Rect,
        val apply: (Rect) -> Unit,
        val onFinished: (() -> Unit)?,
        val timeScale: Double,
        private val x: DampedAxis,
        private val y: DampedAxis,
        private val right: DampedAxis,
        private val bottom: DampedAxis,
    ) {
        var animator: ValueAnimator? = null

        fun applyAtReal(realNowMs: Double) {
            applyVisualBounds(
                view,
                VisualBounds(
                    x.valueAt(realNowMs * timeScale).toFloat(),
                    y.valueAt(realNowMs * timeScale).toFloat(),
                    right.valueAt(realNowMs * timeScale).toFloat(),
                    bottom.valueAt(realNowMs * timeScale).toFloat(),
                ),
                base,
            )
        }

        fun valueAtReal(realNowMs: Double): VisualBounds {
            val nowMs = realNowMs * timeScale
            return VisualBounds(
                x.valueAt(nowMs).toFloat(),
                y.valueAt(nowMs).toFloat(),
                right.valueAt(nowMs).toFloat(),
                bottom.valueAt(nowMs).toFloat(),
            )
        }

        fun currentBounds(): VisualBounds = valueAtReal(SystemClock.uptimeMillis().toDouble())

        fun velocityAtReal(realNowMs: Double): BoundsVelocity {
            val nowMs = realNowMs * timeScale
            return BoundsVelocity(
                x.velocityAt(nowMs),
                y.velocityAt(nowMs),
                right.velocityAt(nowMs),
                bottom.velocityAt(nowMs),
            )
        }

        fun settleDurationMs(): Long {
            val seconds = maxOf(
                x.settleTimeSeconds(),
                y.settleTimeSeconds(),
                right.settleTimeSeconds(),
                bottom.settleTimeSeconds(),
            )
            return ceil(seconds * 1000.0).toLong()
        }
    }

    private fun layoutBounds(view: View): Rect {
        val params = view.layoutParams as? FrameLayout.LayoutParams
        val left = params?.leftMargin ?: view.left
        val top = params?.topMargin ?: view.top
        val width = if (params != null && params.width > 0) params.width else view.width
        val height = if (params != null && params.height > 0) params.height else view.height
        return Rect(left, top, left + width, top + height)
    }

    private fun applyVisualBounds(view: View, visual: VisualBounds, base: Rect) {
        val baseWidth = base.width().coerceAtLeast(1)
        val baseHeight = base.height().coerceAtLeast(1)
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = (visual.right - visual.left) / baseWidth
        view.scaleY = (visual.bottom - visual.top) / baseHeight
        view.translationX = visual.left - base.left
        view.translationY = visual.top - base.top
    }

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
        resetBoundsTransform(view)
        view.rotationY = 0f
    }

    private fun resetBoundsTransform(view: View) {
        view.pivotX = 0f
        view.pivotY = 0f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    private fun animationTimeScale(view: View): Double {
        val scale = Settings.Global.getFloat(
            view.context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        return 1.0 / scale.coerceAtLeast(0.001f)
    }

    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
}
