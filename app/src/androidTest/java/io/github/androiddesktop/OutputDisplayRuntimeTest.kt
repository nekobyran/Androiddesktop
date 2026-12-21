package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OutputDisplayRuntimeTest {
    @Test
    fun overviewUsesHostingDisplay() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        fun fixture(name: String, color: Int): String {
            val bitmap = android.graphics.Bitmap.createBitmap(48, 32, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            context.openFileOutput(name, Context.MODE_PRIVATE).use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            return android.net.Uri.fromFile(context.getFileStreamPath(name)).toString()
        }
        val red = fixture("overview-global.png", Color.RED)
        val blue = fixture("overview-local.png", Color.BLUE)
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val reader = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 3)
        val output = requireNotNull(manager.createVirtualDisplay("Overview verification", 640, 360, 160,
            reader.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION))
        var presentation: android.app.Presentation? = null
        try {
            val key = output.display.overviewKey()
            val paper = OverviewPaper(enabled = true, follow = false, perDisplay = true, source = red)
                .choose(key, blue, WallpaperScaleMode.Fit)
            assertTrue(key in OverviewDisplays(context).choices(OverviewPaper()))
            fun show(config: OverviewPaper, scale: android.widget.ImageView.ScaleType, color: Int) {
                lateinit var layer: OverviewWallpaper
                instrumentation.runOnMainSync {
                    val window = presentation ?: android.app.Presentation(context, output.display).also {
                        presentation = it
                        it.show()
                    }
                    val state = DesktopCustomization.Default.copy(wallpaperUris = listOf(red, blue), overviewPaper = config)
                    layer = OverviewWallpaper(window.context, state, null)
                    window.setContentView(layer)
                }
                awaitColor(reader, color, "overview wallpaper") { key }
                instrumentation.runOnMainSync {
                    org.junit.Assert.assertEquals(output.display.displayId, layer.display.displayId)
                    org.junit.Assert.assertEquals(scale, layer.image.scaleType)
                }
            }
            show(paper, android.widget.ImageView.ScaleType.FIT_CENTER, Color.BLUE)
            show(paper.copy(perDisplay = false), android.widget.ImageView.ScaleType.CENTER_CROP, Color.RED)
        } finally {
            instrumentation.runOnMainSync { presentation?.dismiss() }
            output.release()
            reader.close()
        }
    }

    /** Requires a running authenticated shell core on the selected emulator. */
    @Test
    fun mirrorsHostChangesToRealVirtualDisplayAndReleasesIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        var reader = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 3)
        val display = manager.createVirtualDisplay(
            "Androiddesktop output verification", 640, 360, context.resources.displayMetrics.densityDpi,
            reader.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
        ) ?: error("createVirtualDisplay returned null")
        val displayId = display.display.displayId
        var controller: DisplayOutputController? = null
        var overlay: View? = null
        val core = PrivilegedCoreClient(context)
        var embeddedId: Int? = null
        try {
            val embedded = core.createTrustedDisplay(320, 320, context.resources.displayMetrics.densityDpi.coerceIn(80, 1000), 30)
            check(embedded.success && embedded.info != null) { "embedded display creation failed: ${embedded.response}" }
            embeddedId = embedded.info!!.displayId
            assertTrue("embedded display is not present in presentation category", manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).any { it.displayId == embeddedId })
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val status = AtomicReference("")
                scenario.onActivity { activity ->
                    overlay = View(activity).apply { setBackgroundColor(Color.RED) }
                    activity.addContentView(overlay, ViewGroup.LayoutParams(-1, -1))
                    controller = DisplayOutputController(activity) { status.set(it) }
                    assertTrue("private presentation display missing", controller!!.availableDisplays().any { it.displayId == displayId })
                    assertTrue("internal embedded display was offered as output", controller!!.availableDisplays().none { it.displayId == embeddedId })
                    controller!!.start(displayId)
                }
                awaitColor(reader, Color.RED, "red host frame") { status.get() }
                var firstMirror = -1
                scenario.onActivity { firstMirror = controller!!.activeMirrorDisplayId ?: -1 }
                assertTrue("mirror session was not created", firstMirror >= 0)
                assertTrue("mirror session not live", coreStats(context, firstMirror).startsWith("OK"))
                scenario.onActivity { overlay!!.setBackgroundColor(Color.BLUE) }
                awaitColor(reader, Color.BLUE, "blue host frame") { status.get() }

                val next = ImageReader.newInstance(800, 450, PixelFormat.RGBA_8888, 3)
                display.resize(800, 450, context.resources.displayMetrics.densityDpi)
                display.surface = next.surface
                reader.close()
                reader = next
                scenario.onActivity { overlay!!.setBackgroundColor(Color.RED) }
                var resizedMirror = -1
                await("resized mirror session") {
                    scenario.onActivity { resizedMirror = controller!!.activeMirrorDisplayId ?: -1 }
                    resizedMirror >= 0 && resizedMirror != firstMirror
                }
                await("old mirror session released after resize") { coreStats(context, firstMirror) == "ERR display session not found" }
                awaitColor(reader, Color.RED, "resized host frame") { status.get() }
                assertTrue("resized mirror session not live", coreStats(context, resizedMirror).startsWith("OK"))
                scenario.onActivity { controller!!.stop() }
                await("mirror session released after stop") { coreStats(context, resizedMirror) == "ERR display session not found" }
                scenario.onActivity {
                    controller!!.dispose()
                    controller = null
                    (overlay!!.parent as ViewGroup).removeView(overlay)
                }
            }
        } finally {
            instrumentation.runOnMainSync { controller?.dispose() }
            embeddedId?.let { core.releaseTrustedDisplay(it) }
            display.release()
            reader.close()
        }
        assertNull("virtual display was not released", manager.getDisplay(displayId))
    }

    private fun coreStats(context: Context, displayId: Int): String {
        CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, 3_000).use { socket ->
            val writer = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
            writer.write(CoreAuthTokenStore(context).ensureToken())
            writer.write("|display-stats|$displayId\n")
            writer.flush()
            return BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8)).readLine().orEmpty()
        }
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out waiting for $label")
    }
    private fun awaitColor(reader: ImageReader, color: Int, label: String, status: () -> String) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            reader.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val offset = (image.height / 2) * plane.rowStride + (image.width / 2) * plane.pixelStride
                val buffer = plane.buffer
                val red = buffer.get(offset).toInt() and 255
                val blue = buffer.get(offset + 2).toInt() and 255
                if ((color == Color.RED && red > 180 && blue < 80) ||
                    (color == Color.BLUE && blue > 180 && red < 80)) return
            }
            SystemClock.sleep(100)
        }
        throw AssertionError("$label did not appear on virtual display; status=${status()}")
    }
}




