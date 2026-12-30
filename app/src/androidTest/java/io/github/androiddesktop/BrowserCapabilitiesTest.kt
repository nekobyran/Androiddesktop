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

    @Test fun wideDesktopAndPhoneChromeFitTheirWindows() {
        check(instrumentation.targetContext.packageName.endsWith(".builtinui"))
        withMigrationWindow { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            lateinit var shell: WebView
            var oldOrientation = 0
            scenario.onActivity { activity ->
                oldOrientation = activity.requestedOrientation
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                activity.setContentView(panel)
                shell = shellView(panel)
            }
            try {
                await { js(shell, "innerWidth > innerHeight && document.body.classList.contains('at-home') && document.querySelector('.tab')?.offsetWidth > 0") == "true" }
                scenario.onActivity {
                    ctrl(panel, KeyEvent.KEYCODE_T)
                    ctrl(panel, KeyEvent.KEYCODE_T)
                    ctrl(panel, KeyEvent.KEYCODE_1)
                }
                await { js(shell, "document.querySelectorAll('.tab').length===3 && document.querySelector('.tab').getAttribute('aria-selected')==='true'") == "true" }
                assertEquals("true", js(shell, "document.querySelector('#browser-address').clientWidth > 300 && document.body.scrollWidth===innerWidth"))
                recordWebApp(shell, "browser-wide-home")
                scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_9) }
                await { js(shell, "document.querySelector('.tab:last-child').getAttribute('aria-selected')==='true'") == "true" }
                js(shell, "document.querySelector('.tab').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:125,clientY:30}))")
                await { js(shell, "!document.querySelector('#tab-menu').hidden && !document.querySelector('[data-tab-action=detach]').disabled") == "true" }
                recordWebApp(shell, "browser-wide-tab-menu")
                js(shell, "document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}));document.querySelector('#browser-menu-button').click()")
                await { js(shell, "document.querySelector('#browser-menu').getBoundingClientRect().height>0 && document.querySelector('#browser-menu').getBoundingClientRect().bottom<=innerHeight") == "true" }
                recordWebApp(shell, "browser-wide-menu")
                js(shell, "document.querySelector('#browser-menu-button').click();document.querySelector('#tab-search').click()")
                await { js(shell, "document.querySelectorAll('.phone-tab').length===3 && !document.querySelector('#tab-filter').hidden") == "true" }
                recordWebApp(shell, "browser-wide-tabs")
                js(shell, "document.querySelector('#close-drawer').click()")
                scenario.onActivity { activity ->
                    activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    panel.applyBuiltinMode(DesktopDisplayMode.Android)
                }
                await { js(shell, "innerWidth < innerHeight && document.body.classList.contains('phone') && document.querySelector('#browser-address').placeholder.endsWith('网址')") == "true" }
                assertEquals("true", js(shell, """
                    (() => {
                      const input = document.getElementById('browser-address');
                      const metrics = document.createElement('canvas').getContext('2d');
                      metrics.font = getComputedStyle(input).font;
                      return metrics.measureText(input.placeholder).width <= input.clientWidth &&
                        document.body.scrollWidth === innerWidth;
                    })()
                """.trimIndent()))
                recordWebApp(shell, "browser-portrait-home")
                js(shell, "document.querySelector('#mobile-tabs').click()")
                await { js(shell, "document.querySelectorAll('.phone-tab').length===3") == "true" }
                recordWebApp(shell, "browser-portrait-tabs")
                js(shell, "document.querySelector('#close-drawer').click();showNotice('已添加到收藏夹');showBrowserLibrary('bookmarks')")
                await { js(shell, "document.querySelector('#notice').hidden && document.querySelector('.library-nav')!==null") == "true" }
            } finally {
                scenario.onActivity { activity ->
                    panel.dispose()
                    activity.requestedOrientation = oldOrientation
                }
            }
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
            checkDesktopChrome(shell)
            recordWebApp(shell, "browser-desktop-home")
            scenario.onActivity { panel.applyBuiltinMode(DesktopDisplayMode.Android) }
            await { js(shell, "getComputedStyle(document.querySelector('.home-search')).minHeight") == "\"64px\"" }
            await { js(shell, "document.querySelector('.tab-strip').offsetHeight===0 && document.querySelector('#bookmarks-bar').hidden") == "true" }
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

    private fun checkDesktopChrome(shell: WebView) {
        await { js(shell, "typeof window.browserChrome === 'object' && document.querySelector('.tab').offsetWidth > 0") == "true" }
        assertEquals("true", js(shell, "document.querySelector('.tab-strip').offsetHeight === 40 && document.querySelector('.browser-toolbar').offsetHeight === 46"))
        js(shell, "document.querySelector('#browser-menu-button').click()")
        await { js(shell, "!document.querySelector('#browser-menu').hidden") == "true" }
        recordWebApp(shell, "browser-menu")
        val hidden = js(shell, "document.querySelector('#bookmarks-bar').hidden")
        js(shell, "document.querySelector('#toggle-bar').click()")
        await { js(shell, "document.querySelector('#bookmarks-bar').hidden") != hidden }
        js(shell, "document.querySelector('#browser-menu-button').click();document.querySelector('#toggle-bar').click()")
        await { js(shell, "document.querySelector('#bookmarks-bar').hidden") == hidden }
        js(shell, "document.querySelector('.tab').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:95,clientY:28}))")
        await { js(shell, "!document.querySelector('#tab-menu').hidden") == "true" }
        recordWebApp(shell, "browser-tab-menu")
        js(shell, "document.querySelector('[data-tab-action=duplicate]').click()")
        await { js(shell, "document.querySelectorAll('.tab').length") == "2" }
        js(shell, "document.querySelector('.tab[aria-selected=true]').dispatchEvent(new MouseEvent('auxclick',{button:1,bubbles:true}))")
        await { js(shell, "document.querySelectorAll('.tab').length") == "1" }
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
        await { js(shell, "document.querySelector('#saved-links').textContent.includes('Capabilities fixture')") == "true" }
        js(shell, "document.querySelector('#browser-find-close').click()")
        await { js(shell, "document.querySelector('#browser-find').hidden") == "true" }
        js(shell, "(()=>{const input=document.querySelector('#browser-address'); input.focus(); input.value='capabilities'; input.dispatchEvent(new Event('input'));})()")
        await { js(shell, "document.querySelector('#address-results .bookmark-match')?.textContent.includes('Capabilities fixture')") == "true" }
        js(shell, "document.querySelector('#browser-address').dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowDown'}))")
        assertEquals("address-match-1", js(shell, "document.querySelector('#browser-address').getAttribute('aria-activedescendant')").trim('"'))
        js(shell, "document.querySelector('#browser-address').dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))")
        await { js(shell, "document.querySelector('#address-results').hidden") == "true" }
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
