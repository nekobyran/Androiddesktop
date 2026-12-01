package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.widget.ImageView
import com.google.android.material.button.MaterialButton
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesktopDockRuntimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun immediateCloseAndMinimizeInvalidatePendingIconOpen() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
            dockMinimizeAnimationEnabled = false, windowMode = DesktopWindowMode.Rules))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var anchor: View
                var closedId = -1
                var restoredId = -1
                scenario.onActivity { activity ->
                    val root = MainActivity::class.java.getDeclaredField("rootLayer").apply { isAccessible = true }.get(activity) as ViewGroup
                    anchor = View(activity)
                    root.addView(anchor, android.widget.FrameLayout.LayoutParams(48, 48))
                }
                await("launch anchor laid out") { var ready = false; scenario.onActivity { ready = anchor.width > 0 }; ready }
                scenario.onActivity { activity ->
                    val open = MainActivity::class.java.getDeclaredMethod("openAppFromChrome", DesktopApp::class.java, View::class.java).apply { isAccessible = true }
                    val close = MainActivity::class.java.getDeclaredMethod("closeColumnConfirmed", Int::class.javaPrimitiveType).apply { isAccessible = true }
                    val minimize = MainActivity::class.java.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType).apply { isAccessible = true }
                    val focus = MainActivity::class.java.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java).apply { isAccessible = true }
                    open.invoke(activity, DesktopApp("设置", "io.github.androiddesktop.internal.settings", "", ""), anchor)
                    closedId = map<Int, DesktopApp>(activity, "windowApps").keys.last()
                    val closing = map<Int, View>(activity, "columnViews").getValue(closedId)
                    val closingParams = closing.layoutParams as android.widget.FrameLayout.LayoutParams
                    closing.measure(View.MeasureSpec.makeMeasureSpec(closingParams.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(closingParams.height, View.MeasureSpec.EXACTLY))
                    closing.layout(closingParams.leftMargin, closingParams.topMargin,
                        closingParams.leftMargin + closingParams.width, closingParams.topMargin + closingParams.height)
                    close.invoke(activity, closedId)
                    open.invoke(activity, DesktopApp("文件", "io.github.androiddesktop.internal.files", "", ""), anchor)
                    restoredId = map<Int, DesktopApp>(activity, "windowApps").keys.last()
                    minimize.invoke(activity, restoredId)
                    focus.invoke(activity, restoredId, null)
                }
                await("closed window removed and minimized window restored") {
                    var ready = false
                    scenario.onActivity { activity ->
                        val windows = map<Int, View>(activity, "columnViews")
                        val restored = windows[restoredId]
                        ready = closedId !in windows && restored != null && restored.visibility == View.VISIBLE && restored.alpha == 1f && restored.scaleX == 1f
                    }
                    ready
                }
            }
        } finally { store.save(original) }
    }

    @Test fun closeDuringMinimizeWaitCannotLeaveClosingWindow() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, dockMinimizeToDock = true,
            dockMinimizeAnimationEnabled = true, dockMinimizeFrameWait = 2))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var id = -1
                scenario.onActivity { activity ->
                    open(activity, DesktopApp("文件", "io.github.androiddesktop.internal.files", "", ""))
                    id = map<Int, DesktopApp>(activity, "windowApps").keys.last()
                    val frame = map<Int, View>(activity, "columnViews").getValue(id)
                    val params = frame.layoutParams as android.widget.FrameLayout.LayoutParams
                    frame.measure(View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(params.height, View.MeasureSpec.EXACTLY))
                    frame.layout(params.leftMargin, params.topMargin, params.leftMargin + params.width, params.topMargin + params.height)
                    MainActivity::class.java.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(activity, id)
                    MainActivity::class.java.getDeclaredMethod("closeColumnConfirmed", Int::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(activity, id)
                }
                await("close completes despite queued minimize") {
                    var removed = false
                    scenario.onActivity { removed = id !in map<Int, View>(it, "columnViews") }
                    removed
                }
            }
        } finally { store.save(original) }
    }

    @Test fun iconOpeningRetargetKeepsItsVisualPositionAndFinishesAtLatestBounds() {
        assertFalse("This motion regression requires animations to be enabled", AppMotion.reducedMotion(instrumentation.targetContext))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var root: android.widget.FrameLayout
            lateinit var window: View
            var completed = 0
            scenario.onActivity { activity ->
                root = MainActivity::class.java.getDeclaredField("rootLayer").apply { isAccessible = true }.get(activity) as android.widget.FrameLayout
                window = View(activity)
                root.addView(window, android.widget.FrameLayout.LayoutParams(160, 120).apply { leftMargin = 60; topMargin = 70 })
            }
            await("window laid out") { var ready = false; scenario.onActivity { ready = window.width == 160 && window.height == 120 }; ready }
            val target = Rect(90, 100, 290, 250)
            scenario.onActivity {
                fun visual(): RectF {
                    val lp = window.layoutParams as android.widget.FrameLayout.LayoutParams
                    return RectF(lp.leftMargin + window.translationX, lp.topMargin + window.translationY,
                        lp.leftMargin + window.translationX + lp.width * window.scaleX,
                        lp.topMargin + window.translationY + lp.height * window.scaleY)
                }
                fun applyWindowBounds(bounds: Rect) {
                    window.layoutParams = (window.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                        leftMargin = bounds.left; topMargin = bounds.top; width = bounds.width(); height = bounds.height()
                    }
                }
                val initial = Rect(60, 70, 220, 190)
                NiriWindowMotion.openFromAnchor(window, RectF(10f, 20f, 50f, 60f), root) { completed++ }
                val before = visual()
                assertEquals(10f, before.left, 0.5f)
                assertEquals(20f, before.top, 0.5f)
                NiriWindowMotion.animateBounds(window, initial, initial, apply = ::applyWindowBounds)
                assertEquals(before.left, visual().left, 0.5f)
                NiriWindowMotion.animateBounds(window, initial, target, apply = ::applyWindowBounds)
                val after = visual()
                assertEquals(before.left, after.left, 0.5f)
                assertEquals(before.top, after.top, 0.5f)
                assertEquals(before.width(), after.width(), 0.5f)
                assertEquals(before.height(), after.height(), 0.5f)
            }
            await("opening settles at retargeted bounds") {
                var ready = false
                scenario.onActivity {
                    val lp = window.layoutParams as android.widget.FrameLayout.LayoutParams
                    ready = completed == 1 && lp.leftMargin == target.left && lp.topMargin == target.top &&
                        lp.width == target.width() && lp.height == target.height() && window.scaleX == 1f && window.translationX == 0f
                }
                ready
            }
        }
    }

    @Test fun repeatedFocusedTouchesKeepContentDeliveryAndFloatingOrderThroughRestore() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
            windowMode = DesktopWindowMode.Rules, autoHideDock = false,
            dockMinimizeAnimationEnabled = false))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var button: MaterialButton
                lateinit var floating: BorderlessDesktopWindow
                lateinit var tiled: View
                lateinit var layer: ViewGroup
                lateinit var manager: NiriStyleWindowManager
                var floatingId = 0
                var tiledId = 0
                var clicks = 0
                scenario.onActivity { activity ->
                    open(activity, DesktopApp("文件", "io.github.androiddesktop.internal.files", "", ""))
                    tiledId = map<Int, DesktopApp>(activity, "windowApps").entries.last {
                        it.value.packageName.endsWith(".files")
                    }.key
                    tiled = map<Int, View>(activity, "columnViews").getValue(tiledId)
                    button = MaterialButton(activity).apply {
                        text = "触摸回归"
                        setOnClickListener { clicks++ }
                    }
                    activity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                        title = "焦点触摸回归", content = button,
                    ))
                    floatingId = map<Int, DesktopApp>(activity, "windowApps").entries.last {
                        it.value.packageName.startsWith("io.github.androiddesktop.internal.dialog.")
                    }.key
                    floating = map<Int, View>(activity, "columnViews").getValue(floatingId) as BorderlessDesktopWindow
                    layer = floating.parent as ViewGroup
                    manager = MainActivity::class.java.getDeclaredField("niriManager")
                        .apply { isAccessible = true }.get(activity) as NiriStyleWindowManager
                }
                await("managed windows settled") {
                    var ready = false
                    scenario.onActivity {
                        ready = button.isShown && button.width > 0 && floating.alpha == 1f &&
                            floating.scaleX == 1f && floating.scaleY == 1f
                    }
                    ready
                }
                lateinit var originalBounds: Rect
                scenario.onActivity {
                    originalBounds = Rect(floating.currentBounds())
                    assertEquals(floatingId, manager.snapshot().focusedWindowId)
                }
                fun tapContent() {
                    val position = IntArray(2)
                    var x = 0f
                    var y = 0f
                    scenario.onActivity {
                        button.getLocationOnScreen(position)
                        x = position[0] + button.width / 2f
                        y = position[1] + button.height / 2f
                    }
                    val down = SystemClock.uptimeMillis()
                    MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0).also {
                        instrumentation.sendPointerSync(it); it.recycle()
                    }
                    SystemClock.sleep(80)
                    MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0).also {
                        instrumentation.sendPointerSync(it); it.recycle()
                    }
                    instrumentation.waitForIdleSync()
                }
                repeat(2) { tapContent() }
                scenario.onActivity { activity ->
                    assertEquals("Focused touches must reach the child", 2, clicks)
                    assertEquals(originalBounds, floating.currentBounds())
                    assertEquals(floatingId, manager.snapshot().focusedWindowId)
                    tiled.bringToFront()
                    activity.javaClass.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java)
                        .apply { isAccessible = true }.invoke(activity, floatingId, null)
                    assertTrue("Floating windows must remain above tiled windows",
                        layer.indexOfChild(floating) > layer.indexOfChild(tiled))
                    activity.javaClass.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java)
                        .apply { isAccessible = true }.invoke(activity, tiledId, null)
                    assertEquals(tiledId, manager.snapshot().focusedWindowId)
                    assertTrue(layer.indexOfChild(floating) > layer.indexOfChild(tiled))
                }
                tapContent()
                scenario.onActivity { activity ->
                    assertEquals("Unfocused window content must receive the same click", 3, clicks)
                    assertEquals("Content click must focus its window", floatingId, manager.snapshot().focusedWindowId)
                    assertEquals(originalBounds, floating.currentBounds())
                    activity.javaClass.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(activity, floatingId)
                    assertEquals(View.GONE, floating.visibility)
                    activity.javaClass.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java)
                        .apply { isAccessible = true }.invoke(activity, floatingId, null)
                }
                await("floating window restored") {
                    var ready = false
                    scenario.onActivity { ready = floating.visibility == View.VISIBLE && floating.alpha == 1f }
                    ready
                }
                tapContent()
                scenario.onActivity {
                    assertEquals("Restored content must still receive touch", 4, clicks)
                    assertEquals(floatingId, manager.snapshot().focusedWindowId)
                    assertEquals(originalBounds, floating.currentBounds())
                    assertTrue(layer.indexOfChild(floating) > layer.indexOfChild(tiled))
                }
            }
        } finally { store.save(original) }
    }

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

    @Test fun migratedPinnedIconIsReusedAndUnpinnedBuiltinStaysInTheRunningRow() {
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
                    assertEquals(Material3Tokens.Primary, (indicator.background as GradientDrawable).color!!.defaultColor)
                    assertFalse(browser.instanceKey in map<String, View>(activity, "runningDockViews"))
                    open(activity, files)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    MainActivity::class.java.getDeclaredMethod("togglePinnedDockApp", DesktopApp::class.java).apply { isAccessible = true }.invoke(activity, browser)
                    assertFalse(browser.instanceKey in map<String, View>(activity, "pinnedDockViews"))
                    val running = map<String, View>(activity, "runningDockViews")
                    val icon = running.getValue(browser.instanceKey)
                    assertTrue(files.instanceKey in running)
                    val windows = map<Int, DesktopApp>(activity, "windowApps")
                    val id = windows.entries.single { it.value.instanceKey == browser.instanceKey }.key
                    assertFalse(id in map<Int, View>(activity, "previewDockViews"))
                    MainActivity::class.java.getDeclaredMethod("updateBuiltinWindowTitle", Int::class.javaPrimitiveType, String::class.java)
                        .apply { isAccessible = true }.invoke(activity, id, "已重命名文档Ω🐱")
                    assertSame(icon, map<String, View>(activity, "runningDockViews").getValue(browser.instanceKey))
                    assertEquals("已重命名文档Ω🐱", windows.getValue(id).label)
                }
            }
        } finally {
            val edit = prefs.edit()
            original.forEach { (key, value) -> if (value == null) edit.remove(key) else edit.putString(key, value) }
            assertTrue(edit.commit())
        }
    }

    @Test fun minimizeBeforeFirstLayoutShowsTheAppsIconAndClickRestoresTheSameWindow() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, autoHideDock = false,
            dockMinimizeToAppIcon = false, dockMinimizeAnimationEnabled = false))
        try {
            RemoteDesktopTestActivity.launch().use { scenario ->
                val app = DesktopApp("文件", "io.github.androiddesktop.internal.files", "", "")
                var id = -1
                lateinit var frame: View
                scenario.onActivity { activity ->
                    open(activity, app)
                    id = map<Int, DesktopApp>(activity, "windowApps").entries.single { it.value.instanceKey == app.instanceKey }.key
                    frame = map<Int, View>(activity, "columnViews").getValue(id)
                    assertEquals("The first frame must still be unmeasured", 0, frame.width)
                    activity.javaClass.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(activity, id)
                }
                await("first-capture icon visible in Dock") {
                    var ready = false
                    scenario.onActivity { activity ->
                        val tile = map<Int, View>(activity, "previewDockViews")[id]
                        ready = tile != null && tile.isShown && tile.width > 0 && tile.alpha == 1f
                    }
                    ready
                }
                scenario.onActivity { activity ->
                    val thumb = map<Int, ImageView>(activity, "dockMinimizedThumbs").getValue(id)
                    val icon = map<String, Bitmap>(activity, "dockSharedIconBitmaps").getValue(app.instanceKey)
                    assertSame(icon, (thumb.drawable as BitmapDrawable).bitmap)
                    assertEquals(ImageView.ScaleType.FIT_CENTER, thumb.scaleType)
                    assertEquals(thumb.paddingLeft, thumb.paddingRight)
                    assertEquals(thumb.paddingTop, thumb.paddingBottom)
                    assertEquals(View.GONE, frame.visibility)
                }
                val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "dock-first-capture-empty.png")
                        .outputStream().use { assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { screenshot.recycle() }
                scenario.onActivity { activity ->
                    val tile = map<Int, View>(activity, "previewDockViews").getValue(id)
                    assertTrue(tile.performClick())
                    assertSame(frame, map<Int, View>(activity, "columnViews").getValue(id))
                    assertEquals(View.VISIBLE, frame.visibility)
                    assertFalse(id in map<Int, View>(activity, "previewDockViews"))
                }
            }
        } finally { store.save(original) }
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
