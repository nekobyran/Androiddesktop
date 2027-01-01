package io.github.androiddesktop

/**
 * 内嵌应用虚拟显示的密度策略。
 *
 * 参考 paperfly-stage v2.3.0 CanvasSize.preservingDensityOnExpansion：应用只分到更大画布时，
 * 不再顺带把密度从紧凑档抬高到常规档。密度变化会触发显示配置变更并让不少 Activity 重建，
 * 因此在“只扩张”的拖动步骤里沿用旧密度，等真正需要恢复时（新建、显式改内容 DPI 或收缩）再按公式计算。
 */
object DisplayDensityPolicy {
    const val MIN_PRESERVED_DENSITY = 100

    fun preservingOnExpansion(
        previousWidth: Int,
        previousHeight: Int,
        previousDensity: Int,
        width: Int,
        height: Int,
        nextDensity: Int,
    ): Int {
        if (previousWidth <= 0 || previousHeight <= 0 || width <= 0 || height <= 0) return nextDensity
        val expanded = width >= previousWidth && height >= previousHeight
        return if (expanded && nextDensity > previousDensity && previousDensity >= MIN_PRESERVED_DENSITY) {
            previousDensity
        } else {
            nextDensity
        }
    }
}
