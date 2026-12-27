package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.RemoteHostWindows.Window
import kotlin.math.roundToInt

/** FreeRDP rows on narrow screens, RustDesk-style peer cards when two columns fit. */
internal class RemoteWindowCatalog(context: Context, open: (Window) -> Unit) : LinearLayout(context), BuiltinDisplayTarget {
    private var phone = GlobalUiScale.mode(context) == DesktopDisplayMode.Android

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        phone = mode == DesktopDisplayMode.Android
        requestLayout()
    }

    override fun handleMobileBack(): Boolean {
        val input = search.editText ?: return false
        if (input.text.isNullOrEmpty()) return false
        input.text?.clear()
        input.clearFocus()
        return true
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private val grid = GridLayoutManager(context, 1)
    private val adapter = WindowAdapter(open)
    private var offers: List<Window> = emptyList()
    private val search = MaterialSurfaceControls.inputField(context, context.getString(R.string.remote_filter)).apply {
        setStartIconDrawable(R.drawable.ic_search_24)
        endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        requireNotNull(editText).doAfterTextChanged { filter() }
    }
    private val empty = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        orientation = VERTICAL
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_desktop_24)
            imageTintList = ColorStateList.valueOf(M3.OnPrimaryContainer)
            background = M3.surface(M3.PrimaryContainer, dp(28))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }, LayoutParams(dp(80), dp(80)))
    }
    private val message = TextView(context).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        setTextColor(M3.OnSurfaceVariant)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(16), dp(12), dp(8))
    }
    private val list = RecyclerView(context).apply {
        layoutManager = grid
        adapter = this@RemoteWindowCatalog.adapter
        setPadding(dp(8), dp(4), dp(8), dp(12))
        clipToPadding = false
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(M3.Surface)
        addView(TextView(context).apply {
            setText(R.string.remote_window_list)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            setTextColor(M3.OnSurface)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
        }, LayoutParams(-1, dp(56)))
        addView(search, LayoutParams(-1, -2).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
            bottomMargin = dp(8)
        })
        empty.addView(message)
        addView(empty, LayoutParams(-1, 0, 1f))
        addView(list, LayoutParams(-1, 0, 1f))
    }

    fun submit(windows: List<Window>) {
        offers = windows
        search.visibility = if (windows.size > 1 || !search.editText?.text.isNullOrEmpty()) VISIBLE else GONE
        filter()
    }

    private fun filter() {
        val query = search.editText?.text.toString().trim()
        val matches = offers.filter { it.title.contains(query, ignoreCase = true) }
        adapter.bind(matches)
        list.visibility = if (matches.isEmpty()) GONE else VISIBLE
        empty.visibility = if (matches.isEmpty()) VISIBLE else GONE
        message.setText(if (offers.isEmpty()) R.string.remote_empty else R.string.remote_no_matches)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val columns = if (phone) 1 else ((MeasureSpec.getSize(widthMeasureSpec) - dp(16)) / dp(188)).coerceAtLeast(1)
        if (grid.spanCount != columns) {
            val switchLayout = grid.spanCount == 1 || columns == 1
            grid.spanCount = columns
            if (switchLayout) adapter.notifyDataSetChanged()
        }
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val available = h - if (search.visibility == VISIBLE) dp(72) else 0
        empty.getChildAt(0).visibility = if (available >= dp(220)) VISIBLE else GONE
        getChildAt(0).visibility = if (available < dp(150)) GONE else VISIBLE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private inner class WindowAdapter(private val open: (Window) -> Unit) : RecyclerView.Adapter<WindowItem>() {
        private var items: List<Window> = emptyList()
        fun bind(windows: List<Window>) {
            items = windows
            notifyDataSetChanged()
        }
        override fun getItemCount() = items.size
        override fun getItemViewType(position: Int) = if (grid.spanCount == 1) R.layout.remote_ui_bookmark else 0
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): WindowItem =
            if (type == 0) WindowCard(MaterialCardView(context))
            else WindowRow(LayoutInflater.from(context).inflate(type, parent, false))

        override fun onBindViewHolder(holder: WindowItem, position: Int) {
            val window = items[position]
            holder.title.text = window.title
            holder.size.text = context.getString(R.string.remote_window_pixels, window.width, window.height)
            TooltipCompat.setTooltipText(holder.itemView, window.title)
            holder.itemView.setOnClickListener { open(window) }
        }
    }

    private abstract class WindowItem(view: View) : RecyclerView.ViewHolder(view) {
        abstract val title: TextView
        abstract val size: TextView
    }

    private class WindowRow(row: View) : WindowItem(row) {
        override val title: TextView = row.findViewById(R.id.bookmark_text1)
        override val size: TextView = row.findViewById(R.id.bookmark_text2)

        init {
            title.setTextColor(M3.OnSurface)
            title.maxLines = 2
            title.ellipsize = TextUtils.TruncateAt.END
            size.setTextColor(M3.OnSurfaceVariant)
            row.isFocusable = true
            row.findViewById<ImageView>(R.id.bookmark_icon1).apply {
                contentDescription = null
                setImageResource(R.drawable.ic_desktop_24)
                imageTintList = ColorStateList.valueOf(M3.Primary)
                visibility = View.VISIBLE
            }
            row.findViewById<ImageView>(R.id.bookmark_icon2).apply {
                // The window has one action. Use a single focus target for the entire row.
                contentDescription = null
                background = null
                setImageResource(R.drawable.ic_chevron_right_24)
                imageTintList = ColorStateList.valueOf(M3.OnSurfaceVariant)
            }
            AppMotion.installPressFeedback(row)
        }
    }

    private inner class WindowCard(card: MaterialCardView) : WindowItem(card) {
        override val title = TextView(context).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(M3.OnPrimaryContainer)
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        override val size = TextView(context).apply {
            textSize = 14f
            setTextColor(M3.OnSurface)
            gravity = Gravity.CENTER_VERTICAL
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        init {
            val body = LinearLayout(context).apply { orientation = VERTICAL }
            val top = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                orientation = VERTICAL
                setPadding(dp(6), dp(6), dp(6), dp(8))
                setBackgroundColor(M3.PrimaryContainer)
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_desktop_24)
                    imageTintList = ColorStateList.valueOf(M3.OnPrimaryContainer)
                }, LayoutParams(dp(60), dp(60)))
                addView(title, LayoutParams(-1, -2))
            }
            val footer = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                addView(size, LayoutParams(0, -2, 1f))
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_chevron_right_24)
                    imageTintList = ColorStateList.valueOf(M3.OnSurfaceVariant)
                }, LayoutParams(dp(24), dp(24)))
            }
            body.addView(top, LayoutParams(-1, -2))
            body.addView(footer, LayoutParams(-1, -2))
            card.layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }
            card.radius = dp(16).toFloat()
            card.cardElevation = 0f
            card.isFocusable = true
            card.setCardBackgroundColor(M3.SurfaceContainer)
            card.strokeWidth = dp(2)
            card.setStrokeColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_hovered), intArrayOf()),
                intArrayOf(M3.Primary, M3.Primary, android.graphics.Color.TRANSPARENT),
            ))
            card.addView(body)
            AppMotion.installPressFeedback(card)
        }
    }
}
