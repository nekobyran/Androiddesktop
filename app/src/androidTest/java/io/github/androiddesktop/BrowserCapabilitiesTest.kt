package io.github.androiddesktop

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserLibraryStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the HTML tool pages against the same live browser renderer and stores. */
@RunWith(AndroidJUnit4::class)
class BrowserCapabilitiesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun toolPagesUseHtmlAndPreserveTheLiveRenderer() {
        val context = instrumentation.targetContext
        check(context.packageName != "io.github.androiddesktop")
        val root = context.filesDir.canonicalFile
        val index = File(root, "browser-library.json")
        check(index.canonicalFile == index)
        val original = if (index.exists()) index.readBytes() else null
        try {
            exerciseBrowser()
        } finally {
            // The library and the renderer enqueue writes on a serial worker.
            val drained = CountDownLatch(1)
            BrowserLibraryStore.bookmarks(context) { drained.countDown() }
            check(drained.await(10, TimeUnit.SECONDS))
            check(index.parentFile == root && index.canonicalFile == index && index.name.isNotBlank())
            if (original != null) index.writeBytes(original)
            else if (index.exists()) check(index.delete())
        }
    }

    private fun exerciseBrowser() {
        withMigrationWindow { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            lateinit var page: WebView
            lateinit var shell: WebView
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                activity.setContentView(panel)
                shell = shellView(panel)
                page = activePage(panel)
            }
            await { js(shell, "document.body.classList.contains('at-home') && !!document.querySelector('.library-links')") == "true" }
            assertEquals("48px", js(shell, "getComputedStyle(document.querySelector('.home-search')).minHeight").trim('"'))
            recordWebApp(shell, "browser-desktop-home")
            scenario.onActivity { panel.applyBuiltinMode(DesktopDisplayMode.Android) }
            await { js(shell, "getComputedStyle(document.querySelector('.home-search')).minHeight") == "\"64px\"" }
            recordWebApp(shell, "browser-phone-home")
            scenario.onActivity {
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                page.loadDataWithBaseURL("https://capabilities.androiddesktop.invalid/",
                    "<title>Capabilities fixture</title><input value='draft'><p>needle needle</p>", "text/html", "UTF-8", null)
            }
            try {
                checkTools(scenario, panel, page, shell)
            } finally {
                scenario.onActivity { panel.dispose() }
            }
        }
    }

    private fun checkTools(
        scenario: androidx.test.core.app.ActivityScenario<MainActivity>,
        panel: AndroidDesktopBrowserPanel,
        page: WebView,
        shell: WebView,
    ) {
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
        js(shell, "showBrowserLibrary('bookmarks')")
        await { js(shell, "document.querySelector('.bookmark')?.shadowRoot?.styleSheets.length") == "2" }
        assertEquals("40px", js(shell, "getComputedStyle(document.querySelector('.bookmark')).height").trim('"'))
        js(shell, "document.querySelector('.bookmark').shadowRoot.querySelector('#menuButton').click()")
        assertEquals("true", js(shell, "!document.querySelector('.browser-record .browser-row-actions').hidden"))
        recordWebApp(shell, "browser-bookmarks")
        val visited = CountDownLatch(1)
        BrowserLibraryStore.visitHistory(instrumentation.targetContext, "https://capabilities.androiddesktop.invalid/",
            "Capabilities fixture", System.currentTimeMillis()) { result ->
            result.getOrThrow()
            visited.countDown()
        }
        assertTrue(visited.await(5, TimeUnit.SECONDS))
        scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_H) }
        await { js(shell, "document.getElementById('drawer-title').textContent") == "\"历史记录\"" }
        await { js(shell, "document.querySelector('.visit')?.shadowRoot?.styleSheets.length") == "2" }
        assertEquals("36px", js(shell, "getComputedStyle(document.querySelector('.visit').shadowRoot.querySelector('.website-icon')).width").trim('"'))
        assertEquals("capabilities.androiddesktop.invalid", js(shell,
            "document.querySelector('.visit').shadowRoot.querySelector('#domain').textContent").trim('"'))
        recordWebApp(shell, "browser-history")
        js(page, "window.open('about:blank','background-fixture')")
        await { js(shell, "document.querySelectorAll('[role=tab]').length") == "2" }
        scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_J) }
        await { js(shell, "document.getElementById('drawer-title').textContent") == "\"下载\"" }
        js(shell, "document.getElementById('close-drawer').click()")
        await { js(shell, "document.getElementById('drawer').hidden") == "true" }
        scenario.onActivity { panel.applyBuiltinMode(DesktopDisplayMode.Android) }
        await { js(shell, "document.body.classList.contains('phone') && !document.getElementById('mobile-tabs').hidden") == "true" }
        js(shell, "document.getElementById('mobile-tabs').click()")
        await { js(shell, "document.querySelectorAll('.phone-tab').length") == "2" }
        recordWebApp(shell, "browser-phone-tabs")
        js(shell, "document.querySelector('#tab-filter').value='capabilities';document.querySelector('#tab-filter').dispatchEvent(new Event('input'))")
        await { js(shell, "document.querySelectorAll('.phone-tab').length") == "1" }
        js(shell, "document.getElementById('close-drawer').click()")
        scenario.onActivity { panel.applyBuiltinMode(DesktopDisplayMode.Desktop) }
        await { js(shell, "document.getElementById('mobile-tabs').hidden") == "true" }
        js(shell, "document.querySelector('#tab-search').click()")
        await { js(shell, "document.querySelectorAll('.phone-tab').length") == "2" }
        recordWebApp(shell, "browser-desktop-tabs")
        js(shell, "document.querySelector('#close-drawer').click()")
        scenario.onActivity { assertSame(page, activePage(panel)) }
        assertEquals("73", js(page, "window.marker"))
        assertEquals("\"retained draft\"", js(page, "document.querySelector('input').value"))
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
