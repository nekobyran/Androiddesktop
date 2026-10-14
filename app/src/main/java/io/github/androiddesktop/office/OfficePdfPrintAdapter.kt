package io.github.androiddesktop.office

import android.content.Context
import android.app.Activity
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import java.util.concurrent.Executors
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CancellationException
import org.json.JSONObject

class OfficePdfPrintAdapter private constructor(
    private val snapshot: NativeOfficeEngine.Session,
    private val file: File,
) : PrintDocumentAdapter() {
    @Volatile private var finished = false
    private var pageCount = 0
    internal fun countPages(): CompletableFuture<Int> {
        val result=CompletableFuture<Int>()
        io.execute {
            try {
                pageCount=ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor -> PdfRenderer(descriptor).use { it.pageCount } }
                result.complete(pageCount)
            } catch(error: Exception) { result.completeExceptionally(error) }
        }
        return result
    }
    override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?, cancellation: CancellationSignal,
        callback: LayoutResultCallback, extras: Bundle?) {
        countPages().whenComplete { pages, error -> main.post {
            if(finished || cancellation.isCanceled) callback.onLayoutCancelled()
            else if(error != null) callback.onLayoutFailed(error.message)
            else callback.onLayoutFinished(PrintDocumentInfo.Builder(file.name).setPageCount(pages)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), oldAttributes != newAttributes)
        } }
    }
    override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancellation: CancellationSignal, callback: WriteResultCallback) {
        writePages(pages, destination, cancellation).whenComplete { written, error -> main.post {
            if (finished || cancellation.isCanceled) callback.onWriteCancelled()
            else if (error != null) callback.onWriteFailed(error.message)
            else callback.onWriteFinished(written)
        } }
    }
    internal fun writePages(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancellation: CancellationSignal): CompletableFuture<Array<PageRange>> {
        val result=CompletableFuture<Array<PageRange>>()
        if (finished || cancellation.isCanceled) { destination.close(); result.completeExceptionally(CancellationException()); return result }
        val ranges = pages.mapNotNull { range ->
            val start = range.start.coerceAtLeast(0)
            val end = range.end.coerceAtMost(pageCount - 1)
            if (start <= end) PageRange(start, end) else null
        }.sortedBy { it.start }.fold(mutableListOf<PageRange>()) { result, range ->
            val previous = result.lastOrNull()
            if (previous != null && range.start <= previous.end + 1) result[result.lastIndex] = PageRange(previous.start, maxOf(previous.end, range.end))
            else result += range
            result
        }
        if (ranges.isEmpty()) { destination.close(); result.completeExceptionally(IOException("所选范围没有可打印的页面")); return result }
        val allPages = ranges.size == 1 && ranges[0].start == 0 && ranges[0].end == pageCount - 1
        val options = JSONObject().put("PageRange", JSONObject().put("type", "string").put("value",
            ranges.joinToString(",") { if (it.start == it.end) "${it.start + 1}" else "${it.start + 1}-${it.end + 1}" })).toString()
        val exported = if (allPages) CompletableFuture.completedFuture(file) else NativeOfficeEngine.export(snapshot, "pdf", options, retain=true)
        exported.whenComplete { selected, error -> io.execute {
            try {
                if (error != null) throw IOException("无法导出打印页面", error)
                if (finished || cancellation.isCanceled) throw CancellationException()
                ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output -> selected.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (!finished && !cancellation.isCanceled) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                } }
                if (finished || cancellation.isCanceled) result.completeExceptionally(CancellationException()) else result.complete(ranges.toTypedArray())
            } catch(cause: Exception) {
                destination.close()
                if (finished || cancellation.isCanceled) result.completeExceptionally(CancellationException()) else result.completeExceptionally(cause)
            } finally { if (!allPages) selected?.delete() }
        } }
        return result
    }
    override fun onFinish() {
        finished = true
        io.execute { NativeOfficeEngine.close(snapshot); NativeOfficeEngine.discardExport(file) }
    }
    companion object {
        private val io=Executors.newSingleThreadExecutor { task -> Thread(task, "Androiddesktop-print-io") }
        private val main=Handler(Looper.getMainLooper())
        internal fun create(session: NativeOfficeEngine.Session): CompletableFuture<OfficePdfPrintAdapter> =
            NativeOfficeEngine.printSnapshot(session).thenCompose { snapshot ->
                NativeOfficeEngine.export(snapshot, "pdf", retain=true).handle { file, error ->
                    if (error != null) { NativeOfficeEngine.close(snapshot); throw error }
                    OfficePdfPrintAdapter(snapshot, file)
                }
            }
        fun print(context: Context, session: NativeOfficeEngine.Session, onError: (Throwable) -> Unit) {
            val manager=context.getSystemService(Context.PRINT_SERVICE) as PrintManager
            create(session).whenComplete { adapter, error -> main.post {
                if (error != null) onError(error)
                else if (context is Activity && (context.isFinishing || context.isDestroyed)) adapter.onFinish()
                else try { manager.print(session.title, adapter, null) }
                catch (cause: Exception) { adapter.onFinish(); onError(cause) }
            } }
        }
    }
}
