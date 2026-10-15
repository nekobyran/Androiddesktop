package io.github.androiddesktop

import java.util.Locale

/** Material file-category icons; file references never allocate bitmap thumbnails. */
internal object DesktopFileIcons {
    fun iconRes(path: String): Int {
        val extension = path.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (extension) {
            "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "svg", "tif", "tiff" ->
                R.drawable.ic_desktop_file_image_24
            "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "wmv", "mpeg", "mpg" ->
                R.drawable.ic_desktop_file_video_24
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma" ->
                R.drawable.ic_music_note_24
            "pdf", "txt", "md", "doc", "docx", "odt", "rtf", "log", "json", "xml", "csv", "tsv",
            "xls", "xlsx", "ods", "ppt", "pptx", "odp", "epub", "html", "htm", "kt", "java",
            "js", "ts", "py", "rs", "sh", "yaml", "yml" ->
                R.drawable.ic_desktop_file_description_24
            else -> R.drawable.ic_desktop_file_24
        }
    }
}
