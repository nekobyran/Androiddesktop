package io.github.androiddesktop.files

import android.content.Context
import android.content.res.ColorStateList
import android.net.Uri
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R
import java.io.File
import kotlin.math.roundToInt

/** A moving file window needs the same texture-backed output as the full player. */
@OptIn(UnstableApi::class)
internal class FileVideoPreview(
    context: Context,
    private val entry: AndroidFileManagerController.FileEntry,
    private val reportError: (String) -> Unit,
) : FrameLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private var player: ExoPlayer? = null
    private val output by lazy(LazyThreadSafetyMode.NONE) {
        LayoutInflater.from(context).inflate(R.layout.androiddesktop_media_player_view, this, false) as PlayerView
    }
    private val play = BuiltinMaterialActions.icon(context, R.drawable.ic_play_arrow_24, context.getString(R.string.files_play_video)).apply {
        iconTint = ColorStateList.valueOf(M3.OnPrimaryContainer)
        backgroundTintList = ColorStateList.valueOf(M3.PrimaryContainer)
        setOnClickListener { togglePlayback() }
    }

    init {
        val poster = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = entry.name
            setImageResource(R.drawable.ic_desktop_file_video_24)
            imageTintList = ColorStateList.valueOf(M3.OnSurfaceVariant)
        }
        addView(poster, LayoutParams(-1, -1))
        addView(play, LayoutParams(dp(48), dp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(10)
        })
        // Selecting a file must not acquire a hardware decoder or audio focus.
        FileThumbnailLoader.get(context).load(entry.path, entry.name, entry.modifiedAt, entry.size,
            dp(300).coerceIn(256, 768)) { bitmap ->
            if (bitmap != null) {
                poster.imageTintList = null
                poster.setImageBitmap(bitmap)
            }
        }
    }

    private fun togglePlayback() {
        val current = player ?: prepare()
        if (current.playWhenReady && current.playbackState != Player.STATE_ENDED) {
            current.pause()
        } else {
            if (current.playbackState == Player.STATE_ENDED) current.seekTo(0)
            current.play()
        }
    }

    private fun prepare(): ExoPlayer {
        val current = ExoPlayer.Builder(context).build()
        player = current
        current.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        addView(output, 1)
        output.player = current
        current.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player === this@FileVideoPreview.player) {
                    updateButton(player.playWhenReady && player.playbackState != Player.STATE_ENDED)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                reportError(context.getString(R.string.files_preview_video_error, error.errorCodeName))
                stop()
            }
        })
        current.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(entry.path))))
        current.prepare()
        return current
    }

    private fun updateButton(playing: Boolean) {
        play.setIconResource(if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24)
        val label = context.getString(if (playing) R.string.files_pause_video else R.string.files_play_video)
        play.contentDescription = label
        androidx.appcompat.widget.TooltipCompat.setTooltipText(play, label)
    }

    fun stop() {
        val current = player ?: return
        player = null
        output.player = null
        removeView(output)
        current.release()
        updateButton(false)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
