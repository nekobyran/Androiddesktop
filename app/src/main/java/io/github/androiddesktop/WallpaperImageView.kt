package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView

/** Static Qt Quick Image modes. One source pixel occupies one logical unit. */
internal class WallpaperImageView(context: Context) : ImageView(context) {
    init {
        // Opaque media letterbox, including the uncovered part of a Pad transition.
        setBackgroundColor(android.graphics.Color.BLACK)
    }
    private val paint = Paint()
    private val transform = Matrix()
    private val crop = Rect()
    private val destination = RectF()
    private var sampled: Bitmap? = null
    var mode = WallpaperScaleMode.Crop
        set(value) {
            if (field != value) {
                sampled = null
                paint.shader = null
                field = value
                invalidate()
            }
            scaleType = WallpaperRenderSettings(scaleMode = value).imageScaleType()
        }

    var canvasMask: CanvasWallpaperMask? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }

    // The source includes the letterbox background. Applying the mask just to
    // onDraw would leave opaque black in front of the outgoing wallpaper.
    override fun draw(canvas: Canvas) {
        val mask = canvasMask
        if (mask == null) drawSource(canvas) else mask.draw(canvas)
    }

    fun drawSource(canvas: Canvas) = super.draw(canvas)

    override fun setImageDrawable(drawable: Drawable?) {
        canvasMask = null
        if (sampled != null && (drawable as? BitmapDrawable)?.bitmap !== sampled) {
            sampled = null
            paint.shader = null
        }
        super.setImageDrawable(drawable)
    }

    override fun onDraw(canvas: Canvas) {
        val source = drawable as? BitmapDrawable
        if (source == null || width == 0 || height == 0) {
            super.onDraw(canvas)
            return
        }
        val bitmap = source.bitmap
        val density = resources.displayMetrics.density
        paint.isFilterBitmap = source.paint.isFilterBitmap
        paint.alpha = source.alpha
        paint.colorFilter = source.colorFilter
        if (!mode.nativeSize) {
            val w = bitmap.width
            val h = bitmap.height
            crop.set(0, 0, w, h)
            destination.set(0f, 0f, width.toFloat(), height.toFloat())
            val horizontal = width.toDouble() / w
            val vertical = height.toDouble() / h
            if (mode == WallpaperScaleMode.Crop) {
                // Qt Quick crops an integer source rectangle before scaling.
                if (horizontal > vertical) {
                    val visible = (vertical / horizontal * h).toInt().coerceAtLeast(1)
                    crop.top = (h - visible + 1) / 2
                    crop.bottom = crop.top + visible
                } else {
                    val visible = (horizontal / vertical * w).toInt().coerceAtLeast(1)
                    crop.left = (w - visible + 1) / 2
                    crop.right = crop.left + visible
                }
            } else if (mode == WallpaperScaleMode.Fit) {
                val scale = minOf(horizontal, vertical)
                val dx = ((width - w * scale) / (2 * density)).toInt() * density
                val dy = ((height - h * scale) / (2 * density)).toInt() * density
                destination.set(dx, dy, dx + (w * scale).toFloat(), dy + (h * scale).toFloat())
            }
            canvas.drawBitmap(bitmap, crop, destination, paint)
            return
        }
        val repeatX = mode == WallpaperScaleMode.Tile || mode == WallpaperScaleMode.TileHorizontally
        val repeatY = mode == WallpaperScaleMode.Tile || mode == WallpaperScaleMode.TileVertically
        if (sampled !== bitmap) {
            sampled = bitmap
            paint.shader = BitmapShader(bitmap,
                if (repeatX) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
                if (repeatY) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP)
        }
        val pad = mode == WallpaperScaleMode.Pad
        val sx = if (pad || repeatX) density else width.toFloat() / bitmap.width
        val sy = if (pad || repeatY) density else height.toFloat() / bitmap.height
        val x = if (pad || repeatX) ((width / density - bitmap.width) / 2).toInt() * density else 0f
        val y = if (pad || repeatY) ((height / density - bitmap.height) / 2).toInt() * density else 0f
        transform.setScale(sx, sy)
        transform.postTranslate(x, y)
        requireNotNull(paint.shader).setLocalMatrix(transform)
        if (pad) canvas.drawRect(x, y, x + bitmap.width * density, y + bitmap.height * density, paint)
        else canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}
