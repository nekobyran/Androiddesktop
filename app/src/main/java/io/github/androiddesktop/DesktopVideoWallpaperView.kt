package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.TextureView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** 视频壁纸：不可见时释放播放器；输出帧在 MediaCodec 直通 Surface 前按目标帧率跳过。 */
@OptIn(UnstableApi::class)
class DesktopVideoWallpaperView(context: Context) : FrameLayout(context) {
    private val appContext = context.applicationContext
    private val targetFps = AtomicInteger(0)
    private val textureView = TextureView(context).apply {
        // Fit can expose the parent behind the transformed texture.
        isOpaque = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyScaleTransform()
            updateSamplingEffect()
        }
    }
    private var player: ExoPlayer? = null
    private var sourceUri: Uri? = null
    private var videoWidth = 0f
    private var videoHeight = 0f
    private var samplingEffect: WallpaperSamplingEffect? = null
    private var wantPlaying = false
    private var muted = true
    private var settings = WallpaperRenderSettings.Default

    init {
        alpha = 0f
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    internal var firstFrame: (() -> Unit)? = null

    fun setSource(uri: Uri?, renderSettings: WallpaperRenderSettings, muted: Boolean = true) {
        val sourceChanged = uri != sourceUri
        if (sourceChanged) {
            sourceUri = uri
            releasePlayer()
        }
        setRenderSettings(renderSettings)
        if (this.muted != muted) {
            this.muted = muted
            player?.let { active ->
                active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, muted).build()
                active.volume = if (muted) 0f else 1f
            }
        }
        if (sourceChanged && uri != null && wantPlaying) startPlayer()
    }

    fun setRenderSettings(renderSettings: WallpaperRenderSettings) {
        val next = renderSettings.sanitized()
        val restart = settings.needsShader != next.needsShader && player != null
        val positionMs = if (restart) player!!.currentPosition else 0L
        settings = next
        // Zero delegates all frame scheduling, including loop boundaries, to Media3.
        targetFps.set(if (next.videoNativeRate) 0 else next.targetFps)
        if (restart) {
            releasePlayer()
            if (wantPlaying) startPlayer(positionMs)
        }
        applyRenderEffect()
        applyScaleTransform()
        updateSamplingEffect()
    }

    fun play() {
        wantPlaying = true
        if (player == null && sourceUri != null) startPlayer()
        player?.play()
    }

    fun pause() {
        wantPlaying = false
        releasePlayer()
    }

    fun dispose() {
        wantPlaying = false
        releasePlayer()
        sourceUri = null
    }

    private fun startPlayer(positionMs: Long = 0L) {
        val uri = sourceUri ?: return
        val renderers = WallpaperRenderersFactory(appContext, targetFps)
        val created = ExoPlayer.Builder(appContext, renderers).build()
        player = created
        created.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player !== created) return
                setBackgroundColor(Color.BLACK)
                alpha = 1f
                firstFrame?.invoke()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (player !== created || videoSize.width <= 0 || videoSize.height <= 0) return
                videoWidth = videoSize.width * videoSize.pixelWidthHeightRatio
                videoHeight = videoSize.height.toFloat()
                applyScaleTransform()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "视频壁纸播放失败", error)
                if (player === created) releasePlayer()
            }
        })
        if (settings.needsShader) {
            // The effect pipeline must be selected before prepare, even before layout.
            created.setVideoEffects(emptyList())
            updateSamplingEffect()
        }
        created.setVideoTextureView(textureView)
        created.setMediaItem(MediaItem.fromUri(uri))
        if (positionMs > 0L) created.seekTo(positionMs)
        created.repeatMode = Player.REPEAT_MODE_ONE
        created.trackSelectionParameters = created.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, muted).build()
        created.volume = if (muted) 0f else 1f
        created.prepare()
        created.playWhenReady = wantPlaying
    }

    private fun releasePlayer() {
        val current = player ?: return
        player = null
        alpha = 0f
        current.clearVideoTextureView(textureView)
        current.release()
        videoWidth = 0f
        videoHeight = 0f
        samplingEffect = null
    }

    private fun updateSamplingEffect() {
        if (!settings.needsShader) return
        val current = player ?: return
        val width = textureView.width
        val height = textureView.height
        val next = if (width > 0 && height > 0) {
            WallpaperSamplingEffect(width, height, settings.scaleMode, settings.antiAlias, resources.displayMetrics.density)
        } else {
            null
        }
        if (next == samplingEffect) return
        samplingEffect = next
        current.setVideoEffects(next?.let { listOf(it) } ?: emptyList())
    }

    private val WallpaperRenderSettings.needsShader get() = !antiAlias || scaleMode.nativeSize

    /** 平铺、原尺寸和最近邻路径已在 GPU 处理为视图尺寸。 */
    private fun applyScaleTransform() {
        if (settings.needsShader) {
            textureView.setTransform(null)
            return
        }
        val viewWidth = textureView.width.toFloat()
        val viewHeight = textureView.height.toFloat()
        if (videoWidth <= 0f || videoHeight <= 0f || viewWidth <= 0f || viewHeight <= 0f) {
            textureView.setTransform(null)
            return
        }
        val sx = viewWidth / videoWidth
        val sy = viewHeight / videoHeight
        val uniform = when (settings.scaleMode) {
            WallpaperScaleMode.Crop -> maxOf(sx, sy)
            WallpaperScaleMode.Fit -> minOf(sx, sy)
            WallpaperScaleMode.Stretch -> 0f
            else -> return
        }
        val matrix = android.graphics.Matrix()
        if (settings.scaleMode != WallpaperScaleMode.Stretch) {
            matrix.setScale(uniform / sx, uniform / sy, viewWidth / 2f, viewHeight / 2f)
        }
        textureView.setTransform(matrix)
    }

    private fun applyRenderEffect() {
        if (Build.VERSION.SDK_INT < 31) return
        val radiusPx = settings.blurRadiusDp * resources.displayMetrics.density
        textureView.setRenderEffect(
            if (radiusPx > 0f) RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP) else null,
        )
    }

    private companion object { const val TAG = "AndroiddesktopVideoWallpaper" }
}

/** Reuses Media3 1.11.0 MediaCodecVideoRenderer's output-buffer and lifecycle contracts. */
@OptIn(UnstableApi::class)
private class WallpaperRenderersFactory(context: Context, private val targetFps: AtomicInteger) :
    DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
        out.add(WallpaperVideoRenderer(builder, targetFps))
    }
}

@OptIn(UnstableApi::class)
private class WallpaperVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val targetFps: AtomicInteger,
) : MediaCodecVideoRenderer(builder) {
    private var lastRenderedUs = Long.MIN_VALUE
    private var nextFrameUs = Long.MIN_VALUE
    private var scheduledFps = 0

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        lastRenderedUs = Long.MIN_VALUE
        nextFrameUs = Long.MIN_VALUE
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun processOutputBuffer(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        codec: MediaCodecAdapter?,
        buffer: ByteBuffer?,
        bufferIndex: Int,
        bufferFlags: Int,
        sampleCount: Int,
        bufferPresentationTimeUs: Long,
        isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean,
        format: Format,
    ): Boolean {
        val presentationUs = bufferPresentationTimeUs - outputStreamOffsetUs
        val fps = targetFps.get()
        if (fps != scheduledFps || presentationUs < lastRenderedUs) {
            nextFrameUs = Long.MIN_VALUE
            scheduledFps = fps
        }
        if (fps > 0 && !isDecodeOnlyBuffer && !isLastBuffer && nextFrameUs != Long.MIN_VALUE &&
            presentationUs + TIMESTAMP_TOLERANCE_US < nextFrameUs
        ) {
            skipOutputBuffer(requireNotNull(codec), bufferIndex, presentationUs)
            return true
        }
        return super.processOutputBuffer(
            positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags, sampleCount,
            bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format,
        )
    }

    override fun renderOutputBufferV21(
        codec: MediaCodecAdapter,
        index: Int,
        presentationTimeUs: Long,
        releaseTimeNs: Long,
    ) {
        super.renderOutputBufferV21(codec, index, presentationTimeUs, releaseTimeNs)
        val fps = targetFps.get()
        if (fps == 0 || fps != scheduledFps) return
        val intervalUs = 1_000_000L / fps
        nextFrameUs = if (nextFrameUs == Long.MIN_VALUE || presentationTimeUs < lastRenderedUs) {
            presentationTimeUs + intervalUs
        } else {
            maxOf(nextFrameUs + intervalUs, presentationTimeUs + 1L)
        }
        lastRenderedUs = presentationTimeUs
    }

    private companion object { const val TIMESTAMP_TOLERANCE_US = 500L }
}
