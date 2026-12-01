package io.github.androiddesktop

import android.content.Context

/** Visibility is independent of desktop mode and never deletes saved desktop entries. */
internal class MobileBuiltinVisibility(context: Context) {
    private val preferences = context.getSharedPreferences("androiddesktop.mobile_apps", Context.MODE_PRIVATE)
    private val defaults = setOf(
        "io.github.androiddesktop.internal.settings",
        "io.github.androiddesktop.internal.nekoagent",
    )

    fun isVisible(packageName: String): Boolean =
        packageName in (preferences.getStringSet("visible", null) ?: defaults)

    fun setVisible(packageName: String, visible: Boolean) {
        val current = (preferences.getStringSet("visible", null) ?: defaults).toMutableSet()
        if (visible) current.add(packageName) else current.remove(packageName)
        preferences.edit().putStringSet("visible", current).apply()
    }
}
