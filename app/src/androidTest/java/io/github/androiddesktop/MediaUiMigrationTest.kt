package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.core.view.drawToBitmap
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.t8rin.imagetoolbox.core.domain.model.DomainAspectRatio
import io.github.androiddesktop.media.BuiltinMediaPanel
import io.github.androiddesktop.media.ImageEditorSurface
import io.github.androiddesktop.media.MediaWorkbench
import io.github.androiddesktop.media.MobileTransport
import io.github.androiddesktop.media.NativeImageViewerPanel
import io.github.androiddesktop.media.NativeMediaPlayerPanel
import io.github.androiddesktop.media.NativeVideoEditorPanel
import io.github.androiddesktop.media.VideoClip
import io.github.androiddesktop.media.VideoClipStrip
import io.github.androiddesktop.media.VideoOutputResolution
import io.github.androiddesktop.media.mediaDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Draw only this View subtree. A software Canvas does not include TextureView's buffer. */
internal fun captureMediaPanel(panel: View, file: File, texture: TextureView? = null) {
    val image = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(image)
        panel.draw(canvas)
        if (texture != null) {
            val pixels = requireNotNull(texture.bitmap)
            val origin = IntArray(2).also(panel::getLocationInWindow)
            val at = IntArray(2).also(texture::getLocationInWindow)
            // The texture and activity can use different logical display densities.
            // Use the view's actual pixel rectangle to avoid a second density scale.
            val bounds = Rect(0, 0, texture.width, texture.height)
            bounds.offset(at[0] - origin[0], at[1] - origin[1])
            canvas.drawBitmap(pixels, null, bounds, null)
            pixels.recycle()
        }
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        image.recycle()
    }
}

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class, ExperimentalApi::class)
class MediaUiMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder = File(instrumentation.targetContext.filesDir, "media-ui").apply { mkdirs() }

    @Test
    fun imageRatiosColorAndExportKeepPreview() {
        val source = File(folder, "海湾.png")
        sampleImage(source)
        var target = ""
        lateinit var dialog: DesktopMaterialDialogSpec
        val host = object : DesktopMaterialDialogHost {
            override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
                dialog = spec
                return DesktopMaterialDialogHandle()
            }
        }
        withMediaPanel(760, 420, { activity ->
            NativeImageViewerPanel(activity, host, Uri.fromFile(source), source.name) { _, name -> target = name }
        }) { panel ->
            val image = panel.findOne<ImageEditorSurface>()
            val bench = panel.findOne<MediaWorkbench>()
            main { image.performClick() }
            await("image decoded in side layout") {
                image.image != null && bench.orientation == LinearLayout.HORIZONTAL && image.width >= panel.mediaDp(360)
            }
            main {
                assertEquals(panel.mediaDp(56), image.left)
                assertEquals(panel.mediaDp(32), panel.button("裁剪").iconSize)
                assertTrue(image.pointerIcon == null)
                captureMediaPanel(panel, File(folder, "media_ui_image.png"))
                panel.click("裁剪")
                assertTrue("Pinta selection cursor", image.pointerIcon != null)
                val row = panel.button("16:9").parent as LinearLayout
                assertEquals(26, DomainAspectRatio.defaultList.size)
                assertEquals(DomainAspectRatio.defaultList.size, row.childCount)
                val expectedNames = DomainAspectRatio.defaultList.map { ratio ->
                    when (ratio) {
                        DomainAspectRatio.Free -> panel.context.getString(R.string.image_editor_free)
                        DomainAspectRatio.Original -> "原图"
                        is DomainAspectRatio.Custom -> "自定义"
                        is DomainAspectRatio.Numeric -> listOf(ratio.widthProportion, ratio.heightProportion)
                            .joinToString(":") { it.toString().removeSuffix(".0") }
                    }
                }
                val actualNames = List(row.childCount) { (row.getChildAt(it) as MaterialButton).text.toString() }
                assertEquals("ImageToolbox aspect labels in display order", expectedNames, actualNames)
                panel.click("原图")
                assertEquals(1.5f, requireNotNull(panel.editState.cropAspect), 0.001f)
                panel.click("自定义")
                val inputs = (dialog.content as ViewGroup).descendants.filterIsInstance<TextInputEditText>().toList()
                inputs[0].setText("7")
                inputs[1].setText("5")
                requireNotNull(dialog.positiveAction).onClick(DesktopMaterialDialogHandle())
                assertEquals(1.4f, requireNotNull(panel.editState.cropAspect), 0.001f)
                panel.click("16:9")
                assertTrue(image.cropMode)
                assertEquals(16f / 9f, requireNotNull(panel.editState.cropAspect), 0.001f)
            }
            await("selected aspect visible") {
                val choice = panel.button("16:9")
                val viewport = choice.parent.parent as View
                choice.visibleInPanel() && choice.left >= viewport.scrollX &&
                    choice.right <= viewport.scrollX + viewport.width
            }
            main {
                captureMediaPanel(panel, File(folder, "media_ui_crop.png"))
                panel.layoutParams = panel.size(320, 180)
                panel.click("调色")
            }
            val slider = panel.findOne<Slider>()
            await("color slider and preview share narrow window") {
                bench.orientation == LinearLayout.VERTICAL && !panel.isLayoutRequested &&
                    panel.width == panel.mediaDp(320) && image.height >= panel.mediaDp(72) && slider.visibleInPanel()
            }
            main {
                panel.click("对比度")
                assertEquals("对比度", slider.contentDescription.toString())
            }
            await("contrast slider visible") { slider.visibleInPanel() }
            main {
                slider.tapAt(0.75f)
                assertTrue(panel.editState.contrast > 1f)
                panel.click("撤销")
                assertEquals(1f, panel.editState.contrast, 0f)
                panel.click("重做")
                assertTrue(panel.editState.contrast > 1f)
                captureMediaPanel(panel, File(folder, "media_ui_color_small.png"))
                panel.click("输出")
                panel.click("JPEG")
                panel.click("2× 插值锐化")
                assertEquals(2, panel.editState.upscale)
                panel.click("导出副本")
                assertEquals("海湾-edited.jpg", target)
            }
        }
    }

    @Test
    fun videoTransportAndClipStripFollowWindow() {
        val source = File(folder, "测试片段.mp4")
        VideoEditorFixture.create(source)
        var target = ""
        withMediaPanel(560, 400, { activity ->
            NativeMediaPlayerPanel(activity, activity, Uri.fromFile(source), source.name, false,
                onPickExportTarget = { name, _ -> target = name })
        }) { panel ->
            val playerView = panel.findOne<PlayerView>()
            main { playerView.performClick() }
            val surface = playerView.videoSurfaceView as TextureView
            await("video prepared") {
                playerView.player?.playbackState == Player.STATE_READY && surface.isAvailable &&
                    panel.descendants.filterIsInstance<DefaultTimeBar>().single { it.isShown }.isEnabled
            }
            main {
                if (playerView.player?.playWhenReady == true) panel.click("暂停")
                assertTrue(playerView.player?.playWhenReady == false)
                panel.click(panel.context.getString(R.string.media_repeat_off))
                assertEquals(Player.REPEAT_MODE_ONE, playerView.player?.repeatMode)
                val volume = panel.findOne<Slider>()
                volume.tapAt(0.65f)
                assertTrue(volume.value > 0f && volume.value < 1f)
                assertEquals(volume.value, requireNotNull(playerView.player).volume, 0.001f)
                panel.click(panel.context.getString(R.string.media_mute))
                assertEquals(0f, requireNotNull(playerView.player).volume, 0f)
                captureMediaPanel(panel, File(folder, "media_ui_video.png"), surface)
                panel.click("剪辑视频")
            }
            val editor = panel.findOne<NativeVideoEditorPanel>()
            val bench = editor.findOne<MediaWorkbench>()
            val strip = editor.findOne<VideoClipStrip>()
            val texture = editor.findOne<TextureView>()
            val timeBar = editor.findOne<DefaultTimeBar>()
            await("composition and first frame") {
                editor.project.clips.size == 1 && texture.isAvailable && timeBar.isEnabled &&
                    strip.descendants.filterIsInstance<ImageView>().any { it.drawable is BitmapDrawable } &&
                    strip.framesReady(editor.project.clips, 0) &&
                    editor.playerReady()
            }
            main {
                panel.layoutParams = panel.size(760, 440)
            }
            await("desktop timeline below the preview and inspector") {
                bench.orientation == LinearLayout.HORIZONTAL && timeBar.width > 0 && !editor.isLayoutRequested
            }
            main {
                val stripAt = IntArray(2).also(strip::getLocationInWindow)
                val benchAt = IntArray(2).also(bench::getLocationInWindow)
                assertTrue(stripAt[1] >= benchAt[1] + bench.height)
                assertTrue(strip.width > editor.width / 2)
                val original = requireNotNull(editor.project.selected)
                val cutIn = requireNotNull(editor.findViewWithTag<android.widget.TextView>("cutInEdit"))
                val cutOut = requireNotNull(editor.findViewWithTag<android.widget.TextView>("cutOutEdit"))
                assertTrue(cutIn.width >= editor.mediaDp(80) && cutOut.width >= editor.mediaDp(80))
                val initialTime = cutIn.text.toString()
                editor.click("入点后移一帧")
                assertEquals(original.frameDurationUs, requireNotNull(editor.project.selected).startUs)
                assertTrue(cutIn.text.toString() != initialTime)
                editor.click("出点前移一帧")
                assertEquals(original.endUs - original.frameDurationUs, requireNotNull(editor.project.selected).endUs)
                editor.click("清除入点和出点")
                assertEquals(original, editor.project.selected)
            }
            await("source marks cleared", details = { editor.diagnostic(strip) }) {
                editor.playerReady() && strip.framesReady(editor.project.clips, 0) && !editor.isLayoutRequested
            }
            main {
                timeBar.tapAt(0.5f)
                editor.click("在播放头分割")
                assertEquals(2, editor.project.clips.size)
                editor.click("片段前移")
                assertEquals(editor.project.clips.first().id, editor.project.selectedClipId)
                editor.click("速度")
                editor.click("2×")
                assertEquals(2f, requireNotNull(editor.project.selected).speed, 0f)
                editor.click("画布")
                editor.click("720p")
                assertEquals(VideoOutputResolution.HD, editor.project.outputResolution)
                editor.click("修剪")
            }
            await("split frames decoded", details = { editor.diagnostic(strip) }) {
                strip.adapter?.itemCount == 2 && strip.findViewHolderForAdapterPosition(0) != null &&
                    strip.framesReady(editor.project.clips, 0) &&
                    editor.playerReady() && !strip.isAnimating && editor.button("修剪").isSelected
            }
            main {
                assertLibreCutsFrame(strip, 0, editor.project.clips.first())
                captureMediaPanel(editor, File(folder, "media_ui_edit.png"), texture)
                strip.scrollToPosition(1)
            }
            await("second clip available") {
                strip.findViewHolderForAdapterPosition(1) != null && strip.framesReady(editor.project.clips, 1)
            }
            main {
                assertLibreCutsFrame(strip, 1, editor.project.clips[1])
                val second = requireNotNull(strip.findViewHolderForAdapterPosition(1))
                assertTrue(second.itemView.performClick())
                assertEquals(editor.project.clips[1].id, editor.project.selectedClipId)
                editor.click("导出 MP4")
                assertEquals("测试片段-edited.mp4", target)
                panel.layoutParams = panel.size(320, 180)
            }
            await("short editor fills the resized texture with the selected clip", details = { editor.diagnostic(strip) }) {
                bench.orientation == LinearLayout.VERTICAL && texture.isAvailable && editor.playerReady() &&
                    strip.framesReady(editor.project.clips, 1) &&
                    texture.height > 0 && bench.getChildAt(0).height >= editor.mediaDp(72) &&
                    texture.showsRedClip()
            }
            main {
                captureMediaPanel(editor, File(folder, "media_ui_edit_small.png"), texture)
            }
        }
    }

    @Test
    fun imageMobileToolsKeepCropAcrossModes() {
        val source = File(folder, "手机海湾.png")
        sampleImage(source)
        withMediaPanel(760, 420, { activity ->
            NativeImageViewerPanel(activity, activity, Uri.fromFile(source), source.name) { _, _ -> }
        }) { panel ->
            val image = panel.findOne<ImageEditorSurface>()
            val bench = panel.findOne<MediaWorkbench>()
            main { image.performClick() }
            val nav = panel.findOne<BottomNavigationView>()
            await("desktop crop preview") {
                image.image != null && bench.orientation == LinearLayout.HORIZONTAL && !nav.isShown
            }
            main {
                panel.click("裁剪")
                panel.click("4:3")
                assertTrue(!panel.handleMobileBack())
                panel.applyBuiltinMode(DesktopDisplayMode.Android)
            }
            await("landscape phone keeps bottom crop controls") {
                panel.width == panel.mediaDp(760) && bench.orientation == LinearLayout.VERTICAL &&
                    nav.atBottomOf(panel) && panel.button("4:3").visibleInPanel()
            }
            main {
                assertTrue(image.cropMode)
                assertTrue("phone does not override pointer", image.pointerIcon == null)
                assertEquals(4f / 3f, requireNotNull(panel.editState.cropAspect), 0.001f)
                assertEquals("裁剪", requireNotNull(nav.menu.findItem(nav.selectedItemId)).title.toString())
                captureMediaPanel(panel, File(folder, "media_ui_image_phone.png"))
                assertTrue(panel.handleMobileBack())
                assertTrue(!image.cropMode && panel.hasUnsavedChanges)
                assertTrue(!panel.handleMobileBack())
                panel.layoutParams = panel.size(320, 400)
                nav.openTool("调色")
            }
            await("phone color controls") {
                panel.width == panel.mediaDp(320) && nav.atBottomOf(panel) &&
                    nav.menu.size() == 4 && (0 until nav.menu.size()).all { i ->
                        val item = nav.findViewById<View>(nav.menu.getItem(i).itemId)
                        val start = (item.parent as View).left + item.left
                        item.width > 0 && start >= 0 && start + item.width <= nav.width
                    } && panel.findOne<Slider>().visibleInPanel()
            }
            main {
                captureMediaPanel(panel, File(folder, "media_ui_color_phone.png"))
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
            }
            await("narrow desktop still has full tool strip") {
                panel.width == panel.mediaDp(320) && !nav.isShown && panel.button("调色").isShown &&
                    panel.button("调色").isSelected && !panel.isLayoutRequested
            }
            main {
                assertTrue(!panel.handleMobileBack())
                assertEquals(4f / 3f, requireNotNull(panel.editState.cropAspect), 0.001f)
                captureMediaPanel(panel, File(folder, "media_ui_color_desktop.png"))
            }
        }
    }

    @Test
    fun musicMobileTransportAndLayeredBack() {
        val source = File(folder, "音频示例.wav")
        val bytes = 8_000 * 2 * 8
        val wave = java.nio.ByteBuffer.allocate(44 + bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
        wave.putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
        wave.put("data".toByteArray()).putInt(bytes)
        source.writeBytes(wave.array())
        withMediaPanel(520, 480, { activity ->
            NativeMediaPlayerPanel(activity, activity, Uri.fromFile(source), source.name, true)
        }) { panel ->
            val timeline = panel.findOne<DefaultTimeBar>()
            val transport = panel.findOne<MobileTransport>()
            lateinit var play: MaterialButton
            lateinit var cover: ImageView
            main {
                cover = panel.descendants.filterIsInstance<ImageView>().single {
                    it.contentDescription == panel.context.getString(R.string.media_player_audio)
                }
            }
            await("music decoded with Museeks cover") {
                timeline.isEnabled && !transport.isShown && !panel.isLayoutRequested && cover.drawable is BitmapDrawable
            }
            main {
                val original = panel.context.assets.open("media-ui-desktop/museeks/placeholder.png").use {
                    requireNotNull(BitmapFactory.decodeStream(it))
                }
                try {
                    assertTrue(original.sameAs((cover.drawable as BitmapDrawable).bitmap))
                } finally {
                    original.recycle()
                }
                val pause = panel.context.getString(R.string.media_pause)
                play = panel.descendants.filterIsInstance<MaterialButton>().first {
                    it.contentDescription == pause || it.contentDescription == panel.context.getString(R.string.media_play)
                }
                if (play.contentDescription == pause) play.performClick()
                assertEquals(panel.mediaDp(48), play.width)
                assertEquals(panel.mediaDp(28), play.iconSize)
                val buttonAt = IntArray(2).also(play::getLocationInWindow)
                val coverAt = IntArray(2).also(cover::getLocationInWindow)
                assertTrue(buttonAt[1] + play.height <= coverAt[1])
                captureMediaPanel(panel, File(folder, "media_ui_music_desktop.png"))
                panel.applyBuiltinMode(DesktopDisplayMode.Android)
            }
            await("music transport at phone bottom") {
                panel.width == panel.mediaDp(520) && transport.atBottomOf(panel) && play.width > panel.mediaDp(100)
            }
            main {
                assertEquals(panel.mediaDp(186), play.width)
                assertEquals(panel.mediaDp(136), play.height)
                assertTrue(panel.findOne<DefaultTimeBar>() === timeline)
                captureMediaPanel(panel, File(folder, "media_ui_music_phone.png"))
                panel.click("更多播放选项")
                panel.click(panel.context.getString(R.string.media_speed) + " 1.0×")
                assertTrue(panel.button("1.5×").isShown)
                assertTrue(panel.handleMobileBack())
                assertTrue(!panel.button("1.5×").isShown)
                assertTrue(panel.button("收起播放选项").isShown)
                assertTrue(panel.handleMobileBack())
                assertTrue(!panel.handleMobileBack())
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
            }
            await("desktop music actions restored") { !transport.isShown && play.width == panel.mediaDp(48) }
        }
    }

    @Test
    fun videoMobileEditorInheritsModeAndConfirmsBack() {
        val source = File(folder, "手机片段.mp4")
        VideoEditorFixture.create(source)
        var confirmation: DesktopMaterialDialogSpec? = null
        val dialogs = object : DesktopMaterialDialogHost {
            override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
                confirmation = spec
                return DesktopMaterialDialogHandle()
            }
        }
        withMediaPanel(760, 440, { activity ->
            NativeMediaPlayerPanel(activity, dialogs, Uri.fromFile(source), source.name, false,
                onPickExportTarget = { _, _ -> })
        }) { panel ->
            val playerView = panel.findOne<PlayerView>()
            main { playerView.performClick() }
            val surface = playerView.videoSurfaceView as TextureView
            val transport = panel.findOne<MobileTransport>()
            await("desktop video ready") {
                playerView.player?.playbackState == Player.STATE_READY && surface.isAvailable &&
                    !transport.isShown && !panel.isLayoutRequested
            }
            main {
                if (playerView.player?.playWhenReady == true) panel.click("暂停")
                panel.click(panel.context.getString(R.string.media_mute))
                captureMediaPanel(panel, File(folder, "media_ui_video_desktop_wide.png"), surface)
                panel.applyBuiltinMode(DesktopDisplayMode.Android)
            }
            await("landscape video retains transport below picture") {
                panel.width == panel.mediaDp(760) && transport.atBottomOf(panel) && surface.isAvailable
            }
            main {
                assertTrue(playerView.videoSurfaceView === surface)
                assertEquals(0f, requireNotNull(playerView.player).volume, 0f)
                assertTrue(playerView.player?.playWhenReady == false)
                captureMediaPanel(panel, File(folder, "media_ui_video_phone.png"), surface)
                panel.click("剪辑视频")
            }
            val editor = panel.findOne<NativeVideoEditorPanel>()
            val bench = editor.findOne<MediaWorkbench>()
            val nav = editor.findOne<BottomNavigationView>()
            val strip = editor.findOne<VideoClipStrip>()
            val texture = editor.findOne<TextureView>()
            await("editor inherited phone layout") {
                bench.orientation == LinearLayout.VERTICAL && nav.atBottomOf(editor) &&
                    editor.project.clips.size == 1 && editor.playerReady() && texture.isAvailable &&
                    strip.framesReady(editor.project.clips, 0) && editor.alpha >= 0.99f &&
                    editor.button("在播放头分割").visibleInPanel()
            }
            main {
                assertLibreCutsFrame(strip, 0, editor.project.clips.first())
                assertTrue(!editor.button("清除入点和出点").isShown)
                captureMediaPanel(editor, File(folder, "media_ui_edit_phone.png"), texture)
                nav.openTool("速度")
                editor.click("2×")
                assertTrue(editor.hasUnsavedChanges)
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
            }
            await("same editor in desktop side layout") {
                editor.width == editor.mediaDp(760) && bench.orientation == LinearLayout.HORIZONTAL &&
                    !nav.isShown && editor.button("速度").isSelected && editor.playerReady() &&
                    strip.framesReady(editor.project.clips, 0)
            }
            main {
                assertTrue(!panel.handleMobileBack())
                assertEquals(2f, requireNotNull(editor.project.selected).speed, 0f)
                captureMediaPanel(editor, File(folder, "media_ui_edit_desktop_wide.png"), texture)
                panel.applyBuiltinMode(DesktopDisplayMode.Android)
            }
            await("phone speed tool restored") {
                nav.atBottomOf(editor) && editor.button("2×").visibleInPanel() && editor.playerReady()
            }
            main {
                assertTrue(editor.button("2×").isSelected)
                assertTrue(panel.handleMobileBack())
                assertTrue(confirmation == null && strip.isShown)
                assertTrue(panel.handleMobileBack())
                val dialog = requireNotNull(confirmation)
                assertEquals(panel.context.getString(R.string.video_editor_close_title), dialog.title.toString())
                assertTrue(editor.parent === panel && editor.hasUnsavedChanges)
                requireNotNull(dialog.neutralAction).onClick(DesktopMaterialDialogHandle())
                assertTrue(editor.parent == null && playerView.player != null)
                assertTrue(!panel.handleMobileBack())
            }
        }
    }

    private fun View.atBottomOf(panel: View): Boolean {
        if (!isShown || panel.isLayoutRequested || height < mediaDp(48)) return false
        val position = IntArray(2).also(this::getLocationInWindow)
        val origin = IntArray(2).also(panel::getLocationInWindow)
        return position[1] + height == origin[1] + panel.height
    }

    private fun BottomNavigationView.openTool(label: String) {
        assertTrue(isShown)
        val item = (0 until menu.size()).map { menu.getItem(it) }.single { it.title.toString() == label }
        selectedItemId = item.itemId
        assertEquals(item.itemId, selectedItemId)
    }

    private fun VideoClipStrip.framesReady(clips: List<VideoClip>, position: Int): Boolean {
        if (hasPendingAdapterUpdates() || isAnimating || scrollState != RecyclerView.SCROLL_STATE_IDLE) return false
        if (findViewHolderForAdapterPosition(position) == null) return false
        for (i in 0 until childCount) {
            val holder = getChildViewHolder(getChildAt(i))
            val clip = clips.getOrNull(holder.bindingAdapterPosition) ?: return false
            if (holder.itemId != clip.id) return false
            val frame = holder.itemView.findViewById<ImageView>(R.id.frameImageView)
            // Moving the strip detaches its descendants. Android can reuse the same
            // bounds on reattachment without marking the nested image laid out again.
            val bitmap = (frame.drawable as? BitmapDrawable)?.bitmap ?: return false
            if (!frame.isAttachedToWindow || frame.isLayoutRequested ||
                frame.width != bitmap.width || frame.height != bitmap.height) return false
        }
        return true
    }

    // A prepared player can still display a partial frame from before the surface resize.
    // The selected test clip is solid red across the entire 16:9 viewer.
    private fun TextureView.showsRedClip(): Boolean {
        val frame = bitmap ?: return false
        try {
            val xs = intArrayOf(frame.width / 8, frame.width / 2, frame.width * 7 / 8)
            val ys = intArrayOf(frame.height / 8, frame.height / 2, frame.height * 7 / 8)
            return xs.all { x -> ys.all { y ->
                val color = frame.getPixel(x, y)
                Color.red(color) > 180 && Color.green(color) < 45 && Color.blue(color) < 45
            } }
        } finally {
            frame.recycle()
        }
    }

    private fun assertLibreCutsFrame(strip: VideoClipStrip, position: Int, clip: VideoClip) {
        val holder = requireNotNull(strip.findViewHolderForAdapterPosition(position))
        assertEquals(clip.id, holder.itemId)
        val frame = holder.itemView.findViewById<ImageView>(R.id.frameImageView)
        val bitmap = (frame.drawable as BitmapDrawable).bitmap
        assertEquals(ImageView.ScaleType.FIT_XY, frame.scaleType)
        assertEquals(frame.width, bitmap.width)
        assertEquals(frame.height, bitmap.height)
        // VideoEditorFixture has a red first half and a green second half. The split was reordered.
        val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        if (clip.startUs == 0L) assertTrue("first half is red", Color.red(center) > Color.green(center))
        else assertTrue("second half is green", Color.green(center) > Color.red(center))

        val actual = frame.parent as ViewGroup
        val reference = LayoutInflater.from(actual.context).inflate(R.layout.media_ui_item_frame, null, false)
        reference.findViewById<ImageView>(R.id.frameImageView).setImageBitmap(bitmap)
        reference.measure(
            View.MeasureSpec.makeMeasureSpec(actual.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(actual.height, View.MeasureSpec.EXACTLY),
        )
        reference.layout(0, 0, actual.width, actual.height)
        val rendered = actual.drawToBitmap()
        val expected = reference.drawToBitmap()
        try {
            assertTrue("LibreCuts frame pixels for clip ${clip.id}", rendered.sameAs(expected))
        } finally {
            rendered.recycle()
            expected.recycle()
        }
    }

    private fun <P> withMediaPanel(
        width: Int,
        height: Int,
        create: (MainActivity) -> P,
        checkPanel: (P) -> Unit,
    ) where P : BuiltinMediaPanel, P : BuiltinDisplayTarget {
        withMigrationWindow { scenario ->
            var panel: P? = null
            try {
                scenario.onActivity { activity ->
                    val view = create(activity)
                    panel = view
                    view.applyBuiltinMode(DesktopDisplayMode.Desktop)
                    // Managed windows already consume the physical display's insets.
                    // These test panels have their own bounds, sometimes taller than the display.
                    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view) { _, _ ->
                        androidx.core.view.WindowInsetsCompat.CONSUMED
                    }
                    activity.addContentView(view, view.size(width, height))
                }
                checkPanel(checkNotNull(panel))
            } finally {
                // The player owns and disposes its active video editor.
                main { panel?.dispose() }
            }
        }
    }

    private fun NativeVideoEditorPanel.playerReady(): Boolean {
        val player = javaClass.getDeclaredField("previewPlayer").apply { isAccessible = true }.get(this)
        return !previewPending && (player as? CompositionPlayer)?.playbackState == Player.STATE_READY
    }

    private fun View.size(w: Int, h: Int) = (layoutParams ?: ViewGroup.LayoutParams(-2, -2)).apply {
        width = mediaDp(w)
        height = mediaDp(h)
    }

    private inline fun <reified T : View> ViewGroup.findOne(): T {
        lateinit var item: T
        main { item = descendants.filterIsInstance<T>().single() }
        return item
    }

    private fun ViewGroup.button(label: String) = descendants.filterIsInstance<MaterialButton>().first {
        it.text.toString() == label || it.contentDescription?.toString() == label
    }

    private fun ViewGroup.click(label: String) {
        val button = button(label)
        assertTrue("disabled $label", button.isEnabled)
        assertTrue(label, button.performClick())
    }

    private fun View.visibleInPanel(): Boolean {
        var current: View = this
        if (width == 0 || height == 0) return false
        var top = 0
        while (current !is MediaWorkbench) {
            if (current.alpha < 0.99f || current.visibility != View.VISIBLE) return false
            val container = current.parent as? View ?: return false
            top += current.top - container.scrollY
            if (top < -1 || top + height > container.height + 1) return false
            current = container
        }
        return true
    }

    private fun View.tapAt(fraction: Float) {
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, start, action, width * fraction, height / 2f, 0)
            try {
                dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }

    private fun main(action: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) action()
        else instrumentation.runOnMainSync(action)
    }

    private fun NativeVideoEditorPanel.diagnostic(strip: VideoClipStrip): String {
        val items = (0 until strip.childCount).joinToString { i ->
            val holder = strip.getChildViewHolder(strip.getChildAt(i))
            val frame = holder.itemView.findViewById<ImageView>(R.id.frameImageView)
            "pos=${holder.bindingAdapterPosition} id=${holder.itemId} " +
                "image=${frame.drawable?.javaClass?.simpleName} size=${frame.width}x${frame.height} " +
                "attached=${frame.isAttachedToWindow} request=${frame.isLayoutRequested}"
        }
        return "ready=${playerReady()} pending=$previewPending layout=$isLayoutRequested " +
            "clips=${project.clips.map { it.id }} adapter=${strip.adapter?.itemCount} " +
            "change=${strip.hasPendingAdapterUpdates()} moving=${strip.isAnimating} scroll=${strip.scrollState} " +
            "strip=${strip.width}x${strip.height} children=[$items]"
    }

    private fun await(label: String, details: () -> String = { "" }, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            main { done = ready() }
            if (done) return
            SystemClock.sleep(40)
        }
        var detail = ""
        main { detail = details() }
        throw AssertionError("$label $detail".trim())
    }

    private fun sampleImage(output: File) {
        val bitmap = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, 600f, 0xff4c5b9e.toInt(), 0xffffb68c.toInt(), Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = 0xffffe7b3.toInt()
        canvas.drawCircle(580f, 248f, 96f, paint)
        listOf(0xff875f85, 0xff474677, 0xff202f55).forEachIndexed { i, color ->
            paint.color = color.toInt()
            val baseline = 290f + i * 85f
            val ridge = Path().apply {
                moveTo(0f, baseline)
                quadTo(180f + i * 120f, baseline - 212f, 410f, baseline + 10f)
                quadTo(560f, baseline + 90f, 900f, baseline - 74f)
                lineTo(900f, 600f)
                lineTo(0f, 600f)
                close()
            }
            canvas.drawPath(ridge, paint)
        }
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
