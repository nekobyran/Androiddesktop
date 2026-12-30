package io.github.androiddesktop.files

import android.app.Activity
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.KotlinDesignActionMenu.Item
import io.github.androiddesktop.R
import io.github.androiddesktop.createDesktopMaterialTextField
import java.io.File

internal enum class NewFileKind(val label: String, val initialName: String, val extension: String, val icon: Int) {
    Text("文本文档", "新建文本文档", ".txt", R.drawable.ic_desktop_file_description_24),
    Markdown("Markdown 文档", "新建 Markdown 文档", ".md", R.drawable.ic_edit_note_24),
    Empty("空白文件", "新建文件", "", R.drawable.ic_desktop_file_24),
}

internal fun creationItems(
    onFolder: () -> Unit,
    onFile: ((NewFileKind) -> Unit)?,
    onArchive: (() -> Unit)?,
    shortcuts: List<Item> = emptyList(),
): List<Item> = buildList {
    add(Item(301, "新建文件夹", iconRes = R.drawable.ic_folder_add_24, onInvoke = onFolder))
    if (onFile != null) {
        val files = NewFileKind.entries.map { type ->
            Item(310 + type.ordinal, type.label, iconRes = type.icon) { onFile(type) }
        }
        add(Item(302, "新建", iconRes = R.drawable.ic_add_24, children = files + shortcuts))
    }
    if (onArchive != null) {
        add(Item(303, "创建压缩包…", iconRes = R.drawable.ic_archive_24, onInvoke = onArchive))
    }
}

internal fun showNewFileDialog(
    activity: Activity,
    host: DesktopMaterialDialogHost,
    controller: AndroidFileManagerController,
    parent: String,
    type: NewFileKind,
    onCreated: (File) -> Unit,
) {
    val field = createDesktopMaterialTextField(activity, "文件名", type.initialName + type.extension)
    field.input.setOnFocusChangeListener { _, focused ->
        if (focused && field.input.text.toString() == type.initialName + type.extension) {
            field.input.setSelection(0, type.initialName.length)
        }
    }
    host.showDesktopMaterialDialog(
        DesktopMaterialDialogSpec(
            title = type.initialName,
            content = field.layout,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("create", "创建", dismissAfterClick = false) { handle ->
                val name = field.input.text.toString().trim()
                val filename = when {
                    name.isBlank() || name == "." || name == ".." -> name
                    name.endsWith(type.extension, ignoreCase = true) -> name
                    else -> name + type.extension
                }
                handle.setActionEnabled("create", false)
                controller.createFile(parent, filename) { result ->
                    result.onSuccess { file ->
                        handle.dismiss()
                        controller.directoryChanged(parent)
                        onCreated(file)
                    }.onFailure {
                        field.layout.error = it.message ?: "无法创建文件"
                        handle.setActionEnabled("create", true)
                    }
                }
            },
            preferredWidthDp = 430,
            preferredHeightDp = 260,
        ),
    )
}
