package io.github.androiddesktop

import android.graphics.Outline
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView
import kotlin.math.roundToInt

// PhantomNimbi's Command Center, Windows 11 Taskbar Styler, default Frosted preset.
internal class CommandCenterButton(
    content: View,
    target: BlurTarget,
    config: DesktopCustomization,
    private val running: Boolean = false,
    multiple: Boolean = false,
    variableWidth: Boolean = false,
) : FrameLayout(content.context) {
    private val unit = resources.displayMetrics.density * config.bottomBarSizePercent / 100f
    private val side = (42 * unit).roundToInt()
    private val touch = maxOf((48 * resources.displayMetrics.density).roundToInt(), side + (4 * unit).roundToInt())
    private val vertical = config.bottomBarDirection.vertical
    private val leftEdge = config.bottomBarDirection == DesktopBarDirection.Left
    private val topEdge = config.bottomBarDirection == DesktopBarDirection.Top
    private val radius = 6 * unit
    private val border = Path()
    private val bounds = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var edge: Shader? = null
    private val tint = Material3Tokens.SurfaceContainerHigh
    private val frosted = ColorUtils.setAlphaComponent(tint, if (config.surfaces.blurEnabled && config.surfaces.globalBlurAll)
        config.surfaces.alpha(config.bottomBarOpacityPercent.coerceAtMost(70)) else config.surfaces.alpha())
    private val active = Material3Tokens.SurfaceContainerHighest
    private val glass = CroppedBlurView(context)

    init {
        layoutParams = LinearLayout.LayoutParams(if (variableWidth) LayoutParams.WRAP_CONTENT else touch, touch)
        minimumWidth = touch
        glass.apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
            if (config.surfaces.blurEnabled && config.surfaces.globalBlurAll) {
                val blur = 20 * unit
                setupWith(target, 1f, false).setOverlayColor(Color.TRANSPARENT)
                    .setBlurRadius(if (android.os.Build.VERSION.SDK_INT < 31) minOf(25f, blur) else blur)
            }
        }
        val width = when {
            variableWidth -> LayoutParams.MATCH_PARENT
            multiple && !vertical -> touch
            else -> side
        }
        addView(glass, LayoutParams(width, if (multiple && vertical) touch else side, Gravity.CENTER).apply {
            if (variableWidth) {
                marginStart = (2 * unit).roundToInt()
                marginEnd = marginStart
            }
        })
        content.background = null
        if (variableWidth) content.setPadding((8 * unit).roundToInt(), 0, (8 * unit).roundToInt(), 0)
        addView(content, LayoutParams(if (variableWidth) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT, Gravity.CENTER))
        setAddStatesFromChildren(true)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        bounds.set(glass.left.toFloat(), glass.top.toFloat(), glass.right.toFloat(), glass.bottom.toFloat())
        border.reset()
        border.fillType = Path.FillType.EVEN_ODD
        border.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        val inner = RectF(bounds).apply { inset(0.3f * unit, unit) }
        border.addRoundRect(inner, radius - 0.3f * unit, radius - unit, Path.Direction.CW)
        edge = LinearGradient(0f, bounds.top, 0f, bounds.bottom,
            intArrayOf(0x60808080, 0x50404040, 0x40808080), floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val result = super.drawChild(canvas, child, drawingTime)
        if (child !== glass) return result
        val state = drawableState
        val hovered = android.R.attr.state_hovered in state
        paint.color = when {
            android.R.attr.state_pressed in state || (isSelected && hovered) -> ColorUtils.setAlphaComponent(active, 184)
            hovered -> ColorUtils.setAlphaComponent(active, 128)
            isSelected -> ColorUtils.setAlphaComponent(active, 164)
            else -> frosted
        }
        canvas.drawRoundRect(bounds, radius, radius, paint)
        paint.shader = edge
        paint.alpha = 255
        canvas.drawPath(border, paint)
        paint.shader = null
        if (running) {
            val half = (if (isSelected) 10.5f else 6f) * unit
            paint.color = if (isSelected) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant
            val x = bounds.centerX()
            val y = bounds.centerY()
            val r = 1.5f * unit
            if (vertical) {
                val start = if (leftEdge) bounds.left else bounds.right - 4 * unit
                canvas.drawRoundRect(start, y - half, start + 4 * unit, y + half, r, r, paint)
            } else {
                val start = if (topEdge) bounds.top else bounds.bottom - 4 * unit
                canvas.drawRoundRect(x - half, start, x + half, start + 4 * unit, r, r, paint)
            }
        }
        return result
    }
}

internal fun MainActivity.DesktopHost.commandButton(
    content: View,
    running: Boolean = false,
    multiple: Boolean = false,
    variableWidth: Boolean = false,
): View {
    if (customization.bottomBarLayoutStyle != DesktopBottomBarLayoutStyle.TripleIsland) return content
    val target = if (customization.surfaces.wallpaperOnly) shellLayoutState.wallpaperBlurTarget else desktopBlurTarget
    return CommandCenterButton(content, target, customization, running, multiple, variableWidth)
}
