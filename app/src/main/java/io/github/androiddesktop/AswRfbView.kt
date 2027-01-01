package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/** RFB framebuffer is graphical remote content and requires a custom drawing surface. */
class AswRfbView(context: Context, private val session: AswSession) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val lock = Any()
    private val socketLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sendQueue = LinkedBlockingQueue<ByteArray>()
    private val senderStop = ByteArray(0)
    private var foreground = true
    private var requestPending = false
    private var requestScheduled: Runnable? = null
    private var focused = true
    /** 需求 01：失焦冻结独立于最小化；两者任一成立都不再发送 FramebufferUpdateRequest。 */
    private var frozen = false
    private var frameLimitFps = 15
    private var unfocusedLimitDelayMs = 30_000L
    private var sharedFrameBudgetFps = -1
    private val frameBudget = FrameCpuBudget()
    private var unfocusedSinceMs = 0L
    private var bitmap: Bitmap? = null
    @Volatile private var senderRunning = false
    @Volatile private var sessionClosed = false
    private var socket: Socket? = null
    @Volatile private var screenWidth = 1024
    @Volatile private var screenHeight = 768
    @Volatile private var screenKnown = false
    @Volatile private var screenId = 0
    @Volatile private var screenFlags = 0
    @Volatile private var supportsDesktopResize = false
    @Volatile private var pendingDesktopSize: DesktopSize? = null
    @Volatile private var failedDesktopSize: DesktopSize? = null
    @Volatile private var resizeInFlight = false
    private var resizeRunnable: Runnable? = null
    private var lastRequestLogAt = 0L
    private var message = "正在连接 Windows 窗口…"
    private var downAt = 0L

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Windows 应用窗口；长按打开键盘"
        session.onExit { closeSession() }
        Thread({ connect() }, "asw-rfb").apply { isDaemon = true; start() }
    }

    private fun connect() {
        try {
            val connection = awaitConnection() ?: return
            val input = DataInputStream(connection.getInputStream())
            val out = DataOutputStream(connection.getOutputStream())
            val version = ByteArray(12).also(input::readFully)
            check(String(version, Charsets.US_ASCII).startsWith("RFB 003.")) { "不支持的显示协议" }
            out.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            val count = input.readUnsignedByte()
            check(count > 0) { "显示服务拒绝连接" }
            val types = ByteArray(count).also(input::readFully)
            check(types.any { it.toInt() == 2 }) { "显示服务未启用认证" }
            out.writeByte(2)
            val challenge = ByteArray(16).also(input::readFully)
            val key = session.password.map { value -> Integer.reverse(value.toInt() and 255).ushr(24).toByte() }.toByteArray()
            val cipher = Cipher.getInstance("DES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            out.write(cipher.doFinal(challenge))
            out.flush()
            check(input.readInt() == 0) { "显示服务认证失败" }
            out.writeByte(1)
            out.flush()
            screenWidth = input.readUnsignedShort()
            screenHeight = input.readUnsignedShort()
            ByteArray(16).also(input::readFully)
            val nameLength = input.readInt()
            require(nameLength in 0..65536) { "显示名称无效" }
            ByteArray(nameLength).also(input::readFully)
            synchronized(lock) { bitmap = Bitmap.createBitmap(screenWidth, screenHeight, Bitmap.Config.ARGB_8888) }
            // RFB handshake tail: true-colour 32-bit little-endian pixels, then raw plus TigerVNC ExtendedDesktopSize.
            out.writeByte(0); out.write(byteArrayOf(0, 0, 0))
            out.write(byteArrayOf(32, 24, 0, 1))
            out.writeShort(255); out.writeShort(255); out.writeShort(255)
            out.write(byteArrayOf(16, 8, 0, 0, 0, 0))
            out.writeByte(2); out.writeByte(0); out.writeShort(2)
            out.writeInt(0); out.writeInt(EXTENDED_DESKTOP_SIZE)
            out.flush()
            startSender(out)
            mainHandler.post { requestFrame(false) }
            while (!connection.isClosed) {
                when (input.readUnsignedByte()) {
                    0 -> {
                        frameBudget.beginWork()
                        input.readUnsignedByte()
                        repeat(input.readUnsignedShort()) {
                            val x = input.readUnsignedShort(); val y = input.readUnsignedShort()
                            val w = input.readUnsignedShort(); val h = input.readUnsignedShort()
                            when (val encoding = input.readInt()) {
                                0 -> readRawRectangle(input, x, y, w, h)
                                EXTENDED_DESKTOP_SIZE -> readExtendedDesktopSize(input, x, y, w, h)
                                else -> error("不支持的画面编码 $encoding")
                            }
                        }
                        frameBudget.finishWork()
                        postInvalidate()
                        mainHandler.post {
                            requestPending = false
                            scheduleNextRequest()
                        }
                    }
                    2 -> Unit
                    3 -> { input.skipBytes(3); val length = input.readInt(); var left = length; while (left > 0) { val n = input.skipBytes(left); if (n <= 0) break; left -= n } }
                    else -> error("未知的显示服务消息")
                }
            }
        } catch (e: Exception) {
            message = e.message ?: "Windows 窗口连接已关闭"
            postInvalidate()
        } finally {
            closeSession()
        }
    }

    /** Retries only the initial TCP connect; session exit or detach bounds the wait. */
    private fun awaitConnection(): Socket? {
        while (true) {
            if (sessionClosed) return null
            val candidate = Socket()
            try {
                candidate.connect(InetSocketAddress("127.0.0.1", session.port), CONNECT_TIMEOUT_MS)
                synchronized(socketLock) {
                    if (sessionClosed) {
                        runCatching { candidate.close() }
                        return null
                    }
                    socket = candidate
                }
                return candidate
            } catch (e: IOException) {
                runCatching { candidate.close() }
                if (sessionClosed) return null
                Thread.sleep(CONNECT_RETRY_DELAY_MS)
            } catch (e: Exception) {
                runCatching { candidate.close() }
                throw e
            }
        }
    }

    private fun readRawRectangle(input: DataInputStream, x: Int, y: Int, w: Int, h: Int) {
        val bytes = ByteArray(w * 4)
        val pixels = IntArray(w)
        repeat(h) { row ->
            input.readFully(bytes)
            for (i in 0 until w) {
                val b = bytes[i * 4].toInt() and 255
                val g = bytes[i * 4 + 1].toInt() and 255
                val r = bytes[i * 4 + 2].toInt() and 255
                pixels[i] = Color.rgb(r, g, b)
            }
            synchronized(lock) { bitmap?.setPixels(pixels, 0, w, x, y + row, w, 1) }
        }
    }

    /**
     * ExtendedDesktopSize rectangle: x is the change reason, y is the client
     * request status, and width/height are the new framebuffer extents.
     */
    private fun readExtendedDesktopSize(input: DataInputStream, reason: Int, status: Int, width: Int, height: Int) {
        val screenCount = input.readUnsignedByte()
        input.skipBytes(3)
        var firstId = 0
        var firstFlags = 0
        repeat(screenCount) { index ->
            val id = input.readInt()
            input.readUnsignedShort()
            input.readUnsignedShort()
            input.readUnsignedShort()
            input.readUnsignedShort()
            val flags = input.readInt()
            if (index == 0) {
                firstId = id
                firstFlags = flags
            }
        }
        if (!supportsDesktopResize) {
            supportsDesktopResize = true
            mainHandler.post { scheduleDesktopResize() }
        }
        // Fields are undefined when a client request failed; keep the last known layout.
        if (screenCount > 0 && (reason != 1 || status == 0)) {
            screenId = firstId
            screenFlags = firstFlags
            screenKnown = true
        }
        if (reason == 1) {
            when (status) {
                0 -> {
                    applyFramebufferSize(width, height)
                    pendingDesktopSize = null
                    failedDesktopSize = null
                    resizeInFlight = false
                    mainHandler.post { scheduleDesktopResize() }
                }
                4 -> Unit
                else -> {
                    failedDesktopSize = pendingDesktopSize ?: DesktopSize(width, height)
                    pendingDesktopSize = null
                    resizeInFlight = false
                    mainHandler.post { scheduleDesktopResize() }
                }
            }
        } else {
            applyFramebufferSize(width, height)
            mainHandler.post { scheduleDesktopResize() }
        }
    }

    /** Keeps the previous frame visible while the acknowledged framebuffer size takes effect. */
    private fun applyFramebufferSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val resized = synchronized(lock) {
            if (width == screenWidth && height == screenHeight && bitmap != null) {
                false
            } else {
                val previous = bitmap
                val next = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                if (previous != null) {
                    Canvas(next).drawBitmap(
                        previous, null, RectF(0f, 0f, width.toFloat(), height.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG),
                    )
                }
                screenWidth = width
                screenHeight = height
                bitmap = next
                true
            }
        }
        if (resized) postInvalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        scheduleDesktopResize()
    }

    private fun scheduleDesktopResize() {
        if (!supportsDesktopResize || resizeInFlight || sessionClosed || resizeRunnable != null) return
        val task = Runnable {
            resizeRunnable = null
            requestDesktopResize()
        }
        resizeRunnable = task
        postOnAnimation(task)
    }

    private fun requestDesktopResize() {
        if (!supportsDesktopResize || resizeInFlight || sessionClosed || !screenKnown) return
        if (width <= 0 || height <= 0) return
        val requestedWidth = alignEven(width.coerceIn(MIN_FRAMEBUFFER_WIDTH, MAX_FRAMEBUFFER_WIDTH))
        val requestedHeight = alignEven(height.coerceIn(MIN_FRAMEBUFFER_HEIGHT, MAX_FRAMEBUFFER_HEIGHT))
        val requested = DesktopSize(requestedWidth, requestedHeight)
        if (requested == failedDesktopSize || !requiresDesktopResize(requested)) return
        pendingDesktopSize = requested
        resizeInFlight = true
        if (!enqueue(setDesktopSizeMessage(requested))) {
            pendingDesktopSize = null
            resizeInFlight = false
        }
    }

    private fun requiresDesktopResize(requested: DesktopSize): Boolean {
        val widthDelta = abs(requested.width - screenWidth).toFloat() / screenWidth.coerceAtLeast(1)
        val heightDelta = abs(requested.height - screenHeight).toFloat() / screenHeight.coerceAtLeast(1)
        return maxOf(widthDelta, heightDelta) >= DESKTOP_RESIZE_RATIO_THRESHOLD
    }

    private fun setDesktopSizeMessage(requested: DesktopSize): ByteArray = ByteBuffer.allocate(24)
        .order(ByteOrder.BIG_ENDIAN)
        .put(251.toByte())
        .put(0.toByte())
        .putShort(requested.width.toShort())
        .putShort(requested.height.toShort())
        .put(1.toByte())
        .put(0.toByte())
        .putInt(screenId)
        .putShort(0.toShort())
        .putShort(0.toShort())
        .putShort(requested.width.toShort())
        .putShort(requested.height.toShort())
        .putInt(screenFlags)
        .array()

    private fun startSender(out: DataOutputStream) {
        senderRunning = true
        Thread({
            try {
                while (true) {
                    val bytes = sendQueue.take()
                    if (bytes === senderStop) break
                    out.write(bytes)
                    out.flush()
                }
            } catch (e: Exception) {
                if (socket?.isClosed != true) {
                    message = e.message ?: "Windows 窗口连接已关闭"
                    postInvalidate()
                }
            } finally {
                senderRunning = false
                mainHandler.post {
                    cancelScheduledRequest()
                    requestPending = false
                }
                runCatching { socket?.close() }
            }
        }, "asw-rfb-send").apply { isDaemon = true; start() }
    }

    private fun closeSession() {
        synchronized(socketLock) {
            if (sessionClosed) return
            sessionClosed = true
        }
        senderRunning = false
        sendQueue.offer(senderStop)
        runCatching { socket?.close() }
        mainHandler.post {
            cancelScheduledRequest()
            resizeRunnable?.let(mainHandler::removeCallbacks)
            resizeRunnable = null
            resizeInFlight = false
            pendingDesktopSize = null
            requestPending = false
        }
    }

    override fun onDetachedFromWindow() {
        closeSession()
        super.onDetachedFromWindow()
    }

    private fun enqueue(bytes: ByteArray): Boolean {
        if (!senderRunning) return false
        sendQueue.offer(bytes)
        return true
    }

    private fun requestFrame(incremental: Boolean) {
        if (!foreground || frozen || sharedFrameBudgetFps == 0 || requestPending || !senderRunning || sessionClosed) return
        requestPending = true
        if (!enqueue(frameRequestMessage(incremental))) {
            requestPending = false
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastRequestLogAt >= 1_000L) {
            lastRequestLogAt = now
            Log.d(
                "AndroiddesktopAswRfb",
                "frameRequest incremental=$incremental focused=$focused frozen=$frozen " +
                    "delayMs=$unfocusedLimitDelayMs fps=$frameLimitFps",
            )
        }
    }

    private fun scheduleNextRequest() {
        cancelScheduledRequest()
        if (!foreground || frozen || sharedFrameBudgetFps == 0 || sessionClosed || !senderRunning || requestPending) return
        val limited = !focused &&
            SystemClock.uptimeMillis() - unfocusedSinceMs >= unfocusedLimitDelayMs
        val limit = when {
            limited && sharedFrameBudgetFps > 0 -> minOf(frameLimitFps, sharedFrameBudgetFps)
            limited -> frameLimitFps
            sharedFrameBudgetFps > 0 -> sharedFrameBudgetFps
            else -> -1
        }
        val fpsDelay = if (limit > 0) (1000L + limit - 1L) / limit else 0L
        val delay = maxOf(fpsDelay, (frameBudget.remainingNanos() + 999_999L) / 1_000_000L)
        if (delay == 0L) {
            requestFrame(true)
            return
        }
        val task = Runnable {
            requestScheduled = null
            requestFrame(true)
        }
        requestScheduled = task
        mainHandler.postDelayed(task, delay)
    }

    private fun cancelScheduledRequest() {
        requestScheduled?.let(mainHandler::removeCallbacks)
        requestScheduled = null
    }

    private fun frameRequestMessage(incremental: Boolean) = byteArrayOf(
        3, if (incremental) 1 else 0, 0, 0, 0, 0,
        (screenWidth ushr 8).toByte(), screenWidth.toByte(),
        (screenHeight ushr 8).toByte(), screenHeight.toByte()
    )

    /** Applies the same window focus / frame-limit policy used by managed Android windows. */
    fun setWindowResourcePolicy(
        focused: Boolean, fps: Int, delayMs: Long, sharedFrameBudgetFps: Int = -1, workerCpuPercent: Int = 100,
    ) {
        val nextFps = fps.coerceIn(5, 60)
        val nextDelay = delayMs.coerceAtLeast(0L)
        val nextBudget = sharedFrameBudgetFps.coerceIn(-1, 60)
        if (this.focused == focused && frameLimitFps == nextFps && unfocusedLimitDelayMs == nextDelay &&
            this.sharedFrameBudgetFps == nextBudget && frameBudget.percent() == workerCpuPercent) return
        if (this.focused != focused) {
            unfocusedSinceMs = if (focused) 0L else SystemClock.uptimeMillis()
        }
        this.focused = focused
        frameLimitFps = nextFps
        unfocusedLimitDelayMs = nextDelay
        this.sharedFrameBudgetFps = nextBudget
        frameBudget.setPercent(workerCpuPercent)
        Log.i(
            "AndroiddesktopAswRfb",
            "policy focused=$focused fps=$nextFps workerCpuPercent=$workerCpuPercent delayMs=$nextDelay frozen=$frozen foreground=$foreground",
        )
        scheduleNextRequest()
    }

    /**
     * 需求 01：失焦冻结后不再发送增量请求，RFB 服务端因此停止截图、编码和推流；解冻时发一次
     * 全量请求，确保覆盖冻结期间的全部变化，而不是只等增量。
     */
    fun setFrozen(frozen: Boolean) {
        if (this.frozen == frozen) return
        this.frozen = frozen
        if (frozen) {
            cancelScheduledRequest()
        } else if (foreground) {
            if (!requestPending) requestFrame(incremental = false) else scheduleNextRequest()
        }
        Log.i(
            "AndroiddesktopAswRfb",
            "frozen=$frozen foreground=$foreground focused=$focused pending=$requestPending " +
                "delayMs=$unfocusedLimitDelayMs fps=$frameLimitFps",
        )
    }

    /** Pauses framebuffer requests while hidden, retaining the connection and last frame. */
    fun setForeground(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        if (!foreground) {
            cancelScheduledRequest()
            Log.i("AndroiddesktopAswRfb", "foreground=false frozen=$frozen pending=$requestPending")
        } else if (!frozen) {
            scheduleNextRequest()
            scheduleDesktopResize()
            Log.i("AndroiddesktopAswRfb", "foreground=true frozen=$frozen focused=$focused")
        } else {
            Log.i("AndroiddesktopAswRfb", "foreground=true retained frozen")
        }
    }

    internal var showWindowBackdrop = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showWindowBackdrop) canvas.drawColor(Color.BLACK)
        synchronized(lock) {
            val frame = bitmap
            if (frame == null) {
                paint.color = if (showWindowBackdrop) Material3Tokens.OnSurface else Color.WHITE
                paint.textSize = 16f * resources.displayMetrics.scaledDensity
                canvas.drawText(message, 20f, 40f, paint)
            } else {
                paint.color = Color.WHITE
                canvas.drawBitmap(frame, null, destination(), paint)
            }
        }
    }

    private fun destination(): RectF {
        val scale = minOf(width.toFloat() / screenWidth, height.toFloat() / screenHeight)
        val w = screenWidth * scale; val h = screenHeight * scale
        return RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    internal fun titleEffectContentTop(): Float = synchronized(lock) {
        if (bitmap == null) 0f else destination().top.coerceAtLeast(0f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val rect = destination()
        val x = ((event.x - rect.left) * screenWidth / rect.width()).toInt().coerceIn(0, screenWidth - 1)
        val y = ((event.y - rect.top) * screenHeight / rect.height()).toInt().coerceIn(0, screenHeight - 1)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downAt = System.currentTimeMillis(); requestFocus(); pointer(1, x, y) }
            MotionEvent.ACTION_MOVE -> pointer(1, x, y)
            MotionEvent.ACTION_UP -> {
                pointer(0, x, y)
                if (System.currentTimeMillis() - downAt > 800) {
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> pointer(0, x, y)
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
    private fun pointer(button: Int, x: Int, y: Int) {
        enqueue(byteArrayOf(
            5.toByte(), button.toByte(),
            (x ushr 8).toByte(), x.toByte(),
            (y ushr 8).toByte(), y.toByte()
        ))
    }
    private fun key(keysym: Int, down: Boolean) {
        enqueue(byteArrayOf(
            4.toByte(), (if (down) 1 else 0).toByte(), 0, 0,
            (keysym ushr 24).toByte(), (keysym ushr 16).toByte(),
            (keysym ushr 8).toByte(), keysym.toByte()
        ))
    }
    private fun symbol(event: KeyEvent): Int = when (event.keyCode) {
        KeyEvent.KEYCODE_ENTER -> 0xff0d; KeyEvent.KEYCODE_DEL -> 0xff08; KeyEvent.KEYCODE_FORWARD_DEL -> 0xffff
        KeyEvent.KEYCODE_TAB -> 0xff09; KeyEvent.KEYCODE_ESCAPE -> 0xff1b
        KeyEvent.KEYCODE_DPAD_LEFT -> 0xff51; KeyEvent.KEYCODE_DPAD_UP -> 0xff52
        KeyEvent.KEYCODE_DPAD_RIGHT -> 0xff53; KeyEvent.KEYCODE_DPAD_DOWN -> 0xff54
        KeyEvent.KEYCODE_MOVE_HOME -> 0xff50; KeyEvent.KEYCODE_MOVE_END -> 0xff57
        KeyEvent.KEYCODE_PAGE_UP -> 0xff55; KeyEvent.KEYCODE_PAGE_DOWN -> 0xff56
        KeyEvent.KEYCODE_SHIFT_LEFT -> 0xffe1; KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xffe2
        KeyEvent.KEYCODE_CTRL_LEFT -> 0xffe3; KeyEvent.KEYCODE_CTRL_RIGHT -> 0xffe4
        KeyEvent.KEYCODE_ALT_LEFT -> 0xffe9; KeyEvent.KEYCODE_ALT_RIGHT -> 0xffea
        else -> event.unicodeChar.let { if (it > 255) 0x01000000 or it else it }
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean { val s = symbol(event); if (s == 0) return super.onKeyDown(keyCode, event); key(s, true); return true }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean { val s = symbol(event); if (s == 0) return super.onKeyUp(keyCode, event); key(s, false); return true }
    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                text?.toString()?.codePoints()?.forEach { code -> val s = if (code > 255) 0x01000000 or code else code; key(s, true); key(s, false) }
                return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength) { key(0xff08, true); key(0xff08, false) }
                repeat(afterLength) { key(0xffff, true); key(0xffff, false) }
                return true
            }
        }
    }

    private data class DesktopSize(val width: Int, val height: Int)

    private fun alignEven(value: Int): Int = if (value and 1 == 0) value else value - 1

    private companion object {
        const val EXTENDED_DESKTOP_SIZE = -308
        const val DESKTOP_RESIZE_RATIO_THRESHOLD = 0.06f
        /** Keep the initial 1024x768 desktop so small windows don't clip MSI setup dialogs. */
        const val MIN_FRAMEBUFFER_WIDTH = 1024
        const val MIN_FRAMEBUFFER_HEIGHT = 768
        const val MAX_FRAMEBUFFER_WIDTH = 4096
        const val MAX_FRAMEBUFFER_HEIGHT = 4096
        const val CONNECT_TIMEOUT_MS = 500
        const val CONNECT_RETRY_DELAY_MS = 200L
    }
}
