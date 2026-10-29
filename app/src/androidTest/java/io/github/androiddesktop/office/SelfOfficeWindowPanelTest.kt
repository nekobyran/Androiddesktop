package io.github.androiddesktop.office

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.DesktopCustomization
import io.github.androiddesktop.DesktopCustomizationStore
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.MainActivity
import org.json.JSONTokener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** Exercises the real WebView -> Kotlin worker -> Rust JNI -> file path for the self Office window. */
@RunWith(AndroidJUnit4::class)
class SelfOfficeWindowPanelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun recordsRealDpiGeometryAcrossMobileAndDesktopProfiles() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-dpi-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "DPI.docx")
        SelfOfficeDocument.createText("docx").use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 0)
                    .put("run", 0)
                    .put("text", "DPI 正文"),
            )
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", source.absolutePath),
            )
        }
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val evidenceFolder = File(context.filesDir, "self-office-dpi-${UUID.randomUUID()}").apply { mkdirs() }
        val savedProfiles = DesktopDisplayMode.entries.associateWith {
            GlobalUiScale.scale(context, it) to GlobalUiScale.font(context, it)
        }
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        try {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Android, 80)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Android, 100)
            store.save(original.copy(displayMode = DesktopDisplayMode.Android))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var panel: SelfOfficeWindowPanel
                var panelCreated = false
                scenario.onActivity { activity ->
                    panel = SelfOfficeWindowPanel(
                        activity = activity,
                        dialogs = activity,
                        initial = OfficeSource(Uri.fromFile(source), source.name),
                        onOpen = {},
                        onSaveAs = { _, _, _ -> },
                    )
                    panelCreated = true
                    activity.addContentView(
                        panel,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                try {
                    await("DPI fixture loaded") {
                        js(panel.webView, "document.querySelectorAll('#editor > .paragraph').length===1") == "true"
                    }
                    val reports = JSONArray()
                    reports.put(measureDpi(panel, DesktopDisplayMode.Android, evidenceFolder))
                    scenario.onActivity { activity ->
                        applyDisplayMode(activity, store, original, DesktopDisplayMode.Desktop)
                    }
                    await("desktop profile applied") {
                        var ready = false
                        scenario.onActivity {
                            ready = it.resources.configuration.densityDpi ==
                                GlobalUiScale.profile(it, DesktopDisplayMode.Desktop).densityDpi
                        }
                        ready
                    }
                    Log.i("SelfOfficeWindowPanelTest", "DPI_TRANSITION applying=${transitionOverlayState(scenario)}")
                    awaitTransitionCleared(scenario)
                    Log.i("SelfOfficeWindowPanelTest", "DPI_TRANSITION cleared=${transitionOverlayState(scenario)}")
                    instrumentation.runOnMainSync {
                        panel.setForeground(false)
                        panel.setForeground(true)
                        panel.refreshDisplayProfile()
                    }
                    reports.put(measureDpi(panel, DesktopDisplayMode.Desktop, evidenceFolder))
                    val report = JSONObject()
                        .put("device", android.os.Build.MODEL)
                        .put("api", android.os.Build.VERSION.SDK_INT)
                        .put("profiles", reports)
                    val reportFile = File(context.filesDir, "self-office-dpi-${SystemClock.uptimeMillis()}.json")
                    reportFile.writeText(report.toString())
                    Log.i("SelfOfficeWindowPanelTest", "DPI_REPORT ${report}")
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            savedProfiles.forEach { (mode, values) ->
                GlobalUiScale.setScale(context, mode, values.first)
                GlobalUiScale.setFont(context, mode, values.second)
            }
            store.save(original)
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun loadingGateRejectsImeBeforeTheDocumentIsComplete() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-loading-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "分批加载.docx")
        SelfOfficeDocument.createText("docx").use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 0)
                    .put("run", 0)
                    .put("text", "加载中"),
            )
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", source.absolutePath),
            )
        }
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var panel: SelfOfficeWindowPanel
                var panelCreated = false
                scenario.onActivity { activity ->
                    panel = SelfOfficeWindowPanel(
                        activity = activity,
                        dialogs = activity,
                        initial = OfficeSource(Uri.fromFile(source), source.name),
                        onOpen = {},
                        onSaveAs = { _, _, _ -> },
                    )
                    panelCreated = true
                    activity.addContentView(
                        panel,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                try {
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    await("document before loading gate test") {
                        js(panel.webView, "document.querySelectorAll('#editor > .paragraph').length===1") == "true"
                    }
                    js(
                        panel.webView,
                        "window.SelfOfficeUi.receive({type:'loading',message:'分批加载中'})",
                    )
                    await("loading state disables save") {
                        js(panel.webView, "document.querySelector('#save').disabled") == "true"
                    }
                    selectAtEnd(panel.webView, 0)
                    var input: InputConnection? = null
                    instrumentation.runOnMainSync {
                        panel.webView.requestFocus()
                        input = panel.webView.onCreateInputConnection(EditorInfo())
                    }
                    input?.let { connection ->
                        onInputThread(connection) {
                            setComposingText("不应提交", 1)
                            finishComposingText()
                        }
                    }
                    SystemClock.sleep(750)
                    assertEquals(
                        JSONObject.quote("加载中"),
                        js(panel.webView, "document.querySelector('#editor > .paragraph').textContent"),
                    )
                    assertTrue("partial loading must not dirty the core", !panel.hasUnsavedChanges)
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun windowLoadsEveryParagraphRefreshesOnlyEditedRangeAndWritesBothSavePaths() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-window-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "完整文档.docx")
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        createFixture(source)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var panel: SelfOfficeWindowPanel
                var panelCreated = false
                val saveAsFiles = LinkedBlockingQueue<File>()
                val savedSource = AtomicReference<OfficeSource>()
                scenario.onActivity { activity ->
                    panel = SelfOfficeWindowPanel(
                        activity = activity,
                        dialogs = activity,
                        initial = OfficeSource(Uri.fromFile(source), source.name),
                        onOpen = {},
                        onSaveAs = { _, file, _ ->
                            saveAsFiles.offer(file)
                        },
                        onSourceChanged = savedSource::set,
                    )
                    panelCreated = true
                    activity.addContentView(
                        panel,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                try {
                    await("all paragraph batches rendered") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('#editor > .paragraph').length===257&&" +
                                "[...document.querySelectorAll('#editor > .paragraph')].slice(-1)[0]?.textContent==='段 256'",
                        ) == "true"
                    }

                    selectAtEnd(panel.webView, 1)
                    var input: InputConnection? = null
                    var focusDiag = ""
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    instrumentation.runOnMainSync {
                        panel.webView.requestFocus()
                        focusDiag = "windowFocus=${panel.webView.hasWindowFocus()} focus=${panel.webView.hasFocus()}"
                        input = panel.webView.onCreateInputConnection(EditorInfo())
                    }
                    val connection = requireNotNull(input) { "WebView did not expose an input connection" }
                    Log.i(
                        "SelfOfficeWindowPanelTest",
                        "IME_DIAG $focusDiag handler=${connection.handler?.looper?.thread?.name}",
                    )
                    onInputThread(connection) {
                        beginBatchEdit()
                        setComposingText("中文", 1)
                        endBatchEdit()
                    }
                    await("composing text reached the editable DOM") {
                        js(
                            panel.webView,
                            "[...document.querySelectorAll('#editor > .paragraph')][1].textContent==='段 1中文'",
                        ) == "true"
                    }
                    onInputThread(connection) { finishComposingText() }
                    await("Chinese IME composition committed once") {
                        js(
                            panel.webView,
                            "[...document.querySelectorAll('#editor > .paragraph')][1].textContent==='段 1中文'&&" +
                                "document.querySelectorAll('#editor > .paragraph').length===257",
                        ) == "true"
                    }
                    await("native dirty state") { panel.hasUnsavedChanges }
                    await("undo enabled after composition") {
                        js(panel.webView, "!document.querySelector('#undo').disabled") == "true"
                    }
                    js(panel.webView, "document.querySelector('#undo').click()")
                    await("composition undone to the saved core state") {
                        js(
                            panel.webView,
                            "[...document.querySelectorAll('#editor > .paragraph')][1].textContent==='段 1'",
                        ) == "true" && !panel.hasUnsavedChanges
                    }

                    selectAtEnd(panel.webView, 1)
                    insertSoftBreak(panel.webView)
                    await("soft line break committed without adding a paragraph") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('#editor > .paragraph').length===257&&" +
                                "[...document.querySelectorAll('#editor > .paragraph')][1].textContent==='段 1\\n'",
                        ) == "true"
                    }
                    await("soft line break is dirty") { panel.hasUnsavedChanges }
                    js(panel.webView, "document.querySelector('#undo').click()")
                    await("soft line break undone") {
                        js(
                            panel.webView,
                            "[...document.querySelectorAll('#editor > .paragraph')][1].textContent==='段 1'",
                        ) == "true" && !panel.hasUnsavedChanges
                    }

                    selectAcrossParagraphs(panel.webView, 254, 255)
                    onInputThread(connection) { commitText("跨段", 1) }
                    await("cross-paragraph edit reconciled") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('#editor > .paragraph').length===256&&" +
                                "[...document.querySelectorAll('#editor > .paragraph')][254].textContent==='跨段'&&" +
                                "[...document.querySelectorAll('#editor > .paragraph')][253].textContent==='段 253'&&" +
                                "[...document.querySelectorAll('#editor > .paragraph')][255].textContent==='段 256'",
                        ) == "true"
                    }
                    await("cross-paragraph edit is dirty") { panel.hasUnsavedChanges }
                    val liveTitle = js(panel.webView, "document.querySelector('#title').textContent")
                    assertTrue("title should contain source name: $liveTitle", liveTitle.contains(source.name.removeSuffix(".docx")))
                    var textZoom = 0
                    instrumentation.runOnMainSync {
                        panel.refreshDisplayProfile()
                        textZoom = panel.webView.settings.textZoom
                        panel.setForeground(false)
                        panel.setForeground(true)
                    }
                    assertEquals(100, textZoom)

                    js(panel.webView, "document.querySelector('#save-as').click()")
                    val failedExport = requireNotNull(saveAsFiles.poll(15, TimeUnit.SECONDS)) {
                        "save-as callback for failure path"
                    }
                    panel.completeExport(
                        failedExport,
                        Uri.fromFile(File(source, "cannot-write.docx")),
                    )
                    await("save-as failure reported") {
                        js(panel.webView, "!document.querySelector('#notice').hidden") == "true"
                    }
                    assertTrue("failed save-as keeps dirty content", panel.hasUnsavedChanges)
                    panel.cancelExport(failedExport)
                    await("failed staging canceled") { !failedExport.exists() }
                    assertTrue("cancel does not clear dirty content", panel.hasUnsavedChanges)

                    js(panel.webView, "document.querySelector('#save').click()")
                    await("source write completed") { !panel.hasUnsavedChanges }
                    val reopenedInfo = paragraphInfo(source)
                    assertEquals(256, reopenedInfo.getInt("total"))
                    assertEquals("跨段", paragraphText(source, 254))
                    assertEquals("段 256", paragraphText(source, 255))

                    js(panel.webView, "document.querySelector('#save-as').click()")
                    val export = requireNotNull(saveAsFiles.poll(15, TimeUnit.SECONDS)) {
                        "save-as callback for target path"
                    }
                    assertTrue("temporary export exists", export.isFile)
                    val target = File(folder, "另存副本.docx")
                    panel.completeExport(export, Uri.fromFile(target))
                    await("save-as target write completed") {
                        target.isFile && !panel.hasUnsavedChanges && savedSource.get()?.uri == Uri.fromFile(target)
                    }
                    assertEquals(256, paragraphInfo(target).getInt("total"))
                    assertEquals("跨段", paragraphText(target, 254))

                    val closed = CountDownLatch(1)
                    instrumentation.runOnMainSync {
                        panel.confirmClose { closed.countDown() }
                    }
                    assertTrue("clean document closes after HTML flush", closed.await(15, TimeUnit.SECONDS))
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    private fun createFixture(file: File) {
        SelfOfficeDocument.createText("docx").use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 0)
                    .put("run", 0)
                    .put("text", "段 0"),
            )
            for (index in 1..256) {
                document.execute(JSONObject().put("action", "append_paragraph").put("text", "段 $index"))
            }
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", file.absolutePath),
            )
        }
    }

    private fun paragraphText(file: File, paragraph: Int): String =
        SelfOfficeDocument.open(file).use { document ->
            document.query(
                JSONObject()
                    .put("query", "paragraph_text")
                    .put("paragraph", paragraph),
            ).getString("text")
        }

    private fun paragraphInfo(file: File): JSONObject =
        SelfOfficeDocument.open(file).use { document ->
            document.query(
                JSONObject()
                    .put("query", "paragraphs")
                    .put("offset", 0)
                    .put("limit", 1),
            )
        }

    private fun measureDpi(
        panel: SelfOfficeWindowPanel,
        mode: DesktopDisplayMode,
        evidenceFolder: File,
    ): JSONObject {
        var webWidth = 0
        var webHeight = 0
        var webLeft = 0
        var webTop = 0
        var activityDensity = 0f
        var densityDpi = 0
        var fontScale = 0f
        val webLocation = IntArray(2)
        instrumentation.runOnMainSync {
            panel.refreshDisplayProfile()
            webWidth = panel.webView.width
            webHeight = panel.webView.height
            panel.webView.getLocationOnScreen(webLocation)
            webLeft = webLocation[0]
            webTop = webLocation[1]
            activityDensity = panel.resources.displayMetrics.density
            densityDpi = panel.resources.configuration.densityDpi
            fontScale = panel.resources.configuration.fontScale
        }
        val jsMetrics = JSONObject(
            JSONTokener(
                js(
                    panel.webView,
                    """JSON.stringify((()=>{
                        const paragraph=document.querySelector('#editor > .paragraph');
                        const rect=paragraph.getBoundingClientRect();
                        const style=getComputedStyle(paragraph);
                        const viewport=document.querySelector('meta[name="viewport"]');
                        return {innerWidth:innerWidth,innerHeight:innerHeight,
                            devicePixelRatio:devicePixelRatio,
                            visualScale:visualViewport?.scale??1,
                            visualWidth:visualViewport?.width??innerWidth,
                            visualHeight:visualViewport?.height??innerHeight,
                            visualOffsetLeft:visualViewport?.offsetLeft??0,
                            visualOffsetTop:visualViewport?.offsetTop??0,
                            viewportContent:viewport?viewport.content:'',
                            cssFontSize:style.fontSize,
                            paragraphWidthCss:rect.width,
                            paragraphHeightCss:rect.height}
                    })())""",
                ),
            ).nextValue().toString(),
        )
        appendCssProbe(panel)
        awaitPaint(panel.webView)
        val probeRect = JSONObject(
            JSONTokener(
                js(
                    panel.webView,
                    """JSON.stringify((()=>{const probe=document.querySelector('#self-office-dpi-probe');
                        const rect=probe?probe.getBoundingClientRect():{left:-1,top:-1,width:-1,height:-1};
                        return {found:!!probe,left:rect.left,top:rect.top,width:rect.width,height:rect.height,
                            parent:probe?probe.parentElement.tagName:''}})())""",
                ),
            ).nextValue().toString(),
        )
        val name = if (mode == DesktopDisplayMode.Desktop) "desktop" else "mobile"
        val profile = JSONObject()
            .put("profile", name)
            .put("webViewWidthPx", webWidth)
            .put("webViewHeightPx", webHeight)
            .put("webViewLeftPx", webLeft)
            .put("webViewTopPx", webTop)
            .put("innerWidthCss", jsMetrics.getDouble("innerWidth"))
            .put("innerHeightCss", jsMetrics.getDouble("innerHeight"))
            .put("visualWidthCss", jsMetrics.getDouble("visualWidth"))
            .put("visualHeightCss", jsMetrics.getDouble("visualHeight"))
            .put("visualOffsetLeftCss", jsMetrics.getDouble("visualOffsetLeft"))
            .put("visualOffsetTopCss", jsMetrics.getDouble("visualOffsetTop"))
            .put("viewportContent", jsMetrics.getString("viewportContent"))
            .put("devicePixelRatio", jsMetrics.getDouble("devicePixelRatio"))
            .put("visualViewportScale", jsMetrics.getDouble("visualScale"))
            .put("activityDensity", activityDensity)
            .put("configurationDensityDpi", densityDpi)
            .put("configurationFontScale", fontScale)
            .put("cssFontSize", jsMetrics.getString("cssFontSize"))
            .put("paragraphWidthCss", jsMetrics.getDouble("paragraphWidthCss"))
            .put("paragraphHeightCss", jsMetrics.getDouble("paragraphHeightCss"))
            .put("probeFound", probeRect.getBoolean("found"))
            .put("probeParent", probeRect.getString("parent"))
            .put("probeLeftCss", probeRect.getDouble("left"))
            .put("probeTopCss", probeRect.getDouble("top"))
            .put("probeWidthCss", probeRect.getDouble("width"))
            .put("probeHeightCss", probeRect.getDouble("height"))
        File(panel.context.filesDir, "self-office-dpi-$name-${SystemClock.uptimeMillis()}.json")
            .writeText(profile.toString())
        Log.i("SelfOfficeWindowPanelTest", "DPI_PROFILE $profile")
        val cssProbe = captureProbeWhenVisible(panel, evidenceFolder.resolve("$name-css.png"))
        removeCssProbe(panel)
        val nativeProbe = captureNativeProbe(panel, evidenceFolder.resolve("$name-native.png"))
        assertEquals(
            "$name CSS 100px probe must render at the same width as 100dp native",
            nativeProbe.getInt("width").toDouble(),
            cssProbe.getInt("width").toDouble(),
            1.0,
        )
        assertEquals(
            "$name CSS 100px probe must render at the same height as 100dp native",
            nativeProbe.getInt("height").toDouble(),
            cssProbe.getInt("height").toDouble(),
            1.0,
        )
        return profile
            .put("cssProbeWidthPx", cssProbe.getInt("width"))
            .put("cssProbeHeightPx", cssProbe.getInt("height"))
            .put("nativeProbeWidthPx", nativeProbe.getInt("width"))
            .put("nativeProbeHeightPx", nativeProbe.getInt("height"))
            .put("nativeProbeTargetDp", 100)
    }

    private fun appendCssProbe(panel: SelfOfficeWindowPanel) {
        js(
            panel.webView,
            """(()=>{const old=document.querySelector('#self-office-dpi-probe');
                old?.remove();
                const probe=document.createElement('div');probe.id='self-office-dpi-probe';
                probe.style.cssText='position:fixed;left:0;top:0;width:100px;height:100px;background:rgb(255,0,255);z-index:2147483647;pointer-events:none';
                document.body.append(probe)})()""",
        )
    }

    private fun removeCssProbe(panel: SelfOfficeWindowPanel) {
        js(panel.webView, "document.querySelector('#self-office-dpi-probe')?.remove()")
    }

    private fun captureNativeProbe(panel: SelfOfficeWindowPanel, output: File): JSONObject {
        var probe: View? = null
        var sizePx = 0
        instrumentation.runOnMainSync {
            sizePx = (100 * panel.resources.displayMetrics.density).roundToInt()
            val created = View(panel.context).apply {
                setBackgroundColor(PROBE_COLOR)
                layoutParams = ViewGroup.LayoutParams(sizePx, sizePx)
            }
            probe = created
            panel.addView(created)
        }
        awaitFrames(panel)
        val bounds = captureAndScan(panel, output)
        instrumentation.runOnMainSync { probe?.let(panel::removeView) }
        return bounds.put("requestedPx", sizePx)
    }

    private fun captureAndScan(panel: SelfOfficeWindowPanel, output: File): JSONObject {
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "UiAutomation screenshot unavailable"
        }
        val bounds = scanProbe(panel, screenshot)
        FileOutputStream(output).use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Unable to save ${output.name}" }
        }
        screenshot.recycle()
        assertTrue("100px/dp probe was not visible in ${output.name}", bounds != null)
        return bounds!!.put("screenshot", output.absolutePath)
    }

    /** A viewport change re-rasterizes the page; the compositor can still show the previous frame for a few frames. */
    private fun captureProbeWhenVisible(panel: SelfOfficeWindowPanel, output: File): JSONObject {
        val deadline = SystemClock.uptimeMillis() + 4_000
        while (true) {
            awaitPaint(panel.webView)
            val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
                "UiAutomation screenshot unavailable"
            }
            val bounds = scanProbe(panel, screenshot)
            if (bounds != null) {
                FileOutputStream(output).use {
                    check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Unable to save ${output.name}" }
                }
                screenshot.recycle()
                return bounds.put("screenshot", output.absolutePath)
            }
            screenshot.recycle()
            if (SystemClock.uptimeMillis() >= deadline) {
                throw AssertionError("100px/dp probe was not visible in ${output.name} within 4s")
            }
            SystemClock.sleep(100)
        }
    }

    private fun scanProbe(panel: SelfOfficeWindowPanel, screenshot: Bitmap): JSONObject? {
        val location = IntArray(2)
        var width = 0
        var height = 0
        instrumentation.runOnMainSync {
            panel.webView.getLocationOnScreen(location)
            width = panel.webView.width
            height = panel.webView.height
        }
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (y in location[1] until (location[1] + height).coerceAtMost(screenshot.height)) {
            for (x in location[0] until (location[0] + width).coerceAtMost(screenshot.width)) {
                val color = screenshot.getPixel(x, y)
                if (Color.red(color) > 240 && Color.green(color) < 16 && Color.blue(color) > 240) {
                    left = minOf(left, x)
                    top = minOf(top, y)
                    right = maxOf(right, x)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        if (right < left || bottom < top) return null
        return JSONObject()
            .put("width", right - left + 1)
            .put("height", bottom - top + 1)
    }

    private fun awaitPaint(view: WebView) {
        val painted = CountDownLatch(1)
        instrumentation.runOnMainSync {
            view.postVisualStateCallback(
                SystemClock.uptimeMillis(),
                object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        view.postOnAnimation { view.postOnAnimation { painted.countDown() } }
                    }
                },
            )
        }
        assertTrue("view paint timed out", painted.await(10, TimeUnit.SECONDS))
    }

    private fun awaitFrames(view: View) {
        val painted = CountDownLatch(1)
        instrumentation.runOnMainSync {
            view.postOnAnimation {
                view.postOnAnimation {
                    view.post { painted.countDown() }
                }
            }
        }
        assertTrue("view frame timed out", painted.await(10, TimeUnit.SECONDS))
    }

    private fun applyDisplayMode(
        activity: MainActivity,
        store: DesktopCustomizationStore,
        original: DesktopCustomization,
        mode: DesktopDisplayMode,
    ) {
        val value = original.copy(displayMode = mode)
        store.save(value)
        activity.javaClass
            .getDeclaredMethod("applyDesktopCustomization", DesktopCustomization::class.java)
            .apply { isAccessible = true }
            .invoke(activity, value)
    }

    private fun transitionOverlayState(scenario: ActivityScenario<MainActivity>): String {
        var state = "none"
        scenario.onActivity { activity ->
            findTransitionOverlay(activity.window.decorView)?.let { state = "present(alpha=${it.alpha})" }
        }
        return state
    }

    /** The profile switch fades a screenshot of the previous scene, so sampling before it ends sees stale pixels. */
    private fun awaitTransitionCleared(scenario: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var pending = false
            scenario.onActivity { pending = findTransitionOverlay(it.window.decorView) != null }
            if (!pending) return
            SystemClock.sleep(50)
        }
        throw AssertionError("mode transition overlay did not clear within 5s")
    }

    private fun findTransitionOverlay(view: View): View? {
        if (view.contentDescription == "androiddesktop-mode-transition") return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) findTransitionOverlay(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun selectAtEnd(view: WebView, paragraph: Int) {
        js(
            view,
            """(()=>{const p=[...document.querySelectorAll('#editor > .paragraph')][$paragraph];
                const range=document.createRange();range.selectNodeContents(p);range.collapse(false);
                const selection=getSelection();selection.removeAllRanges();selection.addRange(range);
                document.querySelector('#editor').focus();return true})()""",
        )
    }

    private fun selectAcrossParagraphs(view: WebView, first: Int, last: Int) {
        js(
            view,
            """(()=>{const ps=[...document.querySelectorAll('#editor > .paragraph')];
                const textNode=n=>document.createTreeWalker(n,NodeFilter.SHOW_TEXT).nextNode();
                const range=document.createRange();range.setStart(textNode(ps[$first]),0);
                range.setEnd(textNode(ps[$last]),ps[$last].textContent.length);
                const selection=getSelection();selection.removeAllRanges();selection.addRange(range);
                document.querySelector('#editor').focus();
                return true})()""",
        )
    }

    private fun insertSoftBreak(view: WebView) {
        js(
            view,
            """(()=>{const editor=document.querySelector('#editor');
                return editor.dispatchEvent(new InputEvent('beforeinput',{
                    inputType:'insertLineBreak',bubbles:true,cancelable:true}))})()""",
        )
    }

    private fun js(view: WebView, code: String): String {
        val result = AtomicReference("")
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            view.evaluateJavascript(code) {
                result.set(it)
                latch.countDown()
            }
        }
        assertTrue("WebView JavaScript timed out", latch.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    /** Runs IME calls on the connection's own handler, the way InputMethodManager dispatches them. */
    private fun onInputThread(connection: InputConnection, block: InputConnection.() -> Unit) {
        val handler = requireNotNull(connection.handler) { "InputConnection has no handler" }
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        handler.post {
            try {
                connection.block()
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                latch.countDown()
            }
        }
        assertTrue("InputConnection thread timed out", latch.await(10, TimeUnit.SECONDS))
        failure.get()?.let { throw AssertionError("InputConnection call failed", it) }
    }

    private fun await(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 45_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Timed out: $stage")
    }

    private companion object {
        val PROBE_COLOR = Color.rgb(255, 0, 255)
    }
}
