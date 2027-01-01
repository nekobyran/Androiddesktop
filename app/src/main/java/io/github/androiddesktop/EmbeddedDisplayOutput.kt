package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors

/**
 * Window output for decoded third-party frames.
 *
 * Android 16 may keep an already-decoded SurfaceView layer out of the window composite after a
 * RenderNode, blur or window transition. The TextureView path draws into the window display list
 * instead, so the same frames stay visible in those transitions. Older releases keep the
 * SurfaceView path.
 */
internal abstract class EmbeddedDisplayOutput(
    val view: View,
    protected val mainHandler: Handler,
) {
    internal interface Listener {
        fun onOutputReady(width: Int, height: Int)
        fun onOutputLost()
    }

    /** True when frames belong to the window's own view layer instead of a separate layer. */
    abstract val sameLayer: Boolean
    internal var pendingTextureResize: ResizeFrameGate? = null
    abstract val surface: Surface?
    val isReady: Boolean get() = surface?.isValid == true

    /** Keep the producer buffer at the virtual display size instead of the view size. */
    abstract fun setBufferSize(width: Int, height: Int)

    /**
     * Copies current output into [target]. The callback may run synchronously and is always
     * invoked exactly once.
     */
    abstract fun copyFrame(target: Bitmap, onResult: (Boolean) -> Unit)

    open fun requestFrameRate(fps: Int) = Unit
    open fun release() = Unit

    companion object {
        fun create(context: Context, listener: Listener): EmbeddedDisplayOutput =
            if (Build.VERSION.SDK_INT >= 36) {
                TextureDisplayOutput(context, listener)
            } else {
                SurfaceDisplayOutput(context, listener)
            }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class GuardedEmbeddedSurfaceView(context: Context) : SurfaceView(context) {
    @Suppress("unused")
    protected fun onSetSurfacePositionAndScaleRT(
        transaction: SurfaceControl.Transaction,
        surface: SurfaceControl,
        positionLeft: Int,
        positionTop: Int,
        postScaleX: Float,
        postScaleY: Float,
    ) {
        if (!isAttachedToWindow || !holder.surface.isValid || !surface.isValid) return
        transaction.setPosition(surface, positionLeft.toFloat(), positionTop.toFloat())
        transaction.setScale(surface, postScaleX, postScaleY)
    }
}

private class SurfaceDisplayOutput(
    context: Context,
    private val listener: EmbeddedDisplayOutput.Listener,
) : EmbeddedDisplayOutput(newEmbeddedSurfaceView(context), Handler(Looper.getMainLooper())),
    SurfaceHolder.Callback {

    private val surfaceView get() = view as SurfaceView

    init {
        surfaceView.setZOrderOnTop(false)
        surfaceView.holder.setFormat(PixelFormat.RGBA_8888)
        surfaceView.holder.addCallback(this)
        if (Build.VERSION.SDK_INT >= 34) {
            surfaceView.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
        }
    }

    override val sameLayer: Boolean get() = false
    override val surface: Surface? get() = surfaceView.holder.surface.takeIf { it.isValid }

    private var bufferWidth = 0
    private var bufferHeight = 0

    override fun setBufferSize(width: Int, height: Int) {
        if (bufferWidth == width && bufferHeight == height) return
        bufferWidth = width
        bufferHeight = height
        if (width == 0 || height == 0) surfaceView.holder.setSizeFromLayout()
        else surfaceView.holder.setFixedSize(width, height)
    }

    private var requestedFps = 0

    override fun requestFrameRate(fps: Int) {
        if (fps == requestedFps) return
        requestedFps = fps
        if (isReady) applyFrameRate(surfaceView.holder)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = applyFrameRate(holder)

    private fun applyFrameRate(holder: SurfaceHolder) {
        if (Build.VERSION.SDK_INT >= 30) {
            val hostRefreshRate = requestedFps.takeIf { it > 0 }?.toFloat() ?: view.display?.refreshRate ?: 0f
            if (hostRefreshRate > 0f) {
                try {
                    holder.surface.setFrameRate(hostRefreshRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                } catch (error: IllegalArgumentException) {
                    Log.w(TAG, "Surface frame-rate hint rejected", error)
                } catch (error: IllegalStateException) {
                    Log.w(TAG, "Surface frame-rate hint failed", error)
                }
            }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        listener.onOutputReady(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        listener.onOutputLost()
    }

    override fun copyFrame(target: Bitmap, onResult: (Boolean) -> Unit) {
        val current = surface
        if (current == null) {
            onResult(false)
            return
        }
        // Android 12 copies synchronously in request(), then posts the listener.
        // Keep readback off the UI and input queues, including during mass restores.
        copies.execute {
            if (!current.isValid) {
                mainHandler.post { onResult(false) }
                return@execute
            }
            try {
                PixelCopy.request(current, target, { onResult(it == PixelCopy.SUCCESS) }, mainHandler)
            } catch (error: IllegalArgumentException) {
                Log.w(TAG, "PixelCopy rejected target=${target.width}x${target.height}", error)
                mainHandler.post { onResult(false) }
            } catch (error: IllegalStateException) {
                Log.w(TAG, "PixelCopy failed for current surface", error)
                mainHandler.post { onResult(false) }
            }
        }
    }

    override fun release() {
        surfaceView.holder.removeCallback(this)
    }

    private companion object {
        const val TAG = "EmbeddedDisplayOutput"
        val copies = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "Androiddesktop-frame-copy").apply { isDaemon = true }
        }
    }
}

private fun newEmbeddedSurfaceView(context: Context): SurfaceView =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GuardedEmbeddedSurfaceView(context)
    } else {
        SurfaceView(context)
    }

@RequiresApi(36)
private class TextureDisplayOutput(
    context: Context,
    private val listener: EmbeddedDisplayOutput.Listener,
) : EmbeddedDisplayOutput(TextureView(context), Handler(Looper.getMainLooper())),
    TextureView.SurfaceTextureListener {

    private val textureView get() = view as TextureView
    private var textureSurface: Surface? = null
    private var bufferWidth = 0
    private var bufferHeight = 0
    private var released = false

    init {
        textureView.isOpaque = true
        textureView.surfaceTextureListener = this
    }

    override val sameLayer: Boolean get() = true
    override val surface: Surface? get() = textureSurface?.takeIf { it.isValid }

    override fun setBufferSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || (bufferWidth == width && bufferHeight == height)) return
        bufferWidth = width
        bufferHeight = height
        textureView.surfaceTexture?.setDefaultBufferSize(width, height)
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        textureSurface?.release()
        textureSurface = Surface(surfaceTexture)
        surfaceTexture.setDefaultBufferSize(
            bufferWidth.takeIf { it > 0 } ?: width.coerceAtLeast(1),
            bufferHeight.takeIf { it > 0 } ?: height.coerceAtLeast(1),
        )
        listener.onOutputReady(width, height)
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        listener.onOutputReady(width, height)
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        pendingTextureResize = null
        listener.onOutputLost()
        textureSurface?.release()
        textureSurface = null
        return true
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        val gate = pendingTextureResize ?: return
        if (gate.rendered(surfaceTexture.timestamp)) pendingTextureResize = null
    }

    override fun copyFrame(target: Bitmap, onResult: (Boolean) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { copyFrame(target, onResult) }
            return
        }
        val copied = if (!textureView.isAvailable) {
            null
        } else {
            try {
                textureView.getBitmap(target)
            } catch (error: IllegalArgumentException) {
                Log.w(TAG, "Texture frame copy rejected target=${target.width}x${target.height}", error)
                null
            } catch (error: IllegalStateException) {
                Log.w(TAG, "Texture frame copy failed while unavailable", error)
                null
            }
        }
        onResult(copied != null)
    }

    override fun release() {
        released = true
        textureView.surfaceTextureListener = null
        textureSurface?.release()
        textureSurface = null
    }

    private companion object {
        const val TAG = "EmbeddedDisplayOutput"
    }
}
