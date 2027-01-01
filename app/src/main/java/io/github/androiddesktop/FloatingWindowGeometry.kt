package io.github.androiddesktop

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 浮动窗口的纯几何规则，单位全部是像素，可在 JVM 单测里直接验证。
 *
 * 规则参考 paperfly-stage v2.3.0 的 DesktopSession：
 * - 比例按“内容区”计算，标题栏高度不计入比例。
 * - 锁定时把指针位移投影到比例对角线，对边或对角保持不动，只有一条轴可用时另一轴围绕中点伸缩。
 * - 比例预设保持内容区的中心与面积，放不进工作区时等比缩小；短屏允许小于常规最小尺寸，由宿主放宽该窗的下限。
 */
object FloatingWindowGeometry {
    const val EDGE_NONE = 0
    const val EDGE_LEFT = 1
    const val EDGE_TOP = 1 shl 1
    const val EDGE_RIGHT = 1 shl 2
    const val EDGE_BOTTOM = 1 shl 3
    private const val MIN_ASPECT = 0.01f
    private const val MAX_ASPECT = 100f

    data class Bounds(val left: Int, val top: Int, val width: Int, val height: Int) {
        val right: Int get() = left + width
        val bottom: Int get() = top + height
    }

    /**
     * @param bounds 窗口外框（含标题栏）
     * @param chromePx 顶部标题栏占用的高度
     * @param minWidthPx 当前窗口生效的最小宽度（预设可放宽）
     * @param minHeightPx 当前窗口生效的最小外框高度（含标题栏，预设可放宽）
     */
    data class Frame(
        val bounds: Bounds,
        val chromePx: Int,
        val parentWidth: Int,
        val parentHeight: Int,
        val minWidthPx: Int,
        val minHeightPx: Int,
    )

    fun contentAspect(width: Int, height: Int, chromePx: Int): Float {
        val contentHeight = (height - chromePx.coerceAtLeast(0)).coerceAtLeast(1)
        return width.toFloat() / contentHeight
    }

    fun contentAspect(bounds: Bounds, chromePx: Int): Float =
        contentAspect(bounds.width, bounds.height, chromePx)

    /** 拖动边角期间的等比缩放；不修改入参，返回符合父容器与最小尺寸的新外框。 */
    fun lockedResize(frame: Frame, edges: Int, dx: Float, dy: Float, aspect: Float): Bounds {
        val initial = frame.bounds
        val chrome = frame.chromePx.coerceIn(0, (initial.height - 1).coerceAtLeast(0))
        val ratio = aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
        val left = edges and EDGE_LEFT != 0
        val top = edges and EDGE_TOP != 0
        val horizontal = left || edges and EDGE_RIGHT != 0
        val vertical = top || edges and EDGE_BOTTOM != 0
        if (!horizontal && !vertical) return initial
        val dw = if (left) -dx else dx
        val dh = if (top) -dy else dy
        val delta = when {
            !vertical -> dw / ratio
            !horizontal -> dh
            else -> (dw * ratio + dh) / (1f + ratio * ratio)
        }
        val parentWidth = frame.parentWidth.coerceAtLeast(1)
        val parentHeight = frame.parentHeight.coerceAtLeast(1)
        var maxWidth = parentWidth.toFloat()
        var maxHeight = parentHeight.toFloat()
        if (horizontal) {
            val room = if (left) initial.left.toFloat() else (parentWidth - initial.left - initial.width).toFloat()
            maxWidth = min(maxWidth, initial.width + max(0f, room))
        }
        if (vertical) {
            val room = if (top) initial.top.toFloat() else (parentHeight - initial.top - initial.height).toFloat()
            maxHeight = min(maxHeight, initial.height + max(0f, room))
        }
        val maxContentHeight = min(maxHeight - chrome, maxWidth / ratio).coerceAtLeast(1f)
        val minContentHeight = min(
            maxContentHeight,
            max((frame.minHeightPx - chrome).coerceAtLeast(1).toFloat(), frame.minWidthPx / ratio),
        ).coerceAtLeast(1f)
        val initialContentHeight = (initial.height - chrome).coerceAtLeast(1).toFloat()
        val contentHeight = (initialContentHeight + delta).coerceIn(minContentHeight, maxContentHeight)
        val width = max(1, (contentHeight * ratio).roundToInt())
        val totalHeight = max(1, contentHeight.roundToInt()) + chrome
        var x = initial.left + (initial.width - width) * when {
            !horizontal -> 0.5f
            left -> 1f
            else -> 0f
        }
        var y = initial.top + (initial.height - totalHeight) * when {
            !vertical -> 0.5f
            top -> 1f
            else -> 0f
        }
        // 单轴缩放时另一轴围绕中点伸缩；原本完整位于工作区内的窗口不允许被这次伸缩推出屏幕。
        if (!horizontal && initial.left >= 0 && initial.left + initial.width <= parentWidth) {
            x = x.coerceIn(0f, max(0, parentWidth - width).toFloat())
        }
        if (!vertical && initial.top >= 0 && initial.top + initial.height <= parentHeight) {
            y = y.coerceIn(0f, max(0, parentHeight - totalHeight).toFloat())
        }
        x = x.coerceIn(0f, max(0, parentWidth - width).toFloat())
        y = y.coerceIn(0f, max(0, parentHeight - totalHeight).toFloat())
        return Bounds(x.roundToInt(), y.roundToInt(), width, totalHeight)
    }

    /**
     * 比例预设：以当前内容区中心为锚点、保持内容面积，按新比例适配工作区。
     * 适配后的尺寸可能小于常规最小尺寸（例如短横屏上的竖屏比例），调用方需要按返回值放宽该窗的下限。
     */
    fun presetBounds(frame: Frame, aspect: Float, marginPx: Int = 0): Bounds {
        val ratio = aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
        val initial = frame.bounds
        val chrome = frame.chromePx.coerceIn(0, (initial.height - 1).coerceAtLeast(0))
        val margin = marginPx.coerceAtLeast(0)
        val parentWidth = frame.parentWidth.coerceAtLeast(1)
        val parentHeight = frame.parentHeight.coerceAtLeast(1)
        val areaWidth = (parentWidth - margin * 2).coerceAtLeast(1)
        val areaHeight = (parentHeight - margin * 2).coerceAtLeast(1)
        val initialContentHeight = (initial.height - chrome).coerceAtLeast(1)
        val targetArea = initial.width.toFloat() * initialContentHeight
        val maxContentHeight = min((areaHeight - chrome).coerceAtLeast(1).toFloat(), areaWidth / ratio)
        val minContentHeight = min(
            maxContentHeight,
            max((frame.minHeightPx - chrome).coerceAtLeast(1).toFloat(), frame.minWidthPx / ratio),
        )
        val fittedHeight = sqrt(max(1f, targetArea) / ratio).coerceIn(
            minContentHeight.coerceAtLeast(1f),
            maxContentHeight.coerceAtLeast(1f),
        )
        val width = max(1, (fittedHeight * ratio).roundToInt())
        val totalHeight = max(1, fittedHeight.roundToInt()) + chrome
        val centerX = initial.left + initial.width * 0.5f
        val centerY = initial.top + chrome + initialContentHeight * 0.5f
        val x = (centerX - width * 0.5f).roundToInt()
            .coerceIn(margin, max(margin, parentWidth - margin - width))
        // 标题栏在内容区上方；保持内容中心不动，而不是保持含标题栏的整窗外框中心。
        val y = (centerY - (totalHeight - chrome) * 0.5f - chrome).roundToInt()
            .coerceIn(margin, max(margin, parentHeight - margin - totalHeight))
        return Bounds(x, y, width, totalHeight)
    }
}
