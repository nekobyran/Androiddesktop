package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesktopDockRuntimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    @Test fun builtinRestoreStartsAtItsOwnDockThumbnailIncludingConfiguredOffset() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
            dockDirection = DesktopBarDirection.Bottom, dockMinimizeToDock = true,
            dockMinimizeAnimationEnabled = true, dockMinimizeToAppIcon = false,
            windowRestoreAnimation = DesktopWindowRestoreStyle.Genie,
            dockMinimizeIconOffsetDp = 11, dockMinimizeFrameWait = 2))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var frame: View
                lateinit var root: ViewGroup
                var id = 0
                scenario.onActivity { activity ->
                    org.junit.Assume.assumeFalse(AppMotion.reducedMotion(activity))
                    open(activity, DesktopApp("浏览器", "io.github.androiddesktop.internal.browser", "", ""))
                    id = map<Int, DesktopApp>(activity, "windowApps").entries.last { it.value.packageName.endsWith(".browser") }.key
                    frame = map<Int, View>(activity, "columnViews").getValue(id)
                    root = activity.javaClass.getDeclaredField("rootLayer").apply { isAccessible = true }.get(activity) as ViewGroup
                }
                await("browser opening settled") {
                    var ready = false
                    scenario.onActivity { ready = frame.width > 0 && frame.alpha == 1f && frame.scaleX == 1f }
                    ready
                }
                scenario.onActivity { activity ->
                    activity.javaClass.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(activity, id)
                }
                await("window minimized with a real cached frame") {
                    var done = false
                    scenario.onActivity { done = frame.visibility == View.GONE }
                    done
                }
                lateinit var expected: RectF
                scenario.onActivity { activity ->
                    val preview = map<Int, View>(activity, "previewDockViews").getValue(id)
                    expected = requireNotNull(NiriWindowMotion.anchorRect(preview, root)).apply {
                        offset(11 * activity.resources.displayMetrics.density, 0f)
                    }
                    activity.javaClass.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java)
                        .apply { isAccessible = true }.invoke(activity, id, null)
                }
                var observed = false
                await("restore intermediate mesh") {
                    scenario.onActivity {
                        val overlay = (0 until root.childCount).map(root::getChildAt).filterIsInstance<DockWindowGenieOverlay>().lastOrNull()
                        if (overlay != null) {
                            val target = overlay.javaClass.getDeclaredField("target").apply { isAccessible = true }.get(overlay) as RectF
                            assertEquals(expected.left, target.left, 1f)
                            assertEquals(expected.top, target.top, 1f)
                            assertEquals(expected.right, target.right, 1f)
                            assertEquals(expected.bottom, target.bottom, 1f)
                            observed = true
                        }
                    }
                    observed
                }
                instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                    try {
                        java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "dock-preview-restore-mid.png")
                            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } finally { bitmap.recycle() }
                }
                await("restored frame is visible") {
                    var done = false
                    scenario.onActivity { done = frame.visibility == View.VISIBLE && frame.alpha == 1f }
                    done
                }
            }
        } finally { store.save(original) }
    }

    @Test fun migratedPinnedIdentityReusesItsIconAndBuiltinBackgroundHasPreview() {
        val prefs = instrumentation.targetContext.getSharedPreferences("androiddesktop.dock", Context.MODE_PRIVATE)
        val keys = listOf("pinned_packages_v1", "pinned_identities_v2")
        val original = keys.associateWith { if (prefs.contains(it)) prefs.getString(it, "") else null }
        val browser = DesktopApp("浏览器", "io.github.androiddesktop.internal.browser", "", "")
        val files = DesktopApp("文件", "io.github.androiddesktop.internal.files", "", "")
        assertTrue(prefs.edit().putString(keys[0], browser.packageName).remove(keys[1]).commit())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var pinnedIcon: View
                scenario.onActivity { activity ->
                    assertFalse(prefs.contains(keys[0]))
                    assertEquals(browser.instanceKey, prefs.getString(keys[1], ""))
                    pinnedIcon = map<String, View>(activity, "pinnedDockViews").getValue(browser.instanceKey)
                    assertEquals(View.INVISIBLE, pinnedIcon.findViewWithTag<View>("dock-running-indicator").visibility)
                    open(activity, browser)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertSame(pinnedIcon, map<String, View>(activity, "pinnedDockViews").getValue(browser.instanceKey))
                    val indicator = pinnedIcon.findViewWithTag<View>("dock-running-indicator")
                    assertEquals(View.VISIBLE, indicator.visibility)
                    assertEquals(Color.BLACK, (indicator.background as GradientDrawable).color!!.defaultColor)
                    assertTrue(map<String, View>(activity, "runningDockViews").isEmpty())
                    open(activity, files)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    // Unpin the now-background browser: it belongs to previews, never an app icon row.
                    MainActivity::class.java.getDeclaredMethod("togglePinnedDockApp", DesktopApp::class.java).apply { isAccessible = true }.invoke(activity, browser)
                    assertTrue(map<String, View>(activity, "runningDockViews").isEmpty())
                    val ids = map<Int, DesktopApp>(activity, "windowApps").filterValues { it.instanceKey == browser.instanceKey }.keys
                    assertTrue(ids.isNotEmpty())
                    assertTrue(map<Int, View>(activity, "previewDockViews").keys.containsAll(ids))
                    assertTrue(map<Int, View>(activity, "previewDockViews").keys.none { map<Int, DesktopApp>(activity, "windowApps")[it]?.instanceKey == files.instanceKey })
                    val id = ids.first()
                    val preview = map<Int, View>(activity, "previewDockViews").getValue(id)
                    MainActivity::class.java.getDeclaredMethod("updateBuiltinWindowTitle", Int::class.javaPrimitiveType, String::class.java)
                        .apply { isAccessible = true }.invoke(activity, id, "已重命名文档Ω🐱")
                    assertSame("Renaming must reuse the preview View", preview, map<Int, View>(activity, "previewDockViews").getValue(id))
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        assertEquals("已重命名文档Ω🐱", preview.tooltipText?.toString())
                    }
                }
            }
        } finally {
            val edit = prefs.edit()
            original.forEach { (key, value) -> if (value == null) edit.remove(key) else edit.putString(key, value) }
            assertTrue(edit.commit())
        }
    }
    private fun open(activity: MainActivity, app: DesktopApp) {
        MainActivity::class.java.getDeclaredMethod("openAppFromChrome", DesktopApp::class.java, View::class.java).apply { isAccessible = true }.invoke(activity, app, null)
    }
    @Suppress("UNCHECKED_CAST")
    private fun <K,V> map(activity: MainActivity, name: String): Map<K,V> =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as Map<K,V>

    private fun await(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(5)
        }
        fail("Timed out: $stage")
    }
}
