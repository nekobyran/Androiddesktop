package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.TypedValue
import android.view.PointerIcon
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.RadioButton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 尺寸与交互参照 ech678/Nyxuri 31d080c 的 ThemePage 和 MiniMaterialWaveLine。 */
internal class NyxuriThemePreview(
    context: Context,
    mode: DesktopThemeMode,
    onSelected: (DesktopThemeMode) -> Unit,
) : LinearLayout(context) {
    private var choice = mode
    private val light = PreviewCard(context, dark = false)
    private val dark = PreviewCard(context, dark = true)

    init {
        val density = resources.displayMetrics.density
        orientation = HORIZONTAL
        setPadding(0, (8 * density).roundToInt(), 0, 0)
        addView(light, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(dark, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = (12 * density).roundToInt()
        })
        fun choose(value: DesktopThemeMode) {
            choice = value
            showChoice(resources.configuration)
            onSelected(value)
        }
        light.setOnClickListener { choose(DesktopThemeMode.Light) }
        dark.setOnClickListener { choose(DesktopThemeMode.Dark) }
        showChoice(resources.configuration)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        showChoice(newConfig)
    }

    private fun showChoice(config: Configuration) {
        val night = when (choice) {
            DesktopThemeMode.System -> config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            DesktopThemeMode.Light -> false
            DesktopThemeMode.Dark -> true
        }
        light.select(!night)
        dark.select(night)
    }

    private class PreviewCard(context: Context, private val dark: Boolean) : View(context) {
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        }
        private val title = if (dark) context.desktopText("深色") else context.desktopText("浅色")
        private val check = requireNotNull(context.getDrawable(R.drawable.ic_check_24)).mutate().apply {
            setBounds(-8, -8, 8, 8)
        }
        private val lastSegment = Path()
        private val wave = Wave()
        private var unit = density
        private var paneWidth = 0f
        private var first = 0f
        private var middle = 0f
        private var visibleToUser = false
        private val flow = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { invalidate() }
        }

        init {
            contentDescription = title
            isFocusable = true
            pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_HAND)
        }

        fun select(active: Boolean) {
            isSelected = active
            if (active) check.setTint(Material3Tokens.OnPrimary)
            updateFlow()
            invalidate()
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = RadioButton::class.java.name
            info.isCheckable = true
            info.isChecked = isSelected
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            visibleToUser = isVisible
            updateFlow()
        }

        private fun updateFlow() {
            if (visibleToUser && isSelected && !AppMotion.reducedMotion(context)) {
                if (!flow.isStarted) flow.start()
            } else {
                flow.cancel()
            }
        }

        override fun setPressed(pressed: Boolean) {
            if (isPressed == pressed) return
            super.setPressed(pressed)
            animate().cancel()
            if (AppMotion.reducedMotion(context)) {
                scaleX = 1f
                scaleY = 1f
                return
            }
            val scale = if (pressed) 0.985f else 1f
            animate().scaleX(scale).scaleY(scale).setDuration(MotionTokens.PressMs)
                .setInterpolator { sin(it * PI / 2).toFloat() }.start()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = resolveSize((288 * density).roundToInt(), widthMeasureSpec)
            // 保留两列。窄到第二条示意文字不足 58dp 时，等比缩小图形，标签独立排版。
            unit = minOf(density, w / 196f)
            val footer = maxOf(33 * density, label.descent() - label.ascent() + 6 * density)
            setMeasuredDimension(w, resolveSize((147 * unit + footer).roundToInt(), heightMeasureSpec))
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (w == 0) return
            paneWidth = w / unit - 20
            val groupWidth = paneWidth - 26
            first = (groupWidth * 0.315f).roundToInt().toFloat()
            middle = (groupWidth * 0.34f).roundToInt().toFloat()
            lastSegment.rewind()
            lastSegment.addRoundRect(
                first + middle + 6, 0f, groupWidth, 33f,
                floatArrayOf(0f, 0f, 16.5f, 16.5f, 16.5f, 16.5f, 0f, 0f), Path.Direction.CW,
            )
            wave.resize(paneWidth - 36)
        }

        override fun onDraw(canvas: Canvas) {
            val accent = Material3Tokens.Primary
            fill.color = if (isSelected) accent else Material3Tokens.SurfaceContainerLow
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 13 * unit, 13 * unit, fill)
            label.color = if (isSelected) Material3Tokens.OnPrimary else Material3Tokens.OnSurfaceVariant
            val baseline = (height + 147 * unit - label.descent() - label.ascent()) / 2
            canvas.drawText(title, width / 2f, baseline, label)

            canvas.save()
            canvas.scale(unit, unit)
            canvas.translate(10f, 10f)
            fill.color = if (dark) 0xFF302D32.toInt() else 0xFFFBF7F8.toInt()
            canvas.drawRoundRect(0f, 0f, paneWidth, 133f, 8f, 8f, fill)
            fill.color = if (dark) 0xE68A838C.toInt() else 0xEBDEDDE1.toInt()
            canvas.drawCircle(38f, 35f, 23f, fill)
            fill.color = if (dark) 0xD9948B92.toInt() else 0xFFDEDBDF.toInt()
            canvas.drawRoundRect(72f, 16f, minOf(226f, paneWidth - 20), 34f, 5f, 5f, fill)
            fill.color = if (dark) 0xF2776F75.toInt() else 0xFFD3D0D5.toInt()
            canvas.drawRoundRect(72f, 42f, minOf(196f, paneWidth - 46), 58f, 5f, 5f, fill)

            val ink = if (isSelected) accent else if (dark) 0xFF8A858E.toInt() else 0xFFCCC8CD.toInt()
            val track = if (dark) 0x6B6D6870 else 0x8AD7D3D8.toInt()
            wave.draw(canvas, ink, track, if (flow.isRunning) flow.animatedFraction else 0f)

            canvas.translate(13f, 92f)
            val segment = if (dark) 0xD15F5961.toInt() else 0xD1E1DEE2.toInt()
            fill.color = if (isSelected) accent else segment
            canvas.drawRoundRect(0f, 0f, first, 33f, 16.5f, 16.5f, fill)
            fill.color = segment
            canvas.drawRoundRect(first + 3, 0f, first + middle + 3, 33f, 5f, 5f, fill)
            canvas.drawPath(lastSegment, fill)
            if (isSelected) {
                canvas.translate(first / 2, 16.5f)
                check.draw(canvas)
            }
            canvas.restore()
        }
    }

    /** 18dp 高，4.2 个周期。只在尺寸变化时拟合正弦曲线，滚动时平移一个波长。 */
    private class Wave {
        private val path = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 3.96f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val half = paint.strokeWidth / 2
        private var width = 0f
        private var end = 0f
        private var period = 0f

        fun resize(length: Float) {
            width = length
            val finish = length * 0.72
            val wavelength = (finish - 1.98) / 4.2
            end = finish.toFloat()
            period = wavelength.toFloat()
            // MiniMaterialWaveLine exports SVG coordinates to two decimal places in pane space.
            fun svg(value: Double) = (kotlin.math.round(value * 100) / 100).toFloat()
            fun angle(x: Double) = x / wavelength * PI * 2
            fun ordinate(x: Double) = 9.0 + 2.88 * sin(angle(x))
            fun slope(x: Double) = 2.88 * cos(angle(x)) * (2 * PI / wavelength)
            val interval = maxOf(4.0, length / 24.0)
            path.rewind()
            var x = -1.98
            path.moveTo(svg(x), svg(ordinate(x)))
            while (x < finish + wavelength) {
                val next = minOf(x + interval, finish + wavelength)
                val arm = (next - x) / 3
                path.cubicTo(
                    svg(x + arm), svg(ordinate(x) + slope(x) * arm),
                    svg(next - arm), svg(ordinate(next) - slope(next) * arm),
                    svg(next), svg(ordinate(next)),
                )
                x = next
            }
        }

        fun draw(canvas: Canvas, ink: Int, track: Int, phase: Float) {
            canvas.save()
            canvas.translate(18f, 75f)
            paint.style = Paint.Style.FILL
            paint.color = track
            canvas.drawRoundRect(end + 2.4f * paint.strokeWidth - half, -half, width, half, half, half, paint)
            paint.color = ink
            canvas.drawCircle(width - half, 0f, half * 0.8f, paint)
            canvas.clipRect(0f, -9f, end + half, 9f)
            canvas.translate(half - phase * period, -9f)
            paint.style = Paint.Style.STROKE
            canvas.drawPath(path, paint)
            canvas.restore()
        }
    }
}
