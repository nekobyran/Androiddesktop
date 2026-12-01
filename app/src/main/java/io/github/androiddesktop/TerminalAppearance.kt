package io.github.androiddesktop

/**
 * 终端外观配置（需求 18：设置中可配置模拟透明背景等外观效果）。
 *
 * 由主代理在 DesktopCustomizationStore 中持久化这三项字段，
 * 这里只作为 UI 与渲染层共用的数据载体。
 */
data class TerminalAppearance(
    /** 背景不透明度 0..100（100 = 完全不透明）。 */
    val backgroundOpacity: Int = 88,
    /** 等宽字体字号 sp。 */
    val fontSize: Float = 12.5f,
    /** 是否启用模拟透明背景（透出桌面壁纸）。 */
    val transparentBackground: Boolean = true,
) {
    val normalizedOpacity: Int get() = backgroundOpacity.coerceIn(0, 100)
    val normalizedFontSize: Float get() = fontSize.coerceIn(8f, 28f)
}
