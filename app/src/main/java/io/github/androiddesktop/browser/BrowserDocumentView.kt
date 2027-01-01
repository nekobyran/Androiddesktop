package io.github.androiddesktop.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.view.Gravity
import android.webkit.CookieManager
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.HegimiFilePreviewPlugin
import io.github.androiddesktop.Material3Tokens
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.sqrt

internal class BrowserDocumentView(
    context: Context,
    private val address: String,
    internal val html: String? = null,
    private val openLink: (String) -> Unit = {},
    private val titleChanged: (String) -> Unit,
) : LinearLayout(context) {
    private val queue = Executors.newSingleThreadExecutor()
    private val pageLabel = TextView(context).apply { setTextColor(Material3Tokens.OnSurface) }
    private val content = ScrollView(context)
    private val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private var pageView: android.webkit.WebView? = null
    private var pdf: PdfRenderer? = null
    private var page = 0
    private var pages = 0
    private var zoom = 1f
    @Volatile private var closed = false
    private var loading = true
    private val cookie = if (html!=null || BrowserLocalFiles.isLocal(address)) null else CookieManager.getInstance().getCookie(address)

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.Surface)
        fun action(label: String, run: () -> Unit) {
            bar.addView(BuiltinMaterialActions.text(context).apply {
                text = label
                setOnClickListener { if (!loading && !closed) run() }
            })
        }
        action("上一页") { if (page > 0) render(page - 1) }
        bar.addView(pageLabel)
        action("下一页") { if (page + 1 < pages) render(page + 1) }
        action("缩小") { zoom = (zoom - .25f).coerceAtLeast(.5f); render(page) }
        action("放大") { zoom = (zoom + .25f).coerceAtMost(3f); render(page) }
        addView(HorizontalScrollView(context).apply { addView(bar); visibility = GONE }, LayoutParams(-1,-2))
        addView(content, LayoutParams(-1,0,1f))
        showText("正在打开文件…")
        queue.execute {
            try {
                val source = if (html==null) BrowserDocumentSource.open(context, address, cookie) else null
                if (source==null || BrowserLocalPage.matches(source.title,source.mimeType)) {
                    post {
                        if(!closed) {
                            titleChanged(source?.title ?: "HTML 预览")
                            removeAllViews()
                            val page=BrowserLocalPage.create(context,source,html,openLink)
                            pageView=page
                            addView(page,LayoutParams(-1,-1))
                        }
                    }
                    return@execute
                }
                val fd = source.openDescriptor()
                if (closed) return@execute fd.close()
                if (source.isPdf) {
                    val renderer = try { PdfRenderer(fd) } catch (error: Exception) {
                        fd.close()
                        throw error
                    }
                    pdf = renderer
                    val count = renderer.pageCount
                    require(count > 0) { "PDF 没有可显示的页面" }
                    post {
                        if (!closed) {
                            titleChanged(source.title)
                            pages = count
                            getChildAt(0).visibility = VISIBLE
                            render(0)
                        }
                    }
                } else {
                    val preview = fd.use {
                        HegimiFilePreviewPlugin(context).read(Uri.fromFile(File("/proc/self/fd/${it.fd}")), source.title)
                    }
                    val image = if (preview.has("image")) {
                        val bytes = android.util.Base64.decode(preview.getString("image").substringAfter(','), 0)
                        requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "图片无法解码" }
                    } else null
                    post {
                        if (!closed) {
                            titleChanged(source.title)
                            if (image != null) showBitmap(image)
                            else showText(preview.getString("text") + if (preview.optBoolean("truncated")) "\n…仅显示文件开头" else "")
                        }
                    }
                }
            } catch (error: Exception) { report(error) }
        }
    }

    private fun render(index: Int) {
        loading = true
        pageLabel.text = "加载中"
        val target = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) * zoom
        queue.execute {
            try {
                val bitmap = checkNotNull(pdf).openPage(index).use { p ->
                    val scale = min(target / p.width, sqrt(4000000f / p.width / p.height))
                    Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1),
                        (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.WHITE)
                        p.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
                post {
                    if (!closed) {
                        page = index
                        pageLabel.text = "${index+1} / $pages"
                        loading = false
                        showBitmap(bitmap)
                    }
                }
            } catch (error: Exception) { report(error) }
        }
    }

    private fun showBitmap(bitmap: Bitmap) {
        content.removeAllViews()
        content.scrollTo(0,0)
        content.addView(HorizontalScrollView(context).apply {
            addView(ImageView(context).apply { setImageBitmap(bitmap) }, bitmap.width, bitmap.height)
        })
    }

    private fun report(error: Exception) {
        post {
            if (!closed) {
                loading = false
                pageLabel.text = "加载失败"
                showText(error.message ?: "文件读取失败")
            }
        }
    }

    private fun showText(value: String) {
        content.removeAllViews()
        content.addView(TextView(context).apply {
            setTextColor(Material3Tokens.OnSurface)
            setPadding(24,24,24,24)
            setTextIsSelectable(true)
            text = value
        })
    }

    fun dispose() {
        if (closed) return
        closed = true
        pageView?.let { removeView(it); it.stopLoading(); it.destroy() }
        pageView=null
        queue.execute { pdf?.close() }
        queue.shutdown()
    }
}
