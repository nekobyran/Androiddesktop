package io.github.androiddesktop

import android.graphics.Rect
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.OfficeWindowPanel
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.libreoffice.kit.Document
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real Activity-window mouse and touch input must select the same native Writer word. */
@RunWith(AndroidJUnit4::class)
class OfficePointerGesturesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nativeEvents = CopyOnWriteArrayList<String>()

    @Test
    fun realMouseAndTouchDoubleClicksSelectTheNativeMarker() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val originalScale = GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val originalFont = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        val folder = File(context.filesDir, "office-pointer-gestures").apply {
            deleteRecursively()
            mkdirs()
        }
        val source = File(folder, "pointer-gestures.fodt").apply {
            writeText(fixture(), Charsets.UTF_8)
        }
        try {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop))

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var panel: OfficeWindowPanel
                scenario.onActivity { activity ->
                    activity.openOfficeDocument(Uri.fromFile(source), source.name)
                    panel = panels(activity).values.last()
                    panel.webView.requestFocus()
                }

                awaitStage("managed Writer window ready") {
                    js(panel.webView, "document.querySelector('#loading').classList.contains('hidden')") == "true"
                }
                awaitStage("native Writer tile painted") {
                    js(panel.webView, "[...document.querySelectorAll('#tiles img')].some(img=>img.complete&&img.naturalWidth===384)") == "true"
                }
                awaitStage("Writer viewport frame complete") {
                    js(panel.webView, "document.querySelector('#view').getAttribute('aria-busy')==='false'") == "true"
                }

                val session = sessionOf(panel)
                assertEquals(Document.DOCTYPE_TEXT, session.documentType)
                val originalSignal = session.onSignal
                val selectionPayloads = CopyOnWriteArrayList<String>()
                session.onSignal = { number, payload ->
                    if (number == Document.CALLBACK_TEXT_SELECTION) selectionPayloads.add(payload)
                    originalSignal?.invoke(number, payload)
                }
                try {
                    clearSelection(session)
                    selectionPayloads.clear()
                    NativeOfficeEngine.command(session, ".uno:ExecuteSearch", searchArguments()).await()
                    awaitStage("search reports a native text selection") {
                        selectionPayloads.any { selectionRect(it) != null }
                    }
                    assertEquals("search selects the unique marker", MARKER, NativeOfficeEngine.selectedText(session).await())
                    val selected = selectionPayloads.asReversed().firstNotNullOfOrNull(::selectionRect)
                        ?: throw AssertionError("search selection callback did not contain a text rectangle")
                    clearSelection(session)
                    assertTrue("marker selection is cleared before pointer input",
                        !NativeOfficeEngine.selectedText(session).await().contains(MARKER))

                    val point = screenPoint(panel, session, selected)
                    js(panel.webView, """(()=>{window.pointerTrace=[];for(const type of ['pointerdown','pointerup','pointercancel'])document.addEventListener(type,e=>window.pointerTrace.push({type,target:e.target.id||e.target.className,x:e.clientX,y:e.clientY,kind:e.pointerType,button:e.button,buttons:e.buttons,time:e.timeStamp}),true);return true;})()""")
                    instrumentation.runOnMainSync {
                        panel.webView.setOnTouchListener { _, event ->
                            nativeEvents.add("${MotionEvent.actionToString(event.actionMasked)} local=${event.x},${event.y} raw=${event.rawX},${event.rawY} source=${event.source} buttons=${event.buttonState}")
                            false
                        }
                    }
                    scenario.onActivity { activity ->
                        Log.i("OfficePointerProbe", "display=${activity.display?.displayId} windowFocus=${activity.hasWindowFocus()} point=$point rect=$selected")
                    }
                    captureScreen("before-mouse")
                    instrumentation.waitForIdleSync()
                    val beforeClick = webViewBounds(panel.webView)
                    injectDoubleClick(point.first, point.second, mouse = true)
                    awaitStage("real mouse double click selects the marker", diagnostics = { pointerDiagnostics(panel, session) }) {
                        NativeOfficeEngine.selectedText(session).await() == MARKER
                    }
                    assertEquals("focusing the opened window must preserve its final geometry", beforeClick, webViewBounds(panel.webView))

                    clearSelection(session)
                    assertTrue("marker selection is cleared before touch input",
                        !NativeOfficeEngine.selectedText(session).await().contains(MARKER))
                    val touchPoint = screenPoint(panel, session, selected)
                    injectDoubleClick(touchPoint.first, touchPoint.second, mouse = false)
                    awaitStage("real touch double tap selects the marker", diagnostics = { pointerDiagnostics(panel, session) }) {
                        NativeOfficeEngine.selectedText(session).await() == MARKER
                    }
                } finally {
                    session.onSignal = originalSignal
                }
            }
        } finally {
            store.save(original)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, originalScale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, originalFont)
            folder.deleteRecursively()
        }
    }

    private fun clearSelection(session: NativeOfficeEngine.Session) {
        NativeOfficeEngine.command(session, ".uno:GoToStartOfDoc", "{}").await()
        awaitStage("selection cleared at document start") {
            !NativeOfficeEngine.selectedText(session).await().contains(MARKER)
        }
    }

    private fun searchArguments() = JSONObject()
        .put("SearchItem.SearchString", argument(MARKER))
        .put("SearchItem.Backward", JSONObject().put("type", "boolean").put("value", false))
        .put("SearchItem.Command", JSONObject().put("type", "long").put("value", 0))
        .toString()

    private fun argument(value: String) = JSONObject().put("type", "string").put("value", value)

    private fun selectionRect(payload: String): TwipRect? =
        payload.split(';').asSequence().mapNotNull { rectangle ->
            val values = rectangle.split(',').mapNotNull { it.trim().toIntOrNull() }
            if (values.size != 4) return@mapNotNull null
            val left = minOf(values[0], values[0] + values[2])
            val top = minOf(values[1], values[1] + values[3])
            val width = kotlin.math.abs(values[2])
            val height = kotlin.math.abs(values[3])
            TwipRect(left, top, width, height)
        }.firstOrNull { it.width > 0 && it.height > 0 }

    private fun screenPoint(
        panel: OfficeWindowPanel,
        session: NativeOfficeEngine.Session,
        rectangle: TwipRect,
    ): Pair<Float, Float> {
        val document = NativeOfficeEngine.withDocument(session) {
            it.documentWidth to it.documentHeight
        }.await()
        val geometry = jsJson(panel.webView,
            "(()=>{const rect=document.getElementById('paper').getBoundingClientRect();" +
                "return JSON.stringify({left:rect.left,top:rect.top,width:rect.width,height:rect.height," +
                "innerWidth:innerWidth,innerHeight:innerHeight});})()")
        val paperWidth = geometry.getDouble("width")
        val paperHeight = geometry.getDouble("height")
        val innerWidth = geometry.getDouble("innerWidth")
        assertTrue("Writer paper has a measured CSS width", paperWidth > 0)
        assertTrue("Writer paper has a measured CSS height", paperHeight > 0)
        assertTrue("WebView reports a CSS viewport width", innerWidth > 0)
        assertTrue("native Writer document has a measured width", document.first > 0)
        assertTrue("native Writer document has a measured height", document.second > 0)

        val cssX = geometry.getDouble("left") +
            (rectangle.x + rectangle.width / 2.0) / document.first * paperWidth
        val cssY = geometry.getDouble("top") +
            (rectangle.y + rectangle.height / 2.0) / document.second * paperHeight
        val location = IntArray(2)
        var viewWidth = 0
        var viewHeight = 0
        val visible = Rect()
        instrumentation.runOnMainSync {
            panel.webView.getLocationOnScreen(location)
            viewWidth = panel.webView.width
            viewHeight = panel.webView.height
            assertTrue("editor WebView is visible", panel.webView.isShown)
            assertTrue("editor WebView has screen bounds", panel.webView.getGlobalVisibleRect(visible))
        }
        assertTrue("editor WebView has a measured width", viewWidth > 0)
        assertTrue("editor WebView has a measured height", viewHeight > 0)
        val cssToDevice = viewWidth / innerWidth
        val screenX = location[0] + cssX * cssToDevice
        val screenY = location[1] + cssY * cssToDevice
        assertTrue("mapped marker X is inside the WebView (x=$screenX, cssX=$cssX)",
            screenX >= location[0] && screenX < location[0] + viewWidth)
        assertTrue("mapped marker Y is inside the WebView (y=$screenY, cssY=$cssY)",
            screenY >= location[1] && screenY < location[1] + viewHeight)
        assertTrue("mapped marker point is unobscured ($screenX,$screenY)",
            visible.contains(screenX.toInt(), screenY.toInt()))
        return screenX.toFloat() to screenY.toFloat()
    }

    private fun injectDoubleClick(x: Float, y: Float, mouse: Boolean) {
        val timeout = ViewConfiguration.getDoubleTapTimeout()
        if (mouse) {
            val hoverTime = SystemClock.uptimeMillis()
            injectPointer(hoverTime, hoverTime, MotionEvent.ACTION_HOVER_ENTER, x, y, true)
            injectPointer(hoverTime, hoverTime, MotionEvent.ACTION_HOVER_MOVE, x, y, true)
        }
        val firstDown = SystemClock.uptimeMillis()
        injectClick(firstDown, x, y, mouse)
        val secondDown = SystemClock.uptimeMillis()
        assertTrue("second pointer down reached the Window within the double-tap timeout",
            secondDown - firstDown < timeout)
        injectClick(secondDown, x, y, mouse)
    }

    private fun injectClick(downTime: Long, x: Float, y: Float, mouse: Boolean) {
        injectPointer(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, mouse)
        if (mouse) {
            injectPointer(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_BUTTON_PRESS, x, y, true)
            injectPointer(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_BUTTON_RELEASE, x, y, true)
        }
        injectPointer(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, mouse)
    }

    private fun webViewBounds(view: WebView): Rect {
        val bounds = Rect()
        instrumentation.runOnMainSync { view.getGlobalVisibleRect(bounds) }
        return bounds
    }

    private fun injectPointer(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        mouse: Boolean,
    ) {
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        }
        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            if (mouse && action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS)) MotionEvent.BUTTON_PRIMARY else 0,
            1f,
            1f,
            0,
            0,
            if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        try {
            if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
                MotionEvent::class.java.getDeclaredMethod("setActionButton", Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(event, MotionEvent.BUTTON_PRIMARY)
            }
            assertTrue("real ${if (mouse) "mouse" else "touch"} ${MotionEvent.actionToString(action)} injection",
                instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun pointerDiagnostics(panel: OfficeWindowPanel, session: NativeOfficeEngine.Session): String {
        captureScreen("pointer-failure")
        val selected = try {
            NativeOfficeEngine.selectedText(session).await()
        } catch (cause: Exception) {
            "error=${cause.message}"
        }
        return "selected=$selected native=$nativeEvents dom=" + js(panel.webView,
            "JSON.stringify({innerWidth:innerWidth,innerHeight:innerHeight," +
                "paper:document.getElementById('paper').getBoundingClientRect(),events:window.pointerTrace})")
    }

    private fun captureScreen(name: String) {
        val folder = File(instrumentation.targetContext.filesDir, "office-pointer-evidence").apply { mkdirs() }
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(folder, "$name.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            screenshot.recycle()
        }
    }

    private fun jsJson(view: WebView, code: String): JSONObject {
        val value = JSONTokener(js(view, code)).nextValue()
        val json = when (value) {
            is String -> value
            is JSONObject -> return value
            else -> value.toString()
        }
        return JSONObject(json)
    }

    private fun js(view: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync {
            view.evaluateJavascript(code) {
                result = it
                latch.countDown()
            }
        }
        assertTrue("WebView JavaScript evaluation timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun awaitStage(stage: String, diagnostics: () -> String = { "" }, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        fail("Timed out: $stage ${diagnostics()}")
    }

    private fun <T> CompletableFuture<T>.await(): T = get(90, TimeUnit.SECONDS)

    @Suppress("UNCHECKED_CAST")
    private fun panels(activity: MainActivity): Map<Int, OfficeWindowPanel> =
        activity.javaClass.getDeclaredField("officePanels").apply { isAccessible = true }.get(activity) as Map<Int, OfficeWindowPanel>

    private fun sessionOf(panel: OfficeWindowPanel): NativeOfficeEngine.Session =
        panel.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(panel) as NativeOfficeEngine.Session

    private data class TwipRect(val x: Int, val y: Int, val width: Int, val height: Int)

    private fun fixture() = """<?xml version="1.0" encoding="UTF-8"?>
<office:document
    xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    office:mimetype="application/vnd.oasis.opendocument.text"
    office:version="1.3">
  <office:body><office:text><text:p>$MARKER</text:p></office:text></office:body>
</office:document>
"""

    private companion object {
        const val MARKER = "DoubleGestureMarker7C3A"
    }
}
