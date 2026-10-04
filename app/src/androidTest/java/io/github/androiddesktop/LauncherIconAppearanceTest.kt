package io.github.androiddesktop

import android.view.View
import android.widget.GridLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * 启动台图标外观设置的契约：图标大小与「显示名称」开关都必须能被保存并读回，
 * 且图标大小的越界输入要由 Rust 归一化表夹到 40..124 dp。
 */
@RunWith(AndroidJUnit4::class)
class LauncherIconAppearanceTest {

    @Test
    fun launcherIconAppearanceSurvivesSaveAndReload() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val targetSize = if (original.launcherIconSizeDp == 60) 96 else 60
        try {
            store.save(original.copy(launcherIconSizeDp = targetSize, launcherShowLabels = false))

            val reloaded = DesktopCustomizationStore(context).load()

            assertEquals(targetSize, reloaded.launcherIconSizeDp)
            assertFalse(reloaded.launcherShowLabels)
        } finally {
            store.save(original)
        }
    }

    @Test
    fun launcherShowLabelsRoundTripsBothStates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        try {
            store.save(original.copy(launcherShowLabels = false))
            assertFalse(DesktopCustomizationStore(context).load().launcherShowLabels)

            store.save(original.copy(launcherShowLabels = true))
            assertTrue(DesktopCustomizationStore(context).load().launcherShowLabels)
        } finally {
            store.save(original)
        }
    }

    @Test
    fun rustCoreNormalizesLauncherIconSizeTo40Through124() {
        // 对应 DesktopCustomizationStore.SETTING_LAUNCHER_ICON_SIZE_DP（companion 为私有，这里用同一 id）。
        val setting = 48
        assertEquals(124, DesktopCoreNative.normalizeCustomizationInt(setting, 999))
        assertEquals(40, DesktopCoreNative.normalizeCustomizationInt(setting, 1))
        assertEquals(60, DesktopCoreNative.normalizeCustomizationInt(setting, 60))
    }

    /**
     * 末行不满时不能把剩余单元格拉大：同一页 3 整行 + 1 行只有 2 个图标，所有单元格必须等宽等高，
     * 且整行总宽度必须落在网格可用宽度之内。
     */
    @Test
    fun partiallyFilledLastRowKeepsFixedCellSize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val density = context.resources.displayMetrics.density
        val horizontalMargin = (10 * density).roundToInt()
        val verticalMargin = (8 * density).roundToInt()
        val columns = 7
        val rows = 4

        val grid = LauncherCellGridLayout(context).apply {
            cellRows = rows
            cellColumns = columns
            this.horizontalMargin = horizontalMargin
            this.verticalMargin = verticalMargin
            rowCount = rows
            columnCount = columns
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        val perRow = intArrayOf(columns, columns, columns, 2)
        var index = 0
        perRow.forEachIndexed { row, count ->
            repeat(count) { column ->
                grid.addView(
                    View(context),
                    GridLayout.LayoutParams(
                        GridLayout.spec(row, 1),
                        GridLayout.spec(column, 1),
                    ).apply {
                        width = 0
                        height = 0
                        setMargins(horizontalMargin, verticalMargin, horizontalMargin, verticalMargin)
                    },
                )
                index++
            }
        }
        assertEquals(index, grid.childCount)

        val gridWidth = 1000
        val gridHeight = 600
        grid.measure(
            View.MeasureSpec.makeMeasureSpec(gridWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(gridHeight, View.MeasureSpec.EXACTLY),
        )
        grid.layout(0, 0, gridWidth, gridHeight)

        val cells = (0 until grid.childCount).map { grid.getChildAt(it) }
        assertEquals(1, cells.map { it.measuredWidth }.distinct().size)
        assertEquals(1, cells.map { it.measuredHeight }.distinct().size)

        val cellWidth = cells.first().measuredWidth
        val cellHeight = cells.first().measuredHeight
        val expectedWidth = gridWidth / columns - 2 * horizontalMargin
        val expectedHeight = gridHeight / rows - 2 * verticalMargin
        assertEquals(expectedWidth, cellWidth)
        assertEquals(expectedHeight, cellHeight)

        // 整行 7 个单元格（含左右外边距）不超过可用宽度。
        assertTrue(columns * (cellWidth + 2 * horizontalMargin) <= gridWidth)
    }
}
