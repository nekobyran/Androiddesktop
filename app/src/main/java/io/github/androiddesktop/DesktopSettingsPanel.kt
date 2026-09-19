package io.github.androiddesktop

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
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
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.ColorUtils

import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationView

import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

class DesktopSettingsPanel(
    context: Context,
    private val store: DesktopCustomizationStore,
        private val onCustomizationChanged: (DesktopCustomization) -> Unit,
        private val onPickWallpaper: () -> Unit,
    private val onAddDesktopWidget: (DesktopWidgetType) -> Unit,
    private val shortcutStore: DesktopShortcutStore,
        private val onShortcutsChanged: () -> Unit,
    private val dialogHost: DesktopMaterialDialogHost,
) : LinearLayout(context) {
        private enum class Category(val menuId: Int, val label: String, val subtitle: String, val iconRes: Int) {
        Appearance(4100, "外观", "主题、壁纸与桌面视觉", R.drawable.ic_tune_24),
        Display(4101, "显示", "毛玻璃、常亮、横屏、高帧率与界面大小", R.drawable.ic_desktop_24),
        Desktop(4102, "桌面", "工作台、桌面交互与窗口管理", R.drawable.ic_workspace_24),
        Dock(4114, "Dock", "位置、材质、鼠标聚焦、缩放与分割线", R.drawable.ic_material_apps_24),
        TopBar(4115, "顶栏", "DMS 三段式顶栏、居中时间、灵动岛与系统状态组件", R.drawable.ic_terminal_24),
        BottomBar(4116, "底栏", "Windows 风格任务栏与开始菜单", R.drawable.ic_desktop_24),
        Window(4117, "窗口", "窗口技术路线与特权通道", R.drawable.ic_workspace_24),
        Launcher(4118, "启动台", "显示方式、排列、行列与模糊", R.drawable.ic_material_apps_24),
        Shortcuts(4113, "快捷键", "查看、修改和恢复桌面功能快捷键", R.drawable.ic_terminal_24),
        Battery(4103, "电池", "设备电量与配件状态", R.drawable.ic_battery_24),
        Gamepad(4104, "手柄", "Android 输入设备与按键测试", R.drawable.ic_speed_24),
                Wifi(4105, "无线局域网", "连接状态与系统网络设置", R.drawable.ic_wifi_24),
        Bluetooth(4106, "蓝牙", "蓝牙状态、已配对设备与系统设置", R.drawable.ic_bluetooth_24),
        Remote(4112, "远程配对", "6 位安全配对与永久信任", R.drawable.ic_wifi_24),

    }


    private var state = store.load()
        private var selectedCategory = Category.Appearance
    private val contentHost = FrameLayout(context)
    private lateinit var navigation: NavigationView

    init {
        orientation = VERTICAL
        setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface, Material3Tokens.Surface))
        addView(buildHeader(), LayoutParams(LayoutParams.MATCH_PARENT, dp(64)))
        addView(buildBody(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun refreshFromStore() {
        state = store.load()
        renderCategory(selectedCategory, animate = false)
    }

    private fun buildHeader(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(28), dp(10), dp(20), dp(6))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_tune_24)
            imageTintList = ColorStateList.valueOf(onSurface())
            contentDescription = null
        }, LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) })
        addView(title("设置").apply { gravity = Gravity.CENTER_VERTICAL }, LayoutParams(0, dp(48), 1f))
        addView(MaterialButton(context).apply {

            text = "恢复默认"
            isAllCaps = false
            minHeight = dp(48)
            contentDescription = "恢复桌面设置默认值"
            backgroundTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer, Material3Tokens.SecondaryContainer))
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, Material3Tokens.OnSurface))
                        setOnClickListener {
                val scaleChanged = GlobalUiScale.percent(context) != GlobalUiScale.DefaultPercent
                GlobalUiScale.setPercent(context, GlobalUiScale.DefaultPercent)
                state = store.reset()
                onCustomizationChanged(state)
                if (scaleChanged) {
                    (context as? Activity)?.recreate()
                } else {
                    renderCategory(selectedCategory, animate = true)
                }
            }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
    }

    private fun buildBody(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.TOP
        setPadding(dp(16), 0, dp(16), dp(16))

                navigation = NavigationView(context).apply {
            id = View.generateViewId()
            setBackgroundColor(Color.TRANSPARENT)
            itemIconTintList = navigationIconColors()
            itemTextColor = navigationTextColors()
            itemBackground = navigationItemBackground()
            itemHorizontalPadding = dp(16)
            itemIconPadding = dp(14)
            itemVerticalPadding = dp(3)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            Category.entries.forEachIndexed { order, category ->
                menu.add(NAV_GROUP, category.menuId, order, category.label).apply {
                    isCheckable = true
                    setIcon(category.iconRes)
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
                addView(navigation, LayoutParams(dp(248), LayoutParams.MATCH_PARENT).apply { rightMargin = dp(18) })


        contentHost.setBackgroundColor(Color.TRANSPARENT)
        addView(contentHost, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        navigation.setCheckedItem(selectedCategory.menuId)
        renderCategory(selectedCategory, animate = false)
    }

    private fun renderCategory(category: Category, animate: Boolean, direction: Int = 1) {
        val content = page(category)
        if (animate && contentHost.childCount > 0) {
            AppMotion.swapContent(contentHost, content, direction)
        } else {
            contentHost.removeAllViews()
            contentHost.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    private fun page(category: Category): View = ScrollView(context).apply {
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
                Category.Shortcuts -> buildShortcutsPage(this)
                Category.Battery -> buildBatteryPage(this)
                Category.Gamepad -> buildGamepadPage(this)
                                Category.Wifi -> buildWifiPage(this)
                Category.Bluetooth -> buildBluetoothPage(this)
                Category.Remote -> buildRemoteSettings(this)


            }
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }

                private fun buildAppearancePage(parent: LinearLayout) = with(parent) {
        addView(wallpaperSelectionPanel())
        addView(wallpaperRotationScopePanel())
        addDivider()

                addView(toggleRow("壁纸轮换", "按设定时间切换勾选进入轮换池的本地壁纸", state.wallpaperRotationEnabled) { enabled ->
            update {
                copy(
                    wallpaperRotationEnabled = enabled,
                    wallpaperMode = if (enabled && wallpaperUris.isNotEmpty()) DesktopWallpaperMode.Local else wallpaperMode,
                )
            }
        })
        addView(toggleRow("昼夜分组轮换", "白天使用昼间池，夜间使用夜间池；空池自动回退到通用轮换池", state.wallpaperDayNightEnabled) {
            update { copy(wallpaperDayNightEnabled = it) }
        })
        addDivider()

        addView(sliderRow("壁纸轮换时间", state.wallpaperRefreshMinutes, 1, 1440, " 分钟") {
            update { copy(wallpaperRefreshMinutes = it) }
        })
        addDivider()
        addView(sliderRow("壁纸渐隐时间", state.wallpaperCrossfadeMs, 120, 1500, " ms") {
            update { copy(wallpaperCrossfadeMs = it) }
        })
        addDivider()
        addView(choiceRow("壁纸来源", DesktopWallpaperMode.entries, state.wallpaperMode, ::wallpaperModeLabel) {
            update { copy(wallpaperMode = it) }
        })
        addDivider()
        addView(remoteWallpaperEditor())
        addDivider()
        addView(choiceRow("主题", DesktopThemeMode.entries, state.themeMode, ::themeLabel) {
            update { copy(themeMode = it) }
        })
        addDivider()
        addView(choiceRow("Material 莫奈取色", DesktopColorSource.entries, state.colorSource, ::colorSourceLabel) {
            update { copy(colorSource = it) }
        })
        addDivider()
        addView(infoRow("当前颜色源", colorSourceSummary()))
        if (state.colorSource == DesktopColorSource.Custom) {
            addDivider()
            addView(customMonetPalette())
        }
        addDivider()
        addView(materialColorHierarchyPreview())
    }


        private fun buildDisplayPage(parent: LinearLayout) = with(parent) {
        addView(choiceRow("通用材质类型", DesktopSurfaceStyle.entries, state.dockSurfaceStyle, ::surfaceLabel) { style ->
            update { copy(dockSurfaceStyle = style, finderSurfaceStyle = style, launcherSurfaceStyle = style) }
            post { renderCategory(Category.Display, animate = true) }
        })
        addView(infoRow("统一材质", "Dock、顶栏、启动台共用同一套亚克力 / 高斯模糊 / 透明 / 不透明材质策略"))
        addDivider()

                addView(toggleRow("保持屏幕常亮", "桌面运行期间保持屏幕点亮", state.keepScreenOn) { update { copy(keepScreenOn = it) } })
        addDivider()
        addView(toggleRow("自动隐藏系统顶栏", "隐藏 Android 状态栏；从屏幕边缘滑动可临时呼出", state.hideSystemStatusBar) { update { copy(hideSystemStatusBar = it) } })
        addDivider()
        addView(toggleRow("锁定横屏", "关闭后允许跟随设备方向", state.lockLandscape) { update { copy(lockLandscape = it) } })
        addDivider()
        addView(toggleRow("高帧率（90 / 120 Hz）", "优先选择设备支持的最高刷新率", state.highRefreshRate) { update { copy(highRefreshRate = it) } })
        addDivider()
        val currentScale = GlobalUiScale.percent(context)
        addView(choiceRow("界面大小", listOf(55, 65, 80, 100), nearestScalePreset(currentScale), ::scalePresetLabel) { value ->
            GlobalUiScale.setPercent(context, value)
            (context as? Activity)?.recreate()
        })
        addDivider()
        addView(infoRow("当前逻辑缩放", GlobalUiScale.summary(context)))
    }

        private fun buildDesktopPage(parent: LinearLayout) = with(parent) {
        addView(choiceRow(context.getString(R.string.settings_desktop_display_mode), DesktopDisplayMode.entries, state.displayMode, ::desktopDisplayModeLabel) {
            update { copy(displayMode = it) }
            post { renderCategory(Category.Desktop, animate = true) }
        })
        addDivider()
        addView(infoRow("模式说明", desktopDisplayModeSummary(state.displayMode)))
        if (state.displayMode == DesktopDisplayMode.Android) {
            addDivider()
            addView(choiceRow(context.getString(R.string.settings_android_launch_style), AndroidAppLaunchStyle.entries, state.androidLaunchStyle, ::androidLaunchStyleLabel) {
                update { copy(androidLaunchStyle = it) }
                post { renderCategory(Category.Desktop, animate = true) }
            })
            addDivider()
            addView(infoRow("打开方式说明", androidLaunchStyleSummary(state.androidLaunchStyle)))
        }
        addDivider()
        addView(choiceRow("窗口管理方式", DesktopWindowMode.entries, state.windowMode, ::windowModeLabel) {
            update { copy(windowMode = it) }
        })
        addDivider()
        addView(infoRow("模式说明", if (state.windowMode == DesktopWindowMode.Freeform) "自由：窗口可任意拖拽并无级缩放" else "规则：窗口由 niri 风格规则布局、聚焦与缩放管理"))
        addDivider()
        addView(toggleRow("领航工作台", "顶栏工作台概览与窗口快速切换", state.workbenchEnabled) { update { copy(workbenchEnabled = it) } })
        addDivider()
        addView(toggleRow("双击打开", "启动台项目需双击后启动", state.doubleClickOpen) { update { copy(doubleClickOpen = it) } })
        addDivider()
        addView(toggleRow("启用窗口吸附", "自由窗口拖到桌面边缘后吸附到半屏/全屏区域", state.windowSnappingEnabled) { update { copy(windowSnappingEnabled = it) } })

        addDivider()
        addView(infoRow("独立设置", "Dock、顶栏、底栏、窗口与启动台均为左侧独立设置页"))
        addDivider()
        addView(infoRow("快捷键", "请在左侧“快捷键”页面查看和修改全部桌面快捷键"))
    }

    private fun buildShortcutsPage(parent: LinearLayout) = with(parent) {
        addView(infoRow("说明", context.getString(R.string.settings_shortcuts_help)))
        addDivider()
        val current = shortcutStore.load()
        DesktopShortcutAction.entries.forEach { action ->
            addView(shortcutRow(action, current.getValue(action)))
            addDivider()
        }
        addView(MaterialButton(context).apply {
            text = context.getString(R.string.settings_shortcuts_reset_all)
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener {
                shortcutStore.resetAll()
                onShortcutsChanged()
                Toast.makeText(context, R.string.settings_shortcut_saved, Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(context, R.string.settings_shortcut_saved, Toast.LENGTH_SHORT).show()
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
                addDivider()
            }
        }
        addView(infoRow("按键测试", "在桌面获得焦点后可直接使用键盘/手柄控制窗口；系统会把真实 KeyEvent 送入当前窗口"))
    }

    private fun buildWifiPage(parent: LinearLayout) = with(parent) {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        addView(infoRow("无线局域网", if (manager.isWifiEnabled) "已开启" else "已关闭"))
        addDivider()
        addView(infoRow("附近的网络", "Android 10+ 的扫描与连接由系统网络面板负责"))
        addDivider()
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
        addDivider()
        addView(infoRow("已配对设备", if (granted) "${runCatching { adapter?.bondedDevices?.size ?: 0 }.getOrDefault(0)} 个" else "授权后可读取"))
        addDivider()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addView(actionRow("授予附近设备权限", "用于读取真实蓝牙开关与已配对设备状态") {
                (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 4208)
            })
            addDivider()
        }
        addView(actionRow("打开系统蓝牙设置", "配对、连接和断开设备") {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        })
    }

    private fun buildInputAuthorizationPage(parent: LinearLayout) = with(parent) {
        val home = HomeRoleController.status(context)
        val shizuku = ShizukuCoreBridge.get(context).status()
        addView(infoRow("桌面主屏幕角色", if (home.isDefaultHome) "已启用" else "待选择"))
        addDivider()
        addView(infoRow("Shizuku / Sui", shizuku.message))
        addDivider()
        addView(infoRow("运行时诊断", ShizukuCoreBridge.get(context).diagnosticSummary()))
        addDivider()
        addView(actionRow("桌面角色设置", "由 Android 系统确认默认主屏幕应用") {
            context.startActivity(HomeRoleController.requestIntent(context))
        })
        addDivider()
        addView(actionRow("开发者 / 无线调试设置", "进入系统开发者设置完成 ADB 配对或授权") {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        })
    }

    private fun buildUpdatesPage(parent: LinearLayout) = with(parent) {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        addView(infoRow("当前版本", "${packageInfo.versionName} (${PackageInfoCompat.getLongVersionCode(packageInfo)})"))
        addDivider()
        addView(infoRow("顶栏与控制中心", "真实电池、Wi‑Fi、蓝牙、音量、日期/农历、通知与亮度入口"))
        addDivider()
        addView(infoRow("领航工作台", "窗口概览、快速切换、显示桌面与全局搜索入口"))
        addDivider()
        addView(infoRow("桌面体验", "全屏启动台、Dock、自由/规则窗口、壁纸和高斯模糊"))
        addDivider()
        addView(infoRow("远程控制", "局域网自动发现、6 位配对码与长期信任凭据"))
        }


        private fun buildWindowSettings(parent: LinearLayout) = with(parent) {
        addView(choiceRow("窗口技术路线", DesktopWindowRoute.entries, state.windowRoute, ::windowRouteLabel) {

            update { copy(windowRoute = it) }
        })
        addDivider()
        addView(infoRow("技术原理", windowRouteSummary(state.windowRoute)))
        addDivider()
        addView(choiceRow("特权通道", DesktopPrivilegeChannel.entries, state.privilegeChannel, ::privilegeChannelLabel) {
            update { copy(privilegeChannel = it) }
        })
        addDivider()
                addView(infoRow("通道说明", privilegeChannelSummary(state.privilegeChannel)))
        addDivider()
        addView(choiceRow("窗口弹出 / 关闭动画", DesktopWindowTransitionStyle.entries, state.windowTransitionStyle, ::windowTransitionLabel) {
            update { copy(windowTransitionStyle = it) }
        })
        addView(choiceRow("Dock / 运行栏恢复动画", DesktopChromeLaunchStyle.entries, state.chromeLaunchStyle, ::chromeLaunchLabel) {
            update { copy(chromeLaunchStyle = it) }
        })
        addDivider()
                addView(infoRow(

            "Niri 快捷键",
            "Meta+←/→ 聚焦 · Meta+Ctrl+←/→ 重排 · Meta+V 浮动切换 · Meta+Shift+V 平铺/浮动焦点切换 · Meta+Shift+F 全屏 · Meta+Q 关闭",
        ))
        addDivider()
        addView(infoRow("Androiddesktop 扩展", "Alt+M 最小化；Niri 原生没有最小化语义"))
        addDivider()
        addView(infoRow("自由模式", "Niri Floating：窗口保持独立几何，标题栏 1:1 拖动，边缘/角落连续调整大小；浮动窗口始终位于平铺窗口之上"))
    }

        private fun buildLauncherSettings(parent: LinearLayout) = with(parent) {
        addView(choiceRow("显示方式", DesktopLauncherPresentation.entries, state.launcherPresentation, ::launcherPresentationLabel) {
            update { copy(launcherPresentation = it) }
        })
        addDivider()
        addView(choiceRow("排列方式", DesktopLauncherLayoutMode.entries, state.launcherLayoutMode, ::launcherLayoutLabel) {
            update { copy(launcherLayoutMode = it) }
        })
        addDivider()
        addView(sliderRow("每行图标", state.launcherColumns, 3, 12, "") { update { copy(launcherColumns = it) } })
        addDivider()
        addView(sliderRow("每页行数", state.launcherRows, 2, 8, "") { update { copy(launcherRows = it) } })
        addDivider()
        if (state.launcherPresentation == DesktopLauncherPresentation.Window) {
            addView(sliderRow("窗口宽度", state.launcherWidthPercent, 45, 95, "%") { update { copy(launcherWidthPercent = it) } })
            addView(sliderRow("窗口高度", state.launcherHeightPercent, 45, 95, "%") { update { copy(launcherHeightPercent = it) } })
        }
        addView(infoRow("材质类型", surfaceLabel(state.launcherSurfaceStyle) + " · 在“显示 → 通用材质类型”统一修改"))
        if (state.launcherSurfaceStyle != DesktopSurfaceStyle.Solid) {
            addView(sliderRow("透明度", state.launcherOpacityPercent, 12, 100, "%") { update { copy(launcherOpacityPercent = it) } })
        }
        if (state.launcherSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.launcherSurfaceStyle == DesktopSurfaceStyle.Acrylic) {
            addView(sliderRow("模糊半径", state.launcherBlurRadiusDp, 8, 40, " dp") { update { copy(launcherBlurRadiusDp = it) } })
        }
        addDivider()
        addView(infoRow("字母列表", "列表模式保持“每行图标”列数，并在右侧显示 A–Z 快速导航，点击字母平滑滚动到对应分组"))
    }


            private fun wallpaperSelectionPanel(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(4), 0, dp(12))
        addView(label("壁纸", 16f, true, onSurface()))
        addView(
            label("默认壁纸与选择过的本地壁纸会保留在这里，横向滑动后点击即可切换。", 11f, false, onSurfaceVariant()),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) },
        )

        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }
        row.addView(wallpaperTile(uri = null, selected = state.wallpaperMode == DesktopWallpaperMode.BuiltIn))
        state.wallpaperUris.forEach { uri ->
            row.addView(
                wallpaperTile(
                    uri = uri,
                    selected = state.wallpaperMode == DesktopWallpaperMode.Local && state.wallpaperSelectedUri == uri,
                ),
            )
        }
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(126)).apply { topMargin = dp(6) })

        addView(MaterialButton(context).apply {
            text = if (state.wallpaperUris.isEmpty()) "选择本地壁纸" else "添加壁纸"
            isAllCaps = false
            minHeight = dp(46)
            setOnClickListener { onPickWallpaper() }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(46)).apply { gravity = Gravity.END; topMargin = dp(4) })
    }

        private fun wallpaperRotationScopePanel(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(6), 0, dp(10))
        addView(label("轮换范围", 12f, true, onSurfaceVariant()))
        if (state.wallpaperUris.isEmpty()) {
            addView(label("添加本地壁纸后可分别指定通用、昼间和夜间轮换池。", 11f, false, onSurfaceVariant()))
            return@apply
        }
        state.wallpaperUris.forEachIndexed { index, uri ->
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(54)
                addView(label("壁纸 ${index + 1}", 12f, false, onSurface()), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                fun scopeSwitch(labelText: String, checked: Boolean, onChanged: (Boolean) -> Unit) = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    addView(label(labelText, 9.5f, false, onSurfaceVariant()).apply { gravity = Gravity.CENTER })
                    addView(MaterialSwitch(context).apply {
                        isChecked = checked
                        minWidth = 0
                        minimumWidth = 0
                        contentDescription = "壁纸 ${index + 1} $labelText"
                        setOnCheckedChangeListener { _, enabled -> onChanged(enabled) }
                    }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
                }
                addView(scopeSwitch("轮换", uri in state.wallpaperRotationUris) { enabled ->
                    update { copy(wallpaperRotationUris = wallpaperRotationUris.withMembership(uri, enabled)) }
                })
                addView(scopeSwitch("昼", uri in state.wallpaperDayUris) { enabled ->
                    update { copy(wallpaperDayUris = wallpaperDayUris.withMembership(uri, enabled)) }
                }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
                addView(scopeSwitch("夜", uri in state.wallpaperNightUris) { enabled ->
                    update { copy(wallpaperNightUris = wallpaperNightUris.withMembership(uri, enabled)) }
                }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            })
        }
    }

    private fun List<String>.withMembership(value: String, enabled: Boolean): List<String> =
        if (enabled) (this + value).distinct() else filterNot { it == value }

    private fun wallpaperTile(uri: String?, selected: Boolean): View = MaterialCardView(context).apply {

        cardElevation = 0f
        radius = dp(16).toFloat()
        strokeWidth = dp(if (selected) 3 else 1)
        strokeColor = if (selected) themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary) else themeColor(com.google.android.material.R.attr.colorOutlineVariant, Material3Tokens.OutlineVariant)
        setCardBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurfaceContainer, Material3Tokens.SurfaceContainer))
        isClickable = true
        isFocusable = true
        contentDescription = if (uri == null) "默认壁纸${if (selected) "，当前已选择" else ""}" else "已选择过的本地壁纸${if (selected) "，当前已选择" else ""}"
        val preview = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (uri == null) {
                setImageResource(R.drawable.default_wallpaper)
            } else {
                runCatching { setImageURI(Uri.parse(uri)) }
            }
        }
        addView(preview, FrameLayout.LayoutParams(dp(142), dp(96)))
        setOnClickListener {
            if (uri == null) {
                update { copy(wallpaperMode = DesktopWallpaperMode.BuiltIn, wallpaperRotationEnabled = false) }
            } else {
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperSelectedUri = uri) }
            }
            renderCategory(Category.Appearance, animate = false)
        }
        layoutParams = LinearLayout.LayoutParams(dp(142), dp(96)).apply { marginEnd = dp(10) }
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
        addDivider()
        addView(infoRow("连接方式", "Androiddesktop 启动即自动广播；桌面控制端会自动搜索局域网 / Bluetooth PAN 中的设备"))
        addDivider()
        addView(infoRow("永久配对", "首次输入 6 位码后签发独立长期凭据；后续自动认证，不再重复输入配对码"))
        addDivider()
        addView(infoRow("已配对控制端", "${RemoteDesktopGateway.pairedClientCount()} 台"))
        addDivider()
        addView(infoRow("设备 ID", RemoteDesktopGateway.stableDeviceId().ifBlank { "服务初始化中" }))
    }

    private fun buildDockPage(parent: LinearLayout) = with(parent) {
        addView(toggleRow("智能隐藏 Dock", "窗口工作时减少 Dock 遮挡", state.autoHideDock) { update { copy(autoHideDock = it) } })
        addDivider()
        buildDockSettings(this)
    }

    private fun buildDockSettings(parent: LinearLayout) = with(parent) {
        addView(choiceRow("方向", DesktopBarDirection.entries, state.dockDirection, ::directionLabel) { update { copy(dockDirection = it) } })
        addDivider()
                addView(sliderRow("大小", state.dockSizePercent, 70, 150, "%") { update { copy(dockSizePercent = it) } })
        addDivider()
        addView(infoRow("材质类型", surfaceLabel(state.dockSurfaceStyle) + " · 在“显示 → 通用材质类型”统一修改"))
        if (state.dockSurfaceStyle != DesktopSurfaceStyle.Solid) {
            addView(sliderRow("透明度", state.dockOpacityPercent, 12, 100, "%") { update { copy(dockOpacityPercent = it) } })
        }
        if (state.dockSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.dockSurfaceStyle == DesktopSurfaceStyle.Acrylic) {
            addView(sliderRow("模糊半径", state.dockBlurRadiusDp, 4, 40, " dp") { update { copy(dockBlurRadiusDp = it) } })
        }
        addDivider()

        addView(sliderRow("偏移距离", state.dockOffsetDp, 0, 48, " dp") { update { copy(dockOffsetDp = it) } })
        addDivider()
        addView(choiceRow("鼠标聚焦预设", DesktopDockHoverStyle.entries, state.dockHoverStyle, ::dockHoverStyleLabel) { update { copy(dockHoverStyle = it) } })
        addDivider()
        addView(sliderRow("聚焦最大缩放", state.dockHoverScalePercent, 100, 240, "%") { update { copy(dockHoverScalePercent = it) } })
        addDivider()
        addView(sliderRow("聚焦影响半径", state.dockHoverRadiusPercent, 100, 500, "% 图标间距") { update { copy(dockHoverRadiusPercent = it) } })
        addDivider()
        addView(sliderRow("聚焦抬升", state.dockHoverLiftPercent, 0, 60, "% 图标间距") { update { copy(dockHoverLiftPercent = it) } })
        addDivider()
        addView(sliderRow("光照强度", state.dockHoverGlowPercent, 0, 100, "%") { update { copy(dockHoverGlowPercent = it) } })
        addDivider()
        addView(sliderRow("跟手动画", state.dockHoverAnimationMs, 0, 240, " ms") { update { copy(dockHoverAnimationMs = it) } })
        addDivider()
        addView(sliderRow("分割线粗细", state.dockSeparatorThicknessDp, 1, 4, " dp") { update { copy(dockSeparatorThicknessDp = it) } })
        addDivider()
        addView(sliderRow("分割线长度", state.dockSeparatorLengthPercent, 30, 100, "%") { update { copy(dockSeparatorLengthPercent = it) } })
        addDivider()
        addView(sliderRow("分割线透明度", state.dockSeparatorOpacityPercent, 0, 100, "%") { update { copy(dockSeparatorOpacityPercent = it) } })
        addDivider()
        addView(sliderRow("分割线间距", state.dockSeparatorMarginDp, 0, 24, " dp") { update { copy(dockSeparatorMarginDp = it) } })
        addDivider()
        addView(infoRow("排列规则", "固定应用、运行区与最小化窗口按组排列；鼠标聚焦时由 Rust 累计让位，图标不会互相覆盖"))
        addDivider()
        addView(infoRow("运行区规则", "第三栏只显示已经最小化的应用；前台窗口不会重复出现"))
    }


    private fun buildFinderSettings(parent: LinearLayout) = with(parent) {
                addView(toggleRow("显示顶栏", "DMS / niri 三段式顶栏", state.finderEnabled) { update { copy(finderEnabled = it) } })
        addDivider()
                                                addView(sliderRow("高度", state.finderHeightDp, 56, 72, " dp") { update { copy(finderHeightDp = it) } })
        addDivider()
        addView(infoRow("材质类型", surfaceLabel(state.finderSurfaceStyle) + " · 在“显示 → 通用材质类型”统一修改"))
        addView(sliderRow("卡片圆角", state.finderCornerRadiusDp, 8, 36, " dp") { update { copy(finderCornerRadiusDp = it) } })
        if (state.finderSurfaceStyle != DesktopSurfaceStyle.Solid) {
            addView(sliderRow("透明度", state.finderOpacityPercent, 12, 100, "%") { update { copy(finderOpacityPercent = it) } })
        }
        if (state.finderSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.finderSurfaceStyle == DesktopSurfaceStyle.Acrylic) {
            addView(sliderRow("模糊半径", state.finderBlurRadiusDp, 4, 40, " dp") { update { copy(finderBlurRadiusDp = it) } })
        }
        addView(notificationIslandPermissionPanel())
        addDivider()

        addView(toggleRow("显示日期", null, state.finderShowDate) { update { copy(finderShowDate = it) } })
        addDivider()
        addView(toggleRow("显示农历", "日期与时间面板显示农历日期", state.finderShowLunar) { update { copy(finderShowLunar = it) } })
        addDivider()
        addView(toggleRow("显示秒数", null, state.finderShowSeconds) { update { copy(finderShowSeconds = it) } })
        addDivider()
        addView(toggleRow("显示电量", null, state.finderShowBattery) { update { copy(finderShowBattery = it) } })
        addDivider()
        addView(toggleRow("显示核心状态", "区分 ADB shell 与 persistent core", state.finderShowCoreStatus) { update { copy(finderShowCoreStatus = it) } })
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
                        setImageDrawable(icon)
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
        addDivider()
        addView(infoRow("启用状态", if (state.bottomBarEnabled) "底栏已开启，开始菜单可用" else "底栏关闭时开始菜单不占用桌面"))
    }

    private fun buildBottomBarSettings(parent: LinearLayout) = with(parent) {
        addView(toggleRow("启用底栏", "类 Windows 11 的居中任务栏", state.bottomBarEnabled) { update { copy(bottomBarEnabled = it) } })
        addDivider()
        addView(choiceRow("方向", DesktopBarDirection.entries, state.bottomBarDirection, ::directionLabel) { update { copy(bottomBarDirection = it) } })
        addDivider()
        addView(sliderRow("大小", state.bottomBarSizePercent, 75, 140, "%") { update { copy(bottomBarSizePercent = it) } })
        addDivider()
        addView(sliderRow("透明度", state.bottomBarOpacityPercent, 20, 100, "%") { update { copy(bottomBarOpacityPercent = it) } })
        addDivider()
        addView(infoRow("材质", "Material 3 surface + Gaussian blur"))
    }

        private fun actionRow(name: String, supportingText: String, onClick: () -> Unit): View = MaterialButton(context).apply {
        text = name
        isAllCaps = false
        minHeight = dp(56)
        contentDescription = "$name · $supportingText"
        setOnClickListener { onClick() }
    }

    private fun nearestScalePreset(value: Int): Int = listOf(55, 65, 80, 100).minByOrNull { kotlin.math.abs(it - value) } ?: GlobalUiScale.DefaultPercent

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

    private fun update(transform: DesktopCustomization.() -> DesktopCustomization) {
        state = state.transform()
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
        addView(label(name, 12f, true, onSurfaceVariant()))
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = dp(8)
            chipSpacingVertical = 0
        }
        val ids = linkedMapOf<Int, T>()
        values.forEach { value ->
            val id = View.generateViewId()
            ids[id] = value
            group.addView(Chip(context).apply {
                this.id = id
                text = labeler(value)
                isCheckable = true
                isCheckedIconVisible = true
                                setEnsureMinTouchTargetSize(true)
                minHeight = dp(48)
                chipCornerRadius = dp(24).toFloat()
            }, ChipGroup.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
            if (value == selected) group.check(id)
        }
        group.setOnCheckedStateChangeListener { _, checkedIds ->
            checkedIds.firstOrNull()?.let(ids::get)?.let(onSelected)
        }
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(group, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(8) })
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



    private fun infoRow(name: String, value: String): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, dp(14))
        addView(label(name, 12f, true, onSurfaceVariant()), LayoutParams(dp(140), LayoutParams.WRAP_CONTENT))
        addView(label(value, 12f, false, themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary)), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

        private fun LinearLayout.addDivider() = Unit


    private fun title(text: String): TextView = label(text, 24f, true, onSurface())

    private fun label(text: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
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

    private fun navigationIconColors(): ColorStateList = navigationTextColors()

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

    private fun desktopDisplayModeLabel(value: DesktopDisplayMode): String = when (value) {
        DesktopDisplayMode.Android -> context.getString(R.string.settings_desktop_display_mode_android)
        DesktopDisplayMode.Desktop -> context.getString(R.string.settings_desktop_display_mode_desktop)
    }

    private fun desktopDisplayModeSummary(value: DesktopDisplayMode): String = when (value) {
        DesktopDisplayMode.Android -> context.getString(R.string.settings_desktop_display_mode_android_summary)
        DesktopDisplayMode.Desktop -> context.getString(R.string.settings_desktop_display_mode_desktop_summary)
    }

    private fun androidLaunchStyleLabel(value: AndroidAppLaunchStyle): String = when (value) {
        AndroidAppLaunchStyle.Direct -> context.getString(R.string.settings_android_launch_style_direct)
        AndroidAppLaunchStyle.PseudoDirect -> context.getString(R.string.settings_android_launch_style_pseudo_direct)
    }

    private fun androidLaunchStyleSummary(value: AndroidAppLaunchStyle): String = when (value) {
        AndroidAppLaunchStyle.Direct -> context.getString(R.string.settings_android_launch_style_direct_summary)
        AndroidAppLaunchStyle.PseudoDirect -> context.getString(R.string.settings_android_launch_style_pseudo_summary)
    }

        private fun windowModeLabel(value: DesktopWindowMode): String = when (value) {
        DesktopWindowMode.Rules -> "规则"
        DesktopWindowMode.Freeform -> "自由"
    }

        private fun windowRouteLabel(value: DesktopWindowRoute): String =
        DesktopCoreNative.windowRouteLabelNative(value.ordinal)

        private fun windowRouteSummary(value: DesktopWindowRoute): String =
        DesktopCoreNative.windowRouteSummaryNative(value.ordinal)

    private fun privilegeChannelLabel(value: DesktopPrivilegeChannel): String =
        DesktopCoreNative.privilegeChannelLabelNative(value.ordinal)

    private fun privilegeChannelSummary(value: DesktopPrivilegeChannel): String =
        DesktopCoreNative.privilegeChannelSummaryNative(value.ordinal)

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

    private fun windowTransitionLabel(value: DesktopWindowTransitionStyle): String = when (value) {
        DesktopWindowTransitionStyle.ScaleSettle -> "放大 → 回弹"
        DesktopWindowTransitionStyle.CenterReveal -> "中心矩形渐显"
        DesktopWindowTransitionStyle.VerticalReveal -> "顶部 → 底部渐显"
    }

    private fun chromeLaunchLabel(value: DesktopChromeLaunchStyle): String = when (value) {
        DesktopChromeLaunchStyle.Original -> "原默认动画"
        DesktopChromeLaunchStyle.SeamlessScale -> "原位无级缩放移动"
    }

        private fun finderBlurLabel(value: DesktopSurfaceStyle): String = surfaceLabel(value)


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
