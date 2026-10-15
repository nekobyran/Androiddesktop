package io.github.androiddesktop

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.OfficeWindowPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Find/replace runs through the real editor.html panel against a managed LibreOffice view. */
@RunWith(AndroidJUnit4::class)
class OfficeFindReplaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder get() = File(instrumentation.targetContext.filesDir, "office-find-replace-verification").apply { mkdirs() }
    private val queryToken = "查找替换词Ω🐱"
    private val replaceToken = "替换完成Ω🐱"
    private var inspectedPanel: OfficeWindowPanel? = null
    private fun <T> CompletableFuture<T>.await(): T = get(60, TimeUnit.SECONDS)

    @Test fun replaceAllThroughFindPanelRewritesNativeDocumentAndPersists() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val originalScale = GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val originalFont = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        try {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop))
            val file = File(folder, "查找替换文档.docx").apply { if (exists()) delete() }
            findReplaceFixture(file, queryToken)
            assertEquals("fixture ships three occurrences", 3, countIn(plainText(xml(file)), queryToken))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity {
                    activity = it
                    it.openOfficeDocument(Uri.fromFile(file), file.name)
                    inspectedPanel = panels(it).values.last()
                }
                val panel = requireNotNull(inspectedPanel)
                awaitStage("managed window ready") { js(panel.webView, "document.querySelector('#loading').classList.contains('hidden')") == "true" }
                awaitStage("native tiles painted") { js(panel.webView, "[...document.querySelectorAll('#tiles img')].some(i=>i.complete&&i.naturalWidth===384)") == "true" }

                js(panel.webView, "document.querySelector('#find-open').click()")
                awaitStage("find panel opened by #find-open") {
                    js(panel.webView, "document.querySelector('#find').classList.contains('open')&&document.querySelector('#find').getAttribute('aria-hidden')==='false'") == "true"
                }
                awaitStage("query input receives focus") { js(panel.webView, "document.activeElement===document.querySelector('#find-query')") == "true" }
                setQuery(panel, "#find-query", queryToken)
                awaitStage("replace actions enable once a query exists") { js(panel.webView, "!document.querySelector('#find-next').disabled") == "true" }

                repeat(2) { js(panel.webView, "document.querySelector('#find-next').click()") }
                SystemClock.sleep(400)
                assertEquals("plain query must not dirty the document", "true", js(panel.webView, "document.querySelector('#save-state').textContent.includes('所有更改已保存')"))

                js(panel.webView, "document.querySelector('#find-toggle-replace').click()")
                awaitStage("replace section expanded") {
                    js(panel.webView, "document.querySelector('#find').classList.contains('replacing')&&document.querySelector('#find-toggle-replace').getAttribute('aria-expanded')==='true'") == "true"
                }
                setQuery(panel, "#replace-query", replaceToken)
                js(panel.webView, "document.querySelector('#replace-all').click()")
                awaitStage("replace-all marks the document dirty") { js(panel.webView, "document.querySelector('#save-state').textContent.includes('未保存')") == "true" }
                val panelWidth = js(panel.webView, "document.querySelector('#find').getBoundingClientRect().width").toDouble()
                val windowWidth = js(panel.webView, "innerWidth").toDouble()
                assertTrue("find panel stays inside the window", panelWidth in 1.0..(windowWidth + 0.5))
                instrumentation.uiAutomation.takeScreenshot()?.let { shot ->
                    File(folder, "find-replace-panel.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    shot.recycle()
                }

                val session = sessionOf(panel)
                NativeOfficeEngine.withDocument(session) { it.postUnoCommand(".uno:SelectAll", "{}", false) }.await()
                val selected = NativeOfficeEngine.selectedText(session).await()
                assertTrue("native text shows the replacement", selected.contains(replaceToken))
                assertFalse("native text no longer holds the query", selected.contains(queryToken))

                send(panel, """{"type":"save","format":"original"}""")
                awaitStage("save completes") { js(panel.webView, "document.querySelector('#save-state').textContent.includes('所有更改已保存')") == "true" }
                val saved = plainText(xml(file))
                assertEquals("all three occurrences replaced on disk", 3, countIn(saved, replaceToken))
                assertEquals("query token fully removed", 0, countIn(saved, queryToken))

                scenario.onActivity { panel.open(OfficeSource(Uri.fromFile(file), file.name)) }
                val previousSession = session
                awaitStage("reopened session replaces the saved one") {
                    panel.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(panel)?.let { it !== previousSession } == true
                }
                awaitStage("reopened document ready") { js(panel.webView, "document.querySelector('#loading').classList.contains('hidden')") == "true" }
                val reopenedSession = sessionOf(panel)
                NativeOfficeEngine.withDocument(reopenedSession) { it.postUnoCommand(".uno:SelectAll", "{}", false) }.await()
                val reopenedText = NativeOfficeEngine.selectedText(reopenedSession).await()
                assertTrue("reopened document keeps the replacement", reopenedText.contains(replaceToken))
                assertFalse("reopened document drops the query token", reopenedText.contains(queryToken))

                Log.i("AndroiddesktopOfficeFindReplaceTest", "OFFICE_FIND_REPLACE_OK queryPath=0 dirty=true replaced=3 savedOnDisk=true reopened=true")
            }
        } finally {
            store.save(original)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, originalScale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, originalFont)
        }
    }

    @Test fun readOnlyDocumentStillSearchesAndRejectsReplaceWithoutChangingFile() {
        val directory = File(folder, "readonly").apply { if (exists()) deleteRecursively(); mkdirs() }
        Os.chmod(directory.path, 493)
        val file = File(directory, "只读替换.docx")
        findReplaceFixture(file, queryToken)
        val originalBytes = file.readBytes()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            Os.chmod(file.path, 292)
            try {
                scenario.onActivity {
                    it.openOfficeDocument(Uri.fromFile(file), file.name)
                    inspectedPanel = panels(it).values.last()
                }
                val panel = requireNotNull(inspectedPanel)
                awaitStage("read-only window ready") { js(panel.webView, "document.querySelector('#loading').classList.contains('hidden')") == "true" }
                awaitStage("read-only state reaches the UI") { js(panel.webView, "document.querySelector('#save-state').textContent.includes('只读')") == "true" }

                js(panel.webView, "document.querySelector('#find-open').click()")
                awaitStage("find panel opened") { js(panel.webView, "document.querySelector('#find').classList.contains('open')") == "true" }
                setQuery(panel, "#find-query", queryToken)
                awaitStage("query allowed while read-only") { js(panel.webView, "!document.querySelector('#find-next').disabled") == "true" }
                assertTrue("replace-one disabled for read-only", js(panel.webView, "document.querySelector('#replace-one').disabled") == "true")
                assertTrue("replace-all disabled for read-only", js(panel.webView, "document.querySelector('#replace-all').disabled") == "true")
                assertTrue("replace field read-only", js(panel.webView, "document.querySelector('#replace-query').readOnly") == "true")
                assertFalse("read-only hint visible", js(panel.webView, "document.querySelector('#find-readonly').hidden") == "true")

                js(panel.webView, "document.querySelector('#find-next').click()")
                SystemClock.sleep(400)
                assertTrue("searching a read-only document stays clean", js(panel.webView, "document.querySelector('#save-state').textContent.includes('只读')") == "true")

                send(panel, """{"type":"command","command":".uno:ExecuteSearch","arguments":{"SearchItem.SearchString":{"type":"string","value":"$queryToken"},"SearchItem.ReplaceString":{"type":"string","value":"$replaceToken"},"SearchItem.Command":{"type":"long","value":3},"SearchItem.Backward":{"type":"boolean","value":false}}}""")
                awaitStage("bridge replace rejected with a read-only message") {
                    js(panel.webView, "document.querySelector('#toast').getAttribute('role')==='alert'&&document.querySelector('#toast').textContent.includes('只读')") == "true"
                }
                assertTrue("document stays read-only after rejected replace", js(panel.webView, "document.querySelector('#save-state').textContent.includes('只读')") == "true")
                assertArrayEquals("read-only file untouched by rejected replace", originalBytes, file.readBytes())

                val session = sessionOf(panel)
                NativeOfficeEngine.withDocument(session) { it.postUnoCommand(".uno:SelectAll", "{}", false) }.await()
                val text = NativeOfficeEngine.selectedText(session).await()
                assertTrue("read-only document still holds the query token", text.contains(queryToken))

                Log.i("AndroiddesktopOfficeFindReplaceTest", "OFFICE_FIND_READONLY_OK searchAllowed=true replaceDisabled=true bridgeRejected=true bytesUnchanged=true")
            } finally {
                Os.chmod(file.path, 420)
            }
        }
    }

    private fun setQuery(panel: OfficeWindowPanel, selector: String, value: String) {
        js(panel.webView, "(()=>{const node=document.querySelector('$selector');node.value=${org.json.JSONObject.quote(value)};node.dispatchEvent(new Event('input'));})()")
    }
    @Suppress("UNCHECKED_CAST")
    private fun panels(activity: MainActivity) = activity.javaClass.getDeclaredField("officePanels").apply { isAccessible = true }.get(activity) as Map<Int, OfficeWindowPanel>
    private fun sessionOf(panel: OfficeWindowPanel): NativeOfficeEngine.Session =
        panel.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(panel) as NativeOfficeEngine.Session
    private fun xml(file: File) = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader(Charsets.UTF_8).use { it.readText() } }
    /** Word may split a single sentence across runs; compare against flattened paragraph text. */
    private fun plainText(documentXml: String) = documentXml.replace(Regex("<[^>]+>"), "")
    private fun countIn(text: String, token: String): Int = Regex(Regex.escape(token)).findAll(text).count()
    private fun send(panel: OfficeWindowPanel, json: String) = js(panel.webView, "OfficeHost.postMessage(${org.json.JSONObject.quote(json)})")
    private fun js(view: WebView, code: String): String {
        val latch = CountDownLatch(1); var result = ""
        instrumentation.runOnMainSync { view.evaluateJavascript(code) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS)); return result
    }
    private fun awaitStage(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) { if (check()) return; SystemClock.sleep(50) }
        inspectedPanel?.let { panel ->
            val ui = js(panel.webView, "JSON.stringify({saved:document.querySelector('#save-state').textContent,toast:document.querySelector('#toast').textContent,ready:document.querySelector('#view').getAttribute('aria-busy'),find:document.querySelector('#find').className})")
            File(folder, "failure-state.txt").writeText("$stage\n$ui", Charsets.UTF_8)
        }
        fail("Timed out: $stage")
    }

    private fun findReplaceFixture(file: File, token: String) {
        val paragraph = { text: String -> "<w:p><w:r><w:t>$text</w:t></w:r></w:p>" }
        val body = paragraph("查找替换基线内容") + paragraph("甲 $token 甲") + paragraph("乙 $token 乙") + paragraph("丙 $token 丙")
        val document = """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>"""
        val entries = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
            "word/document.xml" to document,
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
        }
    }
}
