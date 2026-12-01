package io.github.androiddesktop

import io.github.androiddesktop.files.FileFamily
import io.github.androiddesktop.files.FileFormatRegistry

/**
 * Material file-category icons; file references never allocate bitmap thumbnails.
 * 需求 10：图标族直接取 [FileFormatRegistry]，与「类型文案 / 打开策略」保持同一份格式清单，
 * 新增后缀不会再出现「列表认得、图标是通用文件」的分裂。
 */
internal object DesktopFileIcons {
    fun iconRes(path: String): Int {
        return when (FileFormatRegistry.family(path)) {
            FileFamily.Image -> R.drawable.ic_desktop_file_image_24
            FileFamily.Video -> R.drawable.ic_desktop_file_video_24
            FileFamily.Audio -> R.drawable.ic_music_note_24
            FileFamily.Text, FileFamily.Word, FileFamily.Spreadsheet, FileFamily.Presentation,
            FileFamily.Pdf, FileFamily.Ebook, FileFamily.Web -> R.drawable.ic_desktop_file_description_24
            FileFamily.Apk -> R.drawable.ic_material_apps_24
            FileFamily.Archive, FileFamily.Other -> R.drawable.ic_desktop_file_24
        }
    }
}
