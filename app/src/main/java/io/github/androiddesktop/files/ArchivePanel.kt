package io.github.androiddesktop.files

import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.MainActivity
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import io.github.androiddesktop.createDesktopMaterialTextField
import java.io.File
import java.util.Locale
import org.json.JSONObject

enum class ArchiveMode(val label: String, val key: String) {
    Pack("合并压缩", "pack"), Separate("分别压缩", "packEach"), Extract("批量解压", "extractEach"),
    Encrypt("加密 ENC", "encrypt"), Decrypt("解密 ENC", "decrypt")
}

internal data class ArchiveLaunch(
    val directory: String,
    val paths: List<String> = emptyList(),
    val archive: File? = null,
    val title: String? = null,
    val mode: ArchiveMode = ArchiveMode.Pack,
    val onCreated: (File) -> Unit = {},
)

internal class ArchivePanel(
    private val activity: MainActivity,
    private val controller: AndroidFileManagerController,
    private val launch: ArchiveLaunch?,
    openFile: (File, String, Boolean) -> Unit,
) : LinearLayout(activity) {
    private enum class Page { Sources, Selection, Open, Contents, Destination }
    private data class Row(val name: String, val path: String, val directory: Boolean, val size: Long?)
    private val selected = linkedMapOf<String, Row>()
    private var page = Page.Sources
    private var previous = Page.Sources
    private var directory = launch?.directory ?: controller.documentsRoot.path
    private var destination = directory
    private var parentPath: String? = null
    private var archive: File? = null
    private var entries = emptyList<Row>()
    private var members = emptyList<Row>()
    private var prefix = ""
    private var format = "zip"
    private var mode = launch?.mode ?: ArchiveMode.Pack
    private val password = createDesktopMaterialTextField(activity, "密码")
    private var passwordVisible = false
    private var level = 6
    private var revision = 0
    private var disposed = false
    private val status = label(12f)
    private val path = label(13f)
    private val places = LinearLayout(activity).apply { orientation = VERTICAL }
    private val sidebar = android.widget.ScrollView(activity).apply {
        visibility = GONE
        setBackgroundColor(Material3Tokens.SurfaceContainer)
        addView(places)
    }
    private var sourceDirectory = directory
    private val toolbar = row()
    private val options = row()
    private val footer = row()
    private val name = createDesktopMaterialTextField(activity, "压缩包名称", "压缩文件")
    private val search = createDesktopMaterialTextField(activity, "筛选文件")
    private val listing = RecyclerView(activity)
    private val adapter = ArchiveAdapter()
    private val jobs = ArchiveDialogs(activity, controller, activity, openFile,
        onChanged = { controller.directoryChanged(destination) },
        onError = { action, error -> message("$action · ${error.message ?: error.javaClass.simpleName}", true) })

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun label(size: Float) = TextView(activity).apply {
        textSize = size
        setTextColor(Material3Tokens.OnSurfaceVariant)
        setPadding(dp(8), 0, dp(8), 0)
        ellipsize = TextUtils.TruncateAt.MIDDLE
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun scrolling(content: LinearLayout) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(content, FrameLayout.LayoutParams(-2, -2))
    }

    private fun LinearLayout.command(label: String, active: Boolean = false, run: () -> Unit): MaterialButton {
        val button = if (active) BuiltinMaterialActions.tonal(activity) else BuiltinMaterialActions.text(activity)
        button.apply {
            text = label
            isAllCaps = false
            setSingleLine()
            minWidth = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { run() }
        }
        addView(button, LayoutParams(-2, dp(44)))
        return button
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8), dp(4), dp(8), dp(6))
        setBackgroundColor(Material3Tokens.Surface)
        contentDescription = "压缩工作区"
        addView(scrolling(toolbar), LayoutParams(-1, dp(44)))
        val navigation = row()
        navigation.addView(BuiltinMaterialActions.icon(context, R.drawable.ic_folder_open_24, "位置"), LayoutParams(dp(40), dp(40)))
        navigation.getChildAt(0).setOnClickListener { locations() }
        navigation.addView(path, LayoutParams(0, dp(40), 1f))
        path.setOnClickListener { locations() }
        navigation.command("上一级") { up() }
        navigation.addView(BuiltinMaterialActions.icon(context, R.drawable.ic_search_24, "筛选").apply {
            setOnClickListener {
                if (search.layout.visibility == VISIBLE) {
                    search.input.text?.clear()
                    search.layout.visibility = GONE
                } else {
                    search.layout.visibility = VISIBLE
                    search.input.requestFocus()
                }
            }
        }, LayoutParams(dp(40), dp(40)))
        addView(navigation, LayoutParams(-1, dp(40)))
        search.layout.visibility = GONE
        search.input.doAfterTextChanged { filter() }
        addView(search.layout, LayoutParams(-1, -2))
        listing.layoutManager = LinearLayoutManager(activity)
        listing.adapter = adapter
        val body = row()
        body.addView(sidebar, LayoutParams(dp(176), -1))
        body.addView(listing, LayoutParams(0, -1, 1f))
        addView(body, LayoutParams(-1, 0, 1f))
        addView(status, LayoutParams(-1, dp(28)))
        addView(scrolling(options), LayoutParams(-1, dp(46)))
        password.input.apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        addView(password.layout, LayoutParams(-1, -2))
        addView(footer, LayoutParams(-1, -2))
        launch?.paths?.forEach { addPath(it) }
        render()
        if (launch?.archive != null) {
            post { if (!disposed) browse(launch.archive, launch.title) }
        } else if (selected.isNotEmpty()) show(Page.Selection) else loadDirectory(directory)
    }

    private fun message(value: String, failed: Boolean = false) {
        status.setTextColor(if (failed) Material3Tokens.Error else Material3Tokens.OnSurfaceVariant)
        status.text = value
        status.contentDescription = value
    }

    private fun addPath(path: String) {
        selected[path] = Row(File(path).name, path, false, null)
    }

    fun addSource(path: String) {
        addPath(path)
        show(Page.Selection)
    }

    private fun show(next: Page) {
        revision++
        page = next
        search.input.text?.clear()
        search.layout.visibility = GONE
        render()
        when (page) {
            Page.Selection -> display(selected.values.toList(), "已选项目")
            Page.Contents -> showMembers()
            else -> loadDirectory(directory)
        }
    }

    private fun loadDirectory(requested: String) {
        val ticket = ++revision
        message("正在读取…")
        controller.listDirectory(requested) { result ->
            if (disposed || revision != ticket) return@listDirectory
            result.onSuccess { data ->
                directory = data.path
                renderPlaces()
                parentPath = data.parentPath
                val items = data.entries.filter {
                    it.isDirectory || page == Page.Sources || page == Page.Open && FileFormatRegistry.isBuiltinArchive(it.name)
                }.map { Row(it.name, it.path, it.isDirectory, it.size) }
                for (item in items) if (item.path in selected) selected[item.path] = item
                display(items, directory)
            }.onFailure { message(it.message ?: "无法读取目录", true) }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        sidebar.visibility = if (w >= dp(620)) VISIBLE else GONE
    }

    private fun showLocation(path: String) {
        if (page == Page.Contents || page == Page.Selection) {
            directory = path
            show(if (page == Page.Contents) Page.Open else Page.Sources)
        } else loadDirectory(path)
    }

    private fun renderPlaces() {
        places.removeAllViews()
        places.addView(label(12f).apply { text = "文件位置" }, LayoutParams(-1, dp(36)))
        controller.locations.filterNot { it.restricted }.distinctBy { it.path }.forEach { place ->
            places.command(place.label, place.path == directory) { showLocation(place.path) }.apply {
                layoutParams = LayoutParams(-1, dp(44))
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                ellipsize = TextUtils.TruncateAt.END
            }
        }
        if (page != Page.Destination) {
            places.addView(label(12f).apply { text = "操作" }, LayoutParams(-1, dp(36)))
            ArchiveMode.entries.forEach { choice ->
                places.command(choice.label, mode == choice && page in listOf(Page.Sources, Page.Selection)) {
                    selectMode(choice)
                }.layoutParams = LayoutParams(-1, dp(44))
            }
        }
    }

    private fun selectMode(choice: ArchiveMode) {
        mode = choice
        password.input.text?.clear()
        passwordVisible = false
        if (page in listOf(Page.Open, Page.Contents)) {
            if (mode == ArchiveMode.Extract && page == Page.Contents) archive?.let { addPath(it.path) }
            show(if (selected.isEmpty()) Page.Sources else Page.Selection)
        } else render()
    }

    private fun locations() {
        val places = controller.locations.filterNot { it.restricted }
        activity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "选择位置",
            items = places.map { place ->
                io.github.androiddesktop.DesktopMaterialDialogItem(place.label, onClick = { showLocation(place.path) })
            },
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
        ))
    }

    private fun up() {
        when (page) {
            Page.Selection -> show(Page.Sources)
            Page.Contents -> if (prefix.isEmpty()) show(Page.Open) else {
                prefix = prefix.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                showMembers()
            }
            else -> parentPath?.let(::loadDirectory) ?: locations()
        }
    }

    private fun display(items: List<Row>, location: String) {
        entries = items
        path.text = location
        filter()
        listing.scrollToPosition(0)
    }

    private fun filter() {
        val query = search.input.text.toString().trim()
        adapter.rows = if (query.isBlank()) entries else entries.filter { it.name.contains(query, true) }
        adapter.notifyDataSetChanged()
        summary()
    }

    private fun summary() {
        val visible = adapter.rows.size
        val text = when (page) {
            Page.Sources, Page.Selection -> {
                val bytes = selected.values.sumOf { it.size ?: 0L }
                val size = if (selected.isNotEmpty() && selected.values.all { !it.directory && it.size != null })
                    " · ${Formatter.formatShortFileSize(activity, bytes)}" else ""
                "已选 ${selected.size} 项$size · 保存到 $destination"
            }
            Page.Open -> "选择压缩包 · $visible 项"
            Page.Destination -> "选择保存位置 · 不覆盖已有文件"
            Page.Contents -> "${members.size} 项 · 解压到 $destination"
        }
        message(if (visible == 0) "此处没有匹配项 · $text" else text)
    }

    private fun chooseDestination() {
        previous = page
        sourceDirectory = directory
        directory = destination
        show(Page.Destination)
    }

    private fun render() {
        renderPlaces()
        toolbar.removeAllViews()
        footer.removeAllViews()
        options.removeAllViews()
        toolbar.command("新建", page == Page.Sources) { show(Page.Sources) }
        toolbar.command("已选", page == Page.Selection) { show(Page.Selection) }
        toolbar.command("打开压缩包", page == Page.Open || page == Page.Contents) { show(Page.Open) }
        if (archive != null && page != Page.Contents) toolbar.command("返回包内") { show(Page.Contents) }
        val creating = page == Page.Sources || page == Page.Selection
        listing.contentDescription = if (creating) "archive-create-list" else "archive-browser-list"
        (options.parent as View).visibility = if (creating) VISIBLE else GONE
        val packing = mode == ArchiveMode.Pack || mode == ArchiveMode.Separate
        val enc = mode == ArchiveMode.Encrypt || mode == ArchiveMode.Decrypt
        val supportsPassword = !packing || format in listOf("zip", "7z")
        password.layout.visibility = if (creating && supportsPassword && (enc || passwordVisible)) VISIBLE else GONE
        password.layout.hint = if (enc) "OpenSSL AES-256-CBC · PBKDF2 10000 · 无认证" else "密码"
        if (creating) {
            toolbar.command(mode.label, true) {
                activity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                    title = "处理方式",
                    items = ArchiveMode.entries.map { choice ->
                        io.github.androiddesktop.DesktopMaterialDialogItem(choice.label, onClick = {
                            selectMode(choice)
                        })
                    }
                ))
            }
            toolbar.command("全选当前") {
                adapter.rows.forEach { selected[it.path] = it }
                filter()
            }
            toolbar.command("清空") {
                selected.clear()
                if (page == Page.Selection) display(emptyList(), "已选项目") else filter()
            }
            if (supportsPassword && !enc) options.command("密码", passwordVisible) {
                passwordVisible = !passwordVisible
                if (!passwordVisible) password.input.text?.clear()
                render()
            }
            if (!packing) options.addView(label(13f).apply {
                text = if (enc) "每个文件单独处理 · 保留原件" else "每个压缩包解到独立文件夹"
            })
            if (packing) for (type in listOf("zip", "7z", "tar.gz", "tar.xz", "tar.bz2", "tar")) {
                options.command(type.uppercase(Locale.ROOT), type == format) {
                    format = type
                    render()
                }
            }
            if (packing && format != "tar") {
                val levels = listOf("存储" to 0, "快速" to 1, "均衡" to 6, "最小体积" to 9)
                val current = levels.first { it.second == level }
                options.command(current.first, true) {
                    level = levels[(levels.indexOf(current) + 1) % levels.size].second
                    render()
                }.contentDescription = "压缩级别 · ${current.first}"
            }
            if (mode == ArchiveMode.Pack) footer.addView(name.layout, LayoutParams(0, -2, 1f))
            footer.command("位置") { chooseDestination() }
            if (mode == ArchiveMode.Pack) footer.command("创建", true) { create() }
            else footer.command(mode.label, true) { batch() }
        } else if (page == Page.Destination) {
            footer.command("取消") {
                directory = sourceDirectory
                show(previous)
            }
            footer.command("使用此目录", true) {
                destination = directory
                directory = sourceDirectory
                show(previous)
            }
        } else if (page == Page.Contents) {
            footer.command("解压位置") { chooseDestination() }
            footer.command("全部解压", true) { extract(null) }
        }
    }

    private fun passphrase() = if (password.layout.visibility == VISIBLE) password.input.text.toString() else ""

    private fun batch() {
        if (selected.isEmpty()) return message("请先选择文件", true)
        val secret = passphrase()
        if (mode in listOf(ArchiveMode.Encrypt, ArchiveMode.Decrypt) && secret.isEmpty()) {
            password.input.requestFocus()
            return message("请输入密码", true)
        }
        val request = JSONObject().put("action", "batch").put("mode", mode.key)
            .put("destination", destination).put("sources", org.json.JSONArray(selected.keys.toList()))
            .put("format", format).put("level", level).put("password", secret)
        jobs.batch(request) completed@{ result ->
            val count = result.getInt("count")
            val outputs = result.getJSONArray("outputs")
            repeat(outputs.length()) { launch?.onCreated?.invoke(File(outputs.getString(it))) }
            val failures = result.getJSONArray("failures")
            if (failures.length() > 0) {
                val retry = List(failures.length()) { failures.getJSONObject(it).getString("source") }
                selected.keys.retainAll(retry.toSet())
                show(Page.Selection)
                activity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                    title = "已完成 $count 项，失败 ${failures.length()} 项",
                    message = retry.mapIndexed { i, path ->
                        File(path).name + " · " + failures.getJSONObject(i).getString("error")
                    }.joinToString("\n"),
                    positiveAction = DesktopMaterialDialogAction("close", "返回已选"),
                ))
                return@completed
            }
            password.input.text?.clear()
            selected.clear()
            directory = destination
            show(Page.Sources)
            io.github.androiddesktop.DesktopFeedback.show(this, "已处理 $count 项")
        }
    }

    private fun create() {
        val base = name.input.text.toString().trim()
        if (base.isBlank() || base == "." || base == ".." || '/' in base || base.contains(92.toChar())) {
            name.layout.error = "请输入有效的文件名"
            return
        }
        name.layout.error = null
        val filename = if (base.endsWith(".$format", true)) base else "$base.$format"
        val output = File(destination, filename)
        val paths = selected.keys.toList()
        fun start() {
            jobs.pack(output, paths, level, passphrase()) {
                password.input.text?.clear()
                launch?.onCreated?.invoke(output)
                selected.clear()
                browse(output)
            }
        }
        if (paths.isNotEmpty()) start() else activity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "创建空压缩包？", message = filename,
            positiveAction = DesktopMaterialDialogAction("create", "创建") { start() },
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
        ))
    }

    private fun browse(file: File, displayName: String? = null) {
        if ((displayName ?: file.name).endsWith(".enc", true)) {
            selected.clear()
            mode = ArchiveMode.Decrypt
            addSource(file.path)
            return
        }
        jobs.contents(file) { result ->
            archive = file
            archiveTitle = displayName ?: file.name
            prefix = ""
            members = parseMembers(result)
            show(Page.Contents)
        }
    }

    private var archiveTitle = ""

    private fun parseMembers(result: JSONObject): List<Row> {
        val items = result.getJSONArray("entries")
        return List(items.length()) { index ->
            val item = items.getJSONObject(index)
            Row(item.getString("name").substringAfterLast('/'), item.getString("name"),
                item.optBoolean("directory"), item.optLong("size"))
        }
    }

    private fun showMembers() {
        val rows = linkedMapOf<String, Row>()
        for (entry in members) {
            if (!entry.path.startsWith(prefix) || entry.path == prefix) continue
            val rest = entry.path.removePrefix(prefix)
            val leaf = rest.substringBefore('/')
            val folder = '/' in rest || entry.directory
            val key = prefix + leaf
            if (leaf.isNotEmpty()) rows[key] = if (folder) Row(leaf, key, true, null) else entry
        }
        display(rows.values.sortedWith(compareBy({ !it.directory }, { it.name })), "$archiveTitle / $prefix")
    }

    private fun extract(entry: String?) {
        jobs.extract(requireNotNull(archive), destination, entry) {
            message("解压完成 · $destination")
        }
    }

    private inner class ArchiveAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows = emptyList<Row>()
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val row = MaterialCheckBox(activity).apply {
                minHeight = dp(48)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Material3Tokens.OnSurface)
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            row.tag = row.buttonDrawable
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val entry = rows[position]
            val checking = page == Page.Sources || page == Page.Selection
            val view = holder.itemView as MaterialCheckBox
            view.buttonDrawable = if (checking) view.tag as? android.graphics.drawable.Drawable else null
            view.setOnCheckedChangeListener(null)
            view.setOnClickListener(null)
            view.setOnLongClickListener(null)
            view.isChecked = checking && entry.path in selected
            view.text = when {
                page == Page.Selection -> entry.path
                entry.directory -> "${entry.name}  ›"
                entry.size != null -> "${entry.name}    ${Formatter.formatShortFileSize(activity, entry.size)}"
                else -> entry.name
            }
            view.contentDescription = if (checking) "archive-select-${entry.path}" else entry.name
            view.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (entry.directory) R.drawable.ic_folder_24 else R.drawable.ic_archive_24, 0, 0, 0)
            view.compoundDrawablePadding = dp(10)
            view.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
            view.setOnClickListener {
                when {
                    page == Page.Contents && entry.directory -> {
                        prefix = entry.path + "/"
                        showMembers()
                    }
                    page == Page.Contents -> jobs.openEntry(requireNotNull(archive), entry.path)
                    page == Page.Open && !entry.directory -> browse(File(entry.path))
                    entry.directory && page != Page.Selection -> loadDirectory(entry.path)
                    else -> {
                        if (view.isChecked) selected[entry.path] = entry else selected.remove(entry.path)
                        summary()
                        return@setOnClickListener
                    }
                }
                view.isChecked = false
            }
            if (page == Page.Sources && entry.directory) view.setOnLongClickListener {
                view.isChecked = entry.path !in selected
                if (view.isChecked) selected[entry.path] = entry else selected.remove(entry.path)
                summary()
                true
            }
            view.setOnContextClickListener(null)
            if (page == Page.Contents && !entry.directory) {
                view.setOnLongClickListener {
                    extract(entry.path)
                    true
                }
                view.setOnContextClickListener { view.performLongClick() }
            }
        }
    }

    fun dispose() {
        disposed = true
        jobs.dispose()
    }
}
