package io.github.androiddesktop

import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.OfficeDocumentKind
import io.github.androiddesktop.office.OfficeWindowPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.libreoffice.kit.Document
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class OfficeToolsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder get() = File(instrumentation.targetContext.filesDir, "office-tools-verification").apply { mkdirs() }
    private fun <T> CompletableFuture<T>.await(): T = get(60, TimeUnit.SECONDS)
    private var inspectedPanel: OfficeWindowPanel? = null

    @Test fun createsDurableWordSpreadsheetAndPresentationWithRecentEntries() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val expected = listOf(Document.DOCTYPE_TEXT, Document.DOCTYPE_SPREADSHEET, Document.DOCTYPE_PRESENTATION)
            OfficeDocumentKind.entries.forEachIndexed { position, kind ->
                val source = NativeOfficeEngine.create(activity, kind).await()
                val file = File(requireNotNull(source.uri.path))
                assertTrue("new document is durable", file.path.startsWith(File(activity.filesDir, "documents").path))
                assertTrue(file.length() > 0)
                val session = NativeOfficeEngine.open(activity, source.uri, source.title).await()
                try {
                    assertEquals(expected[position], NativeOfficeEngine.withDocument(session) { it.documentType }.await())
                    assertFalse(session.readOnly)
                    if (kind == OfficeDocumentKind.Word) {
                        assertTrue(NativeOfficeEngine.insertText(session, "新建文档持久保存 Ω 🐱").await())
                        NativeOfficeEngine.saveOriginal(session).await()
                        assertTrue(xml(file).contains("新建文档持久保存"))
                    }
                } finally { NativeOfficeEngine.close(session).await() }
                assertEquals(source, NativeOfficeEngine.recentDocuments(activity).await().first())
            }
            android.util.Log.i("AndroiddesktopOfficeToolsTest", "OFFICE_NEW_OK formats=3 durable=true recent=true")
        }
    }

    @Test fun readOnlyProtectsOriginalAndFailedSaveKeepsLiveEdits() {
        val directory = File(folder, "save-failure").apply { mkdirs() }
        val file = File(directory, "original.docx")
        Os.chmod(directory.path, 493)
        OfficeEngineTest().fixture(file)
        val original = file.readBytes()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            Os.chmod(file.path, 292)
            val readOnly = NativeOfficeEngine.open(activity, Uri.fromFile(file), file.name).await()
            try {
                assertTrue(readOnly.readOnly)
                assertFailure<IllegalStateException> { NativeOfficeEngine.insertText(readOnly, "must not edit").await() }
                val copy = NativeOfficeEngine.export(readOnly, "docx", retain=true).await()
                assertTrue(copy.length() > 0)
                NativeOfficeEngine.discardExport(copy).await()
                assertArrayEquals(original, file.readBytes())
            } finally { NativeOfficeEngine.close(readOnly).await(); Os.chmod(file.path, 420) }

            lateinit var panel: OfficeWindowPanel
            scenario.onActivity { it.openOfficeDocument(Uri.fromFile(file), file.name); panel = panels(it).values.last(); inspectedPanel = panel }
            awaitStage("document ready") { js(panel.webView, "document.querySelector('#loading').classList.contains('hidden')") == "true" }
            send(panel, """{"type":"command","command":".uno:GoToEndOfDoc","arguments":{}}""")
            send(panel, """{"type":"input","text":"\n保存失败后仍保留的更改"}""")
            awaitStage("dirty") { js(panel.webView, "document.querySelector('#save-state').textContent.includes('未保存')") == "true" }
            try {
                Os.chmod(directory.path, 365)
                send(panel, """{"type":"save","format":"original"}""")
                awaitStage("save failed visibly") { js(panel.webView, "document.querySelector('#toast').getAttribute('role')==='alert'") == "true" }
                assertArrayEquals("original survives failed atomic save", original, file.readBytes())
                scenario.onActivity { assertTrue(panel.hasUnsavedChanges) }
            } finally { Os.chmod(directory.path, 493) }
            send(panel, """{"type":"save","format":"original"}""")
            awaitStage("recovered save") { xml(file).contains("保存失败后仍保留的更改") }
            awaitStage("clean after recovered save") { js(panel.webView, "document.querySelector('#save-state').textContent.includes('所有更改已保存')") == "true" }
            android.util.Log.i("AndroiddesktopOfficeToolsTest", "OFFICE_SAVE_FAILURE_OK originalPreserved=true dirtyRetained=true retrySaved=true readOnly=true")
        }
    }

    @Test fun toolbarFormattingAndPageLayoutChangeRealDocx() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val source = NativeOfficeEngine.create(activity, OfficeDocumentKind.Word).await()
            lateinit var panel: OfficeWindowPanel
            scenario.onActivity { it.openOfficeDocument(source.uri, source.title); panel = panels(it).values.last(); inspectedPanel = panel }
            awaitStage("new window ready") { js(panel.webView, "document.querySelector('#loading').classList.contains('hidden')") == "true" }
            send(panel, """{"type":"input","text":"工具栏格式验证 中文 Ω 🐱"}""")
            awaitStage("tools dirty") { js(panel.webView, "document.querySelector('#save-state').textContent.includes('未保存')") == "true" }
            send(panel, """{"type":"command","command":".uno:SelectAll","arguments":{}}""")
            js(panel.webView, "document.querySelector('[data-uno=Bold]').click();document.querySelector('#font-size').value='18';document.querySelector('#font-size').dispatchEvent(new Event('change'));document.querySelector('#page-size').value='A5';document.querySelector('#orientation').value='landscape';document.querySelector('#orientation').dispatchEvent(new Event('change'))")
            send(panel, """{"type":"save","format":"original"}""")
            awaitStage("tools saved") { xml(File(requireNotNull(source.uri.path))).contains("工具栏格式验证") && js(panel.webView, "document.querySelector('#save-state').textContent.includes('所有更改已保存')") == "true" }
            val documentXml = xml(File(requireNotNull(source.uri.path)))
            File(folder, "toolbar-word.xml").writeText(documentXml)
            assertTrue(documentXml.contains("工具栏格式验证"))
            assertTrue("bold is persisted", Regex("<w:b(?:/| |>).*?").containsMatchIn(documentXml))
            assertTrue("18pt is persisted", Regex("<w:sz[^>]*w:val=\"36\"").containsMatchIn(documentXml))
            val page = Regex("<w:pgSz[^>]+>").find(documentXml)?.value ?: error("Missing page size")
            val width = Regex("w:w=\"(\\d+)\"").find(page)!!.groupValues[1].toInt()
            val height = Regex("w:h=\"(\\d+)\"").find(page)!!.groupValues[1].toInt()
            assertTrue("A5 landscape width $width", width in 11900..11915)
            assertTrue("A5 landscape height $height", height in 8385..8400)
            android.util.Log.i("AndroiddesktopOfficeToolsTest", "OFFICE_TOOLS_OK bold=true font18=true pageWidth=$width pageHeight=$height")
        }
    }

    @Test fun encryptedDocumentRejectsMissingPasswordAndOpensWithPassword() {
        val file = File(folder, "password-input.docx")
        OfficeEngineTest().fixture(file)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val session = NativeOfficeEngine.open(activity, Uri.fromFile(file), file.name).await()
            val protected = File(folder, "encrypted.odt")
            try {
                val output = NativeOfficeEngine.export(session, "odt", ",Password=office-fixturePASSWORDEND", retain=true).await()
                NativeOfficeEngine.copyExport(activity, output, Uri.fromFile(protected)).await()
            } finally { NativeOfficeEngine.close(session).await() }
            assertFailure<NativeOfficeEngine.PasswordRequiredException> { NativeOfficeEngine.open(activity, Uri.fromFile(protected), protected.name).await() }
            assertFailure<NativeOfficeEngine.PasswordRequiredException> { NativeOfficeEngine.open(activity, Uri.fromFile(protected), protected.name, "incorrect-fixture").await() }
            val opened = NativeOfficeEngine.open(activity, Uri.fromFile(protected), protected.name, "office-fixture").await()
            try { assertEquals(Document.DOCTYPE_TEXT, NativeOfficeEngine.withDocument(opened) { it.documentType }.await()) }
            finally { NativeOfficeEngine.close(opened).await() }
            android.util.Log.i("AndroiddesktopOfficeToolsTest", "OFFICE_PASSWORD_OK missingRejected=true wrongRejected=true opened=true")
        }
    }

    private inline fun <reified T : Throwable> assertFailure(action: () -> Unit) {
        try { action(); fail("Expected ${T::class.java.simpleName}") }
        catch (error: ExecutionException) { assertTrue("Wrong failure: ${error.cause}", error.cause is T) }
    }
    @Suppress("UNCHECKED_CAST")
    private fun panels(activity: MainActivity) = activity.javaClass.getDeclaredField("officePanels").apply { isAccessible = true }.get(activity) as Map<Int, OfficeWindowPanel>
    private fun xml(file: File) = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader(Charsets.UTF_8).use { it.readText() } }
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
            val ui = js(panel.webView, "JSON.stringify({saved:document.querySelector('#save-state').textContent,toast:document.querySelector('#toast').textContent,busy:document.querySelector('#view').getAttribute('aria-busy'),loading:document.querySelector('#loading-label').textContent})")
            val state = listOf("editVersion", "savedEditVersion", "dirty", "foreground", "session").joinToString { name ->
                "$name=" + panel.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(panel).let { value ->
                    if (value is NativeOfficeEngine.Session) "readOnly=${value.readOnly},closed=${value.closed},view=${value.viewId}" else value
                }
            }
            File(folder,"failure-state.txt").writeText("$stage\n$ui\n$state", Charsets.UTF_8)
            android.util.Log.i("AndroiddesktopOfficeToolsTest", "OFFICE_FAILURE $stage $ui $state")
        }
        fail("Timed out: $stage")
    }
}
