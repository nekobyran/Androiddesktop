package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences

/** Each mode starts from the same pre-upgrade preferences, never from the other mode's latest edits. */
@Synchronized
internal fun modePreferences(context: Context, name: String, mode: DesktopDisplayMode): SharedPreferences {
    val output = context.getSharedPreferences("$name.${mode.name}", Context.MODE_PRIVATE)
    if (output.contains("mode_initialized")) return output
    val edit = output.edit()
    context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, value) ->
        when (value) {
            is String -> edit.putString(key, value)
            is Int -> edit.putInt(key, value)
            is Float -> edit.putFloat(key, value)
            is Long -> edit.putLong(key, value)
            is Boolean -> edit.putBoolean(key, value)
            is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }
    edit.putBoolean("mode_initialized", true).apply()
    return output
}

internal val DesktopDisplayMode.settingsLabel: String
    get() = if (this == DesktopDisplayMode.Desktop) "桌面模式" else "移动模式"
