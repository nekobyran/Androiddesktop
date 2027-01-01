package io.github.androiddesktop

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.MotionEvent
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID

/** The controls have a private message channel; the app being displayed never receives it. */
internal class WebAppShellHost(
    context: Context,
    private val action: (String, JSONObject, (Result<Any?>) -> Unit) -> Unit,
    private val page: String = "index.html",
    private val onReady: () -> Unit = {},
) {
    val view = WebView(context)
    private var port: WebMessagePort? = null
    private var session = ""
    private var disposed = false
    private var state = JSONObject()
    private var displayProfile: GlobalUiScale.Profile? = null
    private var viewportWidthCss = 0.0
    private var appliedDisplayProfile: GlobalUiScale.Profile? = null
    private var appliedViewportWidthCss = -1.0
    private var pendingTouch: PendingTouch? = null
    private var touchSelection: TouchSelection? = null
    private val mainPath = "$PREFIX/$page"
    private val mainUrl = "$ORIGIN$mainPath"

    private class PendingTouch(val source: WebPageSelection, down: MotionEvent) {
        val events = mutableListOf(MotionEvent.obtain(down))
    }

    private data class TouchSelection(val source: WebPageSelection, val text: String?)

    init {
        view.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (!disposed && (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom)) {
                val profile = displayProfile
                if (profile != null) {
                    applyDisplayProfile(
                        profile,
                        GlobalUiScale.viewportWidthCss(profile, view.width),
                        force = true,
                    )
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun bindSelection(source: () -> WebPageSelection?) {
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pendingTouch?.let { finishTouch(it, null) }
                    touchSelection = null
                    val page = source()?.takeIf { it.view.hasFocus() } ?: return@setOnTouchListener false
                    val pending = PendingTouch(page, event)
                    pendingTouch = pending
                    // Chromium clears the selection as focus moves to the toolbar.
                    view.postDelayed({ finishTouch(pending, null) }, SELECTION_CAPTURE_TIMEOUT_MS)
                    page.read { finishTouch(pending, it) }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchSelection = null
                    val pending = pendingTouch ?: return@setOnTouchListener false
                    pendingTouch = null
                    pending.events.forEach(MotionEvent::recycle)
                    true
                }
                else -> {
                    val pending = pendingTouch ?: return@setOnTouchListener false
                    pending.events += MotionEvent.obtain(event)
                    true
                }
            }
        }
        view.setOnGenericMotionListener { _, event ->
            val pending = pendingTouch ?: return@setOnGenericMotionListener false
            if (!isButtonEvent(event)) return@setOnGenericMotionListener false
            pending.events += MotionEvent.obtain(event)
            true
        }
    }

    private fun isButtonEvent(event: MotionEvent): Boolean =
        event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE

    private fun finishTouch(pending: PendingTouch, selection: String?) {
        if (pendingTouch !== pending) return
        pendingTouch = null
        touchSelection = TouchSelection(pending.source, selection)
        // Send the original events to WebView so it handles the click, drag or long press.
        pending.events.forEach { event ->
            try {
                if (view.isAttachedToWindow) {
                    if (isButtonEvent(event)) view.onGenericMotionEvent(event)
                    else view.onTouchEvent(event)
                }
            } finally {
                event.recycle()
            }
        }
    }

    fun readSelection(page: WebPageSelection, pointer: Boolean, done: (Result<String>) -> Unit) {
        val captured = touchSelection
        touchSelection = null
        fun reply(text: String?) {
            if (text == null) done(Result.failure(IllegalStateException("未能读取网页选区，请重试")))
            else done(Result.success(text))
        }
        if (!pointer || captured == null) return page.read(::reply)
        if (captured.source.view !== page.view || !captured.source.isCurrent() || !page.isCurrent()) {
            return done(Result.failure(IllegalStateException("网页已切换，请重试")))
        }
        reply(captured.text)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        view.settings.apply {
            useWideViewPort = true
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        displayProfile?.let { applyDisplayProfile(it, viewportWidthCss, force = true) }
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                closePort()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                dispatchCurrentDisplayProfile(force = true)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                dispatchCurrentDisplayProfile(force = true)
                if (!disposed && url == mainUrl) bindPort()
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return true
                if (!isLocal(uri)) return true
                return if (request.isForMainFrame) uri.path != mainPath
                else uri.path != "$PREFIX/plugin-frame.html"
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                val uri = request?.url ?: return denied()
                if (!isLocal(uri)) return denied()
                val path = uri.path.orEmpty()
                val asset = when (path) {
                    "$PREFIX/plugin-frame.html" -> "neko-agent/plugin-frame.html"
                    "$PREFIX/plugin-frame.js" -> "neko-agent/plugin-frame.js"
                    else -> {
                        val name = path.removePrefix("$PREFIX/")
                        if (!path.startsWith("$PREFIX/") || !name.matches(Regex("[A-Za-z0-9_.-]+")) || name.contains("..")) return denied()
                        "neko-web-app/$name"
                    }
                }
                val stream = try { this@WebAppShellHost.view.context.assets.open(asset) } catch (_: java.io.IOException) { return denied() }
                val mime = when (asset.substringAfterLast('.', "")) {
                    "html" -> "text/html"
                    "js" -> "application/javascript"
                    "css" -> "text/css"
                    "svg" -> "image/svg+xml"
                    "png" -> "image/png"
                    else -> "application/octet-stream"
                }
                return WebResourceResponse(mime, if (mime.startsWith("image/")) null else "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), stream)
            }
        }
        view.loadUrl(mainUrl)
    }

    fun updateState(next: JSONObject) {
        state = next
        sendEvent("web.state", next)
    }

    fun applyDisplayProfile(profile: GlobalUiScale.Profile, viewportWidthCss: Double, force: Boolean = false) {
        if (disposed) return
        displayProfile = profile
        this.viewportWidthCss = viewportWidthCss
        if (!force && profile == appliedDisplayProfile &&
            kotlin.math.abs(viewportWidthCss - appliedViewportWidthCss) < 0.5) return
        appliedDisplayProfile = profile
        appliedViewportWidthCss = viewportWidthCss
        GlobalUiScale.applyDisplayProfileToWebView(view, profile, viewportWidthCss, pinScale = true)
    }

    private fun dispatchCurrentDisplayProfile(force: Boolean) {
        val profile = displayProfile ?: return
        applyDisplayProfile(profile, GlobalUiScale.viewportWidthCss(profile, view.width), force)
    }

    private fun bindPort() {
        closePort()
        session = UUID.randomUUID().toString()
        val channel = view.createWebMessageChannel()
        val local = channel[0]
        port = local
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(source: WebMessagePort, message: WebMessage) {
                if (source !== port || disposed) return
                val request = try { JSONObject(message.data ?: return) } catch (_: org.json.JSONException) { return }
                if (request.optInt("version") != 1 || request.optString("session") != session ||
                    request.optString("type") != "request") return
                val id = request.optInt("id")
                val method = request.optString("method")
                if (id <= 0 || method.isEmpty()) return
                action(method, request.optJSONObject("params") ?: JSONObject()) { result ->
                    view.post {
                        if (disposed || port !== source) return@post
                        val reply = JSONObject().put("version", 1).put("session", session).put("type", "reply").put("id", id)
                        result.fold(
                            onSuccess = { reply.put("ok", true).put("result", it ?: JSONObject.NULL) },
                            onFailure = { reply.put("ok", false).put("error", it.message ?: "操作失败") },
                        )
                        source.postMessage(WebMessage(reply.toString()))
                    }
                }
            }
        })
        val init = JSONObject().put("type", "ainavol:init").put("session", session).toString()
        view.postWebMessage(WebMessage(init, arrayOf(channel[1])), Uri.parse(ORIGIN))
        sendEvent("web.state", state)
        onReady()
    }

    fun sendEvent(name: String, data: JSONObject) {
        val target = port ?: return
        val event = JSONObject().put("version", 1).put("session", session).put("type", "event").put("event", name).put("data", data)
        target.postMessage(WebMessage(event.toString()))
    }

    private fun closePort() {
        port?.close()
        port = null
        pendingTouch?.events?.forEach(MotionEvent::recycle)
        pendingTouch = null
        touchSelection = null
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        closePort()
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.stopLoading()
        view.destroy()
    }

    private fun isLocal(uri: Uri): Boolean = uri.scheme == "https" && uri.host == "appassets.androidplatform.net" && (uri.port == -1 || uri.port == 443)
    private fun denied() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    companion object {
        private const val ORIGIN = "https://appassets.androidplatform.net"
        private const val PREFIX = "/neko-web-app"
        private const val SELECTION_CAPTURE_TIMEOUT_MS = 200L
    }
}
