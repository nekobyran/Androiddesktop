package io.github.androiddesktop.browser

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Message
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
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
import android.widget.Space
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.MotionTokens
import io.github.androiddesktop.UiDpiUpdater
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.KotlinDesignActionMenu

import io.github.androiddesktop.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Androiddesktop's native browser surface.
 *
 * Each [BrowserTab] owns exactly one Android system WebView. The new-tab page is a native Material
 * view and is never loaded through WebView. A detached tab transfers its live WebView to another
 * panel in the same Activity. The receiving panel owns its callbacks and eventual destruction.
 */
class AndroidDesktopBrowserPanel(
    context: Context,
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
        val homeView: View,
        var title: String = "新标签页",
        var url: String = "",
        var isHome: Boolean = true,
        var favicon: Bitmap? = null,
    )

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
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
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
        addView(webHost, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        addressInput.setOnEditorActionListener { _, actionId, event ->
            val go = actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (go) navigateFromInput(addressInput.text?.toString().orEmpty())
            go
        }
        addressInput.setOnFocusChangeListener { _, focused ->
            if (focused) addressInput.post { addressInput.selectAll() }
        }

        val tab = createTab(showHome = initialTab?.isHome ?: true, activate = true, transfer = initialTab)
        renderTabs()
        showTab(tab)
    }

        private fun buildToolbar() {
                val back = compactIconButton(R.drawable.ic_browser_back_24, 48, "后退").apply {
            setOnClickListener { goBack() }
        }
        val forward = compactIconButton(R.drawable.ic_browser_forward_24, 48, "前进").apply {
            setOnClickListener { activeTab?.webView?.takeIf { !activeTab!!.isHome && it.canGoForward() }?.goForward() }
        }
        val reload = compactIconButton(R.drawable.ic_browser_refresh_24, 48, "刷新").apply {
            setOnClickListener {
                activeTab?.let { tab ->
                    if (tab.isHome) showHome(tab) else tab.webView.reload()
                }
            }
        }
        val home = compactIconButton(R.drawable.ic_browser_home_24, 48, "主页").apply {
            setOnClickListener { activeTab?.let(::showHome) }
        }
        val menu = compactIconButton(R.drawable.ic_browser_more_24, 48, "浏览器菜单").apply {
            setOnClickListener { showBrowserMenu(this) }
        }


        toolbar.addView(back, LayoutParams(dp(48), dp(48)))
        toolbar.addView(forward, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
        toolbar.addView(reload, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
        toolbar.addView(home, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
        toolbar.addView(addressBox, LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        toolbar.addView(menu, LayoutParams(dp(48), dp(48)))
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
            homeView = createNativeHomeView(),
            title = transfer?.title ?: context.getString(R.string.browser_new_tab),
            url = transfer?.url.orEmpty(),
            isHome = showHome,
            favicon = transfer?.favicon,
        )
        tabs += tab
        bindTab(tab)
        if (activate) activeTab = tab
        return tab
    }

    private fun bindTab(tab: BrowserTab) {
        tab.webView.apply {
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase(Locale.ROOT)
                    if (scheme == "http" || scheme == "https") return false
                    return try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    } catch (_: ActivityNotFoundException) {
                        onStatus("没有应用可打开外部链接 · $uri")
                        true
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    tab.isHome = false
                    tab.url = url.orEmpty()
                    if (favicon != null) tab.favicon = favicon
                    if (activeTab === tab) {
                        addressInput.setText(tab.url)
                                                this@AndroidDesktopBrowserPanel.progress.visibility = VISIBLE
                        showTab(tab)
                    }
                    renderTabs()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    tab.url = url.orEmpty()
                    if (activeTab === tab) {
                        addressInput.setText(tab.url)
                        this@AndroidDesktopBrowserPanel.progress.visibility = GONE
                    }
                    onStatus("浏览器加载完成 · ${tab.url}")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        if (activeTab === tab) {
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
                    val child = createTab(showHome = false, activate = true)
                    val transport = message.obj as? WebView.WebViewTransport ?: return false
                    transport.webView = child.webView
                    message.sendToTarget()
                    renderTabs()
                    showTab(child)
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    tabs.firstOrNull { it.webView === window }?.let(::closeTab)
                }
            }
        }
    }

    private fun createNativeHomeView(): View {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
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
            setOnClickListener { showSearchEngineMenu(this) }
        }
        val searchBox = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(28), ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 120))
            elevation = dp(2).toFloat()
            addView(homeEngine, LayoutParams(dp(44), dp(44)))
            addView(search, LayoutParams(0, dp(50), 1f))
        }
        search.setOnEditorActionListener { _, actionId, event ->
            val go = actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (go) navigateFromInput(search.text?.toString().orEmpty())
            go
        }

        val quickRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(
            "Bing" to "https://www.bing.com",
            "GitHub" to "https://github.com",
            "Wikipedia" to "https://www.wikipedia.org",
        ).forEachIndexed { index, (label, url) ->
            addQuickLink(quickRow, label, url, index > 0)
        }

        content.addView(logo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        content.addView(searchBox, LayoutParams(dp(560), dp(50)).apply { topMargin = dp(18) })
        content.addView(quickRow, LayoutParams(LayoutParams.WRAP_CONTENT, dp(70)).apply { topMargin = dp(10) })

        root.addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return root
    }

    private fun addQuickLink(row: LinearLayout, label: String, url: String, withMargin: Boolean) {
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
            setOnClickListener { navigate(url) }
        }
        row.addView(button, LayoutParams(dp(118), dp(48)).apply { if (withMargin) marginStart = dp(8) })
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
        val tab = createTab(showHome = true, activate = true)
        renderTabs()
        showTab(tab)
        tabScroll.post { tabScroll.fullScroll(HorizontalScrollView.FOCUS_RIGHT) }
    }

    private fun installDetachGesture(view: View, tab: BrowserTab) {
        var downRawX = 0f
        var downRawY = 0f
        var detachArmed = false
        var dragging = false
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    detachArmed = false
                    dragging = false
                    target.animate().cancel()
                    target.parent?.requestDisallowInterceptTouchEvent(true)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        target.translationX = dx
                        target.translationY = dy
                        detachArmed = abs(dy) > dp(52) && abs(dy) > abs(dx) * 0.65f
                        target.alpha = if (detachArmed) 0.58f else 0.82f
                        true
                    } else false
                }
                MotionEvent.ACTION_UP -> {
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    target.animate().translationX(0f).translationY(0f).alpha(1f)
                        .setDuration(AppMotion.duration(context, 120L)).setInterpolator(MotionTokens.EaseOut).start()
                    if (detachArmed) {
                        detachTab(tab)
                        true
                    } else if (dragging) {
                        val from = tabs.indexOf(tab)
                        val to = (from + ((event.rawX - downRawX) / dp(215)).roundToInt()).coerceIn(0, tabs.lastIndex)
                        if (from != to) { tabs.removeAt(from); tabs.add(to, tab); renderTabs() }
                        true
                    } else false
                }
                MotionEvent.ACTION_CANCEL -> {
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    target.animate().translationX(0f).translationY(0f).alpha(1f)
                        .setDuration(AppMotion.duration(context, 120L)).setInterpolator(MotionTokens.EaseOut).start()
                    false
                }
                else -> false
            }
        }
    }

    private fun detachTab(tab: BrowserTab) {
        val last = tabs.size == 1
        val transfer = BrowserTabTransfer(tab.webView, tab.title, tab.url, tab.isHome, tab.favicon)
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
        removeTab(tab, destroyWebView = false)
        onDetachTab(transfer)
        onStatus("标签已拖出为新窗口 · ${tab.title}")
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
        if (destroyWebView) destroyWebView(tab.webView)
        if (wasActive) {
            activeTab = tabs.getOrNull(index.coerceAtMost(tabs.lastIndex)) ?: tabs.lastOrNull()
            activeTab?.let(::showTab)
        }
        renderTabs()
    }

    private fun showTab(tab: BrowserTab) {
        tabs.forEach { other ->
            if (other === tab && !tab.isHome && windowForeground) other.webView.onResume() else other.webView.onPause()
        }
        val content = if (tab.isHome) tab.homeView else tab.webView
        if (content.parent !== webHost) {
            webHost.removeAllViews()
            (content.parent as? ViewGroup)?.removeView(content)
            webHost.addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        addressInput.setText(if (tab.isHome) "" else tab.url)
        addressInput.hint = searchEngine.homeHint
        progress.progress = tab.webView.progress
        progress.visibility = if (!tab.isHome && tab.webView.progress in 0..99) VISIBLE else GONE
    }

    fun setForeground(foreground: Boolean) {
        windowForeground = foreground
        tabs.forEach { tab ->
            if (foreground && tab === activeTab && !tab.isHome) tab.webView.onResume() else tab.webView.onPause()
        }
    }

    fun updateInactiveDisplayMetrics(previous: android.util.DisplayMetrics, current: android.util.DisplayMetrics) {
        tabs.forEach { tab ->
            if (tab.homeView.parent == null) UiDpiUpdater.update(tab.homeView, previous, current)
            if (tab.webView.parent == null) tab.webView.dispatchConfigurationChanged(resources.configuration)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when {
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_T -> { openTab(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_W -> { activeTab?.let(::closeTab); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_N -> { onOpenNewWindow(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_L -> { addressInput.requestFocus(); addressInput.selectAll(); return true }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_TAB -> {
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
        onStatus("浏览器导航 · $url")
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
            tab.homeView.findViewWithTag<TextView>(HOME_ENGINE_TITLE_TAG)?.text = searchEngine.title
            tab.homeView.findViewWithTag<MaterialButton>(HOME_ENGINE_TAG)?.text = searchEngine.shortLabel
            findEditTexts(tab.homeView).forEach { it.hint = searchEngine.homeHint }
        }
    }

    private fun findEditTexts(view: View): List<EditText> {
        if (view is EditText) return listOf(view)
        if (view !is ViewGroup) return emptyList()
        val result = ArrayList<EditText>()
        for (index in 0 until view.childCount) result += findEditTexts(view.getChildAt(index))
        return result
    }

    private fun showBrowserMenu(anchor: View) {
        KotlinDesignActionMenu.show(
            anchor = anchor,
            items = listOf(
                KotlinDesignActionMenu.Item(1, "新建标签页", iconRes = R.drawable.ic_browser_add_24) {
                    val tab = createTab(showHome = true, activate = true)
                    renderTabs()
                    showTab(tab)
                },
                KotlinDesignActionMenu.Item(2, "新建窗口", iconRes = R.drawable.ic_open_24) { onOpenNewWindow() },
                KotlinDesignActionMenu.Item(3, "打开主页", iconRes = R.drawable.ic_browser_home_24) { activeTab?.let(::showHome) },
                KotlinDesignActionMenu.Item(4, "关闭当前标签页", iconRes = R.drawable.ic_browser_close_24, destructive = true) { activeTab?.let(::closeTab) },
            ),
        )
    }

    fun dispose() {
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
    }
}

/** An ephemeral UI handoff within the host Activity; never persisted in saved state. */
class BrowserTabTransfer internal constructor(
    internal val webView: WebView,
    internal val title: String,
    internal val url: String,
    internal val isHome: Boolean,
    internal val favicon: Bitmap?,
)


