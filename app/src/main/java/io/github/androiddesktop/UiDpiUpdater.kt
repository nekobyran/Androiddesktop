package io.github.androiddesktop

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

/** Reflows existing controls while retaining live WebViews, directory views and display sessions. */
object UiDpiUpdater {
    fun update(root: View, previous: DisplayMetrics, current: DisplayMetrics, fixedGeometry: List<View> = emptyList()) {
        val ratio = current.density / previous.density
        fun px(value: Int) = if (value > 0) (value * ratio).roundToInt() else value
        fun drawable(value: android.graphics.drawable.Drawable?) {
            when (value) {
                is GradientDrawable -> value.cornerRadius *= ratio
                is LayerDrawable -> for (index in 0 until value.numberOfLayers) drawable(value.getDrawable(index))
            }
        }
        fun walk(view: View) {
            val fixed = view in fixedGeometry || view is BorderlessDesktopWindow
            view.layoutParams?.let { params ->
                if (!fixed) {
                    params.width = px(params.width); params.height = px(params.height)
                    if (params is ViewGroup.MarginLayoutParams) {
                        params.setMargins(px(params.leftMargin), px(params.topMargin), px(params.rightMargin), px(params.bottomMargin))
                    }
                    view.layoutParams = params
                }
            }
            view.setPadding(px(view.paddingLeft), px(view.paddingTop), px(view.paddingRight), px(view.paddingBottom))
            view.minimumWidth = px(view.minimumWidth); view.minimumHeight = px(view.minimumHeight)
            drawable(view.background)
            if (view is TextView) {
                val sp = if (Build.VERSION.SDK_INT >= 34) TypedValue.deriveDimension(TypedValue.COMPLEX_UNIT_SP, view.textSize, previous)
                    else view.textSize / previous.scaledDensity
                view.setTextSize(
                    TypedValue.COMPLEX_UNIT_PX,
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, current),
                )
                view.compoundDrawablePadding = px(view.compoundDrawablePadding)
            }
            if (view is MaterialButton) {
                if (view.cornerRadius >= 0) view.cornerRadius = px(view.cornerRadius)
                view.iconSize = px(view.iconSize); view.iconPadding = px(view.iconPadding)
                view.insetTop = px(view.insetTop); view.insetBottom = px(view.insetBottom)
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
        walk(root)
        root.dispatchConfigurationChanged(root.context.resources.configuration)
        root.requestLayout()
    }
}
