package io.github.androiddesktop

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.KeyEvent

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.Inet6Address
import java.net.BindException
import java.net.InetAddress

import java.net.ServerSocket
import java.net.Socket
import java.io.File
import java.security.SecureRandom

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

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
    private const val APP_IDLE_RELEASE_MS = 15_000L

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
    private val idleReleaser = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "Androiddesktop-remote-idle-release").apply { isDaemon = true }
    }
    private val streamProxies = ConcurrentHashMap<Int, StreamProxy>()
    private class DesktopLaunch {
        val ready = CountDownLatch(1)
        @Volatile var onCorrectDisplay = false
    }
    private val desktopLaunches = ConcurrentHashMap<Int, DesktopLaunch>()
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
        runCatching {
            val dir = appContext.getExternalFilesDir(null) ?: error("external files unavailable")
            File(dir, "androiddesktop-remote.port").writeText("${server.localPort}\n")
        }.onFailure { Log.w(TAG, "Unable to publish remote port", it) }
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
            if (parts.firstOrNull() == CONTROL_PROTOCOL_PREFIX && parts.getOrNull(2) == "host-window") {
                handleHostWindow(client, input, output, parts)
                return
            }
            if (parts.size == 3 && parts[1] == "stream") {
                val token = parts[0]
                val handle = parts[2]
                val authenticated = pairingStore.authenticate(token) ?: run {
                    Log.w(TAG, "video stream rejected: authentication failed")
                    return
                }
                val proxy = streamProxies.values.firstOrNull { candidate ->
                    !candidate.isClosed &&
                        candidate.ownerClientId == authenticated.clientId &&
                        candidate.ownsHandle(handle)
                } ?: run {
                    Log.w(TAG, "video stream rejected: display session unavailable")
                    return
                }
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
            "app-list" -> listApps(command)
            "app-open" -> openApp(command, authenticated.clientId)
            "app-resize" -> resizeApp(command, authenticated.clientId)
            else -> "ERR unknown command"
        }
    }

    private fun listApps(parts: List<String>): String {
        if (parts.size != 1) return "ERR usage app-list"
        val apps = visibleApps()
        val encoded = Base64.encodeToString(apps.toString().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "OK appList data=$encoded"
    }

    private fun visibleApps(): JSONArray {
        val launcher = appContext.getSystemService(LauncherApps::class.java)
        val users = appContext.getSystemService(UserManager::class.java).userProfiles
        val apps = JSONArray()
        val seen = HashSet<String>()
        for (user in users) {
            for (activity in launcher.getActivityList(null, user)) {
                val packageName = activity.componentName.packageName
                val userId = activity.applicationInfo.uid / 100_000
                if (!seen.add("$userId:$packageName")) continue
                apps.put(JSONObject().put("package", packageName).put("user", userId).put("label", activity.label.toString()))
            }
        }
        for (app in LauncherAppRepository(appContext).cloneApps()) {
            if (seen.add("${app.userId}:${app.packageName}")) {
                apps.put(JSONObject().put("package", app.packageName).put("user", app.userId).put("label", app.label))
            }
        }
        return apps
    }

    private fun openApp(parts: List<String>, owner: String): String {
        if (parts.size != 6) return "ERR usage app-open|width|height|fps|package|user"
        val width = parts[1].toIntOrNull() ?: return "ERR invalid width"
        val height = parts[2].toIntOrNull() ?: return "ERR invalid height"
        val fps = parts[3].toIntOrNull() ?: return "ERR invalid fps"
        val packageName = parts[4]
        val userId = parts[5].toIntOrNull() ?: return "ERR invalid user"
        if (!packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) || userId < 0) return "ERR invalid app"
        val visible = visibleApps()
        if ((0 until visible.length()).none {
                val app = visible.getJSONObject(it)
                app.getString("package") == packageName && app.getInt("user") == userId
            }) return "ERR app not visible"
        val core = PrivilegedCoreClient(appContext)
        if (!core.ping(350).success) {
            val recovery = PrivilegedCoreRecovery.recover(appContext, DesktopCustomizationStore(appContext).load().privilegeChannel, "remote-app-open")
            if (!recovery.coreStarted) return "ERR core ${sanitizeError(recovery.message)}"
        }
        val created = core.createTrustedDisplay(width, height, (height * 160 / 720).coerceIn(80, 1000), fps, remote = true)
        val info = created.info ?: return "ERR core ${sanitizeError(created.response)}"
        val launched = core.launch(info.displayId, packageName, userId)
        if (!launched.success) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR app-launch ${sanitizeError(launched.response)}"
        }
        val proxy = try {
            StreamProxy(info.displayId, info.streamName, owner, core, packageName, info.fps, info.densityDpi)
        } catch (error: Exception) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR stream-proxy ${sanitizeError(error.message.orEmpty())}"
        }
        streamProxies[info.displayId] = proxy
        return "OK remoteDisplay displayId=${info.displayId} handle=${proxy.handle} width=${info.width}" +
            " height=${info.height} fps=${info.fps} codec=${info.codec}"
    }

    private fun resizeApp(parts: List<String>, owner: String): String {
        if (parts.size != 4) return "ERR usage app-resize|displayId|width|height"
        val displayId = parts[1].toIntOrNull() ?: return "ERR invalid displayId"
        val width = parts[2].toIntOrNull() ?: return "ERR invalid width"
        val height = parts[3].toIntOrNull() ?: return "ERR invalid height"
        val proxy = streamProxies[displayId] ?: return "ERR display session not found"
        if (proxy.ownerClientId != owner) return "ERR display owner"
        return proxy.resizeApp(width, height)
    }

    private fun handleHostWindow(client: Socket, input: BufferedInputStream, output: BufferedOutputStream, parts: List<String>) {
        if (parts.size != 7) { writeLine(output, "ERR usage host-window|id|title|width|height"); return }
        val owner = pairingStore.authenticate(parts[1])?.clientId ?: run { writeLine(output, "ERR auth"); return }
        val id = parts[3]
        val title = try { String(Base64.decode(parts[4], Base64.URL_SAFE), Charsets.UTF_8) } catch (_: IllegalArgumentException) {
            writeLine(output, "ERR title"); return
        }
        val width = parts[5].toIntOrNull()
        val height = parts[6].toIntOrNull()
        if (id.isBlank() || width == null || height == null || width !in 1..8192 || height !in 1..8192) {
            writeLine(output, "ERR window"); return
        }
        val session = RemoteHostWindows.register(id, title, width, height, owner) ?: run {
            writeLine(output, "ERR window already registered"); return
        }
        try {
            client.soTimeout = 0
            writeLine(output, "OK host-window")
            while (pairingStore.authenticate(parts[1])?.clientId == owner) {
                val line = readLine(input, MAX_LINE_BYTES) ?: break
                val request = line.split('|')
                when (request[0]) {
                    "poll" -> writeLine(output, when {
                        request.size == 1 -> session.poll()
                        request.size == 2 && request[1] == "cpu" -> session.poll(includeCpu = true)
                        else -> "ERR usage poll"
                    })
                    "image" -> {
                        val w = request.getOrNull(1)?.toIntOrNull()
                        val h = request.getOrNull(2)?.toIntOrNull()
                        val length = request.getOrNull(3)?.toIntOrNull()
                        if (request.size != 4 || w == null || h == null || w !in 1..8192 || h !in 1..8192 || length == null || length !in 1..16_777_216) {
                            writeLine(output, "ERR image"); break
                        }
                        val bytes = ByteArray(length)
                        var offset = 0
                        while (offset < length) {
                            val count = input.read(bytes, offset, length - offset)
                            if (count < 0) return
                            offset += count
                        }
                        if (session.updateImage(w, h, bytes)) writeLine(output, "OK") else writeLine(output, "ERR image decode")
                    }
                    else -> writeLine(output, "ERR unknown command")
                }
            }
        } finally {
            RemoteHostWindows.unregister(session)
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
        if (parts.size !in 4..5 || (parts.size == 5 && parts[4] != "extend")) {
            return "ERR usage display-create|width|height|fps[|extend]"
        }
        val extend = parts.size == 5
        val requestedWidth = parts[1].toIntOrNull() ?: return "ERR invalid width"
        val requestedHeight = parts[2].toIntOrNull() ?: return "ERR invalid height"
        val requestedFps = parts[3].toIntOrNull() ?: return "ERR invalid fps"
        if (requestedWidth < 0) return "ERR invalid width"
        if (requestedHeight < 0) return "ERR invalid height"
        if (requestedFps < 0) return "ERR invalid fps"
        val mode = if (extend) "extend" else "mirror"
        // Zero means "auto": resolve the default display's native logical size and refresh rate.
        val native = requestedWidth == 0 || requestedHeight == 0 || requestedFps == 0
        var width = requestedWidth
        var height = requestedHeight
        var fps = requestedFps
        if (native) {
            val display = (appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                .getDisplay(Display.DEFAULT_DISPLAY) ?: return "ERR native-display-unavailable"
            if (width == 0 || height == 0) {
                val size = Point()
                @Suppress("DEPRECATION")
                display.getRealSize(size)
                // H.264 surface encoding needs even edges; drop at most one pixel.
                if (width == 0) width = size.x.coerceIn(320, 4096) / 2 * 2
                if (height == 0) height = size.y.coerceIn(320, 4096) / 2 * 2
            }
            if (fps == 0) {
                fps = Math.round(display.refreshRate).coerceIn(30, 120)
            }
        }
        Log.i(
            TAG,
            "display-create requested mode=$mode size=${requestedWidth}x$requestedHeight" +
                " fps=$requestedFps resolved=${width}x$height fps=$fps",
        )
        val core = PrivilegedCoreClient(appContext)
        if (!core.ping(350).success) {
            val recovery = PrivilegedCoreRecovery.recover(
                context = appContext,
                privilegeChannel = DesktopCustomizationStore(appContext).load().privilegeChannel,
                reason = "remote-display-create",
            )
            if (!recovery.coreStarted) {
                Log.w(TAG, "display-create blocked mode=$mode coreReady=false permissionRequired=${recovery.permissionRequired} channel=${recovery.channel}")
                return "ERR core ${sanitizeError(recovery.message)}"
            }
        }
        var result = createRemoteDisplay(core, extend, width, height, fps)
        val originalResponse = if (result.info == null) result.response else null
        if (result.info == null && native && codecRejected(result.response)) {
            if (fps > 60) {
                fps = 60
                Log.w(TAG, "display-create retry fps=60 mode=$mode")
                result = createRemoteDisplay(core, extend, width, height, fps)
            }
            if (result.info == null && maxOf(width, height) > 1920) {
                val scale = 1920.0 / maxOf(width, height)
                width = (width * scale).toInt() / 2 * 2
                height = (height * scale).toInt() / 2 * 2
                Log.w(TAG, "display-create retry size=${width}x$height mode=$mode")
                result = createRemoteDisplay(core, extend, width, height, fps)
            }
        }
        val info = result.info ?: run {
            val failure = originalResponse ?: result.response
            val category = when {
                failure.contains("missing DisplayManager.createVirtualDisplay mirror API") -> "mirror-api-unavailable"
                failure.contains("SecurityException") -> "permission-denied"
                else -> "core-error"
            }
            Log.w(TAG, "display-create failed mode=$mode category=$category")
            return "ERR core ${sanitizeError(failure)}"
        }

        if (extend) {
            val error = launchExtendedDesktop(info.displayId, core)
            if (error != null) {
                val released = core.releaseTrustedDisplay(info.displayId)
                val cleanup = if (released.success) "" else " cleanup=${sanitizeError(released.response)}"
                return "ERR extended-desktop ${sanitizeError(error)}$cleanup"
            }
        }

        val proxy = try {
            StreamProxy(info.displayId, info.streamName, ownerClientId, core)
        } catch (error: Exception) {
            core.releaseTrustedDisplay(info.displayId)
            return "ERR stream-proxy ${sanitizeError(error.message.orEmpty())}"
        }
        streamProxies[info.displayId] = proxy
        Log.i(TAG, "display-create ready mode=$mode displayId=${info.displayId} size=${info.width}x${info.height} fps=${info.fps}")
        return "OK remoteDisplay displayId=${info.displayId}" +
            " handle=${proxy.handle}" +
            " width=${info.width}" +
            " height=${info.height}" +
            " fps=${info.fps}" +
            " codec=${info.codec}"
    }

    private fun createRemoteDisplay(
        core: PrivilegedCoreClient,
        extend: Boolean,
        width: Int,
        height: Int,
        fps: Int,
    ): PrivilegedCoreClient.TrustedDisplayCreateResult = if (extend) {
        core.createTrustedDisplay(width, height, (height * 160 / 720).coerceIn(80, 1000), fps, remote = true)
    } else {
        core.createMirrorDisplay(width, height, fps)
    }

    private fun codecRejected(response: String): Boolean {
        val lower = response.lowercase()
        return listOf("mediacodec", "codec", "unsupported", "not supported").any(lower::contains)
    }

    private fun launchExtendedDesktop(displayId: Int, core: PrivilegedCoreClient): String? {
        val pending = DesktopLaunch()
        desktopLaunches[displayId] = pending
        return try {
            val started = core.launchRemoteDesktop(displayId, appContext.packageName)
            if (!started.success) started.response
            else if (!pending.ready.await(8, TimeUnit.SECONDS)) "desktop launch timed out"
            else if (!pending.onCorrectDisplay) "desktop was not launched on requested display"
            else null
        } catch (error: Exception) {
            error.message ?: error.javaClass.simpleName
        } finally {
            desktopLaunches.remove(displayId, pending)
        }
    }

    internal fun extendedDesktopReady(expectedDisplayId: Int, actualDisplayId: Int): Boolean {
        val pending = desktopLaunches[expectedDisplayId] ?: return false
        pending.onCorrectDisplay = expectedDisplayId == actualDisplayId
        pending.ready.countDown()
        return pending.onCorrectDisplay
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
        private val appPackage: String? = null,
        private val fps: Int = 0,
        private val densityDpi: Int = 0,
    ) {
        private val closed = AtomicBoolean(false)
        val isClosed: Boolean
            get() = closed.get()

        private val lock = Any()
        private var activeCoreStream: CoreLocalTransport.Connection? = null
        private var activeClient: Socket? = null
        private val inputLock = Any()
        private var activeInputClient: Socket? = null
        private var idleReleaseFuture: ScheduledFuture<*>? = null
        private var idleReleaseGeneration = 0L

        /**
         * Session ticket minted by display-create. The loopback video port never leaves this
         * process: the client learns only this opaque handle. It stays valid for the whole display
         * session so the relay can reconnect after a transient drop, and it is bound to the paired
         * owner that created the display.
         */
        val handle: String = newHandle()

        init {
            if (appPackage != null) {
                synchronized(lock) { scheduleIdleReleaseLocked() }
            }
        }

        fun ownsHandle(candidate: String): Boolean = !closed.get() && handle == candidate

        fun resizeApp(width: Int, height: Int): String = synchronized(inputLock) {
            if (closed.get()) return "ERR display session closed"
            val packageName = appPackage ?: return "ERR app session required"
            if (width !in 160..4096 || height !in 160..4096) return "ERR invalid size"
            val result = core.resizeTrustedDisplay(displayId, packageName, width, height, densityDpi, fps)
            val info = result.info ?: return "ERR core ${sanitizeError(result.response)}"
            "OK appResize displayId=${info.displayId} width=${info.width} height=${info.height}"
        }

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
            synchronized(lock) { cancelIdleReleaseLocked() }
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
            synchronized(lock) { cancelIdleReleaseLocked() }
            Log.i(TAG, "video stream opening displayId=$displayId")
            // Takeover and release close this socket, so an idle screen needs no read polling.
            val coreStream = try {
                core.openDisplayStream(coreStreamName, 0)
            } catch (error: Exception) {
                Log.w(TAG, "video stream open failed displayId=$displayId error=${error.javaClass.simpleName}")
                val releaseResult = releaseDisplay()
                if (releaseResult.startsWith("OK")) streamProxies.remove(displayId, this)
                else Log.w(TAG, "Failed to release display $displayId after stream open failure: $releaseResult")
                throw error
            }
            val previous = synchronized(inputLock) {
                synchronized(lock) {
                    if (closed.get()) {
                        runCatching { coreStream.close() }
                        return
                    }
                    cancelIdleReleaseLocked()
                    val previous = activeCoreStream
                    activeCoreStream = coreStream
                    activeClient = client
                    previous
                }
            }
            runCatching { previous?.close() }
            var forwardedBytes = 0L
            try {
                client.soTimeout = 0
                val coreInput = BufferedInputStream(coreStream.getInputStream())
                val buffer = ByteArray(64 * 1024)
                while (!closed.get() && isActive(client)) {
                    val count = coreInput.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    output.write(buffer, 0, count)
                    output.flush()
                    if (forwardedBytes == 0L) Log.i(TAG, "video stream first bytes displayId=$displayId count=$count")
                    forwardedBytes += count
                }
            } catch (error: Exception) {
                if (!closed.get() && isActive(client)) {
                    Log.w(TAG, "video stream interrupted displayId=$displayId error=${error.javaClass.simpleName} bytes=$forwardedBytes")
                }
            } finally {
                Log.i(TAG, "video stream ended displayId=$displayId bytes=$forwardedBytes")
                synchronized(lock) {
                    if (activeCoreStream === coreStream) {
                        activeCoreStream = null
                    }
                    if (activeClient === client) {
                        activeClient = null
                    }
                    scheduleIdleReleaseLocked()
                }
                runCatching { coreStream.close() }
            }
        }

        private fun scheduleIdleReleaseLocked() {
            // App-open displays have no explicit owner once the media socket drops, unlike
            // mirror/extend displays. Release them after a reconnect grace period.
            if (appPackage == null || closed.get() || activeCoreStream != null || activeClient != null) return
            idleReleaseGeneration++
            val generation = idleReleaseGeneration
            idleReleaseFuture?.cancel(false)
            idleReleaseFuture = idleReleaser.schedule({
                releaseIfStillIdle(generation)
            }, APP_IDLE_RELEASE_MS, TimeUnit.MILLISECONDS)
        }

        private fun cancelIdleReleaseLocked() {
            idleReleaseGeneration++
            idleReleaseFuture?.cancel(false)
            idleReleaseFuture = null
        }

        private fun releaseIfStillIdle(generation: Long) {
            synchronized(inputLock) {
                synchronized(lock) {
                    if (generation != idleReleaseGeneration || closed.get() ||
                        activeCoreStream != null || activeClient != null
                    ) return
                    idleReleaseFuture = null
                    idleReleaseGeneration++
                }
                val result = releaseDisplay()
                if (result.startsWith("OK")) {
                    streamProxies.remove(displayId, this)
                } else {
                    Log.w(TAG, "Failed to release idle app display $displayId: $result")
                }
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
                cancelIdleReleaseLocked()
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
