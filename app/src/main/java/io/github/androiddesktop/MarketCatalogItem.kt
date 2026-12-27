package io.github.androiddesktop

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.roundToInt

/** Droid-ify AppListScreen.AppItem dimensions, with inline details for managed windows. */
internal class MarketCatalogItem(
    context: Context,
    val manifest: AppManifest,
    icon: Drawable,
    expanded: Boolean,
    private val onExpansion: (Boolean) -> Unit,
) : LinearLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    val details = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(16))
        background = M3.surface(M3.SurfaceContainerLow, dp(16))
    }
    val header = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(80)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        isFocusable = true
        background = M3.ripple(android.graphics.Color.TRANSPARENT, dp(12))
    }

    init {
        orientation = VERTICAL
        header.addView(ImageView(context).apply {
            setImageDrawable(icon)
            background = M3.surface(M3.SurfaceContainerLow, dp(8))
            clipToOutline = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(56), dp(56)))
        val labels = LinearLayout(context).apply { orientation = VERTICAL }
        val title = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        title.addView(TextView(context).apply {
            text = manifest.name
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            setTextColor(M3.OnSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, -2, 1f))
        title.addView(TextView(context).apply {
            text = manifest.version
            maxWidth = dp(96)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelMedium)
            setTextColor(M3.Outline)
            gravity = Gravity.CENTER
            background = M3.surface(M3.Background, dp(8))
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }, LayoutParams(-2, -2))
        labels.addView(title, LayoutParams(-1, -2))
        if (manifest.description.isNotBlank()) labels.addView(TextView(context).apply {
            text = manifest.description
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(M3.OnSurfaceVariant)
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        header.addView(labels, LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        addView(header, LayoutParams(-1, -2))
        addView(details, LayoutParams(-1, -2))
        setExpanded(expanded)
        header.setOnClickListener {
            val show = details.visibility != View.VISIBLE
            if (!AppMotion.reducedMotion(context)) {
                android.transition.TransitionManager.beginDelayedTransition(
                    this, android.transition.AutoTransition().apply {
                        duration = 200
                        interpolator = MotionTokens.EaseOut
                    },
                )
            }
            setExpanded(show)
            onExpansion(show)
        }
    }

    fun setExpanded(show: Boolean) {
        details.visibility = if (show) View.VISIBLE else View.GONE
        ViewCompat.setStateDescription(header, context.getString(
            if (show) R.string.market_collapse_details else R.string.market_expand_details))
    }
}
