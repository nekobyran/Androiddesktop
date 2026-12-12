package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/**
 * FlutterDesign `AppAnchoredDropdown` 的 View 体系对应实现。
 *
 * 触发卡与菜单共用同一表面色、描边和圆角；菜单从触发卡位置向下展开，
 * 选中行保持高亮并显示勾选，其余行按距离错峰淡入。圆角走全局
 * [DesktopShape.RADIUS_DP]。
 */
internal class DesktopDropdownField(context: Context) : LinearLayout(context) {
    private val hintView = TextView(context).apply {
        textSize = 10f
        setTextColor(Material3Tokens.OnSurfaceVariant)
        maxLines = 1
    }
    private val valueView = TextView(context).apply {
        textSize = 13.5f
        setTextColor(Material3Tokens.OnSurface)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val chevron = ImageView(context).apply {
        setImageResource(R.drawable.ic_expand_more_24)
        imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var inset = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = dp(56)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(hintView)
            addView(valueView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(1) })
        }
        addView(column, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(14)
            marginEnd = dp(8)
        })
        addView(chevron, LayoutParams(dp(20), dp(20)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = dp(12)
        })
        setInset(false)
    }

    fun setHint(text: CharSequence) {
        hintView.text = text
    }

    fun setValue(text: CharSequence) {
        valueView.text = text
        contentDescription = "${hintView.text}，$text"
    }

    /** 卡片内的选项与操作按钮使用同一层按键色。 */
    fun setInset(value: Boolean) {
        inset = value
        elevation = if (value) dp(2).toFloat() else 0f
        setPadding(if (value) dp(4) else 0, 0, if (value) dp(4) else 0, 0)
        background = if (value) {
            Material3Tokens.ripple(Material3Tokens.SurfaceContainerHighest, dp(14))
        } else {
            Material3Tokens.surface(
                Material3Tokens.SurfaceContainerLow,
                DesktopShape.RADIUS_DP,
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 90),
                1,
            )
        }
        AppMotion.installPressFeedback(this)
    }

    internal fun isInset(): Boolean = inset

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

internal object DesktopDropdown {
    fun <T> show(
        field: DesktopDropdownField,
        values: List<T>,
        selected: T,
        labeler: (T) -> String,
        onSelected: (T) -> Unit,
    ) {
        if (values.isEmpty() || !field.isAttachedToWindow) return
        val context = field.context
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var popup: PopupWindow? = null
        values.forEachIndexed { index, value ->
            val checked = value == selected
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(14), dp(6), dp(10), dp(6))
                background = if (checked) {
                    Material3Tokens.surface(Material3Tokens.PrimaryContainer, DesktopShape.RADIUS_DP)
                } else {
                    Material3Tokens.ripple(Color.TRANSPARENT, DesktopShape.RADIUS_DP)
                }
                isClickable = true
                isFocusable = true
                contentDescription = if (checked) "${labeler(value)}，已选中" else labeler(value)
                addView(TextView(context).apply {
                    text = labeler(value)
                    textSize = 13.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(if (checked) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurface)
                    typeface = if (checked) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (checked) {
                    addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_check_24)
                        imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
                }
                alpha = 0f
                translationY = -dp(4).toFloat()
                setOnClickListener {
                    popup?.dismiss()
                    onSelected(value)
                }
            }
            rows.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(2) })
        }

        val card = FrameLayout(context).apply {
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                DesktopShape.RADIUS_DP,
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 90),
                1,
            )
            clipToOutline = true
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        card.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val width = field.width.coerceAtLeast(dp(220))
        val maxHeight = dp(320)
        val popupWindow = PopupWindow(
            card,
            width,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = true
            elevation = dp(10).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        popup = popupWindow
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
        val measuredHeight = card.measuredHeight.coerceAtMost(maxHeight)
        popupWindow.height = measuredHeight
        card.scaleY = 0.92f
        card.alpha = 0f
        popupWindow.showAsDropDown(field, 0, dp(6), Gravity.START)
        card.animate()
            .alpha(1f)
            .scaleY(1f)
            .setDuration(AppMotion.duration(context, 200L))
            .setInterpolator(MotionTokens.EaseOut)
            .start()
        values.indices.forEach { index ->
            val row = rows.getChildAt(index) ?: return@forEach
            row.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay((index * 14L).coerceAtMost(120L))
                .setDuration(AppMotion.duration(context, 180L))
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
    }
}
