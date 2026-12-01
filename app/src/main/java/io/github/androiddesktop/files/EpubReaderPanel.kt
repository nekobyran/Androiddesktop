package io.github.androiddesktop.files

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.Material3Tokens
import java.io.File
import java.util.zip.ZipFile

/**
 * 需求 09：EPUB 内置只读阅读器。
 *
 * EPUB 本质是 ZIP：读 META-INF/container.xml → OPF → spine 顺序 → 逐章 XHTML 去标签成纯文本。
 * 只做文本阅读，不渲染排版、图片与样式（足以覆盖"能识别并打开"的需求）。
 */
class EpubReaderPanel(context: Context) : LinearLayout(context) {

    private val titleView = TextView(context)
    private val statusView = TextView(context)
    private val bodyView: TextView

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(16), Material3Tokens.OutlineVariant, 1)
        setPadding(dp(16), dp(12), dp(16), dp(12))

        // 顶部标题行：Material 书本图标 + 标题，替代纯文字表头。
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(context).apply {
            setImageResource(io.github.androiddesktop.R.drawable.ic_book_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(icon, LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(8) })
        titleView.apply {
            textSize = 15f
            setTextColor(Material3Tokens.OnSurface)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        header.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(header)
        statusView.apply {
            textSize = 11.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(dp(2), dp(6), 0, dp(8))
        }
        addView(statusView)

        bodyView = TextView(context).apply {
            textSize = 14f
            setTextColor(Material3Tokens.OnSurface)
            setTextIsSelectable(true)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        val scroll = ScrollView(context).apply { addView(bodyView) }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** 打开 EPUB；返回 false 表示无法解析（调用方回退系统应用）。 */
    fun open(file: File): Boolean {
        titleView.text = file.name
        return runCatching {
            ZipFile(file).use { zip ->
                val container = zip.getEntry("META-INF/container.xml")
                    ?: return@use fail("缺少 container.xml（不是标准 EPUB）")
                val containerXml = zip.getInputStream(container).bufferedReader().readText()
                val opfPath = Regex("full-path=\"([^\"]+)\"").find(containerXml)?.groupValues?.get(1)
                    ?: return@use fail("container.xml 未指向 OPF")
                val opfEntry = zip.getEntry(opfPath) ?: return@use fail("找不到 OPF：$opfPath")
                val opf = zip.getInputStream(opfEntry).bufferedReader().readText()
                val baseDir = opfPath.substringBeforeLast('/', "")

                val manifest = HashMap<String, String>()
                Regex("<item[^>]*>").findAll(opf).forEach { match ->
                    val tag = match.value
                    val id = Regex("id=\"([^\"]+)\"").find(tag)?.groupValues?.get(1) ?: return@forEach
                    val href = Regex("href=\"([^\"]+)\"").find(tag)?.groupValues?.get(1) ?: return@forEach
                    manifest[id] = href
                }
                val spine = Regex("<itemref[^>]*idref=\"([^\"]+)\"").findAll(opf)
                    .mapNotNull { it.groupValues.getOrNull(1) }.toList()
                if (spine.isEmpty()) return@use fail("spine 为空，无法确定章节顺序")

                val builder = StringBuilder()
                var loaded = 0
                for (id in spine) {
                    if (loaded >= 120) break
                    val href = manifest[id] ?: continue
                    val path = if (baseDir.isEmpty()) href else "$baseDir/$href"
                    val entry = zip.getEntry(path) ?: zip.getEntry(href) ?: continue
                    val html = zip.getInputStream(entry).bufferedReader().readText()
                    builder.append(htmlToText(html)).append("\n\n")
                    loaded++
                }
                val text = builder.toString().trim()
                if (text.isEmpty()) return@use fail("未提取到正文")
                bodyView.text = text
                statusView.text = "共 $loaded 章 · 纯文本阅读模式"
                true
            }
        }.getOrElse { error ->
            fail("解析失败：${error.message}")
        }
    }

    private fun fail(reason: String): Boolean {
        statusView.text = reason
        bodyView.text = ""
        return false
    }

    /** 去标签 + 反转义：把 XHTML 章节转成可读文本。 */
    private fun htmlToText(html: String): String {
        var text = html
        text = Regex("<(script|style)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE).replace(text, "")
        text = Regex("<(br|/p|/div|/h[1-6]|/li)[^>]*>", RegexOption.IGNORE_CASE).replace(text, "\n")
        text = Regex("<[^>]+>").replace(text, "")
        text = text.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        return text.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
