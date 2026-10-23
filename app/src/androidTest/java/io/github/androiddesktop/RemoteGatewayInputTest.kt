package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Remote desktop gateway input channel (ADREMOTE/5) driven over the gateway's real TLS server.
 *
 * The gateway is the process-wide [RemoteDesktopGateway] object shared with this instrumentation, so
 * the test speaks to its live loopback TLS listener exactly like a paired remote client: every control
 * line is a real `ADREMOTE/5|<token>|...` request, and the owner is registered through a real
 * [RemotePairingStore] (Rust token hashing, no mocked reply).
 *
 * Two behaviors are covered:
 *  - one persistent TLS input channel carrying many pointer/scroll/keyboard events plus release-input;
 *  - rejection of the wrong owner and of a pointer bound to a foreign display id.
 *
 * The gateway's ordinary control path answers one line and closes the socket, so ordinary commands use
 * a fresh TLS connection per call; only the input channel is meant to stay open. Because the real
 * pairing store is app state, [setUp] swaps the gateway onto a scratch store under a private test
 * directory and [tearDown] restores the original, so no real pairing is mutated.
 */
@RunWith(AndroidJUnit4::class)
class RemoteGatewayInputTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private lateinit var scratchDirectory: File
    private lateinit var originalStore: RemotePairingStore

    @Before
    fun setUp() {
        RemoteDesktopGateway.start(context)
        scratchDirectory = File(
            context.noBackupFilesDir,
            "remote-gateway-input-test-${UUID.randomUUID()}",
        ).apply { mkdirs() }
        originalStore = gatewayPairingStore()
        setGatewayPairingStore(RemotePairingStore(ScopedContext(context, scratchDirectory)))
    }

    @After
    fun tearDown() {
        setGatewayPairingStore(originalStore)
        scratchDirectory.deleteRecursively()
    }

    @Test
    fun persistentTlsInputChannelCarriesManyEvents() {
        val port = gatewayControlPort()
        val owner = newOwner()
        gatewayPairingStore().pair(owner.clientId, owner.token)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            consumeInjectedInput(scenario) {
                val displayId = createMirrorDisplay(port, owner)
                val input = TlsChannel.connect(port)
                try {
                    val opened = input.request("$PREFIX|${owner.token}|input-open|$displayId")
                    assertTrue("input-open must succeed: $opened", opened.startsWith("OK input-open"))

                    assertEquals("OK", input.request("$PREFIX|${owner.token}|ping"))
                    assertOk(input.request(pointer(owner, displayId, "HOVER_ENTER", 400, 300, 0, 0)))
                    assertOk(input.request(pointer(owner, displayId, "DOWN", 400, 300, 1, 1)))
                    assertOk(input.request(pointer(owner, displayId, "MOVE", 380, 310, 1, 0)))
                    assertOk(input.request("$PREFIX|${owner.token}|scroll|$displayId|400|300|1.5|-2.25|1|0"))
                    assertOk(input.request(pointer(owner, displayId, "UP", 380, 310, 0, 1)))
                    assertOk(input.request("$PREFIX|${owner.token}|keyboard|$displayId|0|29|1|0"))
                    assertOk(input.request("$PREFIX|${owner.token}|keyboard|$displayId|0|29|1|1"))
                    assertOk(input.request("$PREFIX|${owner.token}|keyboard|$displayId|1|29|0|0"))
                    assertOk(input.request("$PREFIX|${owner.token}|release-input|$displayId"))
                } finally {
                    input.close()
                    releaseDisplay(port, owner, displayId)
                }
            }
        }
    }

    @Test
    fun inputChannelRejectsForeignDisplayAndForeignOwner() {
        val port = gatewayControlPort()
        val owner = newOwner()
        val stranger = newOwner()
        val store = gatewayPairingStore()
        store.pair(owner.clientId, owner.token)
        store.pair(stranger.clientId, stranger.token)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            consumeInjectedInput(scenario) {
                val displayId = createMirrorDisplay(port, owner)
                try {
                    // A paired owner that does not own this display must be refused.
                    val foreignOpen = control(port, stranger.token, "input-open|$displayId")
                    assertTrue(
                        "cross-owner input-open must be rejected: $foreignOpen",
                        foreignOpen.contains("ERR display owner"),
                    )

                    val input = TlsChannel.connect(port)
                    try {
                        val opened = input.request("$PREFIX|${owner.token}|input-open|$displayId")
                        assertTrue("input-open must succeed: $opened", opened.startsWith("OK input-open"))
                        val foreignDisplay = displayId + 4096
                        val rejected = input.request(
                            pointer(owner, foreignDisplay, "HOVER_MOVE", 400, 300, 0, 0),
                        )
                        assertTrue(
                            "cross-display pointer must be rejected: $rejected",
                            rejected.contains("ERR display binding"),
                        )
                    } finally {
                        input.close()
                    }

                    val foreignRelease = control(port, stranger.token, "display-release|$displayId")
                    assertTrue(
                        "cross-owner display-release must be rejected: $foreignRelease",
                        foreignRelease.contains("ERR display owner"),
                    )
                } finally {
                    releaseDisplay(port, owner, displayId)
                }
            }
        }
    }

    @Test
    fun disconnectReleasesHeldInputAndTakeoverKeepsNewOwnerState() {
        val port = gatewayControlPort()
        val owner = newOwner()
        gatewayPairingStore().pair(owner.clientId, owner.token)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val delegate = AtomicReference<Window.Callback?>()
            scenario.onActivity { delegate.set(it.window.callback) }
            val recording = RecordingCallback(requireNotNull(delegate.get()))
            val displayId = createMirrorDisplay(port, owner)
            var disconnected: TlsChannel? = null
            var live: TlsChannel? = null
            var successor: TlsChannel? = null
            try {
                recording.install(scenario)

                // ---- Phase 1: a disconnect must release the held button and Shift with real events ----
                val first = TlsChannel.connect(port)
                disconnected = first
                assertTrue(
                    "A input-open must succeed",
                    first.request("$PREFIX|${owner.token}|input-open|$displayId").startsWith("OK input-open"),
                )
                assertOk(first.request(pointer(owner, displayId, "DOWN", 400, 300, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY)))
                assertOk(
                    first.request(
                        "$PREFIX|${owner.token}|keyboard|$displayId|${KeyEvent.ACTION_DOWN}|" +
                            "${KeyEvent.KEYCODE_SHIFT_LEFT}|${KeyEvent.META_SHIFT_ON}|0",
                    ),
                )
                awaitEvent("initial primary DOWN and Shift DOWN delivered") {
                    recording.motions.any {
                        it.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && it.actionButton == MotionEvent.BUTTON_PRIMARY
                    } && recording.keys.any {
                        it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT && it.action == KeyEvent.ACTION_DOWN
                    }
                }

                first.close()
                disconnected = null
                awaitEvent("primary button release delivered after disconnect") {
                    recording.motions.any {
                        it.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE &&
                            it.actionButton == MotionEvent.BUTTON_PRIMARY
                    }
                }
                awaitEvent("primary button fully released after disconnect") {
                    recording.motions.any { it.actionMasked == MotionEvent.ACTION_UP && it.buttonState == 0 }
                }
                awaitEvent("Shift released with cleared meta after disconnect") {
                    recording.keys.any {
                        it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT &&
                            it.action == KeyEvent.ACTION_UP &&
                            it.metaState == 0
                    }
                }

                // ---- Phase 2: a live channel is taken over by the same owner; its teardown must release ----
                val active = TlsChannel.connect(port)
                live = active
                val activeOpened = active.request("$PREFIX|${owner.token}|input-open|$displayId")
                assertTrue(
                    "liveA input-open must succeed: $activeOpened",
                    activeOpened.startsWith("OK input-open"),
                )
                assertOk(active.request(pointer(owner, displayId, "DOWN", 410, 310, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY)))
                assertOk(
                    active.request(
                        "$PREFIX|${owner.token}|keyboard|$displayId|${KeyEvent.ACTION_DOWN}|" +
                            "${KeyEvent.KEYCODE_SHIFT_LEFT}|${KeyEvent.META_SHIFT_ON}|0",
                    ),
                )
                awaitEvent("liveA holds primary and Shift") {
                    recording.motions.count {
                        it.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && it.actionButton == MotionEvent.BUTTON_PRIMARY
                    } >= 2 && recording.keys.count {
                        it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT && it.action == KeyEvent.ACTION_DOWN
                    } >= 2
                }

                val motionBase = recording.motions.size
                val keyBase = recording.keys.size
                val takeover = TlsChannel.connect(port)
                successor = takeover
                assertTrue(
                    "B input-open must succeed",
                    takeover.request("$PREFIX|${owner.token}|input-open|$displayId").startsWith("OK input-open"),
                )
                awaitEvent("takeover released the old live channel's held state") {
                    recording.motions.drop(motionBase).any {
                        it.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE &&
                            it.actionButton == MotionEvent.BUTTON_PRIMARY
                    } && recording.motions.drop(motionBase).any {
                        it.actionMasked == MotionEvent.ACTION_UP && it.buttonState == 0
                    } && recording.keys.drop(keyBase).any {
                        it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT &&
                            it.action == KeyEvent.ACTION_UP && it.metaState == 0
                    }
                }

                assertOk(takeover.request(pointer(owner, displayId, "DOWN", 420, 320, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY)))
                // The superseded live socket must read peer EOF; a read timeout is not a closure.
                assertTrue("stale live channel must observe peer EOF", active.awaitPeerEof(6_000))
                // The new owner's button must survive the old channel's teardown: MOVE with buttons=1 works.
                assertOk(takeover.request(pointer(owner, displayId, "MOVE", 430, 330, MotionEvent.BUTTON_PRIMARY, 0)))
                assertOk(takeover.request(pointer(owner, displayId, "UP", 430, 330, 0, MotionEvent.BUTTON_PRIMARY)))
                assertOk(takeover.request("$PREFIX|${owner.token}|release-input|$displayId"))
            } finally {
                runCatching { disconnected?.close() }
                runCatching { live?.close() }
                runCatching { successor?.close() }
                runCatching { recording.uninstall(scenario) }
                recording.recycle()
                runCatching { releaseDisplay(port, owner, displayId) }
            }
        }
    }

    // ---- gateway driving ----

    @Test
    fun videoStreamSurvivesStaticSceneAndResumesOnSameConnection() {
        val port = gatewayControlPort()
        val owner = newOwner()
        gatewayPairingStore().pair(owner.clientId, owner.token)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var probe: View
            scenario.onActivity { activity ->
                probe = View(activity).apply { setBackgroundColor(Color.MAGENTA) }
                activity.setContentView(probe)
            }
            val created = control(port, owner.token, "display-create|800|600|30")
            assertTrue("mirror display must be created", created.startsWith("OK"))
            val displayId = requireNotNull(Regex("displayId=(\\d+)").find(created)).groupValues[1].toInt()
            val handle = requireNotNull(Regex("handle=([^ ]+)").find(created)).groupValues[1]
            val stream = TlsChannel.connect(port)
            val frames = AtomicInteger()
            val ended = AtomicBoolean()
            val failure = AtomicReference<String?>()
            val reader = Thread({
                try {
                    val input = stream.openVideo(owner.token, handle)
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        assertEquals("native AVC stream magic", 0x41445631, input.readInt())
                        val flags = input.readInt()
                        input.readLong()
                        var remaining = input.readInt()
                        assertTrue("native AVC packet size", remaining in 1..8 * 1024 * 1024)
                        while (remaining > 0) {
                            val count = minOf(remaining, buffer.size)
                            input.readFully(buffer, 0, count)
                            remaining -= count
                        }
                        if (flags and 2 == 0) frames.incrementAndGet()
                    }
                } catch (error: Throwable) {
                    failure.set(error.javaClass.simpleName)
                } finally {
                    ended.set(true)
                }
            }, "RemoteVideoIdleRegression")
            try {
                reader.start()
                awaitEvent("first real video frame") { frames.get() > 0 || ended.get() }
                assertTrue("first frame must arrive: ${failure.get()}", frames.get() > 0)
                SystemClock.sleep(3_500L)
                assertTrue("static scene must keep the stream connected: ${failure.get()}", !ended.get())
                val beforeChange = frames.get()
                scenario.onActivity { probe.setBackgroundColor(Color.GREEN) }
                awaitEvent("updated scene on the original stream") { frames.get() > beforeChange || ended.get() }
                assertTrue("changed scene must produce more frames: ${failure.get()}", frames.get() > beforeChange)
                assertTrue("updated stream must remain open", !ended.get())
            } finally {
                stream.close()
                reader.join(3_000L)
                releaseDisplay(port, owner, displayId)
                assertTrue("closed video reader must finish", !reader.isAlive)
            }
        }
    }

    private fun createMirrorDisplay(port: Int, owner: Owner): Int {
        val created = control(port, owner.token, "display-create|800|600|30")
        assertTrue("display-create must succeed: $created", created.startsWith("OK"))
        val displayId = Regex("displayId=(\\d+)").find(created)?.groupValues?.get(1)?.toInt()
            ?: throw AssertionError("no displayId in: $created")
        assertNotEquals("mirror capture must not reuse display 0", 0, displayId)
        return displayId
    }

    /** Ordinary control answers one line then closes the socket, so each call opens its own TLS. */
    private fun control(port: Int, token: String, command: String): String {
        val channel = TlsChannel.connect(port)
        return try {
            channel.request("$PREFIX|$token|$command")
        } finally {
            channel.close()
        }
    }

    private fun releaseDisplay(port: Int, owner: Owner, displayId: Int) {
        val released = control(port, owner.token, "display-release|$displayId")
        assertTrue("display $displayId must release: $released", released.startsWith("OK"))
    }

    private fun pointer(owner: Owner, displayId: Int, action: String, x: Int, y: Int, buttons: Int, actionButton: Int): String =
        "$PREFIX|${owner.token}|pointer|$displayId|$action|$x|$y|$buttons|$actionButton|0"

    private fun assertOk(response: String) {
        assertTrue("input command must be accepted: $response", response.startsWith("OK"))
    }

    private fun awaitEvent(stage: String, timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(25L)
        }
        throw AssertionError("Timed out waiting for $stage")
    }

    private fun consumeInjectedInput(scenario: ActivityScenario<MainActivity>, block: () -> Unit) {
        var wrapper: ConsumingCallback? = null
        scenario.onActivity { activity ->
            wrapper = ConsumingCallback(activity.window.callback)
            activity.window.setCallback(wrapper)
        }
        try {
            block()
        } finally {
            scenario.onActivity { activity ->
                wrapper?.let { if (activity.window.callback === it) activity.window.setCallback(it.delegate) }
            }
        }
    }

    // ---- gateway state ----

    private fun gatewayControlPort(): Int {
        val field = RemoteDesktopGateway::class.java.getDeclaredField("controlServer")
        field.isAccessible = true
        val server = field.get(RemoteDesktopGateway) as? ServerSocket
            ?: throw AssertionError("gateway control server is not listening")
        return server.localPort
    }

    private fun gatewayPairingStore(): RemotePairingStore {
        val field = RemoteDesktopGateway::class.java.getDeclaredField("pairingStore")
        field.isAccessible = true
        return field.get(RemoteDesktopGateway) as RemotePairingStore
    }

    private fun setGatewayPairingStore(store: RemotePairingStore) {
        val field = RemoteDesktopGateway::class.java.getDeclaredField("pairingStore")
        field.isAccessible = true
        field.set(RemoteDesktopGateway, store)
    }

    private fun newOwner(): Owner {
        val random = SecureRandom()
        fun token(bytes: Int) = ByteArray(bytes).also(random::nextBytes).let {
            Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }
        return Owner(clientId = token(16), token = token(48))
    }

    private data class Owner(val clientId: String, val token: String)

    /** Confines the scratch pairing store's noBackupFilesDir to the private test directory. */
    private class ScopedContext(base: Context, private val directory: File) : ContextWrapper(base) {
        override fun getNoBackupFilesDir(): File = directory
    }

    /** Consumes injected mouse and keyboard so the real desktop does not react to the fixture input. */
    private class ConsumingCallback(val delegate: Window.Callback) : Window.Callback by delegate {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.source == InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchTouchEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            if (event.source == InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchGenericMotionEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean = true
    }

    /**
     * Records the real injected mouse and key events that reach the Activity window, so a disconnect
     * release is proven by the framework delivering the release, not by a protocol "OK".
     */
    private class RecordingCallback(val delegate: Window.Callback) : Window.Callback by delegate {
        val motions = CopyOnWriteArrayList<MotionEvent>()
        val keys = CopyOnWriteArrayList<KeyEvent>()

        fun install(scenario: ActivityScenario<MainActivity>) {
            scenario.onActivity { activity -> activity.window.setCallback(this) }
        }

        fun uninstall(scenario: ActivityScenario<MainActivity>) {
            scenario.onActivity { activity ->
                if (activity.window.callback === this) activity.window.setCallback(delegate)
            }
        }

        fun recycle() {
            motions.forEach { it.recycle() }
            motions.clear()
            keys.clear()
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            motions.add(MotionEvent.obtain(event))
            if (event.source == InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchTouchEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            motions.add(MotionEvent.obtain(event))
            if (event.source == InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchGenericMotionEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            keys.add(KeyEvent(event))
            return true
        }
    }

    /** A bare TLS client for the gateway control socket: one request per write/read round trip. */
    private class TlsChannel private constructor(private val socket: SSLSocket) {
        private val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        private val writer = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)

        fun request(line: String): String {
            writer.write(line)
            writer.write("\n")
            writer.flush()
            return reader.readLine() ?: throw AssertionError("gateway closed the connection")
        }

        fun close() {
            runCatching { socket.close() }
        }

        fun openVideo(token: String, handle: String): DataInputStream {
            writer.write("$token|stream|$handle\n")
            writer.flush()
            return DataInputStream(socket.inputStream)
        }

        /**
         * True only when the peer closed the connection, read as an EOF. A read timeout keeps the
         * socket returnable as still open, so a timeout is never treated as a peer closure.
         */
        fun awaitPeerEof(timeoutMs: Long): Boolean {
            val previous = socket.soTimeout
            return try {
                socket.soTimeout = timeoutMs.toInt()
                reader.read() == -1
            } catch (_: java.net.SocketTimeoutException) {
                false
            } catch (_: Exception) {
                true
            } finally {
                runCatching { socket.soTimeout = previous }
            }
        }

        companion object {
            fun connect(port: Int): TlsChannel {
                val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                })
                val sslContext = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
                val socket = sslContext.socketFactory.createSocket("127.0.0.1", port) as SSLSocket
                socket.enabledProtocols = socket.supportedProtocols
                    .filter { it == "TLSv1.3" || it == "TLSv1.2" }
                    .toTypedArray()
                socket.soTimeout = 12_000
                socket.startHandshake()
                return TlsChannel(socket)
            }
        }
    }

    private companion object {
        const val PREFIX = "ADREMOTE/5"
    }
}
