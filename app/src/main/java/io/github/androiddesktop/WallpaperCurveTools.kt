package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.roundToInt

/** The five controls share one timeline. A reversal starts at each control's current position. */
internal class WallpaperCurveTools(
    context: Context,
    private val control: (String, Int, () -> Unit) -> LinearLayout,
    manual: () -> Unit,
    flip: () -> Unit,
    reverse: () -> Unit,
    playback: () -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun px(dp: Float) = (density * dp).roundToInt()
    private val motion = SettingsCurves.load(context).spatial
    // Keep the bottom-right anchor fixed while the leading edges cross subpixels.
    private val shape = object : Drawable() {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = M3.Primary }
        var side = 0f
        var radius = 0f
        override fun draw(canvas: Canvas) {
            val right = bounds.right.toFloat()
            val bottom = bounds.bottom.toFloat()
            canvas.drawRoundRect(right - side, bottom - side, right, bottom, radius, radius, paint)
        }
        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }
        override fun setColorFilter(filter: ColorFilter?) {
            paint.colorFilter = filter
            invalidateSelf()
        }
        @Deprecated("Android no longer uses opacity hints")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    private var expanded = false
    private var animator: ValueAnimator? = null
    private val progress = DoubleArray(5)
    private val start = DoubleArray(5)
    private val main = control("展开工具", R.drawable.ic_add_24) { toggle() }
    private val actions = listOf(
        pill("手动输入", "手动输入", R.drawable.ic_edit_note_24, manual),
        pill("翻转曲线", "翻转", R.drawable.ic_swap_vert_24, flip),
        pill("反向播放", "倒放", R.drawable.ic_keyboard_double_arrow_left_24, reverse),
        pill("播放曲线", "播放", R.drawable.ic_play_arrow_24, playback),
    )
    val play get() = actions.last()

    private fun pill(description: String, label: String, icon: Int, click: () -> Unit) =
        control(description, icon, click).apply {
            background = M3.ripple(M3.PrimaryContainer, px(25f))
            addView(TextView(context).apply {
                text = context.desktopText(label)
                textSize = 13f
                setTextColor(M3.OnPrimaryContainer)
                isSingleLine = true
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
        }

    init {
        clipChildren = false
        for ((i, view) in actions.withIndex()) {
            addView(view, LayoutParams(px(50f), px(50f), Gravity.END or Gravity.BOTTOM).apply {
                bottomMargin = px(58f + 54f * i)
            })
        }
        main.background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(M3.OnPrimary, 48)),
            shape, null)
        (main.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(M3.OnPrimary)
        addView(main, LayoutParams(px(72f), px(72f), Gravity.END or Gravity.BOTTOM))
        drawControls()
    }

    fun toggle() {
        animator?.cancel()
        expanded = !expanded
        main.contentDescription = context.desktopText(if (expanded) "收起工具" else "展开工具")
        androidx.appcompat.widget.TooltipCompat.setTooltipText(main, main.contentDescription)
        progress.copyInto(start)
        val total = motion.duration + if (expanded) 54 else 36
        if (AppMotion.reducedMotion(context)) {
            seek(total)
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total
            interpolator = LinearInterpolator()
            addUpdateListener { seek(it.currentPlayTime) }
            start()
        }
    }

    internal fun seek(ms: Long) {
        val target = if (expanded) 1.0 else 0.0
        for (i in progress.indices) {
            val delay = when {
                i == 0 -> 0
                expanded -> (i - 1) * 18
                else -> (4 - i) * 12
            }
            val t = (ms - delay).coerceIn(0L, motion.duration).toFloat() / motion.duration
            progress[i] = start[i] + (target - start[i]) * motion.sample(t)
        }
        drawControls()
    }

    private fun drawControls() {
        val p = progress[0]
        shape.side = ((72 - 22 * p) * density).toFloat()
        shape.radius = minOf(shape.side / 2, ((18 + 7 * p) * density).toFloat())
        shape.invalidateSelf()
        val side = kotlin.math.ceil(shape.side).toInt()
        main.layoutParams.width = side
        main.layoutParams.height = side
        main.getChildAt(0).apply {
            rotation = (45 * p).toFloat()
            layoutParams.width = px((28 - 5 * p).toFloat())
            layoutParams.height = layoutParams.width
            translationX = (side - shape.side) / 2
            translationY = translationX
            requestLayout()
        }
        actions.forEachIndexed { i, view ->
            val f = progress[i + 1].toFloat()
            val label = view.getChildAt(1) as TextView
            val width = px(50f) + ((px(10f) + label.paint.measureText(label.text.toString())) * f).roundToInt()
            view.layoutParams.width = width
            view.pivotX = width.toFloat()
            view.scaleX = (.72 + .28 * progress[i + 1]).toFloat()
            view.scaleY = view.scaleX
            view.alpha = (1.5f * f).coerceIn(0f, 1f)
            view.isEnabled = expanded && f > .8f
            view.visibility = if (f <= 0) View.INVISIBLE else View.VISIBLE
            view.requestLayout()
        }
    }

    fun updatePlayback(playing: Boolean) {
        (play.getChildAt(1) as TextView).text = context.desktopText(if (playing) "暂停" else "播放")
        drawControls()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
