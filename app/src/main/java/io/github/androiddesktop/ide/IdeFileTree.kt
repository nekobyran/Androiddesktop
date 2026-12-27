package io.github.androiddesktop.ide

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.File

internal class IdeFileTree(context: Context, private val activate: (File) -> Unit) : RecyclerView(context) {
    data class Node(
        val file: File,
        val depth: Int,
        val icon: Int,
        val selected: Boolean = false,
        val expanded: Boolean? = null,
    )

    private var rows = emptyList<Node>()
    private var theme: IdeDesktopTheme? = null

    fun bindTheme(palette: IdeDesktopTheme?) {
        if (theme === palette) return
        theme = palette
        val edge = if (theme == null) ideDp(8) else 0
        setPadding(edge, ideDp(4), edge, ideDp(8))
        files.notifyItemRangeChanged(0, rows.size, "touchSize")
    }
    private val motion = itemAnimator?.apply {
        addDuration = DesktopCapsuleControls.TRANSITION_MS
        removeDuration = DesktopCapsuleControls.COLLAPSE_MS
        moveDuration = DesktopCapsuleControls.TRANSITION_MS
        changeDuration = DesktopCapsuleControls.TRANSITION_MS
    }

    private class FileHolder(row: LinearLayout) : RecyclerView.ViewHolder(row) {
        val icon = ImageView(row.context)
        val text = row.ideLabel("", 14f)

        init {
            row.layoutParams = RecyclerView.LayoutParams(-1, -2)
            row.addView(icon, LinearLayout.LayoutParams(-2, -2))
            row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private inner class Files : Adapter<FileHolder>() {
        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FileHolder {
            val holder = FileHolder(parent.ideRow())
            holder.itemView.apply {
                isFocusable = true
                setOnClickListener {
                    val index = holder.bindingAdapterPosition
                    if (index != NO_POSITION) activate(rows[index].file)
                }
                DesktopCapsuleControls.installPressFeedback(this)
            }
            holder.text.apply {
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPaddingRelative(0, ideDp(4), ideDp(10), ideDp(4))
            }
            return holder
        }

        override fun onBindViewHolder(holder: FileHolder, position: Int) {
            val row = rows[position]
            val mobile = theme == null
            val color = if (row.selected) Material3Tokens.OnSecondaryContainer
                else theme?.get("sideBar.foreground") ?: Material3Tokens.OnSurface
            holder.itemView.apply {
                minimumHeight = ideDp(if (mobile) 56 else 22)
                setPaddingRelative(ideDp((if (mobile) 10 else 12) * row.depth + if (mobile) 0 else 8), 0, 0, 0)
                isSelected = row.selected
                background = Material3Tokens.ripple(
                    if (row.selected) Material3Tokens.SecondaryContainer else Color.TRANSPARENT, if (mobile) ideDp(14) else 0
                )
                contentDescription = when (row.expanded) {
                    true -> "收起 ${row.file.name}"
                    false -> "展开 ${row.file.name}"
                    null -> row.file.name
                }
            }
            val size = ideDp(if (mobile) 24 else 16)
            val inset = ideDp(if (mobile) 10 else 5)
            holder.icon.setPaddingRelative(inset, 0, inset, 0)
            holder.icon.layoutParams = LinearLayout.LayoutParams(size + 2 * inset, size)
            holder.icon.setImageResource(row.icon)
            holder.icon.imageTintList = ColorStateList.valueOf(when {
                row.selected -> color
                row.expanded != null -> Material3Tokens.Primary
                else -> Material3Tokens.OnSurfaceVariant
            })
            holder.text.apply {
                val padding = if (mobile) ideDp(4) else 0
                setPaddingRelative(0, padding, ideDp(10), padding)
                textSize = if (mobile) 16f else 13f
                text = row.file.name
                setTextColor(color)
                typeface = if (row.selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }
    }

    private val files = Files()

    init {
        layoutManager = LinearLayoutManager(context)
        adapter = files
        setPadding(ideDp(8), ideDp(4), ideDp(8), ideDp(8))
        clipToPadding = false
    }

    fun bind(next: List<Node>) {
        val old = rows
        if (old == next) return
        val changes = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(oldIndex: Int, newIndex: Int) =
                old[oldIndex].file == next[newIndex].file
            override fun areContentsTheSame(oldIndex: Int, newIndex: Int) = old[oldIndex] == next[newIndex]
        }, false)
        itemAnimator = if (isShown && isAttachedToWindow && !AppMotion.reducedMotion(context)) motion else null
        rows = next
        changes.dispatchUpdatesTo(files)
        val selected = next.indexOfFirst { it.selected }
        if (selected >= 0 && old.firstOrNull { it.selected }?.file != next[selected].file) {
            scrollToPosition(selected)
        }
    }
}
