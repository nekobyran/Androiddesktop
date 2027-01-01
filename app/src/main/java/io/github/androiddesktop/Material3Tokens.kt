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
    var surfaces = PanelAppearance()

    internal val ComposerGradient = intArrayOf(
            0xff18b58b.toInt(), 0xff39c8ef.toInt(), 0xff8067ff.toInt(),
            0xfff05baf.toInt(), 0xffffab45.toInt(), 0xff83d445.toInt(), 0xff18b58b.toInt(),
        )

    fun stylePanel(drawable: GradientDrawable, style: PanelAppearance = surfaces) {
        val fill = if (style.contrast < 10) {
            ColorUtils.blendARGB(Surface, SurfaceContainer, style.contrast / 10f)
        } else {
            ColorUtils.blendARGB(SurfaceContainer, SurfaceContainerHighest, (style.contrast - 10) / 90f)
        }
        drawable.setColor(fill)
        if (style.borders) drawable.setStroke(1, ColorUtils.setAlphaComponent(Outline, (style.borderOpacity * 255 + 50) / 100))
    }
    const val ElevationLevel0Dp = 0
    const val ElevationLevel1Dp = 1
    const val ElevationLevel2Dp = 3
    const val ElevationLevel3Dp = 6
    const val ElevationLevel4Dp = 8
    const val ElevationLevel5Dp = 12

    /** 数据包注入的强调色（ARGB）；为 null 时完全走 Material 动态色。 */
    @Volatile private var packAccentArgb: Int? = null


        @Volatile var Background: Int = 0xFF1C1B1F.toInt()
        private set
    @Volatile var Surface: Int = 0xFF1C1B1F.toInt()
        private set
    @Volatile var SurfaceContainerLowest: Int = 0xFF0F0D13.toInt()
        private set
    @Volatile var SurfaceContainerLow: Int = 0xFF1D1B20.toInt()
        private set
    @Volatile var SurfaceContainer: Int = 0xFF211F26.toInt()
        private set
    @Volatile var SurfaceContainerHigh: Int = 0xFF2B2930.toInt()
        private set
    @Volatile var SurfaceContainerHighest: Int = 0xFF36343B.toInt()
        private set
    @Volatile var Primary: Int = 0xFFD0BCFF.toInt()
        private set
    @Volatile var OnPrimary: Int = 0xFF381E72.toInt()
        private set
    @Volatile var PrimaryContainer: Int = 0xFF4F378B.toInt()
        private set
    @Volatile var OnPrimaryContainer: Int = 0xFFEADDFF.toInt()
        private set
    @Volatile var SecondaryContainer: Int = 0xFF4A4458.toInt()
        private set
    @Volatile var OnSecondaryContainer: Int = 0xFFE8DEF8.toInt()
        private set
    @Volatile var TertiaryContainer: Int = 0xFF633B48.toInt()
        private set
    @Volatile var OnTertiaryContainer: Int = 0xFFFFD8E4.toInt()
        private set
    @Volatile var Outline: Int = 0xFF938F99.toInt()
        private set
    @Volatile var OutlineVariant: Int = 0xFF49454F.toInt()
        private set
    @Volatile var OnSurface: Int = 0xFFE6E1E5.toInt()
        private set
    @Volatile var OnSurfaceVariant: Int = 0xFFCAC4D0.toInt()
        private set
    @Volatile var Error: Int = 0xFFF2B8B5.toInt()
        private set
    @Volatile var Warning: Int = 0xFFF9DEDC.toInt()
        private set


    private var density = android.content.res.Resources.getSystem().displayMetrics.density

    fun bind(context: Context) {
        density = context.resources.displayMetrics.density
        Background = MaterialColors.getColor(context, android.R.attr.colorBackground, Background)
        Surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, Surface)
        SurfaceContainerLowest = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerLowest, SurfaceContainerLowest)
        SurfaceContainerLow = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow, SurfaceContainerLow)
        SurfaceContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainer, SurfaceContainer)
        SurfaceContainerHigh = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, SurfaceContainerHigh)
        SurfaceContainerHighest = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest, SurfaceContainerHighest)
        OnSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, OnSurface)
        OnSurfaceVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, OnSurfaceVariant)
        Primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Primary)
        OnPrimary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimary, OnPrimary)
        PrimaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimaryContainer, PrimaryContainer)
        OnPrimaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer, OnPrimaryContainer)
        SecondaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, SecondaryContainer)
        OnSecondaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSecondaryContainer, OnSecondaryContainer)
        TertiaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorTertiaryContainer, TertiaryContainer)
        OnTertiaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnTertiaryContainer, OnTertiaryContainer)
        Outline = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, Outline)
        OutlineVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, OutlineVariant)
        Error = MaterialColors.getColor(context, android.R.attr.colorError, Error)
        Warning = MaterialColors.getColor(context, com.google.android.material.R.attr.colorErrorContainer, Warning)
        applyPackAccentOverrides()
    }

    /**
     * 读取数据包 config/app.json 的可选强调色：顶层 "accentColor" 或 "theme": {"accent": "#RRGGBB"}。
     * 没有数据包、字段缺失或格式错误时返回 null，调用方保持系统动态色。
     */
    fun readPackAccent(context: Context): Int? {
        val config = DataPackUpdater(context).readConfig() ?: return null
        val raw = config.optString("accentColor").trim()
            .ifEmpty { config.optJSONObject("theme")?.optString("accent")?.trim().orEmpty() }
        return parseArgb(raw)
    }

    /** 注入数据包强调色；传 null 表示恢复主题原始色彩。 */
    fun applyPackAccent(argb: Int?) {
        packAccentArgb = argb
        applyPackAccentOverrides()
    }

    /** 用强调色派生 Primary / OnPrimary / PrimaryContainer / OnPrimaryContainer 四个语义角色。 */
    private fun applyPackAccentOverrides() {
        val accent = packAccentArgb ?: return
        Primary = accent
        OnPrimary = if (ColorUtils.calculateLuminance(accent) > 0.5) 0xFF1C1B1F.toInt() else 0xFFFFFFFF.toInt()
        PrimaryContainer = ColorUtils.blendARGB(SurfaceContainerHigh, accent, 0.42f)
        OnPrimaryContainer = ColorUtils.blendARGB(accent, Color.WHITE, 0.78f)
    }

    private fun parseArgb(raw: String): Int? {
        val hex = raw.removePrefix("#").trim()
        return when (hex.length) {
            6 -> runCatching { 0xFF000000.toInt() or hex.toLong(16).toInt() }.getOrNull()
            8 -> runCatching { hex.toLong(16).toInt() }.getOrNull()
            else -> null
        }
    }

    fun surface(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        object : GradientDrawable() {
            private val factor = if (radiusDp == 0) 0f else surfaces.roundness.coerceIn(0, 100) / 100f
            init { cornerRadius = 2 * Material3Tokens.density * factor }

            override fun onBoundsChange(bounds: android.graphics.Rect) {
                super.onBoundsChange(bounds)
                val side = minOf(bounds.width(), bounds.height())
                val unit = Material3Tokens.density
                if (side > 0) cornerRadius = (if (side <= 64 * unit) side / 2f else 2 * unit) * factor
            }
        }.apply {
            setColor(color)
            if (color == SurfaceContainer) stylePanel(this)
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
                elevation = ElevationLevel3Dp.toFloat()

    }
}
