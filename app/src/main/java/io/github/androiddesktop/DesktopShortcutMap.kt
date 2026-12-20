package io.github.androiddesktop

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.androiddesktop.DesktopShortcutAction.*
import kotlin.math.roundToInt

// Nyxuri ShortcutMap and ShortcutKeycap at 31d080c. Keep the editor independent
// so that paging through the reference cannot accidentally rebind a shortcut.
internal class DesktopShortcutMap(
    context: Context,
    private val bindings: Map<DesktopShortcutAction, DesktopShortcut>,
) : Dialog(context, android.R.style.Theme_Translucent_NoTitleBar) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private lateinit var pages: RecyclerView
    private val surface = Material3Tokens.SurfaceContainerLow
    private val ink = Material3Tokens.OnSurface

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Material3Tokens.surface(surface, dp(23), Material3Tokens.OutlineVariant, dp(1))
            isClickable = true
            clipToOutline = true
        }
        val header = FrameLayout(context).apply {
            addView(text("快捷键映射", 28, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, FrameLayout.LayoutParams(-1, -1).apply {
                marginStart = dp(44)
                marginEnd = dp(44)
            })
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_close_24)
                setColorFilter(ink)
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(20))
                contentDescription = "关闭快捷键映射"
                setOnClickListener { dismiss() }
            }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        card.addView(header, LinearLayout.LayoutParams(-1, dp(56)))
        pages = object : RecyclerView(context) {
            private var oldWidth = -1
            private var oldHeight = -1
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val w = MeasureSpec.getSize(widthSpec)
                val h = MeasureSpec.getSize(heightSpec)
                if (w > 0 && h > 0 && (w != oldWidth || h != oldHeight)) {
                    val manager = layoutManager as LinearLayoutManager
                    val previous = adapter as? Columns
                    val anchor = previous?.columns?.getOrNull(manager.findFirstVisibleItemPosition())
                        ?.firstOrNull()?.actions?.firstOrNull()
                    oldWidth = w
                    oldHeight = h
                    val next = Columns(minOf(dp(560), w), h)
                    adapter = next
                    val index = next.columns.indexOfFirst { blocks -> blocks.any { anchor in it.actions } }
                    if (index >= 0) manager.scrollToPositionWithOffset(index, 0)
                }
                super.onMeasure(widthSpec, heightSpec)
            }

            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
                    val dx = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                    val units = if (dx != 0f) dx else -event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    if (units != 0f) {
                        scrollBy((units * dp(80)).roundToInt(), 0)
                        return true
                    }
                }
                return super.onGenericMotionEvent(event)
            }
        }.apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            isHorizontalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusableInTouchMode = true
            if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false)
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            contentDescription = "快捷键分组"
        }
        card.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        val backdrop = object : FrameLayout(context) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val w = MeasureSpec.getSize(widthSpec)
                val h = MeasureSpec.getSize(heightSpec)
                val cw = minOf(dp(1600), (w * 0.94f).roundToInt(), w - dp(32)).coerceAtLeast(1)
                val ch = minOf(dp(900), (h * 0.88f).roundToInt(), h - dp(32)).coerceAtLeast(1)
                card.layoutParams.width = cw
                card.layoutParams.height = ch
                val horizontal = if (cw < dp(420)) dp(12) else dp(32)
                val vertical = if (ch < dp(260)) dp(4) else dp(24)
                card.setPadding(horizontal, vertical, horizontal, vertical)
                (pages.layoutParams as LinearLayout.LayoutParams).topMargin = if (ch < dp(260)) 0 else dp(20)
                super.onMeasure(widthSpec, heightSpec)
            }
        }
        backdrop.setOnClickListener { dismiss() }
        backdrop.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setContentView(backdrop)
        window?.setLayout(-1, -1)
        pages.post { if (isShowing) pages.requestFocusFromTouch() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> 0
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> 1
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (direction == 0) dismiss()
            else {
                pages.stopScroll()
                pages.scrollBy(direction * pages.width, 0)
            }
        }
        return true
    }

    private inner class Columns(val columnWidth: Int, height: Int) : RecyclerView.Adapter<ColumnHolder>() {
        val columns = arrange(bindings.keys, (height / density).toInt())
        override fun getItemCount() = columns.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ColumnHolder(FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(columnWidth, -1)
            })

        override fun onBindViewHolder(holder: ColumnHolder, position: Int) {
            val column = holder.column
            (column.layoutParams as RecyclerView.LayoutParams).marginEnd =
                if (position < itemCount - 1) dp(40) else 0
            column.removeAllViews()
            for (block in columns[position]) {
                var y = block.y
                if (block.heading != null) {
                    column.addView(text(block.heading, 24, true), at(y, 56))
                    y += 56
                }
                for (action in block.actions) {
                    column.addView(entry(action, columnWidth), at(y, 48))
                    y += 58
                }
            }
        }
        private fun at(y: Int, h: Int) = FrameLayout.LayoutParams(-1, dp(h)).apply { topMargin = dp(y) }
    }

    private class ColumnHolder(val column: FrameLayout) : RecyclerView.ViewHolder(column)

    private fun text(value: String, size: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(ink)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun entry(action: DesktopShortcutAction, columnWidth: Int): View {
        val binding = bindings.getValue(action)
        val label = context.getString(action.titleRes)
        val group = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        binding.keycaps().forEachIndexed { index, key ->
            if (index != 0) {
                group.addView(text("+", 16).apply {
                    typeface = Typeface.MONOSPACE
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-2, dp(32)).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                })
            }
            group.addView(keycap(key), LinearLayout.LayoutParams(-2, dp(32)))
        }
        val keys = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(group)
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "$label，${binding.displayLabel()}"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            keys.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(keys, LinearLayout.LayoutParams((columnWidth * 0.46f).roundToInt(), dp(34)))
            addView(text(label, 16).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
        }
    }

    private fun keycap(key: String) = text(key, 16).apply {
        minimumWidth = dp(30)
        typeface = Typeface.MONOSPACE
        gravity = Gravity.CENTER
        maxLines = 1
        background = LayerDrawable(arrayOf(
            Material3Tokens.surface(ink, dp(5)),
            Material3Tokens.surface(surface, dp(4)),
        )).apply {
            setLayerInset(1, dp(1), dp(1), dp(1), dp(3))
        }
        setPadding(dp(7), dp(1), dp(7), dp(3))
    }

    internal data class Block(val heading: String?, val y: Int, val actions: List<DesktopShortcutAction>)

    companion object {
        private fun section(action: DesktopShortcutAction): String = when (action) {
            Search, ToggleLauncher, Overview, Scratchpad, ShortcutMap -> "桌面与启动器"
            ToggleFullscreen, MinimizeWindow, CloseWindow, ToggleFloating, SwitchFloatingTilingFocus,
            ToggleTabs, MaximizeEdges -> "窗口与标签"
            FocusPrevious, FocusNext, FocusUp, FocusDown, FocusFirst, FocusLast,
            MovePrevious, MoveNext, MoveUp, MoveDown, MoveFirst, MoveLast,
            CenterColumn, CenterVisible -> "聚焦与移动"
            ColumnThird, ColumnHalf, ColumnTwoThirds, ColumnFull, CycleWidth, CycleWidthBack,
            MaximizeColumn, GrowWidth, ShrinkWidth, ExpandColumn -> "列宽"
            HeightThird, HeightHalf, HeightTwoThirds, HeightFull, CycleHeight, ResetHeight,
            GrowHeight, ShrinkHeight -> "行高"
            ConsumeWindow, ExpelWindow, ConsumeLeft, ConsumeRight -> "合并与拆列"
            WorkspaceUp, WorkspaceDown, MoveWorkspaceUp, MoveWorkspaceDown, WorkspacePrevious -> "工作区"
            FocusSpace1, FocusSpace2, FocusSpace3, FocusSpace4, FocusSpace5,
            FocusSpace6, FocusSpace7, FocusSpace8, FocusSpace9 -> "切换工作区"
            SendColumn1, SendColumn2, SendColumn3, SendColumn4, SendColumn5,
            SendColumn6, SendColumn7, SendColumn8, SendColumn9 -> "移动整列到工作区"
        }

        internal fun arrange(actions: Collection<DesktopShortcutAction>, height: Int): List<List<Block>> {
            val result = mutableListOf<List<Block>>()
            var column = mutableListOf<Block>()
            val available = maxOf(120, height - 20)
            var used = 0
            for ((name, group) in actions.groupBy(::section)) {
                var start = 0
                while (start < group.size) {
                    val header = if (start == 0) 56 else 0
                    val y = used + if (column.isEmpty()) 0 else 36
                    val count = minOf(group.size - start, (available - y - header) / 58)
                    if (count < 1) {
                        result.add(column)
                        column = mutableListOf()
                        used = 0
                        continue
                    }
                    column.add(Block(name.takeIf { start == 0 }, y, group.subList(start, start + count)))
                    start += count
                    used = y + header + count * 58
                }
            }
            if (column.isNotEmpty()) result.add(column)
            return result
        }
    }
}
