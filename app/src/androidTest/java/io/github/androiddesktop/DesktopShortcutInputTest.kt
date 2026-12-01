package io.github.androiddesktop

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesktopShortcutInputTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test fun shortcutEditorReceivesAnExistingBindingAndShowsTheConflict() = withDesktop { scenario, shortcuts ->
        scenario.onActivity { activity ->
            val settings = DesktopApp("设置", "io.github.androiddesktop.internal.settings", "", "")
            MainActivity::class.java.getDeclaredMethod(
                "openAppInDesktopWindow", DesktopApp::class.java, View::class.java, Boolean::class.javaPrimitiveType,
            ).apply { isAccessible = true }.invoke(activity, settings, null, true)
            val panels: Map<Int, DesktopSettingsPanel> = field(activity, "settingsPanels")
            val panel = panels.values.last()
            DesktopSettingsPanel::class.java.getDeclaredMethod("showShortcutEditor", DesktopShortcutAction::class.java)
                .apply { isAccessible = true }.invoke(panel, DesktopShortcutAction.Search)

            val event = keyEvent(shortcuts.defaultFor(DesktopShortcutAction.ToggleLauncher), KeyEvent.ACTION_DOWN)
            assertTrue(activity.dispatchKeyEvent(event))
            val expected = activity.getString(
                R.string.settings_shortcut_conflict,
                activity.getString(DesktopShortcutAction.ToggleLauncher.titleRes),
            )
            assertTrue("The shortcut editor must receive the binding and report its conflict",
                containsText(field(activity, "rootLayer"), expected))
            val focused: NiriStyleWindowManager = field(activity, "niriManager")
            val apps: Map<Int, DesktopApp> = field(activity, "windowApps")
            assertTrue(apps.getValue(focused.snapshot().focusedWindowId).packageName.contains(".dialog."))
        }
    }

    @Test fun heldToggleRunsOnceAndItsReleaseDoesNotReachTheFocusedView() = withDesktop { scenario, shortcuts ->
        val shortcut = shortcuts.defaultFor(DesktopShortcutAction.ToggleLauncher)
        val receivedUps = AtomicInteger()
        lateinit var launcher: View
        scenario.onActivity { activity ->
            val down = keyEvent(shortcut, KeyEvent.ACTION_DOWN)
            assertTrue(activity.dispatchKeyEvent(down))
            launcher = field(activity, "launcherPanel")
            assertTrue(activity.dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, down.eventTime + 1, 1)))
            val probe = View(activity).apply {
                isFocusable = true
                isFocusableInTouchMode = true
                setOnKeyListener { _, _, event ->
                    if (event.action == KeyEvent.ACTION_UP) receivedUps.incrementAndGet()
                    true
                }
            }
            val root: FrameLayout = field(activity, "rootLayer")
            root.addView(probe, FrameLayout.LayoutParams(1, 1))
            assertTrue(probe.requestFocus())
            // The modifier may be released before the action key.
            assertTrue(activity.dispatchKeyEvent(KeyEvent(down.downTime, down.eventTime + 2,
                KeyEvent.ACTION_UP, shortcut.keyCode, 0, 0)))
            assertEquals(0, receivedUps.get())
        }
        await("launcher remains open after a held toggle") {
            var settled = false
            scenario.onActivity { settled = launcher.visibility == View.VISIBLE && launcher.alpha >= .99f }
            settled
        }
        scenario.onActivity { activity ->
            val down = keyEvent(shortcut, KeyEvent.ACTION_DOWN)
            assertTrue(activity.dispatchKeyEvent(down))
            assertTrue(activity.dispatchKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
        }
        await("a new press closes the launcher") {
            var closed = false
            scenario.onActivity { closed = launcher.visibility == View.GONE }
            closed
        }
    }

    private fun withDesktop(block: (ActivityScenario<MainActivity>, DesktopShortcutStore) -> Unit) {
        val settings = DesktopCustomizationStore(context)
        val oldSettings = settings.load()
        val shortcuts = DesktopShortcutStore(context)
        val shortcutPrefs = context.getSharedPreferences("androiddesktop.shortcuts.v1", Context.MODE_PRIVATE)
        val oldShortcuts = shortcutPrefs.all.toMap()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        try {
            settings.save(oldSettings.copy(displayMode = DesktopDisplayMode.Desktop))
            shortcuts.resetAll()
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { block(it, shortcuts) }
        } finally {
            settings.save(oldSettings)
            val edit = shortcutPrefs.edit().clear()
            oldShortcuts.forEach { (key, value) -> edit.putString(key, value as String) }
            assertTrue(edit.commit())
            val onboardingEdit = onboarding.edit()
            if (hadOnboarding) onboardingEdit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else onboardingEdit.remove("onboarding_complete_v1")
            assertTrue(onboardingEdit.commit())
        }
    }

    private fun keyEvent(shortcut: DesktopShortcut, action: Int): KeyEvent {
        var meta = 0
        if (shortcut.ctrl) meta = meta or KeyEvent.META_CTRL_ON
        if (shortcut.alt) meta = meta or KeyEvent.META_ALT_ON
        if (shortcut.shift) meta = meta or KeyEvent.META_SHIFT_ON
        if (shortcut.meta) meta = meta or KeyEvent.META_META_ON
        val now = SystemClock.uptimeMillis()
        return KeyEvent(now, now, action, shortcut.keyCode, 0, meta)
    }

    private fun containsText(view: View, text: String): Boolean =
        (view is TextView && view.text.toString() == text) ||
            (view is ViewGroup && (0 until view.childCount).any { containsText(view.getChildAt(it), text) })

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(instance: Any, name: String): T =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance) as T

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(30)
        }
        assertTrue("Timed out: $stage", condition())
    }
}
