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

    class Session internal constructor(
        internal val context: Context,
        val source: Uri,
        val title: String,
        internal val directory: File,
        internal val document: Document,
    ) {
        @Volatile var closed = false
            internal set
        @Volatile var onSignal: ((Int, String) -> Unit)? = null
    }

    fun open(activity: Activity, source: Uri, title: String): CompletableFuture<Session> = submit {
        val context = activity.applicationContext
        initialize(activity)
        val directory = File(context.cacheDir, "office/documents/${UUID.randomUUID()}").apply { mkdirs() }
        val input = File(directory, title.substringAfterLast('/'))
        context.contentResolver.openInputStream(source).use { stream ->
            requireNotNull(stream) { "无法读取文档" }.use { inputStream -> input.outputStream().use(inputStream::copyTo) }
        }
        val document = office!!.documentLoad(input.toURI().toASCIIString())
            ?: throw IOException("LibreOffice 无法打开文档：${office!!.error}")
        val session = Session(context, source, title, directory, document)
        document.setMessageCallback { number, payload ->
            if (!session.closed) session.onSignal?.invoke(number, payload)
        }
        document.initializeForRendering()
        session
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
        LibreOfficeKit.init(activity)
        office = Office(requireNotNull(LibreOfficeKit.getLibreOfficeKitHandle()) { "LibreOffice 初始化失败" })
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
        action(session.document)
    }

    fun insertText(session: Session, text: String): CompletableFuture<Boolean> = withDocument(session) {
        NativeOfficeInterop.paste(it, "text/plain;charset=utf-8", text.toByteArray(Charsets.UTF_8))
    }

    fun selectedText(session: Session): CompletableFuture<String> = withDocument(session) {
        String(NativeOfficeInterop.selection(it), Charsets.UTF_8)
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

    fun export(session: Session, format: String): CompletableFuture<File> = withDocument(session) { document ->
        val target = File(session.directory, "export-${UUID.randomUUID()}.$format")
        writeNative(document, target, format)
        target
    }

    fun saveOriginal(session: Session): CompletableFuture<Unit> = withDocument(session) { document ->
        val format = session.title.substringAfterLast('.', "docx").lowercase()
        if (session.source.scheme == "file") {
            val original = File(requireNotNull(session.source.path))
            val pending = File(original.parentFile, ".androiddesktop-${UUID.randomUUID()}.$format")
            writeNative(document, pending, format)
            Os.rename(pending.path, original.path)
        } else {
            val pending = File(session.directory, "save-${UUID.randomUUID()}.$format")
            writeNative(document, pending, format)
            session.context.contentResolver.openOutputStream(session.source, "wt").use { output ->
                requireNotNull(output) { "文档未授予写入权限" }.use { stream -> pending.inputStream().use { it.copyTo(stream) } }
            }
            pending.delete()
        }
    }

    private fun writeNative(document: Document, target: File, format: String) {
        document.saveAs(target.toURI().toASCIIString(), format, "")
        if (!target.isFile || target.length() == 0L) throw IOException("文档保存失败：${office!!.error}")
    }

    fun close(session: Session): CompletableFuture<Unit> = submit {
        if (session.closed) return@submit
        session.closed = true
        session.onSignal = null
        session.document.setMessageCallback(null)
        session.document.destroy()
        session.directory.deleteRecursively()
        pixels = null
        bitmap?.recycle()
        bitmap = null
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
