package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.SystemClock
import android.view.MotionEvent
import androidx.media3.ui.DefaultTimeBar
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.BuiltinMediaPanel
import io.github.androiddesktop.media.NativeImageViewerPanel
import io.github.androiddesktop.media.NativeMediaPlayerPanel
import io.github.androiddesktop.media.NativeTextEditorPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sin

/**
 * End-to-end instrumentation for actual MainActivity managed media windows.
 *
 * Fixtures are private to the target application. Playback uses the real Android MediaCodec,
 * MediaMuxer and Media3 pipeline; bitmap decoding, saving and close dialogs run in their
 * production panels. The tiny AVC fixture uses the MediaCodec surface/EGL pattern from
  * Android's public Grafika EncodeAndMux sample (Apache-2.0):
 * https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/EncodeAndMuxActivity.java
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class BuiltinMediaTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder: File
        get() = File(instrumentation.targetContext.filesDir, "builtin-media-verification").apply {
            mkdirs()
        }

    @Test
    fun naturalImageWindowAndExternalTools() = naturalWindowAndExternalTools(BuiltinMediaKind.Image)

    @Test
    fun naturalVideoWindowAndExternalTools() = naturalWindowAndExternalTools(BuiltinMediaKind.Video)

    private fun naturalWindowAndExternalTools(kind: BuiltinMediaKind) {
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".fitkeys"))
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop))
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val completed = prefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        try {
            val source = if (kind == BuiltinMediaKind.Image) File(folder, "portrait.jpg").also(::createExifJpeg)
                else File(folder, "landscape.mp4").also(::createAvcMp4)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.run {
                    val opened = open(scenario, kind, source)
                    val bench = requireNotNull(opened.panel.workbench)
                    val aspect = if (kind == BuiltinMediaKind.Image) 2200f / 3200f else 320f / 240f
                    var lastGeometry = ""
                    await("natural $kind with right rail") { onMain {
                        val frame = managedWindows(opened.activity).getValue(opened.windowId)
                        val rail = bench.outsideTools
                        val preview = field<View>(opened.panel, if (kind == BuiltinMediaKind.Image) "canvasView" else "playerView")
                        val geometry = "$kind ratio=${bench.aspect} frame=${frame.x}+${frame.width}x${frame.height} preview=${preview.width}x${preview.height} rail=${rail.isShown} ${rail.x}+${rail.width} inset=${bench.railInset}"
                        if (lastGeometry != geometry) {
                            android.util.Log.i("MediaFitTest", geometry)
                            lastGeometry = geometry
                        }
                        rail.isShown && rail.width > 0 && rail.x >= frame.x + frame.width &&
                            rail.x + rail.width <= (rail.parent as View).width &&
                            preview.height > 0 && kotlin.math.abs(preview.width - aspect * preview.height) <= 2f
                    } }
                    onMainAction {
                        (opened.panel as BuiltinDisplayTarget).applyBuiltinMode(DesktopDisplayMode.Android)
                        bench.showTools(true)
                    }
                    await("separate mobile $kind controls") { onMain {
                        val bar = field<View>(bench, "barHost")
                        !bench.outsideTools.isShown && bar.isShown && bar.height > 0
                    } }
                }
            }
        } finally {
            store.save(original)
            prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, completed).apply()
        }
    }

    @Test
    fun previewChromeFollowsToolsAndWindowStyle() {
        val image = File(folder, "preview.jpg").also(::createExifJpeg)
        val video = File(folder, "preview.mp4").also(::createAvcMp4)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for ((kind, source) in listOf(BuiltinMediaKind.Image to image, BuiltinMediaKind.Video to video)) {
                val opened = open(scenario, kind, source)
                onMainAction {
                    val frame = managedWindows(opened.activity).getValue(opened.windowId) as BorderlessDesktopWindow
                    frame.setMobileFullscreenMode(false)
                    frame.setWindowChrome(DesktopWindowChromeStyle.TitleBar, 44)
                    val bar = field<View>(frame, "titleBar")
                    val handle = field<View>(frame, "handle")
                    val preview = field<View>(opened.panel, if (kind == BuiltinMediaKind.Image) "canvasView" else "playerView")
                    assertEquals(View.GONE, bar.visibility)
                    assertEquals(View.GONE, handle.visibility)
                    assertEquals(0, frame.contentTopInsetPx())
                    preview.performClick()
                    assertEquals(View.VISIBLE, bar.visibility)
                    assertTrue(frame.contentTopInsetPx() > 0)
                    assertTrue(field<android.widget.ImageView>(frame, "titleIcon").drawable != null)
                    assertTrue(field<android.widget.TextView>(frame, "titleLabel").text.length > source.name.length)
                    frame.setWindowChrome(DesktopWindowChromeStyle.Handle, 44)
                    frame.setFullscreenState(true)
                    assertEquals(View.VISIBLE, handle.visibility)
                    assertEquals(View.GONE, bar.visibility)
                    assertEquals(0, frame.contentTopInsetPx())
                    frame.setFullscreenState(false)
                    frame.setWindowChrome(DesktopWindowChromeStyle.TitleBar, 44)
                    assertEquals(View.GONE, handle.visibility)
                    assertEquals(View.VISIBLE, bar.visibility)
                    preview.performClick()
                    assertEquals(View.GONE, bar.visibility)
                    assertEquals(0, frame.contentTopInsetPx())
                }
            }
        }
    }

    @Test
    fun compactTextWindowKeepsAnEditableLineAndFindWorks() {
        val input = File(folder, "compact-text.txt").apply { writeText("第一行\n要查找的内容") }
        lateinit var panel: NativeTextEditorPanel
        withMigrationWindow { scenario ->
            scenario.onActivity { activity ->
                panel = NativeTextEditorPanel(activity, activity, Uri.fromFile(input), input.name)
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                val density = activity.resources.displayMetrics.density
                activity.addContentView(panel, ViewGroup.LayoutParams((640 * density).toInt(), (300 * density).toInt()))
            }
            val editor = field<TextInputEditText>(panel, "editor")
            val bar = field<com.google.android.material.appbar.MaterialToolbar>(panel, "topBar")
            val density = panel.resources.displayMetrics.density
            await("text loaded and laid out") {
                onMain { editor.isEnabled && editor.height > 0 && !panel.isLayoutRequested && editor.text.toString().contains("要查找") }
            }
            onMainAction {
                assertEquals(input.name, bar.title)
                assertEquals((64 * density).toInt(), bar.height)
                captureMediaPanel(panel, File(panel.context.filesDir, "text-desktop.png"))
                panel.applyBuiltinMode(DesktopDisplayMode.Android)
            }
            val actions = field<View>(panel, "actionStrip")
            await("bottom editing actions") {
                onMain { !panel.isLayoutRequested && actions.top >= editor.bottom && actions.bottom == panel.height }
            }
            onMainAction {
                assertEquals(input.name, bar.title)
                captureMediaPanel(panel, File(panel.context.filesDir, "text-phone.png"))
                panel.layoutParams = panel.layoutParams.apply {
                    width = (320 * density).toInt()
                    height = (160 * density).toInt()
                }
            }
            await("compact phone toolbar") {
                onMain { !panel.isLayoutRequested && bar.height == (48 * density).toInt() }
            }
            onMainAction {
                assertTrue(editor.height >= editor.lineHeight + editor.paddingTop + editor.paddingBottom)
                editor.text!!.append("！")
                editor.setSelection(1)
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
            }
            await("compact desktop toolbar") { onMain { !panel.isLayoutRequested && actions.parent === bar } }
            onMainAction {
                assertEquals(1, editor.selectionStart)
                assertTrue(editor.text.toString().endsWith("！") && panel.hasUnsavedChanges)
            }
            onMainAction {
                assertTrue(bar.title.isNullOrEmpty())
                assertEquals(input.name, bar.contentDescription)
                assertTrue("compact window must show a complete text line",
                    editor.height >= editor.lineHeight + editor.paddingTop + editor.paddingBottom)
                assertTrue(field<MaterialButton>(panel, "findButton").performClick())
                field<TextInputEditText>(panel, "searchInput").setText("要查找")
                val searchPanel = field<View>(panel, "searchPanel")
                clickButton(searchPanel, panel.context.getString(R.string.media_text_find_next))
                assertEquals("要查找", editor.text!!.subSequence(editor.selectionStart, editor.selectionEnd).toString())
                assertTrue(panel.hasUnsavedChanges)
                panel.dispose()
            }
        }
    }

    @Test
    fun importedTextRequiresSaveAsAndCancelKeepsDraft() {
        val original = File(folder, "imported-text.txt").apply { writeText("原文件") }
        val copy = File(folder, "imported-text-copy.txt").apply { delete() }
        var requested = 0
        var closed = false
        lateinit var panel: NativeTextEditorPanel
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                panel = NativeTextEditorPanel(activity, activity, Uri.fromFile(original), original.name) { _, _ -> requested++ }
                activity.addContentView(panel, ViewGroup.LayoutParams(-1, -1))
                panel.requireSaveAs()
            }
            val editor = field<TextInputEditText>(panel, "editor")
            await("imported text loaded") { onMain { editor.isEnabled && editor.text.toString() == "原文件" } }
            onMainAction {
                editor.text!!.append(" 草稿")
                panel.save { closed = true }
                assertEquals(1, requested)
                panel.cancelSaveAs()
                assertFalse(closed)
                assertTrue(panel.hasUnsavedChanges)
                panel.save { closed = true }
                assertEquals(2, requested)
                panel.completeSaveAs(Uri.fromFile(copy))
            }
            await("copy saved after retry") { copy.isFile && copy.readText() == "原文件 草稿" && onMain { closed } }
            assertEquals("原文件", original.readText())
            onMainAction { panel.dispose() }
        }
    }

    @Test
    fun utf8EmojiTextFindReplaceSaveAsAndManagedDirtyClose() {
        val input = File(folder, "emoji-note.txt")
        val savedCopy = File(folder, "emoji-note-saved-as.txt")
        val original = "首行 🐱\n第二行 Ω 🐱"
        val addition = "\n新增一行 🚀 🐱"
        val expected = (original + addition).replace("🐱", "🐯")
        input.writeText(original, Charsets.UTF_8)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val opened = open(scenario, BuiltinMediaKind.Text, input)
            val panel = opened.panel as NativeTextEditorPanel
            val editor = field<TextInputEditText>(panel, "editor")
            val search = field<TextInputEditText>(panel, "searchInput")
            val replacement = field<TextInputEditText>(panel, "replaceInput")

            await("UTF-8 text loaded") {
                onMain { editor.isEnabled && editor.text.toString() == original }
            }
            onMainAction {
                editor.setSelection(editor.length())
                editor.text!!.append(addition)
                assertTrue(panel.hasUnsavedChanges)

                field<MaterialButton>(panel, "replaceButton").performClick()
                search.setText("🐱")
                replacement.setText("🐯")
                clickButton(panel, opened.activity.getString(R.string.media_text_find_next))
                assertEquals("🐱", editor.text!!.subSequence(editor.selectionStart, editor.selectionEnd).toString())
                clickButton(panel, opened.activity.getString(R.string.media_text_replace_one))
                clickButton(panel, opened.activity.getString(R.string.media_text_replace_all))
            }
            await("find and replace completed") {
                onMain { editor.text.toString() == expected && panel.hasUnsavedChanges }
            }
            onMainAction { field<MaterialButton>(panel, "saveButton").performClick() }
            await("original UTF-8 bytes persisted") {
                input.readText(Charsets.UTF_8) == expected && onMain { !panel.hasUnsavedChanges }
            }

            onMainAction { panel.completeSaveAs(Uri.fromFile(savedCopy)) }
            await("Save As switched to a durable destination") {
                savedCopy.exists() && savedCopy.readText(Charsets.UTF_8) == expected &&
                    onMain { !panel.hasUnsavedChanges }
            }
            assertEquals("Save As must preserve the original", expected, input.readText(Charsets.UTF_8))

            var originalWindowCount = 0
            onMainAction {
                editor.text!!.append("\n未保存草稿 🐾")
                assertTrue(panel.hasUnsavedChanges)
                originalWindowCount = managedWindows(opened.activity).size
                requestWindowClose(opened.activity, opened.windowId)
            }
            await("managed dirty-close dialog") {
                onMain {
                    managedWindows(opened.activity).size > originalWindowCount &&
                        findButton(managedWindows(opened.activity).values.last(),
                            opened.activity.getString(R.string.media_text_close_cancel)) != null
                }
            }
            onMainAction {
                clickButton(
                    managedWindows(opened.activity).values.last(),
                    opened.activity.getString(R.string.media_text_close_cancel),
                )
            }
            await("cancel preserves the managed editor") {
                onMain {
                    managedWindows(opened.activity).size == originalWindowCount &&
                        mediaPanels(opened.activity).containsKey(opened.windowId) &&
                        panel.hasUnsavedChanges
                }
            }

            onMainAction { requestWindowClose(opened.activity, opened.windowId) }
            await("second dirty-close dialog") {
                onMain {
                    managedWindows(opened.activity).size > originalWindowCount &&
                        findButton(managedWindows(opened.activity).values.last(),
                            opened.activity.getString(R.string.media_text_close_save)) != null
                }
            }
            onMainAction {
                clickButton(
                    managedWindows(opened.activity).values.last(),
                    opened.activity.getString(R.string.media_text_close_save),
                )
            }
            await("close Save persists draft and releases window") {
                savedCopy.readText(Charsets.UTF_8) == expected + "\n未保存草稿 🐾" &&
                    onMain { !mediaPanels(opened.activity).containsKey(opened.windowId) }
            }

            // Discard is also a real managed close path; it must not re-open the dirty prompt.
            val discard = open(scenario, BuiltinMediaKind.Text, savedCopy)
            val discardPanel = discard.panel as NativeTextEditorPanel
            val discardEditor = field<TextInputEditText>(discardPanel, "editor")
            await("reopened saved document") { onMain { discardEditor.isEnabled } }
            onMainAction {
                discardEditor.text!!.append("\n应被放弃的修改")
                assertTrue(discardPanel.hasUnsavedChanges)
                requestWindowClose(discard.activity, discard.windowId)
            }
            await("discard confirmation available") {
                onMain {
                    findButton(managedWindows(discard.activity).values.last(),
                        discard.activity.getString(R.string.media_text_close_discard)) != null
                }
            }
            onMainAction {
                clickButton(
                    managedWindows(discard.activity).values.last(),
                    discard.activity.getString(R.string.media_text_close_discard),
                )
            }
            await("discard closes managed dirty document") {
                onMain { !mediaPanels(discard.activity).containsKey(discard.windowId) }
            }
            assertEquals(expected + "\n未保存草稿 🐾", savedCopy.readText(Charsets.UTF_8))
        }
    }

    @Test
    fun largeExifImageSamplesGesturesMinimizesRestoresAndRecycles() {
        val imageFile = File(folder, "rotated-large.jpg")
        createExifJpeg(imageFile)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val opened = open(scenario, BuiltinMediaKind.Image, imageFile)
            val panel = opened.panel as NativeImageViewerPanel
            val surface = field<View>(panel, "canvasView")

            await("asynchronous image decoded and measured") {
                onMain { field<Bitmap?>(surface, "image") != null && surface.width > 0 && surface.height > 0 }
            }

            lateinit var decoded: Bitmap
            onMainAction {
                decoded = requireNotNull(field<Bitmap?>(surface, "image"))
                assertTrue("source 3200 wide must be sampled", decoded.width < 3200)
                assertTrue("source 2200 high must be sampled", decoded.height < 2200)
                assertEquals(90, field<Int>(surface, "rotationExif"))

                // Exercise the actual draw matrix: EXIF rotation must turn the X axis vertical.
                val proof = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                try {
                    surface.draw(Canvas(proof))
                    val vector = floatArrayOf(100f, 0f)
                    field<Matrix>(surface, "bitmapToView").mapVectors(vector)
                    assertTrue("EXIF transform must rotate horizontal pixels", abs(vector[1]) > abs(vector[0]) * 5f)
                } finally {
                    proof.recycle()
                }

                clickButton(panel, opened.activity.getString(R.string.media_image_zoom_in))
                clickButton(panel, opened.activity.getString(R.string.media_image_zoom_in))
                assertTrue("zoom action must change continuous transform", field<Float>(surface, "zoom") > 1.5f)
                dragOnSurface(surface)
                assertTrue(
                    "drag must update pan",
                    abs(field<Float>(surface, "panX")) + abs(field<Float>(surface, "panY")) > 0f,
                )
                clickButton(panel, opened.activity.getString(R.string.media_image_rotate_right))
                assertEquals(1, field<Int>(surface, "rotationUser"))
                minimize(opened.activity, opened.windowId)
            }
            await("image fully minimized") {
                onMain { managedWindows(opened.activity)[opened.windowId]?.visibility == View.GONE }
            }
            assertFalse("minimize keeps decoded bitmap reusable", decoded.isRecycled)
            onMainAction { restore(opened.activity, opened.windowId) }
            await("image remains decoded after foreground restore") {
                onMain {
                    !decoded.isRecycled && field<Bitmap?>(surface, "image") === decoded &&
                        panel.parent != null
                }
            }
            onMainAction { requestWindowClose(opened.activity, opened.windowId) }
            onMainAction {
                clickButton(managedWindows(opened.activity).values.last(), opened.activity.getString(R.string.image_editor_discard))
            }
            await("image window disposed") {
                onMain { !mediaPanels(opened.activity).containsKey(opened.windowId) }
            }
            assertTrue("dispose must recycle the decoded bitmap", decoded.isRecycled)
            onMainAction { assertNull(field<Bitmap?>(surface, "image")) }
        }
    }

    private fun verifyTimeBar(panel: NativeMediaPlayerPanel, player: ExoPlayer) {
        val bar = field<DefaultTimeBar>(panel, "timeBar")
        val reference = DefaultTimeBar(panel.context).apply {
            setPlayedColor(Material3Tokens.Primary)
            setScrubberColor(Material3Tokens.Primary)
            setBufferedColor(Material3Tokens.Outline)
            setUnplayedColor(Material3Tokens.SurfaceContainerHighest)
            measure(View.MeasureSpec.makeMeasureSpec(bar.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(bar.height, View.MeasureSpec.EXACTLY))
            layout(0, 0, bar.width, bar.height)
        }
        val duration = player.duration
        val buffered = player.bufferedPosition
        val position = player.currentPosition
        assertTrue("media duration", duration > 0)
        fun draw(view: DefaultTimeBar): Bitmap {
            view.setDuration(duration)
            view.setBufferedPosition(buffered)
            view.setPosition(position)
            return Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        assertTrue("Media3 time bar pixels", draw(bar).sameAs(draw(reference)))
        val now = SystemClock.uptimeMillis()
        fun touch(action: Int, fraction: Float) {
            val event = MotionEvent.obtain(now, now, action, bar.width * fraction, bar.height / 2f, 0)
            assertTrue(bar.dispatchTouchEvent(event))
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, .25f)
        touch(MotionEvent.ACTION_MOVE, .5f)
        touch(MotionEvent.ACTION_UP, .5f)
        assertTrue("drag to midpoint", kotlin.math.abs(player.currentPosition - duration / 2) < 100L)
    }

    @Test
    fun generatedPcmWavReallyPlaysPausesRestoresAndReleases() {
        val waveFile = File(folder, "tone-440hz.wav")
        createWav(waveFile)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val opened = open(scenario, BuiltinMediaKind.Audio, waveFile)
            val panel = opened.panel as NativeMediaPlayerPanel
            val player = field<ExoPlayer>(panel, "player")
            val playerView = field<PlayerView>(panel, "playerView")
            onMainAction {
                field<MaterialButton>(panel, "repeatButton").performClick()
                assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
            }
            await("WAV decoded by Media3 to READY") {
                onMain { player.playbackState == Player.STATE_READY && player.playerError == null }
            }
            await("WAV audio clock running") { onMain { player.isPlaying } }
            await("audio time bar") { onMain { field<DefaultTimeBar>(panel, "timeBar").isEnabled } }
            onMainAction {
                verifyTimeBar(panel, player)
                field<MaterialButton>(panel, "muteButton").performClick()
                assertEquals(0f, player.volume, 0.001f)
                field<MaterialButton>(panel, "muteButton").performClick()
                assertTrue(player.volume > 0f)
                minimize(opened.activity, opened.windowId)
            }
            await("minimized WAV pauses") {
                onMain {
                    !player.isPlaying &&
                        managedWindows(opened.activity)[opened.windowId]?.visibility == View.GONE
                }
            }
            onMainAction { restore(opened.activity, opened.windowId) }
            await("restored WAV plays again") { onMain { player.isPlaying } }
            onMainAction { requestWindowClose(opened.activity, opened.windowId) }
            await("WAV window and player released") {
                onMain {
                    !mediaPanels(opened.activity).containsKey(opened.windowId) &&
                        playerView.player == null && panel.childCount == 0
                }
            }
        }
    }

    @Test
    fun bundledMp3DecodesAdvancesPausesAndReleases() {
        val file = File(folder, "fixture-tone.mp3")
        instrumentation.context.assets.open("builtin-media/fixture.mp3").use { input -> file.outputStream().use(input::copyTo) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val opened = open(scenario, BuiltinMediaKind.Audio, file)
            val panel = opened.panel as NativeMediaPlayerPanel
            val player = field<ExoPlayer>(panel, "player")
            val playerView = field<PlayerView>(panel, "playerView")
            onMainAction { field<MaterialButton>(panel, "repeatButton").performClick() }
            await("MP3 decoded and clock advancing") {
                onMain { player.playbackState == Player.STATE_READY && player.playerError == null && player.isPlaying && player.currentPosition > 100 }
            }
            onMainAction { minimize(opened.activity, opened.windowId) }
            await("MP3 paused in background") { onMain { !player.isPlaying } }
            onMainAction { restore(opened.activity, opened.windowId) }
            await("MP3 restored") { onMain { player.isPlaying } }
            onMainAction { requestWindowClose(opened.activity, opened.windowId) }
            await("MP3 released") { onMain { !mediaPanels(opened.activity).containsKey(opened.windowId) && playerView.player == null } }
            android.util.Log.i("AndroiddesktopBuiltinMediaTest", "BUILTIN_MP3_OK decoded=true clock=true restored=true released=true")
        }
    }

    @Test
    fun runtimeEncodedAvcMp4RendersFirstFrameAndReleases() {
        val videoFile = File(folder, "encoded-avc.mp4")
        createAvcMp4(videoFile)
        assertTrue("MediaMuxer must produce an actual MP4 file", videoFile.length() > 1024L)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val renderedFirstFrame = CountDownLatch(1)
            val opened = open(scenario, BuiltinMediaKind.Video, videoFile) { panel ->
                field<ExoPlayer>(panel, "player").addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        renderedFirstFrame.countDown()
                    }
                })
            }
            val panel = opened.panel as NativeMediaPlayerPanel
            val player = field<ExoPlayer>(panel, "player")
            val playerView = field<PlayerView>(panel, "playerView")
            onMainAction { field<MaterialButton>(panel, "repeatButton").performClick() }
            await("generated AVC prepared by Media3") {
                onMain { player.playbackState == Player.STATE_READY && player.playerError == null }
            }
            assertTrue("Media3 must render a decoded video frame", renderedFirstFrame.await(30, TimeUnit.SECONDS))
            await("video clock running") { onMain { player.isPlaying } }
            await("video time bar") { onMain { field<DefaultTimeBar>(panel, "timeBar").isEnabled } }
            onMainAction { verifyTimeBar(panel, player) }
            File(folder, "video-window.png").outputStream().use { output ->
                requireNotNull(instrumentation.uiAutomation.takeScreenshot()).let { bitmap -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); bitmap.recycle() }
            }
            val runId = InstrumentationRegistry.getArguments().getString("mediaRunId") ?: "manual"
            android.util.Log.i("AndroiddesktopBuiltinMediaTest", "BUILTIN_VIDEO_VISIBLE run=$runId")
            val hold = InstrumentationRegistry.getArguments().getString("mediaHoldMs")?.toLong() ?: 0L
            if (hold > 0) SystemClock.sleep(hold)

            // The production PlayerView uses a TextureView to respect managed-window Z order.
            lateinit var screen: Bitmap
            onMainAction {
                val texture = playerView.videoSurfaceView as TextureView
                assertTrue(texture.isAvailable)
                screen = requireNotNull(texture.bitmap)
            }
            try {
                val pixel = screen.getPixel(screen.width / 2, screen.height / 2)
                assertTrue(
                    "real encoded video pixels must be visible, not a blank surface",
                    Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 70,
                )
            } finally {
                screen.recycle()
            }

            onMainAction { minimize(opened.activity, opened.windowId) }
            await("minimized MP4 pauses") {
                onMain {
                    !player.isPlaying &&
                        managedWindows(opened.activity)[opened.windowId]?.visibility == View.GONE
                }
            }
            onMainAction { restore(opened.activity, opened.windowId) }
            await("restored MP4 resumes") { onMain { player.isPlaying } }
            onMainAction { requestWindowClose(opened.activity, opened.windowId) }
            await("MP4 player disposed with managed window") {
                onMain {
                    !mediaPanels(opened.activity).containsKey(opened.windowId) &&
                        playerView.player == null && panel.childCount == 0
                }
            }
        }
    }

    private data class Opened(val activity: MainActivity, val windowId: Int, val panel: BuiltinMediaPanel)

    private fun open(
        scenario: ActivityScenario<MainActivity>,
        kind: BuiltinMediaKind,
        source: File,
        onCreated: (BuiltinMediaPanel) -> Unit = {},
    ): Opened {
        lateinit var opened: Opened
        scenario.onActivity { activity ->
            val existing = mediaPanels(activity).keys.toSet()
            activity.openBuiltinMedia(kind, Uri.fromFile(source), source.name)
            val created = mediaPanels(activity).entries.single { it.key !in existing }
            opened = Opened(activity, created.key, created.value)
            assertTrue("media panel must be attached to a real window", opened.panel.parent != null)
            assertTrue("managed chrome must own the media window", managedWindows(activity).containsKey(created.key))
            onCreated(opened.panel)
        }
        return opened
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T

    private fun mediaPanels(activity: MainActivity): Map<Int, BuiltinMediaPanel> = field(activity, "mediaPanels")

    private fun managedWindows(activity: MainActivity): Map<Int, View> = field(activity, "columnViews")

    private fun invokeWindowAction(activity: MainActivity, name: String, id: Int) {
        activity.javaClass.getDeclaredMethod(name, Int::class.javaPrimitiveType!!).apply {
            isAccessible = true
        }.invoke(activity, id)
    }

    private fun requestWindowClose(activity: MainActivity, id: Int) =
        invokeWindowAction(activity, "removeColumn", id)

    private fun minimize(activity: MainActivity, id: Int) =
        invokeWindowAction(activity, "minimizeWindow", id)

    private fun restore(activity: MainActivity, id: Int) {
        activity.javaClass.getDeclaredMethod(
            "focusColumn", Int::class.javaPrimitiveType!!, RectF::class.java,
        ).apply { isAccessible = true }.invoke(activity, id, null)
    }

    private fun clickButton(root: View, label: String) {
        val button = findButton(root, label)
        assertNotNull("missing Material action: " + label, button)
        assertTrue("Material action did not click: " + label, requireNotNull(button).performClick())
    }

    private fun findButton(root: View, label: String): MaterialButton? {
        if (root is MaterialButton && (root.text.toString() == label || root.contentDescription?.toString() == label)) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findButton(root.getChildAt(index), label)?.let { return it }
            }
        }
        return null
    }

    private fun dragOnSurface(surface: View) {
        val down = SystemClock.uptimeMillis()
        val centerX = surface.width / 2f
        val centerY = surface.height / 2f
        for ((action, offsetX, offsetY, delta) in listOf(
            listOf(MotionEvent.ACTION_DOWN, 0, 0, 0),
            listOf(MotionEvent.ACTION_MOVE, 30, 45, 32),
            listOf(MotionEvent.ACTION_MOVE, 65, 92, 64),
            listOf(MotionEvent.ACTION_UP, 65, 92, 96),
        )) {
            val event = MotionEvent.obtain(
                down, down + delta, action, centerX + offsetX, centerY + offsetY, 0,
            )
            try {
                surface.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }

    private fun onMainAction(action: () -> Unit) {
        instrumentation.runOnMainSync { action() }
    }

    private fun onMain(check: () -> Boolean): Boolean {
        var result = false
        instrumentation.runOnMainSync { result = check() }
        return result
    }

    private fun await(stage: String, timeoutMs: Long = 30_000L, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for " + stage)
    }

    private fun createExifJpeg(file: File) {
        val bitmap = Bitmap.createBitmap(3200, 2200, Bitmap.Config.RGB_565)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(37, 107, 183))
            canvas.drawRect(0f, 0f, 800f, 550f, Paint().apply { color = Color.YELLOW })
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 83, it)) }
        } finally {
            bitmap.recycle()
        }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
    }

    private fun createWav(file: File) {
        val sampleRate = 22_050
        val samples = sampleRate * 2
        val pcmBytes = samples * 2
        DataOutputStream(file.outputStream().buffered()).use { output ->
            output.write("RIFF".toByteArray(Charsets.US_ASCII))
            output.le32(36 + pcmBytes)
            output.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            output.le32(16)
            output.le16(1)
            output.le16(1)
            output.le32(sampleRate)
            output.le32(sampleRate * 2)
            output.le16(2)
            output.le16(16)
            output.write("data".toByteArray(Charsets.US_ASCII))
            output.le32(pcmBytes)
            for (index in 0 until samples) {
                val phase = 2.0 * Math.PI * 440.0 * index / sampleRate
                output.le16((sin(phase) * 9000).toInt())
            }
        }
    }

    private fun DataOutputStream.le16(value: Int) {
        writeByte(value and 255)
        writeByte(value ushr 8 and 255)
    }

    private fun DataOutputStream.le32(value: Int) {
        writeByte(value and 255)
        writeByte(value ushr 8 and 255)
        writeByte(value ushr 16 and 255)
        writeByte(value ushr 24 and 255)
    }

    private fun createAvcMp4(file: File) {
        val width = 320
        val height = 240
        val framesPerSecond = 15
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 360_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, framesPerSecond)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = encoder.createInputSurface()
        encoder.start()
        try {
            EglCodecSurface(input).use { egl ->
                val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                var started = false
                var track = -1
                val info = MediaCodec.BufferInfo()

                fun drain(waitForEnd: Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 20_000L
                    while (true) {
                        val index = encoder.dequeueOutputBuffer(info, 10_000L)
                        when (index) {
                            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                assertFalse("encoder output format changed twice", started)
                                track = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                started = true
                            }
                            MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                if (!waitForEnd) return
                                assertTrue("AVC encoder did not signal EOS", SystemClock.uptimeMillis() < deadline)
                            }
                            else -> {
                                if (index < 0) continue
                                val end = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                                    assertTrue("muxer track must be initialized", started)
                                    val bytes = requireNotNull(encoder.getOutputBuffer(index))
                                    bytes.position(info.offset)
                                    bytes.limit(info.offset + info.size)
                                    muxer.writeSampleData(track, bytes, info)
                                }
                                encoder.releaseOutputBuffer(index, false)
                                if (end) return
                            }
                        }
                    }
                }

                try {
                    for (frame in 0 until 30) {
                        egl.drawFrame(width, height, frame, framesPerSecond)
                        drain(waitForEnd = false)
                    }
                    encoder.signalEndOfInputStream()
                    drain(waitForEnd = true)
                } finally {
                    if (started) muxer.stop()
                    muxer.release()
                }
            }
        } finally {
            encoder.stop()
            encoder.release()
        }
    }

    private class EglCodecSurface(private val input: Surface) : AutoCloseable {
        private val display: EGLDisplay
        private val context: EGLContext
        private val surface: EGLSurface

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY)
            val versions = IntArray(2)
            check(EGL14.eglInitialize(display, versions, 0, versions, 1))
            val recordableAndroid = 0x3142
            val attributes = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                recordableAndroid, 1,
                EGL14.EGL_NONE,
            )
            val configurations = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(
                display, attributes, 0, configurations, 0, 1, count, 0,
            ) && count[0] == 1)
            val config = requireNotNull(configurations[0])
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(context != EGL14.EGL_NO_CONTEXT)
            surface = EGL14.eglCreateWindowSurface(
                display, config, input, intArrayOf(EGL14.EGL_NONE), 0,
            )
            check(surface != EGL14.EGL_NO_SURFACE)
            check(EGL14.eglMakeCurrent(display, surface, surface, context))
        }

        fun drawFrame(width: Int, height: Int, frame: Int, frameRate: Int) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0.2f + (frame % 5) * 0.07f, 0.50f, 0.78f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val presentationNs = (frame + 1) * 1_000_000_000L / frameRate
            check(EGLExt.eglPresentationTimeANDROID(display, surface, presentationNs))
            check(EGL14.eglSwapBuffers(display, surface))
        }

        override fun close() {
            EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
            )
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
            input.release()
        }
    }
}
