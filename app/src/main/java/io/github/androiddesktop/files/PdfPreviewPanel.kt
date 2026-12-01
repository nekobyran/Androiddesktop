package io.github.androiddesktop.files

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 内置 PDF 预览：用系统 [PdfRenderer] 逐页渲染为 Bitmap，放在可滚动对话框里。
 *
 * 只在用户主动打开 PDF 时创建，渲染在工作线程串行进行；关闭对话框立即停止并释放
 * PdfRenderer 与文件描述符。不引入任何第三方 PDF 库。
 */
object PdfPreviewPanel {
    /** 需求 09：滚动触发的按批渲染，单批页数；总量上限 300 页。 */
    private const val BATCH_PAGES = 4
    private const val MAX_PAGES = 300

    fun show(activity: Activity, dialogs: DesktopMaterialDialogHost, uri: Uri, title: String) {
        val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
            Thread(task, "androiddesktop-pdf").apply { isDaemon = true }
        }
        val main = Handler(Looper.getMainLooper())
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 4))
        }
        val status = TextView(activity).apply {
            text = "正在渲染 PDF…"
            textSize = 12f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, dp(activity, 8), 0, dp(activity, 8))
        }
        val scroll = ScrollView(activity).apply {
            addView(column, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(status, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 420)))
        }
        var closed = false
        var renderer: PdfRenderer? = null
        var descriptor: ParcelFileDescriptor? = null
        var nextPage = 0
        var totalPages = 0
        var rendering = false
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "PDF 预览 · $title",
                content = body,
                negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                preferredWidthDp = 720,
                preferredHeightDp = 560,
                onDismiss = {
                    closed = true
                    runCatching { renderer?.close() }
                    runCatching { descriptor?.close() }
                    renderer = null
                    descriptor = null
                    worker.shutdownNow()
                },
            ),
        )
        fun renderBatch() {
            if (closed || rendering) return
            val pdf = renderer ?: return
            if (nextPage >= minOf(totalPages, MAX_PAGES)) return
            rendering = true
            val batchStart = nextPage
            val batchEnd = minOf(nextPage + BATCH_PAGES, minOf(totalPages, MAX_PAGES))
            worker.execute {
                for (index in batchStart until batchEnd) {
                    if (closed) break
                    val bitmap = runCatching { renderPage(pdf, index, activity) }.getOrNull() ?: continue
                    main.post {
                        if (closed) {
                            bitmap.recycle()
                            return@post
                        }
                        // 页面本体保持白纸，外面套一层圆角卡片，避免与主题底色硬边界。
                        val pageCard = android.widget.FrameLayout(activity).apply {
                            background = Material3Tokens.surface(
                                Material3Tokens.SurfaceContainerHigh,
                                dp(activity, 16),
                                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 48),
                                1,
                            )
                        }
                        pageCard.addView(ImageView(activity).apply {
                            setImageBitmap(bitmap)
                            adjustViewBounds = true
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setBackgroundColor(Color.WHITE)
                            contentDescription = "PDF 第 ${index + 1} 页"
                        }, android.widget.FrameLayout.LayoutParams(-1, -2).apply {
                            val inset = dp(activity, 6)
                            setMargins(inset, inset, inset, inset)
                        })
                        column.addView(pageCard, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = dp(activity, 12) })
                        status.text = "第 ${index + 1}/$totalPages 页" +
                            if (totalPages > MAX_PAGES) "（仅显示前 $MAX_PAGES 页）" else ""
                    }
                }
                main.post {
                    nextPage = batchEnd
                    rendering = false
                    if (nextPage >= minOf(totalPages, MAX_PAGES)) {
                        status.text = "共 $totalPages 页" + if (totalPages > MAX_PAGES) " · 仅显示前 $MAX_PAGES 页" else ""
                    }
                }
            }
        }
        // 滚到底部附近就续渲下一批，避免一次性渲染几百页占满内存。
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val content = column.height
            if (content > 0 && scrollY + scroll.height >= content - dp(activity, 600)) renderBatch()
        }
        worker.execute {
            val opened = runCatching {
                val fd = activity.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("无法读取 PDF 文件描述符")
                descriptor = fd
                PdfRenderer(fd).also { renderer = it }
            }
            opened.onFailure { error ->
                main.post {
                    if (!closed) status.text = "无法预览此 PDF：${error.message ?: error.javaClass.simpleName}"
                }
            }
            opened.onSuccess { pdf ->
                val total = runCatching { pdf.pageCount }.getOrDefault(0)
                totalPages = total
                main.post {
                    if (closed) return@post
                    if (total == 0) {
                        status.text = "此 PDF 没有可显示的页面"
                    } else {
                        status.text = "共 $total 页 · 正在渲染…"
                        renderBatch()
                    }
                }
            }
        }
    }

    private fun renderPage(pdf: PdfRenderer, index: Int, activity: Activity): Bitmap {
        val page = pdf.openPage(index)
        try {
            // 以屏幕宽度的 0.9 倍渲染，兼顾清晰度与内存。
            val targetWidth = (activity.resources.displayMetrics.widthPixels * 0.9f).toInt().coerceIn(480, 1800)
            val ratio = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
            val height = (targetWidth * ratio).toInt().coerceIn(200, 4000)
            val bitmap = Bitmap.createBitmap(targetWidth, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        } finally {
            runCatching { page.close() }
        }
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
