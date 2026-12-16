package io.github.androiddesktop

import android.animation.TimeInterpolator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/**
 * 设置页下拉选择字段与菜单。
 *
 * 字段保留原生 LinearLayout / TextView / ImageView / PopupWindow，
 * 视觉与动效数值独立对照 Nyxuri 31d080c 的 PreferenceSelect、StyledMenu 与 StyledMenuItem。
 */
internal class DesktopDropdownField(context: Context) : LinearLayout(context) {
    private val effectsInterpolator: TimeInterpolator = PathInterpolator(0.34f, 0.8f, 0.34f, 1f)
    private val hintView = TextView(context).apply {
        textSize = 14f
        setTextColor(Material3Tokens.OnSurface)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    private val valueView = TextView(context).apply {
        textSize = 12f
        setTextColor(Material3Tokens.OnPrimary)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
    }
    private val chevron = ImageView(context).apply {
        setImageResource(R.drawable.ic_expand_more_24)
        imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimary)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val pillLeadingShape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Material3Tokens.Primary)
    }
    private val pillTrailingShape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Material3Tokens.Primary)
    }
    private val pill: LinearLayout
    private var inset = false
    private var menuVisible = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = dp(56)
        valueView.setPadding(dp(10), 0, dp(8), 0)
        valueView.background = pillLeadingShape
        val trailing = FrameLayout(context).apply {
            background = pillTrailingShape
            addView(chevron, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
        pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(valueView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
            addView(trailing, LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                leftMargin = dp(2)
            })
        }
        addView(hintView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(12)
            marginEnd = dp(8)
        })
        addView(pill, LayoutParams(dp(112), dp(36)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = dp(8)
        })
        updatePillShapes(false)
        setInset(false)
    }

    fun setHint(text: CharSequence) {
        hintView.text = text
        if (valueView.text.isNotEmpty()) contentDescription = "$text，${valueView.text}"
    }

    fun setValue(text: CharSequence) {
        valueView.text = text
        val desiredWidth = valueView.paint.measureText(text.toString()) +
            dp(10) + dp(8) + dp(2) + dp(34)
        val width = desiredWidth.toInt().coerceIn(dp(112), dp(172))
        val lp = pill.layoutParams as? LayoutParams
        if (lp != null && lp.width != width) {
            lp.width = width
            pill.layoutParams = lp
        }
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
                dp(DesktopShape.RADIUS_DP),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 90),
                1,
            )
        }
        AppMotion.installPressFeedback(this)
    }

    internal fun isInset(): Boolean = inset

    internal fun setMenuVisible(visible: Boolean, animate: Boolean = true) {
        if (menuVisible == visible) return
        menuVisible = visible
        updatePillShapes(visible)
        val targetRotation = if (visible) 180f else 0f
        chevron.animate().cancel()
        if (!animate || AppMotion.reducedMotion(context)) {
            chevron.rotation = targetRotation
        } else {
            chevron.animate()
                .rotation(targetRotation)
                .setDuration(200L)
                .setInterpolator(effectsInterpolator)
                .start()
        }
    }

    private fun updatePillShapes(open: Boolean) {
        val outer = dp(36) / 2f
        val leadingInner = dp(if (open) 8 else 4).toFloat()
        val trailingInner = dp(if (open) 18 else 4).toFloat()
        pillLeadingShape.setCornerRadii(
            floatArrayOf(
                outer, outer,
                leadingInner, leadingInner,
                leadingInner, leadingInner,
                outer, outer,
            ),
        )
        pillTrailingShape.setCornerRadii(
            floatArrayOf(
                trailingInner, trailingInner,
                outer, outer,
                outer, outer,
                trailingInner, trailingInner,
            ),
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

internal object DesktopDropdown {
    private const val PopupWidthDp = 240
    private const val PopupPaddingDp = 8
    private const val ItemHeightDp = 48
    private const val ItemPaddingDp = 12
    private const val ItemRadiusDp = 12
    private const val PopupGapDp = 6
    private const val PopupMaxHeightDp = 320
    private const val FadeMs = 150L

    private class DropdownPopupWindow(
        contentView: View,
        width: Int,
        height: Int,
        focusable: Boolean,
    ) : PopupWindow(contentView, width, height, focusable) {
        private var closing = false
        var onCloseRequested: (() -> Unit)? = null

        override fun dismiss() {
            if (closing) return
            closing = true
            val callback = onCloseRequested
            if (!isShowing || callback == null) {
                super.dismiss()
                return
            }
            callback()
        }

        fun finishDismiss() {
            if (isShowing) super.dismiss()
        }
    }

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
        val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val stateLayerColor = ColorUtils.setAlphaComponent(
            Material3Tokens.OnSurface,
            (0.10f * 255f).toInt(),
        )
        val itemRadiusPx = dp(ItemRadiusDp).toFloat()

        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var popup: PopupWindow? = null
        values.forEach { value ->
            val checked = value == selected
            val shape = GradientDrawable().apply {
                setColor(if (checked) Material3Tokens.SecondaryContainer else Color.TRANSPARENT)
                cornerRadius = itemRadiusPx
            }
            val mask = GradientDrawable().apply {
                setColor(Material3Tokens.OnSurface)
                cornerRadius = itemRadiusPx
            }
            val rowBackground = RippleDrawable(
                ColorStateList.valueOf(stateLayerColor),
                shape,
                mask,
            )
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ItemPaddingDp), 0, dp(ItemPaddingDp), 0)
                background = rowBackground
                isClickable = true
                isFocusable = true
                contentDescription = if (checked) "${labeler(value)}，已选中" else labeler(value)
                addView(TextView(context).apply {
                    text = labeler(value)
                    textSize = 14f
                    typeface = mediumTypeface
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(Material3Tokens.OnSurface)
                    gravity = Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    gravity = Gravity.CENTER_VERTICAL
                })
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_check_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurface)
                    alpha = if (checked) 1f else 0f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                    marginStart = dp(12)
                    gravity = Gravity.CENTER_VERTICAL
                })
                setOnClickListener {
                    popup?.dismiss()
                    onSelected(value)
                }
            }
            rows.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(ItemHeightDp),
            ))
        }

        val card = FrameLayout(context).apply {
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(ItemRadiusDp),
                Material3Tokens.OutlineVariant,
                1,
            )
            clipToOutline = true
            setPadding(dp(PopupPaddingDp), dp(PopupPaddingDp), dp(PopupPaddingDp), dp(PopupPaddingDp))
        }
        card.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val width = dp(PopupWidthDp)
        val maxHeight = dp(PopupMaxHeightDp)
        val popupWindow = DropdownPopupWindow(card, width, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popupWindow.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = true
            elevation = dp(10).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        popup = popupWindow
        popupWindow.onCloseRequested = {
            field.setMenuVisible(false, animate = true)
            card.animate().cancel()
            if (AppMotion.reducedMotion(context) || !field.isAttachedToWindow) {
                card.alpha = 0f
                popupWindow.finishDismiss()
            } else {
                card.animate()
                    .alpha(0f)
                    .setDuration(FadeMs)
                    .setInterpolator(AccelerateInterpolator(3f))
                    .withEndAction { popupWindow.finishDismiss() }
                    .start()
            }
        }
        popupWindow.setOnDismissListener {
            field.setMenuVisible(false, animate = false)
        }
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
        val measuredHeight = card.measuredHeight.coerceAtMost(maxHeight)
        popupWindow.height = measuredHeight
        val reducedMotion = AppMotion.reducedMotion(context)
        field.setMenuVisible(true, animate = true)
        card.alpha = if (reducedMotion) 1f else 0f
        val xOffset = (field.width - width).coerceAtLeast(0)
        popupWindow.showAsDropDown(field, xOffset, dp(PopupGapDp), Gravity.START)
        if (!reducedMotion) {
            card.animate()
                .alpha(1f)
                .setDuration(FadeMs)
                .setInterpolator(DecelerateInterpolator(3f))
                .start()
        }
    }
}
