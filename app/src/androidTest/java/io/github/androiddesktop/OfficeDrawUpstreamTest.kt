package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeInterop
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.libreoffice.kit.Document
import org.libreoffice.kit.LibreOfficeKit
import org.libreoffice.kit.Office
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Replays the matching upstream LOKitTileProvider load sequence without the host session API. */
@RunWith(AndroidJUnit4::class)
class OfficeDrawUpstreamTest {
    @Test
    fun upstreamLoadSequencePaintsOrdinaryDrawObjects() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.filesDir, "office-draw-primitive-gate/ordinary-shapes.fodg")
        check(source.isFile) { "Run OfficeDrawPrimitiveTest to create the shared Draw control first" }
        val folder = File(context.filesDir, "office-draw-upstream-gate").apply { mkdirs() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                executor.submit {
                    LibreOfficeKit.putenv("SAL_LOG=+WARN")
                    LibreOfficeKit.putenv("SAL_LOK_OPTIONS=compact_fonts")
                    LibreOfficeKit.init(activity)
                    val office = Office(requireNotNull(LibreOfficeKit.getLibreOfficeKitHandle()))
                    val arguments = InstrumentationRegistry.getArguments()
                    val features = arguments.getString("upstreamFeatureFlags", "1").toLong()
                    office.setOptionalFeatures(features)
                    val input = if (arguments.getString("upstreamLoadAsUri", "false").toBoolean()) source.toURI().toASCIIString() else source.path
                    val document = requireNotNull(office.documentLoad(input))
                    try {
                        if (arguments.getString("upstreamReadTypeBeforeInit", "false").toBoolean()) {
                            check(document.documentType == Document.DOCTYPE_DRAWING)
                            NativeOfficeInterop.viewId(document)
                        }
                        document.initializeForRendering()
                        val dimensions = "${document.documentWidth}x${document.documentHeight}"
                        if (arguments.getString("upstreamSetPart", "true").toBoolean()) document.setPart(0)
                        val viewId = NativeOfficeInterop.viewId(document)
                        if (arguments.getString("upstreamSetWritable", "false").toBoolean()) {
                            NativeOfficeInterop.setReadOnly(document, viewId, false)
                        }
                        if (arguments.getString("upstreamActivate", "false").toBoolean()) {
                            NativeOfficeInterop.activate(document, viewId)
                        }
                        val buffer = ByteBuffer.allocateDirect(384 * 384 * 4)
                        document.paintTile(buffer, 384, 384, 0, 0, 5760, 5760)
                        buffer.rewind()
                        val bitmap = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.copyPixelsFromBuffer(buffer)
                            File(folder, "upstream-sequence.png").outputStream().use {
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            val pixels = IntArray(384 * 384)
                            bitmap.getPixels(pixels, 0, 384, 0, 0, 384, 384)
                            val red = pixels.count { Color.alpha(it) > 0 && Color.red(it) > 160 && Color.green(it) < 100 && Color.blue(it) < 100 }
                            val blue = pixels.count { Color.alpha(it) > 0 && Color.blue(it) > 160 && Color.red(it) < 100 && Color.green(it) < 100 }
                            val ink = pixels.count { Color.alpha(it) > 0 && Color.red(it) < 80 && Color.green(it) < 80 && Color.blue(it) < 80 }
                            val result = "dimensions=$dimensions red=$red blue=$blue ink=$ink"
                            File(folder, "result.txt").writeText(result, Charsets.UTF_8)
                            assertTrue("Upstream load sequence must paint all three controls: $result", red > 0 && blue > 0 && ink > 0)
                        } finally {
                            bitmap.recycle()
                        }
                    } finally {
                        document.destroy()
                    }
                }.get(60, TimeUnit.SECONDS)
            }
        } finally {
            executor.shutdown()
        }
    }
}
