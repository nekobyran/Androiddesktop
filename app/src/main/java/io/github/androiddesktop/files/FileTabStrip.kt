package io.github.androiddesktop.files

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.R
import kotlin.math.roundToInt

/**
 * Native host of Files' horizontal TabView. Measurements and the two corner paths come
 * from app/src/fileTabs at build time. See assets/licenses/file-tabs/NOTICE.txt.
 */
internal class FileTabStrip(context: Context, onAdd: () -> Unit) : LinearLayout(context) {
    private fun px(id: Int) = resources.getDimensionPixelSize(id)
    private val target get() = (MaterialSurfaceControls.TOUCH_TARGET_DP * resources.displayMetrics.density).roundToInt()
    private val tabHeight get() = maxOf(px(R.dimen.files_tab_height), 2 * px(R.dimen.files_tab_label))
    val rowHeight get() = maxOf(target, tabHeight + px(R.dimen.files_tab_top))
    private val above get() = rowHeight - tabHeight
    private val minimum get() = px(R.dimen.files_tab_min_width)
    private val maximum get() = px(R.dimen.files_tab_max_width)
    private val foot get() = px(R.dimen.files_tab_foot)
    val tabs = TabLayout(ContextThemeWrapper(context, R.style.FileTabTheme)).apply {
        tabMode = TabLayout.MODE_SCROLLABLE
        tabGravity = TabLayout.GRAVITY_START
        clipChildren = false
        clipToPadding = false
        contentDescription = "androiddesktop-files-tabs"
        setOnGenericMotionListener { _, event ->
            if (event.action != MotionEvent.ACTION_SCROLL) return@setOnGenericMotionListener false
            val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (delta == 0f) return@setOnGenericMotionListener false
            val next = selectedTabPosition + if (delta > 0f) 1 else -1
            if (next in 0 until tabCount) getTabAt(next)?.select()
            true
        }
    }
    var translucent = false
        set(value) {
            field = value
            repeat(tabs.tabCount) { tabs.getTabAt(it)?.customView?.invalidate() }
        }

    private val plus = command(R.drawable.ic_add_24, R.string.files_new_tab, R.dimen.files_tab_plus, onAdd)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        isBaselineAligned = false
        setBackgroundColor(M3.SurfaceContainer)
        addView(tabs, LayoutParams(0, -1).apply { marginStart = foot })
        val side = px(R.dimen.files_tab_add)
        addView(plus, LayoutParams(side, side).apply {
            marginStart = (target - side) / 2
        })
    }

    private fun command(icon: Int, label: Int, size: Int, action: () -> Unit) =
        BuiltinMaterialActions.icon(context, icon, context.getString(label)).apply {
            minimumWidth = 0
            minimumHeight = 0
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            cornerRadius = px(R.dimen.files_tab_control_radius)
            gravity = Gravity.CENTER
            iconSize = px(size)
            iconPadding = 0
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = ColorStateList.valueOf(M3.OnSurfaceVariant)
            setOnClickListener { action() }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - foot - target).coerceAtLeast(0)
        val count = tabs.tabCount
        val width = (available / maxOf(1, count)).coerceIn(minimum, maximum)
        tabs.layoutParams.width = minOf(available, width * count)
        // LinearLayout adds the entire margin after centering.
        (plus.layoutParams as LayoutParams).topMargin = above / 2
        for (i in 0 until count) {
            val chip = requireNotNull(tabs.getTabAt(i)?.customView)
            val params = chip.layoutParams
            if (params.width != width || params.height != LayoutParams.MATCH_PARENT) {
                params.width = width
                params.height = LayoutParams.MATCH_PARENT
                chip.layoutParams = params
            }
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        expandTouchArea(plus)
    }

    private fun LinearLayout.expandTouchArea(button: View) {
        val x = (button.left + button.right - target) / 2
        touchDelegate = TouchDelegate(Rect(x, 0, x + target, height), button)
    }

    fun chip(icon: ImageView, label: TextView, close: () -> Unit): View = object : LinearLayout(context) {
        private val closeButton = command(R.drawable.ic_close_24, R.string.files_close_tab, R.dimen.files_tab_close, close)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val outline = Path()
        private val radius get() = px(R.dimen.files_tab_radius).toFloat()
        private val inset get() = px(R.dimen.files_tab_separator_inset).toFloat()
        private val separator get() = px(R.dimen.files_tab_separator).toFloat()
        private val leftArc = PathParser.createPathFromPathData(context.getString(R.string.files_tab_left_arc))
        private val rightArc = PathParser.createPathFromPathData(context.getString(R.string.files_tab_right_arc))

        init {
            gravity = Gravity.CENTER_VERTICAL
            orientation = HORIZONTAL
            isBaselineAligned = false
            setWillNotDraw(false)
            setPaddingRelative(px(R.dimen.files_tab_start), above, px(R.dimen.files_tab_end), 0)
            val size = px(R.dimen.files_tab_icon)
            addView(icon, LayoutParams(size, size).apply { marginEnd = px(R.dimen.files_tab_gap) })
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.files_tab_label))
            addView(label, LayoutParams(0, -1, 1f))
            addView(closeButton, LayoutParams(px(R.dimen.files_tab_close_width), px(R.dimen.files_tab_close_height)).apply {
                marginStart = px(R.dimen.files_tab_close_gap)
            })
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            expandTouchArea(closeButton)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // WinUI TabViewItem::UpdateTabGeometry, with local origin at the left edge of the tab.
            val y = above.toFloat()
            val bottom = h.toFloat()
            val right = w.toFloat()
            val f = foot.toFloat()
            outline.rewind()
            outline.moveTo(-f, bottom)
            outline.arcTo(-2 * f, bottom - 2 * f, 0f, bottom, 90f, -90f, false)
            outline.lineTo(0f, y + radius)
            outline.arcTo(0f, y, 2 * radius, y + 2 * radius, 180f, 90f, false)
            outline.lineTo(right - radius, y)
            outline.arcTo(right - 2 * radius, y, right, y + 2 * radius, 270f, 90f, false)
            outline.lineTo(right, bottom - f)
            outline.arcTo(right, bottom - 2 * f, right + 2 * f, bottom, 180f, -90f, false)
            outline.close()
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (isActivated || isPressed || isHovered || isFocused) {
                paint.color = when {
                    isActivated -> M3.SurfaceContainerLow
                    isPressed -> M3.SurfaceContainerHighest
                    else -> M3.SurfaceContainerHigh
                }
                if (translucent) {
                    val unit = resources.displayMetrics.density
                    paint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(
                        if (isActivated) M3.Surface else M3.Primary, if (isActivated) 196 else 30)
                    canvas.drawRoundRect(2f * unit, 5f * unit, width - 2f * unit, height - 5f * unit,
                        9f * unit, 9f * unit, paint)
                    return
                }
                canvas.drawPath(outline, paint)
                if (isActivated) {
                    paint.color = M3.OutlineVariant
                    drawArc(canvas, requireNotNull(leftArc), -foot)
                    drawArc(canvas, requireNotNull(rightArc), width)
                }
            } else {
                paint.color = M3.OutlineVariant
                val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) 0f else width - separator
                canvas.drawRect(x, above + inset, x + separator, height - inset, paint)
            }
        }

        private fun drawArc(canvas: Canvas, arc: Path, x: Int) {
            val save = canvas.save()
            canvas.translate(x.toFloat(), (height - foot).toFloat())
            val scale = resources.displayMetrics.density
            canvas.scale(scale, scale)
            canvas.drawPath(arc, paint)
            canvas.restoreToCount(save)
        }
    }
}
