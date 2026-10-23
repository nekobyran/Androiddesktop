package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.NativeOfficeInterop
import io.github.androiddesktop.office.OfficeWindowPanel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.libreoffice.kit.Document
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(AndroidJUnit4::class)
class OfficePdfEditingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder get() = File(instrumentation.targetContext.filesDir, "office-pdf-editing-gate").apply { mkdirs() }

    @Test
    fun pdfDecompositionProducesEditableShapesAndNativePixels() {
        val source = File(folder, "decomposition-source.pdf").apply { createSourcePdf(this) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val imported = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            try {
                NativeOfficeEngine.withDocument(imported) { native ->
                    native.setClientZoom(NativeOfficeEngine.TILE_PIXELS, NativeOfficeEngine.TILE_PIXELS, 5760, 5760)
                    val original = probeNativeTile(native, imported.viewId, "original-before-break", 5760)
                    assertTrue("original PDF control must paint red pixels", original.raw.documentRedPixels > 0)
                    assertTrue("original PDF control must paint text", original.raw.documentInkPixels > 0)
                }.await()
                val results = CopyOnWriteArrayList<String>()
                imported.onSignal = { number, payload ->
                    if (number == Document.CALLBACK_UNO_COMMAND_RESULT) results.add(payload)
                }
                NativeOfficeEngine.command(imported, ".uno:SelectAll", "{}").await()
                NativeOfficeEngine.command(imported, ".uno:Break", "{}").await()
                awaitStage("native PDF objects decomposed") {
                    results.any {
                        val result = JSONObject(it)
                        result.optString("commandName") == ".uno:Break" && result.optBoolean("success")
                    }
                }
                NativeOfficeEngine.command(imported, ".uno:DuplicatePage", "{}").await()
                assertEquals(2, awaitParts(imported, 2))
                val packaged = NativeOfficeEngine.export(imported, "odg").await()
                val evidence = File(folder, "editable-native-decomposed.odg")
                packaged.copyTo(evidence, overwrite = true)
                val document = ZipFile(evidence).use { archive ->
                    archive.getInputStream(archive.getEntry("content.xml")).use { content ->
                        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                            .newDocumentBuilder().parse(content)
                    }
                }
                val paragraphs = document.getElementsByTagNameNS("urn:oasis:names:tc:opendocument:xmlns:text:1.0", "p")
                val text = (0 until paragraphs.length).joinToString("") { paragraphs.item(it).textContent }
                assertTrue("decomposed PDF must contain original editable text: $text", text.contains("ORIGINAL PAGE MARKER"))
                val shapes = listOf("path", "rect", "custom-shape", "polygon", "polyline", "ellipse").sumOf {
                    document.getElementsByTagNameNS("urn:oasis:names:tc:opendocument:xmlns:drawing:1.0", it).length
                }
                assertTrue("decomposed PDF must contain vector shapes", shapes > 0)
                assertEquals("source fixture must become text and vector objects", 0,
                    document.getElementsByTagNameNS("urn:oasis:names:tc:opendocument:xmlns:drawing:1.0", "image").length)
                Log.i("AndroiddesktopPdfEditingTest", "PDF_DECOMPOSED paragraphs=${paragraphs.length} shapes=$shapes")
                assertEquals(Document.DOCTYPE_DRAWING, imported.documentType)
                val reloaded = NativeOfficeEngine.open(activity, Uri.fromFile(evidence), evidence.name).await()
                try {
                    assertMarkerPdf(NativeOfficeEngine.export(reloaded, "pdf").await(), expectedPages = 2)
                    NativeOfficeEngine.withDocument(reloaded) { native ->
                        native.setPart(0)
                        for (region in listOf(576, 5760, 57600)) {
                            native.setClientZoom(NativeOfficeEngine.TILE_PIXELS, NativeOfficeEngine.TILE_PIXELS, region, region)
                            probeNativeTile(native, reloaded.viewId, "decomposed-region-$region", region)
                        }
                    }.await()
                    assertNativePaintHasPixels(reloaded)
                } finally {
                    NativeOfficeEngine.close(reloaded).await()
                }
            } finally {
                NativeOfficeEngine.close(imported).await()
            }
        }
    }

    @Test
    fun pdfImportsAsEditableDrawDuplicatesExportsPixelsAndReopens() {
        val source = File(folder, "one-page-source.pdf").apply { createSourcePdf(this) }
        assertEquals("fixture source must be one page", 1, pdfPageCount(source))
        assertMarkerPdf(source, expectedPages = 1)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }

            var sourceSession: NativeOfficeEngine.Session? = null
            var reopenedSession: NativeOfficeEngine.Session? = null
            var exportedPdf: File? = null
            try {
                val opened = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
                sourceSession = opened
                assertEquals("PDF import must enter LibreOffice Draw", Document.DOCTYPE_DRAWING, opened.documentType)
                assertEquals(
                    "native document must report the Draw document type",
                    Document.DOCTYPE_DRAWING,
                    NativeOfficeEngine.withDocument(opened) { it.documentType }.await(),
                )
                assertFalse("a writable PDF source must remain editable after import", opened.readOnly)
                assertEquals(
                    "imported PDF must start with one Draw page",
                    1,
                    NativeOfficeEngine.withDocument(opened) { it.parts }.await(),
                )

                NativeOfficeEngine.command(opened, ".uno:DuplicatePage", "{}").await()
                assertEquals(
                    "DuplicatePage must change the native page count, not only complete its dispatch future",
                    2,
                    awaitParts(opened, expected = 2),
                )

                val exported = NativeOfficeEngine.export(opened, "pdf", retain = true).await()
                exportedPdf = exported
                assertTrue("Draw export must produce a non-empty PDF", exported.isFile && exported.length() > 0L)
                assertEquals("exported PDF must contain both duplicated pages", 2, pdfPageCount(exported))
                assertMarkerPdf(exported, expectedPages = 2)
                assertEquals("editing the imported copy must leave the source PDF at one page", 1, pdfPageCount(source))
                val exportedForDiagnostics = File(folder, "edited-two-pages.pdf")
                exported.copyTo(exportedForDiagnostics, overwrite = true)
                assertEquals(
                    "diagnostic copy must retain the exported two-page PDF",
                    2,
                    pdfPageCount(exportedForDiagnostics),
                )

                NativeOfficeEngine.withDocument(opened) { document ->
                    document.setPart(0)
                    probeNativeTile(document, opened.viewId, "source-before-close", 5760)
                }.await()
                NativeOfficeEngine.export(opened, "odg").await()
                    .copyTo(File(folder, "draw-state-before-close.odg"), overwrite = true)

                NativeOfficeEngine.close(opened).await()
                sourceSession = null

                val reopened = NativeOfficeEngine.open(activity, Uri.fromFile(exported), exported.name).await()
                reopenedSession = reopened
                assertEquals("reopened export must remain Draw", Document.DOCTYPE_DRAWING, reopened.documentType)
                assertEquals(
                    "reopened export must report the Draw document type",
                    Document.DOCTYPE_DRAWING,
                    NativeOfficeEngine.withDocument(reopened) { it.documentType }.await(),
                )
                assertFalse("the exported PDF must be editable after reopen", reopened.readOnly)
                assertEquals(
                    "reopened export must retain both pages",
                    2,
                    NativeOfficeEngine.withDocument(reopened) { it.parts }.await(),
                )
                assertNativePaintHasPixels(reopened)

                NativeOfficeEngine.close(reopened).await()
                reopenedSession = null

                var routedPanel: OfficeWindowPanel? = null
                scenario.onActivity {
                    it.openOfficeDocument(Uri.fromFile(exported), exported.name)
                    routedPanel = officePanels(it).values.last()
                }
                val panel = requireNotNull(routedPanel) { "MainActivity did not create an Office panel" }
                awaitStage("MainActivity PDF route to expose a foreground Office surface") {
                    var visible = false
                    scenario.onActivity {
                        visible = panel.isShown && panel.width > 0 && panel.webView.width > 0
                    }
                    visible
                }
                awaitStage("MainActivity PDF route to publish a non-blank native tile") {
                    hasNonBlankTile(panel)
                }
                assertLayoutDuplicatePageAction(panel, sessionOf(panel))

                Log.i(
                    "AndroiddesktopPdfEditingTest",
                    "PDF_NATIVE_GATE_OK sourcePages=1 exportPages=2 nativeParts=2 draw=true editable=true " +
                        "markers=text+red-tile=true route=true uiDuplicateParts=3 uiNavigationParts=3",
                )
            } finally {
                reopenedSession?.let { NativeOfficeEngine.close(it).await() }
                sourceSession?.let { NativeOfficeEngine.close(it).await() }
                exportedPdf?.let { NativeOfficeEngine.discardExport(it).await() }
            }
        }
    }

    private fun createSourcePdf(file: File) {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(PDF_WIDTH, PDF_HEIGHT, 1).create())
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 30f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(220, 24, 24)
                style = Paint.Style.FILL
            }
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawText("PDF NATIVE GATE 595x842", 48f, 88f, textPaint)
            page.canvas.drawText("ORIGINAL PAGE MARKER", 48f, 132f, textPaint)
            page.canvas.drawRect(48f, 164f, 208f, 284f, markerPaint)
            document.finishPage(page)
            FileOutputStream(file).use { output -> document.writeTo(output) }
        } finally {
            document.close()
        }
    }

    private fun pdfPageCount(file: File): Int =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer -> renderer.pageCount }
        }

    private fun assertMarkerPdf(file: File, expectedPages: Int) {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                assertEquals("${file.name} page count", expectedPages, renderer.pageCount)
                repeat(expectedPages) { index ->
                    renderer.openPage(index).use { page ->
                        val bitmap = Bitmap.createBitmap(PDF_WIDTH, PDF_HEIGHT, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            val scale = Matrix().apply {
                                setScale(PDF_WIDTH.toFloat() / page.width, PDF_HEIGHT.toFloat() / page.height)
                            }
                            page.render(bitmap, null, scale, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val evidence = pixelEvidence(bitmap)
                            assertTrue(
                                "${file.name} page ${index + 1} lost the red rectangle marker: $evidence",
                                evidence.red >= MIN_RED_PIXELS,
                            )
                            assertTrue(
                                "${file.name} page ${index + 1} lost the text marker: $evidence",
                                evidence.ink >= MIN_INK_PIXELS,
                            )
                            assertTrue(
                                "${file.name} page ${index + 1} rendered as a blank page: $evidence",
                                evidence.nonWhite >= MIN_NON_WHITE_PIXELS,
                            )
                            Log.i("AndroiddesktopPdfEditingTest", "PDF_NATIVE_RASTER file=${file.name} page=${index + 1} $evidence")
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }
    }

    private fun assertNativePaintHasPixels(session: NativeOfficeEngine.Session) {
        val tileRegion = 5760
        val nativeState = NativeOfficeEngine.withDocument(session) { document ->
            assertEquals("native Draw document must expose both pages before painting", 2, document.parts)
            assertTrue("native Draw current part must be valid: part=${document.part} parts=${document.parts}", document.part in 0 until document.parts)
            assertTrue("native Draw document width must be positive: width=${document.documentWidth}", document.documentWidth > 0L)
            assertTrue("native Draw document height must be positive: height=${document.documentHeight}", document.documentHeight > 0L)
            document.setPart(0)
            assertEquals("native Draw active part after setPart(0)", 0, document.part)
            document.setClientZoom(NativeOfficeEngine.TILE_PIXELS, NativeOfficeEngine.TILE_PIXELS, tileRegion, tileRegion)
            val baseline = probeNativeTile(document, session.viewId, "baseline", tileRegion)
            document.setPart(1)
            assertEquals("diagnostic Draw switch to second page", 1, document.part)
            document.setPart(0)
            assertEquals("diagnostic Draw switch back to first page", 0, document.part)
            val afterSwitch = probeNativeTile(document, session.viewId, "after-switch", tileRegion)
            val comparison = "PDF_PAINT_COMPARISON experimentOnly=true forcedPages=0->1->0 " +
                "baseline=${baseline.raw} afterSwitch=${afterSwitch.raw}"
            File(folder, "paint-probe.txt").writeText("$baseline\n$afterSwitch\n$comparison\n")
            Log.i("AndroiddesktopPdfEditingTest", comparison)
            NativeDocumentState(
                parts = document.parts,
                part = document.part,
                width = document.documentWidth,
                height = document.documentHeight,
            )
        }.await()
        val bytes = NativeOfficeEngine.paint(session, 0, 0, tileRegion, tileRegion).await()
        val tileFile = File(folder, "native-tile.png")
        tileFile.writeBytes(bytes)
        assertTrue(
            "NativeOfficeEngine.paint must return PNG bytes: file=${tileFile.absolutePath} bytes=${bytes.size}",
            bytes.isNotEmpty(),
        )
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) {
            "NativeOfficeEngine.paint did not return a decodable PNG tile: " +
                "file=${tileFile.absolutePath} bytes=${bytes.size} $nativeState"
        }
        try {
            assertEquals(NativeOfficeEngine.TILE_PIXELS, bitmap.width)
            assertEquals(NativeOfficeEngine.TILE_PIXELS, bitmap.height)
            val evidence = pixelEvidence(bitmap, DEBUG_TILE_CORNER_PIXELS)
            val diagnostics =
                "$nativeState region=0,0,${tileRegion}x$tileRegion file=${tileFile.absolutePath} " +
                    "pngBytes=${bytes.size} bitmap=${bitmap.width}x${bitmap.height}/${bitmap.config} " +
                    "excludedDebugCorner=${DEBUG_TILE_CORNER_PIXELS}px $evidence"
            assertTrue(
                "native Draw tile must contain visible pixels: $diagnostics",
                evidence.nonWhite >= MIN_TILE_NON_WHITE_PIXELS,
            )
            assertTrue("native Draw tile must contain its PDF red rectangle: $diagnostics", evidence.red >= MIN_RED_PIXELS)
            assertTrue("native Draw tile must contain its PDF black text: $diagnostics", evidence.ink >= MIN_INK_PIXELS)
            Log.i("AndroiddesktopPdfEditingTest", "PDF_NATIVE_TILE $diagnostics")
        } finally {
            bitmap.recycle()
        }
    }

    private fun probeNativeTile(document: Document, storedView: Int, stage: String, tileRegion: Int): NativeTileProbe {
        val pixels = NativeOfficeEngine.TILE_PIXELS
        val buffer = ByteBuffer.allocateDirect(pixels * pixels * 4)
        repeat(buffer.capacity()) { buffer.put(0x5a.toByte()) }
        buffer.rewind()
        document.paintTile(buffer, pixels, pixels, 0, 0, tileRegion, tileRegion)
        val raw = rawTileEvidence(buffer, pixels)
        val image = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        val output = File(folder, "native-tile-$stage.png")
        val bitmapEvidence = try {
            buffer.rewind()
            image.copyPixelsFromBuffer(buffer)
            FileOutputStream(output).use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            pixelEvidence(image, DEBUG_TILE_CORNER_PIXELS)
        } finally {
            image.recycle()
        }
        val probe = NativeTileProbe(stage, raw, bitmapEvidence)
        Log.i(
            "AndroiddesktopPdfEditingTest",
            "PDF_PAINT_PROBE experimentOnly=true stage=$stage activated=${NativeOfficeInterop.viewState(document).contentToString()} " +
                "storedView=$storedView region=0,0,${tileRegion}x$tileRegion prefill=0x5a " +
                "file=${output.absolutePath} pngBytes=${output.length()} $probe",
        )
        return probe
    }

    private fun rawTileEvidence(buffer: ByteBuffer, width: Int): RawTileEvidence {
        var changed = 0
        var nonZero = 0
        var nonZeroAlpha = 0
        var opaque = 0
        var debugRed = 0
        var documentRed = 0
        var documentInk = 0
        for (index in 0 until buffer.capacity() step 4) {
            val first = buffer.get(index).toInt() and 0xff
            val green = buffer.get(index + 1).toInt() and 0xff
            val third = buffer.get(index + 2).toInt() and 0xff
            val alpha = buffer.get(index + 3).toInt() and 0xff
            if (first != 0x5a) changed++
            if (green != 0x5a) changed++
            if (third != 0x5a) changed++
            if (alpha != 0x5a) changed++
            if (first != 0) nonZero++
            if (green != 0) nonZero++
            if (third != 0) nonZero++
            if (alpha != 0) nonZero++
            if (alpha > 0) nonZeroAlpha++
            if (alpha == 255) opaque++
            if (alpha < 200) continue
            // Native LOK tiles may use BGRA or RGBA; the document rectangle is red in either order.
            val red = ((first >= 180 && green <= 100 && third <= 100 && first >= third + 80) ||
                (third >= 180 && green <= 100 && first <= 100 && third >= first + 80))
            val x = (index / 4) % width
            val y = (index / 4) / width
            if (x < DEBUG_TILE_CORNER_PIXELS && y < DEBUG_TILE_CORNER_PIXELS) {
                if (red) debugRed++
            } else {
                if (red) documentRed++
                if (first <= 100 && green <= 100 && third <= 100) documentInk++
            }
        }
        return RawTileEvidence(changed, nonZero, nonZeroAlpha, opaque, debugRed, documentRed, documentInk)
    }

    private fun hasNonBlankTile(panel: OfficeWindowPanel): Boolean = js(
        panel.webView,
        """(()=>{
            const images=[...document.querySelectorAll('#tiles img')]
                .filter(item=>item.complete&&item.naturalWidth===384&&item.naturalHeight===384);
            if(images.length===0)return false;
            const canvas=document.createElement('canvas');
            canvas.width=384;canvas.height=384;
            const context=canvas.getContext('2d');
            if(!context)return false;
            for(const image of images){
                context.clearRect(0,0,384,384);
                context.drawImage(image,0,0);
                const pixels=context.getImageData(0,0,384,384).data;
                let painted=0;
                for(let y=0;y<384;y++)for(let x=0;x<384;x++){
                    if(x<32&&y<32)continue;
                    const offset=(y*384+x)*4;
                    if(pixels[offset+3]>=200 &&
                        (pixels[offset]<=245||pixels[offset+1]<=245||pixels[offset+2]<=245))painted++;
                }
                if(painted>100)return true;
            }
            return false;
        })()""",
    ) == "true"

    private fun pixelEvidence(bitmap: Bitmap, excludedTopLeft: Int = 0): PixelEvidence {
        var red = 0
        var ink = 0
        var nonWhite = 0
        var alphaMin = 255
        var alphaMax = 0
        var transparent = 0
        var opaque = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (x < excludedTopLeft && y < excludedTopLeft) continue
                val color = bitmap.getPixel(x, y)
                val a = Color.alpha(color)
                val r = Color.red(color)
                val g = Color.green(color)
                val b = Color.blue(color)
                alphaMin = minOf(alphaMin, a)
                alphaMax = maxOf(alphaMax, a)
                if (a == 0) transparent++
                if (a == 255) opaque++
                if (a >= 200 && r >= 180 && g <= 100 && b <= 100 && r >= g + 80 && r >= b + 80) red++
                if (a >= 200 && r <= 100 && g <= 100 && b <= 100) ink++
                if (a >= 200 && (r <= 245 || g <= 245 || b <= 245)) nonWhite++
            }
        }
        val samplePoints = listOf(
            0 to 0,
            bitmap.width / 2 to bitmap.height / 2,
            bitmap.width - 1 to bitmap.height - 1,
            bitmap.width / 4 to bitmap.height / 4,
        )
        val samples = samplePoints.joinToString(",") { (x, y) ->
            val color = Integer.toHexString(bitmap.getPixel(x, y)).padStart(8, '0')
            "${x}x${y}=0x$color"
        }
        return PixelEvidence(
            red = red,
            ink = ink,
            nonWhite = nonWhite,
            alphaMin = alphaMin,
            alphaMax = alphaMax,
            transparent = transparent,
            opaque = opaque,
            samples = samples,
        )
    }

    private fun assertLayoutDuplicatePageAction(panel: OfficeWindowPanel, session: NativeOfficeEngine.Session) {
        assertEquals(
            "rendered layout tab must accept a click",
            "true",
            js(panel.webView, """(()=>{
                const tab=document.querySelector('#tab-layout');
                if(!tab||tab.disabled)return false;
                tab.click();
                return tab.getAttribute('aria-selected')==='true' &&
                    document.querySelector('#panel-layout')?.classList.contains('active')===true;
            })()"""),
        )
        awaitStage("PDF layout tab to expose a visible enabled duplicate page action") {
            js(panel.webView, """(()=>{
                const tab=document.querySelector('#tab-layout');
                const ribbon=document.querySelector('#panel-layout');
                const group=document.querySelector('#drawing-page-tools');
                const button=document.querySelector('#duplicate-page');
                if(!tab||!ribbon||!group||!button)return false;
                const style=getComputedStyle(button), rect=button.getBoundingClientRect();
                return tab.getAttribute('aria-selected')==='true' &&
                    !tab.disabled &&
                    ribbon.classList.contains('active') &&
                    !ribbon.inert &&
                    !group.hidden &&
                    !button.hidden &&
                    !button.disabled &&
                    style.display!=='none' &&
                    style.visibility!=='hidden' &&
                    rect.width>0 &&
                    rect.height>0;
            })()""") == "true"
        }
        assertEquals(
            "rendered duplicate page action must accept a click",
            "true",
            js(panel.webView, """(()=>{
                const button=document.querySelector('#duplicate-page');
                if(!button||button.disabled)return false;
                button.click();
                return true;
            })()"""),
        )

        val deadline = SystemClock.uptimeMillis() + 30_000
        var nativeParts = -1
        var navigationButtons = -1
        var actionState = ""
        while (SystemClock.uptimeMillis() < deadline) {
            nativeParts = NativeOfficeEngine.withDocument(session) { it.parts }.await()
            navigationButtons = js(
                panel.webView,
                "document.querySelectorAll('#parts-list button').length",
            ).toIntOrNull() ?: -1
            actionState = js(panel.webView, """(()=>{
                const button=document.querySelector('#duplicate-page');
                if(!button)return 'missing';
                const rect=button.getBoundingClientRect();
                const toast=document.querySelector('#toast.open');
                return 'visible=' + (!button.hidden&&!button.disabled&&rect.width>0&&rect.height>0) +
                    ';disabled=' + button.disabled +
                    ';parts=' + document.querySelectorAll('#parts-list button').length +
                    ';toastRole=' + (toast ? (toast.getAttribute('role')||'none') : 'none') +
                    ';toast=' + (toast ? toast.textContent : 'none');
            })()""").trim('"')
            val noFailureToast = js(panel.webView, """(()=>{
                const toast=document.querySelector('#toast.open');
                return !toast || (toast.getAttribute('role')!=='alert' &&
                    !/未确认|失败|无法|错误/.test(toast.textContent));
            })()""") == "true"
            if (!noFailureToast) {
                throw AssertionError(
                    "Rendered DuplicatePage reported a failure toast: nativeParts=$nativeParts " +
                        "navigationButtons=$navigationButtons $actionState",
                )
            }
            if (nativeParts == 3 && navigationButtons == 3) {
                Log.i(
                    "AndroiddesktopPdfEditingTest",
                    "PDF_UI_DUPLICATE_OK tab=layout action=DuplicatePage nativeParts=$nativeParts " +
                        "navigationButtons=$navigationButtons toast=ok $actionState",
                )
                return
            }
            SystemClock.sleep(100)
        }
        throw AssertionError(
            "Timed out waiting for rendered DuplicatePage to update native parts and page navigation: " +
                "nativeParts=$nativeParts navigationButtons=$navigationButtons $actionState",
        )
    }

    private fun js(view: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync {
            view.evaluateJavascript(code) { value ->
                result = value
                latch.countDown()
            }
        }
        assertTrue("WebView JavaScript evaluation timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun awaitStage(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out: $stage")
    }

    private fun awaitParts(session: NativeOfficeEngine.Session, expected: Int): Int {
        val deadline = SystemClock.uptimeMillis() + 30_000
        var last = -1
        while (SystemClock.uptimeMillis() < deadline) {
            last = NativeOfficeEngine.withDocument(session) { it.parts }.await()
            if (last == expected) return last
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out waiting for native Draw pages=$expected; last value=$last")
    }

    @Suppress("UNCHECKED_CAST")
    private fun officePanels(activity: MainActivity): Map<Int, OfficeWindowPanel> =
        activity.javaClass.getDeclaredField("officePanels").apply { isAccessible = true }.get(activity)
            as Map<Int, OfficeWindowPanel>

    private fun <T> CompletableFuture<T>.await(): T = get(90, TimeUnit.SECONDS)

    private fun sessionOf(panel: OfficeWindowPanel): NativeOfficeEngine.Session =
        panel.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(panel) as NativeOfficeEngine.Session

    private data class NativeDocumentState(
        val parts: Int,
        val part: Int,
        val width: Long,
        val height: Long,
    )

    private data class PixelEvidence(
        val red: Int,
        val ink: Int,
        val nonWhite: Int,
        val alphaMin: Int,
        val alphaMax: Int,
        val transparent: Int,
        val opaque: Int,
        val samples: String,
    )

    private data class RawTileEvidence(
        val changedFromSentinelBytes: Int,
        val nonZeroBytes: Int,
        val nonZeroAlphaPixels: Int,
        val opaquePixels: Int,
        val debugCornerRedPixels: Int,
        val documentRedPixels: Int,
        val documentInkPixels: Int,
    )

    private data class NativeTileProbe(
        val stage: String,
        val raw: RawTileEvidence,
        val png: PixelEvidence,
    )

    private companion object {
        const val PDF_WIDTH = 595
        const val PDF_HEIGHT = 842
        const val MIN_RED_PIXELS = 1_000
        const val MIN_INK_PIXELS = 40
        const val MIN_NON_WHITE_PIXELS = 2_000
        const val MIN_TILE_NON_WHITE_PIXELS = 1_000
        const val DEBUG_TILE_CORNER_PIXELS = 32
    }
}
