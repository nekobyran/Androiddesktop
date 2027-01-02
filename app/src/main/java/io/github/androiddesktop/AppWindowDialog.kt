package io.github.androiddesktop

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import com.google.android.material.radiobutton.MaterialRadioButton
import android.widget.RadioGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun Context.promptActivity(): Activity? {
    var owner = this
    while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
    return owner as? Activity
}

internal fun Context.desktopDialogOwner(): DesktopMaterialDialogHost? {
    val activity = promptActivity()
    val desktop = when (activity) {
        is MainActivity -> activity.usesDesktopWindows
        is StageActivity -> activity.config.displayMode == DesktopDisplayMode.Desktop
        else -> GlobalUiScale.mode(this) == DesktopDisplayMode.Desktop
    }
    if (!desktop) return null
    checkNotNull(activity) { "桌面弹窗需要当前页面的 Activity 上下文" }
    return activity as? DesktopMaterialDialogHost ?: ActivityWindowHost(activity)
}

internal class AppWindowDialog(private val context: Context, private val platform: Boolean = false) : DialogInterface {
    private data class Action(val label: CharSequence, val click: DialogInterface.OnClickListener?)
    private val actions = linkedMapOf<Int, Action>()
    private var title: CharSequence? = null
    private var message: CharSequence? = null
    private var desktopHint: CharSequence? = null
    private var content: View? = null
    private var items: Array<out CharSequence>? = null
    private var checked: Int? = null
    private var choose: DialogInterface.OnClickListener? = null
    private var shown: (() -> Unit)? = null
    private var closed: (() -> Unit)? = null
    private var cancelled: (() -> Unit)? = null
    private var completed = false
    private var mobile: Dialog? = null
    private var desktop: DesktopMaterialDialogHandle? = null

    fun setTitle(value: CharSequence) = apply { title = value }
    fun setTitle(id: Int) = setTitle(context.getText(id))
    fun setDesktopHint(hint: CharSequence) = apply { desktopHint = hint }
    fun setMessage(id: Int) = setMessage(context.getText(id))
    fun setMessage(value: CharSequence) = apply { message = value }
    fun setView(view: View) = apply { content = view }
    fun setOnShowListener(listener: () -> Unit) { shown = listener }
    fun setOnCancelListener(listener: () -> Unit) = apply { cancelled = listener }
    fun setOnDismissListener(listener: () -> Unit) { closed = listener }
    fun setPositiveButton(label: CharSequence, click: DialogInterface.OnClickListener?) = apply {
        actions[DialogInterface.BUTTON_POSITIVE] = Action(label, click)
    }
    fun setPositiveButton(id: Int, click: DialogInterface.OnClickListener?) = setPositiveButton(context.getText(id), click)
    fun setNegativeButton(label: CharSequence, click: DialogInterface.OnClickListener?) = apply {
        actions[DialogInterface.BUTTON_NEGATIVE] = Action(label, click)
    }
    fun setNegativeButton(id: Int, click: DialogInterface.OnClickListener?) = setNegativeButton(context.getText(id), click)
    fun setNeutralButton(label: CharSequence, click: DialogInterface.OnClickListener?) = apply {
        actions[DialogInterface.BUTTON_NEUTRAL] = Action(label, click)
    }
    fun setItems(labels: Array<out CharSequence>, click: DialogInterface.OnClickListener) = apply {
        items = labels
        choose = click
    }
    fun setSingleChoiceItems(labels: Array<out CharSequence>, index: Int, click: DialogInterface.OnClickListener) =
        setItems(labels, click).apply { checked = index }

    fun show() = apply {
        completed = false
        val owner = context.desktopDialogOwner()
        if (owner == null) {
            desktop = null
            val dialog = if (platform) platformDialog() else materialDialog()
            mobile = dialog
            val config = DesktopCustomizationStore(context).load()
            val look = WindowAppearanceStore(context).region(SurfaceArea.Dialog, config)
            if (look.image != null) {
                dialog.window?.decorView?.let { decor ->
                    decor.background = decor.wallpaperLayer(look, Material3Tokens.SurfaceContainer,
                        config.surfaces.blurEnabled && look.blur, (24 * context.resources.displayMetrics.density).toInt())
                    decor.clipToOutline = true
                }
            } else if (android.os.Build.VERSION.SDK_INT >= 31 &&
                context.getSystemService(android.view.WindowManager::class.java)?.isCrossWindowBlurEnabled == true &&
                look.blur
            ) {
                val style = config.surfaces
                if (style.blurEnabled) dialog.window?.apply {
                    addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    attributes = attributes.apply {
                        setBlurBehindRadius((look.radiusDp * context.resources.displayMetrics.density).toInt())
                    }
                }
            }
            dialog.setOnShowListener { shown?.invoke() }
            dialog.setOnCancelListener { cancelled?.invoke() }
            dialog.setOnDismissListener { closed?.invoke() }
            dialog.show()
        } else {
            mobile = null
            desktop = owner.showDesktopMaterialDialog(spec())
            shown?.invoke()
        }
    }

    private fun materialDialog() = MaterialAlertDialogBuilder(context).also { builder ->
        title?.let { builder.setTitle(it) }
        message?.let { builder.setMessage(it) }
        content?.let { builder.setView(it) }
        items?.let { labels ->
            val index = checked
            if (index == null) builder.setItems(labels, choose)
            else builder.setSingleChoiceItems(labels, index, choose)
        }
        actions[DialogInterface.BUTTON_NEGATIVE]?.let { builder.setNegativeButton(it.label, it.click) }
        actions[DialogInterface.BUTTON_NEUTRAL]?.let { builder.setNeutralButton(it.label, it.click) }
        actions[DialogInterface.BUTTON_POSITIVE]?.let { builder.setPositiveButton(it.label, it.click) }
    }.create()

    private fun platformDialog() = android.app.AlertDialog.Builder(context).also { builder ->
        builder.setTitle(title)
        message?.let { builder.setMessage(it) }
        content?.let { builder.setView(it) }
        items?.let {
            val index = checked
            if (index == null) builder.setItems(it, choose)
            else builder.setSingleChoiceItems(it, index, choose)
        }
        actions[DialogInterface.BUTTON_NEGATIVE]?.let { builder.setNegativeButton(it.label, it.click) }
        actions[DialogInterface.BUTTON_NEUTRAL]?.let { builder.setNeutralButton(it.label, it.click) }
        actions[DialogInterface.BUTTON_POSITIVE]?.let { builder.setPositiveButton(it.label, it.click) }
    }.create()

    private fun spec(): DesktopMaterialDialogSpec {
        fun action(id: Int) = actions[id]?.let { button ->
            DesktopMaterialDialogAction(id.toString(), button.label) {
                completed = true
                button.click?.onClick(this, id)
            }
        }
        val labels = items.orEmpty()
        val radio = checked?.let { selected ->
            RadioGroup(context).apply {
                val density = resources.displayMetrics.density
                fun dp(value: Int) = (density * value).toInt()
                labels.forEachIndexed { index, label ->
                    val option = MaterialRadioButton(context).apply {
                        id = View.generateViewId()
                        text = label
                        textSize = 15f
                        minHeight = dp(52)
                        setOnCheckedChangeListener { _, active ->
                            setTextColor(if (active) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurface)
                            background = Material3Tokens.ripple(
                                if (active) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainer,
                                dp(16),
                            )
                            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
                        }
                        setTextColor(Material3Tokens.OnSurface)
                        background = Material3Tokens.ripple(Material3Tokens.SurfaceContainer, dp(16))
                        setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
                        setOnClickListener { choose?.onClick(this@AppWindowDialog, index) }
                    }
                    addView(option, RadioGroup.LayoutParams(
                        RadioGroup.LayoutParams.MATCH_PARENT, RadioGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { if (index > 0) topMargin = dp(6) })
                    if (selected == index) check(option.id)
                }
            }
        }
        return DesktopMaterialDialogSpec(
            title = title ?: context.desktopText("提示"),
            message = message ?: desktopHint,
            content = radio ?: content,
            items = if (radio != null) emptyList() else labels.mapIndexed { index, label ->
                DesktopMaterialDialogItem(label, {
                    completed = true
                    choose?.onClick(this, index)
                })
            },
            preferredHeightDp = when {
                content is android.widget.EditText -> 256
                content != null -> 480
                radio != null -> (210 + labels.size * 58).coerceAtMost(560)
                labels.isNotEmpty() -> (180 + labels.size * 54).coerceAtMost(560)
                else -> 244
            },
            negativeAction = action(DialogInterface.BUTTON_NEGATIVE),
            neutralAction = action(DialogInterface.BUTTON_NEUTRAL),
            positiveAction = action(DialogInterface.BUTTON_POSITIVE),
            onKey = { handle, code, event ->
                if (code == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP) handle.dismiss()
                code == KeyEvent.KEYCODE_ESCAPE
            },
            onDismissRequested = { if (!completed) cancelled?.invoke() },
            onDismiss = { closed?.invoke() },
        )
    }

    val window get() = requireNotNull(mobile?.window ?: context.promptActivity()?.window)

    fun getButton(which: Int): Button = when (val dialog = mobile) {
        is androidx.appcompat.app.AlertDialog -> dialog.getButton(which)
        is android.app.AlertDialog -> dialog.getButton(which)
        else -> requireNotNull(desktop).actionButton(which.toString())
    }

    override fun dismiss() {
        completed = true
        mobile?.dismiss() ?: desktop?.dismiss()
    }
    override fun cancel() { mobile?.cancel() ?: desktop?.dismiss() }
}

/** Full custom panels share the same mode decision without creating a Dialog on desktop. */
internal abstract class AppWindowPanel(
    protected val context: Context,
    private val title: String,
    private val widthDp: Int,
    private val heightDp: Int,
    private val mobileTheme: Int = 0,
) {
    private var mobile: Dialog? = null
    private var desktop: DesktopMaterialDialogHandle? = null
    private var closed: (() -> Unit)? = null
    protected val isShowing get() = desktop != null || mobile?.isShowing == true

    protected abstract fun buildPanel(desktopMode: Boolean): View
    protected abstract fun handleKey(event: KeyEvent): Boolean
    protected open fun stopPanel() {}
    fun setOnDismissListener(listener: () -> Unit) { closed = listener }
    protected fun dismiss() { mobile?.dismiss() ?: desktop?.dismiss() }

    fun show() {
        val owner = context.desktopDialogOwner()
        if (owner != null) {
            mobile = null
            desktop = owner.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = context.desktopText(title),
                content = buildPanel(true),
                contentFillsDialog = true,
                preferredWidthDp = widthDp,
                preferredHeightDp = heightDp,
                onKey = { _, _, event -> handleKey(event) },
                onDismiss = {
                    desktop = null
                    stopPanel()
                    closed?.invoke()
                },
            ))
            return
        }
        val dialog = object : Dialog(context, mobileTheme) {
            override fun dispatchKeyEvent(event: KeyEvent) = handleKey(event) || super.dispatchKeyEvent(event)
            override fun onStop() {
                stopPanel()
                super.onStop()
            }
        }
        mobile = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            if (mobileTheme == 0) setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            else clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.setContentView(buildPanel(false))
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dialog.setOnDismissListener { closed?.invoke() }
        dialog.show()
    }
}
