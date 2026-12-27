package io.github.androiddesktop.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.View
import android.widget.ImageView

/** One decoder and one pending request per player; all public methods run on the main thread. */
internal class VideoScrubFramePreview(
    private val context: Context,
    private val source: Uri,
    private val overlay: ImageView,
    private val onUnavailable: () -> Unit,
) {
    private val thread = HandlerThread("video-scrub-preview").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var retriever: MediaMetadataRetriever? = null // Worker thread only.
    private var generation = 0L // Main thread only; changes when a scrub is cancelled.
    private var latestRequest = 0L

    fun request(positionMs: Long, width: Int, height: Int) {
        val requestGeneration = generation
        val requestId = ++latestRequest
        worker.removeCallbacksAndMessages(null)
        worker.post {
            val frame = try {
                readFrame(positionMs * 1000L, width, height)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (requestGeneration != generation || requestId != latestRequest) {
                    frame?.recycle()
                } else if (frame == null) {
                    onUnavailable()
                } else {
                    overlay.setImageBitmap(frame)
                    overlay.visibility = View.VISIBLE
                }
            }
        }
    }

    fun cancel() {
        hold()
        overlay.setImageDrawable(null)
        overlay.visibility = View.GONE
    }

    fun hold() {
        generation++
        worker.removeCallbacksAndMessages(null)
    }

    fun release() {
        cancel()
        worker.post {
            runCatching { retriever?.release() }
            retriever = null
            thread.quitSafely()
        }
    }

    private fun readFrame(timeUs: Long, width: Int, height: Int): Bitmap? {
        val decoder = retriever ?: MediaMetadataRetriever().also { created ->
            try {
                created.setDataSource(context, source)
            } catch (failure: Exception) {
                created.release()
                throw failure
            }
            retriever = created
        }
        return decoder.previewFrame(timeUs, width, height)
    }
}

internal fun MediaMetadataRetriever.previewFrame(timeUs: Long, width: Int, height: Int): Bitmap? {
    if (Build.VERSION.SDK_INT >= 27) {
        return getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
    }
    val frame = getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
    val scale = minOf(1f, width.toFloat() / frame.width, height.toFloat() / frame.height)
    if (scale == 1f) return frame
    val scaled = Bitmap.createScaledBitmap(
        frame, (frame.width * scale).toInt().coerceAtLeast(1),
        (frame.height * scale).toInt().coerceAtLeast(1), true,
    )
    if (scaled !== frame) frame.recycle()
    return scaled
}
