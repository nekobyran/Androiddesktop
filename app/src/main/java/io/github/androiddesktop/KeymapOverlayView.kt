package io.github.androiddesktop

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Each button owns its own touch stream. Unoccupied space passes through to the embedded view. */
internal class KeymapOverlayView(
    context: Context,
    private val app: DesktopApp,
    private val embedded: EmbeddedAppSurfaceView,
    private val layer: FrameLayout,
    private val focused: () -> Boolean,
    private val reloadAll: () -> Unit,
) : FrameLayout(context), ViewTreeObserver.OnPreDrawListener {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val rail = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        addView(column, LayoutParams(-1, -2))
    }
    private var sender: KeymapTouchSender? = null
    private val engine = KeymapMacroEngine { pointer, action, x, y ->
        sender?.send(pointer, action, x, y)
    }
    private var profile: KeymapProfile? = null
    private var applied: KeymapProfile? = null
    private val viewport = android.graphics.Rect()
    private var placing = false
    private var running = false
    private val screen = IntArray(2)
    private val origin = IntArray(2)

    init {
        isMotionEventSplittingEnabled = true
        clipChildren = true
    }

    fun configure() {
        KeymapEditorPanel.showFor(context, app, embedded.keymapResolution(), reloadAll) { draft ->
            engine.cancelAll()
            placing = true
            profile = draft
            render()
        }
    }

    fun reload(force: Boolean = false) {
        val saved = KeymapStore.load(context, app.packageName)
        if (!force && saved == applied) return
        engine.cancelAll()
        placing = false
        applied = saved
        profile = saved?.takeIf { it.enabled && it.controls.isNotEmpty() }
        val locked = profile?.takeIf { p -> p.controls.any { it.type == KeymapControl.TYPE_MACRO } }
        embedded.setKeymapResolution(locked?.width ?: 0, locked?.height ?: 0)
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sender = KeymapTouchSender(context, { embedded.currentState.displayId }) { error ->
            engine.cancelAll()
            DesktopFeedback.show(this, error)
        }
        reload(force = true)
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        engine.cancelAll()
        sender?.close()
        sender = null
        rail.visibility = INVISIBLE
        layer.post { if (!isAttachedToWindow) layer.removeView(rail) }
        super.onDetachedFromWindow()
    }

    private fun render() {
        removeAllViews()
        column.removeAllViews()
        rail.visibility = INVISIBLE
        val p = profile ?: return
        p.controls.forEachIndexed { index, control ->
            val button = keyView(index, control)
            if (!placing && control.outside) {
                column.addView(button, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(6) })
            } else {
                addView(button, LayoutParams(1, 1))
            }
        }
        if (placing) {
            val actions = LinearLayout(context)
            fun action(label: String, click: () -> Unit) {
                actions.addView(BuiltinMaterialActions.text(context).apply {
                    text = label
                    setOnClickListener { click() }
                })
            }
            actions.background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, 24)
            action("取消") { reload(force = true) }
            action("完成定位") {
                KeymapStore.save(context, requireNotNull(profile))
                reload(force = true)
                reloadAll()
            }
            addView(actions, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        if (column.childCount > 0) post {
            if (isAttachedToWindow && rail.parent == null) layer.addView(rail, LayoutParams(dp(48), 1))
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = minOf(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val index = child.tag as? Int ?: continue
            val key = profile?.controls?.get(index) ?: continue
            val size = (side * key.sizeRatio).roundToInt().coerceAtLeast(dp(36))
            child.layoutParams.width = size
            child.layoutParams.height = size
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        embedded.keymapViewport(viewport)
        if (viewport.isEmpty) viewport.set(0, 0, width, height)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val index = child.tag as? Int ?: continue
            val key = profile?.controls?.get(index) ?: continue
            child.x = viewport.left + key.xRatio * viewport.width() - child.width / 2f
            child.y = viewport.top + key.yRatio * viewport.height() - child.height / 2f
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) engine.cancelAll()
    }

    override fun onPreDraw(): Boolean {
        if (profile == null && !running) return true
        val active = profile != null && isShown && focused() && hasWindowFocus()
        if (running && !active) engine.cancelAll()
        running = active
        if (rail.parent == null) return true
        val external = active && column.childCount > 0
        rail.visibility = if (external) VISIBLE else INVISIBLE
        if (!external) return true
        getLocationOnScreen(screen)
        layer.getLocationOnScreen(origin)
        val left = screen[0] - origin[0]
        val right = left + width + dp(6)
        val span = dp(48)
        val x = if (right + span <= layer.width) right else (left - dp(54)).coerceAtLeast(0)
        rail.x = x.toFloat()
        rail.y = (screen[1] - origin[1]).toFloat()
        if (rail.layoutParams.height != height) rail.layoutParams = LayoutParams(span, height)
        var ancestor: View = this
        while (ancestor.parent is View && ancestor.parent !== layer) ancestor = ancestor.parent as View
        rail.z = ancestor.z + 1f
        return true
    }

    private fun point(key: KeymapControl, dx: Float = 0f, dy: Float = 0f): Pair<Int, Int>? {
        val (w, h) = embedded.keymapResolution()
        if (w == 0 || h == 0 || viewport.isEmpty) return null
        val p = profile ?: return null
        if (p.controls.any { it.type == KeymapControl.TYPE_MACRO } && (w != p.width || h != p.height)) return null
        val x = ((key.xRatio + dx / viewport.width()) * w).roundToInt().coerceIn(0, w - 1)
        val y = ((key.yRatio + dy / viewport.height()) * h).roundToInt().coerceIn(0, h - 1)
        return x to y
    }

    private fun press(index: Int, key: KeymapControl) {
        val point = point(key)
        if (point == null) {
            DesktopFeedback.show(this, "等待应用画面和分辨率就绪")
            return
        }
        engine.press(index, key, point.first, point.second)
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (placing || !isShown || !focused() || event.keyCode == 0) return false
        val controls = profile?.controls ?: return false
        val i = controls.indexOfFirst { it.keyCode == event.keyCode }
        if (i < 0) return false
        val keyboardPointer = -1 - i
        if (event.action == KeyEvent.ACTION_UP) engine.release(keyboardPointer)
        else if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) press(keyboardPointer, controls[i])
        return true
    }

    private fun keyView(index: Int, key: KeymapControl) = TextView(context).apply {
        tag = index
        text = key.label.ifBlank { key.type }
        contentDescription = text
        gravity = Gravity.CENTER
        textSize = 12f
        maxLines = 2
        setTextColor(Material3Tokens.OnPrimaryContainer)
        background = Material3Tokens.surface(Material3Tokens.PrimaryContainer, 256)
        alpha = if (placing) 1f else key.opacity
        var startX = 0f
        var startY = 0f
        var localX = 0f
        var localY = 0f
        setOnTouchListener { button, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    startX = event.rawX
                    startY = event.rawY
                    localX = button.x
                    localY = button.y
                    button.alpha = 1f
                    if (!placing) press(index, key)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (placing) {
                        val host = this@KeymapOverlayView
                        button.x = (localX + dx).coerceIn(0f, (host.width - width).coerceAtLeast(0).toFloat())
                        button.y = (localY + dy).coerceIn(0f, (host.height - height).coerceAtLeast(0).toFloat())
                    } else point(key, dx, dy)?.let { engine.move(index, it.first, it.second) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent.requestDisallowInterceptTouchEvent(false)
                    if (placing) {
                        val host = this@KeymapOverlayView
                        val p = requireNotNull(profile)
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            val keys = p.controls.toMutableList()
                            keys[index] = key.copy(
                                xRatio = ((button.x + width / 2f - viewport.left) / viewport.width()).coerceIn(0f, 1f),
                                yRatio = ((button.y + height / 2f - viewport.top) / viewport.height()).coerceIn(0f, 1f),
                            )
                            profile = p.copy(controls = keys)
                        }
                        host.requestLayout()
                    } else {
                        button.alpha = key.opacity
                        if (event.actionMasked == MotionEvent.ACTION_CANCEL) engine.cancelAll()
                        else engine.release(index)
                    }
                }
            }
            true
        }
    }
}
