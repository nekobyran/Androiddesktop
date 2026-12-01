package io.github.androiddesktop

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Agent 运行环境编排：ASL → OpenCode → ASW → 可信 PCL2。
 *
 * OpenCode 的目标平台/包名/解包结构复用 anomalyco/opencode 官方安装脚本
 * （https://github.com/anomalyco/opencode/blob/dev/install）：Alpine 是 musl，
 * 下载 @opencode(-ai)/cli-linux-<arch>-musl，取 package/bin/opencode。
 * 下载在 Android 侧完成并写入容器可见的 /root/.cache/opencode，
 * 容器拿不到网络也能完成安装。
 *
 * 成功条件只认真实结果：ASL 等 verify，OpenCode 等 `opencode --version`，
 * ASW/PCL2 等 AgentAswTools 返回的 ShellCommandResult.success（控制器约定
 * success 即真 ready，禁止用输出文本猜状态）。取消的步骤不写已安装标记。
 */
class AgentRuntimeSetup(
    private val linux: LinuxEnvironment,
    private val runAsw: (String) -> ShellCommandResult,
) {
    companion object {
        val ALL_TARGETS = listOf("asl", "opencode", "asw", "pcl2")
        private val KNOWN_SCOPES = setOf("@opencode", "@opencode-ai")

        private val INSTALL_VERB_ZH = listOf(
            "安装", "装好", "装上", "部署", "配置", "搭建", "准备好", "弄好", "下载并安装", "获取", "装一下", "装个",
        )
        private val INSTALL_VERB_EN = Regex(
            """\b(install|installing|setup|set\s*up|deploy|configure|provision|download|prepare)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val OTHER_ACTION = Regex(
            """打开|启动|运行|执行|截图|点击|关闭|最小化|最大化|聚焦|列出|列表|查看|\b(open|launch|run|execute|screenshot|click|close|focus|list|show)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val ASL_HINT = Regex(
            """\basl\b|\balpine\b|linux\s*(环境|容器|子系统|runtime|container|environment|system)|\blinux\b""",
            RegexOption.IGNORE_CASE,
        )
        private val OPENCODE_HINT = Regex("""\bopencode\b|\bopen\s*-?\s*code\b""", RegexOption.IGNORE_CASE)
        private val ASW_HINT = Regex(
            """\basw\b|\bwine\b|\bhangover\b|\bproton\b|windows\s*(应用|程序|软件|app|apps|programs?)""",
            RegexOption.IGNORE_CASE,
        )
        private val PCL2_HINT = Regex(
            """\bpcl\s*-?\s*2\b|plain\s*craft\s*launcher|我的世界启动器|minecraft\s*launcher|\bmc\s*启动器""",
            RegexOption.IGNORE_CASE,
        )

        /** 命中安装意图返回规范化目标；依赖由 [install] 补齐。 */
        fun detectInstallTargets(message: String): List<String>? {
            val text = message.trim()
            if (text.isEmpty()) return null
            val hasInstallVerb = INSTALL_VERB_ZH.any { text.contains(it) } || INSTALL_VERB_EN.containsMatchIn(text)
            if (!hasInstallVerb) {
                // “在桌面创建 PCL2 应用”这类没有 install 动词、但明确要新增桌面应用的请求。
                val desktopCreate = PCL2_HINT.containsMatchIn(text) &&
                    Regex("""桌面|desktop|快捷方式|shortcut|应用|\bapp\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(text) &&
                    !Regex("""打开|启动|运行|\b(open|launch|start)\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(text)
                if (!desktopCreate) return null
            }
            val targets = buildList {
                if (ASL_HINT.containsMatchIn(text)) add("asl")
                if (OPENCODE_HINT.containsMatchIn(text)) add("opencode")
                if (ASW_HINT.containsMatchIn(text)) add("asw")
                if (PCL2_HINT.containsMatchIn(text)) add("pcl2")
            }
            if (targets.isEmpty()) return null
            return ALL_TARGETS.filter { it in targets }
        }

        /** 纯安装请求：在线模式也可以直接执行确定操作。 */
        fun isPureInstallRequest(message: String): Boolean = !OTHER_ACTION.containsMatchIn(message)
    }

    private val running = AtomicBoolean(false)

    @Volatile
    private var cancelRequested = false

    private class InstallCancelled : RuntimeException()

    fun cancel() {
        cancelRequested = true
    }

    private fun checkCancel(cancel: () -> Boolean) {
        if (cancelRequested || cancel() || Thread.currentThread().isInterrupted) throw InstallCancelled()
    }

    /** 按依赖顺序安装；进度和结果都通过 [emit] 实时回传。 */
    fun install(
        targets: List<String>,
        emit: (String) -> Unit = {},
        cancel: () -> Boolean = { false },
    ): ShellCommandResult {
        if (!running.compareAndSet(false, true)) {
            return ShellCommandResult(false, "已有安装任务在运行；可先执行 agent cancel。", 9)
        }
        cancelRequested = false
        val requested = targets.map { it.lowercase() }.filter { it in ALL_TARGETS }.distinct()
        val effective = if (requested.isEmpty()) ALL_TARGETS else requested
        val plan = ALL_TARGETS.filter { target ->
            target in effective ||
                (target == "asl" && effective.any { it != "asl" }) ||
                (target == "asw" && "pcl2" in effective)
        }
        val report = StringBuilder("hegimi 安装结果\n")
        var ok = true
        try {
            for (target in plan) {
                checkCancel(cancel)
                val label = label(target)
                emit("$label：开始")
                val result = try {
                    execute(target, emit, cancel)
                } catch (e: InstallCancelled) {
                    throw e
                } catch (e: InterruptedException) {
                    throw InstallCancelled()
                } catch (e: Exception) {
                    ShellCommandResult(false, e.message ?: "安装失败", 1)
                }
                report.appendLine("${if (result.success) "[成功]" else "[失败]"} $label")
                result.output.trim().lines().take(10).forEach { report.appendLine("    $it") }
                emit("$label：${if (result.success) "成功" else "失败"} · ${firstLine(result.output)}")
                if (!result.success) {
                    ok = false
                    if (target == "asl") {
                        report.appendLine("ASL 失败，其余目标未执行。")
                        break
                    }
                }
                // ASW 控制器的中断可能吞掉 InterruptedException；这一轮结束后再确认取消。
                if (target != plan.last()) checkCancel(cancel)
            }
            if (ok) report.appendLine("全部目标已通过真实校验。")
            return ShellCommandResult(ok, report.toString(), if (ok) 0 else 1)
        } catch (e: InstallCancelled) {
            report.appendLine("已取消：未完成的目标不会被标记为已安装。")
            return ShellCommandResult(false, report.toString(), 130)
        } finally {
            running.set(false)
        }
    }

    private fun execute(target: String, emit: (String) -> Unit, cancel: () -> Boolean): ShellCommandResult =
        when (target) {
            "asl" -> ensureAsl(emit, cancel)
            "opencode" -> installOpenCode(emit, cancel)
            "asw" -> {
                emit("ASW：安装/校验中，等待控制器真实结果")
                runAsw("asw_install")
            }
            else -> {
                emit("PCL2：幂等导入并创建桌面入口")
                runAsw("asw_install_pcl2")
            }
        }

    private fun label(target: String): String = when (target) {
        "asl" -> "ASL Linux 环境"
        "opencode" -> "OpenCode"
        "asw" -> "ASW Windows 兼容层"
        else -> "可信 PCL2"
    }

    /** ASL 使用 LinuxEnvironment 的共享安装任务，阻塞等待真实 verify。 */
    private fun ensureAsl(emit: (String) -> Unit, cancel: () -> Boolean): ShellCommandResult {
        val state = linux.setupState
        val finished = state.result
        if (linux.isInstalled() && finished?.success == true) return finished
        if (!linux.hasBundledEnvironment() && !linux.isInstalled()) {
            return ShellCommandResult(false, "当前 ABI 未随包 Alpine 环境，无法离线安装 ASL。", 3)
        }
        linux.startBundledSetup()
        return linux.awaitSetupResult(15L * 60_000L, cancel, emit)
            ?: ShellCommandResult(false, "ASL 安装任务未启动。", 3)
    }

    private fun installOpenCode(emit: (String) -> Unit, cancel: () -> Boolean): ShellCommandResult {
        // 验收重跑时已安装且 opencode --version 通过就直接短路，不重复下载 100MB+。
        val existing = openCodeStatus()
        if (existing.success) {
            return ShellCommandResult(true, "${existing.output} 跳过重复安装。")
        }
        val arch = when {
            android.os.Process.is64Bit() &&
                android.os.Build.SUPPORTED_64_BIT_ABIS.firstOrNull()?.startsWith("arm64") == true -> "arm64"
            android.os.Process.is64Bit() &&
                android.os.Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "x86_64" -> "x64"
            else -> return ShellCommandResult(false, "OpenCode 官方 CLI 仅提供 64 位 arm64 / x86_64 构建。", 3)
        }
        if (!linux.isInstalled()) {
            val asl = ensureAsl(emit, cancel)
            if (!asl.success) return ShellCommandResult(false, "依赖 ASL 失败：${firstLine(asl.output)}", 3)
        }
        // 官方脚本在 x64 上探测 AVX2，缺失时用 baseline 构建。
        val baseline = arch == "x64" && !linux.runCommand("grep -qwi avx2 /proc/cpuinfo", 15_000).success
        val target = if (baseline) "linux-x64-baseline-musl" else "linux-$arch-musl"
        emit("OpenCode：解析 $target 最新版本")
        val (version, url) = resolvePackage(target)
            ?: return ShellCommandResult(false, "无法获取 OpenCode 安装包（网络不可用或版本源异常）。", 4)
        checkCancel(cancel)

        val cache = File(linux.homeDir(), ".cache/opencode").apply { mkdirs() }
        val archive = File(cache, "cli-$target-$version.tgz")
        if (!(archive.isFile && archive.length() > 0)) {
            emit("OpenCode：下载 $version（$target）")
            download(url, archive, emit, cancel)
        }
        checkCancel(cancel)

        emit("OpenCode：解包到 /root/.opencode/bin")
        val install = linux.runCommand(
            "mkdir -p /root/.opencode/bin /root/.opencode/staging && " +
                "rm -rf /root/.opencode/staging/package && " +
                "tar -xzf '/root/.cache/opencode/${archive.name}' -C /root/.opencode/staging && " +
                "test -f /root/.opencode/staging/package/bin/opencode && " +
                "cp /root/.opencode/staging/package/bin/opencode /root/.opencode/bin/opencode.new && " +
                "chmod 755 /root/.opencode/bin/opencode.new && " +
                "mv /root/.opencode/bin/opencode.new /root/.opencode/bin/opencode && " +
                "ln -sf /root/.opencode/bin/opencode /usr/local/bin/opencode && " +
                "rm -rf /root/.opencode/staging",
            180_000,
        )
        if (!install.success) return ShellCommandResult(false, "OpenCode 解包失败：${install.output.takeLast(400)}", 5)
        checkCancel(cancel)

        // 实测 2.3.0 musl 构建 NEEDED libstdc++.so.6（Alpine 基础包不含），先补依赖再验证。
        emit("OpenCode：检查 musl 运行时依赖 libstdc++")
        val deps = linux.runCommand(
            "if [ -e /usr/lib/libstdc++.so.6 ]; then echo 'libstdc++ 已存在'; " +
                "else apk add --no-cache libstdc++ && echo 'libstdc++ 已安装'; fi",
            600_000,
        )
        if (!deps.success) {
            return ShellCommandResult(false, "OpenCode 依赖 libstdc++ 安装失败（需要设备联网）：${deps.output.takeLast(400)}", 5)
        }
        checkCancel(cancel)

        emit("OpenCode：执行 opencode --version 校验")
        val verify = linux.runCommand("opencode --version", 120_000)
        val printed = Regex("""\d+\.\d+(?:\.\d+)?""").find(verify.output)?.value
        if (!verify.success || printed == null) {
            return ShellCommandResult(
                false,
                "opencode --version 校验失败：${verify.output.ifBlank { "exit ${verify.exitCode}" }}",
                6,
            )
        }
        runCatching { archive.delete() }
        return ShellCommandResult(
            true,
            "OpenCode $printed 已安装（$target），opencode --version 通过。TUI：在 ASL 交互终端直接运行 opencode。",
        )
    }

    /** 官方 install 的版本源 + npm 版本元数据里的 dist.tarball，避免手工拼 URL。 */
    private fun resolvePackage(target: String): Pair<String, String>? {
        val feed = runCatching {
            JSONObject(httpText("https://opencode.ai/update/api/latest/cli/npm", 15_000))
        }.getOrNull()
        val declared = feed?.optJSONObject("metadata")?.optString("package").orEmpty().substringBefore('/')
        val feedVersion = feed?.optString("version").orEmpty()
        if (isSafeVersion(feedVersion)) {
            val scopes = listOfNotNull(declared.takeIf { it in KNOWN_SCOPES }, "@opencode", "@opencode-ai").distinct()
            for (scope in scopes) {
                val tarball = versionTarball(scope, target, feedVersion) ?: continue
                return feedVersion to tarball
            }
        }
        // feed 不稳定时的实际可用兜底：registry latest，只接受 npm 官方 tarball 与安全版本号。
        for (scope in listOf("@opencode", "@opencode-ai")) {
            val body = runCatching {
                httpText("https://registry.npmjs.org/$scope%2Fcli-$target/latest", 20_000)
            }.getOrNull() ?: continue
            val info = runCatching { JSONObject(body) }.getOrNull() ?: continue
            val version = info.optString("version")
            val tarball = info.optJSONObject("dist")?.optString("tarball").orEmpty()
            if (isSafeVersion(version) && isOfficialTarball(tarball)) return version to tarball
        }
        return null
    }

    private fun versionTarball(scope: String, target: String, version: String): String? {
        val body = runCatching {
            httpText("https://registry.npmjs.org/$scope%2Fcli-$target/$version", 20_000)
        }.getOrNull() ?: return null
        val tarball = runCatching { JSONObject(body).optJSONObject("dist")?.optString("tarball") }
            .getOrNull().orEmpty()
        return tarball.takeIf { isOfficialTarball(it) }
    }

    private fun isOfficialTarball(url: String): Boolean = url.startsWith("https://registry.npmjs.org/")

    private fun isSafeVersion(version: String): Boolean =
        version.isNotBlank() && !version.contains("..") &&
            Regex("""^[0-9A-Za-z][0-9A-Za-z.+-]*$""").matches(version)

    private fun httpText(url: String, timeoutMs: Int): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            check(code in 200..299) { "HTTP $code" }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun download(url: String, target: File, emit: (String) -> Unit, cancel: () -> Boolean) {
        val temporary = File(target.parentFile, target.name + ".part")
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "NekoAgent/1.0")
            val code = connection.responseCode
            check(code in 200..299) { "下载失败 HTTP $code：$url" }
            val total = connection.contentLengthLong
            var copied = 0L
            var lastPercent = -10
            connection.inputStream.use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelRequested || cancel() || Thread.currentThread().isInterrupted) throw InstallCancelled()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0) {
                            val percent = (copied * 100 / total).toInt()
                            if (percent >= lastPercent + 10) {
                                lastPercent = percent
                                emit("OpenCode：下载 $percent%（${copied / 1048576}/${total / 1048576} MB）")
                            }
                        }
                    }
                }
            }
            check(total < 0 || copied == total) { "下载不完整（$copied / $total 字节）" }
            check(temporary.renameTo(target)) { "无法保存下载文件：${target.absolutePath}" }
        } finally {
            connection.disconnect()
            if (temporary.exists() && !target.isFile) temporary.delete()
        }
    }

    fun openCodeStatus(): ShellCommandResult {
        if (!File(linux.homeDir(), ".opencode/bin/opencode").isFile) {
            return ShellCommandResult(false, "OpenCode 未安装。执行 agent install opencode。", 1)
        }
        if (!linux.isInstalled()) return ShellCommandResult(false, "OpenCode 存在，但 ASL 未安装。", 3)
        val verify = linux.runCommand("opencode --version", 30_000)
        val printed = Regex("""\d+\.\d+(?:\.\d+)?""").find(verify.output)?.value
        return if (verify.success && printed != null) {
            ShellCommandResult(true, "OpenCode 已安装：$printed")
        } else {
            ShellCommandResult(false, "opencode --version 失败：${verify.output.ifBlank { "exit ${verify.exitCode}" }}", verify.exitCode)
        }
    }

    fun openCodeVerify(): ShellCommandResult = openCodeStatus()

    /**
     * 聚合状态：ASL/ASW 只看真实 success，不从输出文本推断。
     * PCL2 的只读状态只作信息展示（控制器 status 恒为 true），不参与整体成功判定；
     * 安装结果以幂等 asw_install_pcl2 的 success 为准。
     */
    fun status(): ShellCommandResult {
        val asl = linux.isInstalled()
        val openCode = openCodeStatus()
        val asw = runCatching { runAsw("asw_status") }
            .getOrElse { ShellCommandResult(false, "ASW 控制器不可用：${it.message}", 3) }
        val pcl2 = runCatching { runAsw("asw_pcl2_status") }
            .getOrElse { ShellCommandResult(false, "PCL2 状态不可用：${it.message}", 3) }
        val text = buildString {
            appendLine("hegimi 环境状态")
            appendLine("ASL：${if (asl) "已安装" else "未安装"}")
            appendLine("OpenCode：${firstLine(openCode.output)}")
            appendLine("ASW：${firstLine(asw.output).ifBlank { if (asw.success) "已就绪" else "未就绪" }}")
            appendLine("PCL2：${firstLine(pcl2.output).ifBlank { "未确认" }}")
        }
        val ok = asl && openCode.success && asw.success
        return ShellCommandResult(ok, text.toString(), if (ok) 0 else 1)
    }

    private fun firstLine(text: String): String =
        text.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(160).orEmpty()
}
