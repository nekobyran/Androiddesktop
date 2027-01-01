package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Base64
import io.github.androiddesktop.media.BuiltinMediaKind
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Read-only platform adapter for hegimi file previews.
 *
 * Call [read] on a background thread. The returned JSON only contains the display title and
 * preview content, never the document URI, a file path, or credentials. No network is used.
 */
internal class HegimiFilePreviewPlugin(context: Context) {
    private val resolver = (context.applicationContext ?: context).contentResolver

    fun read(uri: Uri, title: String, page: Int = 0): JSONObject {
        val safeTitle = title.substringAfterLast('/').substringAfterLast('\\').ifBlank { "未命名文件" }
        val extension = safeTitle.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            extension == "pdf" -> readPdf(uri, safeTitle, page)
            extension in BuiltinMediaKind.Image.extensions -> readImage(uri, safeTitle, extension, page)
            extension in BuiltinMediaKind.Text.extensions -> readText(uri, safeTitle, page)
            else -> throw IllegalArgumentException("不支持预览此文件类型")
        }
    }

    private fun readText(uri: Uri, title: String, page: Int): JSONObject {
        requireSinglePage(page, "文本")
        val source = readBounded(uri, MAX_TEXT_BYTES)
        val bytes = source.bytes
        val length = if (source.truncated) validUtf8Prefix(bytes) else bytes.size
        for (index in 0 until length) {
            if (bytes[index] == 0.toByte()) throw IllegalArgumentException("文件不是有效的 UTF-8 文本")
        }
        var offset = 0
        if (length >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            offset = 3
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, length - offset))
                .toString()
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("仅支持 UTF-8 文本，文件包含无效字节")
        }
        return JSONObject()
            .put("kind", "text")
            .put("title", title)
            .put("text", text)
            .put("page", 0)
            .put("pages", 1)
            .put("truncated", source.truncated)
    }

    private fun readImage(uri: Uri, title: String, extension: String, page: Int): JSONObject {
        requireSinglePage(page, "图片")
        val source = readBounded(uri, MAX_IMAGE_BYTES)
        if (source.truncated) {
            throw IllegalArgumentException("图片文件过大，上限为 ${MAX_IMAGE_BYTES / (1024 * 1024)} MiB")
        }
        val bytes = source.bytes
        if (bytes.isEmpty()) throw IllegalArgumentException("图片文件为空")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) {
            throw IllegalArgumentException("无法识别图片尺寸，或当前设备不支持此图片格式")
        }
        if (width.toLong() * height.toLong() > MAX_IMAGE_PIXELS) {
            throw IllegalArgumentException("图片尺寸过大（${width}×${height}），上限为 2400 万像素")
        }
        val dataUrl = "data:${imageMime(uri, extension)};base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        return JSONObject()
            .put("kind", "image")
            .put("title", title)
            .put("image", dataUrl)
            .put("page", 0)
            .put("pages", 1)
            .put("truncated", false)
    }

    private fun readPdf(uri: Uri, title: String, page: Int): JSONObject {
        if (page < 0) throw IllegalArgumentException("PDF 页码无效，page 从 0 开始")
        val descriptor = try {
            resolver.openFileDescriptor(uri, "r")
        } catch (_: SecurityException) {
            throw SecurityException("没有读取所选文件的权限")
        } catch (_: FileNotFoundException) {
            throw FileNotFoundException("文件不存在或无法打开")
        } catch (_: IOException) {
            throw IOException("无法打开 PDF 文件")
        } ?: throw IOException("无法打开 PDF 文件")
        try {
            val size = descriptor.statSize
            if (size > MAX_PDF_BYTES) {
                throw IllegalArgumentException("PDF 文件过大，上限为 ${MAX_PDF_BYTES / (1024 * 1024)} MiB")
            }
            val renderer = try {
                PdfRenderer(descriptor)
            } catch (_: IOException) {
                throw IOException("无法解析 PDF 文件")
            } catch (_: SecurityException) {
                throw SecurityException("没有读取 PDF 文件的权限")
            }
            try {
                val pages = renderer.pageCount
                if (pages <= 0) throw IllegalArgumentException("PDF 没有可显示的页面")
                if (page >= pages) {
                    throw IllegalArgumentException("PDF 页码超出范围，page 从 0 开始，共 $pages 页")
                }
                val rendered = renderPdfPage(renderer, page)
                if (rendered.size > MAX_PDF_PAGE_BYTES) {
                    throw IllegalArgumentException("PDF 页面图像过大，无法预览")
                }
                val dataUrl = "data:image/png;base64," + Base64.encodeToString(rendered, Base64.NO_WRAP)
                return JSONObject()
                    .put("kind", "pdf")
                    .put("title", title)
                    .put("image", dataUrl)
                    .put("page", page)
                    .put("pages", pages)
                    .put("truncated", false)
            } finally {
                renderer.close()
            }
        } finally {
            descriptor.close()
        }
    }

    private fun renderPdfPage(renderer: PdfRenderer, pageIndex: Int): ByteArray {
        val page = renderer.openPage(pageIndex)
        try {
            val pageWidth = page.width.coerceAtLeast(1)
            val pageHeight = page.height.coerceAtLeast(1)
            var width = ceil(pageWidth * PDF_RENDER_SCALE).toInt().coerceAtLeast(MIN_PDF_WIDTH)
            var height = ceil(pageHeight * (width.toDouble() / pageWidth)).toInt().coerceAtLeast(1)
            if (width > MAX_PDF_WIDTH) {
                val factor = MAX_PDF_WIDTH.toDouble() / width
                width = MAX_PDF_WIDTH
                height = ceil(height * factor).toInt().coerceAtLeast(1)
            }
            val longest = maxOf(width, height)
            if (longest > MAX_PDF_DIMENSION) {
                val factor = MAX_PDF_DIMENSION.toDouble() / longest
                width = (width * factor).toInt().coerceAtLeast(1)
                height = (height * factor).toInt().coerceAtLeast(1)
            }
            val pixels = width.toLong() * height.toLong()
            if (pixels > MAX_PDF_BITMAP_PIXELS) {
                val factor = sqrt(MAX_PDF_BITMAP_PIXELS.toDouble() / pixels)
                width = (width * factor).toInt().coerceAtLeast(1)
                height = (height * factor).toInt().coerceAtLeast(1)
            }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val png = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) {
                    throw IllegalStateException("PDF 页面渲染失败")
                }
                return png.toByteArray()
            } finally {
                bitmap.recycle()
            }
        } finally {
            page.close()
        }
    }

    private fun readBounded(uri: Uri, limit: Int): BoundedBytes {
        val input = try {
            resolver.openInputStream(uri)
        } catch (_: SecurityException) {
            throw SecurityException("没有读取所选文件的权限")
        } catch (_: FileNotFoundException) {
            throw FileNotFoundException("文件不存在或无法打开")
        } catch (_: IOException) {
            throw IOException("无法打开所选文件")
        } ?: throw IOException("无法打开所选文件")
        try {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = try {
                    input.read(buffer)
                } catch (_: IOException) {
                    throw IOException("读取文件失败")
                }
                if (read < 0) break
                if (read == 0) continue
                val remaining = limit + 1 - total
                if (remaining <= 0) return BoundedBytes(output.toByteArray().copyOf(limit), true)
                val take = minOf(read, remaining)
                output.write(buffer, 0, take)
                total += take
                if (total > limit) return BoundedBytes(output.toByteArray().copyOf(limit), true)
            }
            return BoundedBytes(output.toByteArray(), false)
        } finally {
            try {
                input.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun requireSinglePage(page: Int, label: String) {
        if (page != 0) throw IllegalArgumentException("${label}只有一页，page 必须为 0")
    }

    private fun imageMime(uri: Uri, extension: String): String = when (extension) {
        "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "avif" -> "image/avif"
        "tif", "tiff" -> "image/tiff"
        "ico" -> "image/x-icon"
        "wbmp" -> "image/vnd.wap.wbmp"
        else -> resolver.getType(uri)?.takeIf { it.startsWith("image/") && !it.contains('*') } ?: "application/octet-stream"
    }

    private fun validUtf8Prefix(bytes: ByteArray): Int {
        var start = bytes.size - 1
        val minStart = maxOf(0, bytes.size - 4)
        while (start >= minStart && (bytes[start].toInt() and 0xC0) == 0x80) start--
        if (start < 0) return bytes.size
        val lead = bytes[start].toInt() and 0xFF
        val expected = when {
            lead < 0x80 -> 1
            lead in 0xC2..0xDF -> 2
            lead in 0xE0..0xEF -> 3
            lead in 0xF0..0xF4 -> 4
            else -> 1
        }
        return if (bytes.size - start < expected) start else bytes.size
    }

    private data class BoundedBytes(val bytes: ByteArray, val truncated: Boolean)

    companion object {
        /** Suffixes accepted by the shared officeFilePicker and this preview adapter. */
        val extensions: Set<String> = BuiltinMediaKind.Text.extensions + BuiltinMediaKind.Image.extensions + setOf("pdf","html","htm","xhtml")

        private const val MAX_TEXT_BYTES = 128 * 1024
        private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        private const val MAX_IMAGE_PIXELS = 24_000_000L
        private const val MAX_PDF_BYTES = 64L * 1024 * 1024
        private const val MAX_PDF_PAGE_BYTES = 16 * 1024 * 1024
        private const val MAX_PDF_BITMAP_PIXELS = 12_000_000L
        private const val MAX_PDF_DIMENSION = 4096
        private const val MAX_PDF_WIDTH = 1800
        private const val MIN_PDF_WIDTH = 1200
        private const val PDF_RENDER_SCALE = 2.0
    }
}
