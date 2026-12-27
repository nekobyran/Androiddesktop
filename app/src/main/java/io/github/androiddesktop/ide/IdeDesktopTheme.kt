package io.github.androiddesktop.ide

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.Material3Tokens
import org.json.JSONArray
import org.json.JSONObject

/**
 * Consume VS Code 1.105.1's Light/Dark Modern workbench colors and inherited syntax colors.
 * Sources and MIT license are bundled in assets/licenses/ide_ui_desktop.
 */
internal class IdeDesktopTheme(context: Context) {
    private val workbench: JSONObject
    private val tokens = mutableMapOf<String, Int>()

    init {
        // These upstream JSONC files include end-of-line comments and trailing commas.
        val comments = Regex("""[ \t]+//[^\r\n]*""")
        val trailingComma = Regex(""",(?=\s*[}\]])""")
        fun theme(name: String): JSONObject {
            val path = "ide-ui-desktop/" + name.removePrefix("./")
            val raw = context.assets.open(path).bufferedReader().use { it.readText() }
            return JSONObject(raw.replace(comments, "").replace(trailingComma, ""))
        }

        val dark = ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5
        val modern = theme(if (dark) "dark_modern.json" else "light_modern.json")
        workbench = modern.getJSONObject("colors")
        val plus = theme(modern.getString("include"))
        val base = theme(plus.getString("include"))
        val scopes = setOf("keyword", "keyword.control", "entity.name.function", "comment", "string")
        for (layer in listOf(base, plus)) {
            val rules = layer.getJSONArray("tokenColors")
            for (i in 0 until rules.length()) {
                val rule = rules.getJSONObject(i)
                val scope = rule.opt("scope")
                val names = when (scope) {
                    is String -> listOf(scope)
                    is JSONArray -> List(scope.length()) { scope.getString(it) }
                    else -> continue
                }
                for (name in names) {
                    if (name in scopes) {
                        val color = rule.getJSONObject("settings").getString("foreground")
                        tokens[name] = Color.parseColor(color)
                    }
                }
            }
        }
    }

    operator fun get(key: String): Int = Color.parseColor(workbench.getString(key))

    fun syntax(scope: String): Int = tokens.getValue(scope)
}
