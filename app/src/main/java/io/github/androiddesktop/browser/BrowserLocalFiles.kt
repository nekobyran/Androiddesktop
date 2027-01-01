package io.github.androiddesktop.browser

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.system.Os
import androidx.annotation.WorkerThread
import io.github.androiddesktop.DesktopFileDropProvider
import io.github.androiddesktop.files.FileFormatRegistry
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale

/** Only for explicit address-bar input and trusted desktop file handoffs, never web subrequests. */
internal object BrowserLocalFiles {
    class Source internal constructor(
        val uri: Uri,
        val title: String,
        val mimeType: String,
        private val open: () -> ParcelFileDescriptor,
    ) {
        val isPdf get() = mimeType == "application/pdf"

        @WorkerThread
        fun openDescriptor(): ParcelFileDescriptor = open()

        @WorkerThread
        fun openStream(): InputStream = ParcelFileDescriptor.AutoCloseInputStream(open())
    }

    fun isLocal(raw: String): Boolean {
        val input = raw.trim()
        return input.startsWith('/') || input.startsWith("file:", true) || input.startsWith("content:", true)
    }

    /** Null is reserved for non-local input. Invalid local paths must not fall back to web search. */
    @WorkerThread
    fun resolve(context: Context, raw: String): Source? {
        val input = raw.trim()
        if (!isLocal(input)) return null
        val app = context.applicationContext
        if (input.startsWith('/')) {
            val literal = File(input)
            val path = if ('%' in input && !literal.exists()) Uri.decode(input) else input
            return local(app, path)
        }
        val uri = Uri.parse(input).normalizeScheme()
        require(uri.isHierarchical) { "文件地址格式无效" }
        if (uri.scheme == "file") {
            require(uri.authority.isNullOrEmpty() || uri.authority.equals("localhost", true)) {
                "不支持远程文件主机"
            }
            return local(app, requireNotNull(uri.path) { "文件路径为空" })
        }
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "内容地址缺少提供方" }
        if (uri.authority == "${app.packageName}.desktopdrop") {
            val original = DesktopFileDropProvider.originalSource(app, uri)
            if (original.scheme == "file") return local(app, requireNotNull(original.path))
        } else {
            requireGrant(app, uri)
        }
        val resolver = app.contentResolver
        val display = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && it.moveToFirst()) it.getString(index) else null
        }
        val title = (display ?: uri.lastPathSegment.orEmpty()).substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "未命名文件" }
        val type = resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        return Source(uri, title, mime(title, type)) {
            if (uri.authority != "${app.packageName}.desktopdrop") requireGrant(app, uri)
            resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException("文件提供方未返回内容")
        }
    }

    private fun requireGrant(app: Context, uri: Uri) {
        val read = app.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (read != PackageManager.PERMISSION_GRANTED) throw SecurityException("请通过系统文件选择器授权读取该文件")
    }

    private fun mime(title: String, reported: String?): String = when {
        title.endsWith(".pdf", true) || reported == "application/pdf" -> "application/pdf"
        !reported.isNullOrBlank() && reported != "application/octet-stream" -> reported
        else -> FileFormatRegistry.mimeType(title)
    }

    @Suppress("DEPRECATION")
    private fun local(app: Context, path: String): Source {
        require(path.startsWith('/') && '\u0000' !in path) { "请使用完整的本地文件路径" }
        val file = File(path).canonicalFile
        val shared = Environment.getExternalStorageDirectory().canonicalFile
        val desktop = File(app.filesDir.canonicalFile, "documents/桌面")
        if (file.startsWith(shared)) {
            val allowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
                else app.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            val parts = file.relativeTo(shared).path.lowercase(Locale.ROOT).split('/')
            if (!allowed || ".androiddesktop-trash" in parts ||
                parts.zipWithNext().any { (dir, child) -> dir == "android" && (child == "data" || child == "obb") }) {
                throw SecurityException("共享文件尚未授权或位于受限目录")
            }
        } else if (!file.startsWith(desktop)) {
            throw SecurityException("只允许打开已授权的共享存储或桌面文件")
        }
        if (!file.isFile || !file.canRead()) throw FileNotFoundException("文件不存在或不可读")
        return Source(Uri.fromFile(file), file.name, mime(file.name, null)) {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                // Check the opened object, not just the path resolved before an asynchronous handoff.
                if (Os.readlink("/proc/self/fd/${descriptor.fd}") != file.path) {
                    throw SecurityException("文件实际位置已改变")
                }
                descriptor
            } catch (failure: Exception) {
                descriptor.close()
                throw failure
            }
        }
    }
}
