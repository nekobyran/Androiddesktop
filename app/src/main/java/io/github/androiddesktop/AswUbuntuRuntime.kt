package io.github.androiddesktop

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Separate Ubuntu guest for Hangover and the official GE-Proton bundled Wine. */
class AswUbuntuRuntime(
    context: Context,
    private val linux: LinuxEnvironment,
    private val enableX86WinePeMapping: Boolean = false,
) {
    companion object {
        private val ubuntuSetupLock = Any()
        const val ProtonRoot = "/asw/proton/GE-Proton11-12"
        const val ProtonWine = "$ProtonRoot/files/bin/wine"
        /** GE-Proton 官方发布目录：unix 侧库在 files/lib/<arch>-linux-gnu，Windows DLL 在 files/lib/wine 与 vkd3d。 */
        const val ProtonEnv =
            "LD_LIBRARY_PATH=$ProtonRoot/files/lib/x86_64-linux-gnu:$ProtonRoot/files/lib/aarch64-linux-gnu:$ProtonRoot/files/lib/i386-linux-gnu " +
                "WINEDLLPATH=$ProtonRoot/files/lib/vkd3d:$ProtonRoot/files/lib/wine"
        /** Wine init_server_dir 规则：prefix 的 st_dev-st_ino + 当前 uid 定位 socket 目录，并要求 0700。 */
        const val WineSocketFix =
            "fixwinesock() { uid=\$(id -u); wroot=\"/tmp/.wine-\$uid\"; mkdir -p \"\$wroot\"; chmod 700 \"\$wroot\"; " +
                "dev=\$(stat -c %d \"\$1\" 2>/dev/null); ino=\$(stat -c %i \"\$1\" 2>/dev/null); " +
                "[ -n \"\$dev\" ] && [ -n \"\$ino\" ] && { " +
                "sock=\"\$wroot/server-\$(printf '%x' \"\$dev\")-\$(printf '%x' \"\$ino\")\"; mkdir -p \"\$sock\"; chmod 700 \"\$sock\"; }; }; "
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val shared = linux.aswDir()
    private val guest = File(shared, "ubuntu/rootfs")
    private val guestHome = File(shared, "ubuntu/home").apply { mkdirs() }
    private val downloads = File(shared, "downloads").apply { mkdirs() }
    private val arch = when {
        android.os.Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a" -> "arm64"
        android.os.Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "x86_64" -> "amd64"
        else -> "unsupported"
    }

    private fun download(url: String, name: String, expectedBytes: Long? = null): File {
        val file = File(downloads, name)
        if (file.isFile && (expectedBytes?.let { file.length() == it } ?: (file.length() > 0))) return file
        if (file.exists()) check(file.delete()) { "无法清理不完整的下载文件" }
        val temporary = File(downloads, "$name.part")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        try {
            check(connection.responseCode in 200..299) { "下载失败：HTTP ${connection.responseCode}" }
            val copied = connection.inputStream.use { input -> temporary.outputStream().use { input.copyTo(it) } }
            check(connection.contentLengthLong < 0 || copied == connection.contentLengthLong) { "下载未完成，请重试" }
            check(expectedBytes == null || copied == expectedBytes) { "下载大小不符：$copied/$expectedBytes" }
            check(temporary.renameTo(file)) { "无法保存下载文件" }
            return file
        } finally {
            connection.disconnect()
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun environment(user: Boolean): Map<String, String> = buildMap {
        put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
        put("HOME", if (user) "/asw/ubuntu/home" else "/root")
        put("USER", if (user) "asw" else "root")
        put("LOGNAME", if (user) "asw" else "root")
        put("PWD", if (user) "/asw/ubuntu/home" else "/root")
        put("LANG", "C.UTF-8")
        put("TMPDIR", "/tmp")
        put("PROOT_TMP_DIR", appContext.cacheDir.absolutePath)
        linux.loaderPath()?.let { put("PROOT_LOADER", it.absolutePath) }
        put("LD_LIBRARY_PATH", File(linux.rootDir(), "lib").absolutePath)
    }

    private val winePeMapping: String by lazy {
        val directory = File(shared, "ubuntu").apply { mkdirs() }
        val asset = if (arch == "amd64") "libneko-wine-pe-mapping-x86_64.so" else "libneko-wine-pe-mapping.so"
        val destination = File(directory, asset)
        val temporary = File.createTempFile("libneko-wine-pe-mapping-", ".tmp", directory)
        try {
            appContext.assets.open("asw/$asset").use { input ->
                temporary.outputStream().use { input.copyTo(it) }
            }
            check(temporary.renameTo(destination)) { "无法安装 Wine PE 映射兼容库" }
        } finally {
            temporary.delete()
        }
        "/asw/ubuntu/$asset"
    }

    private fun argv(command: String, user: Boolean, prefixOverride: File? = null): List<String> {
        if (File(guest, "usr/bin/dash").isFile) {
            val temporary = File(guest, "tmp").apply { mkdirs() }
            android.system.Os.chmod(temporary.absolutePath, 0x3ff) // 01777
        }
        val guestCommand = if (user && (arch == "arm64" || (arch == "amd64" && enableX86WinePeMapping))) {
            "export LD_PRELOAD=$winePeMapping; $command"
        } else command
        // Android 系统字体目录只读绑定给用户会话，供 fontconfig 标准 /usr/local/share/fonts 扫描使用。
        val fontBind = if (user && File("/system/fonts").isDirectory)
            listOf("-b", "/system/fonts:/usr/local/share/fonts/neko-android")
        else emptyList()
        val prefixBind = prefixOverride?.let { listOf("-b", "${it.absolutePath}:/asw/prefix") }.orEmpty()
        return listOf(
            linux.prootPath() ?: error("PRoot 不可用"), if (user) "-i" else "-0",
        ) + (if (user) listOf("1000:1000") else emptyList()) + listOf(
            // Ubuntu 侧 dpkg 会创建硬链接（backup link / perl 别名）；SELinux 禁止真硬链接，
            // 用 PRoot 的 --link2symlink 模拟硬链，否则第二阶段 apt/dpkg 必然 Permission denied。
            "--link2symlink",
            "-r", guest.absolutePath, "-b", "/dev", "-b", "/proc", "-b", "/sys",
            // Wine 11 Linux 构建把 socket 目录硬编码为 /tmp/.wine-<uid>；把宿主 cache 绑到 /tmp
            // 会让该目录带真实 UID，wineserver 报 "not owned by you"。/tmp 保持 guest 自有即可。
            "-b", "${shared.absolutePath}:/asw",
        ) + prefixBind + fontBind + listOf(
            "-w", if (user) "/asw/ubuntu/home" else "/root", "/bin/sh", "-c", guestCommand,
        )
    }

    fun runCommand(
        command: String,
        timeoutMs: Long = 60_000,
        user: Boolean = false,
        prefixOverride: File? = null,
    ): ShellCommandResult = TerminalSession(appContext, onOutput = {}).runOnce(
        argv(command, user, prefixOverride), timeoutMs, extraEnv = environment(user),
    )

    fun startCommand(command: String, user: Boolean = true): Process =
        ProcessBuilder(argv(command, user)).redirectErrorStream(true).apply {
            directory(guestHome)
            environment().putAll(this@AswUbuntuRuntime.environment(user))
        }.start()

    private fun checked(result: ShellCommandResult): ShellCommandResult {
        check(result.success) { result.output.ifBlank { "命令失败，退出代码 ${result.exitCode}" } }
        return result
    }

    /**
     * 官方 Ubuntu Base rootfs 展开。
     *
     * 官方 tar 里只有两条硬链接（usr/bin/perl5.38.2 -> usr/bin/perl、usr/bin/uncompress -> usr/bin/gunzip），
     * 目标都在链接前出现。Android 上 toybox/proot 都受 SELinux 限制无法创建硬链接，所以先用
     * `/system/bin/tar` 解到 staging 并排除这两条，再用 File.copyTo 真正复制出别名并同步 mode，
     * 最后原子 rename 发布。任何一步失败只清理本次 staging，旧 rootfs 不动，可直接前向重试。
     */
    private fun extractUbuntuBase(archive: File) {
        val hardLinks = listOf("usr/bin/perl5.38.2" to "usr/bin/perl", "usr/bin/uncompress" to "usr/bin/gunzip")
        val staging = File(shared, "ubuntu/rootfs-staging").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val argv = listOf("/system/bin/tar", "-xozf", archive.absolutePath, "-C", staging.absolutePath) +
                hardLinks.flatMap { listOf("--exclude", it.first) }
            val result = TerminalSession(appContext, onOutput = {}).runOnce(
                argv, 1_800_000,
            )
            check(result.success) { "Ubuntu rootfs 解包失败：${result.output.ifBlank { "exit ${result.exitCode}" }}" }
            hardLinks.forEach { (alias, target) ->
                val src = File(staging, target)
                val dst = File(staging, alias)
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
                dst.setExecutable(src.canExecute(), false)
                dst.setReadable(src.canRead(), false)
                dst.setWritable(src.canWrite(), false)
            }
            check(File(staging, "usr/bin/dash").isFile && File(staging, "usr/bin/perl5.38.2").isFile) {
                "Ubuntu rootfs 校验失败（dash 或 perl 别名缺失）"
            }
            if (guest.exists()) check(guest.delete()) { "Ubuntu 目录非空，保留现有数据" }
            check(staging.renameTo(guest)) { "无法发布 Ubuntu rootfs 到 ${guest.absolutePath}" }
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /** Serializes installations sharing the Ubuntu guest; callers run this on a background thread. */
    fun <T> withSetupLock(action: () -> T): T = synchronized(ubuntuSetupLock, action)

    /** Synchronous base installation for background callers; also shared by both Wine installers. */
    fun ensureBaseInstalled(): ShellCommandResult = synchronized(ubuntuSetupLock) {
        runCatching {
            prepareUbuntuBase()
            ShellCommandResult(true, "Ubuntu Base 已就绪", 0)
        }.getOrElse { ShellCommandResult(false, it.message ?: "Ubuntu Base 安装失败", 1) }
    }

    private fun prepareUbuntuBase() {
        check(arch != "unsupported") { "当前设备架构不受支持" }
        if (!linux.isInstalled()) check(linux.installBundled()) { "ASL 环境安装失败" }
        val baseReady = File(guest, ".asw-base-complete")
        if (!File(guest, "usr/bin/dash").isFile) {
            check(!guest.exists() || guest.list()?.isEmpty() == true) { "Ubuntu 目录不完整，已保留现有数据" }
            val name = "ubuntu-base-24.04.5-base-$arch.tar.gz"
            val archive = download("https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/$name", name)
            extractUbuntuBase(archive)
        }
        File(guest, "asw").mkdirs()
        val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val dns = connectivity.getLinkProperties(connectivity.activeNetwork)?.dnsServers.orEmpty()
        check(dns.isNotEmpty()) { "无法获取当前网络的 DNS" }
        val resolver = File(guest, "etc/resolv.conf")
        resolver.delete()
        resolver.writeText(dns.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress}" })
        checked(runCommand("test -x /usr/bin/dash && test -x /usr/bin/dpkg && . /etc/os-release && test \"\$ID\" = ubuntu && dpkg --version >/dev/null", 30_000))
        if (!baseReady.isFile) baseReady.writeText("24.04.5 $arch\n")
    }

    private fun setupUbuntu() = synchronized(ubuntuSetupLock) {
        checked(ensureBaseInstalled())
        checked(runCommand("grep -q '^asw:' /etc/passwd || echo 'asw:x:1000:1000:ASW:/asw/ubuntu/home:/bin/sh' >> /etc/passwd", 30_000))
        // GE-Proton 自带 Wine 需要宿主提供 X11/GL/音频/字体等基础库；x86_64 与 arm64 共用同一组 noble 包名。
        checked(runCommand("export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y " +
            "ca-certificates tigervnc-standalone-server fonts-dejavu-core util-linux x11-xserver-utils x11-utils icoutils openbox " +
            "libgl1 libglx-mesa0 libgl1-mesa-dri libvulkan1 libasound2t64 libpulse0 libdbus-1-3 " +
            "libxkbcommon0 libxkbcommon-x11-0 libxcb-dri2-0 libxcb-dri3-0 libxcb-glx0 libxcb-present0 " +
            "libxcb-shm0 libxcb-sync1 libxcb-xfixes0 libunwind8", 1_800_000))
    }

    fun installHangover(callback: (ShellCommandResult) -> Unit) {
        Thread({
            val result = runCatching { synchronized(ubuntuSetupLock) {
                check(arch == "arm64") { "Hangover 安装包适用于 arm64" }
                setupUbuntu()
                val name = "hangover_11.16_ubuntu2404_noble_arm64.tar"
                val expectedBytes = 307_138_560L
                fun downloadFailure(error: Exception): String {
                    val message = error.message.orEmpty()
                    return if (message.startsWith("下载失败：HTTP ") || message.startsWith("下载大小不符：") ||
                        message == "下载未完成，请重试" || message == "无法保存下载文件" ||
                        message == "无法清理不完整的下载文件") message else error.javaClass.simpleName
                }
                try {
                    download("https://github.com/AndreRH/hangover/releases/download/hangover-11.16/$name", name, expectedBytes)
                } catch (githubError: Exception) {
                    try {
                        download("https://downloads.sourceforge.net/project/hangover.mirror/hangover-11.16/$name", name, expectedBytes)
                    } catch (mirrorError: Exception) {
                        error("GitHub 下载失败：${downloadFailure(githubError)}；SourceForge 下载失败：${downloadFailure(mirrorError)}")
                    }
                }
                checked(runCommand("mkdir -p /asw/downloads/hangover-11.16 && tar -xf /asw/downloads/$name -C /asw/downloads/hangover-11.16 && cd /asw/downloads/hangover-11.16 && set -- \$(find . -type f -name '*.deb') && test \$# -gt 0 && export DEBIAN_FRONTEND=noninteractive && apt-get install -y \"\$@\" && wine --version && command -v Xtigervnc", 1_800_000))
            } }.getOrElse { ShellCommandResult(false, it.message ?: "Hangover 安装失败", 1) }
            main.post { callback(result) }
        }, "asw-hangover-install").start()
    }

    /** Preserve existing prefixes, including PCL2 imported before the first Proton launch. */
    fun prepareProtonPrefix(target: String) = synchronized(ubuntuSetupLock) {
        val stage = "/asw/proton/.prefix-stage-" + java.util.UUID.randomUUID().toString()
        val command = """
            set -e
            target='$target'
            stage='$stage'
            src='$ProtonRoot/files/share/default_pfx'
            merge_pcl2=0
            if [ -L "${'$'}target" ]; then exit 0; fi
            if [ -e "${'$'}target" ]; then
              [ -d "${'$'}target" ] || exit 1
              if [ -n "${'$'}(ls -A "${'$'}target")" ]; then
                [ ! -e "${'$'}target/system.reg" ] && [ ! -L "${'$'}target/system.reg" ] || exit 0
                pcl2="${'$'}target/${AswRuntime.Pcl2GuestPath.removePrefix("/asw/prefix/")}"
                [ -f "${'$'}pcl2" ] && [ ! -L "${'$'}pcl2" ] || exit 0
                merge_pcl2=1
              fi
            fi
            [ "${'$'}(realpath -e -- "${'$'}{stage%/*}")" = "${'$'}{stage%/*}" ] || exit 1
            mkdir "${'$'}stage"
            trap 'if [ -d "${'$'}stage" ] && [ "${'$'}(realpath -e -- "${'$'}stage")" = "${'$'}stage" ]; then rm -rf -- "${'$'}stage"; fi' EXIT
            cp -a "${'$'}src/." "${'$'}stage/"
            cd "${'$'}src"
            find . -type l | while IFS= read -r rel; do
              abs=${'$'}(readlink -f "${'$'}rel") || continue
              [ -z "${'$'}abs" ] || ln -sfn "${'$'}abs" "${'$'}stage/${'$'}rel" || exit 1
            done
            ln -sfn ../drive_c "${'$'}stage/dosdevices/c:"
            ln -sfn / "${'$'}stage/dosdevices/z:"
            if [ "${'$'}merge_pcl2" = 1 ]; then
              merge_entry() {
                if [ ! -e "${'$'}2" ] && [ ! -L "${'$'}2" ]; then
                  mv -T -n -- "${'$'}1" "${'$'}2"
                  return
                fi
                [ -d "${'$'}1" ] && [ ! -L "${'$'}1" ] || return 0
                if [ ! -d "${'$'}2" ] || [ -L "${'$'}2" ]; then
                  echo "无法合并 Proton 前缀：目标不是普通目录 ${'$'}2" >&2
                  return 1
                fi
                for child in "${'$'}1"/* "${'$'}1"/.[!.]* "${'$'}1"/..?*; do
                  [ -e "${'$'}child" ] || [ -L "${'$'}child" ] || continue
                  merge_entry "${'$'}child" "${'$'}2/${'$'}{child##*/}"
                done
              }
              [ -f "${'$'}stage/system.reg" ] || exit 1
              for entry in "${'$'}stage"/* "${'$'}stage"/.[!.]* "${'$'}stage"/..?*; do
                [ -e "${'$'}entry" ] || [ -L "${'$'}entry" ] || continue
                [ "${'$'}entry" = "${'$'}stage/system.reg" ] && continue
                merge_entry "${'$'}entry" "${'$'}target/${'$'}{entry##*/}"
              done
              # Publish the registry last so an interrupted copy can be retried.
              mv -n "${'$'}stage/system.reg" "${'$'}target/system.reg"
              [ -f "${'$'}target/system.reg" ]
            else
              if [ -d "${'$'}target" ]; then rmdir "${'$'}target"; fi
              mv -T -n "${'$'}stage" "${'$'}target"
              [ ! -e "${'$'}stage" ]
            fi
        """.trimIndent()
        checked(runCommand(command, 300_000, user = true))
    }

    fun installProton(callback: (ShellCommandResult) -> Unit) {
        Thread({
            val result = runCatching { synchronized(ubuntuSetupLock) {
                File(shared, "proton/verified").delete()
                setupUbuntu()
                val protonArch = if (arch == "arm64") "aarch64" else "x86_64"
                val archive = "GE-Proton11-12-$protonArch.tar.gz"
                // 已发布的有效 payload 直接复用：重复安装不删除可能正被会话使用的目录。
                // 首次安装先完整解包到独立 staging，校验通过后再发布，清理只针对本次 staging。
                val installed = runCommand("test -x $ProtonWine && test -d $ProtonRoot/files/lib/wine", 30_000).success
                if (!installed) {
                    download("https://github.com/GloriousEggroll/proton-ge-custom/releases/download/GE-Proton11-12/$archive", archive)
                    val staging = "$ProtonRoot-staging"
                    checked(runCommand(
                        "rm -rf $staging && mkdir -p $staging && " +
                            "tar -xzf /asw/downloads/$archive --strip-components=1 -C $staging && " +
                            "test -x $staging/files/bin/wine && test -d $staging/files/lib/wine",
                        1_800_000,
                    ))
                    checked(runCommand("rm -rf $ProtonRoot && mv $staging $ProtonRoot", 120_000))
                }
                val version = checked(runCommand("$ProtonEnv $ProtonWine --version", 120_000))
                // 独立 probe prefix + 唯一 sentinel：必须真实打印 sentinel 且退出 0 才写 verified，避免误报就绪。
                val sentinel = "ASW-PROTON-" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
                val probePrefix = "/asw/proton/probe-prefix-" + java.util.UUID.randomUUID().toString().replace("-", "").take(8)
                prepareProtonPrefix(probePrefix)
                val probeResult = runCatching {
                    // 与主运行相同 UID（user=true）与同一 TMPDIR，并修正该 prefix 对应的 socket 目录权限。
                    val probe = runCommand(
                        "${WineSocketFix}mkdir -p $probePrefix; fixwinesock $probePrefix; " +
                            "$ProtonEnv WINEPREFIX=$probePrefix WINEDEBUG=-all " +
                            "WINEDLLOVERRIDES='mscoree,mshtml=' $ProtonWine cmd /c echo $sentinel",
                        300_000, user = true,
                    )
                    check(probe.success && probe.output.contains(sentinel)) {
                        "GE-Proton 自带 Wine 实际启动验证失败：${probe.output.ifBlank { "exit ${probe.exitCode}" }}"
                    }
                }
                val cleanupResult = runCatching {
                    val stopped = runCommand(
                        "$ProtonEnv WINEPREFIX=$probePrefix $ProtonRoot/files/bin/wineserver -k; " +
                            "$ProtonEnv WINEPREFIX=$probePrefix timeout 30 $ProtonRoot/files/bin/wineserver -w",
                        60_000, user = true,
                    )
                    check(stopped.success) { "探针 wineserver 未退出，已保留探针目录：$probePrefix" }
                    checked(runCommand("rm -rf $probePrefix", 60_000, user = true))
                }
                probeResult.exceptionOrNull()?.let { failure ->
                    cleanupResult.exceptionOrNull()?.let { cleanup ->
                        error("${failure.message}；探针清理失败：${cleanup.message}")
                    }
                    throw failure
                }
                cleanupResult.getOrThrow()
                File(shared, "proton/verified").writeText("GE-Proton11-12 ${version.output.trim()}\n")
                version
            } }.getOrElse { ShellCommandResult(false, it.message ?: "Proton 安装失败", 1) }
            main.post { callback(result) }
        }, "asw-proton-install").start()
    }

    fun protonVerified(): Boolean =
        File(shared, "proton/GE-Proton11-12/files/bin/wine").isFile && File(shared, "proton/verified").isFile
}
