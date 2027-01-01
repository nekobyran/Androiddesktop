package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.exifinterface.media.ExifInterface
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.BuiltinMediaPanel
import io.github.androiddesktop.media.ImageCrop
import io.github.androiddesktop.media.ImageCutout
import io.github.androiddesktop.media.ImageSample
import io.github.androiddesktop.media.ImageEditEngine
import io.github.androiddesktop.media.ImageEditHistory
import io.github.androiddesktop.media.ImageEditState
import io.github.androiddesktop.media.NativeImageViewerPanel
import io.github.androiddesktop.media.MediaExportCancellation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class NativeImageEditorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.filesDir, "image-editor-verification").apply { mkdirs() }

    @Test
    fun eightExifOrientationsExportCorrectFullResolutionPixels() {
        val expected = listOf(
            intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW),
            intArrayOf(Color.GREEN, Color.RED, Color.YELLOW, Color.BLUE),
            intArrayOf(Color.YELLOW, Color.BLUE, Color.GREEN, Color.RED),
            intArrayOf(Color.BLUE, Color.YELLOW, Color.RED, Color.GREEN),
            intArrayOf(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW),
            intArrayOf(Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN),
            intArrayOf(Color.YELLOW, Color.GREEN, Color.BLUE, Color.RED),
            intArrayOf(Color.GREEN, Color.YELLOW, Color.RED, Color.BLUE),
        )
        for (orientation in 1..8) {
            val source = File(folder, "exif-$orientation.jpg")
            createImage(source, 240, 160, jpeg = true)
            ExifInterface(source).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
            val original = source.readBytes()
            val output = File(folder, "exif-$orientation.png")
            val result = ImageEditEngine.export(context, Uri.fromFile(source), ImageEditState(), Uri.fromFile(output))
            val width = if (orientation >= 5) 160 else 240
            val height = if (orientation >= 5) 240 else 160
            assertEquals(width, result.width); assertEquals(height, result.height)
            val decoded = requireNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(width, decoded.width); assertEquals(height, decoded.height)
                val pixels = intArrayOf(decoded.getPixel(width / 4, height / 4), decoded.getPixel(width * 3 / 4, height / 4),
                    decoded.getPixel(width / 4, height * 3 / 4), decoded.getPixel(width * 3 / 4, height * 3 / 4))
                for (index in pixels.indices) colorNear(expected[orientation - 1][index], pixels[index], 12)
            } finally { decoded.recycle() }
            assertArrayEquals("EXIF source must remain unchanged", original, source.readBytes())
            assertEquals(ExifInterface.ORIENTATION_NORMAL,
                ExifInterface(output).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
        }
    }

    @Test
    fun automaticAndSampledCutoutExportConnectedAlphaAfterExifCrop() {
        val source = File(folder, "cutout-source.png")
        val raw = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(raw)
            canvas.drawColor(Color.WHITE)
            val paint = Paint()
            paint.color = Color.RED
            canvas.drawRect(40f, 25f, 80f, 55f, paint)
            paint.color = Color.WHITE
            canvas.drawRect(46f, 31f, 55f, 40f, paint)
            paint.color = Color.rgb(245, 245, 245)
            canvas.drawRect(34f, 32f, 38f, 39f, paint)
            source.outputStream().use { assertTrue(raw.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            ExifInterface(source).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val uri = Uri.fromFile(source)
            val info = ImageEditEngine.readInfo(context, uri)
            val crop = ImageCrop(0.25f, 0.25f, 0.75f, 0.75f)
            fun verify(name: String, cutout: ImageCutout, outside: Int, inside: Int) {
                val state = ImageEditState(crop = crop, cutout = cutout)
                val output = File(folder, "cutout-$name.png")
                ImageEditEngine.export(context, uri, state, Uri.fromFile(output))
                val preview = ImageEditEngine.cutoutPreview(raw, info, state)
                try {
                    val png = requireNotNull(BitmapFactory.decodeFile(output.path))
                    try {
                        assertEquals(40, png.width)
                        assertEquals(60, png.height)
                        fun alpha(x: Int, y: Int): Int {
                            // Raw crop [30,90) x [20,60), rotated clockwise.
                            val value = Color.alpha(png.getPixel(59 - y, x - 30))
                            assertEquals(value, Color.alpha(preview.getPixel(x, y)))
                            return value
                        }
                        assertEquals(outside, alpha(32, 35))
                        assertEquals(outside, alpha(35, 35))
                        assertEquals(inside, alpha(50, 35))
                        assertEquals(255, alpha(65, 35))
                        if (cutout.feather > 0) assertTrue(alpha(40, 35) in 1..254)
                    } finally { png.recycle() }
                } finally { preview.recycle() }
            }
            verify("edge", ImageCutout(tolerance = 5, feather = 10), 0, 255)
            verify("point", ImageCutout(ImageSample(50f / 120, 35f / 80), tolerance = 0, feather = 0), 255, 0)
            assertEquals(Color.WHITE, raw.getPixel(50, 35))
        } finally { raw.recycle() }
    }

    @Test
    fun cropRotateFlipColorsAndHistoryProduceRealPngAndJpeg() {
        val source = File(folder, "full-resolution.png")
        createImage(source, 3200, 2200)
        val original = source.readBytes()
        val history = ImageEditHistory()
        history.commit(history.state.copy(crop = ImageCrop(0.25f, 0.25f, 0.75f, 0.75f)))
        history.commit(history.state.rotate(1).mirrorHorizontal().copy(brightness = 0.1f, contrast = 0.8f))
        val final = history.state
        assertEquals(1, final.quarterTurns)
        assertTrue(history.canUndo); history.undo(); history.redo(); assertEquals(final, history.state)
        val png = File(folder, "actual-edit.png")
        val result = ImageEditEngine.export(context, Uri.fromFile(source), final, Uri.fromFile(png))
        assertEquals(1100, result.width); assertEquals(1600, result.height)
        val bitmap = requireNotNull(BitmapFactory.decodeFile(png.path))
        try {
            // Clockwise then horizontal mirror becomes a transpose: top-left stays red.
            val offset = 128f * 0.2f + 255f * 0.1f
            colorNear(Color.rgb((255f * 0.8f + offset).toInt().coerceAtMost(255), offset.toInt(), offset.toInt()),
                bitmap.getPixel(100, 100), 2)
        } finally { bitmap.recycle() }
        val jpeg = File(folder, "actual-edit.jpg")
        ImageEditEngine.export(context, Uri.fromFile(source), final, Uri.fromFile(jpeg))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(jpeg.path, bounds)
        assertEquals("image/jpeg", bounds.outMimeType); assertEquals(1100, bounds.outWidth); assertEquals(1600, bounds.outHeight)
        assertTrue(jpeg.length() > 1000); assertArrayEquals(original, source.readBytes())
    }

    @Test
    fun cancellationAndInvalidDestinationPreserveExistingFiles() {
        val source = File(folder, "failure-source.png"); createImage(source, 600, 400)
        val original = source.readBytes()
        val destination = File(folder, "cancel-keeps-existing.png").apply { writeText("existing destination") }
        val existing = destination.readBytes()
        try {
            ImageEditEngine.export(context, Uri.fromFile(source), ImageEditState(), Uri.fromFile(destination),
                MediaExportCancellation().apply { cancel() })
            fail("cancelled export must not commit")
        } catch (_: CancellationException) { }
        assertArrayEquals(existing, destination.readBytes())
        try {
            ImageEditEngine.export(context, Uri.fromFile(source), ImageEditState(), Uri.fromFile(source))
            fail("source overwrite must be rejected")
        } catch (_: IllegalArgumentException) { }
        val aliasSource = File(context.filesDir, "documents/image-editor-verification/alias.png").apply { parentFile!!.mkdirs() }
        createImage(aliasSource, 100, 100)
        val aliasBytes = aliasSource.readBytes()
        val content = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", aliasSource)
        try {
            ImageEditEngine.export(context, content, ImageEditState().rotate(1), Uri.fromFile(aliasSource))
            fail("content URI and file URI must not bypass original-file protection")
        } catch (_: IllegalArgumentException) { }
        assertArrayEquals(aliasBytes, aliasSource.readBytes())
        val impossible = File(folder, "directory.png").apply { mkdirs() }
        try {
            ImageEditEngine.export(context, Uri.fromFile(source), ImageEditState(), Uri.fromFile(impossible))
            fail("directory is not a writable image")
        } catch (_: android.system.ErrnoException) { }
        assertArrayEquals(original, source.readBytes())
        assertTrue("no partial export remains", folder.listFiles()!!.none { it.name.startsWith(".image-edit-") })
    }

    @Test
    fun tinyCropAspectVerticalCornersNearestEdgesAndPointerSwitchStayStable() {
        val source = File(folder, "tiny-crop.png"); createImage(source, 100, 100)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: NativeImageViewerPanel
            scenario.onActivity { activity ->
                activity.openBuiltinMedia(BuiltinMediaKind.Image, Uri.fromFile(source), source.name)
                panel = panels(activity).values.last() as NativeImageViewerPanel
            }
            val surface = field<View>(panel, "canvasView")
            await("tiny source preview") { main { field<Bitmap?>(surface, "image") != null && surface.width > 0 } }
            onMain {
                panel.applyCrop(ImageCrop(0f, 0f, 0.01f, 0.01f))
                requireNotNull(button(panel, panel.context.getString(R.string.image_editor_crop))).performClick()
                val option = requireNotNull(button(panel, "16:9"))
                assertTrue(option.performClick())
                assertTrue(option.isSelected)
            }
            await("16:9 crop constrained") { main { panel.editState.cropAspect == 16f / 9f } }
            onMain {
                val before = panel.editState.crop
                assertTrue(before.width >= 0.0177f && before.height >= 0.0099f)
                val bounds = android.graphics.RectF(field<android.graphics.RectF>(surface, "cropInView"))
                drag(surface, bounds.right + 8, bounds.bottom + 8, 0f, 60f)
                assertTrue("fixed ratio must react to vertical corner drag", panel.editState.crop.height > before.height + 0.05f)
                panel.applyCrop(ImageCrop(0.3f, 0.3f, 0.7f, 0.7f))
                val unchanged = panel.editState
                val frame = android.graphics.RectF(field<android.graphics.RectF>(surface, "cropInView"))
                drag(surface, frame.left, frame.top - surface.mediaTestDp(60), 60f, 0f)
                assertEquals("extended edge line is not a crop handle", unchanged, panel.editState)
                panel.applyCrop(ImageCrop(0.4f, 0.3f, 0.41f, 0.8f))
                val narrow = android.graphics.RectF(field<android.graphics.RectF>(surface, "cropInView"))
                drag(surface, narrow.right + 8, narrow.centerY(), 40f, 0f)
                assertEquals(0.4f, panel.editState.crop.left, 0.00001f)
                assertTrue("overlapping hit boxes must choose the nearest right edge", panel.editState.crop.right > 0.45f)
                val selected = panel.editState
                val current = android.graphics.RectF(field<android.graphics.RectF>(surface, "cropInView"))
                val cx = current.centerX(); val cy = current.centerY()
                multi(surface, MotionEvent.ACTION_DOWN, listOf(Triple(3, cx, cy)))
                multi(surface, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(3, cx, cy), Triple(5, cx + 50, cy + 25)))
                multi(surface, MotionEvent.ACTION_POINTER_UP,
                    listOf(Triple(3, cx, cy), Triple(5, cx + 50, cy + 25)))
                multi(surface, MotionEvent.ACTION_MOVE, listOf(Triple(5, cx + 50, cy + 25)))
                multi(surface, MotionEvent.ACTION_UP, listOf(Triple(5, cx + 50, cy + 25)))
                assertEquals("switching active fingers must not move the crop", selected, panel.editState)
                panel.dispose()
            }
        }
    }

    @Test
    fun managedEditorDragsCropUndoesExportsAndClosesWithoutLosingPixels() {
        val source = File(folder, "interactive-image.png"); createImage(source, 1600, 1000)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity; lateinit var panel: NativeImageViewerPanel; var windowId = 0
            scenario.onActivity {
                activity = it
                it.openBuiltinMedia(BuiltinMediaKind.Image, Uri.fromFile(source), source.name)
                val entry = panels(it).entries.last(); windowId = entry.key; panel = entry.value as NativeImageViewerPanel
            }
            val surface = field<View>(panel, "canvasView")
            await("image editor preview") { main { field<Bitmap?>(surface, "image") != null && surface.width > 0 } }
            onMain {
                requireNotNull(button(panel, activity.getString(R.string.image_editor_crop))).performClick()
                // Full image is fitted; move its upper-left crop corner into the image.
                val bounds = field<android.graphics.RectF>(surface, "cropInView")
                val start = SystemClock.uptimeMillis()
                for ((action, fraction, time) in listOf(Triple(MotionEvent.ACTION_DOWN, 0f, 0L),
                    Triple(MotionEvent.ACTION_MOVE, 0.2f, 40L), Triple(MotionEvent.ACTION_UP, 0.2f, 80L))) {
                    val event = MotionEvent.obtain(start, start + time, action,
                        bounds.left + bounds.width() * fraction, bounds.top + bounds.height() * fraction, 0)
                    try { surface.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                assertTrue(panel.editState.crop.left > 0.1f); assertTrue(panel.hasUnsavedChanges)
                val cropped = panel.editState
                panel.undo(); assertEquals(ImageCrop(), panel.editState.crop)
                panel.redo(); assertEquals(cropped, panel.editState)
                panel.rotate(1); panel.adjustColors(0.1f, 1.1f)
                panel.setForeground(false); panel.setForeground(true)
                val screen = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
                try { surface.draw(Canvas(screen)); File(folder, "crop-preview.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                finally { screen.recycle() }
                panel.completeSaveCopy(Uri.fromFile(File(folder, "interactive-export.png")))
            }
            await("image export complete") { main { !panel.isExporting && !panel.hasUnsavedChanges } }
            onMain { captureMediaPanel(panel, File(folder, "image-editor-window.png")) }
            assertTrue(File(folder, "interactive-export.png").length() > 1000)
            onMain { invoke(activity, "removeColumn", windowId) }
            await("image editor disposed") { main { !panels(activity).containsKey(windowId) } }
            onMain { assertNull(field<Bitmap?>(surface, "image")) }
        }
    }

    private fun createImage(file: File, width: Int, height: Int, jpeg: Boolean = false) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap); val paint = Paint()
            for ((index, color) in listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW).withIndex()) {
                paint.color = color
                val x = if (index % 2 == 0) 0f else width / 2f; val y = if (index < 2) 0f else height / 2f
                canvas.drawRect(x, y, x + width / 2f, y + height / 2f, paint)
            }
            file.outputStream().use { assertTrue(bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun colorNear(expected: Int, actual: Int, tolerance: Int) {
        assertTrue("pixel expected=$expected actual=$actual", abs(Color.red(expected) - Color.red(actual)) <= tolerance &&
            abs(Color.green(expected) - Color.green(actual)) <= tolerance && abs(Color.blue(expected) - Color.blue(actual)) <= tolerance)
    }
    private fun View.mediaTestDp(value: Int) = value * resources.displayMetrics.density
    private fun drag(surface: View, x: Float, y: Float, dx: Float, dy: Float) {
        val start = SystemClock.uptimeMillis()
        for ((action, factor, elapsed) in listOf(Triple(MotionEvent.ACTION_DOWN, 0f, 0L),
            Triple(MotionEvent.ACTION_MOVE, 1f, 40L), Triple(MotionEvent.ACTION_UP, 1f, 80L))) {
            val event = MotionEvent.obtain(start, start + elapsed, action, x + dx * factor, y + dy * factor, 0)
            try { surface.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }
    private fun multi(surface: View, action: Int, pointers: List<Triple<Int, Float, Float>>) {
        val properties = pointers.map { (id, _, _) -> MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
        val coordinates = pointers.map { (_, px, py) -> MotionEvent.PointerCoords().apply { x = px; y = py; pressure = 1f; size = 1f } }.toTypedArray()
        val event = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, pointers.size,
            properties, coordinates, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { surface.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
    private fun panels(activity: MainActivity): Map<Int, BuiltinMediaPanel> = field(activity, "mediaPanels")
    private fun invoke(activity: MainActivity, name: String, id: Int) {
        activity.javaClass.getDeclaredMethod(name, Int::class.javaPrimitiveType!!).apply { isAccessible = true }.invoke(activity, id)
    }
    private fun button(view: View, label: String): MaterialButton? {
        if (view is MaterialButton && (view.text.toString() == label || view.contentDescription?.toString() == label)) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) button(view.getChildAt(index), label)?.let { return it }
        return null
    }
    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun main(check: () -> Boolean): Boolean { var value = false; onMain { value = check() }; return value }
    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20000
        while (SystemClock.uptimeMillis() < deadline) { if (condition()) return; SystemClock.sleep(40) }
        fail("Timed out: $label")
    }
}
