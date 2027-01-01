package io.github.androiddesktop

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** 拖动期间由原标签保留触摸所有权。浮窗承载真实页面，松手才提交到工作区。 */
internal class TabWindowDrag(private val panel: View) {
    private val owner get() = (panel.context as? MainActivity)?.widgetOwner
    private var frame: FrameLayout? = null
    private var page: View? = null
    private var previous: ViewGroup? = null
    private var oldLayout: ViewGroup.LayoutParams? = null
    private var oldIndex = 0
    private var grabOffset = 0
    private val location = IntArray(2)
    private val bounds = Rect()
    private fun dp(value: Int) = (value * panel.resources.displayMetrics.density).roundToInt()
    val floating get() = frame != null

    fun target(x: Float, y: Float): Int? {
        val host = owner ?: return null
        val layer = host.windowLayer
        return (0 until layer.childCount).mapNotNull { layer.getChildAt(it) as? BorderlessDesktopWindow }
            .filter { it.isShown && it.alpha > 0f }
            .sortedBy { it.z }
            .lastOrNull { window ->
                window.getLocationOnScreen(location)
                x >= location[0] && x < location[0] + window.width &&
                    y >= location[1] && y < location[1] + window.height
            }?.windowId
    }

    fun overStrip(strip: View, x: Float, y: Float, height: Int = strip.height): Boolean {
        strip.getLocationOnScreen(location)
        return strip.isShown && x >= location[0] && x < location[0] + strip.width &&
            y >= location[1] - dp(6) && y < location[1] + height + dp(6)
    }

    fun move(x: Float, y: Float, dx: Float, dy: Float, title: String, content: View): Boolean {
        val host = owner ?: return false
        if (!host.isWindowLayerInitialized || host.customization.displayMode != DesktopDisplayMode.Desktop) return false
        val layer = host.windowLayer
        panel.getLocationOnScreen(location)
        val overSource = x >= location[0] && x < location[0] + panel.width
        if ((!floating && (abs(dy) <= dp(52) || abs(dy) <= abs(dx) * .65f)) || (floating && overSource && abs(dy) <= dp(30))) {
            if (floating) cancel()
            return false
        }
        if (!layer.isAttachedToWindow || layer.width <= 0 || layer.height <= 0) return false
        if (!floating) {
            previous = content.parent as? ViewGroup
            oldLayout = content.layoutParams
            oldIndex = previous?.indexOfChild(content) ?: 0
            page = content
            AppMotion.cancel(content)
            previous?.removeView(content)
            panel.getLocationOnScreen(location)
            val w = panel.width.coerceIn(minOf(dp(280), layer.width), layer.width)
            val h = panel.height.coerceIn(minOf(dp(170), layer.height), layer.height)
            grabOffset = (x - location[0]).roundToInt().coerceIn(0, w)
            bounds.set(0, 0, w, h)
            val window = FrameLayout(panel.context).apply {
                contentDescription = "正在拖动标签窗口"
                clipToOutline = true
                background = GradientDrawable().apply {
                    setColor(Material3Tokens.SurfaceContainerHigh)
                    cornerRadius = dp(host.customization.windowRadiusDp).toFloat()
                }
                elevation = dp(16).toFloat()
                translationZ = (0 until layer.childCount).maxOfOrNull { layer.getChildAt(it).z } ?: 0f
                addView(TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER_VERTICAL
                    setSingleLine()
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(Material3Tokens.OnSurface)
                    setPadding(dp(18), 0, dp(18), 0)
                }, FrameLayout.LayoutParams(-1, dp(44)))
                addView(content, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(44) })
            }
            frame = window
            layer.addView(window, FrameLayout.LayoutParams(w, h))
        }
        layer.getLocationOnScreen(location)
        val left = (x - location[0] - grabOffset).roundToInt().coerceIn(dp(48) - bounds.width(), layer.width - dp(48))
        val top = (y - location[1] - dp(22)).roundToInt().coerceIn(0, (layer.height - dp(44)).coerceAtLeast(0))
        bounds.offsetTo(left, top)
        frame?.translationX = left.toFloat()
        frame?.translationY = top.toFloat()
        return true
    }

    fun hint(text: String) {
        val label = frame?.getChildAt(0) as? TextView ?: return
        if (label.text != text) label.text = text
    }

    fun finish(): Rect? {
        val window = frame ?: return null
        window.removeView(page)
        (window.parent as? ViewGroup)?.removeView(window)
        frame = null
        previous = null
        page = null
        oldLayout = null
        return Rect(bounds)
    }

    fun cancel() {
        val parent = previous
        val content = page
        val params = oldLayout
        finish()
        if (parent != null && content != null && params != null) {
            parent.addView(content, oldIndex.coerceIn(0, parent.childCount), params)
        }
    }
}