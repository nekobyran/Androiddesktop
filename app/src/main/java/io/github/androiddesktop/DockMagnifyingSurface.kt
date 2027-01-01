package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import io.github.androiddesktop.MainActivity.DockMagnificationItem
import kotlin.math.roundToInt

/** 底框与图标共享一条时间线，布局尺寸保持不变，避免悬停时重新测量滚动区。 */
internal class DockMagnifyingSurface(
    surface: FrameLayout,
    private val direction: DesktopBarDirection,
    private val radius: Float,
    border: Int,
    private val runningDivider: View,
    private val pinnedRow: ViewGroup,
) : FrameLayout(surface.context) {
    private val material = surface as? eightbitlab.com.blurview.CroppedBlurView
    private val studio get() = material?.studioReady == true
    private val vertical = direction.vertical
    val beforeRule get() = 1 + pinnedRow.childCount
    val ruleExtent: Int get() {
        if (runningDivider.visibility == View.GONE) return 0
        val margins = runningDivider.layoutParams as ViewGroup.MarginLayoutParams
        return if (vertical) runningDivider.height + margins.topMargin + margins.bottomMargin
            else runningDivider.width + margins.leftMargin + margins.rightMargin
    }
    private val contour = Path()
    private val region = Region()
    private val location = IntArray(2)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = border
        strokeWidth = 1f
    }
    private var animator: ValueAnimator? = null
    private var destination = FloatArray(0)
    private var movingItems = emptyList<DockMagnificationItem>()
    private var springs = emptyArray<SpringState>()
    private val anchor = SpringState(0f)
    private var drift = 0f
    private var spread = 0f
    private var peak = 0f
    val expansionPx get() = peak.roundToInt()
    private val length get() = if (vertical) height else width
    private val depth get() = if (vertical) width else height

    init {
        clipChildren = false
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (android.os.Build.VERSION.SDK_INT >= 30 && !region.isEmpty) {
                    outline.setPath(contour)
                } else {
                    outline.setRoundRect(0, 0, width, height, radius)
                }
            }
        }
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun containsExpansion(x: Float, y: Float): Boolean {
        if (region.isEmpty) return false
        getLocationOnScreen(location)
        return region.contains((x - location[0]).toInt(), (y - location[1]).toInt())
    }

    private var slides: Map<View, DockSlide> = emptyMap()
    private var fixedBar = false
    private var minimized: View? = null

    fun arrive(items: List<DockMagnificationItem>, offsets: Map<View, DockSlide>, mobile: Boolean, previews: View) {
        val prior = movingItems
        val previousSprings = springs
        val oldSlides = slides.mapKeys { it.key.dockMotionKey() }
        val oldIndices = prior.indices.associateBy { prior[it].container.dockMotionKey() }
        for ((box, slide) in offsets) {
            val current = oldSlides[box.dockMotionKey()] ?: continue
            slide.dx.velocity = current.dx.velocity
            slide.dy.velocity = current.dy.velocity
        }
        minimized = previews
        animator?.cancel()
        slides = offsets
        fixedBar = mobile
        val rest = FloatArray(items.size * 4) { if (it % 4 == 0) 1f else 0f }
        move(items, rest, items.firstOrNull()?.icon?.width?.toFloat() ?: 0f, 85L)
        if (animator?.isRunning != true) return
        items.forEachIndexed { index, item ->
            val old = oldIndices[item.container.dockMotionKey()] ?: return@forEachIndexed
            for (k in 0..3) {
                springs[index * 4 + k].velocity = previousSprings[old * 4 + k].velocity
            }
        }
    }

    fun move(items: List<DockMagnificationItem>, target: FloatArray, cell: Float, durationMs: Long) {
        val continuing = animator?.isRunning == true && movingItems == items
        destination = target
        if (continuing && durationMs > 0L) return
        animator?.cancel()
        animator = null
        movingItems = items
        if (durationMs == 0L || AppMotion.reducedMotion(context)) {
            slides = emptyMap()
            movingItems = emptyList()
            minimized?.translationX = 0f
            minimized?.translationY = 0f
            render(items, target, cell, 0f)
            return
        }
        val start = FloatArray(target.size)
        val sign = if (direction == DesktopBarDirection.Bottom || direction == DesktopBarDirection.Right) -1f else 1f
        items.forEachIndexed { i, item ->
            start[i * 4] = item.icon.scaleX
            start[i * 4 + 2] = sign * (if (vertical) item.icon.translationX else item.icon.translationY)
            start[i * 4 + 3] = item.glow.alpha
        }
        val frame = FloatArray(target.size)
        springs = Array(start.size) { SpringState(start[it]) }
        val speed = 85f / durationMs
        var previous = 0L
        if (slides.isNotEmpty()) render(items, start, cell, .0005f)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animation ->
                val time = animation.currentPlayTime
                val dt = ((time - previous) * 0.001f * speed).coerceIn(0.0005f, 0.05f)
                previous = time
                var moving = false
                for (i in frame.indices) {
                    if (i % 4 == 1) continue
                    val scale = i % 4 == 0 || i % 4 == 3
                    val spring = springs[i]
                    val active = if (scale) spring.advance(destination[i], dt, 24f, 0.68f, 0.0005f)
                        else spring.advance(destination[i], dt, 26f, 0.78f, 0.05f)
                    moving = moving || active
                    frame[i] = spring.position
                }
                val sliding = render(items, frame, cell, dt)
                if (!moving && !sliding) animation.cancel()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    movingItems = emptyList()
                    slides = emptyMap()
                }
            })
            start()
        }
    }

    fun previewSlot(halfWidth: Float) {
        spread = halfWidth
        drift = 0f
        material?.fitDock(vertical, spread, drift)
        if (!studio) {
            val dx = if (vertical) 0f else spread
            val dy = if (vertical) spread else 0f
            contour.rewind()
            contour.addRoundRect(-dx, -dy, width + dx, height + dy, radius, radius, Path.Direction.CW)
            region.setEmpty()
            if (spread != 0f) {
                val pad = kotlin.math.abs(spread).roundToInt() + 1
                region.setPath(contour, Region(-pad, -pad, width + pad, height + pad))
            }
            invalidateOutline()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun shift(view: View, offset: Float, dt: Float): Boolean {
        val slide = slides[view]
        val x = if (vertical) 0f else offset
        val y = if (vertical) offset else 0f
        val movingX = slide?.dx?.advance(x, dt, 26f, .78f, .05f) == true
        val movingY = slide?.dy?.advance(y, dt, 26f, .78f, .05f) == true
        view.translationX = slide?.dx?.position ?: x
        view.translationY = slide?.dy?.position ?: y
        return movingX || movingY
    }

    private fun render(items: List<DockMagnificationItem>, frame: FloatArray, cell: Float, dt: Float): Boolean {
        val reverse = direction == DesktopBarDirection.Bottom || direction == DesktopBarDirection.Right
        val z = (6 * resources.displayMetrics.density).roundToInt()
        var growth = 0f
        for (i in items.indices) growth += (frame[i * 4] - 1f) * cell
        val host = parent as View
        val room = if (vertical) minOf(top, host.height - bottom) else minOf(left, host.width - right)
        spread = if (fixedBar) 0f else minOf(growth / 2f, room.coerceAtLeast(0).toFloat())
        if (dt == 0f) {
            anchor.position = -spread
            anchor.velocity = 0f
        }
        var sliding = dt > 0f && anchor.advance(-spread, dt, 26f, 0.78f, 0.05f)
        drift = (anchor.position + spread).coerceIn(-room.coerceAtLeast(0).toFloat() + spread,
            room.coerceAtLeast(0).toFloat() - spread)
        // Position icons and the rule from the same instantaneous widths, including on reversal.
        var boundary = drift - growth / 2f
        peak = 0f
        val r = minOf(radius, depth / 2f, length / 2f + spread)
        contour.rewind()
        items.forEachIndexed { i, item ->
            val scale = frame[i * 4]
            val extra = (scale - 1f) * cell
            val offset = boundary + extra / 2f
            boundary += extra
            if (i + 1 == beforeRule) {
                if (shift(runningDivider, boundary, dt)) sliding = true
            }
            val lift = frame[i * 4 + 2]
            val alpha = frame[i * 4 + 3].coerceIn(0f, 1f)
            val shift = if (reverse) -lift else lift
            val icon = item.icon
            if (shift(item.container, offset, dt)) sliding = true
            icon.pivotX = if (!vertical) icon.width / 2f else if (reverse) icon.width.toFloat() else 0f
            icon.pivotY = if (vertical) icon.height / 2f else if (reverse) icon.height.toFloat() else 0f
            icon.scaleX = scale
            icon.scaleY = scale
            icon.translationX = if (vertical) shift else 0f
            icon.translationY = if (vertical) 0f else shift
            icon.translationZ = z * alpha
            item.glow.apply {
                this.alpha = alpha
                translationX = icon.translationX
                translationY = icon.translationY
                scaleX = 0.86f + 0.14f * scale
                scaleY = scaleX
            }
            val extent = if (vertical) icon.width else icon.height
            peak = maxOf(peak, lift + (scale - 1f) * extent)
        }
        minimized?.let { if (shift(it, boundary, dt)) sliding = true }
        region.setEmpty()
        if (spread != 0f || peak > 0f || drift != 0f) {
            val dx = if (vertical) 0f else spread
            val dy = if (vertical) spread else 0f
            contour.addRoundRect(-dx, -dy, width + dx, height + dy, r, r, Path.Direction.CW)
            contour.offset(if (vertical) 0f else drift, if (vertical) drift else 0f)
            val pad = maxOf(spread + kotlin.math.abs(drift), peak).roundToInt() + 1
            region.setPath(contour, Region(-pad, -pad, width + pad, height + pad))
            for (item in items) {
                val icon = item.icon
                icon.getLocationOnScreen(location)
                val left = location[0]
                val top = location[1]
                getLocationOnScreen(location)
                val x = left - location[0]
                val y = top - location[1]
                region.union(android.graphics.Rect(x, y, x + (icon.width * icon.scaleX).roundToInt(),
                    y + (icon.height * icon.scaleY).roundToInt()))
            }
        }
        material?.fitDock(vertical, spread, drift)
        invalidateOutline()
        invalidate()
        return sliding
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (studio) return super.dispatchDraw(canvas)
        if (region.isEmpty) {
            contour.rewind()
            contour.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, Path.Direction.CW)
            val saved = canvas.save()
            canvas.clipPath(contour)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(saved)
            canvas.drawPath(contour, stroke)
            return
        }
        val saved = canvas.save()
        canvas.clipPath(contour)
        val along = 1f + 2f * spread / length
        canvas.translate(if (vertical) 0f else drift, if (vertical) drift else 0f)
        val across = 1f
        val px = if (!vertical) width / 2f else if (direction == DesktopBarDirection.Right) width.toFloat() else 0f
        val py = if (vertical) height / 2f else if (direction == DesktopBarDirection.Bottom) height.toFloat() else 0f
        canvas.scale(if (vertical) across else along, if (vertical) along else across, px, py)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saved)
        canvas.drawPath(contour, stroke)
    }
}
