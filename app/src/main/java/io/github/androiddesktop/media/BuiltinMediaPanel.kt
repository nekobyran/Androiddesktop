package io.github.androiddesktop.media

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.Material3Tokens

/**
 * A single native panel hosted inside an existing desktop managed window.
 * Lifecycle and close decisions belong to the desktop host, not to another Activity.
 */
abstract class BuiltinMediaPanel(activity: Activity) : FrameLayout(activity) {
    open val hasUnsavedChanges: Boolean get() = false
    abstract fun setForeground(value: Boolean)
    open fun pause() = setForeground(false)
    abstract fun dispose()
    open fun confirmClose(close: () -> Unit) = close()
}

enum class BuiltinMediaKind(val extensions: Set<String>) {
    // 需求 10：这里同时是内置播放器「打开」筛选器与 FileFormatRegistry 的唯一格式清单，
    // 新增后缀只改这一处，避免出现文件管理器认、播放器筛不到的分裂结论。
    // 解码失败时面板提供「用系统应用打开」兜底，因此这里可以放宽到常见容器。
    Audio(setOf("mp3", "m4a", "m4b", "m4r", "aac", "ac3", "eac3", "mka", "weba", "3ga", "wav", "wave",
        "flac", "ogg", "oga", "opus", "wma", "amr", "aiff", "aif", "ape", "au", "wv", "mid", "midi", "dsf", "dff")),
    Video(setOf("mp4", "m4v", "mov", "qt", "mkv", "webm", "3gp", "3g2", "avi", "flv", "f4v", "wmv", "mpeg", "mpg",
        // 不含 .ts：与 TypeScript 后缀冲突，registry 中 .ts 归文本族。
        "m2ts", "m2v", "mts", "ogv", "rmvb", "rm", "asf", "vob", "divx", "xvid")),
    Image(setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "tif", "tiff", "ico", "dng", "cr2", "nef", "wbmp")),
    // 与 FileFormatRegistry.textExtensions 保持同一份清单：文本应用自己的「打开」筛选器
    // 直接使用本集合，漏项（mjs/jsx/tsx/zsh/cmake）会让这些文件在内置文本应用里选不到。
    Text(setOf("txt", "text", "log", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml", "ini", "cfg", "conf",
        "properties", "toml", "yaml", "yml", "env", "srt", "ass", "vtt", "kt", "kts", "java", "js", "mjs", "ts",
        "jsx", "tsx", "py", "rs", "go", "c", "h", "cpp", "hpp", "cs", "php", "rb", "lua", "sh", "bash", "zsh",
        "bat", "ps1", "sql", "gradle", "cmake", "css", "scss", "less", "diff", "patch",
        "rst", "tex", "proto", "graphql", "gql", "vue", "svelte", "dart", "swift", "scala", "pl", "asm",
        "sol", "tf", "hcl"));

    companion object {
        fun detect(title: String, mimeType: String? = null): BuiltinMediaKind? {
            val extension = title.substringAfterLast('.', "").lowercase()
            return when {
                mimeType?.startsWith("audio/") == true ||
                    extension in Audio.extensions -> Audio
                mimeType?.startsWith("video/") == true ||
                    extension in Video.extensions -> Video
                mimeType?.startsWith("image/") == true ||
                    extension in Image.extensions -> Image
                mimeType?.startsWith("text/") == true ||
                    extension in Text.extensions -> Text
                else -> null
            }
        }
    }
}

object BuiltinMediaPanels {
    fun create(
        activity: Activity,
        dialogs: DesktopMaterialDialogHost,
        uri: Uri,
        title: String,
        kind: BuiltinMediaKind,
        onSaveAs: ((NativeTextEditorPanel, String) -> Unit)? = null,
        onSaveImageCopy: ((NativeImageViewerPanel, String) -> Unit)? = null,
        onPickVideoClip: (((Uri, String) -> Unit) -> Unit)? = null,
        onPickVideoExportTarget: ((String, (Uri) -> Unit) -> Unit)? = null,
    ): BuiltinMediaPanel = when (kind) {
        BuiltinMediaKind.Audio -> NativeMediaPlayerPanel(activity, dialogs, uri, title, audioOnly = true)
        BuiltinMediaKind.Video -> NativeMediaPlayerPanel(activity, dialogs, uri, title, audioOnly = false,
            onPickClip = onPickVideoClip, onPickExportTarget = onPickVideoExportTarget)
        BuiltinMediaKind.Image -> NativeImageViewerPanel(activity, dialogs, uri, title, onSaveCopy = onSaveImageCopy)
        BuiltinMediaKind.Text -> NativeTextEditorPanel(activity, dialogs, uri, title, onSaveAs)
    }
}

internal fun View.mediaDp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

/**
 * 需求 10：内置编辑器解码失败（例如非常见编码或容器）时的系统应用兜底。
 * file:// 走应用自己的 FileProvider，content:// 直接透传并附带读权限。
 */
internal fun openMediaWithSystemApp(activity: Activity, source: Uri, title: String): Boolean = runCatching {
    val target = if (source.scheme == "file") {
        androidx.core.content.FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            java.io.File(requireNotNull(source.path)),
        )
    } else source
    activity.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(target, io.github.androiddesktop.files.FileFormatRegistry.mimeType(title))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        },
    )
    true
}.getOrDefault(false)

internal fun materialAction(
    activity: Activity,
    label: String,
    icon: Int = 0,
    onClick: () -> Unit,
): MaterialButton = MaterialButton(activity).apply {
    text = label
    textSize = 12f
    isAllCaps = false
    // 圆角 = 高度一半，保证两侧全圆的胶囊；高度不足时也不出现小圆角矩形。
    cornerRadius = mediaDp(24)
    backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
    setTextColor(Material3Tokens.OnSurface)
    if (icon != 0) {
        setIconResource(icon)
        iconTint = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurface)
        iconSize = mediaDp(18)
        iconPadding = mediaDp(6)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    }
    minWidth = 0
    minimumWidth = 0
    minHeight = mediaDp(48)
    minimumHeight = mediaDp(48)
    insetTop = 0
    insetBottom = 0
    setPadding(mediaDp(16), 0, mediaDp(16), 0)
    setOnClickListener { onClick() }
    contentDescription = label
    if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = label
}

/**
 * 纯图标工具条按钮：无文字、圆形 ripple 触达区，图标来自 Material Icons。
 * 触达区固定 48dp（满足最小可点击尺寸），圆角取 24dp 得到正圆。
 */
internal fun materialIconAction(activity: Activity, label: String, icon: Int, onClick: () -> Unit): MaterialButton =
    materialAction(activity, label, icon, onClick).apply {
        text = ""
        iconTint = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        iconSize = mediaDp(20)
        iconPadding = 0
        insetTop = 0; insetBottom = 0
        setPadding(0, 0, 0, 0)
        cornerRadius = mediaDp(24)
        backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
        rippleColor = android.content.res.ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(Material3Tokens.Primary, 56),
        )
        contentDescription = label
        if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = label
        layoutParams = LinearLayout.LayoutParams(mediaDp(48), mediaDp(48)).apply { marginEnd = mediaDp(2) }
    }

internal fun statusLabel(activity: Activity): TextView = TextView(activity).apply {
    gravity = Gravity.CENTER_VERTICAL
    textSize = 12f
    setTextColor(Material3Tokens.OnSurfaceVariant)
    setPadding(mediaDp(12), mediaDp(6), mediaDp(12), mediaDp(6))
    maxLines = 2
}

internal fun toolStrip(activity: Activity): LinearLayout = LinearLayout(activity).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(mediaDp(8), mediaDp(4), mediaDp(8), mediaDp(4))
    setBackgroundColor(Material3Tokens.SurfaceContainerLow)
}
