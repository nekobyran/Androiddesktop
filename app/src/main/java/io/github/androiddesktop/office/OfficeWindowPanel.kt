package io.github.androiddesktop.office

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.text.InputType
import android.util.LruCache
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.DesktopDisplayMode
import org.json.JSONArray
import org.json.JSONObject
import org.libreoffice.kit.Document
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private object OfficeTiles : LruCache<String, ByteArray>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ByteArray) = value.size
}

/** Managed window display/Android input adapter; native LOK owns editing, layout and file formats. */
@SuppressLint("SetJavaScriptEnabled")
class OfficeWindowPanel(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val initial: OfficeSource?,
    private val onOpen: () -> Unit,
    private val onSaveAs: (OfficeWindowPanel, File, String) -> Unit,
    private val onInsertImage: (OfficeWindowPanel) -> Unit,
    private val onPrint: (NativeOfficeEngine.Session) -> Unit,
    private val onSourceChanged: (OfficeSource) -> Unit = {},
) : FrameLayout(activity) {
    private val loadEpoch = AtomicInteger()
    private val renderEpoch = AtomicInteger()
    private var session: NativeOfficeEngine.Session? = null
    private var source = initial
    private var disposed = false
    private var foreground = true
    private var revision = 0
    private var viewport: JSONObject? = null
    private var dirty = false
    private var editVersion = 0
    private var savedEditVersion = 0
    private val editableExports = mutableMapOf<File, Int>()
    private var uiReady = false
    val hasUnsavedChanges get() = dirty
    val webView = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.useWideViewPort = true
        settings.setSupportZoom(false)
        contentDescription = "androiddesktop-office-editor"
        addJavascriptInterface(Host(), "OfficeHost")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.url.host != "androiddesktop.office") return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                val path = request.url.path.orEmpty()
                return when {
                    path == "/editor.html" -> WebResourceResponse("text/html", "UTF-8", context.assets.open("office/editor.html"))
                    path.startsWith("/tiles/") -> {
                        val bytes = OfficeTiles.get(path.substringAfterLast('/'))
                        WebResourceResponse("image/png", null, ByteArrayInputStream(bytes ?: byteArrayOf()))
                    }
                    else -> WebResourceResponse("text/plain", "UTF-8", 404, "Not found", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                }
            }
        }
    }

    init {
        addView(webView, LayoutParams(-1, -1))
        webView.loadUrl("https://androiddesktop.office/editor.html")
    }

    private inner class Host {
        @JavascriptInterface fun postMessage(text: String) {
            post { if (!disposed) handle(JSONObject(text)) }
        }
    }
    private fun emit(value: JSONObject) {
        post { if (!disposed) webView.evaluateJavascript("window.OfficeUi.receive($value)", null) }
    }
    private fun message(type: String, vararg values: Pair<String, Any?>) = JSONObject().put("type", type).apply {
        values.forEach { (key, value) -> put(key, value) }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        refreshDisplayProfile()
    }
    fun refreshDisplayProfile() {
        if (!uiReady || width == 0) return
        val density = resources.displayMetrics.density
        webView.settings.textZoom = (resources.configuration.fontScale * 100).roundToInt()
        emit(message("ui-scale", "width" to (width / density).roundToInt(), "density" to density,
            "desktop" to (GlobalUiScale.mode(context) == DesktopDisplayMode.Desktop)))
    }
    private fun error(cause: Throwable) = emit(message("error", "message" to (cause.cause?.message ?: cause.message ?: "文档操作失败")))
    private fun <T> receive(future: CompletableFuture<T>, expected: NativeOfficeEngine.Session? = session, success: (T) -> Unit = {}) {
        future.whenComplete { value, cause -> post { if (!disposed && session === expected) { if (cause != null) error(cause) else success(value) } } }
    }

    fun open(value: OfficeSource, password: String? = null) {
        val loadingEpoch = loadEpoch.incrementAndGet(); renderEpoch.incrementAndGet(); source = value
        session?.let { NativeOfficeEngine.close(it) }; session = null
        emit(message("loading", "message" to "正在打开 ${value.title}…"))
        NativeOfficeEngine.open(activity, value.uri, value.title, password).whenComplete { loaded, cause -> post {
            if (disposed || loadEpoch.get() != loadingEpoch) { if (loaded != null) NativeOfficeEngine.close(loaded); return@post }
            if (cause != null) {
                if ((cause.cause ?: cause) is NativeOfficeEngine.PasswordRequiredException) {
                    error(cause)
                    inputDialog("文档打开密码", listOf("密码" to ""), secret=true) { values -> open(value, values[0]) }
                } else error(cause)
                return@post
            }
            session = loaded; dirty = false; editVersion = 0; savedEditVersion = 0; revision++
            loaded.onSignal = { number, payload -> post { if (!disposed && session === loaded) signal(number, payload) } }
            onSourceChanged(value)
            updateState(); emit(message("ready"))
        } }
    }
    private fun create(kind: OfficeDocumentKind) {
        val epoch = loadEpoch.incrementAndGet()
        emit(message("loading", "message" to "正在新建${kind.label}…"))
        NativeOfficeEngine.create(activity, kind).whenComplete { value, cause -> post {
            if (disposed || loadEpoch.get() != epoch) return@post
            if (cause != null) error(cause) else open(value)
        } }
    }
    private fun recentDocuments() {
        receive(NativeOfficeEngine.recentDocuments(context)) { documents ->
            emit(message("recent", "documents" to JSONArray().apply {
                documents.forEach { put(JSONObject().put("title", it.title).put("uri", it.uri.toString())) }
            }))
        }
    }
    private fun updateState() {
        val current = session ?: return
        receive(NativeOfficeEngine.withDocument(current) { document ->
            val parts = JSONArray()
            if (document.documentType == Document.DOCTYPE_TEXT) {
                document.partPageRectangles.orEmpty().split(';').forEachIndexed { index, rectangle ->
                    val values = rectangle.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (values.size == 4) parts.put(JSONObject().put("name", "第 ${index + 1} 页").put("y", values[1]))
                }
            } else for (index in 0 until document.parts) parts.put(document.getPartName(index).orEmpty().ifBlank { "第 ${index + 1} 页" })
            message("state", "title" to current.title, "widthTwips" to document.documentWidth,
                "heightTwips" to document.documentHeight, "parts" to parts, "activePart" to document.part,
                "documentType" to document.documentType, "dirty" to dirty, "readOnly" to current.readOnly, "busy" to false)
        }) { emit(it) }
    }
    private fun signal(number: Int, payload: String) {
        when (number) {
            Document.CALLBACK_INVALIDATE_TILES -> { revision++; emit(message("invalidate")) }
            Document.CALLBACK_DOCUMENT_SIZE_CHANGED, Document.CALLBACK_SET_PART -> updateState()
            Document.CALLBACK_STATE_CHANGED -> {
                val name = payload.substringBefore('='); val value = payload.substringAfter('=', "")
                if (name == ".uno:ModifiedStatus") {
                    if (value == "true") dirty = true
                    else if (editVersion == savedEditVersion) dirty = false
                    emit(message("state", "dirty" to dirty))
                }
                else emit(message("state", "commands" to JSONObject().put(name, value)))
            }
            Document.CALLBACK_UNO_COMMAND_RESULT -> {
                val result = JSONObject(payload)
                if (!result.optBoolean("success", true)) emit(message("error", "message" to "当前文档无法执行 ${result.optString("commandName")}"))
            }
            Document.CALLBACK_INVALIDATE_VISIBLE_CURSOR -> {
                val rect = if (payload.startsWith('{')) JSONObject(payload).optString("rectangle") else payload
                val values = rect.split(',').mapNotNull { it.trim().toIntOrNull() }
                if (values.size == 4) emit(message("selection", "cursor" to JSONObject().put("x", values[0]).put("y", values[1]).put("width", values[2]).put("height", values[3]), "visible" to true))
            }
            Document.CALLBACK_CURSOR_VISIBLE -> if (payload == "false") emit(message("selection", "visible" to false))
            Document.CALLBACK_TEXT_SELECTION -> {
                val rects = JSONArray()
                payload.split(';').forEach { rect -> val v = rect.split(',').mapNotNull { it.trim().toIntOrNull() }; if (v.size == 4) rects.put(JSONObject().put("x", v[0]).put("y", v[1]).put("width", v[2]).put("height", v[3])) }
                emit(message("selection", "rects" to rects))
            }
        }
    }

    private fun render(request: JSONObject) {
        viewport = request
        val current = session ?: return
        if (!foreground) return
        val version = renderEpoch.incrementAndGet()
        val nativeRevision = revision
        receive(NativeOfficeEngine.withDocument(current) { document ->
            val tiles = DesktopCoreNative.officeVisibleTiles(document.documentWidth.toFloat(), document.documentHeight.toFloat(),
                request.getDouble("zoom").toFloat(), request.getDouble("dpr").toFloat(),
                request.getDouble("scrollX").toFloat(), request.getDouble("scrollY").toFloat(), request.getDouble("width").toFloat(), request.getDouble("height").toFloat())
            if (tiles.size >= 8 && (current.tileTwipWidth != tiles[6].roundToInt() || current.tileTwipHeight != tiles[7].roundToInt())) {
                current.tileTwipWidth=tiles[6].roundToInt(); current.tileTwipHeight=tiles[7].roundToInt()
                document.setClientZoom(NativeOfficeEngine.TILE_PIXELS, NativeOfficeEngine.TILE_PIXELS, current.tileTwipWidth, current.tileTwipHeight)
            }
            document.part to tiles
        }) { (part, tiles) ->
            fun next(offset: Int) {
                if (disposed || version != renderEpoch.get() || !foreground) return
                if (offset == tiles.size) { emit(message("frame-complete", "generation" to request.getInt("generation"), "requestId" to request.getInt("requestId"))); return }
                val x = tiles[offset + 4].roundToInt(); val y = tiles[offset + 5].roundToInt()
                val width = tiles[offset + 6].roundToInt(); val height = tiles[offset + 7].roundToInt()
                val key = "${current.directory.name}-$nativeRevision-$part-$x-$y-$width-$height.png"
                fun display(bytes: ByteArray) {
                    OfficeTiles.put(key, bytes)
                    emit(message("tile", "id" to key, "generation" to request.getInt("generation"), "requestId" to request.getInt("requestId"), "x" to tiles[offset],
                        "y" to tiles[offset + 1], "width" to tiles[offset + 2], "height" to tiles[offset + 3], "url" to "https://androiddesktop.office/tiles/$key"))
                    next(offset + 8)
                }
                val cached = OfficeTiles.get(key)
                if (cached != null) display(cached)
                else receive(NativeOfficeEngine.paint(current, x, y, width, height)) { bytes -> if (version == renderEpoch.get()) display(bytes) }
            }
            next(0)
        }
    }

    private fun handle(data: JSONObject) {
        when (data.getString("type")) {
            "ready" -> { uiReady=true; refreshDisplayProfile(); if (initial != null) open(initial) else { emit(message("empty")); recentDocuments() } }
            "open" -> onOpen()
            "create" -> confirmClose { create(OfficeDocumentKind.valueOf(data.getString("kind"))) }
            "recent" -> recentDocuments()
            "open-recent" -> confirmClose { open(OfficeSource(Uri.parse(data.getString("uri")), data.getString("title"))) }
            "retry" -> source?.let(::open)
            "about" -> dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title="文档引擎", message="LibreOffice ${NativeOfficeEngine.VERSION}\nMPL 2.0 · 本地排版与编辑\nGoogle Fonts Noto Emoji · OFL\n对应源码和许可证随应用提供。", positiveAction=DesktopMaterialDialogAction("close", "关闭")))
            "viewport" -> render(data)
            "input" -> session?.let { current -> if (beginEdit()) receive(NativeOfficeEngine.insertText(current, data.getString("text"))) { inserted -> if (inserted) markDirty() else error(IllegalStateException("当前对象无法插入文字")) } }
            "command" -> if (data.getString("command") == ".uno:InsertAnnotation") {
                inputDialog("添加批注", listOf("批注内容" to "")) { values ->
                    if (values[0].isNotBlank()) command(".uno:InsertAnnotation", JSONObject().put("Text", argument("string", values[0])))
                }
            } else command(data.getString("command"), data.optJSONObject("arguments") ?: JSONObject())
            "key" -> session?.let { current ->
                if (data.getString("key") in listOf("Enter", "Tab", "Backspace", "Delete") && !beginEdit()) return@let
                val code = mapOf("ArrowUp" to 1024, "ArrowDown" to 1025, "ArrowLeft" to 1026, "ArrowRight" to 1027, "Home" to 1028, "End" to 1029, "PageUp" to 1030, "PageDown" to 1031, "Enter" to 1280, "Escape" to 1281, "Tab" to 1282, "Backspace" to 1283, "Delete" to 1286).getValue(data.getString("key")) or data.getInt("modifiers")
                receive(NativeOfficeEngine.withDocument(current) { it.postKeyEvent(Document.KEY_EVENT_PRESS, 0, code); it.postKeyEvent(Document.KEY_EVENT_RELEASE, 0, code) })
            }
            "pointer" -> session?.let { current ->
                if (!current.readOnly && data.getString("phase") == "move" && data.getInt("buttons") != 0) editVersion++
                receive(NativeOfficeEngine.withDocument(current) { document ->
                val phase = when(data.getString("phase")) { "down" -> Document.MOUSE_EVENT_BUTTON_DOWN; "up" -> Document.MOUSE_EVENT_BUTTON_UP; else -> Document.MOUSE_EVENT_MOVE }
                document.postMouseEvent(phase, data.getInt("x"), data.getInt("y"), data.getInt("count"), data.getInt("buttons"), data.getInt("modifiers"))
            }) }
            "part" -> session?.let { receive(NativeOfficeEngine.withDocument(it) { d -> d.setPart(data.getInt("index")) }) { revision++; updateState(); emit(message("invalidate")) } }
            "selection" -> selection(data.getString("action"))
            "save" -> if(data.getString("format") == "original") save() else export(data.getString("format"))
            "print" -> session?.let(onPrint)
            "properties" -> source?.let { dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title=it.title, message="位置：${it.uri}\nLibreOffice ${NativeOfficeEngine.VERSION}", positiveAction=DesktopMaterialDialogAction("close", "关闭"))) }
            "insert-image" -> onInsertImage(this)
            "insert-table" -> inputDialog("插入表格", listOf("列数" to "3", "行数" to "3"), true) { values -> command(".uno:InsertTable", JSONObject().put("Columns", argument("long", values[0].toInt())).put("Rows", argument("long", values[1].toInt()))) }
            "insert-link" -> inputDialog("插入链接", listOf("显示文字" to "", "网址" to "https://")) { values -> command(".uno:SetHyperlink", JSONObject().put("Hyperlink.Text", argument("string", values[0])).put("Hyperlink.URL", argument("string", values[1]))) }
            "search" -> command(".uno:ExecuteSearch", JSONObject().put("SearchItem.SearchString", argument("string", data.getString("query"))).put("SearchItem.Backward", argument("boolean", data.getBoolean("backwards"))).put("SearchItem.Command", argument("long", 0)))
            "page-layout" -> {
                val size = when (data.getString("size")) {
                    "A5" -> 14800 to 21000
                    "Letter" -> 21590 to 27940
                    "Legal" -> 21590 to 35560
                    else -> 21000 to 29700
                }
                val (width, height) = if (data.getString("orientation") == "landscape") size.second to size.first else size
                command(".uno:AttributePageSize", JSONObject().put("AttributePageSize.Width", argument("long", width))
                    .put("AttributePageSize.Height", argument("long", height)))
            }
        }
    }
    private fun argument(type: String, value: Any) = JSONObject().put("type", type).put("value", value)
    private fun beginEdit(): Boolean {
        if (session?.readOnly == true) { error(IllegalStateException("文档为只读，请先另存为副本")); return false }
        editVersion++
        return true
    }
    private fun markDirty() { dirty = editVersion != savedEditVersion; emit(message("state", "dirty" to dirty)); revision++; emit(message("invalidate")) }
    private fun command(name: String, args: JSONObject) {
        val edits = if (name == ".uno:ExecuteSearch") replacesDocument(args)
            else name !in listOf(".uno:SelectAll", ".uno:GoToEndOfDoc", ".uno:GoToStartOfDoc", ".uno:ShowTrackedChanges")
        if (edits && !beginEdit()) return
        session?.let { current -> receive(NativeOfficeEngine.command(current, name, args.toString())) {
            if (edits) markDirty()
        } }
    }
    /** ExecuteSearch is a query unless SearchItem.Command explicitly requests a replace (FIND=0/FIND_ALL=1/REPLACE=2/REPLACE_ALL=3). */
    private fun replacesDocument(args: JSONObject): Boolean {
        val command = args.getJSONObject("SearchItem.Command").getLong("value")
        return command == 2L || command == 3L
    }
    private fun selection(action: String) {
        val current = session ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (action == "paste") {
            if (!beginEdit()) return
            val item = clipboard.primaryClip?.getItemAt(0) ?: return
            val html = item.htmlText
            val future = if (html != null) NativeOfficeEngine.paste(current, "text/html", html.toByteArray(Charsets.UTF_8))
                else NativeOfficeEngine.insertText(current, item.coerceToText(context).toString())
            receive(future) { inserted -> if (inserted) markDirty() else error(IllegalStateException("当前对象无法粘贴内容")) }
        } else receive(NativeOfficeEngine.selectedText(current).thenCombine(NativeOfficeEngine.selectedHtml(current)) { text, html -> text to html }) { (text, html) ->
            clipboard.setPrimaryClip(ClipData.newHtmlText(current.title, text, html))
            if (action == "cut") command(".uno:Delete", JSONObject())
        }
    }
    fun save(after: () -> Unit = {}) {
        val version = editVersion
        session?.let { receive(NativeOfficeEngine.saveOriginal(it)) {
            savedEditVersion = version
            dirty = editVersion != version
            emit(message("saved", "dirty" to dirty))
            if (!dirty) after()
        } }
    }
    private fun export(format: String) {
        val version = editVersion
        session?.let { current -> NativeOfficeEngine.export(current, format, retain=true).whenComplete { file, cause -> post {
            if (disposed || session !== current) { if (file != null) NativeOfficeEngine.discardExport(file); return@post }
            if (cause != null) error(cause) else {
                if (format != "pdf") editableExports[file] = version
                onSaveAs(this, file, current.title.substringBeforeLast('.') + ".$format")
            }
        } } }
    }
    fun cancelExport(file: File) { editableExports.remove(file); NativeOfficeEngine.discardExport(file) }
    fun completeExport(file: File, target: Uri) {
        val version = editableExports.remove(file)
        val current = session
        NativeOfficeEngine.copyExport(context.applicationContext, file, target).whenComplete { _, cause -> post {
            if (disposed || session !== current) return@post
            if (cause != null) { NativeOfficeEngine.discardExport(file); error(cause); return@post }
            if (version != null && current != null) {
                val value = OfficeSource(target, requireNotNull(target.lastPathSegment))
                receive(NativeOfficeEngine.adoptSavedCopy(current, value.uri, value.title, clearModified=editVersion == version)) {
                    source = value; savedEditVersion = version; dirty = editVersion != version; onSourceChanged(value); updateState()
                    emit(message("saved", "dirty" to dirty))
                }
            } else emit(message("status", "message" to "文档副本已保存"))
        } }
    }
    fun insertImage(uri: Uri) {
        val current = session ?: return
        if (!beginEdit()) return
        receive(NativeOfficeEngine.withDocument(current) { context.contentResolver.openInputStream(uri).use { requireNotNull(it).readBytes() } }
            .thenCompose { bytes -> NativeOfficeEngine.paste(current, context.contentResolver.getType(uri) ?: "image/png", bytes) }) { inserted -> if (inserted) markDirty() else error(IllegalStateException("当前文档不支持此图片格式")) }
    }
    fun confirmClose(close: () -> Unit) {
        if (!dirty) { close(); return }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title="保存文档更改？", message=source?.title,
            negativeAction=DesktopMaterialDialogAction("cancel", "取消"),
            neutralAction=DesktopMaterialDialogAction("discard", "放弃更改") { dirty=false; close() },
            positiveAction=DesktopMaterialDialogAction("save", "保存并关闭") { save(close) }))
    }
    private fun inputDialog(title: String, fields: List<Pair<String,String>>, numeric: Boolean=false, secret: Boolean=false, apply: (List<String>) -> Unit) {
        val content = LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        val inputs = fields.map { (label, initial) ->
            val input = TextInputEditText(context).apply {
                setText(initial)
                if(numeric) inputType=InputType.TYPE_CLASS_NUMBER
                if(secret) inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            content.addView(TextInputLayout(context).apply { hint=label; addView(input) }); input
        }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title=title, content=content,
            negativeAction=DesktopMaterialDialogAction("cancel", "取消"), positiveAction=DesktopMaterialDialogAction("apply", "确定", dismissAfterClick=false) { handle ->
                val values=inputs.map { it.text.toString() }
                if (numeric && values.any { it.toIntOrNull()?.let { value -> value > 0 } != true }) {
                    inputs.forEach { input -> if (input.text.toString().toIntOrNull()?.let { it > 0 } != true) input.error="请输入大于零的整数" }
                } else { apply(values); handle.dismiss() }
            }))
    }
    fun setForeground(value: Boolean) {
        foreground=value
        if(value) { webView.onResume(); emit(message("request-viewport")) } else { renderEpoch.incrementAndGet(); webView.onPause() }
    }
    fun dispose() {
        disposed=true; loadEpoch.incrementAndGet(); renderEpoch.incrementAndGet()
        editableExports.clear()
        session?.let { NativeOfficeEngine.close(it) }; session=null
        webView.removeJavascriptInterface("OfficeHost"); webView.stopLoading(); removeView(webView); webView.destroy()
    }
}
