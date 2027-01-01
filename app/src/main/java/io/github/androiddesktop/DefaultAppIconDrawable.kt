package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.math.absoluteValue
import kotlin.math.min

class DefaultAppIconDrawable(
    private val label: String,
    private val glyph: String,
    private val packageName: String
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val width = b.width().toFloat().coerceAtLeast(1f)
        val height = b.height().toFloat().coerceAtLeast(1f)
        val size = min(width, height)
        val mark = glyph.ifEmpty { label.take(1).uppercase() }
        if (MonochromeIconTint.isEnabled()) {
            // 纯色模式：占位图标只留字形，并跟真实图标用同一条 Material 渐变。
            // 底色一起压成单色的话，桌面上会出现一排彼此无法区分的纯色砖。
            textPaint.color = Material3Tokens.Primary
            textPaint.shader = LinearGradient(
                b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
                MonochromeIconTint.gradientStart(Material3Tokens.Primary),
                MonochromeIconTint.gradientEnd(Material3Tokens.Primary),
                Shader.TileMode.CLAMP,
            )
            textPaint.textSize = size * if (mark.length > 1) 0.40f else 0.52f
            val monoBaseline = b.centerY().toFloat() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(mark.take(2), b.centerX().toFloat(), monoBaseline, textPaint)
            return
        }
        textPaint.shader = null
        val hue = (packageName.ifEmpty { label }.hashCode().absoluteValue % 360).toFloat()
        val colorA = Color.HSVToColor(floatArrayOf(hue, 0.46f, 0.92f))
        val colorB = Color.HSVToColor(floatArrayOf((hue + 42f) % 360f, 0.72f, 0.54f))
        val rect = RectF(b.left + width * 0.08f, b.top + height * 0.08f, b.right - width * 0.08f, b.bottom - height * 0.08f)
        val radius = min(rect.width(), rect.height()) * DesktopAppearance.shape.radius

        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, colorA, colorB, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null

        paint.color = Color.argb(72, 255, 255, 255)
        canvas.drawCircle(rect.right - size * 0.22f, rect.top + min(rect.width(), rect.height()) / 2f, size * 0.2f, paint)
        paint.color = Color.argb(42, 0, 0, 0)
        canvas.drawRoundRect(RectF(rect.left, rect.centerY(), rect.right, rect.bottom), radius, radius, paint)

        textPaint.textSize = size * if (mark.length > 1) 0.32f else 0.42f
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(mark.take(2), rect.centerX(), baseline, textPaint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        textPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getConstantState(): Drawable.ConstantState = State(label, glyph, packageName)

    private class State(
        private val label: String,
        private val glyph: String,
        private val packageName: String,
    ) : Drawable.ConstantState() {
        override fun newDrawable(): Drawable = DefaultAppIconDrawable(label, glyph, packageName)
        override fun getChangingConfigurations(): Int = 0
    }
}
