package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DesktopWindowPreferencesTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val testName = "window-test-${UUID.randomUUID()}"
    private val prefs = DesktopWindowPreferences
    private val app = DesktopApp("测试", "io.test.window.fitkeys", "W", "", 0)
    private val defaults = Rect(10, 20, 610, 320)

    private fun isolatedContext() = object : ContextWrapper(target) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            target.getSharedPreferences(testName, Context.MODE_PRIVATE)
    }

    private val context = isolatedContext()

    @After
    fun cleanup() {
        target.deleteSharedPreferences(testName)
    }

    @Test
    fun orientationOnlyChangesUnrecordedDefaultsWhenEnabled() {
        assertTrue(prefs.adaptive(context))
        val portrait = Rect(350, 100, 650, 700)
        val landscape = Rect(200, 250, 800, 550)
        assertEquals(portrait, prefs.bounds(context, app, defaults, 1000, 800, WindowAppOrientation.Portrait))
        assertEquals(landscape, prefs.bounds(context, app, portrait, 1000, 800, WindowAppOrientation.Landscape))
        assertEquals(landscape, prefs.bounds(context, app, defaults, 1000, 800, WindowAppOrientation.Auto))
        prefs.setAdaptive(context, false)
        assertFalse(prefs.adaptive(isolatedContext()))
        assertEquals(landscape, prefs.bounds(context, app, defaults, 1000, 800, WindowAppOrientation.Portrait))
        assertEquals(Rect(10, 20, 610, 320), defaults)
    }

    @Test
    fun manualSizeSurvivesReopeningAndClearsPerUser() {
        val clone = app.copy(userId = 10)
        prefs.remember(context, app, Rect(30, 40, 430, 240))
        assertFalse(prefs.hasSize(context, clone))
        prefs.remember(context, clone, Rect(0, 0, 100, 200))
        val reopened = isolatedContext()
        val portrait = WindowAppOrientation.Portrait
        assertTrue(prefs.hasSize(reopened, app))
        assertEquals(Rect(300, 300, 700, 500), prefs.bounds(reopened, app, defaults, 1000, 800, portrait))
        prefs.clear(reopened, app)
        assertFalse(prefs.hasSize(context, app))
        assertEquals(Rect(350, 100, 650, 700), prefs.bounds(context, app, defaults, 1000, 800, portrait))
        assertEquals(Rect(450, 300, 550, 500), prefs.bounds(context, clone, defaults, 1000, 800, portrait))
    }

    @Test
    fun fittingDoesNotOverwriteOriginalSize() {
        prefs.remember(context, app, Rect(0, 0, 800, 400))
        val auto = WindowAppOrientation.Auto
        assertEquals(Rect(0, 50, 300, 200), prefs.bounds(context, app, defaults, 300, 251, auto))
        assertEquals(Rect(100, 0, 500, 200), prefs.bounds(context, app, defaults, 600, 200, auto))
        assertEquals(Rect(0, 0, 800, 400), prefs.bounds(context, app, defaults, 800, 400, auto))
        assertEquals(Rect(), prefs.bounds(context, app, defaults, 0, 400, auto))
    }
}
