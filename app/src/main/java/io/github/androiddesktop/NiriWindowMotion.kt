package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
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
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import java.util.WeakHashMap
import java.lang.ref.WeakReference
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

    private val operationGeneration = WeakHashMap<View, Int>()
    private val activeMorphs = WeakHashMap<View, ValueAnimator>()
    private val activeBounds = WeakHashMap<View, ValueAnimator>()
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
    private const val HOVER_PREVIEW_IDENTITY = HOVER_PREVIEW_IDENTITY_PREFIX + "current"
    private val previewStore = WindowFrameStore(PREVIEW_BUDGET_BYTES)
    private var hoverSource: WeakReference<View>? = null

    /**
     * Temporary frames currently owned by a running Dock-genie morph. They are recorded apart from
     * the store budget and released exactly when the morph ends, so an in-flight animation is never
     * counted as reclaimed while the overlay still draws it.
     */
    private val morphFrames = HashMap<ValueAnimator, Bitmap>()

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
        generation: Int,
        onOpened: () -> Unit,
    ) {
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
    }

    /**
     * Binds a Dock minimized-window ImageView to the window's cached preview frame. The store keeps
     * the View weakly and repoints or clears it on replacement, eviction and clear, so the View never
     * pins a frame the store no longer owns. Returns true when a minimized frame exists.
     */
    fun bindMinimizedPreview(view: View, target: ImageView): Boolean {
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

    /**
     * Captures the live frame of a visible window into the preview budget and binds [target] to it.
     * [isCurrent] guards against a hover that moved to another window while the capture was pending;
     * [onUnavailable] lets the caller show its app-icon fallback.
     */
    fun captureHoverPreview(
        view: View,
        target: ImageView,
        isCurrent: () -> Boolean,
        onUnavailable: () -> Unit,
    ) {
        captureLiveSnapshot(view, previewTargetScale(view, target)) { frame ->
            if (frame == null || !isCurrent()) {
                frame?.recycle()
                if (isCurrent()) onUnavailable()
                return@captureLiveSnapshot
            }
            hoverSource = WeakReference(view)
            previewStore.put(HOVER_PREVIEW_IDENTITY, frame)
            previewStore.bind(HOVER_PREVIEW_IDENTITY, target)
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
        minimizedSnapshots.remove(view)?.let { previewStore.remove(it) }
        if (hoverSource?.get() === view) {
            previewStore.remove(HOVER_PREVIEW_IDENTITY)
            hoverSource = null
        }
    }

    /** Software draw keeps background builtin previews free of overlapping foreground windows. */
    fun bindWindowPreview(view: View, target: ImageView): Boolean {
        val identity = minimizedSnapshots[view] ?: minimizedIdentity(view)
        if (view.visibility == View.VISIBLE) {
            val frame = captureViewSnapshot(view, previewTargetScale(view, target)) ?: return false
            previewStore.put(identity, frame)
            minimizedSnapshots[view] = identity
        }
        if (previewStore.get(identity) == null) return false
        previewStore.bind(identity, target)
        return true
    }

    fun unbindPreview(target: ImageView) { previewStore.dropBinding(target) }
    fun trimPreviews() { previewStore.trim() }
    fun clearPreviews(cancelAnimations: Boolean = false) {
        if (cancelAnimations) operationGeneration.keys.toList().forEach { beginOperation(it) }
        previewStore.clear()
        hoverSource = null
        minimizedSnapshots.clear()
        minimizedEffects.clear()
    }

    private var minimizedIdentityCounter = 0
    private val minimizedIdentitySeq = WeakHashMap<View, Int>()

    private fun minimizedIdentity(view: View): String {
        val tag = view.tag
        if (tag is Int) return "$MINIMIZED_SNAPSHOT_IDENTITY_PREFIX$tag"
        val seq = minimizedIdentitySeq.getOrPut(view) { ++minimizedIdentityCounter }
        return "$MINIMIZED_SNAPSHOT_IDENTITY_PREFIX$seq"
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
    private fun previewTargetScale(view: View, target: ImageView): Float {
        val sourceWidth = view.width.coerceAtLeast(1)
        val sourceHeight = view.height.coerceAtLeast(1)
        val params = target.layoutParams
        val layoutWidth = if (target.width > 0) target.width else params?.width ?: 0
        val layoutHeight = if (target.height > 0) target.height else params?.height ?: 0
        val targetWidth = (layoutWidth - target.paddingLeft - target.paddingRight).coerceAtLeast(1)
        val targetHeight = (layoutHeight - target.paddingTop - target.paddingBottom).coerceAtLeast(1)
        val sourceCap = snapshotScale(view)
        if (layoutWidth <= 0 || layoutHeight <= 0) return sourceCap
        val widthScale = targetWidth.toFloat() / sourceWidth
        val heightScale = targetHeight.toFloat() / sourceHeight
        val needed = when (target.scaleType) {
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
        callback: (Bitmap?) -> Unit,
    ) {
        if (view.width <= 0 || view.height <= 0) {
            callback(null)
            return
        }
        val embedded = findEmbeddedSurface(view)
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
        embedded.capturePreviewPixels(appWidth, appHeight) { pixels ->
            if (pixels == null) {
                callback(null)
                return@capturePreviewPixels
            }
            val currentWindowLocation = IntArray(2).also(view::getLocationInWindow)
            val currentContentLocation = IntArray(2).also(embedded::getLocationInWindow)
            if (view.width != windowWidth || view.height != windowHeight ||
                embedded.width != contentWidth || embedded.height != contentHeight ||
                !windowLocation.contentEquals(currentWindowLocation) ||
                !contentLocation.contentEquals(currentContentLocation) ||
                view.resources.displayMetrics.density != density
            ) {
                if (pixels.callerOwned) pixels.bitmap.recycle()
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
