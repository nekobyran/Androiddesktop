package io.github.androiddesktop

import java.io.DataInputStream
import kotlin.math.min

/** Times are in milliseconds. All splines come from the same Qt sampler as settings. */
internal class LockMotion(input: DataInputStream, private val spin: SettingsCurve, private val morph: SettingsCurve) {
    val reveal = SettingsCurve(input)
    val fadeOut = SettingsCurve(input)
    val clockTravel = SettingsCurve(input)
    val authTravel = SettingsCurve(input)
    val clockFade = SettingsCurve(input)
    val authFade = SettingsCurve(input)
    private val turn = SettingsCurve(input)
    private val normal = SettingsCurve(input)
    private val large = SettingsCurve(input)
    private val decel = SettingsCurve(input)
    private val small = SettingsCurve(input)

    fun SettingsCurve.at(ms: Long) = sample(ms.coerceIn(0L, duration).toFloat() / duration)

    data class Frame(
        val blur: Double, val scale: Double, val angle: Double, val progress: Double,
        val iconAngle: Double, val iconAlpha: Double, val contentAlpha: Double, val contentScale: Double,
        val opacity: Double,
    )

    fun enter(ms: Long): Frame {
        val stage = ms - spin.duration
        return Frame(large.at(ms), spin.at(ms), 180 + 180 * turn.at(ms), morph.at(stage),
            180 + 180 * decel.at(stage), 1 - normal.at(stage), normal.at(stage), morph.at(stage), 1.0)
    }

    fun exit(ms: Long, initial: Frame = enter(850)): Frame = Frame(
        initial.blur * (1 - large.at(ms)), initial.scale, initial.angle, initial.progress * (1 - morph.at(ms)),
        initial.iconAngle + (360 - initial.iconAngle) * decel.at(ms),
        initial.iconAlpha + (1 - initial.iconAlpha) * large.at(ms),
        initial.contentAlpha * (1 - small.at(ms)), initial.contentScale * (1 - morph.at(ms)),
        1 - normal.at(ms - large.duration - small.duration))

    companion object {
        fun scale(width: Float, height: Float) =
            minOf(1.0, (width - 48.0) / 360, height / 720.0).coerceAtLeast(0.0).toFloat()
        fun clockSize(width: Float, height: Float) = minOf(width * .19, height * .24, 240.0).toFloat()
        fun panelHeight(width: Float, height: Float): Float =
            if (width >= height) min(height * .7f, (width - 32) * 9 / 16).coerceAtLeast(1f)
            else (height * .8f).coerceAtLeast(1f)
    }
}
