package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.transition.Fade
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/**
 * 自有应用面板共用的 Material 3 表层控件。
 *
 * 只封装「同一套规范反复出现」的三件事：描边输入框、图标按钮行、渐隐切换；
 * 具体业务布局仍由各面板自己写。颜色一律取 [Material3Tokens]，不写死色值。
 */
object MaterialSurfaceControls {

    /** 图标按钮最小触达区：Material 3 可点击目标下限 48dp。 */
    const val TOUCH_TARGET_DP = 48
    const val CORNER_DP = 16
    const val FADE_MS = 180L

    /**
     * Material 描边输入框：胶囊圆角 + 主题描边色 + 单行。
     *
     * 返回 [TextInputLayout]，内部 [TextInputEditText] 通过 [TextInputLayout.editText] 取用。
     */
    fun inputField(
        context: Context,
        hint: String,
        contentDescription: String = hint,
        singleLine: Boolean = true,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
    ): TextInputLayout = TextInputLayout(context).apply {
        this.hint = hint
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val radius = dp(context, CORNER_DP).toFloat()
        setBoxCornerRadii(radius, radius, radius, radius)
        boxStrokeColor = Material3Tokens.Primary
        setBoxStrokeWidth(dp(context, 1))
        setBoxStrokeWidthFocused(dp(context, 2))
        addView(TextInputEditText(context).apply {
            this.hint = null
            this.contentDescription = contentDescription
            this.inputType = inputType
            setSingleLine(singleLine)
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
        })
    }

    /** 面板标题：标题 + 可选副标题，统一字重与配色。 */
    fun sectionTitle(context: Context, text: String, subtitle: String? = null): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                this.text = text
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Material3Tokens.OnSurface)
                includeFontPadding = false
            })
            subtitle?.let {
                addView(TextView(context).apply {
                    this.text = it
                    textSize = 11f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                })
            }
        }

    /**
     * 横向图标按钮行：右对齐、间距统一，按钮本体由调用方用
     * `DesktopCapsuleControls.capsuleButton(widthRatio = 1f, filled = false)` 生成，
     * 触达区不小于 [TOUCH_TARGET_DP]。
     */
    fun iconActionRow(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }

    /**
     * 渐隐切换：同一容器内替换内容时淡出淡入，避免布局硬跳。
     *
     * 系统关闭动画时 [TransitionManager] 会直接落到终态。
     */
    fun crossFade(host: ViewGroup, block: () -> Unit) {
        val transition = Fade().apply {
            duration = FADE_MS
            startDelay = 0L
        }
        TransitionManager.beginDelayedTransition(host, transition)
        block()
    }

    /** 只在可见性真正变化时做淡入，避免重复动画。 */
    fun fadeIn(view: View) {
        if (view.visibility == View.VISIBLE && view.alpha >= 1f) return
        view.alpha = 0f
        view.visibility = View.VISIBLE
        view.animate().alpha(1f).setDuration(FADE_MS).start()
    }

    /** 淡出后置 GONE。 */
    fun fadeOut(view: View) {
        if (view.visibility != View.VISIBLE) return
        view.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
            view.visibility = View.GONE
            view.alpha = 1f
        }.start()
    }

    /** 段落间距辅助，避免每个面板重复算 dp。 */
    fun verticalGap(context: Context, dpValue: Int = 12): View =
        View(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(context, dpValue)) }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
}
