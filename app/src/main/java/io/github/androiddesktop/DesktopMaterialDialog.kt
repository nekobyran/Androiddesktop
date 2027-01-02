package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/**
 * Application-owned Material 3 dialog content hosted by the desktop window manager.
 *
 * This deliberately is not an Android Dialog/Window. Each instance is attached to the same managed
 * desktop window layer as applications and tools, so it participates in focus, minimize/restore,
 * close animation and Dock state. System-owned permission sheets remain system-owned.
 */
interface DesktopMaterialDialogHost {
    fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle
}

data class DesktopMaterialDialogSpec(
    val title: CharSequence,
    val message: CharSequence? = null,
    val content: View? = null,
    val items: List<DesktopMaterialDialogItem> = emptyList(),
    val negativeAction: DesktopMaterialDialogAction? = null,
    val neutralAction: DesktopMaterialDialogAction? = null,
    val positiveAction: DesktopMaterialDialogAction? = null,
    val preferredWidthDp: Int = 440,
    val preferredHeightDp: Int = 320,
    val onKey: ((handle: DesktopMaterialDialogHandle, keyCode: Int, event: KeyEvent) -> Boolean)? = null,
    val onDismiss: (() -> Unit)? = null,
    val contentFillsDialog: Boolean = false,
    val compactFullscreen: Boolean = false,
    val onDismissRequested: (() -> Unit)? = null,
    val onHostSize: ((Int, Int, Int, Int) -> Unit)? = null,
)

data class DesktopMaterialDialogItem(
    val label: CharSequence,
    val onClick: (DesktopMaterialDialogHandle) -> Unit,
    val dismissAfterClick: Boolean = true,
)

data class DesktopMaterialDialogAction(
    val key: String,
    val label: CharSequence,
    val enabled: Boolean = true,
    val dismissAfterClick: Boolean = true,
    val onClick: (DesktopMaterialDialogHandle) -> Unit = {},
)

class DesktopMaterialDialogHandle internal constructor() {
    private var dismissAction: (() -> Unit)? = null
    private val actionButtons = linkedMapOf<String, MaterialButton>()
    private var dismissed = false

    internal fun bindDismiss(action: () -> Unit) {
        dismissAction = action
    }

    internal fun bindAction(key: String, button: MaterialButton) {
        actionButtons[key] = button
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        dismissAction?.invoke()
    }

    internal fun actionButton(key: String): MaterialButton = actionButtons.getValue(key)

    fun setActionEnabled(key: String, enabled: Boolean) {
        actionButtons[key]?.isEnabled = enabled
    }
}

data class DesktopMaterialTextField(
    val layout: TextInputLayout,
    val input: TextInputEditText,
)

fun createDesktopMaterialTextField(
    context: Context,
    label: CharSequence,
    initialValue: CharSequence = "",
    inputType: Int = InputType.TYPE_CLASS_TEXT,
): DesktopMaterialTextField {
    val density = context.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()

    val input = TextInputEditText(context).apply {
        setText(initialValue)
        this.inputType = inputType
        setSingleLine(true)
        setSelectAllOnFocus(true)
    }
    val layout = TextInputLayout(context).apply {
        hint = label
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val radius = DesktopShape.px(context).toFloat()
        setBoxCornerRadii(radius, radius, radius, radius)
        addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    return DesktopMaterialTextField(layout, input)
}

internal fun buildDesktopMaterialDialogContent(
    context: Context,
    spec: DesktopMaterialDialogSpec,
    handle: DesktopMaterialDialogHandle,
    desktop: Boolean,
): View {
    if (spec.contentFillsDialog) {
        val content = requireNotNull(spec.content)
        (content.parent as? ViewGroup)?.removeView(content)
        return content
    }

    val density = context.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()

    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (desktop) setPadding(dp(20), dp(24), dp(20), dp(12))
        else setPadding(dp(24), dp(28), dp(24), dp(18))
        background = Material3Tokens.surface(
            Material3Tokens.SurfaceContainerHigh,
            DesktopShape.px(context),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 132),
            1,
        )
        elevation = 0f
        translationZ = 0f
        stateListAnimator = null
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Material 3 弹窗：${spec.title}"
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(this, spec.title)
    }

    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    val heading = TextView(context).apply {
        text = spec.title
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        Material3Tokens.run { titleStyle(if (resources.configuration.screenHeightDp < 600) 19f else 22f) }
        if (desktop) {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            val symbol = when {
                spec.items.isNotEmpty() -> R.drawable.ic_view_list_24
                spec.content != null -> R.drawable.ic_tune_24
                else -> R.drawable.ic_info_24
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(symbol, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            compoundDrawablePadding = dp(12)
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        }
    }
    // On short desktops the heading scrolls with the body, leaving the actions reachable.
    (if (desktop) body else root).addView(heading,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    spec.message?.takeIf { it.isNotBlank() }?.let { message ->
        body.addView(TextView(context).apply {
            text = message
            if (desktop) setLineSpacing(dp(2).toFloat(), 1f)
            Material3Tokens.run { bodyStyle(if (desktop) 14f else if (resources.configuration.screenHeightDp < 600) 11.5f else 13f) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
    }

    spec.content?.let { content ->
        (content.parent as? ViewGroup)?.removeView(content)
        body.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14)
        })
    }

    if (spec.items.isNotEmpty()) {
        val itemColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        spec.items.forEach { item ->
            itemColumn.addView(MaterialButton(context).apply {
                text = item.label
                if (desktop) {
                    setIconResource(R.drawable.ic_chevron_right_24)
                    iconGravity = MaterialButton.ICON_GRAVITY_END
                    iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                    iconSize = dp(20)
                    insetTop = 0
                    insetBottom = 0
                    setPaddingRelative(dp(16), dp(10), dp(12), dp(10))
                }
                isAllCaps = false
                shapeAppearanceModel = shapeAppearanceModel.withCornerSize(
                    com.google.android.material.shape.RelativeCornerSize(0.5f)
                )
                if (desktop) cornerRadius = dp(16)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                minHeight = dp(48)
                setTextColor(Material3Tokens.OnSurface)
                backgroundTintList = ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
                rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 54))
                setOnClickListener {
                    item.onClick(handle)
                    if (item.dismissAfterClick) handle.dismiss()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
        body.addView(itemColumn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
    }

    root.addView(ScrollView(context).apply {
        isFillViewport = false
        addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    val actions = listOfNotNull(spec.negativeAction, spec.neutralAction, spec.positiveAction)
    if (actions.isNotEmpty()) {
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        actions.forEachIndexed { index, action ->
            val isPrimary = action === spec.positiveAction
            val button = MaterialButton(context).apply {
                text = action.label
                isAllCaps = false
                shapeAppearanceModel = shapeAppearanceModel.withCornerSize(
                    com.google.android.material.shape.RelativeCornerSize(0.5f)
                )
                isEnabled = action.enabled
                minHeight = dp(48)
                setTextColor(when {
                    desktop && isPrimary -> Material3Tokens.OnPrimary
                    isPrimary -> Material3Tokens.OnPrimaryContainer
                    else -> Material3Tokens.Primary
                })
                backgroundTintList = ColorStateList.valueOf(
                    when {
                        desktop && isPrimary -> Material3Tokens.Primary
                        isPrimary -> Material3Tokens.PrimaryContainer
                        desktop -> android.graphics.Color.TRANSPARENT
                        else -> Material3Tokens.SurfaceContainerHigh
                    },
                )
                rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 54))
                if (desktop) {
                    setTextColor(ColorStateList(
                        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                        intArrayOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 98), currentTextColor),
                    ))
                    if (isPrimary) backgroundTintList = ColorStateList(
                        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                        intArrayOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 30), Material3Tokens.Primary),
                    )
                }
                setOnClickListener {
                    action.onClick(handle)
                    if (action.dismissAfterClick) handle.dismiss()
                }
            }
            handle.bindAction(action.key, button)
            actionRow.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) leftMargin = dp(8)
            })
        }
        root.addView(android.widget.HorizontalScrollView(context).apply {
            isFillViewport = true
            addView(actionRow)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
    }

    spec.onKey?.let {
        root.post { if (!root.hasFocus()) root.requestFocus() }
    }
    return root
}
