package io.github.androiddesktop

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.os.Build
import android.widget.TextView
import java.util.concurrent.ConcurrentHashMap

/**
 * DMS 顶栏与弹层统一字体入口：随包 Inter 变量字体。
 * 未覆盖字符（如 CJK）由系统字体回退绘制。
 */
internal object DmsTypography {
    private const val FONT_PATH = "dms/InterVariable.ttf"

    @Volatile
    private var defaultTypeface: Typeface? = null
    private val weightCache = ConcurrentHashMap<Int, Typeface>()

    fun apply(view: TextView, weight: Int = 400) {
        view.typeface = typeface(view.context, weight)
    }

    private fun typeface(context: Context, weight: Int): Typeface {
        val assets = context.applicationContext.assets
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return weightCache.getOrPut(weight) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val family = FontFamily.Builder(
                        Font.Builder(assets, FONT_PATH)
                            .setFontVariationSettings("'wght' $weight")
                            .build()
                    ).build()
                    // 未覆盖字符（如 CJK）交给系统字体回退绘制
                    Typeface.CustomFallbackBuilder(family).setSystemFallback("sans-serif").build()
                } else {
                    Typeface.Builder(assets, FONT_PATH)
                        .setFontVariationSettings("'wght' $weight")
                        .build()
                }
            }
        }
        val base = default(assets)
        return if (weight >= 600) Typeface.create(base, Typeface.BOLD) else base
    }

    private fun default(assets: AssetManager): Typeface =
        defaultTypeface ?: Typeface.createFromAsset(assets, FONT_PATH).also { defaultTypeface = it }
}
