package io.github.androiddesktop.media

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Native image viewer. AndroidX ExifInterface (Apache-2.0) supplies orientation metadata:
 * https://android.googlesource.com/platform/frameworks/support/+/androidx-main/exifinterface/
 */
class NativeImageViewerPanel(
    private val activity: Activity,
    @Suppress("unused") private val dialogs: DesktopMaterialDialogHost,
    private val source: Uri,
    title: String,
) : BuiltinMediaPanel(activity) {
    private val backgroundWorker = Executors.newSingleThreadExecutor { action ->
        Thread(action, "androiddesktop-image-decode").apply { isDaemon = true }
    }
    private val canvasView = PanZoomImageSurface(activity).apply { contentDescription = title }
    private val status = statusLabel(activity)
    private val retry = materialAction(activity, activity.getString(R.string.media_retry)) { loadImage() }
    private var generation = 0
    private var disposed = false
    private var foreground = true
    private var decodedForWidth = 0
    private var decodedForHeight = 0
            private val requestedReload = Runnable {
        if (foreground && !disposed) loadImage()
    }

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val layout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        addView(layout, LayoutParams(-1, -1))
        val heading = TextView(activity).apply {
            text = title
            textSize = 17f
            setTextColor(Material3Tokens.OnSurface)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(mediaDp(16), mediaDp(10), mediaDp(16), mediaDp(6))
        }
        layout.addView(heading, LinearLayout.LayoutParams(-1, mediaDp(46)))

        val toolbar = toolStrip(activity)
        toolbar.addView(materialAction(activity, activity.getString(R.string.media_image_rotate_left), android.R.drawable.ic_menu_rotate) {
            canvasView.rotate(-1)
        })
        toolbar.addView(materialAction(activity, activity.getString(R.string.media_image_rotate_right), android.R.drawable.ic_menu_rotate) {
            canvasView.rotate(1)
        })
        toolbar.addView(materialAction(activity, activity.getString(R.string.media_image_zoom_in), android.R.drawable.ic_menu_zoom) {
            canvasView.zoomBy(1.35f)
        })
        toolbar.addView(materialAction(activity, activity.getString(R.string.media_image_zoom_out), android.R.drawable.ic_menu_zoom) {
            canvasView.zoomBy(1f / 1.35f)
        })
        toolbar.addView(materialAction(activity, activity.getString(R.string.media_image_reset), android.R.drawable.ic_menu_revert) {
            canvasView.resetTransform()
        })
        val scroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar, LayoutParams(LayoutParams.WRAP_CONTENT, mediaDp(58)))
        }
        layout.addView(scroll, LinearLayout.LayoutParams(-1, mediaDp(58)))
        layout.addView(canvasView, LinearLayout.LayoutParams(-1, 0, 1f))
        layout.addView(status, LinearLayout.LayoutParams(-1, mediaDp(34)))
        layout.addView(retry, LinearLayout.LayoutParams(-1, mediaDp(50)))
        retry.visibility = View.GONE
        canvasView.onTransformChanged = { refreshStatus() }
        canvasView.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val width = right - left
            val height = bottom - top
            if (width > 0 && height > 0 && foreground &&
                (decodedForWidth == 0 || width > decodedForWidth * 1.7f || height > decodedForHeight * 1.7f)
            ) {
                scheduleLoad()
            }
        }
        status.text = activity.getString(R.string.media_image_loading)
    }

    private fun scheduleLoad() {
                removeCallbacks(requestedReload)
        postDelayed(requestedReload, 300L)
    }

    private fun loadImage() {
        if (disposed) return
        val epoch = ++generation
        val targetWidth = max(canvasView.width, activity.resources.displayMetrics.widthPixels)
            .coerceIn(512, 4096)
        val targetHeight = max(canvasView.height, activity.resources.displayMetrics.heightPixels)
            .coerceIn(512, 4096)
        decodedForWidth = canvasView.width
        decodedForHeight = canvasView.height
        status.text = activity.getString(R.string.media_image_loading)
        retry.visibility = View.GONE
        backgroundWorker.execute {
            val result = runCatching {
                                val resolver = activity.contentResolver
                val orientation = runCatching {
                    resolver.openInputStream(source).use { stream ->
                        ExifInterface(stream ?: throw FileNotFoundException(source.toString()))
                    }
                }.getOrNull()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(source).use { stream ->
                    BitmapFactory.decodeStream(
                        stream ?: throw FileNotFoundException(source.toString()), null, bounds
                    )
                }
                require(bounds.outWidth > 0 && bounds.outHeight > 0) { "不支持的图片格式" }
                var sampleSize = 1
                // Downsample near the displayed size and cap decoded pixels to about six million.
                while (bounds.outWidth / sampleSize > targetWidth * 2 ||
                    bounds.outHeight / sampleSize > targetHeight * 2 ||
                    bounds.outWidth.toLong() * bounds.outHeight.toLong() / sampleSize / sampleSize > 6_000_000L
                ) {
                    sampleSize *= 2
                }
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = resolver.openInputStream(source).use { stream ->
                    BitmapFactory.decodeStream(
                        stream ?: throw FileNotFoundException(source.toString()), null, options
                    )
                                } ?: throw IllegalArgumentException("无法解码图片")
                DecodedImage(decoded, orientation?.rotationDegrees ?: 0, orientation?.isFlipped ?: false)
            }
            post {
                val image = result.getOrNull()
                if (disposed || epoch != generation) {
                    image?.bitmap?.recycle()
                    return@post
                }
                result.onSuccess {
                    canvasView.setImage(it)
                    retry.visibility = View.GONE
                    refreshStatus()
                }.onFailure {
                    status.text = activity.getString(R.string.media_image_error) + "：" +
                        (it.localizedMessage ?: it.javaClass.simpleName)
                    retry.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun refreshStatus() {
        val bitmap = canvasView.image
        status.text = if (bitmap != null) {
            bitmap.width.toString() + " × " + bitmap.height + "  ·  " +
                String.format(Locale.ROOT, "%.1f×", canvasView.zoom) +
                "  ·  " + activity.getString(R.string.media_image_gesture)
        } else {
            activity.getString(R.string.media_image_loading)
        }
    }

    override fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (!value) {
            removeCallbacks(requestedReload)
            generation++
        } else if (canvasView.image == null) {
            scheduleLoad()
        }
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        generation++
        removeCallbacks(requestedReload)
        backgroundWorker.shutdownNow()
        canvasView.release()
        removeAllViews()
    }
}

private data class DecodedImage(val bitmap: Bitmap, val exifRotation: Int, val exifFlipped: Boolean)

/** Custom View is required for a continuous bitmap-space pinch, pan, and EXIF matrix. */
private class PanZoomImageSurface(context: Context) : View(context) {
    var image: Bitmap? = null
        private set
    var zoom: Float = 1f
        private set
    var onTransformChanged: (() -> Unit)? = null
    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmapToView = Matrix()
    private val bounds = RectF()
    private val mappedBounds = RectF()
    private var rotationExif = 0
    private var flippedExif = false
    private var rotationUser = 0
    private var panX = 0f
    private var panY = 0f
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAt((zoom * detector.scaleFactor).coerceIn(1f, 6f), detector.focusX, detector.focusY)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onScroll(
            e1: MotionEvent?, e2: MotionEvent,
            distanceX: Float, distanceY: Float
        ): Boolean {
            if (scaleDetector.isInProgress) return false
            panX -= distanceX
            panY -= distanceY
            invalidate()
            onTransformChanged?.invoke()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomAt(if (zoom > 1.5f) 1f else 2.5f, e.x, e.y)
            return true
        }
    })

    init {
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setImage(decoded: DecodedImage) {
        image?.recycle()
        image = decoded.bitmap
        rotationExif = decoded.exifRotation
        flippedExif = decoded.exifFlipped
        resetTransform()
    }

    fun rotate(turns: Int) {
        rotationUser = (rotationUser + turns + 4) % 4
        panX = 0f
        panY = 0f
        invalidate()
        onTransformChanged?.invoke()
    }

    fun zoomBy(factor: Float) {
        zoomAt((zoom * factor).coerceIn(1f, 6f), width / 2f, height / 2f)
    }

    private fun zoomAt(newZoom: Float, focusX: Float, focusY: Float) {
        if (newZoom == zoom) return
        val ratio = newZoom / zoom
        panX = (panX + width / 2f - focusX) * ratio + focusX - width / 2f
        panY = (panY + height / 2f - focusY) * ratio + focusY - height / 2f
        zoom = newZoom
        invalidate()
        onTransformChanged?.invoke()
    }

    fun resetTransform() {
        rotationUser = 0
        zoom = 1f
        panX = 0f
        panY = 0f
        invalidate()
        onTransformChanged?.invoke()
    }

    fun release() {
        image?.recycle()
        image = null
        onTransformChanged = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = image ?: return
        if (width == 0 || height == 0) return
        bitmapToView.reset()
        if (flippedExif) bitmapToView.postScale(-1f, 1f)
        bitmapToView.postRotate((rotationExif + rotationUser * 90).toFloat())
        bounds.set(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        bitmapToView.mapRect(mappedBounds, bounds)
        bitmapToView.postTranslate(-mappedBounds.left, -mappedBounds.top)

        val baseWidth = mappedBounds.width()
        val baseHeight = mappedBounds.height()
        val fitScale = min(width / baseWidth, height / baseHeight)
        val scaledWidth = baseWidth * fitScale * zoom
        val scaledHeight = baseHeight * fitScale * zoom
        panX = panX.coerceIn(-max(0f, (scaledWidth - width) / 2f), max(0f, (scaledWidth - width) / 2f))
        panY = panY.coerceIn(-max(0f, (scaledHeight - height) / 2f), max(0f, (scaledHeight - height) / 2f))
        bitmapToView.postScale(fitScale * zoom, fitScale * zoom)
        bitmapToView.postTranslate(
            (width - scaledWidth) / 2f + panX,
            (height - scaledHeight) / 2f + panY
        )
        canvas.drawBitmap(bitmap, bitmapToView, drawPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (image == null) return false
        val scaled = scaleDetector.onTouchEvent(event)
        val tapped = if (!scaleDetector.isInProgress) gestures.onTouchEvent(event) else false
        if (event.actionMasked == MotionEvent.ACTION_UP && !scaled && !tapped) performClick()
        return scaled || tapped || event.actionMasked == MotionEvent.ACTION_DOWN
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
