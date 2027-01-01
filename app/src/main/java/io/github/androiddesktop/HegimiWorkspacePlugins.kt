package io.github.androiddesktop

import android.content.Context
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserTabTransfer
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun MainActivity.DesktopHost.createDesktopBrowser(
    id: Int,
    initialTab: BrowserTabTransfer?,
    share: (NekoWebAppSource) -> Result<Unit>,
    manage: () -> Result<Unit>,
    invalidate: (Int, String) -> Unit,
    close: () -> Unit,
): AndroidDesktopBrowserPanel = with(hostActivity) {
    AndroidDesktopBrowserPanel(
        context = this,
        dialogHost = this,
        windowId = id,
        onSendToAgent = share,
        onManagePlugins = manage,
        onPluginSearch = ::searchWebForPlugin,
        onSourceInvalidated = invalidate,
        onOpenDownloadedFile = { file -> fileApplicationRouter.open(file.uri, file.fileName, file.mimeType) },
        initialTab = initialTab,
        onDetachTab = { snapshot ->
            addWindow(
                requestedApp = browserApp(),
                mode = DisplayMode.PlaceholderSurface,
                note = "浏览器标签拖出窗口",
                allowDuplicate = true,
                browserInitialTab = snapshot,
                launchOriginRect = launchOriginInRoot(snapshot.launchOriginRect),
            )
        },
        onOpenNewWindow = {
            addWindow(
                requestedApp = browserApp(),
                mode = DisplayMode.PlaceholderSurface,
                note = "浏览器新窗口",
                allowDuplicate = true,
            )
        },
        onCloseWindow = close,
        onStatus = { message -> updateConsole(message) },
    )
}

/** Only the platform window factory gets a native content view. No web page gets the Agent port. */
fun interface HegimiBrowserFactory {
    fun create(close: () -> Unit, share: (NekoWebAppSource) -> Result<Unit>,
        manage: () -> Result<Unit>, invalidate: (Int, String) -> Unit): AndroidDesktopBrowserPanel
}

internal class HegimiWorkspacePlugins(
    private val host: FrameLayout,
    private val workspace: NekoAgentWorkspace,
    private val projectRead: (String, Uri, Int) -> JSONObject,
    private val pick: ((Uri?, String?) -> Unit) -> Unit,
    private val factory: HegimiBrowserFactory?,
    private val share: (NekoWebAppSource) -> Result<Unit>,
    private val manage: () -> Result<Unit>,
    private val invalidate: (Int, String) -> Unit,
    private val activeSession: () -> String,
    private val emit: (JSONObject) -> Unit,
    private val update: () -> Unit,
    private val notice: (String, Boolean) -> Unit,
) {
    private val prefs = host.context.applicationContext.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
    private val files = HegimiFilePreviewPlugin(host.context)
    private val snapshots = NekoAgentImageViews(host.context)
    private var session = ""
    private var readJob: Thread? = null
    private var retired = false
    var browser: AndroidDesktopBrowserPanel? = null
        private set
    private var keyboardHeight = 0

    init {
        // WebView before M139 does not shrink its visual viewport when the IME appears.
        // Match the document picker and subtract only the part over this desktop window.
        ViewCompat.setOnApplyWindowInsetsListener(host) { _, insets ->
            val ime = WindowInsetsCompat.Type.ime()
            keyboardHeight = insets.getInsets(ime).bottom
            updateKeyboardOverlap()
            WindowInsetsCompat.Builder(insets)
                .setInsets(ime, Insets.NONE)
                .setVisible(ime, false)
                .build()
        }
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateKeyboardOverlap() }
    }

    private fun updateKeyboardOverlap() {
        if (keyboardHeight == 0 && host.paddingBottom == 0) return
        val root = host.rootView
        val rootOrigin = IntArray(2).also(root::getLocationOnScreen)
        val panelOrigin = IntArray(2).also(host::getLocationOnScreen)
        val keyboardTop = rootOrigin[1] + root.height - keyboardHeight
        val overlap = if (keyboardHeight == 0) 0
            else (panelOrigin[1] + host.height - keyboardTop).coerceIn(0, host.height)
        if (host.paddingBottom != overlap) host.setPadding(0, 0, 0, overlap)
    }

    fun enabled(id: String) = prefs.getBoolean(id, true)

    fun state(id: String): JSONObject {
        if (session != id) {
            releaseBrowser()
            cancelRead()
            session = id
        }
        val state = workspace.state(id)
        if (!enabled(NOTES)) state.put("notes", JSONArray())
        val items = state.getJSONArray("artifacts")
        for (i in items.length() - 1 downTo 0) {
            val item = items.getJSONObject(i)
            if ((item.optString("kind") == "file" && !enabled(FILES)) ||
                (item.optBoolean("snapshot") && !enabled(BROWSER))) items.remove(i)
        }
        return state
    }

    fun sync() {
        if (!enabled(FILES)) cancelRead()
        if (!enabled(BROWSER)) releaseBrowser()
    }

    private fun live(id: String, plugin: String) = !retired && activeSession() == id && enabled(plugin)

    fun handle(message: JSONObject) {
        val id = message.optString("sessionId")
        val plugin = message.optString("plugin")
        if (!live(id, plugin)) return
        val ref = message.optString("artifactId")
        val op = message.optString("operation")
        when (plugin) {
            FILES -> when (op) {
                "pick" -> pick { uri, name ->
                    if (uri != null && name != null && live(id, FILES)) openSelection(id,uri,name)
                }
                "read" -> {
                    val (uri, title) = workspace.document(id, ref) ?: return notice("文件不属于此会话。", true)
                    read(id, uri, title, message.optInt("page"), false)
                }
            }
            BROWSER -> when (op) {
                "layout" -> position(message)
                "hide" -> hideBrowser()
                "frame" -> mirrorBrowser(id)
                "capture" -> if (enabled(NOTES)) capture(id)
                "share" -> browser?.shareActivePage { error -> if (error != null) notice(error, true) }
                "snapshot" -> if (workspace.hasSnapshot(id, ref)) readSnapshot(id, ref)
                "navigate" -> {
                    val uri = Uri.parse(message.optString("url"))
                    if (uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank())
                        ensureBrowser()?.openUrlInNewTab(uri.toString())
                }
            }
        }
    }

    fun openSelection(id:String,uri:Uri,title:String) {
        if(!live(id,FILES))return
        if (io.github.androiddesktop.browser.BrowserLocalPage.matches(title)) {
            showPage(id,uri.toString())
        } else read(id,uri,title,0,true)
    }

    fun showPage(id:String,address:String) {
        if(!live(id,FILES)) return
        if(!enabled(BROWSER))return notice("请先启用浏览器插件",true)
        val panel=ensureBrowser() ?: return notice("当前窗口没有浏览器",true)
        panel.openUrlInNewTab(address)
        emit(JSONObject().put("event","workspace-page-open").put("sessionId",id))
    }

    private fun read(id: String, uri: Uri, title: String, page: Int, show: Boolean) {
        cancelRead()
        val job = Thread({
            val current = Thread.currentThread()
            val result = runCatching {
                if (uri.scheme == HegimiFileTools.SCHEME) projectRead(id, uri, page)
                else files.read(uri, title, page)
            }
            host.post {
                if (readJob !== current || !live(id, FILES)) return@post
                readJob = null
                result.onSuccess { preview ->
                    val ref = workspace.document(id, uri, preview.getString("title"), preview.getString("kind"), preview.getInt("pages"))
                    if (show || preview.optString("kind")=="html") update()
                    if (preview.optString("kind")=="html")return@onSuccess showPage(id,preview.getString("address"))
                    emit(preview.put("event", "workspace-file").put("sessionId", id).put("artifactId", ref).put("show", show))
                }.onFailure { error ->
                    val text = if (error is IllegalArgumentException) error.message.orEmpty()
                        else "无法读取文件，请检查读取权限或重新选择。"
                    emit(JSONObject().put("event", "workspace-file").put("sessionId", id).put("error", text))
                    notice(text, true)
                }
            }
        }, "hegimi-document")
        readJob = job
        job.start()
    }

    private fun cancelRead() {
        readJob?.interrupt()
        readJob = null
    }

    fun ensureBrowser(): AndroidDesktopBrowserPanel? {
        browser?.let { return it }
        val create = factory ?: return null
        val id = session
        val panel = create.create({
            releaseBrowser()
            emit(JSONObject().put("event", "workspace-browser-closed").put("sessionId", id))
        }, { source ->
            if (live(id, BROWSER)) share(source) else Result.failure(IllegalStateException("浏览器已关闭"))
        }, manage, invalidate)
        browser = panel
        host.addView(panel, FrameLayout.LayoutParams(1, 1))
        return panel
    }

    private fun position(message: JSONObject) {
        val rect = message.getJSONObject("rect")
        val viewportHeight = (host.height - host.paddingBottom).coerceAtLeast(0)
        val left = (rect.getDouble("x") * host.width).roundToInt().coerceIn(0, host.width)
        val top = (rect.getDouble("y") * viewportHeight).roundToInt().coerceIn(0, viewportHeight)
        val width = (rect.getDouble("w") * host.width).roundToInt().coerceIn(0, host.width - left)
        val height = (rect.getDouble("h") * viewportHeight).roundToInt().coerceIn(0, viewportHeight - top)
        if (width == 0 || height == 0) return hideBrowser()
        val view = ensureBrowser() ?: return notice("宿主无法打开浏览器。", true)
        val layout = view.layoutParams as FrameLayout.LayoutParams
        layout.leftMargin = left
        layout.topMargin = top
        layout.width = width
        layout.height = height
        view.layoutParams = layout
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
            view.setForeground(true)
        }
    }

    fun hideBrowser() {
        browser?.let {
            it.visibility = View.GONE
            it.setForeground(false)
        }
    }

    private fun mirrorBrowser(id: String) {
        val panel = browser?.takeIf { it.isShown } ?: return notice("浏览器尚未显示", true)
        val page = panel.agentWorkspacePage()
        val event = JSONObject().put("event", "workspace-browser-frame").put("sessionId", id).put("title", page.first)
        panel.captureAgentPreview({ ready -> DesktopWindowAutomation.captureLocal(panel, ready) }) { frame ->
            if (frame == null) {
                if (live(id, BROWSER)) emit(event.put("error", "未能读取网页，请稍后重试"))
                return@captureAgentPreview
            }
            kotlin.concurrent.thread(name = "hegimi-browser-frame") {
                try {
                    val out = java.io.ByteArrayOutputStream()
                    check(frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 84, out)) { "网页画面编码失败" }
                    event.put("image", "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP))
                } catch (error: Exception) {
                    event.put("error", error.message ?: "无法读取网页")
                } finally {
                    frame.recycle()
                    host.post {
                        if (browser === panel && live(id, BROWSER) && panel.agentWorkspacePage() == page) emit(event)
                    }
                }
            }
        }
    }

    private fun capture(id: String) {
        val panel = browser?.takeIf { it.isShown } ?: return
        val (title, url) = panel.agentWorkspacePage()
        panel.captureAgentPreview({ ready -> DesktopWindowAutomation.captureLocal(panel, ready) }) { frame ->
            if (browser !== panel || !live(id, BROWSER) || !enabled(NOTES) || panel.agentWorkspacePage().second != url) {
                frame?.recycle()
                return@captureAgentPreview
            }
            if (frame == null) return@captureAgentPreview notice("当前网页没有可批注的画面。", true)
            Thread({
                val result = runCatching { snapshots.saveSnapshot(id, frame) }
                host.post {
                    if (!live(id, BROWSER) || !enabled(NOTES)) return@post
                    result.onSuccess { ref ->
                        val safeUrl = if (url.startsWith("https://") || url.startsWith("http://"))
                            Uri.parse(url).buildUpon().clearQuery().fragment(null).build().toString() else ""
                        workspace.page(id, ref, title, safeUrl)
                        update()
                        readSnapshot(id, ref, true)
                    }.onFailure { notice("无法保存网页批注图，请检查会话图片空间。", true) }
                }
            }, "hegimi-page-capture").start()
        }
    }

    private fun readSnapshot(id: String, ref: String, show: Boolean = false) {
        Thread({
            val result = runCatching { snapshots.readSnapshot(id, ref) }
            host.post {
                if (!live(id, BROWSER)) return@post
                result.onSuccess { image ->
                    emit(JSONObject().put("event", "workspace-file").put("sessionId", id).put("artifactId", ref)
                        .put("show", show).put("kind", "image").put("image", image).put("annotate", show))
                }.onFailure { notice("无法读取网页批注图。", true) }
            }
        }, "hegimi-page-preview").start()
    }

    fun remove(id: String) {
        if (session == id) {
            releaseBrowser()
            cancelRead()
        }
        workspace.removeSession(id)
    }

    private fun releaseBrowser() {
        val view = browser ?: return
        browser = null
        host.removeView(view)
        view.dispose()
    }

    fun dispose() {
        retired = true
        cancelRead()
        releaseBrowser()
    }

    companion object {
        const val BROWSER = "official-browser"
        const val FILES = "official-files"
        const val NOTES = "official-annotations"
        const val GOALS = "official-goals"
        val plugins = listOf(
            Triple(BROWSER, "侧栏浏览器", "浏览多标签网页，选取内容放入当前对话"),
            Triple(FILES, "文件预览", "在本地查看文档、代码、图片和 PDF"),
            Triple(NOTES, "批注", "标记网页、文件或应用画面，引用选中的内容"),
            Triple(GOALS, "目标与计划", "管理当前会话的目标，允许 Agent 更新计划步骤"),
        )
    }
}
