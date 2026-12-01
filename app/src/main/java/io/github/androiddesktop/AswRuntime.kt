package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** One installed Windows program, addressed through the shared Wine prefix. */
data class AswApp(val name: String, val path: String)
enum class AswEngine { WINE, HANGOVER, PROTON }

/** Minimal PE header facts used to reject non-Windows payloads and report the real ABI. */
data class AswPeHeader(val machine: Int, val subsystem: Int, val clr: Boolean) {
    val machineName: String
        get() = when (machine) {
            0x14c -> "x86 (32-bit)"
            0x8664 -> "x86_64"
            0xaa64 -> "ARM64"
            0x1c4 -> "ARM (32-bit)"
            else -> String.format(Locale.US, "0x%04x", machine)
        }

    val gui: Boolean get() = subsystem == 2
}

class AswSession internal constructor(
    val port: Int,
    internal val password: ByteArray,
    private val process: Process,
    private val sessionId: String,
    private val shellPid: File,
    private val vncPid: File,
    private val winePid: File,
    private val authFile: File,
    /** 供 cmdline 校验：本会话启动的 Windows 程序 / MSI 路径（避免误杀同引擎其它会话）。 */
    private val wineToken: String,
    private val logFile: File,
    val title: String,
) {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<(Int) -> Unit>()
    private val exited = CountDownLatch(1)
    private val closing = AtomicBoolean(false)
    @Volatile private var exitCode: Int? = null

    val displayNumber: Int get() = port - 5900

    init {
        Thread({
            val code = process.waitFor()
            exited.countDown()
            val callbacks = synchronized(listeners) { exitCode = code; listeners.toList().also { listeners.clear() } }
            main.post { callbacks.forEach { it(code) } }
        }, "asw-exit").apply { isDaemon = true; start() }
    }

    fun onExit(callback: (Int) -> Unit) {
        val ended = synchronized(listeners) { exitCode.also { if (it == null) listeners.add(callback) } }
        if (ended != null) main.post { callback(ended) }
    }

    /** Real Wine stdout/stderr captured for this session; used to report launch failures without guessing. */
    fun logTail(maxLines: Int = 20): String = runCatching {
        if (!logFile.isFile) "" else logFile.readText().takeLast(8_000).lines().takeLast(maxLines).joinToString("\n")
    }.getOrDefault("")

    /** True once close() asked this session to stop; a log-read interruption is then expected, not an error. */
    internal fun isClosing(): Boolean = closing.get()

    /**
     * 先让 Wine 前台进程退出，启动脚本会自己收尾 Xvnc 与凭据文件；超时才逐级兜底。
     * 只对本会话写入的 pid 发信号，并用 /proc/<pid>/cmdline 校验，避免误杀共享 prefix 里的其它进程。
     */
    fun close() {
        if (!closing.compareAndSet(false, true)) return
        Thread({
            val wineSignalled = signal(winePid, wineToken, OsConstants.SIGTERM)
            var stopped = wineSignalled && exited.await(3, TimeUnit.SECONDS)
            if (!stopped) {
                signal(vncPid, "vnc", OsConstants.SIGTERM)
                runCatching { process.destroy() }
                stopped = exited.await(2, TimeUnit.SECONDS)
            }
            if (!stopped) {
                signal(shellPid, sessionId, OsConstants.SIGKILL)
                signal(winePid, wineToken, OsConstants.SIGKILL)
                signal(vncPid, "vnc", OsConstants.SIGKILL)
                runCatching { process.destroy() }
                // PRoot 是子进程的父级，destroy() 不一定立即终止；API 26+ 用强制终止确保会话退出并释放 prefix 租约。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) runCatching { process.destroyForcibly() }
                exited.await(2, TimeUnit.SECONDS)
            }
            // 正常退出时脚本自己会 kill Xvnc；pid 还活着说明脚本没走到收尾，这里补一刀。
            signal(vncPid, "vnc", OsConstants.SIGTERM)
            listOf(shellPid, vncPid, winePid, authFile).forEach { runCatching { it.delete() } }
        }, "asw-close").apply { isDaemon = true }.start()
    }

    private fun signal(pidFile: File, expected: String, signal: Int): Boolean {
        val pid = runCatching { pidFile.readText().trim().toInt() }.getOrNull() ?: return false
        if (pid <= 1) return false
        val cmdline = runCatching { File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8) }.getOrNull()
        if (cmdline == null || !cmdline.contains(expected, ignoreCase = true)) return false
        return runCatching { Os.kill(pid, signal) }.isSuccess
    }
}

/** Wine and all Windows programs share /asw/prefix; Linux and Android shells can inspect /asw. */
class AswRuntime(context: Context, private val linux: LinuxEnvironment = LinuxEnvironment(context)) {
    companion object {
        private val displayLock = Any()
        private val reservedDisplays = mutableSetOf<Int>()
        /** Wine 与 GE-Proton 共用 /asw/prefix，不同 Wine 版本不能同时持有同一 wineserver，故按引擎互斥。 */
        private val activeEngines = mutableMapOf<AswEngine, Int>()
        /** .NET 安装独占共享 prefix；安装期间 launch 必须拒绝新会话。 */
        private var prefixInstallInProgress = false

        private fun releaseEngine(engine: AswEngine) {
            val remaining = (activeEngines[engine] ?: 1) - 1
            if (remaining <= 0) activeEngines.remove(engine) else activeEngines[engine] = remaining
        }

        /**
         * Openbox 3.6 按 _OB_APP_TYPE 匹配（官方 Applications 规则）：
         * 普通窗口最大化并去装饰，由 Android 外框充当标题栏；对话框保持自然尺寸并居中。
         */
        private val OPENBOX_RC = """
            <?xml version="1.0" encoding="UTF-8"?>
            <openbox_config xmlns="http://openbox.org/3.4/rc">
              <applications>
                <application type="normal">
                  <decor>no</decor>
                  <maximized>yes</maximized>
                </application>
                <application type="dialog">
                  <decor>no</decor>
                  <maximized>no</maximized>
                  <position force="yes"><x>center</x><y>center</y></position>
                </application>
                <application class="*">
                  <decor>no</decor>
                </application>
              </applications>
            </openbox_config>
        """.trimIndent()

        /**
         * Microsoft official installers used by Winetricks@20260125
         * (src/winetricks, load_dotnet40/load_dotnet48). Fixed URLs only; no local hash mechanism.
         */
        private const val Dotnet40Url =
            "https://download.microsoft.com/download/9/5/A/95A9616B-7A37-4AF6-BC36-D6EA96C8DAAE/dotNetFx40_Full_x86_x64.exe"
        private const val Dotnet48Url =
            "https://download.visualstudio.microsoft.com/download/pr/7afca223-55d2-470a-8edc-6a1739ae3252/" +
                "abd170b4b0ec15ad0222a809b761a036/ndp48-x86-x64-allos-enu.exe"

        /** Agent、桌面快捷方式与 ASW 面板共用的 PCL2 绝对 guest 路径。 */
        const val Pcl2GuestPath =
            "/asw/prefix/drive_c/Program Files/PCL2/Plain Craft Launcher 2.exe"
    }
    private val main = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext
    private val root = linux.aswDir()
    private val random = SecureRandom()
    private val ubuntu = AswUbuntuRuntime(appContext, linux, enableX86WinePeMapping = true)
    private val dotnetPrefix = AswDotnetPrefix(root, appContext.cacheDir, ubuntu)
    private val preferences = appContext.getSharedPreferences("asw-runtime", Context.MODE_PRIVATE)

    init {
        synchronized(displayLock) {
            if (!prefixInstallInProgress) {
                runCatching { dotnetPrefix.recover() }.onFailure {
                    Log.w("AswRuntime", "无法恢复中断的 .NET 前缀切换", it)
                }
            }
        }
    }

    fun availableEngines(): List<AswEngine> = when (Build.SUPPORTED_64_BIT_ABIS.firstOrNull()) {
        "x86_64" -> listOf(AswEngine.WINE, AswEngine.PROTON)
        "arm64-v8a" -> listOf(AswEngine.HANGOVER, AswEngine.PROTON)
        else -> emptyList()
    }

    fun selectedEngine(): AswEngine {
        val available = availableEngines()
        val saved = preferences.getString("engine", null)
        return available.firstOrNull { it.name == saved } ?: available.firstOrNull() ?: AswEngine.WINE
    }

    fun selectEngine(engine: AswEngine) {
        require(engine in availableEngines()) { "当前架构不支持此运行环境" }
        preferences.edit().putString("engine", engine.name).apply()
    }

    private fun finish(callback: (ShellCommandResult) -> Unit, result: ShellCommandResult) {
        main.post { callback(result) }
    }

    fun installRuntime(callback: (ShellCommandResult) -> Unit) {
        when (selectedEngine()) {
            AswEngine.HANGOVER -> { ubuntu.installHangover(callback); return }
            AswEngine.PROTON -> { ubuntu.installProton(callback); return }
            AswEngine.WINE -> Unit
        }
        Thread({
            val result = runCatching {
                if (!android.os.Process.is64Bit() || !Build.SUPPORTED_64_BIT_ABIS.contains("x86_64")) {
                    ShellCommandResult(false, "当前设备不是 x86_64；Alpine 官方 Wine 不支持此架构。", 3)
                } else if (!linux.isInstalled() && !linux.installBundled()) {
                    ShellCommandResult(false, "Linux 环境安装失败。", 3)
                } else {
                    val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    val dns = connectivity.getLinkProperties(connectivity.activeNetwork)?.dnsServers.orEmpty()
                    check(dns.isNotEmpty()) { "无法获取当前网络的 DNS，请检查网络连接。" }
                    File(linux.rootfsDir(), "etc/resolv.conf").writeText(dns.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress}" })
                    linux.runCommand(
                        // apk fix without package arguments reinstalls only packages marked broken by apk.
                        "apk fix --no-cache && apk add --no-cache wine tigervnc ttf-dejavu xsetroot icoutils openbox && " +
                            "wine --version && command -v Xvnc && " +
                            "{ apk add --no-cache xwininfo >/dev/null 2>&1 || true; }",
                        1_800_000,
                    )
                }
            }.getOrElse { ShellCommandResult(false, it.message ?: "Wine 安装失败", 1) }
            finish(callback, result)
        }, "asw-install").start()
    }

    /** Copy one authorized document into an isolated installer directory for launch(). */
    fun stageInstaller(uri: Uri, callback: (Result<Pair<String, String>>) -> Unit) {
        Thread({
            val result = runCatching {
                val resolver = appContext.contentResolver
                val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment.orEmpty()
                val name = displayName.replace('\\', '/').substringAfterLast('/')
                require(name.endsWith(".exe", true) || name.endsWith(".msi", true)) { "请选择 EXE 或 MSI 安装文件" }
                val directory = File(root, "installers/${java.util.UUID.randomUUID()}")
                check(directory.mkdirs()) { "无法创建安装文件目录" }
                val partial = File(directory, ".importing")
                val target = File(directory, name)
                try {
                    val input = resolver.openInputStream(uri) ?: throw IOException("无法读取所选安装文件")
                    input.use { source -> partial.outputStream().use { destination -> source.copyTo(destination) } }
                    check(partial.length() > 0L) { "安装文件为空" }
                    check(partial.renameTo(target)) { "无法保存安装文件" }
                    name to target.absolutePath
                } catch (error: Exception) {
                    partial.delete()
                    target.delete()
                    directory.delete()
                    throw error
                }
            }
            main.post { callback(result) }
        }, "asw-import-installer").apply { isDaemon = true; start() }
    }

    /** Download an installer into durable shared storage, then pass its path to launch(). */
    fun download(url: String, callback: (String?, String?) -> Unit) {
        Thread({
            val result = runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                try {
                    check(connection.responseCode in 200..299) { "下载失败：HTTP ${connection.responseCode}" }
                    val name = URL(connection.url.toString()).path.substringAfterLast('/').ifBlank { "installer.exe" }
                    require(name.endsWith(".exe", true) || name.endsWith(".msi", true)) { "下载地址须指向 EXE 或 MSI 文件" }
                    val file = File(root, "installers/$name")
                    file.parentFile?.mkdirs()
                    connection.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    file.absolutePath
                } finally { connection.disconnect() }
            }
            main.post { callback(result.getOrNull(), result.exceptionOrNull()?.message) }
        }, "asw-download").start()
    }

    fun installedApps(): List<AswApp> {
        val prefix = File(root, "prefix/drive_c")
        return prefix.walkTopDown().onEnter { directory ->
            directory == prefix || !directory.name.equals("windows", true)
        }.filter { it.isFile && it.extension.equals("exe", true) }
                .filterNot { file ->
                    val n = file.nameWithoutExtension.lowercase()
                    n.startsWith("unins") || n.startsWith("uninstall") || n.startsWith("setup") ||
                        n.startsWith("install") || n.startsWith("update") || n.startsWith("crash")
                }.map { file -> AswApp(file.nameWithoutExtension, "/asw/" + file.relativeTo(root).invariantSeparatorsPath) }
            .sortedBy { it.name.lowercase() }.toList()
    }

    /** Shared ASW root (/asw); Agent tooling uses it for downloadable archives. */
    fun sharedRoot(): File = root

    fun prefixDir(): File = File(root, "prefix")

    /**
     * Generic download with a `.part` staging file. Repeated calls reuse a completed archive unless
     * [overwrite] is set; a failed transfer never replaces a previously good file.
     */
    fun downloadFile(
        url: String,
        name: String,
        directory: File = File(root, "downloads"),
        overwrite: Boolean = false,
        accept: String? = null,
    ): File {
        val safeName = File(name).name
        require(safeName.isNotBlank()) { "下载文件名不能为空" }
        val target = File(directory, safeName)
        if (!overwrite && target.isFile && target.length() > 0) return target
        directory.mkdirs()
        val temporary = File(directory, "$safeName.part")
        temporary.delete()
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        connection.setRequestProperty("User-Agent", "Androiddesktop-ASW")
        if (!accept.isNullOrBlank()) connection.setRequestProperty("Accept", accept)
        try {
            check(connection.responseCode in 200..299) { "下载失败：HTTP ${connection.responseCode}" }
            val copied = connection.inputStream.use { input -> temporary.outputStream().use { input.copyTo(it) } }
            check(connection.contentLengthLong < 0 || copied == connection.contentLengthLong) { "下载未完成，请重试" }
            check(copied > 0) { "下载内容为空" }
            if (target.exists() && !target.delete()) error("无法替换旧文件：$safeName")
            check(temporary.renameTo(target)) { "无法保存下载文件：$safeName" }
            return target
        } finally {
            connection.disconnect()
            if (temporary.exists()) temporary.delete()
        }
    }

    /**
     * Extract exactly one zip entry by basename into [target]. The payload is staged next to the
     * target and only published after a valid GUI PE header is confirmed, so retries cannot leave
     * a truncated EXE behind.
     */
    fun importZipEntry(zip: File, entryFileName: String, target: File): File {
        require(zip.isFile && zip.length() > 0) { "安装包不存在或为空：${zip.absolutePath}" }
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.part")
        temporary.delete()
        try {
            ZipFile(zip).use { archive ->
                val entry = archive.entries().asSequence().firstOrNull {
                    !it.isDirectory && it.name.substringAfterLast('/').equals(entryFileName, ignoreCase = true)
                } ?: error("压缩包中没有 $entryFileName")
                archive.getInputStream(entry).use { input -> temporary.outputStream().use { input.copyTo(it) } }
            }
            val header = peHeader(temporary) ?: error("$entryFileName 不是有效的 Windows PE 文件")
            check(header.gui) { "$entryFileName 不是图形子系统程序（Subsystem=${header.subsystem}）" }
            if (!temporary.renameTo(target)) {
                target.delete()
                check(temporary.renameTo(target)) { "无法写入 ${target.absolutePath}" }
            }
            return target
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    /** Parse the PE optional header; null means the file is not a readable PE image. */
    fun peHeader(file: File): AswPeHeader? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            fun u16(offset: Long): Int {
                raf.seek(offset)
                return raf.readUnsignedByte() or (raf.readUnsignedByte() shl 8)
            }
            fun u32(offset: Long): Long {
                raf.seek(offset)
                var value = 0L
                repeat(4) { value = value or (raf.readUnsignedByte().toLong() shl (8 * it)) }
                return value
            }
            val length = raf.length()
            if (length < 0x40 || u16(0) != 0x5A4D) return@use null
            val pe = u32(0x3C)
            if (pe < 0x40 || pe + 24 > length || u32(pe) != 0x4550L) return@use null
            val machine = u16(pe + 4)
            val optional = pe + 24
            if (optional + 70 > length) return@use null
            val magic = u16(optional)
            val dataDirectories = optional + if (magic == 0x10B) 96 else 112
            val clrDirectory = dataDirectories + 14 * 8
            val clr = if (clrDirectory + 8 <= length) u32(clrDirectory) != 0L else false
            AswPeHeader(machine, u16(optional + 68), clr)
        }
    }.getOrNull()

    /** Real engine/Wine/Xvnc/prefix report, used by `status` instead of a cached flag. */
    fun statusReport(): String = buildString {
        val engine = selectedEngine()
        val abi = if (android.os.Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS.firstOrNull()
        else Build.SUPPORTED_32_BIT_ABIS.firstOrNull()
        appendLine("ASW 引擎：${engineLabel(engine)}（设备支持：${availableEngines().joinToString { engineLabel(it) }.ifBlank { "无" }}）")
        appendLine("设备 ABI：${abi ?: "未知"}")
        appendLine("Alpine/PRoot：${if (linux.isInstalled()) "已安装" else "未安装"}")
        val wine = if (!linux.isInstalled()) ShellCommandResult(false, "Alpine/PRoot 未安装", 3) else runCatching {
            when (engine) {
                AswEngine.WINE -> linux.runCommand("wine --version", 30_000)
                AswEngine.HANGOVER -> ubuntu.runCommand("wine --version", 60_000, user = true)
                AswEngine.PROTON -> ubuntu.runCommand(
                    "${AswUbuntuRuntime.ProtonEnv} ${AswUbuntuRuntime.ProtonWine} --version",
                    60_000,
                    user = true,
                )
            }
        }.getOrElse { ShellCommandResult(false, it.message ?: "执行失败", 1) }
        appendLine("Wine：${wine.output.trim().take(300).ifBlank { if (wine.success) "(无输出)" else "不可用（exit=${wine.exitCode}）" }}")
        val vnc = if (!linux.isInstalled()) ShellCommandResult(false, "Alpine/PRoot 未安装", 3) else runCatching {
            when (engine) {
                AswEngine.WINE -> linux.runCommand("command -v Xvnc", 20_000)
                else -> ubuntu.runCommand("command -v Xtigervnc", 30_000, user = true)
            }
        }.getOrElse { ShellCommandResult(false, it.message ?: "执行失败", 1) }
        appendLine("VNC：${vnc.output.trim().ifBlank { "不可用（exit=${vnc.exitCode}）" }}")
        val xwininfo = if (!linux.isInstalled()) ShellCommandResult(false, "", 3) else runCatching {
            when (engine) {
                AswEngine.WINE -> linux.runCommand("command -v xwininfo", 15_000)
                else -> ubuntu.runCommand("command -v xwininfo", 15_000, user = true)
            }
        }.getOrElse { ShellCommandResult(false, it.message ?: "执行失败", 1) }
        appendLine("X11 验证：${if (xwininfo.success) "xwininfo 可用" else "xwininfo 不可用"}")
        val prefix = prefixDir()
        appendLine("共享 prefix：${prefix.absolutePath}（${if (File(prefix, "system.reg").isFile) "已初始化" else "尚未初始化"}）")
        appendLine("Windows 程序：${runCatching { installedApps().size }.getOrDefault(0)} 个（EXE 扫描）")
        appendLine("Wine Mono：${if (wineMonoPresent()) "存在" else "未检测到"}（Wine Mono 不实现 WPF）")
        appendLine(".NET Framework：${dotnetRelease()?.let { "NDP v4 Release=$it" } ?: "未检测到 NDP v4 Full"}")
        appendLine("WPF 程序集：${if (wpfFrameworkPresent()) "已安装" else "未检测到（WPF 应用需要）"}")
        append("运行环境：${if (isRuntimeReady()) "已就绪" else "未就绪"}")
    }

    fun isRuntimeReady(): Boolean = isRuntimeReady(selectedEngine())

    private fun isRuntimeReady(engine: AswEngine): Boolean = runCatching {
        when (engine) {
            AswEngine.WINE -> linux.isInstalled() &&
                linux.runCommand(
                    "command -v wine >/dev/null && wine --version >/dev/null && command -v Xvnc >/dev/null",
                    30_000,
                ).success
            AswEngine.HANGOVER -> linux.isInstalled() &&
                ubuntu.runCommand(
                    "command -v wine >/dev/null && wine --version >/dev/null && command -v Xtigervnc >/dev/null",
                    60_000,
                    user = true,
                ).success
            AswEngine.PROTON -> ubuntu.protonVerified()
        }
    }.getOrDefault(false)

    /**
     * Real X11 evidence for an ASW session: `xwininfo -root -tree` lists mapped top-level windows
     * and their titles. Returns an empty list when xwininfo is unavailable or the display is gone.
     */
    fun windowTitles(display: Int): List<String> = runCatching {
        val command = "DISPLAY=:$display xwininfo -root -tree 2>/dev/null"
        val result = when (selectedEngine()) {
            AswEngine.WINE -> linux.runCommand(command, 15_000)
            else -> ubuntu.runCommand(command, 20_000, user = true)
        }
        if (!result.success) emptyList() else result.output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("0x") }
            .mapNotNull { line -> line.substringAfter('"', "").substringBefore('"').takeIf { it.isNotBlank() } }
            .filterNot { it.equals("Openbox", true) }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())

    /** Registry value written by a native .NET Framework 4.x install; absent for stock Wine Mono. */
    fun dotnetRelease(): Int? = dotnetRelease(dotnetPrefix.active)

    private fun dotnetRelease(prefix: File): Int? {
        val registry = File(prefix, "system.reg")
        if (!registry.isFile) return null
        var inFull = false
        var release: Int? = null
        registry.forEachLine { raw ->
            val line = raw.trim()
            if (line.startsWith("[")) {
                inFull = line.contains("NET Framework Setup", true) && line.contains("NDP", true) &&
                    line.contains("v4", true) && line.contains("Full", true)
            } else if (inFull && line.startsWith("\"Release\"=")) {
                val value = line.substringAfter('=').trim()
                release = if (value.startsWith("dword:", true)) value.substringAfter(':').toLongOrNull(16)?.toInt()
                else value.trim('"').toIntOrNull()
            }
        }
        return release
    }

    fun wineMonoPresent(): Boolean = File(root, "prefix/drive_c/windows/mono").isDirectory

    /** Native .NET Framework 4.x installs PresentationFramework/Core here; Wine Mono does not. */
    fun wpfFrameworkPresent(): Boolean = wpfFrameworkPresent(dotnetPrefix.active)

    private fun wpfFrameworkPresent(prefix: File): Boolean {
        val base = File(prefix, "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/WPF")
        return File(base, "PresentationFramework.dll").isFile && File(base, "PresentationCore.dll").isFile
    }

    /** True only when a native NDP v4 Release >= 528040 and the WPF assemblies are present. */
    fun dotnet48WpfReady(): Boolean = (dotnetRelease() ?: 0) >= 528040 && wpfFrameworkPresent()

    private fun usesProtonMsi(engine: AswEngine): Boolean = engine == AswEngine.PROTON &&
        android.os.Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "x86_64"

    private fun dotnetReadyFor(engine: AswEngine): Boolean =
        dotnet48WpfReady() && (!usesProtonMsi(engine) || dotnetPrefix.hasNativeLoader())

    /**
     * Reuse the launch path's real VncAuth key file. The .NET preheat display has no client at
     * all, so never start it with `-SecurityTypes None`; localhost still exposes an RFB port.
     */
    private fun createVncAuth(sessionId: String): Pair<ByteArray, File> {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val password = ByteArray(8) { alphabet[random.nextInt(alphabet.length)].code.toByte() }
        val file = File(root, "sessions/vnc-$sessionId.pass")
        file.parentFile?.mkdirs()
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        val vncKey = byteArrayOf(23, 82, 107, 6, 35, 78, 88, 7)
            .map { Integer.reverse(it.toInt() and 255).ushr(24).toByte() }.toByteArray()
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(vncKey, "DES"))
        file.writeBytes(cipher.doFinal(password))
        return password to file
    }

    /**
     * Real .NET Framework 4.0 + 4.8 install following Winetricks@20260125
     * (load_dotnet40 / load_dotnet48): remove Wine Mono, winxp for 4.0, win7 for 4.8,
     * native mscoree override, then verify NDP v4 Release and WPF assemblies.
     *
     * The installers are Microsoft's official fixed URLs. No local hash mechanism is added.
     */
    fun installDotnet48(): ShellCommandResult = installDotnet48(selectedEngine())

    @Synchronized
    private fun installDotnet48(engine: AswEngine): ShellCommandResult {
        if (dotnetReadyFor(engine)) {
            return ShellCommandResult(true, ".NET Framework 4.8 WPF 已安装，跳过重复安装。")
        }
        if (!isRuntimeReady(engine)) {
            return ShellCommandResult(false, "${engineLabel(engine)} 运行环境未就绪；先执行 install。\n${statusReport()}", 3)
        }
        val reserved = synchronized(displayLock) {
            if (prefixInstallInProgress || activeEngines.isNotEmpty()) false
            else {
                prefixInstallInProgress = true
                true
            }
        }
        if (!reserved) {
            return ShellCommandResult(
                false,
                "共享 prefix 正被 ASW 会话使用或另一个安装任务进行中；请先关闭所有 Windows 应用后重试。",
                3,
            )
        }
        val useProtonMsi = usesProtonMsi(engine)
        var stagedPrefix: File? = null
        try {
            if (engine == AswEngine.PROTON) {
                runCatching {
                    dotnetPrefix.recover()
                    ubuntu.prepareProtonPrefix("/asw/prefix")
                }.getOrElse {
                    return ShellCommandResult(false, "Proton 前缀准备失败：${it.message}", 1)
                }
            }
            val downloads = File(root, "downloads").apply { mkdirs() }
            val dotnet40 = runCatching { downloadFile(Dotnet40Url, "dotNetFx40_Full_x86_x64.exe", downloads) }
                .getOrElse { return ShellCommandResult(false, "下载 .NET Framework 4.0 失败：${it.message}", 1) }
            val dotnet48 = runCatching { downloadFile(Dotnet48Url, "ndp48-x86-x64-allos-enu.exe", downloads) }
                .getOrElse { return ShellCommandResult(false, "下载 .NET Framework 4.8 失败：${it.message}", 1) }
            if (peHeader(dotnet40) == null || peHeader(dotnet48) == null) {
                return ShellCommandResult(false, "下载的 .NET 安装包不是有效 PE 文件", 1)
            }
            val script = File(root, "scripts/install-dotnet48.sh").apply {
                parentFile?.mkdirs()
                writeText(dotnet48Script(engine, useProtonMsi))
            }
            if (useProtonMsi) {
                stagedPrefix = runCatching { dotnetPrefix.stage() }.getOrElse {
                    return ShellCommandResult(false, "隔离 .NET 安装失败：${it.message}", 1)
                }
            }
            val display = synchronized(displayLock) {
                (20..999).firstOrNull { number ->
                    number !in reservedDisplays &&
                        runCatching { ServerSocket(5900 + number).use { } }.isSuccess &&
                        !File(appContext.cacheDir, ".X$number-lock").exists()
                }?.also { reservedDisplays.add(it) }
            } ?: return ShellCommandResult(false, "没有可用的显示端口", 3)
            try {
                val (_, authFile) = createVncAuth("dotnet48-${java.util.UUID.randomUUID()}")
                val guestAuth = "/asw/sessions/${authFile.name}"
                val server = if (engine == AswEngine.WINE) "Xvnc" else "Xtigervnc"
                val result = try {
                    val command = "sh /asw/scripts/${script.name} $display $server $guestAuth"
                    if (engine == AswEngine.WINE) linux.runCommand(command, 3_600_000)
                    else ubuntu.runCommand(command, 3_600_000, user = true, prefixOverride = stagedPrefix)
                } finally {
                    authFile.delete()
                }
                val testedPrefix = stagedPrefix ?: dotnetPrefix.active
                val release = dotnetRelease(testedPrefix)
                val wpf = wpfFrameworkPresent(testedPrefix)
                val framework = File(testedPrefix, "drive_c/windows/Microsoft.NET")
                val hasClr = listOf("Framework", "Framework64").all {
                    File(framework, "$it/v4.0.30319/clr.dll").isFile
                }
                val hasLoader = !useProtonMsi || dotnetPrefix.hasNativeLoader(testedPrefix)
                val verified = (release ?: 0) >= 528040 && wpf && hasLoader &&
                    (!useProtonMsi || (result.success && hasClr))
                if (verified && stagedPrefix != null) {
                    runCatching { dotnetPrefix.activate(testedPrefix) }.getOrElse {
                        return ShellCommandResult(false, "无法切换到已安装 .NET 的前缀：${it.message}", 1)
                    }
                }
                return ShellCommandResult(verified, buildString {
                    val method = if (useProtonMsi) "Proton x86_64 官方 .NET 4.0/4.8 MSI" else "Winetricks@20260125 dotnet40/dotnet48 等价流程"
                    appendLine("$method，脚本退出 ${result.exitCode}")
                    appendLine(".NET：NDP v4 Release=${release ?: "未检测到"}；WPF 程序集=${if (wpf) "已安装" else "未检测到"}")
                    if (useProtonMsi) {
                        appendLine("双架构 CLR ${if (hasClr) "已安装" else "未检测到"}，原生加载器 ${if (hasLoader) "已安装" else "未检测到"}")
                    }
                    if (result.output.isNotBlank()) {
                        appendLine("安装输出（最后 4000 字）：")
                        append(result.output.takeLast(4_000))
                    }
                })
            } finally {
                synchronized(displayLock) { reservedDisplays.remove(display) }
            }
        } finally {
            stagedPrefix?.let(dotnetPrefix::discard)
            synchronized(displayLock) { prefixInstallInProgress = false }
        }
    }

    private fun dotnet48Script(engine: AswEngine, useProtonMsi: Boolean): String {
        val wineExecutable = if (engine == AswEngine.PROTON) {
            "env WINEPREFIX=/asw/prefix ${AswUbuntuRuntime.ProtonEnv} ${AswUbuntuRuntime.ProtonWine}"
        } else "wine"
        val wineShim = if (engine == AswEngine.PROTON)
            "wine() { $wineExecutable \"\$@\"; }"
        else ""
        val timedWine = "timeout 60 $wineExecutable"
        val wineSocket = "mkdir -p /asw/prefix; ${AswUbuntuRuntime.WineSocketFix}fixwinesock /asw/prefix; "
        // GE-Proton 11-12's default prefix advertises .NET 4.8.1 without a native CLR.
        // Microsoft's installer otherwise treats that registration as a successful skip.
        val clearProtonDotnetStub = if (engine == AswEngine.PROTON) """
            framework=/asw/prefix/drive_c/windows/Microsoft.NET
            if [ ! -f "${'$'}framework/Framework/v4.0.30319/clr.dll" ] &&
               [ ! -f "${'$'}framework/Framework64/v4.0.30319/clr.dll" ]; then
              ndp='HKLM\Software\Microsoft\NET Framework Setup\NDP\v4'
              for view in 32 64; do
                registration=${'$'}(wine reg query "${'$'}ndp\Full" /reg:"${'$'}view" 2>/dev/null) || continue
                if printf '%s\n' "${'$'}registration" | grep -Eqi '^[[:space:]]*Release[[:space:]]+REG_DWORD[[:space:]]+0x0*82348[[:space:]]*${'$'}' &&
                   printf '%s\n' "${'$'}registration" | grep -Eq '^[[:space:]]*Version[[:space:]]+REG_SZ[[:space:]]+4\.7\.03190[[:space:]]*${'$'}'; then
                  if ! wine reg delete "${'$'}ndp" /reg:"${'$'}view" /f; then
                    echo "无法清理 GE-Proton 的 .NET 模板注册值（${'$'}view 位）" >&2
                    exit 1
                  fi
                fi
              done
            fi
        """.trimIndent() else ""
        val protonWineserver = "env WINEPREFIX=/asw/prefix ${AswUbuntuRuntime.ProtonEnv} " +
            "${AswUbuntuRuntime.ProtonRoot}/files/bin/wineserver"
        val flush = if (useProtonMsi) "" else when (engine) {
            AswEngine.PROTON ->
                "timeout 30 $protonWineserver -w 2>/dev/null || true"
            AswEngine.HANGOVER ->
                "if ! timeout 30 wineserver -w 2>/dev/null; then " +
                    "wineserver -k 2>/dev/null; timeout 10 wineserver -w 2>/dev/null || true; fi"
            else -> "timeout 30 wineserver -w 2>/dev/null || true"
        }
        val stagedCleanup = if (useProtonMsi) """
            if ! timeout 15 $protonWineserver -w 2>/dev/null; then
              $protonWineserver -k 2>/dev/null
              if ! timeout 30 $protonWineserver -w 2>/dev/null; then
                echo "无法结束隔离前缀中的 Wine 服务" >&2
                [ "${'$'}code" != 0 ] || code=1
              fi
            fi
            case "${'$'}payload" in
              /asw/prefix/drive_c/neko-dotnet-*)
                if [ "${'$'}(realpath -e -- "${'$'}payload")" = "${'$'}payload" ]; then
                  rm -rf -- "${'$'}payload"
                fi ;;
            esac
        """.trimIndent() else ""
        val removeMono = if (useProtonMsi) "" else """
            mono=0
            for desc in 'Wine Mono Windows Support' 'Wine Mono Runtime' 'Wine Mono'; do
              uuid=${'$'}(wine uninstaller --list 2>/dev/null | grep "${'$'}desc" | cut -f1 -d'|')
              if [ -n "${'$'}uuid" ]; then
                $timedWine uninstaller --remove "${'$'}uuid" || { echo "无法移除 ${'$'}desc" >&2; exit 1; }
                mono=1
              fi
            done
            if [ "${'$'}mono" = 1 ]; then
              wine reg delete 'HKLM\Software\Microsoft\NET Framework Setup\NDP\v3.5' /f >/dev/null 2>&1 || true
              wine reg delete 'HKLM\Software\Microsoft\NET Framework Setup\NDP\v4' /f >/dev/null 2>&1 || true
              for f in /asw/prefix/drive_c/windows/system32/mscoree.dll /asw/prefix/drive_c/windows/syswow64/mscoree.dll; do
                if [ -f "${'$'}f" ] && grep -q WINE_MONO_OVERRIDES "${'$'}f"; then rm -f "${'$'}f"; fi
              done
            fi
        """.trimIndent()
        val installSteps = if (useProtonMsi) dotnetPrefix.msiInstallScript(timedWine) else """
            export WINEDLLOVERRIDES=fusion=b
            wine /asw/downloads/dotNetFx40_Full_x86_x64.exe /q /c:"install.exe /q"
            code=${'$'}?; unset WINEDLLOVERRIDES
            # Wine returns the installer's restart-required status 3010 as POSIX status 194.
            [ "${'$'}code" = 0 ] || [ "${'$'}code" = 194 ] || exit "${'$'}code"
            wine reg add 'HKLM\Software\Microsoft\NET Framework Setup\NDP\v4\Full' /v Install /t REG_DWORD /d 0001 /f
            wine reg add 'HKLM\Software\Microsoft\NET Framework Setup\NDP\v4\Full' /v Version /t REG_SZ /d '4.0.30319' /f
            wine reg add 'HKLM\Software\Microsoft\.NETFramework' /v OnlyUseLatestCLR /t REG_DWORD /d 0001 /f
            wine reg add 'HKLM\Software\Wow6432Node\.NETFramework' /v OnlyUseLatestCLR /t REG_DWORD /d 0001 /f >/dev/null 2>&1 || true
            wine reg add 'HKCU\Software\Wine\DllOverrides' /v mscoree /d native /f
            $timedWine winecfg -v win7 >/dev/null || { echo "无法为 .NET 4.8 设置 Windows 7 模式" >&2; exit 1; }
            export WINEDLLOVERRIDES=fusion=b
            wine /asw/downloads/ndp48-x86-x64-allos-enu.exe /q /norestart
            code=${'$'}?; unset WINEDLLOVERRIDES
            [ "${'$'}code" = 0 ] || [ "${'$'}code" = 194 ] || exit "${'$'}code"
            wine reg add 'HKCU\Software\Wine\DllOverrides' /v mscoree /d native /f
        """.trimIndent()
        // Hangover 官方 HODLL 选项：原生 .NET 安装链路显式选用已安装的 wow64 FEX DLL。
        val hodll = if (engine == AswEngine.HANGOVER) "export HODLL=libwow64fex.dll" else ""
        return """
            #!/bin/sh
            set -u
            display="${'$'}1"
            server="${'$'}2"
            auth="${'$'}3"
            ${'$'}server :${'$'}display -geometry 1024x768 -depth 24 -localhost -nolisten tcp -SecurityTypes VncAuth -rfbauth "${'$'}auth" > /asw/sessions/dotnet48-vnc.log 2>&1 &
            xp=${'$'}!
            initialVersion=''
            payload=''
            cleanup() {
              code="${'$'}1"
              if [ -n "${'$'}initialVersion" ] && ! $timedWine winecfg -v "${'$'}initialVersion" >/dev/null; then
                echo "无法恢复 Wine 的 Windows 版本：${'$'}initialVersion" >&2
                [ "${'$'}code" != 0 ] || code=1
              fi
              $stagedCleanup
              kill "${'$'}xp" 2>/dev/null
              rm -f "${'$'}auth"
              exit "${'$'}code"
            }
            trap 'cleanup ${'$'}?' EXIT
            sleep 2
            export DISPLAY=:${'$'}display
            export WINEPREFIX=/asw/prefix
            $hodll
            $wineShim
            $wineSocket
            export WINEDLLOVERRIDES='mscoree,mshtml='
            wine wineboot -u >/dev/null 2>&1 || true
            unset WINEDLLOVERRIDES
            $removeMono
            initialVersion=${'$'}($timedWine winecfg -v) || { echo "无法读取 Wine 的 Windows 版本" >&2; exit 1; }
            initialVersion=${'$'}(printf '%s' "${'$'}initialVersion" | tr -d '\r')
            $timedWine winecfg -v winxp >/dev/null || { echo "无法为 .NET 4.0 设置 Windows XP 模式" >&2; exit 1; }
            $clearProtonDotnetStub
            $installSteps
            $flush
            echo DOTNET48_SCRIPT_OK
        """.trimIndent()
    }

    private fun engineLabel(engine: AswEngine): String = when (engine) {
        AswEngine.WINE -> "Wine"
        AswEngine.HANGOVER -> "Wine (Hangover)"
        AswEngine.PROTON -> "GE-Proton"
    }

    /**
     * 安装结束后挑一个主程序：只接受 PE 图形子系统（Subsystem=2）的 EXE，
     * 优先取 Wine 卸载项 DisplayIcon / 开始菜单快捷方式指向的那个，避免把控制台工具和辅助 EXE 加到桌面。
     */
    fun launcherForNewInstall(known: Set<String>): AswApp? {
        val fresh = installedApps().filter { it.path !in known }.mapNotNull { app ->
            val file = runCatching { File(root, app.path.removePrefix("/asw/")).canonicalFile }.getOrNull()
            if (file != null && isGuiExecutable(file)) app to file else null
        }
        if (fresh.isEmpty()) return null
        val shortcuts = shortcutTargets()
        return (fresh.firstOrNull { it.second in shortcuts } ?: fresh.singleOrNull())?.first
    }

    /**
     * 用 icoutils 从 EXE 资源导出图标：先列出 RT_GROUP_ICON，取第一组按名称导出单个 ico，
     * 再用 icotool 转 PNG，最后按真实像素面积选最大一帧（wrestool 单文件输出遇多组只保留最后一组，
     * 所以必须先按组筛选）。旧运行环境缺工具时按需补装；失败返回 null，桌面项保留默认文件图标。
     */
    fun iconBitmap(path: String): Bitmap? {
        if (!path.startsWith("/asw/")) return null
        val engine = selectedEngine()
        val temp = File(root, "icons/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        return try {
            val quoted = "'" + path.replace("'", "'\\''") + "'"
            val dir = "/asw/icons/${temp.name}"
            val install = when (engine) {
                AswEngine.WINE -> "command -v wrestool >/dev/null 2>&1 && command -v icotool >/dev/null 2>&1 || apk add --no-cache icoutils >/dev/null 2>&1"
                else -> "command -v wrestool >/dev/null 2>&1 && command -v icotool >/dev/null 2>&1 || apt-get install -y icoutils >/dev/null 2>&1"
            }
            val command = "mkdir -p '$dir'; $install; " +
                "line=\$(wrestool -l -t 14 $quoted 2>/dev/null | head -n 1); " +
                "grp=\$(printf '%s' \"\$line\" | sed -n 's/.*--name=\\([^ ]*\\).*/\\1/p'); " +
                "[ -n \"\$grp\" ] || exit 3; " +
                "wrestool -x -t 14 -n \"\$grp\" -o '$dir/app.ico' $quoted >/dev/null 2>&1 && " +
                "icotool -x -o '$dir' '$dir/app.ico' >/dev/null 2>&1"
            val result = if (engine == AswEngine.WINE) linux.runCommand(command, 180_000)
                else ubuntu.runCommand(command, 180_000)
            if (!result.success) return null
            val png = temp.listFiles { file -> file.isFile && file.extension.equals("png", true) }
                ?.maxByOrNull { file ->
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, options)
                    options.outWidth.toLong() * options.outHeight
                } ?: return null
            BitmapFactory.decodeFile(png.absolutePath)
        } finally {
            temp.deleteRecursively()
        }
    }

    /** Windows PE 可选头 Subsystem：2 = GUI，3 = 控制台。 */
    private fun isGuiExecutable(file: File): Boolean = peHeader(file)?.gui == true

    private fun shortcutTargets(): Set<File> {
        val prefix = File(root, "prefix")
        val targets = mutableSetOf<File>()
        listOf(File(prefix, "system.reg"), File(prefix, "user.reg")).forEach { reg ->
            runCatching { reg.readLines() }.getOrDefault(emptyList()).forEach { line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("\"DisplayIcon\"")) return@forEach
                val value = trimmed.substringAfter('=').trim().trim('"').substringBefore(',').trim()
                prefixFile(value)?.let { targets.add(it) }
            }
        }
        listOf(
            File(prefix, "drive_c/users"),
            File(prefix, "drive_c/ProgramData/Microsoft/Windows/Start Menu/Programs"),
        ).forEach { base ->
            if (!base.isDirectory) return@forEach
            base.walkTopDown().maxDepth(10)
                .filter { it.isFile && it.extension.equals("lnk", true) }
                .forEach { link ->
                    val bytes = runCatching { link.readBytes() }.getOrNull() ?: return@forEach
                    executablePaths(bytes).forEach { path -> prefixFile(path)?.let { targets.add(it) } }
                }
        }
        return targets
    }

    /** Windows 路径只接受 C 盘，转成 drive_c 下用正斜杠的相对路径（Android 的 File 不认反斜杠）。 */
    private fun prefixFile(path: String): File? {
        val windows = path.replace("\\\\", "\\").replace('/', '\\')
        val index = windows.indexOf(":\\")
        if (index < 1 || !windows[index - 1].equals('C', true)) return null
        val relative = windows.substring(index + 2).replace('\\', '/')
        val file = File(File(root, "prefix/drive_c"), relative)
        return runCatching { file.canonicalFile }.getOrNull()?.takeIf { it.isFile }
    }

    /** .lnk 的 LinkInfo 把目录与文件名拆成两个相邻字符串，这里连同 UTF-16 形式一起还原。 */
    private fun executablePaths(bytes: ByteArray): List<String> {
        val runs = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.length >= 2) runs.add(current.toString())
            current.setLength(0)
        }
        bytes.forEach { byte ->
            val c = byte.toInt() and 0xFF
            if (c in 32..126) current.append(c.toChar()) else flush()
        }
        flush()
        var i = 0
        while (i + 3 < bytes.size) {
            val text = StringBuilder()
            var j = i
            while (j + 1 < bytes.size && bytes[j + 1].toInt() == 0 && (bytes[j].toInt() and 0xFF) in 32..126) {
                text.append((bytes[j].toInt() and 0xFF).toChar())
                j += 2
            }
            if (text.length >= 2) runs.add(text.toString())
            i = if (j > i) j else i + 1
        }
        return runs.mapIndexedNotNull { index, run ->
            when {
                !run.contains(":\\") || run.contains("\\windows\\", true) -> null
                run.endsWith(".exe", true) -> run
                run.endsWith("\\") && index + 1 < runs.size && runs[index + 1].endsWith(".exe", true) -> run + runs[index + 1]
                else -> null
            }
        }.distinct()
    }

    fun launch(path: String, callback: (AswSession?, String?) -> Unit) {
        val engine = selectedEngine()
        Thread({
            var reserved: Int? = null
            var engineCounted = false
            var sessionFiles = emptyList<File>()
            val result = runCatching {
                check(linux.isInstalled()) { "请先安装 Wine 运行环境" }
                when (engine) {
                    AswEngine.WINE -> check(linux.runCommand("command -v wine >/dev/null && command -v Xvnc >/dev/null", 10_000).success) { "请先安装 Wine 运行环境" }
                    AswEngine.HANGOVER -> check(ubuntu.runCommand("command -v wine >/dev/null && command -v Xtigervnc >/dev/null", 10_000, user = true).success) { "请先安装 Hangover 运行环境" }
                    AswEngine.PROTON -> check(ubuntu.protonVerified()) { "Proton 尚未通过实际启动验证，请先安装并验证运行环境" }
                }
                val source = if (path.startsWith("/asw/")) File(root, path.removePrefix("/asw/")) else File(path)
                require(source.isFile) { "文件不存在：$path" }
                require(source.extension.equals("exe", true) || source.extension.equals("msi", true)) { "请选择 EXE 或 MSI 文件" }
                val pcl2 = isPcl2Launch(path)
                if (pcl2 && !dotnetReadyFor(engine)) {
                    val install = installDotnet48(engine)
                    check(install.success) { "PCL2 需要 .NET Framework 4.8 WPF，自动安装失败：${install.output}" }
                }
                synchronized(displayLock) {
                    check(!prefixInstallInProgress) { "共享 prefix 正在安装 .NET，请等待安装完成" }
                    check(activeEngines.keys.all { it == engine }) {
                        "共享 prefix 正被另一运行环境使用，请先关闭已打开的 Windows 应用"
                    }
                    activeEngines[engine] = (activeEngines[engine] ?: 0) + 1
                }
                engineCounted = true
                if (engine == AswEngine.PROTON) ubuntu.prepareProtonPrefix("/asw/prefix")
                val target = if (source.canonicalPath.startsWith(root.canonicalPath + File.separator)) source else {
                    File(root, "installers/${source.name}").also { file -> file.parentFile?.mkdirs(); source.copyTo(file, overwrite = true) }
                }
                val guest = "/asw/" + target.relativeTo(root).invariantSeparatorsPath
                val display = synchronized(displayLock) {
                    (20..999).firstOrNull { number ->
                        number !in reservedDisplays && runCatching { ServerSocket(5900 + number).use { } }.isSuccess &&
                            !File(appContext.cacheDir, ".X$number-lock").exists()
                    }?.also { reservedDisplays.add(it) }
                } ?: error("没有可用的显示端口")
                reserved = display
                val sessionDir = File(root, "sessions").apply { mkdirs() }
                val sessionId = "$display-${java.util.UUID.randomUUID()}"
                val (password, auth) = createVncAuth(sessionId)
                val quoted = "'" + guest.replace("'", "'\\''") + "'"
                val msi = target.extension.equals("msi", true)
                val guestProgram = if (msi) "msiexec /i $quoted" else quoted
                // 后台启动放进子 shell 并显式 exec：$! / winePid 就是真正的 wine 或 msiexec 进程，不是 shell 包装进程。
                val launchCommand = when {
                    engine == AswEngine.PROTON ->
                        "( DISPLAY=:$display WINEPREFIX=/asw/prefix ${AswUbuntuRuntime.ProtonEnv} exec ${AswUbuntuRuntime.ProtonWine} $guestProgram )"
                    pcl2 && engine == AswEngine.HANGOVER ->
                        "( DISPLAY=:$display WINEPREFIX=/asw/prefix HODLL=libwow64fex.dll exec wine $guestProgram )"
                    else -> "( DISPLAY=:$display WINEPREFIX=/asw/prefix exec wine $guestProgram )"
                }
                /*
                 * PCL2 的 Application.xaml 固定请求 "Microsoft YaHei UI"。在 Ubuntu 引擎的官方 PCL2
                 * 且 Android CJK 字体可读时，用现有 prefix 内的 symlink 与 Wine Replacements 补齐；
                 * 已有用户别名或非本次创建的文件不覆盖，也不重新写 symlink。
                 */
                val pcl2FontPrep = if (pcl2 && engine != AswEngine.WINE)
                    "f=/usr/local/share/fonts/neko-android/NotoSansCJK-Regular.ttc; " +
                        "if [ -r \"\$f\" ]; then " +
                        "wf=/asw/prefix/drive_c/windows/Fonts; [ -d \"\$wf\" ] || wf=/asw/prefix/drive_c/windows/fonts; " +
                        "mkdir -p \"\$wf\"; " +
                        "if [ ! -e \"\$wf/neko-cjk.ttc\" ] && [ ! -L \"\$wf/neko-cjk.ttc\" ]; then " +
                        "ln -s \"\$f\" \"\$wf/neko-cjk.ttc\" 2>/dev/null || true; fi; " +
                        "if [ -e \"\$wf/neko-cjk.ttc\" ] || [ -L \"\$wf/neko-cjk.ttc\" ]; then " +
                        "WINEPREFIX=/asw/prefix wine reg query 'HKLM\\Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts' /v 'Noto Sans CJK SC (TrueType)' >/dev/null 2>&1 || " +
                        "WINEPREFIX=/asw/prefix wine reg add 'HKLM\\Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts' /v 'Noto Sans CJK SC (TrueType)' /t REG_SZ /d 'neko-cjk.ttc' /f >/dev/null 2>&1 || true; " +
                        "WINEPREFIX=/asw/prefix wine reg query 'HKCU\\Software\\Wine\\Fonts\\Replacements' /v 'Microsoft YaHei UI' >/dev/null 2>&1 || " +
                        "WINEPREFIX=/asw/prefix wine reg add 'HKCU\\Software\\Wine\\Fonts\\Replacements' /v 'Microsoft YaHei UI' /t REG_SZ /d 'Noto Sans CJK SC' /f >/dev/null 2>&1 || true; " +
                        "fi; fi; "
                else ""
                val server = if (engine == AswEngine.WINE) "Xvnc" else "Xtigervnc"
                val shellPid = File(sessionDir, "session-$sessionId.pid")
                val vncPid = File(sessionDir, "vnc-$sessionId.pid")
                val winePid = File(sessionDir, "wine-$sessionId.pid")
                val logFile = File(sessionDir, "wine-$sessionId.log")
                val guestShellPid = "/asw/sessions/${shellPid.name}"
                val guestVncPid = "/asw/sessions/${vncPid.name}"
                val guestWinePid = "/asw/sessions/${winePid.name}"
                val guestAuth = "/asw/sessions/${auth.name}"
                sessionFiles = listOf(auth, shellPid, vncPid, winePid)
                /*
                 * Wine 官方 FAQ（How do I avoid the Mono/Gecko install dialogs?）：
                 * 新建 prefix 时用 WINEDLLOVERRIDES="mscoree,mshtml=" 跑 wineboot 可跳过可选组件安装窗。
                 * 只在共享 prefix 首次创建或引擎/wine 版本变化时执行；应用本身仍按默认组件行为启动，旧 prefix 不清空。
                 * 状态文件记录实际引擎+wine 版本，wineboot 成功才写入；失败保留日志，下次启动重试。
                 * 换引擎会重跑预热并清掉 Material3 注册表标记，避免前一引擎的系统颜色残留。
                 */
                // GE-Proton 自带 Wine 直接在本机 Ubuntu 桌面运行（无 umu/Steam/pressure-vessel）：
                // 所有 wine 子命令（wineboot/regedit/msiexec/图形应用）都走这同一个函数。
                val wineShim = if (engine == AswEngine.PROTON)
                    "wine() { WINEPREFIX=/asw/prefix ${AswUbuntuRuntime.ProtonEnv} ${AswUbuntuRuntime.ProtonWine} \"\$@\"; }; "
                else ""
                val preinit =
                    "state=/asw/prefix/.asw-wineboot; cur='${engine.name}:'\$(wine --version 2>/dev/null | tr -d ' \\r\\t'); " +
                        "if [ \"\$(cat \"\$state\" 2>/dev/null)\" != \"\$cur\" ]; then " +
                        "WINEPREFIX=/asw/prefix WINEDLLOVERRIDES='mscoree,mshtml=' wine wineboot -u > /asw/sessions/wineboot-$sessionId.log 2>&1; " +
                        "if [ \$? -eq 0 ]; then printf '%s' \"\$cur\" > \"\$state\"; rm -f /asw/prefix/.asw-material-theme; fi; fi; "
                val themeLog = File(sessionDir, "theme-$sessionId.log")
                val guestThemeLog = "/asw/sessions/${themeLog.name}"
                val theme = runCatching { AswMaterialTheme.prepare(appContext, root) }.getOrElse { error ->
                    runCatching { themeLog.appendText("[asw] Material3 主题准备失败：${error.message}\n") }
                    ""
                }
                val themeApply = if (theme.isBlank()) "" else
                    "if ( $theme ) > '$guestThemeLog' 2>&1; then :; " +
                        "else echo '[asw] Material3 主题应用失败' >> '$guestThemeLog'; fi; "
                // 预热失败但共享 prefix 已有 system.reg 时仍尝试套主题；只有确实没有可用 prefix 才跳过。
                val themeStep = if (themeApply.isBlank()) "" else
                    "if [ -f /asw/prefix/.asw-wineboot ] || [ -f /asw/prefix/system.reg ]; then $themeApply fi; "
                val rootColor = runCatching {
                    String.format(Locale.US, "#%06X", 0xFFFFFF and Material3Tokens.Surface)
                }.getOrNull()
                val rootBackground = if (rootColor != null)
                    "command -v xsetroot >/dev/null 2>&1 && xsetroot -solid '$rootColor' >/dev/null 2>&1; "
                else ""
                /*
                 * dlls/ntdll/unix/server.c init_server_dir：Wine 用 prefix 的 st_dev-st_ino 与当前 uid
                 * 定位 $TMPDIR/.wine-<uid>/server-<dev hex>-<ino hex>，并要求该目录 0700、无 group/other 位。
                 * 目录若被其它工具以 0755/0777 建出，Wine 会直接报 “must not be accessible by other users” 退出。
                 * 只修正本 prefix 对应的这一份目录，不触碰其它 prefix 与共享数据。
                 */
                val wineSocket = "mkdir -p /asw/prefix; ${AswUbuntuRuntime.WineSocketFix}fixwinesock /asw/prefix; "
                runCatching {
                    val rc = File(root, "openbox/home/openbox/rc.xml")
                    rc.parentFile?.mkdirs()
                    if (!rc.isFile || rc.readText() != OPENBOX_RC) rc.writeText(OPENBOX_RC)
                }
                // 每个 Xvnc 会话自带 Openbox：普通窗口最大化填满并跟随 RandR，对话框保持自然尺寸；
                // 缺 openbox 的旧运行环境直接跳过，不影响已有程序启动。Xvnc 退出后 X 连接断开，openbox 随之结束。
                val windowManager =
                    "if command -v openbox >/dev/null 2>&1; then " +
                        "XDG_CONFIG_HOME=/asw/openbox/home openbox --sm-disable > /asw/sessions/openbox-$sessionId.log 2>&1 & ob=\$!; sleep 1; fi; "
                val script = "$server :$display -geometry 1024x768 -depth 24 -localhost -nolisten tcp -SecurityTypes VncAuth -rfbauth $guestAuth > /asw/sessions/vnc-$sessionId.log 2>&1 & " +
                    "xp=\$!; echo \$xp > '$guestVncPid'; echo \$\$ > '$guestShellPid'; " +
                    "trap \"kill \$xp 2>/dev/null; rm -f '$guestVncPid' '$guestWinePid' '$guestShellPid' '$guestAuth'\" EXIT; " +
                    "sleep 2; export DISPLAY=:$display; $windowManager$wineSocket$rootBackground$wineShim$preinit$themeStep" +
                    "$pcl2FontPrep$launchCommand & wp=\$!; echo \$wp > '$guestWinePid'; wait \$wp; result=\$?; " +
                    "[ -n \"\$ob\" ] && kill \$ob 2>/dev/null; kill \$xp 2>/dev/null; " +
                    "rm -f '$guestVncPid' '$guestWinePid' '$guestShellPid' '$guestAuth'; exit \$result"
                val proc = if (engine == AswEngine.WINE) linux.startCommand(script) else ubuntu.startCommand(script)
                val session = AswSession(
                    5900 + display, password, proc, sessionId, shellPid, vncPid, winePid, auth, guest,
                    logFile, target.nameWithoutExtension,
                )
                session.onExit { synchronized(displayLock) { reservedDisplays.remove(display); releaseEngine(engine) } }
                // 关闭时 pipe 会被另一端关闭，read 抛 InterruptedIOException；那是正常退出，不是应用崩溃。
                Thread({
                    try {
                        proc.inputStream.use { input -> logFile.outputStream().use { input.copyTo(it) } }
                    } catch (e: IOException) {
                        if (session.isClosing()) {
                            Log.i("AswRuntime", "ASW 日志流随会话关闭结束：$sessionId")
                        } else {
                            Log.w("AswRuntime", "ASW 日志流中断：${e.message}")
                            runCatching { logFile.appendText("\n[asw] 日志流中断：${e.message}\n") }
                        }
                    }
                }, "asw-log").apply { isDaemon = true; start() }
                session
            }
            if (result.isFailure) {
                reserved?.let { synchronized(displayLock) { reservedDisplays.remove(it) } }
                if (engineCounted) synchronized(displayLock) { releaseEngine(engine) }
                sessionFiles.forEach { runCatching { it.delete() } }
            }
            main.post { callback(result.getOrNull(), result.exceptionOrNull()?.message) }
        }, "asw-launch").start()
    }

    /** PCL2 官方入口：guest 路径或宿主文件路径都归一到同一 canonical 文件。 */
    private fun isPcl2Launch(path: String): Boolean {
        val host = File(root, Pcl2GuestPath.removePrefix("/asw/"))
        val candidate = if (path.startsWith("/asw/")) File(root, path.removePrefix("/asw/")) else File(path)
        return runCatching { candidate.canonicalFile == host.canonicalFile }.getOrDefault(false)
    }
}
