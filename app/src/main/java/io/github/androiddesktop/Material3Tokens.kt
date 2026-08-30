package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors

/**
 * Material 3 semantic bridge for the remaining classic-View desktop shell.
 *
 * The values are initialized with stable fallbacks so non-Activity objects remain safe, then rebound
 * from the current Material 3 theme after DynamicColors is applied. Business surfaces therefore use
 * the same semantic color roles as Material Components instead of maintaining a parallel dark theme.
 */
object Material3Tokens {
    @Volatile var Background: Int = 0xFF101418.toInt()
        private set
    @Volatile var Surface: Int = 0xFF191C20.toInt()
        private set
    @Volatile var SurfaceContainer: Int = 0xFF1F2329.toInt()
        private set
    @Volatile var SurfaceContainerHigh: Int = 0xFF2A2F36.toInt()
        private set
    @Volatile var Primary: Int = 0xFF9DCAFF.toInt()
        private set
    @Volatile var PrimaryContainer: Int = 0xFF174A75.toInt()
        private set
    @Volatile var SecondaryContainer: Int = 0xFF39485A.toInt()
        private set
    @Volatile var TertiaryContainer: Int = 0xFF553F5D.toInt()
        private set
    @Volatile var Outline: Int = 0xFF8A929C.toInt()
        private set
    @Volatile var OnSurface: Int = 0xFFE2E2E9.toInt()
        private set
    @Volatile var OnSurfaceVariant: Int = 0xFFC4C7CF.toInt()
        private set
    @Volatile var Warning: Int = 0xFFFFDAD6.toInt()
        private set

    fun bind(context: Context) {
        val themedSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, Surface)
        val themedOnSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, OnSurface)
        Background = MaterialColors.getColor(context, android.R.attr.colorBackground, Background)
        Surface = themedSurface
        OnSurface = themedOnSurface
        OnSurfaceVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, OnSurfaceVariant)
        Primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Primary)
        PrimaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimaryContainer, PrimaryContainer)
        SecondaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, SecondaryContainer)
        TertiaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorTertiaryContainer, TertiaryContainer)
        Outline = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, Outline)
        Warning = MaterialColors.getColor(context, com.google.android.material.R.attr.colorErrorContainer, Warning)

        // Material 3 surface containers are tonal elevations. Derive them from the active semantic
        // surface/on-surface pair so dynamic color, light mode and dark mode remain coherent even on
        // classic Views that do not expose the newer surface-container attrs directly.
        SurfaceContainer = ColorUtils.blendARGB(themedSurface, themedOnSurface, 0.08f)
        SurfaceContainerHigh = ColorUtils.blendARGB(themedSurface, themedOnSurface, 0.12f)
    }

    fun surface(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusDp.toFloat()
            if (strokeColor != null) setStroke(strokeDp, strokeColor)
        }

    fun ripple(baseColor: Int, radiusDp: Int): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(Primary, 48)),
        surface(baseColor, radiusDp),
        null,
    )

    fun TextView.titleStyle(sizeSp: Float = 22f) {
        setTextColor(OnSurface)
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    fun TextView.bodyStyle(sizeSp: Float = 13f) {
        setTextColor(OnSurfaceVariant)
        textSize = sizeSp
        includeFontPadding = true
    }

    fun View.card(radiusDp: Int = 24, color: Int = SurfaceContainer) {
        background = surface(color, radiusDp, ColorUtils.setAlphaComponent(Outline, 48), 1)
        elevation = 6f
    }
}
