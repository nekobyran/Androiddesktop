package io.github.androiddesktop

import android.content.Context
import android.net.ConnectivityManager
import java.io.File

/**
 * 应用私有目录内的 Linux 容器环境引导（需求 18 / 19）。
 *
 * 边界（必须明确）：
 *  - 普通应用没有 root、没有 CAP_SYS_ADMIN，无法 `mount`、无法真正 `chroot`。
 *    可行的落地方式是 proot（用户态路径重定向）：需要设备上存在可执行的 proot 二进制。
 *  - 因此这里提供可验证的三段式流程：
 *      1) rootfs 导入（tar.gz 解压到私有目录），
 *      2) proot 探测，
 *      3) 引导脚本生成 + verify（在 rootfs 里跑 /bin/sh 打印 uname/信息）。
 *  - 若没有 proot 且无 root，[verify] 会返回明确失败原因而不伪造成功。
 */
class LinuxEnvironment(context: Context) {
    private val appContext = context.applicationContext

    enum class SetupStage { IDLE, INSTALLING, VERIFYING, FINISHED }
    data class SetupState(val stage: SetupStage, val result: ShellCommandResult? = null)
    private val setupLock = Any()
    private val setupListeners = mutableSetOf<() -> Unit>()

    @Volatile
    var setupState = SetupState(SetupStage.IDLE)
        private set

    fun addSetupListener(listener: () -> Unit) {
        synchronized(setupLock) { setupListeners.add(listener) }
    }

    fun removeSetupListener(listener: () -> Unit) {
        synchronized(setupLock) { setupListeners.remove(listener) }
    }

    private fun notifySetupListeners() {
        val listeners = synchronized(setupLock) { setupListeners.toList() }
        listeners.forEach { it() }
    }

    /** 安装随包环境并运行真实验证；状态由共享环境保存，不依赖面板生命周期。 */
    fun startBundledSetup() {
        synchronized(setupLock) {
            if (setupState.stage == SetupStage.INSTALLING || setupState.stage == SetupStage.VERIFYING) return
            setupState = SetupState(if (isInstalled()) SetupStage.VERIFYING else SetupStage.INSTALLING)
        }
        notifySetupListeners()
        Thread({
            val result = runCatching {
                if (!isInstalled() && !installBundled()) {
                    ShellCommandResult(false, "随包 Alpine 安装失败，请检查设备架构和 Linux 环境状态。", 3)
                } else {
                    setupState = SetupState(SetupStage.VERIFYING)
                    notifySetupListeners()
                    verify()
                }
            }.getOrElse { ShellCommandResult(false, it.message ?: "Linux 安装或验证失败。", 3) }
            setupState = SetupState(SetupStage.FINISHED, result)
            notifySetupListeners()
        }, "neko-linux-setup").apply { isDaemon = true; start() }
    }

    /**
     * 阻塞等待共享安装任务的真实结果（供 Agent 多步编排）。
     *
     * 任务本身仍由 [startBundledSetup] 的后台线程执行，这里只观察 [setupState]，
     * 不复制安装逻辑；[cancel] 命中时立即返回取消，不写任何“已安装”状态。
     */
    fun awaitSetupResult(
        timeoutMs: Long,
        cancel: () -> Boolean = { false },
        progress: (String) -> Unit = {},
    ): ShellCommandResult? {
        if (setupState.stage == SetupStage.IDLE) return null
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastStage: SetupStage? = null
        while (true) {
            val state = setupState
            if (state.stage != lastStage) {
                lastStage = state.stage
                when (state.stage) {
                    SetupStage.INSTALLING -> progress("ASL：正在展开随包 Alpine 环境…")
                    SetupStage.VERIFYING -> progress("ASL：rootfs 已就绪，正在执行真实验证…")
                    else -> Unit
                }
            }
            when (state.stage) {
                SetupStage.FINISHED ->
                    return state.result ?: ShellCommandResult(false, "ASL 安装结束但没有返回结果。", 3)
                SetupStage.IDLE -> return null
                else -> {
                    if (cancel()) {
                        return ShellCommandResult(false, "已取消：ASL 安装任务仍在后台继续，可用 asl status 查看。", 130)
                    }
                    if (System.currentTimeMillis() > deadline) {
                        return ShellCommandResult(false, "等待 ASL 安装超时（${timeoutMs / 1000}s）。", 124)
                    }
                    try {
                        Thread.sleep(150)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return ShellCommandResult(false, "已取消：ASL 安装任务仍在后台继续，可用 asl status 查看。", 130)
                    }
                }
            }
        }
    }

    /** 随包资源目录：assets/linux/<abi> 下的 proot、loader、alpine.tar 与 lib 依赖库。 */
    private fun bundledAbiDir(): String? {
        val abi = if (android.os.Process.is64Bit()) {
            android.os.Build.SUPPORTED_64_BIT_ABIS.firstOrNull()
        } else {
            android.os.Build.SUPPORTED_32_BIT_ABIS.firstOrNull()
        } ?: return null
        // 只在与已随包 ABI 同名时才回退，避免把 arm64 rootfs 装到 32 位 ARM 设备上。
        val candidates = buildList {
            add(abi)
            if (abi.startsWith("arm64")) add("arm64-v8a")
            if (abi.startsWith("x86_64")) add("x86_64")
        }.distinct()
        return candidates.firstOrNull { name ->
            runCatching { appContext.assets.list("linux/$name")?.isNotEmpty() == true }.getOrDefault(false)
        }
    }

    fun hasBundledEnvironment(): Boolean = bundledAbiDir() != null

    /** 把随包的 proot / loader / 依赖库 / rootfs 展开到私有目录（幂等）。 */
    @Synchronized
    fun installBundled(): Boolean = runCatching {
        val abi = bundledAbiDir() ?: return false
        val base = "linux/$abi"
        val dir = rootDir()
        val loaderDir = File(dir, "libexec").apply { mkdirs() }
        val libDir = File(dir, "lib").apply { mkdirs() }
        fun copyAsset(name: String, target: File): Boolean =
            runCatching {
                appContext.assets.open(name).use { input -> target.outputStream().use(input::copyTo) }
                true
            }.getOrDefault(false)
        copyAsset("$base/proot", File(dir, "proot"))
        copyAsset("$base/loader", File(loaderDir, "loader"))
        appContext.assets.list("$base/lib")?.forEach { name ->
            copyAsset("$base/lib/$name", File(libDir, name))
        }
        ensureLibAliases()
        // AAPT 会把 assets 下的 .gz 解压并改名，随包实际是未压缩的 alpine.tar；.tar.gz 仅兼容旧包。
        File(dir, "proot").setExecutable(true)
        File(loaderDir, "loader").setExecutable(true)
        if (!isInstalled()) {
            val rootfsArchive = File(appContext.cacheDir, "neko-bundled-alpine.tar")
            val archive = if (copyAsset("$base/alpine.tar", rootfsArchive)) rootfsArchive else {
                File(appContext.cacheDir, "neko-bundled-alpine.tar.gz").takeIf { copyAsset("$base/alpine.tar.gz", it) } ?: return false
            }
            bundledInstallMarker().writeText("incomplete")
            val session = TerminalSession(appContext, onOutput = {})
            val rootfs = rootfsDir().apply { mkdirs() }
            val arch = if (abi.startsWith("arm64")) "aarch64" else abi
            val bootstrap = session.runOnce(
                listOf("/system/bin/tar", tarFlags(archive), archive.absolutePath,
                    "-C", rootfs.absolutePath, "./bin/busybox", "./lib/ld-musl-$arch.so.1"),
                300_000,
            )
            if (!bootstrap.success) return false
            val proot = prootPath() ?: return false
            val extracted = session.runOnce(
                listOf(proot, "-0", "--link2symlink", "-r", rootfs.absolutePath, "-b", linkBind(), "-b", "/dev", "-b", "/proc",
                    "-b", "/sys", "-b", "${archive.absolutePath}:/neko-rootfs.tar",
                    "-w", "/", "/bin/busybox", "tar", tarFlags(archive), "/neko-rootfs.tar", "-C", "/"),
                300_000, extraEnv = prootEnvironment("/"),
            )
            if (!extracted.success) return false
            if (!ensureBusyboxApplets() || !bundledInstallMarker().delete()) return false
        }
        if (!isInstalled() || !ensureBusyboxApplets()) return false
        writeBootstrap()
        ensureAslCli()
        true
    }.getOrDefault(false)

    private fun linkLibAlias(libDir: File, target: String, alias: String) {
        val src = File(libDir, target)
        val dst = File(libDir, alias)
        if (!src.isFile || pathEntryExists(dst)) return
        runCatching { android.system.Os.symlink(target, dst.absolutePath) }
            .onFailure { runCatching { src.copyTo(dst, overwrite = true) } }
    }

    /**
     * Termux proot 的 DT_NEEDED 记录的是带 soname 的 libtalloc.so.2 / libandroid-shmem.so.1，
     * 随包文件名没有版本号；不补别名时 linker 会直接报 "libtalloc.so.2 not found"。
     */
    private fun ensureLibAliases() {
        val libDir = File(rootDir(), "lib").apply { mkdirs() }
        linkLibAlias(libDir, "libtalloc.so", "libtalloc.so.2")
        linkLibAlias(libDir, "libandroid-shmem.so", "libandroid-shmem.so.1")
    }

    /** Alpine rootfs 的 /bin 下全是绝对软链（-> /bin/busybox），不能用 File.exists() 判断（会跟随到宿主 /bin）。 */
    private fun pathEntryExists(f: File): Boolean =
        runCatching { android.system.Os.lstat(f.absolutePath); true }.getOrDefault(false)

    /** proot 来源：随包提供 / 私有目录 / 系统路径 / 未找到。 */
    enum class ProotSource { PACKAGED, PRIVATE, SYSTEM, NONE }

    fun rootDir(): File = File(appContext.filesDir, "linux").apply { mkdirs() }
    fun rootfsDir(): File = File(rootDir(), "rootfs")
    // PRoot's hard-link emulation stores backing files here; never put them in disposable cache.
    private fun linkStore(): File = File(rootfsDir(), ".l2s").apply { mkdirs() }.canonicalFile
    private fun linkBind(): String = linkStore().absolutePath.let { "$it:$it" }
    fun homeDir(): File = File(rootDir(), "home").apply { mkdirs() }
    fun aswDir(): File = File(appContext.filesDir, "asw").apply {
        mkdirs()
        File(rootfsDir(), "asw").mkdirs()
    }
    fun bootstrapScript(): File = File(rootDir(), "bootstrap.sh")
    fun aslCliScript(): File = File(rootfsDir(), "usr/local/bin/asl")
    private fun bundledInstallMarker(): File = File(rootDir(), ".bundled-install-incomplete")

    fun isInstalled(): Boolean =
        !bundledInstallMarker().exists() && (File(rootfsDir(), "bin/busybox").isFile ||
            File(rootfsDir(), "bin/bash").isFile ||
            pathEntryExists(File(rootfsDir(), "bin/sh")))

    /**
     * 把 Android 当前活动网络的 DNS 同步进 guest 的 /etc/resolv.conf。
     *
     * 真机上 proot guest 不继承 Android 的解析配置，`asl run wget github.com`
     * 会报 bad address；这里读 LinkProperties.dnsServers 写真实 server 列表。
     */
    fun refreshDns(): Boolean {
        if (!isInstalled()) return false
        return runCatching {
            val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val servers = connectivity.getLinkProperties(connectivity.activeNetwork)?.dnsServers.orEmpty()
                .mapNotNull { it.hostAddress }
                .filter { it.isNotBlank() }
            if (servers.isEmpty()) return@runCatching false
            val resolver = File(rootfsDir(), "etc/resolv.conf")
            resolver.parentFile?.mkdirs()
            // Alpine 里 /etc/resolv.conf 可能是软链，先移除再写实体文件。
            if (pathEntryExists(resolver)) resolver.delete()
            resolver.writeText(servers.joinToString("\n", postfix = "\n") { "nameserver $it" })
            true
        }.getOrDefault(false)
    }

    /**
     * 启动前置：/bin/busybox 存在但 /bin/sh 缺失时，用 proot 执行 busybox --install -s /bin 重建 applet 软链。
     * 已存在 sh 时直接跳过，不做多余动作。
     */
    fun ensureBusyboxApplets(): Boolean {
        if (pathEntryExists(File(rootfsDir(), "bin/sh"))) return true
        val busybox = File(rootfsDir(), "bin/busybox")
        if (!busybox.isFile) return false
        val proot = prootPath() ?: return false
        val result = TerminalSession(appContext, onOutput = { }).runOnce(
            listOf(proot, "-0", "--link2symlink", "-r", rootfsDir().absolutePath, "-b", linkBind(), "-b", "/dev", "-b", "/proc",
                "-b", "/sys", "-w", "/", "/bin/busybox", "--install", "-s", "/bin"),
            60_000, extraEnv = prootEnvironment("/"),
        )
        return result.success && pathEntryExists(File(rootfsDir(), "bin/sh"))
    }

    /**
     * 容器内真实的 `/usr/local/bin/asl` 入口。
     *
     * pty 里的交互 shell、以及 OpenCode 这类 TUI 的 `!命令` shell，都直接跑在 Alpine 里，
     * 不会经过 [ShellCommandBus]；没有实体脚本时 `asl verify` 会报 `/bin/ash: asl: not found`。
     * 这里把脚本直接写进已展开的 rootfs（宿主目录与容器同一文件系统，无需重铺 rootfs），
     * 让 status/verify 在容器内真实探测，run 保留管道与参数，install 已安装时给出明确状态。
     */
    fun ensureAslCli(): Boolean = runCatching {
        if (!isInstalled()) return false
        val target = aslCliScript()
        target.parentFile?.mkdirs()
        val content = aslCliContent()
        if (!target.isFile || runCatching { target.readText() }.getOrNull() != content) {
            target.writeText(content)
        }
        target.setExecutable(true, false)
        target.setReadable(true, false)
        target.canExecute()
    }.getOrDefault(false)

    private fun aslCliContent(): String = buildString {
        val d = "\$"
        appendLine("#!/bin/sh")
        appendLine("# NEKO ASL —— 容器内真实入口，由应用自动生成。")
        appendLine("set -u")
        appendLine()
        appendLine("usage() { echo \"用法: asl status | verify | run <命令> | install\"; }")
        appendLine()
        appendLine("case \"${d}{1:-}\" in")
        appendLine("    status)")
        appendLine("        echo \"ASL 环境状态（容器内）\"")
        appendLine("        echo \"  rootfs ：/（Alpine ${d}(cat /etc/alpine-release 2>/dev/null || echo 未知)）\"")
        appendLine("        echo \"  uname  ：${d}(uname -a 2>/dev/null || echo 未知)\"")
        appendLine("        echo \"  运行方式：proot 容器\"")
        appendLine("        echo \"  shell  ：/bin/sh\"")
        appendLine("        ;;")
        appendLine("    verify)")
        appendLine("        ok=1")
        appendLine("        echo \"neko-linux-ok\"")
        appendLine("        uname -a 2>/dev/null || { echo \"(no uname)\"; ok=0; }")
        appendLine("        [ -x /bin/sh ] && echo \"  /bin/sh：可用\" || { echo \"  /bin/sh：缺失\"; ok=0; }")
        appendLine("        [ -d /usr/local/bin ] && echo \"  /usr/local/bin：可用\" || { echo \"  /usr/local/bin：缺失\"; ok=0; }")
        appendLine("        if [ \"${d}ok\" = \"1\" ]; then echo \"ASL verify 成功\"; else echo \"ASL verify 失败\"; exit 1; fi")
        appendLine("        ;;")
        appendLine("    run)")
        appendLine("        shift")
        appendLine("        [ \"${d}#\" -gt 0 ] || { echo \"用法: asl run <命令>\" >&2; exit 2; }")
        appendLine("        if [ \"${d}#\" -eq 1 ]; then exec /bin/sh -c \"${d}1\"; else exec \"${d}@\"; fi")
        appendLine("        ;;")
        appendLine("    install)")
        appendLine("        echo \"ASL 已安装：rootfs 位于 /，Alpine ${d}(cat /etc/alpine-release 2>/dev/null || echo 未知)。\"")
        appendLine("        echo \"无需重复安装；如需验证请运行 asl verify。\"")
        appendLine("        ;;")
        appendLine("    *) usage ;;")
        appendLine("esac")
    }

    private fun prootEnvironment(pwd: String): Map<String, String> = buildMap {
        put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
        put("HOME", "/root")
        put("PWD", pwd)
        put("TMPDIR", "/tmp")
        put("PROOT_TMP_DIR", appContext.cacheDir.absolutePath)
        put("PROOT_L2S_DIR", linkStore().absolutePath)
        loaderPath()?.let { put("PROOT_LOADER", it.absolutePath) }
        File(rootDir(), "lib").takeIf { it.isDirectory }?.let { put("LD_LIBRARY_PATH", it.absolutePath) }
    }

    /** 当前设备首选 ABI，用于提示 jniLibs 目录名。 */
    fun abiHint(): String =
        runCatching { android.os.Build.SUPPORTED_ABIS.firstOrNull() }.getOrNull()
            ?: System.getProperty("os.arch").orEmpty().ifBlank { "arm64-v8a" }

    /**
     * 随包的 proot：构建时放在 app/src/main/jniLibs/<abi>/libproot.so，
     * 安装时由系统解压到 nativeLibraryDir 并带可执行权限（标准做法）。
     */
    private fun packagedProot(): File? {
        val dir = runCatching { appContext.applicationInfo.nativeLibraryDir }.getOrNull() ?: return null
        if (dir.isBlank()) return null
        return File(dir, "libproot.so").takeIf { it.isFile && it.canExecute() }
    }

    private fun privateProot(): File? {
        val proot = File(rootDir(), "proot")
        if (!proot.isFile) return null
        proot.setExecutable(true)
        return proot.takeIf { it.canExecute() }
    }

    private fun systemProot(): File? = listOf(
        "/system/bin/proot", "/system/xbin/proot", "/data/local/bin/proot",
        "/data/local/tmp/proot",
    ).map { File(it) }.firstOrNull { it.isFile && it.canExecute() }

    /**
     * PROOT_LOADER 路径（需求 18）。
     *
     * Android 10+ 禁止从应用私有目录直接执行 ELF，所以随包的 loader 也放进
     * jniLibs（libprootloader.so / libprootloader32.so），安装时由系统解压到
     * nativeLibraryDir 并带可执行权限；私有目录的 libexec/loader 仅作旧包回退。
     */
    fun loaderPath(): File? {
        val nativeDir = runCatching { appContext.applicationInfo.nativeLibraryDir }.getOrNull()
        if (!nativeDir.isNullOrBlank()) {
            val name = if (android.os.Process.is64Bit()) "libprootloader.so" else "libprootloader32.so"
            File(nativeDir, name).takeIf { it.isFile && it.canExecute() }?.let { return it }
        }
        return File(rootDir(), "libexec/loader").takeIf { it.isFile }
    }

    fun prootSource(): ProotSource = when {
        packagedProot() != null -> ProotSource.PACKAGED
        privateProot() != null -> ProotSource.PRIVATE
        systemProot() != null -> ProotSource.SYSTEM
        else -> ProotSource.NONE
    }

    /** 查找可用的 proot 二进制：打包（优先）→ 私有目录 → 系统路径。 */
    fun prootPath(): String? =
        packagedProot()?.absolutePath ?: privateProot()?.absolutePath ?: systemProot()?.absolutePath

    /** 校验 proot 是否可用；不可用时不伪造成功，由 [statusText] / [writeBootstrap] 给出安装说明。 */
    fun ensureProot(): Boolean = prootPath() != null

    private fun prootMissingHint(): String =
        "需将 proot 放入 app/src/main/jniLibs/${abiHint()}/libproot.so 后重新构建" +
            "（或放置到 ${File(rootDir(), "proot").absolutePath}）"

    fun statusText(): String = buildString {
        appendLine("Linux 容器环境状态")
        appendLine("  根目录：${rootDir().absolutePath}")
        appendLine("  rootfs：${if (isInstalled()) "已安装（${rootfsDir().absolutePath}）" else "未安装"}")
        appendLine("  随包环境：${bundledAbiDir()?.let { "assets/linux/$it 可用（首次使用自动展开）" } ?: "该 ABI 未随包"}")
        val prootLabel = when (prootSource()) {
            ProotSource.PACKAGED -> "打包 proot（${prootPath()}）"
            ProotSource.PRIVATE -> "私有目录 proot（${prootPath()}）"
            ProotSource.SYSTEM -> "系统 proot（${prootPath()}）"
            ProotSource.NONE -> "未找到（无 root 时无法进入 chroot）"
        }
        appendLine("  proot ：$prootLabel")
        if (prootSource() == ProotSource.NONE) appendLine("  缺失：${prootMissingHint()}")
        appendLine("  架构  ：${System.getProperty("os.arch")}")
        appendLine("  引导脚本：${bootstrapScript().absolutePath}${if (bootstrapScript().isFile) "（已生成）" else ""}")
        appendLine("  ASL 入口：/usr/local/bin/asl${if (aslCliScript().isFile) "（已写入容器）" else "（安装/启动时生成）"}")
        appendLine()
        appendLine("说明：普通应用无 mount/chroot 权限，需 proot 或 root。")
        appendLine("  导入 rootfs：linux install <rootfs.tar.gz>")
        appendLine("  或把 rootfs 放进 ${File(appContext.filesDir, "linux").absolutePath} 后执行 install。")
        appendLine("  验证：linux verify")
        if (prootSource() == ProotSource.NONE) {
            appendLine("  一键安装 proot（二选一）：")
            appendLine("    A) 随包：把对应 ABI 的 proot 放到 app/src/main/jniLibs/${abiHint()}/libproot.so 后重新构建安装")
            appendLine("    B) 调试注入：adb push proot-${abiHint()} /data/local/tmp/proot && adb shell run-as ${appContext.packageName} sh -c 'cp /data/local/tmp/proot files/linux/proot && chmod 700 files/linux/proot'")
        }
    }

    /** 安装：解压给定 tar / tar.gz / tgz；未给出则查找私有目录下的同名后缀归档。 */
    fun installAsync(archivePath: String?, out: (String) -> Unit) {
        Thread({
            if (archivePath.isNullOrBlank() && isInstalled()) {
                out("[linux] 已发现 rootfs，跳过解包并验证。\n")
                val result = verify()
                out(result.output)
                out(if (result.success) "[linux] rootfs 验证成功。\n" else "[linux] rootfs 验证失败（exit=${result.exitCode}）。\n")
                return@Thread
            }
            val archive = resolveArchive(archivePath)
            if (archive == null || (archivePath.isNullOrBlank() && bundledInstallMarker().exists())) {
                // 需求 18：没有外部归档时直接用随包 Alpine rootfs 展开，避免"必须先手动放包"。
                if (bundledAbiDir() != null) {
                    out("[linux] 未指定 rootfs 归档，使用随包 Alpine rootfs 展开…\n")
                    out(if (installBundled() && isInstalled()) "[linux] rootfs 安装完成。运行 linux verify 验证。\n"
                    else "[linux] 随包 rootfs 展开失败，执行 linux status 查看 proot 情况。\n")
                    return@Thread
                }
                out("[linux] 未找到 rootfs 压缩包。请把 rootfs.tar.gz 放入 ${rootDir().absolutePath} 后重试。\n")
                return@Thread
            }
            out("[linux] 开始解压 ${archive.name} → ${rootfsDir().absolutePath}\n")
            runCatching { rootfsDir().mkdirs() }
            val session = TerminalSession(appContext, onOutput = { out(it) })
            val result = session.runOnce(
                listOf("/system/bin/tar", tarFlags(archive), archive.absolutePath, "-C", rootfsDir().absolutePath),
                300_000,
            )
            out(result.output)
            if (!result.success) {
                out("[linux] 解压失败（exit=${result.exitCode}）。\n")
                return@Thread
            }
            bundledInstallMarker().delete()
            ensureBusyboxApplets()
            writeBootstrap()
            ensureAslCli()
            if (isInstalled()) out("[linux] rootfs 安装完成。运行 linux verify 验证。\n")
            else out("[linux] 解压完成但未发现 /bin/sh，rootfs 可能不完整。\n")
        }, "neko-linux-install").apply { isDaemon = true; start() }
    }

    /** 压缩包后缀 → tar 解压参数：gzip 用 -xzf，未压缩 tar 用 -xf。 */
    private fun tarFlags(archive: File): String =
        if (archive.name.endsWith(".tar.gz") || archive.name.endsWith(".tgz")) "-xzf" else "-xf"

    private fun resolveArchive(explicit: String?): File? {
        if (!explicit.isNullOrBlank()) {
            val f = if (explicit.startsWith("/")) File(explicit) else File(homeDir(), explicit)
            if (f.isFile) return f
        }
        return rootDir().listFiles()?.firstOrNull { f ->
            f.isFile && (f.name.endsWith(".tar") || f.name.endsWith(".tar.gz") || f.name.endsWith(".tgz"))
        }
    }

    /** 生成引导脚本，便于诊断与手工进入。 */
    fun writeBootstrap(): File {
        val proot = prootPath()
        val script = buildString {
            appendLine("#!/system/bin/sh")
            appendLine("# NEKO Linux 容器引导脚本（由应用自动生成）")
            appendLine("ROOTFS='${rootfsDir().absolutePath}'")
            appendLine("HOME_DIR='${homeDir().absolutePath}'")
            appendLine("export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            if (proot != null) {
                val loader = loaderPath()
                if (loader != null) appendLine("export PROOT_LOADER='${loader.absolutePath}'")
                appendLine("export LD_LIBRARY_PATH='${File(rootDir(), "lib").absolutePath}'")
                appendLine("export TMPDIR=/tmp")
                appendLine("export PROOT_TMP_DIR='${appContext.cacheDir.absolutePath}'")
                appendLine("export PROOT_L2S_DIR='${linkStore().absolutePath}'")
                appendLine("exec '$proot' -0 --link2symlink -r \"\$ROOTFS\" -b '${linkBind()}' -b /dev -b /proc -b /sys \\")
                appendLine("  -b '${appContext.cacheDir.absolutePath}:/tmp' -b \"\$HOME_DIR:/root\" -b '${aswDir().absolutePath}:/asw' -w /root /bin/sh \"\$@\"")
            } else {
                appendLine("echo 'proot 不可用：普通应用无 chroot 权限，需 proot 二进制'")
                appendLine("echo '${prootMissingHint().replace("'", "")}'")
                appendLine("exit 3")
            }
        }
        return bootstrapScript().apply {
            runCatching { writeText(script) }
            runCatching { setExecutable(true) }
        }
    }

    /** 验证：在 rootfs 里运行最小命令。 */
    fun verify(): ShellCommandResult {
        // verify 也应支持开箱即用：未安装时先用随包 assets 展开（与 runCommand 一致）。
        if (!isInstalled()) installBundled()
        if (!isInstalled()) return ShellCommandResult(false, "Linux 未安装：请先执行 linux install <rootfs.tar.gz>", 3)
        writeBootstrap()
        return runCommand("echo neko-linux-ok; uname -a 2>/dev/null || echo '(no uname)'")
    }

    /** pty 交互 shell 的启动参数（argv + 额外环境变量 + 选中的 shell 路径）。 */
    class InteractiveShell(
        val argv: List<String>,
        val env: Map<String, String>,
        val shellPath: String,
    )

    /**
     * 需求 18：pty 子进程要做的事。
     *
     * 已安装 proot 容器且 rootfs 里有 /bin/sh 时，直接 `proot … /bin/sh -i`，
     * 让 top / vi / less 在 Alpine 里跑；否则返回 null，由调用方 exec 系统 sh。
     * 这里不做安装动作：缺容器就走系统 shell，不能因为开终端而触发几 MB 的解包。
     */
    fun interactiveShell(): InteractiveShell? {
        val proot = prootPath() ?: return null
        if (!isInstalled()) return null
        refreshDns()
        ensureLibAliases()
        ensureAslCli()
        // 容器内按 bash → ash → sh 探测；有 bash 就用真 bash（bash 命令格式）。
        val shellPath = listOf("/bin/bash", "/usr/bin/bash", "/bin/ash", "/bin/sh")
            .firstOrNull { pathEntryExists(File(rootfsDir(), it.trimStart('/'))) } ?: return null
        val shellArgv = if (shellPath.endsWith("bash")) {
            listOf(shellPath, "--noprofile", "--norc", "-i")
        } else {
            listOf(shellPath, "-i")
        }
        val cacheDir = appContext.cacheDir.absolutePath
        val env = LinkedHashMap<String, String>()
        loaderPath()?.let { env["PROOT_LOADER"] = it.absolutePath }
        File(rootDir(), "lib").takeIf { it.isDirectory }?.let {
            env["LD_LIBRARY_PATH"] = it.absolutePath
        }
        env["PROOT_TMP_DIR"] = cacheDir
        env["PROOT_L2S_DIR"] = linkStore().absolutePath
        // PRoot 自己使用宿主缓存，容器内程序则应使用已绑定的 guest 路径。
        env["TMPDIR"] = "/tmp"
        env["SHELL"] = shellPath
        val argv = listOf(
            proot, "-0", "--link2symlink", "-r", rootfsDir().absolutePath,
            "-b", linkBind(), "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", "$cacheDir:/tmp",
            "-b", "${homeDir().absolutePath}:/root",
            "-b", "${aswDir().absolutePath}:/asw",
            "-w", "/root",
        ) + shellArgv
        return InteractiveShell(argv, env, shellPath)
    }

    /** 在容器内运行一条命令。 */
    fun runCommand(command: String, timeoutMs: Long = 60_000): ShellCommandResult {
        // 首次使用随包环境时自动展开（proot + loader + 依赖库 + Alpine rootfs）。
        if (!ensureProot() || !isInstalled()) installBundled()
        val proot = prootPath()
            ?: return ShellCommandResult(
                false,
                "无法进入容器：未找到 proot（打包/私有/系统路径均无），且普通应用无 chroot/root 权限。\n" +
                    "${prootMissingHint()}\n" +
                    "引导脚本：${bootstrapScript().absolutePath}",
                3,
            )
        if (!isInstalled()) return ShellCommandResult(false, "Linux 未安装：请先执行 linux install <rootfs.tar.gz>", 3)
        refreshDns()
        ensureLibAliases()
        if (!ensureBusyboxApplets()) {
            return ShellCommandResult(false, "rootfs 中 /bin/busybox 存在但 /bin/sh 缺失，busybox --install -s /bin 失败。", 3)
        }
        ensureAslCli()
        val session = TerminalSession(appContext, onOutput = { })
        return session.runOnce(
            listOf(proot, "-0", "--link2symlink", "-r", rootfsDir().absolutePath, "-b", linkBind(), "-b", "/dev", "-b", "/proc",
                "-b", "/sys", "-b", "${appContext.cacheDir.absolutePath}:/tmp",
                "-b", "${homeDir().absolutePath}:/root", "-b", "${aswDir().absolutePath}:/asw", "-w", "/root", "/bin/sh", "-c", command),
            timeoutMs, extraEnv = prootEnvironment("/root"),
        )
    }

    /** 启动持续运行的容器进程，由调用方管理其生命周期和输出。 */
    fun startCommand(
        command: String,
        mergeErrorStream: Boolean = true,
        extraEnv: Map<String, String> = emptyMap(),
        unsetEnv: Set<String> = emptySet(),
    ): Process {
        check(isInstalled() && ensureProot() && ensureBusyboxApplets()) { "Linux 环境未就绪" }
        refreshDns()
        ensureLibAliases()
        val argv = listOf(prootPath()!!, "-0", "--link2symlink", "-r", rootfsDir().absolutePath, "-b", linkBind(), "-b", "/dev", "-b", "/proc",
            "-b", "/sys", "-b", "${appContext.cacheDir.absolutePath}:/tmp",
            "-b", "${homeDir().absolutePath}:/root", "-b", "${aswDir().absolutePath}:/asw",
            "-w", "/root", "/bin/sh", "-c", command)
        return ProcessBuilder(argv).redirectErrorStream(mergeErrorStream).apply {
            directory(homeDir())
            environment().putAll(prootEnvironment("/root"))
            unsetEnv.forEach { environment().remove(it) }
            environment().putAll(extraEnv)
        }.start()
    }
}
