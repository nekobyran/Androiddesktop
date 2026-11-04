package io.github.androiddesktop.office

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import io.github.androiddesktop.DesktopCustomization
import io.github.androiddesktop.DesktopCustomizationStore
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.MainActivity
import org.json.JSONTokener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.BufferedOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/** Exercises the real WebView -> Kotlin worker -> Rust JNI -> file path for the self Office window. */
@RunWith(AndroidJUnit4::class)
class SelfOfficeWindowPanelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun droppedFileWaitsForReadyAndConfirmsDirtyDocument() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-drop-${UUID.randomUUID()}").apply { mkdirs() }
        val first = File(folder, "first.docx")
        val second = File(folder, "second.docx")
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        createFixture(first)
        createFixture(second)
        SelfOfficeDocument.open(second).use { document ->
            document.execute(JSONObject().put("action", "replace_run_text").put("paragraph", 0)
                .put("run", 0).put("text", "dropped"))
            document.execute(JSONObject().put("action", "snapshot_to").put("path", second.absolutePath))
        }
        val dialogs = LinkedBlockingQueue<DesktopMaterialDialogSpec>()
        val exports = LinkedBlockingQueue<File>()
        val currentSource = AtomicReference<OfficeSource?>()
        val host = object : DesktopMaterialDialogHost {
            override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
                dialogs.offer(spec)
                return DesktopMaterialDialogHandle()
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var panel: SelfOfficeWindowPanel
                scenario.onActivity { activity ->
                    panel = SelfOfficeWindowPanel(activity, host, OfficeSource(Uri.fromFile(first), first.name),
                        onOpen = {}, onSaveAs = { _, file, _ -> exports.offer(file) },
                        onSourceChanged = { source, _ -> currentSource.set(source) })
                    activity.addContentView(panel, ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    panel.receiveDroppedFile(second, "original.docx")
                }
                try {
                    await("early drop opened after WebView ready") {
                        js(panel.webView, "document.querySelector('[data-paragraph=\"0\"]')?.textContent==='dropped'") == "true"
                    }
                    assertTrue(js(panel.webView, "document.querySelector('#title').textContent").contains("original"))
                    instrumentation.runOnMainSync { panel.receiveDroppedFile(File(folder, "unsupported.pdf")) }
                    val unsupported = requireNotNull(dialogs.poll(15, TimeUnit.SECONDS))
                    assertEquals("当前不能编辑此文档", unsupported.title.toString())
                    selectAtEnd(panel.webView, 0)
                    insertSoftBreak(panel.webView)
                    await("dropped document is dirty") { panel.hasUnsavedChanges }
                    instrumentation.runOnMainSync { panel.receiveDroppedFile(first) }
                    val canceled = requireNotNull(dialogs.poll(15, TimeUnit.SECONDS))
                    instrumentation.runOnMainSync {
                        requireNotNull(canceled.negativeAction).onClick(DesktopMaterialDialogHandle())
                    }
                    assertTrue("cancel keeps the dirty document", panel.hasUnsavedChanges)
                    assertTrue(paragraphTextOf(panel.webView, 0).contains("dropped"))
                    instrumentation.runOnMainSync { panel.receiveDroppedFile(first) }
                    val accepted = requireNotNull(dialogs.poll(15, TimeUnit.SECONDS))
                    instrumentation.runOnMainSync {
                        requireNotNull(accepted.neutralAction).onClick(DesktopMaterialDialogHandle())
                    }
                    await("discard opens the dropped replacement") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("段 0") &&
                            !panel.hasUnsavedChanges && currentSource.get()?.uri == Uri.fromFile(first)
                    }
                    instrumentation.runOnMainSync { panel.receiveDroppedFile(second, "restricted.docx", importCopy = true) }
                    val importDialog = requireNotNull(dialogs.poll(15, TimeUnit.SECONDS))
                    assertEquals("另存为文档副本", importDialog.title.toString())
                    instrumentation.runOnMainSync {
                        requireNotNull(importDialog.positiveAction).onClick(DesktopMaterialDialogHandle())
                    }
                    await("imported copy opened") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("dropped") && currentSource.get() == null
                    }
                    selectAtEnd(panel.webView, 0)
                    insertSoftBreak(panel.webView)
                    await("imported copy has unsaved edits") { panel.hasUnsavedChanges }
                    js(panel.webView, "document.querySelector('#save').click()")
                    val canceledExport = requireNotNull(exports.poll(15, TimeUnit.SECONDS))
                    assertTrue("imported copy asks for a save destination", canceledExport.isFile)
                    panel.cancelExport(canceledExport)
                    await("canceling save as keeps edits") { !canceledExport.exists() && panel.hasUnsavedChanges }
                    assertEquals("dropped", paragraphText(second, 0))
                    js(panel.webView, "document.querySelector('#save').click()")
                    val export = requireNotNull(exports.poll(15, TimeUnit.SECONDS))
                    val destination = File(folder, "saved-copy.docx")
                    panel.completeExport(export, Uri.fromFile(destination))
                    await("imported copy saved to chosen destination") { destination.isFile && !panel.hasUnsavedChanges }
                    assertEquals("dropped\n", paragraphText(destination, 0))
                } finally {
                    instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete() else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun imageMetadataPreservesBytesAndRejectsUnknownFormats() {
        val folder = File(instrumentation.targetContext.cacheDir, "self-office-image-meta-${UUID.randomUUID()}")
            .apply { mkdirs() }
        try {
            val gifBytes = Base64.decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==", Base64.DEFAULT)
            val decoded = BitmapFactory.decodeByteArray(gifBytes, 0, gifBytes.size)
            assertTrue("the GIF fixture decodes as an actual bitmap", decoded != null)
            decoded?.recycle()

            val gif = File(folder, "pixel.gif").apply { writeBytes(gifBytes) }
            val gifMeasurement = SelfOfficeImageImport.measure(gif, 1_000.0)
            assertEquals("image/gif", gifMeasurement.mime)
            assertEquals("1px becomes 0.75pt wide", 0.75, gifMeasurement.widthPt, 0.001)
            assertEquals("1px becomes 0.75pt high", 0.75, gifMeasurement.heightPt, 0.001)
            assertArrayEquals("GIF measurement leaves the file untouched", gifBytes, gif.readBytes())

            val svgBytes = buildString {
                append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                append("<!--")
                append("x".repeat(2_048))
                append("-->")
                append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"64px\" height=\"32px\">")
                append("<rect width=\"64\" height=\"32\"/>")
                append("</svg>")
            }.toByteArray(Charsets.UTF_8)
            val svg = File(folder, "diagram.svg").apply { writeBytes(svgBytes) }
            val svgMeasurement = SelfOfficeImageImport.measure(svg, 1_000.0)
            assertEquals("image/svg+xml", svgMeasurement.mime)
            assertEquals("SVG width converts from 64px", 48.0, svgMeasurement.widthPt, 0.001)
            assertEquals("SVG height converts from 32px", 24.0, svgMeasurement.heightPt, 0.001)
            assertArrayEquals("SVG measurement leaves the file untouched", svgBytes, svg.readBytes())

            val ordinaryXml = File(folder, "ordinary.xml").apply {
                writeText("<root><svg width=\"10\" height=\"10\"/></root>")
            }
            assertTrue(
                "ordinary XML is not an image",
                runCatching { SelfOfficeImageImport.measure(ordinaryXml, 1_000.0) }.isFailure,
            )

            val damaged = File(folder, "damaged.png").apply {
                writeBytes(
                    byteArrayOf(
                        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01,
                    ),
                )
            }
            assertTrue(
                "damaged image bytes are rejected",
                runCatching { SelfOfficeImageImport.measure(damaged, 1_000.0) }.isFailure,
            )
        } finally {
            folder.deleteRecursively()
        }
    }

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
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===1") == "true"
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
    fun findZoomAndNarrowToolbarKeepDocumentControlsReachable() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-zoom-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "查找缩放.docx")
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        createFixture(source)
        SelfOfficeDocument.open(source).use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 100)
                    .put("run", 0)
                    .put("text", "长段落内容".repeat(300) + "长段末尾针"),
            )
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", source.absolutePath),
            )
        }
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
                    await("zoom fixture loaded") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('[data-paragraph]').length===257",
                        ) == "true"
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    resizeWebViewToCssWidth(panel, 320)

                    js(panel.webView, "document.documentElement.style.setProperty('--ui-scale','2')")
                    val compact = JSONObject(
                        JSONTokener(
                            js(
                                panel.webView,
                                """JSON.stringify((()=>{const toolbar=document.querySelector('#toolbar'),
                                    workspace=document.querySelector('#workspace');
                                    return {toolbarHeight:toolbar.getBoundingClientRect().height,
                                        workspaceHeight:workspace.getBoundingClientRect().height}})())""",
                            ),
                        ).nextValue().toString(),
                    )
                    assertTrue(
                        "large text keeps the narrow toolbar to one scrollable row: $compact",
                        compact.getDouble("toolbarHeight") <= 80.0,
                    )
                    assertTrue(
                        "the compact toolbar leaves usable document height: $compact",
                        compact.getDouble("workspaceHeight") >= 160.0,
                    )

                    click(panel, "insert-table")
                    await("compact table dialog opened") {
                        js(panel.webView, "document.querySelector('#table-dialog')?.open===true") == "true"
                    }
                    assertDialogFitsViewport(panel, "table-dialog", "compact")
                    val dialog = JSONObject(
                        JSONTokener(
                            js(
                                panel.webView,
                                """JSON.stringify((()=>{const dialog=document.querySelector('#table-dialog'),
                                    button=document.querySelector('#table-confirm');
                                    const outer=dialog.getBoundingClientRect(),action=button.getBoundingClientRect();
                                    return {dialogTop:outer.top,dialogBottom:outer.bottom,
                                        buttonTop:action.top,buttonBottom:action.bottom}})())""",
                            ),
                        ).nextValue().toString(),
                    )
                    assertTrue(
                        "the table confirmation stays visible in a short dialog: $dialog",
                        dialog.getDouble("buttonTop") >= dialog.getDouble("dialogTop") &&
                            dialog.getDouble("buttonBottom") <= dialog.getDouble("dialogBottom"),
                    )
                    js(panel.webView, "document.querySelector('#table-dialog').close()")

                    val found = JSONObject(
                        JSONTokener(
                            js(
                                panel.webView,
                                """JSON.stringify((()=>{const workspace=document.querySelector('#workspace');
                                    workspace.scrollTo({top:0,behavior:'instant'});
                                    state.selection={anchor:{paragraph:0,offset_utf16:0},
                                        head:{paragraph:0,offset_utf16:0}};
                                    document.querySelector('#find-text').value='段 256';
                                    findNext();
                                    const node=state.nodes[256],outer=workspace.getBoundingClientRect(),
                                        target=node.getBoundingClientRect();
                                    return {scrollTop:workspace.scrollTop,targetTop:target.top,
                                        targetBottom:target.bottom,viewportTop:outer.top,
                                        viewportBottom:outer.bottom}})())""",
                            ),
                        ).nextValue().toString(),
                    )
                    assertTrue(
                        "find scrolls an off-screen match into the workspace: $found",
                        found.getDouble("targetBottom") > found.getDouble("viewportTop") &&
                            found.getDouble("targetTop") < found.getDouble("viewportBottom"),
                    )
                    js(
                        panel.webView,
                        """(()=>{const workspace=document.querySelector('#workspace');
                            workspace.scrollTo({top:0,behavior:'instant'});
                            state.selection={anchor:{paragraph:0,offset_utf16:0},
                                head:{paragraph:0,offset_utf16:0}};
                            const viewport=document.querySelector('meta[name="viewport"]').content,
                                viewportWidth=Number(viewport.match(/width=(\d+)/)[1]),
                                initialScale=Number(viewport.match(/initial-scale=([\d.]+)/)[1]),
                                density=initialScale*devicePixelRatio;
                            document.documentElement.style.setProperty('--ui-scale','1.99');
                            displayScale({fontScale:2,desktop:document.body.classList.contains('desktop-ui'),widthPx:viewportWidth*density,density});
                            window.findPendingAnchorWasScheduled=pendingViewportFrame!==0;
                            document.querySelector('#find-text').value='长段末尾针';
                            findNext();
                            const snapshot=()=>{const range=getSelection().getRangeAt(0).getBoundingClientRect(),
                                outer=workspace.getBoundingClientRect();
                                return {text:getSelection().toString(),top:range.top,bottom:range.bottom,
                                    viewportTop:outer.top,viewportBottom:outer.bottom,scrollTop:workspace.scrollTop,
                                    scrollHeight:workspace.scrollHeight,clientHeight:workspace.clientHeight,
                                    documentZoom:getComputedStyle(document.querySelector('#editor')).zoom,
                                    uiFont:getComputedStyle(document.documentElement).fontSize,dpr:devicePixelRatio,
                                    visualScale:visualViewport?.scale,meta:document.querySelector('meta[name="viewport"]').content}};
                            requestAnimationFrame(()=>requestAnimationFrame(()=>window.findAfterTwoFrames=snapshot()));
                            setTimeout(()=>window.findAfter500ms=snapshot(),500)})()""",
                    )
                    assertEquals("scale change schedules an anchor before find", "true", js(panel.webView, "window.findPendingAnchorWasScheduled"))
                    try { await("find remains visible after pending anchor frames and 500 ms") {
                        js(
                            panel.webView,
                            """(()=>[window.findAfterTwoFrames,window.findAfter500ms].every(result=>result&&
                                result.text==='长段末尾针'&&result.top>=result.viewportTop-1&&
                                result.bottom<=result.viewportBottom+1))()""",
                        ) == "true"
                    } } catch (failure: AssertionError) {
                        val snapshots = js(panel.webView, "JSON.stringify({frame2:window.findAfterTwoFrames,after500ms:window.findAfter500ms})")
                        throw AssertionError("Find range snapshots: $snapshots", failure)
                    }
                    await("find reveals a match at the end of a tall paragraph") {
                        val match = JSONObject(
                            JSONTokener(
                                js(
                                    panel.webView,
                                    """JSON.stringify((()=>{const workspace=document.querySelector('#workspace'),
                                        selection=window.getSelection(),range=selection?.rangeCount?selection.getRangeAt(0):null,
                                        rect=range?.getBoundingClientRect(),outer=workspace.getBoundingClientRect(),
                                        paragraph=range?.startContainer?.parentElement?.closest?.('[data-paragraph]');
                                        return {text:selection?.toString()||'',paragraph:paragraph?Number(paragraph.dataset.paragraph):-1,
                                            top:rect?.top??-1,bottom:rect?.bottom??-1,
                                            viewportTop:outer.top,viewportBottom:outer.bottom}})())""",
                                ),
                            ).nextValue().toString(),
                        )
                        match.getString("text") == "长段末尾针" &&
                            match.getInt("paragraph") == 100 &&
                            match.getDouble("top") >= match.getDouble("viewportTop") - 1.0 &&
                            match.getDouble("bottom") <= match.getDouble("viewportBottom") + 1.0
                    }
                    js(panel.webView, "document.querySelector('#find-close').click()")

                    val widthPx = panel.webView.width
                    val density = panel.resources.displayMetrics.density
                    js(
                        panel.webView,
                        "window.displayScale({fontScale:1,desktop:false,widthPx:$widthPx,density:$density})",
                    )
                    await("font scale reset") {
                        js(
                            panel.webView,
                            "getComputedStyle(document.documentElement).fontSize==='14px'&&" +
                                "pendingViewportFrame===0",
                        ) == "true"
                    }
                    awaitFrames(panel)
                    js(
                        panel.webView,
                        "state.nodes[100].scrollIntoView({block:'start',behavior:'instant'})",
                    )
                    await("long paragraph fills the narrow viewport") {
                        js(
                            panel.webView,
                            """(()=>{const workspace=document.querySelector('#workspace'),
                                node=state.nodes[100],anchor=viewportAnchor();
                                return node.getBoundingClientRect().height>workspace.getBoundingClientRect().height&&
                                    anchor?.node===node})()""",
                        ) == "true"
                    }
                    val anchor = JSONObject(
                        JSONTokener(
                            js(
                                panel.webView,
                                """JSON.stringify((()=>{const workspace=document.querySelector('#workspace'),
                                    visible=viewportAnchor(),node=visible.node,
                                    outer=workspace.getBoundingClientRect();
                                    return {index:state.nodes.indexOf(visible.node),offset:visible.offset,
                                        paragraphHeight:node.getBoundingClientRect().height,
                                        viewportHeight:outer.height}})())""",
                            ),
                        ).nextValue().toString(),
                    )
                    assertTrue(
                        "the long paragraph covers the viewport anchor: $anchor",
                        anchor.getDouble("paragraphHeight") > anchor.getDouble("viewportHeight"),
                    )
                    js(
                        panel.webView,
                        "window.displayScale({fontScale:2,desktop:false,widthPx:$widthPx,density:$density});" +
                            "window.displayScale({fontScale:1.5,desktop:false,widthPx:$widthPx,density:$density});" +
                            "window.displayScale({fontScale:2.5,desktop:false,widthPx:$widthPx,density:$density})",
                    )
                    await("rapid scale changes keep the first long-paragraph anchor") {
                        val after = js(
                            panel.webView,
                            """(()=>{const node=state.nodes[${anchor.getInt("index")}],
                                workspace=document.querySelector('#workspace'),
                                target=node.getBoundingClientRect(),outer=workspace.getBoundingClientRect();
                                return JSON.stringify({offset:target.top-outer.top,bottom:target.bottom,
                                    viewportTop:outer.top,viewportBottom:outer.bottom,
                                    pending:pendingViewportFrame!==0})})()""",
                        )
                        val metrics = JSONObject(JSONTokener(after).nextValue().toString())
                        Math.abs(metrics.getDouble("offset") - anchor.getDouble("offset")) <= 1.0 &&
                            metrics.getDouble("bottom") > metrics.getDouble("viewportTop") &&
                            !metrics.getBoolean("pending")
                    }
                    js(
                        panel.webView,
                        """(()=>{const workspace=document.querySelector('#workspace'),node=state.nodes[${anchor.getInt("index")}],
                            paper=document.querySelector('#editor');window.zoomEvidence={samples:[],scroll:[]};
                            const sample=label=>{const target=node.getBoundingClientRect(),outer=workspace.getBoundingClientRect(),
                                p=paper.getBoundingClientRect(),selection=getSelection(),
                                selected=selection?.rangeCount?selection.getRangeAt(0).getBoundingClientRect():null;
                                window.zoomEvidence.samples.push({label,anchorIndex:${anchor.getInt("index")},
                                    target:{top:target.top,bottom:target.bottom,height:target.height},
                                    workspace:{top:outer.top,height:outer.height,scrollTop:workspace.scrollTop,
                                        scrollHeight:workspace.scrollHeight,clientHeight:workspace.clientHeight},
                                    paper:{top:p.top,height:p.height,offsetHeight:paper.offsetHeight,zoom:getComputedStyle(paper).zoom},
                                    dpr:devicePixelRatio,visual:{scale:visualViewport?.scale,width:visualViewport?.width,
                                        height:visualViewport?.height,offsetTop:visualViewport?.offsetTop},
                                    innerWidth,userAgent:navigator.userAgent,meta:document.querySelector('meta[name="viewport"]').content,
                                    uiFont:getComputedStyle(document.documentElement).fontSize,
                                    active:document.activeElement?.id,selection:selected?{top:selected.top,bottom:selected.bottom}:null})};
                            workspace.addEventListener('scroll',()=>window.zoomEvidence.scroll.push(workspace.scrollTop));
                            sample('before');const originalKeep=keepViewportAnchor;
                            keepViewportAnchor=anchor=>{const outer=workspace.getBoundingClientRect(),
                                before=anchor.node.getBoundingClientRect().top-outer.top,scrollBefore=workspace.scrollTop,
                                requested=before-anchor.offset;originalKeep(anchor);
                                const after=anchor.node.getBoundingClientRect().top-workspace.getBoundingClientRect().top;
                                window.zoomEvidence.keep={anchorIndex:state.nodes.indexOf(anchor.node),anchorOffset:anchor.offset,
                                    requested,scrollBefore,scrollAfter:workspace.scrollTop,
                                    offsetBefore:before,offsetAfter:after,expectedOffset:anchor.offset}};
                            try{document.querySelector('#zoom').value='2';
                                document.querySelector('#zoom').dispatchEvent(new Event('change'))}
                            finally{keepViewportAnchor=originalKeep}sample('sync');
                            requestAnimationFrame(()=>{sample('frame1');requestAnimationFrame(()=>sample('frame2'))});
                            setTimeout(()=>sample('500ms'),500)})()""",
                    )
                    var lastZoomMetrics = "not observed"
                    try {
                    await("zoom keeps the long paragraph anchored") {
                        val after = js(
                            panel.webView,
                            """(()=>{const node=state.nodes[${anchor.getInt("index")}],
                                workspace=document.querySelector('#workspace'),
                                target=node.getBoundingClientRect(),outer=workspace.getBoundingClientRect();
                                return JSON.stringify({offset:target.top-outer.top,bottom:target.bottom,
                                    viewportTop:outer.top,viewportBottom:outer.bottom,paragraphHeight:target.height,
                                    scrollTop:workspace.scrollTop,scrollHeight:workspace.scrollHeight,
                                    clientHeight:workspace.clientHeight,zoom:getComputedStyle(node).zoom,
                                    documentZoom:getComputedStyle(document.documentElement).getPropertyValue('--document-zoom'),
                                    dpr:devicePixelRatio,visualScale:visualViewport?.scale,
                                    pending:pendingViewportFrame,viewportContent:document.querySelector('meta[name="viewport"]').content})})()""",
                        )
                        lastZoomMetrics = after
                        val metrics = JSONObject(JSONTokener(after).nextValue().toString())
                        Math.abs(metrics.getDouble("offset") - anchor.getDouble("offset")) <= 1.0 &&
                            metrics.getDouble("bottom") > metrics.getDouble("viewportTop") &&
                            metrics.getDouble("offset") < metrics.getDouble("viewportBottom") -
                            metrics.getDouble("viewportTop")
                    }
                    } catch (failure: AssertionError) {
                        val timeline = js(panel.webView, "JSON.stringify(window.zoomEvidence)")
                        val webViewPackage = android.webkit.WebView.getCurrentWebViewPackage()
                        throw AssertionError("Zoom anchor before=$anchor after=$lastZoomMetrics " +
                            "webView=${webViewPackage?.packageName}:${webViewPackage?.versionName} timeline=$timeline", failure)
                    }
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
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===1") == "true"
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
                        js(panel.webView, "document.querySelector('[data-paragraph=\"0\"]').textContent"),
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
    fun documentMessagesExposeStructureOnlyWhenTheBlockTreeChanges() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-structure-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "结构.docx")
        writeDocx(source, pngBytes(8, Color.RED), intro = "Intro", boxText = "Box")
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
                        initial = null,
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
                    await("editor bridge ready") {
                        js(
                            panel.webView,
                            "typeof window.SelfOfficeUi==='object'&&typeof window.SelfOfficeHost==='object'",
                        ) == "true"
                    }
                    js(
                        panel.webView,
                        "window.__messages=[];(()=>{const receive=window.SelfOfficeUi.receive;" +
                            "window.SelfOfficeUi.receive=message=>{window.__messages.push(message);return receive(message)}})()",
                    )
                    panel.open(OfficeSource(Uri.fromFile(source), source.name))
                    val document = awaitMessage(panel) { it.optString("type") == "document" }
                    val docId = document.getJSONObject("info").getLong("id")
                    assertTrue("document handle is exposed to the editor", docId > 0)
                    val structure = document.getJSONObject("structure")
                    val indices = mutableListOf<Int>()
                    paragraphIndices(structure.getJSONArray("blocks"), indices)
                    assertEquals(
                        "every paragraph index appears exactly once in the block tree",
                        (0 until document.getInt("total")).toList(),
                        indices.sorted(),
                    )
                    assertTrue("structure reports the document revision", structure.has("revision"))

                    command(panel, "text-edit", """{"action":"replace_run_text","paragraph":0,"run":0,"text":"Changed"}""")
                    val textEdit = awaitMessage(panel) { it.optString("id") == "text-edit" }
                    assertTrue("a plain text edit must not resend the block tree", !textEdit.has("structure"))

                    command(panel, "split", """{"action":"insert_paragraph_before","paragraph":1,"text":"New"}""")
                    val split = awaitMessage(panel) { it.optString("id") == "split" }
                    assertTrue("a structural edit resends the block tree", split.has("structure"))
                    assertEquals(
                        "the resent tree matches the command revision",
                        split.getJSONObject("info").getLong("revision"),
                        split.getJSONObject("structure").getLong("revision"),
                    )
                    val afterSplit = mutableListOf<Int>()
                    paragraphIndices(split.getJSONObject("structure").getJSONArray("blocks"), afterSplit)
                    assertEquals(
                        "a split keeps every paragraph once",
                        (0 until document.getInt("total") + 1).toList(),
                        afterSplit.sorted(),
                    )

                    command(panel, "undo", """{"action":"undo"}""")
                    val undo = awaitMessage(panel) { it.optString("id") == "undo" }
                    assertTrue("undo resends the block tree", undo.has("structure"))
                    val afterUndo = mutableListOf<Int>()
                    paragraphIndices(undo.getJSONObject("structure").getJSONArray("blocks"), afterUndo)
                    assertEquals(
                        "undo restores the original paragraph count",
                        (0 until document.getInt("total")).toList(),
                        afterUndo.sorted(),
                    )

                    val odt = File(folder, "结构.odt").apply { writeOdt(this, pngBytes(10, Color.GREEN)) }
                    panel.open(OfficeSource(Uri.fromFile(odt), odt.name))
                    val odtDocument = awaitMessage(panel) {
                        it.optString("type") == "document" &&
                            it.getJSONObject("info").getLong("id") != docId
                    }
                    assertTrue(
                        "ODT covered cells keep their blocks",
                        structureHasCoveredCell(
                            odtDocument.getJSONObject("structure").getJSONArray("blocks"),
                        ),
                    )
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
    fun referencedImagesLoadThroughTheMediaOriginAndDoNotLeakAcrossDocuments() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-media-${UUID.randomUUID()}").apply { mkdirs() }
        val first = File(folder, "A.docx").apply { writeDocx(this, pngBytes(8, Color.RED)) }
        val second = File(folder, "B.docx").apply { writeDocx(this, pngBytes(12, Color.BLUE)) }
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
                        initial = null,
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
                    await("editor bridge ready") {
                        js(
                            panel.webView,
                            "typeof window.SelfOfficeUi==='object'&&typeof window.SelfOfficeHost==='object'",
                        ) == "true"
                    }
                    js(
                        panel.webView,
                        "window.__messages=[];(()=>{const receive=window.SelfOfficeUi.receive;" +
                            "window.SelfOfficeUi.receive=message=>{window.__messages.push(message);return receive(message)}})()",
                    )
                    var cacheMode = WebSettings.LOAD_DEFAULT
                    scenario.onActivity { cacheMode = panel.webView.settings.cacheMode }
                    assertEquals(
                        "Office WebView must not reuse document-scoped media from its RAM cache",
                        WebSettings.LOAD_NO_CACHE,
                        cacheMode,
                    )
                    panel.open(OfficeSource(Uri.fromFile(first), first.name))
                    val firstDocument = awaitMessage(panel) { it.optString("type") == "document" }
                    val firstId = firstDocument.getJSONObject("info").getLong("id")
                    assertEquals("8", loadMedia(panel, firstId, "word/media/image1.png"))

                    panel.open(OfficeSource(Uri.fromFile(second), second.name))
                    val secondDocument = awaitMessage(panel) {
                        it.optString("type") == "document" &&
                            it.getJSONObject("info").getLong("id") != firstId
                    }
                    val secondId = secondDocument.getJSONObject("info").getLong("id")
                    assertEquals("12", loadMedia(panel, secondId, "word/media/image1.png"))

                    assertEquals("error", loadMedia(panel, firstId, "word/media/image1.png"))
                    assertEquals("error", loadMedia(panel, secondId, "word/document.xml"))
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
    fun imageObjectCharacterKeepsTypingOrderDeleteAndUndo() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-image-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "图片.docx")
        writeDocx(source, pngBytes(8, Color.RED))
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
                    await("picture paragraph rendered") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')!==null",
                        ) == "true"
                    }
                    js(
                        panel.webView,
                        """(()=>{window.__imeTrace=[];const editor=document.querySelector('#editor');
                            editor.addEventListener('beforeinput',event=>{
                              let target=null;try{target=targetSelection(event)}catch(error){target={error:String(error)}}
                              window.__imeTrace.push({at:'beforeinput',inputType:event.inputType,data:event.data,
                                target:target,selection:window.selectionFromDom()||null,
                                text:window.paragraphText(document.querySelector('[data-paragraph="0"]'))});
                            },true);return true})()""",
                    )
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    caret(panel.webView, 0, 5)
                    traceCaret(panel, "caret5", 0)
                    val connection = inputConnection(panel)

                    onInputThread(connection) { commitText("X", 1) }
                    await("typing before the picture") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("IntroX\uFFFCTail")
                    }
                    caret(panel.webView, 0, 7)
                    traceCaret(panel, "caret7", 0)
                    onInputThread(connection) { commitText("Y", 1) }
                    await("typing after the picture") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("IntroX\uFFFCYTail")
                    }
                    await("picture edits are dirty") { panel.hasUnsavedChanges }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("picture edits saved") { !panel.hasUnsavedChanges }
                    assertEquals("IntroX\uFFFCYTail", paragraphText(source, 0))
                    assertEquals("word/media/image1.png", firstImageResource(source))

                    caret(panel.webView, 0, 7)
                    traceCaret(panel, "caret7-before-delete", 0)
                    onInputThread(connection) { deleteSurroundingText(1, 0) }
                    await("one character delete removes the picture atom") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')===null",
                        ) == "true" && panel.hasUnsavedChanges
                    }
                    await("surrounding text keeps both typed letters") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("IntroXYTail")
                    }

                    js(panel.webView, "document.querySelector('#undo').click()")
                    await("undo restores the picture atom") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')!==null",
                        ) == "true"
                    }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("restored picture saved") { !panel.hasUnsavedChanges }
                    assertEquals("IntroX\uFFFCYTail", paragraphText(source, 0))
                    assertEquals("word/media/image1.png", firstImageResource(source))
                } finally {
                    if (panelCreated) {
                        runCatching {
                            Log.i(
                                "SelfOfficeWindowPanelTest",
                                "IMAGE_IME_TRACE " +
                                    js(panel.webView, "JSON.stringify(window.__imeTrace||[])") +
                                    " text=" + js(
                                        panel.webView,
                                        "window.paragraphText(document.querySelector('[data-paragraph=\"0\"]'))",
                                    ) +
                                    " selection=" + js(panel.webView, "JSON.stringify(window.selectionFromDom()||null)"),
                            )
                        }.onFailure { Log.w("SelfOfficeWindowPanelTest", "image trace unavailable", it) }
                        instrumentation.runOnMainSync { panel.dispose() }
                    }
                }
            }
        } finally {
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun tableCellImeSplitUndoSaveAndReopenKeepMergedStructure() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-table-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "表格.docx")
        writeDocx(source, pngBytes(8, Color.RED))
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
                    await("table document loaded") {
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===8") == "true"
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    js(
                        panel.webView,
                        "window.restoreSelection({anchor:{paragraph:2,offset_utf16:1},head:{paragraph:2,offset_utf16:1}})",
                    )
                    val connection = inputConnection(panel)
                    onInputThread(connection) { commitText("中文", 1) }
                    await("cell text committed") {
                        js(
                            panel.webView,
                            "window.paragraphText(document.querySelector('[data-paragraph=\"2\"]'))==='A中文'",
                        ) == "true"
                    }
                    await("cell edit is dirty") { panel.hasUnsavedChanges }

                    awaitPaint(panel.webView)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
                        "UiAutomation screenshot unavailable"
                    }
                    val screenshotFile = File(context.filesDir, "self-office-table-${SystemClock.uptimeMillis()}.png")
                    FileOutputStream(screenshotFile).use { output ->
                        check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            "Unable to save ${screenshotFile.name}"
                        }
                    }
                    screenshot.recycle()
                    Log.i("SelfOfficeWindowPanelTest", "TABLE_SCREENSHOT ${screenshotFile.absolutePath}")

                    caret(panel.webView, 2, 3)
                    onInputThread(connection) { commitText("\n", 1) }
                    await("cell split rendered inside the same cell") {
                        js(panel.webView, cellParagraphCount(2)) == "3"
                    }
                    await("caret follows the new cell paragraph") {
                        js(panel.webView, "window.selectionFromDom()?.anchor?.paragraph") == "3" &&
                            js(panel.webView, "window.selectionFromDom()?.anchor?.offset_utf16") == "0"
                    }
                    assertEquals(
                        "the split cell keeps both halves",
                        JSONObject.quote(""),
                        paragraphTextOf(panel.webView, 3),
                    )

                    js(panel.webView, "document.querySelector('#undo').click()")
                    await("undo restores the merged cell paragraph count") {
                        js(panel.webView, cellParagraphCount(2)) == "2"
                    }
                    await("undo restores the cell text") {
                        js(
                            panel.webView,
                            "window.paragraphText(document.querySelector('[data-paragraph=\"2\"]'))==='A中文'",
                        ) == "true"
                    }

                    js(panel.webView, "document.querySelector('#save').click()")
                    await("table document saved") { !panel.hasUnsavedChanges }
                    assertEquals("A中文", paragraphText(source, 2))
                    val reopened = structureOf(source)
                    val reopenedBlocks = reopened.getJSONArray("blocks")
                    assertEquals(2, firstCellBlocks(reopenedBlocks).length())
                    assertEquals(1, firstCell(reopenedBlocks).getInt("colSpan"))
                    assertEquals(2, firstCell(reopenedBlocks).getInt("rowSpan"))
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
    fun enterInsideTextboxOwnerParagraphBuffersTheFollowingTyping() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-textbox-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "文本框.docx")
        writeDocx(
            source,
            pngBytes(8, Color.RED),
            document = docxDocument("Intro", "Box", textboxFirst = true),
        )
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
                    await("textbox document rendered") {
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===8") == "true" &&
                            js(
                                panel.webView,
                                "document.querySelectorAll('.doc-container[data-role=\"textBox\"]').length===1",
                            ) == "true"
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    caret(panel.webView, 0, 10)
                    val connection = inputConnection(panel)

                    // A composition spanning body and table must be rejected without touching the document.
                    js(
                        panel.webView,
                        "window.restoreSelection({anchor:{paragraph:0,offset_utf16:10}," +
                            "head:{paragraph:2,offset_utf16:1}})",
                    )
                    onInputThread(connection) {
                        setComposingText("拒", 1)
                        finishComposingText()
                    }
                    await("cross-container composition is rejected") {
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===8") == "true" &&
                            paragraphTextOf(panel.webView, 0) == JSONObject.quote("Intro\uFFFCTail") &&
                            paragraphTextOf(panel.webView, 2) == JSONObject.quote("A") &&
                            js(
                                panel.webView,
                                "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')!==null",
                            ) == "true" &&
                            js(
                                panel.webView,
                                "document.querySelectorAll('.doc-container[data-role=\"textBox\"]').length===1",
                            ) == "true" &&
                            js(panel.webView, "document.querySelectorAll('.doc-table').length===1") == "true" &&
                            !panel.hasUnsavedChanges
                    }

                    caret(panel.webView, 0, 10)
                    // The character arrives while the split is still in flight, so it must replay on Rust's caret.
                    onInputThread(connection) {
                        commitText("\n", 1)
                        commitText("Z", 1)
                    }
                    await("owner paragraph split by the real enter") {
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===9") == "true"
                    }
                    await("buffered typing lands in the new paragraph") {
                        js(
                            panel.webView,
                            "window.paragraphText(document.querySelector('[data-paragraph=\"2\"]'))==='Z'",
                        ) == "true"
                    }
                    assertEquals(
                        "the textbox container is rendered exactly once",
                        "1",
                        js(panel.webView, "document.querySelectorAll('.doc-container[data-role=\"textBox\"]').length"),
                    )
                    assertEquals(
                        "the textbox keeps its paragraph at index 1",
                        JSONObject.quote("1"),
                        js(
                            panel.webView,
                            "document.querySelector('.doc-container[data-role=\"textBox\"] [data-paragraph]')?.dataset?.paragraph",
                        ),
                    )
                    assertEquals(
                        "the textbox paragraph is unchanged",
                        JSONObject.quote("Box"),
                        js(
                            panel.webView,
                            "window.paragraphText(document.querySelector('.doc-container[data-role=\"textBox\"] [data-paragraph]'))",
                        ),
                    )
                    await("owner paragraph edit is dirty") { panel.hasUnsavedChanges }

                    js(panel.webView, "document.querySelector('#save').click()")
                    await("textbox document saved") { !panel.hasUnsavedChanges }
                    val texts = paragraphTexts(source)
                    assertEquals("the buffered character is saved once", 1, texts.count { it == "Z" })
                    assertEquals("the textbox text is saved once", 1, texts.count { it == "Box" })
                    assertEquals("Box", texts[1])
                    assertEquals("Z", texts[2])
                    val reopened = structureOf(source)
                    val reopenedBlocks = reopened.getJSONArray("blocks")
                    assertEquals("one textbox container survives", 1, containerCount(reopenedBlocks, "textBox"))
                    val textboxParagraph = requireNotNull(containerParagraph(reopenedBlocks, "textBox"))
                    assertEquals(1, textboxParagraph)
                    assertEquals("Box", paragraphText(source, textboxParagraph))
                    assertEquals("Z", paragraphText(source, 2))
                    assertEquals(9, paragraphInfo(source).getInt("total"))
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
    fun toolbarTableFlowKeepsStructureThroughCellImeUndoAndSave() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val originalAndroidScale = GlobalUiScale.scale(context, DesktopDisplayMode.Android)
        val folder = File(context.cacheDir, "self-office-toolbar-table-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "工具栏表格.docx")
        writeTextDoc(source, "Intro")
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        try {
            // Chromium ViewAndroid::OnSizeChangedInternal rounds physical bounds up to integer DIP.
            // System density makes this DOM fixture's 320 CSS px representable without page scaling.
            GlobalUiScale.setScale(context, DesktopDisplayMode.Android, 100)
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
                    await("toolbar editor ready") {
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===1") == "true"
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    resizeWebViewToCssWidth(panel, 320)

                    click(panel, "insert-table")
                    await("table dialog opened") {
                        js(panel.webView, "document.querySelector('#table-dialog')?.open===true") == "true"
                    }
                    assertDialogFitsViewport(panel, "table-dialog", "table")
                    selectValue(panel, "table-rows", "2")
                    selectValue(panel, "table-columns", "2")
                    click(panel, "table-confirm")
                    await("2x2 table inserted") {
                        js(panel.webView, "document.querySelectorAll('.doc-table tr').length===2&&" +
                            "document.querySelectorAll('.doc-table td').length===4") == "true"
                    }

                    js(
                        panel.webView,
                        """(()=>{const p=document.querySelector('.doc-table td [data-paragraph]');
                            const index=Number(p.dataset.paragraph);
                            window.restoreSelection({anchor:{paragraph:index,offset_utf16:0},
                                head:{paragraph:index,offset_utf16:0}});return true})()""",
                    )
                    val connection = inputConnection(panel)
                    onInputThread(connection) { commitText("表", 1) }
                    await("cell receives the real IME text") {
                        js(
                            panel.webView,
                            "document.querySelector('.doc-table td').textContent.includes('表')",
                        ) == "true"
                    }
                    js(
                        panel.webView,
                        "document.querySelector('.doc-table').scrollIntoView({block:'center'})",
                    )
                    captureUiScreenshot(panel, "table-toolbar-2x2")

                    selectValue(panel, "table-actions", "append_table_row")
                    await("table row appended") {
                        js(panel.webView, "document.querySelectorAll('.doc-table tr').length===3") == "true"
                    }
                    selectValue(panel, "table-actions", "append_table_column")
                    await("table column appended") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('.doc-table tr')[0].querySelectorAll('td').length===3",
                        ) == "true"
                    }
                    click(panel, "undo")
                    await("undo restores two columns") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('.doc-table tr')[0].querySelectorAll('td').length===2",
                        ) == "true"
                    }
                    click(panel, "undo")
                    await("undo restores two rows") {
                        js(panel.webView, "document.querySelectorAll('.doc-table tr').length===2") == "true"
                    }
                    await("cell text survives the history moves") {
                        js(
                            panel.webView,
                            "document.querySelector('.doc-table td').textContent.includes('表')",
                        ) == "true"
                    }

                    selectValue(panel, "table-actions", "remove_table")
                    await("table removed") {
                        js(panel.webView, "document.querySelectorAll('.doc-table').length===0") == "true"
                    }
                    click(panel, "undo")
                    await("undo restores the table") {
                        js(panel.webView, "document.querySelectorAll('.doc-table').length===1") == "true"
                    }

                    js(panel.webView, "document.querySelector('#save').click()")
                    await("table document saved") { !panel.hasUnsavedChanges }
                    val reopened = structureOf(source).getJSONArray("blocks")
                    var reopenedTables = 0
                    for (index in 0 until reopened.length()) {
                        val block = reopened.getJSONObject(index)
                        if (block.getString("kind") != "table") continue
                        reopenedTables++
                        val rows = block.getJSONArray("rows")
                        assertEquals("saved table keeps two rows", 2, rows.length())
                        assertEquals(
                            "saved table keeps two cells per row",
                            2,
                            rows.getJSONObject(0).getJSONArray("cells").length(),
                        )
                    }
                    assertEquals("exactly one table is saved", 1, reopenedTables)
                    assertTrue(
                        "the cell text is saved",
                        paragraphTexts(source).any { it.contains("表") },
                    )
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Android, originalAndroidScale)
            store.save(original)
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun pickedImageFollowsTheNativeInsertPathAndUndoesCleanly() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val originalAndroidScale = GlobalUiScale.scale(context, DesktopDisplayMode.Android)
        val folder = File(context.cacheDir, "self-office-pick-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "插图.docx")
        SelfOfficeDocument.createText("docx").use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 0)
                    .put("run", 0)
                    .put("text", "Intro"),
            )
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", source.absolutePath),
            )
        }
        val pickFolder = File(context.cacheDir, "file_manager_open").apply { mkdirs() }
        val picked = File(pickFolder, "picked-${UUID.randomUUID()}.png")
        picked.writeBytes(pngBytes(16, Color.RED))
        val pickedUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", picked)
        val recentIndex = File(context.filesDir, "office-recent.json")
        val previousRecent = recentIndex.takeIf { it.isFile }?.readBytes()
        try {
            // Use the same system-density DOM fixture as the toolbar dialog test (integer DIP).
            GlobalUiScale.setScale(context, DesktopDisplayMode.Android, 100)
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
                        onPickImage = { _, done -> done(pickedUri) },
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
                    await("image document loaded") {
                        js(panel.webView, "document.querySelectorAll('[data-paragraph]').length===1") == "true"
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    js(
                        panel.webView,
                        "window.restoreSelection({anchor:{paragraph:0,offset_utf16:5}," +
                            "head:{paragraph:0,offset_utf16:5}})",
                    )
                    click(panel, "insert-image")
                    await("picked image is rendered by the editor") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')?.naturalWidth===16",
                        ) == "true"
                    }
                    await("image insert is dirty") { panel.hasUnsavedChanges }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("image insert saved") { !panel.hasUnsavedChanges }
                    val saved = imageInline(source)
                    assertTrue("saved picture has a package resource", saved.getString("resource").isNotBlank())
                    assertTrue("saved picture is not missing", !saved.getBoolean("missing"))
                    assertEquals("the 16px picture is inserted at 12pt", 12.0, saved.getDouble("widthPt"), 0.01)
                    assertArrayEquals(
                        "inserted picture keeps the original PNG bytes",
                        picked.readBytes(),
                        exportedMedia(source, saved.getString("resource")),
                    )

                    resizeWebViewToCssWidth(panel, 320)
                    js(
                        panel.webView,
                        """(()=>{const editor=document.querySelector('#editor');editor.focus({preventScroll:true});
                            const image=document.querySelector('[data-paragraph="0"] img[data-office-image]');
                            const range=document.createRange();range.selectNode(image);
                            const selection=getSelection();selection.removeAllRanges();selection.addRange(range);
                            return true})()""",
                    )
                    await("image selection enables the size action") {
                        js(
                            panel.webView,
                            "(()=>{const button=document.querySelector('#image-size');" +
                                "return !!button&&!button.disabled&&" +
                                "!!window.selectedImage(window.selectionFromDom())})()",
                        ) == "true"
                    }
                    click(panel, "image-size")
                    await("image dialog opened") {
                        js(panel.webView, "document.querySelector('#image-dialog')?.open===true") == "true"
                    }
                    assertDialogFitsViewport(panel, "image-dialog", "image")
                    captureUiScreenshot(panel, "image-size-dialog")
                    js(
                        panel.webView,
                        """(()=>{const set=(id,value)=>{const node=document.querySelector('#'+id);
                              node.value=value;node.dispatchEvent(new Event('input',{bubbles:true}));
                              node.dispatchEvent(new Event('change',{bubbles:true}));};
                            const lock=document.querySelector('#image-lock');lock.checked=false;
                            lock.dispatchEvent(new Event('change',{bubbles:true}));
                            set('image-width','40');set('image-height','30');return true})()""",
                    )
                    click(panel, "image-confirm")
                    await("resized picture is rendered") {
                        js(panel.webView, imageWidthIs(40.0)) == "true"
                    }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("resized picture saved") { !panel.hasUnsavedChanges }
                    val resized = imageInline(source)
                    assertEquals(40.0, resized.getDouble("widthPt"), 0.01)
                    assertEquals(30.0, resized.getDouble("heightPt"), 0.01)

                    click(panel, "undo")
                    await("undo restores the imported size") {
                        js(panel.webView, imageWidthIs(12.0)) == "true"
                    }
                    click(panel, "undo")
                    await("second undo removes the picture") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')===null",
                        ) == "true"
                    }
                    click(panel, "redo")
                    await("first redo restores the picture") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')!==null",
                        ) == "true"
                    }
                    click(panel, "redo")
                    await("second redo restores the size") {
                        js(panel.webView, imageWidthIs(40.0)) == "true"
                    }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("redone picture saved") { !panel.hasUnsavedChanges }
                    val restored = imageInline(source)
                    assertEquals(40.0, restored.getDouble("widthPt"), 0.01)
                    assertEquals(saved.getString("resource"), restored.getString("resource"))
                    assertArrayEquals(
                        "resized picture keeps the original PNG bytes",
                        picked.readBytes(),
                        exportedMedia(source, restored.getString("resource")),
                    )
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Android, originalAndroidScale)
            store.save(original)
            picked.delete()
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun pickerCallbackFromThePreviousDocumentIsIgnored() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-pick-stale-${UUID.randomUUID()}").apply { mkdirs() }
        val first = File(folder, "A.docx").apply { writeTextDoc(this, "文档A") }
        val second = File(folder, "B.docx").apply { writeTextDoc(this, "文档B") }
        val pickFolder = File(context.cacheDir, "file_manager_open").apply { mkdirs() }
        val image = File(pickFolder, "stale-${UUID.randomUUID()}.png").apply { writeBytes(pngBytes(10, Color.BLUE)) }
        val imageUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", image)
        val held = AtomicReference<((Uri?) -> Unit)?>()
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
                        initial = OfficeSource(Uri.fromFile(first), first.name),
                        onOpen = {},
                        onSaveAs = { _, _, _ -> },
                        onPickImage = { _, done -> held.set(done) },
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
                    await("first document loaded") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("文档A")
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    caret(panel.webView, 0, 3)
                    click(panel, "insert-image")
                    await("picker requested for the first document") { held.get() != null }

                    panel.open(OfficeSource(Uri.fromFile(second), second.name))
                    await("second document loaded") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("文档B")
                    }
                    val stale = requireNotNull(held.getAndSet(null))
                    stale(imageUri)
                    instrumentation.runOnMainSync { }

                    assertTrue("stale pick keeps the new document clean", !panel.hasUnsavedChanges)
                    assertEquals(
                        "stale pick does not add a picture to the new document",
                        "false",
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')!==null",
                        ),
                    )
                    assertEquals("文档B", paragraphText(second, 0))
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            image.delete()
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun pickerFailureAndCancelStillCommitBufferedInput() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-pick-fail-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "选择失败.docx").apply { writeTextDoc(this, "Intro") }
        val pickFolder = File(context.cacheDir, "file_manager_open").apply { mkdirs() }
        val broken = File(pickFolder, "broken-${UUID.randomUUID()}.png").apply {
            writeBytes("not-an-image".toByteArray())
        }
        val brokenUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", broken)
        val held = AtomicReference<((Uri?) -> Unit)?>()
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
                        onPickImage = { _, done -> held.set(done) },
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
                    await("picker editor loaded") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("Intro")
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    caret(panel.webView, 0, 5)
                    val connection = inputConnection(panel)

                    click(panel, "insert-image")
                    await("picker requested before the corrupted pick") { held.get() != null }
                    onInputThread(connection) { commitText("错", 1) }
                    val deliverBroken = requireNotNull(held.getAndSet(null))
                    deliverBroken(brokenUri)
                    await("buffered text survives the import failure") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("Intro错") &&
                            panel.hasUnsavedChanges
                    }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("failure round saved") { !panel.hasUnsavedChanges }
                    assertEquals("Intro错", paragraphText(source, 0))
                    assertEquals("a rejected pick adds no picture", null, imageInlineOrNull(source))

                    caret(panel.webView, 0, 6)
                    click(panel, "insert-image")
                    await("picker requested before cancel") { held.get() != null }
                    onInputThread(connection) { commitText("取", 1) }
                    val deliverCancel = requireNotNull(held.getAndSet(null))
                    deliverCancel(null)
                    await("buffered text survives the cancel") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("Intro错取")
                    }
                    js(panel.webView, "document.querySelector('#save').click()")
                    await("cancel round saved") { !panel.hasUnsavedChanges }
                    assertEquals("Intro错取", paragraphText(source, 0))
                    assertEquals("cancel adds no picture", null, imageInlineOrNull(source))
                } finally {
                    if (panelCreated) instrumentation.runOnMainSync { panel.dispose() }
                }
            }
        } finally {
            broken.delete()
            folder.deleteRecursively()
            if (previousRecent == null) recentIndex.delete()
            else recentIndex.writeBytes(previousRecent)
        }
    }

    @Test
    fun cancelledPickDuringCompositionKeepsTheNextDocumentQueueLive() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-pick-race-${UUID.randomUUID()}").apply { mkdirs() }
        val first = File(folder, "before-switch.docx").apply { writeTextDoc(this, "旧文档") }
        val second = File(folder, "after-switch.docx").apply { writeTextDoc(this, "新文档") }
        val held = AtomicReference<((Uri?) -> Unit)?>()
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
                        initial = OfficeSource(Uri.fromFile(first), first.name),
                        onOpen = {},
                        onSaveAs = { _, _, _ -> },
                        onPickImage = { _, done -> held.set(done) },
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
                    await("first document of the picker race loaded") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("旧文档")
                    }
                    instrumentation.runOnMainSync { panel.setForeground(true) }
                    caret(panel.webView, 0, 3)
                    val oldConnection = inputConnection(panel)
                    js(
                        panel.webView,
                        "window.__messages=[];(()=>{const receive=window.SelfOfficeUi.receive;" +
                            "window.SelfOfficeUi.receive=message=>{window.__messages.push(message);" +
                            "return receive(message)}})()",
                    )
                    js(
                        panel.webView,
                        "window.__compositionEvents=[];(()=>{const editor=document.querySelector('#editor');" +
                            "editor.addEventListener('compositionstart'," +
                            "()=>window.__compositionEvents.push('start'));" +
                            "editor.addEventListener('compositionend'," +
                            "()=>window.__compositionEvents.push('end'))})()",
                    )

                    click(panel, "insert-image")
                    await("picker requested before composition race") { held.get() != null }
                    onInputThread(oldConnection) { setComposingText("组", 1) }
                    await("real IC composition remains active") {
                        js(
                            panel.webView,
                            "window.__compositionEvents.length>0&&" +
                                "window.__compositionEvents[window.__compositionEvents.length-1]==='start'&&" +
                                "!window.__compositionEvents.includes('end')",
                        ) == "true"
                    }

                    val deliverCancel = requireNotNull(held.getAndSet(null))
                    deliverCancel(null)
                    val cancelled = awaitMessage(panel) {
                        it.optString("type") == "result" && it.optBoolean("cancelled")
                    }
                    assertTrue("the held picker reports cancellation", cancelled.getBoolean("cancelled"))
                    assertEquals(
                        "the result waits without ending the active composition",
                        "true",
                        js(
                            panel.webView,
                            "window.__compositionEvents.length>0&&" +
                                "window.__compositionEvents[window.__compositionEvents.length-1]==='start'&&" +
                                "!window.__compositionEvents.includes('end')",
                        ),
                    )
                    assertEquals(
                        "the cancelled result remains queued until composition finishes",
                        "true",
                        js(
                            panel.webView,
                            "!document.querySelector('#pending').hidden&&" +
                                "document.querySelector('#save-state').textContent==='正在提交编辑…'",
                        ),
                    )

                    panel.open(OfficeSource(Uri.fromFile(second), second.name))
                    await("second document loaded after composition is discarded") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("新文档")
                    }
                    await("old pending entry is released") {
                        js(panel.webView, "document.querySelector('#pending').hidden===true") == "true"
                    }
                    assertEquals(
                        "the stale result does not fault the new document",
                        "true",
                        js(
                            panel.webView,
                            "!document.querySelector('#app').classList.contains('faulted')&&" +
                                "document.querySelector('#error-strip').hidden",
                        ),
                    )
                    assertEquals(
                        "the stale result renders no picture in the new document",
                        "false",
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')!==null",
                        ),
                    )
                    assertTrue("the new document starts clean", !panel.hasUnsavedChanges)

                    caret(panel.webView, 0, 3)
                    val newConnection = inputConnection(panel)
                    onInputThread(newConnection) {
                        setComposingText("续", 1)
                        finishComposingText()
                    }
                    await("new document accepts a real IME composition") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("新文档续")
                    }
                    await("new document input is dirty") { panel.hasUnsavedChanges }
                    click(panel, "save")
                    await("new document input is saved") { !panel.hasUnsavedChanges }
                    assertEquals("新文档续", paragraphText(second, 0))
                    assertEquals("the cancelled pick did not write an image", null, imageInlineOrNull(second))

                    panel.open(OfficeSource(Uri.fromFile(second), second.name))
                    await("saved document reopens without a stuck queue") {
                        paragraphTextOf(panel.webView, 0) == JSONObject.quote("新文档续") &&
                            js(panel.webView, "document.querySelector('#pending').hidden===true") == "true"
                    }
                    assertEquals(
                        "reopened document remains healthy",
                        "true",
                        js(panel.webView, "!document.querySelector('#app').classList.contains('faulted')"),
                    )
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
    fun structurePayloadOfTwoThousandParagraphsAndTablesIsMeasured() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "self-office-stress-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(folder, "长文.docx")
        writeDocx(source, pngBytes(8, Color.RED), document = stressDocxDocument(2000, 4))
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
                        initial = null,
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
                    await("editor bridge ready") {
                        js(
                            panel.webView,
                            "typeof window.SelfOfficeUi==='object'&&typeof window.SelfOfficeHost==='object'",
                        ) == "true"
                    }
                    js(
                        panel.webView,
                        "window.__messages=[];(()=>{const receive=window.SelfOfficeUi.receive;" +
                            "window.SelfOfficeUi.receive=message=>{window.__messages.push(message);return receive(message)}})()",
                    )
                    panel.open(OfficeSource(Uri.fromFile(source), source.name))
                    val document = awaitMessage(panel) {
                        it.optString("type") == "document" && it.optInt("offset", -1) == 0
                    }
                    val structure = document.getJSONObject("structure")
                    val blocks = structure.getJSONArray("blocks")
                    val indices = mutableListOf<Int>()
                    paragraphIndices(blocks, indices)
                    var tables = 0
                    for (index in 0 until blocks.length()) {
                        if (blocks.getJSONObject(index).getString("kind") == "table") tables++
                    }
                    val report = JSONObject()
                        .put("structureUtf8Bytes", structure.toString().toByteArray(Charsets.UTF_8).size)
                        .put("blocks", blocks.length())
                        .put("tables", tables)
                        .put("paragraphs", indices.size)
                        .put("documentTotal", document.getInt("total"))
                    File(context.filesDir, "self-office-structure-size.json").writeText(report.toString())
                    Log.i("SelfOfficeWindowPanelTest", "STRUCTURE_REPORT $report")
                    assertEquals(4, tables)
                    assertEquals(
                        "structure covers every paragraph once",
                        (0 until document.getInt("total")).toList(),
                        indices.sorted(),
                    )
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
                        onSourceChanged = { source, _ -> savedSource.set(source) },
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
                            "document.querySelectorAll('[data-paragraph]').length===257&&" +
                                "document.querySelector('[data-paragraph=\"256\"]')?.textContent==='段 256'",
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
                            "document.querySelector('[data-paragraph=\"1\"]').textContent==='段 1中文'",
                        ) == "true"
                    }
                    onInputThread(connection) { finishComposingText() }
                    await("Chinese IME composition committed once") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"1\"]').textContent==='段 1中文'&&" +
                                "document.querySelectorAll('[data-paragraph]').length===257",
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
                            "document.querySelector('[data-paragraph=\"1\"]').textContent==='段 1'",
                        ) == "true" && !panel.hasUnsavedChanges
                    }

                    selectAtEnd(panel.webView, 1)
                    insertSoftBreak(panel.webView)
                    await("soft line break committed without adding a paragraph") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('[data-paragraph]').length===257&&" +
                                "document.querySelector('[data-paragraph=\"1\"]').textContent==='段 1\\n'",
                        ) == "true"
                    }
                    await("soft line break is dirty") { panel.hasUnsavedChanges }
                    js(panel.webView, "document.querySelector('#undo').click()")
                    await("soft line break undone") {
                        js(
                            panel.webView,
                            "document.querySelector('[data-paragraph=\"1\"]').textContent==='段 1'",
                        ) == "true" && !panel.hasUnsavedChanges
                    }

                    selectAcrossParagraphs(panel.webView, 254, 255)
                    onInputThread(connection) { commitText("跨段", 1) }
                    await("cross-paragraph edit reconciled") {
                        js(
                            panel.webView,
                            "document.querySelectorAll('[data-paragraph]').length===256&&" +
                                "document.querySelector('[data-paragraph=\"254\"]').textContent==='跨段'&&" +
                                "document.querySelector('[data-paragraph=\"253\"]').textContent==='段 253'&&" +
                                "document.querySelector('[data-paragraph=\"255\"]').textContent==='段 256'",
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
                    val mismatchedExport = requireNotNull(saveAsFiles.poll(15, TimeUnit.SECONDS)) {
                        "save-as callback for extension check"
                    }
                    val wrongExtension = File(folder, "错误扩展.xlsx")
                    panel.completeExport(mismatchedExport, Uri.fromFile(wrongExtension))
                    await("mismatched save-as extension reported") {
                        js(panel.webView, "!document.querySelector('#notice').hidden") == "true"
                    }
                    assertTrue("mismatched extension does not create a workbook", !wrongExtension.exists())
                    panel.cancelExport(mismatchedExport)
                    await("mismatched save-as staging canceled") { !mismatchedExport.exists() }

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

    private fun structureOf(file: File): JSONObject =
        SelfOfficeDocument.open(file).use { document ->
            document.query(JSONObject().put("query", "structure"))
        }

    private fun caret(view: WebView, paragraph: Int, offsetUtf16: Int) {
        js(
            view,
            "window.restoreSelection({anchor:{paragraph:$paragraph,offset_utf16:$offsetUtf16}," +
                "head:{paragraph:$paragraph,offset_utf16:$offsetUtf16}})",
        )
    }

    /** Test-only probe: records the DOM selection next to the text the editor currently shows. */
    private fun traceCaret(panel: SelfOfficeWindowPanel, label: String, paragraph: Int) {
        js(
            panel.webView,
            """(()=>{window.__imeTrace=window.__imeTrace||[];window.__imeTrace.push({
                at:${JSONObject.quote(label)},
                selection:window.selectionFromDom()||null,
                text:window.paragraphText(document.querySelector('[data-paragraph="$paragraph"]')),
                dom:(document.querySelector('[data-paragraph="$paragraph"]')?.innerHTML||'').slice(0,160)});return true})()""",
        )
    }

    private fun paragraphTextOf(view: WebView, paragraph: Int): String =
        js(view, "window.paragraphText(document.querySelector('[data-paragraph=\"$paragraph\"]'))")

    private fun click(panel: SelfOfficeWindowPanel, id: String) {
        js(panel.webView, "document.querySelector('#$id').click()")
    }

    private fun selectValue(panel: SelfOfficeWindowPanel, id: String, value: String) {
        js(
            panel.webView,
            """(()=>{const node=document.querySelector('#$id');node.value=${JSONObject.quote(value)};
                node.dispatchEvent(new Event('input',{bubbles:true}));
                node.dispatchEvent(new Event('change',{bubbles:true}));return node.value})()""",
        )
    }

    private fun imageInline(file: File): JSONObject =
        imageInlineOrNull(file) ?: throw AssertionError("document has no image inline")

    private fun imageInlineOrNull(file: File): JSONObject? =
        SelfOfficeDocument.open(file).use { document ->
            val inlines = document.query(
                JSONObject()
                    .put("query", "paragraphs")
                    .put("offset", 0)
                    .put("limit", 1),
            ).getJSONArray("paragraphs").getJSONObject(0).getJSONArray("inlines")
            (0 until inlines.length())
                .map { inlines.getJSONObject(it) }
                .firstOrNull { it.getString("kind") == "image" }
        }

    private fun writeTextDoc(file: File, text: String) {
        SelfOfficeDocument.createText("docx").use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 0)
                    .put("run", 0)
                    .put("text", text),
            )
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", file.absolutePath),
            )
        }
    }

    private fun exportedMedia(file: File, resource: String): ByteArray {
        val target = File(file.parentFile, "media-export-${UUID.randomUUID()}.bin")
        try {
            SelfOfficeDocument.open(file).use { document ->
                document.execute(
                    JSONObject()
                        .put("action", "export_media")
                        .put("resource", resource)
                        .put("path", target.absolutePath),
                )
            }
            return target.readBytes()
        } finally {
            target.delete()
        }
    }

    private fun imageWidthIs(pt: Double): String =
        "Math.abs(parseFloat(document.querySelector('[data-paragraph=\"0\"] img[data-office-image]')" +
            "?.style.width||'0')-$pt)<0.2"

    private fun cellParagraphCount(paragraph: Int): String =
        "(()=>{const cell=document.querySelector('[data-paragraph=\"$paragraph\"]')?.closest('td');" +
            "return cell?cell.querySelectorAll('[data-paragraph]').length:0})()"

    private fun paragraphTexts(file: File): List<String> =
        SelfOfficeDocument.open(file).use { document ->
            val total = document.query(
                JSONObject()
                    .put("query", "paragraphs")
                    .put("offset", 0)
                    .put("limit", 1),
            ).getInt("total")
            (0 until total).map { index ->
                document.query(
                    JSONObject()
                        .put("query", "paragraph_text")
                        .put("paragraph", index),
                ).getString("text")
            }
        }

    private fun containerCount(blocks: JSONArray, role: String): Int {
        var count = 0
        for (index in 0 until blocks.length()) {
            val block = blocks.getJSONObject(index)
            when (block.getString("kind")) {
                "table" -> {
                    val rows = block.getJSONArray("rows")
                    for (row in 0 until rows.length()) {
                        val cells = rows.getJSONObject(row).getJSONArray("cells")
                        for (cell in 0 until cells.length()) {
                            count += containerCount(cells.getJSONObject(cell).getJSONArray("blocks"), role)
                        }
                    }
                }
                "container" -> {
                    if (block.getString("role") == role) count++
                    count += containerCount(block.getJSONArray("blocks"), role)
                }
            }
        }
        return count
    }

    private fun containerParagraph(blocks: JSONArray, role: String): Int? {
        for (index in 0 until blocks.length()) {
            val block = blocks.getJSONObject(index)
            when (block.getString("kind")) {
                "table" -> {
                    val rows = block.getJSONArray("rows")
                    for (row in 0 until rows.length()) {
                        val cells = rows.getJSONObject(row).getJSONArray("cells")
                        for (cell in 0 until cells.length()) {
                            containerParagraph(cells.getJSONObject(cell).getJSONArray("blocks"), role)
                                ?.let { return it }
                        }
                    }
                }
                "container" -> {
                    if (block.getString("role") == role) {
                        val inner = block.getJSONArray("blocks")
                        for (position in 0 until inner.length()) {
                            val nested = inner.getJSONObject(position)
                            if (nested.getString("kind") == "paragraph") return nested.getInt("paragraph")
                        }
                    }
                    containerParagraph(block.getJSONArray("blocks"), role)?.let { return it }
                }
            }
        }
        return null
    }

    private fun firstImageResource(file: File): String =
        SelfOfficeDocument.open(file).use { document ->
            val inlines = document.query(
                JSONObject()
                    .put("query", "paragraphs")
                    .put("offset", 0)
                    .put("limit", 1),
            ).getJSONArray("paragraphs").getJSONObject(0).getJSONArray("inlines")
            val image = (0 until inlines.length())
                .map { inlines.getJSONObject(it) }
                .firstOrNull { it.getString("kind") == "image" }
                ?: throw AssertionError("document has no image inline")
            assertTrue("saved picture still resolves to package bytes", !image.getBoolean("missing"))
            image.getString("resource")
        }

    private fun firstCell(blocks: JSONArray): JSONObject {
        for (index in 0 until blocks.length()) {
            val block = blocks.getJSONObject(index)
            if (block.getString("kind") == "table") {
                return block.getJSONArray("rows").getJSONObject(0).getJSONArray("cells").getJSONObject(0)
            }
        }
        throw AssertionError("document has no table")
    }

    private fun firstCellBlocks(blocks: JSONArray): JSONArray = firstCell(blocks).getJSONArray("blocks")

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
                        const paragraph=document.querySelector('[data-paragraph="0"]');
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
        val capture = takeAppScreenshot(panel)
        val screenshot = capture.bitmap
        val bounds = scanProbe(panel, screenshot, capture.windowRelative)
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
            val capture = takeAppScreenshot(panel)
            val screenshot = capture.bitmap
            val bounds = scanProbe(panel, screenshot, capture.windowRelative)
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

    /**
     * Captures this application's window instead of the display. An unrelated system dialog can be
     * focused during a configuration change, while the app window still owns the pixels under test.
     */
    private fun takeAppScreenshot(panel: SelfOfficeWindowPanel): AppScreenshot {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return AppScreenshot(
                requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
                    "UiAutomation screenshot unavailable"
                },
                windowRelative = false,
            )
        }
        val activity = panel.context as? android.app.Activity
            ?: throw AssertionError("Office panel is not hosted by an Activity")
        val result = AtomicInteger(Int.MIN_VALUE)
        val copied = AtomicReference<Bitmap>()
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            val root = activity.window.decorView
            check(root.width > 0 && root.height > 0) { "Activity window has no drawable size" }
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            copied.set(bitmap)
            PixelCopy.request(
                activity.window,
                bitmap,
                {
                    result.set(it)
                    latch.countDown()
                },
                Handler(Looper.getMainLooper()),
            )
        }
        assertTrue("application window screenshot timed out", latch.await(10, TimeUnit.SECONDS))
        val bitmap = requireNotNull(copied.get())
        if (result.get() != PixelCopy.SUCCESS) {
            bitmap.recycle()
            throw AssertionError("application window screenshot failed: ${result.get()}")
        }
        return AppScreenshot(bitmap, windowRelative = true)
    }

    private fun scanProbe(
        panel: SelfOfficeWindowPanel,
        screenshot: Bitmap,
        windowRelative: Boolean,
    ): JSONObject? {
        val location = IntArray(2)
        var width = 0
        var height = 0
        instrumentation.runOnMainSync {
            if (windowRelative) panel.webView.getLocationInWindow(location)
            else panel.webView.getLocationOnScreen(location)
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

    private data class AppScreenshot(val bitmap: Bitmap, val windowRelative: Boolean)

    private fun resizeWebViewToCssWidth(panel: SelfOfficeWindowPanel, cssWidth: Int) {
        var lastViewport = "{}"
        var density = 1f
        instrumentation.runOnMainSync { density = panel.resources.displayMetrics.density }
        fun viewportMetrics(): JSONObject {
            val metrics = JSONObject(
                JSONTokener(
                    js(
                        panel.webView,
                        """JSON.stringify({innerWidth:innerWidth,
                            clientWidth:document.documentElement.clientWidth,
                            devicePixelRatio:devicePixelRatio,
                            visualWidth:visualViewport?.width??innerWidth,
                            visualScale:visualViewport?.scale??1,
                            viewportContent:document.querySelector('meta[name="viewport"]')?.content||''})""",
                    ),
                ).nextValue().toString(),
            )
            instrumentation.runOnMainSync {
                metrics.put("nativeWidth", panel.webView.width)
                metrics.put("nativeHeight", panel.webView.height)
                metrics.put("nativeDensity", density)
            }
            lastViewport = metrics.toString()
            return metrics
        }

        fun matches(metrics: JSONObject): Boolean =
            metrics.getDouble("innerWidth") in (cssWidth - 1.0)..(cssWidth + 1.0) &&
                metrics.getInt("clientWidth") in (cssWidth - 1)..(cssWidth + 1)

        try {
            val nativeWidth = (cssWidth * density).roundToInt().coerceAtLeast(1)
            val metaWidth = (nativeWidth / density).roundToInt()
            val expectedMeta = Regex("(?:^|,)width=$metaWidth(?:,|$)")
            instrumentation.runOnMainSync {
                val params = panel.webView.layoutParams
                params.width = nativeWidth
                panel.webView.layoutParams = params
            }
            awaitFrames(panel.webView)
            await("native layout and viewport profile for $nativeWidth px") {
                val metrics = viewportMetrics()
                metrics.getInt("nativeWidth") == nativeWidth &&
                    expectedMeta.containsMatchIn(metrics.getString("viewportContent"))
            }
            // Fence after the production scale message has reached JS.
            awaitPaint(panel.webView)
            assertTrue("$cssWidth CSS viewport", matches(viewportMetrics()))
        } catch (error: AssertionError) {
            throw AssertionError("${error.message}; last viewport=$lastViewport", error)
        }
    }

    private fun assertDialogFitsViewport(
        panel: SelfOfficeWindowPanel,
        id: String,
        stage: String,
    ) {
        val report = JSONObject(
            JSONTokener(
                js(
                    panel.webView,
                    """JSON.stringify((()=>{const dialog=document.querySelector('#$id'),inner=innerWidth;
                        const root=document.documentElement,meta=document.querySelector('meta[name="viewport"]'),
                            style=getComputedStyle(dialog),outer=dialog.getBoundingClientRect(),
                            nodes=[dialog,...dialog.querySelectorAll('*')],
                            outside=nodes.filter(node=>{const rect=node.getBoundingClientRect();
                                return rect.left < -.5 || rect.right > inner + .5;}).map(node=>
                                (node.id ? '#'+node.id : node.tagName.toLowerCase()) + ':' +
                                Number(node.getBoundingClientRect().right).toFixed(1));
                        return {open:dialog.open,innerWidth:inner,left:outer.left,right:outer.right,
                            scrollWidth:dialog.scrollWidth,clientWidth:dialog.clientWidth,
                            viewportContent:meta?meta.content:'',computedMaxWidth:style.maxWidth,
                            docElementClientWidth:root.clientWidth,docElementScrollWidth:root.scrollWidth,
                            visualWidth:visualViewport?.width??inner,
                            bodyWidth:document.body.getBoundingClientRect().width,outside}})())""",
                ),
            ).nextValue().toString(),
        )
        assertTrue("$stage dialog opens", report.getBoolean("open"))
        assertEquals(
            "$stage dialog is measured at the 320px viewport: $report",
            320.0,
            report.getDouble("innerWidth"),
            1.0,
        )
        assertTrue(
            "$stage document layout viewport matches 320px: $report",
            report.getInt("docElementClientWidth") in 319..321,
        )
        val computedMaxWidth = report.getString("computedMaxWidth").removeSuffix("px").toDoubleOrNull()
        assertTrue(
            "$stage computed max-width follows the 320px viewport: $report",
            computedMaxWidth != null && computedMaxWidth <= report.getDouble("innerWidth") + 1.0,
        )
        assertTrue(
            "$stage dialog starts inside the viewport: $report",
            report.getDouble("left") >= -0.5,
        )
        assertTrue(
            "$stage dialog ends inside the viewport: $report",
            report.getDouble("right") <= report.getDouble("innerWidth") + 0.5,
        )
        assertTrue(
            "$stage dialog has no horizontal overflow: $report",
            report.getInt("scrollWidth") <= report.getInt("clientWidth") + 1,
        )
        assertEquals(
            "$stage fields and actions stay inside the viewport: $report",
            0,
            report.getJSONArray("outside").length(),
        )
    }

    private fun captureUiScreenshot(panel: SelfOfficeWindowPanel, label: String): File {
        awaitPaint(panel.webView)
        SystemClock.sleep(200)
        awaitPaint(panel.webView)
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "UiAutomation screenshot unavailable for $label"
        }
        val output = File(
            instrumentation.targetContext.filesDir,
            "self-office-$label-${SystemClock.uptimeMillis()}.png",
        )
        try {
            FileOutputStream(output).use { stream ->
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    "Unable to save ${output.name}"
                }
            }
        } finally {
            screenshot.recycle()
        }
        Log.i("SelfOfficeWindowPanelTest", "UI_SCREENSHOT $label ${output.absolutePath}")
        return output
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

    private fun messages(panel: SelfOfficeWindowPanel): List<JSONObject> {
        val array = JSONArray(
            JSONTokener(js(panel.webView, "JSON.stringify(window.__messages||[])")).nextValue().toString(),
        )
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun awaitMessage(panel: SelfOfficeWindowPanel, predicate: (JSONObject) -> Boolean): JSONObject {
        var found: JSONObject? = null
        await("bridge message") {
            found = messages(panel).lastOrNull(predicate)
            found != null
        }
        return requireNotNull(found)
    }

    private fun command(panel: SelfOfficeWindowPanel, id: String, command: String) {
        js(
            panel.webView,
            "window.SelfOfficeHost.postMessage(JSON.stringify(" +
                "{type:'command',id:${JSONObject.quote(id)},command:$command}))",
        )
    }

    /** Loads one document resource inside the editor page and returns its natural width or the failure state. */
    private fun loadMedia(panel: SelfOfficeWindowPanel, docId: Long, resource: String): String {
        val url = "https://androiddesktop.office/media/$docId/${Uri.encode(resource)}"
        js(
            panel.webView,
            """(()=>{window.__mediaState='pending';
                document.getElementById('__media_probe')?.remove();
                const image=new Image();image.id='__media_probe';
                image.onload=()=>{window.__mediaState='ok'};image.onerror=()=>{window.__mediaState='error'};
                image.src=${JSONObject.quote(url)};document.body.append(image);return true})()""",
        )
        await("media $resource of $docId") {
            js(panel.webView, "window.__mediaState!=='pending'") == "true"
        }
        val state = js(panel.webView, "window.__mediaState").trim('"')
        if (state != "ok") return state
        return js(panel.webView, "document.getElementById('__media_probe').naturalWidth")
    }

    private fun paragraphIndices(blocks: JSONArray, into: MutableList<Int>) {
        for (index in 0 until blocks.length()) {
            val block = blocks.getJSONObject(index)
            when (val kind = block.getString("kind")) {
                "paragraph" -> into.add(block.getInt("paragraph"))
                "table" -> {
                    val rows = block.getJSONArray("rows")
                    for (row in 0 until rows.length()) {
                        val cells = rows.getJSONObject(row).getJSONArray("cells")
                        for (cell in 0 until cells.length()) {
                            paragraphIndices(cells.getJSONObject(cell).getJSONArray("blocks"), into)
                        }
                    }
                }
                "container" -> paragraphIndices(block.getJSONArray("blocks"), into)
                else -> throw AssertionError("unexpected block kind $kind")
            }
        }
    }

    private fun structureHasCoveredCell(blocks: JSONArray): Boolean {
        for (index in 0 until blocks.length()) {
            val block = blocks.getJSONObject(index)
            when (block.getString("kind")) {
                "table" -> {
                    val rows = block.getJSONArray("rows")
                    for (row in 0 until rows.length()) {
                        val cells = rows.getJSONObject(row).getJSONArray("cells")
                        for (cell in 0 until cells.length()) {
                            val value = cells.getJSONObject(cell)
                            if (value.optBoolean("covered")) return true
                            if (structureHasCoveredCell(value.getJSONArray("blocks"))) return true
                        }
                    }
                }
                "container" -> if (structureHasCoveredCell(block.getJSONArray("blocks"))) return true
            }
        }
        return false
    }

    private fun pngBytes(size: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val output = java.io.ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        bitmap.recycle()
        return output.toByteArray()
    }

    private fun writeDocx(
        target: File,
        picture: ByteArray,
        intro: String = "Intro",
        boxText: String = "Box",
        document: String = docxDocument(intro, boxText),
    ) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zip ->
            writeEntry(zip, "[Content_Types].xml", DOCX_CONTENT_TYPES)
            writeEntry(zip, "_rels/.rels", DOCX_ROOT_RELS)
            writeEntry(zip, "word/document.xml", document)
            writeEntry(zip, "word/_rels/document.xml.rels", DOCX_RELS)
            zip.putNextEntry(ZipEntry("word/media/image1.png"))
            zip.write(picture)
            zip.closeEntry()
        }
    }

    private fun stressDocxDocument(paragraphs: Int, tables: Int): String {
        val body = StringBuilder()
        val spacing = paragraphs / tables
        for (index in 0 until paragraphs) {
            body.append("<w:p><w:r><w:t>段 ").append(index).append("</w:t></w:r></w:p>")
            if ((index + 1) % spacing == 0 && (index + 1) / spacing <= tables) {
                body.append(MERGED_TABLE)
            }
        }
        return """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            <w:body>$body</w:body></w:document>"""
    }

    private fun writeOdt(target: File, picture: ByteArray) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zip ->
            writeEntry(zip, "mimetype", "application/vnd.oasis.opendocument.text")
            writeEntry(zip, "content.xml", ODT_CONTENT)
            writeEntry(zip, "META-INF/manifest.xml", ODT_MANIFEST)
            zip.putNextEntry(ZipEntry("Pictures/1000.png"))
            zip.write(picture)
            zip.closeEntry()
        }
    }

    private fun writeEntry(zip: ZipOutputStream, name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray())
        zip.closeEntry()
    }

    private fun docxDocument(intro: String, boxText: String, textboxFirst: Boolean = false): String {
        val textBoxRun =
            """<w:r><w:pict><w:txbxContent><w:p><w:r><w:t>$boxText</w:t></w:r></w:p></w:txbxContent></w:pict></w:r>"""
        val beforeText = if (textboxFirst) textBoxRun else ""
        val afterText = if (textboxFirst) "" else textBoxRun
        return """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body>
            <w:p>$beforeText<w:r><w:t>$intro</w:t></w:r><w:r><w:drawing><wp:inline>
            <wp:extent cx="1524000" cy="1016000"/><wp:docPr id="1" name="Picture 1" descr="示例图片"/>
            <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
            <pic:pic><pic:nvPicPr><pic:cNvPr id="1" name="image1.png"/><pic:cNvPicPr/></pic:nvPicPr>
            <pic:blipFill><a:blip r:embed="rId7"/></pic:blipFill><pic:spPr/></pic:pic>
            </a:graphicData></a:graphic></wp:inline></w:drawing></w:r><w:r><w:t>Tail</w:t></w:r>$afterText</w:p>
            <w:tbl><w:tblGrid><w:gridCol/><w:gridCol/><w:gridCol/></w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:gridSpan w:val="1"/><w:vMerge w:val="restart"/></w:tcPr>
            <w:p><w:r><w:t>A</w:t></w:r></w:p><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc>
            <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>C</w:t></w:r></w:p></w:tc></w:tr>
            <w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p><w:r><w:t>D</w:t></w:r></w:p></w:tc>
            <w:tc><w:p><w:r><w:t>E</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
            <w:p><w:r><w:t>Last</w:t></w:r></w:p></w:body></w:document>"""
    }

    private fun selectAtEnd(view: WebView, paragraph: Int) {
        js(
            view,
            """(()=>{const p=document.querySelector('[data-paragraph="$paragraph"]');
                const range=document.createRange();range.selectNodeContents(p);range.collapse(false);
                const selection=getSelection();selection.removeAllRanges();selection.addRange(range);
                document.querySelector('#editor').focus();return true})()""",
        )
    }

    private fun selectAcrossParagraphs(view: WebView, first: Int, last: Int) {
        js(
            view,
            """(()=>{const firstNode=document.querySelector('[data-paragraph="$first"]');
                const lastNode=document.querySelector('[data-paragraph="$last"]');
                const textNode=n=>document.createTreeWalker(n,NodeFilter.SHOW_TEXT).nextNode();
                const range=document.createRange();range.setStart(textNode(firstNode),0);
                range.setEnd(textNode(lastNode),lastNode.textContent.length);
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

    /** A composed WebView exposes its IME connection only once an editable paragraph owns focus. */
    private fun inputConnection(panel: SelfOfficeWindowPanel): InputConnection {
        instrumentation.runOnMainSync { panel.webView.requestFocus() }
        var connection: InputConnection? = null
        await("WebView input connection") {
            instrumentation.runOnMainSync {
                if (connection == null) connection = panel.webView.onCreateInputConnection(EditorInfo())
            }
            connection != null
        }
        return requireNotNull(connection)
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
        const val DOCX_CONTENT_TYPES =
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Default Extension="xml" ContentType="application/xml"/>
            <Default Extension="png" ContentType="image/png"/>
            <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>"""
        const val DOCX_ROOT_RELS =
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
            </Relationships>"""
        const val DOCX_RELS =
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId7" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/image1.png"/>
            </Relationships>"""
        const val ODT_MANIFEST =
            """<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">
            <manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/>
            <manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>
            <manifest:file-entry manifest:full-path="Pictures/1000.png" manifest:media-type="image/png"/>
            </manifest:manifest>"""
        const val ODT_CONTENT =
            """<office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:xlink="http://www.w3.org/1999/xlink"><office:body><office:text>
            <text:p>Intro<draw:frame svg:width="4cm" svg:height="2cm"><svg:title>图</svg:title>
            <draw:image xlink:href="Pictures/1000.png"/></draw:frame>Tail</text:p>
            <table:table><table:table-column table:number-columns-repeated="2"/>
            <table:table-row><table:table-cell table:number-rows-spanned="2"><text:p>M</text:p><text:p>N</text:p></table:table-cell>
            <table:table-cell table:number-columns-spanned="2"><text:p>O</text:p></table:table-cell></table:table-row>
            <table:table-row><table:covered-table-cell><text:p>P</text:p></table:covered-table-cell>
            <table:table-cell><text:p>Q</text:p></table:table-cell></table:table-row></table:table>
            <text:p>Box<draw:frame><draw:text-box><text:p>Inner</text:p></draw:text-box></draw:frame></text:p>
            </office:text></office:body></office:document-content>"""
        const val MERGED_TABLE =
            """<w:tbl><w:tblGrid><w:gridCol/><w:gridCol/></w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge w:val="restart"/></w:tcPr>
            <w:p><w:r><w:t>M1</w:t></w:r></w:p><w:p><w:r><w:t>M2</w:t></w:r></w:p></w:tc></w:tr>
            <w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p><w:r><w:t>M3</w:t></w:r></w:p></w:tc>
            <w:tc><w:p><w:r><w:t>M4</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"""
    }
}
