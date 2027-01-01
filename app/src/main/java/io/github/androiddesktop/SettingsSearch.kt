package io.github.androiddesktop

import android.content.Context
import io.github.androiddesktop.DesktopSettingsPanel.Category

internal fun categoryIcon(category: Category): Int = when (category) {
    Category.Account -> R.drawable.ic_account_circle_24
    Category.Wallpaper -> R.drawable.ic_wallpaper_24
    Category.Region -> R.drawable.ic_language_24
    Category.Appearance -> R.drawable.ic_palette_24
    Category.Display -> R.drawable.ic_desktop_24
    Category.Performance -> R.drawable.ic_speed_24
    Category.Desktop -> R.drawable.ic_view_grid_24
    Category.Dock -> R.drawable.ic_dock_24
    Category.TopBar -> R.drawable.ic_tune_24
    Category.BottomBar -> R.drawable.ic_material_apps_24
    Category.Window -> R.drawable.ic_desktop_file_24
    Category.Launcher -> R.drawable.ic_launchpad_apps_24
    Category.MobileApps -> R.drawable.ic_apps_24
    Category.FileApplications -> R.drawable.ic_folder_24
    Category.Terminal -> R.drawable.ic_terminal_24
    Category.Diagnostics -> R.drawable.ic_speed_24
    Category.Plugins -> R.drawable.ic_dashboard_24
    Category.Updates -> R.drawable.ic_info_24
    Category.Shortcuts -> R.drawable.ic_keyboard_24
    Category.Battery -> R.drawable.ic_battery_24
    Category.Gamepad -> R.drawable.ic_gamepad_24
    Category.Wifi -> R.drawable.ic_wifi_24
    Category.Bluetooth -> R.drawable.ic_bluetooth_24
    Category.Remote -> R.drawable.ic_wireless_debug
}

internal data class SettingsHit(val page: Category, val anchor: String? = null) {
    val title get() = anchor ?: page.label
    val description get() = if (anchor == null) page.subtitle else page.label
}

// Index only labels. Constructing the live pages here would start device scans and pairing.
internal object SettingsSearch {
    private val rows = mapOf(
        Category.Account to listOf(
            "语言", "显示语言", "蓝牙", "更多蓝牙设置",
            "键盘快捷键", "快捷键映射", "编辑快捷键", "热角", "个性化",
            "颜色模式", "壁纸", "主题", "已配对设备",
        ),
        Category.Appearance to listOf(
            "跟随系统", "配色方案", "Material 莫奈取色", "当前颜色源",
            "音色斑点", "鲜艳", "内容", "具有表现力的", "保真", "水果沙拉", "单色", "中性", "彩虹",
            "概览壁纸", "跟随桌面壁纸", "概览背景图片", "概览壁纸缩放",
            "概览壁纸调暗", "概览壁纸饱和度", "概览壁纸对比度",
            "概览壁纸转场", "共用转场参数",
            "按显示器设置概览壁纸", "配置显示器", "恢复全局壁纸和缩放",
            "启动台材质", "Dock材质", "Dock透明度", "顶栏材质", "顶栏透明度", "底栏材质", "底栏透明度",
            "全局背景与模糊", "启动动画背景", "终端背景", "终端背景不透明度", "模拟透明背景", "背景不透明度", "背景模糊", "全局窗口模糊", "仅模糊壁纸",
            "自有应用背景", "全局窗口壁纸", "管理共用壁纸", "各区域模糊", "窗口模糊半径", "弹窗背景模糊",
            "顶栏壁纸", "顶栏弹层壁纸", "Dock壁纸", "启动台壁纸", "底栏壁纸", "弹窗壁纸",
            "开始菜单壁纸", "启动动画壁纸", "拉伸触发框壁纸", "应用窗口标题栏壁纸", "桌面选中图标壁纸",
            "壁纸模糊半径", "概览壁纸模糊", "顶栏模糊半径", "Dock 模糊半径", "启动台模糊半径",
            "模糊拉伸触发框", "标题栏模糊半径", "应用窗口标题栏高斯模糊",
            "光标主题", "光标大小", "输入时隐藏光标", "闲置后隐藏光标",
            "Super 键外观", "锁屏样式", "预览锁屏", "锁定设备",
            "图标主题", "形状与表面", "前景层对比度", "圆角程度",
            "字体", "界面字体", "等宽字体", "数字字体", "表现字体", "字体微调", "界面字重",
            "边框不透明度", "表面边框", "全图标纯色模式", "纯色图标样式", "仅内容纯色", "从当前壁纸提取配色 (M3)",
            "Material 3 层级预览", "自定义 Material 种子色",
        ),
        Category.Wallpaper to listOf(
            "壁纸来源", "壁纸轮换", "壁纸轮换间隔", "昼夜不同轮换",
            "白天开始", "夜间开始", "壁纸转场", "转场缓动", "壁纸转场时长", "壁纸缩放方式",
            "当前壁纸", "参与轮换", "白天轮换", "夜间轮换", "网络图片 / 图片 API",
        ),
        Category.Desktop to listOf(
            "桌面显示模式", "Android 应用启动方式", "领航工作台", "双击打开",
            "启用窗口吸附", "窗口置顶", "窗口比例", "拖动时静态预览", "扩张时保留内容密度", "拖动时轻量位移", "优先恢复窗口画面", "应用小组件…",
            "桌面每行图标", "桌面每屏行数", "后台桌面会话",
        ),
        Category.TopBar to listOf(
            "组件样式", "左侧组件", "右侧组件", *BarWidget.entries.map { it.title }.toTypedArray(),
            "布局模式", "显示顶栏", "高度",
            "顶栏圆角", "连接与卡片圆角", "三段最小间距",
            "三段左右内边距", "显示日期",
            "显示农历", "显示秒数", "显示电量", "显示核心状态",
            "限制通知上岛", "允许上岛的应用",
        ),
        Category.BottomBar to listOf(
            "三段式底栏与磁贴开始菜单",
            "样式", "启用底栏",
            "布局模式", "方向", "大小", "离屏幕底部间距",
        ),
        Category.Dock to listOf(
            "移动模式显示 Dock", "伪窗口", "接管底栏", "智能隐藏 Dock", "方向", "大小",
            "偏移距离", "鼠标聚焦预设",
            "聚焦最大缩放", "聚焦影响半径", "聚焦抬升", "光照强度",
            "跟手动画", "分割线粗细", "分割线长度", "分割线透明度",
            "分割线间距", "图标",
            "图标默认大小", "图标效果（放大和光效）", "图标缩放后大小", "图标光照强度",
            "图标背景光照强度", "图标背景光照颜色 R", "图标背景光照颜色 G", "图标背景光照颜色 B",
            "当前光照颜色", "图标之间距离大小", "图标倒影强度", "图标倒影间距",
            "Dock 位置与沉浸", "Dock 距离屏幕边缘大小", "Dock 空闲时使用沉浸模式", "沉浸模式延迟显示时间",
            "最小化窗口", "开启最小化窗口到 Dock", "关闭窗口最小化动画",
            "按住 Shift 键减慢最小化动画", "将窗口最小化至应用程序图标", "最小化窗口图标位置（右侧偏移）",
            "最小化窗口使用特效", "最小化窗口动画速度",
            "窗口预览", "预览宽度", "预览高度", "预览圆角",
            "预览弹出动画",
        ),
        Category.Launcher to listOf(
            "显示方式", "排列方式",
            "每行图标", "每页行数", "图标大小", "显示名称", "滚动时暂停模糊",
        ),
        Category.Window to listOf(
            "窗口管理方式",
            "niri 工作区", "管理工作区", "窗口自适应", "多指手势", "自定义窗口手势", "移动后切换工作区", "热角",
            "顶部保留空工作区", "再按编号返回上次工作区",
            "滚动平铺布局", "窗口间距", "焦点列居中", "单列始终居中", "新列默认使用标签",
            "指针与焦点", "焦点跟随鼠标", "限制自动滚动", "最大滚动距离",
            "平铺拖放", "拖动平铺窗口", "插入提示", "边缘滚动触发宽度", "边缘滚动延迟", "边缘滚动最大速度",
            "概览拖放", "松手后保留概览", "工作区边缘触发高度", "工作区滚动延迟", "工作区滚动最大速度",
            "窗口焦点环", "显示焦点环", "焦点环宽度", "焦点环配色", "自定义焦点颜色", "渐变焦点环", "渐变角度", "相对工作区渐变",
            "列内标签", "标签指示器", "单个标签时隐藏", "在列内预留空间", "标签位置",
            "指示器宽度", "指示器长度", "指示器与窗口间距", "标签间距", "标签圆角",
            "列宽与窗口边缘",
            "窗口拉伸", "拉伸触发范围", "显示拉伸触发框",
            "窗口与工作区快捷键", "布局与动画", "窗口打开动画", "应用启动曲线", "窗口弹出动画",
            "窗口关闭动画", "Dock / 运行栏恢复动画", "应用窗口顶栏", "标题栏高度",
            "应用窗口标题栏倒影",
            "特权通道",
        ),
        Category.Shortcuts to listOf(
            "niri 键位",
        ),
        Category.Wifi to listOf(
            "Wi-Fi", "当前网络", "连接请求", "附近网络",
            "刷新附近网络", "已保存的网络", "添加网络", "系统网络设置",
            "连接信息", "接口", "IP 地址", "网关", "DNS", "MAC", "安全类型", "频率", "链路速度",
        ),
        Category.Bluetooth to listOf(
            "已配对设备", "配对新设备", "附近蓝牙设备", "蓝牙",
            "蓝牙适配器", "高级设置", "系统蓝牙设置",
        ),
        Category.Remote to listOf(
            "6 位配对码", "已配对控制端",
            "设备 ID",
        ),
        Category.Display to listOf(
            "保持屏幕常亮", "自动隐藏系统顶栏", "锁定横屏",
            "当前逻辑缩放", "移动模式 DPI 缩放", "移动模式 文字大小",
            "Windows 桌面 DPI 缩放", "Windows 桌面 文字大小",
        ),
        Category.Performance to listOf(
            "高帧率（90 / 120 Hz）", "视频壁纸跟随片源帧率", "壁纸目标帧率", "壁纸抗锯齿",
            "托管窗口失焦帧率（5–60）", "失焦多久后限帧（0–180）", "最小化后释放编码器（0–60）",
            "定时刷新后台预览", "等待最小化窗口动画渲染帧数", "后台文件索引",
        ),
        Category.Battery to listOf(
            "Android 电池设置", "配件电量", "添加电量小组件",
        ),
        Category.Gamepad to listOf(
            "输入设备",
        ),
        Category.Region to listOf(
            "语言", "界面语言", "系统语言", "地区与天气位置", "坐标", "天气位置",
            "单位", "天气温度单位", "硬件温度单位", "风速单位",
            "时间与日期", "时间格式", "本地时间", "地区与日期",
        ),
        Category.MobileApps to listOf(
        ),
        Category.FileApplications to listOf(
            "文件打开方式",
        ),
        Category.Terminal to listOf(
            "终端字号",
        ),
        Category.Plugins to listOf("内置插件", "第三方插件", "安装插件", "安装与管理插件", "桌面卡片", "领航工作台"),
        Category.Diagnostics to listOf(
            "模块与依赖", "启动阶段", "会话日志", "资源采样", "显示资源占用",
            "配置与路径", "诊断", "导出脱敏诊断",
        ),
        Category.Updates to listOf(
            "设备名称", "设备型号", "操作系统", "内核版本", "系统版本号", "安全补丁", "设备架构",
            "APK 版本号", "窗口管理模式", "应用信息", "复制系统信息", "软件更新",
            "查看 API 文档", "恢复当前模式默认值",
        ),
    )

    private val desktopWindowLabels = rows.getValue(Category.Window)
        .dropWhile { it != "niri 工作区" }
        .takeWhile { it != "窗口打开动画" }
        .toSet() + DesktopCorner.entries.map { it.label }

    private val synonyms = mapOf(
        "内置插件" to "built-in plugins 模块 禁用 启用 恢复默认配置",
        "安装与管理插件" to "install plugin 插件管理器 导入 扩展 ZIP JSON 回退",
        "安装插件" to "GitHub 仓库 来源 选择插件包 安装后启用 repository archive",
        "显示资源占用" to "CPU RSS memory system monitor 进程内存 处理器",
        "导出脱敏诊断" to "diagnostics json export 诊断文件",
        "图标主题" to "图标包 桌面图标 icon theme icon pack appfilter",
        "显示语言" to "English 简体中文 zh_CN en_US display language",
        "界面语言" to "English 简体中文 zh_CN en_US interface language",
        "添加网络" to "Wi-Fi wifi SSID 隐藏网络 add network",
        "Wi-Fi" to "无线局域网 wifi",
        "已保存的网络" to "saved networks",
        "连接信息" to "network details 有线连接 Ethernet",
        "网关" to "gateway",
        "频率" to "frequency MHz",
        "标签指示器" to "tab indicator tabbed column 标签模式",
        "在列内预留空间" to "place within column",
        "标签位置" to "tab position left right top bottom",
        "单个标签时隐藏" to "hide when single tab",
        "Super 键外观" to "Meta Win Windows Command ⌘ super key appearance 修饰键 键帽",
        "锁屏样式" to "lock screen style caelestia 锁屏时钟",
        "预览锁屏" to "lock preview",
        "锁定设备" to "lock device screen",
        "光标主题" to "cursor theme pointer 鼠标指针",
        "光标大小" to "cursor size pointer pixels 鼠标大小",
        "输入时隐藏光标" to "hide while typing cursor 键盘",
        "闲置后隐藏光标" to "hide after timeout cursor inactive 超时",
        "界面字体" to "UI font family 正文 字体系列 Noto Sans",
        "等宽字体" to "monospace mono font JetBrains Mono 终端 命令",
        "数字字体" to "numeric font clock 时间 数值",
        "表现字体" to "expressive font 天气 Google Sans Flex",
        "字体微调" to "font hinting 网格",
        "界面字重" to "font weight 粗细 medium",
        "背景不透明度" to "透明度 opacity transparency shell background",
        "全局背景与模糊" to "全局外观 全局模糊 透明度与模糊 背景设置",
        "背景模糊" to "background blur 高斯 毛玻璃",
        "三段式底栏与磁贴开始菜单" to "三岛 磁贴 Metrology Command Center windhawk taskbar tiles",
        "设置应用" to "每个应用 自有应用 终端 背景 壁纸 terminal appearance",
        "全局窗口模糊" to "全局外观 透明度与模糊 终端 台前调度 global appearance window blur terminal stage",
        "壁纸缩放方式" to "双向平铺 横向平铺 纵向平铺 原尺寸居中 tile horizontally vertically pad",
        "壁纸转场时长" to "壁纸渐隐切换 crossfade duration",
        "壁纸转场" to "随机 淡入淡出 擦除 圆形展开 条纹 光圈绽放 像素化 传送门 random fade wipe disc stripes iris bloom pixelate portal",
        "转场缓动" to "正弦 贝塞尔曲线 缓动 编辑贝塞尔曲线 翻转曲线 曲线坐标 反向播放 easing sine bezier bézier control points coordinates reverse playback",
        "概览壁纸缩放" to "双向平铺 横向平铺 纵向平铺 原尺寸居中 tile horizontally vertically pad",
        "概览壁纸转场" to "overview transition type overviewTransitionType 切换动画 淡入淡出 随机",
        "仅模糊壁纸" to "wallpaper only xray x-ray",
        "内核版本" to "kernel linux",
        "设备架构" to "architecture abi arm64 x86",
        "系统版本号" to "firmware build 固件",
        "安全补丁" to "security patch",
        "天气位置" to "weather 天气预报 城市 气象",
        "坐标" to "经度 纬度 保存位置 coordinates latitude longitude",
        "天气温度单位" to "摄氏度 华氏度 weather temperature celsius fahrenheit",
        "硬件温度单位" to "电池温度 摄氏度 华氏度 hardware temperature celsius fahrenheit",
        "风速单位" to "wind speed",
        "列宽与窗口边缘" to "expand column maximize edges 扩展列宽 铺满窗口",
        "拉伸触发范围" to "resize edge width hit area 热区 边缘宽度 四角 调整窗口大小",
        "显示拉伸触发框" to "show resize border 边框 拉伸框",
        "模糊拉伸触发框" to "blur resize border 高斯模糊 边框",
        "配对新设备" to "pair new device bluetooth pairing 添加设备",
        "附近蓝牙设备" to "搜索附近蓝牙设备 nearby scan 蓝牙扫描",
        "管理工作区" to "workspace 重排 命名 顺序",
        "顶部保留空工作区" to "empty-workspace-above-first 顶端 上方空位",
        "再按编号返回上次工作区" to "workspace-auto-back-and-forth 自动往返 数字键",
        "无线局域网" to "wifi wi-fi wlan 网络",
        "运行中的应用" to "任务栏 taskbar running apps",
        "组件样式" to "胶囊 组合 扁平 flat fused capsule",
        "窗口管理方式" to "自由窗口 niri 滚动平铺 freeform windows scrolling tiling",
        "窗口间距" to "gaps niri 平铺边距 列间距 行间距",
        "焦点列居中" to "center-focused-column on-overflow 自动居中 放不下 相邻列",
        "焦点跟随鼠标" to "focus-follows-mouse 鼠标悬停 移入窗口 指针跟随",
        "最大滚动距离" to "max-scroll-amount 滚动限制 屏幕宽度 阈值",
        "显示焦点环" to "focus-ring focused window 窗口高亮 焦点边框",
        "拖动平铺窗口" to "interactive-move drag drop 拖拽 移列 合并 拆列",
        "插入提示" to "insert-hint 落点预览",
        "边缘滚动触发宽度" to "dnd-edge-view-scroll trigger-width 自动滚动",
        "边缘滚动延迟" to "dnd-edge-view-scroll delay-ms",
        "边缘滚动最大速度" to "dnd-edge-view-scroll max-speed",
        "工作区边缘触发高度" to "dnd-edge-workspace-switch trigger-height 跨工作区拖放",
        "工作区滚动延迟" to "dnd-edge-workspace-switch delay-ms",
        "工作区滚动最大速度" to "dnd-edge-workspace-switch max-speed",
        "焦点环宽度" to "focus-ring width 焦点粗细",
        "自定义焦点颜色" to "active-color inactive-color 焦点颜色",
        "渐变焦点环" to "active-gradient focus-ring 渐变色",
        "相对工作区渐变" to "relative-to workspace-view",
        "单列始终居中" to "always-center-single-column 单个窗口",
        "新列默认使用标签" to "default-column-display tabbed 列内标签",
        "移动后切换工作区" to "follow workspace move focus 移动窗口 整列 跟随 新建工作区",
        "多指手势" to "gesture swipe 三指 四指",
        "窗口预览" to "preview",
        "预览圆角" to "preview corner radius",
        "预览宽度" to "preview width",
        "预览高度" to "preview height",
        "模糊半径" to "blur",
        "圆角程度" to "corner radius",
        "终端字号" to "font size",
        "时间格式" to "clock 12小时 24小时",
        "高帧率（90 / 120 Hz）" to "刷新率 fps refresh rate",
        "壁纸目标帧率" to "壁纸限帧 wallpaper fps",
        "壁纸抗锯齿" to "anti aliasing antialiasing",
        "托管窗口失焦帧率（5–60）" to "后台限帧 unfocused fps",
        "失焦多久后限帧（0–180）" to "失焦延迟 fps delay",
        "最小化后释放编码器（0–60）" to "编码器释放延迟 encoder release",
        "定时刷新后台预览" to "Dock 后台预览刷新 live preview",
        "等待最小化窗口动画渲染帧数" to "Dock 等待帧数 frame wait",
        "后台文件索引" to "文件搜索 file indexing",
    ).mapValues { (_, terms) -> normalized(terms) }

    // Keep the anchor in the displayed language. The other locale is a search key only.
    @Volatile private var alternateLabels: Map<String, String>? = null

    private fun alternate(context: Context): Map<String, String> = alternateLabels ?: synchronized(this) {
        alternateLabels ?: run {
            fun localized(locale: java.util.Locale) = context.createConfigurationContext(
                android.content.res.Configuration(context.resources.configuration).apply { setLocale(locale) }
            )
            val zh = localized(DesktopLanguage.Chinese.locale)
            val en = localized(DesktopLanguage.English.locale)
            val ids = DesktopShortcutAction.entries.map { it.titleRes } + bottomBarTitles
            buildMap {
                for (id in ids) {
                    val chinese = zh.getString(id)
                    val english = en.getString(id)
                    put(chinese, english)
                    put(english, chinese)
                }
            }.also { alternateLabels = it }
        }
    }

    private val bottomBarTitles = listOf(
        R.string.bottom_bar_show_clock, R.string.bottom_bar_show_system, R.string.bottom_bar_show_running,
    )

    internal fun labels(context: Context, page: Category): List<String> {
        val fixed = rows.getValue(page)
        return when (page) {
            Category.Account, Category.Window -> fixed + DesktopCorner.entries.map { it.label }
            Category.Shortcuts -> fixed + DesktopShortcutAction.entries.map { context.getString(it.titleRes) }
            Category.BottomBar -> fixed + bottomBarTitles.map { context.getString(it) }
            else -> fixed
        }
    }

    private val spaces = Regex("\\s+")
    private val aliases = LauncherSearchCatalog.settings.associateBy { it.page }

    private fun normalized(text: String) =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).lowercase()

    internal fun matchesLabel(context: Context, label: String, query: String): Boolean {
        val phrase = normalized(query)
        return phrase in normalized(label) || phrase in synonyms[label].orEmpty() ||
            phrase in normalized(alternate(context)[label] ?: DesktopText.english(context, label))
    }

    fun find(context: Context, query: String, mode: DesktopDisplayMode): List<SettingsHit> {
        val phrase = normalized(query).trim()
        if (phrase.isEmpty()) return emptyList()
        val terms = phrase.split(spaces)
        val otherLanguage = alternate(context)
        val matches = mutableListOf<Pair<Int, SettingsHit>>()
        for (page in Category.entries) {
            if (page == Category.MobileApps && mode != DesktopDisplayMode.Android) continue
            val spec = aliases[page.name]
            val name = "${page.label} ${page.name} ${DesktopText.english(context, page.label)}".lowercase()
            val category = listOfNotNull(name, page.subtitle, DesktopText.english(context, page.subtitle), spec?.title, spec?.description,
                spec?.keywords?.joinToString(" ")).joinToString(" ").lowercase()
            if (terms.all { it in category }) {
                val rank = when {
                    phrase == page.label.lowercase() || phrase == page.name.lowercase() -> 0
                    phrase in name -> 2
                    spec?.keywords?.any { normalized(it) == phrase } == true -> 4
                    else -> 6
                }
                matches += rank to SettingsHit(page)
            }
            for (label in labels(context, page).distinct()) {
                if (android.os.Build.VERSION.SDK_INT < 31 &&
                    (label == "仅模糊壁纸" || label == "壁纸模糊半径" || label == "概览壁纸模糊")) continue
                if (mode == DesktopDisplayMode.Desktop) {
                    if (label in listOf("应用窗口顶栏", "Android 应用启动方式") || label.startsWith("移动模式 ")) continue
                } else {
                    if (label in listOf("领航工作台", "后台桌面会话", "启用窗口吸附", "窗口置顶", "窗口比例", "拖动时静态预览", "扩张时保留内容密度", "拖动时轻量位移", "优先恢复窗口画面", "自动隐藏系统顶栏", "锁定横屏") ||
                        label.startsWith("Windows 桌面 ")) continue
                    if (page == Category.Window && label in desktopWindowLabels) continue
                    if (page == Category.Account && (label == "热角" || DesktopCorner.entries.any { it.label == label })) continue
                }
                val title = normalized(label)
                val translated = normalized(otherLanguage[label] ?: DesktopText.english(context, label))
                val keys = "$title $translated " + synonyms[label].orEmpty()
                if (terms.none { it in keys } || !terms.all { it in keys || it in name }) continue
                val rank = when {
                    phrase == title || phrase == translated -> 1
                    title.startsWith(phrase) || translated.startsWith(phrase) -> 3
                    terms.any { it in title } -> 4
                    else -> 5
                }
                matches += rank to SettingsHit(page, label)
            }
        }
        return matches.sortedBy { it.first }.map { it.second }
    }
}
