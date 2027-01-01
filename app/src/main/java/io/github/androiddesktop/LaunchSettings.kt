package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import java.util.Locale

internal fun DesktopSettingsPanel.addLaunchSettings(
    parent: LinearLayout,
    initial: LaunchMotion,
    refresh: () -> Unit,
) {
    var motion = initial
    fun save(next: LaunchMotion) {
        motion = next
        update { copy(launchMotion = next) }
    }
    parent.addView(sectionHeader(ui("窗口打开动画")))
    parent.addView(choiceRow(ui("应用启动曲线"), LaunchPreset.entries, motion.preset,
        { ui(it.title) }, default = LaunchPreset.Original,
        description = ui("仅影响应用启动，不改变关闭、最小化和恢复动画。")) { preset ->
        save(motion.copy(preset = preset, durationMs = preset.milliseconds))
        refresh()
    })
    if (motion.preset == LaunchPreset.Original) return
    val graph = LaunchGraph(context, motion)
    parent.addView(graph, LinearLayout.LayoutParams(-1, (132 * resources.displayMetrics.density).toInt()))
    parent.addView(actionRow(ui("预览启动动画"),
        ui(if (motion.preset == LaunchPreset.Launcher) "主色为尺寸和纵向位移，辅色为横向位移" else "横轴为时间，纵轴为动画进度"),
        R.drawable.ic_open_24, graph::play))
    fun commit(next: LaunchMotion) {
        save(next)
        graph.show(next)
    }
    parent.addView(sliderRow(ui("打开时长"), motion.durationMs, 100, 1000, " ms",
        default = motion.preset.milliseconds, preview = { graph.show(motion.copy(durationMs = it)) }) {
        commit(motion.copy(durationMs = it))
    })
    if (motion.preset != LaunchPreset.Custom) return
    fun coordinate(label: String, value: Int, default: Int, change: LaunchMotion.(Int) -> LaunchMotion) {
        parent.addView(sliderRow(label, value, 0, 100, "", default = default,
            formatValue = { String.format(Locale.ROOT, "%.2f", it / 100f) },
            preview = { graph.show(motion.change(it)) }) { commit(motion.change(it)) })
    }
    coordinate("X1", motion.x1, 20) { copy(x1 = it) }
    coordinate("Y1", motion.y1, 0) { copy(y1 = it) }
    coordinate("X2", motion.x2, 0) { copy(x2 = it) }
    coordinate("Y2", motion.y2, 100) { copy(y2 = it) }
}

private class LaunchGraph(context: Context, initial: LaunchMotion) : View(context) {
    private val unit = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private var timing = requireNotNull(initial.timing())
    private var progress = 1f
    private var animation: ValueAnimator? = null

    fun show(value: LaunchMotion) {
        animation?.cancel()
        timing = requireNotNull(value.timing())
        progress = 1f
        invalidate()
    }

    fun play() {
        animation?.cancel()
        if (AppMotion.reducedMotion(context)) {
            progress = 1f
            invalidate()
            return
        }
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = timing.ms
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedFraction
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val start = 18f * unit
        val bottom = height - 12f * unit
        val w = width * .56f - start
        val h = bottom - 12f * unit
        stroke.style = Paint.Style.STROKE
        stroke.color = ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 36)
        stroke.strokeWidth = unit
        for (i in 0..4) {
            val y = bottom - h * i / 4
            canvas.drawLine(start, y, start + w, y, stroke)
        }
        fun trace(curve: android.animation.TimeInterpolator, color: Int) {
            path.rewind()
            path.moveTo(start, bottom)
            for (i in 1..120) {
                val time = i / 120f
                path.lineTo(start + time * w, bottom - h * curve.getInterpolation(time))
            }
            stroke.color = color
            stroke.strokeWidth = unit * 2
            canvas.drawPath(path, stroke)
            canvas.drawCircle(start + w * progress, bottom - h * curve.getInterpolation(progress), unit * 3, stroke)
        }
        if (timing.main !== timing.horizontal) trace(timing.horizontal, Material3Tokens.OnSurfaceVariant)
        trace(timing.main, Material3Tokens.Primary)
        val t = timing.main.getInterpolation(progress)
        val x = width * (.65f + .15f * timing.horizontal.getInterpolation(progress))
        val y = bottom - h * (.12f + .38f * t)
        val dx = 9 * unit + (width * .15f - 9 * unit) * t
        val dy = 9 * unit + (h * .42f - 9 * unit) * t
        stroke.style = Paint.Style.FILL
        val radius = unit * (9 - 7 * t)
        canvas.drawRoundRect(x - dx, y - dy, x + dx, y + dy, radius, radius, stroke)
    }
}
