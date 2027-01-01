package io.github.androiddesktop.office

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.print.PrintManager
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.SvgAppIconRenderer
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.GlobalUiScale
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/**
 * Managed native window for the in-house DOCX/ODT editor.
 *
 * HTML owns DOM selection and IME composition. Rust owns text, history and document files. This
 * view only displays render JSON, forwards bridge JSON, and translates Android window services.
 */
@SuppressLint("SetJavaScriptEnabled")
class SelfOfficeWindowPanel(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val initial: OfficeSource?,
    private val onOpen: () -> Unit,
    private val onSaveAs: (SelfOfficeWindowPanel, File, String) -> Unit,
    private val onSourceChanged: (OfficeSource?, String) -> Unit = { _, _ -> },
    private val onPickImage: (SelfOfficeWindowPanel, (Uri?) -> Unit) -> Unit = { _, done -> done(null) },
    private val initialImportCopy: Boolean = false,
    val family: OfficeFamily = OfficeFamily.Text,
    private val initialCreate: String? = null,
    private val onOtherFamilyCreate: (String) -> Unit = {},
    private val onOtherFamilyOpen: (OfficeSource) -> Unit = {},
) : FrameLayout(activity), BuiltinDisplayTarget {
    private var form = GlobalUiScale.mode(activity)

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        if (form == mode) return
        form = mode
        refreshDisplayProfile()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var uiReady = false
    private var foreground = true
    private var disposed = false
    private var afterSave: (() -> Unit)? = null
    private var pendingFlushId: Long? = null
    private var pendingClose: (() -> Unit)? = null
    private var pendingPick: PendingPick? = null
    private var pendingDroppedSource: Pair<OfficeSource, Boolean>? = null
    private var flushSequence = 0L
    private val engine = SelfOfficeEngine(activity.applicationContext, EngineHost(), family)
    private val editorAsset get() = if (family == OfficeFamily.Spreadsheet) "office/spreadsheet-editor.html" else EDITOR_ASSET
    private val editorOrigin get() = "$EDITOR_SCHEME_HOST/${editorAsset.substringAfterLast('/')}"

    val hasUnsavedChanges: Boolean get() = engine.hasUnsavedChanges

    private var windowBackdrop = false

    internal fun setWindowBackdrop(enabled: Boolean) {
        if (windowBackdrop == enabled) return
        windowBackdrop = enabled
        webView.setBackgroundColor(if (enabled) Color.TRANSPARENT else Color.WHITE)
        syncWindowBackdrop(webView)
    }

    private fun syncWindowBackdrop(view: WebView) {
        view.evaluateJavascript("document.documentElement.toggleAttribute('data-window-backdrop', $windowBackdrop)", null)
    }

    val webView = WebView(activity).apply {
        setBackgroundColor(Color.WHITE)
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "AndroidDesktop 自研 Office 文档编辑器"
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        // Every editor asset is app-owned and served by the interceptor. Cached document media
        // would outlive that document's handle and let an old URL return the previous image.
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = false
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.textZoom = 100
        settings.mediaPlaybackRequiresUserGesture = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        addJavascriptInterface(Bridge(), "SelfOfficeHost")
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                syncWindowBackdrop(view)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse = intercepted(request.url)
        }
    }

    init {
        webView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) refreshDisplayProfile()
        }
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        webView.loadUrl(editorOrigin)
    }

    private inner class Bridge {
        @JavascriptInterface
        fun postMessage(text: String) {
            if (!disposed) engine.dispatch(text)
        }
    }

    private inner class EngineHost : SelfOfficeEngine.Host {
        override fun uiReady(generation: Long) = handleUiReady(generation)
        override fun requestOpen(generation: Long) = handleOpenRequest(generation)
        override fun requestCreate(format: String, generation: Long) = handleCreateRequest(format, generation)
        override fun emitMessage(json: String, generation: Long) = handleMessage(json, generation)
        override fun saveAsRequested(file: File, title: String, generation: Long) =
            handleSaveAs(file, title, generation)
        override fun sourceChanged(source: OfficeSource?, title: String, generation: Long) =
            handleSourceChanged(source, title, generation)
        override fun saveFinished(success: Boolean, generation: Long) =
            handleSaveFinished(success, generation)
        override fun readClipboard(id: Any, generation: Long) = handleClipboardRead(id, generation)
        override fun writeClipboard(text: String, generation: Long) = handleClipboardWrite(text, generation)
        override fun spreadsheetClipboardRead(request: JSONObject, generation: Long) = handleSpreadsheetClipboard(request, null, generation)
        override fun spreadsheetClipboardWrite(text: String, request: JSONObject, generation: Long) = handleSpreadsheetClipboard(request, text, generation)
        override fun printDocument(generation: Long) = handlePrint(generation)
        override fun closeReady(id: Any, uncommitted: Boolean, generation: Long) =
            handleCloseReady(id, uncommitted, generation)
        override fun pickImage(id: Any, selection: JSONObject, maxWidthPt: Double, generation: Long) =
            handlePickImage(id, selection, maxWidthPt, generation)
    }

    fun open(value: OfficeSource, importCopy: Boolean = false) {
        if (!disposed) {
            afterSave = null
            pendingFlushId = null
            pendingClose = null
            pendingPick = null
            engine.open(value, importCopy)
        }
    }

    fun receiveDroppedFile(file: File, title: String = file.name, importCopy: Boolean = false) {
        if (disposed) return
        val source = OfficeSource(Uri.fromFile(file), title)
        if (!SelfOfficeFormats.supports(source)) {
            dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = "当前不能编辑此文档",
                message = SelfOfficeFormats.unsupportedMessage(source),
                positiveAction = DesktopMaterialDialogAction("close", "关闭"),
            ))
            return
        }
        if (SelfOfficeFormats.family(requireNotNull(SelfOfficeFormats.extension(source))) != family) {
            onOtherFamilyOpen(source)
            return
        }
        requestDroppedSource(source, importCopy)
    }

    private fun requestDroppedSource(source: OfficeSource, importCopy: Boolean) {
        val accept = {
            if (!uiReady) pendingDroppedSource = source to importCopy
            else confirmClose { open(source, importCopy) }
        }
        if (importCopy) dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "另存为文档副本",
            message = "此文件需要作为副本打开。保存时请选择文档副本的位置，原文件不会被覆盖。",
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("import", "打开副本") { accept() },
        )) else accept()
    }

    fun create(format: String) {
        if (!disposed) {
            afterSave = null
            pendingFlushId = null
            pendingClose = null
            pendingPick = null
            engine.create(format)
        }
    }

    fun save(after: () -> Unit = {}) {
        if (disposed) return
        afterSave = after
        engine.save()
    }

    fun completeExport(file: File, target: android.net.Uri) {
        if (!disposed) engine.completeExport(file, target)
    }

    fun cancelExport(file: File) {
        if (!disposed) engine.cancelExport(file)
    }

    fun confirmClose(close: () -> Unit) {
        if (disposed || pendingFlushId != null) return
        if (uiReady) {
            val id = ++flushSequence
            pendingFlushId = id
            pendingClose = close
            if (family == OfficeFamily.Spreadsheet) engine.requestCloseFlush(id)
            else emit(JSONObject().put("type", "flush").put("id", id))
            return
        }
        closeAfterFlush(close, uncommitted = false)
    }

    private fun closeAfterFlush(close: () -> Unit, uncommitted: Boolean) {
        if (uncommitted) {
            dialogs.showDesktopMaterialDialog(
                DesktopMaterialDialogSpec(
                    title = "存在未提交输入",
                    message = "部分输入未能提交，无法用保存操作弥补。请取消并复制正文，或放弃这些输入后关闭。",
                    negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                    neutralAction = DesktopMaterialDialogAction("discard", "放弃并关闭") { close() },
                ),
            )
            return
        }
        if (!hasUnsavedChanges) {
            close()
            return
        }
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "保存文档更改？",
                message = "当前文档有未保存内容。",
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                neutralAction = DesktopMaterialDialogAction("discard", "放弃更改") {
                    close()
                },
                positiveAction = DesktopMaterialDialogAction("save", "保存并继续") {
                    save(close)
                },
            ),
        )
    }

    fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (value) {
            webView.onResume()
            refreshDisplayProfile()
        } else {
            webView.onPause()
        }
    }

    fun refreshDisplayProfile() {
        if (!uiReady || disposed) return
        webView.settings.textZoom = 100
        emit(
            JSONObject()
                .put("type", "scale")
                .put("widthPx", webView.width)
                .put("fontScale", activity.resources.configuration.fontScale)
                .put("density", activity.resources.displayMetrics.density)
                .put("desktop", form == DesktopDisplayMode.Desktop),
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayProfile()
    }

    private fun handleUiReady(generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            uiReady = true
            refreshDisplayProfile()
            if (family == OfficeFamily.Spreadsheet) emit(JSONObject().put("type", "capabilities").put("capabilities", engine.spreadsheetCapabilities()))
            val dropped = pendingDroppedSource
            pendingDroppedSource = null
            if (dropped != null) confirmClose { open(dropped.first, dropped.second) }
            else if (initialCreate != null) create(initialCreate)
            else if (initial == null) emit(JSONObject().put("type", "home"))
            else if (initialImportCopy) {
                emit(JSONObject().put("type", "home"))
                requestDroppedSource(initial, true)
            }
            else open(initial)
        }
    }

    private fun handleOpenRequest(generation: Long) {
        mainHandler.post {
            if (!disposed && engine.isCurrent(generation)) confirmClose(onOpen)
        }
    }

    private fun handleCreateRequest(format: String, generation: Long) {
        mainHandler.post {
            if (!disposed && engine.isCurrent(generation)) {
                if (SelfOfficeFormats.family(format) != family) onOtherFamilyCreate(format)
                else confirmClose { create(format) }
            }
        }
    }

    private fun handleMessage(json: String, generation: Long) {
        mainHandler.post {
            if (!disposed && uiReady && engine.isCurrent(generation)) emitJson(json)
        }
    }

    private fun handleSaveAs(file: File, title: String, generation: Long) {
        mainHandler.post {
            if (!disposed && engine.isCurrent(generation)) onSaveAs(this, file, title)
        }
    }

    private fun handleSourceChanged(source: OfficeSource?, title: String, generation: Long) {
        mainHandler.post {
            if (!disposed && engine.isCurrent(generation)) onSourceChanged(source, title)
        }
    }

    private fun handleSaveFinished(success: Boolean, generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            val completion = afterSave
            afterSave = null
            if (success) completion?.invoke()
        }
    }

    private fun handleClipboardRead(id: Any, generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
            emit(JSONObject().put("type", "clipboard").put("id", id).put("text", text))
        }
    }

    private fun handleClipboardWrite(text: String, generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("AndroidDesktop Office", text))
        }
    }

    private fun handleSpreadsheetClipboard(request: JSONObject, text: String?, generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            try {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                if (text != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("AndroidDesktop Office", text))
                    engine.completeSpreadsheetClipboard(request, null)
                } else {
                    val value = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
                    engine.completeSpreadsheetClipboard(request, value)
                }
            } catch (error: Exception) {
                engine.completeSpreadsheetClipboard(request, null, error.message ?: "剪贴板不可用")
            }
        }
    }

    private fun handlePrint(generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            (activity.getSystemService(Context.PRINT_SERVICE) as PrintManager)
                .print("AndroidDesktop", webView.createPrintDocumentAdapter("AndroidDesktop"), null)
        }
    }

    private fun handleCloseReady(id: Any, uncommitted: Boolean, generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            if (pendingFlushId?.toString() != id.toString()) return@post
            val close = pendingClose ?: return@post
            pendingFlushId = null
            pendingClose = null
            closeAfterFlush(close, uncommitted)
        }
    }

    private fun handlePickImage(id: Any, selection: JSONObject, maxWidthPt: Double, generation: Long) {
        mainHandler.post {
            if (disposed || !engine.isCurrent(generation)) return@post
            if (pendingPick != null) {
                engine.failPick(id, "已有图片选择进行中")
                return@post
            }
            val pending = PendingPick(id, JSONObject(selection.toString()), maxWidthPt, generation)
            pendingPick = pending
            try {
                onPickImage(this) { uri -> mainHandler.post { finishPick(pending, uri) } }
            } catch (error: Throwable) {
                if (pendingPick === pending) {
                    pendingPick = null
                    engine.failPick(pending.id, error.message ?: "无法打开图片选择器")
                }
            }
        }
    }

    private fun finishPick(pending: PendingPick, uri: Uri?) {
        if (pendingPick !== pending) return
        pendingPick = null
        if (disposed || !engine.isCurrent(pending.generation)) return
        if (uri == null) {
            engine.cancelPickImage(pending.id)
        } else {
            engine.insertImage(pending.id, uri, pending.selection, pending.maxWidthPt)
        }
    }

    private fun emit(value: JSONObject) = emitJson(value.toString())

    private fun emitJson(json: String) {
        if (!disposed) {
            webView.evaluateJavascript("window.SelfOfficeUi.receive($json)", null)
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        afterSave = null
        pendingFlushId = null
        pendingClose = null
        pendingPick = null
        engine.close()
        webView.removeJavascriptInterface("SelfOfficeHost")
        webView.stopLoading()
        removeView(webView)
        webView.destroy()
    }

    private fun blockedResponse() = WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Blocked",
        emptyMap(),
        ByteArrayInputStream(byteArrayOf()),
    )

    /** Runs on the WebView request thread: only the editor, its local assets and document media load. */
    private fun intercepted(url: Uri): WebResourceResponse {
        if (url.toString() == editorOrigin) return editorResponse()
        if (url.toString() == "$EDITOR_SCHEME_HOST/glyph.svg") {
            val icon = if (family == OfficeFamily.Spreadsheet) "spreadsheet" else "office"
            val svg = SvgAppIconRenderer.maskSvg("io.github.androiddesktop.internal.$icon")
            return WebResourceResponse("image/svg+xml", "UTF-8", svg.byteInputStream())
        }
        if (url.toString() == "$EDITOR_SCHEME_HOST/app-window.js") {
            return WebResourceResponse("application/javascript", "UTF-8", context.assets.open("app-window.js"))
        }
        if (url.toString() == "$EDITOR_SCHEME_HOST/app-window.css") {
            return WebResourceResponse("text/css", "UTF-8", context.assets.open("app-window.css"))
        }
        val style = EDITOR_STYLES[url.toString()]
        if (style != null) {
            return try {
                WebResourceResponse("text/css", "UTF-8", context.assets.open("office/$style"))
            } catch (_: IOException) {
                notFoundResponse()
            }
        }
        if (family == OfficeFamily.Spreadsheet && url.toString() == SPREADSHEET_GEOMETRY_URL) {
            return try {
                WebResourceResponse(
                    "application/javascript", "UTF-8", 200, "OK",
                    mapOf("Cache-Control" to "no-store"),
                    context.assets.open("office/spreadsheet-geometry.js"),
                )
            } catch (_: IOException) {
                notFoundResponse()
            }
        }
        if (url.host == EDITOR_HOST && url.encodedPath.orEmpty().startsWith(MEDIA_PREFIX)) {
            val target = parseMedia(url) ?: return notFoundResponse()
            val payload = engine.openMedia(target.docId, target.resource) ?: return notFoundResponse()
            return WebResourceResponse(
                payload.mime,
                null,
                200,
                "OK",
                mapOf("Cache-Control" to "no-store"),
                payload.stream,
            )
        }
        return blockedResponse()
    }

    private fun editorResponse(): WebResourceResponse = try {
        WebResourceResponse(
            "text/html",
            "UTF-8",
            200,
            "OK",
            mapOf(
                "Cache-Control" to "no-store",
                "Content-Security-Policy" to
                    "default-src 'none'; script-src 'unsafe-inline' $EDITOR_SCHEME_HOST/app-window.js${if (family == OfficeFamily.Spreadsheet) " $SPREADSHEET_GEOMETRY_URL" else ""}; style-src 'unsafe-inline' $EDITOR_SCHEME_HOST/app-window.css ${EDITOR_STYLES.keys.joinToString(" ")}; " +
                    "img-src data: $EDITOR_SCHEME_HOST; font-src data:; connect-src 'none'; " +
                    "frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'",
            ),
            context.assets.open(editorAsset),
        )
    } catch (_: IOException) {
        notFoundResponse()
    }

    private fun parseMedia(url: Uri): MediaTarget? {
        if (url.scheme != "https") return null
        val rest = url.encodedPath.orEmpty().removePrefix(MEDIA_PREFIX)
        val separator = rest.indexOf('/')
        if (separator <= 0 || separator == rest.lastIndex) return null
        val docId = rest.substring(0, separator).toLongOrNull() ?: return null
        val resource = Uri.decode(rest.substring(separator + 1))
        if (resource.isBlank()) return null
        return MediaTarget(docId, resource)
    }

    private fun notFoundResponse() = WebResourceResponse(
        "text/plain",
        "UTF-8",
        404,
        "Not found",
        emptyMap(),
        ByteArrayInputStream(byteArrayOf()),
    )

    private data class MediaTarget(val docId: Long, val resource: String)

    private class PendingPick(
        val id: Any,
        val selection: JSONObject,
        val maxWidthPt: Double,
        val generation: Long,
    )

    private companion object {
        const val EDITOR_ASSET = "office/self-editor.html"
        const val EDITOR_HOST = "androiddesktop.office"
        const val EDITOR_SCHEME_HOST = "https://androiddesktop.office"
        const val SPREADSHEET_GEOMETRY_URL = "$EDITOR_SCHEME_HOST/spreadsheet-geometry.js"
        val EDITOR_STYLES = listOf("jsuites/toolbar.css", "jsuites/tabs.css", "office-tools.css")
            .associateBy { "$EDITOR_SCHEME_HOST/$it" }
        const val MEDIA_PREFIX = "/media/"
        const val EDITOR_ORIGIN = "$EDITOR_SCHEME_HOST/self-editor.html"
    }
}
