package io.github.androiddesktop

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import io.github.androiddesktop.browser.BrowserTabTransfer
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the HTML tab controls, platform gestures and live WebView ownership. */
@RunWith(AndroidJUnit4::class)
class BrowserTabTransferTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private lateinit var previousSettings: DesktopCustomization

    @org.junit.Before fun desktopTabs() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        previousSettings = store.load()
        store.save(store.load(DesktopDisplayMode.Desktop))
    }

    @org.junit.After fun restoreMode() {
        DesktopCustomizationStore(instrumentation.targetContext).save(previousSettings)
    }

    @Test fun managedTabFollowsAndRedocksBeforeRelease() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val saved = store.load()
        store.save(saved.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Freeform))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                lateinit var source: AndroidDesktopBrowserPanel
                scenario.onActivity {
                    host = it.widgetOwner
                    host.addWindow(host.browserApp(), DisplayMode.PlaceholderSurface, "验收浏览器标签", allowDuplicate = true)
                    source = host.browserPanels.values.last()
                }
                val shell = shellView(source)
                awaitShell(shell)
                val before = tabIds(shell)
                val page = activePage(source)
                fun floating(): Boolean {
                    var found = false
                    instrumentation.runOnMainSync {
                        val layer = host.windowLayer
                        found = (0 until layer.childCount).any { layer.getChildAt(it).contentDescription == "正在拖动标签窗口" }
                    }
                    return found
                }
                val gesture = tabGesture(shell, 0)
                sendGesture(shell, gesture, MotionEvent.ACTION_DOWN, 0f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
                await("pointer captured") { js(shell, "browserDrag !== null") == "true" }
                sendGesture(shell, gesture, MotionEvent.ACTION_MOVE, 0f, 96f, InputDevice.SOURCE_TOUCHSCREEN)
                await("floating browser") { floating() }
                sendGesture(shell, gesture, MotionEvent.ACTION_MOVE, 0f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
                await("return to strip") { !floating() }
                sendGesture(shell, gesture, MotionEvent.ACTION_UP, 0f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
                assertSame(page, activePage(source))
                assertEquals(before, tabIds(shell))
            }
        } finally {
            store.save(saved)
        }
    }

    @Test fun dragPreservesDomAndFormAfterSourceDisposal() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var source: AndroidDesktopBrowserPanel
            lateinit var page: WebView
            var receiver: AndroidDesktopBrowserPanel? = null
            val panels = mutableListOf<AndroidDesktopBrowserPanel>()
            var closed = 0
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.setContentView(host)
                fun create(transfer: BrowserTabTransfer? = null): AndroidDesktopBrowserPanel {
                    lateinit var panel: AndroidDesktopBrowserPanel
                    panel = AndroidDesktopBrowserPanel(activity, activity, {}, initialTab = transfer,
                        onDetachTab = { receiver = create(it) }, onOpenNewWindow = { create() },
                        onCloseWindow = { closed++; panel.dispose(); host.removeView(panel) })
                    panels += panel
                    host.addView(panel, FrameLayout.LayoutParams(-1, -1))
                    return panel
                }
                source = create()
                ctrl(source, KeyEvent.KEYCODE_T)
                page = activePage(source)
                page.loadDataWithBaseURL("https://fixture.androiddesktop.invalid/", FIXTURE, "text/html", "UTF-8", null)
            }
            await("fixture") { js(page, "document.title") == "\"Transfer fixture\"" }
            val sourceShell = shellView(source)
            awaitShell(sourceShell)
            await("tab title") { js(sourceShell, "document.querySelectorAll('[role=tab]')[1].textContent.includes('Transfer fixture')") == "true" }
            js(page, "document.querySelector('input').value='unsaved form';window.liveMarker=73;sessionStorage.setItem('draft','local draft');window.scrollTo(0,560)")
            val before = readState(page)
            assertEquals("unsaved form", before.getString("form"))
            assertEquals(73, before.getInt("marker"))
            assertTrue(before.getInt("scroll") > 0)
            dragTab(sourceShell, 1, 0f, 90f)
            await("receiver") { receiver != null }
            val firstReceiver = requireNotNull(receiver)
            awaitShell(shellView(firstReceiver))
            scenario.onActivity { assertSame(page, activePage(firstReceiver)); source.dispose() }
            assertEquals(before.toString(), readState(page).toString())
            js(page, "document.title='Moved fixture'")
            await("receiver title") { js(shellView(firstReceiver), "document.querySelector('[role=tab]').textContent.includes('Moved fixture')") == "true" }
            js(page, "window.open('about:blank','child')")
            await("receiver popup") { tabIds(shellView(firstReceiver)).size == 2 }
            val popup = activePage(firstReceiver)
            js(popup, "window.close()")
            await("popup close") { tabIds(shellView(firstReceiver)).size == 1 }
            receiver = null
            dragTab(shellView(firstReceiver), 0, 0f, 90f)
            await("last tab receiver") { receiver != null && closed == 1 }
            val finalReceiver = requireNotNull(receiver)
            awaitShell(shellView(finalReceiver))
            scenario.onActivity { assertSame(page, activePage(finalReceiver)) }
            assertEquals(before.toString(), readState(page).toString())
            scenario.onActivity { panels.forEach { it.dispose() } }
        }
    }

    @Test fun homeDraftTransfersAndReceiverAnswersSearch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var source: AndroidDesktopBrowserPanel
            var receiver: AndroidDesktopBrowserPanel? = null
            val panels = mutableListOf<AndroidDesktopBrowserPanel>()
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.setContentView(host)
                fun create(transfer: BrowserTabTransfer? = null): AndroidDesktopBrowserPanel {
                    lateinit var panel: AndroidDesktopBrowserPanel
                    panel = AndroidDesktopBrowserPanel(activity, activity, {}, initialTab = transfer,
                        onDetachTab = { receiver = create(it) }, onOpenNewWindow = { create() },
                        onCloseWindow = { panel.dispose(); host.removeView(panel) })
                    panels += panel
                    host.addView(panel, FrameLayout.LayoutParams(-1, -1))
                    return panel
                }
                source = create()
            }
            val sourceShell = shellView(source)
            awaitShell(sourceShell)
            js(sourceShell, "(()=>{const e=document.getElementById('browser-home-input');e.value='draft query';e.setSelectionRange(3,8);e.dispatchEvent(new Event('input',{bubbles:true}));})()")
            await("draft recorded") {
                var saved = false
                scenario.onActivity {
                    val input = homeDraft(source)
                    saved = input.text.toString() == "draft query" && input.selectionStart == 3 && input.selectionEnd == 8
                }
                saved
            }
            dragTab(sourceShell, 0, 0f, 90f)
            await("home transfer") { receiver != null }
            val target = requireNotNull(receiver)
            val targetShell = shellView(target)
            awaitShell(targetShell)
            await("draft restored") { js(targetShell, "document.getElementById('browser-home-input').value") == "\"draft query\"" }
            assertEquals("3", js(targetShell, "document.getElementById('browser-home-input').selectionStart"))
            assertEquals("8", js(targetShell, "document.getElementById('browser-home-input').selectionEnd"))
            js(targetShell, "document.getElementById('browser-home-form').dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}))")
            await("receiver search") { js(targetShell, "document.getElementById('browser-address').value.includes('draft')") == "true" }
            scenario.onActivity { panels.forEach { it.dispose() } }
        }
    }

    @Test fun narrowAndShortWindowsKeepEveryActionReachable() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            lateinit var host: FrameLayout
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                host = FrameLayout(activity)
                activity.setContentView(host)
                host.addView(panel, FrameLayout.LayoutParams(-1, -1))
            }
            val shell = shellView(panel)
            awaitShell(shell)
            fun resize(width: Int, height: Int) {
                scenario.onActivity {
                    host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    host.layout(0, 0, width, height)
                }
            }
            resize(1200, 700)
            await("wide controls") { js(shell, "document.getElementById('browser-address').getBoundingClientRect().width > 0") == "true" }
            resize(360, 640)
            await("narrow controls") { js(shell, "document.getElementById('browser-home-input').getBoundingClientRect().width <= window.innerWidth") == "true" }
            assertEquals("true", js(shell, "!!document.querySelector('[data-browser-command=\"browser.forward\"]') && !!document.querySelector('[data-browser-command=\"browser.home\"]')"))
            resize(1100, 205)
            await("short controls") { js(shell, "document.getElementById('browser-address').getBoundingClientRect().width > 0") == "true" }
            scenario.onActivity { panel.dispose() }
        }
    }

    @Test fun reorderFollowsPointerAndCancelRetainsOriginalOrder() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                repeat(2) { ctrl(panel, KeyEvent.KEYCODE_T) }
            }
            val shell = shellView(panel)
            awaitShell(shell)
            await("three tabs") { tabIds(shell).size == 3 }
            val before = tabIds(shell)
            val gesture = tabGesture(shell, 2)
            sendGesture(shell, gesture, MotionEvent.ACTION_DOWN, 0f, 0f)
            sendGesture(shell, gesture, MotionEvent.ACTION_MOVE, -120f, 0f)
            await("drag follows pointer") { js(shell, "document.querySelectorAll('[role=tab]')[2].style.transform !== ''") == "true" }
            assertEquals(before, tabIds(shell))
            sendGesture(shell, gesture, MotionEvent.ACTION_CANCEL, -120f, 0f)
            await("cancel") { js(shell, "document.querySelectorAll('[role=tab]')[2].style.transform === ''") == "true" }
            assertEquals(before, tabIds(shell))
            scenario.onActivity { panel.dispose() }
        }
    }

    @Test fun keyboardSelectionAndDragReorderKeepStableTabs() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                repeat(2) { ctrl(panel, KeyEvent.KEYCODE_T) }
            }
            val shell = shellView(panel)
            awaitShell(shell)
            await("three tabs") { tabIds(shell).size == 3 }
            val original = tabIds(shell)
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_TAB) }
            await("keyboard selects first") { selectedId(shell) == original.first() }
            dragTab(shell, 0, 210f, 0f)
            await("reordered") { tabIds(shell) == listOf(original[1], original[0], original[2]) }
            scenario.onActivity { ctrl(panel, KeyEvent.KEYCODE_W) }
            await("close selected") { tabIds(shell).size == 2 }
            scenario.onActivity { panel.dispose() }
        }
    }

    @Test fun touchSwipeScrollsOverflowingTabsWithoutReorderingThem() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(FrameLayout(activity).apply { addView(panel, FrameLayout.LayoutParams(360, 600)) })
                repeat(6) { ctrl(panel, KeyEvent.KEYCODE_T) }
            }
            val shell = shellView(panel)
            awaitShell(shell)
            await("overflow tabs") { tabIds(shell).size == 7 }
            val original = tabIds(shell)
            js(shell, "document.getElementById('browser-tabs').scrollLeft=9999")
            assertEquals("true", js(shell, "document.getElementById('browser-tabs').scrollLeft > 0"))
            val before = js(shell, "document.getElementById('browser-tabs').scrollLeft").toDouble()
            val gesture = tabGesture(shell, 6)
            sendGesture(shell, gesture, MotionEvent.ACTION_DOWN, 0f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
            sendGesture(shell, gesture, MotionEvent.ACTION_MOVE, 55f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
            sendGesture(shell, gesture, MotionEvent.ACTION_MOVE, 110f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
            sendGesture(shell, gesture, MotionEvent.ACTION_UP, 110f, 0f, InputDevice.SOURCE_TOUCHSCREEN)
            await("touch scroll") { js(shell, "document.getElementById('browser-tabs').scrollLeft").toDouble() < before }
            assertEquals(original, tabIds(shell))
            scenario.onActivity { panel.dispose() }
        }
    }

    private data class Gesture(val downTime: Long, val x: Float, val y: Float, val scale: Float)

    private fun tabGesture(shell: WebView, index: Int): Gesture {
        await("visible tab $index") {
            js(shell, "document.querySelectorAll('[role=tab]')[$index]?.offsetWidth > 0") == "true"
        }
        val rect = JSONObject(jsonString(js(shell, "(()=>{const r=document.querySelectorAll('[role=tab]')[" + index + "].getBoundingClientRect();return JSON.stringify({x:r.left+Math.min(25,r.width/3),y:r.top+r.height/2,w:window.innerWidth})})()")))
        val scale = shell.width.toFloat() / rect.getDouble("w").toFloat()
        return Gesture(SystemClock.uptimeMillis(), rect.getDouble("x").toFloat() * scale, rect.getDouble("y").toFloat() * scale, scale)
    }
    private fun sendGesture(shell: WebView, gesture: Gesture, action: Int, dx: Float, dy: Float, source: Int = InputDevice.SOURCE_MOUSE) {
        instrumentation.runOnMainSync {
            val mouse = source == InputDevice.SOURCE_MOUSE
            val pointer = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
            }
            val point = MotionEvent.PointerCoords().apply {
                x = gesture.x + dx * gesture.scale
                y = gesture.y + dy * gesture.scale
                pressure = 1f
                size = 1f
            }
            val held = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL
            val event = MotionEvent.obtain(gesture.downTime, SystemClock.uptimeMillis(), action,
                1, arrayOf(pointer), arrayOf(point), 0, if (mouse && held) MotionEvent.BUTTON_PRIMARY else 0,
                1f, 1f, 0, 0, source, 0)
            shell.dispatchTouchEvent(event)
            event.recycle()
        }
    }
    private fun dragTab(shell: WebView, index: Int, dx: Float, dy: Float) {
        val gesture = tabGesture(shell, index)
        val input = InputDevice.SOURCE_TOUCHSCREEN
        sendGesture(shell, gesture, MotionEvent.ACTION_DOWN, 0f, 0f, input)
        await("tab press") { js(shell, "browserDrag !== null") == "true" }
        if (dy == 0f) SystemClock.sleep(380L)
        sendGesture(shell, gesture, MotionEvent.ACTION_MOVE, dx, dy, input)
        await("tab motion") { js(shell, "browserDrag?.dragging === true") == "true" }
        sendGesture(shell, gesture, MotionEvent.ACTION_UP, dx, dy, input)
    }
    private fun shellView(panel: AndroidDesktopBrowserPanel): WebView {
        val host = panel.javaClass.getDeclaredField("shell").apply { isAccessible = true }.get(panel)
        return host.javaClass.getDeclaredField("view").apply { isAccessible = true }.get(host) as WebView
    }
    private fun activeTab(panel: AndroidDesktopBrowserPanel): Any =
        panel.javaClass.getDeclaredField("activeTab").apply { isAccessible = true }.get(panel)
    private fun activePage(panel: AndroidDesktopBrowserPanel): WebView {
        val tab = activeTab(panel)
        return tab.javaClass.getDeclaredField("webView").apply { isAccessible = true }.get(tab) as WebView
    }
    private fun homeDraft(panel: AndroidDesktopBrowserPanel): EditText {
        val tab = activeTab(panel)
        val home = tab.javaClass.getDeclaredField("homeView").apply { isAccessible = true }.get(tab)
        return home.javaClass.getDeclaredField("search").apply { isAccessible = true }.get(home) as EditText
    }
    private fun jsonString(raw: String): String = JSONTokener(raw).nextValue() as String
    private fun tabIds(shell: WebView): List<String> {
        val array = JSONArray(jsonString(js(shell, "JSON.stringify(Array.from(document.querySelectorAll('[role=tab]'),e=>e.dataset.tabId))")))
        return List(array.length()) { array.getString(it) }
    }
    private fun selectedId(shell: WebView): String = jsonString(js(shell, "document.querySelector('[role=tab][aria-selected=true]').dataset.tabId"))
    private fun readState(page: WebView): JSONObject = JSONObject(jsonString(js(page,
        "JSON.stringify({form:document.querySelector('input').value,marker:window.liveMarker,storage:sessionStorage.getItem('draft'),scroll:Math.round(window.scrollY)})")))
    private fun awaitShell(shell: WebView) = await("HTML bridge") {
        js(shell, "!!document.getElementById('plugins') && !document.getElementById('plugins').disabled") == "true"
    }
    private fun ctrl(view: View, key: Int) = view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_CTRL_ON))
    private fun js(page: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync { page.evaluateJavascript(code) { result = it; latch.countDown() } }
        assertTrue("WebView JavaScript callback timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }
    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            instrumentation.waitForIdleSync()
            SystemClock.sleep(40)
        }
        fail("Timed out: " + stage)
    }
    private companion object {
        const val FIXTURE = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><title>Transfer fixture</title></head><body style="font:20px sans-serif"><input value="initial"><div style="height:4000px"></div></body></html>"""
    }
}
