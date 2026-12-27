package io.github.androiddesktop

import org.json.JSONArray

/** The renderer receives Markdown events, never executable markup. */
internal object HegimiReplyPlugin {
    const val ID = "official-replies"

    init {
        System.loadLibrary("androiddesktop_core")
    }

    @JvmStatic private external fun parseMarkdown(text: String): String

    fun presentation(text: String): JSONArray = JSONArray(parseMarkdown(text))
}
