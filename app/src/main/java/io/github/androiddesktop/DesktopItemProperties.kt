package io.github.androiddesktop

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import android.os.UserHandle
import android.text.format.Formatter
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import java.io.File

/** Properties for one desktop reference; the host owns storage and navigation. */
class DesktopItemProperties(
    private val context: Context,
    private val host: DesktopMaterialDialogHost,
    private val record: DesktopItemRecord,
    private val icon: Drawable?,
    private val onChooseIcon: (ImageView) -> Unit,
    private val onOpenLocation: (String) -> Unit,
    private val onSave: (String, (Result<Unit>) -> Unit) -> Unit,
) {
    fun show() {
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val isFile = record.kind == DesktopItemKind.File
        val isBuiltin = !isFile && record.packageName.startsWith("io.github.androiddesktop.internal.")
        val appInfo = if (isFile) null else runCatching {
            context.packageManager.getApplicationInfo(
                if (isBuiltin) context.packageName else record.packageName, 0,
            )
        }.getOrNull()
        val sameUser = record.userId == android.os.Process.myUid() / 100_000
        val aswFile = record.filePath?.takeIf { it.startsWith("/asw/") }?.let { File(LinuxEnvironment(context).aswDir(), it.removePrefix("/asw/")) }
        val location = if (isFile) (aswFile ?: record.filePath?.let(::File))?.parent else if (sameUser) appInfo?.dataDir else {
            val targetInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) runCatching {
                val user = UserHandle.getUserHandleForUid(record.userId * 100_000)
                context.getSystemService(LauncherApps::class.java)?.getApplicationInfo(record.packageName, 0, user)
            }.getOrNull() else null
            targetInfo?.dataDir ?: appInfo?.dataDir?.let { path ->
                val match = Regex("^(/(?:data|mnt/expand/[^/]+)/user(?:_de)?/)[0-9]+/([^/]+)$").matchEntire(path)
                when {
                    match != null && match.groupValues[2] == record.packageName ->
                        "${match.groupValues[1]}${record.userId}/${match.groupValues[2]}"
                    path == "/data/data/${record.packageName}" -> "/data/user/${record.userId}/${record.packageName}"
                    else -> null
                }
            }
        }
        val file = aswFile ?: record.filePath?.let(::File)
        val bytes = if (isFile) file?.takeIf { it.isFile && it.canRead() }?.length() else appInfo?.let { info ->
            (listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()).map(::File)
                .takeIf { paths -> paths.all { it.isFile && it.canRead() } }?.sumOf { it.length() }
        }
        val size = bytes?.let {
            if (it < 1000) "$it B" else "${Formatter.formatFileSize(context, it)} ($it B)"
        } ?: context.getString(R.string.desktop_properties_unavailable)
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val iconRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setImageDrawable(icon) }
        iconRow.addView(image, LinearLayout.LayoutParams(dp(56), dp(56)))
        iconRow.addView(MaterialButton(context).apply {
            setText(R.string.desktop_properties_change_icon)
            setOnClickListener { onChooseIcon(image) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(12) })
        content.addView(iconRow)
        val field = createDesktopMaterialTextField(context, context.getString(R.string.desktop_properties_name), record.title)
        content.addView(field.layout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        fun line(value: CharSequence) {
            content.addView(TextView(context).apply {
                text = value
                setTextColor(Material3Tokens.OnSurfaceVariant)
                textSize = 13f
                setTextIsSelectable(true)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        val hint = when {
            aswFile != null -> R.string.desktop_properties_asw_hint
            isFile -> R.string.desktop_properties_file_hint
            else -> R.string.desktop_properties_app_hint
        }
        line(context.getString(hint))
        val locationLabel = if (isFile) R.string.desktop_properties_location else R.string.desktop_properties_private_location
        val displayLocation = if (aswFile != null) record.filePath?.let(::File)?.parent else location
        line(context.getString(locationLabel) + ": " + (displayLocation ?: context.getString(R.string.desktop_properties_unavailable)))
        if (!isFile) line(context.getString(R.string.desktop_properties_private_hint))
        line(context.getString(if (isFile) R.string.desktop_properties_size else R.string.desktop_properties_apk_size, size))
        val canOpenFileLocation = location != null && (aswFile == null ||
            record.filePath?.startsWith("/asw/prefix/drive_c/") == true)
        if (isFile && canOpenFileLocation) content.addView(MaterialButton(context).apply {
            setText(R.string.desktop_properties_open_location)
            setOnClickListener { onOpenLocation(requireNotNull(location)) }
        })
        if (isFile && aswFile != null && record.filePath?.startsWith("/asw/prefix/drive_c/") == true) {
            content.addView(MaterialButton(context).apply {
                setText(R.string.desktop_properties_open_asw_drive)
                setOnClickListener { onOpenLocation(File(context.filesDir, "asw/prefix/drive_c").absolutePath) }
            })
        }
        if (isBuiltin) {
            val documents = File(context.filesDir, "documents").absolutePath
            line(context.getString(R.string.desktop_properties_documents_location) + ": " + documents)
            content.addView(MaterialButton(context).apply {
                setText(R.string.desktop_properties_open_documents)
                setOnClickListener { onOpenLocation(documents) }
            })
        }
        if (!isFile && !isBuiltin) {
            val sharedRoot = if (sameUser) Environment.getExternalStorageDirectory()
                else File("/storage/emulated/${record.userId}")
            val sharedData = File(sharedRoot, "Android/data/${record.packageName}")
            line(context.getString(R.string.desktop_properties_shared_location) + ": " + sharedData.absolutePath)
            if (!sameUser) line(context.getString(R.string.desktop_properties_other_user_hint))
            content.addView(MaterialButton(context).apply {
                setText(R.string.desktop_properties_shared_data)
                setOnClickListener { onOpenLocation(sharedData.absolutePath) }
            })
        }
        host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = context.getString(R.string.desktop_properties_title), content = content,
            negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
            positiveAction = DesktopMaterialDialogAction("save", context.getString(android.R.string.ok), dismissAfterClick = false) { handle ->
                val name = field.input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    field.layout.error = context.getString(R.string.desktop_properties_invalid_name)
                } else {
                    field.layout.error = null
                    handle.setActionEnabled("save", false)
                    onSave(name) { result ->
                        result.onSuccess { handle.dismiss() }.onFailure {
                            field.layout.error = it.message ?: context.getString(R.string.desktop_properties_unavailable)
                            handle.setActionEnabled("save", true)
                        }
                    }
                }
            }, preferredWidthDp = 500, preferredHeightDp = if (isFile) 450 else 500,
        ))
    }
}
