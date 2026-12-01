package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Agent-facing ASW controls: real runtime installation, real prefix status, and the official
 * portable PCL2 import.
 *
 * Callbacks run on the Android main thread because both desktop registration and opening the
 * Wine window touch views. [execute] itself blocks on the caller's worker thread until the
 * installer or launch pipeline returns a real result; it must not be called from the main thread.
 */
class AgentAswTools(
    private val runtime: AswRuntime,
    /** Adds/returns the desktop item for an imported EXE. Must run on the main thread. */
    private val register: (AswApp) -> Boolean,
    /** Opens the already-created Wine session and reports whether the window host accepted it. */
    private val open: (AswSession) -> Boolean,
) {
    companion object {
        const val Pcl2Entry = "Plain Craft Launcher 2.exe"
        const val Pcl2Archive = "pcl2-latest.zip"

        /**
         * Original author Hex-Dragon/PCL2 redirects to Meloong-Git/PCL. GitHub Contents API lists
         * this blob as the actual portable package; the latest Release only contains a note.
         */
        const val Pcl2Url =
            "https://raw.githubusercontent.com/Meloong-Git/PCL/main/%E6%9C%80%E6%96%B0%E6%AD%A3%E5%BC%8F%E7%89%88.zip"

        /**
         * Same repository and file through the GitHub Contents API. Some devices time out on
         * raw.githubusercontent.com; the API returns the ZIP bytes when asked for the raw media
         * type (and answers range requests with 206).
         */
        const val Pcl2ApiUrl =
            "https://api.github.com/repos/Meloong-Git/PCL/contents/%E6%9C%80%E6%96%B0%E6%AD%A3%E5%BC%8F%E7%89%88.zip"

        private const val Pcl2ApiAccept = "application/vnd.github.raw+json"

        private data class Pcl2Source(val label: String, val url: String, val accept: String?)

        private val Pcl2Sources = listOf(
            Pcl2Source("raw.githubusercontent.com", Pcl2Url, null),
            Pcl2Source("api.github.com Contents", Pcl2ApiUrl, Pcl2ApiAccept),
        )

        private const val InstallTimeoutMinutes = 60L
        private const val LaunchTimeoutSeconds = 180L
        private const val WindowProbeSeconds = 90L
    }

    private val main = Handler(Looper.getMainLooper())
    private val pcl2File = File(runtime.sharedRoot(), AswRuntime.Pcl2GuestPath.removePrefix("/asw/"))
    private val pcl2GuestPath = AswRuntime.Pcl2GuestPath

    fun execute(operation: String): ShellCommandResult {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return ShellCommandResult(false, "Agent ASW 工具必须在后台线程执行：安装与启动会等待真实进程结束。", 2)
        }
        val parts = ShellCommandBus.splitArgs(operation.trim())
        return when (parts.firstOrNull()?.lowercase().orEmpty()) {
            "", "help" -> ShellCommandResult(true, helpText())
            "install", "setup", "asw_install", "asw-install" -> install()
            "status", "info", "asw_status", "asw-status" -> status()
            "asw_install_pcl2", "asw-install-pcl2" -> pcl2(listOf("install"))
            "asw_install_dotnet", "asw-install-dotnet" -> pcl2(listOf("dotnet"))
            "open_pcl2", "open-pcl2" -> pcl2(listOf("open"))
            "pcl2" -> pcl2(parts.drop(1))
            else -> ShellCommandResult(false, "未知 ASW 操作：${parts.first()}\n\n${helpText()}", 2)
        }
    }

    @Synchronized
    private fun install(): ShellCommandResult {
        if (runtime.isRuntimeReady()) {
            return ShellCommandResult(true, "ASW 运行环境已就绪，无需重复安装。\n${runtime.statusReport()}")
        }
        val latch = CountDownLatch(1)
        var installed: ShellCommandResult? = null
        runtime.installRuntime { result ->
            installed = result
            latch.countDown()
        }
        if (!latch.await(InstallTimeoutMinutes, TimeUnit.MINUTES)) {
            return ShellCommandResult(false, "安装超过 ${InstallTimeoutMinutes} 分钟仍未返回；安装进程可能仍在继续，请稍后用 status 查询。", 4)
        }
        val result = installed ?: return ShellCommandResult(false, "安装器未返回结果。", 1)
        if (!result.success) return result
        val status = runtime.statusReport()
        val ready = runtime.isRuntimeReady()
        return ShellCommandResult(
            ready,
            "${result.output.trimEnd()}\n\n$status",
            if (ready) 0 else 1,
        )
    }

    private fun status(): ShellCommandResult {
        val ready = runtime.isRuntimeReady()
        val text = buildString {
            appendLine(runtime.statusReport())
            if (pcl2File.isFile && runtime.peHeader(pcl2File)?.gui == true) {
                appendLine()
                append(pcl2StatusText())
            }
        }
        return ShellCommandResult(ready, text)
    }

    private fun pcl2(args: List<String>): ShellCommandResult = when (args.firstOrNull()?.lowercase().orEmpty()) {
        "", "install", "import" -> importPcl2(force = false)
        "update", "reinstall" -> importPcl2(force = true)
        "status", "info" -> ShellCommandResult(true, pcl2StatusText())
        "open", "launch", "start" -> openPcl2()
        "dotnet", "net48", "install-dotnet" -> runtime.installDotnet48()
        else -> ShellCommandResult(false, "用法：pcl2 [install|update|status|open]\n\n${helpText()}", 2)
    }

    /**
     * Downloads the author-published portable zip, extracts only the GUI EXE, then reports the real
     * PE/.NET facts and the desktop registration result. Repeating it is safe: the completed archive
     * and a valid installed EXE are reused unless `update` asks for a fresh copy.
     *
     * The raw GitHub URL is tried first. A transfer failure, or a payload that does not yield the
     * GUI EXE, falls through to the Contents API for the same file so the unusable download is not
     * kept as the archive.
     */
    @Synchronized
    private fun importPcl2(force: Boolean): ShellCommandResult {
        if (!runtime.isRuntimeReady()) {
            return ShellCommandResult(
                false,
                "ASW 运行环境尚未就绪；先执行 install（真实下载并安装 Wine/VNC，可能需要较长时间）。\n${runtime.statusReport()}",
                3,
            )
        }
        val downloads = File(runtime.sharedRoot(), "downloads")
        val archive = File(downloads, Pcl2Archive)
        val installedBefore = pcl2File.isFile && runtime.peHeader(pcl2File)?.gui == true
        val failures = mutableListOf<String>()
        var target: File? = if (!force && (installedBefore || archive.isFile)) {
            if (installedBefore) pcl2File
            else runCatching { runtime.importZipEntry(archive, Pcl2Entry, pcl2File) }
                .getOrNull()
        } else null
        if (target == null) {
            val incoming = File(downloads, "$Pcl2Archive.incoming")
            for (source in Pcl2Sources) {
                val attempt = runCatching {
                    runtime.downloadFile(
                        url = source.url,
                        name = incoming.name,
                        directory = downloads,
                        overwrite = true,
                        accept = source.accept,
                    )
                }
                val downloaded = attempt.getOrNull()
                if (downloaded == null || !downloaded.isFile || downloaded.length() == 0L) {
                    failures += "${source.label}：${attempt.exceptionOrNull()?.message ?: "下载文件为空"}"
                    continue
                }
                val imported = runCatching { runtime.importZipEntry(downloaded, Pcl2Entry, pcl2File) }
                if (imported.isSuccess) {
                    target = imported.getOrThrow()
                    promoteArchive(downloaded, archive)
                    break
                }
                failures += "${source.label}：${imported.exceptionOrNull()?.message}"
            }
        }
        val importedTarget = target
            ?: return ShellCommandResult(false, "PCL2 下载失败：${failures.joinToString("；")}", 1)
        val header = runtime.peHeader(importedTarget)
            ?: return ShellCommandResult(false, "PCL2 导入后不是有效 PE：${importedTarget.absolutePath}", 1)
        val app = AswApp(importedTarget.nameWithoutExtension, pcl2GuestPath)
        val registered = onMain(false) { register(app) }
        val scanned = runCatching { runtime.installedApps().any { it.path == pcl2GuestPath } }.getOrDefault(false)
        val output = buildString {
            appendLine("PCL2 已导入：${importedTarget.absolutePath}")
            appendLine("PE：${header.machineName}，${if (header.gui) "GUI 子系统" else "非 GUI 子系统"}，${if (header.clr) "包含 CLR (.NET)" else "无 CLR"}")
            appendLine("共享 prefix：${runtime.prefixDir().absolutePath}")
            appendLine("应用扫描：${if (scanned) "已识别（复用 installedApps）" else "未识别"}")
            appendLine("桌面入口：${if (registered) "已注册（重复执行会复用同一项）" else "注册失败"}")
            appendLine(".NET：${dotnetSummary()}")
            appendLine("来源：Hex-Dragon/PCL2 → Meloong-Git/PCL 官方最新正式版.zip；开发者龙腾猫跃。")
            appendLine("分发：客户端直接下载，不随本应用内置或重分发 PCL。")
            append("启动：pcl2 open 会创建真实 Wine 会话；若立即退出会返回真实退出码与 Wine 日志，不伪造窗口成功。")
        }
        return ShellCommandResult(registered, output, if (registered) 0 else 1)
    }

    /** Publish a validated incoming archive over the previous cache. */
    private fun promoteArchive(incoming: File, archive: File) {
        if (incoming.renameTo(archive)) return
        archive.delete()
        if (!incoming.renameTo(archive)) incoming.delete()
    }

    /**
     * Starts PCL2 through the same shared-prefix launch pipeline as the GUI, opens the session
     * window on the main thread, and probes whether the process survives its first seconds.
     */
    @Synchronized
    private fun openPcl2(): ShellCommandResult {
        if (!runtime.isRuntimeReady()) {
            return ShellCommandResult(false, "ASW 运行环境尚未就绪；先执行 install。\n${runtime.statusReport()}", 3)
        }
        if (!pcl2File.isFile) {
            val imported = importPcl2(force = false)
            if (!imported.success) return imported
        }
        var dotnetReady = runtime.dotnet48WpfReady()
        val dotnetResult = if (dotnetReady) null else runtime.installDotnet48().also {
            dotnetReady = runtime.dotnet48WpfReady()
        }
        if (!dotnetReady) {
            return ShellCommandResult(
                false,
                buildString {
                    appendLine("PCL2 启动已取消：.NET Framework 4.8 / WPF 未就绪（NDP v4 Release 需 ≥ 528040 且 WPF 程序集存在）。")
                    dotnetResult?.let { appendLine("安装结果：${it.output}") }
                    append(".NET：${dotnetSummary()}")
                },
                1,
            )
        }
        val dotnetNote = if (dotnetResult == null) "已存在，跳过安装" else "已安装并通过 NDP v4/WPF 校验"
        val latch = CountDownLatch(1)
        var session: AswSession? = null
        var error: String? = null
        runtime.launch(pcl2GuestPath) { created, failure ->
            session = created
            error = failure
            latch.countDown()
        }
        if (!latch.await(LaunchTimeoutSeconds, TimeUnit.SECONDS)) {
            return ShellCommandResult(false, "PCL2 启动超时：${LaunchTimeoutSeconds}s 内未创建会话。", 4)
        }
        val created = session ?: return ShellCommandResult(
            false,
            "PCL2 启动失败：${error ?: "未知错误"}\n${runtime.statusReport()}",
            1,
        )
        val opened = onMain(false) { open(created) }
        if (!opened) {
            created.close()
            return ShellCommandResult(false, "PCL2 的 Wine 会话已创建，但桌面窗口未能打开（Activity 可能已结束）。", 1)
        }
        val exitLatch = CountDownLatch(1)
        var exitCode: Int? = null
        created.onExit { code ->
            exitCode = code
            exitLatch.countDown()
        }
        val deadline = System.currentTimeMillis() + WindowProbeSeconds * 1000
        var titles = emptyList<String>()
        var exited = false
        while (System.currentTimeMillis() < deadline) {
            if (exitLatch.await(1, TimeUnit.SECONDS)) {
                exited = true
                break
            }
            titles = runtime.windowTitles(created.displayNumber)
            if (titles.any { isPcl2WindowTitle(it) }) break
        }
        if (exited) {
            Thread.sleep(500)
            val log = created.logTail(30).ifBlank { "(Wine 未输出日志)" }
            return ShellCommandResult(
                false,
                buildString {
                    appendLine("PCL2 进程已退出（代码 ${exitCode ?: "未知"}），未能确认窗口运行。")
                    appendLine(".NET 安装：$dotnetNote")
                    appendLine(".NET：${dotnetSummary()}")
                    appendLine("Wine 日志（最后 30 行）：")
                    append(log)
                },
                1,
            )
        }
        val pcl2Windows = titles.filter { isPcl2WindowTitle(it) }
        if (pcl2Windows.isEmpty()) {
            return ShellCommandResult(
                false,
                buildString {
                    appendLine("PCL2 Wine 进程仍存活，但 ${WindowProbeSeconds}s 内未观测到 PCL2 的 X11 映射窗口。")
                    appendLine("当前 X11 窗口：${titles.joinToString(" | ").ifBlank { "无（xwininfo 不可用或窗口未映射）" }}")
                    appendLine(".NET 安装：$dotnetNote")
                    appendLine(".NET：${dotnetSummary()}")
                    appendLine("Wine 日志（最后 20 行）：")
                    append(created.logTail(20).ifBlank { "(Wine 未输出日志)" })
                },
                1,
            )
        }
        return ShellCommandResult(
            true,
            buildString {
                appendLine("PCL2 已通过 X11 实际映射窗口：${pcl2Windows.joinToString(" | ")}")
                appendLine("VNC 端口 ${created.port}；.NET 4.8/WPF：${if (dotnetReady) "已就绪" else "未就绪"}。")
                appendLine("请用 window list 或截图确认窗口内容。")
                appendLine(".NET 安装：$dotnetNote")
                append(".NET：${dotnetSummary()}")
            },
        )
    }

    private fun isPcl2WindowTitle(title: String): Boolean =
        title.contains("Plain Craft Launcher", true) ||
            title.contains("PCL", true) ||
            title.contains("我的世界", true)

    private fun pcl2StatusText(): String = buildString {
        appendLine("PCL2 文件：${if (pcl2File.isFile) pcl2File.absolutePath else "未导入"}")
        runtime.peHeader(pcl2File)?.let { header ->
            appendLine("PE：${header.machineName}，${if (header.gui) "GUI 子系统" else "非 GUI 子系统"}，${if (header.clr) "包含 CLR (.NET)" else "无 CLR"}")
        }
        val scanned = runCatching { runtime.installedApps().any { it.path == pcl2GuestPath } }.getOrDefault(false)
        appendLine("应用扫描：${if (scanned) "已识别" else "未识别"}")
        appendLine(".NET：${dotnetSummary()}")
        appendLine("来源：Hex-Dragon/PCL2 → Meloong-Git/PCL（开发者龙腾猫跃；官方 zip，客户端直接下载，不随本应用重分发）")
        append("说明：PCL2 是 .NET Framework 4.8 WPF 应用；Wine Mono 不实现 WPF，缺少原生 .NET 4.8 时窗口无法启动。")
    }

    private fun dotnetSummary(): String {
        val release = runtime.dotnetRelease()
        val mono = runtime.wineMonoPresent()
        val wpf = runtime.wpfFrameworkPresent()
        return buildString {
            append("NDP v4 Release=").append(release ?: "未检测到")
            append("；WPF 程序集=").append(if (wpf) "已安装" else "未检测到")
            append("；Wine Mono=").append(if (mono) "存在（不实现 WPF）" else "未检测到")
        }
    }

    private fun <T> onMain(fallback: T, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrDefault(fallback)
        val latch = CountDownLatch(1)
        var result = fallback
        main.post {
            result = runCatching(block).getOrDefault(fallback)
            latch.countDown()
        }
        return if (latch.await(15, TimeUnit.SECONDS)) result else fallback
    }

    private fun helpText(): String = """
        |Agent ASW 工具
        |  install              真实安装所选 ASW 运行环境并等待安装器结束
        |  status               输出 Wine/VNC/prefix/程序/.NET 的真实状态
        |  pcl2                 下载并导入官方便携版 PCL2，注册桌面入口
        |  pcl2 update          重新下载并覆盖导入最新便携包
        |  pcl2 status          查看已导入 PCL2 的 PE 与 .NET 状态
        |  pcl2 open            通过共享 prefix 创建真实 Wine 会话并打开窗口
        |  pcl2 dotnet          按 Winetricks 固定流程安装 .NET 4.0/4.8 并校验 WPF
        |说明：PCL2 为 .NET Framework 4.8 WPF；Wine Mono 不提供 WPF，缺少原生 .NET 4.8 时会真实报告启动失败。
    """.trimMargin()
}
