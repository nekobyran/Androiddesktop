package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.LinearGradient
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.RenderScriptBlur
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Reuses the content display list for the title strip, as BlurView's BlurTarget does. */
internal class WindowEffectContent(context: Context, private val onInputAttempt: () -> Unit) : FrameLayout(context) {
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> onInputAttempt()
        }
        return super.dispatchTouchEvent(event)
    }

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
    private val mirrorTransform = android.graphics.Matrix()
    private var seamShader: RuntimeShader? = null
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
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        visibility = GONE
        content.onContentDrawn = ::contentDrawn
    }

    fun setEffects(blur: Boolean, radiusDp: Int, reflection: Boolean) {
        blurEnabled = blur
        blurRadiusDp = radiusDp.coerceIn(1, 40)
        reflectionEnabled = reflection
        updateContentRecording()
        applyRenderEffect()
        if (!active()) releaseSnapshots()
        softwareDirty = true
        invalidate()
        updateLegacyPreDraw()
    }

    fun contentReplaced() {
        generation++
        embedded = findEmbedded(content)
        fittedFrame = findFittedFrame(content)
        updateContentRecording()
        applyRenderEffect()
        softwareBitmap = null
        softwareDirty = true
        invalidate()
    }

    /**
     * An embedded Android window uses a separate SurfaceView layer below Android 16.
     * Reading that layer back through PixelCopy into the title strip stalls the GPU
     * every focus change, so those windows keep the normal Material title bar instead.
     * In-window panels and TextureView output stay in the display list and support blur.
     */
    private fun active() = (blurEnabled || reflectionEnabled) && embedded?.titleBarUsesViewLayer() != false
    fun hasEffects() = active()
    fun reflectsContent() = active() && reflectionEnabled

    private fun applyRenderEffect() {
        if (Build.VERSION.SDK_INT < 31) return
        if (!active() || width == 0 || height == 0) {
            setRenderEffect(null)
            return
        }
        val density = resources.displayMetrics.density
        val seam = if (reflectionEnabled && Build.VERSION.SDK_INT >= 33) {
            val shader = seamShader ?: RuntimeShader(ReflectionSeam).also { seamShader = it }
            shader.setFloatUniform("size", width.toFloat(), height.toFloat())
            shader.setFloatUniform("band", minOf(height * .45f, 10f * density))
            RenderEffect.createRuntimeShaderEffect(shader, "source")
        } else if (reflectionEnabled) {
            // Android 12 supports effect composition but not runtime shaders.
            val band = minOf(height * .45f, 10f * density)
            val fade = LinearGradient(0f, height - band, 0f, height.toFloat(),
                Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
            val softened = RenderEffect.createBlurEffect(band * .24f, band * .24f, Shader.TileMode.CLAMP)
            val masked = RenderEffect.createBlendModeEffect(
                RenderEffect.createShaderEffect(fade), softened, BlendMode.SRC_IN
            )
            RenderEffect.createBlendModeEffect(RenderEffect.createOffsetEffect(0f, 0f), masked, BlendMode.SRC_OVER)
        } else null
        val radius = if (blurEnabled) blurRadiusDp * density else 0f
        val blur = if (radius > 0f) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null
        setRenderEffect(if (blur != null && seam != null) RenderEffect.createChainEffect(seam, blur) else seam ?: blur)
    }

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
        if (reflectionEnabled) canvas.concat(mirrorTransform)
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
            canvas.translate(0f, -contentTopOffset())
            content.drawHardwareStrip(canvas)
        } else {
            if (softwareDirty) updateSoftwareStrip()
            softwareBitmap?.let { canvas.drawBitmap(it, null, Rect(0, 0, width, height), bitmapPaint) }
        }
        canvas.restoreToCount(save)
        if (!reflectionEnabled) {
            tintPaint.color = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 186)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), tintPaint)
        }
    }

    private fun updateSoftwareStrip() {
        softwareDirty = false
        val radiusPx = (if (blurEnabled) blurRadiusDp else 1) * resources.displayMetrics.density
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
            if (blurEnabled || reflectionEnabled) {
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
        if (w > 0 && h > 0) {
            val widthPx = w.toFloat()
            val heightPx = h.toFloat()
            // Pull the two join points inward before mirroring. The far edge stays full width.
            val inset = minOf(widthPx / 8f, heightPx / 4f, (DesktopShape.RADIUS_DP + 1) * resources.displayMetrics.density)
            mirrorTransform.setPolyToPoly(
                floatArrayOf(inset, 0f, widthPx - inset, 0f, widthPx, heightPx, 0f, heightPx), 0,
                floatArrayOf(0f, heightPx, widthPx, heightPx, widthPx, 0f, 0f, 0f), 0, 4,
            )
        }
        applyRenderEffect()
        generation++
        softwareDirty = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        content.onContentDrawn = ::contentDrawn
        embedded = findEmbedded(content)
        fittedFrame = findFittedFrame(content)
        updateContentRecording()
        applyRenderEffect()
        updateLegacyPreDraw()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateContentRecording(isVisible)
        if (isVisible) {
            softwareDirty = true
            updateLegacyPreDraw()
        } else {
            removeLegacyPreDraw()
            releaseSnapshots()
        }
    }

    override fun onDetachedFromWindow() {
        removeLegacyPreDraw()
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
        softwareBitmap = null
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

    /**
     * A SurfaceView lives in its own SurfaceControl layer. Replaying its RenderNode inside
     * the recorded content node duplicates position updates and crashes Huawei Android 12
     * libgui, so separate-layer embedded content never enters the recorded title node.
     */
    private fun updateContentRecording(visible: Boolean = isShown) {
        content.setRecordingEnabled(visible && active())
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

    companion object {
        private const val ReflectionSeam = """
            uniform shader source;
            uniform float2 size;
            uniform float band;
            half4 main(float2 p) {
                float t = 1.0 - smoothstep(0.0, band, size.y - p.y);
                if (t <= 0.0) return source.eval(p);
                float r = band * t * 0.24;
                float2 q = p - float2(0.0, r);
                float2 hi = size - float2(0.5);
                float2 lo = float2(0.5);
                half4 c = source.eval(clamp(q, lo, hi)) * 0.4;
                c += source.eval(clamp(q + float2(r, 0.0), lo, hi)) * 0.15;
                c += source.eval(clamp(q - float2(r, 0.0), lo, hi)) * 0.15;
                c += source.eval(clamp(q + float2(0.0, r), lo, hi)) * 0.15;
                c += source.eval(clamp(q - float2(0.0, r), lo, hi)) * 0.15;
                return c;
            }
        """
        private const val SoftwareScale = 4f
        private const val ContentUpdateMs = 125L
    }
}
