package io.github.androiddesktop

import android.content.Context
import java.util.Locale
import org.json.JSONObject

/** Same persisted codes and native language names as Nyxuri I18nService. */
enum class DesktopLanguage(val code: String, val label: String, val locale: Locale) {
    English("en_US", "English", Locale.US),
    Chinese("zh_CN", "简体中文", Locale.SIMPLIFIED_CHINESE),
}

internal object DesktopText {
    @Volatile private var dictionary: Map<String, String>? = null

    // Only static interface strings are lookup keys. Profile names, paths,
    // SSIDs, window titles and other user data are not translated.
    fun english(context: Context, source: String): String {
        val values = dictionary ?: synchronized(this) {
            dictionary ?: context.assets.open("settings-en.json").bufferedReader().use { stream ->
                val labels = JSONObject(stream.readText())
                labels.keys().asSequence().associateWith { labels.getString(it) }
            }.also { dictionary = it }
        }
        return values[source] ?: source
    }
}

internal fun Context.desktopText(source: String): String =
    if (resources.configuration.locales[0].language == "en") DesktopText.english(this, source) else source
