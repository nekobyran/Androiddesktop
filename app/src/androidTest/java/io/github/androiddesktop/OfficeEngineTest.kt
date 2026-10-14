package io.github.androiddesktop

import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class OfficeEngineTest {
    private fun <T> java.util.concurrent.CompletableFuture<T>.await(): T = get(90, TimeUnit.SECONDS)

    @Test
    fun editsUnicodeRetainsTablesReopensDocxAndExportsTwoPagePdf() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.filesDir, "office-verification").apply { mkdirs() }
        val input = File(folder, "复杂文档.docx")
        fixture(input)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            var session = NativeOfficeEngine.open(activity, Uri.fromFile(input), input.name).await()
            try {
                NativeOfficeEngine.withDocument(session) { document ->
                    assertTrue(document.documentWidth > 0)
                    assertTrue(document.documentHeight > 0)
                    document.postUnoCommand(".uno:GoToEndOfDoc", "{}", false)
                }.await()
                assertTrue(NativeOfficeEngine.insertText(session, "\n真实编辑：中文与 Unicode Ω 保存验证 🐱").await())
                val tile = NativeOfficeEngine.paint(session, 0, 0, 5760, 5760).await()
                File(folder, "first-tile.png").writeBytes(tile)
                val image = BitmapFactory.decodeByteArray(tile, 0, tile.size)
                assertEquals(384, image.width)
                assertTrue((0 until 384 step 8).any { y -> (0 until 384 step 8).any { x -> image.getPixel(x, y) != image.getPixel(0, 0) } })
                image.recycle()
                NativeOfficeEngine.saveOriginal(session).await()
                ZipFile(input).use { zip ->
                    val xml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().use { it.readText() }
                    assertTrue("table retained", xml.contains("<w:tbl>"))
                    assertTrue("Unicode saved", xml.contains("真实编辑") && xml.contains("Ω") && xml.contains("🐱"))
                    val headers = zip.entries().asSequence().filter { it.name.startsWith("word/header") && it.name.endsWith(".xml") }
                        .map { entry -> zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() } }.toList()
                    assertTrue("header text retained", headers.any { it.contains("Production header") })
                }
                NativeOfficeEngine.close(session).await()
                session = NativeOfficeEngine.open(activity, Uri.fromFile(input), input.name).await()
                NativeOfficeEngine.withDocument(session) {
                    it.postUnoCommand(".uno:SelectAll", "{}", false)
                }.await()
                val text = NativeOfficeEngine.selectedText(session).await()
                assertTrue(text.contains("Engine fixture") && text.contains("Cell A") && text.contains("真实编辑") && text.contains("🐱"))
                val pdf = NativeOfficeEngine.export(session, "pdf").await()
                pdf.copyTo(File(folder, "roundtrip.pdf"), overwrite = true)
                ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { assertTrue("multiple PDF pages", it.pageCount >= 2) }
                }
                Log.i("AndroiddesktopOfficeTest", "OFFICE_NATIVE_OK version=${NativeOfficeEngine.VERSION} unicode=true table=true header=true reopened=true pdfPages>=2 tile=384x384 originalBytes=${input.length()} pdfBytes=${pdf.length()}")
            } finally { NativeOfficeEngine.close(session).await() }
        }
    }

    internal fun fixture(file: File) {
        val entries = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
            "word/_rels/document.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rIdHeader" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/></Relationships>""",
            "word/header1.xml" to """<?xml version="1.0" encoding="UTF-8"?><w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:p><w:r><w:t>Production header · 页眉</w:t></w:r></w:p></w:hdr>""",
            "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><w:body><w:p><w:r><w:rPr><w:b/><w:sz w:val="32"/></w:rPr><w:t>Engine fixture · 复杂文档</w:t></w:r></w:p><w:tbl><w:tblPr><w:tblW w:w="6000" w:type="dxa"/><w:tblBorders><w:top w:val="single" w:sz="4"/><w:left w:val="single" w:sz="4"/><w:bottom w:val="single" w:sz="4"/><w:right w:val="single" w:sz="4"/><w:insideH w:val="single" w:sz="4"/><w:insideV w:val="single" w:sz="4"/></w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="3000"/><w:gridCol w:w="3000"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w="3000" w:type="dxa"/></w:tcPr><w:p><w:r><w:t>Cell A</w:t></w:r></w:p></w:tc><w:tc><w:tcPr><w:tcW w:w="3000" w:type="dxa"/></w:tcPr><w:p><w:r><w:t>中文表格 B</w:t></w:r></w:p></w:tc></w:tr></w:tbl><w:p><w:r><w:br w:type="page"/></w:r></w:p><w:p><w:r><w:t>Second page · 第二页</w:t></w:r></w:p><w:sectPr><w:headerReference w:type="default" r:id="rIdHeader"/><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>""",
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, xml) -> zip.putNextEntry(ZipEntry(name)); zip.write(xml.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
        }
    }
}
