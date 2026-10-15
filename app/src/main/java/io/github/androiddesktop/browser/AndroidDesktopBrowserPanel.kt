package io.github.androiddesktop.browser

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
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
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.MotionTokens
import io.github.androiddesktop.UiDpiUpdater
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.KotlinDesignActionMenu

import io.github.androiddesktop.R
import java.util.Locale
import kotlin.math.abs

/**
 * Androiddesktop's native browser surface.
 *
 * Each [BrowserTab] owns exactly one Android system WebView. The new-tab page is a native Material
 * view and is never loaded through WebView. A detached tab transfers its live WebView to another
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
) : LinearLayout(context) {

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
    )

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
    private val tabs = mutableListOf<BrowserTab>()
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
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(24))
        addView(engineButton, LayoutParams(dp(48), dp(48)))
        addView(addressInput, LayoutParams(0, dp(48), 1f))
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)

                addView(tabScroll, LayoutParams(LayoutParams.MATCH_PARENT, dp(54)))
        buildToolbar()
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, dp(60)))
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(2)))
        addView(findBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(webHost, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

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
                    if (tab.isHome) showHome(tab) else tab.webView.reload()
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
            setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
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
                if (activeTab === tab && done) findCount.text = if (count == 0) "0/0" else "${index + 1}/$count"
            }
            setDownloadListener { url, userAgent, disposition, mime, _ ->
                val request = BrowserDownloadRequest(url, userAgent, disposition, mime, CookieManager.getInstance().getCookie(url))
                BrowserDownloads.enqueue(context, request) { result ->
                    if (!disposed) result.onSuccess { onStatus("下载已加入系统任务") }.onFailure { onStatus("下载失败：${it.message}") }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase(Locale.ROOT)
                    if (scheme == "http" || scheme == "https") return false
                    return try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    } catch (_: ActivityNotFoundException) {
                        onStatus("没有应用可打开外部链接 · ${uri.host ?: uri.scheme.orEmpty()}")
                        true
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    tab.isHome = false
                    tab.url = url.orEmpty()
                    if (favicon != null) tab.favicon = favicon
                    if (activeTab === tab && toolPanel == null) {
                        addressInput.setText(tab.url)
                                                this@AndroidDesktopBrowserPanel.progress.visibility = VISIBLE
                        showTab(tab)
                    }
                    renderTabs()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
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
                    onStatus("浏览器加载完成 · ${browserHost(tab.url)}")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (activeTab === tab && toolPanel == null) {
                        this@AndroidDesktopBrowserPanel.progress.progress = newProgress
                        this@AndroidDesktopBrowserPanel.progress.visibility = if (newProgress in 0..99) VISIBLE else GONE
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val normalized = title?.trim().orEmpty()
                    if (normalized.isNotBlank()) {
                        tab.title = normalized
                        renderTabs()
                    }
                }

                override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                    if (icon != null) {
                        tab.favicon = icon
                        renderTabs()
                    }
                }

                override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                    val message = resultMsg ?: return false
                    val transport = message.obj as? WebView.WebViewTransport ?: return false
                    val activate = windowForeground && toolPanel == null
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
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(28), ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 120))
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
            cornerRadius = dp(16)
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
                entry.view.background = Material3Tokens.surface(
                    if (active) Material3Tokens.SurfaceContainerHigh else Material3Tokens.SurfaceContainerLow,
                    dp(12),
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
                    val left = originLeft + dx
                    target.translationX = left - target.left
                    target.translationY = dy
                    target.alpha = 0.82f
                    val from = tabs.indexOf(tab)
                    val center = left + target.width / 2f
                    targetIndex = tabs.indices.count { index ->
                        index != from && tabChips.getValue(tabs[index].id).view.let { center > it.left + it.width / 2f }
                    }
                    val step = target.width + dp(5)
                    tabs.forEachIndexed { index, current ->
                        if (current === tab) return@forEachIndexed
                        val shift = when {
                            from < targetIndex && index in (from + 1)..targetIndex -> -step.toFloat()
                            from > targetIndex && index in targetIndex until from -> step.toFloat()
                            else -> 0f
                        }
                        val chip = tabChips.getValue(current.id).view
                        chip.animate().translationX(shift).setDuration(AppMotion.duration(context, 140))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activeId) {
                        activeId = -1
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
                    if (abs(target.translationY) > dp(52) && abs(target.translationY) > abs(target.translationX) * 0.65f) {
                        val origin = chipScreenRect(target)
                        settleTabs()
                        detachTab(tab) { origin }
                    } else commitReorder(tab, targetIndex)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    target.removeCallbacks(armDrag)
                    activeId = -1
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    settleTabs()
                    true
                }
                else -> true
            }
        }
    }

    private fun settleTabs() {
        tabChips.values.forEach { entry ->
            AppMotion.cancel(entry.view)
            entry.view.animate().translationX(0f).translationY(0f).alpha(1f)
                .setDuration(AppMotion.duration(context, 180)).setInterpolator(MotionTokens.EaseOut).start()
        }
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
                        .setDuration(AppMotion.duration(context, 180)).setInterpolator(MotionTokens.EaseOut).start()
                }
            }
        }
    }

    private fun chipScreenRect(chip: View): RectF {
        val location = IntArray(2).also(chip::getLocationOnScreen)
        return RectF(location[0].toFloat(), location[1].toFloat(),
            (location[0] + chip.width).toFloat(), (location[1] + chip.height).toFloat())
    }

    private fun detachTab(tab: BrowserTab, origin: () -> RectF?) {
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
        onDetachTab(transfer)
        onStatus("标签已拖出为新窗口 · ${browserHost(tab.url)}")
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
        val content = if (tab.isHome) tab.homeView.root else tab.webView
        AppMotion.swapContent(webHost, content)
        addressInput.setText(if (tab.isHome) "" else tab.url)
        addressInput.hint = searchEngine.homeHint
        progress.progress = tab.webView.progress
        progress.visibility = if (!tab.isHome && tab.webView.progress in 0..99) VISIBLE else GONE
    }

    fun setForeground(foreground: Boolean) {
        windowForeground = foreground
        (toolPanel as? BrowserDownloadsPanel)?.setForeground(foreground)
        tabs.forEach { tab ->
            if (foreground && toolPanel == null && tab === activeTab && !tab.isHome) tab.webView.onResume() else tab.webView.onPause()
        }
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
                event.keyCode == KeyEvent.KEYCODE_ESCAPE && toolPanel != null -> { closeTool(); return true }
                event.keyCode == KeyEvent.KEYCODE_ESCAPE && findBar.visibility == VISIBLE -> { closeFind(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_F -> { showFind(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_D -> { bookmarkPage(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_H -> { showLibrary(BrowserLibraryStore.COLLECTION_HISTORY); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_J -> { showDownloads(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_T -> { openTab(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_W -> { activeTab?.let(::closeTab); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_N -> { onOpenNewWindow(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_L -> { closeTool(); addressInput.requestFocus(); addressInput.selectAll(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_TAB -> {
                    closeTool()
                    closeFind()
                    val index = tabs.indexOf(activeTab)
                    val next = Math.floorMod(index + if (event.isShiftPressed) -1 else 1, tabs.size)
                    activeTab = tabs[next]; showTab(tabs[next]); renderTabs(); return true
                }
                event.keyCode == KeyEvent.KEYCODE_F5 -> { activeTab?.webView?.reload(); return true }
                event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> { goBack(); return true }
                event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    activeTab?.webView?.takeIf { it.canGoForward() }?.goForward(); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showHome(tab: BrowserTab) {
        tab.webView.stopLoading()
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
        if (tab.webView.canGoBack()) tab.webView.goBack() else showHome(tab)
    }

    private fun navigateFromInput(raw: String) {
        val input = raw.trim()
        if (input.isBlank()) return
        navigate(resolveInput(input))
    }

    private fun navigate(url: String) {
        val tab = activeTab ?: return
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
                activeTab?.let { tab -> if (tab.isHome) showHome(tab) else tab.webView.reload() }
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
                KotlinDesignActionMenu.Item(4, "关闭当前标签页", iconRes = R.drawable.ic_browser_close_24, destructive = true) { activeTab?.let(::closeTab) },
            ),
        )
    }

    private fun showFind() {
        closeTool()
        if (activeTab?.isHome != false) return
        findBar.visibility = VISIBLE
        findInput.requestFocus()
        activeTab?.webView?.findAllAsync(findInput.text.toString())
    }

    private fun closeFind() {
        activeTab?.webView?.clearMatches()
        findBar.visibility = GONE
        findCount.text = ""
    }

    private fun bookmarkPage() {
        val tab = activeTab ?: return
        if (tab.isHome) return
        BrowserLibraryStore.addBookmark(context, tab.url, tab.title, System.currentTimeMillis()) { result ->
            if (!disposed) result.onSuccess { onStatus("已添加到收藏夹") }.onFailure { onStatus("收藏失败：${it.message}") }
        }
    }

    private fun showLibrary(collection: Int) {
        showTool(BrowserLibraryPanel(context, dialogHost, collection,
            onOpen = { url, newTab -> closeTool(); if (newTab) openTab(); navigate(url) }, onClose = ::closeTool))
    }

    private fun showDownloads() {
        showTool(BrowserDownloadsPanel(context, onOpenDownloadedFile, ::closeTool, onStatus))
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
        tabScroll.visibility = VISIBLE
        toolbar.visibility = VISIBLE
        activeTab?.let(::showTab)
    }

    fun dispose() {
        disposed = true
        disposeTool()
        AppMotion.cancel(webHost)
        tabs.toList().forEach { destroyWebView(it.webView) }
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
        compactButton("", sizeDp).apply {
            icon = ContextCompat.getDrawable(context, iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            iconPadding = 0
            iconSize = dp(20)
            contentDescription = description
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
)


