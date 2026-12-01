package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * 需求 17（新增）：叠在内嵌应用内容之上的键位映射覆盖层。
 *
 * 设计要点：
 *  - 覆盖层本身不拦截普通触摸（只在自己的控件矩形内 consume）；
 *  - 控件坐标用归一化比例保存，窗口缩放后位置依然正确；
 *  - 编辑态可拖动控件改写位置，双击切回运行态；
 *  - 输入注入交给宿主（[Injector]），本层不直接依赖 PrivilegedCoreClient。
 */
class KeymapOverlayView(
    context: Context,
    private var profile: KeymapProfile,
) : View(context) {

    /** 宿主提供的输入注入能力；坐标是应用内容区的像素坐标。 */
    interface Injector {
        fun tap(x: Int, y: Int)
        fun touch(down: Boolean, x: Int, y: Int)
        fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int)
        fun key(keyCode: Int, down: Boolean)
    }

    private var injector: Injector? = null
    private var editMode = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }
    private val rects = HashMap<String, RectF>()
    private var activeControl: KeymapControl? = null
    private var activeRect: RectF? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false
    private var joystickTouchId = -1
    private var joystickCenterX = 0f
    private var joystickCenterY = 0f

    fun attach(injector: Injector) {
        this.injector = injector
        invalidate()
    }

    fun setEditMode(enabled: Boolean) {
        editMode = enabled
        invalidate()
    }

    fun updateProfile(next: KeymapProfile) {
        profile = next
        requestLayout()
        invalidate()
    }

    fun currentProfile(): KeymapProfile = profile

    private fun controlRect(control: KeymapControl): RectF {
        val size = (minOf(width, height) * control.sizeRatio).coerceAtLeast(dp(36).toFloat())
        val cx = control.xRatio * width
        val cy = control.yRatio * height
        return RectF(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rects.clear()
        profile.controls.forEach { rects[it.id] = controlRect(it) }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        textPaint.textSize = dp(12).toFloat()
        profile.controls.forEach { control ->
            val rect = rects.getOrPut(control.id) { controlRect(control) }
            val alpha = (control.opacity.coerceIn(0.1f, 1f) * 255).toInt()
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(alpha, 255, 255, 255)
            when (control.type) {
                KeymapControl.TYPE_DPAD -> drawDpad(canvas, rect, alpha)
                KeymapControl.TYPE_JOYSTICK -> drawJoystick(canvas, rect, alpha)
                KeymapControl.TYPE_MOUSE_LOOK -> drawLookPad(canvas, rect, alpha)
                KeymapControl.TYPE_SWIPE_FIRE -> drawSwipe(canvas, rect, alpha)
                else -> canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() / 2f, paint)
            }
            val label = control.label.ifBlank { control.type }
            canvas.drawText(label, rect.centerX(), rect.centerY() + dp(4), textPaint)
            if (editMode) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(2).toFloat()
                paint.color = Color.argb(220, 124, 92, 255)
                canvas.drawRect(rect, paint)
                paint.style = Paint.Style.FILL
            }
        }
    }

    private fun drawDpad(canvas: Canvas, rect: RectF, alpha: Int) {
        paint.color = Color.argb(alpha, 255, 255, 255)
        val cw = rect.width() / 3f
        canvas.drawRect(rect.left + cw, rect.top, rect.left + cw * 2, rect.bottom, paint)
        canvas.drawRect(rect.left, rect.top + cw, rect.right, rect.top + cw * 2, paint)
    }

    private fun drawJoystick(canvas: Canvas, rect: RectF, alpha: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(3).toFloat()
        paint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() / 2f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb((alpha * 0.7f).toInt(), 255, 255, 255)
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() / 4f, paint)
    }

    private fun drawLookPad(canvas: Canvas, rect: RectF, alpha: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2).toFloat()
        paint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawRoundRect(rect, dp(12).toFloat(), dp(12).toFloat(), paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawSwipe(canvas: Canvas, rect: RectF, alpha: Int) {
        paint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = hitTest(event.x, event.y) ?: return false
                activeControl = hit.first
                activeRect = hit.second
                downRawX = event.x
                downRawY = event.y
                dragging = false
                if (editMode) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else {
                    handleControlDown(hit.first, hit.second)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val control = activeControl ?: return false
                if (editMode && !dragging && hypot(event.x - downRawX, event.y - downRawY) > dp(6)) {
                    dragging = true
                }
                if (editMode && dragging) {
                    val ratioX = (event.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val ratioY = (event.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    profile = profile.copy(
                        controls = profile.controls.map {
                            if (it.id == control.id) it.copy(xRatio = ratioX, yRatio = ratioY) else it
                        },
                    )
                    rects[control.id] = controlRect(profile.controls.first { it.id == control.id })
                    invalidate()
                } else if (!editMode) {
                    handleControlMove(control, event)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val control = activeControl ?: return false
                if (editMode) {
                    if (dragging) KeymapStore.save(context, profile)
                    dragging = false
                } else {
                    handleControlUp(control, event)
                }
                activeControl = null
                activeRect = null
                joystickTouchId = -1
                invalidate()
                return true
            }
        }
        return false
    }

    private fun hitTest(x: Float, y: Float): Pair<KeymapControl, RectF>? {
        for (control in profile.controls.asReversed()) {
            val rect = rects.getOrPut(control.id) { controlRect(control) }
            if (rect.contains(x, y)) return control to rect
        }
        return null
    }

    /** 归一化坐标 → 应用内容像素坐标。 */
    private fun toContent(rect: RectF): Pair<Int, Int> =
        (rect.centerX().coerceIn(0f, width.toFloat()).toInt()) to
            (rect.centerY().coerceIn(0f, height.toFloat()).toInt())

    private fun handleControlDown(control: KeymapControl, rect: RectF) {
        val injector = injector ?: return
        val (x, y) = toContent(rect)
        when (control.type) {
            KeymapControl.TYPE_TAP -> injector.tap(x, y)
            KeymapControl.TYPE_JOYSTICK, KeymapControl.TYPE_DPAD -> {
                joystickCenterX = rect.centerX()
                joystickCenterY = rect.centerY()
                injector.touch(true, x, y)
            }
            KeymapControl.TYPE_MOUSE_LOOK -> injector.touch(true, x, y)
            KeymapControl.TYPE_SWIPE_FIRE -> Unit
        }
    }

    private fun handleControlMove(control: KeymapControl, event: MotionEvent) {
        val injector = injector ?: return
        when (control.type) {
            KeymapControl.TYPE_JOYSTICK, KeymapControl.TYPE_MOUSE_LOOK -> {
                injector.touch(true, event.x.toInt(), event.y.toInt())
            }
            KeymapControl.TYPE_DPAD -> {
                val dx = event.x - joystickCenterX
                val dy = event.y - joystickCenterY
                if (hypot(dx, dy) > dp(8)) {
                    val step = dp(10).toFloat()
                    injector.touch(true, (joystickCenterX + dx / hypot(dx, dy) * step).toInt(),
                        (joystickCenterY + dy / hypot(dx, dy) * step).toInt())
                }
            }
        }
    }

    private fun handleControlUp(control: KeymapControl, event: MotionEvent) {
        val injector = injector ?: return
        when (control.type) {
            KeymapControl.TYPE_JOYSTICK, KeymapControl.TYPE_DPAD, KeymapControl.TYPE_MOUSE_LOOK ->
                injector.touch(false, event.x.toInt(), event.y.toInt())
            KeymapControl.TYPE_SWIPE_FIRE -> {
                val startX = activeRect?.centerX()?.toInt() ?: event.x.toInt()
                val startY = activeRect?.centerY()?.toInt() ?: event.y.toInt()
                injector.swipe(startX, startY, event.x.toInt(), event.y.toInt(), 180)
            }
            else -> Unit
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
