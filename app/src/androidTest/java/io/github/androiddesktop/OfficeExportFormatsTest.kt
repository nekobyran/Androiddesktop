package io.github.androiddesktop

import android.net.Uri
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.OfficeSource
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class OfficeExportFormatsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder get() = File(instrumentation.targetContext.filesDir, "office-export-formats").apply { mkdirs() }

    @Test
    fun spreadsheetUnicodeAndFormulaSurviveXlsxAndOdsReopen() {
        val source = File(folder, "formula-source.fods").apply {
            writeText(spreadsheetFixture(), Charsets.UTF_8)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val session = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            val exports = mutableListOf<File>()
            try {
                assertEquals(Document.DOCTYPE_SPREADSHEET, session.documentType().await())
                assertSpreadsheetText(recalculatedRangeText(session))

                for (format in listOf("xlsx", "ods")) {
                    val exported = NativeOfficeEngine.export(session, format, retain = true).await()
                    exports += exported
                    assertSpreadsheetPackage(exported, format)

                    val reopened = NativeOfficeEngine.open(
                        activity,
                        Uri.fromFile(exported),
                        "formula-reopened.$format",
                    ).await()
                    try {
                        assertEquals(
                            "native reopen must preserve the Calc document type for $format",
                            Document.DOCTYPE_SPREADSHEET,
                            reopened.documentType().await(),
                        )
                        assertSpreadsheetText(recalculatedRangeText(reopened))
                        assertTrue("native reopened $format must retain its sheet", reopened.withDocument { it.parts }.await() >= 1)
                    } finally {
                        NativeOfficeEngine.close(reopened).await()
                    }
                }
            } finally {
                NativeOfficeEngine.close(session).await()
                exports.forEach { NativeOfficeEngine.discardExport(it).await() }
            }
        }
    }

    @Test
    fun presentationTextAndTwoPagesSurvivePptxAndOdpReopen() {
        val source = File(folder, "two-slides.fodp").apply {
            writeText(presentationFixture(), Charsets.UTF_8)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val session = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            val exports = mutableListOf<File>()
            try {
                assertEquals(Document.DOCTYPE_PRESENTATION, session.documentType().await())
                assertEquals("fixture must import as two slides", 2, session.withDocument { it.parts }.await())

                for (format in listOf("pptx", "odp")) {
                    val exported = NativeOfficeEngine.export(session, format, retain = true).await()
                    exports += exported
                    assertPresentationPackage(exported, format)

                    val reopened = NativeOfficeEngine.open(
                        activity,
                        Uri.fromFile(exported),
                        "slides-reopened.$format",
                    ).await()
                    try {
                        assertEquals(
                            "native reopen must preserve the Impress document type for $format",
                            Document.DOCTYPE_PRESENTATION,
                            reopened.documentType().await(),
                        )
                        assertEquals("native reopen must preserve both $format slides", 2, reopened.withDocument { it.parts }.await())
                        val parsedAgain = NativeOfficeEngine.export(reopened, "odp", retain = true).await()
                        try {
                            assertPresentationPackage(parsedAgain, "odp")
                        } finally {
                            NativeOfficeEngine.discardExport(parsedAgain).await()
                        }
                    } finally {
                        NativeOfficeEngine.close(reopened).await()
                    }
                }
            } finally {
                NativeOfficeEngine.close(session).await()
                exports.forEach { NativeOfficeEngine.discardExport(it).await() }
            }
        }
    }

    @Test
    fun realPanelFileMenuShowsOnlyExportsForTheNativeDocumentType() {
        val spreadsheet = File(folder, "panel-formula.fods").apply {
            writeText(spreadsheetFixture(), Charsets.UTF_8)
        }
        val presentation = File(folder, "panel-slides.fodp").apply {
            writeText(presentationFixture(), Charsets.UTF_8)
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var panel: OfficeWindowPanel
            scenario.onActivity {
                activity = it
                it.openOfficeDocument(Uri.fromFile(spreadsheet), spreadsheet.name)
                panel = panels(it).values.last()
            }
            awaitPanel(panel, "xlsx,ods,pdf")
            awaitStage("managed spreadsheet panel visible") {
                var visible = false
                scenario.onActivity { visible = panel.isShown && panel.webView.width > 0 }
                visible
            }
            assertEquals("Calc file menu", "xlsx,ods,pdf", visibleFileMenuExports(panel))

            scenario.onActivity {
                panel.open(OfficeSource(Uri.fromFile(presentation), presentation.name))
            }
            awaitPanel(panel, "pptx,odp,pdf")
            assertEquals("Impress file menu", "pptx,odp,pdf", visibleFileMenuExports(panel))
        }
    }

    private fun assertSpreadsheetText(text: String) {
        val normalized = text.replace(",", "").replace("\u00A0", "").replace("\u202F", "")
        assertTrue("Unicode cell text must survive: $text", normalized.contains(CALC_TEXT))
        assertTrue("formula operands must be present: $text", normalized.contains("314159") && normalized.contains("271828"))
        assertTrue("formula result must be calculated: $text", normalized.contains("585987"))
    }

    private fun assertSpreadsheetPackage(file: File, format: String) {
        when (format) {
            "xlsx" -> {
                val sheet = entryText(file, "xl/worksheets/sheet1.xml")
                val sharedStrings = entryTextOrEmpty(file, "xl/sharedStrings.xml")
                assertTrue("xlsx Unicode cell", xmlText(sheet + sharedStrings).contains(CALC_TEXT))
                assertTrue("xlsx formula", Regex("""<f[^>]*>SUM\(A2:B2\)</f>""").containsMatchIn(sheet))
                assertTrue("xlsx calculated value", Regex("""<v>\s*585987(?:\.0+)?\s*</v>""").containsMatchIn(sheet))
            }
            "ods" -> {
                val content = entryText(file, "content.xml")
                assertTrue("ODS Unicode cell", xmlText(content).contains(CALC_TEXT))
                assertTrue("ODS formula", content.contains("SUM([.A2:.B2])"))
                assertTrue("ODS calculated value", Regex("""office:value="585987(?:\.0+)?""").containsMatchIn(content))
            }
            else -> fail("Unexpected spreadsheet format $format")
        }
    }

    private fun assertPresentationPackage(file: File, format: String) {
        when (format) {
            "pptx" -> {
                val presentation = entryText(file, "ppt/presentation.xml")
                assertEquals("pptx slide ids", 2, Regex("""<p:sldId\b""").findAll(presentation).count())
                assertTrue("first pptx slide text", xmlText(entryText(file, "ppt/slides/slide1.xml")).contains(SLIDE_ONE_TEXT))
                assertTrue("second pptx slide text", xmlText(entryText(file, "ppt/slides/slide2.xml")).contains(SLIDE_TWO_TEXT))
            }
            "odp" -> {
                val content = entryText(file, "content.xml")
                assertEquals("ODP draw pages", 2, Regex("""<draw:page[\s>]""").findAll(content).count())
                assertTrue("first ODP slide text", xmlText(content).contains(SLIDE_ONE_TEXT))
                assertTrue("second ODP slide text", xmlText(content).contains(SLIDE_TWO_TEXT))
            }
            else -> fail("Unexpected presentation format $format")
        }
    }

    private fun entryText(file: File, name: String): String = ZipFile(file).use { zip ->
        val entry = requireNotNull(zip.getEntry(name)) { "${file.name} is missing $name" }
        zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun entryTextOrEmpty(file: File, name: String): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry(name) ?: return@use ""
        zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun xmlText(xml: String): String {
        // Each ZIP entry is a separate XML document. Strip declarations before wrapping them.
        val content = xml.replace(Regex("""<\?xml[^?]*\?>"""), "")
        val parser = android.util.Xml.newPullParser()
        parser.setInput(java.io.StringReader("<entries>$content</entries>"))
        return buildString {
            while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.TEXT) append(parser.text)
                parser.next()
            }
        }
    }

    private fun recalculatedRangeText(session: NativeOfficeEngine.Session): String {
        NativeOfficeEngine.command(session, ".uno:CalculateHard", "{}").await()
        val range = JSONObject()
            .put("ToPoint", JSONObject().put("type", "string").put("value", "A1:C2"))
            .toString()
        NativeOfficeEngine.command(session, ".uno:GoToCell", range).await()
        return NativeOfficeEngine.selectedText(session).await()
    }

    private fun NativeOfficeEngine.Session.documentType(): CompletableFuture<Int> =
        NativeOfficeEngine.withDocument(this) { it.documentType }

    private fun <T> NativeOfficeEngine.Session.withDocument(action: (Document) -> T): CompletableFuture<T> =
        NativeOfficeEngine.withDocument(this, action)

    private fun awaitPanel(panel: OfficeWindowPanel, expected: String) {
        awaitStage("$expected file menu follows native document type") {
            js(
                panel.webView,
                """(()=>{const visible=[...document.querySelectorAll('#file-menu [data-export]')]
                    .filter(button=>!button.hidden).map(button=>button.dataset.export).join(',');
                    return visible==='$expected';})()""",
            ) == "true"
        }
    }

    private fun visibleFileMenuExports(panel: OfficeWindowPanel): String = JSONTokener(
        js(
            panel.webView,
            """(()=>{const menu=document.querySelector('#file-menu');
                if(!menu.classList.contains('open'))document.querySelector('#more').click();
                if(getComputedStyle(menu).display==='none'||menu.getBoundingClientRect().width<=0)return 'menu-hidden';
                return [...menu.querySelectorAll('[data-export]')]
                    .filter(button=>!button.hidden&&getComputedStyle(button).display!=='none'&&button.getClientRects().length>0)
                    .map(button=>button.dataset.export).join(',');})()""",
        ),
    ).nextValue().toString()

    private fun js(view: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync { view.evaluateJavascript(code) { value -> result = value; latch.countDown() } }
        assertTrue("WebView JavaScript evaluation timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun awaitStage(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        fail("Timed out: $stage")
    }

    @Suppress("UNCHECKED_CAST")
    private fun panels(activity: MainActivity): Map<Int, OfficeWindowPanel> =
        activity.javaClass.getDeclaredField("officePanels").apply { isAccessible = true }.get(activity) as Map<Int, OfficeWindowPanel>

    private fun <T> CompletableFuture<T>.await(): T = get(90, TimeUnit.SECONDS)

    private fun spreadsheetFixture() = """<?xml version="1.0" encoding="UTF-8"?>
<office:document
    xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
    xmlns:of="urn:oasis:names:tc:opendocument:xmlns:of:1.2"
    office:mimetype="application/vnd.oasis.opendocument.spreadsheet"
    office:version="1.3">
  <office:body>
    <office:spreadsheet>
      <table:table table:name="FormulaSheet">
        <table:table-column table:number-columns-repeated="3"/>
        <table:table-row>
          <table:table-cell office:value-type="string"><text:p>$CALC_TEXT</text:p></table:table-cell>
          <table:table-cell/>
          <table:table-cell/>
        </table:table-row>
        <table:table-row>
          <table:table-cell office:value-type="float" office:value="314159"><text:p>314159</text:p></table:table-cell>
          <table:table-cell office:value-type="float" office:value="271828"><text:p>271828</text:p></table:table-cell>
          <table:table-cell table:formula="of:=SUM([.A2:.B2])" office:value-type="float" office:value="0"><text:p>0</text:p></table:table-cell>
        </table:table-row>
      </table:table>
    </office:spreadsheet>
  </office:body>
</office:document>
"""

    private fun presentationFixture() = """<?xml version="1.0" encoding="UTF-8"?>
<office:document
    xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
    xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
    xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
    xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
    office:mimetype="application/vnd.oasis.opendocument.presentation"
    office:version="1.3">
  <office:automatic-styles>
    <style:page-layout style:name="PM1">
      <style:page-layout-properties fo:page-width="28cm" fo:page-height="15.75cm" style:print-orientation="landscape"/>
    </style:page-layout>
    <style:style style:name="P1" style:family="paragraph">
      <style:paragraph-properties fo:text-align="center"/>
    </style:style>
  </office:automatic-styles>
  <office:master-styles>
    <style:master-page style:name="Default" style:page-layout-name="PM1"/>
  </office:master-styles>
  <office:body>
    <office:presentation>
      <draw:page draw:name="Slide One" draw:master-page-name="Default">
        <draw:frame draw:name="Title 1" draw:text-style-name="P1" draw:layer="layout"
            svg:width="20cm" svg:height="3cm" svg:x="4cm" svg:y="3cm">
          <draw:text-box><text:p>$SLIDE_ONE_TEXT</text:p></draw:text-box>
        </draw:frame>
      </draw:page>
      <draw:page draw:name="Slide Two" draw:master-page-name="Default">
        <draw:frame draw:name="Title 2" draw:text-style-name="P1" draw:layer="layout"
            svg:width="20cm" svg:height="3cm" svg:x="4cm" svg:y="3cm">
          <draw:text-box><text:p>$SLIDE_TWO_TEXT</text:p></draw:text-box>
        </draw:frame>
      </draw:page>
    </office:presentation>
  </office:body>
</office:document>
"""

    private companion object {
        const val CALC_TEXT = "Calc Unicode \u732B \u03A9"
        const val SLIDE_ONE_TEXT = "Slide One Unicode \u732B \u03A9"
        const val SLIDE_TWO_TEXT = "Slide Two Structure \u6587\u6863"
    }
}
