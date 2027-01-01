package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

internal class MobileFolderEditor(
    context: Context,
    host: FrameLayout,
    anchor: View,
    initial: FolderSpan,
    columns: Int,
    rows: Int,
    pitchX: Int,
    pitchY: Int,
    dismiss: () -> Unit,
    preview: (Int, Int, FolderSpan) -> View,
    resize: (FolderSpan) -> Unit,
    open: () -> Unit,
    rename: () -> Unit,
    delete: () -> Unit,
    add: () -> Unit,
) : FrameLayout(context) {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()

    init {
        setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 46))
        setOnClickListener { dismiss() }
        val source = (anchor as android.view.ViewGroup).getChildAt(0)
        val location = IntArray(2).also(source::getLocationOnScreen)
        val origin = IntArray(2).also(host::getLocationOnScreen)
        val x = location[0] - origin[0]
        val y = location[1] - origin[1]
        val focus = FrameLayout(context)
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(20))
            elevation = dp(8).toFloat()
        }
        val grip = object : View(context) {
            private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = Material3Tokens.OnSurface
                strokeWidth = dp(4).toFloat()
                strokeCap = Paint.Cap.ROUND
            }
            override fun onDraw(canvas: Canvas) {
                val edge = width - dp(5).toFloat()
                canvas.drawArc(edge - dp(30), edge - dp(30), edge, edge, 0f, 90f, false, stroke)
            }
        }
        grip.contentDescription = "拖动调整文件夹大小"
        var span = initial
        fun showSize(next: FolderSpan) {
            span = next
            val compact = minOf(pitchX, pitchY).coerceAtLeast(dp(28))
            val w = when {
                next == initial -> source.width
                next.large -> next.width * pitchX - dp(8)
                else -> compact
            }.coerceIn(1, host.width)
            val h = when {
                next == initial -> source.height
                next.large -> next.height * pitchY - dp(20)
                else -> compact
            }.coerceIn(1, host.height)
            val left = x.coerceIn(0, host.width - w)
            val top = y.coerceIn(0, host.height - h)
            focus.layoutParams = LayoutParams(w, h).apply {
                leftMargin = left
                topMargin = top
            }
            focus.removeAllViews()
            focus.addView(preview(w, h, next), LayoutParams(-1, -1))
            grip.layoutParams = LayoutParams(dp(48), dp(48)).apply {
                leftMargin = (left + w - dp(40)).coerceIn(0, (host.width - dp(48)).coerceAtLeast(0))
                topMargin = (top + h - dp(40)).coerceIn(0, (host.height - dp(48)).coerceAtLeast(0))
            }
            grip.stateDescriptionCompat(next)
        }
        fun choose(next: FolderSpan) {
            dismiss()
            resize(next.fit(columns, rows))
        }
        val presets = LinearLayout(context)
        listOf(FolderSpan(2, 2), FolderSpan(3, 2), FolderSpan(3, 3)).forEach { size ->
            presets.addView(TextView(context).apply {
                text = "${size.width}×${size.height}"
                gravity = Gravity.CENTER
                setTextColor(if (size == initial) Material3Tokens.OnPrimary else Material3Tokens.OnSurface)
                background = Material3Tokens.ripple(if (size == initial) Material3Tokens.Primary else 0, dp(12))
                setOnClickListener { choose(size) }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        menu.addView(presets, LinearLayout.LayoutParams(-1, dp(40)))
        fun option(label: String, icon: Int, action: () -> Unit) {
            menu.addView(TextView(context).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(8), 0)
                val tint = if (icon == R.drawable.ic_delete_24) Material3Tokens.Error else Material3Tokens.OnSurface
                setTextColor(tint)
                val glyph = context.getDrawable(icon)?.mutate()?.apply {
                    setTint(tint)
                    setBounds(0, 0, dp(18), dp(18))
                }
                setCompoundDrawablesRelative(glyph, null, null, null)
                compoundDrawablePadding = dp(12)
                background = Material3Tokens.ripple(0, dp(14))
                setOnClickListener {
                    dismiss()
                    action()
                }
            }, LinearLayout.LayoutParams(-1, dp(44)))
        }
        option(if (initial.large) "切换为小文件夹" else "切换为大文件夹", R.drawable.ic_view_grid_24) {
            resize(if (initial.large) FolderSpan() else FolderSpan(2, 2))
        }
        option("打开文件夹", R.drawable.ic_folder_open_24, open)
        option("添加应用", R.drawable.ic_add_24, add)
        option("重命名", R.drawable.ic_edit_24, rename)
        option("删除", R.drawable.ic_delete_24, delete)
        addView(focus)
        addView(grip)
        showSize(initial)
        val width = minOf(host.width, dp(212))
        val height = minOf(host.height, dp(272))
        val bottom = y + focus.layoutParams.height + dp(12)
        val scroll = android.widget.ScrollView(context).apply { addView(menu) }
        addView(scroll, LayoutParams(width, height).apply {
            leftMargin = x.coerceIn(0, host.width - width)
            topMargin = (if (bottom + height <= host.height) bottom else y - height - dp(12))
                .coerceIn(0, host.height - height)
        })
        grip.bringToFront()
        var startX = 0f
        var startY = 0f
        grip.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    scroll.visibility = GONE
                }
                MotionEvent.ACTION_MOVE -> {
                    val next = FolderSpan(initial.width + ((event.rawX - startX) / pitchX).roundToInt(),
                        initial.height + ((event.rawY - startY) / pitchY).roundToInt()).fit(columns, rows)
                    if (span != next) {
                        showSize(next)
                        grip.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                MotionEvent.ACTION_UP -> choose(span)
                MotionEvent.ACTION_CANCEL -> dismiss()
            }
            true
        }
        if (!AppMotion.reducedMotion(context)) {
            focus.scaleX = 0.94f
            focus.scaleY = 0.94f
            focus.animate().scaleX(1f).scaleY(1f).setDuration(250).setInterpolator(MotionTokens.Underdamped).start()
        }
    }

    private fun View.stateDescriptionCompat(span: FolderSpan) {
        contentDescription = "拖动调整文件夹大小，当前 ${span.width} 列 ${span.height} 行"
    }
}
