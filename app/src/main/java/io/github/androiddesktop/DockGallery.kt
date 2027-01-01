package io.github.androiddesktop

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** A page owns only the preview bindings of its visible windows. */
internal class DockGallery(private val host: MainActivity.DesktopHost) {
    private val state get() = host.dockState
    private val context get() = host.hostActivity
    private val tiles = linkedMapOf<Int, ImageView>()
    private val titles = mutableMapOf<Int, TextView>()
    private var ids = emptyList<Int>()
    private var page = 0
    private var capacity = 1
    private var application = ""
    private var anchor: View? = null
    private var single = false
    private val pages get() = (ids.size + capacity - 1) / capacity
    private fun dp(n: Int) = host.dp(n)

    private val panel = AttachedBarCard(context).apply {
        visibility = View.GONE
        elevation = dp(64).toFloat()
        setOnHoverListener { _, event -> hover(event) }
        setOnGenericMotionListener { _, event ->
            if (event.actionMasked != MotionEvent.ACTION_SCROLL || pages < 2) false
            else {
                val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val h = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                turn(if ((if (abs(v) >= abs(h)) -v else h) > 0) 1 else -1)
                true
            }
        }
    }

    private fun hover(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            host.handleDockMagnificationExit(event.rawX, event.rawY)
        } else {
            host.dockPreviewTimers.cancelShow()
            host.dockPreviewTimers.cancelHide()
        }
        return true
    }

    fun show(view: View, windowId: Int, label: String) {
        val app = host.windowApps[windowId] ?: return
        if (anchor !== view) page = 0
        anchor = view
        application = app.instanceKey
        single = host.previewDockViews[windowId] === view
        ids = if (single) listOf(windowId) else host.dockWindows(application).take(48)
        if (ids.isEmpty()) return
        host.dockPreviewWindowId = windowId
        state.dockPreviewAnchor = view
        state.feedback.hide()
        host.dockPreviewTimers.cancelHide()
        if (panel.parent == null) {
            host.rootLayer.addView(panel, FrameLayout.LayoutParams(1, 1))
            host.dockPreviewPopup = panel
        }
        panel.contentDescription = context.getString(R.string.bottom_bar_window_preview, label)
        panel.animate().cancel()
        state.dockPreviewDismissing = false
        if (!layoutPage()) {
            host.hideDockWindowPreview()
            return
        }
        if (panel.visibility != View.VISIBLE) {
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
        }
        panel.bringToFront()
        panel.animate().alpha(1f).setDuration(AppMotion.duration(context,
            host.customization.dockPreviewAnimationMs.coerceIn(0,480).toLong())).start()
        schedule()
    }

    fun updateTitle(id: Int, title: String) {
        titles[id]?.text = title
    }

    fun removed(id: Int) {
        if (id !in ids) return
        ids = ids - id
        if (ids.isEmpty()) host.hideDockWindowPreview()
        else {
            if (host.dockPreviewWindowId == id) host.dockPreviewWindowId = ids.first()
            if (!layoutPage()) host.hideDockWindowPreview()
        }
    }

    private fun turn(step: Int) {
        val next = (page + step).coerceIn(0, pages - 1)
        if (next != page) {
            page = next
            layoutPage()
        }
    }

    private fun button(icon: Int, text: String, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        setColorFilter(Material3Tokens.OnSurface)
        contentDescription = text
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(16))
        setPadding(dp(5), dp(5), dp(5), dp(5))
        setOnClickListener { click() }
        setOnHoverListener { _, event -> hover(event); false }
    }

    private fun layoutPage(): Boolean {
        val from = anchor ?: return false
        if (!from.isAttachedToWindow || ids.isEmpty()) return false
        val metrics = host.dockPreviewMetrics()
        val card = metrics[0].coerceIn(dp(128), dp(180))
        val size = panel.attach(host.rootLayer, host.dockGlass, from, host.customization.dockDirection,
            card * ids.size + dp(16), metrics[1] + dp(36),
            (host.dockGlass as DockMagnifyingSurface).expansionPx)
        if (size.first < dp(80) || size.second < dp(72)) return false
        val width = size.first - dp(16)
        val arrows = ids.size * dp(128) > width
        val edge = if (arrows) minOf(dp(30), width / 5) else 0
        capacity = ((width - 2 * edge) / dp(128)).coerceIn(1, ids.size)
        page = page.coerceIn(0, pages - 1)
        val slice = ids.drop(page * capacity).take(capacity)
        val tileWidth = minOf(card, (width - 2 * edge) / slice.size)
        unbind()
        panel.removeAllViews()
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER }
        panel.addView(row, FrameLayout.LayoutParams(-1, -1))
        if (arrows) row.addView(button(R.drawable.ic_chevron_left_24, "上一页") { turn(-1) }.apply {
            isEnabled = page > 0
            alpha = if (isEnabled) 1f else .35f
        }, edge, dp(32))
        for (id in slice) row.addView(tile(id, tileWidth, size.second, metrics[2]), tileWidth, size.second)
        if (arrows) row.addView(button(R.drawable.ic_chevron_right_24, "下一页") { turn(1) }.apply {
            isEnabled = page + 1 < pages
            alpha = if (isEnabled) 1f else .35f
        }, edge, dp(32))
        host.dockPreviewThumb = tiles[host.dockPreviewWindowId] ?: tiles.values.first()
        host.dockPreviewTitle = titles[host.dockPreviewWindowId]
        return true
    }

    private fun tile(id: Int, width: Int, height: Int, radius: Int): View {
        val label = host.windowApps[id]?.label.orEmpty()
        val frame = FrameLayout(context)
        val thumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = radius.toFloat()
                setColor(Material3Tokens.SurfaceContainerLow)
            }
            clipToOutline = true
        }
        frame.addView(thumb, FrameLayout.LayoutParams(width - dp(6), height - dp(32), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(4)
        })
        val caption = TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 12f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Material3Tokens.OnSurface)
        }
        frame.addView(caption, FrameLayout.LayoutParams(-1, dp(28), Gravity.BOTTOM))
        val close = button(R.drawable.ic_close_24, "关闭 $label #$id") {
            if (id in host.columnViews && id !in host.closingWindowIds) host.removeColumn(id)
        }
        close.alpha = 0f
        close.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && view.alpha == 0f) {
                view.alpha = 1f
                true
            } else false
        }
        close.setOnHoverListener { _, event ->
            if (event.actionMasked != MotionEvent.ACTION_HOVER_EXIT) close.alpha = 1f
            hover(event)
            false
        }
        frame.addView(close, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END))
        frame.contentDescription = "窗口预览 $label #$id"
        frame.setOnHoverListener { _, event ->
            close.alpha = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) 0f else 1f
            hover(event)
        }
        frame.setOnClickListener {
            host.hideDockWindowPreview()
            if (id in host.columnViews && id !in host.closingWindowIds) host.focusColumn(id)
        }
        titles[id] = caption
        tiles[id] = thumb
        if (id in host.minimizedWindowIds) host.bindDockPreview(id, thumb) else capture(id, thumb)
        return frame
    }

    private fun capture(id: Int, thumb: ImageView) {
        val window = host.columnViews[id] ?: return
        val app = host.windowApps[id] ?: return
        NiriWindowMotion.captureHoverPreview(window, thumb, host.dockSharedIconBitmap(app, dp(64)), dp(6),
            isCurrent = { tiles[id] === thumb && host.columnViews[id] === window && id !in host.closingWindowIds })
    }

    fun schedule() {
        val timers = host.dockPreviewTimers
        if (anchor == null || !context.hasWindowFocus()) {
            timers.setLiveRefresh(null)
            return
        }
        timers.setLiveRefresh {
            val valid = anchor?.isAttachedToWindow == true && context.hasWindowFocus()
            if (valid) {
                val latest = if (single) ids.filter { it in host.columnViews } else host.dockWindows(application).take(48)
                if (latest != ids) {
                    ids = latest
                    if (ids.isNotEmpty() && host.dockPreviewWindowId !in ids) host.dockPreviewWindowId = ids.first()
                    if (!layoutPage()) host.hideDockWindowPreview()
                } else if (host.customization.dockMinimizeLiveRefresh) for ((id, view) in tiles) {
                    if (id !in host.minimizedWindowIds && !host.windowFreezeController.isFrozen(id)) capture(id, view)
                }
            }
            valid
        }
    }

    private fun unbind() {
        tiles.values.forEach(NiriWindowMotion::unbindPreview)
        tiles.clear()
        titles.clear()
    }

    fun clear() {
        unbind()
        anchor = null
        ids = emptyList()
    }
}
