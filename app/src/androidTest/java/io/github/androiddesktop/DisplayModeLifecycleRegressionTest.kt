package io.github.androiddesktop

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DisplayModeLifecycleRegressionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun completingModeSelectionActivatesTheDesktopItemsProfile() = withDesktop(DesktopDisplayMode.Android) {
        val items = DesktopItemStore(context, DesktopItemStore.PROFILE_DESKTOP)
        val label = "显示模式配置档回归"
        items.load().filter { it.kind == DesktopItemKind.Folder && it.title == label }
            .forEach { items.deleteFolder(it.id) }
        val folder = items.addFolder(label, 0, 0)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertNull(find(activity.window.decorView, label))
                    activity.onboardingSelectDisplayMode(DesktopDisplayMode.Desktop)
                    activity.onboardingMarkComplete()
                }
                val deadline = SystemClock.uptimeMillis() + 5_000
                var activated = false
                while (!activated && SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { activity ->
                        activated = find(activity.window.decorView, label) != null
                        assertEquals(DesktopDisplayMode.Desktop, DesktopCustomizationStore(activity).displayMode())
                    }
                    if (!activated) Thread.sleep(80)
                }
                assertTrue("Choosing Desktop must activate its independent items profile", activated)
            }
        } finally { items.deleteFolder(folder) }
    }

    @Test
    fun inheritedPhoneConfigurationKeepsDesktopProfileAndChrome() = withDesktop {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dock = requireNotNull(find(activity.window.decorView, "androiddesktop-dock-launcher"))
                val before = Configuration(activity.resources.configuration)
                val incoming = Configuration(before).apply {
                    densityDpi = 280
                    fontScale = 1.7f
                    screenWidthDp = 1097
                    screenHeightDp = 617
                }
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(incoming, activity.resources.displayMetrics)
                activity.onConfigurationChanged(incoming)
                assertEquals(before.densityDpi, activity.resources.configuration.densityDpi)
                assertEquals(before.fontScale, activity.resources.configuration.fontScale, 0.001f)
                assertEquals(DesktopDisplayMode.Desktop, DesktopCustomizationStore(activity).displayMode())
                assertSame("Unrelated global configuration must retain desktop chrome", dock,
                    find(activity.window.decorView, "androiddesktop-dock-launcher"))
            }
        }
    }

    @Test
    fun hidingWindowsDoesNotReleaseVisibleWorkspaceFont() = withDesktop {
        val originalPhoneFont = phoneFont()
        ActivityScenario.launch(MainActivity::class.java).use {
            val core = PrivilegedCoreClient(context)
            val deadline = SystemClock.uptimeMillis() + 20_000
            while (!core.ping(350).success && SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
            assertTrue("Authorized Shizuku core did not become ready", core.ping().success)
            val displays = ArrayList<Int>()
            try {
                assertTrue(core.setWorkspaceVisible(true, 1.35f).success)
                repeat(2) {
                    val created = core.createTrustedDisplay(640, 480, 160, 60)
                    assertTrue(created.response, created.success)
                    val display = requireNotNull(created.info).displayId
                    displays.add(display)
                    assertTrue(core.setDisplayProfile(display, 160, 1.35f).success)
                }
                for (display in displays) assertTrue(core.setDisplayVisible(display, false).success)
                assertEquals("A focus handoff or built-in window must not restore the phone font",
                    1.35f, phoneFont(), 0.001f)
                assertTrue(core.setDisplayVisible(displays[1], true).success)
                assertEquals(1.35f, phoneFont(), 0.001f)
                assertTrue(core.setWorkspaceVisible(false, 1.35f).success)
                assertEquals("Leaving the workspace must restore the phone font",
                    originalPhoneFont, phoneFont(), 0.001f)
            } finally {
                for (display in displays) core.releaseTrustedDisplay(display)
                core.setWorkspaceVisible(false, 1.35f)
            }
        }
    }

    private fun withDesktop(initialMode: DesktopDisplayMode = DesktopDisplayMode.Desktop, block: () -> Unit) {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val ui = context.getSharedPreferences("androiddesktop_ui", Context.MODE_PRIVATE)
        val oldFont = ui.getInt("desktop_font_percent", 100)
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        store.save(original.copy(displayMode = initialMode,
            privilegeChannel = DesktopPrivilegeChannel.ShizukuSui))
        assertTrue(ui.edit().putInt("desktop_font_percent", 135).commit())
        assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
        try { block() } finally {
            store.save(original)
            assertTrue(ui.edit().putInt("desktop_font_percent", oldFont).commit())
            val edit = onboarding.edit()
            if (hadOnboarding) edit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    private fun phoneFont(): Float = requireNotNull(context.contentResolver.call(
        Settings.System.CONTENT_URI, "GET_system", Settings.System.FONT_SCALE, Bundle()))
        .getString("value")?.toFloat() ?: 1f

    private fun find(view: View, description: String): View? {
        if (view.contentDescription?.toString() == description) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            find(view.getChildAt(index), description)?.let { return it }
        }
        return null
    }
}
