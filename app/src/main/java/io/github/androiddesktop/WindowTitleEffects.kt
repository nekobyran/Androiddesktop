package io.github.androiddesktop

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.RenderScriptBlur
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Reuses the content display list for the title strip, as BlurView's BlurTarget does. */
internal class WindowEffectContent(context: Context) : FrameLayout(context) {
    var onContentDrawn: (() -> Unit)? = null
    private var recordingEnabled = false
    private var contentNode: RenderNode? = null

    fun setRecordingEnabled(enabled: Boolean) {
        if (recordingEnabled == enabled) return
        recordingEnabled = enabled
        if (!enabled) {
            if (Build.VERSION.SDK_INT >= 31) contentNode?.discardDisplayList()
            contentNode = null
        }
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (recordingEnabled && Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
            val node = contentNode ?: RenderNode("Window title content").also { contentNode = it }
            node.setPosition(0, 0, width, height)
            val recording = node.beginRecording()
            super.dispatchDraw(recording)
            node.endRecording()
            canvas.drawRenderNode(node)
        } else {
            super.dispatchDraw(canvas)
        }
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        if (Build.VERSION.SDK_INT >= 26) super.onDescendantInvalidated(child, target)
        if (recordingEnabled) onContentDrawn?.invoke()
    }

    fun drawHardwareStrip(canvas: Canvas) {
        if (Build.VERSION.SDK_INT >= 31) contentNode?.let { canvas.drawRenderNode(it) }
    }

    fun drawSoftwareStrip(canvas: Canvas) = super.dispatchDraw(canvas)
}

/** Draws only the content immediately below this window's existing title area. */
internal class WindowTitleEffects(
    context: Context,
    private val content: WindowEffectContent,
) : View(context) {
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var blurEnabled = false
    private var reflectionEnabled = false
    private var blurRadiusDp = 18
    private var softwareBlur: RenderScriptBlur? = null
    private var softwareBitmap: Bitmap? = null
    private var softwareDirty = true
    private var lastContentUpdate = 0L
    private var contentUpdateScheduled = false
    private var legacyPreDrawRegistered = false
    private var skipLegacyPreDraw = false
    private var embedded: EmbeddedAppSurfaceView? = null
    private var fittedFrame: View? = null
    private val contentLocation = IntArray(2)
    private val fittedLocation = IntArray(2)
    private var surfaceFrame: Bitmap? = null
    private var surfaceDestination = Rect()
    private var surfaceCopyInFlight = false
    private var surfaceCopySucceeded = false
    private var surfaceSamplingAllowed = true
    private var generation = 0

    private val updateContent = Runnable {
        contentUpdateScheduled = false
        if (active() && isShown) {
            lastContentUpdate = SystemClock.uptimeMillis()
            softwareDirty = true
            if (Build.VERSION.SDK_INT < 26) skipLegacyPreDraw = true
            invalidate()
        }
    }
    private val legacyPreDraw = android.view.ViewTreeObserver.OnPreDrawListener {
        if (skipLegacyPreDraw) skipLegacyPreDraw = false else contentDrawn()
        true
    }
    private val updateSurface = object : Runnable {
        override fun run() {
            if (!active() || !isShown || embedded?.titleBarUsesViewLayer() != false) return
            requestSurfaceStrip()
            postDelayed(this, if (surfaceCopySucceeded) SurfaceUpdateMs else SurfaceRetryMs)
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        visibility = GONE
        content.onContentDrawn = ::contentDrawn
    }

    fun setEffects(blur: Boolean, radiusDp: Int, reflection: Boolean) {
        blurEnabled = blur
        blurRadiusDp = radiusDp.coerceIn(4, 32)
        reflectionEnabled = reflection
        content.setRecordingEnabled(active() && isShown)
        if (Build.VERSION.SDK_INT >= 31) {
            val radius = blurRadiusDp * resources.displayMetrics.density
            setRenderEffect(if (blur) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null)
        }
        if (!active()) releaseSnapshots()
        softwareDirty = true
        invalidate()
        scheduleSurfaceUpdates()
        updateLegacyPreDraw()
    }

    fun contentReplaced() {
        generation++
        embedded = findEmbedded(content)
        fittedFrame = findFittedFrame(content)
        surfaceFrame = null
        softwareBitmap = null
        softwareDirty = true
        invalidate()
        scheduleSurfaceUpdates()
    }

    fun setSurfaceSamplingAllowed(allowed: Boolean) {
        surfaceSamplingAllowed = allowed
        generation++
        surfaceFrame = null
        softwareDirty = true
        invalidate()
        scheduleSurfaceUpdates()
    }

    private fun active() = blurEnabled || reflectionEnabled
    fun hasEffects() = active()

    private fun contentDrawn() {
        if (!active() || !isShown || contentUpdateScheduled) return
        contentUpdateScheduled = true
        val delay = (lastContentUpdate + ContentUpdateMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        postDelayed(updateContent, delay)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active() || width <= 0 || height <= 0) return
        val save = canvas.save()
        canvas.clipRect(0, 0, width, height)
        if (reflectionEnabled) {
            canvas.translate(0f, height.toFloat())
            canvas.scale(1f, -1f)
        }
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
            canvas.translate(0f, -contentTopOffset())
            content.drawHardwareStrip(canvas)
            surfaceFrame?.let { canvas.drawBitmap(it, null, surfaceDestination, bitmapPaint) }
        } else {
            if (softwareDirty) updateSoftwareStrip()
            softwareBitmap?.let { canvas.drawBitmap(it, null, Rect(0, 0, width, height), bitmapPaint) }
        }
        canvas.restoreToCount(save)
        tintPaint.color = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 186)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), tintPaint)
    }

    private fun updateSoftwareStrip() {
        softwareDirty = false
        val radiusPx = blurRadiusDp * resources.displayMetrics.density
        val scale = maxOf(SoftwareScale, radiusPx / 25f)
        val bitmapWidth = ceil(width / scale).toInt().coerceAtLeast(1)
        val bitmapHeight = ceil(height / scale).toInt().coerceAtLeast(1)
        try {
            val bitmap = softwareBitmap?.takeIf { it.width == bitmapWidth && it.height == bitmapHeight }
                ?: Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.TRANSPARENT)
            val sample = Canvas(bitmap)
            sample.scale(bitmapWidth.toFloat() / width, bitmapHeight.toFloat() / height)
            sample.translate(0f, -contentTopOffset())
            content.drawSoftwareStrip(sample)
            surfaceFrame?.let { sample.drawBitmap(it, null, surfaceDestination, bitmapPaint) }
            if (blurEnabled) {
                val algorithm = softwareBlur ?: RenderScriptBlur(context).also { softwareBlur = it }
                val radius = (radiusPx / scale).coerceIn(0.1f, 25f)
                algorithm.blur(bitmap, radius)
            }
            softwareBitmap = bitmap
        } catch (error: RuntimeException) {
            // Hardware-only bitmaps and unavailable RenderScript contexts cannot be sampled here.
            Log.w("WindowTitleEffects", "Software title strip failed", error)
            softwareBitmap = null
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        generation++
        surfaceFrame = null
        softwareDirty = true
        scheduleSurfaceUpdates()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        content.onContentDrawn = ::contentDrawn
        content.setRecordingEnabled(active() && isShown)
        embedded = findEmbedded(content)
        fittedFrame = findFittedFrame(content)
        scheduleSurfaceUpdates()
        updateLegacyPreDraw()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        content.setRecordingEnabled(isVisible && active())
        if (isVisible) {
            softwareDirty = true
            scheduleSurfaceUpdates()
            updateLegacyPreDraw()
        } else {
            removeLegacyPreDraw()
            releaseSnapshots()
        }
    }

    override fun onDetachedFromWindow() {
        removeLegacyPreDraw()
        stopSurfaceUpdates()
        generation++
        removeCallbacks(updateContent)
        contentUpdateScheduled = false
        releaseSnapshots()
        content.onContentDrawn = null
        content.setRecordingEnabled(false)
        embedded = null
        fittedFrame = null
        super.onDetachedFromWindow()
    }

    private fun releaseSnapshots() {
        generation++
        removeCallbacks(updateContent)
        contentUpdateScheduled = false
        stopSurfaceUpdates()
        softwareBitmap = null
        surfaceFrame = null
        surfaceCopySucceeded = false
        try {
            softwareBlur?.destroy()
        } catch (error: RuntimeException) {
            Log.w("WindowTitleEffects", "Software blur release failed", error)
        }
        softwareBlur = null
    }

    private fun updateLegacyPreDraw() {
        if (Build.VERSION.SDK_INT < 26 && active() && isAttachedToWindow && isShown && !legacyPreDrawRegistered) {
            viewTreeObserver.addOnPreDrawListener(legacyPreDraw)
            legacyPreDrawRegistered = true
        } else if (!active() || !isShown) {
            removeLegacyPreDraw()
        }
    }

    private fun removeLegacyPreDraw() {
        if (legacyPreDrawRegistered && viewTreeObserver.isAlive) viewTreeObserver.removeOnPreDrawListener(legacyPreDraw)
        legacyPreDrawRegistered = false
        skipLegacyPreDraw = false
    }

    private fun scheduleSurfaceUpdates() {
        removeCallbacks(updateSurface)
        if (embedded?.titleBarUsesViewLayer() == true) {
            clearSurfaceFrame()
            return
        }
        if (active() && isAttachedToWindow && isShown && embedded != null && surfaceSamplingAllowed) {
            post(updateSurface)
        }
    }

    private fun stopSurfaceUpdates() = removeCallbacks(updateSurface)

    private fun requestSurfaceStrip() {
        if (Build.VERSION.SDK_INT < 26 || surfaceCopyInFlight || !surfaceSamplingAllowed || width <= 0 || height <= 0) return
        val embeddedView = embedded ?: return
        if (embeddedView.titleBarUsesViewLayer()) {
            clearSurfaceFrame()
            return
        }
        val source = embeddedView.titleBarCaptureSurface()
        if (source == null || secureActivityWindow(context)) {
            surfaceCopySucceeded = false
            if (surfaceFrame != null) {
                surfaceFrame = null
                softwareDirty = true
                invalidate()
            }
            return
        }
        val hostLocation = IntArray(2)
        val surfaceLocation = IntArray(2)
        content.getLocationInWindow(hostLocation)
        source.getLocationInWindow(surfaceLocation)
        val left = surfaceLocation[0] - hostLocation[0]
        val top = surfaceLocation[1] - hostLocation[1]
        val destination = Rect(left, top, left + source.width, top + source.height)
        if (!destination.intersect(0, 0, width, height)) return
        val frame = source.holder.surfaceFrame
        if (source.width <= 0 || source.height <= 0 || frame.isEmpty) return
        val src = Rect(
            ((destination.left - left).toFloat() * frame.width() / source.width).roundToInt(),
            ((destination.top - top).toFloat() * frame.height() / source.height).roundToInt(),
            ((destination.right - left).toFloat() * frame.width() / source.width).roundToInt(),
            ((destination.bottom - top).toFloat() * frame.height() / source.height).roundToInt(),
        )
        if (src.isEmpty) return
        val bitmap = Bitmap.createBitmap(
            ceil(destination.width() / SoftwareScale).toInt().coerceAtLeast(1),
            ceil(destination.height() / SoftwareScale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val requestGeneration = generation
        surfaceCopyInFlight = true
        try {
            PixelCopy.request(source.holder.surface, src, bitmap, { result ->
                surfaceCopyInFlight = false
                if (result == PixelCopy.SUCCESS && generation == requestGeneration && isShown &&
                    surfaceSamplingAllowed && !secureActivityWindow(context) && embeddedView.titleBarCaptureSurface() === source) {
                    surfaceFrame = bitmap
                    surfaceDestination = destination
                    surfaceCopySucceeded = true
                } else {
                    bitmap.recycle()
                    surfaceFrame = null
                    surfaceCopySucceeded = false
                }
                softwareDirty = true
                invalidate()
            }, mainHandler)
        } catch (error: IllegalArgumentException) {
            surfaceCopyInFlight = false
            bitmap.recycle()
            surfaceFrame = null
            surfaceCopySucceeded = false
            softwareDirty = true
            invalidate()
        }
    }

    private fun clearSurfaceFrame() {
        surfaceCopySucceeded = false
        if (surfaceFrame != null) {
            surfaceFrame = null
            softwareDirty = true
            invalidate()
        }
    }

    private fun findEmbedded(root: View): EmbeddedAppSurfaceView? {
        if (root is EmbeddedAppSurfaceView) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) {
            findEmbedded(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun findFittedFrame(root: View): View? {
        if (root is AswRfbView || root is RemoteHostWindowView) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) {
            findFittedFrame(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun contentTopOffset(): Float {
        val view = fittedFrame ?: return 0f
        val top = when (view) {
            is AswRfbView -> view.titleEffectContentTop()
            is RemoteHostWindowView -> view.titleEffectContentTop()
            else -> 0f
        }
        content.getLocationInWindow(contentLocation)
        view.getLocationInWindow(fittedLocation)
        return (fittedLocation[1] - contentLocation[1] + top).coerceAtLeast(0f)
    }

    private fun secureActivityWindow(context: Context): Boolean {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            current = current.baseContext
        }
        return false
    }

    companion object {
        private const val SoftwareScale = 4f
        private const val ContentUpdateMs = 125L
        private const val SurfaceUpdateMs = 125L
        private const val SurfaceRetryMs = 750L
    }
}
