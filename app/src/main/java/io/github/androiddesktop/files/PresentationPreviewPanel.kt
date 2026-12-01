package io.github.androiddesktop.files

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.media.materialIconAction
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * 内置只读 PPTX 预览：直接读 OOXML 包里的 ppt/slides/slideN.xml，
 * 提取 <a:t> 文本与当前页首张 ppt/media 图片，逐页翻看。不依赖任何第三方库。
 */
object PresentationPreviewPanel {
    private data class Slide(val text: String, val image: ByteArray?)

    fun show(activity: Activity, dialogs: DesktopMaterialDialogHost, uri: Uri, title: String) {
        val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "androiddesktop-pptx").apply { isDaemon = true }
        }
        val main = Handler(Looper.getMainLooper())
        val pageLabel = TextView(activity).apply {
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER_VERTICAL
        }
        val textView = TextView(activity).apply {
            textSize = 11f
            setTextColor(Material3Tokens.OnSurface)
            setPadding(dp(activity, 6), dp(activity, 6), dp(activity, 6), dp(activity, 6))
        }
        val imageView = ImageView(activity).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        // 翻页改为纯图标按钮；页信息用文字标签居中显示。
        val prev = materialIconAction(activity, "上一页", io.github.androiddesktop.R.drawable.ic_chevron_left_24) {}
        val next = materialIconAction(activity, "下一页", io.github.androiddesktop.R.drawable.ic_chevron_right_24) {}
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // 翻页是纯图标按钮，触达区统一 48dp。
                addView(prev, LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)))
                addView(pageLabel, LinearLayout.LayoutParams(0, dp(activity, 48), 1f))
                addView(next, LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)))
            })
            addView(imageView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 240)))
            addView(ScrollView(activity).apply {
                addView(textView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        var closed = false
        var slides: List<Slide> = emptyList()
        var index = 0
        fun render() {
            if (closed || slides.isEmpty()) return
            val slide = slides[index]
            pageLabel.text = "第 ${index + 1} / ${slides.size} 页"
            prev.isEnabled = index > 0
            next.isEnabled = index < slides.lastIndex
            textView.text = slide.text.ifBlank { "（此页没有可提取的文本）" }
            val bytes = slide.image
            if (bytes == null) {
                imageView.visibility = View.GONE
            } else {
                val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                if (bitmap == null) imageView.visibility = View.GONE else {
                    imageView.setImageBitmap(bitmap)
                    imageView.visibility = View.VISIBLE
                }
            }
        }
        prev.setOnClickListener { if (index > 0) { index--; render() } }
        next.setOnClickListener { if (index < slides.lastIndex) { index++; render() } }
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "演示文稿预览 · $title",
                content = content,
                negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                neutralAction = DesktopMaterialDialogAction("system", "用系统应用打开") {
                    openWithSystem(activity, uri, title)
                },
                preferredWidthDp = 760,
                preferredHeightDp = 600,
                onDismiss = { closed = true; worker.shutdownNow() },
            ),
        )
        pageLabel.text = "正在解析演示文稿…"
        worker.execute {
            val parsed = runCatching { parse(activity, uri) }
            main.post {
                if (closed) return@post
                parsed.onSuccess { list ->
                    slides = list
                    if (slides.isEmpty()) {
                        pageLabel.text = "此演示文稿没有可显示的幻灯片"
                        textView.text = "可尝试用系统演示应用打开。"
                    } else {
                        index = 0
                        render()
                    }
                }.onFailure { error ->
                    pageLabel.text = "无法预览此演示文稿"
                    textView.text = "解析失败：${error.message ?: error.javaClass.simpleName}\n\n" +
                        "该文件可能是旧版 PPT、加密文档或非标准 PPTX。请点下方“用系统应用打开”。"
                }
            }
        }
    }

    private fun parse(activity: Activity, uri: Uri): List<Slide> {
        val file = materialize(activity, uri)
        return parseZip(file)
    }

    private fun parseZip(file: File): List<Slide> {
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().toList()
            val pptxSlides = entries.asSequence()
                .map { it.name }
                .filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { it.substringAfter("slide").substringBefore('.').toIntOrNull() ?: 0 }
                .toList()
            // 需求 09：ODP 也是 ZIP 包，但没有 ppt/slides，正文在 content.xml 的 draw:page 里。
            if (pptxSlides.isEmpty() && entries.any { it.name == "content.xml" }) {
                return parseOdp(zip, entries.first { it.name == "content.xml" })
            }
            val slideNames = pptxSlides
            if (slideNames.isEmpty()) throw IllegalStateException("不是有效的演示文稿：缺少幻灯片内容")
            return slideNames.map { name ->
                val relsName = "ppt/slides/_rels/${name.substringAfterLast('/')}.rels"
                val rels = entries.firstOrNull { it.name == relsName }
                    ?.let { zip.getInputStream(it).use(::parseRels) }.orEmpty()
                val entry = requireNotNull(zip.getEntry(name)) { "缺少幻灯片 $name" }
                val xml = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                val text = parseSlideText(xml)
                val image = firstImage(zip, xml, rels)
                Slide(text, image)
            }
        }
    }

    /** ODP：按 <draw:page> 切页，取每页 <text:p> 文本与首张 draw:image 引用。 */
    private fun parseOdp(zip: ZipFile, contentEntry: java.util.zip.ZipEntry): List<Slide> {
        val xml = zip.getInputStream(contentEntry).use { it.readBytes().toString(Charsets.UTF_8) }
        val pages = Regex("<draw:page[\\s\\S]*?</draw:page>").findAll(xml).map { it.value }.toList()
        if (pages.isEmpty()) throw IllegalStateException("不是有效的 ODP：缺少 draw:page")
        return pages.map { page ->
            val text = Regex("<text:p[^>]*>([\\s\\S]*?)</text:p>").findAll(page)
                .map { it.groupValues[1] }
                .map { it.replace(Regex("<[^>]+>"), "").trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            val image = Regex("xlink:href=\"([^\"]+)\"").find(page)?.groupValues?.getOrNull(1)
                ?.let { href -> zip.getEntry(href) ?: zip.getEntry("Pictures/" + href.substringAfterLast('/')) }
                ?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
            Slide(text, image)
        }
    }

    private fun materialize(activity: Activity, uri: Uri): File = when (uri.scheme) {
        "file" -> File(requireNotNull(uri.path))
        else -> {
            val dir = File(activity.cacheDir, "pptx_preview").apply { mkdirs() }
            val target = File(dir, "preview-${System.currentTimeMillis()}.pptx")
            activity.contentResolver.openInputStream(uri).use { input ->
                val stream = requireNotNull(input) { "无法读取演示文稿" }
                target.outputStream().use { output -> stream.copyTo(output) }
            }
            target
        }
    }

    private fun parseSlideText(xml: String): String {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser()
        parser.setInput(xml.reader())
        val builder = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "t") {
                builder.append(parser.nextText()).append('\n')
            }
            event = parser.next()
        }
        return builder.toString().trim()
    }

    private fun parseRels(input: java.io.InputStream): Map<String, String> {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser()
        parser.setInput(input, null)
        val result = mutableMapOf<String, String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (id != null && target != null) result[id] = target
            }
            event = parser.next()
        }
        return result
    }

    private fun firstImage(zip: ZipFile, xml: String, rels: Map<String, String>): ByteArray? {
        val embed = Regex("r:embed=\"([^\"]+)\"").find(xml)?.groupValues?.getOrNull(1) ?: return null
        val target = rels[embed] ?: return null
        val entryName = target.removePrefix("../").let { if (it.startsWith("ppt/")) it else "ppt/$it" }
        val entry = zip.getEntry(entryName) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }

    private fun openWithSystem(activity: Activity, uri: Uri, title: String) {
        val target = if (uri.scheme == "file") {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", File(requireNotNull(uri.path)))
        } else uri
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(target, FileFormatRegistry.mimeType(title))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            })
        }
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
