package io.github.androiddesktop.files

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.util.AtomicFile
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopDocumentRequest
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.DesktopShape
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import io.github.androiddesktop.office.SelfOfficeFormats
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

enum class BuiltinFileApplication(val label: String) {
    Office("文档"), Spreadsheet("表格"), Audio("音乐"), Video("视频"), Image("图片"), Text("文本");
    val id get() = "builtin:${name.lowercase(Locale.ROOT)}"
}

data class FileApplicationChoice(
    val id: String,
    val label: String,
    val builtin: BuiltinFileApplication? = null,
    /** 非内置编辑器但与 Androiddesktop 面板相关的处理器（ZIP 浏览、PPTX 预览）。 */
    val special: FileOpenStrategy? = null,
)

/** Android URI grants, installed handlers and durable suffix defaults have one owner. */
class FileApplicationRouter(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    /**
     * 压缩包浏览由宿主提供文件窗口。不传时回退调用 [browseArchive] 的内置对话框路径。
     */
    private val openSpecial: ((FileOpenStrategy, Uri, String) -> Unit)? = null,
    private val useDesktopApkInstaller: () -> Boolean = { true },
    private val onOpenDesktopDocument: ((DesktopDocumentRequest) -> Boolean)? = null,
    private val openBuiltin: (BuiltinFileApplication, Uri, String) -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "Androiddesktop-file-apps") }
    private val apkInstaller by lazy { DesktopApkInstaller(activity, dialogs, worker) }
    private val main = Handler(Looper.getMainLooper())
    private val defaultsFile = AtomicFile(File(activity.filesDir, "default-file-apps.json"))
    private var disposed = false

    /** 已安装处理器按「后缀 + MIME」缓存；安装/卸载/替换应用时才失效。 */
    private val choiceCache = object : LinkedHashMap<String, List<FileApplicationChoice>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<FileApplicationChoice>>) = size > 32
    }
    private val iconCache = LruCache<String, Drawable>(24)
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = clearChoices()
    }
    private var receiverRegistered = false

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(activity, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    private fun clearChoices() {
        synchronized(choiceCache) { choiceCache.clear() }
        iconCache.evictAll()
    }

    companion object {
        private const val APK_MIME = "application/vnd.android.package-archive"
        val officeExtensions = SelfOfficeFormats.editableExtensions
        fun extension(title: String) = FileFormatRegistry.extension(title)

        /** 统一由 FileFormatRegistry 给出 MIME，避免各处后缀判断漂移。 */
        fun mimeType(title: String, mimeType: String? = null): String =
            FileFormatRegistry.mimeType(title, mimeType)

        /**
         * 只返回 Androiddesktop 自身能编辑/浏览的应用。
         * PDF、PPTX、内置压缩包走 special 入口；旧版 DOC/XLS/PPT 等无编辑实现，返回 null 走系统应用。
         */
        fun builtin(title: String, mimeType: String? = null): BuiltinFileApplication? {
            when (FileFormatRegistry.strategy(title, mimeType)) {
                FileOpenStrategy.NativeOffice ->
                    return if (FileFormatRegistry.family(title, mimeType) == FileFamily.Spreadsheet) {
                        BuiltinFileApplication.Spreadsheet
                    } else BuiltinFileApplication.Office
                FileOpenStrategy.BuiltinMedia ->
                    return FileFormatRegistry.builtinMediaKind(title, mimeType)?.let { BuiltinFileApplication.valueOf(it.name) }
                else -> return null
            }
        }
    }

    private fun defaults(): JSONObject = if (defaultsFile.baseFile.exists()) {
        defaultsFile.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    } else JSONObject()

    @Synchronized
    private fun saveDefault(extension: String, id: String) {
        val value = defaults().put(extension, id)
        val output = defaultsFile.startWrite()
        try { output.write(value.toString().toByteArray(Charsets.UTF_8)); defaultsFile.finishWrite(output) }
        catch (error: Exception) { defaultsFile.failWrite(output); throw error }
    }

    internal fun associations(extension: String, handler: String?): Pair<String, List<FileApplicationChoice>> {
        require(extension.isNotBlank() && extension.none { it.isWhitespace() || it == '/' || it == '\\' }) {
            "请输入有效的文件后缀"
        }
        val title = "file.$extension"
        val options = listOf(FileApplicationChoice("ask", "每次询问")) + choices(title, mimeType(title))
        if (handler != null) {
            require(options.any { it.id == handler }) { "请选择该后缀的可用应用" }
            saveDefault(extension, handler)
        }
        val saved = defaults().optString(extension)
        val effective = options.firstOrNull { it.id == saved } ?: options.firstOrNull {
            it.builtin != null || it.special != null
        } ?: options.first()
        return effective.id to options
    }

    private fun choices(title: String, mimeType: String): List<FileApplicationChoice> {
        val cacheKey = "${extension(title)}|$mimeType"
        synchronized(choiceCache) { choiceCache[cacheKey] }?.let { return it }
        val native = builtin(title, mimeType)?.let {
            listOf(FileApplicationChoice(it.id, "Androiddesktop ${it.label}", it))
        }.orEmpty()
        // ZIP / PDF 在“打开方式”里也应出现内置入口，与文件管理器双击行为一致。
        val specialStrategy = FileFormatRegistry.strategy(title, mimeType)
        val special = if (supportsSpecial(specialStrategy)) {
            val label = when (specialStrategy) {
                FileOpenStrategy.BuiltinPdf -> "Androiddesktop PDF 预览"
                FileOpenStrategy.BuiltinPresentation -> "Androiddesktop 演示文稿预览"
                FileOpenStrategy.BuiltinLegacyOffice -> "Androiddesktop 旧版 Office 预览"
                FileOpenStrategy.BuiltinEbook -> "Androiddesktop 电子书阅读"
                else -> "Androiddesktop 压缩包浏览"
            }
            listOf(
                FileApplicationChoice(
                    "special:${specialStrategy.name.lowercase(Locale.ROOT)}",
                    label,
                    special = specialStrategy,
                ),
            )
        } else emptyList()
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://${activity.packageName}.fileprovider/selection"), mimeType)
        // “打开方式”要列出所有注册该 MIME 的应用，而不是只有默认应用。
        val external = activity.packageManager.queryIntentActivities(intent, 0).filter {
            it.activityInfo.packageName != activity.packageName && it.activityInfo.exported
        }.map {
            FileApplicationChoice(ComponentName(it.activityInfo.packageName, it.activityInfo.name).flattenToString(), it.loadLabel(activity.packageManager).toString())
        }.distinctBy { it.id }.sortedBy { it.label }
        return (native + special + external).also { synchronized(choiceCache) { choiceCache[cacheKey] = it } }
    }

    /**
     * PDF 预览由本类直接提供（[PdfPreviewPanel]），无需宿主接线；
     * PPTX 预览由 [PresentationPreviewPanel] 直接提供；
     * 压缩包浏览优先走宿主文件窗口，未接线时回退 [browseArchive] 的内置对话框。
     */
    fun supportsSpecial(strategy: FileOpenStrategy): Boolean = when (strategy) {
        FileOpenStrategy.BuiltinPdf -> true
        FileOpenStrategy.BuiltinPresentation -> true
        FileOpenStrategy.BuiltinArchive -> true
        FileOpenStrategy.BuiltinLegacyOffice -> true
        FileOpenStrategy.BuiltinEbook -> true
        else -> false
    }

    /** 内置特殊入口的实际执行者：PDF 自带，压缩包走宿主回调或独立浏览对话框。 */
    private fun runSpecial(strategy: FileOpenStrategy, uri: Uri, title: String) {
        when (strategy) {
            FileOpenStrategy.BuiltinPdf -> PdfPreviewPanel.show(activity, dialogs, uri, title)
            FileOpenStrategy.BuiltinPresentation -> PresentationPreviewPanel.show(activity, dialogs, uri, title)
            FileOpenStrategy.BuiltinArchive -> browseArchive(uri, title)
            FileOpenStrategy.BuiltinLegacyOffice -> showLegacyOffice(uri, title)
            FileOpenStrategy.BuiltinEbook -> showEpub(uri, title)
            else -> openSpecial?.invoke(strategy, uri, title)
        }
    }

    /** 需求 09：EPUB 内置阅读（ZIP + XHTML → 纯文本），解析失败回退系统。 */
    private fun showEpub(uri: Uri, title: String) {
        load({
            val file = when {
                uri.scheme == "file" -> File(requireNotNull(uri.path))
                else -> {
                    val cacheDir = File(activity.cacheDir, "epub").apply { mkdirs() }
                    val name = title.substringAfterLast('/').ifBlank { "book.epub" }.take(80)
                    val target = File(cacheDir, name)
                    activity.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("无法读取文件流")
                    target
                }
            }
            val panel = EpubReaderPanel(activity)
            if (!panel.open(file)) {
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/epub+zip")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }) }.onFailure {
                    DesktopFeedback.show(activity.window.decorView, "没有可用的系统应用打开该电子书")
                }
                return@load
            }
            dialogs.showDesktopMaterialDialog(
                DesktopMaterialDialogSpec(
                    title = "电子书 · $title",
                    content = panel,
                    negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                    preferredWidthDp = 760,
                    preferredHeightDp = 600,
                ),
            )
        }, {})
    }

    /**
     * 需求 09：DOC / XLS / PPT 旧格式内置预览。
     * content:// 先落到缓存文件（CFB 需要随机读取），解析失败自动回退系统应用。
     */
    private fun showLegacyOffice(uri: Uri, title: String) {
        load({
            val file = when {
                uri.scheme == "file" -> File(requireNotNull(uri.path))
                else -> {
                    val cacheDir = File(activity.cacheDir, "legacy_office").apply { mkdirs() }
                    val name = title.substringAfterLast('/').ifBlank { "document.bin" }.take(80)
                    val target = File(cacheDir, name)
                    activity.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("无法读取文件流")
                    target
                }
            }
            file.name to runCatching { LegacyOfficeParser.pages(file) }
        }) { (name, parsed) ->
            parsed.onSuccess { pages ->
                val panel = LegacyOfficePreviewPanel(activity, name, pages)
                dialogs.showDesktopMaterialDialog(
                    DesktopMaterialDialogSpec(
                        title = "文档预览 · $title",
                        content = panel,
                        negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                        preferredWidthDp = 820,
                        preferredHeightDp = 600,
                    ),
                )
            }.onFailure { error ->
                DesktopFeedback.show(
                    activity.window.decorView,
                    "${error.message ?: "无法解析"}，已改用系统应用打开",
                )
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, FileFormatRegistry.mimeOf(name))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                }.onFailure {
                    DesktopFeedback.show(activity.window.decorView, "没有可用的系统应用打开该文件")
                }
            }
        }
    }

    /**
     * 外部分发压缩包的内置浏览入口（宿主未接线时走这里）。
     * content:// 先复制到缓存（解压器需要可随机读取的本地文件），file:// 直接用原文件。
     */
    fun browseArchive(uri: Uri, title: String) {
        load({
            val file = when {
                uri.scheme == "file" -> File(requireNotNull(uri.path))
                else -> {
                    val cacheDir = File(activity.cacheDir, "distributed_archive").apply { mkdirs() }
                    val name = title.substringAfterLast('/').ifBlank { "archive.zip" }.take(80)
                    val target = File(cacheDir, "${System.currentTimeMillis()}-$name")
                    try {
                        activity.contentResolver.openInputStream(uri).use { input ->
                            val stream = requireNotNull(input) { "无法读取压缩包" }
                            target.outputStream().use { output -> stream.copyTo(output) }
                        }
                        target
                    } catch (error: Exception) {
                        target.delete()
                        throw error
                    }
                }
            }
            file
        }) { file ->
            val sink = openSpecial
            if (sink != null) sink(FileOpenStrategy.BuiltinArchive, Uri.fromFile(file), title)
            else ArchiveDialogs.showBrowser(activity, dialogs, file, title) { entry, name ->
                open(entry, name, false)
            }
        }
    }

    private fun <T> load(action: () -> T, ready: (T) -> Unit) {
        worker.execute {
            val result = runCatching(action)
            main.post { if (!disposed) result.onSuccess(ready).onFailure(::showError) }
        }
    }

    fun installDesktopApk(file: File) = apkInstaller.open(Uri.fromFile(file), file.name)

    fun open(file: File, title: String = file.name, choose: Boolean = false) {
        openSource(file = file, uri = Uri.fromFile(file), title = title, mimeType = mimeType(title), choose = choose)
    }

    /** 纯查询：该文件在本机是否走内置编辑/浏览，不弹出任何 UI。给“默认应用设置”与拖放提示复用。 */
    fun describe(title: String, mimeType: String? = null): String {
        val format = FileFormatRegistry.resolve(title, mimeType)
        return if (format == null) "未知格式，将由系统应用打开"
        else "${format.family.label} · ${FileFormatRegistry.strategyLabel(format)}"
    }

    /**
     * Open a system-managed source such as a DownloadManager content URI. The URI and MIME are used
     * as the platform supplied them: no path guessing, no cache copy standing in for the source.
     */
    fun open(uri: Uri, title: String, mimeType: String? = null, choose: Boolean = false) {
        val resolved = mimeType?.takeIf { it.isNotBlank() } ?: FileApplicationRouter.mimeType(title)
        openSource(file = null, uri = uri, title = title, mimeType = resolved, choose = choose)
    }

    /** Resolve a system-picked document off the main thread, then route the original URI. */
    fun openSystemDocument(uri: Uri, declaredMime: String? = null, choose: Boolean = false) {
        fun titleOf(name: String?) = name.orEmpty().replace('\\', '/').substringAfterLast('/')
            .ifBlank { activity.getString(io.github.androiddesktop.R.string.media_system_file_name_fallback) }
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            val title = titleOf(uri.lastPathSegment)
            if (uri.scheme == ContentResolver.SCHEME_FILE && uri.path != null) {
                // Legacy senders may supply paths; use the same configured export roots as Android sharing.
                load({ FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", File(requireNotNull(uri.path))) }) {
                    open(it, title, declaredMime, choose)
                }
            } else {
                open(uri, title, declaredMime, choose)
            }
            return
        }
        load({
            val resolver = activity.contentResolver
            val displayName = try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
            } catch (_: UnsupportedOperationException) {
                null // Some stream providers implement openFile() without a metadata query.
            } catch (_: IllegalArgumentException) {
                null // DISPLAY_NAME is optional for non-document providers.
            }
            val title = titleOf(displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment)
            val resolvedMime = listOf(resolver.getType(uri), declaredMime).filterNotNull().firstOrNull {
                it.isNotBlank() && it != "*/*" && it != "application/octet-stream"
            } ?: FileApplicationRouter.mimeType(title)
            title to resolvedMime
        }) { (title, mimeType) -> open(uri, title, mimeType, choose) }
    }

    private fun openSource(file: File?, uri: Uri, title: String, mimeType: String, choose: Boolean) {
        // 本地文件额外做一次文件头复核：后缀与实际容器不一致时（下载丢后缀、docx 改名 doc）
        // 采用更可信的结论，MIME 也随之修正。
        val format = if (file != null) FileFormatRegistry.resolveForFile(file, title)
        else FileFormatRegistry.resolve(title, mimeType)
        // 文件头复核改变了格式时以复核结果为准，否则沿用按后缀/传入 MIME 的解析。
        val resolvedMime = when {
            format != null && !format.mime.endsWith("/*") -> format.mime
            else -> FileFormatRegistry.mimeType(title, mimeType)
        }
        val sourceUri = if (file != null) Uri.fromFile(file) else uri
        val apk = resolvedMime == APK_MIME || (file == null && mimeType.equals(APK_MIME, ignoreCase = true))
        if (useDesktopApkInstaller() && apk && extension(title) !in setOf("apks", "xapk")) {
            apkInstaller.open(sourceUri, title)
            return
        }
        val specialStrategy = format?.strategy
        if (!choose && specialStrategy != null && supportsSpecial(specialStrategy)) {
            runSpecial(specialStrategy, sourceUri, builtinTitle(title, mimeType))
            return
        }
        load({
            val available = choices(title, resolvedMime)
            val saved = defaults().optString(extension(title))
            val selected = if (saved.isEmpty()) available.firstOrNull { it.builtin != null || it.special != null }
            else available.find { it.id == saved }
            Triple(available, selected, saved)
        }) { (available, selected, saved) ->
            // 没有内置处理器但系统只有一个候选（例如仅装了系统 PDF 阅读器）时直接打开，
            // 避免每次点开 PDF 都要求用户确认一次。
            val autoSingle = if (selected == null && saved.isEmpty() && available.size == 1) available.first() else null
            when {
                !choose && selected != null && saved != "ask" -> launch(selected, file, uri, title, resolvedMime)
                !choose && autoSingle != null -> launch(autoSingle, file, uri, title, resolvedMime)
                else -> showChoices(available, file, uri, title, resolvedMime)
            }
        }
    }

    /** 无后缀的系统来源交给内置面板时补一个后缀，面板按后缀分派。 */
    private fun builtinTitle(title: String, mimeType: String): String {
        if (extension(title).isNotEmpty()) return title
        val fromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        return if (fromMime.isNullOrBlank()) title else "$title.$fromMime"
    }

    private fun showChoices(choices: List<FileApplicationChoice>, file: File?, uri: Uri, title: String, mimeType: String) {
        if (choices.isEmpty()) { showError(IllegalStateException("没有可打开 ${extension(title)} 文件的应用")); return }
        val always = MaterialCheckBox(activity).apply { text = "以后始终用此应用打开 .${extension(title)} 文件" }
        var dialogHandle: DesktopMaterialDialogHandle? = null
        val onPick: (FileApplicationChoice) -> Unit = { choice ->
            if (always.isChecked) load({ saveDefault(extension(title), choice.id) }) { launch(choice, file, uri, title, mimeType) }
            else launch(choice, file, uri, title, mimeType)
            dialogHandle?.dismiss()
        }
        val density = activity.resources.displayMetrics.density
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(buildChoiceGrid(choices, onPick), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            addView(always, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * density).toInt() })
        }
        dialogHandle = dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "打开方式 · $title",
                content = body,
                preferredWidthDp = 600,
                preferredHeightDp = 220,
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            ),
        )
    }

    /** 打开方式统一为 4 列卡片网格：每格显示应用图标与名称，超出部分随弹窗滚动。 */
    private fun buildChoiceGrid(choices: List<FileApplicationChoice>, onPick: (FileApplicationChoice) -> Unit): View {
        val context = activity
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        choices.chunked(4).forEach { rowChoices ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowChoices.forEach { choice ->
                row.addView(choiceCard(choice, onPick), LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            repeat(4 - rowChoices.size) {
                row.addView(View(context), LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        return grid
    }

    private fun choiceCard(choice: FileApplicationChoice, onPick: (FileApplicationChoice) -> Unit): View {
        val context = activity
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val card = MaterialCardView(context).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = Material3Tokens.OutlineVariant
            setCardBackgroundColor(Material3Tokens.SurfaceContainer)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 46))
            isClickable = true
            isFocusable = true
            contentDescription = choice.label
            setOnClickListener { onPick(choice) }
        }
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        cell.addView(ImageView(context).run {
            val icon = choiceIcon(choice)
            setImageDrawable(icon ?: ContextCompat.getDrawable(context, R.drawable.ic_open_24))
            scaleType = ImageView.ScaleType.FIT_CENTER
            // 内置图标是主题矢量（部分为白色填充），外部应用图标保持原色。
            if (choice.builtin != null || choice.special != null || icon == null) {
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            }
            this
        }, LinearLayout.LayoutParams(dp(26), dp(26)))
        cell.addView(TextView(context).apply {
            text = choice.label
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setTextColor(Material3Tokens.OnSurface)
            textSize = 9.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(2) })
        card.addView(cell, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return card
    }

    private fun choiceIcon(choice: FileApplicationChoice): Drawable? {
        choice.builtin?.let {
            val res = when (it) {
                BuiltinFileApplication.Office -> R.drawable.ic_desktop_file_24
                BuiltinFileApplication.Spreadsheet -> R.drawable.ic_view_grid_24
                BuiltinFileApplication.Audio -> R.drawable.ic_music_note_24
                BuiltinFileApplication.Video -> R.drawable.ic_desktop_file_video_24
                BuiltinFileApplication.Image -> R.drawable.ic_desktop_file_image_24
                BuiltinFileApplication.Text -> R.drawable.ic_desktop_file_description_24
            }
            return ContextCompat.getDrawable(activity, res)
        }
        choice.special?.let {
            val res = when (it) {
                FileOpenStrategy.BuiltinArchive -> R.drawable.ic_archive_24
                FileOpenStrategy.BuiltinPdf, FileOpenStrategy.BuiltinEbook -> R.drawable.ic_book_24
                else -> R.drawable.ic_desktop_file_24
            }
            return ContextCompat.getDrawable(activity, res)
        }
        return runCatching {
            iconCache.get(choice.id)?.let { return it }
            val component = ComponentName.unflattenFromString(choice.id) ?: return@runCatching null
            activity.packageManager.getActivityInfo(component, 0).loadIcon(activity.packageManager)
        }.getOrNull()?.also { iconCache.put(choice.id, it) }
    }

    private fun launch(choice: FileApplicationChoice, file: File?, uri: Uri, title: String, mimeType: String) {
        val special = choice.special
        if (special != null) {
            runSpecial(special, if (file != null) Uri.fromFile(file) else uri, builtinTitle(title, mimeType))
            return
        }
        if (choice.builtin != null) {
            // Keep the source URI while giving an extensionless system item the title suffix
            // needed by the application-specific entry point.
            openBuiltin(choice.builtin, if (file != null) Uri.fromFile(file) else uri, builtinTitle(title, mimeType))
            return
        }
        try {
            val component = requireNotNull(ComponentName.unflattenFromString(choice.id)) { "无效的文件处理器" }
            val source = file?.let(Uri::fromFile) ?: uri
            if (source.scheme in setOf(ContentResolver.SCHEME_FILE, ContentResolver.SCHEME_CONTENT) &&
                onOpenDesktopDocument?.invoke(DesktopDocumentRequest(
                    source, title, mimeType, component.packageName, component, choice.label,
                )) == true) return
            // External apps need a grantable URI: our FileProvider for a local File, the system's own
            // content URI (already grantable) for a managed source.
            val target = if (file != null) FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file) else uri
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(target, mimeType); this.component = component
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            })
        } catch (error: Exception) { showError(error) }
    }

    fun showSettings() {
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val suffixes = FileFormatRegistry.allExtensions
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
                    application.setText(
                        available.find { it.id == id }?.label
                            ?: handlers.firstOrNull { it.builtin != null || it.special != null }?.label
                            ?: "每次询问",
                        false,
                    )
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

    fun onResume() = apkInstaller.onResume()
    fun onPause() = apkInstaller.onPause()

    fun dispose() {
        if (receiverRegistered) {
            activity.unregisterReceiver(packageReceiver)
            receiverRegistered = false
        }
        clearChoices()
        disposed = true
        apkInstaller.dispose()
        worker.shutdown()
    }
}
