package io.github.androiddesktop.files

import io.github.androiddesktop.DesktopItemKind
import io.github.androiddesktop.R
import io.github.androiddesktop.RecycleBinStore

internal data class DesktopTrashSource(
    val entries: () -> List<RecycleBinStore.Entry>,
    val open: (RecycleBinStore.Entry) -> Unit,
    val clear: () -> Unit,
)

/** 不为桌面快捷方式伪造文件路径，避免被文件的批量操作选中。 */
internal data class DesktopTrashRow(
    val label: String,
    val icon: Int,
    val entry: RecycleBinStore.Entry? = null,
    val action: () -> Unit,
)

internal fun desktopTrashRows(
    source: DesktopTrashSource?,
    query: String,
): List<DesktopTrashRow> = buildList {
    if (source != null) {
        for (entry in source.entries()) {
            if (!entry.title.contains(query, ignoreCase = true)) continue
            val (label, icon) = when (entry.kind) {
                DesktopItemKind.App -> "桌面应用" to R.drawable.ic_apps_24
                DesktopItemKind.Folder -> "桌面文件夹" to R.drawable.ic_folder_24
                DesktopItemKind.File -> "桌面快捷方式" to R.drawable.ic_desktop_file_24
            }
            add(DesktopTrashRow(label, icon, entry) { source.open(entry) })
        }
        if (isNotEmpty() && query.isBlank()) {
            add(DesktopTrashRow("清空回收的桌面项目…", R.drawable.ic_delete_24, action = source.clear))
        }
    }
}
