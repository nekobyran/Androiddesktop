package io.github.androiddesktop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.Inet6Address
import java.net.BindException
import java.net.InetAddress

import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object RemoteDesktopGateway {
    private const val TAG = "AndroiddesktopRemote"
    private const val CONTROL_PORT = 38490

    private const val SERVICE_TYPE = "_androiddesktop._tcp."

    private const val INFO_PROTOCOL_PREFIX = "ADINFO/1"
    private const val CONTROL_PROTOCOL_PREFIX = "ADREMOTE/5"
    private const val PAIRING_PROTOCOL_PREFIX = "ADPAIR/2"


    private const val MAX_LINE_BYTES = 4096
    private const val MAX_PAIR_FAILURES = 5
    private const val PAIR_LOCK_MS = 60_000L

    /**
     * A stream handle is a single-use bearer ticket minted by display-create. It replaces the
     * former practice of echoing the video socket's port number to the client: the port is an
     * internal implementation detail, and publishing it handed every paired client the exact
     * coordinates of the loopback video channel. Clients now redeem the handle for their stream.
     */
    private const val STREAM_HANDLE_BYTES = 24


    /**
     * The shell core only emits encoded frames while the virtual display produces damage, so a
     * static screen can stay silent for minutes. The core read therefore polls on this interval
     * instead of treating silence as a dead stream.
     */

    private val started = AtomicBoolean(false)
    private val workers = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "Androiddesktop-remote-worker").apply { isDaemon = true }
    }
    private val streamProxies = ConcurrentHashMap<Int, StreamProxy>()
    private val secureRandom = SecureRandom()
    private val pairingLock = Any()

    @Volatile
    private lateinit var appContext: Context

        @Volatile
    private lateinit var pairingStore: RemotePairingStore

    @Volatile
    private lateinit var tlsIdentity: RemoteTlsIdentity

    @Volatile
    private var pairingCodeValue: String = "------"


    @Volatile
    private var controlServer: ServerSocket? = null

    private var pairFailureCount = 0
    private var pairLockedUntilElapsedMs = 0L

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        appContext = context.applicationContext
        pairingStore = RemotePairingStore(appContext)
        tlsIdentity = RemoteTlsIdentity()
        pairingCodeValue = generatePairingCode()
        val server = try {
            tlsIdentity.createServerSocket(CONTROL_PORT)
        } catch (error: BindException) {
            Log.w(TAG, "control port $CONTROL_PORT already in use; using an ephemeral mDNS-advertised port", error)
            tlsIdentity.createServerSocket(0)
        }

        controlServer = server
        registerMdns(server.localPort)
        workers.execute { acceptControlLoop(server) }

    }

    fun currentPairingCode(): String = pairingCodeValue

    fun pairedClientCount(): Int = if (::pairingStore.isInitialized) pairingStore.pairedClientCount() else 0

    fun stableDeviceId(): String = if (::pairingStore.isInitialized) pairingStore.deviceId else ""

    private fun generatePairingCode(): String = "%06d".format(secureRandom.nextInt(1_000_000))





    private fun registerMdns(controlPort: Int) {
        val manager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        val model = Build.MODEL.trim().ifEmpty { "Android" }
        val displayName = "Androiddesktop · $model"
        val deviceId = pairingStore.deviceId
        val info = NsdServiceInfo().apply {
            serviceName = "Androiddesktop-${deviceId.take(12)}"
            serviceType = SERVICE_TYPE
            port = controlPort
            setAttribute("name", displayName)
            setAttribute("device", deviceId)
            setAttribute("protocol", "5")
            setAttribute("pairing", "spake2-6-digit")
            setAttribute("tls", "1")

        }
        manager.registerService(
            info,
            NsdManager.PROTOCOL_DNS_SD,
            object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            },
        )
    }

    private fun acceptControlLoop(server: ServerSocket) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: java.net.SocketException) {
                return
            }
            if (!isPrivatePeer(socket.inetAddress)) {
                socket.close()
                continue
            }
                        workers.execute {
                try {
                    handleControlClient(socket)
                } catch (error: Exception) {
                    Log.w(TAG, "Remote control client failed", error)
                    try {
                        socket.close()
                    } catch (_: Exception) {
                        // The connection is already unusable; there is no recovery action.
                    }
                }
            }

        }
    }

        private fun handleControlClient(socket: Socket) {
        socket.use { client ->
            client.tcpNoDelay = true
            client.soTimeout = 12_000
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream())
            val line = readLine(input, MAX_LINE_BYTES) ?: return
            val parts = line.split('|')
            if (parts.firstOrNull() == INFO_PROTOCOL_PREFIX) {
                writeLine(output, handleInfoRequest(parts))
                return
            }
            if (parts.firstOrNull() == PAIRING_PROTOCOL_PREFIX) {
                handlePairingClient(parts, input, output)
                return
            }
            if (parts.firstOrNull() == CONTROL_PROTOCOL_PREFIX && parts.getOrNull(2) == "input-open") {
                handleInputClient(client, input, output, parts)
                return
            }
            if (parts.size == 3 && parts[1] == "stream") {
                val token = parts[0]
                val handle = parts[2]
                val authenticated = pairingStore.authenticate(token) ?: return
                val proxy = streamProxies.values.firstOrNull { candidate ->
                    !candidate.isClosed &&
                        candidate.ownerClientId == authenticated.clientId &&
                        candidate.ownsHandle(handle)
                } ?: return
            proxy.pipeTo(client, output)
                return
            }
            // Every control command must answer. A handler that dies mid-flight used to close the
            // socket silently, and the desktop client then reported an empty error instead of the
            // real failure - the pairing client saw "connection reset" style failures with no
            // reason attached. Turning the throw into a protocol line keeps the client diagnosable.
            writeLine(
                output,
                runCatching { handleRequest(parts) }.getOrElse { error ->
                    "ERR core " + sanitizeError(
                        error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName,
                    )
                },
            )
        }
    }

        private fun handleInfoRequest(parts: List<String>): String {
        if (parts.size != 2 || parts[1] != "hello") return "ERR info-usage"
        return "OK Androiddesktop model=${sanitizeField(Build.MODEL)}" +
            " deviceId=${pairingStore.deviceId} protocol=5 tls=1"
    }

    private fun handleRequest(parts: List<String>): String {

        if (parts.size < 3 || parts[0] != CONTROL_PROTOCOL_PREFIX) return "ERR protocol"
        val accessToken = parts[1]
        val authenticated = pairingStore.authenticate(accessToken) ?: return "ERR auth"
        val command = parts.subList(2, parts.size)
        return when (command.firstOrNull()) {
            "ping" -> "OK Androiddesktop model=${sanitizeField(Build.MODEL)} deviceId=${pairingStore.deviceId}"
            "display-create" -> createDisplay(command, authenticated.clientId)
            "display-release" -> releaseDisplay(command, authenticated.clientId)
            else -> "ERR unknown command"
        }
    }

    private fun handleInputClient(
        client: Socket,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        opening: List<String>,
    ) {
        if (opening.size != 4) {
            writeLine(output, "ERR usage input-open|displayId")
            return
        }
        val credential = opening[1]
        val authenticated = pairingStore.authenticate(credential)
        if (authenticated == null) {
            writeLine(output, "ERR auth")
            return
        }
        val displayId = opening[3].toIntOrNull()
        if (displayId == null) {
            writeLine(output, "ERR invalid displayId")
            return
        }
        val proxy = streamProxies[displayId]
        if (proxy == null || proxy.isClosed) {
            writeLine(output, "ERR display session not found")
            return
        }
        if (proxy.ownerClientId != authenticated.clientId) {
            writeLine(output, "ERR display owner")
            return
        }
        val opened = proxy.openInput(client)
        if (opened != "OK") {
            writeLine(output, opened)
            return
        }
        try {
            writeLine(output, "OK input-open displayId=$displayId")
            val lineBuffer = ByteArray(MAX_LINE_BYTES)
            while (true) {
                val line = readLine(input, MAX_LINE_BYTES, lineBuffer) ?: break
                val parts = line.split('|')
                val unauthorized = parts.size < 3 || parts[0] != CONTROL_PROTOCOL_PREFIX ||
                    parts[1] != credential ||
                    pairingStore.authenticate(credential)?.clientId != authenticated.clientId
                if (unauthorized) {
                    writeLine(output, if (parts.firstOrNull() == CONTROL_PROTOCOL_PREFIX) "ERR auth" else "ERR protocol")
                    break
                }
                writeLine(output, proxy.dispatchInput(client, parts.subList(2, parts.size)))
            }
        } finally {
            proxy.finishInput(client)
        }
    }

    private fun handlePairingClient(
        parts: List<String>,
        input: BufferedInputStream,
        output: BufferedOutputStream,
    ) {
        if (parts.size != 4 || parts[1] != "start") {
            writeLine(output, "ERR pairing-usage")
            return
        }
                val clientId = parts[2]
        val clientMessage = parts[3]
        if (!RemotePairingNative.validClientId(clientId) || !RemotePairingNative.validMessage(clientMessage)) {
            writeLine(output, "ERR pairing-client")
            return
        }

        val (code, rejection) = synchronized(pairingLock) {
            val now = SystemClock.elapsedRealtime()
            if (now < pairLockedUntilElapsedMs) {
                "" to "ERR pairing-locked retryAfterMs=${pairLockedUntilElapsedMs - now}"
            } else {
                pairFailureCount += 1
                if (pairFailureCount > MAX_PAIR_FAILURES) {
                    pairFailureCount = 0
                    pairLockedUntilElapsedMs = now + PAIR_LOCK_MS
                    pairingCodeValue = generatePairingCode()
                    "" to "ERR pairing-locked retryAfterMs=$PAIR_LOCK_MS"
                } else {
                    pairingCodeValue to null
                }
            }
        }
        if (rejection != null) {
            writeLine(output, rejection)
            return
        }

                val exchange = try {
                        RemotePairingNative.serverExchange(

                code,
                clientId,
                pairingStore.deviceId,
                clientMessage,
                tlsIdentity.certificateSha256,
            )
        } catch (error: Throwable) {
            writeLine(output, "ERR pairing-core ${sanitizeError(error.message.orEmpty())}")
            return
        }
        val exchangeParts = exchange.split('|')
        if (exchangeParts.size != 6 || exchangeParts[0] != "OK") {
            writeLine(output, "ERR pairing-core ${sanitizeError(exchange)}")
            return
        }
        val serverMessage = exchangeParts[1]
        val serverProof = exchangeParts[2]
        val expectedClientProof = exchangeParts[3]
        val accessToken = exchangeParts[4]
        val tlsBinding = exchangeParts[5]
        

        writeLine(
            output,
            "OK pairChallenge deviceId=${pairingStore.deviceId}" +
                " message=$serverMessage proof=$serverProof" +
                " tlsSha256=${tlsIdentity.certificateSha256} tlsBinding=$tlsBinding",
        )
        val finishLine = readLine(input, MAX_LINE_BYTES)
        if (finishLine == null) {
            registerPairingFailure("ERR pairing-finish")
            return
        }
        val finish = finishLine.split('|')
        if (finish.size != 4 || finish[0] != PAIRING_PROTOCOL_PREFIX || finish[1] != "finish" || finish[2] != clientId) {
            writeLine(output, registerPairingFailure("ERR pairing-finish"))
            return
        }
        val suppliedClientProof = finish[3]
        if (!RemotePairingNative.verifyProof(expectedClientProof, suppliedClientProof)) {
            writeLine(output, registerPairingFailure("ERR pairing-code"))
            return
        }

        try {
            pairingStore.pair(clientId, accessToken)
            synchronized(pairingLock) {
                pairFailureCount = 0
                pairLockedUntilElapsedMs = 0L
                pairingCodeValue = generatePairingCode()
            }
            writeLine(output, "OK paired deviceId=${pairingStore.deviceId}")
        } catch (error: Exception) {
            writeLine(output, "ERR pairing-store ${sanitizeError(error.message.orEmpty())}")
        }
    }

    private fun registerPairingFailure(message: String): String = synchronized(pairingLock) {
        if (pairFailureCount < MAX_PAIR_FAILURES) return@synchronized message
        pairFailureCount = 0
        pairLockedUntilElapsedMs = SystemClock.elapsedRealtime() + PAIR_LOCK_MS
        pairingCodeValue = generatePairingCode()
        "ERR pairing-locked retryAfterMs=$PAIR_LOCK_MS"
    }


    private fun createDisplay(parts: List<String>, ownerClientId: String): String {
        if (parts.size != 4) return "ERR usage display-create|width|height|fps"
        val width = parts[1].toIntOrNull() ?: return "ERR invalid width"
        val height = parts[2].toIntOrNull() ?: return "ERR invalid height"
        val fps = parts[3].toIntOrNull() ?: return "ERR invalid fps"
        val core = PrivilegedCoreClient(appContext)
        if (!core.ping(350).success) {
            val recovery = PrivilegedCoreRecovery.recover(
                context = appContext,
                privilegeChannel = DesktopCustomizationStore(appContext).load().privilegeChannel,
                reason = "remote-display-create",
            )
            if (!recovery.coreStarted) {
                return "ERR core ${sanitizeError(recovery.message)}"
            }
        }
        val result = core.createMirrorDisplay(width, height, fps)
        val info = result.info ?: return "ERR core ${sanitizeError(result.response)}"

        val proxy = try {
            StreamProxy(info.displayId, info.streamName, ownerClientId, core)
        } catch (error: Exception) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR stream-proxy ${sanitizeError(error.message.orEmpty())}"
        }
        streamProxies[info.displayId] = proxy
        return "OK remoteDisplay displayId=${info.displayId}" +
            " handle=${proxy.handle}" +
            " width=${info.width}" +
            " height=${info.height}" +
            " fps=${info.fps}" +
            " codec=${info.codec}"
    }

    private fun releaseDisplay(parts: List<String>, ownerClientId: String): String {
        if (parts.size != 2) return "ERR usage display-release|displayId"
        val displayId = parts[1].toIntOrNull() ?: return "ERR invalid displayId"
        val proxy = streamProxies[displayId] ?: return "ERR display session not found"
        if (proxy.ownerClientId != ownerClientId) return "ERR display owner"
        val result = proxy.releaseDisplay()
        if (!result.startsWith("OK")) return result
        streamProxies.remove(displayId, proxy)
        return result
    }

            private fun isPrivatePeer(address: InetAddress): Boolean =
        DesktopCoreNative.remoteIsPrivatePeer(address.hostAddress.orEmpty())



    

    private fun sanitizeField(value: String): String = DesktopCoreNative.remoteProtocolSanitizeField(value)

        private fun sanitizeError(value: String): String = value.replace('|', '/').replace('\n', ' ').take(500)

    private fun writeLine(output: BufferedOutputStream, value: String) {
        output.write(value.replace('\n', ' ').toByteArray(Charsets.UTF_8))
        output.write('\n'.code)
        output.flush()
    }

    private fun readLine(
        input: BufferedInputStream,
        limit: Int,
        buffer: ByteArray = ByteArray(limit),
    ): String? {
        var count = 0
        while (count < limit) {
            val value = input.read()
            if (value == -1) return null
            if (value == '\n'.code) break
            buffer[count++] = value.toByte()
        }
        if (count == limit) throw IllegalArgumentException("request line exceeds limit")
        return buffer.copyOf(count).toString(Charsets.UTF_8)
    }

    private class StreamProxy(
        val displayId: Int,
        val coreStreamName: String,
        val ownerClientId: String,
        private val core: PrivilegedCoreClient,
    ) {
        private val closed = AtomicBoolean(false)
        val isClosed: Boolean
            get() = closed.get()

        private val lock = Any()
        private var activeCoreStream: CoreLocalTransport.Connection? = null
        private var activeClient: Socket? = null
        private val inputLock = Any()
        private var activeInputClient: Socket? = null

        /**
         * Session ticket minted by display-create. The loopback video port never leaves this
         * process: the client learns only this opaque handle. It stays valid for the whole display
         * session so the relay can reconnect after a transient drop, and it is bound to the paired
         * owner that created the display.
         */
        val handle: String = newHandle()

        fun ownsHandle(candidate: String): Boolean = !closed.get() && handle == candidate

        fun openInput(client: Socket): String = synchronized(inputLock) {
            if (closed.get()) return "ERR display session closed"
            // The native core holds buttons and keys independently of the TLS connection.
            // Release them before a new owner can send its first event.
            val released = core.releaseInput(displayId)
            if (!released.success) return "ERR core ${sanitizeError(released.response)}"
            runCatching { activeInputClient?.close() }
            activeInputClient = client
            "OK"
        }

        fun dispatchInput(client: Socket, parts: List<String>): String = synchronized(inputLock) {
            if (closed.get() || activeInputClient !== client) return "ERR input owner"
            if (parts.firstOrNull() == "ping") {
                return if (parts.size == 1) "OK" else "ERR usage ping"
            }
            if (parts.size < 2) return "ERR input usage"
            if (parts[1].toIntOrNull() != displayId) return "ERR display binding"
            val result = when (parts[0]) {
                "pointer" -> {
                    if (parts.size != 8) return "ERR usage pointer|displayId|action|x|y|buttons|actionButton|metaState"
                    val action = parts[2]
                    if (action !in POINTER_ACTIONS) return "ERR invalid pointer action"
                    val x = parts[3].toIntOrNull() ?: return "ERR invalid input"
                    val y = parts[4].toIntOrNull() ?: return "ERR invalid input"
                    val buttons = parts[5].toIntOrNull() ?: return "ERR invalid input"
                    val actionButton = parts[6].toIntOrNull() ?: return "ERR invalid input"
                    val metaState = parts[7].toIntOrNull() ?: return "ERR invalid input"
                    if (x < 0 || y < 0 || buttons < 0 || actionButton < 0 || metaState < 0) {
                        return "ERR invalid input"
                    }
                    core.pointer(displayId, action, x, y, buttons, actionButton, metaState)
                }
                "scroll" -> {
                    if (parts.size != 8) return "ERR usage scroll|displayId|x|y|hScroll|vScroll|buttons|metaState"
                    val x = parts[2].toIntOrNull() ?: return "ERR invalid input"
                    val y = parts[3].toIntOrNull() ?: return "ERR invalid input"
                    val hScroll = parts[4].toFloatOrNull() ?: return "ERR invalid input"
                    val vScroll = parts[5].toFloatOrNull() ?: return "ERR invalid input"
                    val buttons = parts[6].toIntOrNull() ?: return "ERR invalid input"
                    val metaState = parts[7].toIntOrNull() ?: return "ERR invalid input"
                    if (x < 0 || y < 0 || !hScroll.isFinite() || !vScroll.isFinite() || buttons < 0 || metaState < 0) {
                        return "ERR invalid input"
                    }
                    core.scroll(displayId, x, y, hScroll, vScroll, buttons, metaState)
                }
                "keyboard" -> {
                    if (parts.size != 6) return "ERR usage keyboard|displayId|action|keyCode|metaState|repeatCount"
                    val action = parts[2].toIntOrNull() ?: return "ERR invalid input"
                    val keyCode = parts[3].toIntOrNull() ?: return "ERR invalid input"
                    val metaState = parts[4].toIntOrNull() ?: return "ERR invalid input"
                    val repeatCount = parts[5].toIntOrNull() ?: return "ERR invalid input"
                    if ((action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) ||
                        keyCode < 0 || metaState < 0 || repeatCount < 0
                    ) {
                        return "ERR invalid input"
                    }
                    core.keyboard(displayId, action, keyCode, metaState, repeatCount)
                }
                "release-input" -> {
                    if (parts.size != 2) return "ERR usage release-input|displayId"
                    core.releaseInput(displayId)
                }
                else -> return "ERR unknown command"
            }
            if (result.success) "OK" else "ERR core ${sanitizeError(result.response)}"
        }

        fun finishInput(client: Socket) {
            synchronized(inputLock) {
                if (activeInputClient !== client) return
                val released = core.releaseInput(displayId)
                if (!released.success) Log.w(TAG, "Remote input release failed for display $displayId")
                activeInputClient = null
            }
        }

        fun releaseDisplay(): String = synchronized(inputLock) {
            if (closed.get()) return "ERR display session closed"
            val releasedInput = core.releaseInput(displayId)
            if (!releasedInput.success) return "ERR core ${sanitizeError(releasedInput.response)}"
            val releasedDisplay = core.releaseTrustedDisplay(displayId)
            if (!releasedDisplay.success) return "ERR core ${sanitizeError(releasedDisplay.response)}"
            closeLocked()
            "OK display released id=$displayId"
        }

        /**
         * Forwards the loopback AVC stream for this display to [client]. A newer redemption takes
         * over from an older pipe: the relay reconnects after a transient drop, and one display
         * never produces two independent streams.
         */
        fun pipeTo(client: Socket, output: BufferedOutputStream) {
            if (closed.get()) return
            // Takeover and release close this socket, so an idle screen needs no read polling.
            val coreStream = core.openDisplayStream(coreStreamName, 0)
            val previous: CoreLocalTransport.Connection?
            synchronized(lock) {
                if (closed.get()) {
                    runCatching { coreStream.close() }
                    return
                }
                previous = activeCoreStream
                activeCoreStream = coreStream
                activeClient = client
            }
            runCatching { previous?.close() }
            try {
                client.soTimeout = 0
                val coreInput = BufferedInputStream(coreStream.getInputStream())
                val buffer = ByteArray(64 * 1024)
                while (!closed.get() && isActive(client)) {
                    val count = coreInput.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    output.flush()
                }
            } catch (_: Exception) {
                // Client disconnected, proxy closed, or core stream ended.
            } finally {
                synchronized(lock) {
                    if (activeCoreStream === coreStream) {
                        activeCoreStream = null
                    }
                    if (activeClient === client) {
                        activeClient = null
                    }
                }
                runCatching { coreStream.close() }
            }
        }

        private fun isActive(candidate: Socket): Boolean = synchronized(lock) {
            activeClient === candidate
        }

        fun close() = synchronized(inputLock) {
            if (closed.get()) return
            val released = core.releaseInput(displayId)
            if (!released.success) Log.w(TAG, "Remote input release failed for display $displayId")
            closeLocked()
        }

        private fun closeLocked() {
            if (!closed.compareAndSet(false, true)) return
            val inputClient = activeInputClient
            activeInputClient = null
            val coreStream: CoreLocalTransport.Connection?
            val client: Socket?
            synchronized(lock) {
                coreStream = activeCoreStream
                client = activeClient
                activeCoreStream = null
                activeClient = null
            }
            runCatching { coreStream?.close() }
            runCatching { client?.close() }
            runCatching { inputClient?.close() }
        }

        private companion object {
            val POINTER_ACTIONS = setOf("DOWN", "UP", "MOVE", "CANCEL", "HOVER_ENTER", "HOVER_MOVE", "HOVER_EXIT")

            fun newHandle(): String {
                val bytes = ByteArray(STREAM_HANDLE_BYTES)
                SecureRandom().nextBytes(bytes)
                return bytes.joinToString("") { "%02x".format(it) }
            }
        }
    }

        
}
