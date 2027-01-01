package io.github.androiddesktop.media

import android.app.Activity
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.RangeSlider
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.R
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt
import org.w3c.dom.Element

/** A hosted timeline editor: Media3 owns all decoding, effects, mixing, preview and encoding. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
class NativeVideoEditorPanel(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    source: Uri,
    private val title: String,
    private val onPickClip: (((Uri, String) -> Unit) -> Unit)?,
    private val onPickExportTarget: ((String, (Uri) -> Unit) -> Unit)?,
    private val onBack: () -> Unit,
) : BuiltinMediaPanel(activity), BuiltinDisplayTarget {
    var project = VideoEditorProject()
        private set
    private val main = Handler(Looper.getMainLooper())
    private val importer = Executors.newSingleThreadExecutor { task -> Thread(task, "androiddesktop-video-import").apply { isDaemon = true } }
    private val previous = ArrayDeque<VideoEditorProject>()
    private val future = ArrayDeque<VideoEditorProject>()
    private val status = statusLabel(activity)
    private val rangeLabel = statusLabel(activity)
    private val exportProgress = LinearProgressIndicator(activity).apply { visibility = View.GONE; max = 100 }
    private val exportOverlay by lazy { VideoExportOverlay(activity, ::cancelExport) }
    private val texture = TextureView(activity).apply {
        contentDescription = activity.getString(R.string.video_editor_preview)
        isOpaque = true
    }
    private val aspect = AspectRatioFrameLayout(activity).apply { resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT }
    private val preview = FrameLayout(activity).apply { setBackgroundColor(Material3Tokens.SurfaceContainerLowest) }
    internal override val workbench = MediaWorkbench(activity, preview)
    private val workspace = mediaColumn(activity)
    private val timeline = mediaColumn(activity).apply {
        setBackgroundColor(Material3Tokens.SurfaceContainer)
        visibility = View.GONE
    }
    private val timelineBar = mediaRow(activity)
    private val transport = mediaRow(activity)
    private val sourceForm by lazy { OpenRvSourceForm(activity, ::trimSelected, ::time) }
    private val clips = VideoClipStrip(activity, importer, ::selectClip)
    private val range = RangeSlider(activity).apply {
        valueFrom = 0f
        valueTo = 1f
        values = listOf(0f, 1f)
        trackHeight = mediaDp(10)
        trackCornerSize = mediaDp(5)
        trackInsideCornerSize = mediaDp(5)
        trackStopIndicatorSize = 0
        setLabelFormatter { time((it * 1_000_000).toLong()) }
    }
    private val speedChoices = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
    private val speeds = mediaRow(activity)
    private val resolutions = mediaRow(activity)
    private val sections = mediaRow(activity)
    private val desktopTabs = sections.scrollingRow()
    private val editing = mediaRow(activity)
    private val editStrip = editing.scrollingRow()
    private val clipTools = mediaRow(activity)
    private val muteClip = mediaOption(activity, "静音") { editClip { copy(muted = !muted) } }
    private val mirrorClip = mediaOption(activity, "镜像") { editClip { copy(mirror = !mirror) } }
    private val grayClip = mediaOption(activity, "黑白") { editClip { copy(grayscale = !grayscale) } }
    private val keyClip = mediaOption(activity, "色度抠像") {
        val selected = project.selected ?: return@mediaOption
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "色度抠像",
            message = "选择拍摄背景和替换底色。MP4 导出为合成画面，不含透明通道。",
            items = VideoChromaKey.entries.map { mode ->
                io.github.androiddesktop.DesktopMaterialDialogItem(
                    if (mode == selected.chromaKey) "✓ ${mode.label}" else mode.label,
                    onClick = {
                        if (project.selectedClipId == selected.id) editClip { copy(chromaKey = mode) }
                    })
            },
            preferredHeightDp = 440,
        ))
    }
    private val fillClip = mediaOption(activity, "裁满画布") { editClip { copy(fillFrame = !fillFrame) } }
    private val sequence = mediaRow(activity)
    private val sectionItems = listOf(
        "修剪" to R.drawable.ic_crop_24,
        "速度" to R.drawable.ic_speed_24,
        "画布" to R.drawable.ic_fullscreen_24,
    )
    private var selectedSection: Int? = null
    private val navigation = mediaNavigation(activity,
        listOf("片段" to R.drawable.ic_desktop_file_video_24) + sectionItems,
    ) { index ->
        if (index == 0) showClips() else selectSection(index - 1)
    }
    private val sectionContents = FrameLayout(activity).apply {
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, 20)
    }
    private val playhead = DefaultTimeBar(activity).apply {
        setPlayedColor(Material3Tokens.Primary)
        setScrubberColor(Material3Tokens.Primary)
        setUnplayedColor(Material3Tokens.SurfaceContainerHighest)
        setAdMarkerColor(Material3Tokens.OnSurfaceVariant)
    }
    private val positionLabel = statusLabel(activity).apply {
        typeface = android.graphics.Typeface.MONOSPACE
        setPadding(mediaDp(6), 0, mediaDp(6), 0)
        setTextColor(Material3Tokens.Primary)
        setSingleLine()
        maxWidth = mediaDp(104)
    }
    private lateinit var splitButton: MaterialButton
    private lateinit var rotateButton: MaterialButton
    private lateinit var leftButton: MaterialButton
    private lateinit var rightButton: MaterialButton
    private lateinit var deleteButton: MaterialButton
    private lateinit var exportButton: MaterialButton
    private lateinit var playButton: MaterialButton
    private lateinit var undoButton: MaterialButton
    private lateinit var redoButton: MaterialButton
    private var previewPlayer: CompositionPlayer? = null
    private var renderedProject: VideoEditorProject? = null
    internal var previewPending = false
        private set
    private val applyPreview = Runnable {
        // Replacing a sequence while a seek is buffering can make Media3 wait
        // for the decoder it is trying to release. Resume from the player event.
        if (previewPlayer?.playbackState != Player.STATE_BUFFERING || project.clips.isEmpty()) {
            previewPending = false
            rebuildPreview()
        }
    }
    private var previewSurface: Surface? = null
    private var previewBuffer: Size? = null
    private var foreground = true
    private var wantsPlayback = false
    private var savedPositionMs = 0L
    private var disposed = false
    private var rangeTracking = false
    private var seekTracking = false
    private var exportTask: VideoExportTask? = null
    private var pendingAfterExport: (() -> Unit)? = null
    val isExporting get() = exportTask != null
    override val hasUnsavedChanges get() = project.isDirty
    private val ticker = object : Runnable {
        override fun run() {
            if (disposed || !foreground) return
            val player = previewPlayer
            if (player != null && !seekTracking && !previewPending && project.clips.isNotEmpty()) {
                showPosition(player.currentPosition)
            }
            updatePlayButton()
            main.postDelayed(this, if (player?.isPlaying == true) 100 else 500)
        }
    }

    init {
        setBackgroundColor(Material3Tokens.Surface)
        aspect.addView(texture, FrameLayout.LayoutParams(-1, -1))
        preview.addView(aspect, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        addView(workspace, LayoutParams(-1, -1))
        workspace.addView(workbench, LinearLayout.LayoutParams(-1, 0, 1f))
        workspace.addView(timeline, LinearLayout.LayoutParams(-1, -2))
        timeline.addView(timelineBar)
        val body = workbench.tools
        val back = materialIconAction(activity, activity.getString(R.string.video_editor_back),
            R.drawable.ic_browser_back_24) { confirmClose(onBack) }
        exportButton = materialAction(activity, activity.getString(R.string.video_editor_export), R.drawable.ic_save_24) {
            if (isExporting) cancelExport() else requestExport()
        }.asMediaPrimary()
        body.addView(mediaHeading(activity, title, status, back, exportButton))
        body.addView(exportProgress, LinearLayout.LayoutParams(-1, mediaDp(4)))
        buildPlayback(body)
        sequence.apply {
            setPadding(0, 0, mediaDp(4), 0)
            addView(clips, LinearLayout.LayoutParams(0, -2, 1f))
        }
        action(sequence, R.string.video_editor_add, R.drawable.ic_add_24) {
            onPickClip?.invoke { uri, name -> addClip(uri, name) }
        }.isEnabled = onPickClip != null
        body.addView(sequence)
        splitButton = action(editing, R.string.video_editor_split, R.drawable.ic_content_cut_24) {
            val clip = project.selected ?: return@action
            val offset = project.offsetUs(clip.id)
            val position = (previewPositionMs() * 1000 - offset) * clip.speed
            splitSelected(clip.startUs + position.toLong())
        }
        leftButton = action(editing, R.string.video_editor_move_left, R.drawable.ic_skip_previous_24) { moveSelected(-1) }
        rightButton = action(editing, R.string.video_editor_move_right, R.drawable.ic_skip_next_24) { moveSelected(1) }
        rotateButton = action(editing, R.string.video_editor_rotate, R.drawable.ic_rotate_24) { rotateSelected() }
        deleteButton = action(editing, R.string.video_editor_delete, R.drawable.ic_delete_24) {
            project.selected?.let { clip -> mutate { it.remove(clip.id) } }
        }
        undoButton = action(editing, R.string.image_editor_undo, R.drawable.ic_undo_24) { undo() }
        redoButton = action(editing, R.string.image_editor_redo, R.drawable.ic_redo_24) { redo() }
        body.addView(editStrip)
        clipTools.addView(mediaOption(activity, "复制片段") {
            project.selected?.let { clip -> mutate { it.duplicate(clip.id) } }
        })
        listOf(muteClip, mirrorClip, keyClip, grayClip, fillClip).forEach { clipTools.addView(it) }
        clipTools.addView(mediaOption(activity, "重置片段") {
            editClip { copy(startUs = 0L, endUs = sourceDurationUs, speed = 1f, rotationDegrees = 0,
                muted = false, mirror = false, grayscale = false, fillFrame = false, chromaKey = VideoChromaKey.Off) }
        })
        body.addView(clipTools.scrollingRow())
        buildSections(body)
        workbench.installMobileBar(navigation)
        applyBuiltinMode(GlobalUiScale.mode(context))
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isExporting) exportOverlay.fitWindow(width, height)
        }
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                attachOutput(surface)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                // TextureView resets the producer size before this callback. Keep Media3's EGL
                // buffer stable while the view scales the last frame, even when paused.
                previewBuffer?.let { surface.setDefaultBufferSize(it.width, it.height) }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                detachOutput()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        refreshControls()
        addClip(source, title, initial = true)
        main.post(ticker)
    }

    /** Keep the viewer attached while docking the timeline beneath both viewer and inspector. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dock = !workbench.mobile && MeasureSpec.getSize(widthMeasureSpec) >= mediaDp(680) &&
            MeasureSpec.getSize(heightMeasureSpec) >= mediaDp(340)
        if (dock != (timeline.visibility == View.VISIBLE)) placeTimeline(dock)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun placeTimeline(dock: Boolean) {
        val body = workbench.tools
        timeline.visibility = if (dock) View.VISIBLE else View.GONE
        if (dock) {
            body.removeView(transport)
            body.removeView(editStrip)
            body.removeView(sequence)
            timelineBar.addView(transport, LinearLayout.LayoutParams(0, -2, 1f))
            timelineBar.addView(editStrip, LinearLayout.LayoutParams(-2, -2))
            timeline.addView(sequence, LinearLayout.LayoutParams(-1, -2))
        } else {
            timelineBar.removeView(transport)
            timelineBar.removeView(editStrip)
            timeline.removeView(sequence)
            val at = body.indexOfChild(desktopTabs)
            body.addView(transport, at, LinearLayout.LayoutParams(-1, -2))
            body.addView(sequence, at + 1, LinearLayout.LayoutParams(-1, -2))
            body.addView(editStrip, at + 2, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun action(parent: LinearLayout, label: Int, icon: Int, click: () -> Unit) =
        materialIconAction(activity, activity.getString(label), icon, click).also {
            DesktopCapsuleControls.installPressFeedback(it)
            parent.addView(it)
        }

    private fun buildPlayback(body: LinearLayout) {
        playButton = action(transport, R.string.media_play, R.drawable.ic_play_arrow_24) {
            wantsPlayback = !wantsPlayback
            previewPlayer?.let {
                if (it.playbackState == Player.STATE_ENDED) it.seekTo(0)
                if (wantsPlayback && foreground) it.play() else it.pause()
            }
            updatePlayButton()
        }.asMediaPrimary()
        playhead.contentDescription = activity.getString(R.string.video_editor_playhead)
        playhead.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                seekTracking = true
                previewPlayer?.pause()
                onScrubMove(timeBar, position)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                positionLabel.text = time(position * 1000)
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                seekTracking = false
                if (!canceled) {
                    savedPositionMs = position
                    requestPreview()
                } else if (foreground && wantsPlayback) {
                    previewPlayer?.play()
                }
                showPosition(previewPositionMs())
            }
        })
        transport.addView(playhead, LinearLayout.LayoutParams(0, mediaDp(48), 1f))
        transport.addView(positionLabel)
        body.addView(transport)
    }

    private fun showPosition(ms: Long) {
        playhead.setPosition(ms)
        positionLabel.text = time(ms * 1000)
    }

    private fun buildSections(body: LinearLayout) {
        sectionItems.forEachIndexed { index, (label, icon) ->
            sections.addView(mediaOption(activity, label, icon) { selectSection(index) })
        }
        body.addView(desktopTabs)
        range.contentDescription = activity.getString(R.string.video_editor_range)
        range.addOnSliderTouchListener(object : RangeSlider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: RangeSlider) { rangeTracking = true }
            override fun onStopTrackingTouch(slider: RangeSlider) {
                rangeTracking = false
                commitRange()
            }
        })
        range.addOnChangeListener { _, _, user ->
            if (user) {
                updateRangeLabel()
                if (!rangeTracking) commitRange()
            }
        }
        sectionContents.addView(mediaColumn(activity).apply {
            addView(range, LinearLayout.LayoutParams(-1, mediaDp(48)))
            rangeLabel.maxLines = Int.MAX_VALUE
            addView(rangeLabel)
            addView(sourceForm)
        })
        speeds.contentDescription = activity.getString(R.string.video_editor_speed)
        speedChoices.forEach { speed ->
            speeds.addView(mediaOption(activity, "${speed.toString().removeSuffix(".0")}×") { setSelectedSpeed(speed) })
        }
        sectionContents.addView(speeds.scrollingRow().apply { visibility = View.GONE })
        resolutions.contentDescription = activity.getString(R.string.video_editor_resolution)
        val labels = listOf(activity.getString(R.string.video_editor_preserve), "720p", "1080p", "4K")
        labels.forEachIndexed { index, label ->
            resolutions.addView(mediaOption(activity, label) {
                mutate { it.setOutputResolution(VideoOutputResolution.entries[index]) }
            })
        }
        sectionContents.addView(resolutions.scrollingRow().apply { visibility = View.GONE })
        sections.selectMediaItem(0)
        body.addView(sectionContents, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = mediaDp(8)
            marginEnd = mediaDp(8)
            bottomMargin = mediaDp(8)
        })
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val mobile = mode == DesktopDisplayMode.Android
        if (workbench.mobile == mobile) return
        workbench.applyMode(mode)
        desktopTabs.visibility = if (mobile) View.GONE else View.VISIBLE
        sourceForm.visibility = if (mobile) View.GONE else View.VISIBLE
        clips.setMobile(mobile)
        val size = mediaDp(if (mobile) 56 else 48)
        for (i in 0 until editing.childCount) {
            editing.getChildAt(i).layoutParams.apply {
                width = size
                height = size
            }
        }
        playButton.layoutParams.apply {
            width = size
            height = size
        }
        editing.requestLayout()
        playButton.requestLayout()
        showSectionLayout()
        if (mobile) workbench.reveal(if (selectedSection == null) editStrip else sectionContents)
    }

    override fun handleMobileBack(): Boolean {
        if (!workbench.mobile) return false
        when {
            isExporting && exportOverlay.visibility == View.VISIBLE ->
                exportOverlay.findViewById<View>(R.id.exportScreen).performClick()
            selectedSection != null -> showClips()
            else -> confirmClose(onBack)
        }
        return true
    }

    private fun showSectionLayout() {
        val inTool = workbench.mobile && selectedSection != null
        sequence.visibility = if (inTool) View.GONE else View.VISIBLE
        editStrip.visibility = sequence.visibility
        sectionContents.visibility = if (!workbench.mobile || inTool) View.VISIBLE else View.GONE
        if (workbench.mobile) navigation.menu.getItem((selectedSection ?: -1) + 1).isChecked = true
    }

    private fun showClips() {
        selectedSection = null
        showSectionLayout()
        workbench.reveal(editStrip)
    }

    private fun selectSection(index: Int) {
        selectedSection = index
        showSectionLayout()
        sections.selectMediaItem(index)
        MaterialSurfaceControls.crossFade(sectionContents) {
            for (i in 0 until sectionContents.childCount) {
                sectionContents.getChildAt(i).visibility = if (i == index) View.VISIBLE else View.GONE
            }
        }
        workbench.reveal(sectionContents)
    }

    private fun selectClip(id: Long) {
        if (project.clips.none { it.id == id }) return
        project = project.select(id)
        savedPositionMs = project.offsetUs(id) / 1000
        requestPreview()
        refreshControls()
    }

    fun addClip(uri: Uri, name: String, initial: Boolean = false) {
        if (disposed) return
        status.text = activity.getString(R.string.video_editor_loading)
        val context = activity.applicationContext
        importer.execute {
            val result = runCatching { VideoCompositionFactory.readClip(context, uri, name) }
            main.post {
                if (disposed) return@post
                result.onSuccess { clip ->
                    if (initial) {
                        project = project.add(clip).let { it.markExported(it.revision, it.clips, it.outputResolution) }
                        rebuildPreview()
                        refreshControls()
                        if (workbench.mobile && selectedSection == null) workbench.reveal(editStrip)
                    } else mutate { it.add(clip) }
                }.onFailure { status.text = activity.getString(R.string.video_editor_loading_failed, it.localizedMessage) }
            }
        }
    }

    private fun mutate(change: (VideoEditorProject) -> VideoEditorProject) {
        if (disposed) return
        try {
            val next = change(project)
            if (next == project) return
            previous.addLast(project); if (previous.size > 80) previous.removeFirst()
            future.clear(); project = next; savedPositionMs = project.selected?.let { project.offsetUs(it.id) / 1000 } ?: 0
            requestPreview()
            refreshControls()
        } catch (failure: IllegalArgumentException) { status.text = failure.localizedMessage }
    }

    private fun editClip(change: VideoClip.() -> VideoClip) {
        project.selected?.let { clip -> mutate { it.update(clip.change()) } }
    }

    fun trimSelected(startUs: Long, endUs: Long) {
        project.selected?.let { clip -> mutate { it.update(clip.copy(startUs = startUs, endUs = endUs)) } }
    }
    fun splitSelected(sourcePositionUs: Long) { project.selected?.let { clip -> mutate { it.split(clip.id, sourcePositionUs) } } }
    fun moveSelected(delta: Int) { project.selected?.let { clip -> mutate { it.move(clip.id, delta) } } }
    fun setSelectedSpeed(speed: Float) { project.selected?.let { clip -> mutate { it.update(clip.copy(speed = speed)) } } }
    fun rotateSelected() { project.selected?.let { clip -> mutate { it.update(clip.copy(rotationDegrees = (clip.rotationDegrees + 90) % 360)) } } }

    fun undo() {
        if (previous.isEmpty()) return
        future.addLast(project)
        val snapshot = previous.removeLast()
        project = snapshot.copy(revision = project.revision + 1, savedRevision = project.savedRevision,
            savedClips = project.savedClips, savedOutputResolution = project.savedOutputResolution)
        requestPreview()
        refreshControls()
    }
    fun redo() {
        if (future.isEmpty()) return
        previous.addLast(project)
        val snapshot = future.removeLast()
        project = snapshot.copy(revision = project.revision + 1, savedRevision = project.savedRevision,
            savedClips = project.savedClips, savedOutputResolution = project.savedOutputResolution)
        requestPreview()
        refreshControls()
    }

    private fun commitRange() {
        val clip = project.selected ?: return
        val values = range.values
        val start = (values[0] * 1_000_000).toLong().coerceAtLeast(0)
        val end = (values[1] * 1_000_000).toLong().coerceAtMost(clip.sourceDurationUs)
        if (start < end) trimSelected(start, end)
        else refreshControls()
    }

    private fun previewPositionMs(): Long =
        if (previewPending) savedPositionMs else previewPlayer?.currentPosition ?: savedPositionMs

    // Media3 tears down each sequence player when the composition changes.
    // Keep every edit in history but submit only the last edit in a display frame.
    private fun requestPreview() {
        if (!foreground || disposed) return
        if (previewPending) removeCallbacks(applyPreview)
        previewPending = true
        postOnAnimation(applyPreview)
    }

    private fun cancelPreviewUpdate() {
        removeCallbacks(applyPreview)
        previewPending = false
        renderedProject = null
    }

    private fun rebuildPreview() {
        if (!foreground || disposed) return
        if (project.clips.isEmpty()) {
            renderedProject = null
            previewPlayer?.stop()
            return
        }
        val shown = renderedProject
        if (shown != null && shown.clips == project.clips && shown.outputResolution == project.outputResolution) {
            previewPlayer?.let { player ->
                if (player.currentPosition != savedPositionMs) player.seekTo(savedPositionMs)
                if (wantsPlayback) player.play() else player.pause()
            }
            return
        }
        if (previewPlayer == null) {
            previewPlayer = CompositionPlayer.Builder(activity).setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .build().apply {
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            renderedProject = null
                            status.text = activity.getString(R.string.video_editor_preview_failed, error.errorCodeName)
                        }
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_ENDED) wantsPlayback = false
                            if (previewPending && playbackState != Player.STATE_BUFFERING) requestPreview()
                            updatePlayButton()
                        }
                        override fun onIsPlayingChanged(isPlaying: Boolean) { texture.keepScreenOn = isPlaying && foreground; updatePlayButton() }
                    })
                }
        }
        val output = project.outputSize
        aspect.setAspectRatio(output.width.toFloat() / output.height)
        val buffer = previewSize(output)
        if (previewBuffer != buffer) {
            detachOutput()
            previewBuffer = buffer
        }
        val player = requireNotNull(previewPlayer)
        player.setComposition(VideoCompositionFactory.create(project), savedPositionMs.coerceAtMost(project.durationUs / 1000))
        texture.surfaceTexture?.let(::attachOutput)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        renderedProject = project
        if (wantsPlayback) player.play() else player.pause()
    }

    private fun previewSize(output: VideoOutputSize): Size {
        val screen = resources.displayMetrics
        val scale = minOf(
            1f,
            screen.widthPixels.toFloat() / output.width,
            screen.heightPixels.toFloat() / output.height,
        )
        return Size(
            (output.width * scale).roundToInt().coerceAtLeast(1),
            (output.height * scale).roundToInt().coerceAtLeast(1),
        )
    }

    private fun attachOutput(target: SurfaceTexture) {
        val player = previewPlayer ?: return
        val size = previewBuffer ?: return
        val surface = previewSurface ?: run {
            target.setDefaultBufferSize(size.width, size.height)
            Surface(target).also { previewSurface = it }
        }
        player.setVideoSurface(surface, size)
    }

    private fun detachOutput() {
        val surface = previewSurface ?: return
        previewPlayer?.clearVideoSurface(surface)
        surface.release()
        previewSurface = null
    }

    private fun refreshControls() {
        clips.display(project, ::time)
        val selectedIndex = project.clips.indexOfFirst { it.id == project.selectedClipId }
        val clip = project.selected
        sourceForm.bind(clip)
        for (i in 0 until clipTools.childCount) clipTools.getChildAt(i).isEnabled = clip != null
        muteClip.isEnabled = clip?.hasAudio == true
        muteClip.text = if (clip?.muted == true) "恢复原声" else "静音"
        mirrorClip.text = if (clip?.mirror == true) "取消镜像" else "镜像"
        keyClip.text = clip?.chromaKey?.takeUnless { it == VideoChromaKey.Off }?.label ?: "色度抠像"
        grayClip.text = if (clip?.grayscale == true) "恢复彩色" else "黑白"
        fillClip.text = if (clip?.fillFrame == true) "适应画布" else "裁满画布"
        playButton.isEnabled = clip != null
        range.isEnabled = clip != null
        rotateButton.isEnabled = clip != null
        splitButton.isEnabled = clip != null
        deleteButton.isEnabled = clip != null
        leftButton.isEnabled = selectedIndex > 0
        rightButton.isEnabled = selectedIndex in 0 until project.clips.lastIndex
        for (i in speedChoices.indices) speeds.getChildAt(i).isEnabled = clip != null
        speeds.selectMediaItem(speedChoices.indexOfFirst { it == clip?.speed })
        resolutions.selectMediaItem(project.outputResolution.ordinal)
        if (clip != null) {
            // Set values before reducing valueTo, so no old thumb lies outside the new bounds.
            range.values = listOf(0f, 0f)
            range.valueTo = (clip.sourceDurationUs / 1_000_000f).coerceAtLeast(0.001f)
            range.values = listOf(clip.startUs / 1_000_000f, clip.endUs / 1_000_000f)
        }
        playhead.setDuration(project.durationUs / 1000)
        var offset = 0L
        val boundaries = LongArray((project.clips.size - 1).coerceAtLeast(0)) { i ->
            offset += project.clips[i].outputDurationUs
            offset / 1000
        }
        playhead.setAdGroupTimesMs(boundaries, BooleanArray(boundaries.size), boundaries.size)
        showPosition(savedPositionMs.coerceIn(0L, project.durationUs / 1000))
        playhead.isEnabled = project.clips.isNotEmpty()
        exportButton.isEnabled = isExporting || (project.clips.isNotEmpty() && onPickExportTarget != null)
        exportButton.text = activity.getString(if (isExporting) R.string.video_editor_cancel else R.string.video_editor_export)
        undoButton.isEnabled = previous.isNotEmpty(); redoButton.isEnabled = future.isNotEmpty()
        exportButton.setIconResource(if (isExporting) R.drawable.ic_close_24 else R.drawable.ic_save_24)
        updateRangeLabel(); updatePlayButton()
        if (!isExporting) status.text = if (project.clips.isEmpty()) activity.getString(R.string.video_editor_empty)
            else activity.getString(R.string.video_editor_ready, project.clips.size, time(project.durationUs),
                project.outputSize.width, project.outputSize.height) +
                if (hasUnsavedChanges) " · " + activity.getString(R.string.video_editor_edited) else ""
    }

    private fun updateRangeLabel() {
        val values = range.values
        rangeLabel.text = if (project.selected == null) activity.getString(R.string.video_editor_help) else
            activity.getString(R.string.video_editor_range_value, time((values[0] * 1_000_000).toLong()),
                time((values[1] * 1_000_000).toLong()), time(((values[1] - values[0]) * 1_000_000).toLong()))
    }

    private fun updatePlayButton() {
        val playing = previewPlayer?.isPlaying == true
        val label = activity.getString(if (playing) R.string.media_pause else R.string.media_play)
        if (playButton.contentDescription == label) return
        playButton.setIconResource(if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24)
        playButton.contentDescription = label
        androidx.appcompat.widget.TooltipCompat.setTooltipText(playButton, label)
    }

    private fun requestExport(after: (() -> Unit)? = null) {
        if (disposed || isExporting || project.clips.isEmpty()) return
        pendingAfterExport = after
        onPickExportTarget?.invoke(title.substringBeforeLast('.', title) + "-edited.mp4") { completeExport(it) }
    }

    fun cancelExportSelection() { pendingAfterExport = null }

    fun completeExport(target: Uri, after: () -> Unit = {}) {
        if (disposed || isExporting || project.clips.isEmpty()) return
        val snapshot = project
        val closeAfter = pendingAfterExport; pendingAfterExport = null
        workbench.reveal(workbench.tools.getChildAt(0))
        exportProgress.visibility = View.VISIBLE
        exportProgress.isIndeterminate = true
        if (exportOverlay.parent == null) addView(exportOverlay, LayoutParams(-1, -1))
        exportOverlay.update(-1)
        exportOverlay.show(width, height)
        status.setOnClickListener { exportOverlay.show(width, height) }
        status.text = activity.getString(R.string.video_editor_export_title)
        exportTask = VideoExportEngine.export(activity, snapshot, target, progress = { percentage ->
            if (!disposed) {
                exportOverlay.update(percentage)
                exportProgress.isIndeterminate = percentage < 0
                if (percentage >= 0) exportProgress.setProgressCompat(percentage, false)
                status.text = if (percentage < 0) activity.getString(R.string.video_editor_waiting)
                    else activity.getString(R.string.video_editor_exporting, percentage)
            }
        }) { result ->
            if (disposed) return@export
            exportTask = null
            exportProgress.visibility = View.GONE
            exportOverlay.visibility = View.GONE
            status.setOnClickListener(null)
            status.isClickable = false
            result.onSuccess {
                project = project.markExported(snapshot.revision, snapshot.clips, snapshot.outputResolution); refreshControls()
                status.text = activity.getString(R.string.video_editor_exported, it.width, it.height, time(it.durationUs))
                if (!hasUnsavedChanges) { after(); closeAfter?.invoke() }
            }.onFailure {
                refreshControls()
                status.text = if (it is CancellationException) activity.getString(R.string.video_editor_export_cancelled)
                    else activity.getString(R.string.video_editor_export_failed, it.localizedMessage ?: it.javaClass.simpleName)
            }
        }
        refreshControls()
    }

    fun cancelExport() { exportTask?.cancel() }

    override fun confirmClose(close: () -> Unit) {
        if (isExporting) dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = activity.getString(R.string.video_editor_busy),
            negativeAction = DesktopMaterialDialogAction("continue", activity.getString(R.string.video_editor_continue)),
            positiveAction = DesktopMaterialDialogAction("cancel-close", activity.getString(R.string.video_editor_cancel_close)) { cancelExport(); close() }))
        else if (!hasUnsavedChanges) close()
        else dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(title = activity.getString(R.string.video_editor_close_title),
            negativeAction = DesktopMaterialDialogAction("cancel", activity.getString(R.string.media_text_close_cancel)),
            neutralAction = DesktopMaterialDialogAction("discard", activity.getString(R.string.video_editor_discard)) { close() },
            positiveAction = DesktopMaterialDialogAction("export-close", activity.getString(R.string.video_editor_save_close)) { requestExport(close) }))
    }

    override fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (!value) {
            savedPositionMs = previewPositionMs()
            cancelPreviewUpdate()
            main.removeCallbacks(ticker)
            previewPlayer?.release()
            previewPlayer = null
            detachOutput()
            texture.keepScreenOn = false
        } else { rebuildPreview(); main.post(ticker) }
    }

    override fun dispose() {
        if (disposed) return
        disposed = true; cancelExport(); pendingAfterExport = null
        cancelPreviewUpdate()
        clips.adapter = null
        main.removeCallbacks(ticker); importer.shutdownNow()
        previewPlayer?.release(); previewPlayer = null
        detachOutput()
        texture.keepScreenOn = false; texture.surfaceTextureListener = null
        removeAllViews()
    }

    private fun time(us: Long): String {
        val ms = us / 1000
        return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)
    }
}

/**
 * OpenRV d96c62cb40517e0e4a41151db478a9f288652690, session_manager/source.ui (Apache-2.0).
 * Read Qt Designer's actual form rows. The host owns one timeline, so there is no second
 * session-manager view to synchronize with the source.
 */
private class OpenRvSourceForm(
    private val activity: Activity,
    private val trim: (Long, Long) -> Unit,
    private val time: (Long) -> String,
) : LinearLayout(activity) {
    private val inputs = mutableListOf<Endpoint>()
    private var clip: VideoClip? = null
    private lateinit var reset: MaterialButton

    init {
        orientation = VERTICAL
        val document = activity.assets.open("media-ui-desktop/openrv/source.ui").use {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it)
        }
        val form = document.getElementsByTagName("layout").item(0) as Element
        val items = form.getElementsByTagName("item")
        val rows = sortedMapOf<Int, LinearLayout>()
        for (i in 0 until items.length) {
            val item = items.item(i) as Element
            val widget = item.getElementsByTagName("widget").item(0) as? Element ?: continue
            val key = widget.getAttribute("name")
            if (key == "syncCheckBox") continue
            val row = rows.getOrPut(item.getAttribute("row").toInt()) { mediaRow(activity) }
            when (widget.getAttribute("class")) {
                "QLabel" -> row.addView(statusLabel(activity).apply {
                    text = translated(widget)
                    setTextColor(Material3Tokens.OnSurface)
                }, LayoutParams(-2, -2, 1f))
                "QSpinBox" -> {
                    val width = widget.getElementsByTagName("width").item(0).textContent.toInt()
                    val label = (row.getChildAt(0) as TextView).text.toString()
                    inputs += Endpoint(key, label, width, row)
                }
                "QPushButton" -> {
                    reset = materialAction(activity, translated(widget), R.drawable.ic_refresh_24) {
                        clip?.let { trim(0L, it.sourceDurationUs) }
                    }
                    reset.tag = key
                    row.addView(reset)
                }
            }
        }
        rows.values.forEach { addView(it.scrollingRow(), LayoutParams(-1, -2)) }
    }

    private fun translated(widget: Element): String {
        val text = widget.getElementsByTagName("string").item(0).textContent.trim()
        return when (text) {
            "Cut In" -> "入点"
            "Cut Out" -> "出点"
            "Clear In/Out" -> "清除入点和出点"
            else -> text
        }
    }

    fun bind(value: VideoClip?) {
        clip = value
        inputs.forEach { it.sync(value) }
        reset.isEnabled = value != null && (value.startUs > 0 || value.endUs < value.sourceDurationUs)
    }

    private inner class Endpoint(key: String, label: String, minWidth: Int, row: LinearLayout) {
        private val start = key == "cutInEdit"
        private val readout = statusLabel(activity).apply {
            tag = key
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, 0, 0, 0)
            minimumWidth = mediaDp(minWidth)
        }
        private val earlier = materialIconAction(activity, "${label}前移一帧", R.drawable.ic_chevron_left_24) { move(-1) }
        private val later = materialIconAction(activity, "${label}后移一帧", R.drawable.ic_chevron_right_24) { move(1) }

        init {
            row.addView(earlier)
            row.addView(readout)
            row.addView(later)
        }

        fun sync(value: VideoClip?) {
            readout.text = if (value == null) "—" else time(if (start) value.startUs else value.endUs)
            earlier.isEnabled = value != null && if (start) value.startUs > 0
                else value.endUs - value.startUs > value.frameDurationUs
            later.isEnabled = value != null && if (start) value.endUs - value.startUs > value.frameDurationUs
                else value.endUs < value.sourceDurationUs
        }

        private fun move(direction: Int) {
            val value = clip ?: return
            val delta = value.frameDurationUs * direction
            if (start) trim((value.startUs + delta).coerceAtLeast(0L), value.endUs)
            else trim(value.startUs, (value.endUs + delta).coerceAtMost(value.sourceDurationUs))
        }
    }
}
