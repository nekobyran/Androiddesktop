package io.github.androiddesktop.fitkeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.androiddesktop.EmbeddedDisplayResolution
import io.github.androiddesktop.PrivilegedCoreClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeymapResolutionTest {
    @Test
    fun lockSurvivesRotationAndUnlockRestoresSmallWindowDelta() {
        val resolution = EmbeddedDisplayResolution()
        val window = PrivilegedCoreClient.TrustedDisplayInfo(
            displayId = 1,
            streamName = "keymap",
            width = 1260,
            height = 710,
            densityDpi = 160,
            fps = 60,
            codec = "surface",
            trusted = true,
        )
        val locked = window.copy(width = 1280, height = 720)
        val expected = intArrayOf(locked.width, locked.height)

        resolution.set(locked.width, locked.height)
        assertArrayEquals(expected, resolution.target(window.width, window.height))
        assertTrue(resolution.requiresResize(window, locked.width, locked.height))
        assertArrayEquals(expected, resolution.requestedSize(480, 240, compact = true, portrait = true))
        assertArrayEquals(expected, resolution.plan(locked, 720, 1280))
        assertFalse(resolution.requiresResize(locked, locked.width, locked.height))

        resolution.set(0, 0)
        val (width, height) = resolution.plan(locked, window.width, window.height)
        assertArrayEquals(intArrayOf(window.width, window.height), intArrayOf(width, height))
        assertTrue(resolution.requiresResize(locked, width, height))
        assertFalse(resolution.requiresResize(window, width, height))
        assertFalse(resolution.requiresResize(window, locked.width, locked.height))
    }
}