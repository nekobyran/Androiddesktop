// SPDX-License-Identifier: Apache-2.0
package eightbitlab.com.blurview

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.ln

internal enum class GlassScope { Global, Dock, TopBar, BottomBar }

// Integer ticks are also the persisted representation. Percentages are displayed
// as 0..100 and converted to fractions only for the renderer.
internal enum class GlassDial(
    val label: String,
    val initial: Int,
    private val ticks: IntRange = 0..100,
    private val digits: Int = 0,
    val unit: String = "%",
) {
    Thickness("折射厚度", 2000, 100..8000, 2, " dp"),
    Factor("折射率", 140, 100..400, 2, ""),
    Distance("折射距离", 50, 0..200, 3, ""),
    Dispersion("色散", 700, 0..5000, 2, ""),
    Red("红色", 255, 0..255, unit = ""),
    Green("绿色", 255, 0..255, unit = ""),
    Blue("蓝色", 255, 0..255, unit = ""),
    Tint("着色强度", 0),
    Blur("液态模糊半径", 1, 1..200, unit = " px"),
    BlurEdge("模糊折射边缘", 1, 0..1, unit = ""),
    Angle("高光角度", 0, -18000..18000, 2, "°"),
    Glare("高光强度", 9000, 0..12000, 2),
    GlareRange("高光范围", 2000, 0..10000, 2, ""),
    GlareHardness("高光硬度", 2000, 0..10000, 2),
    Convergence("高光汇聚", 5000, 0..10000, 2),
    Opposite("对侧高光", 8000, 0..10000, 2),
    Fresnel("菲涅耳强度", 2000, 0..10000, 2),
    FresnelRange("菲涅耳范围", 3000, 0..10000, 2, ""),
    FresnelHardness("菲涅耳硬度", 2000, 0..10000, 2),
    DarkEdge("暗边强度", 30),
    Width("暗边宽度", 10, 0..100, 1, " dp"),
    Range("暗边范围", 75),
    Fade("暗边渐隐", 67),
    Softness("暗边柔度", 0, 0..50, 1, " dp"),
    Lighting("暗边光照", 25),
    Shadow("阴影强度", 1500, 0..10000, 2),
    Expand("阴影扩展", 2500, 200..10000, 2, " dp"),
    ShiftX("阴影水平偏移", 0, -200..200, 1, " dp"),
    ShiftY("阴影垂直偏移", -100, -200..200, 1, " dp");

    val minimum get() = ticks.first
    val maximum get() = ticks.last
    private val precision = Math.pow(10.0, digits.toDouble())
    fun format(value: Int) = "%.${digits}f".format(value / precision) + unit
    fun key(scope: GlassScope) = scope.name + "." + name
    fun read(prefs: SharedPreferences, scope: GlassScope): Int =
        prefs.getInt(key(scope), initial).coerceIn(ticks)

    fun normalized(value: Int): Float {
        val factor = when {
            unit == "%" -> precision * 100
            this in Red..Blue -> 255.0
            else -> precision
        }
        return (value / factor).toFloat()
    }
}

internal object StudioProfile {
    const val OVERRIDE = "override"
    val visible = mutableSetOf<StudioTexture>()

    fun prefs(context: Context): SharedPreferences {
        val mode = io.github.androiddesktop.DesktopCustomizationStore(context).displayMode()
        return io.github.androiddesktop.modePreferences(context, "androiddesktop.lume.studio", mode)
    }

    fun switchMode(context: Context) {
        val current = prefs(context)
        visible.toList().forEach { it.bindMode(current) }
    }

    fun preview(scope: GlassScope, dial: GlassDial, value: Int) {
        for (surface in visible) surface.preview(scope, dial, value)
    }

    fun controls(
        prefs: SharedPreferences, component: GlassScope, dial: GlassDial? = null, preview: Int = 0,
    ): Map<String, FloatArray> {
        val source = if (!prefs.getBoolean(OVERRIDE, true)) component else GlassScope.Global
        val values = FloatArray(GlassDial.entries.size) { index ->
            val input = GlassDial.entries[index]
            input.normalized(if (input == dial) preview else input.read(prefs, source))
        }
        fun group(first: GlassDial) = values.copyOfRange(first.ordinal, first.ordinal + 4)
        val shadow = group(GlassDial.Shadow)
        shadow[2] *= -1f
        shadow[3] *= -1f
        val cutoff = 0.00367f
        val amplitude = shadow[0] * 0.6f
        val padding = if (amplitude > cutoff) {
            val offset = maxOf(abs(shadow[2]), abs(shadow[3]))
            minOf(160f, offset + ln(amplitude / cutoff) * shadow[1])
        } else 0f
        val light = group(GlassDial.Angle)
        light[0] = Math.toRadians(light[0].toDouble()).toFloat()
        val filter = group(GlassDial.Blur)
        filter[2] = padding
        filter[3] = padding / 3f
        val rim = group(GlassDial.Fade)
        rim[3] = if (component == GlassScope.Dock) 1f else 0f
        return mapOf(
            "shadowControl" to shadow,
            "blurControl" to filter,
            "glareControl" to light,
            "glareControl2" to group(GlassDial.Convergence),
            "edgeControl" to group(GlassDial.FresnelHardness),
            "edgeControl2" to rim,
            "glassControl" to group(GlassDial.Thickness),
            "tintControl" to group(GlassDial.Red),
        )
    }
}
