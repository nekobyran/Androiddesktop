package io.github.androiddesktop

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** AOSP adb sync v1: https://android.googlesource.com/platform/system/core/+/android10-release/adb/SYNC.TXT */
internal class AdbFileSync(private val input: InputStream, private val output: OutputStream) {
    private fun request(id: String, value: Int) {
        output.write(id.toByteArray(Charsets.US_ASCII))
        repeat(4) { output.write(value ushr (it * 8) and 0xff) }
    }

    private fun pathRequest(id: String, path: String) {
        val bytes = path.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 1024) { "ADB 远端路径超过 1024 字节" }
        request(id, bytes.size)
        output.write(bytes)
        output.flush()
    }

    private fun readExactly(size: Int): ByteArray {
        val data = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = input.read(data, offset, size - offset)
            if (count < 0) throw IOException("ADB sync 连接意外关闭")
            offset += count
        }
        return data
    }

    private fun readInt(): Int {
        val bytes = readExactly(4)
        return bytes.indices.fold(0) { value, i -> value or ((bytes[i].toInt() and 0xff) shl (i * 8)) }
    }

    private fun response(): Pair<String, Int> = String(readExactly(4), Charsets.US_ASCII) to readInt()

    private fun fail(length: Int): Nothing {
        if (length < 0 || length > 65536) throw IOException("ADB sync 错误响应长度无效：$length")
        throw IOException(String(readExactly(length), Charsets.UTF_8))
    }

    fun stat(path: String): Int {
        pathRequest("STAT", path)
        val (id, mode) = response()
        if (id == "FAIL") fail(mode)
        if (id != "STAT") throw IOException("ADB sync STAT 响应无效：$id")
        readExactly(8) // size and mtime
        return mode
    }

    fun push(source: File, remote: String): Long {
        require(source.isFile) { "本地源文件不存在或不是普通文件：$source" }
        pathRequest("SEND", "$remote,${33188}") // regular file, 0644
        var total = 0L
        source.inputStream().buffered().use { file ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = file.read(buffer)
                if (count < 0) break
                request("DATA", count)
                var offset = 0
                while (offset < count) {
                    val size = minOf(4096, count - offset)
                    output.write(buffer, offset, size)
                    offset += size
                }
                total += count
            }
        }
        request("DONE", (source.lastModified() / 1000).toInt())
        output.flush()
        val (id, value) = response()
        if (id == "FAIL") fail(value)
        if (id != "OKAY") throw IOException("ADB sync SEND 响应无效：$id")
        return total
    }

    fun pull(remote: String, destination: File): Long {
        pathRequest("RECV", remote)
        val parent = destination.absoluteFile.parentFile ?: throw IOException("本地目标目录不存在")
        val temporary = File.createTempFile(".adb-pull-", ".tmp", parent)
        try {
            var total = 0L
            temporary.outputStream().buffered().use { file ->
                while (true) {
                    val (id, length) = response()
                    when (id) {
                        "DONE" -> break
                        "FAIL" -> fail(length)
                        "DATA" -> {
                            if (length < 0 || length > 65536) throw IOException("ADB sync 数据长度无效：$length")
                            file.write(readExactly(length))
                            total += length
                        }
                        else -> throw IOException("ADB sync RECV 响应无效：$id")
                    }
                }
            }
            if (!temporary.renameTo(destination)) throw IOException("无法写入本地目标：$destination")
            return total
        } finally {
            temporary.delete()
        }
    }
}
