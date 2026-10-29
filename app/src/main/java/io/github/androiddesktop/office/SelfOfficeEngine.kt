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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Serial owner of one Rust text document and its local working copy.
 *
 * Every JSON request that can reach document data is parsed and executed here. The View only
 * receives complete render/result JSON and never parses or saves document-sized payloads.
 */
internal class SelfOfficeEngine(
    private val context: Context,
    private val host: Host,
) : AutoCloseable {
    interface Host {
        fun uiReady(generation: Long)
        fun requestOpen(generation: Long)
        fun requestCreate(format: String, generation: Long)
        fun emitMessage(json: String, generation: Long)
        fun saveAsRequested(file: File, title: String, generation: Long)
        fun sourceChanged(source: OfficeSource, generation: Long)
        fun saveFinished(success: Boolean, generation: Long)
        fun readClipboard(id: Any, generation: Long)
        fun writeClipboard(text: String, generation: Long)
        fun printDocument(generation: Long)
        fun closeReady(id: Any, uncommitted: Boolean, generation: Long)
    }

    private val generation = AtomicLong()
    private val unsaved = AtomicBoolean()
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SelfOfficeDocument").apply { isDaemon = true }
    }

    private var document: SelfOfficeDocument? = null
    private var source: OfficeSource? = null
    private var workingFile: File? = null
    private var pendingExport: File? = null
    // Snapshotting never changes Rust's save point; only a failed destination write sets this.
    private var pendingSourceWrite = false
    private var title = ""
    private var format = "docx"
    private var disposed = false

    val hasUnsavedChanges: Boolean get() = unsaved.get()
    fun isCurrent(token: Long): Boolean = !disposed && token == generation.get()

    fun open(value: OfficeSource) {
        val token = generation.incrementAndGet()
        submit(token) { openDocument(value, token) }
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

    fun completeExport(file: File, target: Uri) {
        val token = generation.get()
        submit(token) { runSaveOperation(token) { completeExportOnWorker(file, target, token) } }
    }

    fun cancelExport(file: File) {
        val token = generation.get()
        submit(token) { cancelExportOnWorker(file, token) }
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

    private fun openDocument(value: OfficeSource, token: Long) {
        val extension = textExtension(value)
            ?: throw IllegalArgumentException("只能打开 docx 或 odt 文档")
        emit(loading("正在打开 ${value.title}…"), token)
        val candidateWorking = newOwnedFile("open", extension, context.filesDir)
        var candidate: SelfOfficeDocument? = null
        var installed = false
        try {
            copyUri(value.uri, candidateWorking)
            candidate = SelfOfficeDocument.open(candidateWorking)
            val info = candidate.query(infoQuery())
            if (info.optString("format") !in setOf("docx", "odt")) {
                throw IllegalArgumentException("只能打开 docx 或 odt 文档")
            }
            checkGeneration(token)
            val previousWorking = workingFile
            pendingExport?.delete()
            document?.close()
            document = candidate
            candidate = null
            workingFile = candidateWorking
            installed = true
            source = value
            pendingExport = null
            pendingSourceWrite = false
            title = value.title
            format = info.getString("format")
            unsaved.set(false)
            previousWorking?.takeIf { it.absolutePath != candidateWorking.absolutePath }?.delete()
            remember(value)
            emitDocument(info, token)
        } catch (error: Throwable) {
            candidate?.close()
            if (!installed) candidateWorking.delete()
            throw error
        }
    }

    private fun createDocument(value: String, token: Long) {
        if (value !in setOf("docx", "odt")) throw IllegalArgumentException("只支持新建 docx 或 odt 文档")
        emit(loading("正在新建${if (value == "odt") " ODT" else " DOCX"} 文档…"), token)
        val candidate = SelfOfficeDocument.createText(value)
        var created: SelfOfficeDocument? = candidate
        try {
            val info = candidate.query(infoQuery())
            checkGeneration(token)
            val previousWorking = workingFile
            pendingExport?.delete()
            document?.close()
            document = candidate
            created = null
            workingFile = null
            source = null
            pendingExport = null
            pendingSourceWrite = false
            title = "未命名文档.$value"
            format = value
            unsaved.set(false)
            previousWorking?.delete()
            emitDocument(info, token)
        } catch (error: Throwable) {
            created?.close()
            throw error
        }
    }

    private fun emitDocument(info: JSONObject, token: Long) {
        val current = document ?: throw IllegalStateException("文档尚未打开")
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
            emit(
                JSONObject()
                    .put("type", "document")
                    .put("title", title)
                    .put("info", JSONObject(info.toString()))
                    .put("offset", offset)
                    .put("total", total)
                    .put("paragraphs", paragraphs),
                token,
            )
            offset += paragraphs.length()
            if (paragraphs.length() == 0) break
        } while (offset < total)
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
            host.sourceChanged(target, token)
            emit(saved(info, target.title), token)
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
            host.sourceChanged(savedSource, token)
            emit(saved(info, targetTitle), token)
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
        host.saveFinished(false, token)
    }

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

    private fun textExtension(source: OfficeSource): String? {
        val candidates = listOf(
            source.title.substringAfterLast('.', ""),
            source.uri.lastPathSegment.orEmpty().substringAfterLast('.', ""),
        )
        return candidates.firstOrNull { it.equals("docx", true) || it.equals("odt", true) }
            ?.lowercase()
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
        if (target.scheme == "file") {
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
            return
        }
        val output = context.contentResolver.openOutputStream(target, "wt")
            ?: throw IllegalArgumentException("无法写入所选文档")
        output.use {
            source.inputStream().use { input -> input.copyTo(it) }
            it.flush()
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
            throw error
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
        }
        executor.shutdown()
    }

    private class CancellationException : RuntimeException()

    private companion object {
        const val PARAGRAPH_BATCH = 128
    }
}
