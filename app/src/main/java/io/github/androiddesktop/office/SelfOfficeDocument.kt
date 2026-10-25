package io.github.androiddesktop.office

import androidx.annotation.WorkerThread
import io.github.androiddesktop.DesktopCoreNative
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns a Rust document handle. Opening, querying, editing and saving are blocking:
 * the window owner calls these on its worker and closes the document when done.
 * Rust owns document data, dirty state, format validation and file commits.
 * Operations on one document are serialized by Rust; different documents can run concurrently.
 * A call racing close may finish if already in Rust, or fail as a closed handle.
 */
class SelfOfficeDocument private constructor(handle: Long) : AutoCloseable {
    private val nativeHandle = AtomicLong(handle)

    val isClosed: Boolean get() = nativeHandle.get() == 0L

    @WorkerThread
    fun query(request: JSONObject): JSONObject = JSONObject(
        DesktopCoreNative.selfOfficeQuery(handle(), request.toString()),
    )

    @WorkerThread
    fun execute(request: JSONObject): JSONObject = JSONObject(
        DesktopCoreNative.selfOfficeExecute(handle(), request.toString()),
    )

    @WorkerThread
    override fun close() {
        val handle = nativeHandle.getAndSet(0L)
        if (handle != 0L) DesktopCoreNative.selfOfficeClose(handle)
    }

    private fun handle(): Long = nativeHandle.get().also {
        check(it != 0L) { "Office document is closed" }
    }

    companion object {
        @JvmStatic
        @WorkerThread
        fun createText(format: String): SelfOfficeDocument = SelfOfficeDocument(
            DesktopCoreNative.selfOfficeCreate(format),
        )

        @JvmStatic
        @WorkerThread
        fun createWorkbook(file: File, sheet: String): SelfOfficeDocument = SelfOfficeDocument(
            DesktopCoreNative.selfOfficeCreateWorkbook(file.absolutePath, sheet),
        )

        @JvmStatic
        @WorkerThread
        fun open(file: File): SelfOfficeDocument = SelfOfficeDocument(
            DesktopCoreNative.selfOfficeOpen(file.absolutePath),
        )
    }
}
