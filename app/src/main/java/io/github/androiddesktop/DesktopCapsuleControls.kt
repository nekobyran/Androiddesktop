package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.google.android.material.slider.Slider

/**
 * 可复用胶囊控件与动效工具。
 *
 * 设计约束（对照需求 02 / 13 / 14）：
 * - 胶囊按钮：圆角 = 高度的一半，形成两侧全圆的“胶囊”，长宽比接近 3:1，避免正圆与过度药丸。
 * - 胶囊滑块：直接复用 Material [Slider]，只调轨道圆角/高度与拇指尺寸，避免重造已有控件。
 * - 交互动效：按压 100–160ms，展开/收起 150–250ms，统一 ease-out，遵循 Material 3 的缓动语义。
 */
object DesktopCapsuleControls {

    /** 按压反馈时长（ms）。 */
    const val PRESS_MS = 120L

    /** 常规展开过渡时长（ms）。 */
    const val TRANSITION_MS = 220L

    /** 收起过渡时长（ms）：比展开更快，避免离开时拖沓。 */
    const val COLLAPSE_MS = 160L

    /** 按高度取胶囊半径：两侧全圆。 */
    fun radiusPx(heightPx: Int): Float = (heightPx.coerceAtLeast(2)) / 2f

    /**
     * 生成胶囊底：圆角等于高度一半，可选描边。
     * 用于按钮、滑块轨道等需要“胶囊”观感但不需要自定义 View 的场景。
     */
    fun capsuleDrawable(
        color: Int,
        heightPx: Int,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 1,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radiusPx(heightPx)
        if (strokeColor != null) setStroke(strokeWidthPx.coerceAtLeast(1), strokeColor)
    }

    /** 胶囊底 + 主题 ripple 的按压态。 */
    fun capsuleRipple(context: Context, baseColor: Int, heightPx: Int): RippleDrawable {
        val rippleColor = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 48)
        return RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            capsuleDrawable(baseColor, heightPx),
            null,
        )
    }

    /**
     * 胶囊图标按钮。
     *
     * [widthRatio] 默认 3f，得到约 3:1 的胶囊；高度固定为 [heightPx]。
     * [filled] 为 true 时绘制可见胶囊底，false 时只保留透明 ripple（贴合现有顶栏透明底衬）。
     */
    fun capsuleButton(
        context: Context,
        iconRes: Int,
        description: String,
        heightPx: Int,
        contentColor: Int = Material3Tokens.OnSurface,
        widthRatio: Float = 3f,
        filled: Boolean = true,
        onClick: (View) -> Unit,
    ): FrameLayout {
        val widthPx = (heightPx * widthRatio).toInt().coerceAtLeast(heightPx)
        val iconPx = (heightPx * 0.56f).toInt().coerceAtLeast(16)
        return FrameLayout(context).apply {
            contentDescription = description
            isClickable = true
            isFocusable = true
            clipChildren = false
            clipToPadding = false
            background = if (filled) {
                capsuleRipple(
                    context,
                    ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 120),
                    heightPx,
                )
            } else {
                capsuleRipple(context, Color.TRANSPARENT, heightPx)
            }
            minimumWidth = widthPx
            minimumHeight = heightPx
            addView(
                ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(contentColor)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER),
            )
            installPressFeedback(this)
            setOnClickListener(onClick)
        }
    }

    /**
     * 把 Material [Slider] 调成胶囊轨道：
     * 加高轨道并给足圆角（圆角 = 轨道高度 / 2），拇指保持圆形，滑块两端自然成胶囊。
     * 不改变 Slider 的交互与无障碍语义，只调整绘制参数。
     */
    fun styleCapsuleSlider(
        slider: Slider,
        activeColor: Int = Material3Tokens.Primary,
        inactiveColor: Int = ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 66),
        thumbColor: Int = Material3Tokens.Primary,
    ) {
        val trackHeightPx = (10 * slider.resources.displayMetrics.density).toInt().coerceAtLeast(6)
        slider.trackHeight = trackHeightPx
        slider.trackCornerSize = trackHeightPx / 2
        slider.trackInsideCornerSize = trackHeightPx / 2
        slider.trackStopIndicatorSize = 0
        slider.thumbRadius = (10 * slider.resources.displayMetrics.density).toInt().coerceAtLeast(7)
        slider.trackActiveTintList = ColorStateList.valueOf(activeColor)
        slider.trackInactiveTintList = ColorStateList.valueOf(inactiveColor)
        slider.thumbTintList = ColorStateList.valueOf(thumbColor)
        slider.haloTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(thumbColor, 40))
    }

    /** 100–160ms 的按压缩放反馈；减少动效时直接跳过。 */
    fun installPressFeedback(view: View) {
        view.setOnTouchListener { target, event ->
            if (AppMotion.reducedMotion(target.context)) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> animateScale(target, MotionTokens.PressScale)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animateScale(target, 1f)
            }
            false
        }
    }

    private fun animateScale(view: View, target: Float) {
        view.animate().cancel()
        view.animate()
            .scaleX(target)
            .scaleY(target)
            .setDuration(PRESS_MS)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    /**
     * 面板/卡片展开：以 [pivotX]/[pivotY] 为锚点中心，从 0.92 放大到 1，同时淡入。
     * 时长 220ms，ease-out；减少动效时直接落到终态。
     */
    fun animateExpandIn(view: View, pivotX: Float, pivotY: Float, fromTranslationY: Float = 0f) {
        view.animate().cancel()
        view.pivotX = pivotX
        view.pivotY = pivotY
        if (AppMotion.reducedMotion(view.context)) {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        view.scaleX = 0.92f
        view.scaleY = 0.92f
        view.translationY = fromTranslationY
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(TRANSITION_MS)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    /** 面板/卡片收起：保持展开时的锚点 pivot，1 → 0.98 收缩并淡出，完成后回调。 */
    fun animateCollapseOut(view: View, toTranslationY: Float = 0f, onEnd: () -> Unit = {}) {
        view.animate().cancel()
        if (AppMotion.reducedMotion(view.context)) {
            onEnd()
            return
        }
        view.animate()
            .alpha(0f)
            .scaleX(0.98f)
            .scaleY(0.98f)
            .translationY(toTranslationY)
            .setDuration(COLLAPSE_MS)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction(onEnd)
            .start()
    }

    /**
     * 子项错峰入场：控制中心/设置类面板打开时，让瓦片只淡入。
     * 起始延迟 70ms、间隔 24ms、单项 220ms；不再叠加位移，避免与面板缩放叠加成抖动。
     */
    fun staggerChildren(host: ViewGroup, startDelayMs: Long = 70L, stepMs: Long = 24L) {
        if (host.childCount == 0 || AppMotion.reducedMotion(host.context)) return
        for (index in 0 until host.childCount) {
            val child = host.getChildAt(index) ?: continue
            child.animate().cancel()
            child.alpha = 0f
            child.translationY = 0f
            child.animate()
                .alpha(1f)
                .setStartDelay(startDelayMs + stepMs * index)
                .setDuration(TRANSITION_MS)
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
    }
}
