package io.github.androiddesktop

import android.content.SharedPreferences
import android.widget.LinearLayout

enum class ColumnCenter(val code: Int, val label: String) {
    Never(0, "不自动居中"),
    Always(1, "始终居中"),
    OnOverflow(2, "相邻两列放不下时"),
}

data class NiriColumnLayout(
    val gap: Int = 16,
    val center: ColumnCenter = ColumnCenter.Never,
    val single: Boolean = false,
    val tabbed: Boolean = false,
) {
    fun write(editor: SharedPreferences.Editor) {
        editor.putInt("niri_gaps", gap)
            .putInt("niri_center_focused_column", center.code)
            .putBoolean("niri_center_single_column", single)
            .putBoolean("niri_default_tabbed", tabbed)
    }

    companion object {
        const val MAX_GAP = 64

        fun read(prefs: SharedPreferences): NiriColumnLayout {
            val defaults = NiriColumnLayout()
            val code = prefs.getInt("niri_center_focused_column", defaults.center.code)
            return NiriColumnLayout(
                prefs.getInt("niri_gaps", defaults.gap).coerceIn(0, MAX_GAP),
                ColumnCenter.entries.firstOrNull { it.code == code } ?: defaults.center,
                prefs.getBoolean("niri_center_single_column", defaults.single),
                prefs.getBoolean("niri_default_tabbed", defaults.tabbed),
            )
        }
    }
}

internal fun DesktopSettingsPanel.addColumnSettings(
    parent: LinearLayout,
    layout: NiriColumnLayout,
    style: NiriTabStyle,
) = with(parent) {
    val initial = NiriColumnLayout()
    addView(sectionHeader(ui("滚动平铺布局")))
    addView(sliderRow(ui("窗口间距"), layout.gap, 0, NiriColumnLayout.MAX_GAP, " dp", initial.gap) { gap ->
        update { copy(columnLayout = columnLayout.copy(gap = gap)) }
    })
    addView(choiceRow(ui("焦点列居中"), ColumnCenter.entries, layout.center, { ui(it.label) }, initial.center) { mode ->
        update { copy(columnLayout = columnLayout.copy(center = mode)) }
    })
    addView(toggleRow(ui("单列始终居中"), ui("工作区只剩一列平铺窗口时，将这一列放在屏幕中央。"),
        layout.single, initial.single) { enabled ->
        update { copy(columnLayout = columnLayout.copy(single = enabled)) }
    })

    val defaults = NiriTabStyle()
    fun save(change: NiriTabStyle.() -> NiriTabStyle) {
        update { copy(tabStyle = tabStyle.change()) }
    }
    addView(sectionHeader(ui("列内标签")))
    addView(toggleRow(ui("新列默认使用标签"), ui("只影响新建的列。已有列仍可单独切换标签模式。"),
        layout.tabbed, initial.tabbed) { enabled ->
        update { copy(columnLayout = columnLayout.copy(tabbed = enabled)) }
    })
    addView(toggleRow(ui("标签指示器"), ui("从窗口菜单或快捷键切换标签模式"), style.enabled, defaults.enabled) { next ->
        save { copy(enabled = next) }
    })
    addView(toggleRow(ui("单个标签时隐藏"), null, style.hideSingle, defaults.hideSingle) { next ->
        save { copy(hideSingle = next) }
    })
    addView(toggleRow(ui("在列内预留空间"), ui("从列的内容区留出指示器和间隙"), style.within, defaults.within) { next ->
        save { copy(within = next) }
    })
    addView(choiceRow(ui("标签位置"), TabEdge.entries, style.edge, { ui(it.label) }, defaults.edge) { next ->
        save { copy(edge = next) }
    })
    addView(sliderRow(ui("指示器宽度"), style.width, 1, 16, " dp", defaults.width) { next ->
        save { copy(width = next) }
    })
    addView(sliderRow(ui("指示器长度"), style.length, 0, 200, " %", defaults.length) { next ->
        save { copy(length = next) }
    })
    addView(sliderRow(ui("指示器与窗口间距"), style.gap, -16, 24, " dp", defaults.gap) { next ->
        save { copy(gap = next) }
    })
    addView(sliderRow(ui("标签间距"), style.spacing, 0, 24, " dp", defaults.spacing) { next ->
        save { copy(spacing = next) }
    })
    addView(sliderRow(ui("标签圆角"), style.radius, 0, 16, " dp", defaults.radius) { next ->
        save { copy(radius = next) }
    })
}
