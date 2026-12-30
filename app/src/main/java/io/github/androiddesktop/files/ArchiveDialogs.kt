package io.github.androiddesktop.files

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.content.res.ColorStateList
import android.text.InputType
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

/** Application-owned archive dialogs. Native operations run away from the UI thread. */
internal class ArchiveDialogs(
    private val activity: Activity,
    private val controller: AndroidFileManagerController?,
    private val host: DesktopMaterialDialogHost,
    private val onOpen: (File, String, Boolean) -> Unit,
    private val onChanged: () -> Unit,
    private val onError: (String, Throwable) -> Unit,
) {
    private val standalone = controller == null
    private val worker = if (standalone) standaloneWorker else Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val active = mutableSetOf<AtomicBoolean>()
    private var closed = false
    /** 同一压缩包在一次会话内复用密码，避免浏览后再次解压时重复输入。 */
    private var passwordArchive: String? = null
    private var passwordValue: String? = null

    companion object {
        private val standaloneWorker = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "androiddesktop-archive-standalone").apply { isDaemon = true }
        }

        /** 无宿主文件窗口时的独立压缩包浏览；解压目标只列应用可直接访问的公共目录。 */
        fun showBrowser(
            activity: Activity,
            host: DesktopMaterialDialogHost,
            archive: File,
            title: String,
            onOpen: (File, String) -> Unit,
        ) {
            ArchiveDialogs(
                activity = activity,
                controller = null,
                host = host,
                onOpen = { file, name, _ -> onOpen(file, name) },
                onChanged = {},
                onError = { action, error ->
                    host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                        title = action,
                        message = error.message ?: error.javaClass.simpleName,
                        negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                    ))
                },
            ).browse(archive, standaloneStartDirectory(activity), title)
        }

        @Suppress("DEPRECATION")
        private fun standaloneStartDirectory(activity: Activity): String {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloads.isDirectory || downloads.mkdirs()) return downloads.absolutePath
            return File(activity.filesDir, "documents").apply { mkdirs() }.absolutePath
        }

        @Suppress("DEPRECATION")
        private fun standaloneLocations(activity: Activity): List<Pair<String, String>> {
            val documents = File(activity.filesDir, "documents").apply { mkdirs() }
            return listOf(
                "下载" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "文档" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                "图片" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "视频" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "音乐" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "应用文档" to documents,
            ).filter { it.second.isDirectory }.map { (label, file) -> label to file.absolutePath }
        }
    }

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

    fun dispose() {
        closed = true
        active.forEach { it.set(false) }
        active.clear()
        if (!standalone) worker.shutdown()
    }

    private fun execute(title: String, request: JSONObject, refreshOnStop: Boolean = false, partialExtraction: Boolean = false, onAbandon: () -> Unit = {}, done: (JSONObject) -> Unit) {
        if (closed) return
        val archivePath = request.optString("archive")
        if (!request.has("password") && archivePath == passwordArchive) {
            passwordValue?.let { request.put("password", it) }
        }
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
                val archive = request.optString("archive")
                val action = request.optString("action")
                if (archive.isNotEmpty() && action in setOf("list", "extract") &&
                    RarArchiveCommand.supports(File(archive))) {
                    RarArchiveCommand.execute(request, listener)
                } else {
                    JSONObject(DesktopCoreNative.archiveCommand(request.toString(), listener))
                }
            }
            main.post {
                val cancelled = !running.get()
                dialog.dismiss()
                active.remove(running)
                if (!closed) {
                    if (cancelled) {
                        onAbandon()
                        if (refreshOnStop) onChanged()
                        val message = if (partialExtraction) "已取消；已完成的解压文件会保留" else "已取消，已完成的结果会保留"
                        onError(title, IllegalStateException(message))
                    } else {
                        result.onSuccess { response ->
                            if (archivePath.isNotEmpty()) {
                                request.optString("password").takeIf { it.isNotEmpty() }?.let {
                                    passwordArchive = archivePath
                                    passwordValue = it
                                }
                            }
                            done(response)
                        }.onFailure { error ->
                            val message = error.message ?: error.javaClass.simpleName
                            if (refreshOnStop) onChanged()
                            if (isPasswordIssue(message)) {
                                promptPassword(title, request, refreshOnStop, partialExtraction, onAbandon, done)
                            } else {
                                onAbandon()
                                if (partialExtraction && !message.contains("已完成的解压文件会保留")) {
                                    onError(title, IllegalStateException("$message；已完成的解压文件会保留", error))
                                } else onError(title, error)
                            }
                        }
                    }
                } else {
                    onAbandon()
                }
            }
        }
    }

    private fun isPasswordIssue(message: String) =
        message.contains("需要密码") || message.startsWith("密码错误")

    private fun promptPassword(
        title: String,
        request: JSONObject,
        refreshOnStop: Boolean,
        partialExtraction: Boolean,
        onAbandon: () -> Unit,
        done: (JSONObject) -> Unit,
    ) {
        if (closed) { onAbandon(); return }
        var accepted = false
        val field = createDesktopMaterialTextField(
            activity,
            "压缩包密码",
            "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val hint = TextView(activity).apply {
            text = "该压缩包已加密。密码仅用于本次会话，不会保存。"
            setTextColor(Material3Tokens.OnSurfaceVariant)
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(hint)
            addView(field.layout)
        }
        host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "需要密码 · $title",
            content = column,
            onDismiss = { if (!accepted) onAbandon() },
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("unlock", "使用密码", dismissAfterClick = false) { handle ->
                val password = field.input.text?.toString().orEmpty()
                if (password.isEmpty()) {
                    field.layout.error = "请输入密码"
                } else {
                    accepted = true
                    handle.dismiss()
                    execute(
                        title,
                        JSONObject(request.toString()).put("password", password),
                        refreshOnStop,
                        partialExtraction,
                        onAbandon,
                        done,
                    )
                }
            },
            preferredHeightDp = 260,
        ))
    }

    /** [preselect] 为批量操作带入的预勾选路径（不存在的路径自动忽略）。 */
    fun create(
        directory: String,
        entries: List<AndroidFileManagerController.FileEntry>,
        preselect: List<String> = emptyList(),
        onCreated: (File) -> Unit = {},
    ) {
        if (closed) return
        val name = createDesktopMaterialTextField(activity, "ZIP 文件名", "压缩文件.zip")
        // 预勾选只保留当前条目列表中真实存在的路径，避免带入已失效项。
        val selection = entries.filter { it.path in preselect }.mapTo(linkedSetOf()) { it.path }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(name.layout)
            addView(TextView(activity).apply { text = if (preselect.isEmpty()) "选择文件或文件夹，不勾选时创建空 ZIP" else "选择要压缩的文件或文件夹" })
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
                if ((selection.isEmpty() && preselect.isNotEmpty()) || filename.isEmpty() || filename == "." || filename == ".." || filename.contains('/') || filename.contains('\\')) {
                    onError("创建 ZIP", IllegalArgumentException("请选择项目并填写有效文件名"))
                } else {
                    handle.dismiss()
                    val target = File(directory, if (filename.endsWith(".zip", true)) filename else "$filename.zip")
                    val request = JSONObject().put("action", "create").put("sources", JSONArray(selection.toList()))
                        .put("allowEmpty", preselect.isEmpty()).put("destination", target.absolutePath)
                    execute("创建 ZIP", request, refreshOnStop = true) {
                        DesktopFeedback.show(activity.window.decorView, "ZIP 已创建")
                        onCreated(target)
                        onChanged()
                    }
                }
            }, preferredHeightDp = 500))
    }

    fun browse(archive: File, initialDirectory: String, displayTitle: String? = null) {
        execute("读取压缩包", JSONObject().put("action", "list").put("archive", archive.absolutePath)) { result ->
            val array = result.optJSONArray("entries") ?: JSONArray()
            val names = (0 until array.length()).map { array.getJSONObject(it).getString("name") }
            showDirectory(
                archive = archive,
                names = names,
                prefix = "",
                initialDirectory = initialDirectory,
                displayTitle = displayTitle,
                encrypted = result.optBoolean("encrypted", false),
                solid = result.optBoolean("solid", false),
            )
        }
    }

    private fun showDirectory(
        archive: File,
        names: List<String>,
        prefix: String,
        initialDirectory: String,
        displayTitle: String?,
        encrypted: Boolean,
        solid: Boolean,
    ) {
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
            if (row.directory) {
                showDirectory(archive, names, "${row.path}/", initialDirectory, displayTitle, encrypted, solid)
            } else {
                openEntry(archive, row.path)
            }
        }
        val notes = buildList {
            if (encrypted) add("已加密 · 打开/解压时需要密码")
            if (solid) add("固实压缩 · 打开单个条目需先解压前序数据")
        }
        handle = host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = displayTitle ?: archive.name,
            message = if (notes.isEmpty()) "/$prefix" else "/$prefix\n${notes.joinToString("\n")}", content = list,
            negativeAction = DesktopMaterialDialogAction("close", if (prefix.isEmpty()) "关闭" else "上一级") {
                if (prefix.isNotEmpty()) {
                    val parent = prefix.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                    showDirectory(archive, names, parent, initialDirectory, displayTitle, encrypted, solid)
                }
            }, positiveAction = DesktopMaterialDialogAction("extract", "解压到…") {
                val start = when {
                    controller == null -> standaloneStartDirectory(activity)
                    initialDirectory.contains("/Android/data") || initialDirectory.contains("/Android/obb") ->
                        controller?.documentsRoot?.absolutePath ?: standaloneStartDirectory(activity)
                    else -> initialDirectory
                }
                chooseDestination(archive, start)
            },
            preferredHeightDp = 500))
    }

    private fun openEntry(archive: File, entry: String) {
        if (closed) return
        val cache = File(activity.cacheDir, "file_manager_open/archive/${UUID.randomUUID()}")
        if (!cache.mkdirs()) { onError("打开压缩包文件", IllegalStateException("无法创建缓存目录")); return }
        execute("准备打开", JSONObject().put("action", "extract").put("archive", archive.absolutePath)
            .put("destination", cache.absolutePath).put("entry", entry),
            onAbandon = { cache.deleteRecursively() }) {
            onOpen(File(cache, entry), entry.substringAfterLast('/'), false)
        }
    }

    private fun chooseDestination(archive: File, path: String) {
        if (closed) return
        val current = controller
        if (current == null) {
            chooseStandaloneDestination(archive, path)
            return
        }
        current.listDirectory(path) { result ->
            if (closed) return@listDirectory
            result.onFailure { onError("读取目标目录", it) }.onSuccess { listing ->
                val items = buildList {
                    listing.parentPath?.let { parent -> add(ArchiveRow("上一级", parent)) }
                    current.locations.filter { !it.restricted && it.path != path }.forEach { location ->
                        add(ArchiveRow("位置：${location.label}", location.path))
                    }
                    listing.entries.filter { it.isDirectory }.forEach { entry -> add(ArchiveRow("文件夹：${entry.name}", entry.path)) }
                }
                lateinit var handle: DesktopMaterialDialogHandle
                val list = actionList(items) { row -> handle.dismiss(); chooseDestination(archive, row.path) }
                handle = host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = "选择解压目录", message = "$path\n仅支持应用可直接访问的位置；已有项目不会被覆盖。", content = list,
                    negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                    positiveAction = DesktopMaterialDialogAction("extract", "解压到此处") {
                        execute("解压压缩包", JSONObject().put("action", "extract").put("archive", archive.absolutePath).put("destination", path), refreshOnStop = true, partialExtraction = true) { DesktopFeedback.show(activity.window.decorView, "压缩包已解压"); onChanged() }
                    }, preferredHeightDp = 500))
            }
        }
    }

    private fun chooseStandaloneDestination(archive: File, path: String) {
        if (closed) return
        val directory = File(path)
        val children = directory.listFiles()
            ?.filter { it.isDirectory && !it.isHidden }
            ?.sortedBy { it.name.lowercase() }
        if (children == null) {
            onError("读取目标目录", IllegalStateException("无法读取 $path；请确认存储访问权限"))
            return
        }
        val items = buildList {
            directory.parentFile?.let { parent -> add(ArchiveRow("上一级", parent.absolutePath)) }
            standaloneLocations(activity).filter { it.second != path }.forEach { (label, location) ->
                add(ArchiveRow("位置：$label", location))
            }
            children.forEach { child -> add(ArchiveRow("文件夹：${child.name}", child.absolutePath)) }
        }
        lateinit var handle: DesktopMaterialDialogHandle
        val list = actionList(items) { row ->
            handle.dismiss()
            chooseStandaloneDestination(archive, row.path)
        }
        handle = host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "选择解压目录",
            message = "$path\n仅支持应用可直接访问的位置；已有项目不会被覆盖。",
            content = list,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("extract", "解压到此处") {
                execute(
                    "解压压缩包",
                    JSONObject().put("action", "extract")
                        .put("archive", archive.absolutePath)
                        .put("destination", path),
                    refreshOnStop = true,
                    partialExtraction = true,
                ) {
                    DesktopFeedback.show(activity.window.decorView, "压缩包已解压")
                    onChanged()
                }
            },
            preferredHeightDp = 500,
        ))
    }
}


