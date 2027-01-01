package io.github.androiddesktop.media

import android.app.Activity
import android.net.Uri
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.SystemClock
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogItem
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.R
import io.github.ivorisnoob.smoothmotion.media3.FrameInterpolationStatus
import io.github.ivorisnoob.smoothmotion.media3.SmoothMotion
import io.github.ivorisnoob.smoothmotion.media3.SmoothMotionConfig
import io.github.ivorisnoob.smoothmotion.ui.bindSmoothMotion
import io.github.ivorisnoob.smoothmotion.ui.unbindSmoothMotion
import java.util.Locale
import kotlin.math.max

/**
 * Media3 local/content URI player.
 *
 * Uses the AndroidX Media3 ExoPlayer/PlayerView contracts published under Apache-2.0:
 * https://github.com/androidx/media
  * Playback, decoder and track selection implementations are supplied by Media3 itself.
 */
@OptIn(UnstableApi::class)
class NativeMediaPlayerPanel(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val source: Uri,
    private val title: String,
    private val audioOnly: Boolean,
    private val onPickClip: (((Uri, String) -> Unit) -> Unit)? = null,
    private val onPickExportTarget: ((String, (Uri) -> Unit) -> Unit)? = null,
) : BuiltinMediaPanel(activity), BuiltinDisplayTarget {
    private lateinit var playbackColumn: LinearLayout
    private var videoEditor: NativeVideoEditorPanel? = null
    private var playbackPositionBeforeEdit = 0L
    override val hasUnsavedChanges get() = videoEditor?.hasUnsavedChanges == true
    private val playerView = (LayoutInflater.from(activity)
        .inflate(R.layout.androiddesktop_media_player_view, null, false) as PlayerView).apply {
        useController = false
        contentDescription = title
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        setShutterBackgroundColor(Material3Tokens.SurfaceContainerLowest)
    }
    private val status = statusLabel(activity)
    private val error = statusLabel(activity).apply {
        setTextColor(Material3Tokens.Error)
        visibility = View.GONE
    }
    private val timeBar = DefaultTimeBar(activity).apply {
        setPlayedColor(Material3Tokens.Primary)
        setScrubberColor(Material3Tokens.Primary)
        setBufferedColor(Material3Tokens.Outline)
        setUnplayedColor(Material3Tokens.SurfaceContainerHighest)
        isEnabled = false
    }
    private var scrubPositionMs = 0L
    private var scrubStartMs = 0L
    private val elapsed = statusLabel(activity).apply { text = "0:00" }
    private val duration = statusLabel(activity).apply { text = "0:00" }
    private lateinit var playButton: MaterialButton
    private lateinit var muteButton: MaterialButton
    private lateinit var repeatButton: MaterialButton
    private lateinit var speedButton: MaterialButton
    private lateinit var tracksButton: MaterialButton
    private lateinit var retryButton: MaterialButton
    private var disposed = false
    private var foreground = true
    private var userWantsPlayback = true
    private var muted = false
    private var volumeBeforeMute = 1f
    private var tracking = false
    private var resumeAfterScrub = false
    private var scrubbingWithPlayer = false
    private var scrubFrames: VideoScrubFramePreview? = null
    private var scrubHandoffGeneration = 0L
    private var cancelScrubHandoff: (() -> Unit)? = null
    private var completeScrubHandoff: (() -> Unit)? = null
    private val scrubOverlay = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        visibility = View.GONE
    }
    private val audioStage = mediaColumn(activity)
    internal override val workbench = MediaWorkbench(
        activity, if (audioOnly) audioStage else playerView,
        allowSidePane = false, initiallyVisible = audioOnly,
    )
    private val desktopControls = toolStrip(activity)
    private val desktopStrip = desktopControls.scrollingRow()
    private val headerOptions = mediaRow(activity)
    private val transport = MobileTransport(activity, audioOnly)
    private val options = mediaRow(activity)
    private val optionStrip = options.scrollingRow().apply { visibility = View.GONE }
    private val rateOptions = mediaRow(activity)
    private val rateStrip = rateOptions.scrollingRow().apply { visibility = View.GONE }
    private val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    private var playbackMode: DesktopDisplayMode? = null
    private var optionsOpen = false
    private var ratesOpen = false
    private lateinit var seekBack: MaterialButton
    private lateinit var seekForward: MaterialButton
    private lateinit var moreButton: MaterialButton
    private var pictureButton: MaterialButton? = null
    private var audioHeading: TextView? = null
    private var artworkIcon: ImageView? = null
    private var saturation = 1f
    private var videoUpscale = false
    private var preferredRate = 0f
    private var frameRateSurface: Surface? = null
    private val ticker = object : Runnable {
        override fun run() {
            if (!disposed && foreground) {
                updateProgress()
                postDelayed(this, if (player.isPlaying) 250L else 1000L)
            }
        }
    }
    private val player = ExoPlayer.Builder(activity)
        .build().apply {
            val attributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (audioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            setAudioAttributes(attributes, true)
        }
    private val smoothMotion = if (audioOnly) null else
        SmoothMotion.create(activity, SmoothMotionConfig(enabled = false, maxFps = 60))
    private val coverLoader by lazy {
        DataSourceBitmapLoader.Builder(activity.applicationContext).setMaximumOutputDimension(600).build()
    }
    private var coverRequest: java.util.concurrent.Future<*>? = null
    private val volume = Slider(activity).apply {
        contentDescription = "播放音量"
        value = 1f
        setLabelFormatter { "${(it * 100).toInt()}%" }
        DesktopCapsuleControls.styleCapsuleSlider(this)
        addOnChangeListener { _, level, user ->
            if (user) {
                muted = level == 0f
                if (!muted) volumeBeforeMute = level
                player.volume = level
                updateButtons()
            }
        }
    }

    init {
        smoothMotion?.let {
            player.setVideoEffects(if (it.isSupported) listOf(it.effect) else emptyList())
            it.attach(player)
        }
        setBackgroundColor(Material3Tokens.Surface)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        playbackColumn = column
        addView(column, LayoutParams(-1, -1))

        column.addView(workbench, LinearLayout.LayoutParams(-1, -1))
        workbench.installMobileBar(transport)
        val deck = workbench.tools
        if (audioOnly) {
            val heading = TextView(activity).apply {
                text = title
                textSize = 17f
                setTextColor(Material3Tokens.OnSurface)
                gravity = Gravity.CENTER_VERTICAL
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(mediaDp(18), mediaDp(10), mediaDp(18), mediaDp(4))
            }
            audioHeading = heading
            audioStage.addView(heading, LinearLayout.LayoutParams(-1, mediaDp(48)))
            val artwork = mediaColumn(activity).apply {
                gravity = Gravity.CENTER
                setBackgroundColor(Material3Tokens.SurfaceContainer)
            }
            val icon = ImageView(activity).apply {
                imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
                contentDescription = activity.getString(R.string.media_player_audio)
            }
            artworkIcon = icon
            artwork.addView(icon, LinearLayout.LayoutParams(mediaDp(80), mediaDp(80)))
            artwork.addView(TextView(activity).apply {
                text = activity.getString(R.string.media_player_audio)
                textSize = 14f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2))
            audioStage.addView(artwork, LinearLayout.LayoutParams(-1, 0, 1f))
            deck.addView(status, LinearLayout.LayoutParams(-1, -2))
        } else {
            playerView.player = player
            smoothMotion?.let { playerView.bindSmoothMotion(it) }
            playerView.addView(scrubOverlay, FrameLayout.LayoutParams(-1, -1))
            playerView.setOnClickListener { workbench.showTools(!workbench.toolsVisible) }
            val gestures = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onSingleTapConfirmed(e: MotionEvent) = playerView.performClick()
                override fun onLongPress(e: MotionEvent) { showPictureControls() }
            })
            playerView.setOnTouchListener { _, event -> gestures.onTouchEvent(event); true }
        }
        deck.addView(error, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        val progressRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(mediaDp(8), 0, mediaDp(8), 0)
        }
        fun clock(label: TextView) {
            if (!audioOnly) {
                label.setPadding(mediaDp(6), 0, mediaDp(6), 0)
                label.setSingleLine()
                label.maxWidth = mediaDp(84)
                label.typeface = android.graphics.Typeface.MONOSPACE
            }
            progressRow.addView(label, LinearLayout.LayoutParams(
                if (audioOnly) mediaDp(70) else -2,
                if (audioOnly) mediaDp(42) else -2,
            ))
        }
        clock(elapsed)
        progressRow.addView(timeBar, LinearLayout.LayoutParams(0, mediaDp(48), 1f))
        clock(duration)
        deck.addView(progressRow)

        playButton = materialIconAction(activity, activity.getString(R.string.media_pause), io.github.androiddesktop.R.drawable.ic_pause_24) {
            userWantsPlayback = !userWantsPlayback
            if (userWantsPlayback) {
                if (player.playbackState == Player.STATE_ENDED) {
                    clearScrubPreview()
                    player.seekTo(0L)
                }
                if (foreground) player.play()
            } else {
                player.pause()
            }
            updateButtons()
        }
        seekBack = materialIconAction(activity, activity.getString(R.string.media_seek_back), io.github.androiddesktop.R.drawable.ic_skip_previous_24) {
            clearScrubPreview()
            player.seekTo(max(0L, player.currentPosition - 10_000L))
            updateProgress()
        }
        seekForward = materialIconAction(activity, activity.getString(R.string.media_seek_forward), io.github.androiddesktop.R.drawable.ic_skip_next_24) {
            clearScrubPreview()
            val maxPosition = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            val target = player.currentPosition + 10_000L
            player.seekTo(if (maxPosition != null) target.coerceAtMost(maxPosition) else target)
            updateProgress()
        }
        muteButton = materialIconAction(activity, activity.getString(R.string.media_mute), io.github.androiddesktop.R.drawable.ic_volume_off_24) {
            muted = !muted
            player.volume = if (muted) 0f else volumeBeforeMute
            volume.value = player.volume
            updateButtons()
        }
        repeatButton = materialIconAction(activity, activity.getString(R.string.media_repeat_off), io.github.androiddesktop.R.drawable.ic_repeat_24) {
            player.repeatMode = if (player.repeatMode == Player.REPEAT_MODE_OFF) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            updateButtons()
        }
        speedButton = materialIconAction(activity, activity.getString(R.string.media_speed) + " 1×", io.github.androiddesktop.R.drawable.ic_speed_24) {
            showSpeedMenu()
        }
        tracksButton = materialIconAction(activity, activity.getString(R.string.media_tracks), io.github.androiddesktop.R.drawable.ic_tune_24) {
            showTracks()
        }
        moreButton = materialIconAction(activity, "更多播放选项", R.drawable.ic_more_horiz_24) {
            optionsOpen = !optionsOpen
            ratesOpen = false
            showPlaybackOptions()
        }
        if (!audioOnly) {
            desktopControls.gravity = Gravity.CENTER
            pictureButton = materialIconAction(activity, "画面与播放", R.drawable.ic_palette_24, ::showPictureControls)
            workbench.onWindowToolsAttached = { if (!workbench.mobile) floatVideoActions() }
            val edit = materialIconAction(activity, activity.getString(R.string.video_editor_edit),
                R.drawable.ic_content_cut_24, ::beginEditing).asMediaPrimary()
            val header = mediaHeading(activity, title, status, end = edit)
            header.addView(headerOptions, 1, LinearLayout.LayoutParams(-2, -2))
            deck.addView(desktopStrip)
            deck.addView(header)
        } else {
            // Museeks Header.tsx and PlayerControls.tsx, 4399bd25390aceb99709ec43d28f636764168b3e.
            desktopControls.setPadding(mediaDp(10), mediaDp(1), mediaDp(10), mediaDp(1))
            column.addView(desktopStrip, 0, LinearLayout.LayoutParams(-1, mediaDp(50)))
            workbench.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        speeds.forEach { speed ->
            rateOptions.addView(mediaOption(activity, "${speed.toString().removeSuffix(".0")}×") {
                player.setPlaybackSpeed(speed)
                ratesOpen = false
                showPlaybackOptions()
                updateButtons()
            })
        }
        deck.addView(rateStrip)
        deck.addView(optionStrip)
        applyBuiltinMode(GlobalUiScale.mode(context))

        // 需求 10：本机解码器不支持的容器/编码（如 RMVB、部分 WMA/APE）交给系统播放器兜底。
        val systemOpen = materialAction(activity, "用系统应用打开") {
            if (!openMediaWithSystemApp(activity, source, title)) error.text = "没有可用的系统应用打开此媒体"
        }
        systemOpen.visibility = View.GONE
        deck.addView(systemOpen, LinearLayout.LayoutParams(-1, -2))
        val retry = materialAction(activity, activity.getString(R.string.media_retry)) {
            retryButton.visibility = View.GONE
            error.visibility = View.GONE
            systemOpen.visibility = View.GONE
            player.prepare()
            if (userWantsPlayback && foreground) player.play()
        }
        retryButton = retry
        retry.visibility = View.GONE
        // 重试按钮放在系统兜底之前，主按钮仍是「重试」。
        deck.addView(retry, deck.indexOfChild(systemOpen), LinearLayout.LayoutParams(-1, -2))
        timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                tracking = true
                scrubStartMs = player.currentPosition
                resumeAfterScrub = player.playWhenReady
                if (!audioOnly) player.pause()
                onScrubMove(timeBar, position)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                scrubPositionMs = position
                elapsed.text = formatTime(position)
                if (!audioOnly) {
                    if (scrubbingWithPlayer) player.seekTo(position) else requestScrubFrame(position)
                }
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubPositionMs = if (canceled) scrubStartMs else position
                finishScrub(resumePlayback = true)
                updateProgress()
            }
        })

        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (!audioOnly && videoSize.height > 0) {
                    workbench.contentAspect(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                if (audioOnly && !workbench.mobile && !disposed) loadDesktopCover(mediaMetadata.artworkData)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateButtons()
                playerView.keepScreenOn = isPlaying && !audioOnly && foreground
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                status.text = when (playbackState) {
                    Player.STATE_BUFFERING -> activity.getString(R.string.media_player_buffering)
                    Player.STATE_READY -> activity.getString(R.string.media_player_ready)
                    Player.STATE_ENDED -> activity.getString(R.string.media_player_ended)
                    else -> activity.getString(R.string.media_loading)
                }
                if (playbackState == Player.STATE_ENDED && player.repeatMode == Player.REPEAT_MODE_OFF) {
                    userWantsPlayback = false
                }
                updateProgress()
                updateButtons()
            }
            override fun onPlayerError(failure: PlaybackException) {
                clearScrubPreview()
                tracking = false
                if (scrubbingWithPlayer) player.setScrubbingModeEnabled(false)
                scrubbingWithPlayer = false
                resumeAfterScrub = false
                error.text = activity.getString(R.string.media_player_error) + ": " + failure.errorCodeName +
                    "。 " + activity.getString(R.string.media_retry)
                workbench.showTools(true)
                error.visibility = View.VISIBLE
                retryButton.visibility = View.VISIBLE
                systemOpen.visibility = View.VISIBLE
                status.text = activity.getString(R.string.media_player_error)
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (!audioOnly) {
                    val video = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                    if (video != null) {
                        val format = video.getTrackFormat((0 until video.length).first { video.isTrackSelected(it) })
                        if (format.width > 0 && format.height > 0) {
                            val ratio = format.width * format.pixelWidthHeightRatio / format.height
                            workbench.contentAspect(if (format.rotationDegrees % 180 == 0) ratio else 1f / ratio)
                        }
                    }
                }
                tracksButton.isEnabled = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO || it.type == C.TRACK_TYPE_TEXT }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                clearScrubPreview()
            }
        })
        status.text = activity.getString(R.string.media_loading)
        tracksButton.isEnabled = false
        player.setMediaItem(MediaItem.fromUri(source))
        player.prepare()
        player.playWhenReady = true
        updateButtons()
        startTicker()
    }

    /** Decode embedded covers off the UI thread. Never fetch a URL supplied by a media file. */
    private fun loadDesktopCover(data: ByteArray?) {
        val next = if (data != null) coverLoader.decodeBitmap(data) else
            coverLoader.loadBitmap(Uri.parse("asset:///media-ui-desktop/museeks/placeholder.png"))
        val previous = coverRequest
        coverRequest = next
        previous?.cancel(false)
        next.addListener({
            if (!disposed && !workbench.mobile && coverRequest === next) {
                try {
                    artworkIcon?.setImageBitmap(next.get())
                } catch (failure: java.util.concurrent.ExecutionException) {
                    android.util.Log.w("MediaCover", "封面不可用 ${failure.cause?.javaClass?.simpleName}")
                    if (data != null) loadDesktopCover(null)
                    else artworkIcon?.setImageResource(R.drawable.ic_music_note_24)
                }
            }
        }, ContextCompat.getMainExecutor(activity))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!workbench.mobile && videoEditor == null && event.hasNoModifiers()) {
            val action = when (keyCode) {
                KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> playButton
                KeyEvent.KEYCODE_M -> muteButton
                KeyEvent.KEYCODE_J -> seekBack
                KeyEvent.KEYCODE_L -> seekForward
                else -> null
            }
            if (action != null) {
                if (event.repeatCount == 0 || action === seekBack || action === seekForward) action.performClick()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun startTicker() {
        removeCallbacks(ticker)
        if (!disposed && foreground && videoEditor == null) post(ticker)
    }

    private fun requestScrubFrame(positionMs: Long) {
        val preview = scrubFrames ?: VideoScrubFramePreview(activity.applicationContext, source, scrubOverlay) {
            if (tracking && foreground && !disposed) {
                scrubbingWithPlayer = true
                cancelPendingScrubHandoff()
                scrubFrames?.cancel()
                player.setScrubbingModeEnabled(true)
                player.seekTo(scrubPositionMs)
            }
        }.also { scrubFrames = it }
        val durationMs = player.duration
        val targetMs = if (durationMs != C.TIME_UNSET && durationMs > 0) positionMs.coerceAtMost(durationMs - 1) else positionMs
        preview.request(targetMs, minOf(640, playerView.width.coerceAtLeast(1)), minOf(640, playerView.height.coerceAtLeast(1)))
    }

    private fun finishScrub(resumePlayback: Boolean) {
        if (!tracking) return
        tracking = false
        if (!audioOnly) {
            if (scrubbingWithPlayer) player.setScrubbingModeEnabled(false)
            scrubbingWithPlayer = false
        }
        val targetMs = scrubPositionMs
        if (audioOnly) player.seekTo(targetMs) else seekWithScrubHandoff(targetMs)
        if (resumePlayback && resumeAfterScrub && foreground && userWantsPlayback) player.play()
        resumeAfterScrub = false
    }

    private fun cancelPendingScrubHandoff() {
        scrubHandoffGeneration++
        cancelScrubHandoff?.invoke()
        cancelScrubHandoff = null
        completeScrubHandoff = null
    }

    private fun clearScrubPreview() {
        cancelPendingScrubHandoff()
        scrubFrames?.cancel()
    }

    private fun seekWithScrubHandoff(targetMs: Long) {
        val preview = scrubFrames
        if (targetMs == player.currentPosition && cancelScrubHandoff != null) {
            completeScrubHandoff?.invoke()
            return
        }
        cancelPendingScrubHandoff()
        val texture = playerView.videoSurfaceView as? TextureView
        val previous = texture?.surfaceTextureListener
        if (preview == null || scrubOverlay.visibility != View.VISIBLE || texture == null ||
            previous == null || !texture.isAvailable || targetMs == player.currentPosition
        ) {
            preview?.cancel()
            player.seekTo(targetMs)
            return
        }

        val generation = scrubHandoffGeneration
        var fenceMs: Long? = null
        var renderedMs: Long? = null
        var textureUpdatedMs: Long? = null
        fun completeIfDisplayed() {
            val fence = fenceMs ?: return
            val rendered = renderedMs ?: return
            val updated = textureUpdatedMs ?: return
            if (!tracking && generation == scrubHandoffGeneration && rendered >= fence && updated >= rendered) {
                cancelPendingScrubHandoff()
                preview.cancel()
            }
        }
        val analytics = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (generation != scrubHandoffGeneration) return
                renderedMs = renderTimeMs
                completeIfDisplayed()
            }
        }
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) =
                previous.onSurfaceTextureAvailable(surface, width, height)
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) =
                previous.onSurfaceTextureSizeChanged(surface, width, height)
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                clearScrubPreview()
                return previous.onSurfaceTextureDestroyed(surface)
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                previous.onSurfaceTextureUpdated(surface)
                if (generation == scrubHandoffGeneration) {
                    textureUpdatedMs = SystemClock.elapsedRealtime()
                    completeIfDisplayed()
                }
            }
        }
        val handoffTimeout = Runnable {
            if (generation == scrubHandoffGeneration) {
                cancelPendingScrubHandoff()
                if (!tracking) preview.cancel()
            }
        }
        cancelScrubHandoff = {
            removeCallbacks(handoffTimeout)
            player.removeAnalyticsListener(analytics)
            if (texture.surfaceTextureListener === listener) texture.surfaceTextureListener = previous
        }
        completeScrubHandoff = ::completeIfDisplayed
        texture.surfaceTextureListener = listener
        player.addAnalyticsListener(analytics)
        postDelayed(handoffTimeout, 2_000L)
        player.seekTo(targetMs)
        // Messages and seeks run in order on Media3's playback thread; old first-frame events
        // must not complete a handoff for a newer drag.
        player.createMessage { _, _ ->
            val time = SystemClock.elapsedRealtime()
            post {
                if (generation == scrubHandoffGeneration) {
                    fenceMs = time
                    completeIfDisplayed()
                }
            }
        }.send()
    }

    private fun floatVideoActions() {
        val column = mediaColumn(activity)
        val actions = listOfNotNull(playButton, seekBack, seekForward, muteButton, speedButton,
            repeatButton, tracksButton, pictureButton)
        actions.forEach { button ->
            (button.parent as? android.view.ViewGroup)?.removeView(button)
            column.addView(button.asFloatingMediaButton())
        }
        workbench.outsideTools.addView(column, FrameLayout.LayoutParams(-1, -2))
        headerOptions.visibility = GONE
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        videoEditor?.applyBuiltinMode(mode)
        if (playbackMode == mode) return
        playbackMode = mode
        workbench.applyMode(mode)
        val mobile = mode == DesktopDisplayMode.Android
        isFocusable = !mobile
        desktopStrip.visibility = if (mobile) View.GONE else View.VISIBLE
        headerOptions.visibility = desktopStrip.visibility
        // Move only the actions. The player, scrub surface and timeline stay attached.
        (workbench.outsideTools.getChildAt(0) as? LinearLayout)?.removeAllViews()
        workbench.outsideTools.removeAllViews()
        desktopControls.removeAllViews()
        headerOptions.removeAllViews()
        transport.removeAllViews()
        options.removeAllViews()
        audioHeading?.let { heading ->
            (heading.parent as? LinearLayout)?.removeView(heading)
            heading.gravity = if (mobile) Gravity.CENTER else Gravity.CENTER_VERTICAL
            heading.textSize = if (mobile) 22f else 17f
            status.gravity = if (mobile) Gravity.CENTER else Gravity.CENTER_VERTICAL
            val container = if (mobile) workbench.tools else audioStage
            container.addView(heading, 0, LinearLayout.LayoutParams(-1, if (mobile) -2 else mediaDp(48)))
        }
        artworkIcon?.apply {
            imageTintList = if (mobile) android.content.res.ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer) else null
            if (mobile) {
                coverRequest?.cancel(false)
                coverRequest = null
                setImageResource(R.drawable.ic_music_note_24)
            } else {
                setImageDrawable(null)
                loadDesktopCover(player.mediaMetadata.artworkData)
            }
            background = if (mobile) Material3Tokens.surface(Material3Tokens.PrimaryContainer, 32) else null
            val inset = mediaDp(if (mobile) 24 else 12)
            setPadding(inset, inset, inset, inset)
            scaleType = if (mobile) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_INSIDE
            layoutParams = if (mobile) LinearLayout.LayoutParams(mediaDp(136), mediaDp(136))
                else LinearLayout.LayoutParams(-1, 0, 1f)
        }
        fun put(row: LinearLayout, button: MaterialButton, w: Int = 48, h: Int = 48) {
            DesktopCapsuleControls.installPressFeedback(button)
            row.addView(button, LinearLayout.LayoutParams(mediaDp(w), mediaDp(h)).apply {
                if (!mobile) marginEnd = mediaDp(2)
            })
        }
        if (mobile) {
            seekBack.iconSize = muteButton.iconSize
            seekForward.iconSize = muteButton.iconSize
            put(transport, muteButton)
            put(transport, seekBack)
            put(transport, playButton.asMediaPrimary())
            put(transport, seekForward)
            put(transport, moreButton)
            put(options, repeatButton, 56, 56)
            put(options, speedButton, 56, 56)
            put(options, tracksButton, 56, 56)
            pictureButton?.let { put(options, it, 56, 56) }
        } else {
            playButton.iconSize = seekBack.iconSize
            if (audioOnly) {
                playButton.backgroundTintList = seekBack.backgroundTintList
                playButton.iconTint = seekBack.iconTint
                seekBack.iconSize = mediaDp(16)
                seekForward.iconSize = mediaDp(16)
                playButton.iconSize = mediaDp(28)
                put(desktopControls, seekBack)
                put(desktopControls, playButton)
                put(desktopControls, seekForward)
                put(desktopControls, muteButton)
                desktopControls.addView(volume, LinearLayout.LayoutParams(mediaDp(120), mediaDp(48)))
                put(desktopControls, repeatButton)
                put(desktopControls, speedButton)
                put(desktopControls, tracksButton)
            } else {
                put(desktopControls, muteButton)
                put(desktopControls, seekBack)
                put(desktopControls, playButton.asMediaPrimary(), 68, 52)
                put(desktopControls, seekForward)
                put(desktopControls, speedButton)
                desktopControls.addView(volume, LinearLayout.LayoutParams(mediaDp(120), mediaDp(48)))
                put(headerOptions, repeatButton)
                put(headerOptions, tracksButton)
                pictureButton?.let { put(headerOptions, it) }
            }
        }
        if (!audioOnly && !mobile && workbench.windowTools) floatVideoActions()
        showPlaybackOptions()
        updateButtons()
    }

    private fun showPlaybackOptions() {
        val expanded = workbench.mobile && optionsOpen
        optionStrip.visibility = if (expanded) View.VISIBLE else View.GONE
        rateStrip.visibility = if (expanded && ratesOpen) View.VISIBLE else View.GONE
        moreButton.isSelected = expanded
        moreButton.setIconResource(if (expanded) R.drawable.ic_close_24 else R.drawable.ic_more_horiz_24)
        updateIconLabel(moreButton, if (expanded) "收起播放选项" else "更多播放选项")
        if (expanded) {
            if (ratesOpen) rateOptions.selectMediaItem(speeds.indexOf(player.playbackParameters.speed))
            workbench.reveal(if (ratesOpen) rateStrip else optionStrip)
        }
    }

    override fun handleMobileBack(): Boolean {
        if (!workbench.mobile) return false
        videoEditor?.let { return it.handleMobileBack() }
        when {
            !workbench.toolsVisible -> workbench.showTools(true)
            ratesOpen -> {
                ratesOpen = false
                showPlaybackOptions()
            }
            optionsOpen -> {
                optionsOpen = false
                showPlaybackOptions()
            }
            else -> return false
        }
        return true
    }

    fun beginEditing() {
        if (audioOnly || disposed || videoEditor != null) return
        finishScrub(resumePlayback = false)
        clearScrubPreview()
        playbackPositionBeforeEdit = player.currentPosition
        player.pause(); player.stop(); playerView.unbindSmoothMotion(); playerView.player = null
        removeCallbacks(ticker)
        // 播放视图 ↔ 视频剪辑器用渐隐切换，避免整块画布硬跳。
        MaterialSurfaceControls.crossFade(this) { playbackColumn.visibility = View.GONE }
        val editor = NativeVideoEditorPanel(activity, dialogs, source, title, onPickClip, onPickExportTarget) {
            videoEditor?.dispose(); videoEditor?.let { removeView(it) }; videoEditor = null
            MaterialSurfaceControls.crossFade(this) { playbackColumn.visibility = View.VISIBLE }
            playerView.player = player
            smoothMotion?.let { playerView.bindSmoothMotion(it) }
            player.setMediaItem(MediaItem.fromUri(source)); player.prepare(); player.seekTo(playbackPositionBeforeEdit)
            player.playWhenReady = foreground && userWantsPlayback
            startTicker()
        }
        videoEditor = editor
        editor.applyBuiltinMode(requireNotNull(playbackMode))
        addView(editor, LayoutParams(-1, -1))
        editor.setForeground(foreground)
    }

    fun cancelExportSelection() { videoEditor?.cancelExportSelection() }

    /**
     * 桌面拖放入口：已进入剪辑模式时，把视频/音频文件追加为时间线片段。
     * 返回 true 表示本面板已接管；false 时宿主继续走原有的「打开新窗口」逻辑。
     */
    fun receiveDroppedFile(file: java.io.File, title: String): Boolean {
        if (disposed || !file.isFile) return false
        val kind = BuiltinMediaKind.detect(title)
        if (kind != BuiltinMediaKind.Video && kind != BuiltinMediaKind.Audio) return false
        val editor = videoEditor ?: return false
        return try {
            editor.addClip(Uri.fromFile(file), title)
            DesktopFeedback.show(this, "已添加片段：$title")
            true
        } catch (failure: Exception) {
            DesktopFeedback.show(this, "添加片段失败：${failure.localizedMessage ?: title}")
            false
        }
    }

    override fun confirmClose(close: () -> Unit) { videoEditor?.confirmClose(close) ?: close() }

    private fun updateProgress() {
        val maxMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        timeBar.setDuration(maxMs)
        timeBar.setBufferedPosition(player.bufferedPosition)
        timeBar.isEnabled = maxMs > 0
        if (!tracking) {
            val time = player.currentPosition.coerceAtLeast(0L)
            timeBar.setPosition(time)
            elapsed.text = formatTime(time)
        }
        duration.text = if (maxMs > 0) formatTime(maxMs) else "--:--"
    }

    private fun updateButtons() {
        val playing = player.isPlaying
        playButton.setIconResource(
            if (playing) io.github.androiddesktop.R.drawable.ic_pause_24
            else io.github.androiddesktop.R.drawable.ic_play_arrow_24
        )
        updateIconLabel(playButton, activity.getString(if (playing) R.string.media_pause else R.string.media_play))
        updateIconLabel(muteButton, activity.getString(if (muted) R.string.media_unmute else R.string.media_mute))
        updateIconLabel(
            repeatButton,
            activity.getString(if (player.repeatMode == Player.REPEAT_MODE_ONE) R.string.media_repeat_one else R.string.media_repeat_off),
        )
        muteButton.setIconResource(if (muted) R.drawable.ic_volume_off_24 else R.drawable.ic_volume_up_24)
        val looping = player.repeatMode == Player.REPEAT_MODE_ONE
        repeatButton.isSelected = looping
        repeatButton.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (looping) Material3Tokens.PrimaryContainer
            else if (workbench.windowTools && !workbench.mobile) Material3Tokens.SurfaceContainerHigh
            else android.graphics.Color.TRANSPARENT,
        )
        repeatButton.iconTint = android.content.res.ColorStateList.valueOf(
            if (looping) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurfaceVariant,
        )
        if (!audioOnly && player.playbackState == Player.STATE_READY) {
            val format = player.videoFormat
            val resolution = if (format != null && format.width > 0 && format.height > 0)
                "${format.width} × ${format.height}" else activity.getString(R.string.media_player_ready)
            status.text = "$resolution  ·  ${player.playbackParameters.speed}×"
        }
        updateIconLabel(speedButton, activity.getString(R.string.media_speed) + " " + player.playbackParameters.speed + "×")
    }

    /** 纯图标按钮的可访问描述与 tooltip 同步，视觉上不再显示文字。 */
    private fun updateIconLabel(button: MaterialButton, label: String) {
        button.contentDescription = label
        if (android.os.Build.VERSION.SDK_INT >= 26) button.tooltipText = label
    }

    private fun showSpeedMenu() {
        if (workbench.mobile) {
            ratesOpen = !ratesOpen
            showPlaybackOptions()
            return
        }
        io.github.androiddesktop.KotlinDesignActionMenu.show(speedButton, speeds.mapIndexed { index, speed ->
            io.github.androiddesktop.KotlinDesignActionMenu.Item(index, "${speed}×") {
                player.setPlaybackSpeed(speed)
                updateButtons()
            }
        })
    }

    private fun showTracks() {
        val tracks = player.currentTracks.groups
        val items = mutableListOf<DesktopMaterialDialogItem>()
        for (type in intArrayOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
            val grouped = tracks.filter { it.type == type && it.isSupported }
            if (grouped.isEmpty()) continue
            val label = activity.getString(if (type == C.TRACK_TYPE_AUDIO) R.string.media_audio_track else R.string.media_subtitle_track)
            items += DesktopMaterialDialogItem(label + " · " + activity.getString(R.string.media_track_auto), {
                changeTrack(type, null, null)
            })
            if (type == C.TRACK_TYPE_TEXT) {
                items += DesktopMaterialDialogItem(label + " · " + activity.getString(R.string.media_track_off), {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(type).setTrackTypeDisabled(type, true).build()
                })
            }
            grouped.forEach { group ->
                for (index in 0 until group.length) {
                    if (!group.isTrackSupported(index)) continue
                    val format = group.getTrackFormat(index)
                    val detail = format.label ?: format.language ?: format.sampleMimeType ?: (index + 1).toString()
                    val checked = if (group.isTrackSelected(index)) "✓ " else ""
                    items += DesktopMaterialDialogItem(label + " · " + checked + detail, {
                        changeTrack(type, group, index)
                    })
                }
            }
        }
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = activity.getString(R.string.media_tracks),
                message = if (items.isEmpty()) activity.getString(R.string.media_track_empty) else null,
                items = items,
                preferredWidthDp = 480,
                preferredHeightDp = 440,
                positiveAction = DesktopMaterialDialogAction("close", activity.getString(R.string.media_close)),
            ),
        )
    }

    private fun changeTrack(type: Int, group: Tracks.Group?, index: Int?) {
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type).setTrackTypeDisabled(type, false)
        if (group != null && index != null) {
            builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, listOf(index)))
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun showPictureControls() {
        workbench.showTools(true)
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(mediaDp(16), 0, mediaDp(16), 0) }
        content.addView(statusLabel(activity).apply { text = activity.getString(R.string.media_saturation) })
        content.addView(Slider(activity).apply {
            DesktopCapsuleControls.styleCapsuleSlider(this)
            valueFrom = 0f; valueTo = 2f; value = saturation
            contentDescription = activity.getString(R.string.media_saturation)
            addOnChangeListener { _, value, user -> if (user) {
                saturation = value
                val texture = playerView.videoSurfaceView as? TextureView
                val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(value) }) }
                texture?.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
                scrubOverlay.colorFilter = paint.colorFilter
            } }
        })
        content.addView(statusLabel(activity).apply {
            text = "显示刷新率偏好，设备可能忽略此设置"
        })
        val rates = listOf(0f, 24f, 30f, 60f)
        val rateChoices = mediaRow(activity)
        rates.forEach { rate ->
            rateChoices.addView(mediaOption(activity, if (rate == 0f) "自动" else "${rate.toInt()} Hz") {
                if (Build.VERSION.SDK_INT >= 30) {
                    val texture = playerView.videoSurfaceView as? TextureView
                    val surfaceTexture = texture?.surfaceTexture
                    if (surfaceTexture != null) {
                        rateChoices.selectMediaItem(rates.indexOf(rate))
                        preferredRate = rate
                        frameRateSurface?.release()
                        frameRateSurface = Surface(surfaceTexture).also {
                            it.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                        }
                    }
                }
            })
        }
        if (Build.VERSION.SDK_INT >= 30) {
            content.addView(rateChoices.scrollingRow())
            rateChoices.selectMediaItem(rates.indexOf(preferredRate))
        }
        val format = player.videoFormat
        val width = format?.width ?: 0
        val height = format?.height ?: 0
        val canUpscale = width > 0 && height > 0 &&
            maxOf(width, height) <= 1920 && minOf(width, height) <= 1080 &&
            !ColorInfo.isTransferHdr(format?.colorInfo)
        content.addView(com.google.android.material.materialswitch.MaterialSwitch(activity).apply {
            text = "2× FSR EASU 空间放大（GPU）"
            isChecked = videoUpscale
            isEnabled = canUpscale || videoUpscale
            setOnCheckedChangeListener { _, enabled ->
                val position = player.currentPosition
                val shouldPlay = userWantsPlayback && this@NativeMediaPlayerPanel.foreground
                player.stop()
                val effects = mutableListOf<androidx.media3.common.Effect>()
                if (enabled) effects += FsrEasuEffect()
                smoothMotion?.takeIf { it.isSupported }?.let { effects += it.effect }
                player.setVideoEffects(effects)
                videoUpscale = enabled
                player.prepare()
                player.seekTo(position)
                player.playWhenReady = shouldPlay
            }
        })
        content.addView(statusLabel(activity).apply {
            text = "FSR EASU 2× 单帧放大，适用于 1080p 及以下的 SDR 视频。"
        })
        smoothMotion?.let { motion ->
            content.addView(com.google.android.material.materialswitch.MaterialSwitch(activity).apply {
                text = "实时视频插帧（GPU，最高 60 fps）"
                isChecked = motion.enabled
                isEnabled = motion.isSupported
                setOnCheckedChangeListener { _, checked -> motion.enabled = checked }
            })
            content.addView(statusLabel(activity).apply {
                val listener = object : SmoothMotion.Listener {
                    override fun onStatusChanged(status: FrameInterpolationStatus) {
                        text = when (status) {
                            FrameInterpolationStatus.Disabled -> "插帧已关闭"
                            FrameInterpolationStatus.NeedsRestart -> "需重新打开视频才能启用插帧"
                            FrameInterpolationStatus.Measuring -> "正在检测视频帧率"
                            is FrameInterpolationStatus.Active -> "插帧运行中：${status.sourceFps} → ${status.outputFps} fps"
                            is FrameInterpolationStatus.NotNeeded -> "源视频已达 ${status.playingFps} fps，无需插帧"
                            FrameInterpolationStatus.Live -> "直播视频暂不插帧"
                            FrameInterpolationStatus.Hdr -> "HDR 视频暂不插帧"
                            FrameInterpolationStatus.Hot -> "设备温度较高，暂停插帧"
                            FrameInterpolationStatus.BatterySaver -> "省电模式下暂停插帧"
                            FrameInterpolationStatus.CannotKeepUp -> "设备性能不足，暂停此视频的插帧"
                            FrameInterpolationStatus.Unsupported -> "当前图形设备不支持插帧"
                        }
                    }
                }
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) { motion.addListener(listener) }
                    override fun onViewDetachedFromWindow(view: View) { motion.removeListener(listener) }
                })
            })
            content.addView(statusLabel(activity).apply {
                text = "插帧效果受设备性能、画面和刷新率影响。"
            })
        }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "画面与播放", content = content,
            positiveAction = DesktopMaterialDialogAction("close", activity.getString(R.string.media_close)),
        ))
    }

    override fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        videoEditor?.let {
            it.setForeground(value)
            return
        }
        if (value) {
            playerView.onResume()
            if (userWantsPlayback && player.playbackState != Player.STATE_ENDED) player.play()
            startTicker()
        } else {
            if (!audioOnly) finishScrub(resumePlayback = false)
            clearScrubPreview()
            removeCallbacks(ticker)
            player.pause()
            playerView.onPause()
            playerView.keepScreenOn = false
        }
        updateButtons()
    }

    override fun dispose() {
        if (disposed) return
        if (!audioOnly) finishScrub(resumePlayback = false)
        clearScrubPreview()
        disposed = true
        coverRequest?.cancel(false)
        coverRequest = null
        videoEditor?.dispose(); videoEditor = null
        removeCallbacks(ticker)
        playerView.keepScreenOn = false
        frameRateSurface?.release(); frameRateSurface = null
        scrubFrames?.release(); scrubFrames = null
        playerView.unbindSmoothMotion()
        playerView.player = null
        smoothMotion?.release()
        player.release()
        removeAllViews()
    }

    private fun formatTime(milliseconds: Long): String {
        val total = (milliseconds.coerceAtLeast(0L) / 1000L).coerceAtMost(359999L)
        return if (total >= 3600) {
            String.format(Locale.ROOT, "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
        } else {
            String.format(Locale.ROOT, "%d:%02d", total / 60, total % 60)
        }
    }
}
