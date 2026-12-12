package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Matrix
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
    private val pinnedDivider: View,
    private val runningDivider: View,
    private val pinnedRow: ViewGroup,
) : FrameLayout(surface.context) {
    private val vertical = direction.vertical
    private val contour = Path()
    private val transform = Matrix()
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
    private var velocity = FloatArray(0)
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

    fun move(items: List<DockMagnificationItem>, target: FloatArray, cell: Float, durationMs: Long) {
        val continuing = animator?.isRunning == true && movingItems == items
        if (continuing && destination.contentEquals(target) && durationMs > 0) return
        animator?.cancel()
        animator = null
        if (!continuing) velocity = FloatArray(target.size)
        destination = target
        movingItems = items
        val duration = if (durationMs == 0L) 0L else AppMotion.duration(context, durationMs)
        if (duration == 0L) {
            render(items, target, cell)
            return
        }
        val start = FloatArray(target.size)
        val sign = if (direction == DesktopBarDirection.Bottom || direction == DesktopBarDirection.Right) -1f else 1f
        items.forEachIndexed { i, item ->
            start[i * 4] = item.icon.scaleX
            start[i * 4 + 1] = if (vertical) item.container.translationY else item.container.translationX
            start[i * 4 + 2] = sign * (if (vertical) item.icon.translationX else item.icon.translationY)
            start[i * 4 + 3] = item.glow.alpha
        }
        val frame = FloatArray(target.size)
        val initialVelocity = velocity.copyOf()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animation ->
                val spring = MotionTokens.Underdamped.sample(animation.animatedFraction.toDouble())
                for (i in frame.indices) {
                    val from = start[i].toDouble()
                    val to = target[i].toDouble()
                    val initial = initialVelocity[i].toDouble() * duration
                    frame[i] = spring.value(from, to, initial).toFloat()
                    velocity[i] = (spring.velocity(from, to, initial) / duration).toFloat()
                }
                render(items, frame, cell)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    movingItems = emptyList()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun render(items: List<DockMagnificationItem>, frame: FloatArray, cell: Float) {
        val reverse = direction == DesktopBarDirection.Bottom || direction == DesktopBarDirection.Right
        val z = (6 * resources.displayMetrics.density).roundToInt()
        var growth = 0f
        for (i in items.indices) growth += (frame[i * 4] - 1f) * cell
        // 两条分隔线分别位于启动台之后和固定应用之后。
        var boundary = -growth / 2f
        fun moveDivider(divider: View) {
            if (vertical) divider.translationY = boundary else divider.translationX = boundary
        }
        for (i in items.indices) {
            boundary += (frame[i * 4] - 1f) * cell
            if (i == 0) moveDivider(pinnedDivider)
            if (i == pinnedRow.childCount) moveDivider(runningDivider)
        }
        val host = parent as View
        val room = if (vertical) minOf(top, host.height - bottom) else minOf(left, host.width - right)
        spread = minOf(growth / 2f, room.coerceAtLeast(0).toFloat())
        peak = 0f
        val r = minOf(radius, depth / 2f, length / 2f + spread)
        val a = -spread
        val b = length + spread
        getLocationOnScreen(location)
        val origin = if (vertical) location[1] else location[0]
        contour.rewind()
        var previous = a + r
        var lastHeight = 0f
        var firstHeight = 0f
        var first = true
        items.forEachIndexed { i, item ->
            val scale = frame[i * 4]
            val offset = frame[i * 4 + 1]
            val lift = frame[i * 4 + 2]
            val alpha = frame[i * 4 + 3].coerceIn(0f, 1f)
            val shift = if (reverse) -lift else lift
            val icon = item.icon
            if (vertical) item.container.translationY = offset else item.container.translationX = offset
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
            item.container.getLocationOnScreen(location)
            val center = if (vertical) location[1] + item.container.height / 2f else location[0] + item.container.width / 2f
            val x = center - origin
            if (x < a || x > b) return@forEachIndexed
            val y = -(lift + (scale - 1f) * (if (vertical) icon.width else icon.height))
            peak = maxOf(peak, -y)
            val next = x.coerceIn(a + r, b - r)
            if (first) {
                firstHeight = y
                contour.moveTo(a + r, y)
                contour.lineTo(next, y)
                first = false
            } else {
                val mid = (previous + next) / 2f
                contour.cubicTo(mid, lastHeight, mid, y, next, y)
            }
            previous = next
            lastHeight = y
        }
        region.setEmpty()
        if (!first && (peak > 0f || spread != 0f || firstHeight != 0f || lastHeight != 0f)) {
            val h = depth.toFloat()
            contour.lineTo(b - r, lastHeight)
            contour.quadTo(b, lastHeight, b, lastHeight + r)
            contour.lineTo(b, h - r)
            contour.quadTo(b, h, b - r, h)
            contour.lineTo(a + r, h)
            contour.quadTo(a, h, a, h - r)
            contour.lineTo(a, firstHeight + r)
            contour.quadTo(a, firstHeight, a + r, firstHeight)
            contour.close()
            transform.reset()
            if (!reverse) {
                transform.setScale(1f, -1f)
                transform.postTranslate(0f, h)
            }
            if (vertical) {
                transform.postScale(1f, -1f)
                transform.postRotate(90f)
            }
            contour.transform(transform)
            val pad = maxOf(spread, peak).roundToInt() + 1
            region.setPath(contour, Region(-pad, -pad, width + pad, height + pad))
        }
        invalidateOutline()
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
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
        val across = 1f + peak / depth
        val px = if (!vertical) width / 2f else if (direction == DesktopBarDirection.Right) width.toFloat() else 0f
        val py = if (vertical) height / 2f else if (direction == DesktopBarDirection.Bottom) height.toFloat() else 0f
        canvas.scale(if (vertical) across else along, if (vertical) along else across, px, py)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saved)
        canvas.drawPath(contour, stroke)
    }
}
