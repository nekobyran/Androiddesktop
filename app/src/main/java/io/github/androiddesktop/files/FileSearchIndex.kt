package io.github.androiddesktop.files

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.os.Environment
import android.os.FileObserver
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import android.os.CancellationSignal
import android.os.Process
import android.util.Log
import androidx.annotation.Keep
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The database contains names only. Metadata and access are checked at result time. */
@Keep
internal class FileSearchIndex(
    context: Context,
    private val controller: AndroidFileManagerController,
) {
    private val db = Database(context.applicationContext)
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "androiddesktop-file-index").apply { isDaemon = true }
    }
    private val pending = AtomicBoolean()
    private val access = AtomicReference<Boolean?>()
    private val changed = ConcurrentHashMap.newKeySet<String>()
    private val shared by lazy { controller.sharedRoot.canonicalFile }
    private val roots by lazy { listOf(controller.documentsRoot, controller.aswDriveRoot, shared) }
    private val excluded by lazy {
        buildSet {
            add(controller.trashRoot.path)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(File(shared, "Android/data").path)
                add(File(shared, "Android/obb").path)
            }
        }
    }

    private val preferences = context.applicationContext.getSharedPreferences(
        "androiddesktop.customization.v1", Context.MODE_PRIVATE,
    )
    @Volatile private var enabled = preferences.getBoolean(ENABLED, true)
    private val active get() = enabled && !worker.isShutdown
    private val observers = mutableMapOf<File, FileObserver>()
    private val preferenceChanged = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == ENABLED || key == null) {
            val next = prefs.getBoolean(ENABLED, true)
            if (enabled != next) {
                enabled = next
                worker.execute { if (next) refresh() else clearIndex() }
            }
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceChanged)
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
        if (!enabled) worker.execute(::clearIndex)
        worker.scheduleWithFixedDelay(::refresh, 0, 5, TimeUnit.MINUTES)
    }

    private fun clearIndex() {
        stopObservers()
        changed.clear()
        if (!File(db.databaseName!!).exists()) return
        try {
            val sql = db.writableDatabase
            sql.beginTransactionNonExclusive()
            try {
                sql.delete("ready", null, null)
                sql.delete("files", null, null)
                sql.delete("folders", null, null)
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
        } catch (error: SQLiteException) {
            Log.e(TAG, "清空文件索引失败，${error.javaClass.simpleName}")
        }
    }

    @Suppress("DEPRECATION")
    private fun observe(granted: Boolean) {
        val targets = mutableSetOf(controller.documentsRoot, controller.desktopRoot)
        if (granted) targets.add(File(shared, Environment.DIRECTORY_DOWNLOADS))
        targets.removeAll { !it.isDirectory }
        (observers.keys - targets).forEach { observers.remove(it)?.stopWatching() }
        for (dir in targets - observers.keys) {
            val mask = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or
                FileObserver.MOVED_TO or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
            observers[dir] = object : FileObserver(dir.path, mask) {
                override fun onEvent(event: Int, path: String?) {
                    requestRefresh(dir.path)
                }
            }.also { it.startWatching() }
        }
    }

    private fun stopObservers() {
        observers.values.forEach { it.stopWatching() }
        observers.clear()
    }

    fun checkPermission(granted: Boolean) {
        if (active && access.get() != granted) requestRefresh()
    }

    fun requestRefresh(path: String? = null) {
        if (!active) return
        if (path != null) changed.add(path)
        if (pending.compareAndSet(false, true)) {
            worker.schedule({
                pending.set(false)
                refresh(full = false)
            }, 300, TimeUnit.MILLISECONDS)
        }
    }

    fun close() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceChanged)
        enabled = false
        worker.execute {
            stopObservers()
            db.close()
        }
        worker.shutdown()
    }

    private fun refresh() = refresh(full = true)

    private fun refresh(full: Boolean) {
        if (!active) return
        val granted = controller.hasBroadStorageAccess()
        val permissionChanged = access.getAndSet(granted) != granted
        val dirty = changed.toList().filter { changed.remove(it) }
        val ordered = if (granted) roots else listOf(shared) + roots.dropLast(1)
        observe(granted)
        for (root in ordered) {
            if (!active) return
            try {
                if (root == shared && !granted) {
                    if (permissionChanged || full) purge(root.path)
                } else if (full || root == shared && permissionChanged) {
                    sync(root)
                } else {
                    for (path in dirty) {
                        if (path != root.path && !path.startsWith("${root.path}/")) continue
                        if (excluded.any { path == it || path.startsWith("$it/") }) continue
                        sync(root, File(path))
                    }
                }
            } catch (error: Exception) {
                Log.w(TAG, "更新文件索引失败，${error.javaClass.simpleName}")
            }
        }
        if (active) observe(granted)
    }

    private fun sync(root: File, target: File? = null) {
        val queue = ArrayDeque<File>()
        queue.add(target ?: root)
        var visited = 0
        while (queue.isNotEmpty() && active) {
            if (root == shared && visited++ % 64 == 0 && !controller.hasBroadStorageAccess()) {
                purge(root.path)
                return
            }
            val dir = queue.removeFirst()
            val stamp = dir.lastModified()
            if (stamp == 0L || !dir.isDirectory || dir.canonicalFile != dir || !dir.canRead()) {
                purge(dir.path)
                if (dir == root) return
                continue
            }
            val children = mutableSetOf<String>()
            val unchanged = synchronized(db) {
                if (!active) return
                val sql = db.readableDatabase
                sql.rawQuery("SELECT path FROM files WHERE parent=? AND folder=1", arrayOf(dir.path)).use {
                    while (it.moveToNext()) children.add(it.getString(0))
                }
                sql.rawQuery("SELECT stamp FROM folders WHERE path=?", arrayOf(dir.path)).use {
                    it.moveToFirst() && it.getLong(0) == stamp
                }
            }
            if (dir != target && unchanged) {
                children.forEach { queue.add(File(it)) }
                continue
            }
            val encoded = readFolder(dir.path)
            if (encoded == null) {
                purge(dir.path)
                if (dir == root) return
                continue
            }
            synchronized(db) {
                if (!active) return
                val sql = db.writableDatabase
                sql.beginTransactionNonExclusive()
                try {
                    sql.delete("files", "parent=?", arrayOf(dir.path))
                    val addTerms = sql.compileStatement("INSERT INTO names(docid,terms) VALUES(?,?)")
                    addTerms.use { terms ->
                        sql.compileStatement("INSERT INTO files(path,parent,folded,folder) VALUES(?,?,?,?)").use { insert ->
                            insert.bindString(2, dir.path)
                            var offset = 0
                            while (offset < encoded.length) {
                                if (!active) return
                                val folder = encoded[offset] == 'd'
                                val end = encoded.indexOf('\u0000', offset + 1)
                                val path = File(dir, encoded.substring(offset + 1, end)).path
                                val foldedEnd = encoded.indexOf('\u0000', end + 1)
                                offset = encoded.indexOf('\u0000', foldedEnd + 1) + 1
                                if (path in excluded) continue
                                if (folder) {
                                    val existing = children.remove(path)
                                    if (target == null || !existing) queue.add(File(path))
                                }
                                insert.bindString(1, path)
                                insert.bindString(3, encoded.substring(end + 1, foldedEnd))
                                insert.bindLong(4, if (folder) 1L else 0L)
                                val id = insert.executeInsert()
                                if (offset > foldedEnd + 2) {
                                    terms.bindLong(1, id)
                                    terms.bindString(2, encoded.substring(foldedEnd + 1, offset - 1))
                                    terms.executeInsert()
                                }
                            }
                        }
                    }
                    children.forEach { removeTree(sql, it) }
                    sql.execSQL("INSERT OR REPLACE INTO folders(path,stamp) VALUES(?,?)", arrayOf(dir.path, stamp))
                    sql.setTransactionSuccessful()
                } finally {
                    sql.endTransaction()
                }
            }
        }
        if (target == null && active && root.isDirectory) synchronized(db) {
            if (active) db.writableDatabase.execSQL("INSERT OR IGNORE INTO ready VALUES(?)", arrayOf(root.path))
        }
    }

    private fun purge(path: String) = synchronized(db) {
        if (!active) return@synchronized
        val sql = db.writableDatabase
        removeTree(sql, path)
        sql.delete("ready", "path=?", arrayOf(path))
    }

    private fun removeTree(sql: SQLiteDatabase, path: String) {
        // Under SQLite BINARY collation '/' immediately precedes '0'.
        val range = arrayOf("$path/", "${path}0")
        sql.delete("files", "path>=? AND path<?", range)
        sql.delete("folders", "path=? OR (path>=? AND path<?)", arrayOf(path, *range))
    }

    /** Null requests the original bounded live walk while the first scan is incomplete. */
    fun search(directory: File, query: String, limit: Int, signal: CancellationSignal?): List<File>? {
        if (!active) return null
        val path = directory.path
        if (excluded.any { path == it || path.startsWith("$it/") }) return null
        val root = roots.firstOrNull { directory == it || path.startsWith("${it.path}/") } ?: return null
        if (root == shared) {
            val granted = controller.hasBroadStorageAccess()
            checkPermission(granted)
            if (!granted) throw SecurityException("共享存储权限已撤销")
        }
        val sql = db.readableDatabase
        sql.rawQuery("SELECT 1 FROM ready WHERE path=?", arrayOf(root.path)).use {
            if (!it.moveToFirst()) return null
        }
        val matches = ArrayList<File>()
        val key = queryKey(query)
        val folded = key.substringBefore('\u0000')
        val terms = key.substringAfter('\u0000').trim().split(' ').distinct().take(16).joinToString(" ")
        val args = arrayOf("$path/", "${path}0", folded, folded, folded, limit.toString())
        val where = "path>=? AND path<? AND instr(folded,?)>0 ORDER BY CASE WHEN folded=? THEN 0 WHEN instr(folded,?)=1 THEN 1 ELSE 2 END, length(folded), path LIMIT ?"
        val cursor = if (terms.isEmpty()) {
            sql.rawQuery("SELECT path FROM files WHERE $where", args, signal)
        } else {
            sql.rawQuery(
                "SELECT path FROM names CROSS JOIN files ON files.id=names.docid WHERE names MATCH ? AND $where",
                arrayOf(terms, *args), signal,
            )
        }
        cursor.use {
            while (cursor.moveToNext()) {
                signal?.throwIfCanceled()
                val file = File(cursor.getString(0))
                if (file.exists() && file.canRead() && file.canonicalFile == file) matches.add(file)
            }
        }
        if (root == shared && !controller.hasBroadStorageAccess()) {
            requestRefresh()
            throw SecurityException("共享存储权限已撤销")
        }
        return matches.takeIf { active }
    }

    private external fun queryKey(query: String): String
    private external fun readFolder(path: String): String?

    private class Database(context: Context) : SQLiteOpenHelper(
        context, File(context.noBackupFilesDir, "file-index-v1.db").path, null, 1,
    ) {
        init { setWriteAheadLoggingEnabled(true) }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE files(id INTEGER PRIMARY KEY, path TEXT UNIQUE, parent TEXT, folded TEXT, folder INTEGER)")
            db.execSQL("CREATE VIRTUAL TABLE names USING fts4(terms)")
            db.execSQL("CREATE TRIGGER forget_name BEFORE DELETE ON files BEGIN DELETE FROM names WHERE docid=OLD.id; END")
            db.execSQL("CREATE INDEX folder_children ON files(parent,folder)")
            db.execSQL("CREATE TABLE folders(path TEXT PRIMARY KEY, stamp INTEGER) WITHOUT ROWID")
            db.execSQL("CREATE TABLE ready(path TEXT PRIMARY KEY) WITHOUT ROWID")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            error("不支持的文件索引版本 $oldVersion → $newVersion")
        }
    }

    private companion object {
        const val ENABLED = "file_index_enabled"
        const val TAG = "FileSearchIndex"
        init { System.loadLibrary("androiddesktop_core") }
    }
}
