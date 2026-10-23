package io.github.androiddesktop.office

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.system.Os
import org.libreoffice.kit.Document
import org.libreoffice.kit.LibreOfficeKit
import org.libreoffice.kit.Office
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** All LibreOffice JNI calls, extraction and file writes share one worker/SolarMutex owner. */
object NativeOfficeEngine {
    const val VERSION = "26.2.6.3"
    const val TILE_PIXELS = 384
    private const val ASSET_REVISION = "26.2.6.3-outline-emoji-1"
    private val worker by lazy { Handler(HandlerThread("Androiddesktop-office").apply { start() }.looper) }
    private var office: Office? = null
    private var pixels: ByteBuffer? = null
    private var bitmap: Bitmap? = null
    private var activeDocuments = 0
    private var loadPassword: String? = null
    private var passwordRequested = false
    private val writerAnnotationCommands = setOf(".uno:EditAnnotation", ".uno:ReplyComment",
        ".uno:DeleteComment", ".uno:DeleteCommentThread", ".uno:ResolveComment", ".uno:ResolveCommentThread")

    class PasswordRequiredException : IOException("此文档需要打开密码，或输入的密码不正确")

    class Session internal constructor(
        internal val context: Context,
        source: Uri,
        title: String,
        internal val directory: File,
        internal val document: Document,
        internal val viewId: Int,
        readOnly: Boolean,
    ) {
        var source = source
            internal set
        var title = title
            internal set
        var readOnly = readOnly
            internal set
        @Volatile var closed = false
            internal set
        @Volatile var onSignal: ((Int, String) -> Unit)? = null
        @Volatile internal var nativeContext: String? = null
        internal var documentFocusWaiter: CompletableFuture<Unit>? = null
        val documentType = document.documentType
        internal var tileTwipWidth = 0
        internal var tileTwipHeight = 0
    }

    fun open(activity: Activity, source: Uri, title: String, password: String? = null): CompletableFuture<Session> = submit {
        val context = activity.applicationContext
        initialize(activity)
        val directory = File(context.cacheDir, "office/documents/${UUID.randomUUID()}").apply { mkdirs() }
        val input = File(directory, title.substringAfterLast('/'))
        try {
            context.contentResolver.openInputStream(source).use { stream ->
                requireNotNull(stream) { "无法读取文档" }.use { inputStream -> input.outputStream().use(inputStream::copyTo) }
            }
            loadPassword = password
            passwordRequested = false
            val session = loadSession(context, source, title, directory, input, !isWritable(context, source))
            try { OfficeDocuments.remember(context, OfficeSource(source, title)) }
            catch (error: Exception) { session.document.destroy(); activeDocuments--; throw error }
            session
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
        } finally {
            loadPassword = null
            passwordRequested = false
        }
    }

    fun create(activity: Activity, kind: OfficeDocumentKind): CompletableFuture<OfficeSource> = submit {
        initialize(activity)
        val context = activity.applicationContext
        val file = OfficeDocuments.newFile(context, kind)
        val document = office!!.documentLoad("private:factory/${kind.factory}")
            ?: throw IOException("无法新建${kind.label}：${office!!.error}")
        try { writeNative(document, file, kind.extension) }
        catch (error: Exception) { file.delete(); throw error }
        finally { document.destroy() }
        val source = OfficeSource(Uri.fromFile(file), file.name)
        OfficeDocuments.remember(context, source)
        source
    }

    fun recentDocuments(context: Context): CompletableFuture<List<OfficeSource>> = submit { OfficeDocuments.recent(context.applicationContext) }

    private fun isWritable(context: Context, source: Uri): Boolean {
        if (source.scheme == "file") return File(requireNotNull(source.path)).canWrite()
        return try { context.contentResolver.openFileDescriptor(source, "rw")?.use { true } ?: false }
        catch (_: IOException) { false }
        catch (_: SecurityException) { false }
    }

    private fun loadSession(context: Context, source: Uri, title: String, directory: File, input: File, readOnly: Boolean = false): Session {
        val document = office!!.documentLoad(input.toURI().toASCIIString())
            ?: throw if (passwordRequested) PasswordRequiredException() else IOException("LibreOffice 无法打开文档：${office!!.error}")
        val session = Session(context, source, title, directory, document, NativeOfficeInterop.viewId(document), readOnly)
        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.i("OfficePaintProbe", "before-initialize ${NativeOfficeInterop.viewState(document).contentToString()}")
        document.setMessageCallback { number, payload ->
            if (number == Document.CALLBACK_CONTEXT_CHANGED) {
                session.nativeContext = payload.substringAfterLast(' ')
                if (session.nativeContext == "Text") worker.post {
                    if (session.nativeContext == "Text") {
                        val waiter = session.documentFocusWaiter
                        session.documentFocusWaiter = null
                        waiter?.complete(Unit)
                    }
                }
            }
            if (!session.closed) session.onSignal?.invoke(number, payload)
        }
        document.initializeForRendering()
        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.i("OfficePaintProbe", "after-initialize ${NativeOfficeInterop.viewState(document).contentToString()}")
        NativeOfficeInterop.setReadOnly(document, session.viewId, readOnly)
        activeDocuments++
        return session
    }

    private fun initialize(activity: Activity) {
        if (office != null) return
        val context = activity.applicationContext
        val marker = File(context.filesDir, "office-engine-version")
        if (!marker.isFile || marker.readText() != ASSET_REVISION) {
            unpack(context, "unpack", File(context.applicationInfo.dataDir))
            marker.writeText(ASSET_REVISION)
        }
        // The upstream APK's fontconfig cache path belongs to its original application id.
        val fontConfig = File(context.applicationInfo.dataDir, "etc/fonts/fonts.conf")
        val originalConfig = context.assets.open("unpack/etc/fonts/fonts.conf").bufferedReader().use { it.readText() }
        val cache = File(context.cacheDir, "office/fontconfig").apply { mkdirs() }
        val fontDirectory = File(context.applicationInfo.dataDir, "user/fonts").path
        val configured = originalConfig.replace("/data/data/org.documentfoundation.libreoffice/fontconfig", cache.path)
            .replace("</fontconfig>", "<dir>$fontDirectory</dir><selectfont><rejectfont><pattern><patelt name=\"family\"><string>Noto Color Emoji</string></patelt></pattern></rejectfont></selectfont></fontconfig>")
        if (configured != originalConfig) fontConfig.writeText(configured)
        LibreOfficeKit.putenv("SAL_LOG=+WARN")
        LibreOfficeKit.putenv("SAL_LOK_OPTIONS=compact_fonts")
        // Imported PDF graphics need VCL's renderer for Android's external tile buffer.
        LibreOfficeKit.putenv("DISABLE_SYSTEM_DEPENDENT_PRIMITIVE_RENDERER=1")
        LibreOfficeKit.init(activity)
        office = Office(requireNotNull(LibreOfficeKit.getLibreOfficeKitHandle()) { "LibreOffice 初始化失败" })
        office!!.setMessageCallback { number, url ->
            if (number == Document.CALLBACK_DOCUMENT_PASSWORD) {
                val password = if (passwordRequested) null else loadPassword
                passwordRequested = true
                NativeOfficeInterop.password(office!!, url.toByteArray(Charsets.UTF_8), password?.toByteArray(Charsets.UTF_8))
            }
        }
        // LO 26.2.6.3 suppresses ordinary Draw objects when tiled annotations are disabled.
        office!!.setOptionalFeatures(Document.LOK_FEATURE_DOCUMENT_PASSWORD)
    }

    private fun unpack(context: Context, asset: String, destination: File) {
        val children = requireNotNull(context.assets.list(asset))
        if (children.isEmpty()) {
            destination.parentFile!!.mkdirs()
            context.assets.open(asset).use { input -> destination.outputStream().use(input::copyTo) }
        } else {
            destination.mkdirs()
            children.forEach { unpack(context, "$asset/$it", File(destination, it)) }
        }
    }

    fun <T> withDocument(session: Session, action: (Document) -> T): CompletableFuture<T> = submit {
        check(!session.closed) { "文档窗口已关闭" }
        NativeOfficeInterop.activate(session.document, session.viewId)
        action(session.document)
    }

    fun insertText(session: Session, text: String): CompletableFuture<Boolean> = withDocument(session) {
        check(!session.readOnly) { "文档为只读，请先另存为副本" }
        NativeOfficeInterop.paste(it, "text/plain;charset=utf-8", text.toByteArray(Charsets.UTF_8))
    }

    fun selectedText(session: Session): CompletableFuture<String> = withDocument(session) {
        String(NativeOfficeInterop.selection(it, "text/plain;charset=utf-8"), Charsets.UTF_8)
    }

    fun selectedHtml(session: Session): CompletableFuture<String> = withDocument(session) {
        String(NativeOfficeInterop.selection(it, "text/html"), Charsets.UTF_8)
    }

    fun command(session: Session, name: String, arguments: String): CompletableFuture<Unit> {
        val ready = if (session.documentType == Document.DOCTYPE_TEXT && name in writerAnnotationCommands)
            documentAnnotationFocus(session) else CompletableFuture.completedFuture(Unit)
        return ready.thenCompose { withDocument(session) {
            NativeOfficeInterop.command(it, name, arguments.toByteArray(Charsets.UTF_8))
        } }
    }

    /** Writer's annotation shell ignores Id arguments; return to its text shell before dispatch. */
    private fun documentAnnotationFocus(session: Session): CompletableFuture<Unit> = submit {
        check(!session.closed) { "文档窗口已关闭" }
        if (session.nativeContext != "Annotation") return@submit CompletableFuture.completedFuture(Unit)
        session.documentFocusWaiter ?: CompletableFuture<Unit>().also { waiter ->
            session.documentFocusWaiter = waiter
            NativeOfficeInterop.activate(session.document, session.viewId)
            session.document.postKeyEvent(Document.KEY_EVENT_PRESS, 0, 1281)
            session.document.postKeyEvent(Document.KEY_EVENT_RELEASE, 0, 1281)
        }
    }.thenCompose { it }

    fun commandValues(session: Session, command: String): CompletableFuture<String> = withDocument(session) {
        String(NativeOfficeInterop.commandValues(it, command), Charsets.UTF_8)
    }

    fun paste(session: Session, mimeType: String, bytes: ByteArray): CompletableFuture<Boolean> = withDocument(session) {
        check(!session.readOnly) { "文档为只读，请先另存为副本" }
        NativeOfficeInterop.paste(it, mimeType, bytes)
    }

    fun copyExport(context: Context, file: File, target: Uri): CompletableFuture<Unit> = submit {
        copyToTarget(context, file, target)
        file.delete()
    }

    private fun copyToTarget(context: Context, file: File, target: Uri) {
        if (target.scheme == "file") {
            val original = File(requireNotNull(target.path))
            val pending = File(original.parentFile, ".androiddesktop-${UUID.randomUUID()}.${original.extension}")
            try { file.copyTo(pending); Os.rename(pending.path, original.path) }
            finally { pending.delete() }
        } else {
            requireNotNull(context.contentResolver.openOutputStream(target, "wt")) { "无法写入所选文件" }.use { output ->
                file.inputStream().use { it.copyTo(output) }
            }
        }
    }

    /** Native processing owns document layout and pixels; the display layer requests one tile. */
    fun paint(session: Session, x: Int, y: Int, width: Int, height: Int): CompletableFuture<ByteArray> = withDocument(session) { document ->
        val buffer = pixels ?: ByteBuffer.allocateDirect(TILE_PIXELS * TILE_PIXELS * 4).also { pixels = it }
        val image = bitmap ?: Bitmap.createBitmap(TILE_PIXELS, TILE_PIXELS, Bitmap.Config.ARGB_8888).also { bitmap = it }
        buffer.clear()
        document.paintTile(buffer, TILE_PIXELS, TILE_PIXELS, x, y, width, height)
        buffer.rewind()
        image.copyPixelsFromBuffer(buffer)
        ByteArrayOutputStream().use { output -> image.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() }
    }

    fun export(session: Session, format: String, options: String = "", retain: Boolean = false): CompletableFuture<File> = withDocument(session) { document ->
        val directory = if (retain) File(session.context.cacheDir, "office/exports").apply { mkdirs() } else session.directory
        val target = File(directory, "export-${UUID.randomUUID()}.$format")
        writeNative(document, target, format, options)
        target
    }

    fun discardExport(file: File): CompletableFuture<Unit> = submit { file.delete(); Unit }

    /** An immutable native snapshot keeps printing valid after its editor window closes. */
    fun printSnapshot(session: Session): CompletableFuture<Session> = withDocument(session) { document ->
        val directory = File(session.context.cacheDir, "office/print/${UUID.randomUUID()}").apply { mkdirs() }
        val format = when (document.documentType) {
            Document.DOCTYPE_SPREADSHEET -> "ods"
            Document.DOCTYPE_PRESENTATION -> "odp"
            Document.DOCTYPE_DRAWING -> "odg"
            else -> "odt"
        }
        val input = File(directory, "snapshot.$format")
        try {
            writeNative(document, input, format)
            loadSession(session.context, Uri.fromFile(input), session.title, directory, input)
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
        }
    }

    fun saveOriginal(session: Session): CompletableFuture<Unit> = withDocument(session) { document ->
        check(!session.readOnly) { "文档为只读，请另存为副本" }
        val format = session.title.substringAfterLast('.', "docx").lowercase()
        val checkpoint = File(session.directory, "document.$format")
        // A real native save resets LOK's modified baseline; a copy export deliberately preserves it.
        writeNative(document, checkpoint, format, "TakeOwnership")
        copyToTarget(session.context, checkpoint, session.source)
    }

    fun adoptSavedCopy(session: Session, target: Uri, title: String, clearModified: Boolean): CompletableFuture<Unit> = withDocument(session) { document ->
        session.source = target
        session.title = title
        session.readOnly = !isWritable(session.context, target)
        NativeOfficeInterop.setReadOnly(document, session.viewId, session.readOnly)
        if (clearModified) {
            val format = title.substringAfterLast('.').lowercase()
            writeNative(document, File(session.directory, "document.$format"), format, "TakeOwnership")
        }
        OfficeDocuments.remember(session.context, OfficeSource(target, title))
    }

    private fun writeNative(document: Document, target: File, format: String, options: String = "") {
        val saved = NativeOfficeInterop.saveAs(document, target.toURI().toASCIIString(), format, options.toByteArray(Charsets.UTF_8))
        if (!saved || !target.isFile || target.length() == 0L) throw IOException("文档保存失败：${office!!.error}")
    }

    fun close(session: Session): CompletableFuture<Unit> = submit {
        if (session.closed) return@submit
        session.closed = true
        session.documentFocusWaiter?.completeExceptionally(IllegalStateException("文档窗口已关闭"))
        session.documentFocusWaiter = null
        session.onSignal = null
        NativeOfficeInterop.activate(session.document, session.viewId)
        session.document.setMessageCallback(null)
        session.document.destroy()
        session.directory.deleteRecursively()
        activeDocuments--
        if (activeDocuments == 0) {
            pixels = null
            bitmap?.recycle()
            bitmap = null
        }
    }

    private fun <T> submit(action: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        worker.post {
            try { result.complete(action()) }
            catch (error: Exception) { result.completeExceptionally(error) }
        }
        return result
    }
}
