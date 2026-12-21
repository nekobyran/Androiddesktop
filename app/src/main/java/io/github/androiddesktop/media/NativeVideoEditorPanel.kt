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
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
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
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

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
) : BuiltinMediaPanel(activity) {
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
    private val clipInput = MaterialAutoCompleteTextView(activity).apply { inputType = 0 }
    private val speedInput = MaterialAutoCompleteTextView(activity).apply { inputType = 0 }
    private val resolutionInput = MaterialAutoCompleteTextView(activity).apply { inputType = 0 }
    private val range = RangeSlider(activity).apply { valueFrom = 0f; valueTo = 1f; values = listOf(0f, 1f) }
    private val playhead = Slider(activity).apply { valueFrom = 0f; valueTo = 1f }
    private lateinit var exportButton: MaterialButton
    private lateinit var playButton: MaterialButton
    private lateinit var undoButton: MaterialButton
    private lateinit var redoButton: MaterialButton
    private var previewPlayer: CompositionPlayer? = null
    private var previewSurface: Surface? = null
    private var foreground = true
    private var wantsPlayback = false
    private var savedPositionMs = 0L
    private var disposed = false
    private var syncing = false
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
            if (player != null && !seekTracking && project.clips.isNotEmpty()) {
                playhead.value = (player.currentPosition / 1000f).coerceIn(0f, playhead.valueTo)
            }
            updatePlayButton()
            main.postDelayed(this, if (player?.isPlaying == true) 100 else 500)
        }
    }

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        addView(column, LayoutParams(-1, -1))
        val tools = toolStrip(activity)
        exportButton = materialAction(activity, activity.getString(R.string.video_editor_export), io.github.androiddesktop.R.drawable.ic_save_24) {
            if (isExporting) cancelExport() else requestExport()
        }
        tools.addView(exportButton)
        action(tools, R.string.video_editor_back, R.drawable.ic_browser_back_24) { confirmClose(onBack) }
        playButton = action(tools, R.string.media_play, R.drawable.ic_play_arrow_24) {
            wantsPlayback = !wantsPlayback
            previewPlayer?.let {
                if (it.playbackState == Player.STATE_ENDED) it.seekTo(0)
                if (wantsPlayback && foreground) it.play() else it.pause()
            }
            updatePlayButton()
        }
        action(tools, R.string.video_editor_add, R.drawable.ic_add_24) {
            onPickClip?.invoke { uri, name -> addClip(uri, name) }
        }
        action(tools, R.string.video_editor_split, R.drawable.ic_crop_24) {
            val clip = project.selected ?: return@action
            val offset = project.offsetUs(clip.id)
            val position = ((previewPlayer?.currentPosition ?: savedPositionMs) * 1000 - offset) * clip.speed
            mutate { it.split(clip.id, clip.startUs + position.toLong()) }
        }
        action(tools, R.string.video_editor_move_left, R.drawable.ic_skip_previous_24) { moveSelected(-1) }
        action(tools, R.string.video_editor_move_right, R.drawable.ic_skip_next_24) { moveSelected(1) }
        action(tools, R.string.video_editor_delete, R.drawable.ic_delete_24) {
            project.selected?.let { clip -> mutate { it.remove(clip.id) } }
        }
        action(tools, R.string.video_editor_rotate, io.github.androiddesktop.R.drawable.ic_rotate_24) { rotateSelected() }
        undoButton = action(tools, R.string.image_editor_undo, R.drawable.ic_undo_24) { undo() }
        redoButton = action(tools, R.string.image_editor_redo, R.drawable.ic_redo_24) { redo() }
        column.addView(HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(tools) },
            LinearLayout.LayoutParams(-1, mediaDp(56)))

        val options = toolStrip(activity)
        dropdown(options, clipInput, R.string.video_editor_clip, 240)
        clipInput.setOnItemClickListener { _, _, index, _ ->
            project = project.select(project.clips[index].id)
            savedPositionMs = project.offsetUs(requireNotNull(project.selectedClipId)) / 1000
            previewPlayer?.seekTo(savedPositionMs); refreshControls()
        }
        dropdown(options, speedInput, R.string.video_editor_speed, 120)
        val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
        speedInput.setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, speeds.map { "$it×" }))
        speedInput.setOnItemClickListener { _, _, index, _ -> setSelectedSpeed(speeds[index]) }
        dropdown(options, resolutionInput, R.string.video_editor_resolution, 155)
        val resolutions = listOf(activity.getString(R.string.video_editor_preserve), "720p", "1080p", "4K")
        resolutionInput.setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, resolutions))
        resolutionInput.setText(resolutions.first(), false)
        resolutionInput.setOnItemClickListener { _, _, index, _ -> mutate { it.setOutputResolution(VideoOutputResolution.entries[index]) } }
        column.addView(HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(options, LayoutParams(-2, -2)) },
            LinearLayout.LayoutParams(-1, -2))
        val preview = FrameLayout(activity).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        aspect.addView(texture, FrameLayout.LayoutParams(-1, -1))
        preview.addView(aspect, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        column.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        playhead.contentDescription = activity.getString(R.string.video_editor_playhead)
        playhead.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) { seekTracking = true }
            override fun onStopTrackingTouch(slider: Slider) { seekTracking = false; seek(slider.value) }
        })
        playhead.addOnChangeListener { _, value, user -> if (user && !seekTracking) seek(value) }
        column.addView(playhead, LinearLayout.LayoutParams(-1, mediaDp(48)))
        range.contentDescription = activity.getString(R.string.video_editor_range)
        range.addOnSliderTouchListener(object : RangeSlider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: RangeSlider) { rangeTracking = true }
            override fun onStopTrackingTouch(slider: RangeSlider) { rangeTracking = false; commitRange() }
        })
        range.addOnChangeListener { _, _, user -> if (user && !syncing) {
            updateRangeLabel(); if (!rangeTracking) commitRange()
        } }
        column.addView(range, LinearLayout.LayoutParams(-1, mediaDp(48)))
        column.addView(rangeLabel, LinearLayout.LayoutParams(-1, -2))
        column.addView(exportProgress, LinearLayout.LayoutParams(-1, mediaDp(4)))
        column.addView(status, LinearLayout.LayoutParams(-1, -2))
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isExporting) exportOverlay.fitWindow(width, height)
        }
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                previewSurface = Surface(surface); attachOutput(width, height)
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { attachOutput(width, height) }
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                previewSurface?.let { previewPlayer?.clearVideoSurface(it); it.release() }
                previewSurface = null; return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        refreshControls()
        addClip(source, title, initial = true)
        main.post(ticker)
    }

    private fun action(parent: LinearLayout, label: Int, icon: Int, click: () -> Unit) =
        materialIconAction(activity, activity.getString(label), icon, click).also { parent.addView(it) }

    private fun dropdown(parent: LinearLayout, input: MaterialAutoCompleteTextView, label: Int, width: Int) {
        input.contentDescription = activity.getString(label)
        parent.addView(TextInputLayout(activity).apply {
            hint = activity.getString(label); endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU; addView(input)
        }, LinearLayout.LayoutParams(mediaDp(width), -2).apply { marginEnd = mediaDp(8) })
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
                    if (initial) { project = project.add(clip).let { it.markExported(it.revision, it.clips, it.outputResolution) }; rebuildPreview(); refreshControls() }
                    else mutate { it.add(clip) }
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
            rebuildPreview(); refreshControls()
        } catch (failure: IllegalArgumentException) { status.text = failure.localizedMessage }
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
        rebuildPreview(); refreshControls()
    }
    fun redo() {
        if (future.isEmpty()) return
        previous.addLast(project)
        val snapshot = future.removeLast()
        project = snapshot.copy(revision = project.revision + 1, savedRevision = project.savedRevision,
            savedClips = project.savedClips, savedOutputResolution = project.savedOutputResolution)
        rebuildPreview(); refreshControls()
    }

    private fun commitRange() {
        val clip = project.selected ?: return
        val values = range.values
        val start = (values[0] * 1_000_000).toLong().coerceAtLeast(0)
        val end = (values[1] * 1_000_000).toLong().coerceAtMost(clip.sourceDurationUs)
        trimSelected(start, end)
    }

    private fun seek(seconds: Float) {
        savedPositionMs = (seconds * 1000).toLong()
        previewPlayer?.seekTo(savedPositionMs)
    }

    private fun rebuildPreview() {
        if (!foreground || disposed) return
        if (project.clips.isEmpty()) { previewPlayer?.stop(); return }
        if (previewPlayer == null) {
            previewPlayer = CompositionPlayer.Builder(activity).setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .build().apply {
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            status.text = activity.getString(R.string.video_editor_preview_failed, error.errorCodeName)
                        }
                        override fun onIsPlayingChanged(isPlaying: Boolean) { texture.keepScreenOn = isPlaying && foreground; updatePlayButton() }
                    })
                }
        }
        aspect.setAspectRatio(project.outputSize.let { it.width.toFloat() / it.height })
        val player = requireNotNull(previewPlayer)
        player.setComposition(VideoCompositionFactory.create(project), savedPositionMs.coerceAtMost(project.durationUs / 1000))
        attachOutput(texture.width, texture.height)
        player.prepare()
        if (wantsPlayback) player.play() else player.pause()
    }

    private fun attachOutput(width: Int, height: Int) {
        if (width > 0 && height > 0) previewSurface?.let { previewPlayer?.setVideoSurface(it, Size(width, height)) }
    }

    private fun refreshControls() {
        syncing = true
        val labels = project.clips.mapIndexed { index, clip -> "${index + 1} · ${clip.displayName} · ${time(clip.outputDurationUs)}" }
        clipInput.setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, labels))
        val selectedIndex = project.clips.indexOfFirst { it.id == project.selectedClipId }
        clipInput.setText(labels.getOrNull(selectedIndex).orEmpty(), false)
        resolutionInput.setText(if (project.outputResolution == VideoOutputResolution.Preserve)
            activity.getString(R.string.video_editor_preserve) else listOf("", "720p", "1080p", "4K")[project.outputResolution.ordinal], false)
        val clip = project.selected
        range.isEnabled = clip != null; speedInput.isEnabled = clip != null
        if (clip != null) {
            // Set values before reducing valueTo, so no old thumb lies outside the new bounds.
            range.values = listOf(0f, 0f)
            range.valueTo = (clip.sourceDurationUs / 1_000_000f).coerceAtLeast(0.001f)
            range.values = listOf(clip.startUs / 1_000_000f, clip.endUs / 1_000_000f)
            speedInput.setText("${clip.speed}×", false)
        }
        playhead.value = 0f
        playhead.valueTo = (project.durationUs / 1_000_000f).coerceAtLeast(0.001f)
        playhead.value = (savedPositionMs / 1000f).coerceIn(0f, playhead.valueTo)
        playhead.isEnabled = project.clips.isNotEmpty()
        exportButton.isEnabled = isExporting || (project.clips.isNotEmpty() && onPickExportTarget != null)
        exportButton.text = activity.getString(if (isExporting) R.string.video_editor_cancel else R.string.video_editor_export)
        undoButton.isEnabled = previous.isNotEmpty(); redoButton.isEnabled = future.isNotEmpty()
        syncing = false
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
        playButton.setIconResource(if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24)
        playButton.contentDescription = activity.getString(if (playing) R.string.media_pause else R.string.media_play)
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
            main.removeCallbacks(ticker)
            previewPlayer?.let { savedPositionMs = it.currentPosition; it.release() }
            previewPlayer = null; texture.keepScreenOn = false
        } else { rebuildPreview(); main.post(ticker) }
    }

    override fun dispose() {
        if (disposed) return
        disposed = true; cancelExport(); pendingAfterExport = null
        main.removeCallbacks(ticker); importer.shutdownNow()
        previewPlayer?.release(); previewPlayer = null
        previewSurface?.release(); previewSurface = null
        texture.keepScreenOn = false; texture.surfaceTextureListener = null
        removeAllViews()
    }

    private fun time(us: Long): String {
        val ms = us / 1000
        return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)
    }
}
