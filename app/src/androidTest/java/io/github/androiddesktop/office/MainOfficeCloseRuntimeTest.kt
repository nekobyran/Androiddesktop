package io.github.androiddesktop.office

import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.util.AtomicFile
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.snackbar.Snackbar
import io.github.androiddesktop.DesktopBarDirection
import io.github.androiddesktop.DesktopCustomizationStore
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.DesktopWindowMode
import io.github.androiddesktop.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MainOfficeCloseRuntimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun closeFlushesActiveImeCompositionBeforeDirtyDecision() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val fixture = File(context.cacheDir, "office-close-${UUID.randomUUID()}.docx")
        val previousRecent = OfficeDocuments.recent(context)
        val initial = "关闭前原文"
        val marker = "组合输入猫咪"
        val releaseWorker = CountDownLatch(1)
        try {
            SelfOfficeDocument.createText("docx").use { document ->
                document.execute(JSONObject().put("action", "replace_run_text")
                    .put("paragraph", 0).put("run", 0).put("text", initial))
                document.execute(JSONObject().put("action", "snapshot_to").put("path", fixture.absolutePath))
            }
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                instrumentation.waitForIdleSync()
                dismissRationaleIfPresent(activity)
                val previousIds = onMainValue { field<Map<Int, SelfOfficeWindowPanel>>(activity, "officePanels").keys.toSet() }
                onMain { activity.openOfficeDocument(Uri.fromFile(fixture), fixture.name) }
                var windowId = -1
                lateinit var panel: SelfOfficeWindowPanel
                await("fixture opened in a new managed Office window") {
                    onMainValue {
                        val entry = field<Map<Int, SelfOfficeWindowPanel>>(activity, "officePanels")
                            .entries.firstOrNull { it.key !in previousIds } ?: return@onMainValue false
                        windowId = entry.key
                        panel = entry.value
                        panel.isShown && panel.webView.width > 0 && panel.webView.height > 0
                    }
                }
                await("fixture loaded and clean") {
                    js(panel.webView, "window.paragraphText(document.querySelector('[data-paragraph=\"0\"]'))") == JSONObject.quote(initial) &&
                        !panel.hasUnsavedChanges
                }
                assertFalse("fixture must start clean", panel.hasUnsavedChanges)
                onMain { panel.setForeground(true) }
                js(panel.webView, """(()=>{const editor=document.querySelector('#editor');
                    window.__closeComposition=[];
                    editor.addEventListener('compositionstart',()=>window.__closeComposition.push('start'));
                    editor.addEventListener('compositionend',()=>window.__closeComposition.push('end'));
                    const p=document.querySelector('[data-paragraph="0"]');
                    const range=document.createRange();range.selectNodeContents(p);range.collapse(false);
                    const selection=getSelection();selection.removeAllRanges();selection.addRange(range);
                    editor.focus();return true})()""")
                var connection: InputConnection? = null
                await("real WebView input connection") {
                    onMain {
                        panel.webView.requestFocus()
                        if (connection == null) connection = panel.webView.onCreateInputConnection(EditorInfo())
                    }
                    connection != null
                }
                val engine = field<Any>(panel, "engine")
                val executor = field<ExecutorService>(engine, "executor")
                val rustDirty = executor.submit<Boolean> {
                    field<SelfOfficeDocument>(engine, "document").query(JSONObject().put("query", "info"))
                        .getBoolean("dirty")
                }.get(10, TimeUnit.SECONDS)
                assertFalse("Rust document must be clean before composition", rustDirty)
                val workerEntered = CountDownLatch(1)
                executor.execute { workerEntered.countDown(); releaseWorker.await() }
                assertTrue("Office worker gate did not start", workerEntered.await(10, TimeUnit.SECONDS))
                onInputThread(requireNotNull(connection)) { setComposingText(marker, 1) }
                await("uncommitted composition is visible in DOM") {
                    js(panel.webView, """(()=>{const events=window.__closeComposition;
                        const p=document.querySelector('[data-paragraph="0"]');
                        return events.includes('start')&&!events.includes('end')&&p.textContent.includes(${JSONObject.quote(marker)})})()""") == "true"
                }
                assertFalse("Rust dirty flag must still be false before the close touch", panel.hasUnsavedChanges)
                lateinit var close: View
                await("visible managed window close control") {
                    onMainValue {
                        val windows = field<Map<Int, View>>(activity, "columnViews")
                        val window = windows[windowId] ?: return@onMainValue false
                        val candidate = findDescription(window, "关闭") ?: return@onMainValue false
                        if (!fullyVisible(candidate)) return@onMainValue false
                        close = candidate
                        true
                    }
                }
                onMain {
                    assertTrue("no notification rationale may cover the close touch",
                        field<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null)
                    assertFalse("Rust dirty flag changed before close", panel.hasUnsavedChanges)
                }
                tap(close, "close")
                await("close enters flush before any close animation") {
                    onMainValue {
                        field<Long?>(panel, "pendingFlushId") != null ||
                            windowId in field<Set<Int>>(activity, "closingWindowIds")
                    }
                }
                onMain {
                    assertTrue("clean-looking composition must enter pending flush", field<Long?>(panel, "pendingFlushId") != null)
                    assertFalse("window must not enter close animation before flush", windowId in field<Set<Int>>(activity, "closingWindowIds"))
                    assertFalse("worker remains blocked and Rust remains clean", panel.hasUnsavedChanges)
                }
                releaseWorker.countDown()
                lateinit var save: View
                await("save confirmation after the composition flush") {
                    onMainValue {
                        val root = field<View>(activity, "rootLayer")
                        val dialog = findDescription(root, "Material 3 弹窗：保存文档更改？") ?: return@onMainValue false
                        val candidate = findButton(dialog, "保存并继续") ?: return@onMainValue false
                        if (!fullyVisible(candidate)) return@onMainValue false
                        save = candidate
                        true
                    }
                }
                tap(save, "save")
                await("saved Office window closed") {
                    onMainValue { windowId !in field<Map<Int, SelfOfficeWindowPanel>>(activity, "officePanels") }
                }
                val saved = SelfOfficeDocument.open(fixture).use { document ->
                    document.query(JSONObject().put("query", "paragraph_text").put("paragraph", 0)).getString("text")
                }
                assertEquals("composition must be persisted once", initial + marker, saved)
            }
        } finally {
            releaseWorker.countDown()
            store.save(original)
            removeFixtureFromRecent(context, Uri.fromFile(fixture), previousRecent)
            fixture.delete()
        }
    }

    private fun removeFixtureFromRecent(context: android.content.Context, fixture: Uri, previous: List<OfficeSource>) {
        val current = OfficeDocuments.recent(context)
        if (current.none { it.uri == fixture }) return
        val retained = current.filterNot { it.uri == fixture }
        val restored = retained + previous.filter { old -> retained.none { it.uri == old.uri } }
        val json = JSONArray().apply {
            restored.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) }
        }
        val file = AtomicFile(File(context.filesDir, "office-recent.json"))
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun dismissRationaleIfPresent(activity: MainActivity) {
        if (onMainValue { field<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null }) return
        lateinit var button: View
        await("unobstructed notification rationale negative button") {
            onMainValue {
                val root = field<View>(activity, "rootLayer")
                val candidate = findButton(root, "暂不允许") ?: return@onMainValue false
                if (!fullyVisible(candidate)) return@onMainValue false
                val pos = IntArray(2).also(candidate::getLocationOnScreen)
                val snackbar = field<WeakReference<Snackbar>?>(DesktopFeedback, "snackbarRef")?.get()?.view
                if (snackbar != null && snackbar.isShown && snackbar.rootView === candidate.rootView) {
                    val visible = Rect()
                    if (globalVisibleOnScreen(snackbar, visible) &&
                        visible.contains(pos[0] + candidate.width / 2, pos[1] + candidate.height / 2)) return@onMainValue false
                }
                button = candidate
                true
            }
        }
        tap(button, "rationale")
        await("notification rationale closed without permission") {
            onMainValue { field<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null }
        }
    }

    private fun tap(view: View, stage: String) {
        val ready = CountDownLatch(1)
        val position = AtomicReference<Rect>()
        val lastDiagnostic = AtomicReference("")
        lateinit var choreographer: android.view.Choreographer
        lateinit var callback: android.view.Choreographer.FrameCallback
        var previous: Rect? = null
        var stableFrames = 0
        onMain {
            choreographer = android.view.Choreographer.getInstance()
            callback = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    val full = Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
                    val raw = Rect()
                    val hasVisible = view.getGlobalVisibleRect(raw)
                    val rootPosition = IntArray(2).also(view.rootView::getLocationOnScreen)
                    val screenVisible = Rect(raw).apply { offset(rootPosition[0], rootPosition[1]) }
                    val ancestors = StringBuilder()
                    var current: View? = view
                    var transformsReady = true
                    var effectiveAlpha = 1f
                    while (current != null) {
                        effectiveAlpha *= current.alpha
                        if (current.scaleX != 1f || current.scaleY != 1f || current.isLayoutRequested) transformsReady = false
                        ancestors.append("${current.javaClass.simpleName}(scale=${current.scaleX},${current.scaleY}," +
                            "alpha=${current.alpha},translation=${current.translationX},${current.translationY}," +
                            "layoutPending=${current.isLayoutRequested},shown=${current.isShown}) ")
                        current = current.parent as? View
                    }
                    val text = (view as? TextView)?.text
                    lastDiagnostic.set("stage=$stage description=${view.contentDescription} text=$text " +
                        "location=${location[0]},${location[1]} size=${view.width}x${view.height} full=$full " +
                        "rawGlobal=$raw hasVisible=$hasVisible root=${rootPosition[0]},${rootPosition[1]} " +
                        "screenVisible=$screenVisible effectiveAlpha=$effectiveAlpha ancestors=$ancestors")
                    val valid = view.isShown && view.width > 0 && view.height > 0 && hasVisible &&
                        screenVisible == full && transformsReady && effectiveAlpha > 0f
                    stableFrames = if (valid && full == previous) stableFrames + 1 else if (valid) 1 else 0
                    previous = if (valid) Rect(full) else null
                    if (stableFrames >= 2) {
                        position.set(full)
                        ready.countDown()
                    } else {
                        view.postInvalidateOnAnimation()
                        choreographer.postFrameCallback(this)
                    }
                }
            }
            view.postInvalidateOnAnimation()
            choreographer.postFrameCallback(callback)
        }
        val settled: Boolean
        try {
            settled = ready.await(15, TimeUnit.SECONDS)
        } finally {
            onMain { choreographer.removeFrameCallback(callback) }
        }
        assertTrue("$stage touch target did not settle for two frames: ${lastDiagnostic.get()}", settled)
        val bounds = requireNotNull(position.get())
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(80)
        }
    }

    private fun globalVisibleOnScreen(view: View, rect: Rect): Boolean {
        if (!view.getGlobalVisibleRect(rect)) return false
        val rootPos = IntArray(2).also(view.rootView::getLocationOnScreen)
        rect.offset(rootPos[0], rootPos[1])
        return true
    }

    private fun fullyVisible(view: View): Boolean {
        if (!view.isShown || view.width <= 0 || view.height <= 0) return false
        val rect = Rect()
        val pos = IntArray(2).also(view::getLocationOnScreen)
        return globalVisibleOnScreen(view, rect) && rect == Rect(pos[0], pos[1], pos[0] + view.width, pos[1] + view.height)
    }

    private fun findDescription(view: View, description: String): View? {
        if (view.contentDescription?.toString() == description && view.isShown) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findDescription(view.getChildAt(i), description)?.let { return it }
        return null
    }

    private fun findButton(view: View, text: String): View? {
        if (view is TextView && view.text.toString() == text && view.isShown && view.isClickable) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findButton(view.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun js(view: WebView, script: String): String {
        val result = AtomicReference("")
        val done = CountDownLatch(1)
        onMain { view.evaluateJavascript(script) { result.set(it); done.countDown() } }
        assertTrue("WebView JavaScript timed out", done.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    private fun onInputThread(connection: InputConnection, block: InputConnection.() -> Unit) {
        val handler: Handler = requireNotNull(connection.handler)
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        handler.post { try { connection.block() } catch (error: Throwable) { failure.set(error) } finally { done.countDown() } }
        assertTrue("InputConnection timed out", done.await(10, TimeUnit.SECONDS))
        failure.get()?.let { throw AssertionError("InputConnection failed", it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(instance: Any, name: String): T =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance) as T

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun <T> onMainValue(block: () -> T): T {
        val result = AtomicReference<T>()
        onMain { result.set(block()) }
        return result.get()
    }

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(20)
        }
        throw AssertionError("Timed out: $stage")
    }
}
