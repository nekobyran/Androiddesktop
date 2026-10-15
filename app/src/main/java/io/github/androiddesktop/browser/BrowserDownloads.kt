package io.github.androiddesktop.browser

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.URLUtil
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

/**
 * One browser download request, assembled on the UI thread.
 *
 * [cookie] is produced by the UI-side CookieManager and forwarded as an HTTP header only. It is
 * never read back, compared, or logged here, and no URL that may carry sensitive query parameters
 * is written to a log or to the visible download description.
 */
data class BrowserDownloadRequest(
    val url: String,
    val userAgent: String? = null,
    val contentDisposition: String? = null,
    val mimeType: String? = null,
    val cookie: String? = null,
)

/** UI-facing snapshot of one real DownloadManager record, read from a single cursor row. */
data class BrowserDownloadRecord(
    val id: Long,
    val title: String,
    val status: Int,
    val reason: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val localUri: String?,
    val mimeType: String?,
    val fileName: String,
    val lastModifiedTime: Long,
) {
    val isActive: Boolean
        get() = status == DownloadManager.STATUS_PENDING ||
            status == DownloadManager.STATUS_RUNNING ||
            status == DownloadManager.STATUS_PAUSED
}

/** Real shared URI and MIME for one finished download, resolved only when the host opens that row. */
data class BrowserDownloadFile(
    val id: Long,
    val uri: Uri,
    val mimeType: String?,
    val fileName: String,
)

/**
 * Process-wide wrapper around the real Android DownloadManager.
 *
 * DownloadManager is the platform's own persistent store keyed by the calling app UID, so this
 * layer adds no private download database: records keep working across window closure and process
 * restarts on their own. The wrapper holds no Activity or View, keeps one background thread for the
 * whole process, and never shuts that thread down per window.
 *
 * Reading [query] uses a single cursor over the records the platform already scopes to this app; it
 * never issues per-row Binder lookups for URI or MIME. Those are fetched from the system only in
 * [openFile], for the single row the host actually opens. Callbacks are delivered on the main
 * thread so the browser UI can bind results directly.
 */
object BrowserDownloads {
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "androiddesktop-browser-downloads").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun downloadsDirectory(): File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /**
     * Enqueue a real system download and return the system download id.
     *
     * The id is exactly what DownloadManager assigned; callers read real progress and status through
     * [query]. Fails with the original error when the source is not HTTP(S), when the system rejects
     * the request, or when the destination cannot be created.
     */
    fun enqueue(
        context: Context,
        request: BrowserDownloadRequest,
        callback: (Result<Long>) -> Unit,
    ) {
        val appContext = context.applicationContext
        io.execute {
            val result = runCatching { enqueueBlocking(appContext, request) }
            mainHandler.post { callback(result) }
        }
    }

    /** List downloads this app owns, newest first. No polling loop is started; the UI asks on refresh. */
    fun query(context: Context, callback: (Result<List<BrowserDownloadRecord>>) -> Unit) {
        val appContext = context.applicationContext
        io.execute {
            val result = runCatching { queryBlocking(appContext) }
            mainHandler.post { callback(result) }
        }
    }

    /**
     * Cancel one unfinished download. DownloadManager.remove() also deletes the partial file, so a
     * completed download is refused here rather than silently deleting the user's file.
     */
    fun cancel(context: Context, id: Long, callback: (Result<Unit>) -> Unit) {
        val appContext = context.applicationContext
        io.execute {
            val result = runCatching { cancelBlocking(appContext, id) }
            mainHandler.post { callback(result) }
        }
    }

    /**
     * Resolve the real shared content URI and MIME for one finished download. The host's existing
     * file routing decides how to display it; this layer never opens a chooser itself.
     */
    fun openFile(context: Context, id: Long, callback: (Result<BrowserDownloadFile>) -> Unit) {
        val appContext = context.applicationContext
        io.execute {
            val result = runCatching {
                val manager = downloadManager(appContext)
                val record = recordById(manager, id)
                    ?: throw IllegalArgumentException("下载记录不存在")
                if (record.status != DownloadManager.STATUS_SUCCESSFUL) {
                    throw IllegalStateException("下载尚未完成，无法打开")
                }
                val uri = manager.getUriForDownloadedFile(id)
                    ?: throw IllegalStateException("系统未提供该下载的文件 URI")
                BrowserDownloadFile(
                    id = id,
                    uri = uri,
                    mimeType = manager.getMimeTypeForDownloadedFile(id) ?: record.mimeType,
                    fileName = record.fileName,
                )
            }
            mainHandler.post { callback(result) }
        }
    }

    private fun enqueueBlocking(context: Context, request: BrowserDownloadRequest): Long {
        val uri = Uri.parse(request.url)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("仅支持 HTTP 或 HTTPS 下载链接")
        }
        val manager = downloadManager(context)
        val leaf = leafFileName(URLUtil.guessFileName(request.url, request.contentDisposition, request.mimeType))
        val fileName = uniqueFileName(manager, leaf)
        val downloadRequest = DownloadManager.Request(uri).apply {
            setTitle(fileName)
            setDescription(uri.host.orEmpty())
            request.mimeType?.takeIf { it.isNotBlank() }?.let { setMimeType(it) }
            request.userAgent?.takeIf { it.isNotBlank() }?.let { addRequestHeader("User-Agent", it) }
            request.cookie?.takeIf { it.isNotBlank() }?.let { addRequestHeader("Cookie", it) }
            setAllowedOverMetered(true)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        }
        val id = manager.enqueue(downloadRequest)
        if (id <= 0L) throw IllegalStateException("系统下载服务拒绝了该下载请求")
        return id
    }

    private fun queryBlocking(context: Context): List<BrowserDownloadRecord> {
        val manager = downloadManager(context)
        return readRecords(manager, DownloadManager.Query())
            .sortedByDescending { it.lastModifiedTime }
    }

    private fun cancelBlocking(context: Context, id: Long) {
        val manager = downloadManager(context)
        val record = recordById(manager, id) ?: throw IllegalArgumentException("下载记录不存在")
        if (record.status == DownloadManager.STATUS_SUCCESSFUL) {
            throw IllegalStateException("该下载已完成，取消会删除已下载的文件，请改用文件管理器删除")
        }
        manager.remove(id)
    }

    private fun recordById(manager: DownloadManager, id: Long): BrowserDownloadRecord? =
        readRecords(manager, DownloadManager.Query().setFilterById(id)).firstOrNull()

    private fun readRecords(manager: DownloadManager, query: DownloadManager.Query): List<BrowserDownloadRecord> {
        val cursor = manager.query(query) ?: throw IOException("系统下载记录不可读")
        val records = ArrayList<BrowserDownloadRecord>()
        cursor.use { cursor ->
            while (cursor.moveToNext()) records += cursor.toRecord()
        }
        return records
    }

    /**
     * Pick a free leaf name: skip anything the system is still working on and anything already on
     * disk. Failed or already-removed records are ignored so they cannot keep a name taken forever.
     * Every enqueue runs on the single IO thread, so the check and the enqueue never interleave.
     */
    private fun uniqueFileName(manager: DownloadManager, leaf: String): String {
        val taken = readRecords(manager, DownloadManager.Query())
            .filter { it.isActive && it.fileName.isNotBlank() }
            .mapTo(HashSet()) { it.fileName }
        var candidate = leaf
        var index = 1
        while (taken.contains(candidate) || File(downloadsDirectory(), candidate).exists()) {
            candidate = numberedName(leaf, index)
            index += 1
        }
        return candidate
    }

    private fun numberedName(leaf: String, index: Int): String {
        val dot = leaf.lastIndexOf('.')
        return if (dot <= 0) {
            "$leaf ($index)"
        } else {
            "${leaf.substring(0, dot)} ($index)${leaf.substring(dot)}"
        }
    }

    /** Keep only the server-provided leaf name; a crafted relative path must never escape Downloads. */
    private fun leafFileName(guessed: String): String {
        val leaf = guessed.substringAfterLast('/').substringAfterLast('\\').trim()
        if (leaf.isEmpty() || leaf == "." || leaf == "..") {
            throw IllegalArgumentException("无法确定下载文件名")
        }
        return leaf
    }

    private fun downloadManager(context: Context): DownloadManager =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun Cursor.nullableString(column: String): String? {
        val index = getColumnIndexOrThrow(column)
        return if (isNull(index)) null else getString(index)
    }

    private fun Cursor.requiredLong(column: String): Long = getLong(getColumnIndexOrThrow(column))

    private fun Cursor.requiredInt(column: String): Int = getInt(getColumnIndexOrThrow(column))

    private fun Cursor.requiredString(column: String): String = getString(getColumnIndexOrThrow(column))

    private fun Cursor.toRecord(): BrowserDownloadRecord {
        val localUri = nullableString(DownloadManager.COLUMN_LOCAL_URI)
        val title = requiredString(DownloadManager.COLUMN_TITLE)
        // Only a file:// URI ends in the real leaf name; a content:// URI ends in a numeric id.
        val fileName = localUri
            ?.takeIf { Uri.parse(it).scheme == "file" }
            ?.let { Uri.parse(it).lastPathSegment }
            ?.takeIf { it.isNotBlank() }
            ?: title
        return BrowserDownloadRecord(
            id = requiredLong(DownloadManager.COLUMN_ID),
            title = title,
            status = requiredInt(DownloadManager.COLUMN_STATUS),
            reason = requiredInt(DownloadManager.COLUMN_REASON),
            bytesDownloaded = requiredLong(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
            totalBytes = requiredLong(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
            localUri = localUri,
            mimeType = nullableString(DownloadManager.COLUMN_MEDIA_TYPE),
            fileName = fileName,
            lastModifiedTime = requiredLong(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP),
        )
    }
}
