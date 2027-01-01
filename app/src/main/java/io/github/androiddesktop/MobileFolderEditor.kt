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
    onSizing: (FolderSpan) -> Unit,
    refocus: () -> Unit,
    releasePreview: (View) -> Unit,
    open: () -> Unit,
    rename: () -> Unit,
    delete: () -> Unit,
    add: () -> Unit,
) : FrameLayout(context) {
    private var release: (() -> Unit)? = null

    fun restoreSource() {
        release?.invoke()
        release = null
    }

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
        anchor.alpha = 0f
        release = { anchor.alpha = 1f }
        val density = resources.displayMetrics.density
        val radius = DesktopAppearance.menuRadius * density
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = DesktopAppearance.menu(density, ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 242),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 48))
            clipToOutline = true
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
            val changed = next != span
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
            if (focus.childCount != 0) releasePreview(focus.getChildAt(0))
            focus.removeAllViews()
            focus.addView(preview(w, h, next), LayoutParams(-1, -1))
            grip.layoutParams = LayoutParams(dp(48), dp(48)).apply {
                leftMargin = (left + w - dp(40)).coerceIn(0, (host.width - dp(48)).coerceAtLeast(0))
                topMargin = (top + h - dp(40)).coerceIn(0, (host.height - dp(48)).coerceAtLeast(0))
            }
            grip.stateDescriptionCompat(next)
            if (changed) {
                onSizing(next)
                if (!AppMotion.reducedMotion(context)) {
                    focus.animate().cancel()
                    focus.scaleX = .965f
                    focus.scaleY = .965f
                    focus.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                        .setInterpolator(MotionTokens.Underdamped).start()
                }
            }
        }
        fun choose(next: FolderSpan) {
            dismiss()
            resize(next.fit(columns, rows))
        }
        if (initial.large) {
            val presets = LinearLayout(context)
            for (size in listOf(FolderSpan(2, 2), FolderSpan(3, 1), FolderSpan(3, 3))) {
                val selected = size == initial
                val button = object : View(context) {
                    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = if (selected) Material3Tokens.Primary else Material3Tokens.OnSurface
                    }

                    override fun onDraw(canvas: Canvas) {
                        val u = minOf(width / 5f, height / 4.6f)
                        val left = (width - size.width * u) / 2f
                        val top = (height - size.height * u) / 2f
                        for (row in 0 until size.height) for (col in 0 until size.width) {
                            val x = left + col * u
                            val y = top + row * u
                            canvas.drawRoundRect(x + u * .09f, y + u * .09f, x + u * .91f, y + u * .91f,
                                u * .18f, u * .18f, ink)
                        }
                    }
                }
                button.contentDescription = "${size.width} 列 ${size.height} 行"
                button.isSelected = selected
                button.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(if (selected) Material3Tokens.PrimaryContainer else
                        ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 16))
                }
                button.setOnClickListener { choose(size) }
                AppMotion.installPressFeedback(button)
                presets.addView(button, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                })
            }
            menu.addView(presets, LinearLayout.LayoutParams(-1, dp(42)))
        }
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
        if (initial.large) option("打开文件夹", R.drawable.ic_folder_open_24, open)
        focus.setOnClickListener {
            dismiss()
            open()
        }
        focus.setOnLongClickListener {
            dismiss()
            add()
            true
        }
        option("重命名", R.drawable.ic_edit_24, rename)
        option("删除", R.drawable.ic_delete_24, delete)
        addView(focus)
        addView(grip)
        showSize(initial)
        val width = minOf(host.width, dp(204))
        val height = minOf(host.height, dp(if (initial.large) 230 else 144))
        val gap = dp(10)
        val insets = host.rootWindowInsets
        val safeTop = (insets?.systemWindowInsetTop ?: 0) + gap
        val safeBottom = host.height - (insets?.systemWindowInsetBottom ?: 0) - gap
        val bottom = y + focus.layoutParams.height + gap
        val side = bottom + height > safeBottom && y - gap - height < safeTop
        val scroll = android.widget.ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(menu)
        }
        addView(scroll, LayoutParams(width, height).apply {
            leftMargin = when {
                !side -> x
                x + focus.layoutParams.width + gap + width <= host.width -> x + focus.layoutParams.width + gap
                else -> x - gap - width
            }.coerceIn(0, host.width - width)
            topMargin = when {
                side -> y
                bottom + height <= safeBottom -> bottom
                else -> y - height - gap
            }.coerceIn(safeTop, (safeBottom - height).coerceAtLeast(safeTop))
        })
        if (!AppMotion.reducedMotion(context)) {
            scroll.pivotX = (x + source.width / 2f - (scroll.layoutParams as LayoutParams).leftMargin).coerceIn(0f, width.toFloat())
            scroll.pivotY = if (bottom + height <= safeBottom) 0f else height.toFloat()
            scroll.scaleX = .74f
            scroll.scaleY = .74f
            scroll.alpha = 0f
            scroll.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300L)
                .setInterpolator(MotionTokens.Underdamped).start()
        }
        grip.bringToFront()
        var startX = 0f
        var startY = 0f
        grip.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    scroll.visibility = GONE
                    onSizing(initial)
                }
                MotionEvent.ACTION_MOVE -> {
                    val next = FolderSpan(initial.width + ((event.rawX - startX) / pitchX).roundToInt(),
                        initial.height + ((event.rawY - startY) / pitchY).roundToInt()).fit(columns, rows)
                    if (span != next) {
                        showSize(next)
                        grip.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (span != initial) choose(span) else {
                        scroll.visibility = VISIBLE
                        refocus()
                    }
                }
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
