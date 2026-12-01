package io.github.androiddesktop

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Read-only, process-local file leases. Only the app can create a lease. */
class DesktopFileDropProvider : ContentProvider() {
    private data class Entry(val source: Uri, val title: String, val mime: String)

    companion object {
        private val entries = ConcurrentHashMap<String, Entry>()

        internal fun register(context: Context, file: File, title: String, mime: String): Uri =
            register(context, Uri.fromFile(file), title, mime)

        internal fun originalSource(context: Context, source: Uri): Uri {
            val authority = "${context.packageName}.desktopdrop"
            require(source.scheme == ContentResolver.SCHEME_CONTENT ||
                (source.scheme == ContentResolver.SCHEME_FILE && !source.path.isNullOrBlank())) { "无效的文件来源" }
            return if (source.scheme == ContentResolver.SCHEME_CONTENT && source.authority == authority) {
                source.lastPathSegment?.let(entries::get)?.source ?: throw FileNotFoundException("文件投放已结束")
            } else source
        }

        internal fun register(context: Context, source: Uri, title: String, mime: String): Uri {
            val id = UUID.randomUUID().toString()
            entries[id] = Entry(source, title, mime)
            return Uri.Builder().scheme("content").authority("${context.packageName}.desktopdrop")
                .appendPath(id).build()
        }

        internal fun unregister(uri: Uri) { uri.lastPathSegment?.let(entries::remove) }
    }

    private fun entry(uri: Uri): Entry = uri.lastPathSegment?.let(entries::get)
        ?: throw FileNotFoundException("文件投放已结束")

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = entry(uri).mime

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val item = entry(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val values = columns.map { column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> item.title
                OpenableColumns.SIZE -> readAsHost { size(item.source) }
                else -> null
            }
        }.toTypedArray()
        return MatrixCursor(columns).apply { addRow(values) }
    }

    // Content providers grant the source to the desktop. The receiver holds a read grant only for this lease.
    private inline fun <T> readAsHost(action: () -> T): T {
        val identity = Binder.clearCallingIdentity()
        return try { action() } finally { Binder.restoreCallingIdentity(identity) }
    }

    private fun size(source: Uri): Long? {
        if (source.scheme == ContentResolver.SCHEME_FILE) return File(requireNotNull(source.path)).length()
        return try {
            requireNotNull(context).contentResolver.query(source, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                val column = it.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && it.moveToFirst() && !it.isNull(column)) it.getLong(column) else null
            }
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("文件投放仅支持读取")
        val source = entry(uri).source
        return readAsHost {
            requireNotNull(context).contentResolver.openFileDescriptor(source, "r") ?: throw FileNotFoundException("文件来源不可读")
        }
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (mode != "r") throw FileNotFoundException("文件投放仅支持读取")
        val source = entry(uri).source
        return readAsHost {
            requireNotNull(context).contentResolver.openAssetFileDescriptor(source, "r") ?: throw FileNotFoundException("文件来源不可读")
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
