package io.github.androiddesktop.office

import android.app.Activity
import android.net.Uri
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.R
import io.github.androiddesktop.files.AndroidFileManagerController
import java.util.Locale

/** Shared chooser for app-owned document and media flows. */
class OfficeFilePicker(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val controller: AndroidFileManagerController,
) {
    fun open(
        title: String,
        extensions: Set<String>,
        cancelled: () -> Unit = {},
        selected: (OfficeSource) -> Unit,
    ) = NativeFileManagerPicker(activity, dialogs, controller, title, extensions, false, false, cancelled) {
        selected(it.single())
    }.show()

    fun openMultiple(
        title: String,
        extensions: Set<String>,
        allowEmpty: Boolean = false,
        cancelled: () -> Unit = {},
        selected: (List<OfficeSource>) -> Unit,
    ) = NativeFileManagerPicker(activity, dialogs, controller, title, extensions, true, allowEmpty, cancelled,
        selected = selected).show()

    fun save(
        name: String,
        requiredExtension: String? = null,
        cancelled: () -> Unit,
        selected: (Uri) -> Unit,
    ) = NativeFileManagerPicker(
        activity = activity,
        dialogs = dialogs,
        controller = controller,
        title = activity.getString(R.string.media_save_file_copy),
        extensions = emptySet(),
        multiple = false,
        allowEmpty = false,
        cancelled = cancelled,
        saveName = requiredExtension?.let { SelfOfficeFormats.documentFileName(name, it) } ?: name,
        requiredExtension = requiredExtension?.trim()?.trimStart('.')?.lowercase(Locale.ROOT),
    ) { selected(it.single().uri) }.show()
}
