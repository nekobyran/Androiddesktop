package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.libreoffice.kit.Document
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class OfficeDrawPrimitiveTest {
    @Test
    fun ordinaryDrawObjectsProduceExportedAndTiledPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.filesDir, "office-draw-primitive-gate").apply { mkdirs() }
        val raster = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val imageData = try {
            raster.eraseColor(Color.BLUE)
            ByteArrayOutputStream().use { output ->
                raster.compress(Bitmap.CompressFormat.PNG, 100, output)
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            raster.recycle()
        }
        val source = File(folder, "ordinary-shapes.fodg").apply {
            writeText(FIXTURE.replace("IMAGE_DATA", imageData), Charsets.UTF_8)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val session = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            try {
                val warmupMs = InstrumentationRegistry.getArguments().getString("drawWarmupMs", "0").toLong()
                if (warmupMs > 0) Thread.sleep(warmupMs)
                val before = File(folder, "tile-before-export.png").apply {
                    writeBytes(NativeOfficeEngine.paint(session, 0, 0, 5760, 5760).await())
                }
                val beforePixels = countPixels(before)
                val exported = File(folder, "native-export.png")
                NativeOfficeEngine.export(session, "png").await().copyTo(exported, overwrite = true)
                val exportedPixels = countPixels(exported)
                val after = File(folder, "tile-after-export.png").apply {
                    writeBytes(NativeOfficeEngine.paint(session, 0, 0, 5760, 5760).await())
                }
                val afterPixels = countPixels(after)
                val selectionSignals = CopyOnWriteArrayList<String>()
                val selected = CompletableFuture<String>()
                session.onSignal = { number, payload ->
                    if (number == Document.CALLBACK_GRAPHIC_SELECTION) selectionSignals.add(payload)
                    if (number == Document.CALLBACK_UNO_COMMAND_RESULT &&
                        JSONObject(payload).optString("commandName") == ".uno:SelectAll") selected.complete(payload)
                }
                NativeOfficeEngine.command(session, ".uno:SelectAll", "{}").await()
                val selectionResult = selected.await()
                File(folder, "selection-state.txt").writeText(
                    "result=$selectionResult graphic=$selectionSignals", Charsets.UTF_8)
                val selectedTile = File(folder, "tile-after-selection.png").apply {
                    writeBytes(NativeOfficeEngine.paint(session, 0, 0, 5760, 5760).await())
                }
                Log.i("AndroiddesktopDrawPrimitiveTest",
                    "DRAW_SELECTION_CONTROL result=$selectionResult graphic=$selectionSignals pixels=${countPixels(selectedTile)}")
                val diagnostics = "before=$beforePixels exported=$exportedPixels after=$afterPixels"
                Log.i("AndroiddesktopDrawPrimitiveTest", "DRAW_PRIMITIVE_CONTROL $diagnostics")
                for ((stage, pixels) in listOf("before" to beforePixels, "exported" to exportedPixels, "after" to afterPixels)) {
                    assertTrue("$stage must contain the red rectangle: $diagnostics", pixels.red > 0)
                    assertTrue("$stage must contain black text: $diagnostics", pixels.ink > 0)
                    assertTrue("$stage must contain the blue raster control: $diagnostics", pixels.blue > 0)
                }
            } finally {
                NativeOfficeEngine.close(session).await()
            }
        }
    }

    private fun countPixels(file: File): Pixels {
        val image = requireNotNull(BitmapFactory.decodeFile(file.path)) { "Cannot decode ${file.name}" }
        return try {
            var red = 0
            var ink = 0
            var blue = 0
            var alpha = 0
            val row = IntArray(image.width)
            for (y in 0 until image.height) {
                image.getPixels(row, 0, image.width, 0, y, image.width, 1)
                for (pixel in row) {
                    if (Color.alpha(pixel) == 0) continue
                    alpha++
                    if (Color.red(pixel) > 160 && Color.green(pixel) < 100 && Color.blue(pixel) < 100) red++
                    if (Color.red(pixel) < 80 && Color.green(pixel) < 80 && Color.blue(pixel) < 80) ink++
                    if (Color.blue(pixel) > 160 && Color.red(pixel) < 100 && Color.green(pixel) < 100) blue++
                }
            }
            Pixels(image.width, image.height, red, ink, blue, alpha)
        } finally {
            image.recycle()
        }
    }

    private data class Pixels(val width: Int, val height: Int, val red: Int, val ink: Int, val blue: Int, val alpha: Int)
    private fun <T> CompletableFuture<T>.await(): T = get(60, TimeUnit.SECONDS)

    companion object {
        private val FIXTURE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
              xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
              xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
              xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
              xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
              xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
              office:version="1.3" office:mimetype="application/vnd.oasis.opendocument.graphics">
              <office:styles/>
              <office:automatic-styles>
                <style:page-layout style:name="page">
                  <style:page-layout-properties fo:page-width="21cm" fo:page-height="29.7cm"/>
                </style:page-layout>
                <style:style style:name="red" style:family="graphic">
                  <style:graphic-properties draw:stroke="none" draw:fill="solid" draw:fill-color="#dc1818"/>
                </style:style>
                <style:style style:name="text-box" style:family="graphic">
                  <style:graphic-properties draw:stroke="none" draw:fill="none"/>
                </style:style>
                <style:style style:name="black" style:family="paragraph">
                  <style:text-properties fo:color="#000000" fo:font-size="30pt" fo:font-family="Arial"/>
                </style:style>
              </office:automatic-styles>
              <office:master-styles>
                <style:master-page style:name="Default" style:page-layout-name="page"/>
              </office:master-styles>
              <office:body><office:drawing><draw:page draw:name="page1" draw:master-page-name="Default">
                <draw:rect draw:style-name="red" svg:x="2cm" svg:y="2cm" svg:width="5cm" svg:height="3cm"/>
                <draw:frame draw:style-name="text-box" svg:x="2cm" svg:y="6cm" svg:width="8cm" svg:height="2cm">
                  <draw:text-box><text:p text:style-name="black">DRAW PIXEL CONTROL</text:p></draw:text-box>
                </draw:frame>
                <draw:frame draw:style-name="text-box" svg:x="8cm" svg:y="2cm" svg:width="2cm" svg:height="2cm">
                  <draw:image draw:mime-type="image/png"><office:binary-data>IMAGE_DATA</office:binary-data></draw:image>
                </draw:frame>
              </draw:page></office:drawing></office:body>
            </office:document>
        """.trimIndent()
    }
}
