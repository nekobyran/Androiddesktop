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
import io.github.muntashirakon.adb.android.AdbMdns
import io.github.muntashirakon.adb.android.AndroidUtils
import java.io.File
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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


    @Volatile
    private var cachedPairingEndpoint: PairingEndpoint? = null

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
        return runCatching {
            val manager = AndroidAdbConnectionManager.getInstance(appContext)
            manager.isConnected || manager.autoConnect(appContext, timeoutMs) || manager.isConnected
        }.getOrDefault(false)
    }

            fun bootstrapCore(hostPackage: String, token: String): BootstrapResult {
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
        if (!connect(4_000L)) return BootstrapResult(false, false, "未连接本机 adbd，无法启动 shell core")

        return runCatching {
            val shellUid = runShell("id -u").lineSequence().firstOrNull()?.trim().orEmpty()
            if (shellUid != "2000") {
                return@runCatching BootstrapResult(true, false, "core 预检失败：ADB 通道 uid=$shellUid，期望 shell uid=2000")
            }
                        val appProcessPath = runCatching {
                runShell("command -v app_process")
                    .lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("/") }
                    .orEmpty()
            }.getOrDefault("")
            if (appProcessPath.isBlank()) {
                return@runCatching BootstrapResult(true, false, "core 预检失败：ROM 未提供可执行 app_process")
            }
            val quotedAppProcess = shellQuote(appProcessPath)


            // Grants are best-effort because OEM builds may reject individual appops/settings.
            runCatching { runShell("appops set $safePackage SYSTEM_ALERT_WINDOW allow") }
            runCatching { runShell("appops set $safePackage GET_USAGE_STATS allow") }
            runCatching { runShell("pm grant $safePackage android.permission.WRITE_SECURE_SETTINGS") }
            runCatching { runShell("settings put global enable_freeform_support 1") }
            runCatching { runShell("settings put global force_resizable_activities 1") }

            val apkPath = runShell("pm path $safePackage")
                .lineSequence()
                .map { it.trim().removePrefix("package:").trim() }
                .firstOrNull { it.startsWith("/") && it.endsWith(".apk") }
                ?: return@runCatching BootstrapResult(true, false, "core 预检失败：pm path 未返回 base APK")
            val quotedApk = shellQuote(apkPath)
            if (!runShellChecked("test -r $quotedApk").success) {
                return@runCatching BootstrapResult(true, false, "core 预检失败：shell 无法读取 APK：$apkPath")
            }

            // New builds use a stable process name so OEM-specific `ps` formatting is irrelevant.
            runShell("for pid in \$(pidof $CORE_PROCESS_NAME 2>/dev/null); do kill \"\$pid\" 2>/dev/null || true; done; true")
            // Clean up legacy v0.3.1 cores that predate the stable process name.
            runShell(
                "for pid in \$(pidof app_process 2>/dev/null); do " +
                    "cmd=\$(tr '\\000' ' ' < /proc/\$pid/cmdline 2>/dev/null || true); " +
                    "case \"\$cmd\" in *io.github.androiddesktop.PrivilegedShellCore*) kill \"\$pid\" 2>/dev/null || true ;; esac; " +
                    "done; true"
            )
            Thread.sleep(120L)
            runShell("rm -f $CORE_LOG_PATH")

                        val detachMode = when {
                runShellChecked("command -v setsid >/dev/null 2>&1").success -> "setsid"
                runShellChecked("command -v nohup >/dev/null 2>&1").success -> "nohup"
                else -> "trap-hup"
            }
                        val coreCommand = "$quotedAppProcess /system/bin --nice-name=$CORE_PROCESS_NAME " +
                "io.github.androiddesktop.PrivilegedShellCore $token"

            val detachedStart = when (detachMode) {
                "setsid" -> "CLASSPATH=$quotedApk setsid $coreCommand >$CORE_LOG_PATH 2>&1 </dev/null"
                "nohup" -> "CLASSPATH=$quotedApk nohup $coreCommand >$CORE_LOG_PATH 2>&1 </dev/null"
                else -> "(trap '' HUP; CLASSPATH=$quotedApk $coreCommand >$CORE_LOG_PATH 2>&1 </dev/null)"
            }
            val startOutput = runShell("$detachedStart & echo \$!")
                .lineSequence()
                .firstOrNull()
                ?.trim()
                .orEmpty()


            var lastPing = coreClient.ping(250)
            for (attempt in 0 until 15) {
                if (lastPing.success) break
                if (attempt < 14) Thread.sleep(200L)
                lastPing = coreClient.ping(250)
            }

            if (lastPing.success) {
                BootstrapResult(
                    true,
                    true,
                                        "本机无线 ADB 已连接，shell core 已认证并运行 · detach=$detachMode · pid=${startOutput.ifBlank { "?" }} · ${lastPing.response}"

                )
            } else {
                val processIds = runCatching { runShell("pidof $CORE_PROCESS_NAME 2>/dev/null") }
                    .getOrDefault("")
                    .trim()
                val logTail = runCatching {
                    runShell("tail -n 12 $CORE_LOG_PATH 2>/dev/null")
                        .lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString(" | ")
                        .take(700)
                }.getOrDefault("")
                                val selinux = runCatching { runShell("getenforce 2>/dev/null") }.getOrDefault("").trim()
                val shellContext = runCatching { runShell("id -Z 2>/dev/null") }.getOrDefault("").trim().take(160)
                val livePid = processIds.lineSequence()
                    .flatMap { it.split(Regex("\\s+")).asSequence() }
                    .firstOrNull { it.toIntOrNull() != null }
                val processContext = livePid?.let { pid ->
                    runCatching { runShell("cat /proc/$pid/attr/current 2>/dev/null") }
                        .getOrDefault("")
                        .trim()
                        .take(160)
                }.orEmpty()
                BootstrapResult(

                    true,
                    false,
                    buildString {
                        append("core 启动清单失败：uid=2000")
                        append(" · apk=OK")
                                                                        append(" · app_process=").append(appProcessPath)

                        append(" · detach=").append(detachMode)
                        append(" · startPid=").append(startOutput.ifBlank { "<none>" })

                        append(" · livePid=").append(processIds.ifBlank { "<none>" })
                                                append(" · ping=").append(lastPing.response)
                        if (selinux.isNotBlank()) append(" · SELinux=").append(selinux)
                        if (shellContext.isNotBlank()) append(" · shellContext=").append(shellContext)
                        if (processContext.isNotBlank()) append(" · processContext=").append(processContext)
                        if (logTail.isNotBlank()) append(" · log=").append(logTail)

                    }
                )
            }
        }.getOrElse { error ->
            BootstrapResult(true, false, "启动 shell core 异常：${error.javaClass.simpleName}${error.message?.let { ": $it" }.orEmpty()}")
        }
    }



        fun launchOnDisplay(displayId: Int, packageName: String): ShellCommandResult {
        val safePackage = packageName.trim().takeIf { PACKAGE_PATTERN.matches(it) }
            ?: return ShellCommandResult(false, "目标包名无效")
        if (displayId < 0) return ShellCommandResult(false, "displayId 无效")
        if (!connect(2_500L)) return ShellCommandResult(false, "无线 ADB shell 未连接")
        return runShellChecked(
            "am start --user current --display $displayId --activity-brought-to-front " +
                "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $safePackage"
        )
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

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun runShellChecked(command: String): ShellCommandResult {

        val marker = "__ANDROIDDESKTOP_RC__"
        return runCatching {
            val raw = runShell("$command; rc=\$?; printf '\\n$marker%s\\n' \"\$rc\"")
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

    fun runShell(command: String): String {
        require(command.isNotBlank())
        val manager = AndroidAdbConnectionManager.getInstance(appContext)
        check(manager.isConnected) { "ADB is not connected" }
        val stream = manager.openStream("shell:$command")
        return stream.use {
            it.openInputStream().bufferedReader(Charsets.UTF_8).use { reader -> reader.readText().trim() }
        }
    }


        companion object {
        private const val CORE_PROCESS_NAME = "androiddesktop_core"
        private const val CORE_LOG_PATH = "/data/local/tmp/androiddesktop-core.log"
        private val PAIRING_CODE = Regex("\\d{6}")

        private val PACKAGE_PATTERN = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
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
