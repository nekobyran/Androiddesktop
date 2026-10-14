package io.github.androiddesktop.media

import android.app.Activity
import android.net.Uri
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogItem
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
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
) : BuiltinMediaPanel(activity) {
    private lateinit var playbackColumn: LinearLayout
    private var videoEditor: NativeVideoEditorPanel? = null
    private var playbackPositionBeforeEdit = 0L
    override val hasUnsavedChanges get() = videoEditor?.hasUnsavedChanges == true
            private val playerView = (LayoutInflater.from(activity)
        .inflate(R.layout.androiddesktop_media_player_view, null, false) as PlayerView).apply {
        useController = false
        contentDescription = title
        setBackgroundColor(android.graphics.Color.BLACK)
    }
    private val status = statusLabel(activity)
    private val error = statusLabel(activity).apply {
        setTextColor(Material3Tokens.Error)
        visibility = View.GONE
    }
    private val seekSlider = Slider(activity).apply {
        valueFrom = 0f
        valueTo = 1f
        isEnabled = false
    }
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

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        playbackColumn = column
        addView(column, LayoutParams(-1, -1))

        val heading = TextView(activity).apply {
            text = title
            textSize = 17f
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER_VERTICAL
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(mediaDp(18), mediaDp(10), mediaDp(18), mediaDp(4))
        }
        column.addView(heading, LinearLayout.LayoutParams(-1, mediaDp(48)))

        if (audioOnly) {
            val artwork = LinearLayout(activity).apply {
                gravity = Gravity.CENTER
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Material3Tokens.SurfaceContainer)
            }
            val icon = ImageView(activity).apply {
                setImageResource(android.R.drawable.ic_media_play)
                imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
                contentDescription = activity.getString(R.string.media_player_audio)
            }
            artwork.addView(icon, LinearLayout.LayoutParams(mediaDp(80), mediaDp(80)))
            artwork.addView(TextView(activity).apply {
                text = activity.getString(R.string.media_player_audio)
                textSize = 14f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, mediaDp(40)))
            column.addView(artwork, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            playerView.player = player
            column.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        column.addView(status, LinearLayout.LayoutParams(-1, mediaDp(30)))
        column.addView(error, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        val progressRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(mediaDp(8), 0, mediaDp(8), 0)
        }
        progressRow.addView(elapsed, LinearLayout.LayoutParams(mediaDp(70), mediaDp(42)))
        progressRow.addView(seekSlider, LinearLayout.LayoutParams(0, mediaDp(48), 1f))
        progressRow.addView(duration, LinearLayout.LayoutParams(mediaDp(70), mediaDp(42)))
        column.addView(progressRow)

        val controls = toolStrip(activity)
        playButton = materialAction(activity, activity.getString(R.string.media_pause), android.R.drawable.ic_media_pause) {
            userWantsPlayback = !userWantsPlayback
            if (userWantsPlayback) {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                if (foreground) player.play()
            } else {
                player.pause()
            }
            updateButtons()
        }
        controls.addView(playButton)
        controls.addView(materialAction(activity, activity.getString(R.string.media_seek_back), android.R.drawable.ic_media_previous) {
            player.seekTo(max(0L, player.currentPosition - 10_000L))
            updateProgress()
        })
        controls.addView(materialAction(activity, activity.getString(R.string.media_seek_forward), android.R.drawable.ic_media_next) {
            val maxPosition = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            val target = player.currentPosition + 10_000L
            player.seekTo(if (maxPosition != null) target.coerceAtMost(maxPosition) else target)
            updateProgress()
        })
        muteButton = materialAction(activity, activity.getString(R.string.media_mute), android.R.drawable.ic_lock_silent_mode) {
            muted = !muted
            player.volume = if (muted) 0f else volumeBeforeMute
            updateButtons()
        }
        controls.addView(muteButton)
        repeatButton = materialAction(activity, activity.getString(R.string.media_repeat_off), android.R.drawable.ic_menu_revert) {
            player.repeatMode = if (player.repeatMode == Player.REPEAT_MODE_OFF) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            updateButtons()
        }
        controls.addView(repeatButton)
        speedButton = materialAction(activity, activity.getString(R.string.media_speed) + " 1×", android.R.drawable.ic_menu_manage) {
            showSpeedMenu()
        }
        controls.addView(speedButton)
        tracksButton = materialAction(activity, activity.getString(R.string.media_tracks), android.R.drawable.ic_menu_sort_by_size) {
            showTracks()
        }
        controls.addView(tracksButton)
        if (!audioOnly) controls.addView(materialAction(activity, activity.getString(R.string.video_editor_edit), R.drawable.ic_edit_24) {
            beginEditing()
        })

        val scroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(controls, LayoutParams(LayoutParams.WRAP_CONTENT, mediaDp(58)))
        }
        column.addView(scroll, LinearLayout.LayoutParams(-1, mediaDp(58)))

                        val retry = materialAction(activity, activity.getString(R.string.media_retry)) {
            retryButton.visibility = View.GONE
            error.visibility = View.GONE
            player.prepare()
            if (userWantsPlayback && foreground) player.play()
        }
        retryButton = retry
        retry.visibility = View.GONE
        column.addView(retry, LinearLayout.LayoutParams(-1, mediaDp(48)))
        seekSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) { tracking = true }
            override fun onStopTrackingTouch(slider: Slider) {
                tracking = false
                player.seekTo((slider.value * 1000f).toLong())
                updateProgress()
            }
        })
        seekSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) elapsed.text = formatTime((value * 1000f).toLong())
        }

        player.addListener(object : Player.Listener {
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
                error.text = activity.getString(R.string.media_player_error) + ": " + failure.errorCodeName +
                    "。 " + activity.getString(R.string.media_retry)
                                                error.visibility = View.VISIBLE
                retryButton.visibility = View.VISIBLE
                status.text = activity.getString(R.string.media_player_error)
            }
            override fun onTracksChanged(tracks: Tracks) {
                tracksButton.isEnabled = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO || it.type == C.TRACK_TYPE_TEXT }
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

    private fun startTicker() {
        removeCallbacks(ticker)
        if (!disposed && foreground && videoEditor == null) post(ticker)
    }

    fun beginEditing() {
        if (audioOnly || disposed || videoEditor != null) return
        playbackPositionBeforeEdit = player.currentPosition
        player.pause(); player.stop(); playerView.player = null
        removeCallbacks(ticker)
        playbackColumn.visibility = View.GONE
        val editor = NativeVideoEditorPanel(activity, dialogs, source, title, onPickClip, onPickExportTarget) {
            videoEditor?.dispose(); videoEditor?.let { removeView(it) }; videoEditor = null
            playbackColumn.visibility = View.VISIBLE
            playerView.player = player
            player.setMediaItem(MediaItem.fromUri(source)); player.prepare(); player.seekTo(playbackPositionBeforeEdit)
            player.playWhenReady = foreground && userWantsPlayback
            startTicker()
        }
        videoEditor = editor
        addView(editor, LayoutParams(-1, -1))
        editor.setForeground(foreground)
    }

    fun cancelExportSelection() { videoEditor?.cancelExportSelection() }

    override fun confirmClose(close: () -> Unit) { videoEditor?.confirmClose(close) ?: close() }

    private fun updateProgress() {
        val maxMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val maxSeconds = max(1f, maxMs / 1000f)
        if (seekSlider.value > maxSeconds) seekSlider.value = 0f
        if (seekSlider.valueTo != maxSeconds) seekSlider.valueTo = maxSeconds
        seekSlider.isEnabled = maxMs > 0
        if (!tracking) {
            val time = player.currentPosition.coerceAtLeast(0L)
            seekSlider.value = (time / 1000f).coerceIn(0f, maxSeconds)
            elapsed.text = formatTime(time)
        }
        duration.text = if (maxMs > 0) formatTime(maxMs) else "--:--"
    }

    private fun updateButtons() {
        val playing = player.isPlaying
        playButton.text = activity.getString(if (playing) R.string.media_pause else R.string.media_play)
        playButton.setIconResource(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        muteButton.text = activity.getString(if (muted) R.string.media_unmute else R.string.media_mute)
        repeatButton.text = activity.getString(
            if (player.repeatMode == Player.REPEAT_MODE_ONE) R.string.media_repeat_one else R.string.media_repeat_off
        )
        speedButton.text = activity.getString(R.string.media_speed) + " " + player.playbackParameters.speed + "×"
    }

    private fun showSpeedMenu() {
        val popup = PopupMenu(activity, speedButton)
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
        speeds.forEachIndexed { index, speed -> popup.menu.add(0, index, index, speed.toString() + "×") }
        popup.setOnMenuItemClickListener {
            player.setPlaybackSpeed(speeds[it.itemId])
            updateButtons()
            true
        }
        popup.show()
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
            removeCallbacks(ticker)
            player.pause()
            playerView.onPause()
            playerView.keepScreenOn = false
        }
        updateButtons()
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        videoEditor?.dispose(); videoEditor = null
        removeCallbacks(ticker)
        playerView.keepScreenOn = false
        playerView.player = null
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
