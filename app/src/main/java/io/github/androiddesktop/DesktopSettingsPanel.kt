package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class DesktopSettingsPanel(
    context: Context,
    private val store: DesktopCustomizationStore,
    private val onCustomizationChanged: (DesktopCustomization) -> Unit,
) : LinearLayout(context) {
    private var state = store.load()

    init {
        orientation = VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(16))
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(title("设置"), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(context).apply {
            text = "恢复默认"
            isAllCaps = false
            setTextColor(Material3Tokens.OnSurface)
            background = Material3Tokens.ripple(Material3Tokens.SecondaryContainer, dp(14))
            setOnClickListener {
                state = store.reset()
                onCustomizationChanged(state)
                rebuildBody()
            }
        }, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))
        addView(header)
        addView(bodyScroll(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
    }

    private fun rebuildBody() {
        if (childCount < 2) return
        removeViewAt(1)
        addView(bodyScroll(), 1, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
    }

    private fun bodyScroll(): View = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(section("Dock", "位置、尺寸、材质和离屏偏移") {
                addView(choiceRow("方向", DesktopBarDirection.entries, state.dockDirection, { directionLabel(it) }) {
                    update { copy(dockDirection = it) }
                })
                addView(sliderRow("大小", state.dockSizePercent, 70, 150, "%") { value ->
                    update { copy(dockSizePercent = value) }
                })
                addView(sliderRow("透明度", state.dockOpacityPercent, 12, 100, "%") { value ->
                    update { copy(dockOpacityPercent = value) }
                })
                addView(choiceRow("透明类型", DesktopSurfaceStyle.entries, state.dockSurfaceStyle, { surfaceLabel(it) }) {
                    update { copy(dockSurfaceStyle = it) }
                })
                addView(sliderRow("偏移距离", state.dockOffsetDp, 0, 48, " dp") { value ->
                    update { copy(dockOffsetDp = value) }
                })
            })

            addView(section("DockFinder 栏", "默认开启的紧凑信息栏；尽量少占桌面高度") {
                addView(toggleRow("显示 DockFinder 栏", state.finderEnabled) { checked ->
                    update { copy(finderEnabled = checked) }
                })
                addView(sliderRow("高度", state.finderHeightDp, 22, 52, " dp") { value ->
                    update { copy(finderHeightDp = value) }
                })
                addView(sliderRow("透明度", state.finderOpacityPercent, 20, 100, "%") { value ->
                    update { copy(finderOpacityPercent = value) }
                })
                addView(toggleRow("显示日期", state.finderShowDate) { value -> update { copy(finderShowDate = value) } })
                addView(toggleRow("显示秒数", state.finderShowSeconds) { value -> update { copy(finderShowSeconds = value) } })
                addView(toggleRow("显示电量", state.finderShowBattery) { value -> update { copy(finderShowBattery = value) } })
                addView(toggleRow("显示核心状态", state.finderShowCoreStatus) { value -> update { copy(finderShowCoreStatus = value) } })
            })

            addView(section("开始菜单", "随底栏启用；可选 Windows 11 标准布局或磁贴布局") {
                addView(choiceRow("样式", DesktopStartMenuStyle.entries, state.startMenuStyle, { startMenuLabel(it) }) {
                    update { copy(startMenuStyle = it) }
                })
                addView(infoRow("启用逻辑", if (state.bottomBarEnabled) "底栏已开启，开始菜单可用" else "底栏关闭时开始菜单不单独占用桌面"))
            })

            addView(section("底栏", "默认关闭；类 Windows 11 居中任务栏，使用亚克力表面") {
                addView(toggleRow("启用底栏", state.bottomBarEnabled) { checked ->
                    update { copy(bottomBarEnabled = checked) }
                })
                addView(choiceRow("方向", DesktopBarDirection.entries, state.bottomBarDirection, { directionLabel(it) }) {
                    update { copy(bottomBarDirection = it) }
                })
                addView(sliderRow("大小", state.bottomBarSizePercent, 75, 140, "%") { value ->
                    update { copy(bottomBarSizePercent = value) }
                })
                addView(sliderRow("透明度", state.bottomBarOpacityPercent, 20, 100, "%") { value ->
                    update { copy(bottomBarOpacityPercent = value) }
                })
                addView(infoRow("材质", "亚克力（半透明深色层 + 支持 Android 12+ 模糊）"))
            })
        })
    }

    private fun update(transform: DesktopCustomization.() -> DesktopCustomization) {
        state = state.transform()
        store.save(state)
        onCustomizationChanged(state)
    }

    private fun section(title: String, subtitle: String, content: LinearLayout.() -> Unit): View =
        LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainer,
                dp(18),
                Color.argb(42, 255, 255, 255),
                1,
            )
            addView(label(title, 15f, true, Material3Tokens.OnSurface))
            addView(label(subtitle, 10.5f, false, Material3Tokens.OnSurfaceVariant), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
                bottomMargin = dp(8)
            })
            content()
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }

    private fun <T> choiceRow(
        name: String,
        values: List<T>,
        selected: T,
        labeler: (T) -> String,
        onSelected: (T) -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(label(name, 11f, true, Material3Tokens.OnSurfaceVariant))
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            values.forEach { value ->
                addView(Button(context).apply {
                    text = labeler(value)
                    isAllCaps = false
                    textSize = 10f
                    setTextColor(Material3Tokens.OnSurface)
                    background = Material3Tokens.ripple(
                        if (value == selected) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainerHigh,
                        dp(12),
                    )
                    setOnClickListener {
                        onSelected(value)
                        rebuildBody()
                    }
                }, LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(5) })
            }
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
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
        val valueText = label("$name  $value$suffix", 11f, true, Material3Tokens.OnSurfaceVariant)
        addView(valueText)
        addView(SeekBar(context).apply {
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) valueText.text = "$name  ${progress + min}$suffix"
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    onValueCommitted((seekBar?.progress ?: 0) + min)
                }
            })
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
    }

    private fun toggleRow(name: String, checked: Boolean, onChanged: (Boolean) -> Unit): View =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label(name, 11.5f, false, Material3Tokens.OnSurface), LayoutParams(0, dp(42), 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
            @Suppress("DEPRECATION")
            addView(Switch(context).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChanged(value) }
            })
        }

    private fun infoRow(name: String, value: String): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label(name, 11f, true, Material3Tokens.OnSurfaceVariant), LayoutParams(dp(90), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(label(value, 10.5f, false, Material3Tokens.OnSurface), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        setPadding(0, dp(7), 0, dp(7))
    }

    private fun title(text: String): TextView = label(text, 22f, true, Material3Tokens.OnSurface)

    private fun label(text: String, sizeSp: Float, bold: Boolean, color: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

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
}
