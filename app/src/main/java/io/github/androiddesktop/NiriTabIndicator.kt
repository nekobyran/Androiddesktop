package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import androidx.appcompat.widget.TooltipCompat
import kotlin.math.floor
import kotlin.math.roundToInt

enum class TabEdge(val label: String) {
    Left("左侧"), Right("右侧"), Top("上方"), Bottom("下方");
    val vertical get() = this == Left || this == Right
}

data class NiriTabStyle(
    val enabled: Boolean = true,
    val hideSingle: Boolean = false,
    val within: Boolean = false,
    val edge: TabEdge = TabEdge.Left,
    val width: Int = 4,
    val gap: Int = 5,
    val length: Int = 50,
    val spacing: Int = 0,
    val radius: Int = 0,
) {
    internal fun write(editor: SharedPreferences.Editor) {
        editor.putBoolean("tab_indicator", enabled)
            .putBoolean("tab_hide_single", hideSingle)
            .putBoolean("tab_within", within)
            .putString("tab_edge", edge.name)
            .putInt("tab_width", width)
            .putInt("tab_gap", gap)
            .putInt("tab_length", length)
            .putInt("tab_spacing", spacing)
            .putInt("tab_radius", radius)
    }

    fun visible(count: Int) = enabled && count > 0 && (!hideSingle || count > 1)

    fun content(bounds: Rect, density: Float, viewportWidth: Int, viewportHeight: Int): Rect {
        val available = when (edge) {
            TabEdge.Left -> bounds.left
            TabEdge.Right -> viewportWidth - bounds.right
            TabEdge.Top -> bounds.top
            TabEdge.Bottom -> viewportHeight - bounds.bottom
        }
        // A scrolling column can be deliberately offscreen. Only protect visible edges.
        if (!within && available < 0) return bounds
        val required = (width * density).roundToInt() + (gap * density).roundToInt()
        val space = (required - if (within) 0 else available).coerceIn(0,
            ((if (edge.vertical) bounds.width() else bounds.height()) - 1).coerceAtLeast(0))
        if (space == 0) return bounds
        return Rect(bounds).apply {
            when (edge) {
                TabEdge.Left -> left += space
                TabEdge.Right -> right -= space
                TabEdge.Top -> top += space
                TabEdge.Bottom -> bottom -= space
            }
        }
    }

    companion object {
        internal fun read(p: SharedPreferences): NiriTabStyle {
            val key = p.getString("tab_edge", null)
            return NiriTabStyle(
                p.getBoolean("tab_indicator", true),
                p.getBoolean("tab_hide_single", false),
                p.getBoolean("tab_within", false),
                TabEdge.entries.firstOrNull { it.name == key } ?: TabEdge.Left,
                p.getInt("tab_width", 4).coerceIn(1, 16),
                p.getInt("tab_gap", 5).coerceIn(-16, 24),
                p.getInt("tab_length", 50).coerceIn(0, 200),
                p.getInt("tab_spacing", 0).coerceIn(0, 24),
                p.getInt("tab_radius", 0).coerceIn(0, 16),
            )
        }
    }
}

/** In physical pixels, distribute fractional remainders from the first tab onward. */
internal object TabSegments {
    fun layout(side: Int, count: Int, style: NiriTabStyle, density: Float, progress: Double,
               segment: (Int, Int, Int) -> Unit) {
        if (count == 0) return
        val gap = (density * style.spacing).roundToInt()
        val total = maxOf((side * (style.length / 100.0)).roundToInt(), count * (1 + gap) - gap)
        val part = ((total + gap).toDouble() / count - gap) * progress
        val space = (density * style.spacing * progress).roundToInt()
        val extent = count * (part + space) - space
        val size = if (part == 0.0) 0 else floor(part).toInt().coerceAtLeast(1)
        val remaining = (extent - (count * (size + space) - space)).roundToInt()
        val start = (side - extent) / 2
        var cursor = if (start < 0) -(-start).roundToInt() else start.roundToInt()
        repeat(count) { i ->
            val end = cursor + size + if (i < remaining) 1 else 0
            segment(i, cursor, end)
            cursor = end + space
        }
    }
}

internal class NiriTabIndicator(
    context: Context,
    val key: Pair<Int, Int>,
    private val select: (Int) -> Unit,
    private val step: (Int, Int) -> Boolean,
) : FrameLayout(context), ViewTreeObserver.OnPreDrawListener {
    private val density = resources.displayMetrics.density
    private val spring = NiriDesktopSpring(800.0)
    private var opening: ValueAnimator? = null
    private var progress = 1.0
    private var ids = emptyList<Int>()
    private var style = NiriTabStyle()
    private var owner: BorderlessDesktopWindow? = null
    private var focused = false
    var dragged = false
    private var selectedId = -1
    private var centerOffset = 0
    private val thickness get() = (style.width * density).roundToInt().coerceAtLeast(1)

    init {
        clipChildren = false
        clipToPadding = false
        pivotX = 0f
        pivotY = 0f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(frame: BorderlessDesktopWindow, rows: List<NiriWindowState>, appearance: NiriTabStyle, active: Boolean) {
        val nextIds = rows.map { it.windowId }
        val first = owner == null
        val redraw = first || nextIds != ids || selectedId != frame.windowId || style != appearance || focused != active
        owner = frame
        if (!redraw) return
        selectedId = frame.windowId
        style = appearance
        focused = active
        ids = nextIds
        removeAllViews()
        rows.forEachIndexed { i, row ->
            val selected = row.windowId == selectedId
            val chip = View(context).apply {
                isSelected = selected
                contentDescription = "标签 ${i + 1}/${rows.size}，${row.app.label}"
                TooltipCompat.setTooltipText(this, row.app.label)
                pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_HAND)
                background = segmentBackground(i, selected)
                setOnClickListener { select(row.windowId) }
            }
            addView(chip, LayoutParams(-1, -1))
        }
        if (first && !AppMotion.reducedMotion(context)) {
            progress = 0.0
            opening = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = spring.durationMs
                interpolator = LinearInterpolator()
                addUpdateListener {
                    progress = spring.progressAtMillis(it.currentPlayTime.toInt())
                    positionChildren()
                    invalidate()
                }
                start()
            }
        }
        requestLayout()
    }

    private fun segmentBackground(index: Int, selected: Boolean): RippleDrawable {
        val radius = density * style.radius
        val first = if (style.spacing > 0 || index == 0) radius else 0f
        val last = if (style.spacing > 0 || index == ids.lastIndex) radius else 0f
        val corners = if (style.edge.vertical) floatArrayOf(first,first,first,first,last,last,last,last)
            else floatArrayOf(first,first,last,last,last,last,first,first)
        val tint = if (selected) Material3Tokens.Primary else Material3Tokens.OutlineVariant
        val shape = GradientDrawable().apply {
            setColor(ColorUtils.setAlphaComponent(tint, if (focused) 255 else 128))
            cornerRadii = corners
        }
        return RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 48)), shape, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        opening?.cancel()
        opening = null
        progress = 1.0
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        val frame = owner ?: return true
        val show = frame.visibility == VISIBLE && !frame.fullscreen && frame.parent === parent
        visibility = if (show) VISIBLE else INVISIBLE
        if (!show) return true
        val side = if (style.edge.vertical) frame.height else frame.width
        val extent = maxOf(side, (side * style.length / 100.0).roundToInt(),
            ids.size + (ids.size - 1) * (style.spacing * density).roundToInt())
        centerOffset = (extent - side) / 2
        val w = if (style.edge.vertical) thickness else extent
        val h = if (style.edge.vertical) extent else thickness
        if (width != w || height != h) {
            measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            layout(0, 0, w, h)
        }
        val gap = (density * style.gap).roundToInt()
        val dx = when (style.edge) {
            TabEdge.Left -> -gap - thickness
            TabEdge.Right -> frame.width + gap
            else -> -centerOffset
        }
        val dy = when (style.edge) {
            TabEdge.Top -> -gap - thickness
            TabEdge.Bottom -> frame.height + gap
            else -> -centerOffset
        }
        scaleX = frame.scaleX
        scaleY = frame.scaleY
        alpha = if (dragged) 0f else frame.alpha
        x = frame.x + frame.pivotX * (1f - scaleX) + dx * scaleX
        y = frame.y + frame.pivotY * (1f - scaleY) + dy * scaleY
        return true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        positionChildren()
    }

    private fun positionChildren() {
        val side = owner?.let { if (style.edge.vertical) it.height else it.width } ?: return
        TabSegments.layout(side, childCount, style, density, progress) { i, start, end ->
            val a = centerOffset + start
            val b = centerOffset + end
            if (style.edge.vertical) getChildAt(i).layout(0, a, thickness, b)
            else getChildAt(i).layout(a, 0, b, thickness)
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL &&
            event.metaState and (KeyEvent.META_META_ON or KeyEvent.META_CTRL_ON) == 0) {
            val amount = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (amount != 0f && step(selectedId, if (amount > 0) -1 else 1)) return true
        }
        return super.dispatchGenericMotionEvent(event)
    }
}
