package io.github.androiddesktop

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip

/** Keep shape, type, disabled state, focus and ripple in the installed Material library. */
internal object BuiltinMaterialActions {
    private fun inflate(context: Context, layout: Int) =
        LayoutInflater.from(context).inflate(layout, null, false) as MaterialButton

    fun tonal(context: Context) = inflate(context, R.layout.builtin_button_tonal)
    fun text(context: Context) = inflate(context, R.layout.builtin_button_text)
    fun outlined(context: Context) = inflate(context, R.layout.builtin_button_outlined)

    fun filterChip(parent: ViewGroup): Chip {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.material_ui_filter_chip, parent, false) as Chip
        view.id = View.generateViewId()
        DesktopCapsuleControls.installPressFeedback(view)
        return view
    }

    fun icon(context: Context, @DrawableRes resource: Int, label: String) =
        inflate(context, R.layout.builtin_button_icon).apply {
            setIconResource(resource)
            contentDescription = label
            TooltipCompat.setTooltipText(this, label)
        }
}
