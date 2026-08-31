package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationView
import com.google.android.material.slider.Slider
import com.google.android.material.color.MaterialColors

class DesktopSettingsPanel(
    context: Context,
    private val store: DesktopCustomizationStore,
    private val onCustomizationChanged: (DesktopCustomization) -> Unit,
) : LinearLayout(context) {
    private enum class Category(val menuId: Int, val label: String, val subtitle: String) {
        Dock(4101, "Dock", "位置、尺寸、材质与离屏偏移"),
        Finder(4102, "DockFinder", "顶部状态栏、时间与核心状态"),
        StartMenu(4103, "开始菜单", "底栏启动入口与菜单布局"),
        BottomBar(4104, "底栏", "任务栏方向、尺寸与透明度"),
        Remote(4112, "远程配对", "6 位安全配对与永久信任"),
    }

    private var state = store.load()
    private var selectedCategory = Category.Dock
    private val contentHost = FrameLayout(context)
    private lateinit var navigation: NavigationView

    init {
        orientation = VERTICAL
        setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface, Material3Tokens.Surface))

        addView(buildHeader(), LayoutParams(LayoutParams.MATCH_PARENT, dp(64)))
        addView(buildBody(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun buildHeader(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(28), dp(10), dp(20), dp(6))
        addView(title("设置"), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialButton(context).apply {
            text = "恢复默认"
            isAllCaps = false
            minHeight = dp(48)
            contentDescription = "恢复桌面设置默认值"
            backgroundTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer, Material3Tokens.SecondaryContainer))
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, Material3Tokens.OnSurface))
            setOnClickListener {
                state = store.reset()
                onCustomizationChanged(state)
                renderCategory(selectedCategory, animate = true)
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
            itemIconTintList = null
            itemTextColor = navigationTextColors()
            itemHorizontalPadding = dp(18)
            itemVerticalPadding = dp(4)
            setPadding(0, dp(8), 0, dp(8))
            Category.entries.forEachIndexed { order, category ->
                menu.add(NAV_GROUP, category.menuId, order, category.label).apply {
                    isCheckable = true
                }
            }
            menu.setGroupCheckable(NAV_GROUP, true, true)
            setNavigationItemSelectedListener { item ->
                val next = Category.entries.firstOrNull { it.menuId == item.itemId } ?: return@setNavigationItemSelectedListener false
                if (next != selectedCategory) {
                    val direction = if (next.ordinal >= selectedCategory.ordinal) 1 else -1
                    selectedCategory = next
                    item.isChecked = true
                    renderCategory(next, animate = true, direction = direction)
                }
                true
            }
        }
        addView(navigation, LayoutParams(dp(200), LayoutParams.MATCH_PARENT).apply { rightMargin = dp(16) })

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
                        addView(label(category.subtitle, 12f, false, onSurfaceVariant()), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(24)
            })
            when (category) {
                Category.Dock -> buildDockSettings(this)
                Category.Finder -> buildFinderSettings(this)
                Category.StartMenu -> buildStartMenuSettings(this)
                Category.BottomBar -> buildBottomBarSettings(this)
                Category.Remote -> buildRemoteSettings(this)
            }
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun buildRemoteSettings(parent: LinearLayout) = with(parent) {
        val code = RemoteDesktopGateway.currentPairingCode()
        addView(infoRow("6 位配对码", code))
        addDivider()
        addView(infoRow("连接方式", "Androiddesktop 启动即自动广播；桌面控制端会自动搜索局域网 / Bluetooth PAN 中的设备"))
        addDivider()
        addView(infoRow("永久配对", "首次输入 6 位码完成 SPAKE2 配对；后续使用永久凭据自动认证"))
        addDivider()
        addView(infoRow("已配对控制端", "${RemoteDesktopGateway.pairedClientCount()} 台"))
        addDivider()
        addView(infoRow("设备 ID", RemoteDesktopGateway.stableDeviceId().ifBlank { "服务初始化中" }))
    }
    private fun buildDockSettings(parent: LinearLayout) = with(parent) {
        addView(choiceRow("方向", DesktopBarDirection.entries, state.dockDirection, ::directionLabel) { update { copy(dockDirection = it) } })
        addDivider()
        addView(sliderRow("大小", state.dockSizePercent, 70, 150, "%") { update { copy(dockSizePercent = it) } })
        addDivider()
        addView(sliderRow("透明度", state.dockOpacityPercent, 12, 100, "%") { update { copy(dockOpacityPercent = it) } })
        addDivider()
        addView(choiceRow("透明类型", DesktopSurfaceStyle.entries, state.dockSurfaceStyle, ::surfaceLabel) { update { copy(dockSurfaceStyle = it) } })
        addDivider()
        addView(sliderRow("偏移距离", state.dockOffsetDp, 0, 48, " dp") { update { copy(dockOffsetDp = it) } })
    }

    private fun buildFinderSettings(parent: LinearLayout) = with(parent) {
        addView(toggleRow("显示 DockFinder", "顶部紧凑状态栏", state.finderEnabled) { update { copy(finderEnabled = it) } })
        addDivider()
        addView(sliderRow("高度", state.finderHeightDp, 22, 52, " dp") { update { copy(finderHeightDp = it) } })
        addDivider()
        addView(sliderRow("透明度", state.finderOpacityPercent, 20, 100, "%") { update { copy(finderOpacityPercent = it) } })
        addDivider()
        addView(toggleRow("显示日期", null, state.finderShowDate) { update { copy(finderShowDate = it) } })
        addDivider()
        addView(toggleRow("显示秒数", null, state.finderShowSeconds) { update { copy(finderShowSeconds = it) } })
        addDivider()
        addView(toggleRow("显示电量", null, state.finderShowBattery) { update { copy(finderShowBattery = it) } })
        addDivider()
        addView(toggleRow("显示核心状态", "区分 ADB shell 与 persistent core", state.finderShowCoreStatus) { update { copy(finderShowCoreStatus = it) } })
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
        addView(infoRow("材质", "Material 3 surface + Android 12+ blur"))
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
        val group = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            orientation = HORIZONTAL
        }
        val ids = linkedMapOf<Int, T>()
        values.forEach { value ->
            val id = View.generateViewId()
            ids[id] = value
            group.addView(MaterialButton(context).apply {
                this.id = id
                text = labeler(value)
                isAllCaps = false
                isCheckable = true
                minHeight = dp(48)
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
            if (value == selected) group.check(id)
        }
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            ids[checkedId]?.let(onSelected)
        }
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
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
            setPadding(0, dp(6), 0, dp(6))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(label(name, 13f, false, onSurface()))
                if (!supportingText.isNullOrBlank()) {
                    addView(label(supportingText, 11f, false, onSurfaceVariant()), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                }
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(MaterialSwitch(context).apply {
                isChecked = checked
                minWidth = dp(52)
                minimumHeight = dp(48)
                setOnCheckedChangeListener { _, value -> onChanged(value) }
            })
        }

    private fun infoRow(name: String, value: String): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, dp(14))
        addView(label(name, 12f, true, onSurfaceVariant()), LayoutParams(dp(120), LayoutParams.WRAP_CONTENT))
        addView(label(value, 12f, false, themeColor(androidx.appcompat.R.attr.colorPrimary, Material3Tokens.Primary)), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun LinearLayout.addDivider() {
        addView(MaterialDivider(context).apply {
            dividerInsetStart = 0
            dividerInsetEnd = 0
            dividerColor = themeColor(com.google.android.material.R.attr.colorOutlineVariant, Material3Tokens.Outline)
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
    }

    private fun title(text: String): TextView = label(text, 24f, true, onSurface())

    private fun label(text: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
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


    private fun directionLabel(value: DesktopBarDirection): String = when (value) {
        DesktopBarDirection.Bottom -> "底部"
        DesktopBarDirection.Top -> "顶部"
        DesktopBarDirection.Left -> "左侧"
        DesktopBarDirection.Right -> "右侧"
    }

    private fun surfaceLabel(value: DesktopSurfaceStyle): String = when (value) {
        DesktopSurfaceStyle.Blur -> "模糊"
        DesktopSurfaceStyle.Acrylic -> "亚克力"
        DesktopSurfaceStyle.Transparent -> "透明"
        DesktopSurfaceStyle.Solid -> "纯色"
    }

    private fun startMenuLabel(value: DesktopStartMenuStyle): String = when (value) {
        DesktopStartMenuStyle.Windows11 -> "Win11"
        DesktopStartMenuStyle.Tiles -> "磁贴"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val NAV_GROUP = 44
    }
}
