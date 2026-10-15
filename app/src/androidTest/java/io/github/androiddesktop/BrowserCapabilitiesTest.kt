package io.github.androiddesktop

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserDownloadsPanel
import io.github.androiddesktop.browser.BrowserLibraryPanel
import io.github.androiddesktop.browser.BrowserLibraryStore
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class BrowserCapabilitiesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    @Test fun toolPagesUseFullHeightAndPreserveTheLiveRenderer() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            lateinit var page: WebView
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                page = panel.javaClass.getDeclaredField("activeTab").apply { isAccessible = true }.get(panel).let { tab ->
                    tab.javaClass.getDeclaredField("webView").apply { isAccessible = true }.get(tab) as WebView
                }
                page.loadDataWithBaseURL("https://capabilities.androiddesktop.invalid/", "<title>Capabilities fixture</title><input value='draft'><p>needle needle</p>", "text/html", "UTF-8", null)
            }
            await { js(page, "document.title") == "\"Capabilities fixture\"" }
            js(page, "window.marker=73; document.querySelector('input').value='retained draft'")
            scenario.onActivity {
                ctrl(panel, KeyEvent.KEYCODE_F)
                val query = descendants(panel).single { it.contentDescription == "browser-find-query" } as EditText
                assertTrue(query.isShown)
                query.setText("needle")
                ctrl(panel, KeyEvent.KEYCODE_D)
            }
            await {
                var found = false
                scenario.onActivity { found = descendants(panel).filterIsInstance<TextView>().any { it.text.toString() == "1/2" } }
                found
            }
            val saved = CountDownLatch(1)
            var bookmarked = false
            BrowserLibraryStore.bookmarks(instrumentation.targetContext) { result ->
                bookmarked = result.getOrThrow().any { it.title == "Capabilities fixture" }
                saved.countDown()
            }
            assertTrue(saved.await(5, TimeUnit.SECONDS))
            assertTrue(bookmarked)
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_H) }
            js(page, "window.open('about:blank','background-fixture')")
            await {
                var count = 0
                scenario.onActivity { count = descendants(panel).count { it.contentDescription?.startsWith("标签页 ") == true } }
                count == 2
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val library = descendants(panel).filterIsInstance<BrowserLibraryPanel>().single()
                assertEquals(panel.height, library.height)
                panel.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
                ctrl(panel, KeyEvent.KEYCODE_J)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val downloads = descendants(panel).filterIsInstance<BrowserDownloadsPanel>().single()
                assertEquals(panel.height, downloads.height)
                panel.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { assertSame(page, descendants(panel).filterIsInstance<WebView>().single()) }
            assertEquals("73", js(page, "window.marker"))
            assertEquals("\"retained draft\"", js(page, "document.querySelector('input').value"))
            val image = instrumentation.uiAutomation.takeScreenshot()
            val output = File(instrumentation.targetContext.getExternalFilesDir(null), "browser-capabilities.png")
            output.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            scenario.onActivity { panel.dispose() }
        }
    }
    private fun ctrl(view: View, key: Int) { view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_CTRL_ON)) }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun js(page: WebView, script: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync { page.evaluateJavascript(script) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return result
    }
    private fun await(check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < end) { if (check()) return; SystemClock.sleep(40) }
        fail("Browser fixture did not load")
    }
}
