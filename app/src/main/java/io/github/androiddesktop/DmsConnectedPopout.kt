package io.github.androiddesktop

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Continuous bars use the DMS connector. Segmented bars scale an independent card. */
internal class DmsConnectedPopout(
    private val activity: Activity,
    private val panelSurface: (Float) -> View,
    private val onDismiss: () -> Unit,
) {
    companion object {
        private const val SHORT_ANIMATION_MS = 150L
        private const val MORPH_MAX_MS = 240L
        private const val EMERGE_OFFSET_DP = 16f
        private const val EMERGE_SCALE = 0.96f
        private const val CARD_START_SCALE = 0.74f
        private const val CARD_OPEN_MS = 300L
        private const val CARD_GAP_DP = 8f
        private const val SEAM_OVERLAP_DP = 1f
        private const val CONTENT_MIN_HEIGHT_DP = 40
        private const val MODE_POPUP = 1
        private const val MODE_ANCHOR = 2
        private const val MODE_PASS_THROUGH = 3
        private const val MODE_OUTSIDE = 4

        private val OpeningInterpolator: TimeInterpolator =
            PathInterpolator(0f, 0f, 0f, 1f)
        private val MorphInterpolator: TimeInterpolator = MotionTokens.Underdamped
        private val EmphasizedSpline: TimeInterpolator = PathInterpolator(
            Path().apply {
                moveTo(0f, 0f)
                cubicTo(0.05f, 0f, 0.133333f, 0.06f, 0.166667f, 0.40f)
                cubicTo(0.208333f, 0.82f, 0.25f, 1f, 1f, 1f)
            }
        )
    }

    private var overlay: OverlayRoot? = null
    private var overlayHost: FrameLayout? = null
    private var surfaceView: ConnectedSurfaceView? = null
    private var contentHost: ClipHost? = null
    private var bodyAnimator: ValueAnimator? = null
    private var geometryEndAction: (() -> Unit)? = null

    private var showing = false
    private var closing = false
    private var dismissNotified = false
    private var currentAnchor: View? = null
    private var currentWrapper: FrameLayout? = null
    private var segmented = false
    private var fullWidth = false
    private var contour: IslandContour? = null
    private var backdrop: View? = null
    private var fromIsland = false

    fun refreshIslandHeader() {
        if (contour != null) contentHost?.invalidate()
    }
    private var cardPivot = 0f

    private val body = RectF()
    private val barTouchRect = RectF()
    private var omitStartConnector = false
    private var omitEndConnector = false
    private var barEdge = 0f
    private var safeLeft = 0f
    private var safeRight = 0f
    private var emergeProgress = 1f

    private val density = activity.resources.displayMetrics.density
    private var radiusPx = DesktopShape.RADIUS_DP * density
    private val seamOverlapPx = SEAM_OVERLAP_DP * density
    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()

    val isShowing: Boolean
        get() = showing

    /**
     * 打开或切换到目标弹层。
     *
     * @param requestedWidthPx / requestedHeightPx 为 Controller 已算好的精确像素尺寸；
     *        传 0 时分别回落到 widthDp 与内容测量值。
     * @param bodyX / topY 为屏幕坐标下的精确落点（与现有 showPanel 的 screenX/screenY 一致）；
     *        传 -1 时按锚点与顶栏下沿自动计算。
     *        Controller 可复用同一个 anchor 表示不同二级页面；同一个 anchor 再次
     *        show 不会自动关闭，仅在 overlay 的真实锚点 tap 时关闭。
     */
    fun show(
        bar: View,
        anchor: View?,
        content: View,
        widthDp: Int,
        surfaceColor: Int,
        requestedWidthPx: Int = 0,
        requestedHeightPx: Int = 0,
        bodyX: Int = -1,
        topY: Int = -1,
        connectedRadiusDp: Int = DesktopShape.RADIUS_DP,
    ) {
        radiusPx = connectedRadiusDp * density
        val host = resolveHost() ?: return
        if (overlay != null && overlayHost !== host) {
            hardRemoveOverlay()
        }
        val layout = bar as? DesktopTopBarLayout
        // A continuous bar owns one connected surface, including its clock and notification anchor.
        val island = layout != null && anchor === layout.center &&
            (layout.layoutStyle == DesktopTopBarLayoutStyle.TripleSection ||
                layout.layoutStyle == DesktopTopBarLayoutStyle.Floating)
        val continuous = layout?.layoutStyle == DesktopTopBarLayoutStyle.FullWidth
        val useCard = island || layout?.layoutStyle == DesktopTopBarLayoutStyle.TripleSection
        if (overlay != null && (continuous != fullWidth || segmented != useCard || island != fromIsland || (!showing && !useCard))) hardRemoveOverlay()
        fullWidth = continuous
        segmented = useCard
        fromIsland = island
        if (island) content.setPadding(0, requireNotNull(anchor).height, 0, 0)
        cancelGeometry()
        closing = false
        dismissNotified = false

        val target = calculateTarget(
            bar = bar,
            anchor = anchor,
            content = content,
            widthDp = widthDp,
            requestedWidthPx = requestedWidthPx,
            requestedHeightPx = requestedHeightPx,
            bodyX = bodyX,
            topY = topY,
        ) ?: run {
            hardRemoveOverlay()
            notifyDismiss()
            return
        }

        ensureOverlay(host, surfaceColor)
        val wasVisible = overlay?.isAttachedToWindow == true && !body.isEmpty
        val resumeCard = segmented && wasVisible && currentAnchor === anchor
        val switching = wasVisible && !segmented
        showing = true
        currentAnchor = anchor
        val from = if (switching) RectF(body) else RectF(target.body)
        val durationMs = if (switching) morphDurationMs(from, target.body) else SHORT_ANIMATION_MS
        val fromProgress = if (switching || resumeCard) emergeProgress else 0f
        val fromBarEdge = if (switching) barEdge else target.bar.bottom
        emergeProgress = fromProgress
        body.set(from)
        barTouchRect.set(target.barTouch)
        barEdge = fromBarEdge
        safeLeft = target.safeLeft
        safeRight = target.safeRight
        if (segmented) {
            cardPivot = (target.anchorCenter - body.left).coerceIn(0f, body.width())
            contentHost?.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = radiusPx
            }
        }

        if (fromIsland && contour == null) {
            contour = IslandContour(requireNotNull(layout), requireNotNull(contentHost))
        }
        installContent(
            content = content,
            width = target.width,
            height = target.height,
            animateIn = switching,
        )
        layoutContent()
        invalidateSurface(surfaceColor)

        val reduced = AppMotion.reducedMotion(activity)
        if (reduced) {
            emergeProgress = 1f
            body.set(target.body)
            barEdge = target.bar.bottom
            layoutContent()
            invalidateSurface(surfaceColor)
            return
        }

        if (switching) {
            animateBody(
                from = from,
                to = target.body,
                interpolator = MorphInterpolator,
                durationMs = durationMs,
                fromProgress = fromProgress,
                fromBarEdge = fromBarEdge,
                toBarEdge = target.bar.bottom,
                onEnd = null,
            )
        } else {
            animateEmerge(
                from = fromProgress,
                to = 1f,
                interpolator = when {
                    fromIsland -> NyxuriBarMotion.normal
                    segmented -> MotionTokens.Underdamped
                    else -> OpeningInterpolator
                },
                durationMs = when {
                    fromIsland -> NyxuriBarMotion.NORMAL_MS
                    segmented -> CARD_OPEN_MS
                    else -> SHORT_ANIMATION_MS
                },
            )
        }
    }

    fun dismiss(animate: Boolean = true) {
        if (!showing && overlay == null) return
        if (!showing && closing && !animate) {
            hardRemoveOverlay()
            notifyDismiss()
            return
        }
        if (!showing && closing) return

        showing = false
        closing = true
        val view = overlay
        val reduced = AppMotion.reducedMotion(activity)
        if (!animate || reduced || view == null || !view.isAttachedToWindow) {
            hardRemoveOverlay()
            notifyDismiss()
            return
        }

        animateEmerge(
            from = emergeProgress,
            to = 0f,
            interpolator = if (fromIsland) NyxuriBarMotion.standardFast else EmphasizedSpline,
            durationMs = if (fromIsland) NyxuriBarMotion.FAST_MS else SHORT_ANIMATION_MS,
        ) {
            if (!showing) {
                hardRemoveOverlay()
                notifyDismiss()
            }
        }
    }

    private fun calculateTarget(
        bar: View,
        anchor: View?,
        content: View,
        widthDp: Int,
        requestedWidthPx: Int,
        requestedHeightPx: Int,
        bodyX: Int,
        topY: Int,
    ): Target? {
        val host = overlayHost ?: resolveHost() ?: return null
        if (!host.isAttachedToWindow && host.width <= 0 && host.height <= 0) return null

        val metrics = activity.resources.displayMetrics
        val hostWidth = host.width.takeIf { it > 0 } ?: metrics.widthPixels
        val hostHeight = host.height.takeIf { it > 0 } ?: metrics.heightPixels
        val insets = ViewCompat.getRootWindowInsets(host)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val safe = RectF(
            (insets?.left ?: 0).toFloat(),
            (insets?.top ?: 0).toFloat(),
            (hostWidth - (insets?.right ?: 0)).toFloat(),
            (hostHeight - (insets?.bottom ?: 0)).toFloat(),
        )
        if (safe.width() <= 1f || safe.height() <= 1f) {
            safe.set(0f, 0f, hostWidth.toFloat(), hostHeight.toFloat())
        }

        val hostLocation = IntArray(2).also(host::getLocationOnScreen)
        if (segmented) {
            // Leave room for the spring peak even when the pivot is on the opposite edge.
            val inset = minOf(CARD_GAP_DP * density, safe.width() / 4f, safe.height() / 4f)
            safe.inset(max(inset, safe.width() * 0.014f), 0f)
            safe.bottom -= max(inset, safe.height() * 0.014f)
        }
        val barSurface = resolveBarSurface(bar, anchor)
        val barScreen = IntArray(2).also(barSurface::getLocationOnScreen)
        val localBar = RectF(
            (barScreen[0] - hostLocation[0]).toFloat(),
            (barScreen[1] - hostLocation[1]).toFloat(),
            (barScreen[0] - hostLocation[0] + barSurface.width).toFloat(),
            (barScreen[1] - hostLocation[1] + barSurface.height).toFloat(),
        )
        if (localBar.width() <= 0f || localBar.height() <= 0f) {
            localBar.set(safe.left, safe.top, safe.right, safe.top + 48f * density)
        }
        if (bar is DesktopTopBarLayout && fullWidth) {
            // Both quarter circles must meet the straight part of the actual bar, not the screen edge.
            val endCap = min(bar.sectionCornerRadius, localBar.height() / 2f)
            val start = max(safe.left, localBar.left + endCap)
            val end = min(safe.right, localBar.right - endCap)
            if (end > start) {
                safe.left = start
                safe.right = end
            }
        }
        val localAnchor = anchor?.let {
            val location = IntArray(2)
            it.getLocationOnScreen(location)
            RectF(
                (location[0] - hostLocation[0]).toFloat(),
                (location[1] - hostLocation[1]).toFloat(),
                (location[0] - hostLocation[0] + it.width).toFloat(),
                (location[1] - hostLocation[1] + it.height).toFloat(),
            )
        }
        val barViewScreen = IntArray(2).also(bar::getLocationOnScreen)
        val localBarTouch = RectF(
            (barViewScreen[0] - hostLocation[0]).toFloat(),
            (barViewScreen[1] - hostLocation[1]).toFloat(),
            (barViewScreen[0] - hostLocation[0] + bar.width).toFloat(),
            (barViewScreen[1] - hostLocation[1] + bar.height).toFloat(),
        )

        val desiredWidth = if (requestedWidthPx > 0) requestedWidthPx
        else (widthDp.coerceAtLeast(1) * density).roundToInt()
        val autoTop = when {
            fromIsland && localAnchor != null -> localAnchor.top
            segmented -> localBar.bottom + CARD_GAP_DP * density
            else -> localBar.bottom
        }
        val requestedTop = if (topY >= 0) (topY - hostLocation[1]).toFloat() else autoTop
        val top = (if (segmented) max(requestedTop, autoTop) else requestedTop)
            .coerceIn(safe.top, max(safe.top, safe.bottom - 1f))
        val maxHeight = max(1, (safe.bottom - top).toInt())
        val anchorCenter = localAnchor?.centerX() ?: (safe.right - desiredWidth / 2f)
        val rawX = if (anchor != null) anchorCenter - desiredWidth / 2f else safe.right - desiredWidth
        val desiredLeft = if (bodyX >= 0) (bodyX - hostLocation[0]).toFloat() else rawX
        val shoulder = if (fullWidth) min(radiusPx, safe.width() / 4f) else 0f
        val width = desiredWidth.coerceIn(1, max(1, (safe.width() - 2f * shoulder).toInt()))
        val x = desiredLeft.coerceIn(safe.left + shoulder, max(safe.left + shoulder, safe.right - shoulder - width))

        val contentHeight = if (content is NotificationInbox) {
            heightLimit = minOf(maxHeight, requestedHeightPx)
            content.preferredHeight(width).coerceAtMost(heightLimit)
        } else if (requestedHeightPx > 0) {
            requestedHeightPx.coerceIn(1, maxHeight)
        } else {
            val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST)
            content.measure(widthSpec, heightSpec)
            content.measuredHeight.coerceIn(
                min((CONTENT_MIN_HEIGHT_DP * density).roundToInt(), maxHeight),
                maxHeight,
            )
        }

        val rect = RectF(x, top, x + width, top + contentHeight)

        return Target(
            body = rect,
            bar = localBar,
            barTouch = localBarTouch,
            width = width,
            height = contentHeight,
            safeLeft = safe.left,
            safeRight = safe.right,
            anchorCenter = anchorCenter,
        )
    }

    private fun resolveBarSurface(bar: View, anchor: View?): View {
        val surface = if (bar is DesktopTopBarLayout) {
            runCatching { bar.surfaceForAnchor(anchor) }.getOrNull()
        } else {
            null
        }
        return surface?.takeIf { it.width > 0 && it.height > 0 } ?: bar
    }

    private fun ensureOverlay(host: FrameLayout, surfaceColor: Int) {
        if (overlay != null) return

        val root = OverlayRoot(activity)
        if (!segmented) {
            val surface = ConnectedSurfaceView(activity, surfaceColor)
            root.addView(surface, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            surfaceView = surface
        }
        val clipHost = ClipHost(activity) { radiusPx }
        clipHost.clipToOutline = segmented
        val materialHost = if (fullWidth) requireNotNull(surfaceView) else clipHost
        backdrop = panelSurface(radiusPx).also { materialHost.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(clipHost, FrameLayout.LayoutParams(1, 1))

        overlay = root
        overlayHost = host
        contentHost = clipHost
        body.setEmpty()
        host.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private var heightLimit = 0

    /** Resize the current scroll viewport without replacing the material or resetting its scroll. */
    private fun fitInbox(inbox: NotificationInbox) {
        val host = contentHost ?: return
        if (!showing || inbox.parent !== currentWrapper) return
        val next = inbox.preferredHeight(body.width().roundToInt()).coerceAtMost(heightLimit)
        val current = body.height().roundToInt()
        if (next == current) return
        AppMotion.cancel(host)
        fun resize(height: Int) {
            body.bottom = body.top + height
            host.requestLayout()
        }
        if (AppMotion.reducedMotion(activity)) {
            resize(next)
            return
        }
        AppMotion.start(host, ValueAnimator.ofInt(current, next).apply {
            duration = MotionTokens.ContentSwitchMs
            interpolator = MotionTokens.EaseOut
            addUpdateListener { resize(it.animatedValue as Int) }
        })
    }

    private fun installContent(
        content: View,
        width: Int,
        height: Int,
        animateIn: Boolean,
    ) {
        val host = contentHost ?: return
        AppMotion.cancel(host)
        val old = currentWrapper
        (old?.getChildAt(0) as? NotificationInbox)?.resize = null
        val animate = animateIn && !AppMotion.reducedMotion(activity)

        for (index in host.childCount - 1 downTo 0) {
            val child = host.getChildAt(index)
            if (child !== old && child !== backdrop) host.removeViewAt(index)
        }

        (content.parent as? ViewGroup)?.removeView(content)
        val wrapper = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = true
            addView(
                content,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        if (content is NotificationInbox) content.resize = { fitInbox(content) }
        val params = FrameLayout.LayoutParams(width, if (content is NotificationInbox) ViewGroup.LayoutParams.MATCH_PARENT else height)
        wrapper.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        host.addView(wrapper, params)

        if (old != null && old !== wrapper) {
            if (animate) {
                old.animate()
                    .alpha(0f)
                    .setDuration(MotionTokens.DmsShorterMs)
                    .setInterpolator(EmphasizedSpline)
                    .withEndAction { host.removeView(old) }
                    .start()
            } else {
                host.removeView(old)
            }
        }

        currentWrapper = wrapper
        host.measure(
            View.MeasureSpec.makeMeasureSpec(max(1, body.width().roundToInt()), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(max(1, body.height().roundToInt()), View.MeasureSpec.EXACTLY),
        )

        wrapper.alpha = if (animate) 0f else 1f
        if (animate) {
            wrapper.animate()
                .alpha(1f)
                .setDuration(MotionTokens.DmsShorterMs)
                .setInterpolator(OpeningInterpolator)
                .start()
        }
    }

    private fun layoutContent() {
        val host = contentHost ?: return
        val left = body.left.roundToInt()
        val top = body.top.roundToInt()
        val width = max(1, body.width().roundToInt())
        val height = max(1, body.height().roundToInt())
        host.layout(left, top, left + width, top + height)
        host.invalidate()
        if (segmented) {
            applyEmergeTransform()
            return
        }
        val connectorRadius = min(radiusPx, min(body.height(), body.width() / 2f))
        omitStartConnector = !fullWidth && body.left - connectorRadius < safeLeft + 0.5f
        omitEndConnector = !fullWidth && body.right + connectorRadius > safeRight - 0.5f
        surfaceView?.setGeometry(
            bounds = body,
            barEdge = barEdge,
            omitStart = omitStartConnector,
            omitEnd = omitEndConnector,
            radius = if (fullWidth) minOf(radiusPx, body.left - safeLeft, safeRight - body.right).coerceAtLeast(0f) else radiusPx,
            seamOverlap = seamOverlapPx,
        )
        applyEmergeTransform()
    }

    /**
     * DMS connected emerge：表面与内容共用同一套位移 / 缩放，并被 frame clip 裁切。
     * 位移量为 -(H + 16dp)，缩放从 0.96 回到 1，枢轴为 body 中心。
     */
    private fun applyEmergeTransform() {
        val host = contentHost ?: return
        if (body.isEmpty) return
        val progress = emergeProgress
        if (fromIsland) {
            contour?.frame(progress, radiusPx, currentWrapper)
            return
        }
        if (segmented) {
            host.pivotX = cardPivot
            host.pivotY = 0f
            val scale = CARD_START_SCALE + (1f - CARD_START_SCALE) * progress
            host.scaleX = scale
            host.scaleY = scale
            host.alpha = progress.coerceIn(0f, 1f)
            return
        }
        val surface = surfaceView ?: return
        val offsetY = -(body.height() + EMERGE_OFFSET_DP * density) * (1f - progress)
        val scale = EMERGE_SCALE + (1f - EMERGE_SCALE) * progress
        surface.pivotX = body.centerX()
        surface.pivotY = body.centerY()
        surface.scaleX = scale
        surface.scaleY = scale
        surface.translationY = offsetY
        host.pivotX = host.width / 2f
        host.pivotY = host.height / 2f
        host.scaleX = scale
        host.scaleY = scale
        host.translationY = offsetY
    }

    private fun invalidateSurface(surfaceColor: Int) {
        surfaceView?.color = surfaceColor
        surfaceView?.invalidate()
        overlay?.invalidate()
    }

    private fun morphDurationMs(from: RectF, to: RectF): Long {
        val travel = hypot(
            (to.left - from.left).toDouble(),
            (to.top - from.top).toDouble(),
        )
        val resize = hypot(
            (to.width() - from.width()).toDouble(),
            (to.height() - from.height()).toDouble(),
        )
        // 距离按 dp 计算，避免高 DPI 下 px 距离把 morph 时长放大。
        val spatialDp = (travel + resize * 0.35) / density
        return (SHORT_ANIMATION_MS + spatialDp * 0.15)
            .roundToLong()
            .coerceIn(SHORT_ANIMATION_MS, MORPH_MAX_MS)
    }

    private fun animateBody(
        from: RectF,
        to: RectF,
        interpolator: TimeInterpolator,
        durationMs: Long,
        fromProgress: Float,
        fromBarEdge: Float,
        toBarEdge: Float,
        onEnd: (() -> Unit)?,
    ) {
        cancelGeometry()
        val start = RectF(from)
        val end = RectF(to)
        body.set(start)
        layoutContent()

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            this.interpolator = interpolator
            addUpdateListener { animation ->
                val fraction = animation.animatedFraction
                emergeProgress = fromProgress + (1f - fromProgress) * fraction
                barEdge = fromBarEdge + (toBarEdge - fromBarEdge) * fraction
                body.set(
                    start.left + (end.left - start.left) * fraction,
                    start.top + (end.top - start.top) * fraction,
                    start.right + (end.right - start.right) * fraction,
                    start.bottom + (end.bottom - start.bottom) * fraction,
                )
                layoutContent()
            }
        }
        startGeometryAnimator(animator, onEnd)
    }

    private fun animateEmerge(
        from: Float,
        to: Float,
        interpolator: TimeInterpolator,
        durationMs: Long,
        onEnd: (() -> Unit)? = null,
    ) {
        cancelGeometry()
        emergeProgress = from
        layoutContent()

        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            this.interpolator = interpolator
            addUpdateListener { animation ->
                emergeProgress = animation.animatedValue as Float
                if (segmented) applyEmergeTransform() else layoutContent()
            }
        }
        startGeometryAnimator(animator, onEnd)
    }

    private fun startGeometryAnimator(animator: ValueAnimator, onEnd: (() -> Unit)?) {
        geometryEndAction = onEnd
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (bodyAnimator === animator) bodyAnimator = null
                if (cancelled) return
                val action = geometryEndAction
                geometryEndAction = null
                action?.invoke()
            }
        })
        bodyAnimator = animator
        animator.start()
    }

    private fun cancelGeometry() {
        geometryEndAction = null
        bodyAnimator?.removeAllUpdateListeners()
        bodyAnimator?.cancel()
        bodyAnimator = null
    }

    private fun hardRemoveOverlay() {
        cancelGeometry()
        contour?.release()
        contour = null
        fromIsland = false
        backdrop = null
        val host = contentHost
        (currentWrapper?.getChildAt(0) as? NotificationInbox)?.resize = null
        if (host != null) AppMotion.cancel(host)
        host?.removeAllViews()
        val root = overlay
        val parent = root?.parent as? ViewGroup
        parent?.removeView(root)
        overlay = null
        overlayHost = null
        surfaceView = null
        contentHost = null
        currentWrapper = null
        currentAnchor = null
        showing = false
        closing = false
        body.setEmpty()
        barTouchRect.setEmpty()
        safeLeft = 0f
        safeRight = 0f
        emergeProgress = 1f
    }

    private fun notifyDismiss() {
        if (dismissNotified) return
        dismissNotified = true
        onDismiss()
    }

    private fun resolveHost(): FrameLayout? {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        return (content as? FrameLayout)
            ?: (activity.window?.decorView as? FrameLayout)
    }

    private inner class OverlayRoot(context: Context) : FrameLayout(context) {
        private var downMode = 0
        private var downX = 0f
        private var downY = 0f

        init {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            isFocusable = true
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val host = contentHost ?: return
            host.measure(
                View.MeasureSpec.makeMeasureSpec(
                    max(1, body.width().roundToInt()),
                    View.MeasureSpec.EXACTLY,
                ),
                View.MeasureSpec.makeMeasureSpec(
                    max(1, body.height().roundToInt()),
                    View.MeasureSpec.EXACTLY,
                ),
            )
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            layoutContent()
        }

        /**
         * connected frame clip：开合过程中裁到顶栏下沿与卡片终态轮廓，表面与内容
         * 共用同一裁切区域，露出 DMS 的滑动轮廓。
         */
        override fun dispatchDraw(canvas: Canvas) {
            if (segmented || body.isEmpty || body.height() <= 0f) {
                super.dispatchDraw(canvas)
                return
            }
            canvas.save()
            canvas.clipRect(
                body.left - radiusPx,
                min(barEdge, body.top) - seamOverlapPx,
                body.right + radiusPx,
                body.bottom,
            )
            super.dispatchDraw(canvas)
            canvas.restore()
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (closing && isInsideAnchor(event.x, event.y)) return false
                    downX = event.x
                    downY = event.y
                    if (fromIsland && isInsideAnchor(event.x, event.y)) {
                        downMode = MODE_ANCHOR
                        return true
                    }
                    if (isInsidePopup(event.x, event.y)) {
                        downMode = MODE_POPUP
                        super.dispatchTouchEvent(event)
                        return true
                    }
                    if (isInsideAnchor(event.x, event.y)) {
                        downMode = MODE_ANCHOR
                        return true
                    }
                    if (barTouchRect.contains(event.x, event.y)) {
                        downMode = MODE_PASS_THROUGH
                        return false
                    }
                    downMode = MODE_OUTSIDE
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (downMode == MODE_POPUP) {
                        super.dispatchTouchEvent(event)
                        return true
                    }
                    return downMode != MODE_PASS_THROUGH
                }

                MotionEvent.ACTION_UP -> {
                    if (downMode == MODE_POPUP) {
                        super.dispatchTouchEvent(event)
                        downMode = 0
                        return true
                    }
                    val tapped = (event.x - downX) * (event.x - downX) +
                        (event.y - downY) * (event.y - downY) <= touchSlop * touchSlop
                    val mode = downMode
                    val shouldDismiss = tapped &&
                        (downMode == MODE_ANCHOR || downMode == MODE_OUTSIDE)
                    downMode = 0
                    if (shouldDismiss) {
                        dismiss()
                        return true
                    }
                    return mode != MODE_PASS_THROUGH
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (downMode == MODE_POPUP) super.dispatchTouchEvent(event)
                    downMode = 0
                    return true
                }
            }
            return super.dispatchTouchEvent(event)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean = true

        private fun isInsidePopup(x: Float, y: Float): Boolean {
            if (body.isEmpty) return false
            contour?.let { return it.contains(x, y) }
            if (segmented) {
                val host = contentHost ?: return false
                val left = host.left + host.pivotX * (1f - host.scaleX)
                return x >= left && x <= left + host.width * host.scaleX &&
                    y >= host.top && y <= host.top + host.height * host.scaleY
            }
            val leftExtent = if (omitStartConnector) 0f else radiusPx
            val rightExtent = if (omitEndConnector) 0f else radiusPx
            val top = min(barEdge, body.top)
            return x >= body.left - leftExtent - 1f &&
                x <= body.right + rightExtent + 1f &&
                y >= top - 1f &&
                y <= body.bottom + 1f
        }

        private fun isInsideAnchor(x: Float, y: Float): Boolean {
            val anchor = currentAnchor ?: return false
            if (anchor.width <= 0 || anchor.height <= 0) return false
            val anchorLocation = IntArray(2)
            anchor.getLocationOnScreen(anchorLocation)
            val overlayLocation = IntArray(2)
            getLocationOnScreen(overlayLocation)
            val left = (anchorLocation[0] - overlayLocation[0]).toFloat()
            val top = (anchorLocation[1] - overlayLocation[1]).toFloat()
            val padding = 2f * density
            return x >= left - padding &&
                x <= left + anchor.width + padding &&
                y >= top - padding &&
                y <= top + anchor.height + padding
        }
    }

    private inner class ClipHost(context: Context, private val radius: () -> Float) : FrameLayout(context) {
        private val clipPath = Path()
        private val clipBounds = RectF()

        init {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = true
            clipToPadding = true
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (clipToOutline) {
                super.dispatchDraw(canvas)
                contour?.drawHeader(canvas)
                return
            }
            if (width <= 0 || height <= 0) return
            clipBounds.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = minOf(radius(), DesktopShape.RADIUS_DP * resources.displayMetrics.density, min(width, height) / 2f)
            clipPath.reset()
            clipPath.addRoundRect(
                clipBounds,
                floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r),
                Path.Direction.CW,
            )
            canvas.save()
            canvas.clipPath(clipPath)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }

    private class ConnectedSurfaceView(context: Context, color: Int) : FrameLayout(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        private val path = Path()
        private val bounds = RectF()
        private var barEdge = 0f
        private var omitStart = false
        private var omitEnd = false
        private var radius = 0f
        private var seamOverlap = 0f

        var color: Int
            get() = paint.color
            set(value) {
                paint.color = value
            }

        init {
            setBackgroundColor(Color.TRANSPARENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }

        fun setGeometry(
            bounds: RectF,
            barEdge: Float,
            omitStart: Boolean,
            omitEnd: Boolean,
            radius: Float,
            seamOverlap: Float,
        ) {
            this.bounds.set(bounds)
            this.barEdge = barEdge
            this.omitStart = omitStart
            this.omitEnd = omitEnd
            this.radius = radius
            this.seamOverlap = seamOverlap
            buildPath()
            if (childCount > 0) {
                val material = getChildAt(0)
                val left = kotlin.math.floor(bounds.left - radius).toInt()
                val top = kotlin.math.floor(min(barEdge, bounds.top) - seamOverlap).toInt()
                val right = kotlin.math.ceil(bounds.right + radius).toInt()
                val bottom = kotlin.math.ceil(bounds.bottom).toInt()
                material.measure(
                    MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY),
                )
                material.layout(left, top, right, bottom)
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (bounds.width() <= 0f || bounds.height() <= 0f) return
            canvas.drawPath(path, paint)
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (childCount == 0 || bounds.isEmpty) return
            val save = canvas.save()
            canvas.clipPath(path)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }

        private fun buildPath() {
            path.reset()
            val h = bounds.height()
            val w = bounds.width()
            val arc = min(radius, min(h, w / 2f))
            val bottomRadius = minOf(radius, DesktopShape.RADIUS_DP * resources.displayMetrics.density, min(h, w) / 2f)
            val neckTop = min(barEdge, bounds.top) - seamOverlap
            val leftOuter = if (omitStart) bounds.left else bounds.left - arc
            val rightOuter = if (omitEnd) bounds.right else bounds.right + arc
            val leftArc = if (omitStart) 0f else arc
            val rightArc = if (omitEnd) 0f else arc

            path.moveTo(leftOuter, neckTop)
            path.lineTo(leftOuter, bounds.top)
            if (leftArc > 0f) {
                path.arcTo(
                    RectF(
                        bounds.left - leftArc * 2f,
                        bounds.top,
                        bounds.left,
                        bounds.top + leftArc * 2f,
                    ),
                    270f,
                    90f,
                    false,
                )
            } else {
                path.lineTo(bounds.left, bounds.top)
            }

            path.lineTo(bounds.left, bounds.bottom - bottomRadius)
            if (bottomRadius > 0f) {
                path.arcTo(
                    RectF(
                        bounds.left,
                        bounds.bottom - bottomRadius * 2f,
                        bounds.left + bottomRadius * 2f,
                        bounds.bottom,
                    ),
                    180f,
                    -90f,
                    false,
                )
            }
            path.lineTo(bounds.right - bottomRadius, bounds.bottom)
            if (bottomRadius > 0f) {
                path.arcTo(
                    RectF(
                        bounds.right - bottomRadius * 2f,
                        bounds.bottom - bottomRadius * 2f,
                        bounds.right,
                        bounds.bottom,
                    ),
                    90f,
                    -90f,
                    false,
                )
            }
            path.lineTo(bounds.right, bounds.top + rightArc)
            if (rightArc > 0f) {
                path.arcTo(
                    RectF(
                        bounds.right,
                        bounds.top,
                        bounds.right + rightArc * 2f,
                        bounds.top + rightArc * 2f,
                    ),
                    180f,
                    90f,
                    false,
                )
            } else {
                path.lineTo(bounds.right, bounds.top)
            }
            path.lineTo(rightOuter, bounds.top)
            path.lineTo(rightOuter, neckTop)
            path.close()
        }
    }

    private data class Target(
        val body: RectF,
        val bar: RectF,
        val barTouch: RectF,
        val width: Int,
        val height: Int,
        val safeLeft: Float,
        val safeRight: Float,
        val anchorCenter: Float,
    )

    private fun RectF.setEmpty() {
        set(0f, 0f, 0f, 0f)
    }
}
