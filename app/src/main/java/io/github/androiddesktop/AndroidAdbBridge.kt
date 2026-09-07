package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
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
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import io.github.muntashirakon.adb.android.AndroidUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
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

        data class FreeformLaunchResult(
        val success: Boolean,
        val taskId: Int?,
        val output: String,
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

    fun coreBootstrapDiagnostic(): String =
        "stage=$lastCoreBootstrapStage detail=${lastCoreBootstrapDetail.ifBlank { "none" }.take(600)}"

    fun discoverPairingEndpoint(timeoutMs: Long = 20_000L): PairingEndpoint? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val endpoint = AtomicReference<PairingEndpoint?>(null)
        val latch = CountDownLatch(1)
        val mdns = AdbMdns(appContext, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { address: InetAddress?, port: Int ->
            val host = address?.hostAddress?.takeIf { it.isNotBlank() }
                ?: runCatching { AndroidUtils.getHostIpAddress(appContext) }.getOrNull()
                ?: "127.0.0.1"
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
            explicitPort != null && explicitPort in 1..65535 -> {
                val host = cachedPairingEndpoint?.host
                    ?: runCatching { AndroidUtils.getHostIpAddress(appContext) }.getOrNull()
                    ?: "127.0.0.1"
                PairingEndpoint(host, explicitPort)
            }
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
                val connected = manager.isConnected || runCatching {
                    manager.autoConnect(appContext, 8_000L)
                }.getOrDefault(false) || manager.isConnected
                PairingResult(true, connected, endpoint, if (connected) "配对成功，已连接本机 adbd" else "配对成功，正在等待无线调试连接服务")
            }
        }.getOrElse { error ->
            PairingResult(false, false, endpoint, "配对失败：${error.javaClass.simpleName}${error.message?.let { ": $it" }.orEmpty()}")
        }
    }


    fun connect(timeoutMs: Long = 8_000L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val connected = runCatching {
            val manager = AndroidAdbConnectionManager.getInstance(appContext)
            manager.isConnected ||
                manager.autoConnect(appContext, timeoutMs) ||
                connectDebugEmulatorTcp(manager) ||
                manager.isConnected
        }.getOrDefault(false)
        return connected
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
            runExec(DesktopCoreNative.adbShellUidProbeCommand(), timeoutMs.coerceIn(500L, 5_000L))
        }.getOrElse { error ->
            return ShellProbeResult(true, false, null, "${error.javaClass.simpleName}: ${error.message}")
        }
        val uid = DesktopCoreNative.adbParseShellUid(output).takeIf { it >= 0 }
        return ShellProbeResult(
            transportConnected = true,
            shellReady = uid == 2000,
            uid = uid,
            message = output.ifBlank { "ADB exec 未返回可验证 shell uid" },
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
            lastCoreBootstrapDetail = "total timeout ${CORE_BOOTSTRAP_TIMEOUT_MS}ms; disconnecting libadb transport"
            runCatching { AndroidAdbConnectionManager.getInstance(appContext).disconnect() }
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

        val coreClient = PrivilegedCoreClient(appContext)
        val alreadyRunning = coreClient.ping(350)
        if (alreadyRunning.success) {
            return BootstrapResult(true, true, "检测到已运行的 shell core，认证状态正常 · ${alreadyRunning.response}")
        }
        lastCoreBootstrapStage = "probe-shell"
        lastCoreBootstrapDetail = "verifying current Wireless ADB shell uid"
        val shellProbe = probeShell(4_000L)
        if (!shellProbe.transportConnected) {
            return BootstrapResult(false, false, shellProbe.message)
        }
        if (!shellProbe.shellReady) {
            return BootstrapResult(true, false, "ADB transport 已连接，但 shell uid 验证失败：${shellProbe.message}")
        }

        lastCoreBootstrapStage = "runtime-discovery"
        lastCoreBootstrapDetail = "discovering app_process/dalvikvm and readable classpath"
        return runCatching {
            val appProcessPaths = linkedSetOf<String>()
            listOf("app_process", "app_process64", "app_process32").forEach { binary ->
                runCatching { runShell("command -v $binary 2>/dev/null") }
                    .getOrDefault("")
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.startsWith("/") }
                    .forEach { appProcessPaths += it }
            }
            listOf("/system/bin/app_process", "/system/bin/app_process64", "/system/bin/app_process32").forEach { path ->
                if (runCatching { runShellChecked("test -x ${shellQuote(path)}").success }.getOrDefault(false)) {
                    appProcessPaths += path
                }
            }
            val dalvikVmPaths = linkedSetOf<String>()
            listOf("dalvikvm", "dalvikvm64", "dalvikvm32").forEach { binary ->
                runCatching { runShell("command -v $binary 2>/dev/null") }
                    .getOrDefault("")
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.startsWith("/") }
                    .forEach { dalvikVmPaths += it }
            }
            listOf("/system/bin/dalvikvm", "/system/bin/dalvikvm64", "/system/bin/dalvikvm32").forEach { path ->
                if (runCatching { runShellChecked("test -x ${shellQuote(path)}").success }.getOrDefault(false)) {
                    dalvikVmPaths += path
                }
            }
            if (appProcessPaths.isEmpty() && dalvikVmPaths.isEmpty()) {
                return@runCatching BootstrapResult(true, false, "core 预检失败：ROM 未提供 app_process* 或 dalvikvm* Java 启动器")
            }

            DesktopCoreNative.adbCoreGrantCommands(safePackage)
                .lineSequence()
                .filter(String::isNotBlank)
                .forEach { command -> runCatching { runShell(command) } }

            val apkCandidates = linkedSetOf<String>()
            appContext.applicationInfo.sourceDir
                ?.trim()
                ?.takeIf { it.startsWith("/") && it.endsWith(".apk") }
                ?.let { apkCandidates += it }
            DesktopCoreNative.adbCoreApkPathCommands(safePackage).lineSequence().forEach { command ->
                runCatching { runShell(command) }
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
                if (!runShellChecked("test -r $quotedExternalDex").success) {
                    coreDexState = "external-unreadable"
                    false
                } else {
                    val quotedTmpDex = shellQuote(CORE_DEX_PATH)
                                                            val copied = runShellChecked("cp $quotedExternalDex $quotedTmpDex 2>/dev/null && chmod 400 $quotedTmpDex").success ||
                        runShellChecked("cat $quotedExternalDex > $quotedTmpDex && chmod 400 $quotedTmpDex").success
                    val readonlyReadable = copied &&
                        runShellChecked("test -r $quotedTmpDex && test ! -w $quotedTmpDex").success
                    coreDexState = if (readonlyReadable) "ready-ro" else "copy-or-readonly-failed"
                    readonlyReadable
                }
            } == true

            val readableApkPath = apkPath?.takeIf { runShellChecked("test -r ${shellQuote(it)}").success }
            val coreClasspathPath = when {
                readableApkPath != null -> readableApkPath
                shellCoreDexReady -> CORE_DEX_PATH
                else -> return@runCatching BootstrapResult(
                    true,
                    false,
                    "core 预检失败：shell 无法读取 standalone core dex 或宿主 APK · coreDex=$coreDexState"
                )
            }
            val coreClasspathMode = if (readableApkPath != null) "base-apk-readonly" else "standalone-dex-readonly"

            fun stopCurrentCore() {
                runCatching { runShell(DesktopCoreNative.adbCoreStopCommand()) }
                Thread.sleep(80L)
            }

            fun queryCorePids(): String = runCatching {
                runShell(DesktopCoreNative.adbCoreQueryPidsCommand()).trim()
            }.getOrDefault("")

            stopCurrentCore()
            runCatching { runShell("rm -f $CORE_LOG_PATH") }

            val detachModes = DesktopCoreNative.adbCoreDetachModes(
                hasSetsid = runShellChecked("command -v setsid >/dev/null 2>&1").success,
                hasNohup = runShellChecked("command -v nohup >/dev/null 2>&1").success,
            ).lineSequence().filter(String::isNotBlank).toList()
            val shellContext = runCatching { runShell("id -Z 2>/dev/null") }.getOrDefault("").trim().take(160)
            val selinux = runCatching { runShell("getenforce 2>/dev/null") }.getOrDefault("").trim()
            val abiList = runCatching { runShell("getprop ro.product.cpu.abilist 2>/dev/null") }.getOrDefault("").trim().take(160)
            val zygote = runCatching { runShell("getprop ro.zygote 2>/dev/null") }.getOrDefault("").trim().take(80)
            val attemptReports = mutableListOf<String>()
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

            data class CoreRuntime(val family: String, val path: String)
            val orderedRuntimes = DesktopCoreNative.adbCoreOrderedRuntimes(
                appProcessPaths.joinToString("\n"),
                dalvikVmPaths.joinToString("\n"),
                abiList,
                zygote,
            ).lineSequence()
                .filter(String::isNotBlank)
                .map { row ->
                    val parts = row.split('\t', limit = 2)
                    require(parts.size == 2) { "Rust CORE runtime row malformed: $row" }
                    CoreRuntime(parts[0], parts[1])
                }
                .toList()

            for (detachMode in detachModes) {
                if (System.nanoTime() >= deadlineNanos) break
                for (runtime in orderedRuntimes) {
                    if (System.nanoTime() >= deadlineNanos) break
                    stopCurrentCore()
                    runCatching { runShell("rm -f $CORE_LOG_PATH") }

                    val detachedStart = DesktopCoreNative.adbCoreStartCommand(
                        runtime.family,
                        runtime.path,
                        coreClasspathPath,
                        detachMode,
                        token,
                    )
                    val startOutput = DesktopCoreNative.adbFirstPid(runCatching { runShell(detachedStart) }.getOrDefault(""))
                        .takeIf { it > 0 }?.toString().orEmpty()

                    var lastPing = coreClient.ping(220)
                    repeat(4) { attempt ->
                        if (lastPing.success || System.nanoTime() >= deadlineNanos) return@repeat
                        if (attempt < 3) Thread.sleep(120L)
                        lastPing = coreClient.ping(220)
                    }
                    val runtimeName = runtime.path.substringAfterLast('/')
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
                        runCatching { runShell("cat /proc/$pid/attr/current 2>/dev/null") }
                            .getOrDefault("")
                            .trim()
                            .take(120)
                    }.orEmpty()
                    val logTail = runCatching {
                        runShell("tail -n 8 $CORE_LOG_PATH 2>/dev/null")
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
                                        append(" · runtimes=").append(orderedRuntimes.joinToString { "${it.family}:${it.path.substringAfterLast('/')}" })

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

    fun launchFreeform(packageName: String, bounds: Rect): FreeformLaunchResult {
        val safePackage = packageName.trim().takeIf(DesktopCoreNative::adbValidPackage)
            ?: return FreeformLaunchResult(false, null, "目标包名无效")
        if (!connect(2_500L)) return FreeformLaunchResult(false, null, "无线 ADB shell 未连接")
        val component = resolveLauncherComponent(safePackage)
            ?: return FreeformLaunchResult(false, null, "未解析到 $safePackage 的 LAUNCHER Activity")
        val safeBounds = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)

        runCatching { runShellChecked("settings put global enable_freeform_support 1") }
        runCatching { runShellChecked("settings put global force_resizable_activities 1") }
        if (!connect(2_500L)) return FreeformLaunchResult(false, null, "freeform 预处理后无线 ADB shell 已断开")

                        // libadb 3.1.1 may never observe remote CLSE after ActivityTaskManager has already accepted
        // `am start`. Submission therefore must not depend on shell stream EOF: open the remote shell,
        // give it a short dispatch grace period, close our local stream, then use the system task list
        // as the authoritative completion signal.
        val launchCommand = "sh -c ${shellQuote("${DesktopCoreNative.adbLaunchFreeformCommand(component)} >/dev/null 2>&1 </dev/null &")}"
        val launch = submitShellDetached(launchCommand)

        if (!launch.success) return FreeformLaunchResult(false, null, launch.output)


        var taskId: Int? = null
        val taskDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (taskId == null && System.nanoTime() < taskDeadline) {
            taskId = findTopTaskId(safePackage)
            if (taskId == null) Thread.sleep(80L)
        }
        val activeTask = taskId
            ?: return FreeformLaunchResult(false, null, "freeform 已提交，但 4 秒内未在系统 task 列表发现 $safePackage")
        val resize = resizeTask(activeTask, safeBounds)
        if (!resize.success) {
            return FreeformLaunchResult(false, activeTask, "taskId=$activeTask · task resize 失败：${resize.output}")
        }
        return FreeformLaunchResult(
            true,
            activeTask,
            "taskId=$activeTask · bounds=$safeBounds · windowingMode=5 · resize=${resize.output}",
        )
    }

    fun resizeTask(taskId: Int, bounds: Rect): ShellCommandResult {
        if (taskId <= 0) return ShellCommandResult(false, "taskId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        val safeBounds = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)
        return runShellChecked(
            DesktopCoreNative.adbResizeTaskCommand(
                taskId,
                safeBounds.left,
                safeBounds.top,
                safeBounds.right,
                safeBounds.bottom,
            ),
            4_000L,
        )
    }

    fun removeTask(taskId: Int): ShellCommandResult {
        if (taskId <= 0) return ShellCommandResult(false, "taskId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        return runShellChecked(DesktopCoreNative.adbRemoveTaskCommand(taskId), 4_000L)
    }

    private fun findTopTaskId(packageName: String, launchOutput: String = ""): Int? {
        DesktopCoreNative.adbParseTaskId(packageName, launchOutput, "")
            .takeIf { it > 0 }
            ?.let { return it }
        val dump = runCatching {
            runShell(DesktopCoreNative.adbTaskDumpCommand(packageName), 4_000L)
        }.getOrDefault("")
        return DesktopCoreNative.adbParseTaskId(packageName, launchOutput, dump).takeIf { it > 0 }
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

    fun tapOnDisplay(displayId: Int, x: Int, y: Int): ShellCommandResult {
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        return runShellChecked(DesktopCoreNative.adbTapCommand(displayId, x, y))
    }

    fun keyOnDisplay(displayId: Int, keyCode: Int): ShellCommandResult {
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        return runShellChecked(DesktopCoreNative.adbKeyCommand(displayId, keyCode))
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

        private fun submitShellDetached(command: String, dispatchGraceMs: Long = 300L): ShellCommandResult = runCatching {
        require(command.isNotBlank())
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB is not connected" }
        val stream = manager.openStream("shell:$command")
        try {
            Thread.sleep(dispatchGraceMs.coerceIn(80L, 800L))
        } finally {
            runCatching { stream.close() }
        }
        ShellCommandResult(true, "ADB shell command submitted; awaiting Task evidence")
    }.getOrElse { error ->
        ShellCommandResult(false, "${error.javaClass.simpleName}: ${error.message}")
    }

    private fun runShellChecked(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): ShellCommandResult {

        val marker = "__ANDROIDDESKTOP_RC__"
        return runCatching {
            val raw = runShell("$command; rc=\$?; printf '\\n$marker%s\\n' \"\$rc\"", timeoutMs)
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

    private fun runExec(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): String =
        runAdbCommand("exec:", command, timeoutMs)

    fun runShell(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): String =
        runAdbCommand("shell:", command, timeoutMs)

    private fun runAdbCommand(servicePrefix: String, command: String, timeoutMs: Long): String {
        require(command.isNotBlank())
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB is not connected" }
        val boundedTimeoutMs = timeoutMs.coerceIn(MIN_SHELL_COMMAND_TIMEOUT_MS, MAX_SHELL_COMMAND_TIMEOUT_MS)
        val streamRef = AtomicReference<AdbStream?>(null)
        val future = ADB_SHELL_EXECUTOR.submit<String> {
            val stream = manager.openStream("$servicePrefix$command")
            streamRef.set(stream)
            stream.use { adbStream ->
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
                    if (read > 0) output.write(buffer, 0, read)
                }
                output.toString(Charsets.UTF_8.name()).trim()
            }
        }
        return try {
            future.get(boundedTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            lastCoreBootstrapStage = "adb-shell-timeout"
            lastCoreBootstrapDetail = "shell stream exceeded ${boundedTimeoutMs}ms; forcing close/disconnect"
            runCatching { streamRef.get()?.close() }
            runCatching { manager.disconnect() }
            future.cancel(true)
            throw IOException("ADB shell stream timeout after ${boundedTimeoutMs}ms")
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { streamRef.get()?.close() }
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
        private const val CORE_BOOTSTRAP_TIMEOUT_MS = 15_000L
        private const val SHELL_COMMAND_TIMEOUT_MS = 4_000L
        private const val MIN_SHELL_COMMAND_TIMEOUT_MS = 250L
        private const val MAX_SHELL_COMMAND_TIMEOUT_MS = 15_000L
        private val ADB_BOOTSTRAP_EXECUTOR = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Androiddesktop-adb-bootstrap").apply { isDaemon = true }
        }
        private val ADB_SHELL_EXECUTOR = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Androiddesktop-adb-shell").apply { isDaemon = true }
        }
        private const val CORE_LOG_PATH = "/data/local/tmp/androiddesktop-core.log"
        private const val CORE_DEX_PATH = "/data/local/tmp/androiddesktop-shell-core.dex"
        private const val CORE_ENTRY_DESCRIPTOR = "Lio/github/androiddesktop/ShellCoreMain;"

        @Volatile
        private var instance: AndroidAdbBridge? = null

        fun get(context: Context): AndroidAdbBridge = instance ?: synchronized(this) {
            instance ?: AndroidAdbBridge(context.applicationContext).also { instance = it }
        }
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
