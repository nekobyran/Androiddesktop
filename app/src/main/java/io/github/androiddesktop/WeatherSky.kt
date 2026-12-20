package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

internal data class WeatherScene(val kind: String, val night: Boolean, val windy: Boolean) {
    val interval = if (windy || kind in listOf("rain", "storm", "snow")) 33L else 66L

    companion object {
        fun from(report: WeatherReport): WeatherScene {
            val type = when (report.code) {
                in 95..Int.MAX_VALUE -> "storm"
                in 71..77, 85, 86 -> "snow"
                in 51..67, in 80..82 -> "rain"
                0 -> "clear"
                1, 2 -> "partly"
                else -> "overcast"
            }
            val wind = type in listOf("clear", "partly", "overcast") &&
                maxOf(report.windKmh, report.gustKmh ?: 0.0) / 3.6 >= 8.0
            return WeatherScene(if (wind) "overcast" else type, report.isDay == false, wind)
        }
    }

    // Nyxuri 31d080c, WeatherBackground scene color stops and particle tints.
    fun colors(): IntArray = when (kind + if (night) "_night" else "_day") {
        "clear_day" -> intArrayOf(0x7fc5e5, 0xdde7ec, 0xf7fbfd, 0xfff6cd, 0xf0efed, 0xe0dfdd, 0xcecdcb, 0xfff2c0)
        "clear_night" -> intArrayOf(0x45578f, 0x8ca0d8, 0xc0cbef, 0xe8edff, 0xeef2fb, 0xd7dce8, 0xc4cad8, 0xeef2ff)
        "partly_day" -> intArrayOf(0x7fc5e5, 0xdde7ec, 0xf7fbfd, 0xfff6cd, 0xf0efed, 0xe0dfdd, 0xcecdcb, 0xfff2c0)
        "partly_night" -> intArrayOf(0x45578f, 0x8ca0d8, 0xc0cbef, 0xe8edff, 0xeef2fb, 0xd7dce8, 0xc4cad8, 0xeef2ff)
        "overcast_day" -> intArrayOf(0x9aadb9, 0xc8d2d8, 0xeef3f5, 0xf7fafb, 0xecebea, 0xdddcd9, 0xcbc9c6, 0xeaf0f5)
        "overcast_night" -> intArrayOf(0x53657a, 0x8a9bad, 0xc1ccd4, 0xe7edf1, 0xdde2eb, 0xc3c8d2, 0xaeb4c0, 0xdae6f4)
        "rain_day" -> intArrayOf(0xa5b7d2, 0xced8e4, 0xedf2f7, 0xf6f9fd, 0xecebea, 0xdddcd9, 0xcbc9c6, 0xd8ecff)
        "rain_night" -> intArrayOf(0x4a617d, 0x879cb7, 0xbcc9d9, 0xe3ebf4, 0xdde2eb, 0xc3c8d2, 0xaeb4c0, 0xcee5ff)
        "snow_day" -> intArrayOf(0xa5bdd5, 0xd1dfe9, 0xf7fbfd, 0xffffff, 0xf2f2f1, 0xe4e3e1, 0xd3d2d0, 0xffffff)
        "snow_night" -> intArrayOf(0x566d91, 0x9ab0cb, 0xd1dce8, 0xf0f5fa, 0xedf1f8, 0xd5dae4, 0xc4ccd8, 0xffffff)
        "storm_day" -> intArrayOf(0x78879a, 0xadb8c9, 0xdbe1ea, 0xf5f7fc, 0x9fa4ad, 0x8b8e98, 0x7b7988, 0xd7e8ff)
        "storm_night" -> intArrayOf(0x49516f, 0x8790b0, 0xc0c6da, 0xe9ecf8, 0x8f949d, 0x7d8089, 0x6d6c79, 0xd3dfff)
        else -> error("Unknown weather scene $kind")
    }.apply { for (i in indices) this[i] = this[i] or Color.BLACK }
}

internal class WeatherSky(context: Context) : View(context) {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var scene: WeatherScene? = null
    private var colors = intArrayOf()
    private var sky: Shader? = null
    private var glow: Shader? = null
    private var start = 0L
    private var progress = 0f
    private var motion = false

    fun display(report: WeatherReport) {
        scene = WeatherScene.from(report)
        colors = scene!!.colors()
        start = SystemClock.uptimeMillis()
        motion = !AppMotion.reducedMotion(context)
        visibility = VISIBLE
        gradients()
        invalidate()
    }

    fun scrollOffset(y: Int) {
        val next = (y / (340f * density)).coerceIn(0f, 1f)
        if (next != progress) {
            progress = next
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = gradients()

    private fun gradients() {
        if (width == 0 || height == 0 || colors.isEmpty()) return
        sky = LinearGradient(0f, 0f, 0f, height.toFloat(), colors.copyOf(3),
            floatArrayOf(0f, .54f, 1f), Shader.TileMode.CLAMP)
        glow = RadialGradient(width * .72f, height * .18f, width * .56f,
            colors[3], colors[3] and 0xffffff, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val weather = scene ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        brush.shader = sky
        brush.alpha = ((.96f - .28f * progress) * 255).toInt()
        canvas.drawRect(0f, 0f, w, h, brush)
        brush.shader = glow
        brush.alpha = ((.2f - .08f * progress) * 255).toInt()
        canvas.drawRect(0f, 0f, w, h, brush)
        brush.shader = null
        val running = motion && isShown && windowVisibility == VISIBLE &&
            (android.os.Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled())
        val seconds = if (running) (SystemClock.uptimeMillis() - start) / 1000f else 0f
        val opacity = .92f - .34f * progress
        if (weather.kind != "clear") {
            for (i in 0..5) {
                val phase = i * .37f + seconds * (if (weather.windy) .055f else .009f)
                val x = ((phase % 1f) * 1.9f - .45f) * w
                val y = (.08f + .078f * i) * h
                brush.color = colors[4 + i % 3]
                brush.alpha = (opacity * if (weather.kind == "partly") 39 else 80).toInt()
                canvas.drawOval(x - .44f*w, y - .07f*h, x + .44f*w, y + .07f*h, brush)
            }
        }
        brush.color = colors[7]
        brush.strokeWidth = density
        val snow = weather.kind == "snow"
        val rain = weather.kind == "rain" || weather.kind == "storm"
        val count = when {
            weather.windy -> 3
            snow -> 24
            rain -> 64
            weather.night -> 36
            else -> 0
        }
        for (i in 0 until count) {
            val x = (i * .618034f + .03f) % 1f
            val y = (i * .415f + .06f) % 1f
            brush.alpha = (opacity * 146).toInt()
            when {
                rain -> {
                    val drop = (y + seconds * (.73f + x * .41f)) % 1f
                    val left = ((1f + x - drop * .12f) % 1f) * w
                    canvas.drawLine(left, drop*h, left - 2*density, drop*h + 13*density, brush)
                }
                snow -> canvas.drawCircle(x*w + sin(seconds+i)*12*density,
                    ((y + seconds*(.047f + x*.04f)) % 1f)*h, (1f+x*2)*density, brush)
                weather.windy -> {
                    val left = ((x + seconds*.23f) % 1f)*w
                    val top = (y + .06f*sin(seconds*2+i))*h
                    canvas.drawOval(left, top, left+11*density, top+5*density, brush)
                }
                else -> {
                    brush.alpha = ((.5f + .4f*cos(seconds+i))*opacity*255).toInt()
                    canvas.drawCircle(x*w, y*h*.55f, density, brush)
                }
            }
        }
        if (running && (count > 0 || weather.kind != "clear")) postInvalidateDelayed(weather.interval)
    }
}
