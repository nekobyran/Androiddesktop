package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.animation.LinearInterpolator
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.DataInputStream
import kotlin.math.roundToInt

// Nyxuri StyledSwitch uses 0.75 of the 52 × 32 Material switch. Keep SwitchCompat
// in charge of keyboard, dragging, checked state and accessibility.
internal class SettingsSwitch(context: Context) : MaterialSwitch(context) {
    private val scale = resources.displayMetrics.density * 0.75f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val check = context.getDrawable(R.drawable.ic_settings_check_24)!!.mutate()
    private val motion = SettingsSwitchMotion(context)
    private var ready = false
    var onStateApplied: ((Boolean) -> Unit)? = null

    init {
        fun spacer(width: Int) = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setSize((width * scale).roundToInt(), (32 * scale).roundToInt())
        }
        thumbTintList = null
        trackTintList = null
        thumbIconDrawable = null
        trackDecorationDrawable = null
        thumbDrawable = spacer(32)
        trackDrawable = spacer(52)
        switchMinWidth = (52 * scale).roundToInt()
        minimumWidth = switchMinWidth
        minimumHeight = (32 * scale).roundToInt()
        setPadding(0, 0, 0, 0)
        background = Material3Tokens.ripple(Color.TRANSPARENT, (16 * scale).roundToInt())
        check.setBounds(-9, -9, 9, 9)
        motion.invalidate = { invalidate() }
        ready = true
        updateTarget()
    }

    override fun setChecked(checked: Boolean) {
        super.setChecked(checked)
        if (ready) {
            updateTarget()
            onStateApplied?.invoke(isChecked)
        }
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        if (ready) updateTarget()
    }

    private fun updateTarget() {
        motion.move(isChecked, isPressed, isLaidOut && isShown)
    }

    override fun onDetachedFromWindow() {
        motion.move(isChecked, false, false)
        super.onDetachedFromWindow()
    }

    override fun jumpDrawablesToCurrentState() {
        super.jumpDrawablesToCurrentState()
        if (ready) motion.move(isChecked, isPressed, false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawIndicator(canvas, motion)
    }

    private fun drawIndicator(canvas: Canvas, frame: SettingsSwitchMotion) {
        val save = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        canvas.translate(-26f, -16f)
        val primary = Material3Tokens.Primary
        val outline = Material3Tokens.Outline
        val opacity = if (isEnabled) 1f else 0.38f
        fun mix(a: Int, b: Int) = (a + frame.effect * (b - a)).roundToInt()
        fun tint(off: Int, on: Int) {
            paint.color = Color.argb(
                (255 * opacity).roundToInt(),
                mix(Color.red(off), Color.red(on)),
                mix(Color.green(off), Color.green(on)),
                mix(Color.blue(off), Color.blue(on)),
            )
        }
        tint(outline, primary)
        canvas.drawRoundRect(0f, 0f, 52f, 32f, 16f, 16f, paint)
        tint(Material3Tokens.SurfaceContainerHighest, primary)
        canvas.drawRoundRect(2f, 2f, 50f, 30f, 14f, 14f, paint)
        tint(outline, Material3Tokens.OnPrimary)
        val center = frame.left + frame.diameter / 2
        canvas.translate(if (layoutDirection == LAYOUT_DIRECTION_RTL) 52f - center else center, 16f)
        canvas.drawCircle(0f, 0f, frame.diameter / 2, paint)
        if (frame.effect > 0f) {
            check.setTint(primary)
            check.alpha = (255 * opacity * frame.effect).roundToInt()
            check.draw(canvas)
        }
        canvas.restoreToCount(save)
    }
}

internal class SettingsSwitchMotion(context: Context) {
    private val curves = SwitchCurves.load(context)
    var left = 8f
        private set
    var diameter = 16f
        private set
    var effect = 0f
        private set
    var invalidate: () -> Unit = {}
    private var targetLeft = left
    private var targetDiameter = diameter
    private var targetEffect = effect
    private var startLeft = left
    private var startDiameter = diameter
    private var startEffect = effect
    private var spatial: ValueAnimator? = null
    private var effects: ValueAnimator? = null

    fun move(checked: Boolean, pressed: Boolean, animate: Boolean) {
        val size = if (pressed) 28f else if (checked) 24f else 16f
        val x = (if (checked) 36f else 16f) - size / 2
        val color = if (checked) 1f else 0f
        if (!animate || size != targetDiameter || x != targetLeft) {
            spatial?.cancel()
            startLeft = left
            startDiameter = diameter
            targetLeft = x
            targetDiameter = size
            if (animate) spatial = run(curves.spatial, ::place) else place(1.0)
        }
        if (!animate || color != targetEffect) {
            effects?.cancel()
            startEffect = effect
            targetEffect = color
            if (animate) effects = run(curves.effects, ::recolor) else recolor(1.0)
        }
    }

    private fun place(progress: Double) {
        left = (startLeft + (targetLeft - startLeft) * progress).toFloat()
        diameter = (startDiameter + (targetDiameter - startDiameter) * progress).toFloat()
        invalidate()
    }

    private fun recolor(progress: Double) {
        effect = (startEffect + (targetEffect - startEffect) * progress).toFloat()
        invalidate()
    }

    private fun run(curve: DoubleArray, applyFrame: (Double) -> Unit) =
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = curve.lastIndex.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { applyFrame(curve[(it.animatedFraction * curve.lastIndex).roundToInt()]) }
            start()
        }
}

// Generated by command/longterm/Bake-SettingsMotion.py. Only the UI thread creates views.
private class SwitchCurves(input: DataInputStream) {
    val spatial = DoubleArray(input.readInt() + 1) { input.readDouble() }
    val effects = DoubleArray(input.readInt() + 1) { input.readDouble() }

    companion object {
        private var cached: SwitchCurves? = null

        fun load(context: Context): SwitchCurves = cached ?:
            DataInputStream(context.assets.open("settings-motion.dat").buffered()).use {
                SwitchCurves(it).also { curves -> cached = curves }
            }
    }
}
