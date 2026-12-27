package io.github.androiddesktop.ide

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Filter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.File

/** Keyboard and pointer picker scoped to this managed editor, not a system dialog. */
internal class IdeQuickOpen(
    context: Context,
    private val project: File,
    private val recent: List<File>,
    private val search: (String) -> List<File>,
    private val open: (File) -> Unit,
    dismiss: () -> Unit,
) : FrameLayout(context) {
    private val list = ListView(context)
    private val caption = ideLabel("", 12f)
    private var matches = recent
    private var query = ""
    private var active = 0
    private val rows = object : BaseAdapter() {
        override fun getCount() = matches.size
        override fun getItem(position: Int) = matches[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled as? TextView ?: ideLabel("", 14f).apply {
                minimumHeight = ideDp(36)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPaddingRelative(ideDp(12), ideDp(5), ideDp(12), ideDp(5))
            }
            val file = getItem(position)
            val path = file.parentFile?.relativeTo(project)?.path.orEmpty()
            row.text = if (path.isEmpty()) file.name else "${file.name}     $path"
            row.setTextColor(if (position == active) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurface)
            row.background = Material3Tokens.ripple(
                if (position == active) Material3Tokens.SecondaryContainer else Color.TRANSPARENT,
                ideDp(5),
            )
            return row
        }
    }

    // Filter owns its worker and delivers only the latest still-relevant selection on the main thread.
    private val filter = object : Filter() {
        override fun performFiltering(constraint: CharSequence): FilterResults {
            val files = search(constraint.toString())
            return FilterResults().apply {
                values = files
                count = files.size
            }
        }

        override fun publishResults(constraint: CharSequence, results: FilterResults) {
            if (parent == null || query != constraint.toString()) return
            @Suppress("UNCHECKED_CAST")
            bind(results.values as List<File>)
        }
    }
    private val field = ideSearch("按文件名搜索") { value ->
        query = value
        if (value.isBlank()) {
            bind(recent)
        } else {
            matches = emptyList()
            rows.notifyDataSetChanged()
            caption.text = "正在查找…"
            filter.filter(value)
        }
    }

    init {
        setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 32))
        setOnClickListener { dismiss() }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, ideDp(12), Material3Tokens.OutlineVariant)
            elevation = ideDp(6).toFloat()
            setPadding(ideDp(10), ideDp(8), ideDp(10), ideDp(10))
        }
        val bar = ideRow()
        bar.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(ideIcon(R.drawable.ic_close_24, "关闭快速打开", dismiss),
            LinearLayout.LayoutParams(ideDp(44), ideDp(44)))
        content.addView(bar, LinearLayout.LayoutParams(-1, -2))
        caption.setPaddingRelative(ideDp(10), ideDp(8), ideDp(10), ideDp(8))
        content.addView(caption, LinearLayout.LayoutParams(-1, -2))
        list.adapter = rows
        list.divider = null
        list.setOnItemClickListener { _, _, position, _ -> open(matches[position]) }
        content.addView(list, LinearLayout.LayoutParams(-1, -2))
        addView(content, LayoutParams(-1, -2, Gravity.TOP))
        val input = requireNotNull(field.editText)
        input.imeOptions = EditorInfo.IME_ACTION_GO
        input.setOnEditorActionListener { _, _, _ ->
            matches.getOrNull(active)?.let(open)
            true
        }
        input.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN || matches.isEmpty()) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> open(matches[active])
                KeyEvent.KEYCODE_DPAD_DOWN -> move(1)
                KeyEvent.KEYCODE_DPAD_UP -> move(-1)
                else -> return@setOnKeyListener false
            }
            true
        }
        bind(recent)
    }

    fun focusInput() {
        field.editText?.requestFocus()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val horizontal = maxOf(ideDp(8), (w - ideDp(600)) / 2)
        val top = minOf(h / 10, ideDp(46))
        setPadding(horizontal, top, horizontal, maxOf(ideDp(8), h - top - ideDp(440)))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun bind(files: List<File>) {
        matches = files
        active = 0
        caption.text = when {
            query.isBlank() -> "已打开的编辑器"
            files.isEmpty() -> "未找到文件"
            else -> "文件 · ${files.size}"
        }
        rows.notifyDataSetChanged()
        list.setSelection(0)
    }

    private fun move(step: Int) {
        active = (active + step + matches.size) % matches.size
        rows.notifyDataSetChanged()
        list.setSelection(active)
    }
}
