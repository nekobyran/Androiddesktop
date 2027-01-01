package io.github.androiddesktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingWindowGeometryTest {
    private fun frame(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        chrome: Int = 100,
        parentWidth: Int = 2000,
        parentHeight: Int = 1500,
        minWidth: Int = 280,
        minHeight: Int = 170,
    ) = FloatingWindowGeometry.Frame(
        FloatingWindowGeometry.Bounds(left, top, width, height),
        chrome, parentWidth, parentHeight, minWidth, minHeight,
    )

    @Test
    fun contentAspectExcludesTitleBarHeight() {
        assertEquals(800f / 480f, FloatingWindowGeometry.contentAspect(800, 580, 100), 0.0001f)
        assertEquals(1f, FloatingWindowGeometry.contentAspect(500, 500, 0), 0.0001f)
    }

    @Test
    fun lockedRightEdgeKeepsLeftEdgeAndContentRatio() {
        val initial = frame(200, 300, 800, 600)
        val ratio = FloatingWindowGeometry.contentAspect(initial.bounds, initial.chromePx)
        val result = FloatingWindowGeometry.lockedResize(
            initial, FloatingWindowGeometry.EDGE_RIGHT, 160f, 0f, ratio,
        )
        assertEquals(200, result.left)
        assertEquals(960, result.width)
        assertEquals(1.6f, FloatingWindowGeometry.contentAspect(result, initial.chromePx), 0.01f)
        // 右边缘单独拉伸时纵向围绕中点伸缩，工作区内夹紧后仍以原内容中心为锚。
        assertEquals(250, result.top)
    }

    @Test
    fun lockedLeftEdgeKeepsRightEdgeFixed() {
        val initial = frame(400, 300, 800, 600)
        val ratio = FloatingWindowGeometry.contentAspect(initial.bounds, initial.chromePx)
        val result = FloatingWindowGeometry.lockedResize(
            initial, FloatingWindowGeometry.EDGE_LEFT, -100f, 0f, ratio,
        )
        assertEquals(initial.bounds.right, result.right)
        assertTrue(result.width > initial.bounds.width)
        assertEquals(ratio, FloatingWindowGeometry.contentAspect(result, initial.chromePx), 0.01f)
    }

    @Test
    fun lockedCornerResizeKeepsOppositeCornerFixed() {
        val initial = frame(300, 200, 800, 600)
        val ratio = FloatingWindowGeometry.contentAspect(initial.bounds, initial.chromePx)
        val result = FloatingWindowGeometry.lockedResize(
            initial, FloatingWindowGeometry.EDGE_RIGHT or FloatingWindowGeometry.EDGE_BOTTOM, 120f, 90f, ratio,
        )
        assertEquals(initial.bounds.left, result.left)
        assertEquals(initial.bounds.top, result.top)
        assertTrue(result.width > initial.bounds.width)
        assertEquals(ratio, FloatingWindowGeometry.contentAspect(result, initial.chromePx), 0.01f)
    }

    @Test
    fun lockedResizeClampsToMinimumAndParentBounds() {
        val initial = frame(200, 300, 800, 600)
        val ratio = 1.6f
        val shrink = FloatingWindowGeometry.lockedResize(
            initial, FloatingWindowGeometry.EDGE_RIGHT, -5000f, 0f, ratio,
        )
        // 内容高度下限 = max(minHeight - title, minWidth / ratio)
        assertTrue(shrink.width >= 280)
        assertTrue(shrink.height >= 275)
        assertEquals(200, shrink.left)

        val grow = FloatingWindowGeometry.lockedResize(
            initial, FloatingWindowGeometry.EDGE_RIGHT, 5000f, 0f, ratio,
        )
        assertTrue(grow.width <= 2000)
        assertTrue(grow.right <= 2000)
        assertTrue(grow.top >= 0)
        assertTrue(grow.bottom <= 1500)
        assertEquals(ratio, FloatingWindowGeometry.contentAspect(grow, initial.chromePx), 0.01f)
    }

    @Test
    fun lockedVerticalEdgeCentersHorizontallyWithinParent() {
        val initial = frame(200, 300, 800, 600)
        val ratio = FloatingWindowGeometry.contentAspect(initial.bounds, initial.chromePx)
        val result = FloatingWindowGeometry.lockedResize(
            initial, FloatingWindowGeometry.EDGE_BOTTOM, 0f, 125f, ratio,
        )
        assertEquals(initial.bounds.top, result.top)
        assertEquals(ratio, FloatingWindowGeometry.contentAspect(result, initial.chromePx), 0.01f)
        assertTrue(result.left >= 0 && result.right <= 2000)
        assertEquals((initial.bounds.left + initial.bounds.width / 2f), result.left + result.width / 2f, 1.5f)
    }

    @Test
    fun presetKeepsContentCenterAreaAndFitsAspect() {
        val initial = frame(300, 200, 800, 600)
        val aspect = 16f / 9f
        val result = FloatingWindowGeometry.presetBounds(initial, aspect)
        assertEquals(aspect, FloatingWindowGeometry.contentAspect(result, initial.chromePx), 0.01f)
        val contentArea = result.width.toFloat() * (result.height - initial.chromePx)
        assertEquals(800f * 500f, contentArea, 800f * 500f * 0.02f)
        val centerX = result.left + result.width / 2f
        val centerY = result.top + initial.chromePx + (result.height - initial.chromePx) / 2f
        assertEquals(700f, centerX, 2f)
        assertEquals(550f, centerY, 2f)
        assertTrue(result.left >= 0 && result.top >= 0 && result.right <= 2000 && result.bottom <= 1500)
    }

    @Test
    fun portraitPresetOnShortScreenMayFallBelowNormalMinimum() {
        val initial = frame(100, 30, 700, 330, chrome = 60, parentWidth = 1000, parentHeight = 400)
        val result = FloatingWindowGeometry.presetBounds(initial, 9f / 16f)
        assertEquals(9f / 16f, FloatingWindowGeometry.contentAspect(result, initial.chromePx), 0.01f)
        assertTrue(result.width < initial.minWidthPx)
        assertTrue(result.height <= initial.parentHeight)
        assertTrue(result.bottom <= initial.parentHeight)
    }
}
