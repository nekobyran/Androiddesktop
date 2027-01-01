package io.github.androiddesktop

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowAppOrientationTest {
    @Test
    fun unlockAppliesLatestOrientationAndDisablingRestoresWindow() {
        val resolution = EmbeddedDisplayResolution()
        resolution.adapt(true, true, WindowAppOrientation.Portrait)
        assertArrayEquals(intArrayOf(720, 1280), resolution.target(1280, 720))

        resolution.set(900, 1600)
        resolution.adapt(true, true, WindowAppOrientation.Landscape)
        assertArrayEquals(intArrayOf(900, 1600), resolution.target(720, 1280))
        resolution.set(0, 0)
        assertArrayEquals(intArrayOf(1280, 720), resolution.target(720, 1280))

        resolution.adapt(false, true, WindowAppOrientation.Landscape)
        assertArrayEquals(intArrayOf(720, 1280), resolution.target(720, 1280))
    }

    @Test
    fun nonFreeformLandscapeKeepsWideBufferEvenWhenAdaptationIsOff() {
        val resolution = EmbeddedDisplayResolution()
        resolution.adapt(false, false, WindowAppOrientation.Landscape)
        assertArrayEquals(intArrayOf(1280, 720), resolution.target(720, 1280))
        assertArrayEquals(intArrayOf(722, 720), resolution.target(720, 720))
        resolution.adapt(false, false, WindowAppOrientation.Portrait)
        assertArrayEquals(intArrayOf(1280, 720), resolution.target(1280, 720))
    }
}
