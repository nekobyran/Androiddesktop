package io.github.androiddesktop.browser

import android.app.DownloadManager
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.MainActivity
import io.github.androiddesktop.media.BuiltinMediaPanel
import io.github.androiddesktop.files.FileApplicationRouter
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exercises the real Android DownloadManager behind [BrowserDownloads] against a local HTTP fixture:
 * real bytes on disk, durable system records, no overwrite on duplicate names, a clear rejection of
 * non-HTTP sources, cancel refusing a finished download, and routing a shared download URI into the
 * real builtin text window.
 */
@RunWith(AndroidJUnit4::class)
class BrowserDownloadsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    // ASCII leaf keeps the HTTP Content-Disposition header unambiguous; Unicode stays in content.
    private val fixtureName = "${UUID.randomUUID()}-report.txt"
    private val fixture = LocalHttpFixture(fixtureName, "浏览器下载夹具 Ω 🐱".toByteArray(Charsets.UTF_8))
    private val createdIds = ArrayList<Long>()
    private val defaultsFile get() = File(context.filesDir, "default-file-apps.json")

    @After
    fun tearDown() {
        // Remove only the records this suite created; the production layer never deletes a finished
        // user file on its own, and neither does this cleanup.
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        createdIds.forEach { id -> runCatching { manager.remove(id) } }
        createdIds.clear()
        fixture.stop()
    }

    @Test
    fun downloadsRealBytesAndKeepsDurableSystemRecord() {
        fixture.start()
        val id = enqueue(fixture.fileUrl())
        val finished = awaitRecord(id, DownloadManager.STATUS_SUCCESSFUL)
        assertEquals(fixtureName, finished.fileName)

        val onDisk = File(BrowserDownloads.downloadsDirectory(), finished.fileName)
        assertTrue(onDisk.isFile)
        assertArrayEquals(fixture.payload, onDisk.readBytes())

        val opened = await { done -> BrowserDownloads.openFile(context, id) { done(it) } }.getOrThrow()
        assertEquals(fixtureName, opened.fileName)
        val bytes = context.contentResolver.openInputStream(opened.uri)!!.use { it.readBytes() }
        assertArrayEquals(fixture.payload, bytes)

        // A second query stands in for a fresh window reading the platform's persistent record.
        val again = awaitQuery().single { it.id == id }
        assertEquals(DownloadManager.STATUS_SUCCESSFUL, again.status)
        assertEquals(finished.fileName, again.fileName)
    }

    @Test
    fun duplicateNameGetsDistinctFileAndDoesNotOverwrite() {
        fixture.start()
        val first = enqueue(fixture.fileUrl())
        val second = enqueue(fixture.fileUrl())
        assertNotEquals(first, second)
        val firstRecord = awaitRecord(first, DownloadManager.STATUS_SUCCESSFUL)
        val secondRecord = awaitRecord(second, DownloadManager.STATUS_SUCCESSFUL)
        assertEquals(fixtureName, firstRecord.fileName)
        assertEquals(numbered(fixtureName, 1), secondRecord.fileName)
        val firstFile = File(BrowserDownloads.downloadsDirectory(), firstRecord.fileName)
        val secondFile = File(BrowserDownloads.downloadsDirectory(), secondRecord.fileName)
        assertTrue(firstFile.isFile)
        assertTrue(secondFile.isFile)
        assertArrayEquals(fixture.payload, firstFile.readBytes())
        assertArrayEquals(fixture.payload, secondFile.readBytes())
    }

    @Test
    fun cancelRemovesUnfinishedDownloadAndRefusesFinishedOne() {
        fixture.start()
        val id = enqueue(fixture.slowUrl())
        awaitRecord(id, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING)
        val cancelled = await { done -> BrowserDownloads.cancel(context, id) { done(it) } }
        assertTrue(cancelled.isSuccess)
        assertTrue(awaitQuery().none { it.id == id })

        val doneId = enqueue(fixture.fileUrl())
        awaitRecord(doneId, DownloadManager.STATUS_SUCCESSFUL)
        val refused = await { done -> BrowserDownloads.cancel(context, doneId) { done(it) } }
        assertTrue(refused.isFailure)
    }

    @Test
    fun nonHttpSourceFailsWithClearError() {
        val result = await { done ->
            BrowserDownloads.enqueue(context, BrowserDownloadRequest(url = "ftp://example.com/file.txt"), done)
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun sharedDownloadUriRoutesIntoBuiltinTextWindowAndReadsContent() = preservingDefaults {
        fixture.start()
        val id = enqueue(fixture.fileUrl())
        awaitRecord(id, DownloadManager.STATUS_SUCCESSFUL)
        val opened = await { done -> BrowserDownloads.openFile(context, id) { done(it) } }.getOrThrow()
        defaultsFile.writeText("{}", Charsets.UTF_8)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            onMainAction { router(activity).open(opened.uri, opened.fileName, opened.mimeType) }
            await("default route opens builtin text window reading real content") {
                onMain {
                    media(activity).values.any { panel ->
                        descendants(panel).filterIsInstance<TextInputEditText>()
                            .any { it.text.toString().contains("浏览器下载夹具") }
                    }
                }
            }
            // choose = true must show the handler chooser instead of opening directly.
            onMainAction { router(activity).open(opened.uri, opened.fileName, opened.mimeType, choose = true) }
            await("explicit Open With shows chooser") {
                onMain { windows(activity).values.any { findButton(it, "Androiddesktop 文本") != null } }
            }
        }
    }

    @Test
    fun queuedDownloadDoesNotReplaceTheHistoryToolInABackgroundBrowser() {
        fixture.start()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: AndroidDesktopBrowserPanel
            scenario.onActivity { activity ->
                panel = AndroidDesktopBrowserPanel(activity, activity, {}, onDetachTab = {}, onOpenNewWindow = {}, onCloseWindow = {})
                activity.setContentView(panel)
                descendants(panel).filterIsInstance<EditText>().first().apply {
                    setText(fixture.fileUrl())
                    onEditorAction(EditorInfo.IME_ACTION_GO)
                }
                panel.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_H, 0, KeyEvent.META_CTRL_ON))
                panel.setForeground(false)
            }
            var id = -1L
            await("browser download handoff") {
                val record = awaitQuery().firstOrNull { it.fileName.startsWith(fixtureName.substringBefore("-report")) }
                if (record != null) {
                    id = record.id
                    if (id !in createdIds) createdIds += id
                }
                record?.status == DownloadManager.STATUS_SUCCESSFUL
            }
            assertTrue(id > 0)
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertTrue("Download callback replaced the user's history tool", descendants(panel).filterIsInstance<BrowserLibraryPanel>().single().isShown)
                assertTrue(descendants(panel).none { it is BrowserDownloadsPanel })
                panel.dispose()
            }
        }
    }

    private fun preservingDefaults(action: () -> Unit) {
        val previous = defaultsFile.takeIf { it.exists() }?.readBytes()
        try {
            action()
        } finally {
            if (previous == null) defaultsFile.delete() else defaultsFile.writeBytes(previous)
        }
    }

    private fun enqueue(url: String): Long {
        val id = await { done ->
            BrowserDownloads.enqueue(
                context,
                BrowserDownloadRequest(url = url, mimeType = "text/plain", contentDisposition = fixture.contentDisposition),
                done,
            )
        }.getOrThrow()
        createdIds += id
        assertTrue(id > 0L)
        return id
    }

    private fun awaitQuery(): List<BrowserDownloadRecord> =
        await { done -> BrowserDownloads.query(context) { done(it) } }.getOrThrow()

    private fun awaitRecord(id: Long, vararg statuses: Int): BrowserDownloadRecord {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            val record = awaitQuery().firstOrNull { it.id == id }
            if (record != null && statuses.contains(record.status)) return record
            SystemClock.sleep(200)
        }
        fail("Timed out waiting for download $id in ${statuses.toList()}")
        error("unreachable")
    }

    private fun <T> await(call: ((Result<T>) -> Unit) -> Unit): Result<T> {
        val latch = CountDownLatch(1)
        var result: Result<T>? = null
        call { value -> result = value; latch.countDown() }
        assertTrue("callback timed out", latch.await(15, TimeUnit.SECONDS))
        assertNotNull(result)
        return result!!
    }

    /** Mirrors BrowserDownloads' own duplicate-name scheme for assertions. */
    private fun numbered(leaf: String, index: Int): String {
        val dot = leaf.lastIndexOf('.')
        return if (dot <= 0) "$leaf ($index)" else "${leaf.substring(0, dot)} ($index)${leaf.substring(dot)}"
    }

    private fun router(activity: MainActivity): FileApplicationRouter =
        field<Lazy<FileApplicationRouter>>(activity, "fileApplicationRouterDelegate").value

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T

    private fun media(activity: MainActivity): Map<Int, BuiltinMediaPanel> = field(activity, "mediaPanels")

    private fun windows(activity: MainActivity): Map<Int, View> = field(activity, "columnViews")

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun findButton(view: View, label: String) =
        descendants(view).filterIsInstance<com.google.android.material.button.MaterialButton>()
            .firstOrNull { it.text.toString() == label }

    private fun onMainAction(action: () -> Unit) = instrumentation.runOnMainSync { action() }

    private fun <T> onMainValue(action: () -> T): T {
        var result: T? = null
        onMainAction { result = action() }
        return requireNotNull(result)
    }

    private fun onMain(check: () -> Boolean) = onMainValue(check)

    private fun await(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        fail("Timed out: $stage")
    }

    /** Minimal HTTP/1.1 fixture: a fixed payload for the fast path and a slow body for cancel. */
    private class LocalHttpFixture(private val name: String, val payload: ByteArray) {
        private lateinit var server: ServerSocket
        @Volatile private var running = false
        private val clients = ConcurrentHashMap.newKeySet<Socket>()
        private val workers = ConcurrentHashMap.newKeySet<Thread>()
        val contentDisposition: String get() = "attachment; filename=\"$name\""

        fun start() {
            server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            running = true
            Thread {
                while (running) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    clients.add(socket)
                    val worker = Thread {
                        try { if (running) serve(socket) } catch (_: SocketException) {
                            // Download cancellation closes its TCP peer; this is an expected terminal state.
                        } finally {
                            socket.close()
                            clients.remove(socket)
                            workers.remove(Thread.currentThread())
                        }
                    }.apply { isDaemon = true }
                    workers.add(worker)
                    worker.start()
                }
            }.apply { isDaemon = true }.start()
        }

        fun stop() {
            running = false
            runCatching { server.close() }
            clients.toList().forEach { it.close() }
            workers.toList().forEach { it.join(2000) }
        }

        fun fileUrl(): String = "http://127.0.0.1:${server.localPort}/file"

        fun slowUrl(): String = "http://127.0.0.1:${server.localPort}/slow"

        private fun serve(socket: Socket) {
            socket.use { client ->
                val input = client.getInputStream().bufferedReader()
                val requestLine = input.readLine() ?: return
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val out = client.getOutputStream()
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/octet-stream\r\n" +
                    "Content-Disposition: $contentDisposition\r\n" +
                    "Content-Length: ${payload.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.US_ASCII))
                if (requestLine.contains("/slow")) {
                    payload.forEach { byte ->
                        if (!running) return
                        out.write(byte.toInt())
                        out.flush()
                        SystemClock.sleep(1_500)
                    }
                } else {
                    out.write(payload)
                }
                out.flush()
            }
        }
    }
}
