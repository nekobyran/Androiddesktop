package eightbitlab.com.blurview

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.*

/** Draw an independent target, never the layer containing this texture. */
internal class StudioTexture(
    private val holder: CroppedBlurView,
    private val target: BlurTarget,
    private val scope: GlassScope,
    private val radius: Float,
    private val wide: Boolean,
    private val onReady: () -> Unit,
    private val onError: () -> Unit,
) : TextureView(holder.context), TextureView.SurfaceTextureListener,
    ViewTreeObserver.OnPreDrawListener, SharedPreferences.OnSharedPreferenceChangeListener {
    private var prefs = StudioProfile.prefs(context)
    private val density = resources.displayMetrics.density
    private var gpu: StudioGpu? = null
    private var input: Surface? = null
    private var margin = 0
    private var controls = StudioProfile.controls(prefs, scope)
    private var pendingFrame = false
    private var inFlight = false
    private var dirty = false
    private val transform = Matrix()
    private val lastTransform = Matrix()
    private val bounds = RectF()
    private var geometry: Map<String, FloatArray> = emptyMap()
    private var invalid = true
    private var startX = 0
    private var startY = 0
    private var lastW = 0
    private var lastH = 0
    private var cropWidth = 0
    private var cropHeight = 0
    private val submit = Runnable {
        pendingFrame = false
        val producer = input
        if (isShown && producer != null && producer.isValid) capture(producer)
    }

    init {
        isOpaque = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
        resizeShadow()
    }

    private var extraWidth = 0
    private var extraHeight = 0
    private var shiftX = 0f
    private var shiftY = 0f
    private var reserve = 0

    fun fitDock(vertical: Boolean, spread: Float, drift: Float) {
        val grow = (spread * 2).roundToInt()
        val w = if (vertical) 0 else grow
        val h = if (vertical) grow else 0
        // The display compositor quantizes the origin and extent separately.
        val start = (drift - spread).roundToInt().toFloat()
        val x = if (vertical) 0f else start
        val y = if (vertical) start else 0f
        if (w == extraWidth && h == extraHeight && x == shiftX && y == shiftY) return
        if (w != extraWidth || h != extraHeight) geometry = emptyMap()
        extraWidth = w
        extraHeight = h
        shiftX = x
        shiftY = y
        val needed = ceil(spread + abs(drift) + 8 * density).toInt()
        if (needed > margin) {
            reserve = max(needed, ceil(96 * density).toInt())
            resizeShadow()
            invalid = true
        }
        if (input != null && !invalid) gpu?.reshape(lensUniforms())
    }

    private fun lensUniforms(): Map<String, FloatArray> {
        val w = holder.width + extraWidth
        val h = holder.height + extraHeight
        if (geometry.isEmpty()) geometry = GlassOutline(w, h, radius, density).uniforms()
        return geometry + mapOf(
            "lensOrigin" to floatArrayOf(margin + shiftX, margin + shiftY),
            "lensSize" to floatArrayOf(w.toFloat(), h.toFloat()),
        )
    }

    private fun resizeShadow() {
        margin = if (wide) max(reserve, ceil(controls.getValue("blurControl")[2] * density).toInt() + 2) else 0
        layoutParams = FrameLayout.LayoutParams(-1, -1).apply {
            setMargins(-margin, -margin, -margin, -margin)
        }
    }

    fun bindMode(next: SharedPreferences) {
        if (prefs === next) return
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        prefs = next
        prefs.registerOnSharedPreferenceChangeListener(this)
        updateControls(StudioProfile.controls(prefs, scope))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        StudioProfile.visible.add(this)
        val active = StudioProfile.prefs(context)
        if (prefs === active) prefs.registerOnSharedPreferenceChangeListener(this) else bindMode(active)
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        StudioProfile.visible.remove(this)
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        viewTreeObserver.removeOnPreDrawListener(this)
        stop()
        super.onDetachedFromWindow()
    }

    private fun effectiveScope() = if (prefs.getBoolean(StudioProfile.OVERRIDE, true)) GlassScope.Global else scope

    fun preview(profile: GlassScope, dial: GlassDial, value: Int) {
        if (effectiveScope() == profile) updateControls(StudioProfile.controls(prefs, scope, dial, value))
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences, key: String?) {
        if (key == StudioProfile.OVERRIDE || key == null || key.startsWith(effectiveScope().name + ".")) {
            updateControls(StudioProfile.controls(prefs, scope))
        }
    }

    private fun updateControls(next: Map<String, FloatArray>) {
        val resize = wide && controls.getValue("blurControl")[2] != next.getValue("blurControl")[2]
        controls = next
        invalid = true
        if (resize) resizeShadow()
        invalidate()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        invalid = true
        gpu = StudioGpu(context.applicationContext, texture, context.assets.open("lume-studio.frag").bufferedReader().use { it.readText() },
            { surface ->
                input = surface
                if (wide) gpu?.reshape(lensUniforms())
                requestFrame()
            }, {
                Log.i("LumeStudio", "Presented scope=$scope lens=${holder.width}x${holder.height} radius=$radius density=$density source=${cropWidth}x$cropHeight")
                onReady()
            }, ::fail)
        invalidate()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        invalid = true
        invalidate()
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        inFlight = false
        if (dirty) requestFrame()
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        stop()
        return true
    }

    private fun stop() {
        removeCallbacks(submit)
        pendingFrame = false
        inFlight = false
        dirty = false
        input = null
        gpu?.release()
        gpu = null
    }

    private fun fail(error: Throwable) {
        Log.e("LumeStudio", "Material capture failed for $scope", error)
        stop()
        visibility = View.GONE
        onError()
    }

    private fun requestFrame() {
        dirty = true
        if (pendingFrame || inFlight || input == null || !isShown) return
        pendingFrame = true
        postOnAnimation(submit)
    }

    override fun onPreDraw(): Boolean {
        val renderer = gpu ?: return true
        if (!isShown || holder.width == 0 || holder.height == 0 || target.width == 0 || target.height == 0) return true
        transform.reset()
        if (Build.VERSION.SDK_INT >= 29) {
            target.transformMatrixToGlobal(transform)
            transformMatrixToLocal(transform)
        } else {
            val targetPosition = IntArray(2)
            val position = IntArray(2)
            target.getLocationInWindow(targetPosition)
            getLocationInWindow(position)
            transform.setTranslate((targetPosition[0] - position[0]).toFloat(), (targetPosition[1] - position[1]).toFloat())
        }
        if (!invalid && lastTransform == transform && lastW == width && lastH == height) {
            if (target.isDirty || dirty) requestFrame()
            return true
        }
        bounds.set(0f, 0f, target.width.toFloat(), target.height.toFloat())
        transform.mapRect(bounds)
        val padding = ceil(160f * density).toInt()
        val left = max(-padding, floor(bounds.left).toInt())
        val top = max(-padding, floor(bounds.top).toInt())
        val right = min(width + padding, ceil(bounds.right).toInt())
        val bottom = min(height + padding, ceil(bounds.bottom).toInt())
        if (right <= left || bottom <= top) return true
        if (lastW != width || lastH != height) geometry = emptyMap()
        val changed = invalid || lastW != width || lastH != height || startX != left || startY != top ||
            cropWidth != right - left || cropHeight != bottom - top
        lastW = width
        lastH = height
        lastTransform.set(transform)
        startX = left
        startY = top
        cropWidth = right - left
        cropHeight = bottom - top
        invalid = false
        if (!changed) {
            requestFrame()
            return true
        }
        input = null
        val uniforms = lensUniforms() + controls + mapOf(
            "surfaceOrigin" to floatArrayOf(0f, 0f),
            "surfaceSize" to floatArrayOf(width.toFloat(), height.toFloat()),
            "outputOrigin" to floatArrayOf(left.toFloat(), top.toFloat()),
            "outputSize" to floatArrayOf(cropWidth.toFloat(), cropHeight.toFloat()),
            "sampleBoundsMin" to floatArrayOf(left + 0.5f, top + 0.5f),
            "sampleBoundsMax" to floatArrayOf(right - 0.5f, bottom - 0.5f),
            "effect" to floatArrayOf(0.69f, 0.18f, 1.1f, density),
            "optical" to floatArrayOf(0f, 3f, 0.55f, radius),
        )
        renderer.configure(width, height, cropWidth, cropHeight, uniforms)
        return true
    }

    private fun capture(surface: Surface) {
        try {
            dirty = false
            inFlight = true
            val canvas = surface.lockHardwareCanvas()
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvas.translate(-startX.toFloat(), -startY.toFloat())
                canvas.concat(lastTransform)
                if (Build.VERSION.SDK_INT >= 31 && target.renderNode.hasDisplayList()) {
                    canvas.drawRenderNode(target.renderNode)
                } else target.draw(canvas)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
        } catch (failure: RuntimeException) {
            fail(failure)
        }
    }
}
