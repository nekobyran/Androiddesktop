package io.github.androiddesktop.browser

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.WorkerThread
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

internal object BrowserDocumentSource {
    private const val MAX_BYTES = 64L * 1024 * 1024
    private const val MAX_REDIRECTS = 5

    /** Consume a remote source once, including closing its descriptor if the tab was dismissed. */
    @WorkerThread
    fun open(context: Context, raw: String, cookie: String?): BrowserLocalFiles.Source {
        BrowserLocalFiles.resolve(context, raw)?.let { return it }
        var url = URL(raw.trim())
        var cookieHeader = cookie?.takeIf { it.isNotBlank() }
        for (hop in 0..MAX_REDIRECTS) {
            require(url.protocol in setOf("http", "https") && url.host.isNotBlank() && url.userInfo == null) {
                "仅支持 HTTP 或 HTTPS 文档地址"
            }
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("Accept", "application/pdf")
                connection.setRequestProperty("Accept-Encoding", "identity")
                cookieHeader?.let { connection.setRequestProperty("Cookie", it) }
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return download(context, connection, url)
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                            ?: throw IOException("文档重定向缺少目标地址")
                        val next = URL(url, location)
                        if (!sameOrigin(url, next)) cookieHeader = null
                        url = next
                    }
                    else -> throw IOException("下载 PDF 失败，HTTP $code")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("文档重定向次数过多")
    }

    private fun sameOrigin(first: URL, second: URL): Boolean {
        fun port(url: URL) = if (url.port < 0) url.defaultPort else url.port
        return first.protocol == second.protocol && first.host.equals(second.host, ignoreCase = true) &&
            port(first) == port(second)
    }

    private fun download(context: Context, connection: HttpURLConnection, url: URL): BrowserLocalFiles.Source {
        val length = connection.contentLengthLong
        if (length > MAX_BYTES) throw IOException("PDF 超过 64 MiB")
        val uri = Uri.parse(url.toExternalForm())
        val title = uri.lastPathSegment.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "文档.pdf" }
        val root = context.cacheDir.canonicalFile
        val temp = File.createTempFile("browser-pdf-", ".pdf", root)
        var linked = true
        var reader: ParcelFileDescriptor? = null
        try {
            temp.outputStream().use { output ->
                reader = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                unlink(root, temp)
                linked = false
                connection.inputStream.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PDF 下载已取消")
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_BYTES) throw IOException("PDF 超过 64 MiB")
                        output.write(buffer, 0, count)
                    }
                    if (length >= 0 && length != total) throw IOException("PDF 下载不完整")
                }
            }
            val descriptor = checkNotNull(reader)
            validate(descriptor)
            val pending = AtomicReference<ParcelFileDescriptor?>(descriptor)
            val source = BrowserLocalFiles.Source(uri, title, "application/pdf") {
                checkNotNull(pending.getAndSet(null)) { "该 PDF 已打开，请重新加载" }
            }
            reader = null
            return source
        } finally {
            try {
                reader?.close()
            } finally {
                if (linked) unlink(root, temp)
            }
        }
    }

    private fun unlink(root: File, temp: File) {
        check(temp.name.isNotEmpty() && temp.absoluteFile.parentFile == root && temp.canonicalFile == temp) {
            "临时文件路径已改变"
        }
        if (!temp.delete()) throw IOException("无法清理 PDF 临时文件")
    }

    private fun validate(descriptor: ParcelFileDescriptor) {
        val fd = descriptor.fileDescriptor
        val header = ByteArray(5)
        if (Os.pread(fd, header, 0, header.size, 0L) != header.size ||
            !header.contentEquals("%PDF-".toByteArray(Charsets.US_ASCII))) {
            throw IOException("下载内容不是 PDF")
        }
        ParcelFileDescriptor.dup(fd).use { copy ->
            PdfRenderer(copy).use { pdf ->
                if (pdf.pageCount < 1) throw IOException("PDF 没有可读取的页面")
            }
        }
        Os.lseek(fd, 0L, OsConstants.SEEK_SET)
    }
}
