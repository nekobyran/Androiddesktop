package io.github.androiddesktop

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView as BlurView
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

internal interface DesktopOnboardingHost {
    val onboardingActivity: Activity
    val onboardingContentLayer: FrameLayout
    val onboardingDesktopLayer: View
    val onboardingBlurTarget: BlurTarget?
    val onboardingAnchor: View?
    val onboardingSelectedMode: DesktopDisplayMode
    fun onboardingSelectDisplayMode(mode: DesktopDisplayMode)
    fun onboardingMarkComplete()
    fun onboardingPermissionState(): JSONObject
    fun onboardingRefreshPermissions()
    fun onboardingRequestPermission(permission: String): Result<Unit>
    fun onboardingCloseCoreSetup()
    fun onboardingDismissed()
}

/** Trusted bundled onboarding UI. Its WebView never loads a remote page. */
internal class DesktopOnboardingOverlay(private val host: DesktopOnboardingHost) {
    companion object {
        const val PREFS_NAME = "androiddesktop.onboarding"
        const val KEY_COMPLETE = "onboarding_complete_v1"
        private const val ORIGIN = "https://appassets.androidplatform.net"
        private const val PREFIX = "/neko-onboarding/"
        private const val MAIN_URL = "${ORIGIN}${PREFIX}index.html"
    }

    private var container: FrameLayout? = null
    private var webView: WebView? = null
    private var port: WebMessagePort? = null
    private var session = ""
    private var suspendedForCore = false
    private var desktopAccessibility: Int? = null
    private val assetManager get() = host.onboardingActivity.assets

    fun isShowing(): Boolean = container != null
    fun isCoreSetupVisible(): Boolean = suspendedForCore

    @SuppressLint("SetJavaScriptEnabled")
    fun show() {
        if (isShowing()) return
        val activity = host.onboardingActivity
        if (activity.isFinishing || activity.isDestroyed) return
        val root = host.onboardingContentLayer
        if (!root.isAttachedToWindow) { root.post { show() }; return }
        suspendedForCore = false
        val overlay = object : FrameLayout(activity) {
            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                webView?.let(::applyPageScale)
                publishState()
            }
        }
        val page = WebView(activity)
        page.settings.apply {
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
        page.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) = closePort()
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url == MAIN_URL && webView === view) {
                    applyPageScale(page)
                    bindPort()
                }
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request ?: return true
                return !target.isForMainFrame || target.url.toString() != MAIN_URL
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                val uri = request?.url ?: return denied()
                if (uri.scheme != "https" || uri.host != "appassets.androidplatform.net" ||
                    (uri.port != -1 && uri.port != 443)) return denied()
                val asset = when (uri.path) {
                    "${PREFIX}index.html" -> "neko-onboarding/index.html"
                    "${PREFIX}onboarding.css" -> "neko-onboarding/onboarding.css"
                    "${PREFIX}onboarding.js" -> "neko-onboarding/onboarding.js"
                    "${PREFIX}ainavol-web-bridge-1.0.0.js" -> "neko-web-app/ainavol-web-bridge-1.0.0.js"
                    else -> return denied()
                }
                val stream = try { this@DesktopOnboardingOverlay.assetManager.open(asset) } catch (_: java.io.IOException) { return denied() }
                val mime = when (asset.substringAfterLast('.')) {
                    "html" -> "text/html"
                    "css" -> "text/css"
                    else -> "application/javascript"
                }
                return WebResourceResponse(mime, "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), stream)
            }
        }
        // 模糊层只取壁纸，主题底色填满其余区域。
        val backdrop = FrameLayout(activity).apply {
            setBackgroundColor(Material3Tokens.Surface)
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val blurTarget = host.onboardingBlurTarget
        if (blurTarget != null) {
            backdrop.addView(
                BlurView(activity).apply {
                    setupWith(blurTarget)
                        .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.Surface, 96))
                        .setBlurEnabled(true)
                        .setBlurRadius(28f)
                },
                FrameLayout.LayoutParams(-1, -1),
            )
        }
        page.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) applyPageScale(page)
        }
        page.setBackgroundColor(Color.TRANSPARENT)
        overlay.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        overlay.addView(page, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        container = overlay
        webView = page
        setDesktopAccessibilityBlocked(true)
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { _, insets ->
            overlay.post { publishState() }
            insets
        }
        ViewCompat.requestApplyInsets(overlay)
        page.requestFocus()
        host.onboardingRefreshPermissions()
        page.loadUrl(MAIN_URL)
    }

    fun back(): Boolean {
        if (!isShowing()) return false
        if (suspendedForCore) host.onboardingCloseCoreSetup()
        else sendEvent("onboarding.back", JSONObject())
        return true
    }

    fun suspendForCoreSetup() {
        if (!isShowing()) return
        suspendedForCore = true
        container?.visibility = View.GONE
        setDesktopAccessibilityBlocked(false)
    }

    fun resumeAfterCoreSetup() {
        if (!suspendedForCore) return
        suspendedForCore = false
        container?.visibility = View.VISIBLE
        container?.bringToFront()
        setDesktopAccessibilityBlocked(true)
        host.onboardingRefreshPermissions()
        publishState()
    }

    fun permissionsChanged(snapshot: JSONObject) = sendEvent("onboarding.permissions.changed", snapshot)

    fun refreshState() {
        if (isShowing()) publishState()
    }

    fun dismiss(complete: Boolean) {
        val overlay = container ?: return
        if (complete) host.onboardingMarkComplete()
        closePort()
        val page = webView
        webView = null
        (page?.parent as? ViewGroup)?.removeView(page)
        page?.stopLoading()
        page?.destroy()
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        container = null
        suspendedForCore = false
        setDesktopAccessibilityBlocked(false)
        host.onboardingDismissed()
    }

    private fun setDesktopAccessibilityBlocked(blocked: Boolean) {
        val desktop = host.onboardingDesktopLayer
        if (blocked) {
            if (desktopAccessibility == null) desktopAccessibility = desktop.importantForAccessibility
            desktop.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            desktopAccessibility?.let { desktop.importantForAccessibility = it }
            desktopAccessibility = null
        }
    }

    private fun bindPort() {
        val page = webView ?: return
        closePort()
        session = UUID.randomUUID().toString()
        val channel = page.createWebMessageChannel()
        val local = channel[0]
        port = local
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(source: WebMessagePort, message: WebMessage) {
                if (source !== port) return
                val request = try { JSONObject(message.data ?: return) } catch (_: org.json.JSONException) { return }
                if (request.optInt("version") != 1 || request.optString("session") != session ||
                    request.optString("type") != "request") return
                val id = request.optInt("id")
                if (id <= 0) return
                val method = request.optString("method")
                val params = request.optJSONObject("params") ?: JSONObject()
                val result: Result<Any> = when (method) {
                    "onboarding.state" -> Result.success(state())
                    "permissions.get" -> {
                        host.onboardingRefreshPermissions()
                        Result.success(host.onboardingPermissionState())
                    }
                    "permissions.request" -> host.onboardingRequestPermission(params.optString("permission"))
                        .map { JSONObject() }
                    "onboarding.finish" -> {
                        val mode = when (params.optString("mode")) {
                            "android" -> DesktopDisplayMode.Android
                            "desktop" -> DesktopDisplayMode.Desktop
                            else -> null
                        }
                        if (mode == null) Result.failure(IllegalArgumentException("请选择桌面方式"))
                        else {
                            host.onboardingSelectDisplayMode(mode)
                            Result.success(JSONObject())
                        }
                    }
                    else -> Result.failure(IllegalArgumentException("不支持的引导操作：$method"))
                }
                val reply = JSONObject().put("version", 1).put("session", session).put("type", "reply").put("id", id)
                result.fold(
                    onSuccess = { reply.put("ok", true).put("result", it) },
                    onFailure = { reply.put("ok", false).put("error", it.message ?: "操作失败") },
                )
                if (source === port) source.postMessage(WebMessage(reply.toString()))
                if (method == "onboarding.finish" && result.isSuccess) page.post { dismiss(complete = true) }
            }
        })
        page.postWebMessage(WebMessage(JSONObject().put("type", "ainavol:init").put("session", session).toString(), arrayOf(channel[1])), Uri.parse(ORIGIN))
        publishState()
    }

    private fun state(): JSONObject {
        val context = host.onboardingActivity
        val view = container
        val insets = view?.let { ViewCompat.getRootWindowInsets(it) }
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value / density).roundToInt()
        fun color(value: Int) = "#%06X".format(Locale.ROOT, value and 0xFFFFFF)
        val theme = JSONObject()
            .put("dark", ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5)
            .put("surface", color(Material3Tokens.Surface)).put("surfaceContainer", color(Material3Tokens.SurfaceContainer))
            .put("surfaceContainerHigh", color(Material3Tokens.SurfaceContainerHigh))
            .put("onSurface", color(Material3Tokens.OnSurface)).put("onSurfaceVariant", color(Material3Tokens.OnSurfaceVariant))
            .put("primary", color(Material3Tokens.Primary)).put("onPrimary", color(Material3Tokens.OnPrimary))
            .put("primaryContainer", color(Material3Tokens.PrimaryContainer)).put("onPrimaryContainer", color(Material3Tokens.OnPrimaryContainer))
            .put("outline", color(Material3Tokens.Outline)).put("error", color(Material3Tokens.Error))
        return JSONObject().put("selectedMode", if (host.onboardingSelectedMode == DesktopDisplayMode.Android) "android" else "desktop")
            .put("theme", theme).put("reducedMotion", AppMotion.reducedMotion(context))
            .put("springSamples", org.json.JSONArray((0..30).map {
                MotionTokens.Underdamped.getInterpolation(it / 30f)
            }))
            .put("safeInsets", JSONObject().put("top", dp(insets?.top ?: 0)).put("right", dp(insets?.right ?: 0))
                .put("bottom", dp(insets?.bottom ?: 0)).put("left", dp(insets?.left ?: 0)))
            .put("permissions", host.onboardingPermissionState())
    }

    private fun applyPageScale(page: WebView) {
        val profile = GlobalUiScale.profile(page.context.applicationContext)
        GlobalUiScale.applyDisplayProfileToWebView(page, profile, GlobalUiScale.viewportWidthCss(profile, page.width), pinScale = true)
    }

    private fun publishState() {
        if (port != null && isShowing()) sendEvent("onboarding.state", state())
    }

    private fun sendEvent(event: String, data: JSONObject) {
        port?.postMessage(WebMessage(JSONObject().put("version", 1).put("session", session)
            .put("type", "event").put("event", event).put("data", data).toString()))
    }

    private fun closePort() { port?.close(); port = null }
    private fun denied() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
}
