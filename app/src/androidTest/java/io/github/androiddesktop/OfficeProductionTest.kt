package io.github.androiddesktop

import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.util.Log
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.OfficePdfPrintAdapter
import io.github.androiddesktop.office.OfficeWindowPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class OfficeProductionTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val folder get()=File(instrumentation.targetContext.filesDir, "office-production-verification").apply { mkdirs() }
    private fun <T> CompletableFuture<T>.await(): T = get(60, TimeUnit.SECONDS)

    @Test fun documentsStayIndependentAndPrintSnapshotSurvivesEditorClose() {
        val a=File(folder, "document-a.docx"); val b=File(folder, "document-b.docx")
        OfficeEngineTest().fixture(a); OfficeEngineTest().fixture(b)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity=it }
            val first=NativeOfficeEngine.open(activity, Uri.fromFile(a), a.name).await()
            val second=NativeOfficeEngine.open(activity, Uri.fromFile(b), b.name).await()
            var adapter: OfficePdfPrintAdapter?=null
            try {
                assertNotEquals("each document owns its native view", first.viewId, second.viewId)
                NativeOfficeEngine.command(first, ".uno:GoToEndOfDoc", "{}").await()
                assertTrue(NativeOfficeEngine.insertText(first, "\n独立文档甲 Ω 🐱").await())
                NativeOfficeEngine.command(second, ".uno:GoToEndOfDoc", "{}").await()
                assertTrue(NativeOfficeEngine.insertText(second, "\n独立文档乙 🐈").await())
                NativeOfficeEngine.command(first, ".uno:GoToEndOfDoc", "{}").await()
                assertTrue(NativeOfficeEngine.insertText(first, "\n返回甲文档仍保持正确身份").await())
                NativeOfficeEngine.saveOriginal(second).await(); NativeOfficeEngine.saveOriginal(first).await()
                assertTrue(xml(a).contains("独立文档甲")); assertFalse(xml(a).contains("独立文档乙"))
                assertTrue(xml(b).contains("独立文档乙")); assertFalse(xml(b).contains("独立文档甲"))
                val printer=OfficePdfPrintAdapter.create(first).await(); adapter=printer
                NativeOfficeEngine.close(first).await()
                assertEquals("fixture has two printable pages", 2, printer.countPages().await())
                val selected=File(folder, "selected-second-page.pdf")
                assertEquals(listOf(PageRange(1,1)), printer.writePages(arrayOf(PageRange(1,1)), descriptor(selected), CancellationSignal()).await().toList())
                ParcelFileDescriptor.open(selected, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer -> assertEquals("selected range exports one page", 1, renderer.pageCount) }
                }
                NativeOfficeEngine.command(second, ".uno:GoToEndOfDoc", "{}").await()
                assertTrue(NativeOfficeEngine.insertText(second, "\n打印快照存在时乙仍可编辑").await())
                NativeOfficeEngine.saveOriginal(second).await()
                assertTrue(xml(b).contains("乙仍可编辑")); assertFalse(xml(b).contains("独立文档甲"))
                val cancellation=CancellationSignal().apply { cancel() }
                val cancelledFile=File(folder,"cancelled.pdf")
                try { printer.writePages(arrayOf(PageRange.ALL_PAGES), descriptor(cancelledFile), cancellation).await(); fail("Cancelled print must not succeed") }
                catch(expected: java.util.concurrent.CancellationException) { }
                assertEquals(0L, cancelledFile.length())
                Log.i("AndroiddesktopOfficeProductionTest", "OFFICE_PRODUCTION_OK documents=2 isolated=true snapshotAfterClose=true selectedPages=1 cancellation=true")
            } finally {
                adapter?.let { value -> instrumentation.runOnMainSync { value.onFinish() } }
                NativeOfficeEngine.close(first).await(); NativeOfficeEngine.close(second).await()
            }
        }
    }

    @Test fun backgroundDuringOpenKeepsDocumentAndResumesVisibleTiles() {
        val file=File(folder, "background-open.docx"); OfficeEngineTest().fixture(file)
        val release=CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity=it }
            val seed=NativeOfficeEngine.open(activity, Uri.fromFile(file), file.name).await()
            try {
                val started=CountDownLatch(1)
                val blocking=NativeOfficeEngine.withDocument(seed) { started.countDown(); release.await(30, TimeUnit.SECONDS) }
                assertTrue(started.await(5,TimeUnit.SECONDS))
                lateinit var panel: OfficeWindowPanel
                scenario.onActivity {
                    it.openOfficeDocument(Uri.fromFile(file),file.name)
                    @Suppress("UNCHECKED_CAST")
                    val panels=it.javaClass.getDeclaredField("officePanels").apply { isAccessible=true }.get(it) as Map<Int,OfficeWindowPanel>
                    panel=panels.values.last()
                }
                awaitStage("loading began") { js(panel.webView,"document.querySelector('#loading-label').textContent.includes('background-open')")=="true" }
                scenario.onActivity { panel.setForeground(false) }
                release.countDown(); blocking.await()
                awaitStage("native session loaded while background") {
                    var loaded=false
                    scenario.onActivity { loaded=panel.javaClass.getDeclaredField("session").apply { isAccessible=true }.get(panel)!=null }
                    loaded
                }
                assertEquals("background editor must not paint tiles", "0", js(panel.webView,"document.querySelectorAll('#tiles img').length"))
                scenario.onActivity { panel.setForeground(true) }
                awaitStage("foreground tiles") { js(panel.webView,"[...document.querySelectorAll('#tiles img')].some(i=>i.complete&&i.naturalWidth===384)")=="true" }
                Log.i("AndroiddesktopOfficeProductionTest", "OFFICE_BACKGROUND_OPEN_OK sessionRetained=true backgroundPaints=0 foregroundTile=384")
            } finally { release.countDown(); NativeOfficeEngine.close(seed).await() }
        }
    }

    private fun xml(file: File)=ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader(Charsets.UTF_8).use { it.readText() } }
    private fun descriptor(file: File)=ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
    private fun js(view: WebView, code: String): String {
        val done=CountDownLatch(1); var value=""
        instrumentation.runOnMainSync { view.evaluateJavascript(code) { value=it; done.countDown() } }
        assertTrue(done.await(5,TimeUnit.SECONDS)); return value
    }
    private fun awaitStage(stage: String, check: () -> Boolean) {
        val deadline=SystemClock.uptimeMillis()+30_000
        while(SystemClock.uptimeMillis()<deadline) { if(check()) return; SystemClock.sleep(50) }
        fail("Timed out: $stage")
    }
}
