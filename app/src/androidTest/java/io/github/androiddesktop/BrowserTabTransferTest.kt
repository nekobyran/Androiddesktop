package io.github.androiddesktop

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserTabTransfer
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Exercises a live renderer, UI drag, ownership transfer and receiver callbacks together. */
@RunWith(AndroidJUnit4::class)
class BrowserTabTransferTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun dragPreservesDomAndFormAfterSourceDisposal() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var source: AndroidDesktopBrowserPanel
            lateinit var receiver: AndroidDesktopBrowserPanel
            lateinit var page: WebView
            lateinit var host: FrameLayout
            val panels = mutableListOf<AndroidDesktopBrowserPanel>()
            var closed = 0
            scenario.onActivity { activity ->
                host = FrameLayout(activity)
                activity.setContentView(host)
                fun create(transfer: BrowserTabTransfer? = null): AndroidDesktopBrowserPanel {
                    lateinit var panel: AndroidDesktopBrowserPanel
                    panel = AndroidDesktopBrowserPanel(
                        activity, dialogHost = activity, onOpenDownloadedFile = {}, initialTab = transfer,
                        onDetachTab = { receiver = create(it) },
                        onOpenNewWindow = { create() },
                        onCloseWindow = { closed++; panel.dispose(); host.removeView(panel) },
                    )
                    panels += panel
                    host.addView(panel, FrameLayout.LayoutParams(-1, -1))
                    return panel
                }
                source = create()
                source.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 0, KeyEvent.META_CTRL_ON))
                val address = descendants(source).filterIsInstance<EditText>().first()
                address.setText("https://fixture.androiddesktop.invalid/")
                address.onEditorAction(EditorInfo.IME_ACTION_GO)
                page = descendants(source).filterIsInstance<WebView>().last()
                page.loadDataWithBaseURL("https://fixture.androiddesktop.invalid/", FIXTURE, "text/html", "UTF-8", null)
            }
            await("fixture page") { js(page, "document.title") == "\"Transfer fixture\"" }
            js(page, "document.querySelector('input').value='unsaved form'; window.liveMarker=73; sessionStorage.setItem('draft','local draft'); window.scrollTo(0,560)")
            val before = readState(page)
            assertEquals("unsaved form", before.getString("form"))
            assertEquals(73, before.getInt("marker"))
            assertTrue(before.getInt("scroll") > 0)
            scenario.onActivity { activity ->
                val description = activity.getString(R.string.browser_tab_title, "Transfer fixture")
                val chip = descendants(source).single { it.contentDescription == description }
                dragOut(chip)
                assertSame(page, descendants(receiver).filterIsInstance<WebView>().last())
                assertEquals(1, tabCount(source))
                assertEquals(1, tabCount(receiver))
                source.dispose()
                host.removeView(source)
            }
            assertEquals(before.toString(), readState(page).toString())
            js(page, "document.title='Moved fixture'")
            await("receiver title callback") {
                var updated = false
                scenario.onActivity { activity ->
                    updated = descendants(receiver).any { it.contentDescription == activity.getString(R.string.browser_tab_title, "Moved fixture") }
                }
                updated
            }
            // Popups must be created by the receiving panel after its source has been disposed.
            js(page, "window.open('about:blank','child')")
            await("receiver popup callback") {
                var count = 0
                scenario.onActivity { count = tabCount(receiver) }
                count == 2
            }
            lateinit var popup: WebView
            scenario.onActivity { popup = descendants(receiver).filterIsInstance<WebView>().last() }
            js(popup, "window.close()")
            await("receiver popup close") {
                var count = 0
                scenario.onActivity { count = tabCount(receiver) }
                count == 1
            }
            // The final tab can transfer too: source disposal must not destroy the moved renderer.
            scenario.onActivity { activity ->
                val chip = descendants(receiver).single { it.contentDescription == activity.getString(R.string.browser_tab_title, "Moved fixture") }
                dragOut(chip)
                assertSame(page, descendants(receiver).filterIsInstance<WebView>().last())
                assertEquals(1, closed)
            }
            assertEquals(before.toString(), readState(page).toString())
            js(page, "window.scrollTo(0,0)")
            val visual = CountDownLatch(1)
            instrumentation.runOnMainSync {
                page.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        page.postOnAnimation { page.postOnAnimation { visual.countDown() } }
                    }
                })
            }
            assertTrue("Browser visual frame timed out", visual.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            val image = instrumentation.uiAutomation.takeScreenshot()
            val output = File(instrumentation.targetContext.getExternalFilesDir(null), "browser-live-transfer.png")
            output.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            android.util.Log.i("AndroiddesktopBrowserTest", "LIVE_TRANSFER_OK form=preserved marker=73 storage=preserved scroll=${before.getInt("scroll")} sameWebView=true receiverPopup=true lastTab=true screenshot=${output.name}")
            scenario.onActivity { panels.forEach { it.dispose() } }
        }
    }

    @Test
    fun homeDraftTransfersAndReceiverAnswersSearch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var source: AndroidDesktopBrowserPanel
            lateinit var receiver: AndroidDesktopBrowserPanel
            val panels = mutableListOf<AndroidDesktopBrowserPanel>()
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.setContentView(host)
                fun create(transfer: BrowserTabTransfer? = null): AndroidDesktopBrowserPanel {
                    lateinit var panel: AndroidDesktopBrowserPanel
                    panel = AndroidDesktopBrowserPanel(
                        activity, dialogHost = activity, onOpenDownloadedFile = {}, initialTab = transfer,
                        onDetachTab = { receiver = create(it) },
                        onOpenNewWindow = { create() },
                        onCloseWindow = { panel.dispose(); host.removeView(panel) },
                    )
                    panels += panel
                    host.addView(panel, FrameLayout.LayoutParams(-1, -1))
                    return panel
                }
                source = create()
            }
            lateinit var draft: EditText
            scenario.onActivity { activity ->
                draft = findByTag(source, "androiddesktop.browser.home.search") as EditText
                draft.setText("draft query")
                draft.setSelection(3, 8)
            }
            scenario.onActivity { activity ->
                val chip = descendants(source).single {
                    it.contentDescription == activity.getString(R.string.browser_tab_title, activity.getString(R.string.browser_new_tab))
                }
                dragOut(chip)
            }
            scenario.onActivity { activity ->
                val transferred = findByTag(receiver, "androiddesktop.browser.home.search") as EditText
                assertSame(draft, transferred)
                assertEquals("draft query", transferred.text.toString())
                assertEquals(3, transferred.selectionStart)
                assertEquals(8, transferred.selectionEnd)
                source.dispose()
            }
            // The receiving panel must own the search action: submitting it navigates in this window.
            scenario.onActivity { activity ->
                val transferred = findByTag(receiver, "androiddesktop.browser.home.search") as EditText
                transferred.onEditorAction(EditorInfo.IME_ACTION_GO)
                val address = descendants(receiver).filterIsInstance<EditText>().first { it !== transferred }
                assertTrue("Receiver address bar did not receive the search result", address.text.toString().contains("draft"))
            }
            scenario.onActivity { panels.forEach { it.dispose() } }
        }
    }

    @Test
    fun narrowAndShortWindowsKeepEveryActionReachable() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val panel = AndroidDesktopBrowserPanel(activity, dialogHost = activity, onOpenDownloadedFile = {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                val host = FrameLayout(activity)
                activity.setContentView(host)
                host.addView(panel, FrameLayout.LayoutParams(-1, -1))

                host.measure(
                    View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY),
                )
                host.layout(0, 0, 1200, 700)
                assertEquals(4, toolbarActionCount(panel))

                host.measure(
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                host.layout(0, 0, 360, 640)
                assertEquals(0, toolbarActionCount(panel))

                host.measure(
                    View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(205, View.MeasureSpec.EXACTLY),
                )
                host.layout(0, 0, 1100, 205)
                assertEquals(0, toolbarActionCount(panel))

                // The home search field never exceeds the window and never loses its instance.
                host.measure(
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                host.layout(0, 0, 360, 640)
                val search = findByTag(panel, "androiddesktop.browser.home.search")
                assertTrue("Home search field overflows a narrow window", search.width <= 360)
                panel.dispose()
            }
        }
    }

    @Test
    fun reorderFollowsPointerAndCancelRetainsOriginalOrder() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            lateinit var dragged: View
            lateinit var original: List<View>
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                repeat(2) { ctrl(panel, KeyEvent.KEYCODE_T) }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                original = chipViews(panel)
                dragged = original.last()
                val delta = -230f * panel.resources.displayMetrics.density
                send(dragged, MotionEvent.ACTION_DOWN, 24f, 24f)
                send(dragged, MotionEvent.ACTION_MOVE, 24f + delta, 24f)
                assertEquals(delta, dragged.translationX, 1.5f)
                assertEquals(original, chipViews(panel))
                send(dragged, MotionEvent.ACTION_CANCEL, 24f + delta, 24f)
            }
            await("cancel restores translations") {
                var settled = false
                scenario.onActivity { settled = original.all { abs(it.translationX) < 0.5f && abs(it.translationY) < 0.5f } }
                settled
            }
            scenario.onActivity { assertEquals(original, chipViews(panel)); panel.dispose() }
        }
    }

    @Test
    fun keyboardSelectionAndDragReorderKeepStableChips() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val panel = AndroidDesktopBrowserPanel(activity, dialogHost = activity, onOpenDownloadedFile = {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                repeat(2) { panel.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 0, KeyEvent.META_CTRL_ON)) }
                panel.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, 1200, 700)
                val chips = descendants(panel).filter { it.contentDescription?.startsWith("标签页 ") == true }.toList()
                assertEquals(3, chips.size)
                panel.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_CTRL_ON))
                assertTrue(chips.first().isSelected)
                val density = activity.resources.displayMetrics.density
                touchDrag(chips.first(), 230f * density, 0f)
                val reordered = descendants(panel).filter { it.contentDescription?.startsWith("标签页 ") == true }.toList()
                assertSame(chips.first(), reordered[1])
                assertEquals(chips.toSet(), reordered.toSet())
                panel.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W, 0, KeyEvent.META_CTRL_ON))
                assertEquals(2, tabCount(panel))
                panel.dispose()
            }
        }
    }

    @Test
    fun touchSwipeScrollsOverflowingTabsWithoutReorderingThem() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(FrameLayout(activity).apply { addView(panel, FrameLayout.LayoutParams(360, 600)) })
                repeat(6) { ctrl(panel, KeyEvent.KEYCODE_T) }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val scroll = panel.javaClass.getDeclaredField("tabScroll").apply { isAccessible = true }.get(panel) as android.widget.HorizontalScrollView
                scroll.scrollTo(Int.MAX_VALUE, 0)
                val before = scroll.scrollX
                assertTrue(before > 0)
                val order = chipViews(panel)
                val title = descendants(order.last()).filterIsInstance<TextView>().first { it !is com.google.android.material.button.MaterialButton }
                val titleLocation = IntArray(2).also(title::getLocationOnScreen)
                val scrollLocation = IntArray(2).also(scroll::getLocationOnScreen)
                val x = titleLocation[0] - scrollLocation[0] + title.width / 2f
                val y = titleLocation[1] - scrollLocation[1] + title.height / 2f
                val start = SystemClock.uptimeMillis()
                listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).forEachIndexed { i, action ->
                    val event = MotionEvent.obtain(start, start + i * 24L, action, x + i * (scroll.width - 12f - x) / 4, y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    scroll.dispatchTouchEvent(event); event.recycle()
                }
                assertTrue("Touch swipe was intercepted by tab reorder", scroll.scrollX < before)
                assertEquals(order, chipViews(panel))
                panel.dispose()
            }
        }
    }

    private fun readState(page: WebView): JSONObject = JSONObject(JSONTokener(js(page,
        "JSON.stringify({form:document.querySelector('input').value,marker:window.liveMarker,storage:sessionStorage.getItem('draft'),scroll:Math.round(window.scrollY)})"
    )).nextValue() as String)

    private fun js(page: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync { page.evaluateJavascript(code) { result = it; latch.countDown() } }
        assertTrue("WebView JavaScript callback timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            instrumentation.waitForIdleSync()
            SystemClock.sleep(40)
        }
        fail("Timed out: $stage")
    }

    private fun tabCount(panel: AndroidDesktopBrowserPanel): Int = descendants(panel).count { it.contentDescription?.startsWith("标签页 ") == true }
    private fun ctrl(panel: View, key: Int) {
        panel.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_CTRL_ON))
    }
    private fun chipViews(panel: AndroidDesktopBrowserPanel): List<View> =
        descendants(panel).filter { it.contentDescription?.startsWith("标签页 ") == true }.toList()
    private fun toolbarActionCount(panel: AndroidDesktopBrowserPanel): Int =
        descendants(panel).count { it.contentDescription in setOf("后退", "前进", "刷新", "主页") }
    private fun findByTag(panel: AndroidDesktopBrowserPanel, tag: String): View =
        descendants(panel).first { it.tag == tag }
    private fun send(view: View, action: Int, x: Float, y: Float) {
        val start = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(start, start, action, x, y, 0)
        event.source = InputDevice.SOURCE_MOUSE
        view.dispatchTouchEvent(event)
        event.recycle()
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun dragOut(view: View) = touchDrag(view, 0f, 90f * view.resources.displayMetrics.density)
    private fun touchDrag(view: View, dx: Float, dy: Float) {
        val start = SystemClock.uptimeMillis()
        for ((index, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
            val event = MotionEvent.obtain(start, start + index * 24, action, 24f + if (index == 0) 0f else dx, 24f + if (index == 0) 0f else dy, 0)
            event.source = InputDevice.SOURCE_MOUSE
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }
    private companion object {
        const val FIXTURE = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><title>Transfer fixture</title></head><body style="font:20px sans-serif;background:#eef3ff;color:#172544"><h1>Live tab transfer</h1><input value="initial"><p>Form and JavaScript state must remain in this renderer.</p><div style="height:4000px;background:linear-gradient(#eef3ff,#abbefa)"></div></body></html>"""
    }
}
