package io.github.androiddesktop

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

internal object HegimiVideoResponse {
    fun open(file: File, range: String?): WebResourceResponse {
        val size = file.length()
        val headers = mutableMapOf("Accept-Ranges" to "bytes", "Cache-Control" to "no-store")
        val match = range?.let { Regex("bytes=(\\d*)-(\\d*)").matchEntire(it) }
        val first = match?.groupValues?.get(1)?.toLongOrNull()
        val last = match?.groupValues?.get(2)?.toLongOrNull()
        val start = first ?: last?.let { (size - it).coerceAtLeast(0L) } ?: 0L
        val end = if (first != null && last != null) minOf(last, size - 1) else size - 1
        if (start > end || (range != null && first == null && last == null)) {
            headers["Content-Range"] = "bytes */$size"
            return WebResourceResponse("video/mp4", null, 416, "Range Not Satisfiable", headers, ByteArrayInputStream(byteArrayOf()))
        }
        val length = end - start + 1
        headers["Content-Length"] = length.toString()
        val stream = file.inputStream()
        if (range == null) return WebResourceResponse("video/mp4", null, 200, "OK", headers, stream)
        stream.channel.position(start)
        headers["Content-Range"] = "bytes $start-$end/$size"
        return WebResourceResponse("video/mp4", null, 206, "Partial Content", headers, Segment(stream, length))
    }

    private class Segment(input: InputStream, var left: Long) : FilterInputStream(input) {
        override fun read(): Int {
            if (left == 0L) return -1
            return super.read().also { if (it >= 0) left-- }
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            return super.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
    }
}
