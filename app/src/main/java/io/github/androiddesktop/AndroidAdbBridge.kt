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
        if (!PAIRING_CODE.matches(code)) {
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
            manager.isConnected || manager.autoConnect(appContext, timeoutMs) || manager.isConnected
        }.getOrDefault(false)
        return connected
    }
    fun probeShell(timeoutMs: Long = 2_500L): ShellProbeResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ShellProbeResult(false, false, null, "无线 ADB shell 需要 Android 11+")
        }
        if (!connect(timeoutMs)) {
            return ShellProbeResult(false, false, null, "无线 ADB transport 未连接；如果此前配对过，请确认系统无线调试当前已开启。配对历史不代表当前 transport 可用")
        }
        val checked = runShellChecked(
            "uid=\$(id -u 2>/dev/null); " +
                "if [ \"\$uid\" = \"2000\" ]; then printf 'shellUid=%s' \"\$uid\"; " +
                "else printf 'unexpected shellUid=%s' \"\$uid\"; false; fi",
            timeoutMs.coerceIn(500L, 5_000L),
        )
        val uid = Regex("(?:shellUid|unexpected shellUid)=(\\d+)")
            .find(checked.output)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        return ShellProbeResult(
            transportConnected = true,
            shellReady = checked.success && uid == 2000,
            uid = uid,
            message = checked.output.ifBlank { if (checked.success) "shell uid=2000" else "ADB shell 未返回可验证结果" },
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
        val safePackage = hostPackage.takeIf { PACKAGE_PATTERN.matches(it) }
            ?: return BootstrapResult(false, false, "宿主包名无效")
        if (!TOKEN_PATTERN.matches(token)) {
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

            val apkCandidates = linkedSetOf<String>()
            appContext.applicationInfo.sourceDir
                ?.trim()
                ?.takeIf { it.startsWith("/") && it.endsWith(".apk") }
                ?.let { apkCandidates += it }
            listOf("pm path $safePackage", "cmd package path $safePackage").forEach { command ->
                runCatching { runShell(command) }
                    .getOrDefault("")
                    .lineSequence()
                    .map { it.trim().removePrefix("package:").trim() }
                    .filter { it.startsWith("/") && it.endsWith(".apk") }
                    .forEach { apkCandidates += it }
            }
            val apkPath = apkCandidates.firstOrNull { it.endsWith("/base.apk") }
                ?: apkCandidates.firstOrNull()

            lastCoreBootstrapStage = "classpath-probe"
            lastCoreBootstrapDetail = "checking whether shell can read the installed base APK"
            val readableApkPath = apkPath?.takeIf {
                runShellChecked("test -r ${shellQuote(it)}", 2_000L).success
            }

            var coreDexState = if (readableApkPath != null) "not-needed" else "pending"
            val shellCoreDexReady = if (readableApkPath != null) {
                false
            } else {
                lastCoreBootstrapStage = "core-dex-extract"
                lastCoreBootstrapDetail = "extracting ShellCoreMain dex inside app-private cache"
                val extractedCoreDex = materializeStandaloneCoreDex()
                if (extractedCoreDex == null) {
                    coreDexState = "extract-failed"
                    false
                } else {
                    lastCoreBootstrapStage = "core-dex-upload"
                    lastCoreBootstrapDetail = "streaming ${extractedCoreDex.length()} bytes directly to shell stdin"
                    val upload = uploadStandaloneCoreDexToShell(extractedCoreDex)
                    coreDexState = upload.output.take(300)
                    if (upload.success) {
                        lastCoreBootstrapStage = "core-dex-ready"
                        lastCoreBootstrapDetail = coreDexState
                        true
                    } else {
                        lastCoreBootstrapStage = "core-dex-upload-failed"
                        lastCoreBootstrapDetail = coreDexState
                        false
                    }
                }
            }

            val coreClasspathPath = when {
                readableApkPath != null -> readableApkPath
                shellCoreDexReady -> CORE_DEX_PATH
                else -> {
                    lastCoreBootstrapStage = "core-classpath-unavailable"
                    lastCoreBootstrapDetail = "installed APK unreadable; coreDex=$coreDexState"
                    return@runCatching BootstrapResult(
                        true,
                        false,
                        "core 预检失败：宿主 APK 对 shell 不可读，standalone core dex 直传失败 · coreDex=$coreDexState"
                    )
                }
            }
            val coreClasspathMode = if (readableApkPath != null) "base-apk-readonly" else "standalone-dex-adb-stdin"
            val quotedCoreClasspath = shellQuote(coreClasspathPath)

            fun stopCurrentCore() {
                listOf(CORE_PROCESS_NAME, "androiddesktop_core", "androiddesktop_")
                    .distinct()
                    .forEach { processName ->
                        runCatching {
                            runShell("for pid in \$(pidof $processName 2>/dev/null); do kill \"\$pid\" 2>/dev/null || true; done; true")
                        }
                    }
                // Some OEM pidof implementations only match a truncated comm name. Fall back to
                // /proc cmdline scanning while explicitly excluding this shell process ($).
                runCatching {
                    runShell(
                        "for f in /proc/[0-9]*/cmdline; do " +
                            "pid=\${f#/proc/}; pid=\${pid%/cmdline}; " +
                            "[ \"\$pid\" = \"\$\$\" ] && continue; " +
                            "cmd=\$(tr '\\000' ' ' < \"\$f\" 2>/dev/null || true); " +
                            "case \"\$cmd\" in *$CORE_PROCESS_NAME*|*androiddesktop_core*|*io.github.androiddesktop.ShellCoreMain*|*io.github.androiddesktop.PrivilegedShellCore*) " +
                            "kill \"\$pid\" 2>/dev/null || true ;; esac; " +
                            "done; true"
                    )
                }
                Thread.sleep(80L)
            }

            fun queryCorePids(): String {
                val byName = runCatching { runShell("pidof $CORE_PROCESS_NAME 2>/dev/null") }
                    .getOrDefault("")
                    .trim()
                if (byName.isNotBlank()) return byName
                return runCatching {
                    runShell(
                        "for f in /proc/[0-9]*/cmdline; do " +
                            "pid=\${f#/proc/}; pid=\${pid%/cmdline}; " +
                            "[ \"\$pid\" = \"\$\$\" ] && continue; " +
                            "cmd=\$(tr '\\000' ' ' < \"\$f\" 2>/dev/null || true); " +
                            "case \"\$cmd\" in *$CORE_PROCESS_NAME*|*io.github.androiddesktop.ShellCoreMain*|*io.github.androiddesktop.PrivilegedShellCore*) " +
                            "printf '%s ' \"\$pid\" ;; esac; done"
                    ).trim()
                }.getOrDefault("")
            }

            stopCurrentCore()
            runCatching { runShell("rm -f $CORE_LOG_PATH") }

            val detachModes = buildList {
                if (runShellChecked("command -v setsid >/dev/null 2>&1").success) add("setsid")
                if (runShellChecked("command -v nohup >/dev/null 2>&1").success) add("nohup")
                add("trap-hup")
            }.distinct()
            val shellContext = runCatching { runShell("id -Z 2>/dev/null") }.getOrDefault("").trim().take(160)
            val selinux = runCatching { runShell("getenforce 2>/dev/null") }.getOrDefault("").trim()
            val abiList = runCatching { runShell("getprop ro.product.cpu.abilist 2>/dev/null") }.getOrDefault("").trim().take(160)
            val zygote = runCatching { runShell("getprop ro.zygote 2>/dev/null") }.getOrDefault("").trim().take(80)
            val attemptReports = mutableListOf<String>()
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

            data class CoreRuntime(val family: String, val path: String)
            val runtimeCandidates = buildList {
                appProcessPaths.forEach { add(CoreRuntime("app_process", it)) }
                dalvikVmPaths.forEach { add(CoreRuntime("dalvikvm", it)) }
            }
            val prefer64Bit = abiList.substringBefore(',').contains("64") || zygote.contains("64")
            val orderedRuntimes = runtimeCandidates.sortedWith(
                compareBy<CoreRuntime> { runtime ->
                    val name = runtime.path.substringAfterLast('/')
                    when {
                        !name.endsWith("32") && !name.endsWith("64") -> 0
                        prefer64Bit && name.endsWith("64") -> 1
                        !prefer64Bit && name.endsWith("32") -> 1
                        else -> 2
                    }
                }.thenBy { if (it.family == "app_process") 0 else 1 }
            )

            for (detachMode in detachModes) {
                if (System.nanoTime() >= deadlineNanos) break
                for (runtime in orderedRuntimes) {
                    if (System.nanoTime() >= deadlineNanos) break
                    stopCurrentCore()
                    runCatching { runShell("rm -f $CORE_LOG_PATH") }

                    val quotedRuntime = shellQuote(runtime.path)
                    val invocation = if (runtime.family == "app_process") {
                        "$quotedRuntime /system/bin --nice-name=$CORE_PROCESS_NAME io.github.androiddesktop.ShellCoreMain $token"
                    } else {
                        "$quotedRuntime -cp $quotedCoreClasspath io.github.androiddesktop.ShellCoreMain $token"
                    }
                    val envPrefix = "CLASSPATH=$quotedCoreClasspath ANDROID_DATA=/data ANDROID_ROOT=/system"
                    val detachedStart = when (detachMode) {
                        "setsid" -> "$envPrefix setsid $invocation >$CORE_LOG_PATH 2>&1 </dev/null"
                        "nohup" -> "$envPrefix nohup $invocation >$CORE_LOG_PATH 2>&1 </dev/null"
                        else -> "(trap '' HUP; export CLASSPATH=$quotedCoreClasspath ANDROID_DATA=/data ANDROID_ROOT=/system; $invocation >$CORE_LOG_PATH 2>&1 </dev/null)"
                    }
                    val startOutput = runCatching { runShell("$detachedStart & echo \$!") }
                        .getOrDefault("")
                        .lineSequence()
                        .flatMap { it.trim().split(Regex("\\s+")).asSequence() }
                        .firstOrNull { it.toIntOrNull() != null }
                        .orEmpty()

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
                    val livePid = processIds.split(Regex("\\s+")).firstOrNull { it.toIntOrNull() != null }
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
        val safePackage = packageName.trim().takeIf { PACKAGE_PATTERN.matches(it) }
            ?: return ShellCommandResult(false, "目标包名无效")
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(2_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        val component = resolveLauncherComponent(safePackage)
            ?: return ShellCommandResult(false, "未解析到 $safePackage 的 LAUNCHER Activity")
        return runShellChecked(
            "am start -W --user current --display $displayId --activity-new-task --activity-reset-task-if-needed " +
                "-n ${shellQuote(component)}"
        )
    }

    fun launchFreeform(
        packageName: String,
        preferredWidth: Int,
        preferredHeight: Int,
        multiple: Boolean = true,
    ): ShellCommandResult {
        val safePackage = packageName.trim().takeIf { PACKAGE_PATTERN.matches(it) }
            ?: return ShellCommandResult(false, "目标包名无效")
        if (!connect(2_500L)) return ShellCommandResult(false, "Wireless ADB shell 未连接")
        val component = resolveLauncherComponent(safePackage)
            ?: return ShellCommandResult(false, "未解析到 $safePackage 的 LAUNCHER Activity")
        val preparation = prepareFreeformEnvironment()
        if (!connect(2_500L)) {
            return ShellCommandResult(false, "Wireless ADB shell 在 Freeform 准备后失联 · $preparation")
        }

        val before = queryStackList()
        val existingTaskIds = FreeformTaskParser.findFreeformTasks(before, safePackage).map { it.taskId }.toSet()
        val (screenWidth, screenHeight) = readShellDisplaySize()
        val bounds = computeFreeformBounds(screenWidth, screenHeight, preferredWidth, preferredHeight)
        val flags = if (multiple) MULTI_INSTANCE_FLAGS else SINGLE_INSTANCE_FLAGS
        val launch = runShellChecked(
            "am start -W --user current --windowingMode 5 -f $flags -n ${shellQuote(component)}",
            5_000L,
        )
        if (!launch.success) return ShellCommandResult(false, "freeform launch failed · ${launch.output.take(500)}")

                var tasks = emptyList<FreeformTaskParser.TaskInfo>()
        for (attempt in 0 until 8) {
            tasks = FreeformTaskParser.findFreeformTasks(queryStackList(), safePackage)
            val ready = if (multiple) tasks.any { it.taskId !in existingTaskIds } else tasks.isNotEmpty()
            if (ready) break
            if (attempt < 7) {
                try {
                    Thread.sleep(90L)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return ShellCommandResult(false, "freeform launch interrupted")
                }
            }
        }

        val task = if (multiple) {
            tasks.firstOrNull { it.taskId !in existingTaskIds }
                ?: return ShellCommandResult(
                    false,
                    "multi-instance-rejected package=$safePackage existing=${existingTaskIds.sorted()} after=${tasks.map { it.taskId }.sorted()}",
                )
        } else {
            tasks.firstOrNull()
                ?: return ShellCommandResult(false, "freeform task not found · ${launch.output.take(260)}")
        }

        val resize = resizeFreeformTask(task.taskId, bounds[0], bounds[1], bounds[2], bounds[3])
        if (!resize.success) {
            return ShellCommandResult(false, "freeform task=${task.taskId} resize failed · ${resize.output.take(420)}")
        }
        return ShellCommandResult(
            true,
            "OK freeform taskId=${task.taskId} component=$component bounds=${bounds.joinToString(",")} multiple=$multiple via=wireless-adb prep=$preparation",
        )
    }

    fun resizeFreeformTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): ShellCommandResult {
        if (taskId < 0 || right <= left || bottom <= top) return ShellCommandResult(false, "freeform resize 参数无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "Wireless ADB shell 未连接")
        val result = runShellChecked(
            "am task resize $taskId ${left.coerceAtLeast(0)} ${top.coerceAtLeast(0)} ${right.coerceAtLeast(1)} ${bottom.coerceAtLeast(1)}",
            3_000L,
        )
        return if (result.success) {
            ShellCommandResult(true, "OK taskId=$taskId bounds=${left.coerceAtLeast(0)},${top.coerceAtLeast(0)},${right.coerceAtLeast(1)},${bottom.coerceAtLeast(1)}")
        } else result
    }

    fun focusFreeformTask(taskId: Int): ShellCommandResult {
        if (taskId < 0) return ShellCommandResult(false, "taskId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "Wireless ADB shell 未连接")
        val focus = runShellChecked(
            "am task lock $taskId >/dev/null 2>&1 || true; am task lock stop >/dev/null 2>&1 || true",
            2_500L,
        )
        val info = queryTaskInfo(taskId)
        return if (focus.success && info?.visible == true) {
            ShellCommandResult(true, "OK taskId=$taskId via=am-task-lock-focus")
        } else {
            ShellCommandResult(false, "focus taskId=$taskId failed query=${formatTaskInfo(info)}")
        }
    }

    fun minimizeFreeformTask(taskId: Int): ShellCommandResult {
        if (taskId < 0) return ShellCommandResult(false, "taskId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "Wireless ADB shell 未连接")
        val selfPackage = appContext.packageName.takeIf { PACKAGE_PATTERN.matches(it) }
            ?: return ShellCommandResult(false, "Androiddesktop package 无效")
        val component = resolveLauncherComponent(selfPackage)
            ?: return ShellCommandResult(false, "无法解析 Androiddesktop launcher，Wireless ADB 无法回到桌面")
        val result = runShellChecked(
            "am start -W --user current --activity-reorder-to-front -n ${shellQuote(component)}",
            3_000L,
        )
        return if (result.success) {
            ShellCommandResult(true, "OK taskId=$taskId scope=display via=wireless-adb-desktop-front")
        } else {
            ShellCommandResult(false, "minimize taskId=$taskId failed · ${result.output.take(420)}")
        }
    }

    fun removeFreeformTask(taskId: Int): ShellCommandResult {
        if (taskId < 0) return ShellCommandResult(false, "taskId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "Wireless ADB shell 未连接")
        val info = queryTaskInfo(taskId)
            ?: return ShellCommandResult(false, "taskId=$taskId 不存在")
        if (!info.freeform || info.tasksInRoot != 1) {
            return ShellCommandResult(false, "taskId=$taskId 无法安全关闭 · ${formatTaskInfo(info)}")
        }
        val remove = runShellChecked("am stack remove ${info.rootTaskId}", 2_500L)
        val disappeared = queryTaskInfo(taskId) == null
        return if (remove.success && disappeared) {
            ShellCommandResult(true, "OK taskId=$taskId rootTaskId=${info.rootTaskId} via=am-stack-remove")
        } else {
            ShellCommandResult(false, "remove taskId=$taskId failed rootTaskId=${info.rootTaskId} · ${remove.output.take(360)}")
        }
    }

    fun queryFreeformTask(taskId: Int): ShellCommandResult {
        if (taskId < 0) return ShellCommandResult(false, "taskId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "Wireless ADB shell 未连接")
        val info = queryTaskInfo(taskId) ?: return ShellCommandResult(false, "taskId=$taskId not-found")
        return ShellCommandResult(true, "OK ${formatTaskInfo(info)}")
    }

    private fun prepareFreeformEnvironment(): String {
        val keys = listOf(
            "enable_freeform_support",
            "force_resizable_activities",
            "enable_non_resizable_multi_window",
        )
        return keys.joinToString(",") { key ->
            if (!connect(1_500L)) {
                "$key=connect-failed"
            } else {
                val current = runCatching { runShell("settings get global $key", 1_000L) }.getOrDefault("").trim()
                if (current == "1") {
                    "$key=already-1"
                } else {
                    val result = runShellChecked("settings put global $key 1", 1_500L)
                    "$key=${if (result.success) "enabled" else result.output.take(80)}"
                }
            }
        }
    }

    private fun queryStackList(): String {
        if (!connect(1_500L)) return ""
        return runCatching { runShell("am stack list", 4_000L) }.getOrDefault("")
    }

    private fun queryTaskInfo(taskId: Int): FreeformTaskParser.TaskInfo? =
        FreeformTaskParser.findTask(queryStackList(), taskId)

        private fun readShellDisplaySize(): Pair<Int, Int> {
        val currentDisplay = runCatching { runShell("dumpsys window displays", 2_000L) }.getOrDefault("")
        CURRENT_DISPLAY_SIZE_PATTERN.find(currentDisplay)?.let { match ->
            val width = match.groupValues.getOrNull(1)?.toIntOrNull()
            val height = match.groupValues.getOrNull(2)?.toIntOrNull()
            if (width != null && height != null && width >= 320 && height >= 320) {
                return width to height
            }
        }
        val output = runCatching { runShell("wm size", 1_500L) }.getOrDefault("")
        val match = DISPLAY_SIZE_PATTERN.findAll(output).lastOrNull()
        val width = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1080
        val height = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 1920
        return width.coerceAtLeast(320) to height.coerceAtLeast(320)
    }


    private fun computeFreeformBounds(screenWidth: Int, screenHeight: Int, preferredWidth: Int, preferredHeight: Int): IntArray {
        val width = preferredWidth.coerceIn(320, screenWidth)
        val height = preferredHeight.coerceIn(320, screenHeight)
        val left = ((screenWidth - width) / 2).coerceAtLeast(0)
        val top = ((screenHeight - height) / 2).coerceAtLeast(0)
        return intArrayOf(left, top, (left + width).coerceAtMost(screenWidth), (top + height).coerceAtMost(screenHeight))
    }

    private fun formatTaskInfo(info: FreeformTaskParser.TaskInfo?): String {
        if (info == null) return "not-found"
        val bounds = info.bounds?.let { "${it.left},${it.top},${it.right},${it.bottom}" } ?: "unknown"
        return "taskId=${info.taskId} rootTaskId=${info.rootTaskId} package=${info.packageName ?: "unknown"} bounds=$bounds freeform=${info.freeform} visible=${info.visible ?: "unknown"} rootTasks=${info.tasksInRoot}"
    }
    private fun resolveLauncherComponent(packageName: String): String? {
        val quotedPackage = shellQuote(packageName)
        val commands = listOf(
            "cmd package resolve-activity --brief --user current -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $quotedPackage",
            "pm resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $quotedPackage",
        )
        return commands.asSequence()
            .mapNotNull { command -> runCatching { runShell(command) }.getOrNull() }
            .flatMap { output -> output.lineSequence() }
            .map { it.trim() }
            .firstOrNull { COMPONENT_PATTERN.matches(it) }
    }

    fun tapOnDisplay(displayId: Int, x: Int, y: Int): ShellCommandResult {
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        return runShellChecked(
            "input -d $displayId tap ${x.coerceAtLeast(0)} ${y.coerceAtLeast(0)}"
        )
    }

    fun keyOnDisplay(displayId: Int, keyCode: Int): ShellCommandResult {
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(1_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        return runShellChecked(
            "input -d $displayId keyevent ${keyCode.coerceAtLeast(0)}"
        )
    }

        private fun materializeStandaloneCoreDex(): File? = runCatching {
        val sourcePath = appContext.applicationInfo.sourceDir?.takeIf { it.isNotBlank() }
            ?: return@runCatching null
        val sourceApk = File(sourcePath)
        if (!sourceApk.isFile) return@runCatching null

                val outputDir = File(appContext.cacheDir, "shell-core")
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
                if (!CLASSES_DEX_ENTRY.matches(entry.name)) continue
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

    private fun uploadStandaloneCoreDexToShell(source: File): ShellCommandResult {
        if (!source.isFile || source.length() <= 0L) {
            return ShellCommandResult(false, "core dex source missing or empty")
        }
        val sourceSize = source.length()
        if (sourceSize > MAX_CORE_DEX_BYTES) {
            return ShellCommandResult(false, "core dex too large: $sourceSize bytes")
        }

        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        if (!manager.isConnected) {
            return ShellCommandResult(false, "ADB transport disconnected before core dex upload")
        }

        val marker = "__ANDROIDDESKTOP_UPLOAD_RC__"
        val quotedRemote = shellQuote(CORE_DEX_PATH)
        val quotedTemp = shellQuote("$CORE_DEX_PATH.upload")
        val command =
            "rm -f $quotedTemp; " +
                "head -c $sourceSize > $quotedTemp; rc=\$?; size=0; " +
                "if [ \"\$rc\" = \"0\" ]; then chmod 400 $quotedTemp && mv -f $quotedTemp $quotedRemote; rc=\$?; fi; " +
                "if [ \"\$rc\" = \"0\" ]; then size=\$(wc -c < $quotedRemote 2>/dev/null || printf '0'); fi; " +
                "rm -f $quotedTemp; printf '\\n$marker%s:%s\\n' \"\$rc\" \"\$size\""

        val streamRef = AtomicReference<AdbStream?>(null)
        val future = ADB_SHELL_EXECUTOR.submit<ShellCommandResult> {
            val stream = manager.openStream("shell:$command")
            streamRef.set(stream)
            stream.use { adbStream ->
                val shellInput = adbStream.openInputStream()
                val shellOutput = adbStream.openOutputStream()
                source.inputStream().use { fileInput ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) {
                            throw InterruptedException("core dex upload interrupted")
                        }
                        val read = fileInput.read(buffer)
                        if (read < 0) break
                        if (read > 0) shellOutput.write(buffer, 0, read)
                    }
                }
                shellOutput.flush()

                val response = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) {
                        throw InterruptedException("core dex upload response interrupted")
                    }
                    val read = try {
                        shellInput.read(buffer)
                    } catch (error: IOException) {
                        if (adbStream.isClosed) break
                        throw error
                    }
                    if (read < 0) break
                    if (read > 0) response.write(buffer, 0, read)
                }

                val raw = response.toString(Charsets.UTF_8.name()).trim()
                val markerIndex = raw.lastIndexOf(marker)
                if (markerIndex < 0) {
                    return@submit ShellCommandResult(
                        false,
                        "upload marker missing · ${raw.take(220).ifBlank { "no shell response" }}"
                    )
                }
                val status = raw.substring(markerIndex + marker.length)
                    .trim()
                    .lineSequence()
                    .firstOrNull()
                    .orEmpty()
                val fields = status.split(':', limit = 2)
                val rc = fields.getOrNull(0)?.toIntOrNull()
                val remoteSize = fields.getOrNull(1)?.toLongOrNull()
                val success = rc == 0 && remoteSize == sourceSize
                ShellCommandResult(
                    success,
                    if (success) {
                        "ready-ro bytes=$remoteSize via=adb-stdin"
                    } else {
                        "upload rc=${rc ?: "?"} remoteBytes=${remoteSize ?: -1L} expectedBytes=$sourceSize"
                    }
                )
            }
        }

        return try {
            future.get(CORE_UPLOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            lastCoreBootstrapStage = "core-dex-upload-timeout"
            lastCoreBootstrapDetail = "upload exceeded ${CORE_UPLOAD_TIMEOUT_MS}ms; forcing close/disconnect"
            runCatching { streamRef.get()?.close() }
            runCatching { manager.disconnect() }
            future.cancel(true)
            ShellCommandResult(false, "upload timeout ${CORE_UPLOAD_TIMEOUT_MS}ms")
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { streamRef.get()?.close() }
            future.cancel(true)
            ShellCommandResult(false, "upload interrupted")
        } catch (execution: ExecutionException) {
            val cause = execution.cause ?: execution
            ShellCommandResult(false, "upload ${cause.javaClass.simpleName}: ${cause.message}")
        }
    }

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
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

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

    fun runShell(command: String, timeoutMs: Long = SHELL_COMMAND_TIMEOUT_MS): String {
        require(command.isNotBlank())
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB is not connected" }
        val boundedTimeoutMs = timeoutMs.coerceIn(MIN_SHELL_COMMAND_TIMEOUT_MS, MAX_SHELL_COMMAND_TIMEOUT_MS)
        val streamRef = AtomicReference<AdbStream?>(null)
        val future = ADB_SHELL_EXECUTOR.submit<String> {
            val stream = manager.openStream("shell:$command")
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
        private const val CORE_BOOTSTRAP_TIMEOUT_MS = 30_000L
        private const val CORE_UPLOAD_TIMEOUT_MS = 12_000L
        private const val MAX_CORE_DEX_BYTES = 16L * 1024L * 1024L
        private const val SHELL_COMMAND_TIMEOUT_MS = 4_000L
        private const val MIN_SHELL_COMMAND_TIMEOUT_MS = 250L
        private const val MAX_SHELL_COMMAND_TIMEOUT_MS = 15_000L
        private const val SINGLE_INSTANCE_FLAGS = "0x10000000"
        private const val MULTI_INSTANCE_FLAGS = "0x18080000" // NEW_TASK | MULTIPLE_TASK | NEW_DOCUMENT
        private val ADB_BOOTSTRAP_EXECUTOR = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Androiddesktop-adb-bootstrap").apply { isDaemon = true }
        }
        private val ADB_SHELL_EXECUTOR = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "Androiddesktop-adb-shell").apply { isDaemon = true }
        }
        private const val CORE_PROCESS_NAME = "adesktop_core"
        private const val CORE_LOG_PATH = "/data/local/tmp/androiddesktop-core.log"
        private const val CORE_DEX_PATH = "/data/local/tmp/androiddesktop-shell-core.dex"
        private const val CORE_ENTRY_DESCRIPTOR = "Lio/github/androiddesktop/ShellCoreMain;"
        private val CLASSES_DEX_ENTRY = Regex("classes(?:\\d+)?\\.dex")
        private val PAIRING_CODE = Regex("\\d{6}")
        private val PACKAGE_PATTERN = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
        private val COMPONENT_PATTERN = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+")
                private val CURRENT_DISPLAY_SIZE_PATTERN = Regex("\\bcur=(\\d+)x(\\d+)\\b")
        private val DISPLAY_SIZE_PATTERN = Regex("(\\d+)x(\\d+)")

        private val TOKEN_PATTERN = Regex("[A-Za-z0-9_-]{40,64}")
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

