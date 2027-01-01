package io.github.androiddesktop

import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

/** Real native AVC/AAC fixtures, following the public Grafika EncodeAndMux pattern. */
internal object VideoEditorFixture {
    fun create(file: File, blue: Boolean = false, width: Int = 320, height: Int = 180, whiteRightHalf: Boolean = false) {
        val video = File(file.parentFile, file.nameWithoutExtension + "-video.mp4")
        val audio = File(file.parentFile, file.nameWithoutExtension + "-audio.m4a")
        video(video, blue, width, height, whiteRightHalf)
        audio(audio)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val sources = listOf(video, audio).map { source -> MediaExtractor().apply { setDataSource(source.path) } }
        var started = false
        try {
            val tracks = sources.map { extractor -> extractor.selectTrack(0); muxer.addTrack(extractor.getTrackFormat(0)) }
            muxer.start(); started = true
            val bytes = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            sources.forEachIndexed { index, extractor ->
                while (true) {
                    bytes.clear()
                    val count = extractor.readSampleData(bytes, 0)
                    if (count < 0) break
                    info.set(0, count, extractor.sampleTime,
                        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(tracks[index], bytes, info)
                    if (!extractor.advance()) break
                }
            }
        } finally {
            if (started) muxer.stop()
            muxer.release(); sources.forEach { it.release() }
        }
    }

    private fun video(file: File, blue: Boolean, width: Int, height: Int, whiteRightHalf: Boolean) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 700000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = encoder.createInputSurface(); encoder.start()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false; var track = -1
        val info = MediaCodec.BufferInfo()
        fun drain(wait: Boolean) {
            val deadline = SystemClock.uptimeMillis() + 20000
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, 10000)
                when (index) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(encoder.outputFormat); muxer.start(); started = true }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!wait) return; check(SystemClock.uptimeMillis() < deadline) }
                    else -> if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buffer = requireNotNull(encoder.getOutputBuffer(index))
                            buffer.position(info.offset); buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buffer, info)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
        try {
            EglSurface(input).use { egl ->
                for (frame in 0 until 60) {
                    drain(false)
                    egl.draw(if (blue) Color.BLUE else if (frame < 30) Color.RED else Color.GREEN,
                        frame, width, height, whiteRightHalf)
                    drain(false)
                }
                encoder.signalEndOfInputStream(); drain(true)
            }
        } finally {
            if (started) muxer.stop()
            muxer.release(); encoder.stop(); encoder.release()
        }
    }

    private fun audio(file: File) {
        val rate = 44100
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); encoder.start()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val info = MediaCodec.BufferInfo()
        var sent = 0; var inputEnded = false; var outputEnded = false
        var started = false; var track = -1
        val deadline = SystemClock.uptimeMillis() + 20000
        try {
            while (!outputEnded) {
                check(SystemClock.uptimeMillis() < deadline)
                if (!inputEnded) {
                    val index = encoder.dequeueInputBuffer(10000)
                    if (index >= 0) {
                        val buffer = requireNotNull(encoder.getInputBuffer(index)).apply { clear(); order(ByteOrder.LITTLE_ENDIAN) }
                        val samples = minOf(buffer.capacity() / 2, 1024, rate * 2 - sent)
                        for (sample in 0 until samples) {
                            buffer.putShort((sin(2.0 * Math.PI * 660 * (sent + sample) / rate) * 10000).toInt().toShort())
                        }
                        val eos = samples == 0
                        encoder.queueInputBuffer(index, 0, samples * 2, sent * 1000000L / rate,
                            if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        sent += samples; inputEnded = eos
                    }
                }
                val index = encoder.dequeueOutputBuffer(info, 10000)
                when (index) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(encoder.outputFormat); muxer.start(); started = true }
                    else -> if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buffer = requireNotNull(encoder.getOutputBuffer(index))
                            buffer.position(info.offset); buffer.limit(info.offset + info.size); muxer.writeSampleData(track, buffer, info)
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(index, false)
                    }
                }
            }
        } finally {
            if (started) muxer.stop()
            muxer.release(); encoder.stop(); encoder.release()
        }
    }

    private class EglSurface(private val input: Surface) : AutoCloseable {
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: android.opengl.EGLContext
        private val surface: android.opengl.EGLSurface
        init {
            val versions = IntArray(2); check(EGL14.eglInitialize(display, versions, 0, versions, 1))
            val configurations = arrayOfNulls<EGLConfig>(1); val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142, 1, EGL14.EGL_NONE), 0,
                configurations, 0, 1, count, 0))
            val config = requireNotNull(configurations[0])
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            surface = EGL14.eglCreateWindowSurface(display, config, input, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, surface, surface, context))
        }
        fun draw(color: Int, frame: Int, width: Int, height: Int, whiteRightHalf: Boolean) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (whiteRightHalf) {
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                GLES20.glScissor(width / 2, 0, width / 2, height)
                GLES20.glClearColor(1f, 1f, 1f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            }
            check(EGLExt.eglPresentationTimeANDROID(display, surface, frame * 1000000000L / 30))
            check(EGL14.eglSwapBuffers(display, surface))
        }
        override fun close() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread(); EGL14.eglTerminate(display); input.release()
        }
    }
}
