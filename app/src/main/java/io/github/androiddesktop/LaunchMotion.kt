package io.github.androiddesktop

import android.animation.TimeInterpolator
import android.content.SharedPreferences
import android.graphics.Path
import android.view.animation.PathInterpolator

enum class LaunchPreset(val title: String, val milliseconds: Int) {
    Original("原有动效", 0),
    Launcher("Launcher3 图标启动", 500),
    Activity("Android 应用进入", 450),
    Task("Android 10 任务进入", 383),
    Custom("自定义贝塞尔曲线", 350),
}

data class LaunchMotion(
    val preset: LaunchPreset = LaunchPreset.Original,
    val durationMs: Int = preset.milliseconds,
    val x1: Int = 20, val y1: Int = 0,
    val x2: Int = 0, val y2: Int = 100,
) {
    internal fun timing(): LaunchTiming? {
        val main = when (preset) {
            LaunchPreset.Original -> return null
            LaunchPreset.Launcher, LaunchPreset.Activity -> AndroidOpening.emphasized
            LaunchPreset.Task -> AndroidOpening.aggressive
            LaunchPreset.Custom -> PathInterpolator(x1 / 100f, y1 / 100f, x2 / 100f, y2 / 100f)
        }
        return LaunchTiming(durationMs.toLong(), main,
            if (preset == LaunchPreset.Launcher) AndroidOpening.horizontal else main)
    }

    internal fun save(editor: SharedPreferences.Editor) {
        editor.putString("launch_preset", preset.name)
            .putInt("launch_ms", durationMs)
            .putInt("launch_x1", x1).putInt("launch_y1", y1)
            .putInt("launch_x2", x2).putInt("launch_y2", y2)
    }

    internal companion object {
        fun load(prefs: SharedPreferences): LaunchMotion {
            val preset = LaunchPreset.valueOf(prefs.getString("launch_preset", null) ?: return LaunchMotion())
            return LaunchMotion(preset, prefs.getInt("launch_ms", preset.milliseconds),
                prefs.getInt("launch_x1", 20), prefs.getInt("launch_y1", 0),
                prefs.getInt("launch_x2", 0), prefs.getInt("launch_y2", 100))
        }
    }
}

internal data class LaunchTiming(val ms: Long, val main: TimeInterpolator, val horizontal: TimeInterpolator)

// Android Open Source Project, Apache-2.0. Launcher3 3d87198c6f quickstep/res/interpolator/
// app_open_x and three_point_fast_out_extra_slow_in. Android 10 task_open_enter uses aggressive_ease.
private object AndroidOpening {
    val horizontal = PathInterpolator(Path().apply {
        moveTo(0f, 0f)
        cubicTo(.1217f, .0462f, .15f, .4686f, .1667f, .66f)
        cubicTo(.1834f, .8878f, .1667f, 1f, 1f, 1f)
    })
    val emphasized = PathInterpolator(Path().apply {
        moveTo(0f, 0f)
        cubicTo(.05f, 0f, .133333f, .06f, .166666f, .4f)
        cubicTo(.208333f, .82f, .25f, 1f, 1f, 1f)
    })
    val aggressive = PathInterpolator(.2f, 0f, 0f, 1f)
}
