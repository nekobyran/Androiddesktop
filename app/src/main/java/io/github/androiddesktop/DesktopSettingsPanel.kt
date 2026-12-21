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
import android.net.Uri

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


import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale

class DesktopSettingsPanel(
    context: Context,
    private val store: DesktopCustomizationStore,
        private val onCustomizationChanged: (DesktopCustomization) -> Unit,
    private val onPickWallpaper: () -> Unit,
    private val onExtractWallpaper: () -> Int? = { null },
    private val onManageWorkspaces: (() -> Unit)? = null,
    private val onAddDesktopWidget: (DesktopWidgetType) -> Unit,
    private val onShowAppWidgetPicker: () -> Unit,
    private val shortcutStore: DesktopShortcutStore,
        private val onShortcutsChanged: () -> Unit,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onManageFileApplications: () -> Unit,
    /** 需求 15：数据包 web/ 入口用内置 WebView 打开（未接线时只在设置页提示路径）。 */
    private val onPickAvatar: (((String) -> Unit) -> Unit)? = null,
    private val mobileBuiltinApps: () -> List<DesktopApp> = { emptyList() },
    private val onMobileBuiltinVisibilityChanged: () -> Unit = {},
    private val onAddMobileBuiltin: (DesktopApp) -> Unit = {},
    private val onBackdrop: (PanelAppearance) -> Unit = {},
    private val onCursorPreview: (DesktopCursor) -> Unit = {},
    internal val onManagePlugins: (() -> Unit)? = null,
    internal val onSelectPlugin: (((android.net.Uri, String) -> Unit) -> Unit)? = null,
    internal val onPluginHost: (() -> Result<NekoAgentPanel>)? = null,
) : LinearLayout(context) {
    internal enum class Category(val menuId: Int, val label: String, val subtitle: String) {
        Account(4123, "账户", "个人资料、头像与封面"),
        Appearance(4100, "主题", "取色、模糊、圆角与字体"),
        Wallpaper(4124, "壁纸", "图片、视频、轮换与模糊"),
        Desktop(4102, "桌面", "工作台、桌面交互与小组件"),
        TopBar(4115, "顶栏", "时钟、通知与系统状态"),
        BottomBar(4116, "底栏", "任务栏与开始菜单"),
        Dock(4114, "Dock", "位置、材质与窗口预览"),
        Launcher(4118, "启动器", "应用排列、搜索与背景"),
        Window(4117, "niri 窗口管理", "滚动平铺、工作区与手势"),
        Shortcuts(4113, "快捷键", "查看和修改键盘映射"),
        Wifi(4105, "网络", "Wi-Fi、有线网络与连接信息"),
        Bluetooth(4106, "已连接设备", "蓝牙、已配对设备与配对"),
        Remote(4112, "远程配对", "配对码与信任的设备"),
        Display(4101, "显示", "常亮、方向、刷新率与缩放"),
        Battery(4103, "电池", "设备电量与配件状态"),
        Gamepad(4104, "手柄", "输入设备与按键测试"),
        Region(4125, "语言与地区", "系统语言、地区与时间格式"),
        MobileApps(4122, "自有应用", "移动模式中的应用"),
        FileApplications(4119, "默认应用", "文件类型与打开方式"),
        Terminal(4121, "终端", "字号与背景透明度"),
        Plugins(4127, "插件", "内置桌面功能与第三方插件"),
        Diagnostics(4126, "系统状态与诊断", "模块、会话日志与资源采样"),
        Updates(4120, "关于", "设备、系统版本、更新与重置");

        val group: Int get() = when (this) {
            Account, Appearance, Wallpaper -> 0
            Desktop, TopBar, BottomBar, Dock, Launcher -> 1
            Window, Shortcuts -> 2
            Wifi, Bluetooth, Remote -> 3
            Display, Battery, Gamepad -> 4
            Plugins, Diagnostics, Updates -> 6
            else -> 5
        }
    }

    private val DEFAULT_API_DOCS_URL = "https://gist.githubusercontent.com/nekobyran/fbc0d621e4a5d9b0ccfe1f3b79a321a3/raw/NEKO-System-API.md"
    private var profileBanner: ImageView? = null
    private val profilePrefs = context.getSharedPreferences("androiddesktop.profile", Context.MODE_PRIVATE)
    private var profileName: TextView? = null
    private var profileAvatar: ImageView? = null
    private var awaitingRadioPermission = false
    private val wifiConnections = DesktopWifiConnections(context, {
        if (isAttachedToWindow && selectedCategory == Category.Wifi) renderCategory(Category.Wifi, false)
    }, ::refreshAccountNetwork, { reason -> offerRadioSettings(ui("Wi-Fi 连接"), reason, Settings.ACTION_WIFI_SETTINGS) })
    private val discovery = SettingsDiscovery(context)
    private sealed interface BluetoothPage {
        data object Overview : BluetoothPage
        data object Pairing : BluetoothPage
        data class Saved(val name: String, val address: String) : BluetoothPage
    }
    private var bluetoothPage: BluetoothPage = BluetoothPage.Overview
    private var renderedBluetoothPage: BluetoothPage = BluetoothPage.Overview
    private var bluetoothScroll = 0
    private var pendingScan = false
    private var pendingBluetoothPermission = 0
    private inner class BluetoothConnection(val address: String, val name: String) {
        var waiting = true
        var request = ui("正在向 CORE 提交连接请求")
        var observed: String? = null
    }
    private var bluetoothConnection: BluetoothConnection? = null
    private var bluetoothReceiverRegistered = false
    private val bluetoothReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
            if (intent.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) {
                if (!discovery.scanning) return
                discovery.finished()
            } else if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                if (DesktopRadioState.bluetooth(context) != DesktopRadioState.On) discovery.leave()
            } else if (device == null) return
            when (intent.action) {
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED, BluetoothAdapter.ACTION_STATE_CHANGED -> Unit
                android.bluetooth.BluetoothDevice.ACTION_FOUND -> if (device == null || !discovery.found(device)) return
                android.bluetooth.BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (device != null) {
                    discovery.bondChanged(device, intent.getIntExtra(android.bluetooth.BluetoothDevice.EXTRA_BOND_STATE, -1))
                }
                else -> {
                    val current = bluetoothConnection?.takeIf { it.address == device?.address } ?: return
                    current.observed = when (intent.action) {
                        android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED -> ui("蓝牙链路已连接")
                        android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED -> ui("蓝牙链路已断开")
                        android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                        android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                        BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED -> {
                            val (profile, extra) = when (intent.action) {
                                android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> ui("媒体音频") to android.bluetooth.BluetoothProfile.EXTRA_STATE
                                android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> ui("通话音频") to android.bluetooth.BluetoothProfile.EXTRA_STATE
                                else -> ui("蓝牙配置") to BluetoothAdapter.EXTRA_CONNECTION_STATE
                            }
                            val value = when (intent.getIntExtra(extra, -1)) {
                                android.bluetooth.BluetoothProfile.STATE_CONNECTED -> ui("已连接")
                                android.bluetooth.BluetoothProfile.STATE_DISCONNECTED -> ui("已断开")
                                android.bluetooth.BluetoothProfile.STATE_CONNECTING -> ui("正在连接")
                                android.bluetooth.BluetoothProfile.STATE_DISCONNECTING -> ui("正在断开")
                                else -> return
                            }
                            profile + value
                        }
                        else -> return
                    }
                }
            }
            if (isAttachedToWindow && (selectedCategory == Category.Bluetooth || selectedCategory == Category.Account)) {
                renderCategory(selectedCategory, false)
            }
        }
    }
    private var state = store.load()
    private var selectedCategory = Category.Account
    // The category actually on screen and its page. `selectedCategory` is written by the nav
    // listener before rendering, so it cannot describe the page that is still visible.
    private var renderedCategory = Category.Account
    private var renderedPage: ScrollView? = null
    private val contentHost = FrameLayout(context)
    private val pageBody = SettingsPageHost(context)
    private val searchReveal = SettingsReveal()
    private var pendingReveal: Pair<Category, String>? = null
    private var pendingScrollY = 0
    private var searchHits = emptyList<SettingsHit>()
    private lateinit var navigation: DesktopNavList
    private lateinit var navigationSide: LinearLayout
    private lateinit var searchField: SettingsSearchField
    private val searchInput get() = searchField.input
    private var pageBack: View? = null
    private lateinit var emptySearch: TextView
    private var compactDetailOpen = false
    private val mobileVisibility = MobileBuiltinVisibility(context)

    private var narrowPanel = false

    private fun compactSettings(): Boolean =
        narrowPanel || state.displayMode == DesktopDisplayMode.Android &&
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    internal fun visiblePage(): String? {
        if (compactSettings() && !compactDetailOpen) return null
        return if (bluetoothPage == BluetoothPage.Pairing) "BluetoothPairing" else selectedCategory.name
    }

    private fun onBluetoothChild() = selectedCategory == Category.Bluetooth && bluetoothPage != BluetoothPage.Overview

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val input = findFocus() as? android.widget.EditText
            if (input != null) {
                val box = android.graphics.Rect()
                val boundary = if (input === searchInput) searchField else input
                boundary.getDrawingRect(box)
                offsetDescendantRectToMyCoords(boundary, box)
                if (!box.contains(event.x.toInt(), event.y.toInt())) {
                    context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(input.windowToken, 0)
                    input.clearFocus()
                    if (contentHost.isShown) contentHost.requestFocus()
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE && event.action == android.view.KeyEvent.ACTION_DOWN) {
            if (searchInput.hasFocus() || !searchInput.text.isNullOrEmpty()) {
                searchInput.text?.clear()
                finishSearchInput()
                return true
            }
            if (handleBack()) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun finishSearchInput() {
        if (!searchInput.hasFocus()) return
        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchInput.clearFocus()
        contentHost.requestFocus()
    }

    internal fun openPage(page: String, anchor: String? = null) {
        val pairing = page == "BluetoothPairing" || page == "Bluetooth" &&
            (anchor == "配对新设备" || anchor == "附近蓝牙设备")
        val target = if (pairing) Category.Bluetooth else Category.valueOf(page)
        val nextPage = if (pairing) BluetoothPage.Pairing else BluetoothPage.Overview
        val changingChild = bluetoothPage != nextPage
        switchBluetoothPage(nextPage)
        finishSearchInput()
        if (searchInput.text?.isNotEmpty() == true) searchInput.text?.clear()
        val direction = if (target.ordinal > selectedCategory.ordinal) 1 else -1
        val transition = (target != selectedCategory || changingChild) && contentHost.isShown
        selectedCategory = target
        compactDetailOpen = true
        navigation.check(selectedCategory.menuId, animate = transition)
        renderCategory(selectedCategory, transition, if (pairing) 1 else direction, anchor?.takeUnless { it == "配对新设备" })
        applyAdaptiveLayout()
    }

    fun handleBack(): Boolean {
        if (onBluetoothChild()) {
            switchBluetoothPage(BluetoothPage.Overview)
            renderCategory(Category.Bluetooth, true, -1)
            applyAdaptiveLayout()
            return true
        }
        if (!compactSettings() || !compactDetailOpen) return false
        compactDetailOpen = false
        applyAdaptiveLayout(animate = true)
        return true
    }

    private fun applyAdaptiveLayout(animate: Boolean = false) {
        if (!::navigationSide.isInitialized) return
        val compact = compactSettings()
        navigationSide.visibility = if (!compact || !compactDetailOpen) View.VISIBLE else View.GONE
        contentHost.visibility = if (!compact || compactDetailOpen) View.VISIBLE else View.GONE
        navigationSide.layoutParams = LayoutParams(
            if (compact) LayoutParams.MATCH_PARENT else navigationWidth(width),
            LayoutParams.MATCH_PARENT,
        )
        contentHost.layoutParams = LayoutParams(if (compact) LayoutParams.MATCH_PARENT else 0, LayoutParams.MATCH_PARENT, if (compact) 0f else 1f)
        pageBack?.let { configurePageBack(it, renderedCategory, renderedBluetoothPage) }
        if (!compact) {
            for (pane in listOf(navigationSide, contentHost)) {
                pane.animate().cancel()
                pane.alpha = 1f
                pane.translationY = 0f
            }
        }
        if (compact && animate) {
            val target = if (compactDetailOpen) contentHost else navigationSide
            target.animate().cancel()
            target.alpha = 1f
            target.translationY = 0f
            if (!AppMotion.reducedMotion(context)) {
                target.alpha = 0f
                target.translationY = dp(28).toFloat() * if (compactDetailOpen) 1 else -1
                target.animate().alpha(1f).translationY(0f)
                    .setDuration(140L).setInterpolator(MaterialSurfaceControls.pageEase).start()
            }
        }
    }

    private fun navigationWidth(panelWidth: Int) = minOf(dp(480), (panelWidth + 2) / 4) + dp(32)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val narrow = MeasureSpec.getSize(widthMeasureSpec) < dp(600)
        if (narrowPanel != narrow) {
            narrowPanel = narrow
            applyAdaptiveLayout()
        }
        if (!compactSettings()) {
            val rail = navigationWidth(MeasureSpec.getSize(widthMeasureSpec))
            navigationSide.layoutParams.width = rail
        }
        val top = if (compactSettings() && state.displayMode == DesktopDisplayMode.Desktop) dp(48) else dp(16)
        navigationSide.setPadding(dp(16), top, dp(16), dp(16))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    init {
        orientation = VERTICAL
        addView(buildBody(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        DesktopTypography.bindSettings(this)
        applyBackdrop(state.surfaces)
    }

    internal fun applyBackdrop(style: PanelAppearance) {
        val color = themeColor(com.google.android.material.R.attr.colorSurface, Material3Tokens.Surface)
        setBackgroundColor(ColorUtils.setAlphaComponent(color, style.alpha()))
        navigation.backdrop = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLow, style.alpha())
        navigationSide.setBackgroundColor(navigation.backdrop)
        onBackdrop(style)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (selectedCategory == Category.Account || selectedCategory == Category.Wifi) wifiConnections.observe()
        refreshAccountNetwork()
        if (selectedCategory == Category.Bluetooth || selectedCategory == Category.Account) observeBluetooth()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible && bluetoothPage == BluetoothPage.Pairing) {
            pendingScan = false
            discovery.stop()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && (awaitingRadioPermission || selectedCategory == Category.Wifi || selectedCategory == Category.Bluetooth || selectedCategory == Category.Account)) {
            awaitingRadioPermission = false
            post { if (isAttachedToWindow) renderCategory(selectedCategory, false) }
        }
    }

    override fun onDetachedFromWindow() {
        searchReveal.cancel()
        discovery.leave()
        pendingScan = false
        pendingBluetoothPermission = 0
        wifiConnections.detach()
        if (bluetoothReceiverRegistered) {
            context.unregisterReceiver(bluetoothReceiver)
            bluetoothReceiverRegistered = false
        }
        super.onDetachedFromWindow()
    }

    internal fun refreshIconThemes() {
        findViewWithTag<IconThemeSelector>(IconThemeSelector.TAG)?.refresh()
    }

    fun refreshFromStore() {
        state = store.load()
        searchField.refresh()
        emptySearch.text = ui("未找到匹配的设置")
        applyCategoryFilter(searchInput.text.toString())
        applyBackdrop(state.surfaces)
        renderCategory(selectedCategory, animate = false)
        applyAdaptiveLayout()
    }

    private fun refreshAccountNetwork() {
        if (isAttachedToWindow && selectedCategory == Category.Account) {
            (profileBanner?.parent as? NyxuriAccountHeader)?.updateNetwork(wifiConnections.accountNetwork())
        }
    }

    private fun buildAccountPage(parent: LinearLayout) = with(parent) {
        if (this@DesktopSettingsPanel.isAttachedToWindow) wifiConnections.observe()
        val actions = bannerActions()
        val header = NyxuriAccountHeader(
            context, profilePrefs.getString("name", ui("用户")).orEmpty(),
            wifiConnections.accountNetwork(), actions,
            { pickProfilePicture(false) }, ::editProfileName, {
                KotlinDesignActionMenu.show(anchor = requireNotNull(profileBanner), gravity = Gravity.END, items = actions)
            }, { openPage("Wifi") },
        )
        profileName = header.nameView
        profileAvatar = header.avatar
        profileBanner = header.banner.apply { observeWallpaperClock() }
        refreshProfileAvatar()
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(sectionHeader(ui("语言")))
        addView(languageChoice(account = true))
        addView(sectionHeader(ui("蓝牙")))
        if (this@DesktopSettingsPanel.isAttachedToWindow) observeBluetooth()
        val radio = DesktopRadioState.bluetooth(context)
        addView(bluetoothToggle(radio))
        if (radio == DesktopRadioState.On) addPairedDevices(this)
        addView(actionRow(ui("更多蓝牙设置"), ui("配对和管理附近设备"), R.drawable.ic_settings_24) { openPage("Bluetooth") })
        addView(sectionHeader(ui("键盘快捷键")))
        addView(shortcutMapRow())
        addView(actionRow(ui("编辑快捷键"), ui("修改或重置桌面快捷键"), R.drawable.ic_settings_24) { openPage("Shortcuts") })
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(sectionHeader(ui("热角")))
            addCornerActions(this)
        }
        addView(sectionHeader(ui("个性化")))
        addView(preferenceRow().apply {
            val active = activeWallpaperId()
            val choices = (listOf(active) + wallpaperCandidateIds()).distinct().take(6)
            addView(AccountWallpaperGrid(context, choices, ::selectWallpaper),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        })
        addView(choiceRow(ui("颜色模式"), DesktopThemeMode.entries, state.themeMode, { mode ->
            when (mode) {
                DesktopThemeMode.System -> ui("跟随系统")
                DesktopThemeMode.Light -> ui("浅色")
                DesktopThemeMode.Dark -> ui("深色")
            }
        }, default = DesktopThemeMode.System) { mode -> update { copy(themeMode = mode) } })
        addView(actionRow(ui("壁纸"), ui("设置桌面背景与轮换方式"), R.drawable.ic_wallpaper_24) { openPage("Wallpaper") })
        addView(actionRow(ui("主题"), ui("浅色、深色与配色方案"), R.drawable.ic_palette_24) { openPage("Appearance") })
    }

    private fun addCornerActions(parent: LinearLayout) {
        for (corner in DesktopCorner.entries) {
            parent.addView(choiceRow(ui(corner.label), CornerAction.entries, state.corners.getValue(corner),
                { ui(it.label) }, default = corner.defaultAction) { action ->
                update { copy(corners = corners + (corner to action)) }
            })
        }
    }

    private fun addPairedDevices(parent: LinearLayout) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            val paired = BluetoothAdapter.getDefaultAdapter()?.bondedDevices.orEmpty()
            if (paired.isEmpty()) parent.addView(preferenceRow().apply {
                minimumHeight = 0
                gravity = Gravity.CENTER
                addView(label(ui("没有已配对设备"), 14f, false, onSurfaceVariant()))
            })
            for (device in paired.sortedBy { it.name }) {
                val name = device.name ?: ui("蓝牙设备")
                val address = device.address
                val current = bluetoothConnection?.takeIf { it.address == address }
                parent.addView(actionRow(name, current?.observed ?: current?.request ?: ui("点击连接"), R.drawable.ic_bluetooth_24) {
                    connectBondedBluetooth(name, address)
                })
            }
        } catch (error: SecurityException) {
            parent.addView(infoRow(ui("蓝牙"), ui("读取配对列表需要附近设备权限")))
        }
    }

    private fun bannerActions() = listOf(
            KotlinDesignActionMenu.Item(1, ui("选择封面图片"), iconRes = R.drawable.ic_folder_open_24) {
                pickProfilePicture(true)
            },
            KotlinDesignActionMenu.Item(2, ui("选择纯色"), iconRes = R.drawable.ic_palette_24) {
                val grid = GridLayout(context).apply { columnCount = 4 }
                val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                    .setTitle(ui("封面颜色")).setView(grid).setNegativeButton(ui("取消"), null).create()
                MONET_SEEDS.forEach { seed ->
                    val color = ImageView(context).apply {
                        contentDescription = formatSeed(seed)
                        background = Material3Tokens.ripple(seed, dp(24))
                        if (profilePrefs.getInt("bannerColor", 0) == seed) {
                            setImageResource(R.drawable.ic_check_24)
                            imageTintList = ColorStateList.valueOf(
                                if (ColorUtils.calculateLuminance(seed) > 0.45) Color.BLACK else Color.WHITE
                            )
                            setPadding(dp(12), dp(12), dp(12), dp(12))
                        }
                        setOnClickListener {
                            profilePrefs.edit().putInt("bannerColor", seed).apply()
                            refreshProfileAvatar()
                            dialog.dismiss()
                        }
                    }
                    grid.addView(color, GridLayout.LayoutParams().apply {
                        width = dp(48)
                        height = dp(48)
                        setMargins(dp(6), dp(6), dp(6), dp(6))
                    })
                }
                dialog.show()
            },
            KotlinDesignActionMenu.Item(3, ui("跟随桌面壁纸"), iconRes = R.drawable.ic_close_24) {
                profilePrefs.edit().remove("bannerColor").putBoolean("followWallpaper", true).apply()
                refreshProfileAvatar()
            },
        )

    private fun pickProfilePicture(banner: Boolean) {
        val picker = onPickAvatar
        if (picker == null) DesktopFeedback.show(this, ui("无法打开图片选择器"))
        else picker { uri -> saveProfileAvatar(uri, if (banner) "banner" else "avatar") }
    }

    private fun editProfileName() {
        val input = TextInputEditText(context).apply {
            setSingleLine(true)
            setText(profilePrefs.getString("name", ui("用户")))
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(ui("编辑用户名"))
            .setView(input)
            .setNegativeButton(ui("取消"), null)
            .setPositiveButton(ui("保存")) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty().ifEmpty { ui("用户") }
                profilePrefs.edit().putString("name", name).apply()
                profileName?.text = name
            }.show()
    }

    private fun saveProfileAvatar(uri: String, target: String) {
        Thread {
            val result = runCatching {
                val file = java.io.File(context.filesDir, "profile/$target")
                file.parentFile?.mkdirs()
                val temp = java.io.File(file.parentFile, "$target.tmp")
                context.contentResolver.openInputStream(Uri.parse(uri)).use { stream ->
                    requireNotNull(stream) { ui("无法读取图片") }
                    temp.outputStream().use { stream.copyTo(it) }
                }
                val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(temp.absolutePath, options)
                require(options.outWidth > 0 && options.outHeight > 0) { ui("图片格式无效") }
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
            post {
                result.onSuccess {
                    if (target == "banner") profilePrefs.edit().remove("bannerColor").putBoolean("followWallpaper", false).apply()
                    refreshProfileAvatar()
                }
                    .onFailure { DesktopFeedback.show(this, ui("保存图片失败，%s").format(it.message)) }
            }
        }.start()
    }

    private fun refreshProfileAvatar() {
        val cover = java.io.File(context.filesDir, "profile/banner")
        profileBanner?.apply {
            setImageDrawable(null)
            when {
                profilePrefs.contains("bannerColor") ->
                    setImageDrawable(android.graphics.drawable.ColorDrawable(profilePrefs.getInt("bannerColor", 0)))
                cover.isFile && !profilePrefs.getBoolean("followWallpaper", false) -> setImageURI(Uri.fromFile(cover))
                else -> {
                    val wallpaper = activeWallpaperId()
                    if (state.wallpaperMode == DesktopWallpaperMode.Local && wallpaper != BUILT_IN_WALLPAPER_ID) {
                        setImageURI(Uri.parse(wallpaper))
                    }
                    if (drawable == null) setImageDrawable(DesktopWallpaperDrawable())
                }
            }
        }
        val file = java.io.File(context.filesDir, "profile/avatar")
        val avatar = profileAvatar ?: return
        if (file.isFile) {
            avatar.setImageDrawable(null)
            avatar.setImageURI(Uri.fromFile(file))
        } else {
            avatar.setImageResource(R.drawable.ic_person_24)
            avatar.imageTintList = ColorStateList.valueOf(onSurface())
        }
        if (file.isFile) avatar.imageTintList = null
    }

    private fun configurePageBack(back: View, category: Category, leaf: BluetoothPage) {
        val child = category == Category.Bluetooth && leaf != BluetoothPage.Overview
        back.visibility = if (compactSettings() || child) View.VISIBLE else View.GONE
        back.contentDescription = if (child) ui("返回已连接设备") else ui("返回设置分类")
    }

    private fun pageFrame(category: Category, leaf: BluetoothPage, content: ScrollView): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(28), 0, dp(28))
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val reserve = if (state.displayMode == DesktopDisplayMode.Desktop) 124 else 28
            setPadding(dp(28), 0, dp(reserve), 0)
            val back = ImageView(context).apply {
                setImageResource(R.drawable.ic_browser_back_24)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSecondaryContainer)
                background = Material3Tokens.ripple(Material3Tokens.SecondaryContainer, dp(20))
                setPadding(dp(8), dp(8), dp(8), dp(8))
                configurePageBack(this, category, leaf)
                setOnClickListener { handleBack() }
            }
            pageBack = back
            addView(back, LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
            val heading = when (leaf) {
                BluetoothPage.Overview -> ui(category.label)
                BluetoothPage.Pairing -> ui("配对新设备")
                is BluetoothPage.Saved -> leaf.name
            }
            val pageTitle = title(heading).apply {
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(pageTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(20) })
    }

    private fun buildBody(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.TOP


        navigation = DesktopNavList(context, iconSizeDp = 24, onSelected = select@{ menuId ->
            if (menuId < 0) {
                searchHits.getOrNull(-menuId - 1)?.let { openPage(it.page.name, it.anchor) }
                return@select
            }
            val next = Category.entries.firstOrNull { it.menuId == menuId } ?: return@select
            val wasDetailOpen = compactDetailOpen
            compactDetailOpen = true
            finishSearchInput()
            if (next != selectedCategory || onBluetoothChild()) {
                val direction = if (next.ordinal > selectedCategory.ordinal) 1 else -1
                switchBluetoothPage(BluetoothPage.Overview)
                selectedCategory = next
                renderCategory(next, animate = !compactSettings() || wasDetailOpen, direction = direction)
            } else if (next == Category.Remote) {
                // Pairing rotates the code while the narrow navigation view hides this page.
                renderCategory(next, animate = false)
            }
            applyAdaptiveLayout(animate = !wasDetailOpen)
        }).apply {
            id = View.generateViewId()
            setItems(navItems(visibleCategories()))
        }
        val side = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(Material3Tokens.SurfaceContainerLow)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        searchField = SettingsSearchField(context, ::applyCategoryFilter, move = { delta ->
            val index = selectedHitIndex()
            if (index !in searchHits.indices) false else {
                val next = (index + delta).coerceIn(searchHits.indices)
                if (next != index) navigation.check(-next - 1)
                true
            }
        }, submit = {
            val hit = searchHits.getOrNull(selectedHitIndex())
            if (hit != null) openPage(hit.page.name, hit.anchor)
            hit != null
        })
        emptySearch = label(ui("未找到匹配的设置"), 14f, false, onSurfaceVariant()).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
        }
        side.addView(searchField, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16) })
        side.addView(emptySearch, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        side.addView(navigation, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        navigationSide = side
        addView(side, LayoutParams(navigationWidth(width), LayoutParams.MATCH_PARENT))

        contentHost.isFocusableInTouchMode = true
        contentHost.setBackgroundColor(Color.TRANSPARENT)
        contentHost.addView(pageBody, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(contentHost, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        navigation.check(selectedCategory.menuId, animate = false)
        renderCategory(selectedCategory, animate = false)
        applyAdaptiveLayout()
    }

    private fun visibleCategories(): List<Category> =
        Category.entries.filter { it != Category.MobileApps || state.displayMode == DesktopDisplayMode.Android }

    private fun navItems(categories: List<Category>): List<DesktopNavList.Item> =
        categories.map { DesktopNavList.Item(it.menuId, ui(it.label), categoryIcon(it), ui(it.subtitle), it.group) }

    private fun selectedHitIndex() = -(navigation.currentId() ?: 0) - 1

    private fun applyCategoryFilter(query: String) {
        searchHits = SettingsSearch.find(context, query, state.displayMode)
        val items = if (query.isBlank()) navItems(visibleCategories()) else searchHits.mapIndexed { index, hit ->
            DesktopNavList.Item(-index - 1, ui(hit.title), categoryIcon(hit.page), ui(hit.description), 0)
        }
        emptySearch.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        navigation.setItems(items, keepSelection = query.isBlank())
        navigation.check(items.firstOrNull()?.id?.takeIf { it < 0 } ?: selectedCategory.menuId, animate = false)
    }

    private fun renderCategory(category: Category, animate: Boolean, direction: Int = 1, anchor: String? = null) {
        // Radio broadcasts can rebuild the page before the first layout of a search hit.
        pendingReveal = anchor?.let { category to it } ?: pendingReveal?.takeIf { it.first == category }
        // Re-rendering the same category (for example after the Root grant) must not jump the page
        // back to the top: keep the scroll offset of the page that is currently visible.
        val leaf = bluetoothPage
        val restoreY = when {
            category == Category.Bluetooth && leaf != renderedBluetoothPage ->
                if (leaf == BluetoothPage.Overview) bluetoothScroll else 0
            category == renderedCategory -> renderedPage?.takeIf { it.isLaidOut }?.scrollY ?: pendingScrollY
            else -> 0
        }
        pendingScrollY = restoreY
        searchReveal.cancel()
        pageBody.show(direction, animate) {
            val content = page(category)
            val frame = pageFrame(category, leaf, content)
            DesktopTypography.bindSettings(frame)
            renderedCategory = category
            renderedBluetoothPage = leaf
            renderedPage = content
            val target = pendingReveal?.second
            if (target != null) {
                searchReveal.show(content, target) {
                    if (content === renderedPage) pendingReveal = null
                }
            } else if (restoreY > 0) content.doOnPreDraw { content.scrollTo(0, restoreY) }
            frame
        }
    }

    private fun page(category: Category): ScrollView = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(PreferenceList(context).apply {
            val section = this
            when (category) {
                Category.Account -> buildAccountPage(section)
                Category.Region -> buildRegionPage(section)
                Category.Wallpaper -> buildWallpaperPage(section)
                Category.Appearance -> buildAppearancePage(section)
                Category.Display -> buildDisplayPage(section)
                Category.Desktop -> buildDesktopPage(section)
                Category.Dock -> buildDockPage(section)
                Category.TopBar -> buildFinderSettings(section)
                Category.BottomBar -> buildBottomBarPage(section)
                Category.Window -> buildWindowSettings(section)
                Category.Launcher -> buildLauncherSettings(section)
                Category.MobileApps -> buildMobileAppsSettings(section)
                Category.FileApplications -> section.addView(actionRow(ui("文件打开方式"), ui("按后缀选择内置程序或已安装应用")) { onManageFileApplications() })
                Category.Terminal -> buildTerminalAppearancePage(section)
                Category.Plugins -> buildPlugins(section, state)
                Category.Diagnostics -> buildDiagnostics(section, state)
                Category.Updates -> {
                    buildUpdatesPage(section)
                    addView(sectionHeader(ui("重置")))
                    addView(actionRow(ui("恢复桌面设置默认值"), ui("重置外观、布局和窗口偏好"), R.drawable.ic_restore_24) {
                        GlobalUiScale.reset(context)
                        state = store.reset()
                        onCustomizationChanged(state)
                        renderCategory(selectedCategory, animate = false)
                    })
                }
                Category.Shortcuts -> buildShortcutsPage(section)
                Category.Battery -> buildBatteryPage(section)
                Category.Gamepad -> buildGamepadPage(section)
                Category.Wifi -> buildWifiPage(section)
                Category.Bluetooth -> buildBluetoothPage(section)
                Category.Remote -> buildRemoteSettings(section)


            }
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    internal fun preferenceRow() = PreferenceRow(context, { state.surfaces }, onSurface())

    private fun buildWallpaperPage(parent: LinearLayout) = with(parent) {
        addView(actionRow(
            if (state.wallpaperUris.isEmpty()) ui("选择本地壁纸") else ui("管理本地壁纸（%d 张）").format(state.wallpaperUris.size),
            ui("默认壁纸与已选择壁纸会显示在下方横向壁纸栏"),
        ) { onPickWallpaper() })
        addView(choiceRow(ui("壁纸来源"), DesktopWallpaperMode.entries, state.wallpaperMode, ::wallpaperModeLabel, default = DesktopCustomization.Default.wallpaperMode) { mode ->
            update { copy(wallpaperMode = mode) }
            renderCategory(Category.Wallpaper, animate = false)
        })
        addView(currentWallpaperStrip())
        addView(toggleRow(ui("壁纸轮换"), ui("仅在勾选的壁纸之间按间隔渐隐轮换"), state.wallpaperRotationEnabled, default = DesktopCustomization.Default.wallpaperRotationEnabled) { enabled ->
            val candidates = wallpaperCandidateIds()
            update {
                val kept = wallpaperRotationUris.filter { it in candidates }
                copy(
                    wallpaperMode = if (enabled) DesktopWallpaperMode.Local else wallpaperMode,
                    wallpaperRotationEnabled = enabled,
                    wallpaperRotationUris = if (enabled && kept.isEmpty()) candidates else kept,
                )
            }
            renderCategory(Category.Wallpaper, animate = false)
        })
        if (state.wallpaperRotationEnabled) {
            addView(wallpaperSelectionStrip(ui("参与轮换"), state.wallpaperRotationUris.toSet(), multiSelect = true) { id ->
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperRotationUris = toggleWallpaperId(wallpaperRotationUris, id)) }
                renderCategory(Category.Wallpaper, animate = false)
            })
            addView(sliderRow(ui("壁纸轮换间隔"), state.wallpaperRefreshMinutes, 1, 1440, ui(" 分钟"), default = DesktopCustomization.Default.wallpaperRefreshMinutes) {
                update { copy(wallpaperRefreshMinutes = it) }
            })
        }
        addView(toggleRow(ui("昼夜不同轮换"), ui("白天与夜间可使用不同的壁纸集合"), state.wallpaperDayNightEnabled, default = DesktopCustomization.Default.wallpaperDayNightEnabled) { enabled ->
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
            renderCategory(Category.Wallpaper, animate = false)
        })
        if (state.wallpaperDayNightEnabled) {
            addView(sliderRow(ui("白天开始"), state.wallpaperDayStartHour, 0, 23, ui(" 时"), default = DesktopCustomization.Default.wallpaperDayStartHour) { update { copy(wallpaperDayStartHour = it) } })
            addView(sliderRow(ui("夜间开始"), state.wallpaperNightStartHour, 0, 23, ui(" 时"), default = DesktopCustomization.Default.wallpaperNightStartHour) { update { copy(wallpaperNightStartHour = it) } })
            addView(wallpaperSelectionStrip(ui("白天轮换"), state.wallpaperDayUris.toSet(), multiSelect = true) { id ->
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperDayUris = toggleWallpaperId(wallpaperDayUris, id)) }
                renderCategory(Category.Wallpaper, animate = false)
            })
            addView(wallpaperSelectionStrip(ui("夜间轮换"), state.wallpaperNightUris.toSet(), multiSelect = true) { id ->
                update { copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperNightUris = toggleWallpaperId(wallpaperNightUris, id)) }
                renderCategory(Category.Wallpaper, animate = false)
            })
        }
        if (state.wallpaperMode == DesktopWallpaperMode.Remote) addView(remoteWallpaperEditor())
        transitionRows(state.wallpaperTransitions, ::preferenceRow, ::resetControl, dialogHost,
            { state.wallpaperCrossfadeMs }, state.overviewPaper.enabled && state.overviewPaper.effect == PaperEffect.Random) { rebuild, transform ->
            update { copy(wallpaperTransitions = wallpaperTransitions.transform()) }
            if (rebuild) renderCategory(Category.Wallpaper, false)
        }
        addView(sliderRow(ui("壁纸转场时长"), state.wallpaperCrossfadeMs, 0, 5000, " ms", default = DesktopCustomization.Default.wallpaperCrossfadeMs, step = 50) {
            update { copy(wallpaperCrossfadeMs = it) }
        })
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(actionRow(ui("概览壁纸"), ui("单独设置概览图片、缩放与转场类型"), R.drawable.ic_wallpaper_24) {
                openPage(Category.Window.name, "概览壁纸")
            })
        }
        addView(choiceRow(ui("壁纸缩放方式"), WallpaperScaleMode.ordered, state.wallpaperScaleMode, ::wallpaperScaleModeLabel, default = DesktopCustomization.Default.wallpaperScaleMode) {
            update { copy(wallpaperScaleMode = it) }
        })
        addView(sliderRow(ui("壁纸目标帧率"), state.wallpaperTargetFps, 1, 120, " fps", default = DesktopCustomization.Default.wallpaperTargetFps) {
            update { copy(wallpaperTargetFps = it) }
        })
        addView(toggleRow(ui("壁纸抗锯齿"), ui("关闭后位图更锐利，边缘锯齿更明显"), state.wallpaperAntiAlias, default = DesktopCustomization.Default.wallpaperAntiAlias) {
            update { copy(wallpaperAntiAlias = it) }
        })
        addView(sliderRow(ui("壁纸模糊半径"), state.wallpaperBlurRadiusDp, 0, 40, " dp", default = DesktopCustomization.Default.wallpaperBlurRadiusDp) {
            update { copy(wallpaperBlurRadiusDp = it) }
        })
        addView(infoRow(ui("壁纸支持"), ui("默认壁纸 · 本地图片/视频/HTML · 指定轮换集合 · 昼夜独立集合 · 网络图片")))
        addView(infoRow(ui("材质设置"), ui("Dock、顶栏、底栏与启动台可在各自页面独立选择高斯、亚克力、透明或不透明")))

    }

    private fun buildAppearancePage(parent: LinearLayout) = with(parent) {
        addView(NyxuriThemePreview(context, state.themeMode) { mode ->
            update { copy(themeMode = mode) }
            renderCategory(Category.Appearance, false)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        addView(toggleRow(ui("跟随系统"), ui("根据系统设置自动切换浅色和深色"), state.themeMode == DesktopThemeMode.System) { follow ->
            val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            update { copy(themeMode = when {
                follow -> DesktopThemeMode.System
                dark -> DesktopThemeMode.Dark
                else -> DesktopThemeMode.Light
            }) }
            renderCategory(Category.Appearance, false)
        }.apply { (layoutParams as LayoutParams).bottomMargin = dp(2) })
        addView(sectionHeader(ui("配色方案")))
        addView(wallpaperExtractRow())
        addView(choiceRow(ui("Material 莫奈取色"), DesktopColorSource.entries, state.colorSource, ::colorSourceLabel, default = DesktopCustomization.Default.colorSource) {
            update { copy(colorSource = it) }
        })
        addView(infoRow(ui("当前颜色源"), colorSourceSummary()))
        if (state.colorSource == DesktopColorSource.Custom) addView(customMonetPalette())
        addSurfaceControls(this)
        addView(sectionHeader(ui("Super 键外观")))
        addView(preferenceRow().apply {
            addView(SuperKeyChoices(context, state.superKeyStyle) { style ->
                update { copy(superKeyStyle = style) }
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        })
        addView(sectionHeader(ui("锁屏")))
        addView(choiceRow(ui("锁屏样式"), DesktopLockStyle.entries, state.lockStyle,
            { ui(it.label) }, default = DesktopLockStyle.Default) { style ->
            update { copy(lockStyle = style) }
        })
        addView(actionRow(ui("预览锁屏"), ui("查看时钟和解锁过渡，不会锁定设备"), R.drawable.ic_schedule_24) {
            DesktopLockActivity.preview(context)
        })
        addView(actionRow(ui("锁定设备"), ui("使用 Android 系统锁屏和身份验证"), R.drawable.ic_lock_24) {
            DesktopLockActivity.confirmLock(context)
        })
        addCursorControls(this)
        addView(sectionHeader(ui("图标主题")))
        addView(IconThemeSelector(context, { state.surfaces }, state.iconTheme, ::resetControl) { pack ->
            update { copy(iconTheme = pack) }
        })
        addView(toggleRow(
            ui("全图标纯色模式"),
            ui("应用图标使用与自有图标相同的主题底色，保留原图形状和单色层次"),
            state.monochromeIcons,
        ) { enabled ->
            update { copy(monochromeIcons = enabled) }
            renderCategory(Category.Appearance, animate = false)
        })
        addView(sectionHeader(ui("字体")))
        val fonts = state.fonts
        for (role in DesktopFontRole.entries) {
            addView(choiceRow(ui(role.label), DesktopTypography.options, fonts.family(role), { it },
                default = role.initial, description = ui(role.description), searchable = true) { family ->
                update { copy(fonts = this.fonts.change(role, family)) }
            })
        }
        addView(infoRow(ui("文本渲染器"), ui("Android 原生文字渲染")))
        val hints = linkedMapOf("default" to ui("跟随系统"), "enabled" to ui("开启"), "none" to ui("关闭（平滑）"))
        addView(choiceRow(ui("字体微调"), hints.keys.toList(), fonts.hinting, { hints.getValue(it) },
            default = "default", description = ui("将文字笔画对齐到像素网格")) { next ->
            update { copy(fonts = this.fonts.copy(hinting = next)) }
        })
        addView(choiceRow(ui("界面字重"), listOf("regular", "medium"), fonts.weight,
            { if (it == "regular") ui("常规（默认）") else ui("中等（较粗）") },
            default = "regular", description = ui("调整常规界面文字的笔画粗细")) { next ->
            update { copy(fonts = this.fonts.copy(weight = next)) }
        })
        addView(materialColorHierarchyPreview())
    }

    private fun addCursorControls(parent: LinearLayout) = with(parent) {
        val cursor = state.cursor
        val defaults = DesktopCursor()
        addView(sectionHeader(ui("光标主题")))
        val field = CursorThemeField(context, cursor.theme) { theme ->
            update { copy(cursor = this.cursor.copy(theme = theme)) }
        }
        addView(object : PreferenceRow(context, { state.surfaces }, onSurface()) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val reserved = dp(16) + dp(80)
                field.layoutParams.width = (available - reserved).coerceIn(dp(92), dp(240))
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            val title = label(ui("光标主题"), 14f, false, onSurface())
            DesktopTypography.bind(title, weight = 500)
            addView(title, LayoutParams(0, dp(58), 1f))
            addView(field, LayoutParams(dp(240), dp(40)).apply { marginStart = dp(16) })
        })
        addView(sliderRow(ui("光标大小"), cursor.size, 12, 128, ui(" 像素"), defaults.size,
            preview = { onCursorPreview(state.cursor.copy(size = it)) }
        ) { size -> update { copy(cursor = this.cursor.copy(size = size)) } })
        addView(toggleRow(ui("输入时隐藏光标"), null, cursor.hideWhenTyping, defaults.hideWhenTyping) { enabled ->
            update { copy(cursor = this.cursor.copy(hideWhenTyping = enabled)) }
        })
        addView(sliderRow(ui("闲置后隐藏光标"), cursor.hideAfterMs, 0, 5000, ui(" 毫秒"), 0, step = 100,
            zeroLabel = ui("停用"), preview = { onCursorPreview(state.cursor.copy(hideAfterMs = it)) }
        ) { timeout -> update { copy(cursor = this.cursor.copy(hideAfterMs = timeout)) } })
    }

    private fun wallpaperExtractRow(): View = preferenceRow().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_palette_24)
            imageTintList = ColorStateList.valueOf(onSurface())
        }, LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(label(ui("从壁纸提取 M3 颜色"), 14f, true, onSurface()))
            addView(label(ui("用当前壁纸重新生成动态配色"), 12f, false, Material3Tokens.OnSurfaceVariant))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialButton(context).apply {
            text = ui("立即提取")
            setOnClickListener {
                val seed = onExtractWallpaper()
                if (seed == null) {
                    android.widget.Toast.makeText(context, ui("请先选择静态图片壁纸"), android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    update { copy(colorSource = DesktopColorSource.Wallpaper, wallpaperColorSeedArgb = seed) }
                    renderCategory(Category.Appearance, false)
                    android.widget.Toast.makeText(context, ui("已提取 %s").format(formatSeed(seed)), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
    }

    private fun addSurfaceControls(parent: LinearLayout) = with(parent) {
        val style = state.surfaces
        val defaults = DesktopCustomization.Default.surfaces
        fun preview(next: PanelAppearance) {
            for (i in 0 until childCount) (getChildAt(i) as? PreferenceRow)?.applyStyle(next)
        }
        fun commit(transform: PanelAppearance.() -> PanelAppearance) {
            update { copy(surfaces = surfaces.transform()) }
            preview(state.surfaces)
        }
        addView(sectionHeader(ui("透明度与模糊")))
        addView(sliderRow(ui("背景不透明度"), style.backgroundOpacity, 0, 100, " %", defaults.backgroundOpacity,
            preview = { applyBackdrop(state.surfaces.copy(backgroundOpacity = it)) }
        ) { commit { copy(backgroundOpacity = it) } })
        addView(toggleRow(ui("背景模糊"), null, style.blurEnabled, defaults.blurEnabled) { enabled ->
            commit { copy(blurEnabled = enabled) }
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addView(toggleRow(ui("仅模糊壁纸"), ui("关闭后也会模糊下方桌面窗口，资源占用更高"),
                style.wallpaperOnly, defaults.wallpaperOnly) { enabled ->
                commit { copy(wallpaperOnly = enabled) }
            })
        }
        addView(sectionHeader(ui("形状与表面")))
        addView(sliderRow(ui("前景层对比度"), style.contrast, 5, 100, "%", defaults.contrast, step = 5,
            preview = { preview(state.surfaces.copy(contrast = it)) }
        ) { commit { copy(contrast = it) } })
        addView(sliderRow(ui("圆角程度"), style.roundness, 0, 200, "%", defaults.roundness, step = 10,
            zeroLabel = ui("直角"), preview = { preview(state.surfaces.copy(roundness = it)) }
        ) { commit { copy(roundness = it) } })
        val opacity = sliderRow(ui("边框不透明度"), style.borderOpacity, 0, 100, "%", defaults.borderOpacity, step = 5,
            preview = { preview(state.surfaces.copy(borderOpacity = it)) }
        ) { commit { copy(borderOpacity = it) } }
        opacity.visibility = if (style.borders) View.VISIBLE else View.GONE
        addView(toggleRow(ui("表面边框"), null, style.borders, defaults.borders) { enabled ->
            commit { copy(borders = enabled) }
            animateSettingsRowVisibility(opacity, enabled)
        })
        addView(opacity)
    }

    private var displaySummaryValue: TextView? = null

    private fun buildDisplayPage(parent: LinearLayout) = with(parent) {
                addView(toggleRow(ui("保持屏幕常亮"), ui("桌面运行期间保持屏幕点亮"), state.keepScreenOn, default = DesktopCustomization.Default.keepScreenOn) { update { copy(keepScreenOn = it) } })
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(toggleRow(ui("自动隐藏系统顶栏"), ui("从屏幕边缘滑动可临时显示状态栏"), state.hideSystemStatusBar, default = DesktopCustomization.Default.hideSystemStatusBar) { update { copy(hideSystemStatusBar = it) } })
            addView(toggleRow(ui("锁定横屏"), ui("关闭后允许跟随设备方向"), state.lockLandscape, default = DesktopCustomization.Default.lockLandscape) { update { copy(lockLandscape = it) } })
        }
        addView(toggleRow(ui("高帧率（90 / 120 Hz）"), ui("优先选择设备支持的最高刷新率"), state.highRefreshRate, default = DesktopCustomization.Default.highRefreshRate) { update { copy(highRefreshRate = it) } })
        addView(infoRow(ui("独立显示参数"), context.getString(R.string.display_profiles_help)))
        listOf(DesktopDisplayMode.Desktop, DesktopDisplayMode.Android).forEach { mode ->
            val name = if (mode == DesktopDisplayMode.Desktop) "Windows 桌面" else "移动模式"
            val values = if (mode == DesktopDisplayMode.Desktop) (75..250 step 5).toList() else (50..125 step 5).toList()
            addView(choiceRow(ui("$name DPI 缩放"), values, GlobalUiScale.scale(context, mode), { "$it%" }) { value ->
                GlobalUiScale.setScale(context, mode, value)
                state = store.load()
                onCustomizationChanged(state)
                refreshDisplaySummary()
            })
            addView(choiceRow(ui("$name 文字大小"), (80..200 step 5).toList(), GlobalUiScale.font(context, mode), { "$it%" }) { value ->
                GlobalUiScale.setFont(context, mode, value)
                state = store.load()
                onCustomizationChanged(state)
                refreshDisplaySummary()
            })
        }
        addView(infoRow(ui("当前逻辑缩放"), GlobalUiScale.summary(context)) { displaySummaryValue = it })
    }

    private fun refreshDisplaySummary() {
        displaySummaryValue?.text = GlobalUiScale.summary(context)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplaySummary()
        applyAdaptiveLayout()
    }

    private fun buildRegionPage(parent: LinearLayout) = with(parent) {
        val locale = android.content.res.Resources.getSystem().configuration.locales[0]
        addView(sectionHeader(ui("语言")).apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        addView(languageChoice(account = false))
        addView(actionRow(ui("系统语言"), locale.getDisplayLanguage(resources.configuration.locales[0]), R.drawable.ic_language_24) {
            context.startActivity(Intent(Settings.ACTION_LOCALE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        val weather = WeatherPreferences(context)
        addView(sectionHeader(ui("地区与天气位置")))
        addView(locationEditor(weather))
        addView(actionRow(ui("天气位置"), weather.city?.label ?: ui("搜索城市或查看预报"), R.drawable.ic_wb_sunny_24) {
            DesktopWeatherDialog(context).apply {
                setOnDismissListener {
                    if (selectedCategory == Category.Region) renderCategory(Category.Region, false)
                }
            }.show()
        })
        addView(sectionHeader(ui("单位")))
        val unitLabel = { imperial: Boolean -> if (imperial) ui("华氏度 °F") else ui("摄氏度 °C") }
        addView(choiceRow(ui("天气温度单位"), listOf(false, true), weather.fahrenheit, unitLabel,
            default = false, icon = R.drawable.ic_device_thermostat_24, description = ui("天气预报和体感温度")) {
            weather.fahrenheit = it
        })
        addView(choiceRow(ui("硬件温度单位"), listOf(false, true), weather.hardwareFahrenheit, unitLabel,
            default = false, icon = R.drawable.ic_device_thermostat_24, description = ui("电池卡片和仪表盘中的电池温度")) {
            weather.hardwareFahrenheit = it
        })
        addView(choiceRow(ui("风速单位"), WeatherPreferences.WindUnit.entries, weather.wind,
            { it.label }, default = WeatherPreferences.WindUnit.Kmh, icon = R.drawable.ic_speed_24,
            description = ui("天气预报中的风速和阵风")) { weather.wind = it })
        addView(sectionHeader(ui("时间与日期")))
        addView(choiceRow(ui("时间格式"), DesktopClockMode.entries, state.clockFormat, { value ->
            when (value) {
                DesktopClockMode.System -> ui("跟随系统")
                DesktopClockMode.Twelve -> ui("12 小时制")
                DesktopClockMode.TwentyFour -> ui("24 小时制")
            }
        }, default = DesktopCustomization.Default.clockFormat, icon = R.drawable.ic_schedule_24,
            description = ui("桌面各处的时间显示方式")) {
            update { copy(clockFormat = it) }
            renderCategory(Category.Region, false)
        })
        addView(infoRow(ui("本地时间"), DesktopClockFormat.time(context, System.currentTimeMillis())))
        addView(infoRow(ui("地区与日期"), listOf(locale.displayCountry, DesktopClockFormat.date(context, System.currentTimeMillis()))
            .filter { it.isNotBlank() }.joinToString(" · ")))
    }

    private fun locationEditor(weather: WeatherPreferences) = preferenceRow().apply {
        orientation = VERTICAL
        val field = MaterialSurfaceControls.inputField(
            context, ui("坐标"), contentDescription = ui("坐标"), singleLine = true,
        )
        val input = field.editText as TextInputEditText
        input.background = null
        input.setPadding(dp(16), dp(14), dp(16), dp(14))
        field.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_NONE
        field.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        field.helperText = ui("先填纬度，再填经度。打开天气时向 Open-Meteo 发送此坐标。")
        val saved = weather.city
        var formatted = saved
        input.setText(saved?.let(WeatherPreferences::coordinates).orEmpty())
        input.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                field.error = null
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        fun candidate(): WeatherCity? {
            val raw = input.text.toString().trim()
            formatted?.let { if (raw == WeatherPreferences.coordinates(it)) return it }
            return try {
                WeatherPreferences.parseCoordinates(raw)
            } catch (error: IllegalArgumentException) {
                field.error = error.message
                null
            }
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            candidate()?.let {
                formatted = it
                input.setText(WeatherPreferences.coordinates(it))
                input.clearFocus()
                context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(input.windowToken, 0)
            }
            true
        }
        val actions = LinearLayout(context).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        fun commit(city: WeatherCity?) {
            weather.city = city
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(input.windowToken, 0)
            renderCategory(Category.Region, false)
        }
        if (saved != null) actions.addView(BuiltinMaterialActions.text(context).apply {
            text = ui("清除位置")
            setOnClickListener { commit(null) }
        })
        actions.addView(MaterialButton(context).apply {
            text = ui("保存位置")
            setOnClickListener { candidate()?.let { commit(it) } }
        })
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun buildDesktopPage(parent: LinearLayout) = with(parent) {
        addView(choiceRow(ui("桌面显示模式"), DesktopDisplayMode.entries, state.displayMode, ::displayModeLabel, default = DesktopCustomization.Default.displayMode) { mode ->
            if (mode != DesktopDisplayMode.Desktop) DesktopSessionService.stop(context)
            update { copy(displayMode = mode) }
            renderCategory(Category.Desktop, animate = false)
        })
        addView(infoRow(
            ui("模式说明"),
            if (state.displayMode == DesktopDisplayMode.Android) {
                ui("移动模式：普通应用由 Android 启动，不依赖特权 CORE；自有应用以全屏方式打开。")
            } else {
                ui("Desktop 桌面模式：应用进入桌面窗口路线，需要 Shizuku / Sui 或无线调试提供特权能力。")
            },
        ))
        if (state.displayMode == DesktopDisplayMode.Android) {
            addView(choiceRow(ui("Android 应用启动方式"), AndroidAppLaunchStyle.entries, state.androidLaunchStyle, ::androidLaunchStyleLabel, default = DesktopCustomization.Default.androidLaunchStyle) {
                update { copy(androidLaunchStyle = it) }
            })
            addView(infoRow(
                ui("启动方式说明"),
                if (state.androidLaunchStyle == AndroidAppLaunchStyle.Direct) {
                    ui("Direct：点击图标后直接启动目标 Android Activity。")
                } else {
                    ui("PseudoDirect：从真实图标锚点连续展开，再无缝交给目标 Android Activity。")
                },
            ))
        }
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(toggleRow(ui("领航工作台"), ui("顶栏工作台概览与窗口快速切换"), state.workbenchEnabled, default = DesktopCustomization.Default.workbenchEnabled) { update { copy(workbenchEnabled = it) } })
            addView(boundToggleRow(
                ui("后台桌面会话"),
                ui("允许桌面工具和已授权的调试连接在后台打开独立窗口。桌面工具可查看和操作这些窗口，不录制系统屏幕。可从通知结束会话。"),
                DesktopSessionService.requested,
                bind = DesktopSessionService.Companion::bind,
            ))
        }
        buildDesktopGridSettings(this)
        addView(toggleRow(ui("双击打开"), ui("启动台项目需双击后启动"), state.doubleClickOpen, default = DesktopCustomization.Default.doubleClickOpen) { update { copy(doubleClickOpen = it) } })
        addView(toggleRow(ui("启用窗口吸附"), ui("通过窗口菜单将自由窗口贴到左侧或右侧半屏"), state.windowSnappingEnabled, default = DesktopCustomization.Default.windowSnappingEnabled) { update { copy(windowSnappingEnabled = it) } })
        addView(actionRow(ui("应用小组件…"), ui("选择已安装应用提供的桌面小组件；首次添加由系统弹窗授权")) { onShowAppWidgetPicker() })
        addView(infoRow(ui("独立设置"), ui("Dock、顶栏、底栏、窗口与启动台均为左侧独立设置页")))
        addView(infoRow(ui("快捷键"), ui("请在左侧“快捷键”页面查看和修改全部桌面快捷键")))
    }
    private fun shortcutMapRow() = actionRow(ui("快捷键映射"),
        shortcutStore.load().getValue(DesktopShortcutAction.ShortcutMap).displayLabel(state.superKeyStyle),
        R.drawable.ic_keyboard_24) { DesktopShortcutMap(context, shortcutStore.load(), state.superKeyStyle).show() }

    private fun buildShortcutsPage(parent: LinearLayout) = with(parent) {
        addView(shortcutMapRow())
        addView(infoRow(ui("说明"), context.getString(R.string.settings_shortcuts_help)))
        addView(toggleRow(ui("niri 键位"), ui("系统占用 Meta 时可换用 Alt。Alt 加数字切换工作区，加 Ctrl 移动整列。自定义组合优先。"), shortcutStore.niriBindings) {
            shortcutStore.niriBindings = it
            onShortcutsChanged()
            renderCategory(Category.Shortcuts, animate = false)
        })
        val current = shortcutStore.load()
        DesktopShortcutAction.entries.forEach { action ->
            addView(shortcutRow(action, current.getValue(action)))
        }
        addView(DesktopCapsuleControls.capsuleButton(
            context = context,
            iconRes = R.drawable.ic_restore_24,
            description = context.getString(R.string.settings_shortcuts_reset_all),
            heightPx = dp(48),
            contentColor = onSurfaceVariant(),
            widthRatio = 1f,
            filled = false,
        ) {
            run {
                shortcutStore.resetAll()
                onShortcutsChanged()
                DesktopFeedback.show(this@DesktopSettingsPanel, R.string.settings_shortcut_saved)
                renderCategory(Category.Shortcuts, animate = false)
            }
        }, LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.END; topMargin = dp(16) })
    }

    private fun shortcutRow(action: DesktopShortcutAction, shortcut: DesktopShortcut): View =
        preferenceRow().apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "${context.getString(action.titleRes)} · ${shortcut.displayLabel()}"
            addView(label(context.getString(action.titleRes), 13f, false, onSurface()), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(label(shortcut.displayLabel(state.superKeyStyle), 12f, true, Material3Tokens.Primary))
            setOnClickListener { showShortcutEditor(action) }
        }

    private fun showShortcutEditor(action: DesktopShortcutAction) {
        val current = shortcutStore.load().getValue(action)
        var candidate: DesktopShortcut? = null
        val status = label(
            context.getString(R.string.settings_shortcut_capture_current, current.displayLabel(state.superKeyStyle)),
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
                                    status.text = context.getString(R.string.settings_shortcut_capture_candidate, next.displayLabel(state.superKeyStyle))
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
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP))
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

        addView(label(ui("配件电量"), 12f, true, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(18)
            bottomMargin = dp(8)
        })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(14))
            addView(label(
                ui("未检测到可报告电量的配件。\n手写笔需 Android 12 及以上并已连接；蓝牙耳机需支持电量上报，并已在系统蓝牙中配对连接。"),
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
            contentDescription = ui("添加电量小组件 · 在桌面显示本机电量")
            background = Material3Tokens.ripple(Material3Tokens.SurfaceContainerHigh, dp(14))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_add_24)
                imageTintList = ColorStateList.valueOf(themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(22), dp(22)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(label(ui("添加电量小组件"), 13f, false, onSurface()))
                addView(label(ui("在桌面显示本机电量卡片，可拖动位置"), 10.5f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right_24)
                imageTintList = ColorStateList.valueOf(onSurfaceVariant())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(20), dp(20)))
            setOnClickListener { onAddDesktopWidget(DesktopWidgetType.Battery) }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })

        addView(actionRow(ui("Android 电池设置"), ui("打开系统的电池与省电设置")) {
            context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    private fun buildGamepadPage(parent: LinearLayout) = with(parent) {
                val devices = InputDevice.getDeviceIds()
            .map { deviceId -> InputDevice.getDevice(deviceId) }
            .filterNotNull()
            .sortedBy { it.name.lowercase() }
        if (devices.isEmpty()) {
            addView(infoRow(ui("输入设备"), ui("未检测到输入设备")))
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
        addView(infoRow(ui("按键测试"), ui("在桌面获得焦点后可直接使用键盘/手柄控制窗口；系统会把真实 KeyEvent 送入当前窗口")))
    }

    private fun buildWifiPage(parent: LinearLayout) = with(parent) {
        wifiConnections.observe()
        val details = wifiConnections.activeDetails()
        if (details?.type == "wired") {
            addView(sectionHeader(ui("有线连接")))
            addView(identityRow(details.interfaceName ?: ui("有线网络"), ui("已连接")))
        }
        addView(sectionHeader("Wi-Fi"))
        val manager = wifiConnections.manager
        if (manager == null) {
            addView(infoRow(ui("无线局域网"), ui("设备未提供 Wi-Fi 服务")))
        } else {
            val radio = DesktopRadioState.wifi(manager)
            addView(boundToggleRow("Wi-Fi", ui(radio.label), radio.checked == true) { toggle ->
                toggle.isEnabled = radio.checked != null
                toggle.setOnCheckedChangeListener { _, _ ->
                    toggle.isChecked = radio.checked == true
                    openWifiSettings(context, panel = true)
                }
            })
            if (radio.checked == true) {
                addView(identityRow(ui("当前网络"), wifiConnections.currentNetwork()))
                addView(sectionHeader(ui("附近网络")))
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    addView(radioPermissionRow(ui("授予位置权限"), ui("扫描附近的 Wi-Fi 网络需要位置权限。")) {
                        awaitingRadioPermission = true
                        (context as? Activity)?.requestPermissions(
                            arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), 4209,
                        )
                    })
                } else {
                    addView(nearbyWifiList(context, manager, wifiConnections, { state.surfaces }))
                    addView(actionRow(ui("刷新附近网络"), ui("系统可能限制扫描频率"), R.drawable.ic_refresh_24) {
                        val message = try {
                            if (manager.startScan()) ui("已请求扫描，收到结果后会更新列表。") else ui("系统暂未启动扫描，请稍后再试。")
                        } catch (_: SecurityException) { ui("系统拒绝扫描，请检查位置权限和位置服务。") }
                        DesktopFeedback.show(this@DesktopSettingsPanel, message)
                    })
                }
            }
            wifiConnections.notice?.let { addView(infoRow(ui("连接请求"), it)) }
            addView(sectionHeader(ui("其他设置")))
            addView(actionRow(ui("已保存的网络"), ui("在系统 Wi-Fi 设置中管理"), R.drawable.ic_save_24) {
                openWifiSettings(context)
            })
            addView(actionRow(ui("添加网络"), ui("按名称添加 Wi-Fi 或隐藏网络"), R.drawable.ic_add_24) {
                showNetworkEditor(context, wifiConnections)
            })
        }
        addView(actionRow(ui("系统网络设置"), ui("管理设备的网络与互联网连接"), R.drawable.ic_wifi_24) {
            openWifiSettings(context, allNetworks = true)
        })
        addView(sectionHeader(ui("连接信息")))
        for ((name, value) in networkFields(details)) {
            addView(infoRow(ui(name), if (name == "安全类型") ui(value) else value) { text ->
                text.maxLines = 1
                text.ellipsize = android.text.TextUtils.TruncateAt.END
                text.setOnClickListener {
                    text.maxLines = if (text.maxLines == 1) Int.MAX_VALUE else 1
                }
            })
        }
    }

    private fun offerRadioSettings(title: String, reason: String, settingsAction: String) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(title).setMessage(reason)
            .setNegativeButton(ui("取消"), null)
            .setPositiveButton(ui("打开系统设置")) { _, _ ->
                try {
                    context.startActivity(Intent(settingsAction))
                } catch (_: android.content.ActivityNotFoundException) {
                    DesktopFeedback.show(this, ui("此设备未提供对应的系统设置页面。"))
                }
            }.show()
    }

    private fun switchBluetoothPage(next: BluetoothPage) {
        if (bluetoothPage == next) return
        if (bluetoothPage == BluetoothPage.Overview) {
            bluetoothScroll = if (renderedCategory == Category.Bluetooth) renderedPage?.scrollY ?: 0 else 0
        }
        if (bluetoothPage == BluetoothPage.Pairing) {
            pendingScan = false
            discovery.leave()
        }
        bluetoothPage = next
    }

    private fun openBluetoothChild(next: BluetoothPage) {
        switchBluetoothPage(next)
        renderCategory(Category.Bluetooth, true)
        applyAdaptiveLayout()
    }

    private fun requestBluetoothPermission(scan: Boolean) {
        val activity = context as? Activity ?: return
        pendingBluetoothPermission = if (scan) 4210 else 4208
        val permissions = if (scan) discovery.permissions() else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
        activity.requestPermissions(permissions, pendingBluetoothPermission)
    }

    internal fun onBluetoothPermissionResult(code: Int) {
        if (code != pendingBluetoothPermission) return
        pendingBluetoothPermission = 0
        if (!isAttachedToWindow) return
        pendingScan = code == 4210 && discovery.permitted() && bluetoothPage == BluetoothPage.Pairing && isShown
        if (selectedCategory == Category.Bluetooth || selectedCategory == Category.Account) {
            renderCategory(selectedCategory, false)
        }
    }

    private fun bluetoothToggle(radio: DesktopRadioState): View {
        val hint = when (radio) {
            DesktopRadioState.On -> null
            DesktopRadioState.Off -> ui("开启蓝牙以连接设备")
            else -> ui(radio.label)
        }
        return boundToggleRow(ui("蓝牙"), hint, radio == DesktopRadioState.On) { toggle ->
            toggle.isEnabled = radio.checked != null || radio == DesktopRadioState.NearbyPermission
            toggle.setOnCheckedChangeListener { _, _ ->
                toggle.isChecked = radio == DesktopRadioState.On
                when (DesktopRadioState.bluetooth(context)) {
                    DesktopRadioState.NearbyPermission -> requestBluetoothPermission(false)
                    DesktopRadioState.Off -> try {
                        context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    } catch (_: android.content.ActivityNotFoundException) {
                        openSystemBluetooth()
                    } catch (_: SecurityException) {
                        openSystemBluetooth()
                    }
                    else -> openSystemBluetooth()
                }
            }
        }
    }

    private fun buildBluetoothPage(parent: LinearLayout) = with(parent) {
        val radio = DesktopRadioState.bluetooth(context)
        val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        if (this@DesktopSettingsPanel.isAttachedToWindow) observeBluetooth()
        val leaf = bluetoothPage
        if (leaf == BluetoothPage.Pairing) addView(sectionHeader(ui("附近蓝牙设备")))
        if (leaf == BluetoothPage.Overview) {
            addView(bluetoothToggle(radio))
            addView(sectionHeader(ui("已配对设备")))
        }
        if (radio == DesktopRadioState.NearbyPermission) {
            val pairing = leaf == BluetoothPage.Pairing
            addView(radioPermissionRow(ui("授予附近设备权限"),
                if (pairing) ui("搜索并配对蓝牙设备需要附近设备权限。") else ui("读取已配对的蓝牙设备需要附近设备权限。")) {
                requestBluetoothPermission(pairing)
            })
        } else if (radio != DesktopRadioState.On || adapter == null) {
            addView(actionRow(ui("蓝牙状态"), ui(radio.label), R.drawable.ic_bluetooth_24) { openSystemBluetooth() })
        } else {
            try {
                when (leaf) {
                    BluetoothPage.Overview -> {
                        val saved = adapter.bondedDevices.orEmpty().sortedBy { it.name ?: it.address }
                        if (saved.isEmpty()) addView(infoRow(ui("已配对设备"), ui("没有已配对设备")))
                        for (device in saved) {
                            val name = device.name ?: ui("蓝牙设备")
                            val address = device.address
                            val connection = bluetoothConnection?.takeIf { it.address == address }
                            addView(actionRow(name, connection?.observed ?: connection?.request ?: address,
                                R.drawable.ic_bluetooth_24) {
                                openBluetoothChild(BluetoothPage.Saved(name, address))
                            })
                        }
                    }
                    BluetoothPage.Pairing -> buildNearbyDevices(this, adapter)
                    is BluetoothPage.Saved -> {
                        val saved = adapter.bondedDevices.orEmpty().firstOrNull { it.address == leaf.address }
                        addView(sectionHeader(ui("连接")))
                        val status = bluetoothConnection?.takeIf { it.address == leaf.address }
                        if (saved == null) addView(infoRow(ui("配对状态"), ui("设备不在已配对列表中")))
                        else addView(actionRow(ui("连接"), status?.request ?: ui("请求连接已配对设备"), R.drawable.ic_bluetooth_24) {
                            connectBondedBluetooth(leaf.name, leaf.address)
                        }.apply { isEnabled = status?.waiting != true })
                        status?.observed?.let { addView(infoRow(ui("系统反馈"), it)) }
                        addView(sectionHeader(ui("设备信息")))
                        addView(infoRow(ui("地址"), leaf.address))
                        addView(infoRow(ui("蓝牙适配器"), adapter.name ?: ui("本机")))
                    }
                }
            } catch (_: SecurityException) {
                addView(infoRow(ui("蓝牙设备"), ui("系统拒绝读取设备信息，请检查附近设备权限")))
            }
        }
        if (leaf == BluetoothPage.Overview) {
            addView(actionRow(ui("配对新设备"), ui("搜索并配对附近的蓝牙设备"), R.drawable.ic_add_24) {
                pendingScan = true
                openBluetoothChild(BluetoothPage.Pairing)
            })
            addView(sectionHeader(ui("蓝牙适配器")))
            addView(infoRow(ui("本机蓝牙"), ui(radio.label)))
            addView(sectionHeader(ui("高级设置")))
        }
        addView(actionRow(ui("系统蓝牙设置"), ui("在系统中管理可发现性、断开连接或取消配对")) { openSystemBluetooth() })
    }

    private fun openSystemBluetooth() {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun buildNearbyDevices(parent: LinearLayout, adapter: BluetoothAdapter) = with(parent) {
        if (!discovery.permitted()) {
            addView(radioPermissionRow(ui("授予搜索权限"), ui("搜索附近蓝牙设备需要系统授权。")) {
                requestBluetoothPermission(true)
            })
            return@with
        }
        if (pendingScan && this@DesktopSettingsPanel.isShown) {
            pendingScan = false
            discovery.start(adapter)
        }
        if (discovery.scanning) {
            addView(com.google.android.material.progressindicator.LinearProgressIndicator(context).apply {
                isIndeterminate = true
                contentDescription = ui("正在搜索附近设备")
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(actionRow(if (discovery.scanning) ui("停止搜索") else ui("搜索附近蓝牙设备"),
            discovery.message, R.drawable.ic_bluetooth_24) {
            if (discovery.scanning) discovery.stop() else pendingScan = true
            renderCategory(Category.Bluetooth, false)
        })
        for (device in discovery.devices.sortedBy { it.name ?: it.address }) {
            val pairing = device.bondState == android.bluetooth.BluetoothDevice.BOND_BONDING
            addView(actionRow(device.name ?: ui("未知设备"), if (pairing) ui("正在配对…") else device.address,
                R.drawable.ic_bluetooth_24) {
                discovery.beginPairing(device)
                renderCategory(Category.Bluetooth, false)
            }.apply { isEnabled = !pairing })
        }
    }

    private fun connectBondedBluetooth(name: String, address: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            renderCategory(selectedCategory, false)
            requestBluetoothPermission(false)
            return
        }
        if (bluetoothConnection?.let { it.address == address && it.waiting } == true) return
        observeBluetooth()
        val selection = BluetoothConnection(address, name)
        bluetoothConnection = selection
        renderCategory(selectedCategory, false)
        CoreIoDispatcher.execute {
            val result = try { PrivilegedCoreClient(context.applicationContext).connectBondedBluetooth(address) }
                catch (error: Exception) { PrivilegedCoreClient.Result(false, ui("无法访问已授权的 CORE（%s）").format(error.javaClass.simpleName)) }
            post {
                if (bluetoothConnection !== selection) return@post
                selection.waiting = false
                selection.request = result.response
                if (isAttachedToWindow && (selectedCategory == Category.Bluetooth || selectedCategory == Category.Account)) {
                    renderCategory(selectedCategory, false)
                    if (!result.success) offerRadioSettings(ui("连接 %s").format(name), result.response, Settings.ACTION_BLUETOOTH_SETTINGS)
                }
            }
        }
    }


    private fun observeBluetooth() {
        if (bluetoothReceiverRegistered) return
        val filter = IntentFilter(android.bluetooth.BluetoothDevice.ACTION_FOUND).apply {
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(context, bluetoothReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        bluetoothReceiverRegistered = true
    }
    private val overviewDisplays by lazy { OverviewDisplays(context) }

    private fun addOverviewPaper(parent: LinearLayout) = with(parent) {
        val paper = state.overviewPaper
        val defaults = OverviewPaper()
        fun change(rebuild: Boolean = false, action: OverviewPaper.() -> OverviewPaper) {
            update { copy(overviewPaper = overviewPaper.action()) }
            if (rebuild) renderCategory(Category.Window, animate = false)
        }
        addView(toggleRow(ui("概览壁纸"), ui("在工作区概览中显示独立的壁纸层"), paper.enabled, defaults.enabled) {
            change(true) { copy(enabled = it) }
        })
        if (!paper.enabled) return@with
        addView(toggleRow(ui("跟随桌面壁纸"), ui("同步桌面图片、轮换、视频和网页。动态壁纸沿用桌面缩放。"), paper.follow, defaults.follow) {
            change(true) { copy(follow = it) }
        })
        addView(toggleRow(ui("按显示器设置概览壁纸"), ui("独立选择图片和缩放。镜像输出沿用主画面。"), paper.perDisplay, false) {
            change(true) { copy(perDisplay = it) }
        })
        val key = if (paper.perDisplay) overviewDisplays.editing else ""
        val selected = paper.resolve(key, state.wallpaperUris)
        if (paper.perDisplay) {
            val picker = choiceRow(ui("配置显示器"), overviewDisplays.choices(paper), key, overviewDisplays::label) {
                overviewDisplays.editing = it
                renderCategory(Category.Window, false)
            }
            overviewDisplays.observe(picker) {
                if (selectedCategory == Category.Window) renderCategory(Category.Window, false)
            }
            addView(picker)
            if (key in paper.screens) addView(actionRow(ui("恢复全局壁纸和缩放"), overviewDisplays.label(key)) {
                change(true) { copy(screens = screens - key) }
            })
        }
        if (!paper.follow) {
            val images = wallpaperCandidateIds().filter { WallpaperSourceKind.of(it) == WallpaperSourceKind.Image }
            addView(wallpaperSelectionStrip(ui("概览背景图片"), setOfNotNull(selected.source), false, candidates = images) { id ->
                change(true) { choose(key, image = id) }
            })
            addView(actionRow(ui("管理壁纸图片"), ui("在壁纸设置中添加本地图片")) { openPage(Category.Wallpaper.name) })
        }
        effectRows("概览壁纸转场", paper.effect, ::preferenceRow, ::resetControl) { next ->
            change { copy(effect = next) }
        }
        addView(actionRow(ui("共用转场参数"), ui("在壁纸页调整时长、缓动曲线和随机候选"), R.drawable.ic_tune_24) {
            openPage(Category.Wallpaper.name, "壁纸转场")
        })
        addView(choiceRow(ui("概览壁纸缩放"), WallpaperScaleMode.ordered, selected.scale ?: paper.scale,
            ::wallpaperScaleModeLabel, defaults.scale.takeIf { key.isEmpty() }) {
            change(key.isNotEmpty()) { choose(key, mode = it) }
        })
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            addView(sliderRow(ui("概览壁纸模糊"), paper.blur, 0, 100, "%", defaults.blur) {
                change { copy(blur = it) }
            })
        }
        addView(sliderRow(ui("概览壁纸调暗"), paper.dim, 0, 100, "%", defaults.dim) { change { copy(dim = it) } })
        addView(sliderRow(ui("概览壁纸饱和度"), paper.saturation, 0, 200, "%", defaults.saturation) {
            change { copy(saturation = it) }
        })
        addView(sliderRow(ui("概览壁纸对比度"), paper.contrast, 50, 200, "%", defaults.contrast) {
            change { copy(contrast = it) }
        })
    }

    private fun buildWindowSettings(parent: LinearLayout) = with(parent) {
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(sectionHeader(ui("niri 工作区")))
            onManageWorkspaces?.let { manage ->
                addView(actionRow(ui("管理工作区"), ui("命名、保留空工作区或调整顺序"), R.drawable.ic_edit_24, manage))
            }
            addView(toggleRow(ui("多指手势"), ui("三指左右切换列，上下切换工作区。四指上滑打开概览。"), state.workspaceGestures, default = DesktopCustomization.Default.workspaceGestures) {
                update { copy(workspaceGestures = it) }
            })
            addView(toggleRow(ui("移动后切换工作区"), ui("移动窗口或整列时跟随到目标工作区。关闭后留在当前工作区。"),
                state.followWorkspaceMove, default = DesktopCustomization.Default.followWorkspaceMove) {
                update { copy(followWorkspaceMove = it) }
            })
            addView(toggleRow(ui("顶部保留空工作区"), ui("首个工作区上方也保留一个空位。全部清空时只留一个工作区。"),
                state.workspaceAboveFirst, false) { enabled ->
                update { copy(workspaceAboveFirst = enabled) }
            })
            addView(toggleRow(ui("再按编号返回上次工作区"), ui("再次按当前工作区的数字快捷键，在最近两个工作区之间切换。"),
                state.workspaceAutoReturn, false) { enabled ->
                update { copy(workspaceAutoReturn = enabled) }
            })
            addOverviewPaper(this)
            addView(sectionHeader(ui("热角")))
            addCornerActions(this)
            addView(actionRow(ui("窗口与工作区快捷键"), ui("查看或更改移列、合并、标签和工作区操作")) {
                openPage(Category.Shortcuts.name)
            })
            addColumnSettings(this, state.columnLayout, state.tabStyle)
            addView(sectionHeader(ui("布局与动画")))
        }
        addView(choiceRow(ui("窗口管理方式"), DesktopWindowMode.entries, state.windowMode, ::windowModeLabel, default = DesktopCustomization.Default.windowMode) {
            update { copy(windowMode = it) }
        })
        addView(choiceRow(ui("窗口弹出动画"), DesktopWindowTransitionStyle.entries, state.windowOpenAnimation, ::windowTransitionLabel, default = DesktopCustomization.Default.windowOpenAnimation) {
            update { copy(windowOpenAnimation = it) }
        })
        addView(choiceRow(ui("窗口关闭动画"), DesktopWindowTransitionStyle.entries, state.windowCloseAnimation, ::windowTransitionLabel, default = DesktopCustomization.Default.windowCloseAnimation) {
            update { copy(windowCloseAnimation = it) }
        })
        addView(choiceRow(ui("Dock / 运行栏恢复动画"), DesktopWindowRestoreStyle.entries, state.windowRestoreAnimation, ::windowRestoreLabel, default = DesktopCustomization.Default.windowRestoreAnimation) {
            update { copy(windowRestoreAnimation = it) }
        })
        if (state.displayMode == DesktopDisplayMode.Desktop) {
            addView(infoRow(ui("应用窗口顶栏"), ui("桌面模式使用标准标题栏，提供最小化、最大化和关闭按钮")))
        } else {
            addView(choiceRow(ui("应用窗口顶栏"), DesktopWindowChromeStyle.entries, state.windowChromeStyle, ::windowChromeStyleLabel, default = DesktopCustomization.Default.windowChromeStyle) {
                update { copy(windowChromeStyle = it) }
            })
        }
        addView(sliderRow(ui("标题栏高度"), state.windowTitleBarHeightDp, 32, 72, " dp", default = DesktopCustomization.Default.windowTitleBarHeightDp) { update { copy(windowTitleBarHeightDp = it) } }.apply {
            visibility = if (state.displayMode == DesktopDisplayMode.Desktop || state.windowChromeStyle == DesktopWindowChromeStyle.TitleBar) View.VISIBLE else View.GONE
        })
        val titleBlurRadiusRow = sliderRow(ui("标题栏模糊半径"), state.windowTitleBarBlurRadiusDp, 4, 32, " dp", default = DesktopCustomization.Default.windowTitleBarBlurRadiusDp) {
            update { copy(windowTitleBarBlurRadiusDp = it) }
        }.apply { visibility = if (state.windowTitleBarBlurEnabled) View.VISIBLE else View.GONE }
        addView(toggleRow(ui("应用窗口标题栏高斯模糊"), ui("模糊标题栏下方靠近上沿的窗口内容"), state.windowTitleBarBlurEnabled, default = DesktopCustomization.Default.windowTitleBarBlurEnabled) { enabled ->
            update { copy(windowTitleBarBlurEnabled = enabled) }
            animateSettingsRowVisibility(titleBlurRadiusRow, enabled)
        })
        addView(titleBlurRadiusRow)
        addView(toggleRow(ui("应用窗口标题栏倒影"), ui("将标题栏下方的窗口内容上下翻转后显示在标题栏"), state.windowTitleBarReflectionEnabled, default = DesktopCustomization.Default.windowTitleBarReflectionEnabled) {
            update { copy(windowTitleBarReflectionEnabled = it) }
        })
        addView(infoRow(ui("窗口资源策略"), ui("限帧作用于托管的 Android / Windows 窗口；最小化释放编码器仅作用于 Android 托管应用。")))
        addView(sliderRow(ui("托管窗口失焦帧率（5–60）"), state.unfocusedWindowFps, 5, 60, " fps", default = DesktopCustomization.Default.unfocusedWindowFps) { update { copy(unfocusedWindowFps = it) } })
        addView(sliderRow(ui("失焦多久后限帧（0–180）"), state.unfocusedWindowDelaySeconds, 0, 180, ui(" 秒"), default = DesktopCustomization.Default.unfocusedWindowDelaySeconds) { update { copy(unfocusedWindowDelaySeconds = it) } })
        addView(sliderRow(ui("最小化后释放编码器（0–60）"), state.minimizedWindowReleaseSeconds, 0, 60, ui(" 秒"), default = DesktopCustomization.Default.minimizedWindowReleaseSeconds) { update { copy(minimizedWindowReleaseSeconds = it) } })
        addView(infoRow(ui("独立窗口"), windowRouteUserSummary()))
        addView(choiceRow(ui("特权通道"), DesktopPrivilegeChannel.entries, state.privilegeChannel, ::privilegeChannelLabel, default = DesktopCustomization.Default.privilegeChannel) {
            update { copy(privilegeChannel = it) }
        })
        addView(infoRow(ui("授权说明"), privilegeChannelUserSummary(state.privilegeChannel)))
        addView(actionRow(ui("授予 Root 并连接核心"), ui("在设备的 Root 管理器中授权后，应用可自动恢复窗口核心")) {
            RootCoreBridge.requestAuthorization(context) { result ->
                if (!isAttachedToWindow) return@requestAuthorization
                DesktopFeedback.show(this@DesktopSettingsPanel, result.message, longDuration = true)
                if (result.coreStarted) update { copy(privilegeChannel = DesktopPrivilegeChannel.Root) }
                renderCategory(Category.Window, animate = false)
            }
        })
        if (RootCoreBridge.isAuthorized(context)) {
            addView(actionRow(ui("停止自动使用 Root"), ui("下次需要 Root 时必须重新点击授权")) {
                RootCoreBridge.revokeAuthorization(context)
                if (state.privilegeChannel == DesktopPrivilegeChannel.Root) update { copy(privilegeChannel = DesktopPrivilegeChannel.Auto) }
                renderCategory(Category.Window, animate = false)
            })
        }
        val bindings = shortcutStore.load()
        fun keys(action: DesktopShortcutAction) = bindings.getValue(action).displayLabel(state.superKeyStyle)
        addView(infoRow(ui("窗口快捷键"), listOf(
            DesktopShortcutAction.FocusPrevious, DesktopShortcutAction.FocusNext,
            DesktopShortcutAction.MovePrevious, DesktopShortcutAction.MoveNext,
            DesktopShortcutAction.ToggleFloating, DesktopShortcutAction.SwitchFloatingTilingFocus,
            DesktopShortcutAction.ToggleFullscreen, DesktopShortcutAction.CloseWindow,
        ).joinToString(" · ") { "${keys(it)} ${context.getString(it.titleRes)}" }))
        val expand = keys(DesktopShortcutAction.ExpandColumn)
        val edges = keys(DesktopShortcutAction.MaximizeEdges)
        addView(actionRow(ui("列宽与窗口边缘"),
            ui("%s 将空余宽度分给当前列，%s 将窗口铺到工作区边缘。点按修改快捷键。").format(expand, edges),
            R.drawable.ic_keyboard_24) { openPage("Shortcuts") })
        addView(infoRow(ui("最小化"), ui("%s 最小化当前窗口").format(keys(DesktopShortcutAction.MinimizeWindow))))
        addView(infoRow(ui("自由窗口"), if (state.displayMode == DesktopDisplayMode.Android) {
            ui("移动模式中的自有应用全屏打开。")
        } else {
            ui("窗口保持独立大小与位置，标题栏可拖动；桌面模式通过全屏或布局改变尺寸；平铺和浮动窗口均可点击置顶，弹窗保持在上层")
        }))
    }

    private fun buildMobileAppsSettings(parent: LinearLayout) = with(parent) {
        addView(infoRow(ui("默认应用"), ui("hegimi 和设置始终显示；开启其他应用后可在抽屉中打开或添加到桌面。")))
        mobileBuiltinApps().filterNot {
            it.packageName == "io.github.androiddesktop.internal.settings" ||
                it.packageName == "io.github.androiddesktop.internal.nekoagent"
        }.forEach { app ->
            val visible = mobileVisibility.isVisible(app.packageName)
            addView(toggleRow(app.label, app.description, visible) { enabled ->
                mobileVisibility.setVisible(app.packageName, enabled)
                onMobileBuiltinVisibilityChanged()
                renderCategory(Category.MobileApps, animate = false)
            })
            if (visible) addView(actionRow(ui("添加 ") + app.label + ui(" 到桌面"), "") { onAddMobileBuiltin(app) })
        }
    }

    private fun buildLauncherSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow(ui("材质"), DesktopSurfaceStyle.entries, state.launcherSurfaceStyle, ::surfaceLabel, default = DesktopCustomization.Default.launcherSurfaceStyle) { style ->
            update { copy(launcherSurfaceStyle = style) }
            renderCategory(Category.Launcher, animate = false)
        })
        addView(choiceRow(ui("显示方式"), DesktopLauncherPresentation.entries, state.launcherPresentation, ::launcherPresentationLabel, default = DesktopCustomization.Default.launcherPresentation) {
            update { copy(launcherPresentation = it) }
        })
        addView(choiceRow(ui("排列方式"), DesktopLauncherLayoutMode.entries, state.launcherLayoutMode, ::launcherLayoutLabel, default = DesktopCustomization.Default.launcherLayoutMode) {
            update { copy(launcherLayoutMode = it) }
        })
        val blurRadiusRow = sliderRow(ui("模糊半径"), state.launcherBlurRadiusDp, 8, 40, " dp", default = DesktopCustomization.Default.launcherBlurRadiusDp) { update { copy(launcherBlurRadiusDp = it) } }.apply {
            visibility = if (state.launcherSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.launcherSurfaceStyle == DesktopSurfaceStyle.Acrylic) View.VISIBLE else View.GONE
        }
        addView(blurRadiusRow)
        addView(sliderRow(ui("每行图标"), state.launcherColumns, 3, 12, "", default = DesktopCustomization.Default.launcherColumns) { update { copy(launcherColumns = it) } })
        addView(sliderRow(ui("每页行数"), state.launcherRows, 2, 8, "", default = DesktopCustomization.Default.launcherRows) { update { copy(launcherRows = it) } })
        addView(sliderRow(ui("图标大小"), state.launcherIconSizeDp, 40, 124, " dp", default = DesktopCustomization.Default.launcherIconSizeDp) { update { copy(launcherIconSizeDp = it) } })
        addView(toggleRow(ui("显示名称"), ui("关闭后启动台只显示应用图标"), state.launcherShowLabels, default = DesktopCustomization.Default.launcherShowLabels) { update { copy(launcherShowLabels = it) } })
        addView(infoRow(ui("默认分页"), "${state.launcherColumns} × ${state.launcherRows} = ${state.launcherColumns * state.launcherRows}" + ui(" 个应用/页；左右滑动换页")))
    }

    /** 移动模式桌面网格：与启动台网格互相独立，改动后桌面图标立即重新排布。 */
    private fun buildDesktopGridSettings(parent: LinearLayout) = with(parent) {
        addView(sliderRow(ui("桌面每行图标"), state.desktopColumns, 3, 24, ui(" 个"), default = DesktopCustomization.Default.desktopColumns) { update { copy(desktopColumns = it) } })
        addView(sliderRow(ui("桌面每屏行数"), state.desktopRows, 3, 24, ui(" 行"), default = DesktopCustomization.Default.desktopRows) { update { copy(desktopRows = it) } })
        addView(infoRow(ui("桌面网格"), "${state.desktopColumns} × ${state.desktopRows} = ${state.desktopColumns * state.desktopRows}" + ui(" 个图标/屏；改动后自动重排")))
    }
        private fun customMonetPalette(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        val side = dp(20)
        setPadding(side, dp(10), side, dp(12))
        addView(label(ui("自定义 Material 种子色"), 12f, true, onSurfaceVariant()))
        addView(label(ui("选择一个种子色后，由 Material 3 自动生成 Primary、Container 与 Surface 全层级色阶。"), 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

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
                // 52dp 种子色块：圆角取高度一半，呈现正圆色片而不是小圆角方块。
                cornerRadius = dp(26)
                backgroundTintList = ColorStateList.valueOf(seed)
                strokeWidth = if (selected) dp(3) else dp(1)
                strokeColor = ColorStateList.valueOf(if (selected) onSurface() else Material3Tokens.OutlineVariant)
                setTextColor(if (ColorUtils.calculateLuminance(seed) > 0.45) Color.BLACK else Color.WHITE)
                contentDescription = ui("选择 Material 种子色 %s").format(formatSeed(seed))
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

        val field = MaterialSurfaceControls.inputField(
            context = context,
            hint = ui("自定义 HEX 种子色（#RRGGBB）"),
            contentDescription = ui("自定义 Material 种子色"),
            singleLine = true,
            inset = true,
        )
        val input = field.editText as TextInputEditText
        input.setText(formatSeed(state.customColorSeedArgb))
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        addView(DesktopCapsuleControls.capsuleButton(
            context = context,
            iconRes = R.drawable.ic_save_24,
            description = ui("应用种子色"),
            heightPx = dp(48),
            contentColor = onSurfaceVariant(),
            widthRatio = 1f,
            filled = false,
        ) {
            run {
                val parsed = parseSeed(input.text?.toString().orEmpty())
                if (parsed == null) {
                    field.error = ui("请输入 #RRGGBB 格式颜色")
                } else {
                    field.error = null
                    update { copy(colorSource = DesktopColorSource.Custom, customColorSeedArgb = parsed) }
                }
            }
        }, LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.END; topMargin = dp(8) })
    }

    private fun materialColorHierarchyPreview(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        val side = dp(20)
        setPadding(side, dp(10), side, dp(12))
        addView(label(ui("Material 3 层级预览"), 12f, true, onSurfaceVariant()))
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
        val side = dp(20)
        setPadding(side, dp(10), side, dp(12))
        addView(label(ui("网络图片 / 图片 API"), 12f, true, onSurfaceVariant()))
        val field = MaterialSurfaceControls.inputField(
            context = context,
            hint = "https://…",
            contentDescription = ui("网络壁纸 URL"),
            singleLine = true,
            inset = true,
        )
        val input = field.editText as TextInputEditText
        input.setText(state.wallpaperUrl)
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(DesktopCapsuleControls.capsuleButton(
            context = context,
            iconRes = R.drawable.ic_save_24,
            description = ui("应用网络壁纸"),
            heightPx = dp(48),
            contentColor = onSurfaceVariant(),
            widthRatio = 1f,
            filled = false,
        ) {
            run {
                val url = input.text?.toString()?.trim().orEmpty()
                update { copy(wallpaperMode = DesktopWallpaperMode.Remote, wallpaperUrl = url) }
            }
        }, LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.END; topMargin = dp(8) })
    }

        private fun buildRemoteSettings(parent: LinearLayout) = with(parent) {
        val code = RemoteDesktopGateway.currentPairingCode()
        addView(infoRow(ui("6 位配对码"), code))
        addView(infoRow(ui("连接方式"), ui("Androiddesktop 启动即自动广播；桌面控制端会自动搜索局域网 / Bluetooth PAN 中的设备")))
        addView(infoRow(ui("永久配对"), ui("首次输入 6 位码后签发独立长期凭据；后续自动认证，不再重复输入配对码")))
        addView(infoRow(ui("已配对控制端"), ui("%d 台").format(RemoteDesktopGateway.pairedClientCount())))
        addView(infoRow(ui("设备 ID"), RemoteDesktopGateway.stableDeviceId().ifBlank { ui("服务初始化中") }))
    }

    private fun buildDockPage(parent: LinearLayout) = with(parent) {
        addView(toggleRow(ui("智能隐藏 Dock"), ui("窗口工作时减少 Dock 遮挡"), state.autoHideDock, default = DesktopCustomization.Default.autoHideDock) { update { copy(autoHideDock = it) } })
        buildDockSettings(this)
    }

    private fun buildDockSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow(ui("材质"), DesktopSurfaceStyle.entries, state.dockSurfaceStyle, ::surfaceLabel, default = DesktopCustomization.Default.dockSurfaceStyle) { style ->
            update { copy(dockSurfaceStyle = style) }
            renderCategory(Category.Dock, animate = false)
        })
        addView(choiceRow(ui("方向"), DesktopBarDirection.entries, state.dockDirection, ::directionLabel, default = DesktopCustomization.Default.dockDirection) { update { copy(dockDirection = it) } })
        addView(sliderRow(ui("大小"), state.dockSizePercent, 70, 150, "%", default = DesktopCustomization.Default.dockSizePercent) { update { copy(dockSizePercent = it) } })
        val opacityRow = sliderRow(ui("透明度"), state.dockOpacityPercent, 12, 100, "%", default = DesktopCustomization.Default.dockOpacityPercent) { update { copy(dockOpacityPercent = it) } }.apply {
            visibility = if (state.dockSurfaceStyle == DesktopSurfaceStyle.Solid) View.GONE else View.VISIBLE
        }
        addView(opacityRow)
        addView(sliderRow(ui("模糊半径"), state.dockBlurRadiusDp, 4, 40, " dp", default = DesktopCustomization.Default.dockBlurRadiusDp) { update { copy(dockBlurRadiusDp = it) } }.apply {
            visibility = if (state.dockSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.dockSurfaceStyle == DesktopSurfaceStyle.Acrylic) View.VISIBLE else View.GONE
        })
        addView(sliderRow(ui("偏移距离"), state.dockOffsetDp, 0, 48, " dp", default = DesktopCustomization.Default.dockOffsetDp) { update { copy(dockOffsetDp = it) } })
        addView(choiceRow(ui("鼠标聚焦预设"), DesktopDockHoverStyle.entries, state.dockHoverStyle, ::dockHoverStyleLabel, default = DesktopCustomization.Default.dockHoverStyle) { update { copy(dockHoverStyle = it) } })
        addView(sliderRow(ui("聚焦最大缩放"), state.dockHoverScalePercent, 100, 240, "%", default = DesktopCustomization.Default.dockHoverScalePercent) { update { copy(dockHoverScalePercent = it) } })
        addView(sliderRow(ui("聚焦影响半径"), state.dockHoverRadiusPercent, 100, 500, ui("% 图标间距"), default = DesktopCustomization.Default.dockHoverRadiusPercent) { update { copy(dockHoverRadiusPercent = it) } })
        addView(sliderRow(ui("聚焦抬升"), state.dockHoverLiftPercent, 0, 60, ui("% 图标间距"), default = DesktopCustomization.Default.dockHoverLiftPercent) { update { copy(dockHoverLiftPercent = it) } })
        addView(sliderRow(ui("光照强度"), state.dockHoverGlowPercent, 0, 100, "%", default = DesktopCustomization.Default.dockHoverGlowPercent) { update { copy(dockHoverGlowPercent = it) } })
        addView(sliderRow(ui("跟手动画"), state.dockHoverAnimationMs, 0, 240, " ms", default = DesktopCustomization.Default.dockHoverAnimationMs) { update { copy(dockHoverAnimationMs = it) } })
        addView(sliderRow(ui("分割线粗细"), state.dockSeparatorThicknessDp, 1, 4, " dp", default = DesktopCustomization.Default.dockSeparatorThicknessDp) { update { copy(dockSeparatorThicknessDp = it) } })
        addView(sliderRow(ui("分割线长度"), state.dockSeparatorLengthPercent, 30, 100, "%", default = DesktopCustomization.Default.dockSeparatorLengthPercent) { update { copy(dockSeparatorLengthPercent = it) } })
        addView(sliderRow(ui("分割线透明度"), state.dockSeparatorOpacityPercent, 0, 100, "%", default = DesktopCustomization.Default.dockSeparatorOpacityPercent) { update { copy(dockSeparatorOpacityPercent = it) } })
        addView(sliderRow(ui("分割线间距"), state.dockSeparatorMarginDp, 0, 24, " dp", default = DesktopCustomization.Default.dockSeparatorMarginDp) { update { copy(dockSeparatorMarginDp = it) } })
        addView(infoRow(ui("排列规则"), ui("固定应用、运行区与最小化窗口按组排列；鼠标聚焦时由 Rust 累计让位，图标不会互相覆盖")))
        addView(infoRow(ui("运行区规则"), ui("所有运行中的应用都会显示；已固定应用只在固定区显示一次")))

        addView(sectionHeader(ui("图标")))
        addView(sliderRow(ui("图标默认大小"), state.dockIconSizeDp, 24, 96, " dp", default = DesktopCustomization.Default.dockIconSizeDp) { update { copy(dockIconSizeDp = it) } })
        addView(choiceRow(ui("图标效果（放大和光效）"), DesktopDockHoverStyle.entries, state.dockHoverStyle, ::dockHoverStyleLabel, default = DesktopCustomization.Default.dockHoverStyle) { update { copy(dockHoverStyle = it) } })
        addView(sliderRow(ui("图标缩放后大小"), state.dockIconScaledSizeDp, 48, 180, " dp", default = DesktopCustomization.Default.dockIconScaledSizeDp) { update { copy(dockIconScaledSizeDp = it) } })
        addView(sliderRow(ui("图标光照强度"), state.dockIconGlowPercent, 0, 100, "%", default = DesktopCustomization.Default.dockIconGlowPercent) { update { copy(dockIconGlowPercent = it) } })
        addView(sliderRow(ui("图标背景光照强度"), state.dockIconBackgroundGlowPercent, 0, 100, "%", default = DesktopCustomization.Default.dockIconBackgroundGlowPercent) { update { copy(dockIconBackgroundGlowPercent = it) } })
        addView(sliderRow(ui("图标背景光照颜色 R"), (state.dockIconBackgroundGlowColorRgb shr 16) and 0xFF, 0, 255, "") { update { copy(dockIconBackgroundGlowColorRgb = (dockIconBackgroundGlowColorRgb and 0x00FFFF) or (it shl 16)) } })
        addView(sliderRow(ui("图标背景光照颜色 G"), (state.dockIconBackgroundGlowColorRgb shr 8) and 0xFF, 0, 255, "") { update { copy(dockIconBackgroundGlowColorRgb = (dockIconBackgroundGlowColorRgb and 0xFF00FF) or (it shl 8)) } })
        addView(sliderRow(ui("图标背景光照颜色 B"), state.dockIconBackgroundGlowColorRgb and 0xFF, 0, 255, "") { update { copy(dockIconBackgroundGlowColorRgb = (dockIconBackgroundGlowColorRgb and 0xFFFF00) or it) } })
        addView(infoRow(ui("当前光照颜色"), "#%06X".format(Locale.US, state.dockIconBackgroundGlowColorRgb and 0xFFFFFF)))
        addView(sliderRow(ui("图标之间距离大小"), state.dockIconSpacingDp, 0, 48, " dp", default = DesktopCustomization.Default.dockIconSpacingDp) { update { copy(dockIconSpacingDp = it) } })
        addView(sliderRow(ui("图标倒影强度"), state.dockReflectionPercent, 0, 90, "%", default = DesktopCustomization.Default.dockReflectionPercent) { update { copy(dockReflectionPercent = it) } })
        addView(sliderRow(ui("图标倒影间距"), state.dockReflectionGapDp, 0, 12, " dp", default = DesktopCustomization.Default.dockReflectionGapDp) { update { copy(dockReflectionGapDp = it) } })

        addView(sectionHeader(ui("Dock 位置与沉浸")))
        addView(sliderRow(ui("Dock 距离屏幕边缘大小"), state.dockEdgeMarginDp, 0, 120, " dp", default = DesktopCustomization.Default.dockEdgeMarginDp) { update { copy(dockEdgeMarginDp = it) } })
        addView(toggleRow(ui("Dock 空闲时使用沉浸模式"), ui("空闲时淡出 Dock，鼠标移回边缘恢复"), state.autoHideDock, default = DesktopCustomization.Default.autoHideDock) { update { copy(autoHideDock = it) } })
        addView(sliderRow(ui("沉浸模式延迟显示时间"), state.dockIdleDelayMs, 0, 8000, " ms", default = DesktopCustomization.Default.dockIdleDelayMs) { update { copy(dockIdleDelayMs = it) } })
        addView(infoRow(ui("Dock 所在屏幕位置"), directionLabel(state.dockDirection) + ui("（由上方「方向」设置控制）")))

        addView(sectionHeader(ui("最小化窗口")))
        addView(toggleRow(ui("开启最小化窗口到 Dock"), ui("最小化后收进 Dock，黑线右侧显示窗口预览"), state.dockMinimizeToDock, default = DesktopCustomization.Default.dockMinimizeToDock) { update { copy(dockMinimizeToDock = it) } })
        addView(toggleRow(ui("关闭窗口最小化动画"), ui("开启后直接隐藏，不播放收拢动画"), !state.dockMinimizeAnimationEnabled) { update { copy(dockMinimizeAnimationEnabled = !it) } })
        addView(toggleRow(ui("按住 Shift 键减慢最小化动画"), ui("按住 Shift 时动画时长放慢到三分之一"), state.dockMinimizeShiftSlow, default = DesktopCustomization.Default.dockMinimizeShiftSlow) { update { copy(dockMinimizeShiftSlow = it) } })
        addView(toggleRow(ui("将窗口最小化至应用程序图标"), ui("开启后最小化目标对齐应用图标而不是预览条"), state.dockMinimizeToAppIcon, default = DesktopCustomization.Default.dockMinimizeToAppIcon) { update { copy(dockMinimizeToAppIcon = it) } })
        addView(toggleRow(ui("定时刷新后台预览"), ui("悬停后台内置窗口的 Dock 图标时，持续更新预览画面"), state.dockMinimizeLiveRefresh, default = DesktopCustomization.Default.dockMinimizeLiveRefresh) { update { copy(dockMinimizeLiveRefresh = it) } })
        addView(sliderRow(ui("最小化窗口图标位置（右侧偏移）"), state.dockMinimizeIconOffsetDp, 0, 320, " dp", default = DesktopCustomization.Default.dockMinimizeIconOffsetDp) { update { copy(dockMinimizeIconOffsetDp = it) } })
        addView(choiceRow(ui("最小化窗口使用特效"), DesktopDockMinimizeEffect.entries, state.dockMinimizeEffect, ::dockMinimizeEffectLabel, default = DesktopCustomization.Default.dockMinimizeEffect) { update { copy(dockMinimizeEffect = it) } })
        addView(sliderRow(ui("最小化窗口动画速度"), state.dockMinimizeAnimationSpeedPercent, 25, 300, "%", default = DesktopCustomization.Default.dockMinimizeAnimationSpeedPercent) { update { copy(dockMinimizeAnimationSpeedPercent = it) } })
        addView(sliderRow(ui("等待最小化窗口动画渲染帧数"), state.dockMinimizeFrameWait, 0, 6, ui(" 帧"), default = DesktopCustomization.Default.dockMinimizeFrameWait) { update { copy(dockMinimizeFrameWait = it) } })
        addView(infoRow(ui("最小化窗口图标位置"), ui("右侧图标旁（黑线右方预览条）")))
        addView(sectionHeader(ui("窗口预览")))
        addView(sliderRow(ui("预览宽度"), state.dockPreviewWidthDp, 96, 320, " dp", default = DesktopCustomization.Default.dockPreviewWidthDp) { update { copy(dockPreviewWidthDp = it) } })
        addView(sliderRow(ui("预览高度"), state.dockPreviewHeightDp, 64, 240, " dp", default = DesktopCustomization.Default.dockPreviewHeightDp) { update { copy(dockPreviewHeightDp = it) } })
        addView(sliderRow(ui("预览圆角"), state.dockPreviewRadiusDp, 0, 28, " dp", default = DesktopCustomization.Default.dockPreviewRadiusDp) { update { copy(dockPreviewRadiusDp = it) } })
        addView(sliderRow(ui("预览弹出动画"), state.dockPreviewAnimationMs, 0, 480, " ms", default = DesktopCustomization.Default.dockPreviewAnimationMs) { update { copy(dockPreviewAnimationMs = it) } })
    }

    private fun dockMinimizeEffectLabel(effect: DesktopDockMinimizeEffect): String = when (effect) {
        DesktopDockMinimizeEffect.Suck -> ui("吮吸效果")
        DesktopDockMinimizeEffect.Genie -> ui("神奇效果")
        DesktopDockMinimizeEffect.Scale -> ui("缩放效果")
    }

    private fun buildFinderSettings(parent: LinearLayout) = with(parent) {
                addView(choiceRow(ui("材质"), DesktopSurfaceStyle.entries, state.finderSurfaceStyle, ::surfaceLabel, default = DesktopCustomization.Default.finderSurfaceStyle) { style ->
            update { copy(finderSurfaceStyle = style) }
            renderCategory(Category.TopBar, animate = false)
        })
        addView(choiceRow(ui("布局模式"), DesktopTopBarLayoutStyle.entries, state.finderLayoutStyle, ::topBarLayoutLabel, default = DesktopCustomization.Default.finderLayoutStyle) { style ->
            update { copy(finderLayoutStyle = style) }
            renderCategory(Category.TopBar, animate = false)
        })
        addView(toggleRow(ui("显示顶栏"), ui("DMS / niri 三段式顶栏"), state.finderEnabled, default = DesktopCustomization.Default.finderEnabled) { update { copy(finderEnabled = it) } })
        addView(sliderRow(ui("高度"), state.finderHeightDp, 48, 72, " dp", default = DesktopCustomization.Default.finderHeightDp) { update { copy(finderHeightDp = it) } })
        // 需求 14：顶栏透明度入口，同时影响顶栏本体与展开卡片（卡片由 cardSurfaceColor 取同源透明度）。
        addView(sliderRow(ui("透明度"), state.finderOpacityPercent, 20, 100, "%", default = DesktopCustomization.Default.finderOpacityPercent) {
            update { copy(finderOpacityPercent = it) }
            renderCategory(Category.TopBar, animate = false)
        })
        addView(sliderRow(ui("顶栏圆角"), state.finderCornerRadiusDp, 8, 32, " dp", default = DesktopCustomization.Default.finderCornerRadiusDp) { update { copy(finderCornerRadiusDp = it) } })
        addView(sliderRow(ui("连接与卡片圆角"), state.finderConnectedRadiusDp, 0, 40, " dp", default = DesktopCustomization.Default.finderConnectedRadiusDp) { update { copy(finderConnectedRadiusDp = it) } })
        if (state.finderLayoutStyle == DesktopTopBarLayoutStyle.TripleSection) {
            addView(sliderRow(ui("三段最小间距"), state.finderSectionGapDp, 0, 32, " dp", default = DesktopCustomization.Default.finderSectionGapDp) { update { copy(finderSectionGapDp = it) } })
            addView(sliderRow(ui("三段左右内边距"), state.finderSideInsetDp, 0, 32, " dp", default = DesktopCustomization.Default.finderSideInsetDp) { update { copy(finderSideInsetDp = it) } })
        }
        addView(infoRow(ui("背景"), ui("三段胶囊卡片支持高斯、亚克力、透明与 Material 不透明层级色")))
        val blurRadiusRow = sliderRow(ui("模糊半径"), state.finderBlurRadiusDp, 4, 40, " dp", default = DesktopCustomization.Default.finderBlurRadiusDp) { update { copy(finderBlurRadiusDp = it) } }.apply {
            visibility = if (state.finderSurfaceStyle == DesktopSurfaceStyle.Gaussian || state.finderSurfaceStyle == DesktopSurfaceStyle.Acrylic) View.VISIBLE else View.GONE
        }
        addView(blurRadiusRow)
        addView(toggleRow(ui("显示日期"), null, state.finderShowDate, default = DesktopCustomization.Default.finderShowDate) { update { copy(finderShowDate = it) } })
        addView(toggleRow(ui("显示农历"), ui("日期与时间面板显示农历日期"), state.finderShowLunar, default = DesktopCustomization.Default.finderShowLunar) { update { copy(finderShowLunar = it) } })
        addView(toggleRow(ui("显示秒数"), null, state.finderShowSeconds, default = DesktopCustomization.Default.finderShowSeconds) { update { copy(finderShowSeconds = it) } })
        addView(toggleRow(ui("显示电量"), null, state.finderShowBattery, default = DesktopCustomization.Default.finderShowBattery) { update { copy(finderShowBattery = it) } })
        addView(toggleRow(ui("显示核心状态"), ui("区分 ADB shell 与 persistent core"), state.finderShowCoreStatus, default = DesktopCustomization.Default.finderShowCoreStatus) { update { copy(finderShowCoreStatus = it) } })
        val islandAppsRow = actionRow(
            ui("允许上岛的应用"),
            if (state.finderIslandAllowedPackages.isEmpty()) ui("尚未选择应用") else ui("已允许 %d 个应用").format(state.finderIslandAllowedPackages.size),
        ) { showIslandAppPicker() }.apply {
            visibility = if (state.finderIslandAllowlistEnabled) View.VISIBLE else View.GONE
        }
        addView(toggleRow(ui("限制通知上岛"), ui("开启后只有选中的应用通知可以替换居中时间条"), state.finderIslandAllowlistEnabled, default = DesktopCustomization.Default.finderIslandAllowlistEnabled) { enabled ->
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
            addView(label(ui("只有选中的应用通知可以临时替换居中时间条；通知中心仍显示全部通知。"), 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            })
        }
        if (apps.isEmpty()) {
            list.addView(infoRow(ui("应用"), ui("未发现可选择的应用")))
        } else {
            apps.entries.sortedBy { it.value.first.lowercase() }.forEach { (packageName, appInfo) ->
                val selector = SettingsSwitch(context).apply {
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
                        setImageDrawable(MonochromeIconTint.appIcon("pkg:$packageName", appInfo.second, onSurfaceVariant(), resources = context.resources))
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
                title = ui("允许通知上岛"),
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
        addView(label(ui("允许上岛的应用"), 12f, true, onSurfaceVariant()))
        addView(label(ui("关闭某个应用后，它仍会进入通知中心，但不会替换中央时间胶囊。"), 10.5f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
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
                        setImageDrawable(MonochromeIconTint.appIcon("pkg:$pkg", icon, onSurfaceVariant(), resources = context.resources))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                    }, FrameLayout.LayoutParams(dp(44), dp(44)))
                }, LayoutParams(dp(44), dp(44)))
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(label(appLabel, 12f, false, onSurface()))
                    addView(label(pkg, 9.5f, false, onSurfaceVariant()).apply { maxLines = 1 })
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                addView(SettingsSwitch(context).apply {
                    isChecked = pkg !in state.notificationIslandBlockedPackages
                    contentDescription = ui("%s 允许上岛").format(appLabel)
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

    /** 需求 18：终端外观设置（由 F 的 TerminalAppearance 消费）。 */
    private fun buildTerminalAppearancePage(parent: LinearLayout) = with(parent) {
        addView(sliderRow(ui("背景不透明度"), state.terminalBackgroundOpacity, 0, 100, "%", default = DesktopCustomization.Default.terminalBackgroundOpacity) {
            update { copy(terminalBackgroundOpacity = it) }
        })
        addView(sliderRow(ui("终端字号"), state.terminalFontSizeSp, 8, 28, " sp", default = DesktopCustomization.Default.terminalFontSizeSp) {
            update { copy(terminalFontSizeSp = it) }
        })
        addView(toggleRow(ui("模拟透明背景"), ui("开启后终端背景透出桌面壁纸"), state.terminalTransparentBackground, default = DesktopCustomization.Default.terminalTransparentBackground) {
            update { copy(terminalTransparentBackground = it) }
        })
        addView(infoRow(ui("生效方式"), ui("修改后新打开的终端窗口使用新外观；已打开的窗口重新打开终端应用即可应用")))
    }

    private fun buildUpdatesPage(parent: LinearLayout) = with(parent) {
        val identity = DesktopSystemIdentity(context)
        val mode = windowModeLabel(state.windowMode)
        addView(preferenceRow().apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(36), dp(20), dp(28))
            addView(ImageView(context).apply {
                setImageDrawable(context.packageManager.getApplicationIcon(context.applicationInfo))
                contentDescription = ui("Androiddesktop 软件图标")
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(6).toFloat())
                    }
                }
            }, LayoutParams(dp(48), dp(48)))
            addView(label("Androiddesktop", 32f, false, onSurface()).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, 16, 32, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) })
            addView(label(identity.version, 14f, false, onSurfaceVariant()),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        })
        addView(sectionHeader(ui("系统")))
        addView(identityRow(ui("设备名称"), identity.device))
        addView(identityRow(ui("设备型号"), identity.model))
        addView(identityRow(ui("操作系统"), identity.os))
        addView(identityRow(ui("内核版本"), identity.kernel))
        addView(identityRow(ui("系统版本号"), identity.firmware))
        addView(identityRow(ui("安全补丁"), identity.patch))
        addView(identityRow(ui("设备架构"), identity.architecture))
        addView(sectionHeader(ui("软件")))
        addView(identityRow(ui("APK 版本号"), identity.version))
        addView(identityRow(ui("窗口管理模式"), mode))
        addView(sectionHeader(ui("配置")))
        addView(actionRow(ui("应用信息"), ui("管理 Androiddesktop 的系统权限和存储"), R.drawable.ic_settings_24) {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                DesktopFeedback.show(this, ui("此设备未提供应用信息入口"))
            }
        })
        addView(actionRow(ui("复制系统信息"), ui("复制型号、系统、软件版本和窗口模式，不含设备名称"), R.drawable.ic_copy_24) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Androiddesktop", identity.summary(mode)))
            DesktopFeedback.show(this, ui("已复制系统信息"))
        })
        addView(sectionHeader(ui("软件更新")))
        addView(SoftwareUpdateView(context))
        addView(actionRow(ui("查看 API 文档"), ui("使用官方文档，离线时查看随应用附带的版本")) {
            loadApiDocs(DEFAULT_API_DOCS_URL)
        })
    }

    private fun identityRow(name: String, value: String): View = preferenceRow().apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label(name, 14f, false, onSurface()), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(label(value, 14f, false, onSurfaceVariant()).apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener {
                if (maxLines != 1 || layout.getEllipsisCount(0) > 0) {
                    maxLines = if (maxLines == 1) Int.MAX_VALUE else 1
                }
            }
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun loadApiDocs(url: String) {
        DesktopFeedback.show(this, ui("正在获取 API 文档"))
        Thread {
            val remote = if (url.isNotEmpty()) runCatching {
                val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                try {
                    connection.connectTimeout = 10000
                    connection.readTimeout = 15000
                    require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally { connection.disconnect() }
            }.getOrNull() else null
            val text = remote ?: runCatching {
                val updated = DataPackUpdater(context).resolveAsset("docs/NEKO-System-API.md")
                if (updated != null) updated.readText()
                else context.assets.open("docs/NEKO-System-API.md").bufferedReader().use { it.readText() }
            }.getOrElse { ui("API 文档不可用：%s").format(it.message) }
            post {
                if (!isAttachedToWindow) return@post
                val body = TextView(context).apply {
                    this.text = text
                    textSize = 14f
                    setTextColor(onSurface())
                    setPadding(dp(24), dp(12), dp(24), dp(24))
                    setTextIsSelectable(true)
                }
                val scroll = ScrollView(context).apply { addView(body) }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                    .setTitle(if (remote != null) ui("API 文档") else ui("API 文档（离线）"))
                    .setView(scroll).setPositiveButton(ui("关闭"), null).show()
            }
        }.start()
    }

    private fun buildStartMenuSettings(parent: LinearLayout) = with(parent) {
        addView(choiceRow(ui("样式"), DesktopStartMenuStyle.entries, state.startMenuStyle, ::startMenuLabel, default = DesktopCustomization.Default.startMenuStyle) { update { copy(startMenuStyle = it) } })
        addView(infoRow(ui("启用状态"), if (state.bottomBarEnabled) ui("底栏已开启，开始菜单可用") else ui("底栏关闭时开始菜单不占用桌面")))
    }

    private fun buildBottomBarSettings(parent: LinearLayout) = with(parent) {

                addView(choiceRow(ui("材质"), DesktopSurfaceStyle.entries, state.bottomBarSurfaceStyle, ::surfaceLabel, default = DesktopCustomization.Default.bottomBarSurfaceStyle) { style ->
            update { copy(bottomBarSurfaceStyle = style) }
            renderCategory(Category.BottomBar, animate = false)
        })
        addView(toggleRow(ui("启用底栏"), ui("类 Windows 11 的居中任务栏"), state.bottomBarEnabled, default = DesktopCustomization.Default.bottomBarEnabled) { update { copy(bottomBarEnabled = it) } })
        addView(toggleRow(context.getString(R.string.bottom_bar_show_clock), context.getString(R.string.bottom_bar_show_clock_description), state.bottomBarShowClock, default = DesktopCustomization.Default.bottomBarShowClock) { update { copy(bottomBarShowClock = it) } })
        addView(toggleRow(context.getString(R.string.bottom_bar_show_system), context.getString(R.string.bottom_bar_show_system_description), state.bottomBarShowSystemInfo, default = DesktopCustomization.Default.bottomBarShowSystemInfo) { update { copy(bottomBarShowSystemInfo = it) } })
        addView(toggleRow(context.getString(R.string.bottom_bar_show_running), context.getString(R.string.bottom_bar_show_running_description), state.bottomBarShowRunningApps, default = DesktopCustomization.Default.bottomBarShowRunningApps) { update { copy(bottomBarShowRunningApps = it) } })
        addView(choiceRow(ui("布局模式"), DesktopBottomBarLayoutStyle.entries, state.bottomBarLayoutStyle, ::bottomBarLayoutLabel, default = DesktopCustomization.Default.bottomBarLayoutStyle) {
            update { copy(bottomBarLayoutStyle = it) }
        })
        addView(choiceRow(ui("方向"), DesktopBarDirection.entries, state.bottomBarDirection, ::directionLabel, default = DesktopCustomization.Default.bottomBarDirection) { update { copy(bottomBarDirection = it) } })
        addView(sliderRow(ui("大小"), state.bottomBarSizePercent, 75, 140, "%", default = DesktopCustomization.Default.bottomBarSizePercent) { update { copy(bottomBarSizePercent = it) } })
        addView(sliderRow(ui("离屏幕底部间距"), state.bottomBarBottomGapDp, 0, 64, " dp", default = DesktopCustomization.Default.bottomBarBottomGapDp) { update { copy(bottomBarBottomGapDp = it) } })
        addView(sliderRow(ui("透明度"), state.bottomBarOpacityPercent, 20, 100, "%", default = DesktopCustomization.Default.bottomBarOpacityPercent) { update { copy(bottomBarOpacityPercent = it) } }.apply {
            visibility = if (state.bottomBarSurfaceStyle == DesktopSurfaceStyle.Solid) View.GONE else View.VISIBLE
        })
        addView(infoRow(ui("材质说明"), ui("底栏材质独立设置，不再跟随 Dock、顶栏或启动台")))
    }

    private fun List<String>.withMembership(value: String, enabled: Boolean): List<String> =
        if (enabled) (this + value).distinct() else filterNot { it == value }

    private fun radioPermissionRow(name: String, reason: String, onClick: () -> Unit): View {
        val explanation = label(reason, 12f, false, onSurface())
        val action = MaterialButton(context).apply {
            text = ui("授予权限")
            contentDescription = name
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(48)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { onClick() }
        }
        val bodyParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        val buttonParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        return object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val buttonWidth = action.paint.measureText(action.text.toString()) + action.paddingLeft + action.paddingRight
                val stacked = width < buttonWidth + dp(8) + explanation.textSize * 10
                orientation = if (stacked) VERTICAL else HORIZONTAL
                bodyParams.width = if (stacked) LayoutParams.MATCH_PARENT else 0
                bodyParams.weight = if (stacked) 0f else 1f
                buttonParams.marginStart = if (stacked) 0 else dp(8)
                buttonParams.topMargin = if (stacked) dp(4) else 0
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
            addView(explanation, bodyParams)
            addView(action, buttonParams)
        }
    }

    /** 面板内的跳转/操作入口：图标 + 文案 + 尾部箭头，保持 Material 列表行的可读性。 */
    internal fun actionRow(name: String, supportingText: String, icon: Int = R.drawable.ic_open_24, onClick: () -> Unit): View =
        preferenceRow().action(name, supportingText, icon, onClick)


    private fun scalePresetLabel(value: Int): String = when (value) {
        55 -> ui("小")
        65 -> ui("标准")
        80 -> ui("大")
        else -> ui("特大")
    }

    private fun batteryStatusLabel(status: Int): String = when (status) {
        BatteryManager.BATTERY_STATUS_CHARGING -> ui("正在充电")
        BatteryManager.BATTERY_STATUS_FULL -> ui("已充满")
        BatteryManager.BATTERY_STATUS_DISCHARGING -> ui("正在使用电池")
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> ui("未充电")
        else -> ui("未知")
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

    private fun currentWallpaperStrip(): View =
        wallpaperSelectionStrip(ui("当前壁纸"), setOf(activeWallpaperId()), multiSelect = false, onSelected = ::selectWallpaper)

    private fun selectWallpaper(id: String) {
        update {
            copy(
                wallpaperMode = if (id == BUILT_IN_WALLPAPER_ID) DesktopWallpaperMode.BuiltIn else DesktopWallpaperMode.Local,
                wallpaperActiveUri = id,
                wallpaperRotationEnabled = false,
                wallpaperDayNightEnabled = false,
            )
        }
        renderCategory(selectedCategory, animate = false)
    }

    private fun wallpaperSelectionStrip(
        title: String,
        selectedIds: Set<String>,
        multiSelect: Boolean,
        candidates: List<String> = wallpaperCandidateIds(),
        onSelected: (String) -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        val side = dp(20)
        setPadding(side, dp(8), side, dp(12))
        addView(label(title, 12f, true, onSurfaceVariant()))
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(4))
        }
        candidates.forEachIndexed { index, id ->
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
                    append(if (id == BUILT_IN_WALLPAPER_ID) ui("默认壁纸") else ui("壁纸 %d").format(index))
                    if (selected) append(if (multiSelect) ui("，已加入集合") else ui("，当前选中"))
                }
                val frame = FrameLayout(context)
                frame.addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    if (id == BUILT_IN_WALLPAPER_ID) {
                        observeWallpaperClock()
                        setImageDrawable(DesktopWallpaperDrawable())
                    } else {
                        runCatching { setImageURI(Uri.parse(id)) }
                    }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                frame.addView(label(
                    (if (selected) "✓ " else "") + if (id == BUILT_IN_WALLPAPER_ID) ui("默认") else ui("壁纸 %d").format(index),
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
    internal fun update(transform: DesktopCustomization.() -> DesktopCustomization) {
        state = store.load().transform()
        store.save(state)
        onCustomizationChanged(state)
        applyAdaptiveLayout()
    }

    internal fun <T> choiceRow(
        name: String,
        values: List<T>,
        selected: T,
        labeler: (T) -> String,
        default: T? = null,
        icon: Int? = null,
        description: String = "",
        searchable: Boolean = false,
        onSelected: (T) -> Unit,
    ): View = preferenceRow().choice(
        ::resetControl, name, values, selected, labeler, default, icon, description, searchable, onSelected,
    )

    private fun resetControl(name: String, modified: Boolean, reset: () -> Unit): View =
        ImageView(context).apply {
            contentDescription = ui("恢复默认值，%s").format(name)
            imageTintList = ColorStateList.valueOf(onSurfaceVariant())
            setImageResource(R.drawable.ic_restore_24)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            visibility = if (modified) View.VISIBLE else View.GONE
            isFocusable = true
            layoutParams = LayoutParams(dp(28), dp(28)).apply { marginStart = dp(8) }
            setOnClickListener {
                visibility = View.GONE
                reset()
            }
        }

    internal fun sliderRow(
        name: String,
        value: Int,
        min: Int,
        max: Int,
        suffix: String,
        default: Int? = null,
        step: Int = 1,
        zeroLabel: String? = null,
        preview: ((Int) -> Unit)? = null,
        onValueCommitted: (Int) -> Unit,
    ): View = preferenceRow().apply {
        orientation = VERTICAL
        lateinit var control: SettingsSlider
        val reset = default?.takeIf { it in min..max }?.let { initial ->
            resetControl(name, initial != value) {
                control.select(initial)
            }
        }
        fun display(v: Int) = if (v == 0 && zeroLabel != null) zeroLabel else "$v$suffix"
        val valueText = label(display(value), 14f, false, Material3Tokens.Outline)
        DesktopTypography.bind(valueText, DesktopFontRole.Numeric)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(name, 14f, false, onSurface()), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(valueText)
            if (reset != null) addView(reset)
        })
        control = SettingsSlider(context, name, value, min, max, step, display = { next ->
            valueText.text = display(next)
            reset?.visibility = if (next == default) View.GONE else View.VISIBLE
        }, preview = preview, commit = onValueCommitted)
        addView(control, LayoutParams(LayoutParams.MATCH_PARENT, dp(28)).apply { topMargin = dp(4) })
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
    internal fun toggleRow(
        name: String, supportingText: String?, checked: Boolean, default: Boolean? = null, onChanged: (Boolean) -> Unit,
    ): View = boundToggleRow(name, supportingText, checked, default) { toggle ->
        toggle.setOnCheckedChangeListener { _, enabled -> onChanged(enabled) }
    }

    private fun boundToggleRow(
        name: String, supportingText: String?, checked: Boolean, default: Boolean? = null, bind: (MaterialSwitch) -> Unit,
    ): View = preferenceRow().toggle(::resetControl, name, supportingText, checked, default, bind)



    /**
     * 名称与取值上下排列。早期版本用横向布局配固定 140dp 名称宽度，在窄面板里会把
     * 取值挤成逐字换行的竖排，行高暴涨到数千像素并顶飞后续所有设置分组。
     */
    private fun infoRow(name: String, value: String, bindValue: ((TextView) -> Unit)? = null): View = preferenceRow().apply {
        minimumHeight = 0
        setPaddingRelative(dp(20), dp(12), dp(28), dp(12))
        orientation = VERTICAL
        addView(label(name, 14f, false, onSurface()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val valueView = label(value, 11f, false, Material3Tokens.Outline)
        addView(valueView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bindValue?.invoke(valueView)
    }

    private fun LinearLayout.addDivider() = Unit

    internal fun sectionHeader(text: String): TextView = label(text, 12f, false, onSurfaceVariant()).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(4), dp(12), dp(4), dp(4))
    }

    private fun title(text: String): TextView = label(text, 22f, false, onSurface()).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun label(text: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    internal fun ui(label: String) = context.desktopText(label)

    private fun languageChoice(account: Boolean): View = choiceRow(
        ui(if (account) "显示语言" else "界面语言"), DesktopLanguage.entries, state.interfaceLanguage,
        DesktopLanguage::label,
        icon = if (account) null else R.drawable.ic_language_24,
        description = if (account) "" else ui("桌面界面使用的语言"),
    ) { language ->
        if (language != state.interfaceLanguage) update { copy(interfaceLanguage = language) }
    }

    private fun onSurface(): Int = themeColor(com.google.android.material.R.attr.colorOnSurface, Material3Tokens.OnSurface)
    private fun onSurfaceVariant(): Int = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, Material3Tokens.OnSurfaceVariant)
    private fun themeColor(attr: Int, fallback: Int): Int = MaterialColors.getColor(context, attr, fallback)

        private fun windowTransitionLabel(value: DesktopWindowTransitionStyle): String = when (value) {
        DesktopWindowTransitionStyle.OvershootScale -> ui("放大回落")
        DesktopWindowTransitionStyle.CenterReveal -> ui("中心矩形展开")
        DesktopWindowTransitionStyle.VerticalReveal -> ui("顶部向下渐显")
        DesktopWindowTransitionStyle.Niri -> ui("Niri 居中缩放")
    }

    private fun windowRestoreLabel(value: DesktopWindowRestoreStyle): String = when (value) {
        DesktopWindowRestoreStyle.Genie -> ui("原先默认")
        DesktopWindowRestoreStyle.ContinuousScaleMove -> ui("原位无极缩放移动")
    }

    private fun windowChromeStyleLabel(value: DesktopWindowChromeStyle): String = when (value) {
        DesktopWindowChromeStyle.Handle -> ui("轻量横边")
        DesktopWindowChromeStyle.TitleBar -> ui("标题栏（图标 + 标题 + 三按钮）")
    }

    private fun displayModeLabel(value: DesktopDisplayMode): String = when (value) {
        DesktopDisplayMode.Android -> ui("Android 样式桌面")
        DesktopDisplayMode.Desktop -> ui("Desktop 桌面模式")
    }

    private fun androidLaunchStyleLabel(value: AndroidAppLaunchStyle): String = when (value) {
        AndroidAppLaunchStyle.Direct -> "Direct"
        AndroidAppLaunchStyle.PseudoDirect -> "PseudoDirect"
    }
    private fun windowModeLabel(value: DesktopWindowMode): String = when (value) {
        DesktopWindowMode.Rules -> ui("niri 滚动平铺")
        DesktopWindowMode.Freeform -> ui("自由")
    }

    private fun privilegeChannelLabel(value: DesktopPrivilegeChannel): String =
        DesktopCoreNative.privilegeChannelLabelNative(value.ordinal)

    /**
     * What the user gets from the desktop window route, in words that help them decide.
     * The route itself has one implementation, so the previous trusted VirtualDisplay and AVC
     * details only added noise here.
     */
    private fun windowRouteUserSummary(): String =
        ui("应用在独立窗口中打开，可移动、最小化；仅移动模式可拖动四边或四角调整大小，桌面模式通过全屏或布局改变尺寸；切到前台后窗口与内容会恢复。使用前需要先选择一种特权通道并完成授权。")

    /** Where each privilege channel comes from and what the user must do to authorize it. */
    private fun privilegeChannelUserSummary(value: DesktopPrivilegeChannel): String = when (value) {
        DesktopPrivilegeChannel.Auto -> ui("自动：优先使用已明确授权的通道，没有时再尝试其他可用通道。")
        DesktopPrivilegeChannel.ShizukuSui -> ui("Shizuku / Sui：安装并启动 Shizuku（或启用 Sui 模块），然后在应用内授权；日常使用不需要连接电脑。")
        DesktopPrivilegeChannel.WirelessAdb -> ui("无线调试：在本机开启无线调试并完成一次配对后授权；重新开机或断连后可能需要再连一次。")
        DesktopPrivilegeChannel.Stellar -> ui("Stellar：需要设备自带的 Stellar 特权服务；当前未接入时会明确提示不可用。")
        DesktopPrivilegeChannel.Root -> ui("Root：在设备的 Root 管理器中授权，授权后可自动恢复窗口核心；撤销后停止自动尝试。")
    }

    private fun themeLabel(value: DesktopThemeMode): String = when (value) {
        DesktopThemeMode.System -> ui("跟随系统")
        DesktopThemeMode.Light -> ui("浅色")
        DesktopThemeMode.Dark -> ui("深色")
    }

    private fun colorSourceLabel(value: DesktopColorSource): String = when (value) {
        DesktopColorSource.System -> ui("系统")
        DesktopColorSource.Wallpaper -> ui("当前壁纸")
        DesktopColorSource.Custom -> ui("调色盘")
    }

    private fun colorSourceSummary(): String = when (state.colorSource) {
        DesktopColorSource.System -> ui("Android 系统动态色（Monet）")
        DesktopColorSource.Wallpaper -> "${formatSeed(state.wallpaperColorSeedArgb)} · " + ui("当前 Androiddesktop 壁纸")
        DesktopColorSource.Custom -> "${formatSeed(state.customColorSeedArgb)} · " + ui("自定义 Material 种子色")
    }

    private fun launcherPresentationLabel(value: DesktopLauncherPresentation): String = when (value) {
        DesktopLauncherPresentation.Fullscreen -> ui("全屏")
        DesktopLauncherPresentation.Window -> ui("窗口")
    }

    private fun launcherLayoutLabel(value: DesktopLauncherLayoutMode): String = when (value) {
        DesktopLauncherLayoutMode.PagedGrid -> ui("分页网格")
        DesktopLauncherLayoutMode.AlphabeticalList -> ui("字母列表")
    }

    private fun wallpaperModeLabel(value: DesktopWallpaperMode): String = when (value) {
        DesktopWallpaperMode.BuiltIn -> ui("默认")
        DesktopWallpaperMode.Local -> ui("本地")
        DesktopWallpaperMode.Remote -> ui("网络/API")
    }

        private fun dockHoverStyleLabel(value: DesktopDockHoverStyle): String = when (value) {
        DesktopDockHoverStyle.Macos -> "macOS"
        DesktopDockHoverStyle.MyDockFinder -> "MyDockFinder"
        DesktopDockHoverStyle.ScaleOnly -> ui("仅缩放")
        DesktopDockHoverStyle.GlowScale -> ui("光照 + 缩放")
        DesktopDockHoverStyle.Disabled -> ui("停用")
    }

    private fun directionLabel(value: DesktopBarDirection): String = when (value) {

        DesktopBarDirection.Bottom -> ui("底部")
        DesktopBarDirection.Top -> ui("顶部")
        DesktopBarDirection.Left -> ui("左侧")
        DesktopBarDirection.Right -> ui("右侧")
    }

        private fun surfaceLabel(value: DesktopSurfaceStyle): String = when (value) {
        DesktopSurfaceStyle.Gaussian -> ui("高斯模糊")
        DesktopSurfaceStyle.Acrylic -> ui("亚克力")
        DesktopSurfaceStyle.Transparent -> ui("透明")
        DesktopSurfaceStyle.Solid -> ui("不透明")
    }
    private fun startMenuLabel(value: DesktopStartMenuStyle): String = when (value) {
        DesktopStartMenuStyle.Windows11 -> "Win11"
        DesktopStartMenuStyle.Tiles -> ui("磁贴")
    }

    private fun bottomBarLayoutLabel(value: DesktopBottomBarLayoutStyle): String = when (value) {
        DesktopBottomBarLayoutStyle.FullWidth -> ui("全宽底栏")
        DesktopBottomBarLayoutStyle.SingleIsland -> ui("单岛（悬浮）")
        DesktopBottomBarLayoutStyle.DoubleIsland -> ui("左右双岛")
        DesktopBottomBarLayoutStyle.TripleIsland -> ui("三岛（中小大）")
    }

    private fun topBarLayoutLabel(value: DesktopTopBarLayoutStyle): String = when (value) {
        DesktopTopBarLayoutStyle.FullWidth -> ui("全宽（连续材质）")
        DesktopTopBarLayoutStyle.TripleSection -> ui("三段式（左中右分离）")
    }

    private fun wallpaperScaleModeLabel(value: WallpaperScaleMode) = ui(value.label)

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
