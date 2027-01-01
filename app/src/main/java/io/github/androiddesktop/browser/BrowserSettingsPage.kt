package io.github.androiddesktop.browser

import android.content.Context
import android.os.Build
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import io.github.androiddesktop.AppWindowDialog
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.PreferenceList
import io.github.androiddesktop.PreferenceRow
import io.github.androiddesktop.R
import io.github.androiddesktop.browser.BrowserFeature.*

internal class BrowserSettingsPage(
    context: Context,
    private val plugins: BrowserPlugins,
    private val tools: BrowserPrivateTools,
    private val site: String?,
    private val engines: List<String>,
    private val selectedEngine: () -> String,
    private val selectEngine: (Int) -> Unit,
    private val manage: () -> Unit,
    private val back: () -> Unit,
) : ScrollView(context) {
    private val rows = PreferenceList(context)
    private val prefs = plugins.prefs
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private fun row() = PreferenceRow(context, { Material3Tokens.surfaces }, Material3Tokens.OnSurface)

    init {
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        addView(rows, LayoutParams(-1, -2))
        render()
    }

    private fun section(name: String) {
        rows.addView(TextView(context).apply {
            text = name
            textSize = 15f
            setTextColor(Material3Tokens.Primary)
            setPadding(dp(16), dp(20), dp(8), dp(10))
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
    }

    private fun action(title: String, info: String, icon: Int, run: () -> Unit) {
        rows.addView(row().action(title, info, icon, run))
    }

    private fun toggle(name: String, info: String, checked: Boolean, save: (Boolean) -> Unit) {
        rows.addView(row().toggle({ _, _, _ -> View(context) }, name, info, checked) { control ->
            control.setOnCheckedChangeListener { _, enabled -> save(enabled) }
        })
    }

    private fun preference(name: String, key: String, initial: Boolean, info: String = "") {
        toggle(name, info, prefs.getBoolean(key, initial)) { prefs.edit().putBoolean(key, it).apply() }
    }

    private fun number(title: String, key: String, values: List<Int>, initial: Int, unit: String) {
        rows.addView(row().choice({ _, _, _ -> View(context) }, title, values, prefs.getInt(key, initial),
            { "$it$unit" }) { value -> prefs.edit().putInt(key, value).apply() })
    }

    fun render() {
        val position = scrollY
        rows.removeAllViews()
        action("浏览器设置", "返回当前标签页", R.drawable.ic_browser_back_24, back)
        section("浏览")
        action("搜索引擎", selectedEngine(), R.drawable.ic_search_24) {
            AppWindowDialog(context).setTitle("搜索引擎").setItems(engines.toTypedArray()) { _, index ->
                selectEngine(index)
                render()
            }.show()
        }
        if (plugins.active(Library)) preference("显示书签栏", "show_bookmarks_bar", true, "桌面模式")
        if (plugins.active(Home)) {
            section("主页外观")
            action("选择背景图", "从设备选择图片", R.drawable.ic_desktop_file_image_24) { tools.media(false) }
            action("选择背景视频", "静音循环，离开主页暂停", R.drawable.ic_desktop_file_video_24) { tools.media(true) }
            if (prefs.contains("plugin.media")) {
                action("移除背景", "恢复主题背景", R.drawable.ic_delete_24) {
                    prefs.edit().remove("plugin.media").remove("plugin.video").apply()
                    render()
                }
            }
            if (Build.VERSION.SDK_INT >= 31) number("背景模糊", "plugin.blur", listOf(0, 4, 8, 12, 16, 24, 32, 40), 0, " dp")
            number("背景遮罩", "plugin.shade", (0..100 step 10).toList(), 40, "%")
            preference("完整显示背景", "plugin.fit", false, "关闭时裁剪铺满")
            preference("显示搜索引擎标题", "plugin.brand", true)
            preference("显示快捷入口", "plugin.quick", true)
        }
        if (plugins.active(Cookies) || plugins.active(Passwords) || plugins.active(Sites)) {
            section(site ?: "网站与隐私")
            if (plugins.active(Cookies)) action("导入 Cookie", "当前 HTTPS 网站 · cookies.txt 或 JSON", R.drawable.ic_download_24, tools::cookies)
            if (plugins.active(Passwords)) action("网站密码簿", "管理账号或填入当前网站", R.drawable.ic_lock_24, tools::passwords)
            if (site != null && plugins.active(Sites)) {
                number("本站文字大小", "plugin.zoom.$site", listOf(75, 90, 100, 110, 125, 150, 175, 200), 100, "%")
                preference("加载本站图片", "plugin.images.$site", true)
                preference("允许本站第三方 Cookie", "plugin.thirdParty.$site", false)
                action("重置本站偏好", "保留密码和登录状态", R.drawable.ic_browser_refresh_24) {
                    prefs.edit().remove("plugin.zoom.$site").remove("plugin.images.$site")
                        .remove("plugin.thirdParty.$site").apply()
                    render()
                }
            }
        }
        section("浏览器插件")
        action("管理 hegimi 插件", "安装、启用或停用自编插件", R.drawable.ic_settings_24, manage)
        BrowserFeature.entries.forEach { feature ->
            toggle(feature.title, feature.detail, plugins.active(feature)) {
                plugins.enable(feature, it)
                post { render() }
            }
        }
        post { scrollTo(0, position) }
    }
}
