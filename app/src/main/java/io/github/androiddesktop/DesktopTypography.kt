package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.WeakHashMap

internal enum class DesktopFontRole(
    val key: String, val label: String, val description: String, val initial: String,
) {
    Ui("ui", "界面字体", "常规标题、正文和控件", "Noto Sans"),
    Mono("mono", "等宽字体", "命令、路径和技术信息", "JetBrains Mono"),
    Numeric("numeric", "数字字体", "时间、百分比和系统数值", "JetBrains Mono"),
    Expressive("expressive", "表现字体", "天气等视觉组件", "Google Sans Flex"),
}

data class DesktopFonts(
    val families: Map<String, String> = emptyMap(),
    val hinting: String = "default",
    val weight: String = "regular",
) {
    internal fun family(role: DesktopFontRole) = families[role.key] ?: role.initial

    internal fun change(role: DesktopFontRole, family: String): DesktopFonts = copy(
        families = if (family == role.initial) families - role.key else families + (role.key to family),
    )

    internal fun write(edit: SharedPreferences.Editor): SharedPreferences.Editor {
        for (role in DesktopFontRole.entries) {
            edit.putString("font_${role.key}", families[role.key])
        }
        return edit.putString("font_hinting", hinting).putString("font_ui_weight", weight)
    }

    companion object {
        internal fun read(prefs: SharedPreferences): DesktopFonts {
            val families = buildMap {
                for (role in DesktopFontRole.entries) {
                    val family = prefs.getString("font_${role.key}", null)
                    if (family != null && family != role.initial && DesktopTypography.available(family)) {
                        put(role.key, family)
                    }
                }
            }
            return DesktopFonts(families, prefs.getString("font_hinting", null) ?: "default",
                prefs.getString("font_ui_weight", null) ?: "regular")
        }
    }
}

/** Only desktop-owned text participates. No change to app documents or terminal character cells. */
internal object DesktopTypography {
    private val assets = mapOf(
        "Noto Sans" to "fonts/NotoSans.ttf",
        "JetBrains Mono" to "fonts/JetBrainsMono.ttf",
        "Google Sans Flex" to "fonts/GoogleSansFlex.ttf",
        "Inter" to "dms/InterVariable.ttf",
    )
    private val system = mapOf(
        "Android Sans" to "sans-serif", "Android Serif" to "serif",
        "Android Mono" to "monospace", "Android Condensed" to "sans-serif-condensed",
    )
    val builtIns = assets.keys + system.keys
    val options by lazy {
        if (Build.VERSION.SDK_INT >= 29) (builtIns + AndroidFontCatalog.names).sorted()
        else builtIns.sorted()
    }

    fun available(family: String) = family in builtIns || family in options
    private data class Binding(val role: DesktopFontRole, val weight: Int, val hinting: Int, val italic: Boolean)
    private val views = WeakHashMap<TextView, Binding>()
    private val faces = mutableMapOf<Triple<String, Int, Boolean>, Typeface>()
    private var config = DesktopFonts()

    fun uiFace(context: Context) = face(context, config.family(DesktopFontRole.Ui),
        if (config.weight == "medium") 500 else 400)

    fun configure(next: DesktopFonts) {
        if (config == next) return
        config = next
        views.entries.map { it.key to it.value }.forEach { (view, binding) -> apply(view, binding) }
    }

    fun face(context: Context, family: String, weight: Int, italic: Boolean = false): Typeface {
        return faces.getOrPut(Triple(family, weight, italic)) {
            val path = assets[family]
            val base = when {
                family == "Inter" -> DmsTypography.inter(context, weight)
                family in system -> Typeface.create(system.getValue(family), Typeface.NORMAL)
                path == null && Build.VERSION.SDK_INT >= 29 ->
                    return@getOrPut AndroidFontCatalog.face(family, weight, italic)
                path == null -> error("Unknown desktop font $family")
                Build.VERSION.SDK_INT >= 26 -> Typeface.Builder(context.assets, path)
                    .setFontVariationSettings("'wght' $weight")
                    .setWeight(weight)
                    .setFallback("sans-serif")
                    .build()
                else -> Typeface.createFromAsset(context.assets, path)
            }
            if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, weight, italic)
            else Typeface.create(base, (if (weight >= 600) Typeface.BOLD else Typeface.NORMAL) or
                (if (italic) Typeface.ITALIC else Typeface.NORMAL))
        }
    }

    fun bind(view: TextView, role: DesktopFontRole = DesktopFontRole.Ui, weight: Int = 400) {
        val previous = views[view]
        val binding = Binding(role, weight, previous?.hinting ?: view.paint.hinting,
            previous?.italic ?: (view.typeface?.isItalic == true))
        views[view] = binding
        apply(view, binding)
    }

    fun bindSettings(view: View) {
        when (view) {
            is TextView -> if (view !in views) {
                val face = view.typeface
                val weight = if (Build.VERSION.SDK_INT >= 28) face?.weight ?: 400
                    else if (face?.isBold == true) 700 else 400
                bind(view, weight = weight)
            }
            is ViewGroup -> for (i in 0 until view.childCount) bindSettings(view.getChildAt(i))
        }
    }

    private fun apply(view: TextView, binding: Binding) {
        val weight = if (binding.role == DesktopFontRole.Ui && binding.weight == 400 && config.weight == "medium")
            500 else binding.weight
        val hint = when (config.hinting) {
            "none" -> Paint.HINTING_OFF
            "enabled" -> Paint.HINTING_ON
            else -> binding.hinting
        }
        val face = face(view.context, config.family(binding.role), weight, binding.italic)
        if (view.typeface != face) view.typeface = face
        if (view.paint.hinting != hint) {
            view.paint.hinting = hint
            view.requestLayout()
            view.invalidate()
        }
    }
}
