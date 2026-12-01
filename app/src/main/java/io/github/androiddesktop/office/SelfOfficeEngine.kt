package io.github.androiddesktop.office

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** One exported document resource whose stream is already open on the owning worker. */
internal class SelfOfficeMedia(
    val mime: String,
    val length: Long,
    val stream: InputStream,
)

/**
 * Serial owner of one Rust text document and its local working copy.
 *
 * Every JSON request that can reach document data is parsed and executed here. The View only
 * receives complete render/result JSON and never parses or saves document-sized payloads.
 */
internal class SelfOfficeEngine(
    private val context: Context,
    private val host: Host,
    private val family: OfficeFamily = OfficeFamily.Text,
) : AutoCloseable {
    interface Host {
        fun uiReady(generation: Long)
        fun requestOpen(generation: Long)
        fun requestCreate(format: String, generation: Long)
        fun emitMessage(json: String, generation: Long)
        fun saveAsRequested(file: File, title: String, generation: Long)
        fun sourceChanged(source: OfficeSource?, title: String, generation: Long)
        fun saveFinished(success: Boolean, generation: Long)
        fun readClipboard(id: Any, generation: Long)
        fun writeClipboard(text: String, generation: Long)
        fun spreadsheetClipboardRead(request: JSONObject, generation: Long)
        fun spreadsheetClipboardWrite(text: String, request: JSONObject, generation: Long)
        fun printDocument(generation: Long)
        fun closeReady(id: Any, uncommitted: Boolean, generation: Long)
        fun pickImage(id: Any, selection: JSONObject, maxWidthPt: Double, generation: Long)
    }

    private val generation = AtomicLong()
    private val unsaved = AtomicBoolean()
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SelfOfficeDocument").apply { isDaemon = true }
    }

    @Volatile var spreadsheetDocumentId: String? = null
        private set
    @Volatile var spreadsheetSessionId: String? = null
        private set
    private var pendingSpreadsheetSave: JSONObject? = null
    private var document: SelfOfficeDocument? = null
    private var source: OfficeSource? = null
    private var workingFile: File? = null
    private var pendingExport: File? = null
    // Snapshotting never changes Rust's save point; only a failed destination write sets this.
    private var pendingSourceWrite = false
    private var title = ""
    private var format = "docx"
    @Volatile private var docId = 0L
    private var mediaDirectory: File? = null
    private var mediaSequence = 0L
    private val mediaCache = HashMap<String, MediaEntry>()
    @Volatile private var disposed = false

    val hasUnsavedChanges: Boolean get() = unsaved.get()
    fun isCurrent(token: Long): Boolean = !disposed && token == generation.get()

    fun open(value: OfficeSource, importCopy: Boolean = false) {
        val token = generation.incrementAndGet()
        submit(token) { openDocument(value, token, importCopy) }
    }

    fun create(value: String) {
        val token = generation.incrementAndGet()
        submit(token) { createDocument(value, token) }
    }

    /** Receives the unparsed WebView bridge payload. All document-sized work stays on the worker. */
    fun dispatch(text: String) {
        val token = generation.get()
        submit(token) {
            val message = JSONObject(text)
            if (family == OfficeFamily.Spreadsheet && message.optString("type") !in setOf("ready", "open", "create")) {
                spreadsheetMessage(message, token)
                return@submit
            }
            when (message.optString("type")) {
                "ready" -> host.uiReady(token)
                "open" -> host.requestOpen(token)
                "create" -> host.requestCreate(message.getString("format"), token)
                "command" -> try {
                    command(message, token)
                } catch (error: Throwable) {
                    postError(errorMessage(error), message.opt("id"), token)
                }
                "query" -> try {
                    query(message, token)
                } catch (error: Throwable) {
                    postError(errorMessage(error), message.opt("id"), token)
                }
                "save" -> runSaveOperation(token) { save(token) }
                "save-as" -> runSaveOperation(token) { saveAs(token) }
                "print" -> host.printDocument(token)
                "clipboard-read" -> host.readClipboard(message.get("id"), token)
                "clipboard-write" -> host.writeClipboard(message.optString("text"), token)
                "pick-image" -> try {
                    host.pickImage(
                        message.get("id"),
                        JSONObject(message.getJSONObject("selection").toString()),
                        message.optDouble("maxWidthPt", 420.0),
                        token,
                    )
                } catch (error: Throwable) {
                    postError(errorMessage(error), message.opt("id"), token)
                }
                "close-ready" ->
                    host.closeReady(message.get("id"), message.optBoolean("uncommitted", false), token)
                else -> postError("不支持的文档消息：${message.optString("type")}", null, token)
            }
        }
    }

    fun save() {
        val token = generation.get()
        submit(token) { runSaveOperation(token) { save(token) } }
    }

    fun requestCloseFlush(id: Long) {
        val token = generation.get()
        submit(token) {
            emit(JSONObject().put("type", "close-request").put("id", id)
                .put("documentId", spreadsheetDocumentId ?: JSONObject.NULL)
                .put("sessionId", spreadsheetSessionId ?: JSONObject.NULL), token)
        }
    }

    fun completeExport(file: File, target: Uri) {
        val token = generation.get()
        submit(token) { runSaveOperation(token) { completeExportOnWorker(file, target, token) } }
    }

    fun cancelExport(file: File) {
        val token = generation.get()
        submit(token) { cancelExportOnWorker(file, token) }
    }

    fun insertImage(id: Any, uri: Uri, selection: JSONObject, maxWidthPt: Double) {
        val token = generation.get()
        submit(token) {
            try {
                insertImageOnWorker(id, uri, selection, maxWidthPt, token)
            } catch (error: Throwable) {
                postError(errorMessage(error), id, token)
            }
        }
    }

    fun cancelPickImage(id: Any) {
        val token = generation.get()
        submit(token) { emitPickCancelled(id, token) }
    }

    fun failPick(id: Any, message: String) {
        val token = generation.get()
        submit(token) { postError(message, id, token) }
    }

    private fun insertImageOnWorker(id: Any, uri: Uri, selection: JSONObject, maxWidthPt: Double, token: Long) {
        val current = document ?: throw IllegalStateException("请先打开文档")
        val temp = newOwnedFile("image", "bin", context.cacheDir)
        try {
            copyUri(uri, temp)
            val measurement = SelfOfficeImageImport.measure(temp, maxWidthPt)
            val command = JSONObject()
                .put("action", "insert_image")
                .put("selection", JSONObject(selection.toString()))
                .put("path", temp.absolutePath)
                .put("mime", measurement.mime)
                .put("width_pt", measurement.widthPt)
                .put("height_pt", measurement.heightPt)
            val reply = current.execute(command)
            val response = JSONObject()
                .put("type", "result")
                .put("id", id)
                .put("info", reply)
            reply.optJSONObject("selection")?.let { response.put("selection", it) }
            reply.optJSONObject("change")?.let { response.put("change", it) }
            if (reply.optJSONObject("change")?.optBoolean("structural") == true) {
                response.put("structure", queryStructure(current))
            } else {
                val paragraph = reply.optJSONObject("selection")?.optJSONObject("anchor")?.optInt("paragraph")
                    ?: selection.optJSONObject("anchor")?.optInt("paragraph")
                    ?: 0
                val page = current.query(
                    JSONObject()
                        .put("query", "paragraphs")
                        .put("offset", paragraph)
                        .put("limit", 1),
                )
                response
                    .put("offset", page.getInt("offset"))
                    .put("removeCount", 1)
                    .put("paragraphs", page.getJSONArray("paragraphs"))
                    .put("total", page.getInt("total"))
            }
            unsaved.set(pendingSourceWrite || reply.optBoolean("dirty", false))
            emit(response, token)
        } finally {
            temp.delete()
        }
    }

    private fun emitPickCancelled(id: Any, token: Long) {
        val current = document ?: return
        emit(
            JSONObject()
                .put("type", "result")
                .put("id", id)
                .put("cancelled", true)
                .put("info", current.query(infoQuery())),
            token,
        )
    }

    private fun submit(token: Long, operation: () -> Unit) {
        executor.execute {
            if (disposed || token != generation.get()) return@execute
            try {
                operation()
            } catch (error: Throwable) {
                if (token == generation.get() && !disposed) postError(errorMessage(error), null, token)
            }
        }
    }

    private fun openDocument(value: OfficeSource, token: Long, importCopy: Boolean) {
        val extension = SelfOfficeFormats.extension(value)
            ?: throw IllegalArgumentException(if (family == OfficeFamily.Spreadsheet) "只能打开 XLSX 表格" else "只能打开 DOCX 或 ODT 文档")
        require(SelfOfficeFormats.family(extension) == family) { "文件类型与编辑器不匹配" }
        emit(loading("正在打开 ${value.title}…"), token)
        val candidateWorking = newOwnedFile("open", extension, context.filesDir)
        var candidate: SelfOfficeDocument? = null
        var installed = false
        try {
            copyUri(value.uri, candidateWorking)
            candidate = SelfOfficeDocument.open(candidateWorking)
            val info = candidate.query(infoQuery())
            val actualFormat = info.optString("format")
            if (actualFormat !in SelfOfficeFormats.editableExtensions || SelfOfficeFormats.family(actualFormat) != family) {
                throw IllegalArgumentException("文件内容与编辑器类型不匹配")
            }
            checkGeneration(token)
            val previousWorking = workingFile
            pendingExport?.delete()
            document?.close()
            document = candidate
            candidate = null
            workingFile = candidateWorking
            installed = true
            source = if (importCopy) null else value
            pendingExport = null
            pendingSourceWrite = false
            title = value.title
            format = info.getString("format")
            docId = info.optLong("id")
            resetMediaDirectory()
            unsaved.set(false)
            previousWorking?.takeIf { it.absolutePath != candidateWorking.absolutePath }?.delete()
            if (!importCopy) remember(value)
            host.sourceChanged(source, title, token)
            emitDocument(info, token)
        } catch (error: Throwable) {
            candidate?.close()
            if (!installed) candidateWorking.delete()
            throw error
        }
    }

    private fun createDocument(value: String, token: Long) {
        if (value !in SelfOfficeFormats.editableExtensions || SelfOfficeFormats.family(value) != family) {
            throw IllegalArgumentException(if (family == OfficeFamily.Spreadsheet) "只支持新建 XLSX 表格" else "只支持新建 DOCX 或 ODT 文档")
        }
        emit(loading(if (family == OfficeFamily.Spreadsheet) "正在新建 XLSX 表格…" else "正在新建 ${value.uppercase()} 文档…"), token)
        val newWorkbook = if (family == OfficeFamily.Spreadsheet) newOwnedFile("new", "xlsx", context.filesDir) else null
        var created: SelfOfficeDocument? = null
        var installed = false
        try {
            val candidate = if (newWorkbook != null) SelfOfficeDocument.createWorkbook(newWorkbook, "Sheet1") else SelfOfficeDocument.createText(value)
            created = candidate
            val info = candidate.query(infoQuery())
            checkGeneration(token)
            val previousWorking = workingFile
            pendingExport?.delete()
            document?.close()
            document = candidate
            created = null
            workingFile = newWorkbook
            installed = true
            source = null
            pendingExport = null
            pendingSourceWrite = false
            title = if (family == OfficeFamily.Spreadsheet) "未命名表格.xlsx" else "未命名文档.$value"
            format = value
            docId = info.optLong("id")
            resetMediaDirectory()
            unsaved.set(false)
            previousWorking?.delete()
            host.sourceChanged(null, title, token)
            emitDocument(info, token)
        } catch (error: Throwable) {
            created?.close()
            if (!installed) newWorkbook?.delete()
            throw error
        }
    }

    private fun emitDocument(info: JSONObject, token: Long) {
        val current = document ?: throw IllegalStateException("文档尚未打开")
        if (family == OfficeFamily.Spreadsheet) {
            val sheets = current.query(JSONObject().put("query", "sheets")).getJSONArray("sheets")
            spreadsheetDocumentId = info.get("id").toString()
            spreadsheetSessionId = UUID.randomUUID().toString()
            emit(JSONObject().put("type", "workbook").put("documentId", spreadsheetDocumentId)
                .put("sessionId", spreadsheetSessionId).put("title", title).put("info", info)
                .put("activeSheetId", sheets.getJSONObject(0).getString("id"))
                .put("sheets", sheets).put("capabilities", spreadsheetCapabilities(info)), token)
            return
        }
        val tree = queryStructure(current)
        var offset = 0
        var total = 0
        do {
            checkGeneration(token)
            val page = current.query(
                JSONObject()
                    .put("query", "paragraphs")
                    .put("offset", offset)
                    .put("limit", PARAGRAPH_BATCH),
            )
            val paragraphs = page.getJSONArray("paragraphs")
            total = page.getInt("total")
            val message = JSONObject()
                .put("type", "document")
                .put("title", title)
                .put("info", JSONObject(info.toString()))
                .put("offset", offset)
                .put("total", total)
                .put("paragraphs", paragraphs)
            if (offset == 0) message.put("structure", tree)
            emit(message, token)
            offset += paragraphs.length()
            if (paragraphs.length() == 0) break
        } while (offset < total)
    }

    /** Called only when the block tree changed or history moved, never for plain text edits. */
    private fun queryStructure(current: SelfOfficeDocument): JSONObject =
        current.query(JSONObject().put("query", "structure"))

    fun spreadsheetCapabilities(info: JSONObject? = null): JSONObject {
        val caps = info?.optJSONObject("caps")
        return JSONObject().apply {
            put("open", true).put("create", true).put("saveAs", true)
            put("clipboardRead", true).put("clipboardWrite", caps?.optBoolean("clipboardRange") == true)
            put("save", caps?.optBoolean("save") == true)
            put("computedRange", caps?.optBoolean("computedCells") == true)
            put("editCell", caps?.optBoolean("setCellInput") == true)
            put("paste", caps?.optBoolean("paste") == true)
            put("clearRange", caps?.optBoolean("clearCells") == true)
            put("copyRange", caps?.optBoolean("clipboardRange") == true)
            put("undo", caps?.optBoolean("undoRedo") == true).put("redo", caps?.optBoolean("undoRedo") == true)
            put("addSheet", caps?.optBoolean("addSheet") == true)
            put("renameSheet", caps?.optBoolean("renameSheet") == true)
            put("format", caps?.optBoolean("formatCells") == true)
            put("dimensions", caps?.optBoolean("dimensions") == true)
            put("columnWidth", caps?.optBoolean("columnWidth") == true)
        }
    }

    private fun sameSpreadsheetSession(message: JSONObject): Boolean =
        (if (message.isNull("documentId")) null else message.optString("documentId")) == spreadsheetDocumentId &&
            (if (message.isNull("sessionId")) null else message.optString("sessionId")) == spreadsheetSessionId

    private fun spreadsheetMessage(message: JSONObject, token: Long) {
        if (!sameSpreadsheetSession(message)) return
        if (message.optString("type") == "close-ready") {
            host.closeReady(message.get("id"), message.optBoolean("uncommitted"), token)
            return
        }
        val current = document ?: return
        try {
            when (message.getString("type")) {
                "command" -> {
                    val result = current.execute(message.getJSONObject("command"))
                    val info = current.query(infoQuery())
                    unsaved.set(pendingSourceWrite || info.optBoolean("dirty"))
                    val response = spreadsheetResult(message, info).put("info", info)
                    if (result.has("sheets")) response.put("sheets", result.get("sheets"))
                    if (result.has("activeSheetId")) response.put("activeSheetId", result.get("activeSheetId"))
                    emit(response, token)
                }
                "query" -> {
                    val result = current.query(message.getJSONObject("query"))
                    val info = current.query(infoQuery())
                    emit(spreadsheetResult(message, info).put("result", result), token)
                }
                "save", "save-as" -> {
                    pendingSpreadsheetSave = message
                    runSaveOperation(token) { if (message.getString("type") == "save") save(token) else saveAs(token) }
                }
                "clipboard-read" -> host.spreadsheetClipboardRead(message, token)
                "clipboard-write" -> {
                    val range = JSONObject(message.getJSONObject("range").toString()).put("query", "clipboard_range")
                    host.spreadsheetClipboardWrite(current.query(range).getString("text"), message, token)
                }
            }
        } catch (error: Throwable) {
            val info = current.query(infoQuery())
            emit(spreadsheetResult(message, info).put("error", JSONObject().put("message", errorMessage(error))), token)
        }
    }

    fun completeSpreadsheetClipboard(message: JSONObject, text: String?, error: String? = null) {
        val token = generation.get()
        submit(token) {
            if (!sameSpreadsheetSession(message)) return@submit
            val info = document?.query(infoQuery()) ?: return@submit
            val response = spreadsheetResult(message, info)
            if (error != null) response.put("error", JSONObject().put("message", error))
            else response.put("result", if (text == null) JSONObject() else JSONObject().put("text", text))
            emit(response, token)
        }
    }

    private fun spreadsheetResult(request: JSONObject, info: JSONObject) = JSONObject()
        .put("type", "result").put("id", request.get("id"))
        .put("documentId", request.get("documentId")).put("sessionId", request.get("sessionId"))
        .put("requestRevision", request.get("revision")).put("revision", info.get("revision"))

    private fun finishSpreadsheetSave(info: JSONObject?, token: Long, cancelled: Boolean = false, error: String? = null) {
        val request = pendingSpreadsheetSave ?: return
        pendingSpreadsheetSave = null
        val currentInfo = info ?: document?.query(infoQuery()) ?: return
        val response = spreadsheetResult(request, currentInfo).put("info", currentInfo)
        if (cancelled) response.put("cancelled", true)
        if (error != null) response.put("error", JSONObject().put("message", error))
        if (!cancelled && error == null) response.put("title", title)
        emit(response, token)
    }

    private fun command(message: JSONObject, token: Long) {
        val current = document ?: throw IllegalStateException("请先打开文档")
        val id = message.opt("id") ?: throw IllegalArgumentException("命令缺少 id")
        val command = message.getJSONObject("command")
        val reply = current.execute(command)
        val response = JSONObject()
            .put("type", "result")
            .put("id", id)
            .put("info", reply)
        reply.optJSONObject("selection")?.let { response.put("selection", it) }
        reply.optJSONObject("change")?.let { response.put("change", it) }
        unsaved.set(pendingSourceWrite || reply.optBoolean("dirty", false))
        val historyMove = command.optString("action").let { it == "undo" || it == "redo" }
        if (historyMove || reply.optJSONObject("change")?.optBoolean("structural") == true) {
            response.put("structure", queryStructure(current))
        }

        message.optJSONObject("refresh")?.let { refresh ->
            val offset = refresh.getInt("offset")
            val limit = refresh.getInt("limit")
            val page = current.query(
                JSONObject()
                    .put("query", "paragraphs")
                    .put("offset", offset)
                    .put("limit", limit),
            )
            response
                .put("offset", page.getInt("offset"))
                .put("removeCount", refresh.optInt("removeCount", 0))
                .put("paragraphs", page.getJSONArray("paragraphs"))
                .put("total", page.getInt("total"))
        }
        emit(response, token)
    }

    private fun query(message: JSONObject, token: Long) {
        val current = document ?: throw IllegalStateException("请先打开文档")
        val id = message.opt("id") ?: throw IllegalArgumentException("查询缺少 id")
        val result = current.query(message.getJSONObject("query"))
        emit(
            JSONObject()
                .put("type", "query-result")
                .put("id", id)
                .put("result", result),
            token,
        )
    }

    private fun save(token: Long) {
        val current = document ?: throw IllegalStateException("请先打开文档")
        if (pendingExport != null) throw IllegalStateException("请先完成或取消当前另存为")
        val target = source
        if (target == null) {
            saveAs(token)
            return
        }
        if (target.uri.scheme != "file") {
            throw IllegalStateException("系统共享文件不能安全地原位覆盖，请使用“另存为”保存到本地文件。")
        }
        val staging = newOwnedFile("save", format, context.cacheDir)
        try {
            val snapshot = snapshot(current, staging)
            try {
                writeToUri(staging, target.uri)
            } catch (error: Throwable) {
                pendingSourceWrite = true
                unsaved.set(true)
                throw error
            }
            pendingSourceWrite = false
            val info = try {
                // The target is complete; acknowledge the exact snapshot revision as the save point.
                markSaved(current, snapshot.getLong("revision"))
            } catch (error: Throwable) {
                unsaved.set(true)
                throw error
            }
            unsaved.set(info.optBoolean("dirty", false))
            host.sourceChanged(target, target.title, token)
            emit(saved(info, target.title), token)
            finishSpreadsheetSave(info, token)
            host.saveFinished(true, token)
        } finally {
            staging.delete()
        }
    }

    private fun saveAs(token: Long) {
        val current = document ?: throw IllegalStateException("请先打开文档")
        val export = pendingExport ?: newOwnedFile("export", format, context.cacheDir)
        snapshot(current, export)
        pendingExport = export
        host.saveAsRequested(export, title, token)
    }

    private fun completeExportOnWorker(file: File, target: Uri, token: Long) {
        val current = document ?: throw IllegalStateException("请先打开文档")
        val export = pendingExport
        if (export == null || export.absolutePath != file.absolutePath) {
            throw IllegalArgumentException("另存为文件不属于当前文档")
        }
        if (target.scheme != "file") {
            throw IllegalArgumentException("另存为需要使用应用内本地文件位置")
        }
        val targetExtension = target.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        if (targetExtension != format) {
            throw IllegalArgumentException("另存为文件必须使用 .$format 扩展名")
        }
        val latest = newOwnedFile("export-current", format, context.cacheDir)
        try {
            val snapshot = snapshot(current, latest)
            writeToUri(latest, target)
            val info = markSaved(current, snapshot.getLong("revision"))
            val targetTitle = target.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: title
            val savedSource = OfficeSource(target, targetTitle)
            source = savedSource
            title = targetTitle
            pendingSourceWrite = false
            pendingExport = null
            export.delete()
            remember(savedSource)
            unsaved.set(info.optBoolean("dirty", false))
            host.sourceChanged(savedSource, targetTitle, token)
            emit(saved(info, targetTitle), token)
            finishSpreadsheetSave(info, token)
            host.saveFinished(true, token)
        } finally {
            latest.delete()
        }
    }

    private fun cancelExportOnWorker(file: File, token: Long) {
        val export = pendingExport
        if (export == null || export.absolutePath != file.absolutePath) return
        val current = document
        pendingExport = null
        export.delete()
        unsaved.set(pendingSourceWrite || current?.query(infoQuery())?.optBoolean("dirty", false) == true)
        finishSpreadsheetSave(current?.query(infoQuery()), token, cancelled = true)
        host.saveFinished(false, token)
    }

    /**
     * Serves one referenced document resource to the WebView request thread.
     *
     * The single worker owns the document, so the export and the file open both happen there and the
     * caller receives an already open stream; replacing the cache directory later cannot cut it off.
     */
    fun openMedia(docId: Long, resource: String, timeoutMillis: Long = MEDIA_TIMEOUT_MILLIS): SelfOfficeMedia? {
        if (disposed) return null
        val future = CompletableFuture<SelfOfficeMedia?>()
        try {
            executor.execute {
                val media = try {
                    if (disposed || this.docId != docId) null
                    else document?.let { exportMedia(it, resource) }
                } catch (error: Throwable) {
                    Log.w("SelfOfficeEngine", "Unable to export media $resource", error)
                    null
                }
                // A caller that already timed out owns nothing, so the late stream is closed here.
                if (!future.complete(media)) media?.stream?.close()
            }
        } catch (_: RejectedExecutionException) {
            return null
        }
        return try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // Completion can land between the timeout and the cancel, so close that late stream too.
            if (!future.cancel(false)) future.getNow(null)?.stream?.close()
            Log.w("SelfOfficeEngine", "Media export timed out: $resource")
            null
        } catch (error: ExecutionException) {
            Log.w("SelfOfficeEngine", "Media export failed: $resource", error)
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            if (!future.cancel(false)) future.getNow(null)?.stream?.close()
            null
        }
    }

    private fun exportMedia(current: SelfOfficeDocument, resource: String): SelfOfficeMedia? {
        val directory = mediaDirectory ?: return null
        val entry = mediaCache[resource]?.takeIf { it.file.isFile }
            ?: writeMedia(current, directory, resource)
        return SelfOfficeMedia(entry.mime, entry.file.length(), FileInputStream(entry.file))
    }

    private fun writeMedia(current: SelfOfficeDocument, directory: File, resource: String): MediaEntry {
        directory.mkdirs()
        val target = File(directory, "media-${++mediaSequence}.bin")
        return try {
            val reply = current.execute(
                JSONObject()
                    .put("action", "export_media")
                    .put("resource", resource)
                    .put("path", target.absolutePath),
            )
            MediaEntry(target, reply.getString("mime")).also { mediaCache[resource] = it }
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    private fun resetMediaDirectory() {
        mediaDirectory?.deleteRecursively()
        mediaCache.clear()
        mediaSequence = 0
        val directory = File(context.cacheDir, "self-office-media-${UUID.randomUUID()}")
        directory.mkdirs()
        mediaDirectory = directory
    }

    private class MediaEntry(val file: File, val mime: String)

    private fun snapshot(current: SelfOfficeDocument, path: File): JSONObject =
        current.execute(
            JSONObject()
                .put("action", "snapshot_to")
                .put("path", path.absolutePath),
        )

    private fun markSaved(current: SelfOfficeDocument, revision: Long): JSONObject {
        current.execute(
            JSONObject()
                .put("action", "mark_saved")
                .put("revision", revision),
        )
        return current.query(infoQuery())
    }

    private fun remember(source: OfficeSource) {
        try {
            OfficeDocuments.remember(context, source)
        } catch (error: Exception) {
            Log.w("SelfOfficeEngine", "Unable to update the recent document index", error)
        }
    }

    private fun copyUri(uri: Uri, target: File) {
        val input = if (uri.scheme == "file") {
            FileInputStream(requireNotNull(uri.path))
        } else {
            context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("无法读取 ${uri.lastPathSegment ?: "所选文档"}")
        }
        input.use { copy(it, target) }
    }

    private fun copy(input: InputStream, target: File) {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { output ->
            input.copyTo(output)
            output.fd.sync()
        }
    }

    private fun writeToUri(source: File, target: Uri) {
        check(target.scheme == "file") { "文档写入只接受本地文件" }
        val destination = File(requireNotNull(target.path))
        destination.parentFile?.mkdirs()
        val atomic = AtomicFile(destination)
        val output = atomic.startWrite()
        try {
            source.inputStream().use { it.copyTo(output) }
            output.fd.sync()
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun newOwnedFile(prefix: String, extension: String, directory: File): File {
        directory.mkdirs()
        val file = File(directory, "self-office-$prefix-${UUID.randomUUID()}.$extension")
        check(!file.exists()) { "无法分配文档工作文件" }
        return file
    }

    private fun infoQuery() = JSONObject().put("query", "info")
    private fun loading(message: String) = JSONObject().put("type", "loading").put("message", message)
    private fun saved(info: JSONObject, value: String) =
        JSONObject().put("type", "saved").put("title", value).put("info", info)

    private fun checkGeneration(token: Long) {
        if (disposed || token != generation.get()) throw CancellationException()
    }

    private fun emit(value: JSONObject, token: Long) {
        if (token == generation.get() && !disposed) host.emitMessage(value.toString(), token)
    }

    private fun postError(message: String, id: Any?, token: Long) {
        if (token != generation.get() || disposed) return
        val value = JSONObject().put("type", "error").put("message", message)
        if (id != null) value.put("id", id)
        host.emitMessage(value.toString(), token)
    }

    private fun errorMessage(error: Throwable): String =
        error.cause?.message ?: error.message ?: "文档操作失败"

    private fun runSaveOperation(token: Long, operation: () -> Unit) {
        try {
            operation()
        } catch (error: Throwable) {
            host.saveFinished(false, token)
            if (family == OfficeFamily.Spreadsheet && pendingSpreadsheetSave != null) {
                finishSpreadsheetSave(null, token, error = errorMessage(error))
            } else throw error
        }
    }

    override fun close() {
        disposed = true
        generation.incrementAndGet()
        executor.execute {
            pendingExport?.delete()
            pendingExport = null
            document?.close()
            document = null
            workingFile?.delete()
            workingFile = null
            source = null
            mediaDirectory?.deleteRecursively()
            mediaDirectory = null
            mediaCache.clear()
            docId = 0
        }
        executor.shutdown()
    }

    private class CancellationException : RuntimeException()

    private companion object {
        const val PARAGRAPH_BATCH = 128
        const val MEDIA_TIMEOUT_MILLIS = 5_000L
    }
}
