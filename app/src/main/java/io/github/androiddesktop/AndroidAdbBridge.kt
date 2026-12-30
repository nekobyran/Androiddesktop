package io.github.androiddesktop

import android.content.Context

import android.os.Build
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbConnection
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * Device-local ADB pairing/connection bridge.
 *
 * Android 11+ exposes Wireless debugging through TLS pairing and mDNS. This bridge
 * talks to the same adbd on the current device; it never pretends that pairing was
 * completed when the platform service is unavailable. The user still has to enable
 * Wireless debugging and request "Pair device with pairing code" in system Settings.
 */
class AndroidAdbBridge private constructor(private val appContext: Context) {

    data class PairingEndpoint(val host: String, val port: Int)

    data class PairingResult(
        val paired: Boolean,
        val connected: Boolean,
        val endpoint: PairingEndpoint?,
        val message: String
    )

        data class BootstrapResult(
        val connected: Boolean,
        val coreStarted: Boolean,
        val message: String
    )

    data class ShellCommandResult(
        val success: Boolean,
        val output: String
    )

    data class ShellProbeResult(
        val transportConnected: Boolean,
        val shellReady: Boolean,
        val uid: Int?,
        val message: String,
    )

    @Volatile
    private var cachedPairingEndpoint: PairingEndpoint? = null
    private val bootstrapLock = Any()
    @Volatile private var lastCoreBootstrapStage: String = "idle"
    @Volatile private var lastCoreBootstrapDetail: String = ""
    @Volatile private var wirelessCoreRelayInstalled = false
    @Volatile private var wirelessCoreClasspathPath: String? = null
    @Volatile private var wirelessCoreRuntimePath: String? = null
    private val streamOpenLock = Any()
    private val wirelessCoreRelayOpenLock = Any()

    fun coreBootstrapDiagnostic(): String =
        "stage=$lastCoreBootstrapStage detail=${lastCoreBootstrapDetail.ifBlank { "none" }.take(600)}"

    fun discoverPairingEndpoint(timeoutMs: Long = 20_000L): PairingEndpoint? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val endpoint = AtomicReference<PairingEndpoint?>(null)
        val latch = CountDownLatch(1)
        val mdns = AdbMdns(appContext, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { address: InetAddress?, port: Int ->
            // Keep the resolved mDNS address when present; a port without an address
            // still belongs to this device's adbd, so fall back to loopback.
            val host = address?.hostAddress?.takeIf { it.isNotBlank() } ?: LOCAL_PAIRING_HOST
            if (port in 1..65535) {
                endpoint.set(PairingEndpoint(host, port))
                latch.countDown()
            }
        }
        return try {
            mdns.start()
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            endpoint.get()?.also { cachedPairingEndpoint = it }
        } finally {
            runCatching { mdns.stop() }
        }
    }

        fun pair(pairingCode: String, explicitPort: Int? = null): PairingResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return PairingResult(false, false, null, "无线调试内置配对需要 Android 11 或更高版本")
        }
        val endpoint = when {
            // The port shown by the system pairing dialog belongs to this device, so the
            // manual path must pair over loopback rather than an interface or host IP.
            explicitPort != null && explicitPort in 1..65535 ->
                PairingEndpoint(LOCAL_PAIRING_HOST, explicitPort)
            else -> cachedPairingEndpoint ?: discoverPairingEndpoint()
        } ?: return PairingResult(false, false, null, "没有发现 _adb-tls-pairing._tcp 服务；请保持“使用配对码配对设备”弹窗打开")
        return pair(pairingCode, endpoint)
    }

    fun pair(pairingCode: String, endpoint: PairingEndpoint): PairingResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return PairingResult(false, false, endpoint, "无线调试内置配对需要 Android 11 或更高版本")
        }
        val code = pairingCode.trim()
        if (!DesktopCoreNative.adbValidPairingCode(code)) {
            return PairingResult(false, false, endpoint, "请输入系统无线调试页面显示的 6 位配对码")
        }
        if (endpoint.host.isBlank() || endpoint.port !in 1..65535) {
            return PairingResult(false, false, endpoint, "配对服务地址无效，请重新检测")
        }
        cachedPairingEndpoint = endpoint
        return runCatching {
            val manager = AndroidAdbConnectionManager.getInstance(appContext)
            val paired = manager.pair(endpoint.host, endpoint.port, code)
            if (!paired) {
                PairingResult(false, false, endpoint, "adbd 拒绝了本次配对，请重新生成配对码后重试")
            } else {
                // Resolve the post-pair transport through the device-local TLS
                // connect service only; bootstrap performs the verified shell gate.
                val connected = manager.isConnected ||
                    runCatching { connectLocalTls(manager, 4_000L) }.getOrDefault(false) ||
                    manager.isConnected
                PairingResult(true, connected, endpoint, if (connected) "配对成功，已连接本机 adbd" else "配对成功，正在等待无线调试连接服务")
            }
        }.getOrElse { error ->
            PairingResult(false, false, endpoint, "配对失败：${error.javaClass.simpleName}${error.message?.let { ": $it" }.orEmpty()}")
        }
    }


    fun connect(timeoutMs: Long = 8_000L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val boundedTimeoutMs = timeoutMs.coerceIn(1_000L, 15_000L)
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        // AbsAdbConnectionManager defaults to an unbounded socket/ADB wait.
        // Discovery and handshake must fit inside the caller's bootstrap budget.
        manager.setTimeout(boundedTimeoutMs, TimeUnit.MILLISECONDS)
        val connected = runCatching {
            manager.isConnected ||
                connectLocalTls(manager, boundedTimeoutMs) ||
                connectDebugEmulatorTcp(manager) ||
                manager.isConnected
        }.getOrDefault(false)
        return connected
    }

    /**
     * Android 11+ advertises two wireless services. autoConnect races _adb._tcp
     * (legacy plain 5555) against _adb-tls-connect._tcp and lets the first reply
     * win, which can burn the bootstrap budget on the wrong transport. The
     * current device's TLS connect service is always local, so follow Shizuku:
     * discover only _adb-tls-connect._tcp, then connect through 127.0.0.1.
     * AdbMdns.onServiceResolved only reports hosts matching a local interface
     * address and a locally bound port, so its resolved host can be ignored.
     */
    private fun connectLocalTls(manager: AndroidAdbConnectionManager, timeoutMs: Long): Boolean {
        manager.setTimeout(timeoutMs.coerceIn(1_000L, 10_000L), TimeUnit.MILLISECONDS)
        val port = AtomicReference<Int?>(null)
        val latch = CountDownLatch(1)
        val mdns = AdbMdns(appContext, AdbMdns.SERVICE_TYPE_TLS_CONNECT) { _: InetAddress?, discovered: Int ->
            if (discovered in 1..65535) {
                port.set(discovered)
                latch.countDown()
            }
        }
        val discoveredPort = try {
            mdns.start()
            if (latch.await(timeoutMs.coerceIn(1_000L, 10_000L), TimeUnit.MILLISECONDS)) port.get() else null
        } finally {
            runCatching { mdns.stop() }
        } ?: return false
        lastCoreBootstrapStage = "tls-connect"
        lastCoreBootstrapDetail = "connecting loopback adb-tls-connect port $discoveredPort"
        val connected = runCatching { manager.connect(LOCAL_PAIRING_HOST, discoveredPort) }.getOrDefault(false) || manager.isConnected
        return connected
    }

    /**
     * The app cannot connect a shell-labelled abstract socket directly. A short-lived shell-UID
     * relay runs through the already authorized local adbd, calls connectTrusted (SO_PEERCRED),
     * writes the binary ready marker, and only then does the app send the core token.
     */
    private fun installWirelessCoreRelayBroker() {
        if (wirelessCoreRelayInstalled) return
        synchronized(wirelessCoreRelayOpenLock) {
            if (wirelessCoreRelayInstalled) return
            CoreLocalTransport.setStreamBroker(object : CoreLocalTransport.StreamBroker {
                override fun isActive(): Boolean =
                    AndroidAdbConnectionManager.getInstance(appContext).isConnected

                override fun connect(name: String, readTimeoutMs: Int): CoreLocalTransport.Connection {
                    if (name != CoreLocalTransport.CONTROL_SOCKET && !CORE_STREAM_NAME.matches(name)) {
                        throw IOException("wireless core socket rejected: $name")
                    }
                    val active = AndroidAdbConnectionManager.getInstance(appContext)
                    if (!active.isConnected) throw IOException("wireless ADB transport is not connected")
                    val stream = openWirelessCoreRelay(active, name)
                    try {
                        val duplex = AdbRelayDuplex(stream)
                        awaitRelayReady(duplex)
                        return CoreLocalTransport.connectDuplex(duplex, readTimeoutMs)
                    } catch (error: Throwable) {
                        runCatching { stream.close() }
                        throw if (error is IOException) error
                        else IOException("wireless core relay failed: ${error.javaClass.simpleName}", error)
                    }
                }
            })
            wirelessCoreRelayInstalled = true
        }
    }

    private fun openAdbStreamBounded(
        manager: AndroidAdbConnectionManager,
        destination: String,
        timeoutMs: Long,
    ): AdbStream {
        val connection = manager.getAdbConnection() ?: throw IOException("ADB 尚未连接")
        val future = ADB_SHELL_EXECUTOR.submit<AdbStream> {
            // libadb 用递增序号分配流。只串行化开流，不在等待远端响应时持有连接管理器的锁。
            synchronized(streamOpenLock) { connection.open(destination) }
        }
        val boundedTimeoutMs = timeoutMs.coerceIn(MIN_SHELL_COMMAND_TIMEOUT_MS, MAX_SHELL_COMMAND_TIMEOUT_MS)
        return try {
            future.get(boundedTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            closeAdbConnection(connection)
            future.cancel(true)
            throw IOException("ADB stream open timed out after ${boundedTimeoutMs}ms", timeout)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            closeAdbConnection(connection)
            future.cancel(true)
            throw IOException("ADB stream open interrupted", interrupted)
        } catch (execution: ExecutionException) {
            val cause = execution.cause ?: execution
            if (cause is IOException) throw cause
            if (cause is InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("ADB stream open interrupted", cause)
            }
            throw IOException("ADB stream open failed: ${cause.javaClass.simpleName}", cause)
        }
    }

    private fun closeAdbConnection(connection: AdbConnection) {
        ADB_SHELL_EXECUTOR.execute {
            try {
                connection.close()
            } catch (error: IOException) {
                android.util.Log.w("AndroiddesktopAdb", "关闭超时的无线连接失败", error)
            }
        }
    }

    private fun openWirelessCoreRelay(
        manager: AndroidAdbConnectionManager,
        name: String,
    ): AdbStream {
        val command = buildString {
            val classpath = wirelessCoreClasspathPath
                ?: throw IOException("wireless core relay has no verified classpath")
            val runtime = wirelessCoreRuntimePath
                ?: throw IOException("wireless core relay has no verified app_process runtime")
            append("CLASSPATH=").append(shellQuote(classpath))
            append(" ANDROID_DATA=/data ANDROID_ROOT=/system exec ").append(shellQuote(runtime))
            append(" /system/bin")
            append(" --nice-name=adesktop_core_relay io.github.androiddesktop.ShellCoreMain")
            append(" --relay ").append(shellQuote(name))
        }
        return openAdbStreamBounded(manager, "exec:$command", RELAY_OPEN_TIMEOUT_MS)
    }

    private fun awaitRelayReady(duplex: AdbRelayDuplex) {
        val ready = ByteArray(RELAY_READY_MARKER.size)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RELAY_READY_TIMEOUT_MS)
        var offset = 0
        while (offset < ready.size) {
            val available = runCatching { duplex.available() }.getOrDefault(0)
            val read = if (available > 0 || duplex.isClosed()) {
                duplex.getInputStream().read(ready, offset, minOf(ready.size - offset, maxOf(available, 1)))
            } else {
                if (System.nanoTime() >= deadline) {
                    throw IOException("wireless core relay ready timed out")
                }
                Thread.sleep(5L)
                continue
            }
            if (read < 0) throw IOException("wireless core relay closed before ready")
            offset += read
        }
        if (!ready.contentEquals(RELAY_READY_MARKER)) {
            throw IOException("wireless core relay returned an invalid ready marker")
        }
    }

    private fun connectDebugEmulatorTcp(manager: AndroidAdbConnectionManager): Boolean {
        val debuggable = appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val emulator = Build.FINGERPRINT.startsWith("generic", ignoreCase = true) ||
            Build.FINGERPRINT.contains("emulator", ignoreCase = true) ||
            Build.MODEL.contains("sdk", ignoreCase = true) ||
            Build.MODEL.contains("emulator", ignoreCase = true)
        if (!debuggable || !emulator) return false
        return runCatching { manager.connect("127.0.0.1", 5555) }.getOrDefault(false) || manager.isConnected
    }
    fun probeShell(timeoutMs: Long = 2_500L): ShellProbeResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ShellProbeResult(false, false, null, "无线 ADB shell 需要 Android 11+")
        }
        if (!connect(timeoutMs)) {
            return ShellProbeResult(false, false, null, "无线 ADB transport 未连接；如果此前配对过，请确认系统无线调试当前已开启。配对历史不代表当前 transport 可用")
        }
        val output = runCatching {
                        BootstrapShellSession().use { shell -> shell.runChecked(DesktopCoreNative.adbShellUidProbeCommand(), timeoutMs.coerceIn(500L, 5_000L)).output }
        }.getOrElse { error ->
            return ShellProbeResult(true, false, null, "${error.javaClass.simpleName}: ${error.message}")
        }
        val uid = DesktopCoreNative.adbParseShellUid(output).takeIf { it >= 0 }
        return ShellProbeResult(
            transportConnected = true,
            shellReady = uid == 2000,
            uid = uid,
            message = output.ifBlank { "ADB shell 未返回可验证 shell uid" },
        )
    }

    fun bootstrapCore(hostPackage: String, token: String): BootstrapResult = synchronized(bootstrapLock) {
        lastCoreBootstrapStage = "bootstrap-submit"
        lastCoreBootstrapDetail = "starting bounded Wireless ADB CORE bootstrap"
        val future = ADB_BOOTSTRAP_EXECUTOR.submit<BootstrapResult> {
            bootstrapCoreInternal(hostPackage, token)
        }
        try {
            future.get(CORE_BOOTSTRAP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            lastCoreBootstrapStage = "bootstrap-timeout"
            lastCoreBootstrapDetail = "total timeout ${CORE_BOOTSTRAP_TIMEOUT_MS}ms"
            future.cancel(true)
            BootstrapResult(false, false, "Wireless ADB CORE 启动总超时（${CORE_BOOTSTRAP_TIMEOUT_MS}ms）· ${coreBootstrapDiagnostic()}")
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            lastCoreBootstrapStage = "bootstrap-interrupted"
            lastCoreBootstrapDetail = "caller interrupted"
            future.cancel(true)
            BootstrapResult(false, false, "Wireless ADB CORE 启动被中断 · ${coreBootstrapDiagnostic()}")
        } catch (execution: ExecutionException) {
            val cause = execution.cause ?: execution
            lastCoreBootstrapStage = "bootstrap-exception"
            lastCoreBootstrapDetail = "${cause.javaClass.simpleName}: ${cause.message}"
            BootstrapResult(false, false, "Wireless ADB CORE 启动异常 · ${coreBootstrapDiagnostic()}")
        }
    }

    private fun bootstrapCoreInternal(hostPackage: String, token: String): BootstrapResult {
        lastCoreBootstrapStage = "validate"
        lastCoreBootstrapDetail = "validating host/token"
        val safePackage = hostPackage.takeIf(DesktopCoreNative::adbValidPackage)
            ?: return BootstrapResult(false, false, "宿主包名无效")
        if (!DesktopCoreNative.adbValidToken(token)) {
            return BootstrapResult(false, false, "core token 无效")
        }
        val tokenFilePath = CoreAuthTokenStore(appContext).shellTokenFile()?.absolutePath
            ?: return BootstrapResult(false, false, "无法创建 shell CORE token 文件")

        val coreClient = PrivilegedCoreClient(appContext)
        val alreadyRunning = coreClient.ping(350)
        if (alreadyRunning.success) {
            return BootstrapResult(true, true, "检测到已运行的 shell core，认证状态正常 · ${alreadyRunning.response}")
        }
        lastCoreBootstrapStage = "probe-shell"
        lastCoreBootstrapDetail = "verifying current Wireless ADB shell uid"
        if (!connect(8_000L)) {
            return BootstrapResult(false, false, "无线 ADB transport 未连接；如果此前配对过，请确认系统无线调试当前已开启。配对历史不代表当前 transport 可用")
        }
        val shell = runCatching { BootstrapShellSession() }.getOrElse { error ->
            return BootstrapResult(true, false, "ADB bootstrap shell 建立失败：${error.javaClass.simpleName}: ${error.message}")
        }
        try {
            val uidResult = shell.runChecked(DesktopCoreNative.adbShellUidProbeCommand(), 4_000L)
            val shellUid = DesktopCoreNative.adbParseShellUid(uidResult.output).takeIf { it >= 0 }
            if (!uidResult.success || shellUid != 2000) {
                return BootstrapResult(true, false, "ADB transport 已连接，但 shell uid 验证失败：${uidResult.output}")
            }
            val quotedTokenFile = DesktopCoreNative.adbShellQuote(tokenFilePath)
            if (!shell.runChecked("test -r $quotedTokenFile").success) {
            return BootstrapResult(true, false, "ADB shell 无法读取 CORE token 文件")
        }

        lastCoreBootstrapStage = "runtime-discovery"
        lastCoreBootstrapDetail = "discovering app_process and readable classpath"
        return runCatching {
            val appProcessPaths = linkedSetOf<String>()
            listOf("app_process", "app_process64", "app_process32").forEach { binary ->
                                runCatching { shell.runChecked("command -v $binary 2>/dev/null").output }
                    .getOrDefault("")
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.startsWith("/") }
                    .forEach { appProcessPaths += it }
            }
            listOf("/system/bin/app_process", "/system/bin/app_process64", "/system/bin/app_process32").forEach { path ->
                if (runCatching { shell.runChecked("test -x ${shellQuote(path)}").success }.getOrDefault(false)) {
                    appProcessPaths += path
                }
            }
            if (appProcessPaths.isEmpty()) {
                return@runCatching BootstrapResult(true, false, "core 预检失败：ROM 未提供 app_process* Java 启动器")
            }

            DesktopCoreNative.adbCoreGrantCommands(safePackage)
                .lineSequence()
                .filter(String::isNotBlank)
                                .forEach { command -> runCatching { shell.runChecked(command) } }

            val apkCandidates = linkedSetOf<String>()
            appContext.applicationInfo.sourceDir
                ?.trim()
                ?.takeIf { it.startsWith("/") && it.endsWith(".apk") }
                ?.let { apkCandidates += it }
            DesktopCoreNative.adbCoreApkPathCommands(safePackage).lineSequence().forEach { command ->
                                runCatching { shell.runChecked(command).output }
                    .getOrDefault("")
                    .lineSequence()
                    .map { it.trim().removePrefix("package:").trim() }
                    .filter { it.startsWith("/") && it.endsWith(".apk") }
                    .forEach { apkCandidates += it }
            }
            val apkPath = apkCandidates.firstOrNull { it.endsWith("/base.apk") }
                ?: apkCandidates.firstOrNull()

            val extractedCoreDex = materializeStandaloneCoreDex()
            var coreDexState = if (extractedCoreDex == null) "extract-failed" else "external-ready"
            val shellCoreDexReady = extractedCoreDex?.let { dexFile ->
                val quotedExternalDex = shellQuote(dexFile.absolutePath)
                if (!shell.runChecked("test -r $quotedExternalDex").success) {
                    coreDexState = "external-unreadable"
                    false
                } else {
                                        val quotedTmpDex = shellQuote(CORE_DEX_PATH)
                    shell.runChecked("rm -f $quotedTmpDex")

                                                            val copied = shell.runChecked("cp $quotedExternalDex $quotedTmpDex 2>/dev/null && chmod 400 $quotedTmpDex").success ||
                        shell.runChecked("cat $quotedExternalDex > $quotedTmpDex && chmod 400 $quotedTmpDex").success
                    val readonlyReadable = copied &&
                        shell.runChecked("test -r $quotedTmpDex && test ! -w $quotedTmpDex").success
                    coreDexState = if (readonlyReadable) "ready-ro" else "copy-or-readonly-failed"
                    readonlyReadable
                }
            } == true

            val readableApkPath = apkPath?.takeIf { shell.runChecked("test -r ${shellQuote(it)}").success }
            val coreClasspathPath = when {
                                                shellCoreDexReady -> CORE_DEX_PATH
                                readableApkPath != null -> readableApkPath
                else -> return@runCatching BootstrapResult(
                    true,
                    false,
                    "core 预检失败：shell 无法读取 standalone core dex 或宿主 APK · coreDex=$coreDexState"
                )
            }
                        val coreClasspathMode = if (shellCoreDexReady) "standalone-dex-readonly" else "base-apk-readonly"

            fun stopCurrentCore() {
                                runCatching { shell.runChecked(DesktopCoreNative.adbCoreStopCommand()) }
                Thread.sleep(80L)
            }

            fun queryCorePids(): String = runCatching {
                                shell.runChecked(DesktopCoreNative.adbCoreQueryPidsCommand()).output.trim()
            }.getOrDefault("")

            stopCurrentCore()
            runCatching { shell.runChecked("rm -f $CORE_LOG_PATH") }

            val detachModes = DesktopCoreNative.adbCoreDetachModes(
                hasSetsid = shell.runChecked("command -v setsid >/dev/null 2>&1").success,
                hasNohup = shell.runChecked("command -v nohup >/dev/null 2>&1").success,
            ).lineSequence().filter(String::isNotBlank).toList()
            val shellContext = runCatching { shell.runChecked("id -Z 2>/dev/null").output }.getOrDefault("").trim().take(160)
            val selinux = runCatching { shell.runChecked("getenforce 2>/dev/null").output }.getOrDefault("").trim()
            val abiList = runCatching { shell.runChecked("getprop ro.product.cpu.abilist 2>/dev/null").output }.getOrDefault("").trim().take(160)
            val zygote = runCatching { shell.runChecked("getprop ro.zygote 2>/dev/null").output }.getOrDefault("").trim().take(80)
            val attemptReports = mutableListOf<String>()
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

            val orderedRuntimes = DesktopCoreNative.adbCoreOrderedRuntimes(
                appProcessPaths.joinToString("\n"),
                abiList,
                zygote,
            ).lineSequence()
                .map(String::trim)
                .filter(String::isNotBlank)
                .toList()

            for (detachMode in detachModes) {
                if (System.nanoTime() >= deadlineNanos) break
                for (runtime in orderedRuntimes) {
                    if (System.nanoTime() >= deadlineNanos) break
                    stopCurrentCore()
                    runCatching { shell.runChecked("rm -f $CORE_LOG_PATH") }

                    val detachedStart = DesktopCoreNative.adbCoreStartCommand(
                        runtime,
                        coreClasspathPath,
                        detachMode,
                        tokenFilePath,
                    )
                    val startOutput = DesktopCoreNative.adbFirstPid(runCatching { shell.runChecked(detachedStart).output }.getOrDefault(""))
                        .takeIf { it > 0 }?.toString().orEmpty()
                    wirelessCoreClasspathPath = coreClasspathPath
                    wirelessCoreRuntimePath = runtime
                    installWirelessCoreRelayBroker()

                    val runtimeReadyDeadlineNanos = minOf(
                        deadlineNanos,
                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CORE_RUNTIME_READY_GRACE_MS),
                    )
                    var lastPing = coreClient.ping(CORE_RUNTIME_PING_TIMEOUT_MS)
                    while (!lastPing.success && System.nanoTime() < runtimeReadyDeadlineNanos) {
                        Thread.sleep(CORE_RUNTIME_POLL_INTERVAL_MS)
                        lastPing = coreClient.ping(CORE_RUNTIME_PING_TIMEOUT_MS)
                    }
                    val runtimeName = runtime.substringAfterLast('/')
                    if (lastPing.success) {
                        return@runCatching BootstrapResult(
                            true,
                            true,
                            "本机无线 ADB 已连接，shell core 已认证并运行 · runtime=$runtimeName · classpath=$coreClasspathMode · detach=$detachMode · pid=${startOutput.ifBlank { "?" }} · ${lastPing.response}"
                        )
                    }

                    val processIds = queryCorePids()
                    val livePid = DesktopCoreNative.adbFirstPid(processIds).takeIf { it > 0 }?.toString()
                    val processContext = livePid?.let { pid ->
                        runCatching { shell.runChecked("cat /proc/$pid/attr/current 2>/dev/null").output }
                            .getOrDefault("")
                            .trim()
                            .take(120)
                    }.orEmpty()
                    val logTail = runCatching {
                        shell.runChecked("tail -n 8 $CORE_LOG_PATH 2>/dev/null").output
                            .lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .joinToString(" | ")
                            .take(420)
                    }.getOrDefault("")
                    attemptReports += buildString {
                        append(runtimeName).append('/').append(detachMode)
                        append(":pid=").append(startOutput.ifBlank { "-" })
                        append(",live=").append(processIds.ifBlank { "-" })
                        append(",ping=").append(lastPing.response.take(160))
                        if (processContext.isNotBlank()) append(",ctx=").append(processContext)
                        if (logTail.isNotBlank()) append(",log=").append(logTail)
                    }
                }
            }

            stopCurrentCore()
            BootstrapResult(
                true,
                false,
                buildString {
                    append("core 启动兼容矩阵失败：uid=2000")
                    append(" · classpath=").append(coreClasspathMode)
                    append(" · coreDex=").append(coreDexState)
                                        append(" · runtimes=").append(orderedRuntimes.joinToString { it.substringAfterLast('/') })

                    append(" · detach=").append(detachModes.joinToString())
                    if (selinux.isNotBlank()) append(" · SELinux=").append(selinux)
                    if (shellContext.isNotBlank()) append(" · shellContext=").append(shellContext)
                    if (abiList.isNotBlank()) append(" · abi=").append(abiList)
                    if (zygote.isNotBlank()) append(" · zygote=").append(zygote)
                    if (attemptReports.isNotEmpty()) append(" · attempts=").append(attemptReports.joinToString(" || ").take(1800))
                }
            )
        }.getOrElse { error ->
            BootstrapResult(true, false, "启动 shell core 异常：${error.javaClass.simpleName}${error.message?.let { ": $it" }.orEmpty()}")
        }
        } finally {
            runCatching { shell.close() }
        }
    }

    fun launchOnDisplay(displayId: Int, packageName: String): ShellCommandResult {
        val safePackage = packageName.trim().takeIf(DesktopCoreNative::adbValidPackage)
            ?: return ShellCommandResult(false, "目标包名无效")
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(2_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        val component = resolveLauncherComponent(safePackage)
            ?: return ShellCommandResult(false, "未解析到 $safePackage 的 LAUNCHER Activity")
        return runShellChecked(DesktopCoreNative.adbLaunchOnDisplayCommand(displayId, component))
    }


    private fun resolveLauncherComponent(packageName: String): String? {
        runCatching {
            appContext.packageManager.getLaunchIntentForPackage(packageName)
                ?.component
                ?.flattenToShortString()
                ?.trim()
                ?.takeIf(DesktopCoreNative::adbValidComponent)
        }.getOrNull()?.let { return it }

        DesktopCoreNative.adbLauncherResolveCommands(packageName).lineSequence().forEach { command ->
            val output = runCatching { runShell(command) }.getOrNull() ?: return@forEach
            val component = DesktopCoreNative.adbParseLauncherComponent(output)
            if (component.isNotEmpty()) return component
        }
        return null
    }

        private fun materializeStandaloneCoreDex(): File? = runCatching {
        val sourcePath = appContext.applicationInfo.sourceDir?.takeIf { it.isNotBlank() }
            ?: return@runCatching null
        val sourceApk = File(sourcePath)
        if (!sourceApk.isFile) return@runCatching null

        val outputDir = appContext.getExternalFilesDir("core") ?: return@runCatching null
        if (!outputDir.exists() && !outputDir.mkdirs()) return@runCatching null
        val updateStamp = runCatching {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime
        }.getOrDefault(sourceApk.lastModified())
        val target = File(outputDir, "androiddesktop-shell-core-$updateStamp.dex")
        if (target.isFile && target.length() > 0L) return@runCatching target

        val marker = CORE_ENTRY_DESCRIPTOR.toByteArray(Charsets.UTF_8)
        ZipFile(sourceApk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!DesktopCoreNative.adbIsClassesDexEntry(entry.name)) continue
                val bytes = zip.getInputStream(entry).use { input -> input.readBytes() }
                if (!containsByteSequence(bytes, marker)) continue

                val temp = File(outputDir, target.name + ".tmp")
                temp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                outputDir.listFiles()
                    ?.filter { it != target && it.name.startsWith("androiddesktop-shell-core-") && it.name.endsWith(".dex") }
                    ?.forEach { old -> runCatching { old.delete() } }
                return@runCatching target.takeIf { it.isFile && it.length() > 0L }
            }
        }
        null
    }.getOrNull()

    private fun containsByteSequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        val lastStart = haystack.size - needle.size
        for (start in 0..lastStart) {
            var matched = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }
    private fun shellQuote(value: String): String = DesktopCoreNative.adbShellQuote(value)

            private inner class BootstrapShellSession : Closeable {
        private val manager = AndroidAdbConnectionManager.getInstance(appContext)
        private val stream: AdbStream
        private val input: java.io.InputStream
        private val output: java.io.OutputStream
        private var commandSequence = 0L

        init {
            check(manager.isConnected) { "ADB is not connected" }
            stream = openAdbStreamBounded(manager, BOOTSTRAP_SHELL_SERVICE, ADB_STREAM_OPEN_TIMEOUT_MS)
            input = stream.openInputStream()
            output = stream.openOutputStream()
        }

        fun runChecked(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): ShellCommandResult {
            require(command.isNotBlank())
            check(!stream.isClosed) { "ADB bootstrap shell is closed" }
                        val sequence = ++commandSequence
            val startMarker = "__ANDROIDDESKTOP_BOOT_START_${sequence}__"
            val endMarker = "__ANDROIDDESKTOP_BOOT_RC_${sequence}__"
                        val payload = "printf '\\n$startMarker\\n'; $command; rc=\$?; printf '\\n$endMarker%s\\n' \"\$rc\"\n"
            output.write(payload.toByteArray(Charsets.UTF_8))
            output.flush()

            val boundedTimeoutMs = timeoutMs.coerceIn(MIN_SHELL_COMMAND_TIMEOUT_MS, MAX_SHELL_COMMAND_TIMEOUT_MS)
            val future = ADB_SHELL_EXECUTOR.submit<String> {
                val captured = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("ADB bootstrap shell read interrupted")
                    val read = input.read(buffer)
                    if (read < 0) throw IOException("ADB bootstrap shell closed before command completed")
                    if (read == 0) continue
                    captured.write(buffer, 0, read)
                    val current = captured.toString(Charsets.UTF_8.name())
                    val rc = current.lineSequence()
                        .map(String::trim)
                                                .lastOrNull { line -> line.startsWith(endMarker) && line.removePrefix(endMarker).toIntOrNull() != null }
                    if (rc != null) return@submit current
                }
                error("unreachable")
            }

            val raw = try {
                future.get(boundedTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (timeout: TimeoutException) {
                runCatching { stream.close() }
                future.cancel(true)
                throw IOException("ADB bootstrap shell command timeout after ${boundedTimeoutMs}ms")
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                runCatching { stream.close() }
                future.cancel(true)
                throw IOException("ADB bootstrap shell interrupted", interrupted)
            } catch (execution: ExecutionException) {
                val cause = execution.cause ?: execution
                if (cause is IOException) throw cause
                if (cause is InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("ADB bootstrap shell interrupted", cause)
                }
                throw IOException("ADB bootstrap shell failed: ${cause.javaClass.simpleName}: ${cause.message}", cause)
            }

            val lines = raw.lineSequence().toList()
            val startIndex = lines.indexOfLast { it.trim() == startMarker }
            val endIndex = lines.indexOfLast { line ->
                val trimmed = line.trim()
                trimmed.startsWith(endMarker) && trimmed.removePrefix(endMarker).toIntOrNull() != null
            }
            if (startIndex < 0 || endIndex <= startIndex) {
                return ShellCommandResult(false, raw.ifBlank { "bootstrap shell 未返回完整命令边界" })
            }
            val endLine = lines[endIndex].trim()
            val rc = endLine.removePrefix(endMarker).toIntOrNull()
            val body = lines.subList(startIndex + 1, endIndex).joinToString("\n").trim()
            return ShellCommandResult(rc == 0, body.ifBlank { if (rc == 0) "OK" else "shell exit=${rc ?: "?"}" })
        }

        override fun close() {
            stream.close()
        }
    }

    private fun submitShellDetached(command: String, dispatchGraceMs: Long = 300L): ShellCommandResult = runCatching {
        require(command.isNotBlank())
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB is not connected" }
        val stream = openAdbStreamBounded(manager, "shell:$command", ADB_STREAM_OPEN_TIMEOUT_MS)
        try {
            Thread.sleep(dispatchGraceMs.coerceIn(80L, 800L))
        } finally {
            runCatching { stream.close() }
        }
        ShellCommandResult(true, "ADB shell command submitted; awaiting Task evidence")
    }.getOrElse { error ->
        ShellCommandResult(false, "${error.javaClass.simpleName}: ${error.message}")
    }

    fun isConnected(): Boolean = AndroidAdbConnectionManager.getInstance(appContext).isConnected

    /** Only the device-local, already authorized transport is exposed here. */
    fun connectedDeviceState(): ShellCommandResult {
        if (!isConnected()) return ShellCommandResult(false, "ADB 未连接；请先完成无线调试配对并连接")
        val probe = runShellChecked("true")
        return if (probe.success) ShellCommandResult(true, "device") else probe
    }

    fun connectedDevices(): ShellCommandResult {
        if (!isConnected()) return ShellCommandResult(true, "List of devices attached\n")
        val serial = runShellChecked("getprop ro.serialno")
        if (!serial.success) return ShellCommandResult(false, serial.output)
        val label = serial.output.takeUnless { it.isBlank() || it == "OK" } ?: "(local-adbd)"
        return ShellCommandResult(true, "List of devices attached\n$label\tdevice")
    }

    fun transferFile(push: Boolean, localPath: String, remotePath: String): ShellCommandResult = runCatching {
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB 未连接；请先完成无线调试配对并连接" }
        require(remotePath.isNotBlank()) { "远端路径不能为空" }
        val local = File(localPath)
        openAdbStreamBounded(manager, "sync:", ADB_STREAM_OPEN_TIMEOUT_MS).use { stream ->
            val sync = AdbFileSync(stream.openInputStream(), stream.openOutputStream().buffered(4096))
            if (push) {
                val mode = sync.stat(remotePath)
                val target = if ((mode and 0xf000) == 0x4000) remotePath.trimEnd('/') + "/" + local.name else remotePath
                require(local.canonicalFile != File(target).canonicalFile) { "本机源文件与远端目标是同一路径" }
                val bytes = sync.push(local, target)
                ShellCommandResult(true, "$localPath -> $target: $bytes bytes pushed")
            } else {
                val target = if (local.isDirectory) File(local, remotePath.trimEnd('/').substringAfterLast('/')) else local
                val bytes = sync.pull(remotePath, target)
                ShellCommandResult(true, "$remotePath -> ${target.path}: $bytes bytes pulled")
            }
        }
    }.getOrElse { error -> ShellCommandResult(false, "ADB 文件传输失败：${error.message ?: error.javaClass.simpleName}") }

    fun runShellChecked(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): ShellCommandResult {

        val marker = "__ANDROIDDESKTOP_RC__"
        return runCatching {
            val raw = runAdbCommand("shell:", "(\n$command\n); rc=\$?; printf '\\n$marker%s\\n' \"\$rc\"", timeoutMs, marker)
            val markerIndex = raw.lastIndexOf(marker)
            if (markerIndex < 0) {
                ShellCommandResult(false, raw.ifBlank { "shell 未返回退出码" })
            } else {
                val body = raw.substring(0, markerIndex).trim()
                val rc = raw.substring(markerIndex + marker.length).trim().lineSequence().firstOrNull()?.toIntOrNull()
                ShellCommandResult(rc == 0, body.ifBlank { if (rc == 0) "OK" else "shell exit=${rc ?: "?"}" })
            }
        }.getOrElse { error ->
            ShellCommandResult(false, "${error.javaClass.simpleName}: ${error.message}")
        }
    }

    fun runShell(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): String =
        runAdbCommand("shell:", command, timeoutMs)

    /** exec 以二进制流传给本机包管理器，不经过终端或安装界面。 */
    internal fun installSelfUpdate(apk: File) {
        val result = runAdbCommand(
            "exec:", "cmd package install -r -S ${apk.length()}", 120_000L, apk = apk,
        )
        check(result.lineSequence().any { it.trim() == "Success" }) {
            result.ifBlank { "无线调试未返回安装结果，请核对当前版本" }
        }
    }

    private fun runAdbCommand(
        servicePrefix: String,
        command: String,
        timeoutMs: Long,
        completionMarker: String? = null,
        apk: File? = null,
    ): String = synchronized(ADB_COMMAND_LOCK) {
        require(command.isNotBlank())
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB is not connected" }
        val connection = manager.getAdbConnection() ?: throw IOException("ADB 尚未连接")
        val boundedTimeoutMs = if (apk != null) timeoutMs else timeoutMs.coerceIn(MIN_SHELL_COMMAND_TIMEOUT_MS, MAX_SHELL_COMMAND_TIMEOUT_MS)
        val streamRef = AtomicReference<AdbStream?>(null)
        val future = ADB_SHELL_EXECUTOR.submit<String> {
            val stream = synchronized(streamOpenLock) { connection.open("$servicePrefix$command") }
            streamRef.set(stream)
            stream.use { adbStream ->
                if (apk != null) {
                    val stdin = adbStream.openOutputStream()
                    apk.inputStream().use { source ->
                        // 自身被替换时进程会退出，先解除缓存文件名，已打开的流仍可读。
                        check(apk.delete()) { "无法清理更新缓存" }
                        source.copyTo(stdin, 4096)
                    }
                    stdin.flush()
                }
                val input = adbStream.openInputStream()
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("ADB shell read interrupted")
                    val read = try {
                        input.read(buffer)
                    } catch (error: IOException) {
                        // libadb 3.1.1 can race remote CLSE against a blocking read. A locally
                        // forced close is also the expected exit path for our watchdog timeout.
                        if (adbStream.isClosed) break
                        throw error
                    }
                    if (read < 0) break
                    if (read > 0) {
                        output.write(buffer, 0, read)
                        if (completionMarker != null) {
                            val current = output.toString(Charsets.UTF_8.name())
                            val markerIndex = current.lastIndexOf(completionMarker)
                            if (markerIndex >= 0) {
                                val rc = current.substring(markerIndex + completionMarker.length)
                                    .trimStart()
                                    .lineSequence()
                                    .firstOrNull()
                                    ?.toIntOrNull()
                                if (rc != null) break
                            }
                        }
                    }
                }
                output.toString(Charsets.UTF_8.name()).trim()
            }
        }
        try {
            future.get(boundedTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            lastCoreBootstrapStage = "adb-shell-timeout"
            lastCoreBootstrapDetail = "shell stream exceeded ${boundedTimeoutMs}ms; forcing connection close"
            runCatching { streamRef.get()?.close() }
            closeAdbConnection(connection)
            future.cancel(true)
            throw IOException("ADB shell stream timeout after ${boundedTimeoutMs}ms")
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { streamRef.get()?.close() }
            closeAdbConnection(connection)
            future.cancel(true)
            throw IOException("ADB shell interrupted", interrupted)
        } catch (execution: ExecutionException) {
            val cause = execution.cause ?: execution
            if (cause is IOException) throw cause
            if (cause is InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("ADB shell interrupted", cause)
            }
            throw IOException("ADB shell failed: ${cause.javaClass.simpleName}: ${cause.message}", cause)
        }
    }

        companion object {
        private const val LOCAL_PAIRING_HOST = "127.0.0.1"
        private val ADB_COMMAND_LOCK = Any()
                private const val CORE_BOOTSTRAP_TIMEOUT_MS = 45_000L
        private const val CORE_RUNTIME_READY_GRACE_MS = 2_500L
        private const val CORE_RUNTIME_PING_TIMEOUT_MS = 350
        private const val CORE_RUNTIME_POLL_INTERVAL_MS = 150L
        private const val SHELL_COMMAND_TIMEOUT_MS = 4_000L
        private const val MIN_SHELL_COMMAND_TIMEOUT_MS = 250L
        private const val MAX_SHELL_COMMAND_TIMEOUT_MS = 15_000L
        private const val ADB_STREAM_OPEN_TIMEOUT_MS = 8_000L
        private const val BOOTSTRAP_SHELL_SERVICE = "shell:"
        private val ADB_BOOTSTRAP_EXECUTOR = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Androiddesktop-adb-bootstrap").apply { isDaemon = true }
        }
        private val ADB_SHELL_EXECUTOR = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Androiddesktop-adb-shell").apply { isDaemon = true }
        }
        private const val CORE_LOG_PATH = "/data/local/tmp/androiddesktop-core.log"
        private const val CORE_DEX_PATH = "/data/local/tmp/androiddesktop-shell-core.dex"
        private const val CORE_ENTRY_DESCRIPTOR = "Lio/github/androiddesktop/ShellCoreMain;"
        private val CORE_STREAM_NAME = Regex("adesktop_stream_[0-9]+_[0-9]+")
        private val RELAY_READY_MARKER = byteArrayOf(0x41, 0x44, 0x52, 0x4C)
        private const val RELAY_OPEN_TIMEOUT_MS = 6_000L
        private const val RELAY_READY_TIMEOUT_MS = 10_000L

        @Volatile
        private var instance: AndroidAdbBridge? = null

        internal fun isAlreadyConnected(): Boolean = AndroidAdbConnectionManager.isAlreadyConnected()

        fun get(context: Context): AndroidAdbBridge = instance ?: synchronized(this) {
            instance ?: AndroidAdbBridge(context.applicationContext).also { instance = it }
        }
    }
}

private class AdbRelayDuplex(private val stream: AdbStream) : CoreLocalTransport.Duplex {
    private val relayInput = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            val count = read(one, 0, 1)
            return if (count < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(data: ByteArray, offset: Int, count: Int): Int {
            if (count == 0) return 0
            return try {
                stream.read(data, offset, count)
            } catch (error: IOException) {
                if (stream.isClosed) -1 else throw error
            }
        }

        override fun available(): Int = try {
            stream.available()
        } catch (error: IOException) {
            0
        }
    }
    private val relayOutput = object : OutputStream() {
        override fun write(value: Int) {
            stream.write(byteArrayOf(value.toByte()), 0, 1)
        }

        override fun write(data: ByteArray, offset: Int, count: Int) {
            if (count > 0) stream.write(data, offset, count)
        }

        override fun flush() {
            stream.flush()
        }
    }

    override fun getInputStream(): InputStream = relayInput
    override fun getOutputStream(): OutputStream = relayOutput
    override fun available(): Int = relayInput.available()
    override fun isClosed(): Boolean = stream.isClosed
    override fun close() {
        stream.close()
    }
}

/**
 * LibADB key/certificate owner. Keys live only in app-internal storage so a pairing
 * survives ordinary app restarts but is removed on uninstall.
 */
private class AndroidAdbConnectionManager private constructor(context: Context) : AbsAdbConnectionManager() {
    private val privateKey: PrivateKey
    private val certificate: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        val privateKeyFile = File(context.filesDir, "adb-client-private.pk8")
        val certificateFile = File(context.filesDir, "adb-client-cert.der")
        val loadedPrivateKey = readPrivateKey(privateKeyFile)
        val loadedCertificate = readCertificate(certificateFile)
        if (loadedPrivateKey != null && loadedCertificate != null) {
            privateKey = loadedPrivateKey
            certificate = loadedCertificate
        } else {
            val keyGenerator = KeyPairGenerator.getInstance("RSA")
            keyGenerator.initialize(2048, SecureRandom())
            val pair = keyGenerator.generateKeyPair()
            privateKey = pair.private
            certificate = createCertificate(pair.public, pair.private)
            privateKeyFile.writeBytes(privateKey.encoded)
            certificateFile.writeBytes(certificate.encoded)
        }
    }

    override fun getPrivateKey(): PrivateKey = privateKey

    override fun getCertificate(): Certificate = certificate

    override fun getDeviceName(): String = "Androiddesktop"

    companion object {
        @Volatile
        private var instance: AndroidAdbConnectionManager? = null

        fun isAlreadyConnected(): Boolean = instance?.isConnected == true

        fun getInstance(context: Context): AndroidAdbConnectionManager = instance ?: synchronized(this) {
            instance ?: AndroidAdbConnectionManager(context.applicationContext).also { instance = it }
        }

        private fun readPrivateKey(file: File): PrivateKey? = runCatching {
            if (!file.isFile) return@runCatching null
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(file.readBytes()))
        }.getOrNull()

        private fun readCertificate(file: File): Certificate? = runCatching {
            if (!file.isFile) return@runCatching null
            file.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        }.getOrNull()

        private fun createCertificate(publicKey: PublicKey, privateKey: PrivateKey): Certificate {
            val algorithm = "SHA512withRSA"
            val now = Date()
            val expires = Date(now.time + TimeUnit.DAYS.toMillis(3650))
            val owner = X500Name("CN=Androiddesktop")
            val extensions = CertificateExtensions().apply {
                set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(publicKey).identifier))
                set("PrivateKeyUsage", PrivateKeyUsageExtension(now, expires))
            }
            val info = X509CertInfo().apply {
                set("version", CertificateVersion(2))
                set("serialNumber", CertificateSerialNumber(SecureRandom().nextInt().ushr(1)))
                set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(algorithm)))
                set("subject", CertificateSubjectName(owner))
                set("key", CertificateX509Key(publicKey))
                set("validity", CertificateValidity(now, expires))
                set("issuer", CertificateIssuerName(owner))
                set("extensions", extensions)
            }
            return X509CertImpl(info).apply { sign(privateKey, algorithm) }
        }
    }
}
