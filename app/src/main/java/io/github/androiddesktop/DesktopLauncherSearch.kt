package io.github.androiddesktop

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import java.text.Normalizer
import java.util.Locale

internal enum class LauncherSearchKind(val label: String) {
    Action("操作"),
    Window("窗口"),
    Setting("设置"),
    App("应用"),
    Command("命令"),
}

internal class LauncherSearchResult(
    val id: String,
    val kind: LauncherSearchKind,
    val title: String,
    val subtitle: String,
    val iconRes: Int = 0,
    val iconApp: DesktopApp? = null,
    val available: Boolean = true,
    val activate: () -> Unit = {},
)

internal class LauncherSettingSpec(
    val page: String,
    val title: String,
    val description: String,
    val iconRes: Int,
    val keywords: List<String>,
)

internal class LauncherActionSpec(
    val id: String,
    val title: String,
    val description: String,
    val iconRes: Int,
    val keywords: List<String>,
    val available: (MainActivity.DesktopHost) -> Boolean = { true },
    val execute: (MainActivity.DesktopHost) -> Unit,
)

internal class LauncherSlashCommandSpec(
    val name: String,
    val aliases: List<String>,
    val title: String,
    val description: String,
    val iconRes: Int,
    val available: (MainActivity.DesktopHost) -> Boolean = { true },
    val execute: (MainActivity.DesktopHost) -> Unit,
)

internal class LauncherUnifiedSearch(
    val showOverlay: Boolean,
    val slashMode: Boolean,
    val results: List<LauncherSearchResult>,
)

internal object LauncherSearchCatalog {
    val settings = listOf(
        LauncherSettingSpec(
            "Window", "窗口设置", "niri 平铺、工作区、手势与动画",
            R.drawable.ic_workspace_24, listOf("窗口", "window", "niri", "平铺", "工作区", "手势", "动画", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Appearance", "主题设置", "颜色、效果与调色板",
            R.drawable.ic_dark_mode_24, listOf("外观", "个性化", "主题", "颜色", "效果", "调色板", "深色", "浅色", "appearance", "theme", "palette", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Wallpaper", "壁纸设置", "图片、视频、轮换与模糊",
            R.drawable.ic_wallpaper_24, listOf("壁纸", "桌面壁纸", "背景", "图片", "视频", "轮换", "模糊", "wallpaper", "background", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Account", "账户设置", "个人资料、头像与封面",
            R.drawable.ic_person_24, listOf("账户", "账号", "个人资料", "头像", "封面", "account", "profile", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Region", "语言与地区设置", "系统语言、地区与时间格式",
            R.drawable.ic_language_24, listOf("语言", "地区", "语言与地区", "时区", "时间格式", "language", "locale", "region", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Plugins", "插件", "内置桌面功能与第三方插件",
            R.drawable.ic_dashboard_24, listOf("插件", "管理插件", "扩展", "plugins", "extensions", "settings"),
        ),
        LauncherSettingSpec(
            "Diagnostics", "系统状态与诊断", "模块、会话日志与资源采样",
            R.drawable.ic_speed_24, listOf("系统状态", "诊断", "资源采样", "日志", "diagnostics", "rss", "cpu", "settings"),
        ),
        LauncherSettingSpec(
            "Updates", "关于与更新设置", "设备、系统版本、更新与重置",
            R.drawable.ic_info_24, listOf("关于", "关于本机", "更新", "版本", "重置", "内核", "安全补丁", "about", "kernel", "updates", "version", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Shortcuts", "快捷键设置", "桌面快捷键、键位与恢复默认",
            R.drawable.ic_keyboard_24, listOf("快捷键", "键位", "键盘", "快捷键设置", "shortcut", "shortcuts", "keymap", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Display", "显示设置", "常亮、方向与缩放",
            R.drawable.ic_brightness_24, listOf("显示", "屏幕", "分辨率", "常亮", "横屏", "界面大小", "display", "screen", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Performance", "性能", "帧率、窗口调度与后台任务",
            R.drawable.ic_speed_24, listOf("性能设置", "刷新率", "限帧", "fps", "performance", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Desktop", "桌面设置", "显示模式、桌面交互、工作台与窗口吸附",
            R.drawable.ic_desktop_24, listOf("桌面", "桌面模式", "工作台", "窗口吸附", "desktop", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Dock", "Dock 设置", "底栏位置、材质、缩放、聚焦与分割线",
            R.drawable.ic_dock_24, listOf("Dock", "底栏", "任务栏", "停靠栏", "dock", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "TopBar", "顶栏设置", "时钟、通知与系统状态",
            R.drawable.ic_tune_24, listOf("顶栏", "状态栏", "时钟", "通知", "灵动岛", "topbar", "status bar", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "BottomBar", "底栏设置", "任务栏与开始菜单",
            R.drawable.ic_material_apps_24, listOf("底栏", "任务栏", "开始菜单", "底部栏", "bottombar", "taskbar", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Launcher", "启动器设置", "应用排列、搜索与背景",
            R.drawable.ic_launchpad_apps_24, listOf("启动器", "启动台", "应用排列", "搜索", "背景", "launcher", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Wifi", "无线局域网设置", "Wi-Fi 连接、附近网络与系统网络设置",
            R.drawable.ic_wifi_24, listOf("无线局域网", "Wi-Fi", "WiFi", "WLAN", "无线网络", "网络", "wifi", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Bluetooth", "蓝牙设置", "蓝牙状态、配对设备与系统蓝牙设置",
            R.drawable.ic_bluetooth_24, listOf("蓝牙", "配对", "bluetooth", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Battery", "电池设置", "设备电量与配件状态",
            R.drawable.ic_battery_24, listOf("电池", "电量", "配件", "battery", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Terminal", "终端设置", "终端字号与背景透明度",
            R.drawable.ic_terminal_24, listOf("终端", "命令行", "字号", "背景透明度", "terminal", "设置", "settings"),
        ),
        LauncherSettingSpec(
            "Gamepad", "手柄设置", "输入设备与按键测试",
            R.drawable.ic_gamepad_24, listOf("手柄", "游戏手柄", "按键测试", "输入设备", "gamepad", "controller", "设置", "settings"),
        ),
    )

    val actions = listOf(
        LauncherActionSpec(
            "open-settings", "打开设置", "打开主题与颜色设置", R.drawable.ic_settings_24,
            listOf("设置", "偏好", "settings", "preferences"),
            execute = { host -> host.openSettingsPage("Appearance") },
        ),
        LauncherActionSpec(
            "open-wallpaper", "打开壁纸设置", "选择或管理桌面壁纸", R.drawable.ic_wallpaper_24,
            listOf("壁纸", "桌面壁纸", "背景", "wallpaper", "background"),
            execute = { host -> host.openSettingsPage("Wallpaper") },
        ),
        LauncherActionSpec(
            "overview", "工作区概览", "打开或关闭工作区与窗口概览", R.drawable.ic_workspace_24,
            listOf("概览", "工作区", "多任务", "overview", "workspace"),
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.Overview)
            },
        ),
        LauncherActionSpec(
            "workspace-up", "切换到上一个工作区", "切换到上方相邻工作区", R.drawable.ic_chevron_left_24,
            listOf("工作区", "上一个工作区", "上工作区", "workspace up", "workspace-up"),
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.WorkspaceUp)
            },
        ),
        LauncherActionSpec(
            "workspace-down", "切换到下一个工作区", "切换到下方相邻工作区", R.drawable.ic_chevron_right_24,
            listOf("工作区", "下一个工作区", "下工作区", "workspace down", "workspace-down"),
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.WorkspaceDown)
            },
        ),
        LauncherActionSpec(
            "workspace-previous", "返回上次工作区", "切换回之前所在的工作区", R.drawable.ic_swap_horiz_24,
            listOf("工作区", "上次工作区", "返回工作区", "previous workspace", "workspace previous"),
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.WorkspacePrevious)
            },
        ),
        LauncherActionSpec(
            "show-desktop", "显示桌面", "最小化全部已打开窗口", R.drawable.ic_desktop_24,
            listOf("显示桌面", "清空桌面", "最小化全部", "桌面", "show desktop"),
            available = { host -> launcherLiveWindows(host).any { it.windowId !in host.minimizedWindowIds } },
            execute = { host ->
                closeLauncherForSearchAction(host)
                launcherLiveWindows(host)
                    .map { it.windowId }
                    .filter { it !in host.minimizedWindowIds }
                    .forEach { id -> host.minimizeWindow(id) }
            },
        ),
        LauncherActionSpec(
            "minimize-window", "最小化当前窗口", "将当前聚焦窗口最小化到 Dock 或任务栏", R.drawable.ic_minimize_24,
            listOf("最小化", "当前窗口", "minimize", "window"),
            available = ::launcherFocusedWindowAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.MinimizeWindow)
            },
        ),
        LauncherActionSpec(
            "expand-column", "扩展当前列", "保留完整可见的相邻列，填满剩余宽度", R.drawable.ic_workspace_24,
            listOf("扩展列宽", "expand column", "可用宽度", "平铺"),
            available = { canResizeFocused(it, tiledOnly = true) },
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.ExpandColumn)
            },
        ),
        LauncherActionSpec(
            "maximize-edges", "铺到工作区边缘或还原", "保留桌面栏，切换当前窗口的最大化状态", R.drawable.ic_fullscreen_24,
            listOf("铺满", "窗口最大化", "maximize edges", "还原窗口"),
            available = { canResizeFocused(it, tiledOnly = false) },
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.MaximizeEdges)
            },
        ),
        LauncherActionSpec(
            "fullscreen-window", "切换当前窗口全屏", "切换当前聚焦窗口的全屏状态", R.drawable.ic_fullscreen_24,
            listOf("全屏", "当前窗口", "fullscreen", "window"),
            available = ::launcherFocusedWindowAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.ToggleFullscreen)
            },
        ),
        LauncherActionSpec(
            "floating-window", "切换当前窗口浮动/平铺", "在平铺与浮动窗口状态之间切换", R.drawable.ic_swap_24,
            listOf("浮动", "平铺", "当前窗口", "floating", "tiling", "window"),
            available = ::launcherFocusedWindowAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.ToggleFloating)
            },
        ),
        LauncherActionSpec(
            "toggle-theme", "切换深色/浅色主题", "在深色与浅色主题之间切换", R.drawable.ic_dark_mode_24,
            listOf("主题", "深色", "浅色", "暗色", "夜间", "theme", "dark", "light"),
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.toggleLauncherThemeFromSearch()
            },
        ),
        LauncherActionSpec(
            "tools", "打开工具面板", "核心、会话、性能与无线调试等桌面工具", R.drawable.ic_handyman_24,
            listOf("工具", "工具箱", "工具面板", "tools", "toolbox"),
            execute = { host -> host.toggleToolsPanel(true) },
        ),
        LauncherActionSpec(
            "scale", "调整界面缩放", "打开全局界面缩放控制", R.drawable.ic_zoom_in_24,
            listOf("缩放", "界面大小", "字体大小", "scale", "zoom"),
            execute = { host -> host.toggleScalePanel(true) },
        ),
        LauncherActionSpec(
            "console", "打开诊断控制台", "查看核心与桌面诊断记录", R.drawable.ic_code_24,
            listOf("诊断", "控制台", "日志", "console", "diagnostics", "log"),
            execute = { host -> host.showDiagnosticConsole() },
        ),
        LauncherActionSpec(
            "wireless", "打开无线调试向导", "连接 Shizuku、Sui 或无线调试", R.drawable.ic_wireless_debug,
            listOf("无线调试", "配对", "adb", "shizuku", "sui", "wireless"),
            execute = { host -> host.showWirelessDebugGuide() },
        ),
        LauncherActionSpec(
            "scratchpad", "打开独立浮动终端", "切换独立浮动终端窗口", R.drawable.ic_terminal_24,
            listOf("终端", "浮动终端", "scratchpad", "terminal"),
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.Scratchpad)
            },
        ),
    )

    val commands = listOf(
        LauncherSlashCommandSpec(
            "settings", listOf("set", "prefs", "设置"), "打开设置", "打开主题与颜色设置", R.drawable.ic_settings_24,
            execute = { host -> host.openSettingsPage("Appearance") },
        ),
        LauncherSlashCommandSpec(
            "wallpaper", listOf("bg", "background", "壁纸"), "打开壁纸", "打开壁纸设置，选择壁纸与轮换效果", R.drawable.ic_wallpaper_24,
            execute = { host -> host.openSettingsPage("Wallpaper") },
        ),
        LauncherSlashCommandSpec(
            "find-settings", listOf("settings-search", "找设置"), "搜索设置", "筛选启动台内的设置分类", R.drawable.ic_search_24,
            execute = { host -> host.setLauncherSearchText("设置") },
        ),
        LauncherSlashCommandSpec(
            "apps", listOf("app", "launcher", "default", "应用"), "浏览应用", "清除查询并查看启动台应用", R.drawable.ic_apps_24,
            execute = { host -> host.setLauncherSearchText("") },
        ),
        LauncherSlashCommandSpec(
            "actions", listOf("ops", "操作"), "搜索桌面操作", "显示可执行的桌面操作", R.drawable.ic_handyman_24,
            execute = { host -> host.setLauncherSearchText("操作") },
        ),
        LauncherSlashCommandSpec(
            "windows", listOf("window", "窗口"), "查看打开窗口", "列出当前打开的窗口", R.drawable.ic_desktop_24,
            execute = { host -> host.setLauncherSearchText("窗口") },
        ),
        LauncherSlashCommandSpec(
            "lock", listOf("锁屏", "锁定设备"), "锁定设备", "确认后使用 Android 系统锁屏", R.drawable.ic_lock_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                DesktopLockActivity.confirmLock(host.hostActivity)
            },
        ),
        LauncherSlashCommandSpec(
            "lock-preview", listOf("预览锁屏"), "预览锁屏", "仅预览当前锁屏样式", R.drawable.ic_schedule_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                DesktopLockActivity.preview(host.hostActivity)
            },
        ),
        LauncherSlashCommandSpec(
            "weather", listOf("天气", "预报"), "天气", "查看已选城市的天气和预报", R.drawable.ic_wb_sunny_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                DesktopWeatherDialog(host.hostActivity).show()
            },
        ),
        LauncherSlashCommandSpec(
            "keys", listOf("shortcuts", "快捷键映射"), "快捷键映射", "分组查看当前快捷键", R.drawable.ic_keyboard_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.ShortcutMap)
            },
        ),
        LauncherSlashCommandSpec(
            "overview", listOf("workspace", "工作区", "概览"), "工作区概览", "打开工作区概览", R.drawable.ic_workspace_24,
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.Overview)
            },
        ),
        LauncherSlashCommandSpec(
            "desktop", listOf("show-desktop", "显示桌面"), "显示桌面", "最小化全部已打开窗口", R.drawable.ic_desktop_24,
            available = { host -> launcherLiveWindows(host).any { it.windowId !in host.minimizedWindowIds } },
            execute = { host ->
                closeLauncherForSearchAction(host)
                launcherLiveWindows(host)
                    .map { it.windowId }
                    .filter { it !in host.minimizedWindowIds }
                    .forEach { id -> host.minimizeWindow(id) }
            },
        ),
        LauncherSlashCommandSpec(
            "theme", listOf("主题"), "切换主题", "在深色与浅色主题之间切换", R.drawable.ic_dark_mode_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.toggleLauncherThemeFromSearch()
            },
        ),
        LauncherSlashCommandSpec(
            "dark", listOf("night", "深色"), "深色主题", "切换为深色主题", R.drawable.ic_dark_mode_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.setLauncherThemeModeFromSearch(DesktopThemeMode.Dark)
            },
        ),
        LauncherSlashCommandSpec(
            "light", listOf("day", "浅色"), "浅色主题", "切换为浅色主题", R.drawable.ic_dark_mode_24,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.setLauncherThemeModeFromSearch(DesktopThemeMode.Light)
            },
        ),
        LauncherSlashCommandSpec(
            "tools", listOf("tool", "工具"), "打开工具面板", "打开桌面工具面板", R.drawable.ic_handyman_24,
            execute = { host -> host.toggleToolsPanel(true) },
        ),
        LauncherSlashCommandSpec(
            "scale", listOf("zoom", "缩放"), "调整界面缩放", "打开全局界面缩放控制", R.drawable.ic_zoom_in_24,
            execute = { host -> host.toggleScalePanel(true) },
        ),
        LauncherSlashCommandSpec(
            "console", listOf("diagnostics", "log", "诊断"), "打开诊断控制台", "查看桌面与核心诊断记录", R.drawable.ic_code_24,
            execute = { host -> host.showDiagnosticConsole() },
        ),
        LauncherSlashCommandSpec(
            "wireless", listOf("adb", "shizuku", "无线调试"), "打开无线调试向导", "打开无线调试与 Shizuku 连接向导", R.drawable.ic_wireless_debug,
            execute = { host -> host.showWirelessDebugGuide() },
        ),
        LauncherSlashCommandSpec(
            "terminal", listOf("scratchpad", "终端"), "打开浮动终端", "切换独立浮动终端窗口", R.drawable.ic_terminal_24,
            available = ::launcherWorkspaceActionsAvailable,
            execute = { host ->
                closeLauncherForSearchAction(host)
                host.executeDesktopAction(DesktopShortcutAction.Scratchpad)
            },
        ),
        LauncherSlashCommandSpec(
            "close", listOf("exit", "q", "关闭"), "关闭启动台", "收起启动台返回桌面", R.drawable.ic_close_24,
            execute = { host -> host.toggleLauncher(false) },
        ),
        LauncherSlashCommandSpec(
            "help", listOf("commands", "?", "帮助"), "查看斜杠命令", "显示全部可用命令", R.drawable.ic_info_24,
            execute = { host -> host.setLauncherSearchText("/") },
        ),
    )
}

private val LauncherSearchWhitespace = Regex("\\s+")

private fun String.launcherSearchNormalize(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

private fun launcherWordStart(text: String, term: String): Boolean {
    if (text.startsWith(term)) return true
    for (index in 1 until text.length) {
        if (text[index - 1] in " -_./" && text.indexOf(term, index) == index) return true
    }
    return false
}

private fun launcherTermScore(field: String, term: String): Int = when {
    field == term -> 100
    field.startsWith(term) -> 70
    launcherWordStart(field, term) -> 50
    field.contains(term) -> 25
    else -> -1
}

private fun launcherQueryScore(query: String, fields: Iterable<String>): Int? {
    val terms = query.launcherSearchNormalize().split(LauncherSearchWhitespace).filter(String::isNotEmpty)
    if (terms.isEmpty()) return 0
    val normalizedFields = fields.map { it.launcherSearchNormalize() }.filter(String::isNotEmpty)
    var total = 0
    for (term in terms) {
        var best = -1
        for (field in normalizedFields) {
            val score = launcherTermScore(field, term)
            if (score > best) best = score
        }
        if (best < 0) return null
        total += best
    }
    return total
}

private fun launcherWorkspaceActionsAvailable(host: MainActivity.DesktopHost): Boolean =
    host.customization.displayMode == DesktopDisplayMode.Desktop &&
        host.isNiriManagerInitialized && host.isWindowLayerInitialized

private fun launcherFocusedWindowAvailable(host: MainActivity.DesktopHost): Boolean {
    if (!host.isNiriManagerInitialized) return false
    val focused = host.niriManager.snapshot().focusedWindowId
    return focused >= 0 && focused !in host.closingWindowIds && focused !in host.minimizedWindowIds
}

private fun canResizeFocused(host: MainActivity.DesktopHost, tiledOnly: Boolean): Boolean {
    if (!launcherFocusedWindowAvailable(host)) return false
    val window = host.niriManager.snapshot().windows.firstOrNull { it.focused } ?: return false
    val frame = host.columnViews[window.windowId] as? BorderlessDesktopWindow ?: return false
    return !frame.fullscreen && (!tiledOnly || !window.floating && !window.maximizedToEdges)
}

private fun launcherLiveWindows(host: MainActivity.DesktopHost): List<NiriWindowState> {
    if (!host.isNiriManagerInitialized) return emptyList()
    return host.niriManager.snapshot().windows.filter { window ->
        window.windowId !in host.closingWindowIds && host.columnViews.containsKey(window.windowId)
    }
}

private fun closeLauncherForSearchAction(host: MainActivity.DesktopHost) {
    if (host.isLauncherPanelInitialized && host.launcherPanel.visibility == View.VISIBLE) {
        host.toggleLauncher(false)
    }
}

private fun MainActivity.DesktopHost.toggleLauncherThemeFromSearch() {
    val next = if (customization.themeMode == DesktopThemeMode.Dark) {
        DesktopThemeMode.Light
    } else {
        DesktopThemeMode.Dark
    }
    setLauncherThemeModeFromSearch(next)
}

private fun MainActivity.DesktopHost.setLauncherThemeModeFromSearch(mode: DesktopThemeMode) {
    if (mode == customization.themeMode) return
    val updated = customization.copy(themeMode = mode)
    customizationStore.save(updated)
    applyDesktopCustomization(updated)
}

private fun MainActivity.DesktopHost.setLauncherSearchText(value: String) {
    if (!isLauncherSearchInputInitialized) return
    val input = launcherSearchInput
    input.setText(value)
    input.setSelection(input.text?.length ?: 0)
}

private fun MainActivity.DesktopHost.buildSlashResults(query: String): LauncherUnifiedSearch {
    val host = this
    val needle = query.launcherSearchNormalize()
    val scored = mutableListOf<Pair<Int, LauncherSearchResult>>()
    for (spec in LauncherSearchCatalog.commands) {
        val available = spec.available(this)
        val score = if (needle.isEmpty()) 0 else {
            launcherQueryScore(
                needle,
                listOf("/${spec.name}", spec.name, spec.title, spec.description,
                    host.hostActivity.desktopText(spec.title), host.hostActivity.desktopText(spec.description)) + spec.aliases,
            ) ?: continue
        }
        val subtitle = if (available) {
            host.hostActivity.desktopText("斜杠命令") + " · /${spec.name} · " + host.hostActivity.desktopText(spec.description)
        } else {
            host.hostActivity.desktopText("斜杠命令") + " · /${spec.name} · " + host.hostActivity.desktopText("当前不可用")
        }
        scored += score to LauncherSearchResult(
            id = "command:${spec.name}",
            kind = LauncherSearchKind.Command,
            title = host.hostActivity.desktopText(spec.title),
            subtitle = subtitle,
            iconRes = spec.iconRes,
            available = available,
            activate = { spec.execute(host) },
        )
    }
    scored.sortWith(
        compareByDescending<Pair<Int, LauncherSearchResult>> { it.second.available }
            .thenByDescending { it.first }
            .thenBy { it.second.title.lowercase(Locale.ROOT) }
            .thenBy { it.second.id },
    )
    return LauncherUnifiedSearch(true, true, scored.map { it.second })
}

internal fun MainActivity.DesktopHost.buildLauncherUnifiedResults(
    visibleApps: List<DesktopApp>,
    rawQuery: String,
): LauncherUnifiedSearch {
    val host = this
    val normalized = rawQuery.launcherSearchNormalize()
    if (normalized.isEmpty()) return LauncherUnifiedSearch(false, false, emptyList())
    if (normalized.startsWith("/")) return host.buildSlashResults(normalized.removePrefix("/").trim())
    val special = mutableListOf<LauncherSearchResult>()

    val actionMatches = mutableListOf<Pair<Int, LauncherSearchResult>>()
    for (spec in LauncherSearchCatalog.actions) {
        if (!spec.available(this)) continue
        val score = launcherQueryScore(
            normalized,
            listOf(spec.title, spec.description, spec.id, host.hostActivity.desktopText(spec.title),
                host.hostActivity.desktopText(spec.description)) + spec.keywords,
        ) ?: continue
        actionMatches += score to LauncherSearchResult(
            id = "action:${spec.id}",
            kind = LauncherSearchKind.Action,
            title = host.hostActivity.desktopText(spec.title),
            subtitle = host.hostActivity.desktopText("操作") + " · " + host.hostActivity.desktopText(spec.description),
            iconRes = spec.iconRes,
            activate = { spec.execute(host) },
        )
    }
    actionMatches.sortWith(
        compareByDescending<Pair<Int, LauncherSearchResult>> { it.first }
            .thenBy { it.second.title.lowercase(Locale.ROOT) }
            .thenBy { it.second.id },
    )
    special += actionMatches.map { it.second }

    if (isNiriManagerInitialized) {
        val snapshot = niriManager.snapshot()
        val windowMatches = mutableListOf<Triple<Int, Boolean, LauncherSearchResult>>()
        for (state in snapshot.windows) {
            val id = state.windowId
            if (id in closingWindowIds || !columnViews.containsKey(id)) continue
            val label = windowApps[id]?.label?.takeIf(String::isNotBlank) ?: state.app.label
            val score = launcherQueryScore(
                normalized,
                listOf(label, state.app.label, state.app.packageName, "窗口", "window", "打开窗口", "已打开"),
            ) ?: continue
            val focused = id == snapshot.focusedWindowId
            val status = when {
                focused -> "当前聚焦"
                id in minimizedWindowIds -> "已最小化"
                else -> "已打开"
            }
            windowMatches += Triple(
                score,
                focused,
                LauncherSearchResult(
                    id = "window:$id",
                    kind = LauncherSearchKind.Window,
                    title = label,
                    subtitle = host.hostActivity.desktopText("窗口") + " · " + host.hostActivity.desktopText(status),
                    iconRes = R.drawable.ic_desktop_24,
                    iconApp = state.app.takeIf { it.packageName.isNotBlank() },
                    activate = {
                        closeLauncherForSearchAction(host)
                        host.focusColumn(id)
                    },
                ),
            )
        }
        windowMatches.sortWith(
            compareByDescending<Triple<Int, Boolean, LauncherSearchResult>> { it.first }
                .thenByDescending { it.second }
                .thenBy { it.third.title.lowercase(Locale.ROOT) }
                .thenBy { it.third.id },
        )
        special += windowMatches.map { it.third }
    }

    for (hit in SettingsSearch.find(host.hostActivity, normalized, host.customization.displayMode)) {
        val page = hit.page.name
        val spec = LauncherSearchCatalog.settings.firstOrNull { it.page == page }
        special += LauncherSearchResult(
            id = if (hit.anchor == null) "setting:$page" else "setting:$page:${hit.anchor}",
            kind = LauncherSearchKind.Setting,
            title = host.hostActivity.desktopText(hit.anchor ?: hit.page.label),
            subtitle = if (hit.anchor == null) host.hostActivity.desktopText("设置分类") + " · " + host.hostActivity.desktopText(hit.page.subtitle)
                else host.hostActivity.desktopText("设置") + " · " + host.hostActivity.desktopText(hit.page.label),
            iconRes = spec?.iconRes ?: categoryIcon(hit.page),
            activate = { host.openSettingsPage(page, hit.anchor) },
        )
    }

    if (special.isEmpty()) return LauncherUnifiedSearch(false, false, emptyList())
    val results = ArrayList<LauncherSearchResult>(special.size + visibleApps.size)
    results += special
    for (app in visibleApps) {
        results += LauncherSearchResult(
            id = "app:${app.instanceKey}",
            kind = LauncherSearchKind.App,
            title = app.label,
            subtitle = host.hostActivity.desktopText("应用") + " · " + app.packageName.ifBlank { host.hostActivity.desktopText("内置应用") },
            iconApp = app,
            activate = {
                host.openAppFromChrome(app, if (host.isLauncherSearchInputInitialized) host.launcherSearchInput else null)
            },
        )
    }
    return LauncherUnifiedSearch(true, false, results)
}

internal fun MainActivity.DesktopHost.installLauncherUnifiedSearch(contentHost: FrameLayout) {
    val host = this
    val context = hostActivity
    val grid = GridView(context).apply {
        numColumns = 1
        verticalSpacing = host.dp(4)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        gravity = Gravity.TOP
        clipToPadding = false
        setPadding(host.dp(4), host.dp(4), host.dp(4), host.dp(10))
        isVerticalScrollBarEnabled = false
        selector = ColorDrawable(Color.TRANSPARENT)
        visibility = View.GONE
        background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 210),
            host.dp(24),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
            host.dp(1),
        )
        clipToOutline = true
        adapter = LauncherUnifiedAdapter(host)
    }
    contentHost.addView(
        grid,
        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
    )
    val empty = host.text("", 12f, color = Material3Tokens.OnSurfaceVariant).apply {
        gravity = Gravity.CENTER
        setPadding(host.dp(24), host.dp(24), host.dp(24), host.dp(24))
        background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 210),
            host.dp(24),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
            host.dp(1),
        )
        clipToOutline = true
        visibility = View.GONE
    }
    contentHost.addView(
        empty,
        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
    )
    host.launcherState.launcherUnifiedResults = grid
    host.launcherState.launcherUnifiedEmpty = empty
    host.launcherState.launcherUnifiedAdapter = grid.adapter as LauncherUnifiedAdapter
}

internal fun MainActivity.DesktopHost.renderLauncherUnifiedSearch(
    visibleApps: List<DesktopApp>,
    query: String,
): Boolean {
    val search = buildLauncherUnifiedResults(visibleApps, query)
    with(launcherState) {
        launcherUnifiedVisible = search.showOverlay
        launcherUnifiedAdapter?.submit(search.results)
        launcherUnifiedResults?.visibility =
            if (search.showOverlay && search.results.isNotEmpty()) View.VISIBLE else View.GONE
        launcherUnifiedEmpty?.apply {
            text = if (search.slashMode) {
                hostActivity.desktopText("未找到匹配的斜杠命令，输入 / 查看全部命令")
            } else {
                hostActivity.desktopText("没有匹配结果")
            }
            visibility = if (search.showOverlay && search.results.isEmpty()) View.VISIBLE else View.GONE
        }
        if (search.showOverlay && isLauncherCountViewInitialized) {
            launcherCountView.text = if (search.slashMode) {
                hostActivity.desktopText("斜杠命令") + " " + search.results.size
            } else {
                val summary = search.results.groupingBy { it.kind }.eachCount().entries.joinToString(" · ") {
                    "${hostActivity.desktopText(it.key.label)} ${it.value}"
                }
                "${search.results.size} ${hostActivity.desktopText("项")} · $summary"
            }
        }
    }
    return search.showOverlay
}

internal fun MainActivity.DesktopHost.bindLauncherUnifiedSearch(input: EditText) {
    input.imeOptions = EditorInfo.IME_ACTION_SEARCH or
        EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
    var lastSubmitAt = 0L
    input.setOnEditorActionListener { _, actionId, event ->
        val imeSearch = actionId == EditorInfo.IME_ACTION_SEARCH ||
            actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
        val enterDown = event?.let {
            (it.keyCode == KeyEvent.KEYCODE_ENTER || it.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                it.action == KeyEvent.ACTION_DOWN
        } == true
        val enterUp = event?.let {
            (it.keyCode == KeyEvent.KEYCODE_ENTER || it.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                it.action == KeyEvent.ACTION_UP
        } == true
        when {
            imeSearch || enterDown -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastSubmitAt >= 250L) {
                    lastSubmitAt = now
                    activateLauncherSearchInput(input)
                }
                true
            }
            enterUp -> true
            else -> false
        }
    }
}

private fun MainActivity.DesktopHost.activateLauncherSearchResult(result: LauncherSearchResult) {
    if (!result.available) {
        if (isRootLayerInitialized) DesktopFeedback.show(rootLayer, "当前环境不可用")
        return
    }
    result.activate()
}

private fun MainActivity.DesktopHost.activateLauncherSearchInput(input: EditText) {
    val query = input.text?.toString().orEmpty()
    launcherSearchRunnable?.let(input::removeCallbacks)
    launcherSearchRunnable = null
    refreshLauncherApps(query)
    val state = launcherState
    val first = state.launcherUnifiedAdapter?.firstResult()
    if (state.launcherUnifiedVisible) {
        if (first != null) activateLauncherSearchResult(first)
        else if (isRootLayerInitialized) DesktopFeedback.show(rootLayer, "未找到匹配结果")
        return
    }
    if (query.trimStart().startsWith("/")) {
        if (isRootLayerInitialized) DesktopFeedback.show(rootLayer, "未找到匹配的斜杠命令")
        return
    }
    if (query.isBlank() && customization.displayMode != DesktopDisplayMode.Android) return
    val cached = launchableAppsCache
    if (cached.isNullOrEmpty()) {
        loadLauncherAppsAsync()
        return
    }
    val normalized = query.trim().lowercase(Locale.ROOT)
    val candidates = cached.filter(::mobileAppVisible)
    val visible = if (customization.displayMode == DesktopDisplayMode.Android) {
        mobileLibrary.filter(candidates, query)
    } else if (normalized.isEmpty()) {
        candidates
    } else {
        candidates.filter { app ->
            app.label.lowercase(Locale.ROOT).contains(normalized) ||
                app.packageName.lowercase(Locale.ROOT).contains(normalized)
        }
    }
    val firstApp = visible.firstOrNull()
    if (firstApp != null) openAppFromChrome(firstApp, input)
    else if (isRootLayerInitialized) DesktopFeedback.show(rootLayer, "没有匹配的应用")
}

internal class LauncherUnifiedAdapter(
    private val host: MainActivity.DesktopHost,
) : BaseAdapter() {
    private var results: List<LauncherSearchResult> = emptyList()

    fun submit(value: List<LauncherSearchResult>) {
        results = value
        notifyDataSetChanged()
    }

    fun firstResult(): LauncherSearchResult? =
        results.firstOrNull { it.available } ?: results.firstOrNull()

    override fun getCount(): Int = results.size
    override fun getItem(position: Int): LauncherSearchResult = results[position]
    override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()
    override fun hasStableIds(): Boolean = true

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val row = (convertView as? LauncherUnifiedRow) ?: LauncherUnifiedRow(host)
        row.bind(getItem(position)) { host.activateLauncherSearchResult(it) }
        return row
    }
}

private class LauncherUnifiedRow(
    private val host: MainActivity.DesktopHost,
) : LinearLayout(host.hostActivity) {
    private val icon = ImageView(context)
    private val title = host.text("", 14f, color = Material3Tokens.OnSurface)
    private val subtitle = host.text("", 10.5f, color = Material3Tokens.OnSurfaceVariant)
    private val badge = host.text("", 10f, bold = true, color = Material3Tokens.Primary)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = host.dp(58)
        setPadding(host.dp(10), host.dp(6), host.dp(10), host.dp(6))
        background = Material3Tokens.ripple(Color.TRANSPARENT, host.dp(16))
        isClickable = true
        isFocusable = true
        AppMotion.installPressFeedback(this)
        layoutParams = AbsListView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        icon.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, host.dp(12))
            clipToOutline = true
            setPadding(host.dp(6), host.dp(6), host.dp(6), host.dp(6))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(icon, LinearLayout.LayoutParams(host.dp(40), host.dp(40)).apply { marginEnd = host.dp(12) })
        val labels = LinearLayout(context).apply {
            orientation = VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        title.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        subtitle.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        labels.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        labels.addView(subtitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = host.dp(2)
        })
        addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        badge.apply {
            gravity = Gravity.CENTER
            setPadding(host.dp(8), host.dp(3), host.dp(8), host.dp(3))
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.Primary, 36),
                host.dp(10),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(badge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = host.dp(8)
        })
    }

    fun bind(
        result: LauncherSearchResult,
        onActivate: (LauncherSearchResult) -> Unit,
    ) {
        title.text = result.title
        subtitle.text = result.subtitle
        badge.text = host.hostActivity.desktopText(result.kind.label)
        alpha = if (result.available) 1f else 0.56f
        val app = result.iconApp
        if (app != null) {
            icon.imageTintList = null
            icon.setImageDrawable(host.resolveLauncherIconFast(app))
        } else {
            icon.setImageResource(result.iconRes)
            icon.imageTintList = ColorStateList.valueOf(
                if (result.kind == LauncherSearchKind.Action) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant,
            )
        }
        contentDescription = buildString {
            append(badge.text)
            append(" · ")
            append(result.title)
            if (result.subtitle.isNotBlank()) append(" · ").append(result.subtitle)
            if (!result.available) append(" · 当前不可用")
        }
        setOnClickListener { onActivate(result) }
    }
}
