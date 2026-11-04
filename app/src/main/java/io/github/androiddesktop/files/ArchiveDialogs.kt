package io.github.androiddesktop.files

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.createDesktopMaterialTextField
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Application-owned ZIP dialogs. Native operations run away from the UI thread. */
internal class ArchiveDialogs(
    private val activity: Activity,
    private val controller: AndroidFileManagerController,
    private val host: DesktopMaterialDialogHost,
    private val onOpen: (File, String, Boolean) -> Unit,
    private val onChanged: () -> Unit,
    private val onError: (String, Throwable) -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val active = mutableSetOf<AtomicBoolean>()
    private var closed = false

    private data class ArchiveRow(val label: String, val path: String, val directory: Boolean = false)

    private fun listView(description: String): RecyclerView = RecyclerView(activity).apply {
        contentDescription = description
        layoutManager = LinearLayoutManager(activity)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220))
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun actionList(rows: List<ArchiveRow>, action: (ArchiveRow) -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(listView("archive-directory-list").apply {
                adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount() = rows.size
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                        val button = MaterialButton(activity).apply {
                            isAllCaps = false
                            gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            minHeight = dp(48)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(Material3Tokens.OnSurface)
                            backgroundTintList = ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
                            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 54))
                            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        }
                        return object : RecyclerView.ViewHolder(button) {}
                    }
                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                        val row = rows[position]
                        (holder.itemView as MaterialButton).apply {
                            text = row.label
                            setOnClickListener { action(row) }
                        }
                    }
                }
            })
        }

    fun dispose() { closed = true; active.forEach { it.set(false) }; active.clear(); worker.shutdown() }

    private fun execute(title: String, request: JSONObject, refreshOnStop: Boolean = false, partialExtraction: Boolean = false, done: (JSONObject) -> Unit) {
        if (closed) return
        val running = AtomicBoolean(true)
        active.add(running)
        val label = TextView(activity).apply { text = "正在处理…" }
        val progress = LinearProgressIndicator(activity).apply { isIndeterminate = true }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = title, content = content,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消") { running.set(false) },
            onDismiss = { running.set(false) },
        ))
        worker.execute {
            val result = runCatching {
                val listener = object : DesktopCoreNative.ArchiveProgress {
                    private var lastUpdate = 0L
                    override fun onProgress(done: Long, total: Long): Boolean {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastUpdate >= 100) {
                            lastUpdate = now
                            main.post {
                                if (running.get() && !closed) {
                                    progress.isIndeterminate = total <= 0
                                    if (total > 0) { progress.max = 1000; progress.progress = ((done.toDouble() / total * 1000).toInt().coerceIn(0, 1000)) }
                                    label.text = if (total > 0) "${done} / ${total} 字节" else "正在处理…"
                                }
                            }
                        }
                        return running.get()
                    }
                }
                JSONObject(DesktopCoreNative.archiveCommand(request.toString(), listener))
            }
            main.post {
                val cancelled = !running.get()
                dialog.dismiss()
                active.remove(running)
                if (!closed) {
                    if (cancelled) {
                        if (refreshOnStop) onChanged()
                        val message = if (partialExtraction) "已取消；已完成的解压文件会保留" else "已取消，已完成的结果会保留"
                        onError(title, IllegalStateException(message))
                    } else {
                        result.onSuccess(done).onFailure { error ->
                            if (refreshOnStop) onChanged()
                            val message = error.message ?: error.javaClass.simpleName
                            if (partialExtraction && !message.contains("已完成的解压文件会保留")) {
                                onError(title, IllegalStateException("$message；已完成的解压文件会保留", error))
                            } else onError(title, error)
                        }
                    }
                }
            }
        }
    }

    fun create(directory: String, entries: List<AndroidFileManagerController.FileEntry>) {
        if (closed) return
        val name = createDesktopMaterialTextField(activity, "ZIP 文件名", "压缩文件.zip")
        val selection = linkedSetOf<String>()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(name.layout)
            addView(TextView(activity).apply { text = "选择文件或文件夹（仅支持应用可直接访问的位置）" })
            addView(listView("archive-create-list").apply {
                adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount() = entries.size
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                        val checkbox = MaterialCheckBox(activity).apply {
                            minHeight = dp(48)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        }
                        return object : RecyclerView.ViewHolder(checkbox) {}
                    }
                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                        val entry = entries[position]
                        (holder.itemView as MaterialCheckBox).apply {
                            setOnCheckedChangeListener(null)
                            text = entry.name
                            contentDescription = "archive-select-${entry.path}"
                            isChecked = selection.contains(entry.path)
                            setOnCheckedChangeListener { _, checked ->
                                if (checked) selection.add(entry.path) else selection.remove(entry.path)
                            }
                        }
                    }
                }
            })
        }
        host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = "创建 ZIP", content = column,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("create", "创建", dismissAfterClick = false) { handle ->
                val filename = name.input.text?.toString()?.trim().orEmpty()
                if (selection.isEmpty() || filename.isEmpty() || filename == "." || filename == ".." || filename.contains('/') || filename.contains('\\')) {
                    onError("创建 ZIP", IllegalArgumentException("请选择项目并填写有效文件名"))
                } else {
                    handle.dismiss()
                    val target = File(directory, if (filename.endsWith(".zip", true)) filename else "$filename.zip")
                    execute("创建 ZIP", JSONObject().put("action", "create").put("sources", JSONArray(selection.toList())).put("destination", target.absolutePath), refreshOnStop = true) { DesktopFeedback.show(activity.window.decorView, "ZIP 已创建"); onChanged() }
                }
            }, preferredHeightDp = 500))
    }

    fun browse(archive: File, initialDirectory: String) {
        execute("读取 ZIP", JSONObject().put("action", "list").put("archive", archive.absolutePath)) { result ->
            val array = result.getJSONArray("entries")
            val names = (0 until array.length()).map { array.getJSONObject(it).getString("name") }
            showDirectory(archive, names, "", initialDirectory)
        }
    }

    private fun showDirectory(archive: File, names: List<String>, prefix: String, initialDirectory: String) {
        if (closed) return
        val children = mutableMapOf<String, Boolean>()
        for (name in names) {
            if (!name.startsWith(prefix) || name == prefix) continue
            val remainder = name.removePrefix(prefix)
            val child = remainder.substringBefore('/')
            if (child.isNotEmpty()) children[child] = (children[child] == true || '/' in remainder)
        }
        val rows = children.keys.sorted().map { child ->
            val directory = children.getValue(child)
            ArchiveRow((if (directory) "文件夹  " else "文件  ") + child, prefix + child, directory)
        }
        lateinit var handle: DesktopMaterialDialogHandle
        val list = actionList(rows) { row ->
            handle.dismiss()
            if (row.directory) showDirectory(archive, names, "${row.path}/", initialDirectory) else openEntry(archive, row.path)
        }
        handle = host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = archive.name,
            message = "/$prefix", content = list,
            negativeAction = DesktopMaterialDialogAction("close", if (prefix.isEmpty()) "关闭" else "上一级") {
                if (prefix.isNotEmpty()) showDirectory(archive, names, prefix.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }, initialDirectory)
            }, positiveAction = DesktopMaterialDialogAction("extract", "解压到…") {
                val start = if (initialDirectory.contains("/Android/data") || initialDirectory.contains("/Android/obb")) controller.documentsRoot.absolutePath else initialDirectory
                chooseDestination(archive, start)
            },
            preferredHeightDp = 500))
    }

    private fun openEntry(archive: File, entry: String) {
        if (closed) return
        val cache = File(activity.cacheDir, "file_manager_open/archive/${UUID.randomUUID()}")
        if (!cache.mkdirs()) { onError("打开 ZIP 文件", IllegalStateException("无法创建缓存目录")); return }
        execute("准备打开", JSONObject().put("action", "extract").put("archive", archive.absolutePath)
            .put("destination", cache.absolutePath).put("entry", entry)) {
            onOpen(File(cache, entry), entry.substringAfterLast('/'), false)
        }
    }

    private fun chooseDestination(archive: File, path: String) {
        if (closed) return
        controller.listDirectory(path) { result ->
            if (closed) return@listDirectory
            result.onFailure { onError("读取目标目录", it) }.onSuccess { listing ->
                val items = buildList {
                    listing.parentPath?.let { parent -> add(ArchiveRow("上一级", parent)) }
                    controller.locations.filter { !it.restricted && it.path != path }.forEach { location ->
                        add(ArchiveRow("位置：${location.label}", location.path))
                    }
                    listing.entries.filter { it.isDirectory }.forEach { entry -> add(ArchiveRow("文件夹：${entry.name}", entry.path)) }
                }
                lateinit var handle: DesktopMaterialDialogHandle
                val list = actionList(items) { row -> handle.dismiss(); chooseDestination(archive, row.path) }
                handle = host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = "选择解压目录", message = "$path\n仅支持应用可直接访问的位置；已有项目不会被覆盖。", content = list,
                    negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                    positiveAction = DesktopMaterialDialogAction("extract", "解压到此处") {
                        execute("解压 ZIP", JSONObject().put("action", "extract").put("archive", archive.absolutePath).put("destination", path), refreshOnStop = true, partialExtraction = true) { DesktopFeedback.show(activity.window.decorView, "ZIP 已解压"); onChanged() }
                    }, preferredHeightDp = 500))
            }
        }
    }
}


