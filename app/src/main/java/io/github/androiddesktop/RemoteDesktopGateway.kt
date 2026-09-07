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
import java.security.MessageDigest
import java.security.SecureRandom

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object RemoteDesktopGateway {
    private const val TAG = "AndroiddesktopRemote"
    private const val CONTROL_PORT = 38490

    private const val SERVICE_TYPE = "_androiddesktop._tcp."
            private const val CONTROL_PROTOCOL_PREFIX = "ADREMOTE/3"
    private const val PAIRING_PROTOCOL_PREFIX = "ADPAIR/2"

    private const val MAX_LINE_BYTES = 4096
    private const val MAX_PAIR_FAILURES = 5
    private const val PAIR_LOCK_MS = 60_000L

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
            if (parts.firstOrNull() == PAIRING_PROTOCOL_PREFIX) {
                handlePairingClient(parts, input, output)
                return
            }
            writeLine(output, handleRequest(parts))
        }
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
        if (!CLIENT_ID_PATTERN.matches(clientId) || !PAIR_MESSAGE_PATTERN.matches(clientMessage)) {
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
        if (!PAIR_MESSAGE_PATTERN.matches(serverMessage) ||
            !PAIR_PROOF_PATTERN.matches(serverProof) ||
            !PAIR_PROOF_PATTERN.matches(expectedClientProof) ||
            !PAIR_PROOF_PATTERN.matches(accessToken) ||
            !PAIR_PROOF_PATTERN.matches(tlsBinding)
        ) {
            writeLine(output, "ERR pairing-core malformed")
            return
        }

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
        if (!PAIR_PROOF_PATTERN.matches(suppliedClientProof) || !constantTimeEquals(expectedClientProof, suppliedClientProof)) {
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
        val result = core.createTrustedDisplay(width, height, density, fps)
        val info = result.info ?: return "ERR core ${sanitizeError(result.response)}"

        val launch = core.launch(info.displayId, appContext.packageName)
        if (!launch.success) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR launch ${sanitizeError(launch.response)}"
        }

        val proxy = try {
            StreamProxy(info.streamPort, ownerClientId, accessToken).also { it.start() }
        } catch (error: Exception) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR stream-proxy ${sanitizeError(error.message.orEmpty())}"
        }
        streamProxies[info.displayId] = proxy
        return "OK remoteDisplay displayId=${info.displayId}" +
            " streamPort=${proxy.port}" +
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
        streamProxies.remove(displayId, proxy)
        proxy.close()
        val result = PrivilegedCoreClient(appContext).releaseTrustedDisplay(displayId)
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

    private fun isPrivatePeer(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        if (address is Inet6Address) {
            val first = address.address.firstOrNull()?.toInt()?.and(0xff) ?: return false
            return first and 0xfe == 0xfc
        }
        return false
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean = MessageDigest.isEqual(
        expected.toByteArray(Charsets.UTF_8),
        actual.toByteArray(Charsets.UTF_8),
    )

    private fun sanitizeField(value: String): String = value.trim().replace(Regex("\\s+"), "_").take(80)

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
        private val coreStreamPort: Int,
        val ownerClientId: String,
        private val accessToken: String,
    ) {
        private val closed = AtomicBoolean(false)
                private val server = tlsIdentity.createServerSocket(0)


        val port: Int = server.localPort

        fun start() {
            workers.execute {
                while (!closed.get()) {
                    val client = try {
                        server.accept()
                    } catch (_: java.net.SocketException) {
                        return@execute
                    }
                    if (!isPrivatePeer(client.inetAddress)) {
                        client.close()
                        continue
                    }
                                        try {
                        handleStreamClient(client)
                    } catch (error: Exception) {
                        Log.w(TAG, "Remote stream client failed", error)
                        try {
                            client.close()
                        } catch (_: Exception) {
                            // The connection is already unusable; there is no recovery action.
                        }
                    }

                }
            }
        }

        private fun handleStreamClient(client: Socket) {
            client.use { remoteClient ->
                remoteClient.tcpNoDelay = true
                remoteClient.soTimeout = 8_000
                val remoteInput = BufferedInputStream(remoteClient.getInputStream())
                val authLine = readLine(remoteInput, MAX_LINE_BYTES)
                if (authLine != "$CONTROL_PROTOCOL_PREFIX|$accessToken|stream") return

                Socket().use { coreStream ->
                    coreStream.connect(InetSocketAddress(PrivilegedCoreClient.LOOPBACK_HOST, coreStreamPort), 3_000)
                    coreStream.tcpNoDelay = true
                    val coreInput = BufferedInputStream(coreStream.getInputStream())
                    val remoteOutput = BufferedOutputStream(remoteClient.getOutputStream())
                    val buffer = ByteArray(64 * 1024)
                    while (!closed.get()) {
                        val count = coreInput.read(buffer)
                        if (count < 0) break
                        remoteOutput.write(buffer, 0, count)
                        remoteOutput.flush()
                    }
                }
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            server.close()
        }
    }

        private val CLIENT_ID_PATTERN = Regex("[A-Za-z0-9_-]{16,80}")
    private val PAIR_MESSAGE_PATTERN = Regex("[A-Za-z0-9_-]{44}")
    private val PAIR_PROOF_PATTERN = Regex("[A-Za-z0-9_-]{43}")
}
