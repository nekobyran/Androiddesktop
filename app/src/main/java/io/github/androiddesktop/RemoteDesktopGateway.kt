package io.github.androiddesktop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.Inet6Address
import java.net.BindException
import java.net.InetAddress

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object RemoteDesktopGateway {
    private const val TAG = "AndroiddesktopRemote"
    private const val CONTROL_PORT = 38490

    private const val SERVICE_TYPE = "_androiddesktop._tcp."

    private const val INFO_PROTOCOL_PREFIX = "ADINFO/1"
    private const val CONTROL_PROTOCOL_PREFIX = "ADREMOTE/4"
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

    private const val STREAM_CONNECT_TIMEOUT_MS = 3_000

    /**
     * The shell core only emits encoded frames while the virtual display produces damage, so a
     * static screen can stay silent for minutes. The core read therefore polls on this interval
     * instead of treating silence as a dead stream.
     */
    private const val STREAM_READ_POLL_MS = 1_000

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
                        setAttribute("protocol", "3")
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
                        val line = readLine(input, MAX_LINE_BYTES)
            val parts = line.split('|')
            if (parts.firstOrNull() == INFO_PROTOCOL_PREFIX) {
                writeLine(output, handleInfoRequest(parts))
                return
            }
            if (parts.firstOrNull() == PAIRING_PROTOCOL_PREFIX) {
                handlePairingClient(parts, input, output)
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
            " deviceId=${pairingStore.deviceId} protocol=3 tls=1"
    }

    private fun handleRequest(parts: List<String>): String {

        if (parts.size < 3 || parts[0] != CONTROL_PROTOCOL_PREFIX) return "ERR protocol"
        val accessToken = parts[1]
        val authenticated = pairingStore.authenticate(accessToken) ?: return "ERR auth"
        val command = parts.subList(2, parts.size)
        return when (command.firstOrNull()) {
            "ping" -> "OK Androiddesktop model=${sanitizeField(Build.MODEL)} deviceId=${pairingStore.deviceId}"
            "display-create" -> createDisplay(command, authenticated.clientId, accessToken)
            "display-release" -> releaseDisplay(command, authenticated.clientId)
            "tap" -> tap(command, authenticated.clientId)
            "key" -> key(command, authenticated.clientId)
            else -> "ERR unknown command"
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

        val code = synchronized(pairingLock) {
            val now = SystemClock.elapsedRealtime()
            if (now < pairLockedUntilElapsedMs) {
                writeLine(output, "ERR pairing-locked retryAfterMs=${pairLockedUntilElapsedMs - now}")
                return
            }
            pairFailureCount += 1
            if (pairFailureCount > MAX_PAIR_FAILURES) {
                pairFailureCount = 0
                pairLockedUntilElapsedMs = now + PAIR_LOCK_MS
                pairingCodeValue = generatePairingCode()
                writeLine(output, "ERR pairing-locked retryAfterMs=$PAIR_LOCK_MS")
                return
            }
            pairingCodeValue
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
        val finish = readLine(input, MAX_LINE_BYTES).split('|')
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


    private fun createDisplay(parts: List<String>, ownerClientId: String, accessToken: String): String {
        if (parts.size != 5) return "ERR usage display-create|width|height|density|fps"
        val width = parts[1].toIntOrNull() ?: return "ERR invalid width"
        val height = parts[2].toIntOrNull() ?: return "ERR invalid height"
        val density = parts[3].toIntOrNull() ?: return "ERR invalid density"
        val fps = parts[4].toIntOrNull() ?: return "ERR invalid fps"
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
        val result = core.createTrustedDisplay(width, height, density, fps)
        val info = result.info ?: return "ERR core ${sanitizeError(result.response)}"

        val launch = core.launch(info.displayId, appContext.packageName)
        if (!launch.success) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR launch ${sanitizeError(launch.response)}"
        }

        val proxy = try {
            StreamProxy(info.streamPort, ownerClientId)
        } catch (error: Exception) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR stream-proxy ${sanitizeError(error.message.orEmpty())}"
        }
        streamProxies[info.displayId] = proxy
        return "OK remoteDisplay displayId=${info.displayId}" +
            " handle=${proxy.handle}" +
            " width=${info.width}" +
            " height=${info.height}" +
            " density=${info.densityDpi}" +
            " fps=${info.fps}" +
            " codec=${info.codec}"
    }

    private fun releaseDisplay(parts: List<String>, ownerClientId: String): String {
        if (parts.size != 2) return "ERR usage display-release|displayId"
        val displayId = parts[1].toIntOrNull() ?: return "ERR invalid displayId"
        val proxy = streamProxies[displayId] ?: return "ERR display session not found"
        if (proxy.ownerClientId != ownerClientId) return "ERR display owner"
        val core = PrivilegedCoreClient(appContext)
        // MainActivity is singleTask. Restore its task before removing remote tasks,
        // otherwise Android also kills the process that must send this reply.
        val restored = core.restoreTaskToMainDisplay(displayId, appContext.packageName)
        if (!restored.success) return "ERR restore ${sanitizeError(restored.response)}"
        streamProxies.remove(displayId, proxy)
        proxy.close()
        val result = core.releaseTrustedDisplay(displayId)
        return if (result.success) "OK display released id=$displayId" else "ERR core ${sanitizeError(result.response)}"
    }

    private fun tap(parts: List<String>, ownerClientId: String): String {
        if (parts.size != 4) return "ERR usage tap|displayId|x|y"
        val displayId = parts[1].toIntOrNull() ?: return "ERR invalid displayId"
        val proxy = streamProxies[displayId] ?: return "ERR display session not found"
        if (proxy.ownerClientId != ownerClientId) return "ERR display owner"
        val x = parts[2].toIntOrNull() ?: return "ERR invalid x"
        val y = parts[3].toIntOrNull() ?: return "ERR invalid y"
        val result = PrivilegedCoreClient(appContext).tap(displayId, x, y)
        return if (result.success) "OK tap" else "ERR core ${sanitizeError(result.response)}"
    }

    private fun key(parts: List<String>, ownerClientId: String): String {
        if (parts.size != 3) return "ERR usage key|displayId|keyCode"
        val displayId = parts[1].toIntOrNull() ?: return "ERR invalid displayId"
        val proxy = streamProxies[displayId] ?: return "ERR display session not found"
        if (proxy.ownerClientId != ownerClientId) return "ERR display owner"
        val keyCode = parts[2].toIntOrNull() ?: return "ERR invalid keyCode"
        val result = PrivilegedCoreClient(appContext).key(displayId, keyCode)
        return if (result.success) "OK key" else "ERR core ${sanitizeError(result.response)}"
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

    private fun readLine(input: BufferedInputStream, limit: Int): String {
        val buffer = ByteArray(limit)
        var count = 0
        while (count < limit) {
            val value = input.read()
            if (value == -1 || value == '\n'.code) break
            buffer[count++] = value.toByte()
        }
        if (count == limit) throw IllegalArgumentException("request line exceeds limit")
        return buffer.copyOf(count).toString(Charsets.UTF_8)
    }

    private class StreamProxy(
        val coreStreamPort: Int,
        val ownerClientId: String,
    ) {
        private val closed = AtomicBoolean(false)
        val isClosed: Boolean
            get() = closed.get()

        private val lock = Any()
        private var activeCoreStream: Socket? = null
        private var activeClient: Socket? = null

        /**
         * Session ticket minted by display-create. The loopback video port never leaves this
         * process: the client learns only this opaque handle. It stays valid for the whole display
         * session so the relay can reconnect after a transient drop, and it is bound to the paired
         * owner that created the display.
         */
        val handle: String = newHandle()

        fun ownsHandle(candidate: String): Boolean = !closed.get() && handle == candidate

        /**
         * Forwards the loopback AVC stream for this display to [client]. A newer redemption takes
         * over from an older pipe: the relay reconnects after a transient drop, and one display
         * never produces two independent streams.
         */
        fun pipeTo(client: Socket, output: BufferedOutputStream) {
            if (closed.get()) return
            val coreStream = Socket()
            val previous: Socket?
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
                coreStream.connect(
                    InetSocketAddress(PrivilegedCoreClient.LOOPBACK_HOST, coreStreamPort),
                    STREAM_CONNECT_TIMEOUT_MS,
                )
                coreStream.tcpNoDelay = true
                coreStream.soTimeout = STREAM_READ_POLL_MS
                client.soTimeout = 0
                val coreInput = BufferedInputStream(coreStream.getInputStream())
                val buffer = ByteArray(64 * 1024)
                while (!closed.get() && isActive(client)) {
                    val count = try {
                        coreInput.read(buffer)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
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

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            val coreStream: Socket?
            val client: Socket?
            synchronized(lock) {
                coreStream = activeCoreStream
                client = activeClient
                activeCoreStream = null
                activeClient = null
            }
            runCatching { coreStream?.close() }
            runCatching { client?.close() }
        }

        private companion object {
            fun newHandle(): String {
                val bytes = ByteArray(STREAM_HANDLE_BYTES)
                SecureRandom().nextBytes(bytes)
                return bytes.joinToString("") { "%02x".format(it) }
            }
        }
    }

        
}
