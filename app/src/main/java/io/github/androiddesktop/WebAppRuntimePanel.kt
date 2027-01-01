package io.github.androiddesktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.androiddesktop.browser.BrowserDownloadRequest
import io.github.androiddesktop.browser.BrowserDownloads
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.io.File
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.Socket

/**
 * Web 应用运行时面板：用系统自带 WebView 直接加载本地或远程 web 应用。
 *
 * 技术边界说明（与需求 16 的落地方式一致）：
 *  - 本地应用通过本面板内置的 loopback 静态服务运行：只监听 127.0.0.1 随机端口、
 *    只服务应用目录内文件并拒绝路径穿越，WebView 以 http://127.0.0.1:port/entry 访问。
 *  - 需求 16 的本机后端有两种落地方式（由 manifest 的 backend 字段声明）：
 *    1) routes：应用包内 backend/routes.json 定义 GET/POST 规则，由内置 loopback 直接应答；
 *    2) linux-script：应用包内 backend 启动脚本，用 ProcessBuilder 起进程并把 /api/ 反代过去。
 *    两者都失败时明确降级为静态服务并在状态栏说明原因，不伪造成功。
 *  - 远程 URL 直接加载，可注册为桌面应用图标。
 */
class WebAppRuntimePanel(
    context: Context,
    private val windowId: Int,
    private val isMobile: () -> Boolean,
    private val onStatus: (String) -> Unit = {},
    private val onRequestRegisterDesktopApp: ((name: String, entryPath: String) -> Boolean)? = null,
    private val onReturnToDesktop: () -> Unit,
    private val onSendToAgent: (NekoWebAppSource) -> Result<Unit>,
    private val onManagePlugins: () -> Result<Unit>,
    private val onPluginSearch: (String, (Result<JSONObject>) -> Unit) -> Unit,
    private val onSourceInvalidated: (Int, String) -> Unit,
) : LinearLayout(context) {

    private val webView: WebView = WebView(context)
    private val shell = WebAppShellHost(context, ::handleShellAction)
    var instanceId: String = UUID.randomUUID().toString()
        private set
    private var disposed = false
    private val automation = WebAppAutomation(webView, windowId) { !disposed && instanceId == it }
    private var pageRevision = 0L
    private var sourceKey: String? = null
    private var contentOrigin: String? = null
    private var preserveNextOrigin = false
    private var statusText = ""
    private var loadProgress = 0
    private var canInstallContainer = false
    private var backendGeneration = 0
    private var requestedShellHeight = 64
    private var displayProfile = GlobalUiScale.profile(context.applicationContext)
    private var appliedDisplayProfile: GlobalUiScale.Profile? = null
    private var appliedViewportWidthCss = -1.0
    private var drawerOpen = false
    private val webSurface = FrameLayout(context)
    private var localEntryPath: String? = null
    private var canRegisterDesktopApp = false
    private var localBackend: AppBackendSpec = AppBackendSpec.none()
    private var displayName: String = "Web 应用"
    private var server: LoopbackServer? = null
    /** 当前面板负责的后端应用根目录；切换应用时只停自己这一个。 */
    private var backendRoot: File? = null
    private var lastBackendStatus: LinuxBackendStatus = LinuxBackendStatus(LinuxBackendStatus.Phase.IDLE)
    private var backendReadyReloaded = false
    private val pluginChangeListener: () -> Unit = {
        post { if (!disposed) shell.sendEvent("plugins.changed", JSONObject()) }
    }
    init {
        NekoSharedPlugins.addChangeListener(pluginChangeListener)
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
        configureWebView()
        addView(webSurface, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        webSurface.addView(webView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            topMargin = dp(requestedShellHeight)
        })
        webSurface.addView(shell.view, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(requestedShellHeight)))
        shell.view.elevation = dp(2).toFloat()
        shell.view.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                resizeShell(requestedShellHeight)
            }
        }
        addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                dispatchDisplayProfile(force = true)
            }
            resizeShell(requestedShellHeight)
        }
        shell.bindSelection(::pageSelection)
        dispatchDisplayProfile(force = true)
        shell.start()
        publishState()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            // 多文件资源由应用专属 loopback 服务提供，不开放 WebView 文件或内容 URI 读取。
            allowFileAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = false
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                pageRevision++
                appliedDisplayProfile = null
                appliedViewportWidthCss = -1.0
                val nextOrigin = originOf(url)
                if (contentOrigin != null && contentOrigin != nextOrigin && !preserveNextOrigin) invalidateSource()
                contentOrigin = nextOrigin
                preserveNextOrigin = false
                publishState()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                dispatchDisplayProfile(force = true)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                dispatchDisplayProfile(force = true)
                publishState()
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                loadProgress = newProgress
                publishState()
            }

            override fun onReceivedTitle(view: WebView?, title: String?) = publishState()
        }
        webView.setDownloadListener { url, agent, disposition, mime, _ ->
            val request = BrowserDownloadRequest(url, agent, disposition, mime, CookieManager.getInstance().getCookie(url))
            BrowserDownloads.enqueue(context, request) { result ->
                if (!disposed) result.onSuccess { setStatus("下载已加入系统任务") }
                    .onFailure { setStatus("下载失败：${it.message}") }
            }
        }
    }

    /** 加载本地入口文件（通常是应用市场安装的 web 应用入口）。 */
    fun loadLocalApp(name: String, entryPath: String, backend: AppBackendSpec? = null) {
        switchSource("local:$entryPath")
        val previousLocalOrigin = server?.entryUrl?.let(::originOf)
        displayName = name.ifBlank { "Web 应用" }
        localEntryPath = entryPath
        canRegisterDesktopApp = WebAppShortcutResolver.resolve(context, entryPath)?.isSuccess == true
        stopServer()
        stopBackend()
        webView.stopLoading()
        val file = File(entryPath)
        if (!file.isFile) {
            webView.loadUrl("about:blank")
            setStatus("入口文件不存在：$entryPath")
            return
        }
        val root = file.parentFile
        if (root == null) {
            setStatus("本地应用缺少所在目录：$entryPath")
            return
        }
        val entryRel = file.absolutePath.removePrefix(root.absolutePath).trimStart(File.separatorChar)
        val resolvedBackend = backend ?: AppBackendSpec.none()
        localBackend = resolvedBackend
        lastBackendStatus = LinuxBackendStatus(LinuxBackendStatus.Phase.IDLE)
        backendReadyReloaded = false
        canInstallContainer = false
        val routes = if (resolvedBackend.isRoutes) loadRoutes(root, resolvedBackend) else emptyList()
        // 后端地址在请求到来时才解析：容器可能还在展开 rootfs，页面可以先加载再重试 /api/*。
        val backendUrlProvider: () -> String? = { LinuxBackendRuntime.baseUrlFor(root) }
        val serverResult = runCatching {
            LoopbackServer(root, entryRel.ifEmpty { file.name }, routes, backendUrlProvider).also { it.start() }
        }
        val started = serverResult.getOrNull()
        if (started != null) {
            server = started
            val backendText = when {
                resolvedBackend.isRoutes ->
                    if (routes.isEmpty()) "后端：routes（未找到 routes.json，已降级静态）" else "后端：routes · ${routes.size} 条规则"
                resolvedBackend.isLinuxScript -> "后端：linux-script 启动中…"
                else -> "后端：无（静态）"
            }
            setStatus("本地服务 · 127.0.0.1:${started.port} · ${file.name} · $backendText")
            preserveNextOrigin = previousLocalOrigin != null && contentOrigin == previousLocalOrigin
            webView.loadUrl(started.entryUrl)
            if (resolvedBackend.isLinuxScript) startBackend(root, resolvedBackend)
        } else {
            webView.loadUrl("about:blank")
            val reason = serverResult.exceptionOrNull()?.message ?: "未知错误"
            setStatus("本地服务启动失败：$reason")
        }
    }

    /** 加载远程 web 应用（或本地 loopback HTTP 后端地址）。 */
    fun loadRemoteApp(name: String, url: String) {
        switchSource("remote:$url")
        stopServer()
        stopBackend()
        displayName = name.ifBlank { "Web 应用" }
        localEntryPath = null
        canRegisterDesktopApp = false
        canInstallContainer = false
        val parsed = android.net.Uri.parse(url)
        if (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()) {
            webView.loadUrl("about:blank")
            setStatus("远程应用地址必须是 HTTP(S) URL")
            return
        }
        setStatus(url)
        webView.loadUrl(url)
    }

    fun canGoBack(): Boolean = webView.canGoBack()

    fun goBack(): Boolean {
        if (!webView.canGoBack()) return false
        webView.goBack()
        return true
    }

    /**
     * 需求 16：改完 index.html 或 backend 下的文件后点“重启”即可整条链路重来——
     * 本地应用重建 loopback 服务并重启后端进程，远程应用只做页面刷新。
     */
    private fun reloadLocalOrWeb() {
        val entry = localEntryPath
        if (entry == null) {
            webView.reload()
            return
        }
        loadLocalApp(displayName, entry, localBackend)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        NekoSharedPlugins.removeChangeListener(pluginChangeListener)
        onSourceInvalidated(windowId, instanceId)
        stopServer()
        stopBackend()
        shell.dispose()
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.destroy()
    }

    private fun stopServer() {
        server?.close()
        server = null
    }

    private fun stopBackend() {
        backendGeneration++
        val root = backendRoot
        backendRoot = null
        if (root != null) LinuxBackendRuntime.stop(root)
    }

    /** 需求 16：读取 backend/routes.json，解析失败按无规则处理（降级静态）。 */
    private fun loadRoutes(root: File, backend: AppBackendSpec): List<LoopbackRoute> {
        val rel = backend.entry.ifEmpty { AppBackendSpec.DEFAULT_ROUTES_ENTRY }
        val file = File(root, rel)
        if (!file.isFile) return emptyList()
        return runCatching { LoopbackRoute.parseAll(file.readText(Charsets.UTF_8)) }
            .getOrElse { error ->
                setStatus("routes.json 解析失败：${error.message}")
                emptyList()
            }
    }

    /**
     * 需求 16：启动应用包内的 linux-script 后端。
     *
     * 整条链路都走随包 proot + Alpine：容器缺失时先按需展开随包 rootfs（后台线程，不卡 UI），
     * 端口按应用分配并写入 backend/port.txt，启动后轮询 / 直到 200 才显示“运行中 · 端口 N”。
     * 容器不可用时只报错并给出一键安装入口，绝不回退到宿主 sh 假装成功。
     */
    private fun startBackend(root: File, backend: AppBackendSpec) {
        backendRoot = root
        val generation = ++backendGeneration
        LinuxBackendRuntime.launch(context, root, backend) { status -> post {
            if (!disposed && generation == backendGeneration) applyBackendStatus(status)
        } }
    }

    /** 一键安装入口：重走“展开容器 → 启动后端 → 健康检查”整条链路。 */
    private fun onInstallContainerRequested(): Boolean {
        val root = backendRoot
        if (root == null) {
            setStatus("当前没有需要容器的后端应用")
            return false
        }
        applyBackendStatus(LinuxBackendStatus(LinuxBackendStatus.Phase.INSTALLING, detail = "从面板触发的安装"))
        val generation = ++backendGeneration
        LinuxBackendRuntime.launch(context, root, localBackend) { status -> post {
            if (!disposed && generation == backendGeneration) applyBackendStatus(status)
        } }
        return true
    }

    private fun applyBackendStatus(status: LinuxBackendStatus) {
        lastBackendStatus = status
        canInstallContainer = status.phase == LinuxBackendStatus.Phase.NEEDS_CONTAINER
        val serverText = server?.let { "本地服务 · 127.0.0.1:${it.port}" }.orEmpty()
        // label() 已包含失败/缺容器原因，这里只补“进行中”的细粒度说明，避免重复。
        val detail = status.detail.takeIf {
            it.isNotBlank() && status.phase in setOf(
                LinuxBackendStatus.Phase.PREPARING,
                LinuxBackendStatus.Phase.INSTALLING,
                LinuxBackendStatus.Phase.STARTING,
            )
        }
        val base = listOfNotNull(serverText.takeIf { it.isNotEmpty() }, "后端：" + status.label(), detail).joinToString(" · ")
        val suffix = when (status.phase) {
            LinuxBackendStatus.Phase.FAILED, LinuxBackendStatus.Phase.NEEDS_CONTAINER -> {
                val tail = backendLogText().trim().lines().takeLast(2).joinToString(" / ")
                if (tail.isNotEmpty()) "\n$tail" else ""
            }
            LinuxBackendStatus.Phase.RUNNING -> status.healthNote.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            else -> ""
        }
        setStatus(base + suffix)
        // 首次安装容器可能比页面首发请求更慢：后端就绪后刷新一次页面，页面直接拿到后端 JSON。
        if (status.phase == LinuxBackendStatus.Phase.RUNNING && !backendReadyReloaded && localEntryPath != null) {
            backendReadyReloaded = true
            webView.reload()
        }
    }

    /** 后端最近日志（安装 + 进程输出），供面板“查看日志”与失败提示展示。 */
    fun backendLogText(): String {
        val root = backendRoot ?: return ""
        return LinuxBackendRuntime.tailLog(root)
    }

    private fun setStatus(message: String) {
        statusText = message
        publishState()
        onStatus(message)
    }

    private fun pageSelection(): WebPageSelection {
        val revision = pageRevision
        val instance = instanceId
        val url = webView.url
        return WebPageSelection(webView) {
            !disposed && instanceId == instance && pageRevision == revision && webView.url == url
        }
    }

    private fun handleShellAction(method: String, params: JSONObject, done: (Result<Any?>) -> Unit) {
        fun fail(message: String) = done(Result.failure(IllegalStateException(message)))
        when (method) {
            "shell.resize" -> {
                resizeShell(params.optInt("height", 64))
                done(Result.success(JSONObject()))
            }
            "shell.drawer" -> {
                val open = params.opt("open") as? Boolean ?: return fail("抽屉状态无效")
                drawerOpen = open
                if (open) shell.view.bringToFront()
                resizeShell(requestedShellHeight)
                done(Result.success(JSONObject()))
            }
            "web.reload" -> {
                if (webView.url.isNullOrBlank()) return fail("网页尚未加载")
                if (localEntryPath != null && !File(localEntryPath!!).isFile) return fail("本地入口文件不存在")
                reloadLocalOrWeb()
                done(Result.success(JSONObject().put("message", "已开始重新加载")))
            }
            "web.back" -> {
                if (!goBack()) return fail("没有可返回的页面")
                done(Result.success(JSONObject()))
            }
            "web.desktop" -> {
                done(Result.success(JSONObject()))
                post { if (!disposed) onReturnToDesktop() }
            }
            "web.log" -> done(Result.success(JSONObject().put("text", backendLogText().takeLast(3000).ifBlank { "（当前没有后端输出）" })))
            "web.register" -> {
                val entry = localEntryPath ?: return fail("远程应用请先在应用市场安装为本地应用后再注册")
                if (WebAppShortcutResolver.resolve(context, entry)?.isSuccess != true) {
                    canRegisterDesktopApp = false
                    publishState()
                    return fail("Web 应用入口已失效，请先重新打开或安装")
                }
                val register = onRequestRegisterDesktopApp ?: return fail("当前入口不支持注册桌面图标")
                if (!register(displayName, entry)) return fail("添加到桌面失败：桌面网格已满")
                setStatus("已添加到桌面：$displayName")
                done(Result.success(JSONObject().put("message", "已添加到桌面")))
            }
            "web.installContainer" -> {
                if (!canInstallContainer || !onInstallContainerRequested()) return fail("当前无需安装容器")
                done(Result.success(JSONObject().put("message", "已开始准备容器")))
            }
            "web.sendToAgent" -> {
                val current = instanceId
                shell.readSelection(pageSelection(), params.optBoolean("pointer")) { result ->
                    val selection = result.getOrElse {
                        done(Result.failure(it))
                        return@readSelection
                    }
                    val source = NekoWebAppSource(windowId, current, webView.title.orEmpty().ifBlank { displayName }, webView.url.orEmpty(), selection)
                    onSendToAgent(source).fold(
                        onSuccess = { done(Result.success(JSONObject().put("message", "已在 hegimi 创建未发送草稿"))) },
                        onFailure = { done(Result.failure(it)) },
                    )
                }
            }
            "plugins.list" -> {
                val items = NekoSharedPlugins.list(context)
                val summary = JSONArray()
                for (i in 0 until items.length()) {
                    val plugin = items.getJSONObject(i)
                    summary.put(JSONObject().put("id", plugin.optString("id")).put("name", plugin.optString("name"))
                        .put("version", plugin.optString("version")).put("tools", plugin.optJSONArray("tools") ?: JSONArray())
                        .put("webSearch", plugin.optBoolean("webSearch")))
                }
                done(Result.success(summary))
            }
            "plugins.open" -> {
                val plugin = enabledPlugin(params.optString("id")) ?: return fail("插件未启用或已移除")
                done(Result.success(plugin))
            }
            "plugins.manage" -> onManagePlugins().fold(
                onSuccess = { done(Result.success(JSONObject())) }, onFailure = { done(Result.failure(it)) },
            )
            "plugins.search" -> {
                val id = params.optString("id")
                val query = params.optString("query").trim()
                if (params.optString("callId").isBlank() || query.isBlank() || enabledPlugin(id)?.optBoolean("webSearch") != true)
                    return fail("搜索请求无效或插件未获网页搜索权限")
                val current = instanceId
                onPluginSearch(query) { result ->
                    if (disposed || instanceId != current || enabledPlugin(id)?.optBoolean("webSearch") != true)
                        done(Result.failure(IllegalStateException("插件或 Web 窗口已失效")))
                    else result.fold(onSuccess = { done(Result.success(it)) }, onFailure = { done(Result.failure(it)) })
                }
            }
            else -> fail("不支持的操作：$method")
        }
    }

    private fun enabledPlugin(id: String): JSONObject? {
        if (id.isBlank()) return null
        val plugins = NekoSharedPlugins.list(context)
        for (i in 0 until plugins.length()) plugins.optJSONObject(i)?.let { if (it.optString("id") == id) return it }
        return null
    }

    fun agentAction(expectedInstance: String, action: String, args: JSONObject, done: (JSONObject) -> Unit) {
        automation.execute(expectedInstance, action, args) { result ->
            if (!disposed && expectedInstance == instanceId) {
                shell.sendEvent("web.agentResult", JSONObject().put("title", "hegimi · $action")
                    .put("text", result.toString()).put("ok", result.optBoolean("ok")))
            }
            done(result)
        }
    }

    fun agentResult(expectedInstance: String, result: JSONObject) {
        if (!disposed && expectedInstance == instanceId) shell.sendEvent("web.agentResult", result)
    }

    private fun switchSource(next: String) {
        if (sourceKey != null && sourceKey != next) {
            invalidateSource()
            contentOrigin = null
        }
        sourceKey = next
    }

    private fun invalidateSource() {
        val previous = instanceId
        instanceId = UUID.randomUUID().toString()
        onSourceInvalidated(windowId, previous)
    }

    private fun originOf(url: String?): String {
        val uri = Uri.parse(url.orEmpty())
        val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT).orEmpty()
        val host = uri.host?.lowercase(java.util.Locale.ROOT)
        if (host == null) return "$scheme:"
        val port = if (uri.port == -1) (if (scheme == "https") 443 else if (scheme == "http") 80 else -1) else uri.port
        return "$scheme://$host:$port"
    }

    private fun resizeShell(heightCss: Int) {
        if (!drawerOpen) {
            requestedShellHeight = heightCss.coerceAtLeast(48)
        }
        val requestedPx = GlobalUiScale.physicalPixelsForCss(displayProfile, requestedShellHeight.toDouble())
        val surfaceHeight = webSurface.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        // A very short window leaves the shell scrollable and retains space for the app below it.
        val contentMinimum = minOf(GlobalUiScale.physicalPixelsForCss(displayProfile, 64.0), (surfaceHeight / 3).coerceAtLeast(1))
        val available = (surfaceHeight - contentMinimum).coerceAtLeast(0)
        val next = requestedPx.coerceIn(0, available)
        val contentLayout = webView.layoutParams as? FrameLayout.LayoutParams ?: return
        if (contentLayout.topMargin != next) { contentLayout.topMargin = next; webView.layoutParams = contentLayout }
        val shellLayout = shell.view.layoutParams as? FrameLayout.LayoutParams ?: return
        val shellHeight = if (drawerOpen) LayoutParams.MATCH_PARENT else next
        if (shellLayout.height != shellHeight) { shellLayout.height = shellHeight; shell.view.layoutParams = shellLayout }
    }

    fun updateDisplayProfile(profile: GlobalUiScale.Profile) {
        if (disposed) return
        val changed = displayProfile != profile
        displayProfile = profile
        dispatchDisplayProfile(force = changed)
        resizeShell(requestedShellHeight)
        publishState()
    }

    private fun dispatchDisplayProfile(force: Boolean = false) {
        if (disposed) return
        val viewportWidthCss = GlobalUiScale.viewportWidthCss(displayProfile, webView.width)
        if (!force && displayProfile == appliedDisplayProfile &&
            kotlin.math.abs(viewportWidthCss - appliedViewportWidthCss) < 0.5) return
        appliedDisplayProfile = displayProfile
        appliedViewportWidthCss = viewportWidthCss
        GlobalUiScale.applyDisplayProfileToWebView(webView, displayProfile, viewportWidthCss)
        shell.applyDisplayProfile(displayProfile, viewportWidthCss, force)
    }

    fun handleBack(): Boolean {
        if (!drawerOpen) return false
        shell.sendEvent("shell.back", JSONObject())
        return true
    }

    fun refreshHostState() {
        dispatchDisplayProfile()
        publishState()
    }

    fun onHostPause() {
        if (!disposed) { webView.onPause(); shell.view.onPause() }
    }

    fun onHostResume() {
        if (!disposed) {
            canRegisterDesktopApp = localEntryPath?.let { WebAppShortcutResolver.resolve(context, it)?.isSuccess } == true
            shell.view.onResume(); webView.onResume(); dispatchDisplayProfile(); publishState()
            shell.sendEvent("plugins.changed", JSONObject())
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nextProfile = GlobalUiScale.profile(context.applicationContext)
        val changed = nextProfile != displayProfile
        displayProfile = nextProfile
        dispatchDisplayProfile(force = changed)
        resizeShell(requestedShellHeight)
        publishState()
    }

    private fun publishState() {
        if (disposed) return
        fun color(value: Int) = "#%06X".format(java.util.Locale.ROOT, value and 0xFFFFFF)
        val theme = JSONObject()
            .put("dark", androidx.core.graphics.ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5)
            .put("surface", color(Material3Tokens.Surface)).put("surfaceContainer", color(Material3Tokens.SurfaceContainer))
            .put("surfaceContainerHigh", color(Material3Tokens.SurfaceContainerHigh))
            .put("onSurface", color(Material3Tokens.OnSurface)).put("onSurfaceVariant", color(Material3Tokens.OnSurfaceVariant))
            .put("primary", color(Material3Tokens.Primary)).put("onPrimary", color(Material3Tokens.OnPrimary))
            .put("primaryContainer", color(Material3Tokens.PrimaryContainer)).put("onPrimaryContainer", color(Material3Tokens.OnPrimaryContainer))
            .put("outline", color(Material3Tokens.Outline)).put("error", color(Material3Tokens.Error))
        shell.updateState(JSONObject().put("instanceId", instanceId).put("title", webView.title.orEmpty().ifBlank { displayName }).put("url", webView.url.orEmpty())
            .put("status", statusText).put("progress", loadProgress).put("canGoBack", webView.canGoBack())
            .put("canRegister", canRegisterDesktopApp && onRequestRegisterDesktopApp != null)
            .put("canInstallContainer", canInstallContainer).put("showDesktop", isMobile()).put("permissionHint", "")
            .put("reducedMotion", AppMotion.reducedMotion(context)).put("theme", theme))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/**
 * linux-script 后端运行状态（需求 16）。
 *
 * 面板只展示真实状态：容器没装、进程已退出、健康检查没通过都会显式报出来，
 * 不再出现“静态兜底却显示启动成功”的情况。
 */
internal data class LinuxBackendStatus(
    val phase: Phase,
    val port: Int = 0,
    val detail: String = "",
    val healthNote: String = "",
) {
    enum class Phase { IDLE, PREPARING, INSTALLING, STARTING, RUNNING, FAILED, NEEDS_CONTAINER }

    fun label(): String = when (phase) {
        Phase.RUNNING -> "linux-script 运行中 · 端口 $port"
        Phase.INSTALLING -> "正在展开随包 Alpine 容器…"
        Phase.PREPARING -> "检查容器环境…"
        Phase.STARTING -> "linux-script 启动中（端口 $port）"
        Phase.NEEDS_CONTAINER -> "容器未就绪" + detail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
        Phase.FAILED -> "linux-script 启动失败" + detail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
        Phase.IDLE -> "未启动"
    }
}

/**
 * linux-script 后端进程管理（需求 16 的核心链路）。
 *
 *  - 容器：缺失时按需展开随包 proot + Alpine rootfs，失败只报告不伪造；
 *  - 端口：从应用声明的起始端口（默认 8080）向上探测空闲端口，写入 backend/port.txt，
 *    同一进程内按应用登记占用，两个 linux-script 应用可同时监听不同端口；
 *  - 启动：proot 进 Alpine，bind 应用目录到 /app、注入 PORT/PATH，进程输出落到 backend/backend.log；
 *  - 健康检查：轮询 http://127.0.0.1:<port>/ 直到拿到 2xx/3xx/4xx 响应才算“运行中”。
 */
internal object LinuxBackendRuntime {
    private const val HEALTH_TIMEOUT_MS = 20_000L
    private val lock = Any()
    private val installLock = Any()
    private val running = HashMap<String, Running>()
    private val portOwner = HashMap<Int, String>()
    private val io = java.util.concurrent.Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "neko-linux-backend").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private class Running(val port: Int, val process: Process)

    fun baseUrlFor(root: File): String? = synchronized(lock) {
        val entry = running[keyOf(root)] ?: return null
        if (!CoreProcessLifecycle.isRunning(entry.process)) return null
        "http://127.0.0.1:${entry.port}"
    }

    fun stop(root: File) {
        synchronized(lock) {
            val entry = running.remove(keyOf(root)) ?: return
            portOwner.remove(entry.port)
            runCatching { entry.process.destroy() }
        }
    }

    fun launch(context: Context, root: File, spec: AppBackendSpec, notify: (LinuxBackendStatus) -> Unit) {
        val ctx = context.applicationContext
        io.execute {
            runCatching { runLaunch(ctx, root, spec, notify) }.onFailure { error ->
                notify(
                    LinuxBackendStatus(
                        LinuxBackendStatus.Phase.FAILED,
                        detail = error.message ?: error.javaClass.simpleName,
                    ),
                )
            }
        }
    }

    /** 后端日志尾部（安装输出 + 进程输出），过滤控制字符避免日志里出现 NUL 填空。 */
    fun tailLog(root: File, maxChars: Int = 3_000): String {
        val file = File(root, "backend/backend.log")
        if (!file.isFile) return ""
        val text = runCatching { file.readText() }.getOrDefault("")
        val printable = buildString(text.length) {
            text.forEach { ch -> if (ch == '\n' || ch == '\t' || ch >= ' ') append(ch) }
        }
        return printable.takeLast(maxChars)
    }

    private fun runLaunch(ctx: Context, root: File, spec: AppBackendSpec, notify: (LinuxBackendStatus) -> Unit) {
        stop(root)
        val rel = spec.entry.ifBlank { AppBackendSpec.DEFAULT_LINUX_ENTRY }.trimStart('/')
        val script = File(root, rel)
        val logFile = File(root, "backend/backend.log").apply { parentFile?.mkdirs() }
        if (!script.isFile) {
            appendLog(logFile, "[neko] 缺少后端脚本：$rel")
            notify(LinuxBackendStatus(LinuxBackendStatus.Phase.FAILED, detail = "应用包缺少后端脚本 $rel"))
            return
        }

        notify(LinuxBackendStatus(LinuxBackendStatus.Phase.PREPARING))
        val linux = LinuxEnvironment(ctx)
        if (!linux.isInstalled() || linux.prootPath() == null) {
            notify(LinuxBackendStatus(LinuxBackendStatus.Phase.INSTALLING, detail = "随包 Alpine rootfs"))
            appendLog(logFile, "[neko] 容器未就绪，展开随包 proot + Alpine rootfs…")
            synchronized(installLock) {
                if (!linux.isInstalled() || linux.prootPath() == null) {
                    runCatching { linux.installBundled() }.onFailure { error ->
                        appendLog(logFile, "[neko] 展开失败：${error.message}")
                    }
                }
            }
            if (!linux.isInstalled()) {
                appendLog(logFile, timeoutHint(linux))
                notify(
                    LinuxBackendStatus(
                        LinuxBackendStatus.Phase.NEEDS_CONTAINER,
                        detail = "随包 rootfs 展开失败",
                    ),
                )
                return
            }
        }
        val proot = linux.prootPath()
        if (proot == null) {
            appendLog(logFile, timeoutHint(linux))
            notify(LinuxBackendStatus(LinuxBackendStatus.Phase.NEEDS_CONTAINER, detail = "未找到 proot 二进制"))
            return
        }

        runCatching { if (!script.canExecute()) script.setExecutable(true) }
        val port = allocatePort(root, spec.effectivePort)
        File(root, "backend/port.txt").writeText(port.toString())
        notify(LinuxBackendStatus(LinuxBackendStatus.Phase.STARTING, port = port))

        val command = buildList {
            add(proot)
            add("-0")
            add("-r")
            add(linux.rootfsDir().absolutePath)
            add("-b")
            add("/dev")
            add("-b")
            add("/proc")
            add("-b")
            add("/sys")
            add("-b")
            add("${ctx.cacheDir.absolutePath}:/tmp")
            add("-b")
            add("${linux.homeDir().absolutePath}:/root")
            add("-b")
            add("${root.absolutePath}:/app")
            add("-w")
            add("/app")
            add("/bin/sh")
            add("/app/$rel")
        }
        val builder = ProcessBuilder(command).directory(root)
        builder.redirectErrorStream(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        }
        builder.environment().apply {
            put("PORT", port.toString())
            put("HOME", "/root")
            put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            put("TMPDIR", "/tmp")
            put("PROOT_TMP_DIR", ctx.cacheDir.absolutePath)
            put("LD_LIBRARY_PATH", File(linux.rootDir(), "lib").absolutePath)
            linux.loaderPath()?.let { put("PROOT_LOADER", it.absolutePath) }
        }
        appendLog(logFile, "[neko] 应用目录 ${root.absolutePath}（容器内 /app）")
        appendLog(logFile, "[neko] 端口已写入 backend/port.txt = $port")
        appendLog(logFile, "[neko] 启动 /app/$rel · port=$port · proot=${File(proot).name}")
        val legacyOutput = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            try {
                FileOutputStream(logFile, true)
            } catch (error: Exception) {
                releasePort(port)
                Log.e("LinuxBackendRuntime", "无法打开后端日志", error)
                notify(LinuxBackendStatus(LinuxBackendStatus.Phase.FAILED, port = port, detail = "无法打开后端日志：${error.message}"))
                return
            }
        } else null
        val process = runCatching { builder.start() }.getOrElse { error ->
            try { legacyOutput?.close() } catch (closeError: IOException) { Log.w("LinuxBackendRuntime", "关闭后端日志失败", closeError) }
            releasePort(port)
            appendLog(logFile, "[neko] 启动失败：${error.message}")
            notify(LinuxBackendStatus(LinuxBackendStatus.Phase.FAILED, port = port, detail = error.message ?: "进程启动失败"))
            return
        }
        synchronized(lock) { running[keyOf(root)] = Running(port, process) }
        if (legacyOutput != null) {
            Thread({
                try {
                    legacyOutput.use { output -> process.inputStream.use { input -> input.copyTo(output) } }
                } catch (error: IOException) {
                    synchronized(lock) {
                        if (running[keyOf(root)]?.process === process) {
                            running.remove(keyOf(root))
                            portOwner.remove(port)
                            process.destroy()
                            Log.e("LinuxBackendRuntime", "后端日志流中断", error)
                            notify(LinuxBackendStatus(LinuxBackendStatus.Phase.FAILED, port = port, detail = "后端日志流中断：${error.message}"))
                        } else {
                            Log.i("LinuxBackendRuntime", "后端日志流随进程关闭结束")
                        }
                    }
                }
            }, "neko-linux-backend-log").apply { isDaemon = true; start() }
        }

        val deadline = System.currentTimeMillis() + HEALTH_TIMEOUT_MS
        var code = -1
        while (System.currentTimeMillis() < deadline) {
            if (!CoreProcessLifecycle.isRunning(process)) {
                synchronized(lock) {
                    if (running[keyOf(root)]?.process !== process) return
                    appendLog(logFile, "[neko] 后端进程提前退出（exit=${runCatching { process.exitValue() }.getOrDefault(-1)}）")
                    stop(root)
                    notify(LinuxBackendStatus(LinuxBackendStatus.Phase.FAILED, port = port, detail = "后端进程已退出"))
                }
                return
            }
            code = httpCode(port)
            if (code in 200..499) break
            Thread.sleep(200)
        }
        if (code in 200..499) {
            synchronized(lock) {
                if (running[keyOf(root)]?.process === process) {
                    appendLog(logFile, "[neko] 健康检查通过：HTTP $code · http://127.0.0.1:$port/")
                    notify(LinuxBackendStatus(LinuxBackendStatus.Phase.RUNNING, port = port, healthNote = "HTTP $code"))
                }
            }
        } else {
            synchronized(lock) {
                if (running[keyOf(root)]?.process !== process) return
                appendLog(logFile, "[neko] 健康检查超时（最后响应码 $code）")
                stop(root)
                notify(
                    LinuxBackendStatus(
                        LinuxBackendStatus.Phase.FAILED,
                        port = port,
                        detail = "健康检查 ${HEALTH_TIMEOUT_MS / 1000}s 超时",
                    ),
                )
            }
        }
    }

    /** 端口分配：优先复用应用目录里记录且仍空闲的端口，否则从偏好端口向上探测。 */
    private fun allocatePort(root: File, preferred: Int): Int {
        val key = keyOf(root)
        val portFile = File(root, "backend/port.txt")
        val saved = runCatching { portFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() }.getOrNull()
        synchronized(lock) {
            if (saved != null && saved in 1..65_535 && portOwner[saved] in setOf(null, key) && canBind(saved)) {
                portOwner[saved] = key
                return saved
            }
            var candidate = preferred.coerceIn(1, 65_000)
            while (candidate < 65_535) {
                if (portOwner[candidate] == null && canBind(candidate)) {
                    portOwner[candidate] = key
                    return candidate
                }
                candidate += 1
            }
            error("没有可用端口（从 $preferred 起探测失败）")
        }
    }

    private fun releasePort(port: Int) {
        synchronized(lock) { portOwner.remove(port) }
    }

    private fun canBind(port: Int): Boolean = runCatching {
        ServerSocket().use { socket ->
            socket.bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
        true
    }.getOrDefault(false)

    private fun httpCode(port: Int): Int = runCatching {
        val connection = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
        connection.connectTimeout = 1_500
        connection.readTimeout = 1_500
        connection.requestMethod = "GET"
        connection.useCaches = false
        try {
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(-1)

    private fun keyOf(root: File): String = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)

    private fun appendLog(file: File, line: String) {
        runCatching {
            file.parentFile?.mkdirs()
            if (file.length() > 64L * 1024) file.writeText("")
            file.appendText(line.trimEnd() + "\n")
        }
    }

    private fun timeoutHint(linux: LinuxEnvironment): String = buildString {
        appendLine("[neko] 容器不可用：")
        appendLine(linux.statusText())
        appendLine("可在终端执行 neko linux install / neko linux status 排查。")
    }
}

/** 需求 16：routes.json 里的一条后端规则。 */
data class LoopbackRoute(
    val path: String,
    val method: String,
    val status: Int = 200,
    val contentType: String = "application/json; charset=utf-8",
    val body: String = "{}",
) {
    fun matches(requestPath: String, requestMethod: String): Boolean =
        path == requestPath && method.equals(requestMethod, ignoreCase = true)

    /** 支持 ${query.x} 与 ${body.x} 两种占位替换，够覆盖常见轻量接口。 */
    fun render(query: Map<String, String>, bodyJson: String): String {
        var text = body
        query.forEach { (key, value) -> text = text.replace("\${query.$key}", value) }
        if (bodyJson.isNotBlank()) {
            val obj = runCatching { org.json.JSONObject(bodyJson) }.getOrNull()
            if (obj != null) {
                obj.keys().forEach { key ->
                    text = text.replace("\${body.$key}", obj.optString(key))
                }
            }
        }
        return text
    }

    companion object {
        /** 兼容 {"routes":[...]} 与纯数组两种写法；非法条目跳过。 */
        fun parseAll(text: String): List<LoopbackRoute> {
            val trimmed = text.trim()
            val array = when {
                trimmed.startsWith("[") -> org.json.JSONArray(trimmed)
                else -> org.json.JSONObject(trimmed).optJSONArray("routes") ?: org.json.JSONArray()
            }
            val result = ArrayList<LoopbackRoute>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val path = item.optString("path").trim()
                if (path.isEmpty()) continue
                if (path.contains("..")) continue
                result.add(
                    LoopbackRoute(
                        path = if (path.startsWith("/")) path else "/$path",
                        method = item.optString("method", "GET").uppercase(),
                        status = item.optInt("status", 200).takeIf { it in 100..599 } ?: 200,
                        contentType = item.optString("contentType", "application/json; charset=utf-8"),
                        body = item.optString("body", "{}"),
                    ),
                )
            }
            return result
        }
    }
}

/**
 * 最小 loopback 服务：只监听 127.0.0.1 的随机端口，只服务 root 目录内的文件。
 * 除静态文件外，还支持 routes.json 规则应答（GET/POST）与把 /api/ 反代到本机后端端口，
 * 用于让本地 web 应用以 http:// 形式运行（相对路径、fetch、ES module 都能正常工作）。
 */
private class LoopbackServer(
    private val root: File,
    private val entry: String,
    private val routes: List<LoopbackRoute> = emptyList(),
    // 每次请求时解析后端地址：容器后端是异步启动的，页面可以先加载再重试 /api/*。
    private val backendUrlProvider: () -> String? = { null },
) {
    private val rootCanonical: File = root.canonicalFile
    private var socket: ServerSocket? = null

    val port: Int get() = socket?.localPort ?: -1
    val entryUrl: String get() = "http://127.0.0.1:$port/" + encodePath(entry.trimStart('/'))

    fun start() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        socket = server
        Thread({
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { serve(client) }
                runCatching { client.close() }
            }
        }, "Androiddesktop-webapp-loopback").apply { isDaemon = true; start() }
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun serve(client: Socket) {
        client.soTimeout = 8_000
        val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = reader.readLine().orEmpty()
        var contentLength = 0
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        val method = requestLine.split(' ').getOrNull(0).orEmpty().uppercase()
        val rawWithQuery = requestLine.split(' ').getOrNull(1).orEmpty()
        val rawPath = rawWithQuery.substringBefore('?')
        val decoded = runCatching {
            java.net.URLDecoder.decode(rawPath, "UTF-8")
        }.getOrElse { "/" }
        val query = parseQuery(rawWithQuery.substringAfter('?', ""))
        val bodyText = if (contentLength in 1..(1 shl 20)) {
            val chars = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val count = reader.read(chars, read, contentLength - read)
                if (count <= 0) break
                read += count
            }
            // reader 用 ISO-8859-1 读取请求头，这里按字节还原后再用 UTF-8 解码，
            // 否则含中文的 POST body 会变成乱码（routes.json 的 ${body.x} 替换也跟着错）。
            String(chars, 0, read).toByteArray(Charsets.ISO_8859_1).toString(Charsets.UTF_8)
        } else {
            ""
        }

        val output = BufferedOutputStream(client.getOutputStream())

        // 1) routes.json 规则优先应答（真正的 GET/POST 动态接口）。
        val route = routes.firstOrNull { it.matches(decoded, method) }
        if (route != null) {
            writeResponse(
                output,
                "${route.status} ${if (route.status in 200..299) "OK" else "Error"}",
                route.contentType,
                route.render(query, bodyText).toByteArray(Charsets.UTF_8),
            )
            return
        }

        // 2) /api/ 反代到本机后端进程（linux-script 模式）。
        val backendBase = runCatching { backendUrlProvider() }.getOrNull()
        if (backendBase != null && decoded.startsWith("/api/")) {
            val proxied = runCatching { proxyTo(backendBase, rawWithQuery, method, bodyText) }.getOrNull()
            if (proxied != null) {
                writeResponse(output, "200 OK", proxied.first, proxied.second)
                return
            }
        }

        // 3) 静态文件。
        val target = resolveTarget(decoded)
        if (target == null || !target.isFile) {
            writeResponse(output, "404 Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray())
            return
        }
        writeResponse(output, "200 OK", mimeOf(target.name), target.readBytes())
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=').takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val value = runCatching {
                java.net.URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            }.getOrDefault("")
            key to value
        }.toMap()
    }

    /** 把请求转发到本机后端端口，返回 (contentType, body)。 */
    private fun proxyTo(base: String, pathWithQuery: String, method: String, body: String): Pair<String, ByteArray>? {
        val url = URL(base.trimEnd('/') + pathWithQuery)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3_000
            readTimeout = 8_000
            doInput = true
        }
        if (body.isNotEmpty() && method != "GET" && method != "HEAD") {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        connection.disconnect()
        if (code !in 200..299) return null
        return (connection.contentType ?: "application/json; charset=utf-8") to bytes
    }

    /** 解析请求路径；拒绝 .. 与逃出 root 的路径，目录请求回退 index.html。 */
    private fun resolveTarget(decodedPath: String): File? {
        val rel = decodedPath.trimStart('/').ifEmpty { "index.html" }
        if (rel.contains("..")) return null
        val candidate = File(rootCanonical, rel)
        val resolved = runCatching {
            val canonical = candidate.canonicalFile
            if (canonical.isDirectory) File(canonical, "index.html").canonicalFile else canonical
        }.getOrNull() ?: return null
        val rootPath = rootCanonical.path + File.separator
        if (resolved.path != rootCanonical.path && !resolved.path.startsWith(rootPath)) return null
        return resolved
    }

    private fun writeResponse(output: BufferedOutputStream, status: String, mime: String, body: ByteArray) {
        val header = "HTTP/1.1 $status\r\n" +
            "Content-Type: $mime\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "js", "mjs" -> "text/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "wasm" -> "application/wasm"
        else -> "application/octet-stream"
    }

    /** 逐段 URL 编码，保证含空格/中文的入口文件名也能被 WebView 请求。 */
    private fun encodePath(path: String): String = path.split('/').joinToString("/") { segment ->
        java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }
}
