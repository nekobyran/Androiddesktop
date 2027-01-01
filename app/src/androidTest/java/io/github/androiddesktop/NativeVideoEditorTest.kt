package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.media.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class, ExperimentalApi::class)
class NativeVideoEditorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.filesDir, "video-editor-verification").apply { mkdirs() }

    @Test fun blueScreenReplacementPreservesWhiteForeground() {
        val source = File(folder, "blue-key.mp4")
        VideoEditorFixture.create(source, blue = true, whiteRightHalf = true)
        val clip = VideoCompositionFactory.readClip(context, Uri.fromFile(source), source.name)
        val output = File(folder, "keyed.mp4")
        export(VideoEditorProject().add(clip.copy(endUs = 800000,
            chromaKey = io.github.androiddesktop.media.VideoChromaKey.BlueBlack)), output)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(output.path)
            val frame = requireNotNull(retriever.getFrameAtTime(300000, MediaMetadataRetriever.OPTION_CLOSEST))
            try {
                assertTrue(closeColor(Color.BLACK, frame.getPixel(frame.width / 4, frame.height / 2)))
                assertTrue(closeColor(Color.WHITE, frame.getPixel(3 * frame.width / 4, frame.height / 2)))
            } finally { frame.recycle() }
        } finally { retriever.release() }
    }

    @Test
    fun trimSplitReorderMergeExportsRealFramesAndAudioTracks() {
        val source = File(folder, "red-green.mp4"); VideoEditorFixture.create(source)
        val blue = File(folder, "blue.mp4"); VideoEditorFixture.create(blue, blue = true)
        val original = source.readBytes(); val originalBlue = blue.readBytes()
        val clip = VideoCompositionFactory.readClip(context, Uri.fromFile(source), source.name)
        var project = VideoEditorProject().add(clip)
        project = project.update(requireNotNull(project.selected).copy(startUs = 500000, endUs = 1500000))
        project = project.split(requireNotNull(project.selectedClipId), 1000000)
        project = project.add(VideoCompositionFactory.readClip(context, Uri.fromFile(blue), blue.name).copy(endUs = 1000000))
        project = project.move(requireNotNull(project.selectedClipId), -2)
        assertEquals(listOf(blue.name, source.name, source.name), project.clips.map { it.displayName })
        assertEquals(2000000, project.durationUs)
        val output = File(folder, "merged-real.mp4")
        val exported = export(project, output)
        assertEquals(320, exported.width); assertEquals(180, exported.height)
        assertTrue(exported.hasAudio); assertTrue(exported.videoSamples >= 50)
        assertTrue("duration must reflect edited clips", abs(exported.durationUs - project.durationUs) < 150000)
        assertFrame(output, 200000, Color.BLUE)
        assertFrame(output, 1200000, Color.RED)
        assertFrame(output, 1750000, Color.GREEN)
        assertArrayEquals(original, source.readBytes()); assertArrayEquals(originalBlue, blue.readBytes())
    }

    @Test
    fun mirrorGrayscaleFillAndMuteReachExportedMp4() {
        val source = File(folder, "red-white-square.mp4")
        VideoEditorFixture.create(source, height = 320, whiteRightHalf = true)
        val clip = VideoCompositionFactory.readClip(context, Uri.fromFile(source), source.name)
        assertTrue(clip.hasAudio)
        val project = VideoEditorProject().add(clip.copy(endUs = 800000, muted = true,
            mirror = true, grayscale = true, fillFrame = true)).setOutputResolution(VideoOutputResolution.HD)
        val output = File(folder, "effects.mp4")
        val result = export(project, output)
        assertFalse(result.hasAudio)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(output.path)
            val frame = requireNotNull(retriever.getFrameAtTime(300000, MediaMetadataRetriever.OPTION_CLOSEST))
            try {
                assertEquals(1280, frame.width)
                assertEquals(720, frame.height)
                // A fitted square would have black bars at both sample positions.
                assertTrue(closeColor(Color.WHITE, frame.getPixel(80, 360)))
                val gray = frame.getPixel(1200, 360)
                assertTrue(Color.red(gray) in 25..200)
                assertTrue(abs(Color.red(gray) - Color.green(gray)) < 12)
                assertTrue(abs(Color.red(gray) - Color.blue(gray)) < 12)
            } finally { frame.recycle() }
        } finally { retriever.release() }
    }

    @Test
    fun speedRotationAndBothCancellationPathsPreserveFiles() {
        val source = File(folder, "speed-source.mp4"); VideoEditorFixture.create(source)
        val original = source.readBytes()
        val clip = VideoCompositionFactory.readClip(context, Uri.fromFile(source), source.name)
        var project = VideoEditorProject().add(clip.copy(startUs = 0, endUs = 2000000, speed = 2f, rotationDegrees = 90))
        val output = File(folder, "speed-rotate.mp4")
        val finished = CountDownLatch(1); var result: Result<VideoExportResult>? = null
        VideoExportEngine.export(context, project, Uri.fromFile(output)) { result = it; finished.countDown() }
        val queuedDestination = File(folder, "queued-cancel.mp4").apply { writeText("previous file stays intact") }
        val before = queuedDestination.readBytes()
        val queuedDone = CountDownLatch(1); var queuedFailure: Throwable? = null
        val queued = VideoExportEngine.export(context, project, Uri.fromFile(queuedDestination)) {
            queuedFailure = it.exceptionOrNull(); queuedDone.countDown()
        }
        queued.cancel()
        assertTrue(queuedDone.await(60, TimeUnit.SECONDS)); assertTrue(queuedFailure is CancellationException)
        assertArrayEquals(before, queuedDestination.readBytes())
        assertTrue(finished.await(60, TimeUnit.SECONDS))
        val rotated = requireNotNull(result).getOrThrow()
        assertEquals(180, rotated.width); assertEquals(320, rotated.height)
        assertTrue(rotated.hasAudio); assertTrue(abs(rotated.durationUs - 1000000) < 150000)
        val rotatedFrame = MediaMetadataRetriever()
        try {
            rotatedFrame.setDataSource(output.path)
            val bitmap = requireNotNull(rotatedFrame.getFrameAtTime(200000, MediaMetadataRetriever.OPTION_CLOSEST))
            try { assertEquals(180, bitmap.width); assertEquals(320, bitmap.height) } finally { bitmap.recycle() }
        } finally { rotatedFrame.release() }
        project = VideoEditorProject()
        repeat(15) { project = project.add(clip) }
        val activeDestination = File(folder, "active-cancel.mp4").apply { writeText("keep active destination") }
        val existing = activeDestination.readBytes()
        val activeDone = CountDownLatch(1); val started = CountDownLatch(1); var activeFailure: Throwable? = null
        val task = VideoExportEngine.export(context, project, Uri.fromFile(activeDestination), progress = {
            if (it >= 0) started.countDown()
        }) { activeFailure = it.exceptionOrNull(); activeDone.countDown() }
        assertTrue("encoder export must start", started.await(30, TimeUnit.SECONDS))
        task.cancel(); assertTrue(activeDone.await(30, TimeUnit.SECONDS)); assertTrue(activeFailure is CancellationException)
        assertArrayEquals(existing, activeDestination.readBytes()); assertArrayEquals(original, source.readBytes())
        assertTrue(File(context.cacheDir, "video-editor-export").listFiles()!!.isEmpty())
        assertTrue(folder.listFiles()!!.none { it.name.startsWith(".video-edit-") })
    }

    @Test
    fun mixedResolutionsPreserveGeometryWhenReorderedAndAllowExplicitOutputSize() {
        val small = File(folder, "small-source.mp4"); VideoEditorFixture.create(small)
        val large = File(folder, "large-source.mp4"); VideoEditorFixture.create(large, blue = true, width = 640, height = 360)
        var project = VideoEditorProject().add(VideoCompositionFactory.readClip(context, Uri.fromFile(small), small.name).copy(endUs = 1000000))
        project = project.add(VideoCompositionFactory.readClip(context, Uri.fromFile(large), large.name).copy(endUs = 1000000))
        assertEquals(VideoOutputSize(640, 360), project.outputSize)
        val output = File(folder, "mixed-preserved.mp4")
        val exported = export(project, output)
        assertEquals(640, exported.width); assertEquals(360, exported.height)
        assertFrame(output, 200000, Color.RED); assertFrame(output, 1200000, Color.BLUE)
        project = project.move(requireNotNull(project.selectedClipId), -1)
        assertEquals(VideoOutputSize(640, 360), project.outputSize)
        val hd = export(project.setOutputResolution(VideoOutputResolution.HD), File(folder, "explicit-720p.mp4"))
        assertEquals(1280, hd.width); assertEquals(720, hd.height)
    }

    @Test
    fun exportCardFollowsWindowAndEncoder() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                var cancelled = false
                val overlay = VideoExportOverlay(activity) { cancelled = true }
                val ring = overlay.findViewById<android.widget.ProgressBar>(R.id.exportProgressBar)
                val card = field<View>(overlay, "card")
                val percent = field<android.widget.TextView>(overlay, "percent")
                val w = overlay.mediaDp(500)
                val h = overlay.mediaDp(420)
                activity.addContentView(overlay, ViewGroup.LayoutParams(w, h))
                overlay.update(-1)
                overlay.show(w, h)
                assertTrue(ring.isIndeterminate)
                assertEquals(View.INVISIBLE, percent.visibility)
                overlay.update(63)
                overlay.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                overlay.layout(0, 0, w, h)
                assertEquals(overlay.mediaDp(320), card.width)
                assertEquals((w - card.width) / 2, card.left)
                assertEquals(63, ring.progress)
                assertEquals("63%", percent.text.toString())
                val action = requireNotNull(button(overlay, activity.getString(R.string.video_editor_cancel)))
                assertEquals(overlay.mediaDp(160), action.width)
                assertEquals(overlay.mediaDp(44), action.height)
                val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                overlay.draw(android.graphics.Canvas(frame))
                val cx = card.left + card.width / 2
                val meter = ring.parent as View
                val cy = card.top + (meter.parent as View).top + meter.top + meter.height / 2
                File(activity.filesDir, "export187.png").outputStream().use {
                    assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                val arc = frame.getPixel(cx + overlay.mediaDp(30), cy)
                assertTrue("progress arc must differ from the remaining track",
                    arc != frame.getPixel(cx - overlay.mediaDp(30), cy))
                overlay.fitWindow(w, overlay.mediaDp(160))
                assertEquals(View.GONE, overlay.visibility)
                overlay.fitWindow(w, h)
                assertEquals(View.VISIBLE, overlay.visibility)
                overlay.findViewById<View>(R.id.exportScreen).performClick()
                overlay.fitWindow(w, h)
                assertEquals(View.GONE, overlay.visibility)
                assertFalse(cancelled)
                overlay.show(w, h)
                assertEquals(63, ring.progress)
                action.performClick()
                assertTrue(cancelled)
            }
        }
    }

    @Test
    fun managedEditorPreviewsRealTextureEditsExportsAndRestores() {
        val source = File(folder, "interactive-video.mp4"); VideoEditorFixture.create(source)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity; lateinit var parent: NativeMediaPlayerPanel; var windowId = 0
            scenario.onActivity {
                activity = it
                val config = it.javaClass.getDeclaredField("customization").apply { isAccessible = true }
                config.set(it, (config.get(it) as DesktopCustomization).copy(
                    dockMinimizeToDock = true, dockMinimizeAnimationEnabled = true, dockMinimizeFrameWait = 0,
                ))
                it.openBuiltinMedia(BuiltinMediaKind.Video, Uri.fromFile(source), "剪辑视频.mp4")
                val opened = panels(it).entries.last(); windowId = opened.key; parent = opened.value as NativeMediaPlayerPanel
                parent.beginEditing()
            }
            val editor = field<NativeVideoEditorPanel>(parent, "videoEditor")
            val texture = field<TextureView>(editor, "texture")
            await("composition preview READY") { main {
                val player = field<CompositionPlayer?>(editor, "previewPlayer")
                player != null && player.playbackState == Player.STATE_READY && texture.isAvailable
            } }
            onMain { requireNotNull(field<CompositionPlayer?>(editor, "previewPlayer")).seekTo(1400) }
            await("actual green Composition TextureView frame") { main { textureColor(texture, Color.GREEN) } }
            onMain {
                editor.trimSelected(250000, 1750000)
                editor.splitSelected(1000000); editor.moveSelected(-1); editor.setSelectedSpeed(2f); editor.rotateSelected()
                val snapshot = editor.project.clips
                editor.undo(); editor.redo(); assertEquals(snapshot, editor.project.clips)
            }
            await("updated edit preview ready") { main { field<CompositionPlayer?>(editor, "previewPlayer")?.playbackState == Player.STATE_READY } }
            onMain { requireNotNull(field<CompositionPlayer?>(editor, "previewPlayer")).seekTo(100) }
            await("edited timeline begins with its real green frame") { main { textureColor(texture, Color.GREEN) } }
            onMain { invoke(activity, "minimizeWindow", windowId) }
            await("background editor releases decoder") { main { field<CompositionPlayer?>(editor, "previewPlayer") == null } }
            await("video window finishes minimizing") { main { field<Map<Int, View>>(activity, "columnViews").getValue(windowId).visibility == View.GONE } }
            onMain {
                if (!AppMotion.reducedMotion(activity)) {
                    val frame = field<Map<Int, View>>(activity, "columnViews").getValue(windowId)
                    val preview = ImageView(activity)
                    assertTrue("Minimized video must publish its real frame", NiriWindowMotion.bindMinimizedPreview(frame, preview))
                    val bitmap = (preview.drawable as BitmapDrawable).bitmap
                    assertTrue("Video preview exceeds its bounded capture size", maxOf(bitmap.width, bitmap.height) <= 640)
                    val windowAt = IntArray(2).also(frame::getLocationInWindow)
                    val textureAt = IntArray(2).also(texture::getLocationInWindow)
                    val x = ((textureAt[0] - windowAt[0] + texture.width / 2f) * bitmap.width / frame.width).toInt()
                    val y = ((textureAt[1] - windowAt[1] + texture.height / 2f) * bitmap.height / frame.height).toInt()
                    assertTrue("Minimized video lost its green TextureView pixels", closeColor(Color.GREEN, bitmap.getPixel(x, y)))
                    NiriWindowMotion.unbindPreview(preview)
                }
            }
            onMain {
                activity.javaClass.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType!!, android.graphics.RectF::class.java)
                    .apply { isAccessible = true }.invoke(activity, windowId, null)
            }
            await("editor restore real preview") { main { field<CompositionPlayer?>(editor, "previewPlayer")?.playbackState == Player.STATE_READY } }
            onMain { captureMediaPanel(editor, File(folder, "video-editor-window.png"), texture) }
            val destination = File(folder, "interactive-export.mp4")
            var exportedDuration = 0L
            onMain {
                exportedDuration = editor.project.durationUs
                editor.completeExport(Uri.fromFile(destination))
                val overlay = (0 until editor.childCount).map(editor::getChildAt).filterIsInstance<VideoExportOverlay>().single()
                if (overlay.visibility == View.VISIBLE) {
                    overlay.findViewById<View>(R.id.exportScreen).performClick()
                    assertTrue(editor.isExporting)
                    assertTrue(field<View>(editor, "status").performClick())
                    assertEquals(View.VISIBLE, overlay.visibility)
                    overlay.findViewById<View>(R.id.exportScreen).performClick()
                }
                editor.setSelectedSpeed(1.5f)
            }
            await("actual edited MP4 export") { main { !editor.isExporting } }
            val exportStatus = onMainText { field<android.widget.TextView>(editor, "status").text.toString() }
            assertTrue("real export failed: $exportStatus", destination.length() > 1000)
            val output = VideoExportEngine.inspect(destination)
            assertTrue(output.audioSamples > 0 && output.videoSamples > 0)
            assertTrue(abs(output.durationUs - exportedDuration) < 150000)
            onMain {
                assertTrue("new edits during export remain dirty", editor.hasUnsavedChanges)
                editor.undo()
                assertFalse("undo back to the exported snapshot must restore clean state", editor.hasUnsavedChanges)
                editor.redo()
                assertTrue(editor.hasUnsavedChanges)
                invoke(activity, "removeColumn", windowId)
            }
            onMain {
                val windows = field<Map<Int, View>>(activity, "columnViews")
                requireNotNull(button(windows.values.last(), activity.getString(R.string.video_editor_discard))).performClick()
            }
            await("video editor disposed") { main { !panels(activity).containsKey(windowId) } }
            onMain { assertNull(field<CompositionPlayer?>(editor, "previewPlayer")); assertNull(field<android.view.Surface?>(editor, "previewSurface")) }
        }
    }

    private fun export(project: VideoEditorProject, file: File): VideoExportResult {
        val latch = CountDownLatch(1); var result: Result<VideoExportResult>? = null
        VideoExportEngine.export(context, project, Uri.fromFile(file)) { result = it; latch.countDown() }
        assertTrue("MP4 export timed out", latch.await(60, TimeUnit.SECONDS))
        return requireNotNull(result).getOrThrow()
    }
    private fun assertFrame(file: File, time: Long, expected: Int) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            val bitmap = requireNotNull(retriever.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST))
            try { assertTrue("MP4 frame at $time must reflect timeline order", closeColor(expected, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))) }
            finally { bitmap.recycle() }
        } finally { retriever.release() }
    }
    private fun textureColor(texture: TextureView, expected: Int): Boolean {
        val bitmap = texture.bitmap ?: return false
        return try { closeColor(expected, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)) } finally { bitmap.recycle() }
    }
    private fun closeColor(expected: Int, actual: Int) = abs(Color.red(expected) - Color.red(actual)) < 35 &&
        abs(Color.green(expected) - Color.green(actual)) < 35 && abs(Color.blue(expected) - Color.blue(actual)) < 35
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
    private fun onMainText(read: () -> String): String { var text = ""; onMain { text = read() }; return text }
    private fun main(check: () -> Boolean): Boolean { var result = false; onMain { result = check() }; return result }
    private fun await(label: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30000
        while (SystemClock.uptimeMillis() < deadline) { if (check()) return; SystemClock.sleep(50) }
        fail("Timed out: $label")
    }
}
