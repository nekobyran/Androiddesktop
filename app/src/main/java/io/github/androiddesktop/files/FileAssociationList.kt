package io.github.androiddesktop.files

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.radiobutton.MaterialRadioButton
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.createDesktopMaterialTextField
import java.util.Locale

/** A page of file types in the existing settings scroll view. No nested dialog or application picker. */
internal class FileAssociationList(
    private val activity: Activity,
    private val router: FileApplicationRouter,
) : LinearLayout(activity) {
    private val rows = LinearLayout(activity).apply { orientation = VERTICAL }
    private val common = listOf("pdf", "txt", "docx", "xlsx", "pptx", "zip", "7z", "rar", "tar", "jpg", "png", "mp4", "mp3")
    private val suffixes = (common + FileFormatRegistry.allExtensions).distinct()
    private val search = createDesktopMaterialTextField(activity, "搜索或输入文件后缀")
    private var generation = 0
    private var count = 0
    private var expanded: LinearLayout? = null
    private val more = MaterialButton(activity).apply {
        text = "显示更多类型"
        setOnClickListener { render(count + 16) }
    }

    init {
        orientation = VERTICAL
        contentDescription = "文件打开方式"
        search.input.contentDescription = "文件后缀"
        addView(search.layout, LayoutParams(-1, -2))
        addView(rows, LayoutParams(-1, -2))
        addView(more, LayoutParams(-1, -2))
        search.input.doAfterTextChanged { render(16) }
        render(16)
    }

    private fun dp(size: Int) = (size * resources.displayMetrics.density).toInt()

    private fun render(limit: Int) {
        val token = ++generation
        expanded = null
        rows.removeAllViews()
        val query = search.input.text.toString().trim().removePrefix(".").lowercase(Locale.ROOT)
        val valid = query.none { it.isWhitespace() || it == '/' || it.code == 92 }
        search.layout.error = if (valid) null else "请输入有效的文件后缀"
        val matches = when {
            !valid -> emptyList()
            query.isEmpty() -> suffixes
            else -> (listOf(query) + suffixes.filter { it.contains(query) }).distinct()
        }
        count = minOf(matches.size, limit)
        more.visibility = if (count < matches.size) VISIBLE else GONE
        matches.take(count).forEach { suffix ->
            val heading = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(54)
                background = Material3Tokens.ripple(0, dp(12))
                contentDescription = "打开方式 .$suffix"
                isFocusable = true
                setPadding(dp(12), dp(5), dp(12), dp(5))
            }
            val label = TextView(activity).apply {
                text = ".$suffix"
                textSize = 15f
                setTextColor(Material3Tokens.OnSurface)
            }
            val current = TextView(activity).apply {
                text = "读取中…"
                gravity = Gravity.END
                textSize = 13f
                setTextColor(Material3Tokens.OnSurfaceVariant)
            }
            heading.addView(label, LayoutParams(0, -2, 1f))
            heading.addView(current, LayoutParams(0, -2, 2f))
            val options = LinearLayout(activity).apply {
                orientation = VERTICAL
                visibility = GONE
                setPadding(dp(12), 0, dp(4), dp(6))
            }
            rows.addView(heading, LayoutParams(-1, -2))
            rows.addView(options, LayoutParams(-1, -2))
            var request = 0
            fun select(handler: String?) {
                val revision = ++request
                router.queryAssociation(suffix, handler) { (chosen, choices) ->
                    if (token != generation || request != revision) return@queryAssociation
                    current.text = choices.first { it.id == chosen }.label
                    options.removeAllViews()
                    for (choice in choices) {
                        options.addView(MaterialRadioButton(activity).apply {
                            text = choice.label
                            minHeight = dp(44)
                            setTextColor(Material3Tokens.OnSurface)
                            contentDescription = ".$suffix · ${choice.label}"
                            isChecked = choice.id == chosen
                            setOnClickListener { if (choice.id != chosen) select(choice.id) }
                        }, LayoutParams(-1, -2))
                    }
                }
            }
            heading.setOnClickListener {
                val opening = expanded !== options
                expanded?.visibility = GONE
                expanded = if (opening) options else null
                if (opening) options.visibility = VISIBLE
            }
            select(null)
            if (suffix == query) heading.performClick()
        }
    }
}
