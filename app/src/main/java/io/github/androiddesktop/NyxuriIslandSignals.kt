package io.github.androiddesktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/** Android sources for the temporary faces. A higher priority face never extends a lower timer. */
internal class NyxuriIslandSignals(
    private val context: Context,
    private val handler: Handler,
    private val changed: () -> Unit,
) {
    data class Face(val icon: Int, val label: String, val percent: Int, val warning: Boolean = false)

    var battery: Face? = null
        private set
    var level: Face? = null
        private set
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val resolver = context.contentResolver
    private var lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private var lastMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC)
    private var lastBrightness = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
    private var previousBattery: Int? = null

    private val endBattery = Runnable {
        battery = null
        changed()
    }
    private val endLevel = Runnable {
        level = null
        changed()
    }
    private val brightnessObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            val brightness = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            if (brightness >= 0) brightnessChanged(brightness)
        }
    }
    private val volumeObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = refreshVolume()
    }

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
            val charge = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            if (scale <= 0 || charge < 0) return
            val percent = charge * 100f / scale
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
            val state = when {
                intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 -> 1
                status == BatteryManager.BATTERY_STATUS_CHARGING -> 0
                percent <= 10 -> 3
                percent <= 20 -> 2
                else -> 0
            }
            val previous = previousBattery
            previousBattery = state
            if (previous == null || state == previous || state == 0) return
            val label = when (state) {
                1 -> "正在充电"
                2 -> "电量低"
                else -> "电量严重不足"
            }
            battery = Face(R.drawable.ic_battery_24, context.desktopText(label), percent.roundToInt(), state != 1)
            handler.removeCallbacks(endBattery)
            handler.postDelayed(endBattery, 4000L)
            changed()
        }
    }

    fun start() {
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, brightnessObserver)
        resolver.registerContentObserver(Settings.System.getUriFor("volume_music"), true, volumeObserver)
        ContextCompat.registerReceiver(context, power, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun dispose() {
        resolver.unregisterContentObserver(brightnessObserver)
        resolver.unregisterContentObserver(volumeObserver)
        context.unregisterReceiver(power)
        handler.removeCallbacks(endBattery)
        handler.removeCallbacks(endLevel)
    }

    fun refreshVolume() {
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val muted = audio.isStreamMute(AudioManager.STREAM_MUSIC)
        if (volume == lastVolume && muted == lastMuted) return
        lastVolume = volume
        lastMuted = muted
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val icon = if (muted || volume == 0) R.drawable.ic_volume_off_24 else R.drawable.ic_volume_up_24
        showLevel(Face(icon, context.desktopText("音量"), (volume * 100f / max).roundToInt()))
    }

    fun brightnessChanged(raw: Int) {
        if (abs(lastBrightness - raw) < 0.005f * 255f) return
        lastBrightness = raw
        showLevel(Face(R.drawable.ic_brightness_24, context.desktopText("亮度"), (raw * 100f / 255f).roundToInt()))
    }

    private fun showLevel(face: Face) {
        level = face
        handler.removeCallbacks(endLevel)
        handler.postDelayed(endLevel, 1400L)
        changed()
    }
}
