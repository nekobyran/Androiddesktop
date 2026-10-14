package io.github.androiddesktop

import android.graphics.Bitmap
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
                        panels += panel
                        host.addView(panel, FrameLayout.LayoutParams(-1, -1))
                        return panel
                    }
                    source = create()
                    original = descendants(source).filterIsInstance<FileManagerPanel>().single()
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
                    val second = descendants(source).filterIsInstance<FileManagerPanel>().single()
                    assertNotSame(original, second)
                    second.openLocation(beta.absolutePath)
                }
                await(scenario, "second directory") { recycler(source).adapter!!.itemCount == 10 }
                scenario.onActivity {
                    ctrl(source, KeyEvent.KEYCODE_TAB, shift = true)
                    assertSame(original, descendants(source).filterIsInstance<FileManagerPanel>().single())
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
                    assertSame(original, descendants(receiver).filterIsInstance<FileManagerPanel>().single())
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
                    assertSame(original, descendants(receiver).filterIsInstance<FileManagerPanel>().single())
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
    private fun recycler(view: View) = descendants(view).filterIsInstance<RecyclerView>().single()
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
