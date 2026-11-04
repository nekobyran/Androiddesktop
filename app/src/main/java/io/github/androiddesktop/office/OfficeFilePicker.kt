package io.github.androiddesktop.office

import android.app.Activity
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.R
import java.io.File

/** Application-owned chooser; the existing file controller owns enumeration and permission IO. */
class OfficeFilePicker(private val activity: Activity, private val dialogs: DesktopMaterialDialogHost,
    private val controller: AndroidFileManagerController) {
    fun open(
        title: String,
        extensions: Set<String>,
        cancelled: () -> Unit = {},
        selected: (OfficeSource) -> Unit,
    ) = show(title, extensions, null, cancelled, selected = selected)

    fun save(
        name: String,
        requiredExtension: String? = null,
        cancelled: () -> Unit,
        selected: (Uri) -> Unit,
    ) = show(
        activity.getString(R.string.media_save_file_copy),
        emptySet(),
        requiredExtension?.let { SelfOfficeFormats.documentFileName(name, it) } ?: name,
        cancelled,
        requiredExtension?.trim()?.trimStart('.')?.lowercase(),
    ) { selected(it.uri) }

    private fun show(title: String, extensions: Set<String>, saveName: String?, cancelled: () -> Unit,
        requiredExtension: String? = null, selected: (OfficeSource) -> Unit) {
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        val content = LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL }
        val locations = controller.locations.map { it.label to it.path }
        val locationInput = MaterialAutoCompleteTextView(activity).apply {
            setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, locations.map { it.first }))
            inputType=0; setText(locations.first().first, false)
            contentDescription="文档位置"
        }
        content.addView(TextInputLayout(activity).apply {
            hint="位置"; endIconMode=TextInputLayout.END_ICON_DROPDOWN_MENU; addView(locationInput)
        })
        val up = MaterialButton(activity).apply { text="上一级"; isAllCaps=false }
        content.addView(up)
        val path = TextView(activity).apply { maxLines=2; textSize=12f }
        content.addView(path)
        val status = TextView(activity).apply { textSize=12f }
        val progress = CircularProgressIndicator(activity).apply { isIndeterminate=true }
        content.addView(progress, LinearLayout.LayoutParams(dp(28), dp(28)))
        var currentPath=locations.first().second
        var entries=emptyList<AndroidFileManagerController.FileEntry>()
        var generation=0
        var dismissed=false
        var accepted=false
        lateinit var handle: DesktopMaterialDialogHandle
        lateinit var navigate: (String) -> Unit
        fun accept(value: OfficeSource) { accepted=true; handle.dismiss(); selected(value) }
        val adapter=Entries { entry ->
            if (entry.isDirectory) navigate(entry.path)
            else if (saveName == null) controller.prepareForOpen(entry) { result ->
                if (!dismissed) result.onSuccess { accept(OfficeSource(Uri.fromFile(it), entry.name)) }
                    .onFailure { status.text=it.message }
            }
        }
        content.addView(RecyclerView(activity).apply {
            layoutManager=LinearLayoutManager(activity); this.adapter=adapter
        }, LinearLayout.LayoutParams(-1, dp(220)))
        content.addView(status)
        val nameInput=TextInputEditText(activity).apply { setText(saveName.orEmpty()); setSingleLine() }
        val nameField=TextInputLayout(activity).apply { hint="文件名"; addView(nameInput) }
        if (saveName != null) content.addView(nameField)
        navigate = { destination ->
            handle.setActionEnabled("save", false)
            val version=++generation; progress.visibility=View.VISIBLE; status.text="正在读取…"
            controller.listDirectory(destination) { result -> if (!dismissed && version==generation) {
                progress.visibility=View.GONE
                result.onSuccess { listing ->
                    currentPath=listing.path; entries=listing.entries; path.text=currentPath
                    adapter.submitList(entries.filter { it.isDirectory || extensions.isEmpty() || it.name.substringAfterLast('.', "").lowercase() in extensions })
                    up.isEnabled=listing.parentPath != null
                    status.text=if (entries.isEmpty()) "文件夹为空" else "${entries.size} 项"
                    handle.setActionEnabled("save", true)
                }.onFailure { status.text="无法访问此位置：${it.message}" }
            } }
        }
        up.setOnClickListener { File(currentPath).parent?.let(navigate) }
        locationInput.setOnItemClickListener { _, _, index, _ -> navigate(locations[index].second) }
        val saveAction=if (saveName == null) null else DesktopMaterialDialogAction("save", "保存", dismissAfterClick=false) {
            val name=nameInput.text.toString().trim()
            if (name.isBlank() || name=="." || name==".." || '/' in name || '\\' in name) nameField.error="请输入有效的文件名"
            else if (requiredExtension != null &&
                !name.endsWith(".$requiredExtension", ignoreCase = true)) {
                nameField.error="此文档只能另存为 .$requiredExtension 文件"
            }
            else {
                nameField.error=null
                val target=OfficeSource(Uri.fromFile(File(currentPath, name)), name)
                if (entries.any { it.name==name }) dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                    title="替换已有文件？", message=name,
                    negativeAction=DesktopMaterialDialogAction("cancel", "取消"),
                    positiveAction=DesktopMaterialDialogAction("replace", "替换") { accept(target) }))
                else accept(target)
            }
        }
        handle=dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title=title, content=content,
            preferredWidthDp=620, preferredHeightDp=650,
            negativeAction=DesktopMaterialDialogAction("cancel", "取消"), positiveAction=saveAction,
            onDismiss={ dismissed=true; generation++; if (!accepted) cancelled() }))
        navigate(currentPath)
    }

    private class Entries(private val open: (AndroidFileManagerController.FileEntry) -> Unit) :
        ListAdapter<AndroidFileManagerController.FileEntry, Entries.Holder>(object : DiffUtil.ItemCallback<AndroidFileManagerController.FileEntry>() {
            override fun areItemsTheSame(a: AndroidFileManagerController.FileEntry, b: AndroidFileManagerController.FileEntry) = a.path==b.path
            override fun areContentsTheSame(a: AndroidFileManagerController.FileEntry, b: AndroidFileManagerController.FileEntry) = a==b
        }) {
        class Holder(val button: MaterialButton) : RecyclerView.ViewHolder(button)
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(MaterialButton(parent.context).apply {
            isAllCaps=false; gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            layoutParams=RecyclerView.LayoutParams(-1, -2)
        })
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry=getItem(position); holder.button.text=(if (entry.isDirectory) "文件夹 · " else "") + entry.name
            holder.button.setOnClickListener { open(entry) }
        }
    }
}
