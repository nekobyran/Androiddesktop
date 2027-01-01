/*
 * Bounded RenderNode sampling for Dimezis/BlurView 3.2.0 (Apache-2.0).
 * Based on RenderNodeBlurController's target sampling and overlay/noise order.
 * https://github.com/Dimezis/BlurView/tree/version-3.2.0
 */
package eightbitlab.com.blurview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import kotlin.math.ceil

/**
 * Persistent desktop chrome needs only its own backdrop and blur kernel margin.
 * Upstream allocates a target-sized effect node for every small capsule; on a
 * phone desktop this repeatedly filters several full-screen layers per frame.
 * The platform RenderNode/RenderEffect still performs all capture and blur.
 */
class CroppedBlurView(context: Context) : BlurView(context) {
    internal var lensRadius: Float? = null
    internal var glassScope = GlassScope.Dock
    internal var shadowOutside = false
    internal var studioOpacity = 1f
    internal var studioReady = false
        private set
    private var studioLayer: StudioTexture? = null

    internal fun fitDock(vertical: Boolean, spread: Float, drift: Float) {
        studioLayer?.fitDock(vertical, spread, drift)
    }

    // The texture is decoration. It must not enlarge a wrap-content taskbar island.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val texture = studioLayer
        if (texture == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val params = texture.layoutParams as LayoutParams
        params.width = 0
        params.height = 0
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        params.width = LayoutParams.MATCH_PARENT
        params.height = LayoutParams.MATCH_PARENT
        texture.measure(
            MeasureSpec.makeMeasureSpec(measuredWidth - params.leftMargin - params.rightMargin, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(measuredHeight - params.topMargin - params.bottomMargin, MeasureSpec.EXACTLY),
        )
    }

    /** Additional layers in this view's coordinates, recorded into the same bounded effect. */
    internal var drawBelow: ((Canvas) -> Unit)? = null
    internal var belowUnchanged: (() -> Boolean)? = null

    override fun setupWith(
        target: BlurTarget,
        algorithm: BlurAlgorithm?,
        scaleFactor: Float,
        applyNoise: Boolean,
    ): BlurViewFacade {
        val original = super.setupWith(target, algorithm, scaleFactor, applyNoise)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            original.setBlurAutoUpdate(false)
            blurController = CropController(this, target, original as RenderNodeBlurController, scaleFactor, applyNoise)
        }
        lensRadius?.let { corner ->
            if (shadowOutside) {
                clipChildren = false
                clipToPadding = false
            }
            val studio = StudioTexture(this, target, glassScope, corner, shadowOutside,
                onReady = {
                    studioReady = true
                    (parent as? android.view.View)?.invalidate()
                    blurController.setBlurAutoUpdate(false)
                    blurController.setBlurEnabled(false)
                },
                onError = {
                    studioReady = false
                    (parent as? android.view.View)?.invalidate()
                    blurController.setBlurEnabled(true)
                    blurController.setBlurAutoUpdate(true)
                })
            studio.alpha = studioOpacity
            studioLayer = studio
            addView(studio, 0)
        }
        return blurController
    }

    override fun notifyRotationChanged(rotation: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurController is CropController) {
            (blurController as CropController).original.updateRotation(rotation)
            invalidate()
        } else super.notifyRotationChanged(rotation)
    }

    override fun notifyScaleXChanged(scaleX: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurController is CropController) {
            (blurController as CropController).original.updateScaleX(scaleX)
            invalidate()
        } else super.notifyScaleXChanged(scaleX)
    }

    override fun notifyScaleYChanged(scaleY: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurController is CropController) {
            (blurController as CropController).original.updateScaleY(scaleY)
            invalidate()
        } else super.notifyScaleYChanged(scaleY)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class CropController(
        private val view: CroppedBlurView,
        private val target: BlurTarget,
        val original: RenderNodeBlurController,
        private val scaleFactor: Float,
        private val applyNoise: Boolean,
    ) : BlurController {
        private val node = RenderNode("Desktop chrome cropped blur")
        private val targetToView = Matrix()
        private val recordedTransform = Matrix()
        private var recordedTarget: RenderNode? = null
        private var recordedEffect: RenderEffect? = null
        private val targetBounds = RectF()
        private var enabled = true
        private var overlay = Color.TRANSPARENT
        private var radius = 1f
        private var clear: Drawable? = null
        private var observing = false
        private var effect = makeEffect()
        private val listener = ViewTreeObserver.OnPreDrawListener {
            if (enabled && view.isShown) recordSnapshot()
            true
        }

        init { setBlurAutoUpdate(true) }

        private fun makeEffect(): RenderEffect = RenderEffect.createBlurEffect(
            radius * scaleFactor, radius * scaleFactor, Shader.TileMode.CLAMP,
        )

        private fun recordSnapshot() {
            if (view.width == 0 || view.height == 0 || target.width == 0 || target.height == 0) return
            // Three radii preserve the surrounding Gaussian samples at the crop edge.
            val padding = ceil(radius * scaleFactor * 3f).toInt()
            targetToView.reset()
            target.transformMatrixToGlobal(targetToView)
            view.transformMatrixToLocal(targetToView)
            targetBounds.set(0f, 0f, target.width.toFloat(), target.height.toFloat())
            targetToView.mapRect(targetBounds)
            // Keep the target's outer edge as the CLAMP boundary. Transparent
            // padding outside the desktop would otherwise fade a top/edge capsule.
            val left = maxOf(-padding, kotlin.math.floor(targetBounds.left).toInt())
            val top = maxOf(-padding, kotlin.math.floor(targetBounds.top).toInt())
            val right = minOf(view.width + padding, ceil(targetBounds.right).toInt())
            val bottom = minOf(view.height + padding, ceil(targetBounds.bottom).toInt())
            if (right <= left || bottom <= top) {
                node.discardDisplayList()
                return
            }
            // A display list references the live target node. Pure focus changes do
            // not alter the crop; custom painting and frame drawables still rerecord.
            val source = target.renderNode
            val cacheable = clear == null && (view.drawBelow == null || view.belowUnchanged != null)
            val moved = node.setPosition(left, top, right, bottom)
            if (cacheable && !moved && node.hasDisplayList() && recordedTarget === source &&
                recordedEffect === effect && recordedTransform == targetToView && view.belowUnchanged?.invoke() != false
            ) return
            val recording = node.beginRecording()
            recording.translate(-left.toFloat(), -top.toFloat())
            val checkpoint = recording.save()
            recording.concat(targetToView)
            clear?.draw(recording)
            recording.drawRenderNode(source)
            recording.restoreToCount(checkpoint)
            view.drawBelow?.invoke(recording)
            node.endRecording()
            // Reapply the cached effect for Android 12's RenderNode transform invalidation.
            node.setRenderEffect(effect)
            recordedTarget = if (cacheable) source else null
            recordedEffect = effect
            recordedTransform.set(targetToView)
        }

        override fun draw(canvas: Canvas): Boolean {
            if (!enabled) return true
            if (!canvas.isHardwareAccelerated) return original.draw(canvas)
            if (!node.hasDisplayList()) recordSnapshot()
            val checkpoint = canvas.save()
            canvas.clipRect(0, 0, view.width, view.height)
            canvas.drawRenderNode(node)
            if (applyNoise) Noise.apply(canvas, view.context, view.width, view.height)
            if (overlay != Color.TRANSPARENT) canvas.drawColor(overlay)
            canvas.restoreToCount(checkpoint)
            return true
        }

        override fun updateBlurViewSize() { view.invalidate() }

        override fun destroy() {
            setBlurAutoUpdate(false)
            node.discardDisplayList()
            original.destroy()
        }

        override fun setBlurEnabled(enabled: Boolean): BlurViewFacade {
            this.enabled = enabled
            original.setBlurEnabled(enabled)
            view.invalidate()
            return this
        }

        override fun setBlurAutoUpdate(enabled: Boolean): BlurViewFacade {
            if (observing) view.viewTreeObserver.removeOnPreDrawListener(listener)
            observing = enabled
            if (enabled) view.viewTreeObserver.addOnPreDrawListener(listener)
            return this
        }

        override fun setFrameClearDrawable(drawable: Drawable?): BlurViewFacade {
            clear = drawable
            original.setFrameClearDrawable(drawable)
            view.invalidate()
            return this
        }

        override fun setBlurRadius(radius: Float): BlurViewFacade {
            this.radius = radius
            effect = makeEffect()
            original.setBlurRadius(radius)
            view.invalidate()
            return this
        }

        override fun setOverlayColor(overlayColor: Int): BlurViewFacade {
            overlay = overlayColor
            original.setOverlayColor(overlayColor)
            view.invalidate()
            return this
        }
    }
}
