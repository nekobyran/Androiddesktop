package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.InputDevice
import android.view.ViewConfiguration
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerPanel
import io.github.androiddesktop.files.FileTabTransfer
import io.github.androiddesktop.files.TabbedFileManagerPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FileTabTransferTest {
    @Test
    fun tabsRetainDirectorySearchScrollAndVirtualizedRowsWhenDetached() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        @Suppress("DEPRECATION")
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "androiddesktop-tabs-test-${UUID.randomUUID()}")
        val alpha = File(base, "alpha").apply { assertTrue(mkdirs()) }
        val beta = File(base, "beta").apply { assertTrue(mkdir()) }
        repeat(420) { File(alpha, "file-%04d.txt".format(it)).writeText("alpha $it") }
        repeat(10) { File(beta, "beta-%02d.txt".format(it)).writeText("beta $it") }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var source: TabbedFileManagerPanel
                lateinit var receiver: TabbedFileManagerPanel
                lateinit var original: FileManagerPanel
                lateinit var controller: AndroidFileManagerController
                lateinit var host: FrameLayout
                val panels = mutableListOf<TabbedFileManagerPanel>()
                var closed = 0
                scenario.onActivity { activity ->
                    controller = AndroidFileManagerController(activity)
                    host = FrameLayout(activity)
                    activity.setContentView(host)
                    fun create(transfer: FileTabTransfer? = null): TabbedFileManagerPanel {
                        lateinit var panel: TabbedFileManagerPanel
                        panel = TabbedFileManagerPanel(activity, controller, activity, transfer,
                            onDetachTab = { receiver = create(it) },
                            onCloseWindow = { closed++; panel.dispose(); host.removeView(panel) },
                            onMessage = {},
                            onOpenFile = { _, _, _ -> },
                        )
                        panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                        panels += panel
                        host.addView(panel, FrameLayout.LayoutParams(-1, -1))
                        return panel
                    }
                    source = create()
                    original = descendants(source).filterIsInstance<FileManagerPanel>().last()
                    original.openLocation(alpha.absolutePath)
                }
                await(scenario, "large directory") { recycler(source).adapter!!.itemCount == 420 }
                scenario.onActivity {
                    val list = recycler(source)
                    assertTrue("RecyclerView inflated every file", list.childCount < 50)
                    descendants(original).filterIsInstance<TextInputEditText>().single().setText("file-03")
                }
                await(scenario, "directory filter") { recycler(source).adapter!!.itemCount == 100 }
                scenario.onActivity { (recycler(source).layoutManager as LinearLayoutManager).scrollToPositionWithOffset(30, 0) }
                var scrollBefore = -1
                await(scenario, "scroll position") {
                    scrollBefore = (recycler(source).layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                    scrollBefore >= 25
                }
                scenario.onActivity {
                    ctrl(source, KeyEvent.KEYCODE_T)
                    val second = descendants(source).filterIsInstance<FileManagerPanel>().last()
                    assertNotSame(original, second)
                    second.openLocation(beta.absolutePath)
                }
                await(scenario, "second directory") { recycler(source).adapter!!.itemCount == 10 }
                scenario.onActivity {
                    ctrl(source, KeyEvent.KEYCODE_TAB, shift = true)
                    assertSame(original, descendants(source).filterIsInstance<FileManagerPanel>().last())
                    assertEquals("file-03", descendants(original).filterIsInstance<TextInputEditText>().single().text.toString())
                }
                await(scenario, "return scroll") { (recycler(source).layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() == scrollBefore }
                scenario.onActivity {
                    val chip = descendants(source).single { it.contentDescription == "androiddesktop-files-tab-${alpha.absolutePath}" }
                    drag(chip, 220f * chip.resources.displayMetrics.density, 0f)
                    val strip = descendants(source).filterIsInstance<TabLayout>().single()
                    assertEquals(1, strip.selectedTabPosition)
                    val activeChip = requireNotNull(strip.getTabAt(1)?.customView)
                    drag(activeChip, 0f, 90f * chip.resources.displayMetrics.density)
                    assertSame(original, descendants(receiver).filterIsInstance<FileManagerPanel>().last())
                    assertEquals(1, strip.tabCount)
                    source.dispose(); host.removeView(source)
                }
                await(scenario, "transferred scroll") { (recycler(receiver).layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() == scrollBefore }
                scenario.onActivity { original.openLocation(beta.absolutePath) }
                await(scenario, "receiver location callback") {
                    val strip = descendants(receiver).filterIsInstance<TabLayout>().single()
                    descendants(requireNotNull(strip.getTabAt(0)?.customView)).filterIsInstance<TextView>().any { it.text == "beta" }
                }
                await(scenario, "receiver directory") { recycler(receiver).adapter!!.itemCount == 10 }
                scenario.onActivity {
                    val strip = descendants(receiver).filterIsInstance<TabLayout>().single()
                    drag(requireNotNull(strip.getTabAt(0)?.customView), 0f, 90f * receiver.resources.displayMetrics.density)
                    assertSame(original, descendants(receiver).filterIsInstance<FileManagerPanel>().last())
                    assertEquals(1, closed)
                }
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                val imageFile = File(instrumentation.targetContext.getExternalFilesDir(null), "files-live-tabs.png")
                imageFile.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                screenshot.recycle()
                Log.i("AndroiddesktopFileTabsTest", "FILE_TABS_OK entries=420 mountedRowsUnder=50 independentPath=true search=preserved scrollPosition=$scrollBefore sameDirectoryView=true receiverCallback=true reorder=true lastTab=true screenshot=${imageFile.name}")
                scenario.onActivity { panels.forEach { it.dispose() }; controller.dispose() }
            }
        } finally {
            base.deleteRecursively() // Only this test's UUID directory under Download is owned here.
        }
    }
    @Test
    fun nativeLeftwardDragKeepsTouchOwnershipAndCancellationKeepsOrder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: TabbedFileManagerPanel
            lateinit var controller: AndroidFileManagerController
            lateinit var strip: TabLayout
            lateinit var original: List<View>
            var x = 0f
            var y = 0f
            var dx = 0f
            scenario.onActivity { activity ->
                controller = AndroidFileManagerController(activity)
                panel = TabbedFileManagerPanel(activity, controller, activity, onDetachTab = {}, onCloseWindow = {}, onMessage = {}, onOpenFile = { _, _, _ -> })
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                activity.setContentView(panel)
                repeat(2) { ctrl(panel, KeyEvent.KEYCODE_T) }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                strip = descendants(panel).filterIsInstance<TabLayout>().single()
                assertEquals(3, strip.tabCount)
                assertTrue(strip.isShown)
                original = (0 until strip.tabCount).map { requireNotNull(strip.getTabAt(it)?.customView) }
                assertTrue(original[0].performClick())
                assertEquals(0, strip.selectedTabPosition)
            }
            instrumentation.waitForIdleSync()
            var down = 0L
            fun inject(action: Int, offset: Float) {
                scenario.onActivity { activity ->
                    val root = activity.window.decorView
                    if (action == MotionEvent.ACTION_DOWN) {
                        val chip = original[1]
                        val origin = IntArray(2).also(chip::getLocationOnScreen)
                        val target = IntArray(2).also(original[0]::getLocationOnScreen)
                        x = origin[0] + chip.width / 2f
                        y = origin[1] + chip.height / 2f
                        dx = target[0] + original[0].width / 2f - x
                        down = SystemClock.uptimeMillis()
                    }
                    val location = IntArray(2).also(root::getLocationOnScreen)
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + offset, y, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        // 保留 rawX/rawY 的屏幕坐标，仅将分发坐标转换到根视图。
                        event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
                        root.dispatchTouchEvent(event)
                    } finally {
                        event.recycle()
                    }
                }
            }
            inject(MotionEvent.ACTION_DOWN, 0f)
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 60)
            inject(MotionEvent.ACTION_MOVE, dx * 0.6f)
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(dx * 0.6f, original[1].translationX, 2f)
                assertSame(original[1], strip.getTabAt(1)?.customView)
            }
            val shot = instrumentation.uiAutomation.takeScreenshot()
            File(instrumentation.targetContext.getExternalFilesDir(null), "file-tab-drag-middle.png").outputStream().use {
                shot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            shot.recycle()
            inject(MotionEvent.ACTION_CANCEL, dx * 0.6f)
            await(scenario, "cancel visual reset") { original.all { kotlin.math.abs(it.translationX) < 0.5f } }
            scenario.onActivity { original.forEachIndexed { i, chip -> assertSame(chip, strip.getTabAt(i)?.customView) } }
            inject(MotionEvent.ACTION_DOWN, 0f)
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 60)
            inject(MotionEvent.ACTION_MOVE, dx)
            inject(MotionEvent.ACTION_UP, dx)
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertSame(original[1], strip.getTabAt(0)?.customView)
                assertSame(original[0], strip.getTabAt(1)?.customView)
                panel.dispose(); controller.dispose()
            }
        }
    }

    @Test
    fun desktopTabBottomDropSplitsAndMobileLandscapePinsSidebar() {
        val settings = DesktopCustomizationStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = settings.load()
        try {
            settings.save(settings.load(DesktopDisplayMode.Desktop))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var panel: TabbedFileManagerPanel
                lateinit var controller: AndroidFileManagerController
                lateinit var first: FileManagerPanel
                lateinit var second: FileManagerPanel
                val bounds = Rect()
                scenario.onActivity { activity ->
                    controller = AndroidFileManagerController(activity)
                    panel = TabbedFileManagerPanel(activity, controller, activity,
                        onDetachTab = { fail("底部放下标签不应新建窗口") },
                        onCloseWindow = { fail("分栏不应关闭原窗口") },
                        onMessage = {}, onOpenFile = { _, _, _ -> })
                    panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                    activity.addContentView(panel, FrameLayout.LayoutParams(-1, -1))
                }
                try {
                    await(scenario, "desktop tab and attached drag layer") {
                        val host = (panel.context as MainActivity).widgetOwner
                        host.customization.displayMode == DesktopDisplayMode.Desktop &&
                            host.isWindowLayerInitialized && host.windowLayer.isAttachedToWindow &&
                            host.windowLayer.width > 0 && host.windowLayer.height > 0 &&
                            panel.getGlobalVisibleRect(bounds) && panel.fileAt(bounds.centerX(), bounds.centerY())?.isLaidOut == true
                    }
                    scenario.onActivity {
                        first = requireNotNull(panel.fileAt(bounds.centerX(), bounds.centerY()))
                        ctrl(panel, KeyEvent.KEYCODE_T)
                    }
                    await(scenario, "second desktop page") {
                        val page = panel.fileAt(bounds.centerX(), bounds.centerY())
                        page != null && page !== first && page.isShown && page.isLaidOut
                    }
                    scenario.onActivity {
                        second = requireNotNull(panel.fileAt(bounds.centerX(), bounds.centerY()))
                        val strip = descendants(panel).filterIsInstance<TabLayout>().single()
                        assertTrue(strip.isShown)
                        assertEquals(2, strip.tabCount)
                        assertEquals(1, strip.selectedTabPosition)
                        val chip = requireNotNull(strip.getTabAt(1)?.customView)
                        val visible = Rect()
                        assertTrue(chip.getGlobalVisibleRect(visible))
                        val origin = IntArray(2).also(panel::getLocationOnScreen)
                        val x = visible.left + visible.width() / 3f
                        val bottom = bounds.bottom - minOf(bounds.height() / 20f, 32f * panel.resources.displayMetrics.density)
                        val down = SystemClock.uptimeMillis()
                        fun dispatch(action: Int, y: Float) {
                            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            event.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
                            try { assertTrue(panel.dispatchTouchEvent(event)) } finally { event.recycle() }
                        }
                        dispatch(MotionEvent.ACTION_DOWN, visible.exactCenterY())
                        dispatch(MotionEvent.ACTION_MOVE, bottom)
                        dispatch(MotionEvent.ACTION_UP, bottom)
                    }
                    fun bothPanesVisible(): Boolean {
                        if (!panel.splitVisible || !panel.getGlobalVisibleRect(bounds)) return false
                        val right = panel.paneAt(bounds.right - 1, bounds.centerY())
                        return right !== panel && right.isShown && right.width > 0 &&
                            panel.paneAt(bounds.left, bounds.centerY()) === panel &&
                            descendants(panel).filterIsInstance<FileManagerPanel>().count { it.isShown && it.width > 0 } == 2
                    }
                    await(scenario, "desktop bottom drop splits") { bothPanesVisible() }
                    scenario.onActivity {
                        assertSame(first, panel.fileAt(bounds.left, bounds.centerY()))
                        assertSame(second, panel.fileAt(bounds.right - 1, bounds.centerY()))
                        panel.applyBuiltinMode(DesktopDisplayMode.Android)
                        panel.applySplitPreference(false)
                        assertFalse(panel.splitVisible)
                        val mobile = settings.load(DesktopDisplayMode.Android).copy(mobileFileSplit = true)
                        panel.applySplitPreference(mobile.mobileFileSplit)
                    }
                    await(scenario, "mobile split preference shows both pages") { bothPanesVisible() }
                    scenario.onActivity {
                        assertTrue(descendants(panel).filterIsInstance<TabLayout>().none { it.isShown })
                        panel.applySplitPreference(false)
                        val density = panel.resources.displayMetrics.density
                        panel.layoutParams = panel.layoutParams.apply {
                            width = (680 * density).toInt()
                            height = (420 * density).toInt()
                        }
                    }
                    await(scenario, "mobile landscape sidebar pinned beside files") {
                        val page = panel.fileAt(bounds.left, bounds.centerY()) ?: return@await false
                        val title = descendants(page).filterIsInstance<TextView>().firstOrNull { it.text == "位置" && it.isShown }
                            ?: return@await false
                        val sidebar = title.parent as View
                        val body = sidebar.parent as? LinearLayout ?: return@await false
                        !panel.splitVisible && page.width > 470 * page.resources.displayMetrics.density &&
                            page.width > page.height && body.orientation == LinearLayout.HORIZONTAL &&
                            body.getChildAt(0) === sidebar && sidebar.width > 0 && sidebar.getGlobalVisibleRect(Rect())
                    }
                } finally {
                    scenario.onActivity {
                        panel.dispose()
                        (panel.parent as ViewGroup).removeView(panel)
                        controller.dispose()
                    }
                }
            }
        } finally {
            settings.save(original)
        }
    }

    private fun recycler(view: View): RecyclerView {
        val content = if (view is TabbedFileManagerPanel) descendants(view).filterIsInstance<FileManagerPanel>().last() else view
        return descendants(content).filterIsInstance<RecyclerView>().single()
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun ctrl(view: View, key: Int, shift: Boolean = false) {
        view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_CTRL_ON or if (shift) KeyEvent.META_SHIFT_ON else 0))
    }
    private fun drag(view: View, dx: Float, dy: Float) {
        val start = SystemClock.uptimeMillis()
        for ((index, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
            val event = MotionEvent.obtain(start, start + index * 24, action, 24f + if (index == 0) 0f else dx, 24f + if (index == 0) 0f else dy, 0)
            event.source = InputDevice.SOURCE_MOUSE
            view.dispatchTouchEvent(event); event.recycle()
        }
    }
    private fun await(scenario: ActivityScenario<MainActivity>, stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            var complete = false
            scenario.onActivity { complete = condition() }
            if (complete) return
            SystemClock.sleep(40)
        }
        fail("Timed out: $stage")
    }
}
