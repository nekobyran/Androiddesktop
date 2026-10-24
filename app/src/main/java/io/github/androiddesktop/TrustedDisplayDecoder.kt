package io.github.androiddesktop

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface

import java.io.DataInputStream
import java.io.EOFException
import java.util.concurrent.atomic.AtomicBoolean

/** Decodes the authenticated local AVC stream directly into the managed window Surface. */
class TrustedDisplayDecoder(
    private val streamName: String,
    private val connectStream: () -> CoreLocalTransport.Connection,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val surface: Surface,
    private val codecOwnership: Any,
    private val onConnected: () -> Unit,
    private val onOutputAvailable: () -> Unit,
    private val onFrameRendered: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    @Volatile private var socket: CoreLocalTransport.Connection? = null
    @Volatile private var worker: Thread? = null

    val isRunning: Boolean get() = running.get()

    fun start() {
        check(running.compareAndSet(false, true)) { "TrustedDisplayDecoder already started" }
        worker = Thread({ runDecoder() }, "Androiddesktop-trusted-display-decoder-$streamName").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { socket?.close() }
        worker?.interrupt()
    }

    private fun runDecoder() = synchronized(codecOwnership) {
        var decoder: MediaCodec? = null
        try {
            if (!running.get()) return@synchronized
            check(width in 320..4096 && height in 320..4096) { "invalid trusted display size=${width}x$height" }
            check(fps in 15..120) { "invalid trusted display fps=$fps" }
            check(surface.isValid) { "decoder target Surface is invalid" }

            val connection = connectStream()
            socket = connection
            if (!running.get()) return@synchronized

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            }
            decoder = createStartedDecoder(format)
            val firstFrameReported = AtomicBoolean(false)
            decoder.setOnFrameRenderedListener({ _, _, _ ->
                if (running.get() && firstFrameReported.compareAndSet(false, true)) onFrameRendered()
            }, Handler(Looper.getMainLooper()))
            if (running.get()) onConnected()


            val input = DataInputStream(connection.getInputStream())
            val outputInfo = MediaCodec.BufferInfo()
            var payload = ByteArray(0)
            var firstOutputReported = false
            while (running.get()) {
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
                val outputAvailable = queueInput(decoder, payload, size, ptsUs, flags, outputInfo)
                if (outputAvailable && !firstOutputReported) {
                    firstOutputReported = true
                    onOutputAvailable()
                }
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
            decoder?.let { codec ->
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
            worker = null
        }
    }

        private fun createStartedDecoder(format: MediaFormat): MediaCodec {
        val primary = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val primaryName = primary.name
        try {
            primary.configure(format, surface, null, 0)
            primary.start()
            return primary
        } catch (error: MediaCodec.CodecException) {
            runCatching { primary.release() }
            if (error.errorCode != MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE) throw error

            val softwareName = findSoftwareAvcDecoderName(primaryName) ?: throw error
            val software = MediaCodec.createByCodecName(softwareName)
            try {
                software.configure(format, surface, null, 0)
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

    private fun findSoftwareAvcDecoderName(excludedName: String): String? =
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.firstOrNull { info ->
            !info.isEncoder &&
                !info.name.equals(excludedName, ignoreCase = true) &&
                info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) } &&
                isSoftwareCodec(info)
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
        outputInfo: MediaCodec.BufferInfo,
    ): Boolean {
        var outputAvailable = false
        var queued = false
        while (running.get() && !queued) {
            outputAvailable = drainOutput(decoder, outputInfo) || outputAvailable
            val index = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
            if (index < 0) continue
            val buffer = decoder.getInputBuffer(index)
                ?: error("decoder input buffer unavailable index=$index")
            check(payloadSize <= buffer.capacity()) {
                "decoder input capacity=${buffer.capacity()} packet=$payloadSize"
            }
            buffer.clear()
            buffer.put(payload, 0, payloadSize)
            val inputFlags = sourceFlags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            decoder.queueInputBuffer(index, 0, payloadSize, ptsUs, inputFlags)
            queued = true
        }
        return drainOutput(decoder, outputInfo) || outputAvailable
    }

    private fun drainOutput(
        decoder: MediaCodec,
        outputInfo: MediaCodec.BufferInfo,
    ): Boolean {
        var outputAvailable = false
        while (running.get()) {
            val index = decoder.dequeueOutputBuffer(outputInfo, 0L)
            when {
                index >= 0 -> {
                    val rendered = running.get() && outputInfo.size > 0 &&
                        (outputInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    decoder.releaseOutputBuffer(index, rendered)
                    outputAvailable = outputAvailable || rendered
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                else -> return outputAvailable
            }
        }
        return outputAvailable
    }

        private companion object {
        const val TAG = "AndroiddesktopDecoder"

        const val STREAM_MAGIC = 0x41445631
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_PACKET_BYTES = 8 * 1024 * 1024
    }
}
