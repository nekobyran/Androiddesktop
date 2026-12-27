package io.github.androiddesktop

import android.content.SharedPreferences
import android.os.Build
import android.view.View
import android.widget.LinearLayout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.roundToInt

enum class PaperEffect(val key: String, val label: String) {
    Random("random", "随机"), None("none", "无转场"), Fade("fade", "淡入淡出"),
    Wipe("wipe", "擦除"), Disc("disc", "圆形展开"), Stripes("stripes", "条纹"),
    Iris("iris bloom", "光圈绽放"), Pixelate("pixelate", "像素化"), Portal("portal", "传送门");

    companion object {
        val available get() = entries
        val pool = entries.filterNot { it == None || it == Random }
    }
}

enum class PaperEasing(val key: String, val label: String) {
    Linear("linear", "线性"), Quad("quad", "二次"), Cubic("cubic", "三次"),
    Quart("quart", "四次"), Quint("quint", "五次"), Sine("sine", "正弦"),
    Expo("expo", "指数"), Circ("circ", "圆弧"), Bezier("customBezier", "贝塞尔曲线");

    fun sample(context: android.content.Context, t: Double): Double {
        if (t == 0.0 && (this == Sine || this == Circ)) return -0.0
        if (t <= 0.0 || t >= 1.0 || this == Linear) return t
        if (this == Sine) return (1.0 - cos(PI * t)) / 2
        if (this == Bezier) return SettingsCurves.load(context).wallpaper.sample(t.toFloat())
        val x = 2 * minOf(t, 1 - t)
        val value = when (this) {
            Circ -> 1 - sqrt(1 - x * x)
            Expo -> if (t < 0.5) 2.0.pow(10 * (x - 1)) - 0.001
                else 2.0.pow(10 * (x - 1)) * 1.0005 - 0.001
            Quad -> x * x
            Cubic -> x * x * x
            Quart -> x.pow(4)
            Quint -> x.pow(5)
            else -> error("Unhandled curve")
        }
        return if (t < 0.5) value / 2 else 1 - value / 2
    }
}

data class WallpaperTransitions(
    val effect: PaperEffect = PaperEffect.Fade,
    val easing: PaperEasing = PaperEasing.Sine,
    val included: Set<PaperEffect> = PaperEffect.pool.toSet(),
    val curve: WallpaperBezier = WallpaperBezier.Default,
) {
    fun progress(context: android.content.Context, t: Double): Double =
        if (easing == PaperEasing.Bezier && curve != WallpaperBezier.Default) curve.valueAt(t)
        else easing.sample(context, t)

    fun pick(): PaperEffect = when {
        effect == PaperEffect.Random -> included.ifEmpty { PaperEffect.pool }.random()
        else -> effect
    }

    internal fun save(editor: SharedPreferences.Editor) = editor
        .putString("wallpaper_transition", effect.key)
        .putString("wallpaper_easing", easing.key)
        .putString("wallpaper_bezier", curve.encode())
        .putStringSet("wallpaper_included", included.map { it.key }.toSet())

    companion object {
        internal fun load(prefs: SharedPreferences): WallpaperTransitions {
            val included = prefs.getStringSet("wallpaper_included", null).orEmpty()
            return WallpaperTransitions(
                PaperEffect.entries.firstOrNull { it.key == prefs.getString("wallpaper_transition", null) } ?: PaperEffect.Fade,
                PaperEasing.entries.firstOrNull { it.key == prefs.getString("wallpaper_easing", null) } ?: PaperEasing.Sine,
                PaperEffect.pool.filter { it.key in included }.ifEmpty { PaperEffect.pool }.toSet(),
                WallpaperBezier.parse(prefs.getString("wallpaper_bezier", null)) ?: WallpaperBezier.Default,
            )
        }
    }
}

internal fun wallpaperBlend(
    incoming: android.widget.ImageView,
    outgoing: android.widget.ImageView,
    config: WallpaperTransitions,
    effect: PaperEffect,
    durationMs: Int,
    settings: WallpaperRenderSettings,
    geometry: WallpaperGeometry? = null,
): android.animation.ValueAnimator {
    val spatial = effect != PaperEffect.Fade && effect != PaperEffect.None
    val shader = if (Build.VERSION.SDK_INT >= 33 && spatial && incoming.isHardwareAccelerated)
        WallpaperMask(incoming, outgoing, effect, settings, geometry ?: WallpaperGeometry()) else null
    val layer = incoming as? WallpaperImageView
    val useCanvas = spatial || (effect == PaperEffect.Fade && Build.VERSION.SDK_INT < 33)
    val mask = if (layer != null && shader == null && useCanvas)
        CanvasWallpaperMask(layer, effect, geometry ?: WallpaperGeometry()) else null
    layer?.canvasMask = mask
    return android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = durationMs.toLong()
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener {
            val elapsed = kotlin.math.round(it.animatedFraction.toDouble() * durationMs)
            val p = config.progress(incoming.context, elapsed / durationMs).toFloat()
            if (Build.VERSION.SDK_INT >= 33 && shader != null) {
                shader.render(p)
                incoming.alpha = 1f
            } else if (mask != null) {
                mask.render(p)
            } else {
                // View alpha is truncated when converted to the 8-bit surface opacity.
                incoming.alpha = (p * 255f).roundToInt() / 255f
            }
        }
    }
}

internal fun LinearLayout.transitionRows(
    config: WallpaperTransitions,
    row: () -> PreferenceRow,
    reset: (String, Boolean, () -> Unit) -> View,
    dialogs: DesktopMaterialDialogHost,
    duration: () -> Int,
    overviewRandom: Boolean,
    change: (Boolean, WallpaperTransitions.() -> WallpaperTransitions) -> Unit,
) {
    fun text(label: String) = context.desktopText(label)
    effectRows("壁纸转场", config.effect, row, reset) { next ->
        change(!overviewRandom && (next == PaperEffect.Random || config.effect == PaperEffect.Random)) {
            copy(effect = next)
        }
    }
    if (config.effect == PaperEffect.Random || overviewRandom) {
        for (item in PaperEffect.pool) {
            addView(row().toggle(reset, text(item.label), null, item in config.included, true) { button ->
                button.setOnCheckedChangeListener { _, enabled ->
                    val items = if (enabled) config.included + item else config.included - item
                    change(true) { copy(included = items.ifEmpty { PaperEffect.pool.toSet() }) }
                }
            })
        }
    }
    addView(row().apply {
        orientation = LinearLayout.VERTICAL
        addView(WallpaperCurveEditor(context, config, dialogs, duration,
            setMode = { mode -> change(true) { copy(easing = mode) } },
            save = { shape -> change(false) { copy(curve = shape) } }
        ), LinearLayout.LayoutParams(-1, -2))
    })
}
