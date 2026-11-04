package io.github.androiddesktop

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Read-only, process-local file leases. Only the app can create a lease. */
class DesktopFileDropProvider : ContentProvider() {
    private data class Entry(val file: File, val title: String, val mime: String)

    companion object {
        private val entries = ConcurrentHashMap<String, Entry>()

        internal fun register(context: Context, file: File, title: String, mime: String): Uri {
            val id = UUID.randomUUID().toString()
            entries[id] = Entry(file, title, mime)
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
        val file = entry(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val values = columns.map { column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> file.title
                OpenableColumns.SIZE -> file.file.length()
                else -> null
            }
        }.toTypedArray()
        return MatrixCursor(columns).apply { addRow(values) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("文件投放仅支持读取")
        return ParcelFileDescriptor.open(entry(uri).file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
