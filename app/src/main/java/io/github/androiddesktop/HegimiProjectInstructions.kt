package io.github.androiddesktop

import android.os.Build
import android.os.Environment
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.util.concurrent.ConcurrentHashMap

/** Codex project_doc.rs discovery, restricted to explicitly granted roots, without ancestor search. */
internal class HegimiProjectInstructions(private val files: HegimiCodexFiles) {
    private val names = listOf(
        "AGENTS.override.md", "AGENTS.md", "AGENT.md",
        "agents.override.md", "agents.md", "agent.md",
    )
    private val verifiedDirectories = ConcurrentHashMap<String, Pair<Long, Long>>()

    fun read(roots: List<String>): String {
        if (roots.isEmpty()) return ""
        check(Looper.myLooper() != Looper.getMainLooper()) { "项目指令须在后台线程读取" }
        val result = StringBuilder()
        var remaining = 32 * 1024
        for (root in roots.distinct()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val separator = if (result.isEmpty()) "" else "\n\n"
            val limit = remaining - separator.length
            if (limit <= 0) break
            val dir = File(root)
            if (!dir.isAbsolute || dir.path != root || dir.parent == null || dir.normalize() != dir) continue
            val directory = directoryIdentity(dir) ?: continue
            for (name in names) {
                val path = File(dir, name)
                val stat = probe(path) ?: continue
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L) continue
                if (stat.st_size == 0L) break
                verifyDirectory(dir, directory)
                val source = "规则文件 ${path.path}\n"
                val sourceSize = source.toByteArray(Charsets.UTF_8).size
                if (sourceSize >= limit) break
                val text = readText(path, directory, stat, limit - sourceSize).removePrefix("\uFEFF")
                if (text.isNotBlank()) {
                    result.append(separator).append(source).append(text)
                    remaining -= separator.length + sourceSize + text.toByteArray(Charsets.UTF_8).size
                }
                break
            }
        }
        return result.toString()
    }

    private fun probe(file: File): StructStat? = try {
        Os.lstat(file.path)
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT || error.errno == OsConstants.ENOTDIR) null else throw error
    }

    private fun directoryIdentity(dir: File): Pair<Long, Long>? {
        var current = File("/")
        var identity: Pair<Long, Long>? = null
        for (part in dir.path.substring(1).split('/')) {
            current = File(current, part)
            val stat = probe(current) ?: return null
            if (!OsConstants.S_ISDIR(stat.st_mode)) return null
            identity = stat.st_dev to stat.st_ino
        }
        return identity
    }

    private fun verifyDirectory(dir: File, identity: Pair<Long, Long>) {
        // checkRoot obtains a full file-manager listing. Reuse its storage-scope
        // check only for the same directory identity, never cache document data.
        val shared = dir.startsWith(Environment.getExternalStorageDirectory())
        val reusable = !shared || (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager())
        if (!reusable || verifiedDirectories[dir.path] != identity) {
            files.checkRoot(dir.path)
            check(directoryIdentity(dir) == identity) { "授权项目目录已改变" }
            verifiedDirectories[dir.path] = identity
        }
    }

    private fun readText(path: File, directory: Pair<Long, Long>, stat: StructStat, limit: Int): String {
        if (stat.st_size <= limit) {
            val args = JSONObject().put("file_path", path.name).put("limit", limit)
            val page = JSONObject(HegimiCodexFilesNative.invoke(checkNotNull(path.parent), "read_file", args.toString()))
            val rows = page.getJSONArray("items")
            if (!page.getBoolean("truncated")) {
                val text = StringBuilder()
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    if (row.getBoolean("clipped")) break
                    if (i > 0) text.append('\n')
                    text.append(row.getString("text"))
                    if (i == rows.length() - 1) {
                        val value = text.toString()
                        val length = value.toByteArray(Charsets.UTF_8).size
                        if (length.toLong() == stat.st_size) return value
                        if (rows.length() == 1 && length + 1L == stat.st_size) return value + "\n"
                    }
                }
            }
        }
        // read_file clips long lines and normalizes CRLF. Read only the bounded
        // prefix of the same regular file, validating the opened descriptor first.
        val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
        val parent = Os.open(checkNotNull(path.parent), flags, 0)
        val fd = try {
            val pinned = Os.fstat(parent)
            check(OsConstants.S_ISDIR(pinned.st_mode) && (pinned.st_dev to pinned.st_ino) == directory) {
                "项目目录已改变"
            }
            ParcelFileDescriptor.dup(parent).use {
                Os.open("/proc/self/fd/" + it.fd + "/" + path.name, flags, 0)
            }
        } finally {
            Os.close(parent)
        }
        try {
            val opened = Os.fstat(fd)
            check(OsConstants.S_ISREG(opened.st_mode) && opened.st_nlink == 1L &&
                opened.st_dev == stat.st_dev && opened.st_ino == stat.st_ino) { "项目指令文件已改变" }
            val bytes = ByteArray(limit)
            var count = 0
            while (count < bytes.size) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val n = Os.read(fd, bytes, count, bytes.size - count)
                if (n == 0) break
                count += n
            }
            val chars = CharBuffer.allocate(count)
            val status = Charsets.UTF_8.newDecoder().decode(
                ByteBuffer.wrap(bytes, 0, count), chars, count.toLong() >= opened.st_size,
            )
            if (status.isError) status.throwException()
            chars.flip()
            return chars.toString().also { require('\u0000' !in it) { "项目指令不是 UTF-8 文本" } }
        } finally {
            Os.close(fd)
        }
    }
}
