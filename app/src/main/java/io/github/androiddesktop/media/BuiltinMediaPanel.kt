package io.github.androiddesktop.media

import android.app.Activity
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
    Audio(setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma")),
    Video(setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "avi")),
    Image(setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")),
    Text(setOf("txt", "log", "md", "csv", "json", "xml", "ini", "conf", "yaml", "yml"));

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

internal fun materialAction(
    activity: Activity,
    label: String,
    icon: Int = 0,
    onClick: () -> Unit,
): MaterialButton = MaterialButton(activity).apply {
    text = label
    if (icon != 0) {
        setIconResource(icon)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    }
    minWidth = 0
    minimumWidth = 0
    isAllCaps = false
    setOnClickListener { onClick() }
    contentDescription = label
}

internal fun materialIconAction(activity: Activity, label: String, icon: Int, onClick: () -> Unit): MaterialButton =
    materialAction(activity, label, icon, onClick).apply {
        text = ""
        iconTint = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        iconSize = mediaDp(22)
        iconPadding = 0
        insetTop = 0; insetBottom = 0
        setPadding(mediaDp(12), 0, mediaDp(12), 0)
        cornerRadius = mediaDp(24)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
        contentDescription = label
        if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = label
        layoutParams = LinearLayout.LayoutParams(mediaDp(48), mediaDp(48)).apply { marginEnd = mediaDp(4) }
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
