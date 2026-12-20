package io.github.androiddesktop

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import kotlin.math.roundToInt

internal object WeatherDetails {
    private val levels = intArrayOf(0, 20, 50, 100, 150, 250)
    private val names = listOf("优", "良", "较差", "不健康", "很不健康", "危险")
    private val palette = intArrayOf(0x00e59b, 0xffc302, 0xff712b, 0xf62a55, 0xc72eaa, 0x9930ff)
    fun level(index: Int) = levels.indexOfLast { index >= it }
    fun description(index: Int) = names[level(index)]
    fun color(index: Int) = palette[level(index)] or android.graphics.Color.BLACK

    private fun score(value: Double?, vararg points: Int): Int? {
        if (value == null || !value.isFinite() || value < 0) return null
        val i = points.indexOfLast { value >= it }
        if (i == points.lastIndex) return (value * levels.last() / points.last()).roundToInt()
        val slope = (levels[i+1] - levels[i]).toDouble() / (points[i+1] - points[i])
        return (levels[i] + slope * (value - points[i])).roundToInt()
    }

    fun index(air: WeatherAir) = listOfNotNull(
        score(air.ozone, 0, 50, 100, 160, 240, 480),
        score(air.no2, 0, 10, 25, 200, 400, 1000),
        score(air.pm10, 0, 15, 45, 80, 160, 400),
        score(air.pm25, 0, 5, 15, 30, 60, 150),
    ).maxOrNull()

    fun visibility(meters: Double?) = when {
        meters == null || !meters.isFinite() || meters < 0 -> "暂无"
        meters >= 16000 -> "非常清晰"
        meters >= 10000 -> "清晰"
        meters >= 6000 -> "能见度良好"
        meters >= 3000 -> "轻霾"
        meters >= 1000 -> "能见度低"
        else -> "浓雾"
    }

    fun direction(degrees: Int) =
        listOf("北", "东北", "东", "东南", "南", "西南", "西", "西北")[(degrees / 45.0).roundToInt().mod(8)]
}

internal class WeatherReveal(private val viewport: ScrollView) {
    private val travel = 120f * viewport.resources.displayMetrics.density
    private val curves by lazy { SettingsCurves.load(viewport.context) }
    private val decel = PathInterpolator(0f, 0f, 0f, 1f)
    private val pending = mutableMapOf<WeatherInstrument, Pair<View, Int>>()
    private val active = mutableMapOf<View, ValueAnimator>()

    fun register(row: View, card: WeatherInstrument, index: Int) {
        if (AppMotion.reducedMotion(viewport.context)) return
        pending[card] = row to index
        card.alpha = 0f
    }

    fun update() {
        val items = pending.iterator()
        while (items.hasNext()) {
            val (card, position) = items.next()
            val (row, index) = position
            if (card.height == 0) continue
            val top = row.top + card.top - viewport.scrollY
            if (top + minOf(travel, card.height.toFloat(), viewport.height.toFloat()) > viewport.height) continue
            items.remove()
            if (top + card.height <= 0 || AppMotion.reducedMotion(viewport.context)) {
                card.alpha = 1f
                continue
            }
            active[card] = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = index * 200L
                duration = maxOf(250L, 500L - index * 50L)
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val t = it.animatedFraction
                    if (t > 0f) card.enter()
                    card.alpha = curves.effects.getInterpolation(t)
                    card.translationY = travel * (1f - curves.defaultSpatial.getInterpolation(t))
                    card.scaleX = 1.025f - .025f * decel.getInterpolation(t)
                    card.scaleY = card.scaleX
                }
                start()
            }
        }
    }

    fun clear() {
        pending.clear()
        active.values.forEach { it.cancel() }
        active.clear()
    }
}
