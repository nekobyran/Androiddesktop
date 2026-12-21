package io.github.androiddesktop

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun editWorkspaceName(context: Context, state: DesktopSpaces, id: Int, onSaved: () -> Unit) {
    val index = state.orderedIds().indexOf(id)
    if (index < 0) return
    val inset = MaterialSurfaceControls.dp(context, 24)
    val field = MaterialSurfaceControls.inputField(context, context.desktopText("工作区名称"))
    field.helperText = context.desktopText("有名称的工作区会保留。留空可移除名称。")
    val input = requireNotNull(field.editText)
    input.setText(state.name(id))
    input.selectAll()
    input.imeOptions = EditorInfo.IME_ACTION_DONE
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle("命名工作区 ${index + 1}")
        .setView(LinearLayout(context).apply {
            setPadding(inset, inset / 2, inset, 0)
            addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        .setNegativeButton(context.desktopText("取消"), null)
        .setPositiveButton(context.desktopText("保存"), null)
        .show()
    val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    input.doAfterTextChanged {
        val duplicate = state.nameTaken(id, it.toString())
        field.error = if (duplicate) context.desktopText("这个名称已被其他工作区使用") else null
        save.isEnabled = !duplicate
    }
    save.setOnClickListener {
        if (state.rename(id, input.text.toString())) {
            dialog.dismiss()
            onSaved()
        } else {
            field.error = context.desktopText("工作区已变化，请重新选择")
        }
    }
    input.setOnEditorActionListener { _, action, _ ->
        if (action != EditorInfo.IME_ACTION_DONE) false else {
            if (save.isEnabled) save.performClick()
            true
        }
    }
    input.requestFocus()
    androidx.core.view.WindowCompat.getInsetsController(requireNotNull(dialog.window), input)
        .show(androidx.core.view.WindowInsetsCompat.Type.ime())
}

internal fun showWorkspaceManager(context: Context, state: DesktopSpaces) {
    fun dp(value: Int) = MaterialSurfaceControls.dp(context, value)
    val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    val scroll = ScrollView(context).apply { addView(list, MATCH_PARENT, WRAP_CONTENT) }
    fun render(reveal: Int) {
        val ids = state.orderedIds()
        list.removeAllViews()
        ids.forEachIndexed { index, id ->
            val name = state.name(id)
            val label = name.ifEmpty { "工作区 ${index + 1}" }
            val empty = id !in state.assigned.values
            val spare = name.isEmpty() && empty && id != state.current
            val active = id == state.current
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(12), dp(6), dp(4), dp(6))
                background = Material3Tokens.surface(
                    if (active) Material3Tokens.SecondaryContainer else Material3Tokens.SurfaceContainer, dp(16))
            }
            val title = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                val ink = if (active) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurface
                addView(TextView(context).apply {
                    text = label
                    setTextColor(ink)
                    textSize = 15f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(context).apply {
                    text = listOfNotNull(
                        "第 ${index + 1} 位",
                        if (active) context.desktopText("当前") else null,
                        when {
                            !empty -> "${state.assigned.values.count { it == id }} 个窗口"
                            name.isNotEmpty() -> context.desktopText("保留空区")
                            else -> context.desktopText("空工作区")
                        },
                    ).joinToString(" · ")
                    setTextColor(if (active) ink else Material3Tokens.OnSurfaceVariant)
                    textSize = 12f
                })
                setOnClickListener { editWorkspaceName(context, state, id) { render(id) } }
            }
            row.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(BuiltinMaterialActions.icon(context, R.drawable.ic_edit_24, "命名$label").apply {
                setOnClickListener { title.performClick() }
            }, dp(48), dp(48))
            for (offset in listOf(-1, 1)) {
                val destination = index + offset
                val description = if (offset < 0) context.desktopText("上移") else context.desktopText("下移")
                row.addView(BuiltinMaterialActions.icon(context, R.drawable.ic_arrow_up_24, description + label).apply {
                    if (offset > 0) rotation = 180f
                    val neighbor = ids.getOrNull(destination)
                    isEnabled = !spare && neighbor != null && (neighbor == state.current ||
                        state.name(neighbor).isNotEmpty() || neighbor in state.assigned.values)
                    setOnClickListener {
                        state.reorder(id, destination)
                        render(id)
                    }
                }, dp(48), dp(48))
            }
            list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4) })
            if (id == reveal) row.post { row.requestRectangleOnScreen(android.graphics.Rect(0, 0, row.width, row.height)) }
        }
    }
    render(state.current)
    MaterialAlertDialogBuilder(context)
        .setTitle(context.desktopText("管理工作区"))
        .setView(scroll)
        .setPositiveButton(context.desktopText("完成"), null)
        .show()
}
