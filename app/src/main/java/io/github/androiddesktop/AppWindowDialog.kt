package io.github.androiddesktop

import android.app.Activity
import android.app.Application
import android.app.Dialog
import cn.paperfly.workbench.WindowPrompt
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.RadioButton
import android.widget.RadioGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun Context.desktopDialogOwner(): MainActivity? {
    var owner = this
    while (owner is ContextWrapper && owner !is MainActivity) owner = owner.baseContext
    return (owner as? MainActivity)?.takeIf { it.usesDesktopWindows }
}

class DesktopApplication : Application(), WindowPrompt.Host, cn.paperfly.workbench.StageBridge.Host {
    private val stage by lazy { DesktopStageConnection(this) }

    override fun connectStage(result: java.util.function.Consumer<Boolean>) {
        stage.connect(result)
    }

    override fun prompt(activity: Activity): WindowPrompt = AppWindowDialog(activity, platform = true)
    override fun desktopMode() = DesktopCustomizationStore(this).displayMode() == DesktopDisplayMode.Desktop
}

/** Resolve the host at show time, including views wrapped in a Material theme. */
internal class AppWindowDialog(private val context: Context, private val platform: Boolean = false) : DialogInterface, WindowPrompt {
    private data class Action(val label: CharSequence, val click: DialogInterface.OnClickListener?)
    private val actions = linkedMapOf<Int, Action>()
    private var title: CharSequence? = null
    private var message: CharSequence? = null
    private var content: View? = null
    private var items: Array<out CharSequence>? = null
    private var checked: Int? = null
    private var choose: DialogInterface.OnClickListener? = null
    private var shown: (() -> Unit)? = null
    private var closed: (() -> Unit)? = null
    private var cancelled: (() -> Unit)? = null
    private var mobile: Dialog? = null
    private var desktop: DesktopMaterialDialogHandle? = null

    override fun setTitle(value: CharSequence) = apply { title = value }
    override fun setTitle(id: Int) = setTitle(context.getText(id))
    override fun setMessage(id: Int) = setMessage(context.getText(id))
    override fun setMessage(value: CharSequence) = apply { message = value }
    override fun setView(view: View) = apply { content = view }
    fun setOnShowListener(listener: () -> Unit) { shown = listener }
    fun setOnCancelListener(listener: () -> Unit) = apply { cancelled = listener }
    fun setOnDismissListener(listener: () -> Unit) { closed = listener }
    override fun setPositiveButton(label: CharSequence, click: DialogInterface.OnClickListener?) = apply {
        actions[DialogInterface.BUTTON_POSITIVE] = Action(label, click)
    }
    override fun setPositiveButton(id: Int, click: DialogInterface.OnClickListener?) = setPositiveButton(context.getText(id), click)
    fun setNegativeButton(label: CharSequence, click: DialogInterface.OnClickListener?) = apply {
        actions[DialogInterface.BUTTON_NEGATIVE] = Action(label, click)
    }
    override fun setNegativeButton(id: Int, click: DialogInterface.OnClickListener?) = setNegativeButton(context.getText(id), click)
    override fun setNeutralButton(label: CharSequence, click: DialogInterface.OnClickListener?) = apply {
        actions[DialogInterface.BUTTON_NEUTRAL] = Action(label, click)
    }
    override fun setItems(labels: Array<out CharSequence>, click: DialogInterface.OnClickListener) = apply {
        items = labels
        choose = click
    }
    fun setSingleChoiceItems(labels: Array<out CharSequence>, index: Int, click: DialogInterface.OnClickListener) =
        setItems(labels, click).apply { checked = index }

    override fun show() = apply {
        val owner = context.desktopDialogOwner()
        if (owner == null && platform && context is Activity && context !is MainActivity &&
            (context.application as WindowPrompt.Host).desktopMode()) {
            val panel = WindowPrompt.window(context, title.toString())
            message?.let(panel::addPromptMessage)
            content?.let(panel::addPromptContent)
            items?.forEachIndexed { index, label ->
                panel.addPromptItem(label.toString()) { choose?.onClick(panel, index) }
            }
            actions.forEach { (id, button) ->
                panel.action(button.label.toString(), id == DialogInterface.BUTTON_POSITIVE) {
                    button.click?.onClick(panel, id)
                    panel.dismiss()
                }
            }
            mobile = panel
            panel.show()
        } else if (owner == null) {
            val dialog = if (platform) platformDialog() else materialDialog()
            mobile = dialog
            dialog.setOnShowListener { shown?.invoke() }
            dialog.setOnCancelListener { cancelled?.invoke() }
            dialog.setOnDismissListener { closed?.invoke() }
            dialog.show()
        } else {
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
        content?.let { builder.setView(it) }
        items?.let { builder.setItems(it, choose) }
        actions[DialogInterface.BUTTON_NEGATIVE]?.let { builder.setNegativeButton(it.label, it.click) }
        actions[DialogInterface.BUTTON_NEUTRAL]?.let { builder.setNeutralButton(it.label, it.click) }
        actions[DialogInterface.BUTTON_POSITIVE]?.let { builder.setPositiveButton(it.label, it.click) }
    }.create()

    private fun spec(): DesktopMaterialDialogSpec {
        fun action(id: Int) = actions[id]?.let { button ->
            DesktopMaterialDialogAction(id.toString(), button.label) {
                cancelled = null
                button.click?.onClick(this, id)
            }
        }
        val labels = items.orEmpty()
        val radio = checked?.let { selected ->
            RadioGroup(context).apply {
                labels.forEachIndexed { index, label ->
                    addView(RadioButton(context).apply {
                        text = label
                        isChecked = selected == index
                        setOnClickListener { choose?.onClick(this@AppWindowDialog, index) }
                    })
                }
            }
        }
        return DesktopMaterialDialogSpec(
            title = title ?: context.desktopText("提示"),
            message = message,
            content = radio ?: content,
            items = if (radio != null) emptyList() else labels.mapIndexed { index, label ->
                DesktopMaterialDialogItem(label, {
                    cancelled = null
                    choose?.onClick(this, index)
                })
            },
            preferredHeightDp = when {
                content != null -> 480
                labels.isNotEmpty() -> (180 + labels.size * 54).coerceAtMost(560)
                else -> 300
            },
            negativeAction = action(DialogInterface.BUTTON_NEGATIVE),
            neutralAction = action(DialogInterface.BUTTON_NEUTRAL),
            positiveAction = action(DialogInterface.BUTTON_POSITIVE),
            onKey = { handle, code, event ->
                if (code == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP) handle.dismiss()
                code == KeyEvent.KEYCODE_ESCAPE
            },
            onDismissRequested = { cancelled?.invoke() },
            onDismiss = { closed?.invoke() },
        )
    }

    val window get() = requireNotNull(mobile?.window ?: context.desktopDialogOwner()?.window)

    fun getButton(which: Int): Button = when (val dialog = mobile) {
        is androidx.appcompat.app.AlertDialog -> dialog.getButton(which)
        is android.app.AlertDialog -> dialog.getButton(which)
        else -> requireNotNull(desktop).actionButton(which.toString())
    }

    override fun dismiss() {
        cancelled = null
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
