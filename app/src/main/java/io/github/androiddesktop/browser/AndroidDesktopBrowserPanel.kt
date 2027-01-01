package io.github.androiddesktop.browser

import io.github.androiddesktop.focusColumn
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Message
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.text.TextWatcher
import android.text.Editable
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout

import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.ConcaveTagDrawable
import io.github.androiddesktop.DesktopShape
import io.github.androiddesktop.MotionTokens
import io.github.androiddesktop.UiDpiUpdater
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.KotlinDesignActionMenu
import io.github.androiddesktop.NekoSharedPlugins
import io.github.androiddesktop.NekoWebAppSource
import io.github.androiddesktop.WebAppAutomation
import io.github.androiddesktop.WebAppShellHost
import io.github.androiddesktop.WebPageSelection

import io.github.androiddesktop.R
import io.github.androiddesktop.ShellCommandResult
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Androiddesktop browser: trusted HTML controls with separately hosted page WebViews.
 *
 * Each [BrowserTab] owns one system WebView. A detached tab transfers its live WebView to another
 * panel in the same Activity. The receiving panel owns its callbacks and eventual destruction.
 */
class AndroidDesktopBrowserPanel(
    context: Context,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onOpenDownloadedFile: (BrowserDownloadFile) -> Unit,
    initialTab: BrowserTabTransfer? = null,
    private val onDetachTab: (BrowserTabTransfer) -> Unit,
    private val onOpenNewWindow: () -> Unit,
    private val onCloseWindow: () -> Unit,
    private val onStatus: (String) -> Unit = {},
    private val windowId: Int = -1,
    private val onSendToAgent: (NekoWebAppSource) -> Result<Unit> = { Result.failure(IllegalStateException("hegimi 未连接")) },
    private val onManagePlugins: () -> Result<Unit> = { Result.failure(IllegalStateException("插件管理不可用")) },
    private val onPluginSearch: (String, (Result<JSONObject>) -> Unit) -> Unit = { _, done -> done(Result.failure(IllegalStateException("网页搜索不可用"))) },
    private val onSourceInvalidated: (Int, String) -> Unit = { _, _ -> },
    /** 需求 08：拖到第三方浏览器窗口时的宿主投送能力；未接线时退回全屏 ACTION_VIEW。 */
    private val desktopDropHost: BrowserTabDropHost? = null,
) : LinearLayout(context), BuiltinDisplayTarget {
    private var phone = GlobalUiScale.mode(context) == DesktopDisplayMode.Android

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        refreshShellProfile(mode)
        val next = mode == DesktopDisplayMode.Android
        if (next == phone) return
        phone = next
        publishBrowserState()
    }

    private fun refreshShellProfile(mode: DesktopDisplayMode) {
        val profile = GlobalUiScale.profile(context.applicationContext, mode)
        updateDisplayProfile(profile)
    }

    internal fun updateDisplayProfile(profile: GlobalUiScale.Profile) {
        shell.applyDisplayProfile(profile, GlobalUiScale.viewportWidthCss(profile, shell.view.width))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshShellProfile(if (phone) DesktopDisplayMode.Android else DesktopDisplayMode.Desktop)
    }

    override fun handleMobileBack(): Boolean {
        if (findBar.visibility == VISIBLE) {
            closeFind()
            return true
        }
        if (toolPanel == null && activeTab?.isHome != false) return false
        goBack()
        return true
    }

        private data class SearchEngine(
        val id: Int,
        val title: String,
        val shortLabel: String,
        val homeHint: String,
    )


    private data class BrowserTab(
        val id: Long,
        val webView: WebView,
        val homeView: HomeView,
        var title: String = "新标签页",
        var url: String = "",
        var isHome: Boolean = true,
        var favicon: Bitmap? = null,
        var instanceId: String = UUID.randomUUID().toString(),
        var origin: String? = null,
        var document: BrowserDocumentView? = null,
        var pageRevision: Long = 0,
        val agentResults: MutableList<JSONObject> = mutableListOf(),
    ) {
        private var encodedSource: Bitmap? = null
        private var encodedIcon = ""

        fun iconData(): String {
            val source = favicon ?: return ""
            if (encodedSource !== source) {
                val icon = Bitmap.createScaledBitmap(source, 32, 32, true)
                val stream = java.io.ByteArrayOutputStream()
                if (!icon.compress(Bitmap.CompressFormat.PNG, 100, stream)) return ""
                encodedIcon = "data:image/png;base64," +
                    android.util.Base64.encodeToString(stream.toByteArray(), android.util.Base64.NO_WRAP)
                encodedSource = source
            }
            return encodedIcon
        }
    }

    /**
     * The native new-tab page. It is a real view subtree, not a snapshot: when a tab moves to
     * another window the same instance is re-parented and its listeners are rebound to the
     * receiving panel, so unsubmitted query text, selection and caret survive the transfer.
     */
    internal class HomeView(
        val root: View,
        val search: EditText,
        val engineButton: MaterialButton,
        val engineTitle: TextView,
        val quickLinks: List<Pair<MaterialButton, String>>,
    ) {
        fun bind(host: AndroidDesktopBrowserPanel) {
            search.setOnEditorActionListener { _, actionId, event ->
                val go = actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (go) host.navigateFromInput(search.text?.toString().orEmpty())
                go
            }
            engineButton.setOnClickListener { host.showSearchEngineMenu(engineButton) }
            quickLinks.forEach { (button, url) -> button.setOnClickListener { host.navigate(url) } }
        }
    }

        private val prefs = context.getSharedPreferences("androiddesktop.browser", Context.MODE_PRIVATE)
    private val searchEngines = (0 until DesktopCoreNative.browserSearchEngineCount()).map { engineId ->
        SearchEngine(
            id = engineId,
            title = DesktopCoreNative.browserSearchEngineTitleNative(engineId),
            shortLabel = DesktopCoreNative.browserSearchEngineShortLabelNative(engineId),
            homeHint = DesktopCoreNative.browserSearchEngineHomeHintNative(engineId),
        )
    }
    private var searchEngine = searchEngines.single { it.id == prefs.getInt("search_engine_id", 0) }


    private var tabSequence = 1L
    private val tabDrag = io.github.androiddesktop.TabWindowDrag(this)
    private val tabs = mutableListOf<BrowserTab>()
    private val dropHighlight by lazy { BrowserDropHighlight(context) }
    private var hoverDropHit: BrowserDropHit? = null
    private var activeTab: BrowserTab? = null
    private var windowForeground = true
    private var disposed = false
    private var toolPanel: View? = null
    private val findInput = EditText(context).apply {
        setSingleLine(true); hint = "在页面中查找"; textSize = 13f
        setTextColor(Material3Tokens.OnSurface)
        contentDescription = "browser-find-query"
    }
    private val findCount = TextView(context).apply { setTextColor(Material3Tokens.OnSurfaceVariant) }
    private val findBar = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerHigh)
        addView(findInput, LayoutParams(0, dp(48), 1f))
        addView(findCount, LayoutParams(dp(52), dp(48)))
        addView(compactIconButton(R.drawable.ic_browser_back_24, 48, "上一个匹配").apply {
            setOnClickListener { activeTab?.webView?.findNext(false) }
        }, LayoutParams(dp(48), dp(48)))
        addView(compactIconButton(R.drawable.ic_browser_forward_24, 48, "下一个匹配").apply {
            setOnClickListener { activeTab?.webView?.findNext(true) }
        }, LayoutParams(dp(48), dp(48)))
        addView(compactIconButton(R.drawable.ic_browser_close_24, 48, "关闭查找").apply {
            setOnClickListener { closeFind() }
        }, LayoutParams(dp(48), dp(48)))
        visibility = GONE
    }
    private data class TabChip(val view: View, val title: TextView, val icon: ImageView, var selected: Boolean? = null)
    private val tabChips = linkedMapOf<Long, TabChip>()
    private val addTabButton by lazy {
        compactIconButton(R.drawable.ic_browser_add_24, 48, context.getString(R.string.browser_add_tab)).apply {
            iconSize = dp(18)
            setOnClickListener { openTab() }
        }
    }

    private val tabRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        clipChildren = false
        clipToPadding = false
        addView(tabRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }
    private val toolbar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(8))
    }
    private val webHost = FrameLayout(context).apply {
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
    }
    private val browserSurface = FrameLayout(context)
    private val shell = WebAppShellHost(context, ::handleShellAction, "browser.html") {
        displayedInstance = ""
        publishBrowserState()
    }
    private var requestedShellHeight = 112
    private var showBookmarksBar = prefs.getBoolean("show_bookmarks_bar", true)

    private fun toggleBookmarksBar() {
        showBookmarksBar = !showBookmarksBar
        prefs.edit().putBoolean("show_bookmarks_bar", showBookmarksBar).apply()
        publishBrowserState()
    }
    private var requestedViewportWidth = 0.0
    private var drawerOpen = false
    private var displayedInstance = ""
    private val pluginChangeListener: () -> Unit = {
        post { if (!disposed) shell.sendEvent("plugins.changed", JSONObject()) }
    }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        progressBackgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 90))
        visibility = GONE
    }
    private val addressInput = EditText(context).apply {
        setSingleLine(true)
        textSize = 13.5f
        setTextColor(Material3Tokens.OnSurface)
        setHintTextColor(Material3Tokens.OnSurfaceVariant)
        hint = searchEngine.homeHint
        background = null
        imeOptions = EditorInfo.IME_ACTION_GO
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        setPadding(dp(6), 0, dp(8), 0)
                setSelectAllOnFocus(false)
    }
        private val engineButton = compactButton(searchEngine.shortLabel, 48).apply {
        contentDescription = "切换搜索引擎"
        setOnClickListener { showSearchEngineMenu(this) }
    }
    private val addressBox = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP))
        addView(engineButton, LayoutParams(dp(48), dp(48)))
        addView(addressInput, LayoutParams(0, dp(48), 1f))
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)

        buildToolbar()
        addView(browserSurface, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        browserSurface.addView(webHost, FrameLayout.LayoutParams(-1, -1))
        browserSurface.addView(shell.view, FrameLayout.LayoutParams(-1, dp(requestedShellHeight)))
        shell.view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        shell.view.elevation = dp(2).toFloat()
        shell.view.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) resizeShell(requestedShellHeight)
        }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resizeShell(requestedShellHeight) }
        NekoSharedPlugins.addChangeListener(pluginChangeListener)
        shell.bindSelection { activeTab?.let(::selectionFor) }
        refreshShellProfile(if (phone) DesktopDisplayMode.Android else DesktopDisplayMode.Desktop)
        shell.start()

        addressInput.setOnEditorActionListener { _, actionId, event ->
            val go = actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (go) navigateFromInput(addressInput.text?.toString().orEmpty())
            go
        }
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) { activeTab?.webView?.findAllAsync(s.toString()) }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        addressInput.setOnFocusChangeListener { _, focused ->
            if (focused) addressInput.post { addressInput.selectAll() }
        }

        val tab = createTab(showHome = initialTab?.isHome ?: true, activate = true, transfer = initialTab)
        if (!tab.isHome) tab.origin = originOf(tab.url)
        renderTabs()
        showTab(tab)
    }

    private lateinit var navBack: MaterialButton
    private lateinit var navForward: MaterialButton
    private lateinit var navReload: MaterialButton
    private lateinit var navHome: MaterialButton
    private lateinit var navMenu: MaterialButton
    private var compactToolbar = false

    private fun buildToolbar() {
        navBack = compactIconButton(R.drawable.ic_browser_back_24, 48, "后退").apply {
            setOnClickListener { goBack() }
        }
        navForward = compactIconButton(R.drawable.ic_browser_forward_24, 48, "前进").apply {
            setOnClickListener { activeTab?.webView?.takeIf { !activeTab!!.isHome && it.canGoForward() }?.goForward() }
        }
        navReload = compactIconButton(R.drawable.ic_browser_refresh_24, 48, "刷新").apply {
            setOnClickListener {
                activeTab?.let { tab ->
                    if (tab.isHome) showHome(tab) else reloadTab(tab)
                }
            }
        }
        navHome = compactIconButton(R.drawable.ic_browser_home_24, 48, "主页").apply {
            setOnClickListener { activeTab?.let(::showHome) }
        }
        navMenu = compactIconButton(R.drawable.ic_browser_more_24, 48, "浏览器菜单").apply {
            setOnClickListener { showBrowserMenu(this) }
        }

        toolbar.addView(addressBox, LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        toolbar.addView(navMenu, LayoutParams(dp(48), dp(48)))
        toolbar.addView(navBack, 0, LayoutParams(dp(48), dp(48)))
        toolbar.addView(navForward, 1, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
        toolbar.addView(navReload, 2, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
        toolbar.addView(navHome, 3, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
    }

    /**
     * Keeps every navigation action reachable in constrained windows. The full row shows the
     * four actions inline; a narrow or short window folds them into the existing overflow menu,
     * which always keeps a single-line address field and the web area visible.
     */
    private fun applyToolbarLayout(compact: Boolean) {
        if (compactToolbar == compact && toolbar.childCount > 1) return
        compactToolbar = compact
        listOf(navBack, navForward, navReload, navHome).forEach(toolbar::removeView)
        if (!compact) {
            toolbar.addView(navBack, 0, LayoutParams(dp(48), dp(48)))
            toolbar.addView(navForward, 1, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
            toolbar.addView(navReload, 2, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
            toolbar.addView(navHome, 3, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
            toolbar.setPadding(dp(8), dp(6), dp(8), dp(8))
            (toolbar.layoutParams as? LayoutParams)?.height = dp(60)
            (tabScroll.layoutParams as? LayoutParams)?.height = dp(54)
        } else {
            toolbar.setPadding(dp(6), dp(4), dp(6), dp(4))
            (toolbar.layoutParams as? LayoutParams)?.height = dp(56)
            (tabScroll.layoutParams as? LayoutParams)?.height = dp(46)
        }
        toolbar.requestLayout()
        tabScroll.requestLayout()
    }

    private fun updateToolbarForSize() {
        if (width <= 0 || height <= 0) return
        applyToolbarLayout(compact = width < dp(430) || height < dp(210))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateToolbarForSize()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTab(showHome: Boolean, activate: Boolean, transfer: BrowserTabTransfer? = null): BrowserTab {
        val webView = transfer?.webView ?: WebView(context).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                
                loadsImagesAutomatically = true
                useWideViewPort = true
                loadWithOverviewMode = false
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
            }
        }
        val tab = BrowserTab(
            id = tabSequence++,
            webView = webView,
            homeView = transfer?.homeView ?: createNativeHomeView(),
            title = transfer?.title ?: context.getString(R.string.browser_new_tab),
            url = transfer?.url.orEmpty(),
            isHome = showHome,
            favicon = transfer?.favicon,
        )
        tab.homeView.bind(this)
        tabs += tab
        bindTab(tab)
        if (activate) activeTab = tab
        return tab
    }

    private fun bindTab(tab: BrowserTab) {
        tab.webView.apply {
            setFindListener { index, count, done ->
                if (activeTab === tab && done) {
                    findCount.text = if (count == 0) "0/0" else "${index + 1}/$count"
                    shell.sendEvent("browser.findCount", JSONObject().put("text", findCount.text.toString()))
                }
            }
            setDownloadListener { url, userAgent, disposition, mime, _ ->
                if (mime?.substringBefore(';')?.trim().equals("application/pdf", true) && isWeb(url)) {
                    openDocument(tab, url)
                    return@setDownloadListener
                }
                val request = BrowserDownloadRequest(url, userAgent, disposition, mime, CookieManager.getInstance().getCookie(url))
                BrowserDownloads.enqueue(context, request) { result ->
                    if (!disposed) result.onSuccess { onStatus("下载已加入系统任务") }.onFailure { onStatus("下载失败：${it.message}") }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase(Locale.ROOT)
                    if (scheme == "file" || scheme == "content") return true
                    if (scheme == "http" || scheme == "https") {
                        if (!request.isForMainFrame || !isPdf(uri.toString())) return false
                        openDocument(tab, uri.toString())
                        return true
                    }
                    return try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    } catch (_: ActivityNotFoundException) {
                        onStatus("没有应用可打开外部链接 · ${uri.host ?: uri.scheme.orEmpty()}")
                        true
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (tab.document != null) return
                    tab.pageRevision++
                    val nextOrigin = originOf(url.orEmpty())
                    if (tab.origin != null && tab.origin != nextOrigin) invalidateSource(tab)
                    tab.origin = nextOrigin
                    tab.isHome = false
                    tab.url = url.orEmpty()
                    tab.favicon = favicon
                    if (activeTab === tab && toolPanel == null) {
                        addressInput.setText(tab.url)
                                                this@AndroidDesktopBrowserPanel.progress.visibility = VISIBLE
                        showTab(tab)
                    }
                    renderTabs()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (tab.document != null) return
                    tab.url = url.orEmpty()
                    if (activeTab === tab && toolPanel == null) {
                        addressInput.setText(tab.url)
                        this@AndroidDesktopBrowserPanel.progress.visibility = GONE
                    }
                    if (tab.url.startsWith("https://") || tab.url.startsWith("http://")) {
                        BrowserLibraryStore.visitHistory(context, tab.url, tab.title, System.currentTimeMillis()) { result ->
                            if (!disposed) result.onFailure { onStatus("历史记录保存失败：${it.message}") }
                        }
                    }
                    if (activeTab === tab) publishBrowserState()
                    onStatus("浏览器加载完成 · ${browserHost(tab.url)}")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (activeTab === tab && toolPanel == null) {
                        this@AndroidDesktopBrowserPanel.progress.progress = newProgress
                        this@AndroidDesktopBrowserPanel.progress.visibility = if (newProgress in 0..99) VISIBLE else GONE
                        publishBrowserState()
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (tab.document != null) return
                    val normalized = title?.trim().orEmpty()
                    if (normalized.isNotBlank()) {
                        tab.title = normalized
                        renderTabs()
                    }
                }

                override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                    if (tab.document != null) return
                    if (icon != null) {
                        tab.favicon = icon
                        renderTabs()
                    }
                }

                override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                    val message = resultMsg ?: return false
                    val transport = message.obj as? WebView.WebViewTransport ?: return false
                    val activate = windowForeground && toolPanel == null && !drawerOpen
                    val child = createTab(showHome = false, activate = activate)
                    transport.webView = child.webView
                    message.sendToTarget()
                    renderTabs()
                    if (activate) showTab(child) else child.webView.onPause()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    tabs.firstOrNull { it.webView === window }?.let(::closeTab)
                }
            }
        }
    }

    private fun createNativeHomeView(): HomeView {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(616)
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        val logo = TextView(context).apply {
            tag = HOME_ENGINE_TITLE_TAG
            text = searchEngine.title
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(context).apply {
            text = "Androiddesktop 浏览器"
            textSize = 11.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
        }
        val search = EditText(context).apply {
            setSingleLine(true)
            tag = HOME_SEARCH_TAG
            hint = searchEngine.homeHint
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 14f
            background = null
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(dp(8), 0, dp(10), 0)
        }
        val homeEngine = compactButton(searchEngine.shortLabel, 44).apply {
            tag = HOME_ENGINE_TAG
            contentDescription = "切换搜索引擎"
        }
        val searchBox = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP), ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 120))
            elevation = dp(2).toFloat()
            addView(homeEngine, LayoutParams(dp(44), dp(44)))
            addView(search, LayoutParams(0, dp(50), 1f))
        }
        val quickRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        val quickLinks = listOf(
            "Bing" to "https://www.bing.com",
            "GitHub" to "https://github.com",
            "Wikipedia" to "https://www.wikipedia.org",
        ).mapIndexed { index, (label, url) ->
            addQuickLink(quickRow, label, url, index > 0) to url
        }

        content.addView(logo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        content.addView(searchBox, LayoutParams(LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(18) })
        searchBox.tag = HOME_SEARCH_BOX_TAG
        val quickScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(quickRow, FrameLayout.LayoutParams(-2, -1))
        }
        content.addView(quickScroll, LayoutParams(-1, dp(70)).apply { topMargin = dp(10) })

        val centered = FrameLayout(context).apply {
            addView(content, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(centered, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        return HomeView(root, search, homeEngine, logo, quickLinks)
    }

    private fun addQuickLink(row: LinearLayout, label: String, url: String, withMargin: Boolean): MaterialButton {
        val button = MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            shapeAppearanceModel = shapeAppearanceModel.withCornerSize(com.google.android.material.shape.RelativeCornerSize(0.5f))
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
            setTextColor(Material3Tokens.OnSurfaceVariant)
        }
        row.addView(button, LayoutParams(dp(118), dp(48)).apply { if (withMargin) marginStart = dp(8) })
        return button
    }

    private fun renderTabs() {
        val current = activeTab
        val remaining = tabs.map { it.id }.toSet()
        tabChips.keys.filter { it !in remaining }.forEach { id ->
            tabChips.remove(id)?.let { tabRow.removeView(it.view) }
        }
        tabs.forEachIndexed { index, tab ->
            val active = tab === current
            val entry = tabChips.getOrPut(tab.id) { createTabChip(tab) }
            if (entry.selected != active) {
                entry.selected = active
                entry.view.isSelected = active
                entry.view.background = ConcaveTagDrawable(
                    if (active) Material3Tokens.SurfaceContainerHigh else Material3Tokens.SurfaceContainerLow,
                    dp(DesktopShape.ATTACHED_RADIUS_DP).toFloat(),
                )
                entry.title.setTextColor(if (active) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant)
            }
            entry.title.text = tab.title.ifBlank { context.getString(R.string.browser_new_tab) }
            entry.view.contentDescription = context.getString(R.string.browser_tab_title, tab.title)
            if (tab.favicon != null) entry.icon.setImageBitmap(tab.favicon) else entry.icon.setImageDrawable(null)
            if (tabRow.indexOfChild(entry.view) != index) {
                tabRow.removeView(entry.view)
                tabRow.addView(entry.view, index, LayoutParams(dp(210), dp(48)).apply { marginEnd = dp(5) })
            }
        }
        if (addTabButton.parent == null) tabRow.addView(addTabButton, LayoutParams(dp(48), dp(48)))
        publishBrowserState()
    }

    private fun createTabChip(tab: BrowserTab): TabChip {
            val chip = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, dp(4), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    activeTab = tab
                    showTab(tab)
                    renderTabs()
                }
                installDetachGesture(this, tab)
            }
            val icon = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val title = TextView(context).apply {
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
                        val close = compactIconButton(R.drawable.ic_browser_close_24, 48, context.getString(R.string.browser_close_tab)).apply {
                iconSize = dp(16)
                setOnClickListener { closeTab(tab) }
            }
            chip.addView(icon, LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
            chip.addView(title, LayoutParams(0, dp(48), 1f))
            chip.addView(close, LayoutParams(dp(48), dp(48)))
            return TabChip(chip, title, icon)
    }

    private fun openTab() {
        closeTool()
        closeFind()
        val tab = createTab(showHome = true, activate = true)
        renderTabs()
        showTab(tab)
        tabScroll.post { tabScroll.fullScroll(HorizontalScrollView.FOCUS_RIGHT) }
    }

    private fun installDetachGesture(view: View, tab: BrowserTab) {
        var downX = 0f
        var downY = 0f
        var originLeft = 0f
        var activeId = -1
        var targetIndex = 0
        var dragging = false
        var dragArmed = false
        val armDrag = Runnable {
            dragArmed = true
            view.parent?.requestDisallowInterceptTouchEvent(true)
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeId = event.getPointerId(0)
                    downX = event.rawX; downY = event.rawY
                    AppMotion.cancel(target)
                    originLeft = target.left + target.translationX
                    targetIndex = tabs.indexOf(tab)
                    dragging = false
                    dragArmed = event.isFromSource(InputDevice.SOURCE_MOUSE)
                    target.parent?.requestDisallowInterceptTouchEvent(dragArmed)
                    target.removeCallbacks(armDrag)
                    if (!dragArmed) target.postDelayed(armDrag, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val pointer = event.findPointerIndex(activeId)
                    if (pointer < 0) return@setOnTouchListener true
                    val dx = event.getX(pointer) + event.rawX - event.x - downX
                    val dy = event.getY(pointer) + event.rawY - event.y - downY
                    if (!dragArmed) {
                        if (abs(dy) > slop && abs(dy) > abs(dx)) {
                            dragArmed = true
                            target.removeCallbacks(armDrag)
                            target.parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            if (abs(dx) > slop) target.removeCallbacks(armDrag)
                            return@setOnTouchListener true
                        }
                    }
                    if (!dragging && abs(dx) <= slop && abs(dy) <= slop) return@setOnTouchListener true
                    dragging = true
                    if (followTab(tab, downX + dx, downY + dy, dx, dy)) {
                        if (target.alpha != 0f) {
                            targetIndex = tabs.indexOf(tab)
                            tabChips.values.forEach { chip ->
                                AppMotion.cancel(chip.view)
                                chip.view.translationX = 0f
                            }
                        }
                        target.alpha = 0f
                        updateDropHighlight(event.rawX, event.rawY, target)
                        return@setOnTouchListener true
                    }
                    // 越出标签条左右边界后按阻尼收束，避免标签无限跟手。
                    val rowWidth = tabScroll.width
                    val dampedDx = if (abs(dx) > abs(dy)) BrowserTabDragCoordinator.dampedFollow(dx, rowWidth * 0.55f) else 0f
                    val dampedDy = 0f
                    // 靠近某个槽位时做磁性吸附；目标槽位用其它标签的布局中心推算。
                    val fromIndex = tabs.indexOf(tab)
                    val slotLeft = snapSlotLeft(fromIndex, dampedDx)
                    val snappedLeft = slotLeft?.let {
                        BrowserTabDragCoordinator.magneticPull(originLeft + dampedDx, it, dp(26).toFloat())
                    } ?: (originLeft + dampedDx)
                    val left = snappedLeft
                    target.translationX = left - target.left
                    target.translationY = dampedDy
                    target.alpha = 0.82f
                    val from = tabs.indexOf(tab)
                    val center = left + target.width / 2f
                    // 用布局坐标（不含邻居的预位移）比较，避免预位移反过来影响目标槽位计算。
                    val previousIndex = targetIndex
                    targetIndex = tabs.indices.count { index ->
                        index != from && tabChips.getValue(tabs[index].id).view.let {
                            center > it.left + it.width / 2f
                        }
                    }
                    val step = target.width + dp(5)
                    if (targetIndex != previousIndex) tabs.forEachIndexed { index, current ->
                        if (current === tab) return@forEachIndexed
                        val shift = when {
                            from < targetIndex && index in (from + 1)..targetIndex -> -step.toFloat()
                            from > targetIndex && index in targetIndex until from -> step.toFloat()
                            else -> 0f
                        }
                        val chip = tabChips.getValue(current.id).view
                        chip.animate().translationX(shift).setDuration(AppMotion.duration(context, 260))
                            .setInterpolator(MotionTokens.Underdamped).start()
                    }
                    updateDropHighlight(event.rawX, event.rawY, target)
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activeId) {
                        activeId = -1
                        tabDrag.cancel()
                        target.removeCallbacks(armDrag)
                        settleTabs()
                        target.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.removeCallbacks(armDrag)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    if (activeId < 0) return@setOnTouchListener true
                    activeId = -1
                    if (!dragging) { target.performClick(); return@setOnTouchListener true }
                    // 横向大幅拖出，或标签中心已被拖出面板边界，即视为「拖给其他浏览器」；
                    // 竖向拖出保留原有「新窗口」行为，两套手势因此不会互相抢判。
                    val chipRect = chipScreenRect(target)
                    val panelOrigin = IntArray(2).also { this@AndroidDesktopBrowserPanel.getLocationOnScreen(it) }
                    val draggedOut =
                        BrowserTabDragCoordinator.isCrossBrowserDrop(
                            chipCenterX = chipRect.centerX(),
                            panelLeft = panelOrigin[0].toFloat(),
                            panelRight = (panelOrigin[0] + width).toFloat(),
                        )
                    val dropHit = BrowserDropHitTest.hitTest(this, event.rawX, event.rawY, sourceWindowId())
                    val crossBrowser = dropHit != null || (draggedOut && abs(target.translationX) >= abs(target.translationY))
                    val vertical = event.rawY - downY
                    if (mergeAtStrip(tab, event.rawX, event.rawY)) return@setOnTouchListener true
                    if (dropHit != null) tabDrag.cancel()
                    else followTab(tab, event.rawX, event.rawY, event.rawX - downX, vertical)
                    val bounds = tabDrag.finish()
                    if (bounds != null) {
                        settleTabs()
                        dropHighlight.cancel()
                        hoverDropHit = null
                        detachTab(tab, bounds) { null }
                    } else if (crossBrowser) {
                        settleTabs()
                        if (!tab.isHome && tab.url.startsWith("http")) {
                            // 需求 08：先看落点下面是不是另一个浏览器类窗口；是就定向打开，
                            // 不是（桌面空白处/非浏览器窗口）才维持原来的通用 ACTION_VIEW 行为。
                            val hit = dropHit
                            val handled = hit != null && openInDesktopBrowserWindow(hit, tab)
                            if (hit != null) {
                                dropHighlight.pulse()
                                postDelayed({ dropHighlight.clear() }, 260)
                            } else {
                                dropHighlight.clear()
                            }
                            hoverDropHit = null
                            if (!handled) detachToExternalBrowser(tab)
                            if (handled) return@setOnTouchListener true
                        } else onStatus("空白标签页没有可发送的网址")
                    } else if (abs(vertical) > dp(52) && abs(vertical) > abs(target.translationX) * 0.65f) {
                        val origin = chipScreenRect(target)
                        settleTabs()
                        detachTab(tab) { origin }
                    } else commitReorder(tab, targetIndex)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    tabDrag.cancel()
                    target.removeCallbacks(armDrag)
                    activeId = -1
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    hoverDropHit = null
                    dropHighlight.cancel()
                    settleTabs()
                    true
                }
                else -> true
            }
        }
    }

    private fun mergeAtStrip(tab: BrowserTab, x: Float, y: Float): Boolean {
        if (tab.document != null) return false
        val host = (context as? io.github.androiddesktop.MainActivity)?.widgetOwner ?: return false
        val id = tabDrag.target(x, y) ?: return false
        val peer = host.browserPanels[id] ?: return false
        if (peer === this || !tabDrag.overStrip(peer, x, y, dp(40))) return false
        tabDrag.finish()
        hoverDropHit = null
        dropHighlight.cancel()
        detachTab(tab, receiver = peer) { null }
        host.focusColumn(id)
        return true
    }

    private fun followTab(tab: BrowserTab, x: Float, y: Float, dx: Float, dy: Float): Boolean {
        if (tab.document != null) return false
        val content = if (tab.isHome) tab.homeView.root else tab.webView
        return tabDrag.move(x, y, dx, dy, tab.title, content)
    }

    private fun settleTabs() {
        tabChips.values.forEach { entry ->
            AppMotion.cancel(entry.view)
            val chip = entry.view
            val settle = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(chip, View.TRANSLATION_X, 0f).apply {
                        interpolator = MotionTokens.Underdamped
                    },
                    ObjectAnimator.ofFloat(chip, View.TRANSLATION_Y, 0f).apply {
                        interpolator = MotionTokens.Underdamped
                    },
                    ObjectAnimator.ofFloat(chip, View.ALPHA, 1f).apply {
                        interpolator = MotionTokens.EaseOut
                    },
                )
                duration = AppMotion.duration(context, 240L)
            }
            AppMotion.start(chip, settle)
        }
    }

    /** 根据阻尼后的水平位移推算目标槽位左边界，供磁性吸附对齐。 */
    private fun snapSlotLeft(fromIndex: Int, dampedDx: Float): Float? {
        if (tabs.isEmpty()) return null
        val originChip = tabChips[tabs[fromIndex.coerceIn(0, tabs.lastIndex)].id]?.view ?: return null
        val step = originChip.width + dp(5)
        if (step <= 0) return null
        val shift = (dampedDx / step).roundToInt()
        val neighbourIndex = (fromIndex + shift).coerceIn(0, tabs.lastIndex)
        // 仍在自身槽位时不吸附，避免标签被自己的原始位置吸住。
        if (neighbourIndex == fromIndex) return null
        val neighbour = tabChips[tabs[neighbourIndex].id]?.view ?: return null
        return neighbour.left.toFloat()
    }

    /** 把当前标签的网址交给第三方浏览器（ACTION_VIEW），不销毁本标签。 */
    private fun detachToExternalBrowser(tab: BrowserTab) {
        val handlers = BrowserTabDragCoordinator.browserHandlers(context)
        if (handlers.isEmpty()) {
            BrowserTabDragCoordinator.openInBrowser(context, tab.url)
            onStatus("已交给系统打开网页 · ${browserHost(tab.url)}")
            return
        }
        if (handlers.size == 1) {
            if (BrowserTabDragCoordinator.openInBrowser(context, tab.url, handlers.first())) {
                onStatus("已在 ${handlers.first().label} 打开 · ${browserHost(tab.url)}")
            } else onStatus("无法唤起 ${handlers.first().label}")
            return
        }
        KotlinDesignActionMenu.show(
            anchor = this,
            items = handlers.mapIndexed { index, handler ->
                KotlinDesignActionMenu.Item(index + 1, "在 ${handler.label} 中打开") {
                    if (BrowserTabDragCoordinator.openInBrowser(context, tab.url, handler)) {
                        onStatus("已在 ${handler.label} 打开 · ${browserHost(tab.url)}")
                    } else onStatus("无法唤起 ${handler.label}")
                }
            },
        )
    }

    /** 菜单项：把当前网页发送到其他浏览器（含系统选择器）。 */
    private fun sharePageToBrowser() {
        val tab = activeTab ?: return
        if (tab.isHome || !tab.url.startsWith("http")) {
            onStatus("当前标签页没有可发送的网址")
            return
        }
        detachToExternalBrowser(tab)
    }

    /** 标签菜单：由 AndroidDesktopBrowserPanel 之外发起的“拖到其他浏览器”入口。 */
    fun handOffActiveTabToOtherBrowser() = sharePageToBrowser()

    /**
     * 需求 08：别的窗口把标签拖到本窗口时，在当前面板里新开一个标签打开该网址。
     * 本方法只操作自有标签，不触发外部应用。
     */
    fun openUrlInNewTab(url: String) {
        if (disposed) return
        val target = if (BrowserLocalFiles.isLocal(url)) url else BrowserDropRouting.normalize(url)
        closeTool()
        closeFind()
        val tab = createTab(showHome = false, activate = true)
        tab.isHome = false
        tab.url = target
        renderTabs()
        showTab(tab)
        if (BrowserLocalFiles.isLocal(target) || isPdf(target)) openDocument(tab, target) else tab.webView.loadUrl(target)
        tabScroll.post { tabScroll.fullScroll(HorizontalScrollView.FOCUS_RIGHT) }
        onStatus("已接收拖入的网页 · ${browserHost(target)}")
    }

    /** Search using the selected engine without replacing existing tabs. */
    fun searchInNewTab(query: String): String {
        val marker = "neko search marker"
        val url = resolveInput(marker).replace(Uri.encode(marker), Uri.encode(query))
        openUrlInNewTab(url)
        return url
    }

    /** 拖拽中实时高亮命中的目标窗口，松手前用户就能看到会落到哪个窗口。 */
    private fun updateDropHighlight(screenX: Float, screenY: Float, chip: View) {
        val farEnough = abs(chip.translationX) > dp(36) || abs(chip.translationY) > dp(36)
        val hit = if (farEnough) {
            BrowserDropHitTest.hitTest(this, screenX, screenY, sourceWindowId())
        } else null
        if (hit?.target?.windowId == hoverDropHit?.target?.windowId) return
        hoverDropHit = hit
        if (hit != null) dropHighlight.show(hit.frame) else dropHighlight.cancel()
    }

    private fun sourceWindowId(): Int? = BrowserDropHitTest.windowIdOf(this)

    /**
     * 落点目标窗口的定向打开：
     *  - 自有浏览器窗口 → 直接在该面板新标签打开；
     *  - 第三方浏览器窗口 → 先聚焦窗口，再由宿主在该窗口的显示器上投送（未接线时按包定向
     *    ACTION_VIEW，至少保证目标浏览器被带到前台并收到网址）。
     */
    private fun openInDesktopBrowserWindow(hit: BrowserDropHit, tab: BrowserTab): Boolean {
        val url = tab.url
        BrowserDropHitTest.focusWindow(hit.frame)
        hit.selfPanel?.let { target ->
            target.openUrlInNewTab(url)
            onStatus("已在新浏览器窗口打开 · ${browserHost(url)}")
            return true
        }
        val target = hit.target
        if (desktopDropHost?.openUrlInDesktopWindow(target, url) == true) {
            onStatus("已在 ${target.label} 窗口打开 · ${browserHost(url)}")
            return true
        }
        hit.embedded?.let { embedded ->
            val intent = BrowserDropRouting.buildViewIntent(context, url, target.packageName)
            if (intent == null) onStatus("无法在 ${target.label} 中打开该网页")
            else embedded.launchBrowserUrl(intent) { delivered ->
                if (!disposed) onStatus(if (delivered) "已向 ${target.label} 发送网页 · ${browserHost(url)}" else "无法在 ${target.label} 中打开该网页")
            }
            return true
        }
        val route = BrowserTabDragCoordinator.openInPackage(context, url, target.packageName, target.displayId)
        if (route != null) {
            onStatus(if (route == "system" || route == "send") "已交给系统打开网页 · ${browserHost(url)}" else "已向 ${target.label} 发送网页 · ${browserHost(url)}")
            return true
        }
        onStatus("无法在 ${target.label} 中打开该网页")
        return false
    }

    /** Commit after release so a leftward drag never removes Android's active touch target. */
    private fun commitReorder(tab: BrowserTab, target: Int) {
        val before = tabChips.mapValues { chipScreenRect(it.value.view) }
        val from = tabs.indexOf(tab)
        tabs.removeAt(from)
        tabs.add(target, tab)
        renderTabs()
        tabChips.values.forEach { AppMotion.cancel(it.view); it.view.translationX = 0f; it.view.translationY = 0f }
        tabRow.doOnPreDraw {
            tabChips.forEach { (id, entry) ->
                val now = chipScreenRect(entry.view)
                val old = before.getValue(id)
                entry.view.alpha = 1f
                if (!AppMotion.reducedMotion(context)) {
                    entry.view.translationX = old.left - now.left
                    entry.view.translationY = old.top - now.top
                    entry.view.animate().translationX(0f).translationY(0f)
                        .setDuration(AppMotion.duration(context, 260)).setInterpolator(MotionTokens.Underdamped).start()
                }
            }
        }
    }

    private fun chipScreenRect(chip: View): RectF {
        val location = IntArray(2).also(chip::getLocationOnScreen)
        return RectF(location[0].toFloat(), location[1].toFloat(),
            (location[0] + chip.width).toFloat(), (location[1] + chip.height).toFloat())
    }

    private fun detachTab(tab: BrowserTab, bounds: android.graphics.Rect? = null,
        receiver: AndroidDesktopBrowserPanel? = null, origin: () -> RectF?) {
        if (tab.document != null) return onStatus("请在当前窗口查看文件")
        val last = tabs.size == 1
        val launchOrigin = origin()
        AppMotion.cancel(webHost)
        closeFind()
        val transfer = BrowserTabTransfer(
            webView = tab.webView,
            homeView = tab.homeView,
            title = tab.title,
            url = tab.url,
            isHome = tab.isHome,
            favicon = tab.favicon,
            launchOriginRect = launchOrigin,
        )
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
        (tab.homeView.root.parent as? ViewGroup)?.removeView(tab.homeView.root)
        removeTab(tab, destroyWebView = false)
        transfer.dragBounds = bounds
        if (receiver == null) {
            onDetachTab(transfer)
            onStatus("标签已拖出为新窗口 · ${browserHost(tab.url)}")
        } else {
            val next = receiver.createTab(transfer.isHome, true, transfer)
            if (!next.isHome) next.origin = receiver.originOf(next.url)
            receiver.renderTabs()
            receiver.showTab(next)
        }
        if (last) {
            onCloseWindow()
            return
        }
    }

        private fun closeTab(tab: BrowserTab) {
        if (tabs.size == 1) {
            onCloseWindow()
            return
        }
        removeTab(tab, destroyWebView = true)
    }

    private fun removeTab(tab: BrowserTab, destroyWebView: Boolean) {
        val index = tabs.indexOf(tab)
        val wasActive = activeTab === tab
        tabs.remove(tab)
        tab.document?.dispose()
        invalidateSource(tab)
        AppMotion.cancel(webHost)
        if (destroyWebView) destroyWebView(tab.webView)
        if (wasActive) {
            activeTab = tabs.getOrNull(index.coerceAtMost(tabs.lastIndex)) ?: tabs.lastOrNull()
            activeTab?.let(::showTab)
        }
        renderTabs()
    }

    private fun showTab(tab: BrowserTab) {
        if (toolPanel != null) return
        tabs.forEach { other ->
            if (other === tab && !tab.isHome && windowForeground) other.webView.onResume() else other.webView.onPause()
        }
        val content = tab.document ?: if (tab.isHome) tab.homeView.root else tab.webView
        AppMotion.swapContent(webHost, content)
        addressInput.setText(if (tab.isHome) "" else tab.url)
        addressInput.hint = searchEngine.homeHint
        progress.progress = tab.webView.progress
        progress.visibility = if (tab.document == null && !tab.isHome && tab.webView.progress in 0..99) VISIBLE else GONE
        webHost.visibility = if (tab.isHome) GONE else VISIBLE
        publishBrowserState()
        resizeShell(requestedShellHeight)
    }

    fun setForeground(foreground: Boolean) {
        windowForeground = foreground
        if (foreground) {
            shell.view.onResume()
            shell.sendEvent("plugins.changed", JSONObject())
        } else shell.view.onPause()
        shell.sendEvent("browser.foreground", JSONObject().put("foreground", foreground))
        (toolPanel as? BrowserDownloadsPanel)?.setForeground(foreground)
        tabs.forEach { tab ->
            if (foreground && toolPanel == null && tab === activeTab && !tab.isHome) tab.webView.onResume() else tab.webView.onPause()
        }
    }

    /** Resume only the active page long enough for the workspace to capture its latest visual state. */
    fun captureAgentPreview(capture: ((Bitmap?) -> Unit) -> Unit, done: (Bitmap?) -> Unit) {
        val tab = activeTab
        if (disposed || tab == null || tab.isHome || toolPanel != null || !tab.webView.isShown) {
            capture(done)
            return
        }
        val view = tab.webView
        var finished = false
        val timeout = Runnable {
            if (!finished) {
                finished = true
                if (!disposed && (!windowForeground || activeTab !== tab || toolPanel != null)) view.onPause()
                done(null)
            }
        }
        view.onResume()
        view.postDelayed(timeout, 2000)
        view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                view.postOnAnimation {
                    view.postOnAnimation {
                        if (!finished) {
                            if (disposed || activeTab !== tab || !view.isShown) {
                                view.removeCallbacks(timeout)
                                finished = true
                                if (!disposed && (!windowForeground || activeTab !== tab || toolPanel != null)) view.onPause()
                                done(null)
                            } else capture { frame ->
                                if (finished) frame?.recycle() else {
                                    finished = true
                                    view.removeCallbacks(timeout)
                                    if (!disposed && (!windowForeground || activeTab !== tab || toolPanel != null)) view.onPause()
                                    done(frame)
                                }
                            }
                        }
                    }
                }
            }
        })
    }

    fun updateInactiveDisplayMetrics(previous: android.util.DisplayMetrics, current: android.util.DisplayMetrics) {
        tabs.forEach { tab ->
            if (tab.homeView.root.parent == null) UiDpiUpdater.update(tab.homeView.root, previous, current)
            if (tab.webView.parent == null) tab.webView.dispatchConfigurationChanged(resources.configuration)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when {
                event.keyCode == KeyEvent.KEYCODE_ESCAPE && drawerOpen -> {
                    shell.sendEvent("shell.back", JSONObject())
                    return true
                }
                event.isCtrlPressed && event.isShiftPressed && event.keyCode == KeyEvent.KEYCODE_B && !phone -> {
                    toggleBookmarksBar()
                    return true
                }
                event.isCtrlPressed && event.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                    val digit = event.keyCode - KeyEvent.KEYCODE_0
                    val selected = if (digit == 9) tabs.lastOrNull() else tabs.getOrNull(digit - 1)
                    selected?.let { closeTool(); closeFind(); activeTab = it; showTab(it); renderTabs() }
                    return true
                }
                event.keyCode == KeyEvent.KEYCODE_ESCAPE && toolPanel != null -> { closeTool(); return true }
                event.keyCode == KeyEvent.KEYCODE_ESCAPE && findBar.visibility == VISIBLE -> { closeFind(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_F -> { showFind(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_D -> { bookmarkPage(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_H -> { showLibrary(BrowserLibraryStore.COLLECTION_HISTORY); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_J -> { showDownloads(); return true }
                event.isCtrlPressed && event.isShiftPressed && event.keyCode == KeyEvent.KEYCODE_A -> {
                    shell.sendEvent("browser.searchTabs", JSONObject())
                    return true
                }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_T -> { openTab(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_W -> { activeTab?.let(::closeTab); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_N -> { onOpenNewWindow(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_L -> { closeTool(); shell.sendEvent("browser.focusAddress", JSONObject()); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_TAB -> {
                    closeTool()
                    closeFind()
                    val index = tabs.indexOf(activeTab)
                    val next = Math.floorMod(index + if (event.isShiftPressed) -1 else 1, tabs.size)
                    activeTab = tabs[next]; showTab(tabs[next]); renderTabs(); return true
                }
                event.keyCode == KeyEvent.KEYCODE_F5 || event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_R -> {
                    activeTab?.takeUnless { it.isHome }?.let(::reloadTab)
                    return true
                }
                event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> { goBack(); return true }
                event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    activeTab?.webView?.takeIf { it.canGoForward() }?.goForward(); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isWeb(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)
    private fun isPdf(url: String) = isWeb(url) && Uri.parse(url).path?.endsWith(".pdf", true) == true

    fun showHtml(html:String) {
        require(html.isNotBlank() && html.length<=2_000_000) { "请输入不超过两百万字符的网页" }
        closeTool()
        closeFind()
        openDocument(createTab(showHome=false,activate=true), "about:blank", html)
    }

    private fun openDocument(tab: BrowserTab, url: String,html:String?=null) {
        if (disposed || tabs.none { it === tab }) return
        tab.webView.stopLoading()
        tab.document?.dispose()
        invalidateSource(tab)
        tab.origin = null
        tab.pageRevision++
        tab.isHome = false
        tab.url = url
        tab.title = Uri.parse(url).lastPathSegment ?: "文档"
        tab.favicon = null
        tab.document = BrowserDocumentView(context,url,html,::openUrlInNewTab) {
            tab.title = it
            renderTabs()
        }
        if (activeTab === tab) showTab(tab)
        renderTabs()
    }

    private fun reloadTab(tab: BrowserTab) {
        if (tab.document != null) openDocument(tab, tab.url,tab.document?.html) else tab.webView.reload()
    }

    private fun showHome(tab: BrowserTab) {
        tab.document?.dispose()
        tab.document = null
        tab.webView.stopLoading()
        if (!tab.isHome) invalidateSource(tab)
        tab.origin = null
        tab.isHome = true
        tab.title = "新标签页"
        tab.url = ""
        activeTab = tab
        showTab(tab)
        renderTabs()
    }

    private fun goBack() {
        if (toolPanel != null) { closeTool(); return }
        val tab = activeTab ?: return
        if (tab.isHome) return
        if (tab.document != null) {
            tab.document?.dispose()
            tab.document = null
            val previous = tab.webView.url
            if (previous.isNullOrBlank() || previous == tab.url) return showHome(tab)
            tab.url = previous
            tab.origin = originOf(previous)
            tab.title = tab.webView.title ?: previous
            showTab(tab)
            renderTabs()
        } else if (tab.webView.canGoBack()) tab.webView.goBack() else showHome(tab)
    }

    private fun navigateFromInput(raw: String) {
        val input = raw.trim()
        if (input.isBlank()) return
        navigate(if (BrowserLocalFiles.isLocal(input)) input else resolveInput(input))
    }

    private fun navigate(url: String) {
        val tab = activeTab ?: return
        if (BrowserLocalFiles.isLocal(url) || isPdf(url)) return openDocument(tab, url)
        tab.document?.dispose()
        tab.document = null
        val nextOrigin = originOf(url)
        if (tab.origin != null && tab.origin != nextOrigin) invalidateSource(tab)
        tab.origin = nextOrigin
        tab.isHome = false
        tab.url = url
        showTab(tab)
        addressInput.setText(url)
        tab.webView.loadUrl(url)
        onStatus("浏览器导航 · ${browserHost(url)}")
    }

        private fun resolveInput(input: String): String =
        DesktopCoreNative.browserResolveInput(searchEngine.id, input)

    private fun showSearchEngineMenu(anchor: View) {
        KotlinDesignActionMenu.show(
            anchor = anchor,
            items = searchEngines.mapIndexed { index, engine ->
                KotlinDesignActionMenu.Item(index + 1, engine.title) {
                    searchEngine = engine
                    prefs.edit().putInt("search_engine_id", engine.id).apply()
                    refreshSearchEngineUi()
                    onStatus("默认搜索引擎：${engine.title}")
                }
            },
        )
    }

    private fun refreshSearchEngineUi() {
        engineButton.text = searchEngine.shortLabel
        addressInput.hint = searchEngine.homeHint
        tabs.forEach { tab ->
            tab.homeView.engineTitle.text = searchEngine.title
            tab.homeView.engineButton.text = searchEngine.shortLabel
            tab.homeView.search.hint = searchEngine.homeHint
        }
    }

    private fun showBrowserMenu(anchor: View) {
        val compactItems = if (compactToolbar) listOf(
            KotlinDesignActionMenu.Item(10, "后退", iconRes = R.drawable.ic_browser_back_24) { goBack() },
            KotlinDesignActionMenu.Item(11, "前进", iconRes = R.drawable.ic_browser_forward_24) {
                activeTab?.webView?.takeIf { !activeTab!!.isHome && it.canGoForward() }?.goForward()
            },
            KotlinDesignActionMenu.Item(12, "刷新", iconRes = R.drawable.ic_browser_refresh_24) {
                activeTab?.let { tab -> if (tab.isHome) showHome(tab) else reloadTab(tab) }
            },
            KotlinDesignActionMenu.Item(13, "打开主页", iconRes = R.drawable.ic_browser_home_24) { activeTab?.let(::showHome) },
        ) else emptyList()
        KotlinDesignActionMenu.show(
            anchor = anchor,
            items = compactItems + listOf(
                KotlinDesignActionMenu.Item(1, "新建标签页", iconRes = R.drawable.ic_browser_add_24) {
                    val tab = createTab(showHome = true, activate = true)
                    renderTabs()
                    showTab(tab)
                },
                KotlinDesignActionMenu.Item(2, "新建窗口", iconRes = R.drawable.ic_open_24) { onOpenNewWindow() },
                KotlinDesignActionMenu.Item(20, "收藏当前页面") { bookmarkPage() },
                KotlinDesignActionMenu.Item(21, "收藏夹") { showLibrary(BrowserLibraryStore.COLLECTION_BOOKMARKS) },
                KotlinDesignActionMenu.Item(22, "历史记录") { showLibrary(BrowserLibraryStore.COLLECTION_HISTORY) },
                KotlinDesignActionMenu.Item(23, "下载") { showDownloads() },
                KotlinDesignActionMenu.Item(24, "在页面中查找") { showFind() },
                KotlinDesignActionMenu.Item(25, "在其他浏览器中打开") { sharePageToBrowser() },
                KotlinDesignActionMenu.Item(4, "关闭当前标签页", iconRes = R.drawable.ic_browser_close_24, destructive = true) { activeTab?.let(::closeTab) },
            ),
        )
    }

    private fun showFind() {
        closeTool()
        if (activeTab?.isHome != false) return
        findBar.visibility = VISIBLE
        shell.sendEvent("browser.find", JSONObject().put("open", true))
        activeTab?.webView?.findAllAsync(findInput.text.toString())
    }

    private fun closeFind() {
        activeTab?.webView?.clearMatches()
        findBar.visibility = GONE
        findCount.text = ""
        shell.sendEvent("browser.find", JSONObject().put("open", false))
    }

    private fun bookmarkPage() {
        val tab = activeTab ?: return
        if (tab.isHome) return
        BrowserLibraryStore.addBookmark(context, tab.url, tab.title, System.currentTimeMillis()) { result ->
            if (!disposed) result.onSuccess {
                shell.sendEvent("browser.bookmarksChanged", JSONObject().put("url", tab.url))
                onStatus("已添加到收藏夹")
            }.onFailure { onStatus("收藏失败：${it.message}") }
        }
    }

    private fun showLibrary(collection: Int) {
        shell.sendEvent("browser.openLibrary", JSONObject().put("kind",
            if (collection == BrowserLibraryStore.COLLECTION_BOOKMARKS) "bookmarks" else "history"))
    }

    private fun showDownloads() {
        shell.sendEvent("browser.openDownloads", JSONObject())
    }

    private fun disposeTool() {
        when (val panel = toolPanel) {
            is BrowserLibraryPanel -> panel.dispose()
            is BrowserDownloadsPanel -> panel.dispose()
        }
        toolPanel = null
    }

    private fun showTool(panel: View) {
        closeFind()
        disposeTool()
        toolPanel = panel
        shell.view.visibility = GONE
        webHost.visibility = VISIBLE
        resizeShell(requestedShellHeight)
        tabScroll.visibility = GONE
        toolbar.visibility = GONE
        progress.visibility = GONE
        tabs.forEach { it.webView.onPause() }
        AppMotion.swapContent(webHost, panel)
        (panel as? BrowserDownloadsPanel)?.setForeground(windowForeground)
    }

    private fun closeTool() {
        if (toolPanel == null) return
        disposeTool()
        shell.view.visibility = VISIBLE
        tabScroll.visibility = VISIBLE
        toolbar.visibility = VISIBLE
        activeTab?.let(::showTab)
    }

    private fun publishBrowserState() {
        if (disposed) return
        val tab = activeTab ?: return
        fun color(value: Int) = "#%06X".format(Locale.ROOT, value and 0xFFFFFF)
        val theme = JSONObject()
            .put("dark", ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5)
            .put("surface", color(Material3Tokens.Surface)).put("surfaceContainer", color(Material3Tokens.SurfaceContainer))
            .put("surfaceContainerHigh", color(Material3Tokens.SurfaceContainerHigh))
            .put("onSurface", color(Material3Tokens.OnSurface)).put("onSurfaceVariant", color(Material3Tokens.OnSurfaceVariant))
            .put("primary", color(Material3Tokens.Primary)).put("onPrimary", color(Material3Tokens.OnPrimary))
            .put("primaryContainer", color(Material3Tokens.PrimaryContainer)).put("onPrimaryContainer", color(Material3Tokens.OnPrimaryContainer))
            .put("outline", color(Material3Tokens.Outline)).put("error", color(Material3Tokens.Error))
        val tabList = JSONArray()
        tabs.forEach { page ->
            tabList.put(JSONObject().put("id", page.id).put("title", page.title)
                .put("host", if (page.isHome) "" else browserHost(page.url))
                .put("home", page.isHome).put("icon", if (page.isHome) "" else page.iconData())
                .put("active", page === tab))
        }
        val engines = JSONArray()
        searchEngines.forEach { engines.put(JSONObject().put("id", it.id).put("title", it.title)) }
        shell.updateState(JSONObject().put("mode", "browser").put("phone", phone).put("instanceId", tab.instanceId)
            .put("title", tab.title).put("url", tab.url).put("isHome", tab.isHome)
            .put("bookmarksBar", showBookmarksBar)
            .put("canGoBack", !tab.isHome).put("canGoForward", !tab.isHome && tab.webView.canGoForward())
            .put("canSend", !tab.isHome && tab.url.isNotBlank() && tab.webView.url == tab.url && tab.webView.progress == 100)
            .put("progress", if (tab.isHome || tab.document != null) 100 else tab.webView.progress)
            .put("searchEngineId", searchEngine.id).put("searchEngineTitle", searchEngine.title)
            .put("searchHint", searchEngine.homeHint).put("searchEngines", engines)
            .put("homeDraft", tab.homeView.search.text?.toString().orEmpty())
            .put("homeSelectionStart", tab.homeView.search.selectionStart).put("homeSelectionEnd", tab.homeView.search.selectionEnd)
            .put("tabs", tabList)
            .put("reducedMotion", AppMotion.reducedMotion(context)).put("theme", theme))
        if (displayedInstance != tab.instanceId) {
            displayedInstance = tab.instanceId
            tab.agentResults.forEach { shell.sendEvent("web.agentResult", it) }
        }
    }

    private fun resizeShell(heightCss: Int, viewportWidthCss: Double = requestedViewportWidth) {
        if (!drawerOpen && activeTab?.isHome != true) {
            requestedShellHeight = heightCss.coerceAtLeast(48)
            if (viewportWidthCss.isFinite() && viewportWidthCss > 0) requestedViewportWidth = viewportWidthCss
        } else if (viewportWidthCss.isFinite() && viewportWidthCss > 0) requestedViewportWidth = viewportWidthCss
        val cssToPhysical = if (shell.view.width > 0 && requestedViewportWidth > 0)
            shell.view.width / requestedViewportWidth else resources.displayMetrics.density.toDouble()
        val total = browserSurface.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val minContent = minOf(dp(64), (total / 3).coerceAtLeast(1))
        val next = kotlin.math.ceil(requestedShellHeight * cssToPhysical).toInt().coerceIn(0, (total - minContent).coerceAtLeast(0))
        val contentLayout = webHost.layoutParams as? FrameLayout.LayoutParams ?: return
        val margin = if (toolPanel != null) 0 else next
        if (contentLayout.topMargin != margin) { contentLayout.topMargin = margin; webHost.layoutParams = contentLayout }
        val shellLayout = shell.view.layoutParams as? FrameLayout.LayoutParams ?: return
        val height = if (drawerOpen || activeTab?.isHome == true) LayoutParams.MATCH_PARENT else next
        if (shellLayout.height != height) { shellLayout.height = height; shell.view.layoutParams = shellLayout }
    }

    private fun selectionFor(tab: BrowserTab): WebPageSelection? {
        val url = tab.url
        if (tab.isHome || url.isBlank() || tab.webView.url != url || tab.webView.progress != 100) return null
        val revision = tab.pageRevision
        val instance = tab.instanceId
        return WebPageSelection(tab.webView) {
            activeTab === tab && isCurrent(tab, instance) && tab.pageRevision == revision &&
                tab.url == url && tab.webView.url == url
        }
    }

    /** The sidebar uses the same explicit selection and live-document checks as the toolbar. */
    fun shareActivePage(done: (String?) -> Unit) {
        handleShellAction("web.sendToAgent", JSONObject()) { result ->
            done(result.exceptionOrNull()?.message)
        }
    }

    private fun handleShellAction(method: String, params: JSONObject, done: (Result<Any?>) -> Unit) {
        fun fail(message: String) = done(Result.failure(IllegalStateException(message)))
        fun ok() = done(Result.success(JSONObject()))
        val tab = activeTab
        when (method) {
            "shell.resize" -> { resizeShell(params.optInt("height", 130), params.optDouble("viewportWidth", 0.0)); ok() }
            "shell.drawer" -> {
                drawerOpen = params.opt("open") as? Boolean ?: return fail("抽屉状态无效")
                if (drawerOpen) shell.view.bringToFront()
                resizeShell(requestedShellHeight); ok()
            }
            "web.back" -> { goBack(); ok() }
            "web.reload" -> { if (tab == null) return fail("标签页已关闭"); if (tab.isHome) showHome(tab) else reloadTab(tab); ok() }
            "web.sendToAgent" -> {
                val selected = tab ?: return fail("标签页已关闭")
                val page = selectionFor(selected) ?: return fail("网页尚未加载完成")
                val instance = selected.instanceId
                val url = selected.url
                shell.readSelection(page, params.optBoolean("pointer")) { result ->
                    val selection = result.getOrElse {
                        done(Result.failure(it))
                        return@readSelection
                    }
                    onSendToAgent(NekoWebAppSource(windowId, instance, "浏览器 · ${selected.title}", url, selection)).fold(
                        onSuccess = { done(Result.success(JSONObject().put("message", "已在 hegimi 创建未发送草稿"))) },
                        onFailure = { done(Result.failure(it)) })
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
            "plugins.open" -> done(enabledPlugin(params.optString("id"))?.let { Result.success(it) }
                ?: Result.failure(IllegalStateException("插件未启用或已移除")))
            "plugins.manage" -> onManagePlugins().fold(onSuccess = { ok() }, onFailure = { done(Result.failure(it)) })
            "plugins.search" -> {
                val id = params.optString("id"); val query = params.optString("query").trim()
                if (params.optString("callId").isBlank() || query.isBlank() || enabledPlugin(id)?.optBoolean("webSearch") != true)
                    return fail("搜索请求无效或插件未获网页搜索权限")
                onPluginSearch(query) { result ->
                    if (disposed || enabledPlugin(id)?.optBoolean("webSearch") != true) fail("插件或浏览器窗口已失效")
                    else result.fold(onSuccess = { done(Result.success(it)) }, onFailure = { done(Result.failure(it)) })
                }
            }
            "browser.bar.toggle" -> { toggleBookmarksBar(); ok() }
            "browser.stop" -> {
                tab?.webView?.stopLoading()
                publishBrowserState()
                ok()
            }
            "browser.tab.duplicate", "browser.tab.detach", "browser.tab.reload" -> {
                val target = tabs.firstOrNull { it.id == params.optLong("id", -1) } ?: return fail("标签页不存在")
                when (method) {
                    "browser.tab.detach" -> detachTab(target) { null }
                    "browser.tab.reload" -> if (!target.isHome) reloadTab(target)
                    else -> if (target.isHome) openTab()
                        else if (Uri.parse(target.url).scheme in listOf("http", "https")) openUrlInNewTab(target.url)
                        else return fail("此页面不支持复制")
                }
                ok()
            }
            "browser.tab.new" -> { openTab(); ok() }
            "browser.tab.select" -> {
                val target = tabs.firstOrNull { it.id == params.optLong("id", -1) } ?: return fail("标签页不存在")
                closeTool(); closeFind(); activeTab = target; showTab(target); renderTabs(); ok()
            }
            "browser.tab.close" -> { val target = tabs.firstOrNull { it.id == params.optLong("id", -1) } ?: return fail("标签页不存在"); closeTab(target); ok() }
            "browser.tab.drag" -> { updateHtmlDropHighlight(params); ok() }
            "browser.tab.cancel" -> { tabDrag.cancel(); hoverDropHit = null; dropHighlight.cancel(); ok() }
            "browser.tab.drop" -> { dropHtmlTab(params); ok() }
            "browser.navigate" -> { val value = params.optString("value").trim(); if (value.isBlank()) return fail("请输入网址或搜索内容"); navigateFromInput(value); ok() }
            "browser.forward" -> { tab?.webView?.takeIf { !tab.isHome && it.canGoForward() }?.goForward(); ok() }
            "browser.home" -> { tab?.let(::showHome); ok() }
            "browser.window.new" -> { onOpenNewWindow(); ok() }
            "browser.bookmark" -> { bookmarkPage(); ok() }
            "browser.bookmarks" -> { showLibrary(BrowserLibraryStore.COLLECTION_BOOKMARKS); ok() }
            "browser.history" -> { showLibrary(BrowserLibraryStore.COLLECTION_HISTORY); ok() }
            "browser.downloads" -> { showDownloads(); ok() }
            "browser.share" -> { sharePageToBrowser(); ok() }
            "browser.find.open" -> { showFind(); ok() }
            "browser.find.close" -> { closeFind(); ok() }
            "browser.find" -> { findInput.setText(params.optString("value")); ok() }
            "browser.find.next" -> { tab?.webView?.findNext(params.optBoolean("forward", true)); ok() }
            "browser.homeDraft" -> {
                tab?.homeView?.search?.let { input ->
                    val value = params.optString("value")
                    input.setText(value)
                    val start = params.optInt("start", value.length).coerceIn(0, value.length)
                    val end = params.optInt("end", start).coerceIn(start, value.length)
                    input.setSelection(start, end)
                }
                ok()
            }
            "browser.engine" -> {
                searchEngine = searchEngines.firstOrNull { it.id == params.optInt("id", -1) } ?: return fail("搜索引擎不存在")
                prefs.edit().putInt("search_engine_id", searchEngine.id).apply(); refreshSearchEngineUi(); publishBrowserState(); ok()
            }
            "browser.library.search" -> {
                val collection = libraryCollection(params.optString("kind")) ?: return fail("记录类型无效")
                val offset = params.optInt("offset", 0).coerceAtLeast(0)
                val limit = params.optInt("limit", 50).coerceIn(1, 100)
                BrowserLibraryStore.search(context, collection, params.optString("query"), offset, limit) { result ->
                    result.fold(onSuccess = { page ->
                        val entries = JSONArray()
                        page.entries.forEach { entries.put(JSONObject().put("url", it.url).put("title", it.title).put("timestamp", it.timestamp)) }
                        done(Result.success(JSONObject().put("total", page.total).put("offset", page.offset).put("entries", entries)))
                    }, onFailure = { done(Result.failure(it)) })
                }
            }
            "browser.library.open" -> {
                val url = params.optString("url")
                if (Uri.parse(url).scheme !in listOf("http", "https")) return fail("网址无效")
                if (params.optBoolean("newTab")) openTab()
                navigate(url); ok()
            }
            "browser.library.remove", "browser.library.clear" -> {
                val collection = libraryCollection(params.optString("kind")) ?: return fail("记录类型无效")
                val callback: (Result<Unit>) -> Unit = { result -> result.fold(onSuccess = { ok() }, onFailure = { done(Result.failure(it)) }) }
                val bookmarks = collection == BrowserLibraryStore.COLLECTION_BOOKMARKS
                if (method == "browser.library.clear") {
                    if (bookmarks) BrowserLibraryStore.clearBookmarks(context, callback) else BrowserLibraryStore.clearHistory(context, callback)
                } else {
                    val url = params.optString("url")
                    if (bookmarks) BrowserLibraryStore.removeBookmark(context, url, callback) else BrowserLibraryStore.removeHistory(context, url, callback)
                }
            }
            "browser.library.edit" -> BrowserLibraryStore.editBookmark(context, params.optString("oldUrl"), params.optString("url").trim(),
                params.optString("title").trim().ifBlank { "未命名" }, System.currentTimeMillis()) { result ->
                result.fold(onSuccess = { ok() }, onFailure = { done(Result.failure(it)) })
            }
            "browser.downloads.list" -> BrowserDownloads.query(context) { result ->
                result.fold(onSuccess = { records ->
                    val list = JSONArray()
                    records.forEach { record -> list.put(JSONObject().put("id", record.id).put("title", record.title)
                        .put("fileName", record.fileName).put("status", record.status).put("reason", record.reason)
                        .put("bytesDownloaded", record.bytesDownloaded).put("totalBytes", record.totalBytes).put("active", record.isActive)) }
                    done(Result.success(list))
                }, onFailure = { done(Result.failure(it)) })
            }
            "browser.downloads.open" -> BrowserDownloads.openFile(context, params.optLong("id", -1)) { result ->
                result.fold(onSuccess = { file -> runCatching { onOpenDownloadedFile(file) }
                    .fold(onSuccess = { ok() }, onFailure = { done(Result.failure(it)) }) }, onFailure = { done(Result.failure(it)) })
            }
            "browser.downloads.cancel" -> BrowserDownloads.cancel(context, params.optLong("id", -1)) { result ->
                result.fold(onSuccess = { ok() }, onFailure = { done(Result.failure(it)) })
            }
            else -> fail("不支持的操作：$method")
        }
    }

    private fun libraryCollection(kind: String): Int? = when (kind) {
        "bookmarks" -> BrowserLibraryStore.COLLECTION_BOOKMARKS
        "history" -> BrowserLibraryStore.COLLECTION_HISTORY
        else -> null
    }

    private fun enabledPlugin(id: String): JSONObject? {
        val list = NekoSharedPlugins.list(context)
        for (i in 0 until list.length()) list.optJSONObject(i)?.let { if (it.optString("id") == id) return it }
        return null
    }

    private fun htmlScreenPosition(params: JSONObject): Pair<Float, Float> {
        val viewport = params.optDouble("viewportWidth", 0.0)
        val scale = if (viewport.isFinite() && viewport > 0 && shell.view.width > 0) shell.view.width / viewport else resources.displayMetrics.density.toDouble()
        val position = IntArray(2).also { shell.view.getLocationOnScreen(it) }
        return (position[0] + params.optDouble("x", 0.0) * scale).toFloat() to
            (position[1] + params.optDouble("y", 0.0) * scale).toFloat()
    }

    private fun updateHtmlDropHighlight(params: JSONObject) {
        val (x, y) = htmlScreenPosition(params)
        val tab = tabs.firstOrNull { it.id == params.optLong("id", -1) } ?: return
        val scale = shell.view.width / params.optDouble("viewportWidth", 1.0).coerceAtLeast(1.0)
        followTab(tab, x, y, (params.optDouble("dx", 0.0) * scale).toFloat(), (params.optDouble("dy", 0.0) * scale).toFloat())
        val hit = BrowserDropHitTest.hitTest(this, x, y, sourceWindowId())
        if (hit?.target?.windowId == hoverDropHit?.target?.windowId) return
        hoverDropHit = hit
        if (hit == null) dropHighlight.cancel() else dropHighlight.show(hit.frame)
    }

    private fun dropHtmlTab(params: JSONObject) {
        val tab = tabs.firstOrNull { it.id == params.optLong("id", -1) } ?: return
        val (x, y) = htmlScreenPosition(params)
        val viewport = params.optDouble("viewportWidth", 0.0)
        val scale = if (viewport.isFinite() && viewport > 0 && shell.view.width > 0) shell.view.width / viewport else resources.displayMetrics.density.toDouble()
        val dx = (params.optDouble("dx", 0.0) * scale).toFloat()
        val dy = (params.optDouble("dy", 0.0) * scale).toFloat()
        val hit = BrowserDropHitTest.hitTest(this, x, y, sourceWindowId())
        val panelPosition = IntArray(2).also { getLocationOnScreen(it) }
        if (mergeAtStrip(tab, x, y)) return
        if (hit != null) tabDrag.cancel() else followTab(tab, x, y, dx, dy)
        val bounds = tabDrag.finish()
        if (bounds != null) {
            hoverDropHit = null
            dropHighlight.cancel()
            detachTab(tab, bounds) { null }
            return
        }
        val outside = BrowserTabDragCoordinator.isCrossBrowserDrop(x, panelPosition[0].toFloat(), (panelPosition[0] + width).toFloat())
        hoverDropHit = null
        if (hit != null) {
            if (!tab.isHome && tab.url.startsWith("http") && openInDesktopBrowserWindow(hit, tab)) {
                dropHighlight.pulse(); postDelayed({ dropHighlight.clear() }, 260)
            } else { dropHighlight.cancel(); onStatus("空白标签页没有可发送的网址") }
        } else if (outside && abs(dx) >= abs(dy)) {
            dropHighlight.cancel()
            if (!tab.isHome && tab.url.startsWith("http")) detachToExternalBrowser(tab) else onStatus("空白标签页没有可发送的网址")
        } else if (abs(dy) > dp(52) && abs(dy) > abs(dx) * .65f) {
            dropHighlight.cancel()
            val origin = IntArray(2).also { shell.view.getLocationOnScreen(it) }
            val left = (origin[0] + (params.optDouble("left") + params.optDouble("dx")) * scale).toFloat()
            val top = (origin[1] + (params.optDouble("top") + params.optDouble("dy")) * scale).toFloat()
            val rect = RectF(left, top, left + (params.optDouble("width") * scale).toFloat(), top + (params.optDouble("height") * scale).toFloat())
            detachTab(tab) { rect }
        } else {
            dropHighlight.cancel()
            val from = tabs.indexOf(tab)
            val to = params.optInt("toIndex", from).coerceIn(0, tabs.lastIndex)
            if (from != to) { tabs.removeAt(from); tabs.add(to, tab); renderTabs() }
        }
    }

    private fun originOf(url: String): String {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = uri.host?.lowercase(Locale.ROOT) ?: return "$scheme:"
        val port = if (uri.port == -1) (if (scheme == "https") 443 else if (scheme == "http") 80 else -1) else uri.port
        return "$scheme://$host:$port"
    }

    private fun isCurrent(tab: BrowserTab, instance: String): Boolean =
        !disposed && tabs.any { it === tab } && !tab.isHome && tab.instanceId == instance

    private fun invalidateSource(tab: BrowserTab) {
        val previous = tab.instanceId
        tab.instanceId = UUID.randomUUID().toString()
        tab.agentResults.clear()
        onSourceInvalidated(windowId, previous)
    }

    /** Run only against the exact browser tab explicitly shared with this conversation. */
    fun agentAction(expectedInstance: String, action: String, args: JSONObject, done: (JSONObject) -> Unit) {
        val tab = tabs.firstOrNull { isCurrent(it, expectedInstance) }
            ?: return done(JSONObject().put("ok", false).put("action", action).put("windowId", windowId).put("error", "浏览器标签已关闭或来源已改变"))
        WebAppAutomation(tab.webView, windowId) { isCurrent(tab, it) }.execute(expectedInstance, action, args) { result ->
            if (isCurrent(tab, expectedInstance)) agentResult(expectedInstance, JSONObject().put("title", "hegimi · $action")
                .put("text", result.toString()).put("ok", result.optBoolean("ok")))
            done(result)
        }
    }

    fun agentResult(expectedInstance: String, result: JSONObject) {
        val tab = tabs.firstOrNull { isCurrent(it, expectedInstance) } ?: return
        tab.agentResults.add(result)
        if (tab === activeTab) shell.sendEvent("web.agentResult", result)
    }

    fun handleBack(): Boolean {
        if (!drawerOpen) return false
        shell.sendEvent("shell.back", JSONObject())
        return true
    }

    /** Current live tab metadata for the Agent workspace. */
    fun agentWorkspacePage(): Pair<String, String> = activeTab?.let { it.title to it.url } ?: ("浏览器" to "")

    /** Agent actions target this window's active tab, including while the window is minimized. */
    fun agentAction(action: String, selector: String, value: String, done: (ShellCommandResult) -> Unit) {
        val tab = activeTab
        if (disposed || tab == null) {
            done(ShellCommandResult(false, "错误：浏览器窗口已关闭")); return
        }
        if (action == "tabs") {
            val result = org.json.JSONArray()
            tabs.forEach { result.put(JSONObject().put("id", it.id).put("title", it.title).put("url", it.url).put("active", it === tab)) }
            done(ShellCommandResult(true, result.toString())); return
        }
        if (action == "select_tab") {
            val chosen = tabs.firstOrNull { it.id.toString() == value }
            if (chosen == null) done(ShellCommandResult(false, "错误：标签不存在"))
            else { closeTool(); activeTab = chosen; showTab(chosen); renderTabs(); done(ShellCommandResult(true, "已选择标签 ${chosen.id}")) }
            return
        }
        if (action == "navigate" || action == "new_tab" || (action == "type" && selector.isBlank())) {
            val url = value.trim().let { if (!it.contains("://") && !it.startsWith('/')) "https://$it" else it }
            val uri = Uri.parse(url)
            if (!isWeb(url) || uri.host.isNullOrBlank() || uri.userInfo != null) {
                done(ShellCommandResult(false, "错误：仅支持 http/https 地址")); return
            }
            closeTool()
            if (action == "new_tab") openUrlInNewTab(url) else navigate(url)
            done(ShellCommandResult(true, "已开始导航，加载完成后可用 observe 查看"))
            return
        }
        when (action) {
            "search" -> return done(ShellCommandResult(true, searchInNewTab(value)))
            "close_tab" -> { closeTab(tab); return done(ShellCommandResult(true, "已关闭当前标签")) }
            "back" -> { goBack(); return done(ShellCommandResult(true, "已返回")) }
            "forward" -> {
                if (tab.document != null || !tab.webView.canGoForward()) return done(ShellCommandResult(false, "错误，无法前进"))
                tab.webView.goForward()
                return done(ShellCommandResult(true, "已前进"))
            }
            "reload" -> { reloadTab(tab); return done(ShellCommandResult(true, "已请求重新加载")) }
        }
        if (tab.document != null) {
            return done(ShellCommandResult(action == "observe", if (action == "observe")
                JSONObject().put("title",tab.title).put("document",true).toString() else "错误，文档不支持网页操作"))
        }
        if (tab.isHome) {
            done(ShellCommandResult(false, "错误：当前为原生新标签页；请先导航到网页")); return
        }
        val selectorJson = JSONObject.quote(selector)
        val valueJson = JSONObject.quote(value)
        val body = when (action) {
            "observe" -> """
                const visible = e => { const r=e.getBoundingClientRect(), s=getComputedStyle(e); return r.width>0 && r.height>0 && s.visibility!=='hidden' && s.display!=='none'; };
                const path = e => { if(e.id) return '#'+CSS.escape(e.id); const a=[]; while(e && e.nodeType===1 && e!==document.documentElement) { let n=e.localName, p=e.parentElement; if(p) n+=':nth-child('+(Array.prototype.indexOf.call(p.children,e)+1)+')'; a.unshift(n); e=p; } return a.join(' > '); };
                const root = selector ? document.querySelector(selector) : document.body;
                if(!root) throw Error('selector not found');
                const nodes = Array.from(root.querySelectorAll('a,button,input,textarea,select,[role],h1,h2,h3')).filter(visible).slice(0,200).map(e => ({selector:path(e),tag:e.localName,role:e.getAttribute('role'),text:(e.innerText || e.getAttribute('aria-label') || e.getAttribute('placeholder') || '').trim().slice(0,300),value:e.type==='password' ? '[password]' : (e.value || '').slice(0,300),href:e.href || null}));
                return {url:location.href,title:document.title,text:(root.innerText || '').slice(0,12000),elements:nodes};
            """.trimIndent()
            "click" -> "const e=document.querySelector(selector); if(!e) throw Error('selector not found'); e.scrollIntoView({block:'center'}); e.click(); return {clicked:true};"
            "type" -> "const e=document.querySelector(selector); if(!e) throw Error('selector not found'); e.focus(); if(e.isContentEditable) { e.textContent=value; e.dispatchEvent(new Event('input',{bubbles:true})); return {typed:true}; } const p=e instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype; const d=Object.getOwnPropertyDescriptor(p,'value'); if(!d || !d.set) throw Error('element is not an input'); d.set.call(e,value); e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true})); return {typed:true};"
            "select" -> "const e=document.querySelector(selector); if(!(e instanceof HTMLSelectElement)) throw Error('selector is not a select'); e.value=value; e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true})); return {value:e.value};"
            "scroll" -> """
                const target = selector ? document.querySelector(selector) : null;
                if (selector && !target) throw Error('selector not found');
                const delta = Number(value);
                if (!Number.isFinite(delta)) throw Error('scroll value must be a number');
                const current = () => target ? target.scrollTop : window.scrollY;
                const before = current();
                const options = {left: 0, top: delta, behavior: 'instant'};
                if (target) target.scrollBy(options); else window.scrollBy(options);
                const after = current();
                return {scrolled: after - before, position: after};
            """.trimIndent()
            else -> { done(ShellCommandResult(false, "错误：不支持浏览器操作 $action")); return }
        }
        val script = "(function(){try{const selector=$selectorJson,value=$valueJson; $body }catch(e){return {error:String(e)};}})()"
        val revision = tab.pageRevision
        tab.webView.evaluateJavascript(script) { raw ->
            if (activeTab !== tab || tab.pageRevision != revision || disposed)
                return@evaluateJavascript done(ShellCommandResult(false, "错误，页面已切换"))
            val result = runCatching { JSONObject(raw) }.getOrNull()
            if (result?.has("error") == true) done(ShellCommandResult(false, "错误：${result.optString("error")}"))
            else done(ShellCommandResult(true, raw ?: "null"))
        }
    }

    fun dispose() {
        tabDrag.cancel()
        if (disposed) return
        disposed = true
        NekoSharedPlugins.removeChangeListener(pluginChangeListener)
        tabs.toList().forEach(::invalidateSource)
        shell.dispose()
        disposeTool()
        AppMotion.cancel(webHost)
        tabs.toList().forEach { it.document?.dispose(); destroyWebView(it.webView) }
        tabs.clear()
        tabChips.clear()
        tabRow.removeAllViews()
        activeTab = null
        webHost.removeAllViews()
    }

    private fun destroyWebView(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.onPause()
        webView.removeAllViews()
        webView.destroy()
    }

    /** Host-only label for status messages so the console never receives full URLs with query data. */
    private fun browserHost(url: String): String =
        Uri.parse(url).host.orEmpty()

    private fun compactIconButton(@DrawableRes iconRes: Int, sizeDp: Int, description: String): MaterialButton =
        io.github.androiddesktop.BuiltinMaterialActions.icon(context, iconRes, description).apply {
            minimumWidth = dp(sizeDp)
            minimumHeight = dp(sizeDp)
        }

    private fun compactButton(label: String, sizeDp: Int): MaterialButton = MaterialButton(context).apply {
        text = label
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        insetTop = 0
        insetBottom = 0
        setPadding(0, 0, 0, 0)
        cornerRadius = dp(sizeDp / 2)
        backgroundTintList = ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 64))
        setTextColor(Material3Tokens.OnSurfaceVariant)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

        private companion object {
        const val HOME_ENGINE_TAG = "androiddesktop.browser.home.engine"
        const val HOME_ENGINE_TITLE_TAG = "androiddesktop.browser.home.engine.title"
        const val HOME_SEARCH_TAG = "androiddesktop.browser.home.search"
        const val HOME_SEARCH_BOX_TAG = "androiddesktop.browser.home.searchbox"
    }
}

/** An ephemeral UI handoff within the host Activity; never persisted in saved state. */
class BrowserTabTransfer internal constructor(
    internal val webView: WebView,
    internal val homeView: AndroidDesktopBrowserPanel.HomeView,
    internal val title: String,
    internal val url: String,
    internal val isHome: Boolean,
    internal val favicon: Bitmap?,
    internal val launchOriginRect: RectF?,
) {
    internal var dragBounds: android.graphics.Rect? = null
}


