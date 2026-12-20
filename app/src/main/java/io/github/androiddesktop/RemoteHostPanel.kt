package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import kotlin.math.min

/** Lists the windows published by connected desktop clients. */
class RemoteHostPanel(context: Context, private val open: (RemoteHostWindows.Window) -> Unit) : LinearLayout(context) {
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val observer: () -> Unit = { refresh() }
    init {
        orientation = VERTICAL
        val inset = (16 * resources.displayMetrics.density + 0.5f).toInt()
        setPadding(inset, inset, inset, inset)
        setBackgroundColor(Material3Tokens.Surface)
        addView(TextView(context).apply {
            text = "电脑窗口"
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            setTextColor(Material3Tokens.OnSurface)
            setPadding(0, 0, 0, inset)
        })
        addView(ScrollView(context).apply { addView(list) }, LayoutParams(-1, 0, 1f))
        refresh()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); RemoteHostWindows.observeOffers(observer); refresh() }
    override fun onDetachedFromWindow() { RemoteHostWindows.removeOfferObserver(observer); super.onDetachedFromWindow() }
    private fun refresh() {
        list.removeAllViews()
        val windows = RemoteHostWindows.list()
        if (windows.isEmpty()) list.addView(TextView(context).apply { text = "连接电脑并共享窗口后会显示在这里"; setTextColor(Material3Tokens.OnSurfaceVariant) })
        windows.forEach { window ->
            list.addView(BuiltinMaterialActions.tonal(context).apply {
                text = window.title
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                setOnClickListener { open(window) }
            }, LayoutParams(-1, -2))
        }
    }
}

/** Displays a fixed remote window at native pixel size, shrinking only to fit. */
class RemoteHostWindowView(context: Context, val remoteId: String) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val observer: () -> Unit = { invalidate() }
    private var sourceSession: Any? = null
    private var lastRate = -1
    private var lastCpuPercent = -1
    private val offerObserver: () -> Unit = {
        val nextSession = RemoteHostWindows.sessionIdentity(remoteId)
        if (nextSession !== sourceSession) {
            sourceSession = nextSession
            lastRate = -1
            if (nextSession != null) updateRate()
        }
    }
    private var current: RemoteHostWindows.Window? = null
    private var foreground = true
    private var focused = true
    /** 需求 01：冻结时向 Windows 端发送 rate|0，停止截图与 JPEG 编码；与最小化状态互不覆盖。 */
    private var frozen = false
    private var unfocusedFps = 15
    private var unfocusedDelayMs = 30_000L
    private var sharedFrameBudgetFps = -1
    private var workerCpuPercent = 100
    private var unfocusedSince = 0L
    private var pendingWidth = 0
    private var pendingHeight = 0
    private var lastResizeAt = 0L
    private val resizeTask = Runnable { flushRemoteResize() }
    private val rateTask = Runnable { updateRate() }
    private val showKeyboard = Runnable { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) }
    init { isFocusable = true; isFocusableInTouchMode = true; contentDescription = "远程电脑窗口" }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (foreground && !frozen) RemoteHostWindows.observe(remoteId, observer)
        RemoteHostWindows.observeOffers(offerObserver)
        sourceSession = RemoteHostWindows.sessionIdentity(remoteId)
        lastRate = -1
        if (!focused) unfocusedSince = SystemClock.uptimeMillis()
        updateRate()
        invalidate()
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(showKeyboard)
        removeCallbacks(resizeTask)
        removeCallbacks(rateTask)
        RemoteHostWindows.removeObserver(remoteId, observer)
        RemoteHostWindows.removeOfferObserver(offerObserver)
        sendRate(0)
        sourceSession = null
        super.onDetachedFromWindow()
    }
    fun setForeground(visible: Boolean) {
        if (foreground == visible) return
        foreground = visible
        if (isAttachedToWindow && visible && !frozen) {
            RemoteHostWindows.observe(remoteId, observer)
            if (!focused) unfocusedSince = SystemClock.uptimeMillis()
            invalidate()
        } else RemoteHostWindows.removeObserver(remoteId, observer)
        updateRate()
        Log.i("AndroiddesktopRemoteHost", "foreground=$visible frozen=$frozen rate=$lastRate")
    }
    fun setWindowResourcePolicy(
        isFocused: Boolean, fps: Int, delayMs: Long, sharedFrameBudgetFps: Int = -1, workerCpuPercent: Int = 100,
    ) {
        val nextFps = fps.coerceIn(1, 60)
        val nextDelay = delayMs.coerceAtLeast(0L)
        val nextBudget = sharedFrameBudgetFps.coerceIn(-1, 60)
        if (focused == isFocused && unfocusedFps == nextFps && unfocusedDelayMs == nextDelay &&
            this.sharedFrameBudgetFps == nextBudget && this.workerCpuPercent == workerCpuPercent) return
        if (focused != isFocused) {
            focused = isFocused
            unfocusedSince = if (focused) 0L else SystemClock.uptimeMillis()
        }
        unfocusedFps = nextFps
        unfocusedDelayMs = nextDelay
        this.sharedFrameBudgetFps = nextBudget
        this.workerCpuPercent = workerCpuPercent
        updateRate()
    }

    /**
     * 需求 01：远端窗口冻结。rate|0 会让 Windows 端跳过 capture_image 与 JPEG 编码，
     * 只保留控制连接；解冻后恢复观察者并按焦点重新发布 rate。
     */
    fun setFrozen(frozen: Boolean) {
        if (this.frozen == frozen) return
        this.frozen = frozen
        if (frozen) {
            removeCallbacks(rateTask)
            RemoteHostWindows.removeObserver(remoteId, observer)
            sendRate(0)
        } else if (isAttachedToWindow && foreground) {
            RemoteHostWindows.observe(remoteId, observer)
            invalidate()
            updateRate()
        }
        Log.i("AndroiddesktopRemoteHost", "frozen=$frozen foreground=$foreground focused=$focused rate=$lastRate")
    }

    private fun updateRate() {
        removeCallbacks(rateTask)
        if (!isAttachedToWindow || !foreground || frozen || sharedFrameBudgetFps == 0) { sendRate(0); return }
        if (focused) { sendRate(30); return }
        val remaining = unfocusedDelayMs - (SystemClock.uptimeMillis() - unfocusedSince)
        val configuredRate = if (remaining > 0) 30 else unfocusedFps
        sendRate(if (sharedFrameBudgetFps > 0) min(configuredRate, sharedFrameBudgetFps) else configuredRate)
        if (remaining > 0) postDelayed(rateTask, remaining)
    }
    private fun sendRate(rate: Int) {
        val cpuPercent = if (rate == 0) 0 else workerCpuPercent
        if (rate == lastRate && cpuPercent == lastCpuPercent) return
        if (RemoteHostWindows.setRate(remoteId, rate, cpuPercent)) {
            lastRate = rate
            lastCpuPercent = cpuPercent
            Log.i(
                "AndroiddesktopRemoteHost",
                "rate=$rate workerCpuPercent=$cpuPercent focused=$focused frozen=$frozen foreground=$foreground delayMs=$unfocusedDelayMs",
            )
        } else {
            Log.w("AndroiddesktopRemoteHost", "Unable to apply remote frame rate=$rate: session unavailable")
        }
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        current = RemoteHostWindows.get(remoteId)
        val frame = current?.bitmap ?: return
        canvas.drawBitmap(frame, null, destination(frame.width, frame.height), paint)
    }
    private fun destination(w: Int, h: Int): RectF {
        val scale = min(1f, min(width.toFloat() / w, height.toFloat() / h))
        val dw = w * scale; val dh = h * scale
        return RectF((width-dw)/2, (height-dh)/2, (width+dw)/2, (height+dh)/2)
    }

    internal fun titleEffectContentTop(): Float {
        val frame = current?.bitmap ?: return 0f
        return destination(frame.width, frame.height).top.coerceAtLeast(0f)
    }
    private fun coordinates(event: MotionEvent): Pair<Int, Int>? {
        val window = current ?: return null
        val area = destination(window.width, window.height)
        if (area.width() <= 0 || area.height() <= 0) return null
        val x = ((event.x - area.left) * window.width / area.width()).toInt().coerceIn(0, window.width-1)
        val y = ((event.y - area.top) * window.height / area.height()).toInt().coerceIn(0, window.height-1)
        return x to y
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val (x,y) = coordinates(event) ?: return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) postDelayed(showKeyboard, 600)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_MOVE) removeCallbacks(showKeyboard)
        val buttons = if (event.buttonState == 0 && event.actionMasked != MotionEvent.ACTION_UP) MotionEvent.BUTTON_PRIMARY else event.buttonState
        RemoteHostWindows.send(remoteId, "pointer|${event.actionMasked}|$x|$y|$buttons|${event.actionButton}|${event.metaState}")
        return true
    }
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val (x,y) = coordinates(event) ?: return super.onGenericMotionEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            RemoteHostWindows.send(remoteId, "scroll|$x|$y|${event.getAxisValue(MotionEvent.AXIS_HSCROLL)}|${event.getAxisValue(MotionEvent.AXIS_VSCROLL)}|${event.buttonState}|${event.metaState}")
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_ENTER || event.actionMasked == MotionEvent.ACTION_HOVER_EXIT || event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) {
            RemoteHostWindows.send(remoteId, "pointer|${event.actionMasked}|$x|$y|${event.buttonState}|${event.actionButton}|${event.metaState}")
            return true
        }
        return super.onGenericMotionEvent(event)
    }
    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text?.toString()?.toCharArray() ?: charArrayOf()) ?: return false
                events.forEach { RemoteHostWindows.send(remoteId, "keyboard|${it.action}|${it.keyCode}|${it.metaState}|${it.repeatCount}") }
                return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                RemoteHostWindows.send(remoteId, "keyboard|${event.action}|${event.keyCode}|${event.metaState}|${event.repeatCount}")
                return true
            }
        }
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        RemoteHostWindows.send(remoteId, "keyboard|${event.action}|$keyCode|${event.metaState}|${event.repeatCount}")
        return true
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        RemoteHostWindows.send(remoteId, "keyboard|${event.action}|$keyCode|${event.metaState}|${event.repeatCount}")
        return true
    }
    /** Only called for a user drag; intermediate sizes are merged within 80 ms. */
    fun requestRemoteResize(width: Int, height: Int, finished: Boolean = false) {
        if (width <= 0 || height <= 0) return
        pendingWidth = width
        pendingHeight = height
        removeCallbacks(resizeTask)
        val elapsed = SystemClock.uptimeMillis() - lastResizeAt
        if (finished || elapsed >= 80L) flushRemoteResize()
        else postDelayed(resizeTask, 80L - elapsed)
    }
    private fun flushRemoteResize() {
        if (pendingWidth <= 0 || pendingHeight <= 0) return
        RemoteHostWindows.resize(remoteId, pendingWidth, pendingHeight)
        pendingWidth = 0
        pendingHeight = 0
        lastResizeAt = SystemClock.uptimeMillis()
    }
}
