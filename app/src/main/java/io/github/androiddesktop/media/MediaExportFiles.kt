package io.github.androiddesktop.media

import android.content.Context
import android.net.Uri
import android.system.Os
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CancellationException

/** Cancellation and final rename have one ordering, including simultaneous UI/worker requests. */
class MediaExportCancellation {
    private enum class Phase { Running, Cancelled, Committed }
    private var phase = Phase.Running
    private val lock = Any()
    val isCancelled get() = synchronized(lock) { phase == Phase.Cancelled }
    fun cancel(): Boolean = synchronized(lock) {
        if (phase == Phase.Committed) false else { phase = Phase.Cancelled; true }
    }
    fun commit(action: () -> Unit) = synchronized(lock) {
        if (phase == Phase.Cancelled) throw CancellationException()
        check(phase == Phase.Running)
        action(); phase = Phase.Committed
    }
}

internal object MediaSourceIdentity {
    /** FileProvider/content URIs, hard links, and file paths can describe the same original file. */
    fun requireDifferent(context: Context, sources: List<Uri>, destination: File) {
        if (!destination.exists()) return
        val target = Os.stat(destination.path)
        for (source in sources.distinct()) {
            context.contentResolver.openFileDescriptor(source, "r").use { descriptor ->
                val original = Os.fstat((descriptor ?: throw FileNotFoundException(source.toString())).fileDescriptor)
                require(original.st_dev != target.st_dev || original.st_ino != target.st_ino) {
                    "导出位置与原文件相同，请选择另一个文件名"
                }
            }
        }
    }
}
