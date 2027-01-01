package io.github.androiddesktop

/**
 * 桌面的绘制层级（由底到顶）。参考 paperfly-stage v2.3.0 DesktopSession.reindex：
 * 置顶只改变绘制层级，键盘焦点仍跟随最近激活的窗口；模态弹窗始终在普通窗口之上，
 * 获得焦点的全屏窗口压住置顶窗，退出全屏后置顶次序恢复。
 */
object WindowStackOrder {
    data class Entry(
        val id: Int,
        val focused: Boolean,
        val dialog: Boolean,
        val fullscreen: Boolean,
        val pinned: Boolean,
    )

    fun order(entries: List<Entry>): List<Int> {
        val dialogs = entries.filter { it.dialog }
        val ordinary = entries.filterNot { it.dialog }
        val fullscreenFocused = ordinary.filter { it.focused && it.fullscreen }
        val rest = ordinary.filterNot { it in fullscreenFocused }
        val normal = rest.filterNot { it.pinned }
        val pinned = rest.filter { it.pinned }
        return (normal.filterNot { it.focused } + normal.filter { it.focused } +
            pinned.filterNot { it.focused } + pinned.filter { it.focused } +
            fullscreenFocused +
            dialogs.filterNot { it.focused } + dialogs.filter { it.focused }).map { it.id }
    }
}
