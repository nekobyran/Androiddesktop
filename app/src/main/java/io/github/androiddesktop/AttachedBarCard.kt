package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.min
import kotlin.math.roundToInt

/** DMS Connected 卡片：以轨道边缘为基准，镜像到上、下、左或右侧工作区。 */
internal class AttachedBarCard(context: Context) : FrameLayout(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Material3Tokens.SurfaceContainerHigh }
    private val path = Path()
    private val arcRect = RectF()
    private val density = resources.displayMetrics.density
    private var radius = DesktopShape.RADIUS_DP * density
    private var direction = DesktopBarDirection.Bottom
    private var omitStart = false
    private var omitEnd = false

    init {
        setWillNotDraw(false)
        clipChildren = true
        clipToPadding = true
        elevation = 12f * density
        isClickable = true
    }

    /** 返回受工作区约束后的内容宽、高；卡片连接边始终与实际轨道重叠 1px。 */
    fun attach(
        host: FrameLayout,
        bar: View,
        anchor: View,
        direction: DesktopBarDirection,
        requestedWidth: Int,
        requestedHeight: Int,
        barExpansion: Int = 0,
    ): Pair<Int, Int> {
        this.direction = direction
        val insets = ViewCompat.getRootWindowInsets(host)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val safeLeft = (insets?.left ?: 0).coerceAtLeast(0)
        val safeTop = (insets?.top ?: 0).coerceAtLeast(0)
        val safeRight = host.width - (insets?.right ?: 0)
        val safeBottom = host.height - (insets?.bottom ?: 0)
        val hostLoc = IntArray(2).also(host::getLocationOnScreen)
        val barLoc = IntArray(2).also(bar::getLocationOnScreen)
        val anchorLoc = IntArray(2).also(anchor::getLocationOnScreen)
        val barX = barLoc[0] - hostLoc[0]
        val barY = barLoc[1] - hostLoc[1]
        val left = barX - if (direction == DesktopBarDirection.Right) barExpansion else 0
        val top = barY - if (direction == DesktopBarDirection.Bottom) barExpansion else 0
        val right = barX + bar.width + if (direction == DesktopBarDirection.Left) barExpansion else 0
        val bottom = barY + bar.height + if (direction == DesktopBarDirection.Top) barExpansion else 0
        val horizontal = !direction.vertical
        val span = if (horizontal) safeRight - safeLeft else safeBottom - safeTop
        radius = min(DesktopShape.RADIUS_DP * density, (span / 6f).coerceAtLeast(0f))
        val maxWidth = when (direction) {
            DesktopBarDirection.Left -> safeRight - right + 1
            DesktopBarDirection.Right -> left - safeLeft + 1
            else -> span
        }.coerceAtLeast(1)
        val maxHeight = when (direction) {
            DesktopBarDirection.Top -> safeBottom - bottom + 1
            DesktopBarDirection.Bottom -> top - safeTop + 1
            else -> span
        }.coerceAtLeast(1)
        val bodyWidth = requestedWidth.coerceIn(1, maxWidth)
        val bodyHeight = requestedHeight.coerceIn(1, maxHeight)
        val desiredFlare = radius.roundToInt()
        val bodySpan = if (horizontal) bodyWidth else bodyHeight
        val flare = if (bodySpan + 2 * desiredFlare <= span) desiredFlare else 0
        val outerWidth = bodyWidth + if (horizontal) flare * 2 else 0
        val outerHeight = bodyHeight + if (horizontal) 0 else flare * 2
        val centerX = anchorLoc[0] - hostLoc[0] + anchor.width / 2
        val centerY = anchorLoc[1] - hostLoc[1] + anchor.height / 2
        val x = when (direction) {
            DesktopBarDirection.Left -> right - 1
            DesktopBarDirection.Right -> left - outerWidth + 1
            else -> (centerX - outerWidth / 2).coerceIn(safeLeft, (safeRight - outerWidth).coerceAtLeast(safeLeft))
        }
        val y = when (direction) {
            DesktopBarDirection.Top -> bottom - 1
            DesktopBarDirection.Bottom -> top - outerHeight + 1
            else -> (centerY - outerHeight / 2).coerceIn(safeTop, (safeBottom - outerHeight).coerceAtLeast(safeTop))
        }
        omitStart = flare == 0 || if (horizontal) x < left else y < top
        omitEnd = flare == 0 || if (horizontal) x + outerWidth > right else y + outerHeight > bottom
        setPadding(if (horizontal) flare else 0, if (horizontal) 0 else flare,
            if (horizontal) flare else 0, if (horizontal) 0 else flare)
        layoutParams = FrameLayout.LayoutParams(outerWidth, outerHeight, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = x
            topMargin = y
        }
        invalidate()
        return bodyWidth to bodyHeight
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val horizontal = !direction.vertical
        val canonicalWidth = if (horizontal) width.toFloat() else height.toFloat()
        val canonicalHeight = if (horizontal) height.toFloat() else width.toFloat()
        val start = if (horizontal) paddingLeft.toFloat() else paddingTop.toFloat()
        val r = min(radius, min(canonicalHeight / 2f, (canonicalWidth - 2f * start).coerceAtLeast(0f) / 2f))
        val end = canonicalWidth - start
        val bottomRadius = min(r, (end - start) / 2f)
        path.reset()
        path.moveTo(if (omitStart) start else start - r, 0f)
        if (!omitStart && r > 0f) {
            arcRect.set(start - 2f * r, 0f, start, 2f * r)
            path.arcTo(arcRect, 270f, 90f, false)
        } else path.lineTo(start, 0f)
        path.lineTo(start, canonicalHeight - bottomRadius)
        if (bottomRadius > 0f) {
            arcRect.set(start, canonicalHeight - 2f * bottomRadius, start + 2f * bottomRadius, canonicalHeight)
            path.arcTo(arcRect, 180f, -90f, false)
        }
        path.lineTo(end - bottomRadius, canonicalHeight)
        if (bottomRadius > 0f) {
            arcRect.set(end - 2f * bottomRadius, canonicalHeight - 2f * bottomRadius, end, canonicalHeight)
            path.arcTo(arcRect, 90f, -90f, false)
        }
        path.lineTo(end, if (omitEnd) 0f else r)
        if (!omitEnd && r > 0f) {
            arcRect.set(end, 0f, end + 2f * r, 2f * r)
            path.arcTo(arcRect, 180f, 90f, false)
        } else path.lineTo(end, 0f)
        path.close()
        canvas.save()
        when (direction) {
            DesktopBarDirection.Top -> Unit
            DesktopBarDirection.Bottom -> { canvas.translate(0f, height.toFloat()); canvas.scale(1f, -1f) }
            DesktopBarDirection.Left -> { canvas.rotate(90f); canvas.scale(1f, -1f) }
            DesktopBarDirection.Right -> { canvas.translate(width.toFloat(), 0f); canvas.rotate(90f) }
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }
}
