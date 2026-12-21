package eightbitlab.com.blurview

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build

/** Replay only the dedicated wallpaper node, which excludes desktop items and windows. */
internal class WallpaperLayerDrawable(private val wallpaper: BlurTarget) : Drawable() {
    private val effects = Paint()

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || wallpaper.width == 0 || wallpaper.height == 0) return
        val checkpoint = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width().toFloat() / wallpaper.width, bounds.height().toFloat() / wallpaper.height)
        if (effects.alpha != 255 || effects.colorFilter != null) {
            canvas.saveLayer(0f, 0f, wallpaper.width.toFloat(), wallpaper.height.toFloat(), effects)
        }
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
            canvas.drawRenderNode(wallpaper.renderNode)
        } else {
            wallpaper.draw(canvas)
        }
        canvas.restoreToCount(checkpoint)
    }

    override fun setAlpha(alpha: Int) {
        effects.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        effects.colorFilter = filter
        invalidateSelf()
    }

    @Deprecated("Drawable opacity is not used for compositing")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
