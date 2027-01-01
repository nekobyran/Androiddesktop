package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import kotlin.math.min

enum class AppIconShape(val label: String, val radius: Float) {
    Circle("圆形", .5f), Rounded("圆角矩形", .22f), Square("矩形", 0f)
}

internal object DesktopAppearance {
    var shape = AppIconShape.Circle
        private set
    var menuRadius = 8
        private set

    fun apply(value: DesktopCustomization) {
        shape = value.appIconShape
        menuRadius = value.menuRadiusDp
    }

    fun menu(density: Float, fill: Int, outline: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke((density + .5f).toInt(), outline)
        cornerRadius = menuRadius * density
    }

    fun icon(source: Drawable): Drawable =
        if (source is ShapedIcon || source is DefaultAppIconDrawable || SvgAppIconRenderer.isThemedIcon(source)) source
        else ShapedIcon(source, shape)

    private class ShapedIcon(val source: Drawable, val style: AppIconShape) : Drawable() {
        private val path = Path()
        private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Material3Tokens.SurfaceContainerHigh }
        private val fullBleed = (source as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { bitmap ->
            !bitmap.isRecycled && (Build.VERSION.SDK_INT < 26 || bitmap.config != android.graphics.Bitmap.Config.HARDWARE) &&
                (bitmap.getPixel(0, 0) ushr 24) == 255
        } == true
        private val adaptive get() = Build.VERSION.SDK_INT >= 26 && source is AdaptiveIconDrawable

        override fun onBoundsChange(bounds: Rect) {
            val size = min(bounds.width(), bounds.height()) * .88f
            val left = bounds.exactCenterX() - size / 2
            val top = bounds.exactCenterY() - size / 2
            val radius = size * style.radius
            path.reset()
            path.addRoundRect(RectF(left, top, left + size, top + size), radius, radius, Path.Direction.CW)
            val inset = when {
                adaptive -> -size * .25f
                fullBleed -> 0f
                else -> size * .07f
            }
            val area = Rect((left + inset).toInt(), (top + inset).toInt(),
                (left + size - inset).toInt(), (top + size - inset).toInt())
            if (Build.VERSION.SDK_INT >= 26 && source is AdaptiveIconDrawable) {
                source.background?.bounds = area
                source.foreground?.bounds = area
            } else source.bounds = area
        }

        override fun draw(canvas: Canvas) {
            val count = canvas.save()
            canvas.clipPath(path)
            canvas.drawPaint(plate)
            if (Build.VERSION.SDK_INT >= 26 && source is AdaptiveIconDrawable) {
                source.background?.draw(canvas)
                source.foreground?.draw(canvas)
            } else source.draw(canvas)
            canvas.restoreToCount(count)
        }

        override fun setAlpha(alpha: Int) {
            plate.alpha = alpha
            source.alpha = alpha
            invalidateSelf()
        }
        override fun setColorFilter(filter: ColorFilter?) {
            source.colorFilter = filter
            invalidateSelf()
        }
        override fun getIntrinsicWidth() = source.intrinsicWidth
        override fun getIntrinsicHeight() = source.intrinsicHeight
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        override fun getConstantState(): ConstantState? {
            val state = source.constantState ?: return null
            return object : ConstantState() {
                override fun newDrawable(): Drawable = ShapedIcon(state.newDrawable().mutate(), style)
                override fun getChangingConfigurations() = state.changingConfigurations
            }
        }
    }
}
