package io.github.androiddesktop.browser

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebView
import io.github.androiddesktop.NekoSharedPlugins
import org.json.JSONArray
import org.json.JSONObject

internal enum class BrowserFeature(val key: String, val title: String, val detail: String) {
    Home("home", "主页外观", "图片、视频、模糊与快捷入口"),
    Library("library", "收藏与历史", "书签栏、地址建议与访问记录"),
    Downloads("downloads", "下载管理", "接收新下载，查看和取消任务"),
    Cookies("cookies", "Cookie 导入工具", "从本机文件导入当前网站的 Cookie"),
    Passwords("passwords", "网站密码簿", "设备验证后保存和填入账号"),
    Sites("sites", "网站偏好", "文字大小、图片和第三方 Cookie"),
    Find("find", "页内查找", "查找网页文字并跳转"),
    Share("share", "分享网页", "通过系统分享当前链接"),
    Documents("documents", "PDF 阅读器", "在标签页内预览 PDF 文件"),
    Agent("agent", "hegimi 扩展", "已授权的插件面板、主页入口和网站规则"),
}

internal class BrowserPlugins(
    context: Context,
    val prefs: SharedPreferences,
    private val changed: () -> Unit,
    status: (String) -> Unit,
    openFile: (BrowserDownloadFile) -> Unit,
) {
    private val app = context.applicationContext
    private var closed = false
    private val observer = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!closed && (key?.startsWith("plugin.") == true || key == "show_bookmarks_bar")) changed()
    }
    val library = BrowserLibraryPlugin(context, status) { active(BrowserFeature.Library) }
    val downloads = BrowserDownloadPlugin(context, status, { active(BrowserFeature.Downloads) }, openFile)
    val home = BrowserHomePlugin(context, prefs, status)
    val sites = BrowserSitePlugin(prefs)
    val share = BrowserSharePlugin(status) { active(BrowserFeature.Share) }

    fun showMenuItem(id: Int) = when (id) {
        20, 21, 22 -> active(BrowserFeature.Library)
        23 -> active(BrowserFeature.Downloads)
        24 -> active(BrowserFeature.Find)
        25 -> active(BrowserFeature.Share)
        else -> true
    }
    private var rules = emptyList<JSONObject>()

    init {
        prefs.registerOnSharedPreferenceChangeListener(observer)
        refreshRules()
    }

    fun active(feature: BrowserFeature) = !closed && prefs.getBoolean("plugin." + feature.key, true)

    fun enable(feature: BrowserFeature, enabled: Boolean) {
        prefs.edit().putBoolean("plugin." + feature.key, enabled).apply()
    }

    fun refreshRules() {
        rules = if (!active(BrowserFeature.Agent)) emptyList() else {
            val list = NekoSharedPlugins.list(app)
            (0 until list.length()).mapNotNull { list.getJSONObject(it).optJSONObject("browser") }
        }
    }

    fun configure(view: WebView, url: String) {
        sites.apply(view, url, active(BrowserFeature.Sites), rules)
    }

    fun state(): JSONObject {
        val result = JSONObject()
        BrowserFeature.entries.forEach { result.put(it.key, active(it)) }
        val links = JSONArray()
        if (active(BrowserFeature.Home)) {
            rules.forEach {
                if (it.has("homeTitle")) result.put("homeTitle", it.getString("homeTitle"))
                if (it.has("shortcutUrl")) links.put(JSONObject().put("title", it.getString("shortcutTitle"))
                    .put("url", it.getString("shortcutUrl")))
            }
            result.put("background", home.hasMedia)
            result.put("quick", prefs.getBoolean("plugin.quick", true))
            result.put("brand", prefs.getBoolean("plugin.brand", true))
        }
        return result.put("shortcuts", links)
    }

    fun allows(method: String): Boolean {
        val feature = when {
            method.startsWith("browser.download") -> BrowserFeature.Downloads
            method.startsWith("browser.library") || method.startsWith("browser.bookmark") ||
                method == "browser.history" || method == "browser.bar.toggle" -> BrowserFeature.Library
            method.startsWith("browser.find") -> BrowserFeature.Find
            method == "browser.share" -> BrowserFeature.Share
            method == "browser.cookies" -> BrowserFeature.Cookies
            method == "browser.passwords" -> BrowserFeature.Passwords
            method.startsWith("plugins.") || method == "web.sendToAgent" -> BrowserFeature.Agent
            else -> return !closed
        }
        return active(feature)
    }

    fun dispose() {
        closed = true
        prefs.unregisterOnSharedPreferenceChangeListener(observer)
        home.dispose()
    }
}

internal class BrowserSitePlugin(private val prefs: SharedPreferences) {
    fun apply(view: WebView, url: String, enabled: Boolean, rules: List<JSONObject>) {
        val site = BrowserPasswordVault.origin(url)
        val zoom = rules.lastOrNull { it.optString("siteOrigin") == site }?.optInt("textZoom") ?: 100
        val size = if (enabled) prefs.getInt("plugin.zoom.$site", zoom) else 100
        if (view.settings.textZoom != size) view.settings.textZoom = size
        val images = !enabled || prefs.getBoolean("plugin.images.$site", true)
        if (view.settings.loadsImagesAutomatically != images) view.settings.loadsImagesAutomatically = images
        val cookies = android.webkit.CookieManager.getInstance()
        val allowThirdParty = enabled && site != null && prefs.getBoolean("plugin.thirdParty.$site", false)
        if (cookies.acceptThirdPartyCookies(view) != allowThirdParty) {
            cookies.setAcceptThirdPartyCookies(view, allowThirdParty)
        }
    }
}
