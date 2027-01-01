package io.github.androiddesktop

import android.content.Context

/** Visibility is independent of desktop mode and never deletes saved desktop entries. */
internal class MobileBuiltinVisibility(context: Context) {
    private val preferences = context.getSharedPreferences("androiddesktop.mobile_apps", Context.MODE_PRIVATE)
    private val defaults = setOf(
        STAGE_PACKAGE,
        ARCHIVE_PACKAGE,
        "io.github.androiddesktop.internal.settings",
        "io.github.androiddesktop.internal.nekoagent",
    )

    init {
        if (!preferences.contains("archiveIntroduced")) {
            val editor = preferences.edit().putBoolean("archiveIntroduced", true)
            preferences.getStringSet("visible", null)?.let { editor.putStringSet("visible", it + ARCHIVE_PACKAGE) }
            editor.apply()
        }
        if (!preferences.contains("stageIntroduced")) {
            val visible = preferences.getStringSet("visible", null)
            val editor = preferences.edit()
            if (visible != null) editor.putStringSet("visible", visible + STAGE_PACKAGE)
            editor.putBoolean("stageIntroduced", true).apply()
        }
    }

    fun isVisible(packageName: String): Boolean =
        packageName in (preferences.getStringSet("visible", null) ?: defaults)

    fun setVisible(packageName: String, visible: Boolean) {
        val current = (preferences.getStringSet("visible", null) ?: defaults).toMutableSet()
        if (visible) current.add(packageName) else current.remove(packageName)
        preferences.edit().putStringSet("visible", current).apply()
    }
}
