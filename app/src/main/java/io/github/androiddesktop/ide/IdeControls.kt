package io.github.androiddesktop.ide

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.transition.Transition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.MotionTokens
import io.github.androiddesktop.R
import kotlin.math.roundToInt

internal fun View.ideDp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

internal fun View.ideRow() = LinearLayout(context).apply {
    gravity = Gravity.CENTER_VERTICAL
    isBaselineAligned = false
}

internal fun View.ideLabel(label: String, size: Float, emphasis: Boolean = false) = TextView(context).apply {
    text = label
    textSize = size
    setTextColor(if (emphasis) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant)
    if (emphasis) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

internal fun View.ideIcon(icon: Int, label: String, click: () -> Unit) =
    BuiltinMaterialActions.icon(context, icon, label).apply {
        iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        setOnClickListener { click() }
        DesktopCapsuleControls.installPressFeedback(this)
    }

internal fun View.ideAction(
    label: String,
    icon: Int,
    primary: Boolean = false,
    click: () -> Unit,
): MaterialButton = (if (primary) MaterialButton(context) else BuiltinMaterialActions.outlined(context)).apply {
    text = label
    isAllCaps = false
    minimumHeight = ideDp(48)
    if (icon != 0) setIconResource(icon)
    iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    setOnClickListener { click() }
    DesktopCapsuleControls.installPressFeedback(this)
}

internal fun ViewGroup.ideChoice(label: String) = BuiltinMaterialActions.filterChip(this).apply {
    text = label
}

internal fun View.ideSearch(label: String, change: (String) -> Unit) = TextInputLayout(context).apply {
    hint = label
    boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
    val radius = ideDp(20).toFloat()
    setBoxCornerRadii(radius, radius, radius, radius)
    setStartIconDrawable(R.drawable.ic_search_24)
    endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
    addView(TextInputEditText(context).apply {
        textSize = 15f
        setSingleLine(true)
        doAfterTextChanged { change(it.toString()) }
    }, LinearLayout.LayoutParams(-1, -2))
}

internal fun ViewGroup.ideTransition(transition: Transition) {
    if (!isAttachedToWindow || !isLaidOut || AppMotion.reducedMotion(context)) return
    transition.duration = DesktopCapsuleControls.TRANSITION_MS
    transition.interpolator = MotionTokens.EaseOut
    TransitionManager.beginDelayedTransition(this, transition)
}

// Phone destinations follow the 60 dp navigation in CodeAssist's EditorBottomNav.kt
// at dc8cb122aed92fa6d57e9f2987fe35f05d468c0b. Material owns selection and ripple.
internal fun View.idePhoneNavigation(
    panes: List<Pair<String, Int>>,
    select: (Int) -> Unit,
) = BottomNavigationView(context).apply {
    val items = listOf("文件" to R.drawable.ic_folder_open_24, "编辑" to R.drawable.ic_edit_24) + panes
    items.forEachIndexed { index, (label, icon) ->
        menu.add(Menu.NONE, View.generateViewId(), index, label).setIcon(icon)
    }
    labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
    isItemHorizontalTranslationEnabled = false
    minimumHeight = ideDp(60)
    setOnItemSelectedListener {
        select(it.order)
        true
    }
}

internal fun View.ideCloseConfirmation(
    filename: String,
    cancel: () -> Unit,
    save: () -> Unit,
    discard: () -> Unit,
): View {
    val backdrop = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val inset = maxOf(ideDp(8), (MeasureSpec.getSize(widthMeasureSpec) - ideDp(480)) / 2)
            setPadding(inset, ideDp(8), inset, ideDp(8))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        isFocusableInTouchMode = true
        setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 68))
        setOnClickListener { cancel() }
    }
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setPadding(ideDp(20), ideDp(20), ideDp(20), ideDp(14))
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, ideDp(24))
        addView(ideLabel("保存 $filename 的修改？", 18f, true).apply {
            maxLines = 3
            setPadding(0, 0, 0, ideDp(12))
        })
        addView(ideAction("保存并返回", R.drawable.ic_save_24, true, save), LinearLayout.LayoutParams(-1, -2))
        addView(ideAction("继续编辑", R.drawable.ic_edit_24, click = cancel), LinearLayout.LayoutParams(-1, -2))
        addView(BuiltinMaterialActions.text(context).apply {
            text = "放弃修改"
            setTextColor(Material3Tokens.Error)
            setOnClickListener { discard() }
        }, LinearLayout.LayoutParams(-1, -2))
    }
    val sheet = ScrollView(context).apply { addView(content) }
    backdrop.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    return backdrop
}
