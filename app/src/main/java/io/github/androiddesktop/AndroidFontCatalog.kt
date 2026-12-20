package io.github.androiddesktop

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.graphics.fonts.SystemFonts
import androidx.annotation.RequiresApi
import kotlin.math.abs

/** Font files exposed by Android, never private font paths supplied by preferences. */
@RequiresApi(29)
internal object AndroidFontCatalog {
    private val styleSuffix = Regex("-(Regular|Italic|Bold|Light|Medium|Thin|Black|ExtraBold|SemiBold|ExtraLight|Variable|Condensed)(Italic)?$")
    private val wordBoundary = Regex("(?<=[a-z])(?=[A-Z])")
    private val families by lazy {
        SystemFonts.getAvailableFonts().asSequence().mapNotNull { font ->
            val file = font.file ?: return@mapNotNull null
            val base = file.nameWithoutExtension.replace(styleSuffix, "")
                .replace(wordBoundary, " ").replace('_', ' ').trim()
            if (base.isBlank() || base.startsWith('.') || base.contains("Material Symbols", true) ||
                base.contains("Emoji", true) || base.contains("Last Resort", true)) return@mapNotNull null
            val name = if (file.extension.equals("ttc", true) || font.ttcIndex != 0)
                "$base · ${font.ttcIndex + 1}" else base
            name to font
        }.groupBy({ it.first }, { it.second })
    }

    val names: Set<String> get() = families.keys

    fun face(name: String, weight: Int, italic: Boolean): Typeface {
        val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
        val best = families.getValue(name).minBy {
            abs(it.style.weight - weight) + if (it.style.slant == slant) 0 else 1000
        }
        return Typeface.CustomFallbackBuilder(FontFamily.Builder(best).build())
            .setSystemFallback("sans-serif")
            .setStyle(FontStyle(weight, slant))
            .build()
    }
}
