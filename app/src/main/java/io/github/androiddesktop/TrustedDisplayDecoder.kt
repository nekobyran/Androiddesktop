package io.github.androiddesktop

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface

import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.util.concurrent.atomic.AtomicBoolean

/** Decodes the authenticated local AVC stream directly into the managed window Surface. */
class TrustedDisplayDecoder(
    private val streamName: String,
    private val connectStream: () -> CoreLocalTransport.Connection,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val maxWidth: Int = width,
    private val maxHeight: Int = height,
    private val surface: Surface,
    private val codecOwnership: Any,
    private val onConnected: () -> Unit,
    private val onOutputAvailable: () -> Unit,
    private val onFrameRendered: () -> Unit,
    private val onError: (String) -> Unit,
    private val recoverBlackFrame: Boolean = false,
) {
    private val running = AtomicBoolean(false)
    @Volatile private var socket: CoreLocalTransport.Connection? = null
    @Volatile private var worker: Thread? = null
    private val frameBudget = FrameCpuBudget()

    // Only inspect buffers while a resize is pending. The regular frame notice
    // is throttled for thumbnail caching and may miss a static app's only frame.
    private class ResizeFrame(val width: Int, val height: Int, val gate: ResizeFrameGate) {
        @Volatile var output: MediaCodec? = null
        var firstPts = 0L

        fun observe(codec: MediaCodec, index: Int, pts: Long) {
            // The encoder's source PTS is forwarded unchanged by TrustedDisplaySession.
            // A pre-request frame may reach the render listener after the resize.
            if (output === codec || !gate.accepts(pts * 1_000L)) return
            val format = codec.getOutputFormat(index)
            val w = if (format.containsKey("crop-right") && format.containsKey("crop-left"))
                format.getInteger("crop-right") - format.getInteger("crop-left") + 1
            else format.getInteger(MediaFormat.KEY_WIDTH)
            val h = if (format.containsKey("crop-bottom") && format.containsKey("crop-top"))
                format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
            else format.getInteger(MediaFormat.KEY_HEIGHT)
            if (w == width && h == height) {
                firstPts = pts
                output = codec
            }
        }
    }

    @Volatile private var resizeFrame: ResizeFrame? = null

    internal fun awaitResizeFrame(width: Int, height: Int, gate: ResizeFrameGate) {
        resizeFrame = ResizeFrame(width, height, gate)
    }

    internal fun cancelResizeFrame() {
        resizeFrame = null
    }

    val isRunning: Boolean get() = running.get()

    internal fun setWorkerCpuPercent(percent: Int) = frameBudget.setPercent(percent)

    fun start() {
        check(running.compareAndSet(false, true)) { "TrustedDisplayDecoder already started" }
        worker = Thread({ runDecoder() }, "Androiddesktop-trusted-display-decoder-$streamName").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        cancelResizeFrame()
        running.set(false)
        runCatching { socket?.close() }
        worker?.interrupt()
    }

    private fun runDecoder() = synchronized(codecOwnership) {
        var decoder: MediaCodec? = null
        var output: DecoderOutput? = null
        var firstOutputReported = false
        fun outputReady() {
            if (!firstOutputReported) {
                firstOutputReported = true
                onOutputAvailable()
            }
        }
        try {
            if (!running.get()) return@synchronized
            check(width in 160..4096 && height in 160..4096) { "invalid trusted display size=${width}x$height" }
            check(fps in 15..120) { "invalid trusted display fps=$fps" }
            check(surface.isValid) { "decoder target Surface is invalid" }

            val connection = connectStream()
            socket = connection
            if (!running.get()) return@synchronized

            decoder = createStartedDecoder()
            val firstFrameReported = AtomicBoolean(false)
            var lastFrameNoticeMs = 0L
            fun listen(codec: MediaCodec) {
                codec.setOnFrameRenderedListener({ rendered, pts, nanos ->
                    val pending = resizeFrame
                    if (pending != null && pending.output === rendered && pts >= pending.firstPts &&
                        running.get() && pending.gate.rendered(nanos)) {
                        resizeFrame = null
                    }
                    val now = SystemClock.uptimeMillis()
                    if (running.get() && (firstFrameReported.compareAndSet(false, true) ||
                            now - lastFrameNoticeMs >= FRAME_CACHE_REFRESH_MS)) {
                        lastFrameNoticeMs = now
                        onFrameRendered()
                    }
                }, Handler(Looper.getMainLooper()))
            }
            listen(decoder)
            output = DecoderOutput(decoder, ::outputReady)
            if (running.get()) onConnected()


            val input = DataInputStream(connection.getInputStream())
            var payload = ByteArray(0)
            var videoReceived = false
            val pendingConfig = ByteArrayOutputStream()
            while (running.get()) {
                frameBudget.awaitNextWork()
                frameBudget.beginWork()
                val magic = try {
                    input.readInt()
                } catch (eof: EOFException) {
                    throw EOFException("trusted display stream closed")
                }
                check(magic == STREAM_MAGIC) { "invalid trusted display stream magic=0x${magic.toUInt().toString(16)}" }
                val flags = input.readInt()
                val ptsUs = input.readLong()
                val size = input.readInt()
                check(size in 1..MAX_PACKET_BYTES) { "invalid trusted display packet size=$size" }
                if (payload.size < size) payload = ByteArray(size)
                input.readFully(payload, 0, size)
                if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    pendingConfig.write(payload, 0, size)
                    frameBudget.finishWork()
                    continue
                }
                // 连接时编码器可能位于一组帧的中间。等同步帧到达后再提交，
                // 避免把缺少参考画面的增量帧当成首帧。
                if ((!videoReceived || pendingConfig.size() > 0) &&
                    flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0
                ) {
                    frameBudget.finishWork()
                    continue
                }
                var activeDecoder = decoder ?: error("trusted display decoder not initialized")
                var inputPayload = payload
                var inputSize = size
                if (pendingConfig.size() > 0) {
                    if (supportsAdaptivePlayback(activeDecoder)) {
                        pendingConfig.write(payload, 0, size)
                        inputPayload = pendingConfig.toByteArray()
                        inputSize = inputPayload.size
                    } else {
                        if (videoReceived) {
                            output?.retire()
                            activeDecoder.stop()
                            activeDecoder.release()
                            activeDecoder = createStartedDecoder()
                            decoder = activeDecoder
                            listen(activeDecoder)
                            output = DecoderOutput(activeDecoder, ::outputReady)
                        }
                        val config = pendingConfig.toByteArray()
                        queueInput(activeDecoder, config, config.size, ptsUs, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                    }
                    pendingConfig.reset()
                }
                queueInput(activeDecoder, inputPayload, inputSize, ptsUs, flags)
                videoReceived = true
                frameBudget.finishWork()
            }
        } catch (error: Throwable) {
            if (running.get()) {
                Log.e(TAG, "Trusted display decoder failed", error)
                onError("trusted display decoder ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            }
        } finally {
            running.set(false)
            runCatching { socket?.close() }
            socket = null
            output?.retire()
            decoder?.let { codec ->
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
            worker = null
        }
    }

    // Like Moonlight's renderer, drain independently from socket input. One
    // outstanding decoded buffer is enough even when the app becomes static.
    private inner class DecoderOutput(val codec: MediaCodec, val outputReady: () -> Unit) {
        @Volatile private var retired = false
        private val thread = Thread({
            val info = MediaCodec.BufferInfo()
            try {
                while (!retired && running.get()) {
                    val index = codec.dequeueOutputBuffer(info, 100_000L)
                    if (index < 0) continue
                    val render = !retired && running.get() && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    if (render) resizeFrame?.observe(codec, index, info.presentationTimeUs)
                    codec.releaseOutputBuffer(index, render)
                    if (render) outputReady()
                }
            } catch (error: IllegalStateException) {
                if (!retired && running.compareAndSet(true, false)) {
                    Log.e(TAG, "Decoder output failed", error)
                    stop()
                    onError("trusted display decoder ${error.message}")
                }
            }
        }, "Androiddesktop-output-$streamName").apply { start() }

        fun retire() {
            retired = true
            // stop() interrupts the socket reader. Finish handing back any buffer
            // still owned by the render worker before releasing this codec.
            while (thread.isAlive) {
                try {
                    thread.join()
                } catch (interrupted: InterruptedException) {
                    if (running.get()) throw interrupted
                }
            }
        }
    }

    private fun createStartedDecoder(): MediaCodec {
        fun formatFor(codec: MediaCodec): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= 30 && codec.codecInfo
                        .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                configureAdaptiveBounds(codec, this)
            }
        val recoveryCodec = if (recoverBlackFrame) findSoftwareAvcDecoderName(null) else null
        val primary = if (recoveryCodec == null) {
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } else {
            Log.i(TAG, "Retry first visible frame with $recoveryCodec")
            MediaCodec.createByCodecName(recoveryCodec)
        }
        val primaryName = primary.name
        try {
            primary.configure(formatFor(primary), surface, null, 0)
            primary.start()
            return primary
        } catch (error: MediaCodec.CodecException) {
            runCatching { primary.release() }
            if (error.errorCode != MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE) throw error

            val softwareName = findSoftwareAvcDecoderName(primaryName) ?: throw error
            val software = MediaCodec.createByCodecName(softwareName)
            try {
                software.configure(formatFor(software), surface, null, 0)
                software.start()
                Log.w(TAG, "AVC decoder resource exhausted on $primaryName; using software decoder $softwareName")
                return software
            } catch (softwareError: Throwable) {
                runCatching { software.release() }
                softwareError.addSuppressed(error)
                throw softwareError
            }
        } catch (error: Throwable) {
            runCatching { primary.release() }
            throw error
        }
    }

    private fun supportsAdaptivePlayback(codec: MediaCodec): Boolean {
        val capabilities = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        return capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback) &&
            capabilities.videoCapabilities.isSizeSupported(maxWidth, maxHeight)
    }

    private fun configureAdaptiveBounds(codec: MediaCodec, format: MediaFormat) {
        if (supportsAdaptivePlayback(codec)) {
            format.setInteger(MediaFormat.KEY_MAX_WIDTH, maxWidth)
            format.setInteger(MediaFormat.KEY_MAX_HEIGHT, maxHeight)
        }
    }

    private fun findSoftwareAvcDecoderName(excludedName: String?): String? =
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.firstOrNull { info ->
            !info.isEncoder &&
                !info.name.equals(excludedName, ignoreCase = true) &&
                info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) } &&
                isSoftwareCodec(info) &&
                info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                    .isSizeSupported(width, height)
        }?.name

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly) return true
        return info.name.startsWith("OMX.google.", ignoreCase = true) ||
            info.name.startsWith("c2.android.", ignoreCase = true)
    }

    private fun queueInput(
        decoder: MediaCodec,
        payload: ByteArray,
        payloadSize: Int,
        ptsUs: Long,
        sourceFlags: Int,
    ) {
        var index = -1
        while (running.get() && index < 0) index = decoder.dequeueInputBuffer(10_000L)
        if (!running.get()) return
        val buffer = decoder.getInputBuffer(index) ?: error("decoder input buffer unavailable index=$index")
        check(payloadSize <= buffer.capacity()) {
            "decoder input capacity=${buffer.capacity()} packet=$payloadSize"
        }
        buffer.clear()
        buffer.put(payload, 0, payloadSize)
        val inputFlags = sourceFlags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        decoder.queueInputBuffer(index, 0, payloadSize, ptsUs, inputFlags)
    }

    private companion object {
        const val TAG = "AndroiddesktopDecoder"

        const val STREAM_MAGIC = 0x41445631
        const val FRAME_CACHE_REFRESH_MS = 2_000L
        const val MAX_PACKET_BYTES = 8 * 1024 * 1024
    }
}
