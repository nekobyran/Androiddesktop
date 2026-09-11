package io.github.androiddesktop

import android.view.Gravity
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.MenuCompat

/**
 * Shared Material 3 action-menu entry point for desktop/context actions.
 *
 * Menu measurement, screen-edge flipping, focus, keyboard handling, ripple/state layers and
 * enter/exit motion stay with AppCompat/Material instead of being recreated with PopupWindow.
 */
object Material3ActionMenu {
    data class Item(
        val id: Int,
        val label: String,
        val groupId: Int = 0,
        @DrawableRes val iconRes: Int? = null,
        val enabled: Boolean = true,
        val onInvoke: () -> Unit,
    )

    fun show(
        anchor: View,
        items: List<Item>,
        gravity: Int = Gravity.END,
    ): PopupMenu {
        require(items.isNotEmpty())
        val popup = PopupMenu(anchor.context, anchor, gravity)
        items.forEachIndexed { order, item ->
            popup.menu.add(item.groupId, item.id, order, item.label).apply {
                isEnabled = item.enabled
                item.iconRes?.let(::setIcon)
            }
        }
        MenuCompat.setGroupDividerEnabled(popup.menu, true)
        popup.setForceShowIcon(items.any { it.iconRes != null })
        popup.setOnMenuItemClickListener { selected ->
            val item = items.firstOrNull { it.id == selected.itemId }
                ?: return@setOnMenuItemClickListener false
            if (!item.enabled) return@setOnMenuItemClickListener false
            item.onInvoke()
            true
        }
        popup.show()
        return popup
    }
}
