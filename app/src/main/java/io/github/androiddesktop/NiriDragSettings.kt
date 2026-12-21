package io.github.androiddesktop

import android.content.SharedPreferences
import android.widget.LinearLayout

data class NiriDragStyle(
    val enabled: Boolean = true,
    val hint: Boolean = true,
    val edge: Int = 30,
    val delay: Int = 100,
    val speed: Int = 1500,
    val workspaceEdge: Int = 50,
    val workspaceDelay: Int = 100,
    val workspaceSpeed: Int = 1500,
    val keepOverview: Boolean = true,
) {
    fun write(editor: SharedPreferences.Editor) {
        editor.putBoolean("tiled_drag", enabled)
            .putBoolean("insert_hint", hint)
            .putInt("dnd_edge_width", edge)
            .putInt("dnd_edge_delay", delay)
            .putInt("dnd_edge_speed", speed)
            .putInt("dnd_workspace_edge", workspaceEdge)
            .putInt("dnd_workspace_delay", workspaceDelay)
            .putInt("dnd_workspace_speed", workspaceSpeed)
            .putBoolean("dnd_keep_overview", keepOverview)
    }

    companion object {
        fun read(prefs: SharedPreferences): NiriDragStyle {
            val defaults = NiriDragStyle()
            return NiriDragStyle(
                prefs.getBoolean("tiled_drag", defaults.enabled),
                prefs.getBoolean("insert_hint", defaults.hint),
                prefs.getInt("dnd_edge_width", defaults.edge).coerceIn(0, 120),
                prefs.getInt("dnd_edge_delay", defaults.delay).coerceIn(0, 1000),
                prefs.getInt("dnd_edge_speed", defaults.speed).coerceIn(100, 4000),
                prefs.getInt("dnd_workspace_edge", defaults.workspaceEdge).coerceIn(0, 160),
                prefs.getInt("dnd_workspace_delay", defaults.workspaceDelay).coerceIn(0, 1000),
                prefs.getInt("dnd_workspace_speed", defaults.workspaceSpeed).coerceIn(100, 4000),
                prefs.getBoolean("dnd_keep_overview", defaults.keepOverview),
            )
        }
    }
}

internal fun DesktopSettingsPanel.addDragSettings(parent: LinearLayout, style: NiriDragStyle) {
    val defaults = NiriDragStyle()
    fun save(change: NiriDragStyle.() -> NiriDragStyle) {
        update { copy(tiledDrag = tiledDrag.change()) }
    }
    parent.addView(sectionHeader(ui("平铺拖放")))
    parent.addView(toggleRow(ui("拖动平铺窗口"), ui("拖动顶部手柄，靠近左右边缘新建列，靠近上下边缘插入该列。按 Esc 取消。"),
        style.enabled, defaults.enabled) { value -> save { copy(enabled = value) } })
    parent.addView(toggleRow(ui("插入提示"), ui("移动时标出松手后的插入位置。"),
        style.hint, defaults.hint) { value -> save { copy(hint = value) } })
    parent.addView(sliderRow(ui("边缘滚动触发宽度"), style.edge, 0, 120, " dp", defaults.edge,
        zeroLabel = ui("已关闭")) { value -> save { copy(edge = value) } })
    parent.addView(sliderRow(ui("边缘滚动延迟"), style.delay, 0, 1000, " ms", defaults.delay, step = 10) {
        value -> save { copy(delay = value) }
    })
    parent.addView(sliderRow(ui("边缘滚动最大速度"), style.speed, 100, 4000, " dp/s", defaults.speed, step = 50) {
        value -> save { copy(speed = value) }
    })
    parent.addView(sectionHeader(ui("概览拖放")))
    parent.addView(toggleRow(ui("松手后保留概览"), ui("拖放不切换当前工作区。关闭后退出概览，并按移动窗口的设置切换。"),
        style.keepOverview, defaults.keepOverview) { value -> save { copy(keepOverview = value) } })
    parent.addView(sliderRow(ui("工作区边缘触发高度"), style.workspaceEdge, 0, 160, " dp",
        defaults.workspaceEdge, zeroLabel = ui("已关闭")) { value -> save { copy(workspaceEdge = value) } })
    parent.addView(sliderRow(ui("工作区滚动延迟"), style.workspaceDelay, 0, 1000, " ms",
        defaults.workspaceDelay, step = 10) { value -> save { copy(workspaceDelay = value) } })
    parent.addView(sliderRow(ui("工作区滚动最大速度"), style.workspaceSpeed, 100, 4000, " dp/s",
        defaults.workspaceSpeed, step = 50) { value -> save { copy(workspaceSpeed = value) } })
}
