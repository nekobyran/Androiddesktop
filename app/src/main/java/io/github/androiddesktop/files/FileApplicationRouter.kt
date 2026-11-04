package io.github.androiddesktop.files

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogItem
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.office.SelfOfficeFormats
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

enum class BuiltinFileApplication(val label: String) {
    Office("文档"), Spreadsheet("表格"), Audio("音乐"), Video("视频"), Image("图片"), Text("文本");
    val id get() = "builtin:${name.lowercase(Locale.ROOT)}"
}

data class FileApplicationChoice(val id: String, val label: String, val builtin: BuiltinFileApplication? = null)

/** Android URI grants, installed handlers and durable suffix defaults have one owner. */
class FileApplicationRouter(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val openBuiltin: (BuiltinFileApplication, Uri, String) -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "Androiddesktop-file-apps") }
    private val main = Handler(Looper.getMainLooper())
    private val defaultsFile = AtomicFile(File(activity.filesDir, "default-file-apps.json"))
    private var disposed = false

    companion object {
        val officeExtensions = SelfOfficeFormats.editableExtensions
        fun extension(title: String) = title.substringAfterLast('.', "").lowercase(Locale.ROOT)
        fun mimeType(title: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(title)) ?: "application/octet-stream"
        fun builtin(title: String, mimeType: String? = null): BuiltinFileApplication? {
            if (extension(title) in SelfOfficeFormats.spreadsheetExtensions) return BuiltinFileApplication.Spreadsheet
            if (extension(title) in SelfOfficeFormats.textExtensions) return BuiltinFileApplication.Office
            BuiltinMediaKind.detect(title, mimeType)?.let { return BuiltinFileApplication.valueOf(it.name) }
            // No usable suffix (for example an extension-less download): let the platform map the
            // provided MIME to an extension so Office documents such as PDF still resolve.
            val fromMime = mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }.orEmpty()
            if (fromMime in SelfOfficeFormats.spreadsheetExtensions) return BuiltinFileApplication.Spreadsheet
            if (fromMime in SelfOfficeFormats.textExtensions) return BuiltinFileApplication.Office
            return null
        }
    }

    private fun defaults(): JSONObject = if (defaultsFile.baseFile.exists()) {
        defaultsFile.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    } else JSONObject()

    private fun saveDefault(extension: String, id: String) {
        val value = defaults().put(extension, id)
        val output = defaultsFile.startWrite()
        try { output.write(value.toString().toByteArray(Charsets.UTF_8)); defaultsFile.finishWrite(output) }
        catch (error: Exception) { defaultsFile.failWrite(output); throw error }
    }

    private fun choices(title: String, mimeType: String): List<FileApplicationChoice> {
        val native = builtin(title, mimeType)?.let { listOf(FileApplicationChoice(it.id, "Androiddesktop ${it.label}", it)) }.orEmpty()
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://${activity.packageName}.fileprovider/selection"), mimeType)
        val external = activity.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map {
            FileApplicationChoice(ComponentName(it.activityInfo.packageName, it.activityInfo.name).flattenToString(), it.loadLabel(activity.packageManager).toString())
        }.distinctBy { it.id }.sortedBy { it.label }
        return native + external
    }

    private fun <T> load(action: () -> T, ready: (T) -> Unit) {
        worker.execute {
            val result = runCatching(action)
            main.post { if (!disposed) result.onSuccess(ready).onFailure(::showError) }
        }
    }

    fun open(file: File, title: String = file.name, choose: Boolean = false) {
        openSource(file = file, uri = Uri.fromFile(file), title = title, mimeType = mimeType(title), choose = choose)
    }

    /**
     * Open a system-managed source such as a DownloadManager content URI. The URI and MIME are used
     * as the platform supplied them: no path guessing, no cache copy standing in for the source.
     */
    fun open(uri: Uri, title: String, mimeType: String? = null, choose: Boolean = false) {
        val resolved = mimeType?.takeIf { it.isNotBlank() } ?: FileApplicationRouter.mimeType(title)
        openSource(file = null, uri = uri, title = title, mimeType = resolved, choose = choose)
    }

    private fun openSource(file: File?, uri: Uri, title: String, mimeType: String, choose: Boolean) {
        load({
            val available = choices(title, mimeType)
            val saved = defaults().optString(extension(title))
            val selected = if (saved.isEmpty()) available.firstOrNull { it.builtin != null } else available.find { it.id == saved }
            Triple(available, selected, saved)
        }) { (available, selected, saved) ->
            if (!choose && selected != null && saved != "ask") launch(selected, file, uri, title, mimeType)
            else showChoices(available, file, uri, title, mimeType)
        }
    }

    private fun showChoices(choices: List<FileApplicationChoice>, file: File?, uri: Uri, title: String, mimeType: String) {
        if (choices.isEmpty()) { showError(IllegalStateException("没有可打开 ${extension(title)} 文件的应用")); return }
        val always = MaterialCheckBox(activity).apply { text = "以后始终用此应用打开 .${extension(title)} 文件" }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = "打开方式 · $title", content = always,
            items = choices.map { choice -> DesktopMaterialDialogItem(choice.label, onClick = {
                if (always.isChecked) load({ saveDefault(extension(title), choice.id) }) { launch(choice, file, uri, title, mimeType) }
                else launch(choice, file, uri, title, mimeType)
            }) }, negativeAction = DesktopMaterialDialogAction("cancel", "取消")))
    }

    private fun launch(choice: FileApplicationChoice, file: File?, uri: Uri, title: String, mimeType: String) {
        if (choice.builtin != null) {
            // Keep the source URI while giving an extensionless system item the title suffix
            // needed by the application-specific entry point.
            val builtinTitle = if (extension(title).isEmpty()) {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "$title.$it" }
                    ?: title
            } else {
                title
            }
            openBuiltin(choice.builtin, if (file != null) Uri.fromFile(file) else uri, builtinTitle)
            return
        }
        try {
            // External apps need a grantable URI: our FileProvider for a local File, the system's own
            // content URI (already grantable) for a managed source.
            val target = if (file != null) FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file) else uri
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(target, mimeType); component = ComponentName.unflattenFromString(choice.id)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            })
        } catch (error: Exception) { showError(error) }
    }

    fun showSettings() {
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val suffixes = listOf("pdf", "docx", "doc", "odt", "xlsx", "pptx", "txt", "md", "csv", "json", "mp3", "wav", "flac", "mp4", "mkv", "webm", "jpg", "png", "webp", "gif", "zip", "apk")
        val suffix = MaterialAutoCompleteTextView(activity).apply {
            setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, suffixes)); setText("pdf", false)
            contentDescription = "文件后缀"; inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val application = MaterialAutoCompleteTextView(activity).apply { keyListener = null; contentDescription = "默认打开应用" }
        val status = TextView(activity).apply { setTextColor(Material3Tokens.OnSurfaceVariant); textSize = 12f }
        fun field(hintText: String, input: MaterialAutoCompleteTextView) = TextInputLayout(activity, null,
            com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = hintText; endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val suffixField = field("文件后缀", suffix)
        content.addView(suffixField)
        val query = MaterialButton(activity).apply { text = "查询此后缀"; isAllCaps = false }
        content.addView(query)
        content.addView(field("默认打开应用", application)); content.addView(status)
        var generation = 0
        var available = emptyList<FileApplicationChoice>()
        var loadedSuffix: String? = null
        suffix.doAfterTextChanged {
            generation++
            loadedSuffix = null
            application.isEnabled = false
            status.text = "请查询此后缀后选择默认应用。"
        }
        fun refresh() {
            val current = suffix.text.toString().trim().removePrefix(".").lowercase(Locale.ROOT)
            if (current.isEmpty() || current.any { it.isWhitespace() || it == '/' || it == '\\' }) { suffixField.error = "请输入有效的文件后缀"; return }
            suffixField.error = null; suffix.setText(current, false)
            val version = ++generation
            application.isEnabled = false; status.text = "正在读取可用应用…"
            // The settings list queries installed handlers for the chosen suffix, so it needs the
            // same MIME the open path would use for a file carrying that suffix.
            load({ choices("file.$current", mimeType("file.$current")) to defaults().optString(current) }) { (handlers, id) ->
                if (version == generation) {
                    loadedSuffix = current
                    available = listOf(FileApplicationChoice("ask", "每次询问")) + handlers
                    application.setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, available.map { it.label }))
                    application.setText(available.find { it.id == id }?.label ?: handlers.firstOrNull { it.builtin != null }?.label ?: "每次询问", false)
                    application.isEnabled = true; status.text = "选择后自动保存，仅影响 .${current} 文件。"
                }
            }
        }
        suffix.setOnItemClickListener { _, _, _, _ -> refresh() }
        query.setOnClickListener { refresh() }
        suffix.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { refresh(); true } else false }
        application.setOnItemClickListener { _, _, position, _ ->
            val current = loadedSuffix ?: return@setOnItemClickListener
            val selected = available[position]
            val version = generation
            load({ saveDefault(current, selected.id) }) {
                if (version == generation) status.text = ".${current} → ${selected.label}"
            }
        }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = "默认打开应用", content = content,
            positiveAction = DesktopMaterialDialogAction("done", "完成"), onDismiss = { generation++ }))
        refresh()
    }

    private fun showError(error: Throwable) = dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = "无法打开文件",
        message = error.message, positiveAction = DesktopMaterialDialogAction("close", "关闭")))

    fun dispose() { disposed = true; worker.shutdown() }
}
