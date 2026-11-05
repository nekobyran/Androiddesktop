package io.github.androiddesktop

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.net.wifi.WifiManager

import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw

import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

import android.widget.ArrayAdapter
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationView

import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import java.util.Locale

class DesktopSettingsPanel(
    context: Context,
    private val store: DesktopCustomizationStore,
        private val onCustomizationChanged: (DesktopCustomization) -> Unit,
        private val onPickWallpaper: () -> Unit,
    private val onAddDesktopWidget: (DesktopWidgetType) -> Unit,
    private val onShowAppWidgetPicker: () -> Unit,
    private val shortcutStore: DesktopShortcutStore,
        private val onShortcutsChanged: () -> Unit,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onManageFileApplications: () -> Unit,
) : LinearLayout(context) {
    private enum class Category(val menuId: Int, val label: String, val subtitle: String) {
        Appearance(4100, "外观", "主题、壁纸与桌面视觉"),
        Display(4101, "显示", "毛玻璃、常亮、横屏、高帧率与界面大小"),
        Desktop(4102, "桌面", "工作台、桌面交互与窗口吸附"),
        Dock(4114, "Dock", "位置、材质、鼠标聚焦、缩放与分割线"),
                TopBar(4115, "顶栏", "DMS 三段式顶栏、居中时间、灵动岛与系统状态组件"),
        BottomBar(4116, "底栏", "Windows 风格任务栏与开始菜单"),
        Window(4117, "窗口", "规则 / 自由模式、技术路线与特权通道"),
        Launcher(4118, "启动台", "显示方式、排列、行列与模糊"),
        FileApplications(4119, "默认应用", "文件后缀与默认打开应用"),
        Shortcuts(4113, "快捷键", "查看、修改和恢复桌面功能快捷键"),
        Battery(4103, "电池", "设备电量与配件状态"),
        Gamepad(4104, "手柄", "Android 输入设备与按键测试"),
        Wifi(4105, "无线局域网", "连接状态与系统网络设置"),
        Bluetooth(4106, "蓝牙", "蓝牙状态、已配对设备与系统设置"),
        Remote(4112, "远程配对", "6 位安全配对与永久信任"),
    }


    private var state = store.load()
        private var selectedCategory = Category.Appearance
    // The category actually on screen and its page. `selectedCategory` is written by the nav
    // listener before rendering, so it cannot describe the page that is still visible.
    private var renderedCategory = Category.Appearance
    private var renderedPage: ScrollView? = null
    private val contentHost = FrameLayout(context)
    private lateinit var navigation: NavigationView

    init {
        orientation = VERTICAL
        setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface, Material3Tokens.Surface))
        addView(buildHeader(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(buildBody(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun refreshFromStore() {
        state = store.load()
        renderCategory(selectedCategory, animate = false)
    }

    private fun buildHeader(): View = LinearLayout(context).apply {
        minimumHeight = dp(64)
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(24), dp(8), dp(20), dp(8))
        addView(ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_preferences)
            imageTintList = ColorStateList.valueOf(onSurface())
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) })
        addView(title("设置"), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialButton(context).apply {

            text = "恢复默认"
            isAllCaps = false
            maxLines = 2
            minHeight = dp(48)
            contentDescription = "恢复桌面设置默认值"
            backgroundTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer, Material3Tokens.SecondaryContainer))
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, Material3Tokens.OnSurface))
                        setOnClickListener {
                GlobalUiScale.reset(context)
                state = store.reset()
                onCustomizationChanged(state)
                renderCategory(selectedCategory, animate = true)
            }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildBody(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.TOP
        setPadding(dp(16), 0, dp(16), dp(16))

                navigation = NavigationView(context).apply {
            id = View.generateViewId()
            setBackgroundColor(Color.TRANSPARENT)
            itemIconTintList = navigationTextColors()
            itemTextColor = navigationTextColors()
            itemBackground = navigationItemBackground()
            itemHorizontalPadding = dp(16)
            itemIconPadding = dp(14)
            itemVerticalPadding = dp(3)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            Category.entries.forEachIndexed { order, category ->
                menu.add(NAV_GROUP, category.menuId, order, category.label).apply {
                    isCheckable = true
                    setIcon(categoryIcon(category))
                }
            }
            menu.setGroupCheckable(NAV_GROUP, true, true)

            setNavigationItemSelectedListener { item ->
                val next = Category.entries.firstOrNull { it.menuId == item.itemId }
                    ?: return@setNavigationItemSelectedListener false
                if (next != selectedCategory) {
                    val direction = if (next.ordinal >= selectedCategory.ordinal) 1 else -1
                    selectedCategory = next
                    item.isChecked = true
                    renderCategory(next, animate = true, direction = direction)
                }
                true
            }
        }
        addView(navigation, LayoutParams(dp(224), LayoutParams.MATCH_PARENT).apply { rightMargin = dp(18) })

        contentHost.setBackgroundColor(Color.TRANSPARENT)
        addView(contentHost, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        navigation.setCheckedItem(selectedCategory.menuId)
        renderCategory(selectedCategory, animate = false)
    }

    private fun renderCategory(category: Category, animate: Boolean, direction: Int = 1) {
        // Re-rendering the same category (for example after the Root grant) must not jump the page
        // back to the top: keep the scroll offset of the page that is currently visible.
        val restoreY = if (category == renderedCategory) renderedPage?.scrollY ?: 0 else 0
        val content = page(category)
        renderedCategory = category
        renderedPage = content
        if (animate && contentHost.childCount > 0) {
            AppMotion.swapContent(contentHost, content, direction)
        } else {
            contentHost.removeAllViews()
            contentHost.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        if (restoreY > 0) {
            content.doOnPreDraw { content.scrollTo(0, restoreY) }
        }
    }

    private fun page(category: Category): ScrollView = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(24), dp(14), dp(24), dp(28))
            addView(label(category.label, 22f, true, onSurface()))
            addView(label(category.subtitle, 12f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(24)
            })
            when (category) {
                Category.Appearance -> buildAppearancePage(this)
                Category.Display -> buildDisplayPage(this)
                Category.Desktop -> buildDesktopPage(this)
                Category.Dock -> buildDockPage(this)
                                Category.TopBar -> buildFinderSettings(this)
                Category.BottomBar -> buildBottomBarPage(this)
                Category.Window -> buildWindowSettings(this)
                Category.Launcher -> buildLauncherSettings(this)
                Category.FileApplications -> addView(actionRow("文件打开方式", "按后缀选择内置程序或已安装应用") { onManageFileApplications() })
                Category.Shortcuts -> buildShortcutsPage(this)
                Category.Battery -> buildBatteryPage(this)
                Category.Gamepad -> buildGamepadPage(this)
                                Category.Wifi -> buildWifiPage(this)
                Category.Bluetooth -> buildBluetoothPage(this)
                Category.Remote -> buildRemoteSettings(this)


            }
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private fun buildAppearancePage(parent: LinearLayout) = with(parent) {
        addView(actionRow(
            if (state.wallpaperUris.isEmpty()) "选择本地壁纸" else "管理本地壁纸（${state.wallpaperUris.size} 张）",
            "默认壁纸与已选择壁纸会显示在下方横向壁纸栏",
        ) { onPickWallpaper() })
        addView(choiceRow("壁纸来源", DesktopWallpaperMode.entries, state.wallpaperMode, ::wallpaperModeLabel) { mode ->
            update { copy(wallpaperMode = mode) }
            renderCategory(Category.Appearance, animate = false)
        })
        addView(wallpaperSelectionStrip("当前壁纸", setOf(activeWallpaperId()), multiSelect = false) { id ->
            update {
                if (id == BUILT_IN_WALLPAPER_ID) {
                    copy(
                        wallpaperMode = DesktopWallpaperMode.BuiltIn,
                        wallpaperActiveUri = BUILT_IN_WALLPAPER_ID,
                        wallpaperRotationEnabled = false,
                        wallpaperDayNightEnabled = false,
                    )
                } else {
                    copy(
                        wallpaperMode = DesktopWallpaperMode.Local,
                        wallpaperActiveUri = id,
                        wallpaperRotationEnabled = false,
                        wallpaperDayNightEnabled = false,
                    )
                }
            }
            renderCategory(Category.Appearance, animate = false)
        })
        addView(toggleRow("壁纸轮换", "仅在勾选的壁纸之间按间隔渐隐轮换", state.wallpaperRotationEnabled) { enabled ->
            val candidates = wallpaperCandidateIds()
            update {
                val kept = wallpaperRotationUris.filter { it in candidates }
                copy(
                    wallpaperMode = if (enabled) DesktopWallpaperMode.Local else wallpaperMode,
                    wallpaperRotationEnabled = enabled,
                    wallpaperRotationUris = if (enabled && kept.isEmpty()) candidates else kept,
                )
            }
            renderCategory(Category.Appearance, animate = false)
        })
        if (state.wallpaperRotationEnabled) {
            addView(wallpaperSelectionStrip("参与轮换", state.wallpaperRotationUris.toSet(), multiSelect = true) { id ->
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperRotationUris = toggleWallpaperId(wallpaperRotationUris, id)) }
                renderCategory(Category.Appearance, animate = false)
            })
            addView(sliderRow("壁纸轮换间隔", state.wallpaperRefreshMinutes, 1, 1440, " 分钟") {
                update { copy(wallpaperRefreshMinutes = it) }
            })
        }
        addView(toggleRow("昼夜不同轮换", "白天与夜间可使用不同的壁纸集合", state.wallpaperDayNightEnabled) { enabled ->
            val candidates = wallpaperCandidateIds()
            update {
                val base = wallpaperRotationUris.filter { it in candidates }.ifEmpty { candidates }
                copy(
                    wallpaperMode = if (enabled) DesktopWallpaperMode.Local else wallpaperMode,
                    wallpaperDayNightEnabled = enabled,
                    wallpaperDayUris = wallpaperDayUris.filter { it in candidates }.ifEmpty { if (enabled) base else emptyList() },
                    wallpaperNightUris = wallpaperNightUris.filter { it in candidates }.ifEmpty { if (enabled) base else emptyList() },
                )
            }
            renderCategory(Category.Appearance, animate = false)
        })
        if (state.wallpaperDayNightEnabled) {
            addView(sliderRow("白天开始", state.wallpaperDayStartHour, 0, 23, " 时") { update { copy(wallpaperDayStartHour = it) } })
            addView(sliderRow("夜间开始", state.wallpaperNightStartHour, 0, 23, " 时") { update { copy(wallpaperNightStartHour = it) } })
            addView(wallpaperSelectionStrip("白天轮换", state.wallpaperDayUris.toSet(), multiSelect = true) { id ->
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperDayUris = toggleWallpaperId(wallpaperDayUris, id)) }
                renderCategory(Category.Appearance, animate = false)
            })
            addView(wallpaperSelectionStrip("夜间轮换", state.wallpaperNightUris.toSet(), multiSelect = true) { id ->
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperNightUris = toggleWallpaperId(wallpaperNightUris, id)) }
                renderCategory(Category.Appearance, animate = false)
            })
        }
        if (state.wallpaperMode == DesktopWallpaperMode.Remote) addView(remoteWallpaperEditor())
        addView(sliderRow("壁纸渐隐切换", state.wallpaperCrossfadeMs, 120, 1500, " ms") {
            update { copy(wallpaperCrossfadeMs = it) }
        })
        addView(infoRow("壁纸支持", "默认壁纸 · 指定轮换集合 · 昼夜独立集合 · 网络图片/API"))
        addView(infoRow("材质设置", "Dock、顶栏、底栏与启动台可在各自页面独立选择高斯、亚克力、透明或不透明"))

        addView(choiceRow("主题", DesktopThemeMode.entries, state.themeMode, ::themeLabel) {
            update { copy(themeMode = it) }
        })
        addView(choiceRow("Material 莫奈取色", DesktopColorSource.entries, state.colorSource, ::colorSourceLabel) {
            update { copy(colorSource = it) }
        })
        addView(infoRow("当前颜色源", colorSourceSummary()))
        if (state.colorSource == DesktopColorSource.Custom) addView(customMonetPalette())
        addView(toggleRow(
            "全图标纯色模式",
            "所有应用图标改画成 Material 层级色的单色字形：桌面、Dock、启动台取 Primary，" +
                "顶栏三枚胶囊各取自己的 On…Container，通知中心与设置页取 OnSurface / OnSurfaceVariant",
            state.monochromeIcons,
        ) { enabled ->
            update { copy(monochromeIcons = enabled) }
            renderCategory(Category.Appearance, animate = false)
        })
        addView(materialColorHierarchyPreview())
    }

    private var displaySummaryValue: TextView? = null

    private fun buildDisplayPage(parent: LinearLayout) = with(parent) {
                addView(toggleRow("保持屏幕常亮", "桌面运行期间保持屏幕点亮", state.keepScreenOn) { update { copy(keepScreenOn = it) } })
        addView(toggleRow("自动隐藏系统顶栏", "隐藏 Android 状态栏；从屏幕边缘滑动可临时呼出", state.hideSystemStatusBar) { update { copy(hideSystemStatusBar = it) } })
        addView(toggleRow("锁定横屏", "关闭后允许跟随设备方向", state.lockLandscape) { update { copy(lockLandscape = it) } })
        addView(toggleRow("高帧率（90 / 120 Hz）", "优先选择设备支持的最高刷新率", state.highRefreshRate) { update { copy(highRefreshRate = it) } })
        addView(infoRow("独立显示参数", context.getString(R.string.display_profiles_help)))
        listOf(DesktopDisplayMode.Desktop, DesktopDisplayMode.Android).forEach { mode ->
            val name = if (mode == DesktopDisplayMode.Desktop) "Windows 桌面" else "移动模式"
            val values = if (mode == DesktopDisplayMode.Desktop) (75..250 step 5).toList() else (50..125 step 5).toList()
            addView(choiceRow("$name DPI 缩放", values, GlobalUiScale.scale(context, mode), { "$it%" }) { value ->
                GlobalUiScale.setScale(context, mode, value)
                state = store.load()
                onCustomizationChanged(state)
                refreshDisplaySummary()
            })
            addView(choiceRow("$name 文字大小", (80..200 step 5).toList(), GlobalUiScale.font(context, mode), { "$it%" }) { value ->
                GlobalUiScale.setFont(context, mode, value)
                state = store.load()
                onCustomizationChanged(state)
                refreshDisplaySummary()
            })
        }
        addView(infoRow("当前逻辑缩放", GlobalUiScale.summary(context)) { displaySummaryValue = it })
    }

    private fun refreshDisplaySummary() {
        displaySummaryValue?.text = GlobalUiScale.summary(context)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplaySummary()
    }

    private fun buildDesktopPage(parent: LinearLayout) = with(parent) {
        addView(choiceRow("桌面显示模式", DesktopDisplayMode.entries, state.displayMode, ::displayModeLabel) { mode ->
            update { copy(displayMode = mode) }
            renderCategory(Category.Desktop, animate = false)
        })
        addView(infoRow(
            "模式说明",
            if (state.displayMode == DesktopDisplayMode.Android) {
                "Android 样式桌面：普通应用直接由 Android 启动，不依赖特权 CORE；内建设置/文件/浏览器仍在桌面内部打开。"
            } else {
                "Desktop 桌面模式：应用进入桌面窗口路线，需要 Shizuku / Sui 或无线调试提供特权能力。"
            },
        ))
        if (state.displayMode == DesktopDisplayMode.Android) {
            addView(choiceRow("Android 应用启动方式", AndroidAppLaunchStyle.entries, state.androidLaunchStyle, ::androidLaunchStyleLabel) {
                update { copy(androidLaunchStyle = it) }
            })
            addView(infoRow(
                "启动方式说明",
                if (state.androidLaunchStyle == AndroidAppLaunchStyle.Direct) {
                    "Direct：点击图标后直接启动目标 Android Activity。"
                } else {
                    "PseudoDirect：从真实图标锚点连续展开，再无缝交给目标 Android Activity。"
                },
            ))
        }
        addView(toggleRow("领航工作台", "顶栏工作台概览与窗口快速切换", state.workbenchEnabled) { update { copy(workbenchEnabled = it) } })
        buildDesktopGridSettings(this)
        addView(toggleRow("双击打开", "启动台项目需双击后启动", state.doubleClickOpen) { update { copy(doubleClickOpen = it) } })
        addView(toggleRow("启用窗口吸附", "自由窗口拖到桌面边缘后吸附到半屏/全屏区域", state.windowSnappingEnabled) { update { copy(windowSnappingEnabled = it) } })
        addView(actionRow("应用小组件…", "选择已安装应用提供的桌面小组件；首次添加由系统弹窗授权") { onShowAppWidgetPicker() })
        addView(infoRow("独立设置", "Dock、顶栏、底栏、窗口与启动台均为左侧独立设置页"))
        addView(infoRow("快捷键", "请在左侧“快捷键”页面查看和修改全部桌面快捷键"))
    }
    private fun buildShortcutsPage(parent: LinearLayout) = with(parent) {
        addView(infoRow("说明", context.getString(R.string.settings_shortcuts_help)))
        val current = shortcutStore.load()
        DesktopShortcutAction.entries.forEach { action ->
            addView(shortcutRow(action, current.getValue(action)))
        }
        addView(MaterialButton(context).apply {
            text = context.getString(R.string.settings_shortcuts_reset_all)
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener {
                shortcutStore.resetAll()
                onShortcutsChanged()
                DesktopFeedback.show(this@DesktopSettingsPanel, R.string.settings_shortcut_saved)
                renderCategory(Category.Shortcuts, animate = false)
            }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { topMargin = dp(16) })
    }

    private fun shortcutRow(action: DesktopShortcutAction, shortcut: DesktopShortcut): View =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = Material3Tokens.ripple(Material3Tokens.Surface, dp(12))
            isClickable = true
            isFocusable = true
            contentDescription = "${context.getString(action.titleRes)} · ${shortcut.displayLabel()}"
            addView(label(context.getString(action.titleRes), 13f, false, onSurface()), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(label(shortcut.displayLabel(), 12f, true, themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary)))
            setOnClickListener { showShortcutEditor(action) }
        }

    private fun showShortcutEditor(action: DesktopShortcutAction) {
        val current = shortcutStore.load().getValue(action)
        var candidate: DesktopShortcut? = null
        val status = label(
            context.getString(R.string.settings_shortcut_capture_current, current.displayLabel()),
            12f,
            false,
            onSurfaceVariant(),
        )
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(4))
            addView(label(context.getString(R.string.settings_shortcut_capture_prompt), 13f, true, onSurface()))
            addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(action.titleRes),
                content = body,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                neutralAction = DesktopMaterialDialogAction("restore", context.getString(R.string.settings_shortcut_restore_default), dismissAfterClick = false) { handle ->
                    shortcutStore.reset(action)
                    onShortcutsChanged()
                    handle.dismiss()
                    renderCategory(Category.Shortcuts, animate = false)
                },
                positiveAction = DesktopMaterialDialogAction("save", context.getString(android.R.string.ok), enabled = false, dismissAfterClick = false) { handle ->
                    val selected = candidate ?: return@DesktopMaterialDialogAction
                    shortcutStore.save(action, selected)
                    onShortcutsChanged()
                    DesktopFeedback.show(this@DesktopSettingsPanel, R.string.settings_shortcut_saved)
                    handle.dismiss()
                    renderCategory(Category.Shortcuts, animate = false)
                },
                preferredHeightDp = 320,
                onKey = { handle, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) {
                        false
                    } else if (keyCode == KeyEvent.KEYCODE_BACK) {
                        handle.dismiss()
                        true
                    } else {
                        val next = DesktopShortcut(
                            keyCode = keyCode,
                            ctrl = event.isCtrlPressed,
                            alt = event.isAltPressed,
                            shift = event.isShiftPressed,
                            meta = event.isMetaPressed,
                        )
                        when {
                            next.isModifierOnly() -> {
                                candidate = null
                                status.text = context.getString(R.string.settings_shortcut_modifier_only)
                                handle.setActionEnabled("save", false)
                            }
                            else -> {
                                val conflict = shortcutStore.conflictFor(next, action)
                                if (conflict != null) {
                                    candidate = null
                                    status.text = context.getString(
                                        R.string.settings_shortcut_conflict,
                                        context.getString(conflict.titleRes),
                                    )
                                    handle.setActionEnabled("save", false)
                                } else {
                                    candidate = next
                                    status.text = context.getString(R.string.settings_shortcut_capture_candidate, next.displayLabel())
                                    handle.setActionEnabled("save", true)
                                }
                            }
                        }
                        true
                    }
                },
            )
        )
    }

        private fun buildBatteryPage(parent: LinearLayout) = with(parent) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        val status = batteryStatusLabel(
            intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                ?: BatteryManager.BATTERY_STATUS_UNKNOWN,
        )

        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(16))
            addView(label(if (percent >= 0) "$percent%" else "--", 42f, false, onSurface()))
            addView(label(status, 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
            addView(LinearProgressIndicator(context).apply {
                isIndeterminate = percent < 0
                if (percent >= 0) setProgressCompat(percent, false)
                trackThickness = dp(6)
                trackColor = themeColor(com.google.android.material.R.attr.colorSurfaceVariant, Material3Tokens.SurfaceContainer)
                setIndicatorColor(
                                        if (percent in 0..20) themeColor(android.R.attr.colorError, Material3Tokens.Error)

                    else themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary),
                )
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(12)).apply { topMargin = dp(12) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(label("配件电量", 12f, true, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(18)
            bottomMargin = dp(8)
        })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(14))
            addView(label(
                "未检测到可报告电量的配件。\n手写笔需 Android 12 及以上并已连接；蓝牙耳机需支持电量上报，并已在系统蓝牙中配对连接。",
                11f,
                false,
                onSurfaceVariant(),
            ))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            contentDescription = "添加电量小组件 · 在桌面显示本机电量"
            background = Material3Tokens.ripple(Material3Tokens.SurfaceContainerHigh, dp(14))
            addView(label("⊞", 17f, false, themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary)), LayoutParams(dp(28), LayoutParams.WRAP_CONTENT))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(label("添加电量小组件", 13f, false, onSurface()))
                addView(label("在桌面显示本机电量卡片，可拖动位置", 10.5f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(label("›", 19f, false, onSurfaceVariant()))
            setOnClickListener { onAddDesktopWidget(DesktopWidgetType.Battery) }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })

        addView(MaterialButton(context).apply {
            text = "Android 电池设置"
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
            gravity = Gravity.END
            topMargin = dp(10)
        })
    }

    private fun buildGamepadPage(parent: LinearLayout) = with(parent) {
                val devices = InputDevice.getDeviceIds()
            .map { deviceId -> InputDevice.getDevice(deviceId) }
            .filterNotNull()
            .sortedBy { it.name.lowercase() }
        if (devices.isEmpty()) {
            addView(infoRow("输入设备", "未检测到输入设备"))
        } else {
            devices.take(18).forEach { device ->
                val source = when {
                    device.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD -> "GAMEPAD"
                    device.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK -> "JOYSTICK"
                    device.sources and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD -> "KEYBOARD"
                    else -> "INPUT"
                }
                addView(infoRow(device.name, "$source · vendor=${device.vendorId} product=${device.productId}"))
            }
        }
        addView(infoRow("按键测试", "在桌面获得焦点后可直接使用键盘/手柄控制窗口；系统会把真实 KeyEvent 送入当前窗口"))
    }

    private fun buildWifiPage(parent: LinearLayout) = with(parent) {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        addView(infoRow("无线局域网", if (manager.isWifiEnabled) "已开启" else "已关闭"))
        addView(infoRow("附近的网络", "Android 10+ 的扫描与连接由系统网络面板负责"))
        addView(actionRow("扫描 / 打开系统网络设置", "进入系统互联网连接面板") {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIFI_SETTINGS)
            context.startActivity(intent)
        })
    }

    private fun buildBluetoothPage(parent: LinearLayout) = with(parent) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val adapter = if (granted) runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull() else null
        addView(infoRow("蓝牙", when {
            !granted -> "需要附近设备权限"
            adapter?.isEnabled == true -> "已开启"
            else -> "已关闭"
        }))
        addView(infoRow("已配对设备", if (granted) "${runCatching { adapter?.bondedDevices?.size ?: 0 }.getOrDefault(0)} 个" else "授权后可读取"))
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addView(actionRow("授予附近设备权限", "用于读取真实蓝牙开关与已配对设备状态") {
                (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 4208)
            })
        }
        addView(actionRow("打开系统蓝牙设置", "配对、连接和断开设备") {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        })
    }
    private fun buildWindowSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow("窗口管理方式", DesktopWindowMode.entries, state.windowMode, ::windowModeLabel) {
            update { copy(windowMode = it) }
        })
        addView(choiceRow("窗口弹出动画", DesktopWindowTransitionStyle.entries, state.windowOpenAnimation, ::windowTransitionLabel) {
            update { copy(windowOpenAnimation = it) }
        })
        addView(choiceRow("窗口关闭动画", DesktopWindowTransitionStyle.entries, state.windowCloseAnimation, ::windowTransitionLabel) {
            update { copy(windowCloseAnimation = it) }
        })
        addView(choiceRow("Dock / 运行栏恢复动画", DesktopWindowRestoreStyle.entries, state.windowRestoreAnimation, ::windowRestoreLabel) {
            update { copy(windowRestoreAnimation = it) }
        })
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(infoRow("应用窗口顶栏", "桌面模式使用标准标题栏，提供最小化、最大化和关闭按钮"))
        } else {
            addView(choiceRow("应用窗口顶栏", DesktopWindowChromeStyle.entries, state.windowChromeStyle, ::windowChromeStyleLabel) {
                update { copy(windowChromeStyle = it) }
            })
        }
        addView(sliderRow("标题栏高度", state.windowTitleBarHeightDp, 32, 72, " dp") { update { copy(windowTitleBarHeightDp = it) } }.apply {
            visibility = if (state.displayMode == DesktopDisplayMode.Desktop || state.windowChromeStyle == DesktopWindowChromeStyle.TitleBar) View.VISIBLE else View.GONE
        })
        addView(infoRow("独立窗口", windowRouteUserSummary()))
        addView(choiceRow("特权通道", DesktopPrivilegeChannel.entries, state.privilegeChannel, ::privilegeChannelLabel) {
            update { copy(privilegeChannel = it) }
        })
        addView(infoRow("授权说明", privilegeChannelUserSummary(state.privilegeChannel)))
        addView(actionRow("授予 Root 并连接核心", "在设备的 Root 管理器中授权后，应用可自动恢复窗口核心") {
            RootCoreBridge.requestAuthorization(context) { result ->
                if (!isAttachedToWindow) return@requestAuthorization
                DesktopFeedback.show(this@DesktopSettingsPanel, result.message, longDuration = true)
                if (result.coreStarted) update { copy(privilegeChannel = DesktopPrivilegeChannel.Root) }
                renderCategory(Category.Window, animate = false)
            }
        })
        if (RootCoreBridge.isAuthorized(context)) {
            addView(actionRow("停止自动使用 Root", "下次需要 Root 时必须重新点击授权") {
                RootCoreBridge.revokeAuthorization(context)
                if (state.privilegeChannel == DesktopPrivilegeChannel.Root) update { copy(privilegeChannel = DesktopPrivilegeChannel.Auto) }
                renderCategory(Category.Window, animate = false)
            })
        }
        addView(infoRow(
            "窗口快捷键",
            "Meta+←/→ 聚焦 · Meta+Ctrl+←/→ 重排 · Meta+V 浮动切换 · Meta+Shift+V 平铺/浮动焦点切换 · Meta+Shift+F 全屏 · Meta+Q 关闭",
        ))
        addView(infoRow("最小化", "Alt+M 最小化当前窗口"))
        addView(infoRow("自由窗口", "窗口保持独立大小与位置，标题栏可拖动，边缘和角落可连续调整大小；平铺和浮动窗口均可点击置顶，弹窗保持在上层"))
    }

    private fun buildLauncherSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow("材质", DesktopSurfaceStyle.entries, state.launcherSurfaceStyle, ::surfaceLabel) { style ->
            update { copy(launcherSurfaceStyle = style) }
            renderCategory(Category.Launcher, animate = false)
        })
        addView(choiceRow("显示方式", DesktopLauncherPresentation.entries, state.launcherPresentation, ::launcherPresentationLabel) {
            update { copy(launcherPresentation = it) }
        })
        addView(choiceRow("排列方式", DesktopLauncherLayoutMode.entries, state.launcherLayoutMode, ::launcherLayoutLabel) {
            update { copy(launcherLayoutMode = it) }
        })
        val blurRadiusRow = sliderRow("模糊半径", state.launcherBlurRadiusDp, 8, 40, " dp") { update { copy(launcherBlurRadiusDp = it) } }.apply {
            visibility = if (state.launcherSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.launcherSurfaceStyle == DesktopSurfaceStyle.Acrylic) View.VISIBLE else View.GONE
        }
        addView(blurRadiusRow)
        addView(sliderRow("每行图标", state.launcherColumns, 3, 12, "") { update { copy(launcherColumns = it) } })
        addView(sliderRow("每页行数", state.launcherRows, 2, 8, "") { update { copy(launcherRows = it) } })
        addView(sliderRow("图标大小", state.launcherIconSizeDp, 40, 124, " dp") { update { copy(launcherIconSizeDp = it) } })
        addView(toggleRow("显示名称", "关闭后启动台只显示应用图标", state.launcherShowLabels) { update { copy(launcherShowLabels = it) } })
        addView(infoRow("默认分页", "${state.launcherColumns} × ${state.launcherRows} = ${state.launcherColumns * state.launcherRows} 个应用/页；左右滑动换页"))
    }

    /** 移动模式桌面网格：与启动台网格互相独立，改动后桌面图标立即重新排布。 */
    private fun buildDesktopGridSettings(parent: LinearLayout) = with(parent) {
        addView(sliderRow("桌面每行图标", state.desktopColumns, 3, 12, " 个") { update { copy(desktopColumns = it) } })
        addView(sliderRow("桌面每屏行数", state.desktopRows, 3, 12, " 行") { update { copy(desktopRows = it) } })
        addView(infoRow("桌面网格", "${state.desktopColumns} × ${state.desktopRows} = ${state.desktopColumns * state.desktopRows} 个图标/屏；改动后自动重排"))
    }
        private fun customMonetPalette(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(10), 0, dp(12))
        addView(label("自定义 Material 种子色", 12f, true, onSurfaceVariant()))
        addView(label("选择一个种子色后，由 Material 3 自动生成 Primary、Container 与 Surface 全层级色阶。", 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        val grid = GridLayout(context).apply {
            columnCount = 6
            rowCount = 2
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        MONET_SEEDS.forEach { seed ->
            val selected = seed == state.customColorSeedArgb
            grid.addView(MaterialButton(context).apply {
                text = if (selected) "✓" else ""
                isAllCaps = false
                minWidth = 0
                minHeight = 0
                insetTop = 0
                insetBottom = 0
                cornerRadius = dp(16)
                backgroundTintList = ColorStateList.valueOf(seed)
                strokeWidth = if (selected) dp(3) else dp(1)
                strokeColor = ColorStateList.valueOf(if (selected) onSurface() else Material3Tokens.OutlineVariant)
                setTextColor(if (ColorUtils.calculateLuminance(seed) > 0.45) Color.BLACK else Color.WHITE)
                contentDescription = "选择 Material 种子色 ${formatSeed(seed)}"
                setOnClickListener {
                    update { copy(colorSource = DesktopColorSource.Custom, customColorSeedArgb = seed) }
                }
            }, GridLayout.LayoutParams().apply {
                width = dp(52)
                height = dp(52)
                setMargins(dp(4), dp(6), dp(4), dp(2))
            })
        }
        addView(grid, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        val field = TextInputLayout(context).apply {
            hint = "自定义 HEX 种子色（#RRGGBB）"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        val input = TextInputEditText(context).apply {
            setSingleLine(true)
            setText(formatSeed(state.customColorSeedArgb))
            contentDescription = "自定义 Material 种子色"
        }
        field.addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        addView(MaterialButton(context).apply {
            text = "应用种子色"
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener {
                val parsed = parseSeed(input.text?.toString().orEmpty())
                if (parsed == null) {
                    field.error = "请输入 #RRGGBB 格式颜色"
                } else {
                    field.error = null
                    update { copy(colorSource = DesktopColorSource.Custom, customColorSeedArgb = parsed) }
                }
            }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { gravity = Gravity.END; topMargin = dp(8) })
    }

    private fun materialColorHierarchyPreview(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(10), 0, dp(12))
        addView(label("Material 3 层级预览", 12f, true, onSurfaceVariant()))
        val roles = listOf(
            Triple("Primary", Material3Tokens.Primary, Material3Tokens.OnPrimary),
            Triple("Primary\nContainer", Material3Tokens.PrimaryContainer, Material3Tokens.OnPrimaryContainer),
            Triple("Secondary\nContainer", Material3Tokens.SecondaryContainer, Material3Tokens.OnSecondaryContainer),
            Triple("Tertiary\nContainer", Material3Tokens.TertiaryContainer, Material3Tokens.OnTertiaryContainer),
            Triple("Surface\nLow", Material3Tokens.SurfaceContainerLow, Material3Tokens.OnSurface),
            Triple("Surface\nContainer", Material3Tokens.SurfaceContainer, Material3Tokens.OnSurface),
            Triple("Surface\nHigh", Material3Tokens.SurfaceContainerHigh, Material3Tokens.OnSurface),
            Triple("Surface\nHighest", Material3Tokens.SurfaceContainerHighest, Material3Tokens.OnSurface),
        )
        val grid = GridLayout(context).apply { columnCount = 4 }
        roles.forEach { (name, color, onColor) ->
            grid.addView(label(name, 10f, true, onColor).apply {
                gravity = Gravity.CENTER
                minHeight = dp(56)
                background = Material3Tokens.surface(color, dp(14), Material3Tokens.OutlineVariant, 1)
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }, GridLayout.LayoutParams().apply {
                width = dp(112)
                height = dp(64)
                setMargins(dp(4), dp(5), dp(4), dp(5))
            })
        }
        addView(grid, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun parseSeed(text: String): Int? {
        val normalized = text.trim().removePrefix("#")
        if (normalized.length != 6 || normalized.any { it.digitToIntOrNull(16) == null }) return null
        return (0xFF000000L or normalized.toLong(16)).toInt()
    }

    private fun formatSeed(seed: Int): String = String.format("#%06X", seed and 0xFFFFFF)

    private fun remoteWallpaperEditor(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(10), 0, dp(12))
        addView(label("网络图片 / 图片 API", 12f, true, onSurfaceVariant()))
        val field = TextInputLayout(context).apply {
            hint = "https://…"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        val input = TextInputEditText(context).apply {
            setSingleLine(true)
            setText(state.wallpaperUrl)
            contentDescription = "网络壁纸 URL"
        }
        field.addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(MaterialButton(context).apply {
            text = "应用网络壁纸"
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener {
                val url = input.text?.toString()?.trim().orEmpty()
                update { copy(wallpaperMode = DesktopWallpaperMode.Remote, wallpaperUrl = url) }
            }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { gravity = Gravity.END; topMargin = dp(8) })
    }

        private fun buildRemoteSettings(parent: LinearLayout) = with(parent) {
        val code = RemoteDesktopGateway.currentPairingCode()
        addView(infoRow("6 位配对码", code))
        addView(infoRow("连接方式", "Androiddesktop 启动即自动广播；桌面控制端会自动搜索局域网 / Bluetooth PAN 中的设备"))
        addView(infoRow("永久配对", "首次输入 6 位码后签发独立长期凭据；后续自动认证，不再重复输入配对码"))
        addView(infoRow("已配对控制端", "${RemoteDesktopGateway.pairedClientCount()} 台"))
        addView(infoRow("设备 ID", RemoteDesktopGateway.stableDeviceId().ifBlank { "服务初始化中" }))
    }

    private fun buildDockPage(parent: LinearLayout) = with(parent) {
        addView(toggleRow("智能隐藏 Dock", "窗口工作时减少 Dock 遮挡", state.autoHideDock) { update { copy(autoHideDock = it) } })
        buildDockSettings(this)
    }

    private fun buildDockSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow("材质", DesktopSurfaceStyle.entries, state.dockSurfaceStyle, ::surfaceLabel) { style ->
            update { copy(dockSurfaceStyle = style) }
            renderCategory(Category.Dock, animate = false)
        })
        addView(choiceRow("方向", DesktopBarDirection.entries, state.dockDirection, ::directionLabel) { update { copy(dockDirection = it) } })
        addView(sliderRow("大小", state.dockSizePercent, 70, 150, "%") { update { copy(dockSizePercent = it) } })
        val opacityRow = sliderRow("透明度", state.dockOpacityPercent, 12, 100, "%") { update { copy(dockOpacityPercent = it) } }.apply {
            visibility = if (state.dockSurfaceStyle == DesktopSurfaceStyle.Solid) View.GONE else View.VISIBLE
        }
        addView(opacityRow)
        addView(sliderRow("模糊半径", state.dockBlurRadiusDp, 4, 40, " dp") { update { copy(dockBlurRadiusDp = it) } }.apply {
            visibility = if (state.dockSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.dockSurfaceStyle == DesktopSurfaceStyle.Acrylic) View.VISIBLE else View.GONE
        })
        addView(sliderRow("偏移距离", state.dockOffsetDp, 0, 48, " dp") { update { copy(dockOffsetDp = it) } })
        addView(choiceRow("鼠标聚焦预设", DesktopDockHoverStyle.entries, state.dockHoverStyle, ::dockHoverStyleLabel) { update { copy(dockHoverStyle = it) } })
        addView(sliderRow("聚焦最大缩放", state.dockHoverScalePercent, 100, 240, "%") { update { copy(dockHoverScalePercent = it) } })
        addView(sliderRow("聚焦影响半径", state.dockHoverRadiusPercent, 100, 500, "% 图标间距") { update { copy(dockHoverRadiusPercent = it) } })
        addView(sliderRow("聚焦抬升", state.dockHoverLiftPercent, 0, 60, "% 图标间距") { update { copy(dockHoverLiftPercent = it) } })
        addView(sliderRow("光照强度", state.dockHoverGlowPercent, 0, 100, "%") { update { copy(dockHoverGlowPercent = it) } })
        addView(sliderRow("跟手动画", state.dockHoverAnimationMs, 0, 240, " ms") { update { copy(dockHoverAnimationMs = it) } })
        addView(sliderRow("分割线粗细", state.dockSeparatorThicknessDp, 1, 4, " dp") { update { copy(dockSeparatorThicknessDp = it) } })
        addView(sliderRow("分割线长度", state.dockSeparatorLengthPercent, 30, 100, "%") { update { copy(dockSeparatorLengthPercent = it) } })
        addView(sliderRow("分割线透明度", state.dockSeparatorOpacityPercent, 0, 100, "%") { update { copy(dockSeparatorOpacityPercent = it) } })
        addView(sliderRow("分割线间距", state.dockSeparatorMarginDp, 0, 24, " dp") { update { copy(dockSeparatorMarginDp = it) } })
        addView(infoRow("排列规则", "固定应用、运行区与最小化窗口按组排列；鼠标聚焦时由 Rust 累计让位，图标不会互相覆盖"))
        addView(infoRow("运行区规则", "所有运行中的应用都会显示；已固定应用只在固定区显示一次"))

        addView(sectionHeader("图标"))
        addView(sliderRow("图标默认大小", state.dockIconSizeDp, 24, 96, " dp") { update { copy(dockIconSizeDp = it) } })
        addView(choiceRow("图标效果（放大和光效）", DesktopDockHoverStyle.entries, state.dockHoverStyle, ::dockHoverStyleLabel) { update { copy(dockHoverStyle = it) } })
        addView(sliderRow("图标缩放后大小", state.dockIconScaledSizeDp, 48, 180, " dp") { update { copy(dockIconScaledSizeDp = it) } })
        addView(sliderRow("图标光照强度", state.dockIconGlowPercent, 0, 100, "%") { update { copy(dockIconGlowPercent = it) } })
        addView(sliderRow("图标背景光照强度", state.dockIconBackgroundGlowPercent, 0, 100, "%") { update { copy(dockIconBackgroundGlowPercent = it) } })
        addView(sliderRow("图标背景光照颜色 R", (state.dockIconBackgroundGlowColorRgb shr 16) and 0xFF, 0, 255, "") { update { copy(dockIconBackgroundGlowColorRgb = (dockIconBackgroundGlowColorRgb and 0x00FFFF) or (it shl 16)) } })
        addView(sliderRow("图标背景光照颜色 G", (state.dockIconBackgroundGlowColorRgb shr 8) and 0xFF, 0, 255, "") { update { copy(dockIconBackgroundGlowColorRgb = (dockIconBackgroundGlowColorRgb and 0xFF00FF) or (it shl 8)) } })
        addView(sliderRow("图标背景光照颜色 B", state.dockIconBackgroundGlowColorRgb and 0xFF, 0, 255, "") { update { copy(dockIconBackgroundGlowColorRgb = (dockIconBackgroundGlowColorRgb and 0xFFFF00) or it) } })
        addView(infoRow("当前光照颜色", "#%06X".format(Locale.US, state.dockIconBackgroundGlowColorRgb and 0xFFFFFF)))
        addView(sliderRow("图标之间距离大小", state.dockIconSpacingDp, 0, 48, " dp") { update { copy(dockIconSpacingDp = it) } })
        addView(sliderRow("图标倒影强度", state.dockReflectionPercent, 0, 90, "%") { update { copy(dockReflectionPercent = it) } })
        addView(sliderRow("图标倒影间距", state.dockReflectionGapDp, 0, 12, " dp") { update { copy(dockReflectionGapDp = it) } })

        addView(sectionHeader("Dock 位置与沉浸"))
        addView(sliderRow("Dock 距离屏幕边缘大小", state.dockEdgeMarginDp, 0, 120, " dp") { update { copy(dockEdgeMarginDp = it) } })
        addView(toggleRow("Dock 空闲时使用沉浸模式", "空闲时淡出 Dock，鼠标移回边缘恢复", state.autoHideDock) { update { copy(autoHideDock = it) } })
        addView(sliderRow("沉浸模式延迟显示时间", state.dockIdleDelayMs, 0, 8000, " ms") { update { copy(dockIdleDelayMs = it) } })
        addView(infoRow("Dock 所在屏幕位置", directionLabel(state.dockDirection) + "（由上方「方向」设置控制）"))

        addView(sectionHeader("最小化窗口"))
        addView(toggleRow("开启最小化窗口到 Dock", "最小化后收进 Dock，黑线右侧显示窗口预览", state.dockMinimizeToDock) { update { copy(dockMinimizeToDock = it) } })
        addView(toggleRow("关闭窗口最小化动画", "开启后直接隐藏，不播放收拢动画", !state.dockMinimizeAnimationEnabled) { update { copy(dockMinimizeAnimationEnabled = !it) } })
        addView(toggleRow("按住 Shift 键减慢最小化动画", "按住 Shift 时动画时长放慢到三分之一", state.dockMinimizeShiftSlow) { update { copy(dockMinimizeShiftSlow = it) } })
        addView(toggleRow("将窗口最小化至应用程序图标", "开启后最小化目标对齐应用图标而不是预览条", state.dockMinimizeToAppIcon) { update { copy(dockMinimizeToAppIcon = it) } })
        addView(toggleRow("定时刷新后台预览", "轮流更新后台内置窗口的缩略图", state.dockMinimizeLiveRefresh) { update { copy(dockMinimizeLiveRefresh = it) } })
        addView(sliderRow("最小化窗口图标位置（右侧偏移）", state.dockMinimizeIconOffsetDp, 0, 320, " dp") { update { copy(dockMinimizeIconOffsetDp = it) } })
        addView(choiceRow("最小化窗口使用特效", DesktopDockMinimizeEffect.entries, state.dockMinimizeEffect, ::dockMinimizeEffectLabel) { update { copy(dockMinimizeEffect = it) } })
        addView(sliderRow("最小化窗口动画速度", state.dockMinimizeAnimationSpeedPercent, 25, 300, "%") { update { copy(dockMinimizeAnimationSpeedPercent = it) } })
        addView(sliderRow("等待最小化窗口动画渲染帧数", state.dockMinimizeFrameWait, 0, 6, " 帧") { update { copy(dockMinimizeFrameWait = it) } })
        addView(infoRow("最小化窗口图标位置", "右侧图标旁（黑线右方预览条）"))
        addView(sectionHeader("窗口预览"))
        addView(sliderRow("预览宽度", state.dockPreviewWidthDp, 96, 320, " dp") { update { copy(dockPreviewWidthDp = it) } })
        addView(sliderRow("预览高度", state.dockPreviewHeightDp, 64, 240, " dp") { update { copy(dockPreviewHeightDp = it) } })
        addView(sliderRow("预览圆角", state.dockPreviewRadiusDp, 0, 28, " dp") { update { copy(dockPreviewRadiusDp = it) } })
        addView(sliderRow("预览弹出动画", state.dockPreviewAnimationMs, 0, 480, " ms") { update { copy(dockPreviewAnimationMs = it) } })
    }

    private fun dockMinimizeEffectLabel(effect: DesktopDockMinimizeEffect): String = when (effect) {
        DesktopDockMinimizeEffect.Suck -> "吮吸效果"
        DesktopDockMinimizeEffect.Genie -> "神奇效果"
        DesktopDockMinimizeEffect.Scale -> "缩放效果"
    }

    private fun buildFinderSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow("材质", DesktopSurfaceStyle.entries, state.finderSurfaceStyle, ::surfaceLabel) { style ->
            update { copy(finderSurfaceStyle = style) }
            renderCategory(Category.TopBar, animate = false)
        })
        addView(toggleRow("显示顶栏", "DMS / niri 三段式顶栏", state.finderEnabled) { update { copy(finderEnabled = it) } })
        addView(sliderRow("高度", state.finderHeightDp, 48, 72, " dp") { update { copy(finderHeightDp = it) } })
        addView(sliderRow("卡片圆角", state.finderCornerRadiusDp, 8, 32, " dp") { update { copy(finderCornerRadiusDp = it) } })
        addView(infoRow("背景", "三段胶囊卡片支持高斯、亚克力、透明与 Material 不透明层级色"))
        val blurRadiusRow = sliderRow("模糊半径", state.finderBlurRadiusDp, 4, 40, " dp") { update { copy(finderBlurRadiusDp = it) } }.apply {
            visibility = if (state.finderSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.finderSurfaceStyle == DesktopSurfaceStyle.Acrylic) View.VISIBLE else View.GONE
        }
        addView(blurRadiusRow)
        addView(toggleRow("显示日期", null, state.finderShowDate) { update { copy(finderShowDate = it) } })
        addView(toggleRow("显示农历", "日期与时间面板显示农历日期", state.finderShowLunar) { update { copy(finderShowLunar = it) } })
        addView(toggleRow("显示秒数", null, state.finderShowSeconds) { update { copy(finderShowSeconds = it) } })
        addView(toggleRow("显示电量", null, state.finderShowBattery) { update { copy(finderShowBattery = it) } })
        addView(toggleRow("显示核心状态", "区分 ADB shell 与 persistent core", state.finderShowCoreStatus) { update { copy(finderShowCoreStatus = it) } })
        val islandAppsRow = actionRow(
            "允许上岛的应用",
            if (state.finderIslandAllowedPackages.isEmpty()) "尚未选择应用" else "已允许 ${state.finderIslandAllowedPackages.size} 个应用",
        ) { showIslandAppPicker() }.apply {
            visibility = if (state.finderIslandAllowlistEnabled) View.VISIBLE else View.GONE
        }
        addView(toggleRow("限制通知上岛", "开启后只有选中的应用通知可以替换居中时间条", state.finderIslandAllowlistEnabled) { enabled ->
            update { copy(finderIslandAllowlistEnabled = enabled) }
            animateSettingsRowVisibility(islandAppsRow, enabled)
        })
        addView(islandAppsRow)
    }
    private fun showIslandAppPicker() {
        val packageManager = context.packageManager
        val allowed = state.finderIslandAllowedPackages.toMutableSet()
        val apps = linkedMapOf<String, Pair<String, android.graphics.drawable.Drawable?>>()
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        packageManager.queryIntentActivities(launcherIntent, 0).forEach { resolveInfo ->
            val packageName = resolveInfo.activityInfo?.packageName?.trim().orEmpty()
            if (packageName.isEmpty()) return@forEach
            val label = resolveInfo.loadLabel(packageManager)?.toString()?.trim().orEmpty().ifBlank { packageName }
            val icon = runCatching { resolveInfo.loadIcon(packageManager) }.getOrNull()
            apps[packageName] = label to icon
        }
        DesktopNotificationRepository.snapshot().forEach { entry ->
            if (entry.packageName !in apps) {
                val icon = runCatching { packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                apps[entry.packageName] = entry.appLabel to icon
            }
        }

        val list = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(8))
            addView(label("只有选中的应用通知可以临时替换居中时间条；通知中心仍显示全部通知。", 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            })
        }
        if (apps.isEmpty()) {
            list.addView(infoRow("应用", "未发现可选择的应用"))
        } else {
            apps.entries.sortedBy { it.value.first.lowercase() }.forEach { (packageName, appInfo) ->
                val selector = MaterialSwitch(context).apply {
                    isChecked = packageName in allowed
                    minimumWidth = dp(52)
                    minimumHeight = dp(48)
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) allowed += packageName else allowed -= packageName
                    }
                }
                list.addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56)
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                    isClickable = true
                    isFocusable = true
                    background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
                    addView(ImageView(context).apply {
                        setImageDrawable(MonochromeIconTint.of("pkg:$packageName", appInfo.second, onSurfaceVariant(), resources = context.resources))
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
                    addView(LinearLayout(context).apply {
                        orientation = VERTICAL
                        addView(label(appInfo.first, 13f, false, onSurface()))
                        addView(label(packageName, 10f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                    }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    addView(selector)
                    setOnClickListener { selector.isChecked = !selector.isChecked }
                }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        val content = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "允许通知上岛",
                content = content,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("save", context.getString(android.R.string.ok), dismissAfterClick = false) { handle ->
                    update { copy(finderIslandAllowedPackages = allowed.toSet()) }
                    handle.dismiss()
                    renderCategory(Category.TopBar, animate = false)
                },
                preferredHeightDp = 560,
            )
        )
    }
        private fun notificationIslandPermissionPanel(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(12), 0, dp(8))
        addView(label("允许上岛的应用", 12f, true, onSurfaceVariant()))
        addView(label("关闭某个应用后，它仍会进入通知中心，但不会替换中央时间胶囊。", 10.5f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = context.packageManager.queryIntentActivities(launchIntent, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val labelText = info.loadLabel(context.packageManager).toString().ifBlank { pkg.substringAfterLast('.') }
                Triple(pkg, labelText, runCatching { info.loadIcon(context.packageManager) }.getOrNull())
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        apps.forEach { (pkg, appLabel, icon) ->
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                addView(MaterialCardView(context).apply {
                    radius = dp(22).toFloat()
                    cardElevation = 0f
                    setCardBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurfaceContainer, Material3Tokens.SurfaceContainer))
                    addView(ImageView(context).apply {
                        setImageDrawable(MonochromeIconTint.of("pkg:$pkg", icon, onSurfaceVariant(), resources = context.resources))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                    }, FrameLayout.LayoutParams(dp(44), dp(44)))
                }, LayoutParams(dp(44), dp(44)))
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(label(appLabel, 12f, false, onSurface()))
                    addView(label(pkg, 9.5f, false, onSurfaceVariant()).apply { maxLines = 1 })
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                addView(MaterialSwitch(context).apply {
                    isChecked = pkg !in state.notificationIslandBlockedPackages
                    contentDescription = "$appLabel 允许上岛"
                    setOnCheckedChangeListener { _, allowed ->
                        update { copy(notificationIslandBlockedPackages = notificationIslandBlockedPackages.withMembership(pkg, !allowed)) }
                    }
                }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
            })
        }
    }

    private fun buildBottomBarPage(parent: LinearLayout) = with(parent) {

        buildBottomBarSettings(this)
        addDivider()
        buildStartMenuSettings(this)
    }

    private fun buildStartMenuSettings(parent: LinearLayout) = with(parent) {
        addView(choiceRow("样式", DesktopStartMenuStyle.entries, state.startMenuStyle, ::startMenuLabel) { update { copy(startMenuStyle = it) } })
        addView(infoRow("启用状态", if (state.bottomBarEnabled) "底栏已开启，开始菜单可用" else "底栏关闭时开始菜单不占用桌面"))
    }

    private fun buildBottomBarSettings(parent: LinearLayout) = with(parent) {

                addView(choiceRow("材质", DesktopSurfaceStyle.entries, state.bottomBarSurfaceStyle, ::surfaceLabel) { style ->
            update { copy(bottomBarSurfaceStyle = style) }
            renderCategory(Category.BottomBar, animate = false)
        })
        addView(toggleRow("启用底栏", "类 Windows 11 的居中任务栏", state.bottomBarEnabled) { update { copy(bottomBarEnabled = it) } })
        addView(choiceRow("方向", DesktopBarDirection.entries, state.bottomBarDirection, ::directionLabel) { update { copy(bottomBarDirection = it) } })
        addView(sliderRow("大小", state.bottomBarSizePercent, 75, 140, "%") { update { copy(bottomBarSizePercent = it) } })
        addView(sliderRow("透明度", state.bottomBarOpacityPercent, 20, 100, "%") { update { copy(bottomBarOpacityPercent = it) } }.apply {
            visibility = if (state.bottomBarSurfaceStyle == DesktopSurfaceStyle.Solid) View.GONE else View.VISIBLE
        })
        addView(infoRow("材质说明", "底栏材质独立设置，不再跟随 Dock、顶栏或启动台"))
    }

    private fun List<String>.withMembership(value: String, enabled: Boolean): List<String> =
        if (enabled) (this + value).distinct() else filterNot { it == value }

        private fun actionRow(name: String, supportingText: String, onClick: () -> Unit): View = MaterialButton(context).apply {
        text = name
        isAllCaps = false
        minHeight = dp(56)
        contentDescription = "$name · $supportingText"
        setOnClickListener { onClick() }
    }


    private fun scalePresetLabel(value: Int): String = when (value) {
        55 -> "小"
        65 -> "标准"
        80 -> "大"
        else -> "特大"
    }

    private fun batteryStatusLabel(status: Int): String = when (status) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "正在充电"
        BatteryManager.BATTERY_STATUS_FULL -> "已充满"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "正在使用电池"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "未充电"
        else -> "未知"
    }

    private fun wallpaperCandidateIds(): List<String> =
        (listOf(BUILT_IN_WALLPAPER_ID) + state.wallpaperUris).distinct()

    private fun activeWallpaperId(): String = when {
        state.wallpaperMode == DesktopWallpaperMode.BuiltIn -> BUILT_IN_WALLPAPER_ID
        state.wallpaperActiveUri == BUILT_IN_WALLPAPER_ID -> BUILT_IN_WALLPAPER_ID
        state.wallpaperActiveUri in state.wallpaperUris -> state.wallpaperActiveUri
        else -> state.wallpaperUris.firstOrNull() ?: BUILT_IN_WALLPAPER_ID
    }

    private fun toggleWallpaperId(current: List<String>, id: String): List<String> =
        if (id in current) current.filterNot { it == id } else current + id

    private fun wallpaperSelectionStrip(
        title: String,
        selectedIds: Set<String>,
        multiSelect: Boolean,
        onSelected: (String) -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(8), 0, dp(12))
        addView(label(title, 12f, true, onSurfaceVariant()))
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(4))
        }
        wallpaperCandidateIds().forEachIndexed { index, id ->
            val selected = id in selectedIds
            val card = MaterialCardView(context).apply {
                radius = dp(18).toFloat()
                strokeWidth = dp(if (selected) 3 else 1)
                strokeColor = if (selected) {
                    themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary)
                } else {
                    ColorUtils.setAlphaComponent(onSurfaceVariant(), 72)
                }
                setCardBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurfaceContainer, Material3Tokens.SurfaceContainer))
                isClickable = true
                isFocusable = true
                contentDescription = buildString {
                    append(if (id == BUILT_IN_WALLPAPER_ID) "默认壁纸" else "壁纸 ${index}")
                    if (selected) append(if (multiSelect) "，已加入集合" else "，当前选中")
                }
                val frame = FrameLayout(context)
                frame.addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    if (id == BUILT_IN_WALLPAPER_ID) {
                        setImageResource(R.drawable.default_wallpaper)
                    } else {
                        runCatching { setImageURI(Uri.parse(id)) }
                    }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                frame.addView(label(
                    (if (selected) "✓ " else "") + if (id == BUILT_IN_WALLPAPER_ID) "默认" else "壁纸 ${index}",
                    10.5f,
                    true,
                    Color.WHITE,
                ).apply {
                    gravity = Gravity.CENTER
                    setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, 132))
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(30), Gravity.BOTTOM))
                addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                AppMotion.installPressFeedback(this)
                setOnClickListener { onSelected(id) }
            }
            row.addView(card, LayoutParams(dp(132), dp(84)).apply { marginEnd = dp(10) })
        }
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private fun update(transform: DesktopCustomization.() -> DesktopCustomization) {
        state = store.load().transform()
        store.save(state)
        onCustomizationChanged(state)
    }

        private fun <T> choiceRow(
        name: String,
        values: List<T>,
        selected: T,
        labeler: (T) -> String,
        onSelected: (T) -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(8), 0, dp(14))
        val input = MaterialAutoCompleteTextView(context).apply {
            keyListener = null
            inputType = android.text.InputType.TYPE_NULL
            minHeight = dp(56)
            setTextColor(onSurface())
            setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, values.map(labeler)))
            setText(labeler(selected), false)
            contentDescription = name
            setOnItemClickListener { _, _, position, _ -> onSelected(values[position]) }
        }
        val field = TextInputLayout(context, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = name
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private fun sliderRow(
        name: String,
        value: Int,
        min: Int,
        max: Int,
        suffix: String,
        onValueCommitted: (Int) -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(10), 0, dp(12))
        val valueText = label("$name  $value$suffix", 12f, true, onSurfaceVariant())
        addView(valueText)
        val slider = Slider(context).apply {
            valueFrom = min.toFloat()
            valueTo = max.toFloat()
            stepSize = 1f
            this.value = value.coerceIn(min, max).toFloat()
            addOnChangeListener { _, sliderValue, fromUser ->
                if (fromUser) valueText.text = "$name  ${sliderValue.toInt()}$suffix"
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) = Unit
                override fun onStopTrackingTouch(slider: Slider) = onValueCommitted(slider.value.toInt())
            })
        }
        addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(4) })
    }

    private fun animateSettingsRowVisibility(view: View, visible: Boolean) {
        view.animate().cancel()
        if (AppMotion.reducedMotion(context)) {
            view.alpha = 1f
            view.translationY = 0f
            view.visibility = if (visible) View.VISIBLE else View.GONE
            return
        }
        if (visible) {
            if (view.visibility == View.VISIBLE) return
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.translationY = -dp(8).toFloat()
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(AppMotion.duration(context, 180L))
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        } else {
            if (view.visibility != View.VISIBLE) return
            view.animate()
                .alpha(0f)
                .translationY(-dp(8).toFloat())
                .setDuration(AppMotion.duration(context, 160L))
                .setInterpolator(MotionTokens.EaseOut)
                .withEndAction {
                    view.visibility = View.GONE
                    view.alpha = 1f
                    view.translationY = 0f
                }
                .start()
        }
    }
    private fun toggleRow(name: String, supportingText: String?, checked: Boolean, onChanged: (Boolean) -> Unit): View =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(0, dp(7), 0, dp(7))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(label(name, 13f, false, onSurface()))
                if (!supportingText.isNullOrBlank()) {
                    addView(label(supportingText, 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                }
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(MaterialSwitch(context).apply {
                isChecked = checked
                contentDescription = name
                setOnCheckedChangeListener { _, enabled -> onChanged(enabled) }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(18) })
        }



    /**
     * 名称与取值上下排列。早期版本用横向布局配固定 140dp 名称宽度，在窄面板里会把
     * 取值挤成逐字换行的竖排，行高暴涨到数千像素并顶飞后续所有设置分组。
     */
    private fun infoRow(name: String, value: String, bindValue: ((TextView) -> Unit)? = null): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(14), 0, dp(14))
        addView(label(name, 12f, true, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val valueView = label(value, 12f, false, themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary))
        addView(valueView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        bindValue?.invoke(valueView)
    }

    private fun LinearLayout.addDivider() = Unit

    private fun sectionHeader(text: String): TextView = label(text, 15f, true, onSurface()).apply {
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun title(text: String): TextView = label(text, 24f, true, onSurface())

    private fun label(text: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun categoryIcon(category: Category): Int = when (category) {
        Category.Appearance -> android.R.drawable.ic_menu_gallery
        Category.Display -> android.R.drawable.ic_menu_view
        Category.Desktop -> android.R.drawable.ic_menu_manage
        Category.Dock -> android.R.drawable.ic_menu_directions
        Category.TopBar -> android.R.drawable.ic_menu_info_details
        Category.BottomBar -> android.R.drawable.ic_menu_more
        Category.Window -> android.R.drawable.ic_menu_crop
        Category.Launcher -> android.R.drawable.ic_menu_agenda
        Category.FileApplications -> android.R.drawable.ic_menu_set_as
        Category.Shortcuts -> android.R.drawable.ic_menu_preferences
        Category.Battery -> android.R.drawable.ic_menu_recent_history
        Category.Gamepad -> android.R.drawable.ic_menu_compass
        Category.Wifi -> android.R.drawable.ic_menu_share
        Category.Bluetooth -> android.R.drawable.ic_menu_send
        Category.Remote -> android.R.drawable.ic_menu_upload
    }
    private fun navigationItemBackground(): StateListDrawable {
        val checked = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(themeColor(com.google.android.material.R.attr.colorSecondaryContainer, Material3Tokens.SecondaryContainer))
        }
        val normal = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.TRANSPARENT)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), checked)
            addState(intArrayOf(), normal)
        }
    }

    private fun navigationTextColors(): ColorStateList {

        val checked = themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, Material3Tokens.OnSurface)
        val normal = onSurfaceVariant()
        return ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(checked, normal),
        )
    }

    private fun onSurface(): Int = themeColor(com.google.android.material.R.attr.colorOnSurface, Material3Tokens.OnSurface)
    private fun onSurfaceVariant(): Int = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, Material3Tokens.OnSurfaceVariant)
    private fun themeColor(attr: Int, fallback: Int): Int = MaterialColors.getColor(context, attr, fallback)

        private fun windowTransitionLabel(value: DesktopWindowTransitionStyle): String = when (value) {
        DesktopWindowTransitionStyle.OvershootScale -> "放大回落"
        DesktopWindowTransitionStyle.CenterReveal -> "中心矩形展开"
        DesktopWindowTransitionStyle.VerticalReveal -> "顶部向下渐显"
        DesktopWindowTransitionStyle.Niri -> "Niri 居中缩放"
    }

    private fun windowRestoreLabel(value: DesktopWindowRestoreStyle): String = when (value) {
        DesktopWindowRestoreStyle.Genie -> "原先默认"
        DesktopWindowRestoreStyle.ContinuousScaleMove -> "原位无极缩放移动"
    }

    private fun windowChromeStyleLabel(value: DesktopWindowChromeStyle): String = when (value) {
        DesktopWindowChromeStyle.Handle -> "轻量横边"
        DesktopWindowChromeStyle.TitleBar -> "标题栏（图标 + 标题 + 三按钮）"
    }

    private fun displayModeLabel(value: DesktopDisplayMode): String = when (value) {
        DesktopDisplayMode.Android -> "Android 样式桌面"
        DesktopDisplayMode.Desktop -> "Desktop 桌面模式"
    }

    private fun androidLaunchStyleLabel(value: AndroidAppLaunchStyle): String = when (value) {
        AndroidAppLaunchStyle.Direct -> "Direct"
        AndroidAppLaunchStyle.PseudoDirect -> "PseudoDirect"
    }
    private fun windowModeLabel(value: DesktopWindowMode): String = when (value) {
        DesktopWindowMode.Rules -> "规则"
        DesktopWindowMode.Freeform -> "自由"
    }

    private fun privilegeChannelLabel(value: DesktopPrivilegeChannel): String =
        DesktopCoreNative.privilegeChannelLabelNative(value.ordinal)

    /**
     * What the user gets from the desktop window route, in words that help them decide.
     * The route itself has one implementation, so the previous trusted VirtualDisplay and AVC
     * details only added noise here.
     */
    private fun windowRouteUserSummary(): String =
        "应用在独立窗口中打开，可自由移动、缩放、最小化；切到前台后窗口与内容会恢复。使用前需要先选择一种特权通道并完成授权。"

    /** Where each privilege channel comes from and what the user must do to authorize it. */
    private fun privilegeChannelUserSummary(value: DesktopPrivilegeChannel): String = when (value) {
        DesktopPrivilegeChannel.Auto -> "自动：优先使用已明确授权的通道，没有时再尝试其他可用通道。"
        DesktopPrivilegeChannel.ShizukuSui -> "Shizuku / Sui：安装并启动 Shizuku（或启用 Sui 模块），然后在应用内授权；日常使用不需要连接电脑。"
        DesktopPrivilegeChannel.WirelessAdb -> "无线调试：在本机开启无线调试并完成一次配对后授权；重新开机或断连后可能需要再连一次。"
        DesktopPrivilegeChannel.Stellar -> "Stellar：需要设备自带的 Stellar 特权服务；当前未接入时会明确提示不可用。"
        DesktopPrivilegeChannel.Root -> "Root：在设备的 Root 管理器中授权，授权后可自动恢复窗口核心；撤销后停止自动尝试。"
    }

    private fun themeLabel(value: DesktopThemeMode): String = when (value) {
        DesktopThemeMode.System -> "跟随系统"
        DesktopThemeMode.Light -> "浅色"
        DesktopThemeMode.Dark -> "深色"
    }

    private fun colorSourceLabel(value: DesktopColorSource): String = when (value) {
        DesktopColorSource.System -> "系统"
        DesktopColorSource.Wallpaper -> "当前壁纸"
        DesktopColorSource.Custom -> "调色盘"
    }

    private fun colorSourceSummary(): String = when (state.colorSource) {
        DesktopColorSource.System -> "Android 系统动态色（Monet）"
        DesktopColorSource.Wallpaper -> "${formatSeed(state.wallpaperColorSeedArgb)} · 当前 Androiddesktop 壁纸"
        DesktopColorSource.Custom -> "${formatSeed(state.customColorSeedArgb)} · 自定义 Material 种子色"
    }

    private fun launcherPresentationLabel(value: DesktopLauncherPresentation): String = when (value) {
        DesktopLauncherPresentation.Fullscreen -> "全屏"
        DesktopLauncherPresentation.Window -> "窗口"
    }

    private fun launcherLayoutLabel(value: DesktopLauncherLayoutMode): String = when (value) {
        DesktopLauncherLayoutMode.PagedGrid -> "分页网格"
        DesktopLauncherLayoutMode.AlphabeticalList -> "字母列表"
    }

    private fun wallpaperModeLabel(value: DesktopWallpaperMode): String = when (value) {
        DesktopWallpaperMode.BuiltIn -> "默认"
        DesktopWallpaperMode.Local -> "本地"
        DesktopWallpaperMode.Remote -> "网络/API"
    }

        private fun dockHoverStyleLabel(value: DesktopDockHoverStyle): String = when (value) {
        DesktopDockHoverStyle.Macos -> "macOS"
        DesktopDockHoverStyle.MyDockFinder -> "MyDockFinder"
        DesktopDockHoverStyle.ScaleOnly -> "仅缩放"
        DesktopDockHoverStyle.GlowScale -> "光照 + 缩放"
        DesktopDockHoverStyle.Disabled -> "关闭"
    }

    private fun directionLabel(value: DesktopBarDirection): String = when (value) {

        DesktopBarDirection.Bottom -> "底部"
        DesktopBarDirection.Top -> "顶部"
        DesktopBarDirection.Left -> "左侧"
        DesktopBarDirection.Right -> "右侧"
    }

        private fun surfaceLabel(value: DesktopSurfaceStyle): String = when (value) {
        DesktopSurfaceStyle.Gaussian -> "高斯模糊"
        DesktopSurfaceStyle.Acrylic -> "亚克力"
        DesktopSurfaceStyle.Transparent -> "透明"
        DesktopSurfaceStyle.Solid -> "不透明"
    }
    private fun startMenuLabel(value: DesktopStartMenuStyle): String = when (value) {
        DesktopStartMenuStyle.Windows11 -> "Win11"
        DesktopStartMenuStyle.Tiles -> "磁贴"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

        private companion object {
        const val NAV_GROUP = 44
        val MONET_SEEDS = intArrayOf(
            0xFF6750A4.toInt(),
            0xFF0061A4.toInt(),
            0xFF006875.toInt(),
            0xFF006B5E.toInt(),
            0xFF386A20.toInt(),
            0xFF546500.toInt(),
            0xFF725C00.toInt(),
            0xFF8B5000.toInt(),
            0xFFBA1A1A.toInt(),
            0xFF9C4146.toInt(),
            0xFF984061.toInt(),
            0xFF455A64.toInt(),
        )
    }
}
