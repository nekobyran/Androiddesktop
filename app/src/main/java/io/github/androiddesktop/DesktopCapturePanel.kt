package io.github.androiddesktop

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Screenshots and window recording, operating only on the desktop's own views. */
class DesktopCapturePanel(
    context: Context,
    private val desktopRoot: ViewGroup,
    private val windows: () -> List<WindowTarget>,
    /** 录制目标变化（开始=窗口 id，结束=null）；宿主据此解除该窗口的冻结覆盖。 */
    private val onRecordingTargetChanged: ((Int?) -> Unit)? = null,
) : LinearLayout(context) {
    data class WindowTarget(val id: Int, val title: String, val view: View)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val selector = Spinner(context)
    private val status = TextView(context)
    private val recordButton = MaterialButton(context)
    private var targets = emptyList<WindowTarget>()
    private var recording: Recording? = null
    /**
     * 需求 01：正在录制的窗口必须保持实时画面，主代理据此跳过失焦暂冻。
     * 仅记录目标窗口 id，录制结束立即清空。
     */
    companion object {
        @Volatile private var recordingWindowId: Int? = null
        fun isRecording(windowId: Int): Boolean = recordingWindowId == windowId
    }
    private var selection: SelectionOverlay? = null
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density + .5f).toInt()

    init {
        orientation = VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(20))
        addView(TextView(context).apply {
            text = context.getString(R.string.desktop_capture_title)
            textSize = 22f
            setTextColor(Material3Tokens.OnSurface)
        })
        addView(MaterialButton(context).apply {
            setText(R.string.desktop_capture_area)
            setOnClickListener { selectArea() }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(TextView(context).apply {
            setText(R.string.desktop_capture_window)
            setTextColor(Material3Tokens.OnSurfaceVariant)
        })
        addView(selector, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)))
        addView(MaterialButton(context).apply {
            setText(R.string.desktop_capture_refresh)
            setOnClickListener { refreshTargets() }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(recordButton.apply {
            setText(R.string.desktop_capture_start)
            setOnClickListener { if (recording == null) startRecording() else stopRecording() }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(status.apply { setTextColor(Material3Tokens.OnSurfaceVariant) })
        refreshTargets()
    }

    private fun refreshTargets() {
        targets = windows().filter { target ->
            var ancestor: View? = this
            while (ancestor != null && ancestor !== target.view) ancestor = ancestor.parent as? View
            ancestor == null && target.view.isShown && target.view.width > 0 && target.view.height > 0
        }
        selector.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, targets.map { it.title })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshTargets()
    }

    override fun onDetachedFromWindow() {
        val overlay = selection
        selection = null
        val parent = overlay?.parent as? ViewGroup
        if (overlay != null && parent != null) {
            main.post { if (overlay.parent === parent) parent.removeView(overlay) }
        }
        stopRecording()
        super.onDetachedFromWindow()
    }

    private fun selectArea() {
        if (selection != null || desktopRoot.width <= 0 || desktopRoot.height <= 0) return
        lateinit var overlay: SelectionOverlay
        overlay = SelectionOverlay(context) { rect -> finishSelection(overlay, rect) }
        selection = overlay
        desktopRoot.addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.elevation = dp(1000).toFloat()
        overlay.bringToFront()
        overlay.requestFocus()
    }

    private fun finishSelection(overlay: SelectionOverlay, rect: Rect?) {
        if (selection !== overlay) return
        selection = null
        val host = overlay.parent as? ViewGroup
        main.post {
            if (host != null && overlay.parent === host) host.removeView(overlay)
            if (rect != null && overlay.parent == null && isAttachedToWindow && desktopRoot.isAttachedToWindow) {
                captureArea(rect)
            }
        }
    }

    private fun captureArea(rect: Rect) {
        // The overlay has already been removed; redraw the desktop and replace SurfaceView pixels
        // with the same isolated snapshots used by window previews.
        val full = Bitmap.createBitmap(desktopRoot.width, desktopRoot.height, Bitmap.Config.ARGB_8888)
        desktopRoot.draw(Canvas(full))
        val rootAt = IntArray(2).also(desktopRoot::getLocationInWindow)
        val layers = windows().filter { it.view.isShown }.sortedWith(compareBy<WindowTarget> { it.view.z }.thenBy {
            (it.view.parent as? ViewGroup)?.indexOfChild(it.view) ?: 0
        })
        fun next(index: Int) {
            if (index >= layers.size) {
                val crop = Bitmap.createBitmap(full, rect.left, rect.top, rect.width(), rect.height())
                if (crop !== full) full.recycle()
                worker.execute {
                    val result = runCatching {
                        val file = File(context.cacheDir, "desktop-capture-${System.currentTimeMillis()}.png")
                        file.outputStream().use { check(crop.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        crop.recycle()
                        publish(file, false)
                    }
                    main.post { showResult(result, R.string.desktop_capture_saved) }
                }
                return
            }
            val view = layers[index].view
            val at = IntArray(2).also(view::getLocationInWindow)
            NiriWindowMotion.captureWindowScreenshot(view) { frame ->
                if (frame == null) {
                    full.recycle()
                    status.text = context.getString(R.string.desktop_capture_failed, context.getString(R.string.desktop_capture_frame_unavailable))
                    return@captureWindowScreenshot
                }
                run {
                    Canvas(full).drawBitmap(frame, (at[0] - rootAt[0]).toFloat(), (at[1] - rootAt[1]).toFloat(), null)
                    frame.recycle()
                }
                next(index + 1)
            }
        }
        next(0)
    }

    private fun startRecording() {
        val target = targets.getOrNull(selector.selectedItemPosition)
        if (target == null) {
            status.setText(R.string.desktop_capture_no_window)
            return
        }
        val scale = min(1f, 1280f / max(target.view.width, target.view.height))
        val width = (target.view.width * scale).toInt().coerceAtLeast(2) and -2
        val height = (target.view.height * scale).toInt().coerceAtLeast(2) and -2
        val session = Recording(target, width, height)
        recording = session
        recordingWindowId = target.id
        onRecordingTargetChanged?.invoke(target.id)
        selector.isEnabled = false
        recordButton.setText(R.string.desktop_capture_stop)
        status.text = context.getString(R.string.desktop_capture_recording, target.title)
        worker.execute {
            try {
                session.encoder = WindowEncoder(File(context.cacheDir, "desktop-recording-${System.currentTimeMillis()}.mp4"), width, height)
                main.post { captureFrame(session) }
            } catch (error: Exception) {
                main.post { failRecording(session, error) }
            }
        }
    }

    private fun captureFrame(session: Recording) {
        if (recording !== session) return
        val target = session.target.view
        if (!target.isAttachedToWindow || !target.isShown) {
            status.setText(R.string.desktop_capture_window_closed)
            stopRecording()
            return
        }
        NiriWindowMotion.captureWindowScreenshot(target) { frame ->
            if (recording !== session) {
                frame?.recycle()
                return@captureWindowScreenshot
            }
            if (frame == null) {
                main.postDelayed({ captureFrame(session) }, 100)
            } else {
                val timestamp = SystemClock.elapsedRealtimeNanos() / 1000
                worker.execute {
                    try {
                        session.encoder!!.frame(frame, timestamp)
                        frame.recycle()
                        main.postDelayed({ captureFrame(session) }, 100)
                    } catch (error: Exception) {
                        frame.recycle()
                        main.post { failRecording(session, error) }
                    }
                }
            }
        }
    }

    private fun failRecording(session: Recording, error: Exception) {
        if (recording !== session) return
        status.text = context.getString(R.string.desktop_capture_failed, error.localizedMessage ?: "")
        stopRecording(save = false)
    }

    private fun stopRecording(save: Boolean = true) {
        val session = recording ?: return
        recording = null
        if (recordingWindowId == session.target.id) recordingWindowId = null
        onRecordingTargetChanged?.invoke(null)
        selector.isEnabled = true
        recordButton.setText(R.string.desktop_capture_start)
        worker.execute {
            val result = runCatching {
                val encoder = session.encoder ?: error("Encoder unavailable")
                encoder.finish()
                if (save) publish(encoder.file, true) else { encoder.file.delete(); Unit }
            }
            if (save) main.post { showResult(result, R.string.desktop_capture_saved) }
        }
    }

    private fun showResult(result: Result<Unit>, message: Int) {
        val text = result.fold({ context.getString(message) }, { context.getString(R.string.desktop_capture_failed, it.localizedMessage ?: "") })
        status.text = text
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    private fun publish(file: File, video: Boolean) {
        val name = file.name
        if (Build.VERSION.SDK_INT >= 29) {
            val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/Androiddesktop" else "Pictures/Androiddesktop")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values) ?: error("MediaStore insert failed")
            try {
                resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("MediaStore output unavailable")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            } finally { file.delete() }
        } else {
            val directory = context.getExternalFilesDir(if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) ?: error("Storage unavailable")
            val destination = File(directory, name)
            file.copyTo(destination, overwrite = true)
            file.delete()
            MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath), null, null)
        }
    }

    private class Recording(val target: WindowTarget, val width: Int, val height: Int) {
        @Volatile var encoder: WindowEncoder? = null
    }

    private class SelectionOverlay(context: Context, private val done: (Rect?) -> Unit) : View(context) {
        private val shade = Paint().apply { color = 0x66000000 }
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Material3Tokens.Primary; style = Paint.Style.STROKE; strokeWidth = 3 * resources.displayMetrics.density }
        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private var finished = false
        init { isFocusable = true; contentDescription = context.getString(R.string.desktop_capture_drag_hint) }
        private fun finish(rect: Rect?) {
            if (finished) return
            finished = true
            done(rect)
        }
        override fun onDetachedFromWindow() {
            finished = true
            super.onDetachedFromWindow()
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = min(startX, endX); val right = max(startX, endX)
            val top = min(startY, endY); val bottom = max(startY, endY)
            canvas.drawRect(0f, 0f, width.toFloat(), top, shade)
            canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), shade)
            canvas.drawRect(0f, top, left, bottom, shade)
            canvas.drawRect(right, top, width.toFloat(), bottom, shade)
            canvas.drawRect(left, top, right, bottom, outline)
        }
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) { finish(null); return true }
            return super.onKeyDown(keyCode, event)
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x.coerceIn(0f, width.toFloat()); val y = event.y.coerceIn(0f, height.toFloat())
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = x; startY = y; endX = x; endY = y; invalidate(); return true }
                MotionEvent.ACTION_MOVE -> { endX = x; endY = y; invalidate(); return true }
                MotionEvent.ACTION_UP -> {
                    endX = x; endY = y
                    val r = Rect(min(startX,endX).toInt(), min(startY,endY).toInt(), max(startX,endX).toInt(), max(startY,endY).toInt())
                    finish(if (r.width() > 1 && r.height() > 1) r else null)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { finish(null); return true }
            }
            return true
        }
    }
}

/** AVC buffer-input encoder and MP4 muxing, following the Android Grafika encoder flow:
 * https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/VideoEncoderCore.java
 */
private class WindowEncoder(val file: File, private val width: Int, private val height: Int) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var started = false
    private var firstTimeUs = -1L
    private var lastTimeUs = -1L
    private var frames = 0

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 4).coerceIn(1_000_000, 8_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun frame(bitmap: Bitmap, timeUs: Long) {
        drain(false)
        val index = codec.dequeueInputBuffer(0)
        if (index < 0) return
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        try {
            val pixels = IntArray(width * height)
            scaled.getPixels(pixels, 0, width, 0, 0, width, height)
            val image = codec.getInputImage(index) ?: error("Encoder does not support flexible YUV input")
            val planes = image.planes
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val color = pixels[y * width + x]
                    val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
                    val yy = ((66*r + 129*g + 25*b + 128) shr 8) + 16
                    planes[0].buffer.put(y * planes[0].rowStride + x * planes[0].pixelStride, yy.coerceIn(0,255).toByte())
                    if (y % 2 == 0 && x % 2 == 0) {
                        val u = ((-38*r - 74*g + 112*b + 128) shr 8) + 128
                        val v = ((112*r - 94*g - 18*b + 128) shr 8) + 128
                        planes[1].buffer.put((y/2)*planes[1].rowStride + (x/2)*planes[1].pixelStride, u.coerceIn(0,255).toByte())
                        planes[2].buffer.put((y/2)*planes[2].rowStride + (x/2)*planes[2].pixelStride, v.coerceIn(0,255).toByte())
                    }
                }
            }
            if (firstTimeUs < 0) firstTimeUs = timeUs
            val presentation = max(timeUs - firstTimeUs, lastTimeUs + 1)
            lastTimeUs = presentation
            codec.queueInputBuffer(index, 0, width * height * 3 / 2, presentation, 0)
            frames++
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
        drain(false)
    }

    fun finish() {
        try {
            check(frames > 0) { "No video frames captured" }
            var index = codec.dequeueInputBuffer(10_000)
            while (index < 0) { drain(false); index = codec.dequeueInputBuffer(10_000) }
            codec.queueInputBuffer(index, 0, 0, lastTimeUs + 100_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } finally {
            codec.stop()
            codec.release()
            if (started) muxer.stop()
            muxer.release()
        }
    }

    private fun drain(end: Boolean) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!started)
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    started = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index) ?: error("Encoder output unavailable")
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0) {
                        check(started)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    val finished = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                    if (finished) return
                }
            }
        }
    }
}
