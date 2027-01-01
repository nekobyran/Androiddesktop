package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.IconWallpaper

/** Same conic stops and stepped rotation as the Dream Skin composer in nahida-overrides.css. */
internal class IconGlassPlate {
    private val plate = RectF()
    private val area = RectF()
    private val clip = Path()
    private val matrix = Matrix()
    private val surface = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var lastShape = DesktopAppearance.shape
    private val last = Rect()
    private var owner: Drawable? = null
    private val tick = Runnable { owner?.invalidateSelf() }

    fun draw(canvas: Canvas, icon: Drawable): RectF {
        val b = icon.bounds
        if (b.isEmpty) return plate
        val view = icon.callback as? View
        if (last != b || lastShape != DesktopAppearance.shape) {
            lastShape = DesktopAppearance.shape
            last.set(b)
            area.set(b)
            plate.set(area)
            plate.inset(area.width() * 0.06f, area.height() * 0.06f)
            clip.rewind()
            val radius = minOf(plate.width(), plate.height()) * lastShape.radius
            clip.addRoundRect(plate, radius, radius, Path.Direction.CW)
            edge.strokeWidth = (plate.width() * 0.038f).coerceAtLeast(1f)
            edge.shader = SweepGradient(plate.centerX(), plate.centerY(), Material3Tokens.ComposerGradient, null)
        }
        val effects = Material3Tokens.surfaces
        val checkpoint = canvas.save()
        canvas.clipPath(clip)
        if (effects.blurEnabled && view != null) {
            var parent: View? = view
            while (parent != null) {
                val wallpaper = parent.getTag(R.id.icon_wallpaper) as? IconWallpaper
                if (wallpaper != null) {
                    wallpaper.draw(canvas, view, area)
                    break
                }
                parent = parent.parent as? View
            }
        }
        surface.color = ColorUtils.setAlphaComponent(Material3Tokens.Surface, effects.alpha(48))
        canvas.drawPath(clip, surface)
        canvas.restoreToCount(checkpoint)

        val animate = view != null && view.hasWindowFocus() && view.isShown && canvas.isHardwareAccelerated &&
            (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
        val now = SystemClock.uptimeMillis()
        val step = if (animate) (now % 4000L) * 120 / 4000L else 0L
        matrix.setRotate(-90f + step * 3f, plate.centerX(), plate.centerY())
        edge.shader?.setLocalMatrix(matrix)
        canvas.drawPath(clip, edge)
        if (animate) {
            owner = icon
            icon.unscheduleSelf(tick)
            icon.scheduleSelf(tick, now + 33L)
        }
        return plate
    }
}

internal class GlassAppIcon(private val glyph: Drawable) : Drawable() {
    private val plate = IconGlassPlate()

    override fun draw(canvas: Canvas) {
        plate.draw(canvas, this)
        glyph.bounds = bounds
        glyph.draw(canvas)
    }

    override fun getIntrinsicWidth() = glyph.intrinsicWidth
    override fun getIntrinsicHeight() = glyph.intrinsicHeight
    override fun setAlpha(alpha: Int) = glyph.setAlpha(alpha)
    override fun setColorFilter(filter: ColorFilter?) = glyph.setColorFilter(filter)
    @Deprecated("Drawable opacity is not used for compositing")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun getConstantState(): ConstantState? = glyph.constantState?.let { state ->
        object : ConstantState() {
            override fun newDrawable(): Drawable = GlassAppIcon(state.newDrawable())
            override fun getChangingConfigurations() = state.changingConfigurations
        }
    }
}
