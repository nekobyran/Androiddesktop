package io.github.androiddesktop.files

import android.net.Uri
import io.github.androiddesktop.KotlinDesignActionMenu.Item
import io.github.androiddesktop.MainActivity
import io.github.androiddesktop.R
import io.github.androiddesktop.media.BuiltinMediaKind
import java.io.File

internal fun archiveContextActions(
    activity: MainActivity?,
    paths: List<String>,
    open: (ArchiveMode) -> Unit,
): List<Item> = buildList {
    if (paths.isEmpty()) return@buildList
    val actions = ArchiveMode.entries.filter { mode ->
        when (mode) {
            ArchiveMode.Extract -> paths.all { FileFormatRegistry.isBuiltinArchive(it) && !it.endsWith(".enc", true) }
            ArchiveMode.Decrypt -> paths.all { it.endsWith(".enc", true) }
            ArchiveMode.Separate -> paths.size > 1
            else -> true
        }
    }.map { mode ->
        Item(810 + mode.ordinal, mode.label, iconRes = R.drawable.ic_archive_24) { open(mode) }
    }
    add(Item(810, "压缩与解压", iconRes = R.drawable.ic_archive_24, children = actions))
    if (activity != null && paths.all { File(it).extension.lowercase() in BuiltinMediaKind.Image.extensions }) {
        val title = if (paths.size == 1) "添加图片组件" else "添加轮播组件"
        add(Item(820, title, iconRes = R.drawable.ic_desktop_file_image_24) {
            activity.widgetOwner.photoWidgets.add(paths.map { Uri.fromFile(File(it)) })
        })
    }
}
