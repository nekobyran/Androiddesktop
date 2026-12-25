package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class FocusRingPalette(val label: String) {
    Niri("niri"), Material("Material 主题色"), Custom("自定义"),
}

data class FocusRingStyle(
    val enabled: Boolean = true,
    val width: Int = 4,
    val palette: FocusRingPalette = FocusRingPalette.Niri,
    val gradient: Boolean = false,
    val angle: Int = 180,
    val workspace: Boolean = false,
    val active: Int = ACTIVE,
    val inactive: Int = INACTIVE,
    val end: Int = END,
) {
    fun write(editor: SharedPreferences.Editor) {
        editor.putBoolean("focus_ring", enabled)
            .putInt("focus_ring_width", width)
            .putString("focus_ring_palette", palette.name)
            .putBoolean("focus_ring_gradient", gradient)
            .putInt("focus_ring_angle", angle)
            .putBoolean("focus_ring_workspace", workspace)
            .putInt("focus_ring_active", active)
            .putInt("focus_ring_inactive", inactive)
            .putInt("focus_ring_end", end)
    }

    fun color(focused: Boolean): Int = when (palette) {
        FocusRingPalette.Niri -> if (focused) ACTIVE else INACTIVE
        FocusRingPalette.Material -> if (focused) Material3Tokens.Primary else Material3Tokens.Outline
        FocusRingPalette.Custom -> if (focused) active else inactive
    }

    fun gradientEnd() = when (palette) {
        FocusRingPalette.Niri -> END
        FocusRingPalette.Material -> Material3Tokens.OnTertiaryContainer
        FocusRingPalette.Custom -> end
    }

    companion object {
        // niri-config/src/appearance.rs, FocusRing::default. Gradient is opt-in.
        const val ACTIVE = 0xff7fc8ff.toInt()
        const val INACTIVE = 0xff505050.toInt()
        const val END = 0xffffc87f.toInt()

        fun read(p: SharedPreferences) = FocusRingStyle(
            p.getBoolean("focus_ring", true),
            p.getInt("focus_ring_width", 4).coerceIn(1, 16),
            FocusRingPalette.entries.firstOrNull { it.name == p.getString("focus_ring_palette", null) }
                ?: FocusRingPalette.Niri,
            p.getBoolean("focus_ring_gradient", false),
            p.getInt("focus_ring_angle", 180).coerceIn(0, 360),
            p.getBoolean("focus_ring_workspace", false),
            p.getInt("focus_ring_active", ACTIVE),
            p.getInt("focus_ring_inactive", INACTIVE),
            p.getInt("focus_ring_end", END),
        )
    }
}

internal class FocusRingPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val outer = RectF()
    private val area = RectF()
    private var angle = -1
    private var start = 0
    private var end = 0

    fun draw(canvas: Canvas, frame: RectF, viewport: RectF, radius: Float, density: Float,
             style: FocusRingStyle, active: Boolean, alpha: Float) {
        if (!style.enabled || frame.isEmpty || alpha <= 0f) return
        val thickness = (style.width * density).roundToInt().coerceAtLeast(1).toFloat()
        outer.set(frame)
        outer.inset(-thickness, -thickness)
        val inner = minOf(radius, frame.width() / 2, frame.height() / 2)
        val expanded = if (inner > 0) inner + thickness else 0f
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRoundRect(outer, expanded, expanded, Path.Direction.CW)
        path.addRoundRect(frame, inner, inner, Path.Direction.CW)
        val color = style.color(active)
        paint.color = color
        if (style.gradient && active) {
            val target = if (style.workspace) viewport else outer
            val last = style.gradientEnd()
            if (paint.shader == null || area != target || angle != style.angle || start != color || end != last) {
                area.set(target)
                angle = style.angle
                start = color
                end = last
                // Project the area onto the gradient axis. 0 degrees points up.
                val direction = Math.toRadians(angle - 90.0)
                val dx = cos(direction).toFloat()
                val dy = sin(direction).toFloat()
                val half = (abs(dx) * area.width() + abs(dy) * area.height()) * 0.5f
                paint.shader = LinearGradient(
                    area.centerX() - dx * half, area.centerY() - dy * half,
                    area.centerX() + dx * half, area.centerY() + dy * half,
                    start, end, Shader.TileMode.CLAMP,
                )
            }
        } else paint.shader = null
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).roundToInt()
        canvas.drawPath(path, paint)
    }
}

/** Draw behind the real window children. No extra input surface, layout margin or z-order change. */
internal class NiriWindowLayer(context: Context) : FrameLayout(context), ViewTreeObserver.OnPreDrawListener {
    private var primaryPointer = MotionEvent.INVALID_POINTER_ID

    // Android splits multi-touch into separate DOWN events for sibling windows.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) primaryPointer = event.getPointerId(0)
        return super.dispatchTouchEvent(event)
    }

    fun ownsFocusGesture(event: MotionEvent) = event.getPointerId(0) == primaryPointer

    private val painter = FocusRingPainter()
    private val viewport = RectF()
    private val bounds = RectF()
    private val next = RectF()
    private var target: BorderlessDesktopWindow? = null
    private var style = FocusRingStyle()
    private var opacity = 0f
    private var radius = 0f
    private var bindDrawScheduled = false

    fun bind(frame: BorderlessDesktopWindow?, options: FocusRingStyle) {
        val owner = frame.takeIf { options.enabled }
        if (target === owner && style == options) return
        target = owner
        style = options
        setWillNotDraw(owner == null)
        // bind() already invalidated this layer. onPreDraw() runs before that draw and
        // updates the cached bounds, so invalidating again would schedule a duplicate frame
        // for the same static focus ring. Later animation-driven changes still invalidate.
        bindDrawScheduled = true
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (target != null) invalidate()
    }

    override fun onPreDraw(): Boolean {
        val frame = target ?: return true
        val remaining = 1f - NiriWindowMotion.fullscreenAmount(frame)
        val alpha = if (frame.parent === this && frame.visibility == VISIBLE) frame.alpha * remaining else 0f
        next.set(0f, 0f, frame.width.toFloat(), frame.height.toFloat())
        frame.matrix.mapRect(next)
        next.offset(frame.left.toFloat(), frame.top.toFloat())
        val corner = frame.visibleCornerRadius() * minOf(frame.scaleX, frame.scaleY)
        if (opacity != alpha || next != bounds || radius != corner) {
            opacity = alpha
            bounds.set(next)
            radius = corner
            if (bindDrawScheduled) bindDrawScheduled = false else invalidate()
        } else {
            bindDrawScheduled = false
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (target == null || opacity <= 0f) return
        viewport.set(0f, 0f, width.toFloat(), height.toFloat())
        painter.draw(canvas, bounds, viewport, radius, resources.displayMetrics.density, style, hasWindowFocus(), opacity)
    }
}
