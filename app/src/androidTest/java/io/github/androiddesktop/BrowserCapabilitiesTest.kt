package io.github.androiddesktop

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserLibraryStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the HTML tool pages against the same live browser renderer and stores. */
@RunWith(AndroidJUnit4::class)
class BrowserCapabilitiesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun toolPagesUseHtmlAndPreserveTheLiveRenderer() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            lateinit var page: WebView
            lateinit var shell: WebView
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                shell = shellView(panel)
                page = activePage(panel)
                page.loadDataWithBaseURL("https://capabilities.androiddesktop.invalid/",
                    "<title>Capabilities fixture</title><input value='draft'><p>needle needle</p>", "text/html", "UTF-8", null)
            }
            await { js(page, "document.title") == "\"Capabilities fixture\"" }
            await { js(shell, "!!document.getElementById('plugins') && !document.getElementById('plugins').disabled") == "true" }
            js(page, "window.marker=73; document.querySelector('input').value='retained draft'")
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_F) }
            await { js(shell, "!document.getElementById('browser-find').hidden") == "true" }
            js(shell, "(()=>{const e=document.getElementById('browser-find-input');e.value='needle';e.dispatchEvent(new Event('input',{bubbles:true}));})()")
            await { js(shell, "document.getElementById('browser-find-count').textContent") == "\"1/2\"" }
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_D) }
            val saved = CountDownLatch(1)
            var bookmarked = false
            BrowserLibraryStore.bookmarks(instrumentation.targetContext) { result ->
                bookmarked = result.getOrThrow().any { it.title == "Capabilities fixture" }
                saved.countDown()
            }
            assertTrue(saved.await(5, TimeUnit.SECONDS))
            assertTrue(bookmarked)
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_H) }
            await { js(shell, "document.getElementById('drawer-title').textContent") == "\"历史记录\"" }
            js(page, "window.open('about:blank','background-fixture')")
            await { js(shell, "document.querySelectorAll('[role=tab]').length") == "2" }
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_J) }
            await { js(shell, "document.getElementById('drawer-title').textContent") == "\"下载\"" }
            js(shell, "document.getElementById('close-drawer').click()")
            await { js(shell, "document.getElementById('drawer').hidden") == "true" }
            scenario.onActivity { assertSame(page, activePage(panel)) }
            assertEquals("73", js(page, "window.marker"))
            assertEquals("\"retained draft\"", js(page, "document.querySelector('input').value"))
            scenario.onActivity { panel.dispose() }
        }
    }

    private fun shellView(panel: AndroidDesktopBrowserPanel): WebView {
        val host = panel.javaClass.getDeclaredField("shell").apply { isAccessible = true }.get(panel)
        return host.javaClass.getDeclaredField("view").apply { isAccessible = true }.get(host) as WebView
    }
    private fun activePage(panel: AndroidDesktopBrowserPanel): WebView {
        val tab = panel.javaClass.getDeclaredField("activeTab").apply { isAccessible = true }.get(panel)
        return tab.javaClass.getDeclaredField("webView").apply { isAccessible = true }.get(tab) as WebView
    }
    private fun ctrl(view: View, key: Int) {
        view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_CTRL_ON))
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
