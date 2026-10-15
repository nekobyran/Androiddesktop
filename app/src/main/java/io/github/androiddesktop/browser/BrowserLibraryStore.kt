package io.github.androiddesktop.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import io.github.androiddesktop.DesktopCoreNative
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** One bookmark or history entry exactly as Rust returns it; the UI renders these fields. */
data class BrowserLibraryEntry(
    val url: String,
    val title: String,
    val timestamp: Long,
)

/** One page of a search result: the full match count, the applied offset and the window itself. */
data class BrowserLibraryPage(
    val total: Int,
    val offset: Int,
    val entries: List<BrowserLibraryEntry>,
)

/**
 * Process-wide owner of the browser bookmark/history document.
 *
 * One background thread performs every read and write for the whole process, so parallel browser
 * windows and Activity recreation can never race two writers over the same index. The document is
 * persisted through [AtomicFile] and all parsing, deduplication, ordering, editing and search rules
 * stay in Rust; this object only maps native JSON to UI values.
 *
 * No Activity or View is held. Every request takes a [Context], reduced to its application context,
 * and reports through a callback, so callers filter results after their own view is disposed. The
 * thread is daemon and never shut down per window.
 */
object BrowserLibraryStore {
    const val COLLECTION_BOOKMARKS = 0
    const val COLLECTION_HISTORY = 1

    private const val ACTION_BOOKMARK_ADD = 0
    private const val ACTION_BOOKMARK_REMOVE = 1
    private const val ACTION_BOOKMARK_EDIT = 2
    private const val ACTION_BOOKMARK_CLEAR = 3
    private const val ACTION_HISTORY_VISIT = 4
    private const val ACTION_HISTORY_REMOVE = 5
    private const val ACTION_HISTORY_CLEAR = 6

    private const val FILE_NAME = "browser-library.json"

    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "androiddesktop-browser-library").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun index(context: Context): AtomicFile = AtomicFile(File(context.filesDir, FILE_NAME))

    /** Reads the stored document, or the canonical empty document when no file exists yet. */
    private fun readState(context: Context): String {
        val file = index(context)
        if (!file.baseFile.exists()) return DesktopCoreNative.browserLibraryEmptyState()
        return file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun writeState(context: Context, stateJson: String) {
        val file = index(context)
        val output = file.startWrite()
        try {
            output.write(stateJson.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun entriesOf(array: JSONArray): List<BrowserLibraryEntry> =
        List(array.length()) { position ->
            val entry = array.getJSONObject(position)
            BrowserLibraryEntry(
                url = entry.getString("url"),
                title = entry.getString("title"),
                timestamp = entry.getLong("timestamp"),
            )
        }

    private fun entriesOf(json: String): List<BrowserLibraryEntry> = entriesOf(JSONArray(json))

    private fun pageOf(json: String): BrowserLibraryPage {
        val page = JSONObject(json)
        return BrowserLibraryPage(
            total = page.getInt("total"),
            offset = page.getInt("offset"),
            entries = entriesOf(page.getJSONArray("entries")),
        )
    }

    private fun <T> request(context: Context, work: (Context) -> T, callback: (Result<T>) -> Unit) {
        val appContext = context.applicationContext
        io.execute {
            val result = runCatching { work(appContext) }
            mainHandler.post { callback(result) }
        }
    }

    private fun transition(
        context: Context,
        action: Int,
        url: String,
        title: String,
        timestamp: Long,
        oldUrl: String,
        callback: (Result<Unit>) -> Unit,
    ) {
        request(context, { app ->
            val next = DesktopCoreNative.browserLibraryTransition(
                readState(app),
                action,
                url,
                title,
                timestamp,
                oldUrl,
            )
            writeState(app, next)
        }, callback)
    }

    fun bookmarks(context: Context, callback: (Result<List<BrowserLibraryEntry>>) -> Unit) {
        request(context, { app ->
            entriesOf(DesktopCoreNative.browserLibraryEntries(readState(app), COLLECTION_BOOKMARKS))
        }, callback)
    }

    fun history(context: Context, callback: (Result<List<BrowserLibraryEntry>>) -> Unit) {
        request(context, { app ->
            entriesOf(DesktopCoreNative.browserLibraryEntries(readState(app), COLLECTION_HISTORY))
        }, callback)
    }

    fun search(
        context: Context,
        collection: Int,
        query: String,
        offset: Int,
        limit: Int,
        callback: (Result<BrowserLibraryPage>) -> Unit,
    ) {
        request(context, { app ->
            pageOf(
                DesktopCoreNative.browserLibraryQuery(
                    readState(app),
                    collection,
                    query,
                    offset,
                    limit,
                ),
            )
        }, callback)
    }

    /** Adds a bookmark, or updates the title and time of the existing entry with the same URL. */
    fun addBookmark(
        context: Context,
        url: String,
        title: String,
        timestamp: Long,
        callback: (Result<Unit>) -> Unit,
    ) = transition(context, ACTION_BOOKMARK_ADD, url, title, timestamp, "", callback)

    fun removeBookmark(context: Context, url: String, callback: (Result<Unit>) -> Unit) =
        transition(context, ACTION_BOOKMARK_REMOVE, url, "", 0L, "", callback)

    /** Edits a bookmark by its previous URL, so a changed URL stays one entry. */
    fun editBookmark(
        context: Context,
        oldUrl: String,
        url: String,
        title: String,
        timestamp: Long,
        callback: (Result<Unit>) -> Unit,
    ) = transition(context, ACTION_BOOKMARK_EDIT, url, title, timestamp, oldUrl, callback)

    fun clearBookmarks(context: Context, callback: (Result<Unit>) -> Unit) =
        transition(context, ACTION_BOOKMARK_CLEAR, "", "", 0L, "", callback)

    /** Records a page visit, refreshing the title and time and moving the URL to the front. */
    fun visitHistory(
        context: Context,
        url: String,
        title: String,
        timestamp: Long,
        callback: (Result<Unit>) -> Unit,
    ) = transition(context, ACTION_HISTORY_VISIT, url, title, timestamp, "", callback)

    fun removeHistory(context: Context, url: String, callback: (Result<Unit>) -> Unit) =
        transition(context, ACTION_HISTORY_REMOVE, url, "", 0L, "", callback)

    fun clearHistory(context: Context, callback: (Result<Unit>) -> Unit) =
        transition(context, ACTION_HISTORY_CLEAR, "", "", 0L, "", callback)
}
