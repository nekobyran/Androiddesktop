package io.github.androiddesktop.files

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.checkbox.MaterialCheckBox
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R

/** Add desktop-specific columns and actions after loading the original DocumentsUI row. */
internal fun LayoutInflater.documentRow(parent: ViewGroup, grid: Boolean): View {
    val layout = if (grid) R.layout.files_ui_item_doc_grid_m3 else R.layout.files_ui_item_doc_list_m3
    val row = inflate(layout, parent, false)
    // The platform rows request touch-mode focus. Consume the first tap as a click instead.
    row.isFocusableInTouchMode = false
    val res = row.resources
    row.findViewById<View>(R.id.icon_profile_badge).visibility = View.GONE
    val menu = row.findViewById<FrameLayout>(R.id.preview_icon)
    val action = menu.getChildAt(menu.childCount - 1) as ImageView
    action.setImageResource(R.drawable.ic_browser_more_24)
    action.imageTintList = ColorStateList.valueOf(if (grid) M3.OnPrimaryContainer else M3.OnSurfaceVariant)
    menu.foreground = M3.ripple(Color.TRANSPARENT, res.getDimensionPixelSize(R.dimen.list_item_preview_icon_size) / 2)

    if (grid) {
        menu.getChildAt(0).backgroundTintList = ColorStateList.valueOf(M3.PrimaryContainer)
        row.findViewById<TextView>(R.id.details).maxWidth = res.getDimensionPixelSize(R.dimen.grid_item_nameplate_width) / 2
    } else {
        val line = row as LinearLayout
        val captions = line.findViewById<TextView>(android.R.id.title).parent as LinearLayout
        (captions.layoutParams as LinearLayout.LayoutParams).weight = 2.5f
        val columns = inflate(R.layout.files_ui_detail_columns, line, false)
        line.addView(columns, line.indexOfChild(menu))
        line.findViewById<ImageView>(R.id.icon_mime).layoutParams.apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
        if (Build.VERSION.SDK_INT < 26) {
            val padding = res.getDimensionPixelSize(R.dimen.list_item_padding_vertical)
            line.setPaddingRelative(line.paddingStart, padding, line.paddingEnd, padding)
        }
    }

    val checkBox = MaterialCheckBox(row.context).apply {
        id = R.id.files_ui_check
        isClickable = false
        isFocusable = false
        minimumWidth = 0
        minimumHeight = 0
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    val container = row.findViewById<FrameLayout>(if (grid) R.id.thumbnail else R.id.icon_wrapper)
    val edge = res.getDimensionPixelSize(R.dimen.list_item_icon_size)
    val position = if (grid) Gravity.TOP or Gravity.START else Gravity.CENTER
    container.addView(checkBox, FrameLayout.LayoutParams(edge, edge, position))
    return row
}
