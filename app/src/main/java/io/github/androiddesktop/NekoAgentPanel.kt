package io.github.androiddesktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import io.github.androiddesktop.media.BuiltinMediaKind
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** Identity of a Web application explicitly shared with an Agent conversation. */
data class NekoWebAppSource(
    val windowId: Int,
    val instanceId: String,
    val title: String,
    val url: String,
    val selection: String,
)

/**
 * 独立应用：NEKO AGENT（需求 19）。
 *
 * 界面完全由内置 HTML（assets/neko-agent）承载，Kotlin 侧只做三件事：
 * 1. 以 `https://appassets.androidplatform.net/agent/` 为唯一来源提供白名单静态资源；
 * 2. 通过 WebMessageChannel 与页面交换 JSON 消息（不向页面暴露任何 JavascriptInterface）；
 * 3. 持有会话、技能、模型配置、Linux 环境与插件，并把 AgentEngine 的工具循环接到页面上。
 *
 * 页面契约：
 * - JS → native：`{"action":"ready"}` 以及会话 / 配置 / 技能 / 插件等动作；
 * - native → JS：`{"event":"state"}`、`{"event":"notice"}`、`{"event":"plugin-call"}`。
 */
class NekoAgentPanel(
    context: Context,
    private val bus: ShellCommandBus,
    private val workspace: NekoAgentWorkspace,
    private val configStore: NekoAgentConfigStore? = null,
    private val onStatus: (String) -> Unit = {},
    private val onPickImage: ((Uri?, String?) -> Unit) -> Unit = { done -> done(null, null) },
    private val onPickPlugin: ((Uri) -> Unit) -> Unit = {},
    private val onPickChatgptAuth: ((Uri) -> Unit) -> Unit = {},
    private val onWebAppAction: (Int, String, String, JSONObject, (JSONObject) -> Unit) -> Unit =
        { _, _, _, _, done -> done(JSONObject().put("ok", false).put("error", "Web 应用操作不可用")) },
    private val onWebAppAgentResult: (Int, String, JSONObject) -> Unit = { _, _, _ -> },
) : FrameLayout(context) {

    private val engine = AgentEngine(bus, context)
    private val imageViews = NekoAgentImageViews(context)
    private val userImages = NekoAgentUserImages(engine, imageViews)
    private val skillLibrary = NekoAgentSkillLibrary(context)
    private val profiles = NekoAgentProfiles(context)
    private val pluginStore = NekoAgentPluginStore(context)
    private val mcp = NekoAgentMcp(context)
    private val marketRepository = AppMarketRepository(context)
    private var marketPlugins = JSONArray()
    private var marketStatus = "尚未加载"
    private val officialPluginPrefs = context.applicationContext.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
    private val officialPanelManifests by lazy {
        mapOf(
            OFFICIAL_LINUX_PANEL_ID to context.assets.open("neko-agent/official-linux-panel.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() },
            OFFICIAL_ACTIVITY_PANEL_ID to context.assets.open("neko-agent/official-activity-panel.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() },
            OFFICIAL_CHATGPT_PANEL_ID to context.assets.open("neko-agent/official-chatgpt-account.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() },
            OFFICIAL_EXTENSIONS_PANEL_ID to context.assets.open("neko-agent/official-extensions.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() },
        )
    }
    private val officialPlugins = listOf(
        Triple("official-commands", "自定义命令", "在快捷操作中编辑模板，用斜杠命令和参数生成提示词"),
        Triple("official-session-tools", "会话分支与摘录", "从指定消息创建独立会话，或按范围复制 Markdown 记录"),
        Triple(OFFICIAL_LINUX_PANEL_ID, "ASL Linux 面板", "显示 Linux 环境状态与安装入口"),
        Triple(OFFICIAL_ACTIVITY_PANEL_ID, "工具活动面板", "显示当前会话的工具活动并打开工具列表"),
        Triple(OFFICIAL_CHATGPT_PANEL_ID, "ChatGPT 账号", "登录账号、选择模型、发起对话并查看计划用量"),
        Triple(HegimiModelProviders.id(false), "兼容 API 模型", "配置服务地址与密钥、选择模型并发起对话"),
        Triple(OFFICIAL_EXTENSIONS_PANEL_ID, "hegimi 扩展", "模型上下文、OpenCode、开发者列表与电脑操作速度"),
        Triple("official-desktop", "桌面与浏览器", "应用、窗口、浏览器及电脑操作工具"),
        Triple("official-terminal", "终端与运行环境", "终端、Linux 和运行环境安装工具"),
        Triple("official-system", "系统工具", "系统控制及其余内置工具")
    )
    private fun nativePlugin(name: String): String = when {
        name.startsWith("app_") || name.startsWith("window_") || name.startsWith("browser_") || name.startsWith("computer_") -> "official-desktop"
        name.startsWith("asl_") || name.startsWith("linux_") || name.startsWith("agent_") || name.startsWith("opencode_") || name.startsWith("asw_") || name.startsWith("adb_") || name == "terminal_run" || name == "shell" || name == "android_shell" || name == "ide" || name == "open_pcl2" -> "official-terminal"
        else -> "official-system"
    }
    private fun nativeEnabled(name: String) = officialPluginPrefs.getBoolean(nativePlugin(name), true)
    private val linuxEnvironment = bus.linuxEnvironment()
    private val chatgptAccount = HegimiSiwcAccount.get(context)
    private data class AccountConnection(val id: String, val connected: Boolean)
    private var accountConnection = AccountConnection(
        chatgptAccount.activeAccountId().orEmpty(),
        chatgptAccount.isConnected(),
    )
    private val chatgptListener: () -> Unit = {
        runOnUi {
            val next = AccountConnection(
                chatgptAccount.activeAccountId().orEmpty(),
                chatgptAccount.isConnected(),
            )
            if (next != accountConnection) {
                accountConnection = next
                clearModels()
                if (config.chatgpt) {
                    val nextConfig = config.copy(model = chatgptAccount.selectedModel().orEmpty())
                    config = configStore?.withOptions(nextConfig) ?: nextConfig.copy(contextTokens = 0, imageInput = true)
                }
                // Refresh the ChatGPT catalog on login/reconnect without changing the API source.
                if (next.connected) refreshModels(config.copy(chatgpt = true))
            }
            sendState()
        }
    }
    private val sessionPrefs = context.applicationContext
        .getSharedPreferences("neko_agent_sessions", Context.MODE_PRIVATE)

    private var config: AgentEngine.Config = configStore?.load() ?: AgentEngine.Config()
    private var models = emptyList<HegimiModels.Item>()
    private var modelsLoading = false
    private var modelsError = ""
    private var modelsSource = ""
    private var modelsPendingSource = ""
    private var modelsRequest = 0
    @Volatile private var lastOpenCodeStatus = ""
    private val sessions = ArrayList<Session>()
    private var activeId: String = ""

    private val webView = WebView(context)
    private val portLock = Any()
    @Volatile private var messagePort: WebMessagePort? = null
    @Volatile private var portReady = false
    @Volatile private var pageReady = false
    private val pendingDrafts = java.util.ArrayDeque<Pair<String, String>>()
    private var pendingPluginManager = false
    private var channelBound = false
    @Volatile private var disposed = false

    /** 等待页面回传 plugin-result 的调用。key 为 callId。 */
    private data class PendingPluginCall(val pluginId: String, val future: CompletableFuture<String>)
    private val pendingPluginCalls = ConcurrentHashMap<String, PendingPluginCall>()
    private data class PendingPluginStage(val tested: CompletableFuture<JSONObject>, val activated: CompletableFuture<JSONObject>)
    private data class PendingPluginSync(val requestId: String, val done: CompletableFuture<Unit>)
    private val pendingPluginStages = ConcurrentHashMap<String, PendingPluginStage>()
    private val pendingPluginSyncs = ConcurrentHashMap<String, PendingPluginSync>()
    private val runtimePlugins = ConcurrentHashMap<String, NekoAgentPlugin>()
    /** 稳定工具名 → (pluginId, 插件内本地工具名)。 */
    private val pluginToolRegistry = LinkedHashMap<String, Pair<String, String>>()
    private val extensionTools = NekoExtensionTools()

    private val linuxStateListener: () -> Unit = {
        if (isAttachedToWindow) sendState()
    }

    init {
        synchronized(pluginHosts) { pluginHosts.add(this) }
        setBackgroundColor(Material3Tokens.Surface)
        webView.setBackgroundColor(Material3Tokens.Surface)
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        webView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) refreshDisplayProfile()
        }
        loadSessions()
        configureWebView()
        refreshDisplayProfile()
        webView.loadUrl(MAIN_PAGE)
        chatgptAccount.addListener(chatgptListener)
        chatgptAccount.refresh()
        if (config.chatgpt && chatgptAccount.isConnected()) refreshModels(config)
        val servers = mcp.servers()
        for (i in 0 until servers.length()) checkMcp(servers.getJSONObject(i).getString("id"))
    }

    // ---------------------------------------------------------------------
    // WebView 安全边界
    // ---------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = false
            setSupportZoom(false)
            builtInZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        // 不设置 WebChromeClient：页面不触发文件选择回调，本地插件由 SAF 在 MainActivity 打开。
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (url == MAIN_PAGE) {
                    closePort()
                    channelBound = false
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url == MAIN_PAGE && !channelBound) bindMessageChannel()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return true
                if (uri.scheme != SCHEME || uri.host != HOST || !isDefaultHttpsPort(uri)) return true
                // 主 frame 只允许主页面；子 frame 只允许插件宿主页，其余导航一律拦截。
                val path = uri.path.orEmpty()
                return if (request.isForMainFrame) path != MAIN_PATH else path != PLUGIN_FRAME_PATH
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val uri = request?.url ?: return denied("text/plain", 403, "Forbidden")
                return serveAsset(uri)
            }
        }
    }

    private fun serveAsset(uri: Uri): WebResourceResponse {
        if (uri.scheme != SCHEME || uri.host != HOST || !isDefaultHttpsPort(uri)) {
            return denied("text/plain", 403, "Forbidden")
        }
        val path = uri.path.orEmpty()
        val asset = ASSET_WHITELIST[path] ?: return denied("text/plain", 404, "Not Found")
        val stream = runCatching { context.assets.open(asset) }.getOrNull()
            ?: return denied("text/plain", 404, "Not Found")
        return WebResourceResponse(
            MIME_TYPES[path] ?: "application/octet-stream",
            ENCODINGS[path],
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            stream,
        )
    }

    private fun denied(mime: String, status: Int, reason: String): WebResourceResponse =
        WebResourceResponse(mime, "utf-8", status, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** appassets 的 https 地址不带显式端口；显式写 443 也视为同一来源。 */
    private fun isDefaultHttpsPort(uri: Uri): Boolean = uri.port == -1 || uri.port == 443

    // ---------------------------------------------------------------------
    // 消息通道
    // ---------------------------------------------------------------------

    private fun bindMessageChannel() {
        if (disposed) return
        val ports = webView.createWebMessageChannel()
        val local = ports[0]
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (messagePort !== port || !portReady) return
                handlePageMessage(message.data ?: return)
            }
        })
        messagePort = local
        portReady = true
        channelBound = true
        // 主页面 load 完成后只传一个端口；后续所有事件都走这个端口。
        webView.postWebMessage(WebMessage("neko-agent", arrayOf(ports[1])), Uri.parse(ORIGIN))
    }

    private fun closePort() {
        val port = synchronized(portLock) {
            pageReady = false
            portReady = false
            val previous = messagePort
            messagePort = null
            runtimePlugins.clear()
            previous
        }
        pendingPluginCalls.values.forEach { it.future.cancel(true) }
        pendingPluginCalls.clear()
        pendingPluginStages.values.forEach { it.tested.cancel(true); it.activated.cancel(true) }
        pendingPluginSyncs.values.forEach { it.done.cancel(true) }
        pendingPluginSyncs.clear()
        runCatching { port?.close() }
    }

    private fun postEvent(json: JSONObject) {
        if (disposed || !portReady) return
        val port = messagePort ?: return
        val text = json.toString()
        runOnUi {
            if (!disposed && portReady && messagePort === port) port.postMessage(WebMessage(text))
        }
    }

    private fun runOnUi(block: () -> Unit) {
        if (disposed) return
        if (Looper.myLooper() == Looper.getMainLooper()) block() else post { block() }
    }

    private fun handlePageMessage(text: String) {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (val action = message.optString("action")) {
            "ready" -> {
                pageReady = true
                sendState()
                refreshDisplayProfile()
                deliverDraft()
                deliverPluginManager()
            }
            "new-session" -> newSession()
            "plugin-session-copy" -> copySessionPrefix(message)
            "save-profile" -> saveProfile(message)
            "delete-profile" -> deleteProfile(message.optString("id"))
            "select-profile" -> selectProfile(message.optString("id"))
            "create-subagent-session" -> createSubagentSession(message)
            "workspace-refresh" -> previewWorkspace(message.optString("artifactId"))
            "load-image-view" -> loadImageView(message.optString("sessionId"), message.optString("attachmentId"))
            "pick-user-image" -> pickUserImage(message.optString("sessionId"))
            "remove-user-image" -> removeUserImage(message.optString("sessionId"), message.optString("attachmentId"))
            "workspace-open" -> if (!workspace.open(activeId, message.optString("artifactId"))) notice("无法打开工作区项目", error = true)
            "workspace-note-save" -> {
                if (!workspace.saveNote(activeId, message)) notice("无法保存批注，请检查对象和内容", error = true)
                sendState()
            }
            "workspace-note-delete" -> {
                if (!workspace.deleteNote(activeId, message.optString("id"))) notice("批注不存在或已删除", error = true)
                sendState()
            }
            "workspace-note-send" -> workspace.noteText(activeId, message.optString("id"))?.let { handleSend(it) }
            "select-session" -> selectSession(message.optString("id"))
            "rename-session" -> renameSession(message.optString("id"), message.optString("title"))
            "delete-session" -> deleteSession(message.optString("id"))
            "send" -> handleSend(message.optString("text"), message.optString("sessionId", activeId),
                message.optString("requestId"), includePending = true)
            "stop" -> stopTurn()
            "plugin-linux-setup" -> {
                if (officialPluginPrefs.getBoolean(OFFICIAL_LINUX_PANEL_ID, true) && runtimePlugins[OFFICIAL_LINUX_PANEL_ID]?.enabled == true) {
                    startLinuxSetup()
                } else notice("Linux 面板未启用", error = true)
            }
            "save-config" -> saveConfig(message)
            "refresh-models" -> refreshModels()
            "gpt-use" -> {
                if (!chatgptAccount.pluginEnabled()) {
                    notice("请先启用 ChatGPT 账号插件", error = true); return
                }
                val next = config.copy(chatgpt = true,
                    model = chatgptAccount.selectedModel().orEmpty())
                config = if (config.chatgpt) next else configStore?.withOptions(next) ?: next
                clearModels()
                configStore?.save(config)
                notice("已切换到 ChatGPT 对话")
                if (chatgptAccount.isConnected()) refreshModels(config) else sendState()
            }
            "gpt-refresh" -> chatgptAccount.refresh()
            "gpt-login" -> chatgptAccount.login()
            "gpt-cancel" -> chatgptAccount.cancel()
            "gpt-logout" -> chatgptAccount.logout()
            "plugin-chatgpt-action" -> handleChatgptAction(message)
            "plugin-extensions-action" -> handleExtensionsAction(message)
            "save-skill" -> saveSkill(message)
            "select-skill" -> selectSkill(message.optString("id"))
            "delete-skill" -> deleteSkill(message.optString("id"))
            "pick-plugin" -> requestPluginPick()
            "install-plugin-url" -> installPluginFromUrl(message.optString("url"))
            "install-market-plugin" -> installMarketPlugin(message)
            "install-plugin-text" -> installPluginFromText(message.optJSONObject("package"))
            "toggle-plugin" -> togglePlugin(message.optString("id"), message.optBoolean("enabled", true))
            "remove-plugin" -> removePlugin(message.optString("id"))
            "submit-plugin" -> {
                val url = marketRepository.submissionUrl()
                if (!url.startsWith("https://", ignoreCase = true)) notice("请先在应用市场配置 HTTPS 投稿审核地址", error = true)
                else runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))) }
                    .onFailure { notice("无法打开投稿页面：${it.message}", error = true) }
            }
            "load-plugin-market" -> {
                marketStatus = "正在加载…"; sendState()
                marketRepository.fetchCatalogJson { raw, error ->
                    runCatching {
                        if (error != null) throw IllegalStateException(error)
                        val list = JSONObject(raw ?: error("目录为空")).optJSONArray("agentPlugins") ?: JSONArray()
                        marketPlugins = JSONArray()
                        for (i in 0 until list.length()) {
                            val item = list.getJSONObject(i)
                            item.put("url", marketRepository.resolveCatalogUrl(item.optString("url")))
                            marketPlugins.put(item)
                        }
                        marketStatus = if (marketPlugins.length() == 0) "目录暂无 Agent 插件" else ""
                    }.onFailure { marketStatus = "加载失败：${it.message}" }
                    sendState()
                }
            }
            "rollback-plugin" -> {
                val id = message.optString("id")
                Thread({
                    val result = runCatching { runPluginTransaction { pluginStore.prepareRollback(id) } }
                    runOnUi {
                        result.onSuccess { notice("已恢复插件：${it.name}") }
                            .onFailure { notice("恢复失败：${it.message}", error = true) }
                        sendState()
                    }
                }, "neko-plugin-rollback").apply { isDaemon = true }.start()
            }
            "plugin-stage-result" -> pendingPluginStages[message.optString("requestId")]?.tested?.complete(message)
            "plugin-activate-result" -> pendingPluginStages[message.optString("requestId")]?.let { pending ->
                pending.activated.complete(message)
            }
            "plugin-sync-start" -> {
                val id = message.optString("pluginId")
                val requestId = message.optString("requestId")
                pendingPluginSyncs.put(id, PendingPluginSync(requestId, CompletableFuture()))?.done?.complete(Unit)
            }
            "plugin-sync-ready" -> {
                val id = message.optString("pluginId")
                val requestId = message.optString("requestId")
                val pending = pendingPluginSyncs[id]
                if (pending != null && pending.requestId == requestId) Thread({
                    val write = pluginExecutionGate.writeLock()
                    try {
                        write.lockInterruptibly()
                        try {
                            if (pendingPluginSyncs[id] === pending) {
                                postEvent(JSONObject().put("event", "plugin-sync-activate").put("pluginId", id).put("requestId", requestId))
                                try {
                                    pending.done.get(PLUGIN_STAGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                                } catch (timeout: java.util.concurrent.TimeoutException) {
                                    if (pendingPluginSyncs.remove(id, pending)) {
                                        pending.done.complete(Unit)
                                        postEvent(JSONObject().put("event", "plugin-cancel").put("pluginId", id).put("requestId", requestId))
                                        notice("插件同步失败：激活超时", error = true)
                                    } else {
                                        // A result handler or cancellation owns completion; do not release the write lock first.
                                        pending.done.get()
                                    }
                                }
                            }
                        } finally { write.unlock() }
                    } catch (error: Exception) {
                        if (pendingPluginSyncs.remove(id, pending)) {
                            pending.done.complete(Unit)
                            postEvent(JSONObject().put("event", "plugin-cancel").put("pluginId", id).put("requestId", requestId))
                            notice("插件同步失败：${error.message}", error = true)
                        }
                    }
                }, "neko-plugin-sync").apply { isDaemon = true }.start()
            }
            "plugin-sync-result" -> {
                val id = message.optString("pluginId")
                val pending = pendingPluginSyncs[id]
                if (pending != null && pending.requestId == message.optString("requestId") && pendingPluginSyncs.remove(id, pending)) {
                    try {
                        synchronized(portLock) {
                            if (pageReady && portReady && !disposed && message.optBoolean("success")) {
                                val plugin = runCatching { parseRuntimePlugin(message.getJSONObject("plugin")) }.getOrNull()
                                if (plugin != null && plugin.id == id) {
                                    setRuntimePlugin(plugin)
                                    postEvent(JSONObject().put("event", "plugin-finalize").put("requestId", pending.requestId))
                                } else {
                                    postEvent(JSONObject().put("event", "plugin-cancel").put("pluginId", id).put("requestId", pending.requestId))
                                    notice("插件同步失败：激活结果无效", error = true)
                                }
                            }
                        }
                    } finally {
                        pending.done.complete(Unit)
                    }
                    sendState()
                }
            }
            "plugin-runtime-remove" -> { runtimePlugins.remove(message.optString("pluginId")); sendState() }
            "save-mcp" -> runCatching { mcp.save(message.optString("id").trim(), message.optString("url").trim(), message.optString("token").trim()) }
                .onSuccess { checkMcp(message.optString("id").trim()) }
                .onFailure { notice("MCP 配置失败：${it.message}", error = true) }
            "check-mcp" -> checkMcp(message.optString("id"))
            "remove-mcp" -> { mcp.remove(message.optString("id")); sendState() }
            "plugin-result" -> completePluginCall(message.optString("callId"), message.optString("result"))
            "plugin-search" -> searchPluginWeb(message)
            else -> android.util.Log.w("NekoAgent", "unknown action=$action")
        }
    }

    // ---------------------------------------------------------------------
    // 状态推送
    // ---------------------------------------------------------------------

    private fun sendState() {
        // 页面 ready 之前不缓存状态，避免重复/过期 snapshot；ready 后由页面主动拉一次全量状态。
        if (disposed || !portReady) return
        runOnUi {
            val state = JSONObject()
                .put("event", "state")
                .put("sessions", sessionsJson())
                .put("sessionId", activeId)
                .put("busy", activeSession()?.busy == true)
                .put("profiles", profilesJson())
                .put("workspace", workspace.state(activeId))
                .put("config", configJson())
                .put("models", modelsJson())
                .put("contextUsage", contextUsageJson())
                .put("chatgpt", chatgptState())
                .put("extensions", extensionsJson())
                .put("skills", skillsJson())
                .put("linux", linuxJson())
                .put("plugins", pluginsJson())
                .put("mcp", mcp.servers())
                .put("marketPlugins", marketPlugins)
                .put("marketStatus", marketStatus)
                .put("tools", toolsJson())
            postEvent(state)
        }
    }

    private fun sessionsJson(): JSONArray {
        val array = JSONArray()
        sessions.forEach { session ->
            val messages = JSONArray()
            session.messages.forEach { message ->
                messages.put(
                    JSONObject()
                        .put("role", message.role)
                        .put("text", message.text)
                        .put("toolName", message.toolName)
                        .put("toolArgs", message.toolArgs)
                        .put("attachments", attachmentsJson(message.attachments)),
                )
            }
            array.put(
                JSONObject()
                    .put("id", session.id)
                    .put("title", session.title)
                    .put("skillId", session.skillId ?: "")
                    .put("profileId", session.profileId)
                    .put("parentSessionId", session.parentSessionId ?: "")
                    .put("subagent", session.parentSessionId != null)
                    .put("busy", session.busy)
                    .put("pendingImages", attachmentsJson(session.pendingImages))
                    .put("pendingImageLoading", session.pendingImageLoading)
                    .put("messages", messages),
            )
        }
        return array
    }

    private fun profilesJson(): JSONArray = JSONArray().also { array ->
        profiles.list().forEach { profile ->
            array.put(JSONObject().put("id", profile.id).put("name", profile.name)
                .put("kind", profile.kind).put("markdown", profile.markdown))
        }
    }

    private fun providerEnabled(chatgpt: Boolean): Boolean =
        officialPluginPrefs.getBoolean(HegimiModelProviders.id(chatgpt), true)

    private fun configJson(): JSONObject = JSONObject()
        .put("providerEnabled", providerEnabled(false))
        .put("chatgptEnabled", providerEnabled(true))
        .put("endpoint", config.endpoint)
        .put("model", config.model)
        .put("hasKey", config.apiKey.isNotBlank())
        .put("chatgpt", config.chatgpt)
        .put("contextTokens", config.contextTokens)
        .put("imageInput", effectiveImageInput())

    private fun modelSource(value: AgentEngine.Config): String =
        if (value.chatgpt) "chatgpt" else "api:${value.endpoint}"

    private fun effectiveImageInput(): Boolean {
        if (!config.imageInput || !providerEnabled(config.chatgpt)) return false
        return modelsSource != modelSource(config) || models.none { it.id == config.model && it.imageInput == false }
    }

    private fun canSendImages(): Boolean = effectiveImageInput() &&
        (if (config.chatgpt) chatgptAccount.isConnected() else config.apiKey.isNotBlank() && config.endpoint.isNotBlank() && config.model.isNotBlank())

    private fun modelsJson(): JSONObject {
        val items = JSONArray()
        val source = modelSource(config)
        if (modelsSource == source) models.forEach { items.put(it.json()) }
        return JSONObject().put("loading", modelsLoading && modelsPendingSource == source).put("items", items)
            .put("error", if (modelsPendingSource == source) modelsError else "")
    }

    private fun contextUsageJson(): JSONObject {
        val session = activeSession()
        val usage = session?.contextUsage?.takeIf {
            session.usageModel == config.model && session.usageSource == modelSource(config) &&
                (!config.chatgpt || session.usageAccountId == chatgptAccount.activeAccountId())
        }
        val limit = usage?.limit ?: config.contextTokens.toLong().takeIf { it > 0 }
        return JSONObject().put("used", usage?.used ?: JSONObject.NULL)
            .put("limit", limit ?: JSONObject.NULL).put("source", usage?.source ?: "unavailable")
            .put("limitSource", if (usage?.limit != null) "upstream" else if (limit != null) "configured" else "unavailable")
    }

    private fun chatgptState(): JSONObject {
        val state = chatgptAccount.stateJson()
        val selected = chatgptAccount.selectedModel().orEmpty()
        val list = JSONArray()
        if (modelsSource == "chatgpt") models.forEach { list.put(it.json()) }
        return state.put("models", list).put("modelLoading", modelsLoading && modelsPendingSource == "chatgpt")
            .put("modelError", if (modelsPendingSource == "chatgpt") modelsError else "")
            .put("selectedModel", selected).put("usingChatgptPlan", config.chatgpt && chatgptAccount.isConnected())
            .put("contextUsage", if (config.chatgpt && chatgptAccount.isConnected()) contextUsageJson() else
                JSONObject().put("used", JSONObject.NULL).put("limit", JSONObject.NULL)
                    .put("source", "unavailable").put("limitSource", "unavailable"))
    }

    private fun handleChatgptAction(message: JSONObject) {
        if (!officialPluginPrefs.getBoolean(OFFICIAL_CHATGPT_PANEL_ID, true) ||
            runtimePlugins[OFFICIAL_CHATGPT_PANEL_ID]?.enabled != true) {
            notice("ChatGPT 账号插件未启用", error = true); return
        }
        val params = message.optJSONObject("params") ?: JSONObject()
        val id = params.optString("accountId").ifBlank { null }
        when (message.optString("operation")) {
            "chatgpt-connect" -> chatgptAccount.login(id, params.optBoolean("enablePlan", false))
            "chatgpt-import-file" -> runCatching { onPickChatgptAuth(chatgptAccount::importAuthFile) }
                .onFailure { notice("无法打开授权文件选择器", error = true) }
            "chatgpt-cancel" -> chatgptAccount.cancel()
            "chatgpt-select-account" -> if (id != null) chatgptAccount.selectAccount(id) else notice("请选择账号", error = true)
            "chatgpt-disconnect" -> chatgptAccount.logout(id)
            "chatgpt-acknowledge-plan" -> runCatching { chatgptAccount.acknowledgePlan() }
                .onFailure { chatgptAccount.reportError("storage_error", "无法保存提示状态") }
            "chatgpt-refresh-models" -> {
                if (!chatgptAccount.isConnected()) notice("请先连接 ChatGPT 账号", error = true)
                else refreshModels(config.copy(chatgpt = true))
            }
            "chatgpt-select-model" -> {
                val model = params.optString("model")
                if (modelsSource != "chatgpt" || models.none { it.id == model } || !chatgptAccount.isConnected())
                    notice("请先刷新并选择当前账号支持的模型", error = true)
                else {
                    val saved = runCatching { chatgptAccount.selectModel(model) }
                    if (saved.isFailure) { notice("无法保存当前账号的模型：" + saved.exceptionOrNull()?.message, error = true); return }
                    val next = config.copy(chatgpt = true, model = model)
                    config = configStore?.withOptions(next) ?: next
                    configStore?.save(config)
                    notice("已选择 ChatGPT 模型")
                    sendState()
                }
            }
            "chatgpt-open-usage" -> runCatching {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    Uri.parse(chatgptAccount.config().getString("usage_url"))))
            }.onFailure { notice("无法打开 ChatGPT 用量页", error = true) }
            else -> notice("不支持的账号操作", error = true)
        }
    }

    private fun handleExtensionsAction(message: JSONObject) {
        if (!officialPluginPrefs.getBoolean(OFFICIAL_EXTENSIONS_PANEL_ID, true) ||
            runtimePlugins[OFFICIAL_EXTENSIONS_PANEL_ID]?.enabled != true) {
            notice("hegimi 扩展插件未启用", error = true); return
        }
        val params = message.optJSONObject("params") ?: JSONObject()
        when (message.optString("operation")) {
            "models-refresh" -> refreshModels()
            "save-config" -> saveConfig(JSONObject()
                .put("contextTokens", params.optInt("contextTokens", config.contextTokens))
                .put("imageInput", params.optBoolean("imageInput", config.imageInput)))
            "opencode-status" -> checkOpenCode(verify = false)
            "opencode-verify" -> checkOpenCode(verify = true)
            "opencode-install" -> installOpenCodeRuntime()
            "open-url" -> openExternalUrl(params.optString("url"))
            "perf-refresh" -> sendState()
            "perf-reset" -> {
                WindowAutomationMetrics.reset()
                sendState()
            }
            else -> notice("不支持的扩展操作", error = true)
        }
    }

    private fun runtimeSetup(): AgentRuntimeSetup =
        AgentRuntimeSetup(linuxEnvironment) { operation ->
            bus.agentAswAction?.invoke(operation) ?: ShellCommandResult(false, "ASW 控制器不可用", 3)
        }

    private fun checkOpenCode(verify: Boolean) {
        lastOpenCodeStatus = if (verify) "正在验证 OpenCode…" else "正在检查 OpenCode…"
        sendState()
        Thread({
            val result = runCatching {
                val setup = runtimeSetup()
                if (verify) setup.openCodeVerify() else setup.openCodeStatus()
            }
            runOnUi {
                result.onSuccess { value ->
                    lastOpenCodeStatus = value.output.trim().ifBlank { if (value.success) "OpenCode 状态正常" else "OpenCode 状态异常" }
                    notice(if (value.success) "OpenCode 状态已更新" else "OpenCode 检查未通过", error = !value.success)
                }.onFailure {
                    lastOpenCodeStatus = "OpenCode 检查失败：${it.message}"
                    notice(lastOpenCodeStatus, error = true)
                }
                sendState()
            }
        }, "neko-opencode-check").apply { isDaemon = true }.start()
    }

    private fun installOpenCodeRuntime() {
        lastOpenCodeStatus = "正在安装 OpenCode…"
        sendState()
        Thread({
            val result = runCatching {
                val setup = runtimeSetup()
                val install = setup.install(listOf("opencode"))
                install to (if (install.success) setup.openCodeStatus() else install)
            }
            runOnUi {
                result.onSuccess { (install, state) ->
                    lastOpenCodeStatus = state.output.trim().lines().lastOrNull { it.isNotBlank() }
                        ?.trim().orEmpty().ifBlank { if (state.success) "OpenCode 已安装" else "OpenCode 安装失败" }
                    notice(if (install.success && state.success) "OpenCode 安装完成" else "OpenCode 安装失败",
                        error = !(install.success && state.success))
                }.onFailure {
                    lastOpenCodeStatus = "OpenCode 安装失败：${it.message}"
                    notice(lastOpenCodeStatus, error = true)
                }
                sendState()
            }
        }, "neko-opencode-install").apply { isDaemon = true }.start()
    }

    private fun openExternalUrl(raw: String) {
        val uri = Uri.parse(raw.trim())
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val allowed = scheme == "https" || (scheme == "http" && (host == "localhost" || host == "127.0.0.1"))
        if (!allowed) {
            notice("仅允许打开 HTTPS 或本机地址", error = true)
            return
        }
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
            .onFailure { notice("无法打开链接：${it.message}", error = true) }
    }

    private fun extensionsJson(): JSONObject {
        val catalog = JSONArray()
            .put(JSONObject().put("id", "opencode").put("name", "OpenCode")
                .put("description", "本机终端内的开源编码代理，可安装 CLI 并验证版本。")
                .put("url", "https://github.com/anomalyco/opencode").put("install", "agent install opencode"))
            .put(JSONObject().put("id", "magpie-computer-use").put("name", "Magpie computer-use")
                .put("description", "为 Magpie 提供截图、点击、输入等本机电脑操作工具。")
                .put("url", "https://github.com/wbb6517/magpie-computer-use").put("install", ""))
            .put(JSONObject().put("id", "opencode-agent-plugins").put("name", "opencode-agent-plugins")
                .put("description", "OpenCode 的 Agent Plugins 客户端，发现技能并托管 MCP。")
                .put("url", "https://github.com/Hamza-Abili/opencode-agent-plugins").put("install", ""))
            .put(JSONObject().put("id", "magpie-community-plugins").put("name", "magpie-community/plugins")
                .put("description", "Magpie 社区插件目录，提供模型接入与网关中间件。")
                .put("url", "https://github.com/magpie-community/plugins").put("install", ""))
        return JSONObject()
            .put("config", JSONObject()
                .put("endpoint", config.endpoint)
                .put("model", config.model)
                .put("chatgpt", config.chatgpt)
                .put("contextTokens", config.contextTokens)
                .put("imageInput", config.imageInput))
            .put("openCode", lastOpenCodeStatus)
            .put("computerPerf", WindowAutomationMetrics.snapshot())
            .put("catalog", catalog)
    }

    private fun skillsJson(): JSONArray {
        val array = JSONArray()
        skillLibrary.list().forEach { skill ->
            array.put(
                JSONObject()
                    .put("id", skill.id)
                    .put("title", skill.title)
                    .put("description", skill.description)
                    .put("instructions", skill.instructions)
                    .put("official", skill.official),
            )
        }
        return array
    }

    private fun linuxJson(): JSONObject {
        val state = linuxEnvironment.setupState
        val running = state.stage == LinuxEnvironment.SetupStage.INSTALLING ||
            state.stage == LinuxEnvironment.SetupStage.VERIFYING
        val installed = linuxEnvironment.isInstalled()
        val supported = installed || linuxEnvironment.hasBundledEnvironment()
        val status: String
        val label: String
        when {
            !supported && !running -> {
                status = "当前设备未提供 Linux 环境"
                label = "安装并验证"
            }
            state.stage == LinuxEnvironment.SetupStage.INSTALLING -> {
                status = "正在安装 Linux 环境…"
                label = "正在安装"
            }
            state.stage == LinuxEnvironment.SetupStage.VERIFYING -> {
                status = "正在校验 Linux 环境…"
                label = "正在验证"
            }
            state.stage == LinuxEnvironment.SetupStage.FINISHED -> {
                val result = state.result
                status = if (result?.success == true) {
                    "环境验证通过：\n${result.output.trim()}"
                } else {
                    "环境安装/验证失败：\n${result?.output?.trim().orEmpty()}"
                }
                label = "验证环境"
            }
            installed -> {
                status = "Linux 环境已安装"
                label = "验证环境"
            }
            else -> {
                status = "Linux 环境可安装"
                label = "安装并验证"
            }
        }
        return JSONObject()
            .put("status", status)
            .put("label", label)
            .put("running", running)
            .put("supported", supported)
    }

    private fun pluginsJson(): JSONArray {
        val array = JSONArray()
        officialPlugins.forEach { (id, name, description) ->
            val manifestString = officialPanelManifests[id]
            if (manifestString != null) {
                array.put(JSONObject(manifestString).put("id", id).put("official", true)
                    .put("enabled", officialPluginPrefs.getBoolean(id, true)))
                return@forEach
            }
            val tools = JSONArray()
            AgentToolBridge.tools.filter { nativePlugin(it.name) == id }.forEach { tools.put(JSONObject().put("name", it.name)) }
            array.put(JSONObject().put("id", id).put("name", name).put("description", description)
                .put("version", "内置").put("official", true).put("enabled", officialPluginPrefs.getBoolean(id, true))
                .put("theme", JSONObject()).put("html", "").put("script", "").put("tools", tools))
        }
        val plugins = runCatching { pluginStore.list() }.getOrDefault(emptyList())
        plugins.forEach { plugin ->
            array.put(
                JSONObject()
                    .put("id", plugin.id)
                    .put("name", plugin.name)
                    .put("version", plugin.version)
                    .put("description", plugin.description)
                    .put("enabled", plugin.enabled)
                    .put("canRollback", pluginStore.hasSnapshot(plugin.id))
                    .put("theme", plugin.theme)
                    .put("html", plugin.html)
                    .put("script", plugin.script)
                    .put("tools", plugin.tools)
                    .put("webSearch", plugin.webSearch),
            )
        }
        return array
    }

    private fun toolsJson(): JSONArray {
        val array = JSONArray()
        val builtIn = runCatching { AgentToolBridge.toOpenAiJson() }.getOrDefault(JSONArray())
        for (i in 0 until builtIn.length()) {
            val tool = builtIn.getJSONObject(i)
            if (nativeEnabled(tool.getJSONObject("function").getString("name"))) array.put(tool)
        }
        val pluginDefinitions = extensionTools.definitions()
        for (i in 0 until pluginDefinitions.length()) array.put(pluginDefinitions.get(i))
        return array
    }

    private fun notice(message: String, error: Boolean = false) {
        if (message.isBlank()) return
        postEvent(JSONObject().put("event", "notice").put("message", message).put("error", error))
        runCatching { onStatus(message) }
    }

    // ---------------------------------------------------------------------
    // 会话
    // ---------------------------------------------------------------------

    private fun loadSessions() {
        val raw = sessionPrefs.getString("sessions", null)
        if (raw != null) runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optString("id").ifBlank { UUID.randomUUID().toString() }
                val session = Session(
                    id = id,
                    title = item.optString("title").ifBlank { "新聊天" },
                    skillId = item.optString("skillId").ifBlank { null },
                    profileId = item.optString("profileId").ifBlank { "default" },
                    parentSessionId = item.optString("parentSessionId").ifBlank { null },
                )
                item.optJSONObject("webAppSource")?.let { source ->
                    val windowId = source.optInt("windowId", -1)
                    val instanceId = source.optString("instanceId")
                    if (windowId >= 0 && instanceId.isNotBlank()) {
                        session.webAppSource = NekoWebAppSource(windowId, instanceId,
                            source.optString("title"), source.optString("url"), "")
                    }
                }
                session.pendingImages.addAll(readAttachments(item.optJSONArray("pendingImages")))
                val messages = item.optJSONArray("messages")
                if (messages != null) {
                    for (j in 0 until messages.length()) {
                        val message = messages.optJSONObject(j) ?: continue
                        session.messages.add(
                            Message(
                                role = message.optString("role"),
                                text = message.optString("text"),
                                toolName = message.optString("toolName"),
                                toolArgs = message.optString("toolArgs"),
                                attachments = readAttachments(message.optJSONArray("attachments")),
                            ),
                        )
                    }
                }
                item.optJSONObject("contextUsage")?.let { usage ->
                    val used = usage.opt("used") as? Number
                    if (used != null) session.contextUsage = AgentEngine.ContextUsage(used.toLong(),
                        (usage.opt("limit") as? Number)?.toLong(), usage.optString("kind", "upstream"))
                    session.usageModel = usage.optString("model")
                    session.usageSource = usage.optString("source")
                    session.usageAccountId = usage.optString("accountId").ifBlank { null }
                }
                sessions.add(session)
            }
        }
        if (sessions.isEmpty()) sessions.add(Session(UUID.randomUUID().toString(), "新聊天"))
        activeId = sessionPrefs.getString("active", null)
            ?.takeIf { id -> sessions.any { it.id == id } }
            ?: sessions.first().id
    }

    private fun saveSessions() {
        val array = JSONArray()
        sessions.forEach { session ->
            val messages = JSONArray()
            session.messages.forEach { message ->
                messages.put(
                    JSONObject()
                        .put("role", message.role)
                        .put("text", message.text)
                        .put("toolName", message.toolName)
                        .put("toolArgs", message.toolArgs)
                        .put("attachments", attachmentsJson(message.attachments)),
                )
            }
            array.put(
                JSONObject()
                    .put("id", session.id)
                    .put("title", session.title)
                    .put("skillId", session.skillId ?: "")
                    .put("profileId", session.profileId)
                    .put("parentSessionId", session.parentSessionId ?: "")
                    .put("webAppSource", session.webAppSource?.let { source ->
                        JSONObject().put("windowId", source.windowId).put("instanceId", source.instanceId)
                            .put("title", source.title).put("url", source.url)
                    } ?: JSONObject.NULL)
                    .put("pendingImages", attachmentsJson(session.pendingImages))
                    .put("contextUsage", session.contextUsage?.let { usage ->
                        JSONObject().put("used", usage.used).put("limit", usage.limit ?: JSONObject.NULL)
                            .put("model", session.usageModel).put("source", session.usageSource).put("kind", usage.source)
                            .put("accountId", session.usageAccountId ?: JSONObject.NULL)
                    } ?: JSONObject.NULL)
                    .put("messages", messages),
            )
        }
        sessionPrefs.edit()
            .putString("sessions", array.toString())
            .putString("active", activeId)
            .apply()
    }

    private fun activeSession(): Session? = sessions.firstOrNull { it.id == activeId }

    private fun attachmentsJson(items: List<NekoAgentImageViews.Attachment>): JSONArray = JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title)) }
    }

    private fun readAttachments(array: JSONArray?): List<NekoAgentImageViews.Attachment> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isBlank()) null else NekoAgentImageViews.Attachment(id, item.optString("title"))
        }
    }

    private fun loadImageView(sessionId: String, attachmentId: String) {
        val session = activeSession()
        val allowed = sessionId == activeId && session != null &&
            (session.pendingImages.any { it.id == attachmentId } || session.messages.any { message ->
                (message.role == "image_views" || message.role == "user") && message.attachments.any { it.id == attachmentId }
            })
        val result = runCatching {
            require(allowed) { "当前会话没有此图片" }
            imageViews.preview(sessionId, attachmentId)
        }
        postEvent(JSONObject().put("event", "image-view").put("sessionId", sessionId)
            .put("attachmentId", attachmentId).put("image", result.getOrNull().orEmpty())
            .put("error", result.exceptionOrNull()?.message.orEmpty()))
    }

    /** Opens a separate editable conversation draft without sending it. */
    fun showDraft(text: String) {
        runOnUi {
            newSession()
            pendingDrafts.addLast(activeId to text)
            deliverDraft()
        }
    }

    /** Create an editable conversation linked to the exact Web window selected by the user. */
    fun showWebAppDraft(source: NekoWebAppSource) {
        runOnUi {
            require(source.windowId >= 0 && source.instanceId.isNotBlank()) { "Web 应用窗口身份无效" }
            newSession()
            val session = activeSession() ?: return@runOnUi
            session.webAppSource = source.copy(selection = "")
            saveSessions()
            sendState()
            val draft = buildString {
                append("来自网页：").append(source.title).append('\n')
                append("窗口 ID：").append(source.windowId).append('\n')
                append("页面地址：").append(source.url)
                if (source.selection.isNotBlank()) append("\n选中内容：\n").append(source.selection)
                append("\n可使用 web_app_action 查看或操作此窗口。")
            }
            pendingDrafts.addLast(session.id to draft)
            deliverDraft()
        }
    }

    /** Clear closed or replaced window identities from all conversations of this panel. */
    fun invalidateWebAppSource(windowId: Int, instanceId: String) {
        runOnUi {
            var changed = false
            sessions.forEach { session ->
                val source = session.webAppSource
                if (source?.windowId == windowId && source.instanceId == instanceId) {
                    session.webAppSource = null
                    changed = true
                }
            }
            if (changed) { saveSessions(); sendState() }
        }
    }

    /** Opens the existing shared plugin manager after the page has connected. */
    fun showPluginManager() {
        runOnUi { pendingPluginManager = true; deliverPluginManager() }
    }

    private fun deliverPluginManager() {
        if (!pageReady || !pendingPluginManager) return
        postEvent(JSONObject().put("event", "open-plugins"))
        pendingPluginManager = false
    }

    private fun deliverDraft() {
        if (!pageReady) return
        while (pendingDrafts.isNotEmpty()) {
            val (sessionId, draft) = pendingDrafts.removeFirst()
            postEvent(JSONObject().put("event", "draft").put("sessionId", sessionId).put("text", draft))
        }
    }

    private fun newSession() {
        val session = Session(UUID.randomUUID().toString(), "新聊天")
        sessions.add(0, session)
        activeId = session.id
        saveSessions()
        sendState()
    }

    private var copyingSession = false

    // Copy only existing host records. Plugins never supply roles, file paths or tool results.
    private fun copySessionPrefix(request: JSONObject) {
        fun reject(reason: String) {
            postEvent(JSONObject().put("event", "session-copy-failed").put("message", reason))
        }
        val plugin = request.optString("pluginId")
        if (plugin != "official-session-tools" || !officialPluginPrefs.getBoolean(plugin, true)) {
            return reject("请先启用会话分支与摘录插件")
        }
        val source = activeSession()
        val end = request.optInt("endExclusive")
        if (copyingSession) return reject("正在复制会话附件，请稍候")
        if (source == null || source.id != request.optString("sessionId") ||
            source.busy || end !in 1..source.messages.size) {
            return reject("会话正在运行或已改变，请重新选择消息")
        }
        val title = request.optString("title").trim().ifBlank { source.title }.take(80)
        val target = Session(UUID.randomUUID().toString(), title, skillId = source.skillId, profileId = source.profileId)
        val prefix = source.messages.take(end)
        fun finish() {
            copyingSession = false
            if (disposed || sessions.none { it === source } || !officialPluginPrefs.getBoolean(plugin, true)) {
                imageViews.deleteSession(target.id)
                if (!disposed) reject("原会话已删除或插件已停用，未创建分支")
                return
            }
            sessions.add(0, target)
            if (activeId == source.id) activeId = target.id
            saveSessions()
            sendState()
            postEvent(JSONObject().put("event", "session-copied").put("sessionId", target.id))
        }
        if (prefix.none { it.attachments.isNotEmpty() }) {
            target.messages.addAll(prefix)
            finish()
            return
        }
        copyingSession = true
        Thread({
            try {
                for (item in prefix) {
                    if (item.attachments.isEmpty()) target.messages.add(item)
                    else {
                        val images = imageViews.load(source.id, item.attachments)
                        target.messages.add(item.copy(attachments = imageViews.save(target.id, images)))
                    }
                }
                runOnUi { finish() }
            } catch (error: Exception) {
                imageViews.deleteSession(target.id)
                runOnUi {
                    copyingSession = false
                    reject("复制会话附件失败，原会话已保留。${error.message}")
                }
            }
        }, "hegimi-session-copy").apply { isDaemon = true }.start()
    }

    private fun selectSession(id: String) {
        if (id.isBlank() || sessions.none { it.id == id }) return
        activeId = id
        saveSessions()
        sendState()
    }

    private fun renameSession(id: String, title: String) {
        val session = sessions.firstOrNull { it.id == id } ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        session.title = clean.take(80)
        saveSessions()
        sendState()
    }

    private fun deleteSession(id: String) {
        if (sessions.none { it.id == id }) return
        sessions.firstOrNull { it.id == id }?.let { stopTurn(it, announce = false) }
        imageViews.deleteSession(id)
        sessions.removeAll { it.id == id }
        if (sessions.isEmpty()) sessions.add(Session(UUID.randomUUID().toString(), "新聊天"))
        if (activeId == id) activeId = sessions.first().id
        saveSessions()
        sendState()
    }

    private fun pickUserImage(sessionId: String) {
        val session = activeSession()?.takeIf { it.id == sessionId } ?: return
        if (!canSendImages()) {
            notice("请先启用模型图片输入并配置在线模型。", error = true)
            return
        }
        if (session.busy || session.pendingImageLoading) return
        if (session.pendingImages.size >= 4) {
            notice("每轮最多添加 4 张图片。", error = true)
            return
        }
        session.pendingImageLoading = true
        sendState()
        onPickImage { uri, title ->
            if (uri == null) {
                session.pendingImageLoading = false
                sendState()
            } else {
                addPendingImage(session, uri, title ?: "图片")
            }
        }
    }

    /**
     * 桌面模式把文件拖到 hegimi 窗口时由 DesktopActivityShell 调用。
     * 图片会作为待发送附件加入当前会话；非图片给出提示并拒绝，返回是否已开始接收。
     */
    fun receiveDroppedFile(file: java.io.File, title: String): Boolean {
        if (disposed || !file.isFile) return false
        val name = title.ifBlank { file.name }
        if (BuiltinMediaKind.detect(name, null) != BuiltinMediaKind.Image) {
            notice("hegimi 只接收图片附件", error = true)
            return false
        }
        val session = activeSession() ?: return false
        if (!canSendImages()) {
            notice("请先启用模型图片输入并配置在线模型。", error = true)
            return false
        }
        if (session.busy || session.pendingImageLoading) {
            notice("本会话仍在处理，请稍候。", error = true)
            return false
        }
        if (session.pendingImages.size >= 4) {
            notice("每轮最多添加 4 张图片。", error = true)
            return false
        }
        addPendingImage(session, Uri.fromFile(file), name, announce = true)
        return true
    }

    /** 后台把图片读入会话附件，主线程回收结果；选择器与拖放共用。 */
    private fun addPendingImage(session: Session, uri: Uri, title: String, announce: Boolean = false) {
        if (!session.pendingImageLoading) {
            session.pendingImageLoading = true
            sendState()
        }
        Thread({
            val result = runCatching { userImages.add(session.id, uri, title) }
            android.os.Handler(Looper.getMainLooper()).post {
                session.pendingImageLoading = false
                if (disposed || sessions.none { it === session }) {
                    result.getOrNull()?.let { imageViews.deleteAttachments(session.id, listOf(it)) }
                } else {
                    result.onSuccess {
                        session.pendingImages.add(it)
                        saveSessions()
                        if (announce) notice("已添加图片：${it.title}")
                    }.onFailure { notice("无法读取图片：${it.message}", error = true) }
                    sendState()
                }
            }
        }, "neko-agent-image").apply { isDaemon = true }.start()
    }

    private fun removeUserImage(sessionId: String, attachmentId: String) {
        val session = activeSession()?.takeIf { it.id == sessionId } ?: return
        val attachment = session.pendingImages.firstOrNull { it.id == attachmentId } ?: return
        session.pendingImages.remove(attachment)
        imageViews.deleteAttachments(session.id, listOf(attachment))
        saveSessions()
        sendState()
    }

    private fun handleSend(text: String, sessionId: String = activeId, requestId: String = "", includePending: Boolean = false) {
        fun respond(accepted: Boolean) {
            if (requestId.isNotBlank()) postEvent(JSONObject()
                .put("event", if (accepted) "send-accepted" else "send-rejected")
                .put("sessionId", sessionId).put("requestId", requestId))
        }
        val clean = text.trim()
        val session = activeSession()?.takeIf { it.id == sessionId } ?: return respond(false)
        val attachments = if (includePending) session.pendingImages.toList() else emptyList()
        if (clean.isEmpty() && attachments.isEmpty()) return respond(false)
        if (session.busy || (includePending && session.pendingImageLoading)) {
            notice("本会话仍在处理，请稍候。", error = true)
            return respond(false)
        }
        if (attachments.isNotEmpty() && !canSendImages()) {
            notice("请先启用模型图片输入并配置在线模型。", error = true)
            return respond(false)
        }
        session.pendingImages.removeAll(attachments.toSet())
        session.messages.add(Message("user", clean, attachments = attachments))
        if (session.title.isBlank() || session.title == "新聊天") {
            session.title = clean.replace('\n', ' ').take(28).ifBlank { "图片" }
        }
        saveSessions()
        sendState()
        runTurn(clean, session, attachments)
        respond(true)
    }

    private fun runTurn(userText: String, session: Session, attachments: List<NekoAgentImageViews.Attachment>) {
        // 本轮 user 消息已写入；这里只传「本轮之前」的上下文，避免引擎里重复追加。
        val historyMessages = session.messages.dropLast(1)
            .filter { it.role == "user" || it.role == "assistant" }
        val skill = selectedSkill(session)
        // 配置在 UI 线程取快照，后台线程不再读可变字段。
        val configSnapshot = config.copy(imageInput = effectiveImageInput(), providerEnabled = providerEnabled(config.chatgpt))
        val turnWebSource = session.webAppSource
        val turnExtensions = NekoExtensionTools(turnWebSource)
        val profileInstructions = profiles.list().firstOrNull { it.id == session.profileId }?.markdown.orEmpty()
        val token = ++session.turnToken
        session.contextUsage = null
        session.usageModel = configSnapshot.model
        session.usageSource = modelSource(configSnapshot)
        session.usageAccountId = if (configSnapshot.chatgpt) chatgptAccount.activeAccountId() else null
        session.busy = true
        sendState()
        val thread = Thread({
            var lastAssistant: String? = null
            val result = runCatching {
                var remainingImages = if (configSnapshot.imageInput) 4 else 0
                val history = historyMessages.asReversed().mapNotNull { message ->
                    val previousImages = if (message.role == "user" && remainingImages > 0)
                        imageViews.load(session.id, message.attachments.takeLast(remainingImages), allowMissing = true)
                    else emptyList()
                    remainingImages -= previousImages.size
                    if (message.text.isBlank() && previousImages.isEmpty()) null
                    else AgentEngine.Step(message.role, message.text, images = previousImages)
                }.asReversed()
                val images = imageViews.load(session.id, attachments)
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                engine.ask(
                    history = history,
                    userMessage = userText,
                    config = configSnapshot,
                    skill = skill,
                    extensionTools = turnExtensions,
                    profileInstructions = profileInstructions,
                    images = images,
                    onUsage = { usage -> runOnUi {
                        if (token == session.turnToken) {
                            session.contextUsage = usage
                            saveSessions()
                            sendState()
                        }
                    } },
                ) { step ->
                    if (token != session.turnToken) return@ask
                    val savedImages = if (step.role == "image_views") runCatching { imageViews.save(session.id, step.images) } else null
                    if (step.role == "assistant") lastAssistant = step.text
                    if (step.role == "tool" && !step.toolArgs.isNullOrBlank()) {
                        val recorded = CompletableFuture<Unit>()
                        android.os.Handler(Looper.getMainLooper()).post {
                            try {
                                if (!disposed && token == session.turnToken) workspace.toolStart(session.id, step.toolName.orEmpty(),
                                    runCatching { JSONObject(step.toolArgs) }.getOrDefault(JSONObject()))
                            } finally { recorded.complete(Unit) }
                        }
                        recorded.get()
                    }
                    runOnUi {
                        if (disposed || token != session.turnToken) {
                            savedImages?.getOrNull()?.let { imageViews.deleteAttachments(session.id, it) }
                            return@runOnUi
                        }
                        if (savedImages?.isFailure == true) {
                            session.messages.add(Message("error", "已向模型发送图片，但附件保存失败：${savedImages.exceptionOrNull()?.message}"))
                            saveSessions(); sendState()
                            return@runOnUi
                        }
                        val toolName = step.toolName.orEmpty()
                        if (step.role == "tool_result") {
                            workspace.toolResult(session.id, toolName, step.text)
                        }
                        val imageTool = step.role == "tool" && toolName == "view_images"
                        session.messages.add(
                            Message(step.role, if (imageTool) "调用 view_images" else step.text, toolName,
                                if (imageTool) "" else step.toolArgs.orEmpty(), savedImages?.getOrNull().orEmpty()),
                        )
                        saveSessions()
                        sendState()
                    }
                }
            }.getOrElse { error ->
                AgentEngine.Result("", emptyList(), "本轮执行异常：${error.message}")
            }
            runOnUi {
                if (disposed || token != session.turnToken) return@runOnUi
                session.busy = false
                session.turnThread = null
                if (result.error != null) {
                    workspace.finishTurn(session.id, result.error)
                    session.messages.add(Message("error", result.error.orEmpty()))
                    notice("Agent 出错：${result.error}", error = true)
                } else if (result.reply.isNotBlank() && result.reply != lastAssistant) {
                    session.messages.add(Message("assistant", result.reply))
                }
                saveSessions()
                sendState()
                val lastTool = result.steps.lastOrNull { it.role == "tool_result" }
                val response = result.error ?: result.reply.ifBlank {
                    lastAssistant ?: lastTool?.text.orEmpty()
                }
                if (turnWebSource != null && response.isNotBlank()) {
                    val directToolFailure = result.reply.isBlank() && lastAssistant.isNullOrBlank() &&
                        (response.startsWith("错误") || (lastTool?.toolName == "web_app_action" &&
                            !runCatching { JSONObject(response).optBoolean("ok", false) }.getOrDefault(false)))
                    val message = JSONObject().put("ok", result.error == null && !directToolFailure)
                        .put("title", "hegimi").put("text", response)
                    runCatching { onWebAppAgentResult(turnWebSource.windowId, turnWebSource.instanceId, message) }
                        .onFailure { notice("无法回传 Web 应用：${it.message}", error = true) }
                }
            }
        }, "neko-agent-turn")
        thread.isDaemon = true
        session.turnThread = thread
        thread.start()
    }

    private fun stopTurn() {
        activeSession()?.let { stopTurn(it) }
    }

    private fun stopTurn(session: Session, announce: Boolean = true) {
        if (!session.busy && session.turnThread == null) return
        session.turnToken++
        workspace.finishTurn(session.id, "本轮已停止；后台任务可能继续")
        session.turnThread?.let { it.interrupt(); chatgptAccount.cancelThread(it) }
        session.turnThread = null
        session.busy = false
        if (announce) notice("已停止本轮请求；后台共享安装可能继续")
        sendState()
    }

    private fun previewWorkspace(artifactId: String) {
        val sessionId = activeId
        workspace.preview(sessionId, artifactId) { image, error ->
            postEvent(JSONObject().put("event", "workspace-preview").put("sessionId", sessionId)
                .put("artifactId", artifactId).put("image", image).put("error", error))
        }
    }

    private fun saveProfile(message: JSONObject) {
        val id = message.optString("id").trim()
        val name = message.optString("name").trim()
        val kind = message.optString("kind")
        val markdown = message.optString("markdown")
        val existing = profiles.list().firstOrNull { it.id == id }
        if (name.isEmpty() || kind !in listOf("primary", "subagent")) {
            notice("请输入角色名称并选择角色类型", error = true); return
        }
        if (id == "default" || (id.isNotEmpty() && existing == null)) {
            notice("该角色不可编辑或不存在", error = true); return
        }
        if (existing != null && existing.kind != kind && sessions.any { it.profileId == id }) {
            notice("该角色已被会话使用，不能更改类型", error = true); return
        }
        profiles.save(NekoAgentProfile(existing?.id ?: profiles.newId(), name, kind, markdown))
        sendState()
    }

    private fun deleteProfile(id: String) {
        if (id == "default" || sessions.any { it.profileId == id }) {
            notice("角色正在被会话使用或为默认角色，无法删除", error = true); return
        }
        if (profiles.list().none { it.id == id }) return
        profiles.delete(id)
        sendState()
    }

    private fun selectProfile(id: String) {
        val session = activeSession() ?: return
        if (session.parentSessionId != null) return
        if (profiles.list().none { it.id == id && it.kind == "primary" }) return
        session.profileId = id
        saveSessions()
        sendState()
    }

    private fun createSubagentSession(message: JSONObject) {
        val parent = activeSession() ?: return
        val profile = profiles.list().firstOrNull {
            it.id == message.optString("profileId") && it.kind == "subagent"
        } ?: run { notice("请选择子代理角色", error = true); return }
        val task = message.optString("task").trim()
        val title = message.optString("title").trim().ifBlank { profile.name }
        val session = Session(UUID.randomUUID().toString(), title.take(80),
            profileId = profile.id, parentSessionId = parent.id)
        sessions.add(0, session)
        activeId = session.id
        saveSessions()
        sendState()
        if (task.isNotEmpty()) handleSend(task)
    }

    private fun selectedSkill(session: Session): NekoAgentSkill? {
        val id = session.skillId ?: return null
        return skillLibrary.list().firstOrNull { it.id == id }
    }

    private fun selectSkill(id: String) {
        val session = activeSession() ?: return
        session.skillId = id.ifBlank { null }
        saveSessions()
        sendState()
        val title = session.skillId?.let { skillId -> skillLibrary.list().firstOrNull { it.id == skillId }?.title }
        notice(if (title == null) "已停用技能" else "已选用技能：$title")
    }

    private fun saveSkill(message: JSONObject) {
        val title = message.optString("title").trim()
        val instructions = message.optString("instructions").trim()
        val description = message.optString("description").trim()
        val id = message.optString("id").trim()
        if (title.isEmpty() || instructions.isEmpty()) {
            notice("技能标题和正文不能为空", error = true)
            return
        }
        val existing = if (id.isNotEmpty()) skillLibrary.list().firstOrNull { it.id == id } else null
        if (existing?.official == true) {
            notice("官方技能不可覆盖", error = true)
            return
        }
        val skillId = existing?.id ?: skillLibrary.newId()
        skillLibrary.save(NekoAgentSkill(skillId, title, description, instructions))
        notice(if (existing == null) "已创建技能：$title" else "已保存技能：$title")
        sendState()
    }

    private fun deleteSkill(id: String) {
        if (id.isBlank()) return
        val skill = skillLibrary.list().firstOrNull { it.id == id } ?: return
        if (skill.official) {
            notice("官方技能不可删除", error = true)
            return
        }
        skillLibrary.delete(id)
        sessions.forEach { if (it.skillId == id) it.skillId = null }
        saveSessions()
        notice("已删除技能：${skill.title}")
        sendState()
    }

    private fun saveConfig(message: JSONObject) {
        val endpoint = message.optString("endpoint").trim().ifBlank { config.endpoint }
        val newKey = message.optString("apiKey").trim()
        if (endpoint != config.endpoint && newKey.isEmpty() && config.apiKey.isNotBlank() &&
            !android.net.Uri.parse(endpoint).let { url ->
                val old = android.net.Uri.parse(config.endpoint)
                url.scheme == old.scheme && url.authority == old.authority
            }) {
            notice("服务地址已更换，请填写该服务的密钥。", error = true)
            return
        }
        val apiKey = newKey.ifBlank { config.apiKey }
        val chatgpt = message.optBoolean("chatgpt", config.chatgpt)
        if (!providerEnabled(chatgpt)) {
            notice("请先启用所选模型服务插件", error = true)
            return
        }
        val sourceChanged = chatgpt != config.chatgpt || (!chatgpt && endpoint != config.endpoint)
        val suppliedModel = message.optString("model").trim()
        val model = when {
            suppliedModel.isNotBlank() -> suppliedModel
            chatgpt -> chatgptAccount.selectedModel().orEmpty()
            message.has("model") -> ""
            else -> config.model
        }
        if (chatgpt && model.isNotBlank() && model != chatgptAccount.selectedModel()) {
            if (modelsSource != "chatgpt" || models.none { it.id == model }) {
                notice("请先从当前 ChatGPT 账号刷新并选择模型", error = true); return
            }
            val saved = runCatching { chatgptAccount.selectModel(model) }
            if (saved.isFailure) { notice("无法保存当前账号的模型：" + saved.exceptionOrNull()?.message, error = true); return }
        }
        var next = config.copy(endpoint = endpoint, model = model, apiKey = apiKey, chatgpt = chatgpt)
        if (sourceChanged || model != config.model) {
            val defaultImage = models.firstOrNull { it.id == model && modelsSource == modelSource(next) }?.imageInput ?: true
            next = configStore?.withOptions(next, defaultImage) ?: next.copy(contextTokens = 0, imageInput = defaultImage)
        }
        val credentialsChanged = apiKey != config.apiKey
        val contextTokens = message.optInt("contextTokens", next.contextTokens)
        if (contextTokens != 0 && contextTokens < 1024) {
            notice("上下文窗口需为 0（自动）或至少 1024 tokens。", error = true)
            return
        }
        config = next.copy(contextTokens = contextTokens, imageInput = message.optBoolean("imageInput", next.imageInput))
        if (sourceChanged || credentialsChanged) clearModels()
        configStore?.save(config)
        notice("模型配置已保存")
        if (message.optBoolean("discover") && (!chatgpt || chatgptAccount.isConnected())) refreshModels()
        else sendState()
    }

    private fun clearModels() {
        modelsRequest++
        models = emptyList()
        modelsLoading = false
        modelsError = ""
        modelsSource = ""
        modelsPendingSource = ""
    }

    private fun refreshModels(snapshot: AgentEngine.Config = config) {
        if (!providerEnabled(snapshot.chatgpt)) {
            notice("请先启用所选模型服务插件", error = true)
            return
        }
        val source = modelSource(snapshot)
        modelsPendingSource = source
        val request = ++modelsRequest
        modelsLoading = true
        modelsError = ""
        sendState()
        Thread({
            val result = runCatching { HegimiModels.fetch(snapshot, chatgptAccount) }
            runOnUi {
                if (request != modelsRequest) return@runOnUi
                modelsLoading = false
                result.onSuccess { items ->
                    models = items
                    modelsSource = source
                    if (items.isEmpty()) modelsError = "当前连接没有可选模型。"
                    else if (source == "chatgpt") applyChatgptModelSelection(items)
                }.onFailure { error -> modelsError = error.message ?: "无法获取模型列表。" }
                sendState()
            }
        }, "hegimi-model-list").apply { isDaemon = true; start() }
    }

    /**
     * 账号模型列表加载完成后恢复仍有效的已保存模型；否则按目录默认项、首项依次回退。
     * 只在 ChatGPT 已是当前对话来源时写 config；API 来源不会被隐式切到 ChatGPT。
     */
    private fun applyChatgptModelSelection(items: List<HegimiModels.Item>) {
        if (items.isEmpty() || !chatgptAccount.isConnected()) return
        val saved = chatgptAccount.selectedModel()
        val selected = items.firstOrNull { it.id == saved } ?: items.firstOrNull { it.isDefault } ?: items.first()
        val failure = runCatching { chatgptAccount.selectModel(selected.id) }.exceptionOrNull()
        if (failure != null) {
            modelsError = failure.message ?: "无法保存 ChatGPT 模型"
            return
        }
        if (!config.chatgpt) return
        val next = config.copy(model = selected.id)
        config = configStore?.withOptions(next, selected.imageInput ?: true) ?: next
        configStore?.save(config)
    }

    // ---------------------------------------------------------------------
    // Linux 环境
    // ---------------------------------------------------------------------

    private fun startLinuxSetup() {
        runCatching { linuxEnvironment.startBundledSetup() }
            .onFailure { notice("无法启动 Linux 环境安装：${it.message}", error = true) }
        sendState()
    }

    // ---------------------------------------------------------------------
    // 插件
    // ---------------------------------------------------------------------

    private fun requestPluginPick() {
        onPickPlugin { uri -> installPluginFromUri(uri) }
    }

    private fun installPluginFromUri(uri: Uri) {
        Thread({
            val result = runCatching {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("无法读取所选插件文件")
                stream.use { input -> runPluginTransaction { pluginStore.prepare(input) } }
            }
            runOnUi {
                result.onSuccess { plugin ->
                    notice("已安装插件：${plugin.name}")
                }.onFailure {
                    notice("插件安装失败：${it.message}", error = true)
                }
                sendState()
            }
        }, "neko-plugin-install").apply { isDaemon = true }.start()
    }

    /** Install only the exact ID and version selected from the current market catalog. */
    private fun installMarketPlugin(message: JSONObject) {
        val id = message.optString("id").trim()
        val version = message.optString("version").trim()
        val url = message.optString("url").trim()
        val selected = (0 until marketPlugins.length()).asSequence().mapNotNull { marketPlugins.optJSONObject(it) }
            .firstOrNull { it.optString("id").trim() == id && it.optString("version").trim() == version && it.optString("url").trim() == url }
        if (id.isEmpty() || version.isEmpty() || selected == null) {
            notice("插件市场条目已失效，请刷新后重试", error = true)
            return
        }
        installPluginFromUrl(url, id to version)
    }

    private fun installPluginFromUrl(rawUrl: String, expectedMarketItem: Pair<String, String>? = null) {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true)) {
            notice("只允许从 https 地址安装插件", error = true)
            return
        }
        Thread({
            val result = runCatching {
                openHttpsStream(url).use { input ->
                    runPluginTransaction { pluginStore.prepare(input, expectedMarketItem) }
                }
            }
            runOnUi {
                result.onSuccess { plugin ->
                    notice("已安装插件：${plugin.name}")
                }.onFailure {
                    notice("插件下载/安装失败：${it.message}", error = true)
                }
                sendState()
            }
        }, "neko-plugin-download").apply { isDaemon = true }.start()
    }

    /** 逐跳校验重定向，禁止任何 http 或非 https 终点。 */
    private fun openHttpsStream(url: String): InputStream {
        var current = url
        repeat(MAX_REDIRECTS) {
            require(current.startsWith("https://", ignoreCase = true)) { "插件地址必须是 https" }
            val connection = URL(current).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("Accept", "application/zip, application/json, */*")
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalStateException("重定向缺少 Location")
                    current = URL(URL(current), location).toString()
                    connection.disconnect()
                    return@repeat
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                return DisconnectingInputStream(connection, connection.inputStream)
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    private fun installPluginFromText(packageJson: JSONObject?) {
        if (packageJson == null) {
            notice("插件包 JSON 无效", error = true)
            return
        }
        Thread({
            val result = runCatching {
                val bytes = packageJson.toString().toByteArray(Charsets.UTF_8)
                ByteArrayInputStream(bytes).use { input -> runPluginTransaction { pluginStore.prepare(input) } }
            }
            runOnUi {
                result.onSuccess { plugin ->
                    notice("已安装插件：${plugin.name}")
                }.onFailure {
                    notice("插件安装失败：${it.message}", error = true)
                }
                sendState()
            }
        }, "neko-plugin-text").apply { isDaemon = true }.start()
    }

    private fun providerChanged(id: String, enabled: Boolean) {
        val chatgpt = id == OFFICIAL_CHATGPT_PANEL_ID
        if (!chatgpt && id != HegimiModelProviders.id(false)) return
        if (chatgpt) chatgptAccount.pluginChanged(enabled)
        runOnUi {
            if (!enabled) {
                val source = if (chatgpt) "chatgpt" else "api:"
                if (modelsSource.startsWith(source) || modelsPendingSource.startsWith(source)) clearModels()
                sessions.filter { it.busy && it.usageSource.startsWith(source) }
                    .forEach { stopTurn(it, announce = false) }
            }
            sendState()
        }
    }

    private fun togglePlugin(id: String, enabled: Boolean) {
        if (id.isBlank()) return
        if (officialPlugins.any { it.first == id }) {
            officialPluginPrefs.edit().putBoolean(id, enabled).apply()
            providerChanged(id, enabled)
            broadcastPluginState(); return
        }
        Thread({
            val result = runCatching { withPluginMutation { pluginStore.setEnabled(id, enabled) } }
            runOnUi {
                result.onFailure { notice("插件状态更新失败：${it.message}", error = true) }
                broadcastPluginState()
            }
        }, "neko-plugin-toggle").apply { isDaemon = true }.start()
    }

    private fun removePlugin(id: String) {
        if (id.isBlank()) return
        Thread({
            val result = runCatching { withPluginMutation { pluginStore.remove(id) } }
            runOnUi {
                result.onFailure { notice("插件删除失败：${it.message}", error = true) }
                broadcastPluginState()
            }
        }, "neko-plugin-remove").apply { isDaemon = true }.start()
    }

    private inline fun <T> withPluginMutation(block: () -> T): T {
        pluginMutationLock.lockInterruptibly()
        try { return block() } finally { pluginMutationLock.unlock() }
    }

    private fun broadcastPluginState() {
        val hosts = synchronized(pluginHosts) { pluginHosts.toList() }
        hosts.forEach { it.sendState() }
        NekoSharedPlugins.notifyChanged()
    }

    private fun pluginJson(plugin: NekoAgentPlugin): JSONObject = JSONObject()
        .put("id", plugin.id).put("name", plugin.name).put("version", plugin.version)
        .put("description", plugin.description).put("enabled", plugin.enabled)
        .put("theme", plugin.theme).put("html", plugin.html).put("script", plugin.script)
        .put("tools", plugin.tools).put("webSearch", plugin.webSearch)

    private fun parseRuntimePlugin(obj: JSONObject): NekoAgentPlugin = NekoAgentPlugin(
        id = obj.getString("id"), name = obj.getString("name"), version = obj.getString("version"),
        description = obj.optString("description"), enabled = obj.optBoolean("enabled", true),
        theme = obj.optJSONObject("theme") ?: JSONObject(), html = obj.optString("html"),
        script = obj.optString("script"), tools = obj.optJSONArray("tools") ?: JSONArray(),
        webSearch = obj.optBoolean("webSearch", false),
    )

    private fun setRuntimePlugin(plugin: NekoAgentPlugin) {
        if (plugin.enabled) runtimePlugins[plugin.id] = plugin else runtimePlugins.remove(plugin.id)
    }

    /** Each window advertises only tools registered by its own live frame. */
    private fun visiblePlugins(): List<NekoAgentPlugin> {
        val committed = pluginStore.committedList().associateBy { it.id }
        return runtimePlugins.values.filter { committed[it.id]?.enabled == true }
    }

    private fun runPluginTransaction(prepare: () -> NekoAgentPluginStore.Candidate): NekoAgentPlugin = withPluginMutation {
        check(pageReady && portReady && !disposed) { "插件宿主页面尚未就绪" }
        val transactionPort = messagePort ?: error("插件宿主页面尚未就绪")
        val candidate = prepare()
        val requestId = UUID.randomUUID().toString()
        val pending = PendingPluginStage(CompletableFuture(), CompletableFuture())
        pendingPluginStages[requestId] = pending
        var committed = false
        var activated = false
        var writeLocked = false
        val write = pluginExecutionGate.writeLock()
        try {
            postEvent(JSONObject().put("event", "plugin-stage").put("requestId", requestId).put("plugin", pluginJson(candidate.plugin)))
            val ready = pending.tested.get(PLUGIN_STAGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            check(ready.optBoolean("success")) { ready.optString("error").ifBlank { "候选插件初始化失败" } }
            check(pageReady && portReady && !disposed) { "插件宿主页面已关闭" }
            write.lockInterruptibly()
            writeLocked = true
            check(pageReady && portReady && !disposed && messagePort === transactionPort && !pending.activated.isCancelled) { "插件宿主页面已关闭" }
            NekoAgentPluginStore.beginActivation(candidate)
            pluginStore.commit(candidate)
            committed = true
            postEvent(JSONObject().put("event", "plugin-activate").put("requestId", requestId).put("pluginId", candidate.plugin.id))
            val ack = pending.activated.get(PLUGIN_STAGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            check(ack.optBoolean("success")) { ack.optString("error").ifBlank { "候选插件激活失败" } }
            synchronized(portLock) {
                check(pageReady && portReady && !disposed && messagePort === transactionPort) { "插件宿主页面已关闭" }
                setRuntimePlugin(candidate.plugin)
                activated = true
            }
            postEvent(JSONObject().put("event", "plugin-finalize").put("requestId", requestId))
            candidate.plugin
        } catch (error: Throwable) {
            pending.tested.cancel(true)
            pending.activated.cancel(true)
            if (committed && !activated) {
                try { pluginStore.restore(candidate) }
                catch (restore: Throwable) { throw IllegalStateException("激活失败，恢复旧版本失败：${restore.message}", error) }
            }
            throw error
        } finally {
            if (!activated) postEvent(JSONObject().put("event", "plugin-cancel").put("requestId", requestId).put("pluginId", candidate.plugin.id))
            NekoAgentPluginStore.finishActivation(candidate)
            if (writeLocked) write.unlock()
            pendingPluginStages.remove(requestId)
            broadcastPluginState()
        }
    }

    private fun completePluginCall(callId: String, result: String) {
        if (callId.isBlank()) return
        pendingPluginCalls.remove(callId)?.future?.complete(result)
    }

    private fun searchPluginWeb(message: JSONObject) {
        val callId = message.optString("callId")
        val pluginId = message.optString("pluginId")
        val requestId = message.optString("requestId")
        val query = message.optString("query").trim()
        fun reply(result: ShellCommandResult) {
            val event = JSONObject().put("event", "plugin-search-result").put("pluginId", pluginId)
                .put("callId", callId).put("requestId", requestId).put("success", result.success)
            if (result.success) event.put("result", JSONObject(result.output)) else event.put("error", result.output)
            postEvent(event)
        }
        val plugin = visiblePlugins().firstOrNull { it.id == pluginId }
        val call = pendingPluginCalls[callId]
        if (call == null || call.pluginId != pluginId || call.future.isDone || plugin == null || !plugin.enabled || !plugin.webSearch || query.isBlank()) {
            reply(ShellCommandResult(false, "搜索请求无效或插件未获网页搜索权限"))
            return
        }
        bus.browserActionAsync(0, "search_web", "", query, ::reply)
    }

    private fun pluginToolName(pluginId: String, localName: String): String =
        "plugin_${pluginId.replace("-", "_")}_$localName"

    /**
     * 页面可见的工具 = 内置工具 + 已启用插件的本地工具。
     * 同时刷新「稳定工具名 → 插件/本地名」映射，供 [NekoExtensionTools.invoke] 反查。
     */
    private fun buildPluginToolDefinitions(): JSONArray {
        val definitions = JSONArray()
        synchronized(pluginToolRegistry) {
            pluginToolRegistry.clear()
            val plugins = runCatching { visiblePlugins() }.getOrDefault(emptyList())
            plugins.filter { it.enabled }.forEach { plugin ->
                val tools = plugin.tools
                for (i in 0 until tools.length()) {
                    val raw = tools.optJSONObject(i) ?: continue
                    val function = raw.optJSONObject("function") ?: raw
                    val localName = function.optString("name").trim()
                    if (localName.isEmpty()) continue
                    val exposed = pluginToolName(plugin.id, localName)
                    pluginToolRegistry[exposed] = plugin.id to localName
                    definitions.put(
                        JSONObject()
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", exposed)
                                    .put(
                                        "description",
                                        function.optString("description")
                                            .ifBlank { "插件 ${plugin.name} 的本地工具 $localName" },
                                    )
                                    .put(
                                        "parameters",
                                        function.optJSONObject("parameters")
                                            ?: JSONObject().put("type", "object").put("properties", JSONObject()),
                                    ),
                            ),
                    )
                }
            }
        }
        return definitions
    }

    private fun resolvePluginTool(name: String): Pair<String, String>? {
        buildPluginToolDefinitions()
        synchronized(pluginToolRegistry) {
            return pluginToolRegistry[name]
        }
    }

    private fun checkMcp(id: String) {
        Thread({
            val result = runCatching { mcp.connect(id) }
            runOnUi {
                result.onSuccess { notice("MCP $id：$it") }.onFailure { notice("MCP $id：${it.message}", error = true) }
                sendState()
            }
        }, "neko-mcp-check").apply { isDaemon = true }.start()
    }

    private fun managementDefinitions(): JSONArray {
        val specs = listOf(
            Triple("agent_skill_list", "列出技能及其 ID", "{}"),
            Triple("agent_skill_use", "选用技能并读取其执行指南", "{\"id\":{\"type\":\"string\"}}"),
            Triple("agent_skill_read", "读取技能正文并作为当前任务的执行指导", "{\"id\":{\"type\":\"string\"}}"),
            Triple("agent_skill_save", "创建或更新自定义技能；更新时传 ID", "{\"id\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"description\":{\"type\":\"string\"},\"instructions\":{\"type\":\"string\"}}"),
            Triple("agent_skill_delete", "删除自定义技能", "{\"id\":{\"type\":\"string\"}}"),
            Triple("agent_plugin_list", "列出可管理的插件", "{}"),
            Triple(
                "agent_plugin_install",
                "创建或更新插件：必须实际调用并传入完整 package；theme 仅扁平颜色键，tools 每项为对象",
                "{}",
            ),
            Triple("agent_plugin_toggle", "启用或停用插件", "{\"id\":{\"type\":\"string\"},\"enabled\":{\"type\":\"boolean\"}}"),
            Triple("agent_plugin_rollback", "恢复插件更新前版本", "{\"id\":{\"type\":\"string\"}}"),
            Triple("agent_mcp_list", "查看 MCP 服务器和连接状态", "{}"),
            Triple("agent_mcp_connect", "配置并检查 Streamable HTTP MCP 服务器", "{\"id\":{\"type\":\"string\"},\"url\":{\"type\":\"string\"}}")
        )
        return JSONArray().also { array -> specs.forEach { (name, description, properties) ->
            val parameters = if (name == "agent_plugin_install") pluginInstallParameters()
            else JSONObject().put("type", "object").put("properties", JSONObject(properties))
            array.put(JSONObject().put("type", "function").put("function", JSONObject().put("name", name)
                .put("description", description).put("parameters", parameters)))
        } }
    }

    /** agent_plugin_install 的 package Schema；结构对应 NekoAgentPluginStore.validate，正则与颜色键复用其常量。 */
    private fun pluginInstallParameters(): JSONObject {
        val packageSchema = JSONObject(
            """
            {
              "type": "object",
              "additionalProperties": false,
              "required": ["id"],
              "properties": {
                "id": {"type": "string", "description": "插件唯一 ID；不得以 official- 开头"},
                "name": {"type": "string", "description": "显示名；省略时用 id"},
                "version": {"type": "string", "description": "版本号；省略时为 0.0.0"},
                "description": {"type": "string"},
                "theme": {"type": "object", "additionalProperties": false, "description": "可选：只接受宿主支持的扁平颜色键，值为 #RGB/#RRGGBB/#RRGGBBAA", "properties": {}},
                "html": {"type": "string", "description": "可选：插件面板 HTML"},
                "script": {"type": "string", "description": "可选：插件脚本，例如 neko.registerTool(\"count\", (args) => ({length: args.text.length}))；需要联网时声明 webSearch 并用 context.searchWeb(query)"},
                "tools": {
                  "type": "array",
                  "description": "可选：工具对象数组",
                  "items": {
                    "type": "object",
                    "additionalProperties": false,
                    "required": ["name"],
                    "properties": {
                      "name": {"type": "string"},
                      "description": {"type": "string"},
                      "parameters": {"type": "object", "description": "JSON Schema 对象"}
                    }
                  }
                },
                "webSearch": {"type": "boolean", "description": "可选能力：声明后插件脚本可用 context.searchWeb(query)"}
              }
            }
            """.trimIndent(),
        )
        val properties = packageSchema.getJSONObject("properties")
        properties.getJSONObject("id").put("pattern", NekoAgentPluginStore.ID_RE.pattern)
        properties.getJSONObject("tools").getJSONObject("items").getJSONObject("properties")
            .getJSONObject("name").put("pattern", NekoAgentPluginStore.TOOL_RE.pattern)
        val theme = JSONObject()
        NekoAgentPluginStore.THEME_KEYS.forEach {
            theme.put(it, JSONObject().put("type", "string").put("pattern", NekoAgentPluginStore.COLOR_RE.pattern))
        }
        properties.getJSONObject("theme").put("properties", theme)
        return JSONObject().put("type", "object")
            .put("required", JSONArray().put("package"))
            .put("properties", JSONObject().put("package", packageSchema))
    }

    private fun invokeManagement(name: String, args: JSONObject): String? {
        if (!name.startsWith("agent_skill_") && !name.startsWith("agent_plugin_") && !name.startsWith("agent_mcp_")) return null
        return try {
            val id = args.optString("id")
            val result = when (name) {
                "agent_skill_list" -> skillsJson().toString()
                "agent_skill_use" -> {
                    val skill = skillLibrary.list().firstOrNull { it.id == id } ?: error("技能不存在")
                    runOnUi { activeSession()?.skillId = id; saveSessions(); sendState() }
                    "已选用：${skill.title}\n${skill.instructions}"
                }
                "agent_skill_read" -> skillLibrary.list().firstOrNull { it.id == id }?.let { "${it.title}\n${it.instructions}" } ?: error("技能不存在")
                "agent_skill_save" -> {
                    val title = args.getString("title").trim(); val instructions = args.getString("instructions").trim()
                    require(title.isNotEmpty() && instructions.isNotEmpty()) { "标题和正文不能为空" }
                    val skillId = id.ifBlank { skillLibrary.newId() }
                    skillLibrary.save(NekoAgentSkill(skillId, title, args.optString("description"), instructions))
                    "技能已保存：$skillId"
                }
                "agent_skill_delete" -> {
                    val skill = skillLibrary.list().firstOrNull { it.id == id } ?: error("技能不存在")
                    require(!skill.official) { "官方技能不可删除" }; skillLibrary.delete(id)
                    runOnUi { sessions.forEach { if (it.skillId == id) it.skillId = null }; saveSessions() }
                    "技能已删除"
                }
                "agent_plugin_list" -> pluginsJson().toString()
                "agent_plugin_install" -> args.getJSONObject("package").toString().byteInputStream().use { input -> "插件已安装：${runPluginTransaction { pluginStore.prepare(input) }.id}" }
                "agent_plugin_toggle" -> {
                    if (officialPlugins.any { it.first == id }) {
                        val enabled = args.getBoolean("enabled")
                        officialPluginPrefs.edit().putBoolean(id, enabled).apply()
                        providerChanged(id, enabled)
                    }
                    else withPluginMutation { require(pluginStore.list().any { it.id == id }) { "插件不存在" }; pluginStore.setEnabled(id, args.getBoolean("enabled")) }
                    broadcastPluginState()
                    "插件状态已更新"
                }
                "agent_plugin_rollback" -> "已恢复插件：${runPluginTransaction { pluginStore.prepareRollback(id) }.name}"
                "agent_mcp_list" -> mcp.servers().toString()
                "agent_mcp_connect" -> { mcp.save(id, args.getString("url")); mcp.connect(id) }
                else -> return null
            }
            sendState(); result
        } catch (error: Exception) { "操作失败：${error.message}" }
    }

    /** 引擎扩展工具：把插件本地工具调用转发到页面，并等待 plugin-result。 */
    private inner class NekoExtensionTools(private val webSource: NekoWebAppSource? = null) : AgentEngine.ExtensionTools {
        override fun nativeEnabled(name: String): Boolean = this@NekoAgentPanel.nativeEnabled(name)
        override fun definitions(): JSONArray = buildPluginToolDefinitions().also { all ->
            val extra = managementDefinitions(); for (i in 0 until extra.length()) all.put(extra.get(i))
            val remote = mcp.definitions(); for (i in 0 until remote.length()) all.put(remote.get(i))
            val properties = JSONObject()
                .put("action", JSONObject().put("type", "string")
                    .put("enum", JSONArray().put("observe").put("reload").put("click").put("type").put("scroll")))
                .put("selector", JSONObject().put("type", "string").put("description", "click/type 的 CSS 选择器"))
                .put("value", JSONObject().put("type", "string").put("description", "type 内容或 scroll 距离"))
                .put("x", JSONObject().put("type", "integer").put("description", "scroll 水平位移"))
                .put("y", JSONObject().put("type", "integer").put("description", "scroll 垂直位移"))
            val parameters = JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray().put("action"))
            if (officialPluginPrefs.getBoolean("official-desktop", true)) {
                all.put(JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", "web_app_action")
                    .put("description", "操作用户分享给当前会话的网页或 Web 应用：读取页面、刷新、点击、输入或滚动。")
                    .put("parameters", parameters)))
            }
        }

        override fun invoke(name: String, args: JSONObject): String? {
            if (name == "web_app_action") return if (officialPluginPrefs.getBoolean("official-desktop", true)) {
                runWebAppAction(webSource, args)
            } else JSONObject().put("ok", false).put("error", "所属官方插件已停用").toString()
            invokeManagement(name, args)?.let { return it }
            mcp.invoke(name, args)?.let { return it }
            val read = pluginExecutionGate.readLock()
            while (true) {
                val target = resolvePluginTool(name) ?: return null
                pendingPluginSyncs[target.first]?.done?.get(PLUGIN_SYNC_WAIT_MS, TimeUnit.MILLISECONDS)
                read.lockInterruptibly()
                if (pendingPluginSyncs[target.first] == null) break
                read.unlock()
            }
            try {
                val target = resolvePluginTool(name) ?: return "插件更新后不再提供工具 $name"
                if (!portReady || disposed) return "插件宿主页面尚未就绪，无法调用 ${target.second}"
                val callId = UUID.randomUUID().toString()
                val future = CompletableFuture<String>()
                pendingPluginCalls[callId] = PendingPluginCall(target.first, future)
                postEvent(
                    JSONObject()
                        .put("event", "plugin-call")
                        .put("callId", callId)
                        .put("pluginId", target.first)
                        .put("name", target.second)
                        .put("arguments", args),
                )
                return try {
                    future.get(PLUGIN_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                } catch (cancelled: CancellationException) {
                    "插件调用已取消：Agent 已停止"
                } catch (timeout: java.util.concurrent.TimeoutException) {
                    "插件调用超时（${PLUGIN_CALL_TIMEOUT_MS / 1000}s）：${target.second}"
                } catch (error: Exception) {
                    "插件调用失败：${error.message}"
                } finally {
                    pendingPluginCalls.remove(callId)
                }
            } finally { read.unlock() }
        }
    }

    private fun runWebAppAction(source: NekoWebAppSource?, args: JSONObject): String {
        fun failure(message: String) = JSONObject().put("ok", false).put("error", message).toString()
        if (source == null) return failure("当前会话没有绑定网页，请先从浏览器或 Web 应用发送到 hegimi")
        val action = args.optString("action")
        if (action !in setOf("observe", "reload", "click", "type", "scroll")) return failure("不支持的 Web 应用操作")
        if (disposed) return failure("Agent 窗口已关闭")
        val response = CompletableFuture<JSONObject>()
        runOnUi {
            if (disposed) {
                response.complete(JSONObject().put("ok", false).put("error", "Agent 窗口已关闭"))
                return@runOnUi
            }
            try {
                onWebAppAction(source.windowId, source.instanceId, action, args) { result -> response.complete(result) }
            } catch (error: Exception) {
                response.complete(JSONObject().put("ok", false).put("error", error.message ?: "Web 应用操作失败"))
            }
        }
        return try {
            response.get(WEB_APP_ACTION_TIMEOUT_MS, TimeUnit.MILLISECONDS).toString()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            failure("Web 应用操作已取消")
        } catch (timeout: java.util.concurrent.TimeoutException) {
            failure("Web 应用没有及时返回结果")
        } catch (error: Exception) {
            failure(error.message ?: "Web 应用操作失败")
        }
    }

    /** Match the host's active DPI and font profile without reloading the conversation. */
    fun refreshDisplayProfile() {
        runOnUi {
            // The panel's Activity context already carries the applied profile; use the
            // unwrapped application resources so GlobalUiScale does not scale twice.
            val profile = GlobalUiScale.profile(context.applicationContext)
            val density = profile.densityDpi / 160f
            val zoom = (profile.fontScale * 100).roundToInt().coerceAtLeast(1)
            if (webView.settings.textZoom != zoom) webView.settings.textZoom = zoom
            if (pageReady && webView.width > 0) {
                postEvent(JSONObject().put("event", "display-profile")
                    .put("widthPx", (profile.widthDp * density).roundToInt())
                    .put("heightPx", (profile.heightDp * density).roundToInt())
                    .put("widthDp", profile.widthDp).put("heightDp", profile.heightDp)
                    .put("density", density).put("fontScale", profile.fontScale)
                    .put("reducedMotion", AppMotion.reducedMotion(context)))
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayProfile()
    }

    // ---------------------------------------------------------------------
    // 生命周期
    // ---------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        linuxEnvironment.addSetupListener(linuxStateListener)
        if (portReady) sendState()
    }

    override fun onDetachedFromWindow() {
        linuxEnvironment.removeSetupListener(linuxStateListener)
        super.onDetachedFromWindow()
    }

    /** 窗口真正关闭时由 MainActivity 调用；detach 只解绑监听，不销毁 WebView。 */
    fun dispose() {
        if (disposed) return
        sessions.forEach {
            if (it.busy) workspace.finishTurn(it.id, "Agent 已关闭；后台任务可能继续")
            it.turnToken++; it.turnThread?.let { thread -> thread.interrupt(); chatgptAccount.cancelThread(thread) }; it.turnThread = null; it.busy = false
        }
        disposed = true
        chatgptAccount.removeListener(chatgptListener)
        synchronized(pluginHosts) { pluginHosts.remove(this) }
        pendingDrafts.clear()
        pendingPluginManager = false
        pendingPluginCalls.values.forEach { it.future.cancel(true) }
        pendingPluginCalls.clear()
        linuxEnvironment.removeSetupListener(linuxStateListener)
        closePort()
        runCatching { webView.stopLoading() }
        runCatching { webView.loadUrl("about:blank") }
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        runCatching { webView.destroy() }
        removeAllViews()
    }

    private data class Message(
        val role: String,
        val text: String,
        val toolName: String = "",
        val toolArgs: String = "",
        val attachments: List<NekoAgentImageViews.Attachment> = emptyList(),
    )

    private class Session(
        val id: String,
        var title: String,
        val messages: MutableList<Message> = ArrayList(),
        var skillId: String? = null,
        var profileId: String = "default",
        val parentSessionId: String? = null,
    ) {
        var webAppSource: NekoWebAppSource? = null
        @Volatile var turnToken = 0
        val pendingImages = ArrayList<NekoAgentImageViews.Attachment>()
        var pendingImageLoading = false
        var contextUsage: AgentEngine.ContextUsage? = null
        var usageModel = ""
        var usageSource = ""
        var usageAccountId: String? = null
        var busy = false
        var turnThread: Thread? = null
    }

    /** 关闭 HTTPS 响应流时一并断开连接，避免连接滞留。 */
    private class DisconnectingInputStream(
        private val connection: HttpURLConnection,
        private val delegate: InputStream,
    ) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
        override fun available(): Int = delegate.available()
        override fun close() {
            try {
                delegate.close()
            } finally {
                connection.disconnect()
            }
        }
    }

    private companion object {
        const val OFFICIAL_LINUX_PANEL_ID = "official-linux-panel"
        const val OFFICIAL_ACTIVITY_PANEL_ID = "official-activity-panel"
        const val OFFICIAL_CHATGPT_PANEL_ID = "official-chatgpt-account"
        const val OFFICIAL_EXTENSIONS_PANEL_ID = "official-extensions-panel"
        const val SCHEME = "https"
        const val HOST = "appassets.androidplatform.net"
        const val ORIGIN = "$SCHEME://$HOST"
        const val MAIN_PATH = "/agent/index.html"
        const val PLUGIN_FRAME_PATH = "/agent/plugin-frame.html"
        const val MAIN_PAGE = "$ORIGIN$MAIN_PATH"
        const val PLUGIN_CALL_TIMEOUT_MS = 60_000L
        const val PLUGIN_STAGE_TIMEOUT_MS = 25_000L
        const val PLUGIN_SYNC_WAIT_MS = 90_000L
        const val WEB_APP_ACTION_TIMEOUT_MS = 30_000L
        val pluginMutationLock = java.util.concurrent.locks.ReentrantLock(true)
        val pluginExecutionGate = java.util.concurrent.locks.ReentrantReadWriteLock(true)
        val pluginHosts = LinkedHashSet<NekoAgentPanel>()
        const val MAX_REDIRECTS = 5

        /** 只服务打包页面自身需要的资源，路径逐一对应 assets。 */
        val ASSET_WHITELIST = mapOf(
            "/agent/index.html" to "neko-agent/index.html",
            "/agent/agent.css" to "neko-agent/agent.css",
            "/agent/agent.js" to "neko-agent/agent.js",
            "/agent/agent-motion.js" to "neko-agent/agent-motion.js",
            "/agent/agent-profiles.js" to "neko-agent/agent-profiles.js",
            "/agent/agent-profiles.css" to "neko-agent/agent-profiles.css",
            "/agent/agent-workspace.js" to "neko-agent/agent-workspace.js",
            "/agent/agent-workspace.css" to "neko-agent/agent-workspace.css",
            "/agent/agent-settings.js" to "neko-agent/agent-settings.js",
            "/agent/official-model-provider.js" to "neko-agent/official-model-provider.js",
            "/agent/official-commands.js" to "neko-agent/official-commands.js",
            "/agent/official-session-tools.js" to "neko-agent/official-session-tools.js",
            "/agent/agent-settings.css" to "neko-agent/agent-settings.css",
            "/agent/plugin-frame.html" to "neko-agent/plugin-frame.html",
            "/agent/plugin-frame.js" to "neko-agent/plugin-frame.js",
            "/agent/InterVariable.ttf" to "dms/InterVariable.ttf",
            "/agent/dms/InterVariable.ttf" to "dms/InterVariable.ttf",
        )
        val MIME_TYPES = mapOf(
            "/agent/index.html" to "text/html",
            "/agent/agent.css" to "text/css",
            "/agent/agent.js" to "application/javascript",
            "/agent/agent-motion.js" to "application/javascript",
            "/agent/agent-profiles.js" to "application/javascript",
            "/agent/agent-profiles.css" to "text/css",
            "/agent/agent-workspace.js" to "application/javascript",
            "/agent/agent-workspace.css" to "text/css",
            "/agent/agent-settings.js" to "application/javascript",
            "/agent/official-model-provider.js" to "application/javascript",
            "/agent/official-commands.js" to "application/javascript",
            "/agent/official-session-tools.js" to "application/javascript",
            "/agent/agent-settings.css" to "text/css",
            "/agent/plugin-frame.html" to "text/html",
            "/agent/plugin-frame.js" to "application/javascript",
            "/agent/InterVariable.ttf" to "font/ttf",
            "/agent/dms/InterVariable.ttf" to "font/ttf",
        )
        val ENCODINGS = mapOf<String, String?>(
            "/agent/index.html" to "utf-8",
            "/agent/agent.css" to "utf-8",
            "/agent/agent.js" to "utf-8",
            "/agent/agent-motion.js" to "utf-8",
            "/agent/agent-profiles.js" to "utf-8",
            "/agent/agent-profiles.css" to "utf-8",
            "/agent/agent-workspace.js" to "utf-8",
            "/agent/agent-workspace.css" to "utf-8",
            "/agent/agent-settings.js" to "utf-8",
            "/agent/official-model-provider.js" to "utf-8",
            "/agent/official-commands.js" to "utf-8",
            "/agent/official-session-tools.js" to "utf-8",
            "/agent/agent-settings.css" to "utf-8",
            "/agent/plugin-frame.html" to "utf-8",
            "/agent/plugin-frame.js" to "utf-8",
            "/agent/InterVariable.ttf" to null,
            "/agent/dms/InterVariable.ttf" to null,
        )
    }
}
