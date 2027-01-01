package io.github.androiddesktop

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayDensityPolicyTest {
    @Test
    fun expandingCanvasKeepsPreviousDensityWhenFormulaWouldRaiseIt() {
        assertEquals(
            120,
            DisplayDensityPolicy.preservingOnExpansion(
                previousWidth = 300, previousHeight = 260, previousDensity = 120,
                width = 900, height = 700, nextDensity = 160,
            ),
        )
    }

    @Test
    fun expandingCanvasStillAdoptsEqualOrLowerDensity() {
        assertEquals(
            133,
            DisplayDensityPolicy.preservingOnExpansion(
                previousWidth = 300, previousHeight = 300, previousDensity = 160,
                width = 320, height = 320, nextDensity = 133,
            ),
        )
    }

    @Test
    fun shrinkingCanvasUsesFreshDensity() {
        assertEquals(
            133,
            DisplayDensityPolicy.preservingOnExpansion(
                previousWidth = 900, previousHeight = 700, previousDensity = 160,
                width = 300, height = 300, nextDensity = 133,
            ),
        )
    }

    @Test
    fun previousDensityBelowFloorIsNotPreserved() {
        assertEquals(
            160,
            DisplayDensityPolicy.preservingOnExpansion(
                previousWidth = 150, previousHeight = 150, previousDensity = 80,
                width = 900, height = 700, nextDensity = 160,
            ),
        )
    }

    @Test
    fun invalidDimensionsFallBackToFreshDensity() {
        assertEquals(
            160,
            DisplayDensityPolicy.preservingOnExpansion(0, 0, 0, 900, 700, 160),
        )
    }
}
