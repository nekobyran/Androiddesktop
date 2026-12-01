package io.github.androiddesktop

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * 数据包（data pack）更新器：Androiddesktop 的主要更新方式。
 *
 * 一个版本化的 zip 包携带资源 / 脚本 / web / 配置，下载后解压到应用私有目录，
 * 通过 active.json 指针切换生效版本，重启桌面后全量使用新版本。
 * 版本比较使用版本号 + 文件清单大小校验，不引入哈希机制（遵循项目规则）。
 *
 * 原有 APK 更新通道保留：[apkUpdateHint] 只负责在包内声明了 apk 地址时给出提示，
 * 真正的安装交给系统 PackageInstaller 走传统安装流程，二者互不干扰。
 */
class DataPackUpdater(context: Context) {

    private val appContext = context.applicationContext

    /** 数据包根目录：versions/ 放已解压版本，staging/ 放下载中的包，active.json 记录生效版本。 */
    private val root = File(appContext.filesDir, "datapacks")
    private val versionsDir = File(root, "versions")
    private val stagingDir = File(root, "staging")
    private val pointerFile = File(root, "active.json")
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor(
        ThreadFactory { runnable ->
            Thread(runnable, "Androiddesktop-datapack-${SEQUENCE.getAndIncrement()}").apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
            }
        },
    )

    data class RemotePack(
        val version: String,
        val url: String,
        val sizeBytes: Long,
        val note: String,
        val minAppVersionCode: Int,
        val encoding: String = "zip",
    )

    data class State(
        val currentVersion: String,
        val previousVersion: String?,
        val updatedAtMs: Long,
        val pendingRestart: Boolean,
    )

    /**
     * 数据包更新成功后的结构化结果（供 UI 决定“立即重启 / 稍后”）。
     * needsRestart 为 true 表示新版本已切换但需重启进程才完全生效；
     * canRestartNow 为 true 表示当前可以自动拉起桌面（能解析到启动 Intent）。
     */
    data class DataPackUpdateResult(
        val needsRestart: Boolean,
        val canRestartNow: Boolean,
    )

    /** 下载 / 解压进度回调，全部在主线程回调。 */
    interface Listener {
        fun onProgress(fraction: Float, message: String)
        fun onSuccess(version: String)
        fun onFailure(message: String)
        /** 结构化结果回调；默认空实现，旧调用方无需改动。 */
        fun onResult(result: DataPackUpdateResult) {}
    }

    // ---------------------------------------------------------------- 查询

    fun currentVersion(): String = readState().currentVersion

    fun state(): State = readState()

    /** 生效版本的解压目录；未安装过数据包时返回 null。 */
    fun activeDir(): File? = versionDirectory(currentVersion())?.takeIf { it.isDirectory }

    /** 读取数据包内的配置对象（config/app.json），供桌面功能按需读取。 */
    fun readConfig(): JSONObject? {
        val dir = activeDir() ?: return null
        val file = File(dir, "config/app.json")
        if (!file.isFile) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    /**
     * 解析数据包内相对资源路径：优先 activeDir/relPath，存在则返回文件，否则 null。
     * 只读取当前生效版本，未安装数据包时一律返回 null，不改动全局 assets 加载方式。
     */
    fun resolveAsset(relPath: String): File? {
        val rel = normalizeRel(relPath) ?: return null
        val dir = activeDir() ?: return null
        return File(dir, rel).takeIf { it.isFile }
    }

    /** 壁纸 / 图标 / 主题等可选资源的读取入口：没有数据包覆盖时返回 null，调用方回退内置资源。 */
    fun resolveOrNull(relPath: String): File? = resolveAsset(relPath)

    /**
     * 数据包是否覆盖了某资源：与 [resolveAsset] 一致，但语义上强调“覆盖”，
     * 返回非空即表示应使用该文件替换内置资源。
     */
    fun activeOverrideFor(relPath: String): File? = resolveAsset(relPath)

    fun channelUrl(): String = DEFAULT_CHANNEL_URL

    /**
     * 检查远端是否有新数据包：读取 channel 描述（JSON），比较版本号。
     * 版本比较按点分段数字优先，非数字段回退字符串比较。
     */
    fun check(): RemotePack? {
        val url = channelUrl()
        val text = httpGetText(url)
        val json = JSONObject(text)
        val pack = json.optJSONObject("pack") ?: json
        val version = pack.optString("version").trim()
        val packUrl = pack.optString("url").trim()
        if (version.isEmpty() || packUrl.isEmpty()) throw IllegalStateException("更新描述缺少 version / url")
        require(versionDirectoryName(version) != null) { "更新描述的数据包版本号无效" }
        val remote = RemotePack(
            version = version,
            url = URL(URL(url), packUrl).toString(),
            sizeBytes = pack.optLong("size", 0L).coerceAtLeast(0L),
            note = pack.optString("note").trim(),
            minAppVersionCode = pack.optInt("minAppVersionCode", 0),
            encoding = pack.optString("encoding", "zip").trim().lowercase().ifEmpty { "zip" },
        )
        require(remote.encoding == "zip" || remote.encoding == "base64") { "不支持的数据包编码：${remote.encoding}" }
        return remote.takeIf { compareVersion(it.version, currentVersion()) > 0 }
    }

    /**
     * 后台下载 + 解压 + 校验 + 切换生效。整个过程不阻塞调用线程。
     */
    fun download(remote: RemotePack, listener: Listener) {
        executor.execute {
            try {
                post(listener) { it.onProgress(0f, "准备下载数据包 ${remote.version}") }
                val staged = stage(remote) { fraction, message -> post(listener) { it.onProgress(fraction, message) } }
                post(listener) { it.onProgress(0.96f, "正在切换到 ${remote.version}") }
                activate(staged.version)
                prefs.edit().putBoolean(KEY_PENDING_RESTART, true).apply()
                post(listener) {
                    it.onProgress(1f, "数据包 ${staged.version} 已生效")
                    it.onSuccess(staged.version)
                    it.onResult(
                        DataPackUpdateResult(needsRestart = true, canRestartNow = canRestartNow(appContext)),
                    )
                }
            } catch (error: Exception) {
                val message = error.message ?: error.javaClass.simpleName
                // 失败回滚：解压失败时删除半成品目录，指针不动即保持上一版本。
                versionDirectoryName(remote.version)?.let { name ->
                    runCatching { confinedChild(versionsDir, "$name.staging")?.deleteRecursively() }
                    runCatching { confinedChild(stagingDir, "$name.zip")?.delete() }
                }
                post(listener) { it.onFailure("数据包更新失败：$message") }
            }
        }
    }

    // ---------------------------------------------------------------- 分步 API

    data class StagedPack(val version: String, val directory: File)

    /**
     * 下载并解压到 versions/<version>.staging，校验版本号与文件清单大小。
     * 不切换生效版本，便于调用方先做预检。
     */
    fun stage(remote: RemotePack, progress: (Float, String) -> Unit): StagedPack {
        require(remote.minAppVersionCode <= installedVersionCode()) { "数据包要求更新的主程序版本" }
        require(remote.encoding == "zip" || remote.encoding == "base64") { "不支持的数据包编码：${remote.encoding}" }
        val version = requireNotNull(versionDirectoryName(remote.version)) { "数据包版本号无效" }
        ensureDirs()
        val zipFile = requireNotNull(confinedChild(stagingDir, "$version.zip")) { "数据包下载位置无效" }
        downloadTo(remote.url, zipFile, remote.sizeBytes, progress)
        progress(0.72f, "正在解压数据包")
        val extractDir = requireNotNull(confinedChild(versionsDir, "$version.staging")) { "数据包解压目录无效" }
        if (extractDir.exists()) extractDir.deleteRecursively()
        val input = zipFile.inputStream()
        val zipInput = if (remote.encoding == "base64") android.util.Base64InputStream(input, android.util.Base64.DEFAULT) else input
        val files = SafeZip.extract(zipInput, extractDir)
        progress(0.86f, "正在校验文件清单")
        verifyManifest(extractDir, files)
        val finalDir = requireNotNull(confinedChild(versionsDir, version)) { "数据包版本目录无效" }
        if (finalDir.exists()) finalDir.deleteRecursively()
        require(extractDir.renameTo(finalDir)) { "无法将数据包切换到版本目录" }
        zipFile.delete()
        return StagedPack(remote.version, finalDir)
    }

    /** 切换生效版本；旧版本保留以便回滚。 */
    fun activate(version: String) {
        ensureDirs()
        val dir = requireNotNull(versionDirectory(version)) { "数据包版本目录无效" }
        require(dir.isDirectory) { "版本目录不存在：$version" }
        val previous = readState()
        writeState(
            State(
                currentVersion = version,
                previousVersion = previous.currentVersion.takeIf { it.isNotEmpty() && it != version } ?: BUILTIN_VERSION,
                updatedAtMs = System.currentTimeMillis(),
                pendingRestart = true,
            ),
        )
        prefs.edit().putBoolean(KEY_PENDING_RESTART, true).apply()
        val keep = buildSet {
            add(dir.name)
            versionDirectoryName(previous.currentVersion)?.let { add(it) }
        }
        pruneOldVersions(keep)
    }

    /** 回滚到上一版本；没有历史版本时返回 false。 */
    fun rollback(): Boolean {
        val state = readState()
        val previous = state.previousVersion ?: return false
        if (previous != BUILTIN_VERSION && versionDirectory(previous)?.isDirectory != true) return false
        writeState(
            State(
                currentVersion = if (previous == BUILTIN_VERSION) "" else previous,
                previousVersion = state.currentVersion.takeIf { it.isNotEmpty() },
                updatedAtMs = System.currentTimeMillis(),
                pendingRestart = true,
            ),
        )
        prefs.edit().putBoolean(KEY_PENDING_RESTART, true).apply()
        return true
    }

    /** 标记已重启过，清除"重启生效"提示。 */
    fun clearRestartHint() {
        prefs.edit().putBoolean(KEY_PENDING_RESTART, false).apply()
    }

    fun pendingRestartHint(): Boolean = prefs.getBoolean(KEY_PENDING_RESTART, false)

    /**
     * 消费“重启生效”提示：为 true 时清标记并返回 true，表示本进程已进入新版本。
     * 主代理应在 onCreate 里调用一次（可用 clearRestartHint 代替，二者等价）。
     */
    fun consumeRestartHint(): Boolean {
        if (!pendingRestartHint()) return false
        clearRestartHint()
        return true
    }

    // ---------------------------------------------------------------- 重启闭环

    /** 当前进程是否可自动重启（能解析到本应用的启动 Intent）。 */
    fun canRestartNow(context: Context = appContext): Boolean =
        context.packageManager.getLaunchIntentForPackage(context.packageName) != null

    /**
     * 立即重启桌面：用 AlarmManager 精确闹钟（RTC，约 400ms 后）拉起 MainActivity 的
     * 启动 Intent（NEW_TASK | CLEAR_TASK），随后立即杀死当前进程，由系统闹钟在新进程中重建桌面。
     * 若精确闹钟抛 SecurityException（未授予精确闹钟权限）或没有 AlarmManager，
     * 回退到主线程 Handler.postDelayed 再启动并 kill。
     */
    fun restartDesktopNow(context: Context = appContext) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val scheduled = runCatching {
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pending = PendingIntent.getActivity(
                context,
                RESTART_REQUEST_CODE,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            alarm.setExactAndAllowWhileIdle(
                AlarmManager.RTC,
                System.currentTimeMillis() + RESTART_DELAY_MS,
                pending,
            )
            true
        }.getOrDefault(false)
        if (!scheduled) {
            // 回退：延迟后先拉起桌面再结束本进程，保证桌面能重新出现。
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { context.startActivity(launch) }
                Process.killProcess(Process.myPid())
            }, RESTART_DELAY_MS)
            return
        }
        Process.killProcess(Process.myPid())
    }

    /**
     * 稍后重启：延迟 [delayMs] 毫秒后在主线程拉起桌面并结束当前进程。
     * 用于“稍后”按钮或下载完成后自动重启的宽限期。
     */
    fun scheduleRestart(context: Context = appContext, delayMs: Long) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val safeDelay = delayMs.coerceIn(0L, MAX_RESTART_DELAY_MS)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching { context.startActivity(launch) }
            Process.killProcess(Process.myPid())
        }, safeDelay)
    }

    /** 移除某个已安装版本（当前生效版本不可删）。 */
    fun discard(version: String): Boolean {
        val dir = versionDirectory(version) ?: return false
        if (dir.name == versionDirectoryName(currentVersion())) return false
        return dir.deleteRecursively()
    }

    fun installedVersions(): List<String> {
        val list = versionsDir.listFiles()?.filter { it.isDirectory && !it.name.endsWith(".staging") }.orEmpty()
        return list.sortedByDescending { it.name }.map { it.name }
    }

    // ---------------------------------------------------------------- APK 兼容

    /**
     * 数据包内声明了 apk 更新地址时，作为传统安装包更新入口的提示文案。
     * 真正的下载安装由系统 PackageInstaller / 浏览器完成，本类不代持安装权。
     */
    fun apkUpdateHint(): String? = readConfig()?.optJSONObject("apkUpdate")?.let { json ->
        val version = json.optString("versionName").trim()
        val url = json.optString("url").trim()
        if (version.isEmpty() || url.isEmpty()) null else "安装包更新可用：$version · $url"
    }

    /** 可下载的安装包更新信息。 */
    data class ApkUpdate(
        val version: String,
        val url: String,
        val size: Long,
        val notes: String,
    )

    data class ApkCheckResult(val update: ApkUpdate?, val message: String)

    /** 从 GitHub Release 按设备架构和版本码选择安装包更新。 */
    fun apkUpdateAvailable(testChannel: Boolean): ApkCheckResult {
        val releases = JSONArray(httpGetText(RELEASES_URL))
        val deviceAbis = android.os.Build.SUPPORTED_ABIS.toList()
        val candidates = mutableListOf<Pair<ApkUpdate, Long>>()
        for (index in 0 until releases.length()) {
            val release = releases.getJSONObject(index)
            if (release.optBoolean("draft")) continue
            val version = release.optString("tag_name").trim().removePrefix("v")
            if (version.isEmpty()) continue
            val prerelease = release.optBoolean("prerelease") ||
                Regex("(?i)(alpha|beta|rc)").containsMatchIn(version)
            if (!testChannel && prerelease) continue
            val assets = release.optJSONArray("assets") ?: continue
            val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
                .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
            val asset = deviceAbis.firstNotNullOfOrNull { abi ->
                apks.firstOrNull { apk ->
                    val name = apk.optString("name").lowercase()
                    name.contains(abi.lowercase()) && (abi != "x86" || !name.contains("x86_64"))
                }
            } ?: apks.firstOrNull { apk ->
                val name = apk.optString("name").lowercase()
                name.contains("universal") || listOf("arm64", "armeabi", "x86", "aarch64").none(name::contains)
            } ?: continue
            val name = asset.optString("name")
            val code = Regex("(?i)(?:^|[-_.])vc(\\d+)(?:[-_.]|$)").find(name)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val url = asset.optString("browser_download_url").trim()
            if (url.isEmpty()) continue
            candidates += ApkUpdate(version, url, asset.optLong("size", 0L), release.optString("body").trim().take(240)) to code
        }
        if (candidates.isEmpty()) return ApkCheckResult(null, "当前通道尚无适合本设备的安装包")
        val selected = candidates.maxByOrNull { it.second }!!
        val installed = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val installedCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(installed)
        val newer = selected.second > installedCode
        if (!newer) return ApkCheckResult(null, "安装包已是最新版本：${installed.versionName}")
        return ApkCheckResult(selected.first, "发现安装包 ${selected.first.version}")
    }

    /** 下载安装包到指定文件，供设置页交给系统安装器。 */
    fun downloadApkTo(update: ApkUpdate, target: File, progress: (Float, String) -> Unit) {
        downloadTo(update.url, target, update.size, progress)
    }

    // ---------------------------------------------------------------- 内部实现

    private fun downloadTo(urlText: String, target: File, expectedSize: Long, progress: (Float, String) -> Unit) {
        val connection = (URL(urlText).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", "application/zip,application/octet-stream,*/*")
        }
        try {
            connection.connect()
            val code = connection.responseCode
            require(code in 200..299) { "HTTP $code" }
            val declared = connection.contentLengthLong
            require(declared <= MAX_PACK_BYTES || declared < 0) { "数据包超过上限" }
            val total = if (declared > 0) declared else expectedSize
            target.parentFile?.mkdirs()
            var received = 0L
            var lastFraction = -1f
            connection.inputStream.use { input ->
                FileOutputStream(target).buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        received += read
                        require(received <= MAX_PACK_BYTES) { "数据包超过上限" }
                        output.write(buffer, 0, read)
                        if (total > 0) {
                            val fraction = (received.toFloat() / total * 0.7f).coerceIn(0f, 0.7f)
                            if (fraction - lastFraction >= 0.01f) {
                                lastFraction = fraction
                                progress(fraction, "已下载 ${received / 1024 / 1024}MB / ${total / 1024 / 1024}MB")
                            }
                        }
                    }
                }
            }
            // 体积校验：只比大小，不做哈希。
            if (expectedSize > 0) require(received == expectedSize) { "数据包大小不匹配：$received / $expectedSize" }
            if (declared > 0) require(received == declared) { "数据包传输不完整" }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 校验 pack.json 声明的文件清单与解压结果一致（存在性 + 大小）。
     * 数据包没有 pack.json 时退化为基本完整性检查：至少有一个文件且根目录可读。
     */
    private fun verifyManifest(extractDir: File, written: List<File>) {
        require(written.isNotEmpty()) { "数据包为空" }
        val manifestFile = File(extractDir, "pack.json").takeIf { it.isFile }
            ?: File(extractDir, "manifest.json").takeIf { it.isFile }
        if (manifestFile != null) {
            val json = JSONObject(manifestFile.readText())
            val declaredVersion = json.optString("version").trim()
            json.optJSONArray("files")?.let { files: JSONArray ->
                val includesManifest = (0 until files.length()).any { index ->
                    files.optJSONObject(index)?.optString("path")?.trim()?.trimStart('/') == manifestFile.name
                }
                require(written.size == files.length() + (if (includesManifest) 0 else 1)) { "数据包文件数量与清单不符" }
                val paths = HashSet<String>()
                for (index in 0 until files.length()) {
                    val entry = files.optJSONObject(index) ?: throw IllegalStateException("非法清单条目：$index")
                    val path = entry.optString("path").trim().trimStart('/')
                    if (path.isEmpty() || path.contains("..") || !paths.add(path)) throw IllegalStateException("非法或重复清单路径：$path")
                    val file = File(extractDir, path)
                    if (!file.isFile) throw IllegalStateException("数据包缺少文件：$path")
                    val expected = entry.optLong("size", -1L)
                    if (expected >= 0 && file.length() != expected) {
                        throw IllegalStateException("文件大小不符：$path ${file.length()} / $expected")
                    }
                }
            }
            if (declaredVersion.isNotEmpty()) {
                val dirVersion = extractDir.name.removeSuffix(".staging")
                if (versionDirectoryName(declaredVersion) != dirVersion) {
                    throw IllegalStateException("数据包版本不一致：声明 $declaredVersion，目录 $dirVersion")
                }
            }
            if (json.optInt("minAppVersionCode", 0) > installedVersionCode()) {
                throw IllegalStateException("数据包要求更新的主程序版本")
            }
        }
    }

    private fun pruneOldVersions(keep: Set<String>) {
        versionsDir.listFiles()?.forEach { dir ->
            if (dir.isDirectory && dir.name !in keep && !dir.name.endsWith(".staging")) {
                confinedChild(versionsDir, dir.name)?.deleteRecursively()
            }
        }
    }

    private fun versionDirectory(version: String): File? =
        versionDirectoryName(version)?.let { confinedChild(versionsDir, it) }

    private fun ensureDirs() {
        versionsDir.mkdirs()
        stagingDir.mkdirs()
    }

    /** 规范化数据包内相对路径；拒绝绝对路径与路径穿越。 */
    private fun normalizeRel(relPath: String): String? {
        val rel = relPath.trim().replace('\\', '/').trimStart('/')
        if (rel.isEmpty() || rel.contains("..")) return null
        return rel
    }

    private fun installedVersionCode(): Long = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(
        appContext.packageManager.getPackageInfo(appContext.packageName, 0),
    )

    private fun readState(): State {
        val json = runCatching { JSONObject(pointerFile.readText()) }.getOrNull()
            ?: return State("", null, 0L, pendingRestartHint())
        return State(
            currentVersion = json.optString("current").trim(),
            previousVersion = json.optString("previous").trim().ifEmpty {
                if (json.optString("current").isNotEmpty()) BUILTIN_VERSION else null
            },
            updatedAtMs = json.optLong("updatedAt", 0L),
            pendingRestart = pendingRestartHint(),
        )
    }

    private fun writeState(state: State) {
        root.mkdirs()
        val json = JSONObject().apply {
            put("current", state.currentVersion)
            put("previous", state.previousVersion ?: "")
            put("updatedAt", state.updatedAtMs)
        }
        val tmp = File(root, "active.json.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(pointerFile)) {
            pointerFile.writeText(json.toString())
            tmp.delete()
        }
    }

    private fun httpGetText(urlText: String): String {
        val connection = (URL(urlText).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", "application/json,*/*")
            setRequestProperty("User-Agent", "Androiddesktop")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun post(listener: Listener, block: (Listener) -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { block(listener) }
    }

    companion object {
        private const val PREFS = "androiddesktop.datapack"
        const val DEFAULT_CHANNEL_URL = "https://github.com/nekobyran/Androiddesktop/releases/latest/download/neko-update-channel.json"
        private const val RELEASES_URL = "https://api.github.com/repos/nekobyran/Androiddesktop/releases?per_page=100"
        private const val KEY_PENDING_RESTART = "pending_restart_v1"
        private const val MAX_PACK_BYTES = 512L * 1024 * 1024
        private const val RESTART_REQUEST_CODE = 0x0D47A1
        private const val RESTART_DELAY_MS = 400L
        private const val MAX_RESTART_DELAY_MS = 24L * 60 * 60 * 1000
        private val SEQUENCE = AtomicInteger(1)

        const val BUILTIN_VERSION = "@builtin"

        /** 返回可用于单个文件名的版本标签。 */
        fun safeVersion(version: String): String = versionDirectoryName(version) ?: "unknown"

        private fun versionDirectoryName(version: String): String? =
            version.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
                .takeUnless { it.isEmpty() || it == "." || it == ".." }

        /** 仅接受命名位置和解析位置都指向目标目录直接子项的路径。 */
        private fun confinedChild(directory: File, name: String): File? {
            val file = File(directory, name).absoluteFile
            if (name.isEmpty() || file.parentFile != directory.absoluteFile) return null
            return runCatching {
                val attributes = try {
                    Os.lstat(file.path)
                } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.ENOENT) throw error
                    null
                }
                if (attributes != null && OsConstants.S_ISLNK(attributes.st_mode)) return@runCatching null
                val resolved = file.canonicalFile
                file.takeIf { resolved.parentFile == directory.canonicalFile && resolved.name == name }
            }.getOrNull()
        }

        /**
         * 点分段版本比较：数字段按数值比较，非数字段按字符串比较。
         * 比较结果 > 0 表示 [a] 更新。
         */
        fun compareVersion(a: String, b: String): Int {
            if (a.isEmpty() && b.isEmpty()) return 0
            if (b.isEmpty()) return 1
            if (a.isEmpty()) return -1
            val left = a.split('.', '-', '_')
            val right = b.split('.', '-', '_')
            val size = maxOf(left.size, right.size)
            for (index in 0 until size) {
                val l = left.getOrNull(index) ?: "0"
                val r = right.getOrNull(index) ?: "0"
                val ln = l.toLongOrNull()
                val rn = r.toLongOrNull()
                val compared = when {
                    ln != null && rn != null -> ln.compareTo(rn)
                    else -> l.compareTo(r, ignoreCase = true)
                }
                if (compared != 0) return compared
            }
            return 0
        }
    }
}

/**
 * 软件详情和独立的数据包、安装包更新操作。
 *
 * 主代理只需在设置页某个分类里 `addView(DataPackSettingsView(context, updater,
 * onMessage = { updateConsole(it) }))` 即可接入，无需再写更新逻辑。
 */
class DataPackSettingsView(
    context: Context,
    private val updater: DataPackUpdater = DataPackUpdater(context),
    private val onMessage: (String) -> Unit = {},
    /** 需求 15：数据包 web/ 目录存在入口页时，允许直接用内置 WebView 打开，验证数据包真的生效。 */
    private val onOpenPackWeb: ((String) -> Unit)? = null,
    private val onInstallApk: ((File) -> Boolean)? = null,
) : LinearLayout(context) {

    private val hostContext: Context = context.applicationContext
    private val stateView = TextView(context)
    /** callee：数据包内容摘要（config / web / scripts 是否真的存在），避免“装上了但没用上”。 */
    private val contentView = TextView(context)
    private val packWebButton: MaterialButton
    private val progress = LinearProgressIndicator(context)
    private val primaryButton: MaterialButton
    private val rollbackButton: MaterialButton
    private val apkStateView = TextView(context)
    private val apkButton: MaterialButton
    private val restartRow: LinearLayout
    private val restartNowButton: MaterialButton
    private val restartLaterButton: MaterialButton
    private var remote: DataPackUpdater.RemotePack? = null
    private val autoResultView = TextView(context)
    private var apkRequestId = 0L
    private var observedChannelRevision = channelRevision()
    private lateinit var channelButton: MaterialButton

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(
            Material3Tokens.SurfaceContainer,
            dp(20),
            ColorUtils.setAlphaComponent(Material3Tokens.Outline, 40),
            1,
        )
        setPadding(dp(16), dp(12), dp(16), dp(14))

        addSoftwareDetails()
        addView(TextView(context).apply {
            text = "数据包更新"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
        })
        addView(TextView(context).apply {
            text = "数据包可独立更新资源和配置，应用后重启桌面生效。"
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(4), 0, dp(8))
        })

        stateView.apply {
            textSize = 12f
            setTextColor(Material3Tokens.Primary)
            setPadding(0, 0, 0, dp(8))
        }
        addView(stateView)
        contentView.apply {
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, 0, 0, dp(8))
        }
        addView(contentView)

        packWebButton = actionButton("打开数据包 Web 应用") {
            val entry = DataPackRuntimeConsumer(hostContext).dataPackWebEntry() ?: return@actionButton
            onOpenPackWeb?.invoke(entry.absolutePath)
                ?: onMessage("数据包 Web 入口：${entry.absolutePath}")
        }.apply { visibility = View.GONE }
        addView(packWebButton)

        progress.apply {
            isIndeterminate = false
            max = 100
            visibility = View.GONE
            trackThickness = dp(4)
            progressTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
            setPadding(0, dp(8), 0, 0)
        }
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        primaryButton = actionButton("检查数据包更新") { onPrimaryAction() }
        rollbackButton = actionButton("回滚上一版本", secondary = true) { rollback() }
        actions.addView(primaryButton)
        actions.addView(rollbackButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        addView(actions)

        // 数据包更新成功后的“立即重启 / 稍后”闭环（默认隐藏，由 onResult 触发显示）。
        restartRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        restartNowButton = actionButton("立即重启桌面") {
            restartRow.visibility = View.GONE
            onMessage("正在重启桌面以应用数据包…")
            updater.restartDesktopNow(hostContext)
        }
        restartLaterButton = actionButton("稍后重启", secondary = true) {
            restartRow.visibility = View.GONE
            // 稍后：延迟 60 秒再自动拉起桌面并结束当前进程。
            onMessage("已安排 60 秒后自动重启桌面")
            updater.scheduleRestart(hostContext, 60_000L)
        }
        restartRow.addView(restartNowButton)
        restartRow.addView(restartLaterButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        addView(restartRow)

        addView(TextView(context).apply {
            text = "安装包更新（APK）"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            setPadding(0, dp(16), 0, dp(2))
        })
        apkStateView.apply {
            text = "检查当前通道的安装包版本。"
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, 0, 0, dp(6))
        }
        addView(apkStateView)
        apkButton = actionButton("检查安装包更新", secondary = true) { onApkCheck() }
        addView(apkButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        refreshState()
    }

    private fun addSoftwareDetails() {
        addView(android.widget.ImageView(context).apply {
            setImageDrawable(context.packageManager.getApplicationIcon(context.applicationInfo))
            contentDescription = "Androiddesktop 软件图标"
        }, LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(TextView(context).apply {
            text = "Androiddesktop"
            gravity = Gravity.CENTER
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            setPadding(0, dp(8), 0, dp(4))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        addDetailText("APK 版本号", installed.versionName.orEmpty())

        channelButton = actionButton("", secondary = true) {}
        updateChannelLabel()
        channelButton.setOnClickListener {
            val selected = if (SoftwareUpdateSchedule.isTestChannel(hostContext)) 1 else 0
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("更新通道")
                .setSingleChoiceItems(arrayOf("稳定", "测试（含 alpha、beta）"), selected) { dialog, which ->
                    val prefs = SoftwareUpdateSchedule.preferences(hostContext)
                    val testChannel = which == 1
                    if (SoftwareUpdateSchedule.isTestChannel(hostContext) != testChannel) {
                        prefs.edit()
                            .putBoolean(SoftwareUpdateSchedule.KEY_TEST, testChannel)
                            .putLong(SoftwareUpdateSchedule.KEY_CHANNEL_REVISION, channelRevision() + 1)
                            .putLong(SoftwareUpdateSchedule.KEY_CHECKED_AT, 0L)
                            .apply()
                        (hostContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                            .cancel(SoftwareUpdateSchedule.UPDATE_NOTIFICATION_ID)
                        syncApkChannel()
                    }
                    updateChannelLabel()
                    dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        addView(channelButton)

        val prefs = SoftwareUpdateSchedule.preferences(hostContext)
        val autoSwitch = com.google.android.material.materialswitch.MaterialSwitch(context).apply {
            text = "自动检查更新"
            setTextColor(Material3Tokens.OnSurface)
            isChecked = prefs.getBoolean(SoftwareUpdateSchedule.KEY_ENABLED, false)
        }
        addView(autoSwitch)
        val intervalButton = actionButton("", secondary = true) {}
        fun updateIntervalLabel() {
            val interval = prefs.getLong(SoftwareUpdateSchedule.KEY_INTERVAL, SoftwareUpdateSchedule.DEFAULT_INTERVAL)
            val index = SoftwareUpdateSchedule.INTERVALS.indexOf(interval).coerceAtLeast(0)
            intervalButton.text = "检查周期：" + SoftwareUpdateSchedule.INTERVAL_LABELS[index]
        }
        updateIntervalLabel()
        intervalButton.setOnClickListener {
            val current = SoftwareUpdateSchedule.INTERVALS.indexOf(
                prefs.getLong(SoftwareUpdateSchedule.KEY_INTERVAL, SoftwareUpdateSchedule.DEFAULT_INTERVAL),
            ).coerceAtLeast(0)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("检查周期")
                .setSingleChoiceItems(SoftwareUpdateSchedule.INTERVAL_LABELS, current) { dialog, which ->
                    runCatching {
                        SoftwareUpdateSchedule.configure(hostContext, autoSwitch.isChecked, SoftwareUpdateSchedule.INTERVALS[which])
                    }.onSuccess { updateIntervalLabel() }
                        .onFailure { onMessage("无法设置自动检查：${it.message}") }
                    dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        addView(intervalButton)
        autoSwitch.setOnCheckedChangeListener { _, enabled ->
            val interval = prefs.getLong(SoftwareUpdateSchedule.KEY_INTERVAL, SoftwareUpdateSchedule.DEFAULT_INTERVAL)
            runCatching { SoftwareUpdateSchedule.configure(hostContext, enabled, interval) }
                .onFailure {
                    onMessage("无法设置自动检查：${it.message}")
                    if (autoSwitch.isChecked) autoSwitch.isChecked = false
                }
        }
        autoResultView.apply {
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(4), 0, dp(8))
        }
        addView(autoResultView)
        refreshAutoResult()

        addView(actionButton("GitHub 仓库", secondary = true) {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/nekobyran/Androiddesktop"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { hostContext.startActivity(intent) }
                .onFailure { onMessage("无法打开仓库：${it.message}") }
        })
        addDetailText("作者", "nekobyran")
        addDetailText("赞助码", "感谢支持")
        addView(android.widget.ImageView(context).apply {
            setImageResource(R.drawable.sponsor)
            contentDescription = "作者赞助二维码"
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }, LayoutParams(dp(200), dp(200)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })
    }

    private fun addDetailText(title: String, value: String) {
        addView(TextView(context).apply {
            text = "$title：$value"
            textSize = 13f
            setTextColor(Material3Tokens.OnSurface)
            setPadding(0, dp(8), 0, dp(4))
        })
    }

    private fun refreshAutoResult() {
        val prefs = SoftwareUpdateSchedule.preferences(hostContext)
        val checked = prefs.getLong(SoftwareUpdateSchedule.KEY_CHECKED_AT, 0L)
        autoResultView.text = if (checked == 0L) "尚无自动检查记录" else {
            val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(checked))
            "上次自动检查：$date\n数据包：${prefs.getString(SoftwareUpdateSchedule.KEY_PACK_STATUS, "")}\n安装包：${prefs.getString(SoftwareUpdateSchedule.KEY_APK_STATUS, "")}"
        }
    }

    private val scheduleListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            SoftwareUpdateSchedule.KEY_CHECKED_AT -> post { if (isAttachedToWindow) refreshAutoResult() }
            SoftwareUpdateSchedule.KEY_CHANNEL_REVISION -> post { if (isAttachedToWindow) syncApkChannel() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        SoftwareUpdateSchedule.preferences(hostContext).registerOnSharedPreferenceChangeListener(scheduleListener)
        syncApkChannel()
        if (!apkButton.isEnabled) resetApkAction("请重新检查安装包更新")
        refreshAutoResult()
    }

    override fun onDetachedFromWindow() {
        apkRequestId++
        SoftwareUpdateSchedule.preferences(hostContext).unregisterOnSharedPreferenceChangeListener(scheduleListener)
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- 安装包更新

    private fun updateChannelLabel() {
        channelButton.text = if (SoftwareUpdateSchedule.isTestChannel(hostContext)) "更新通道：测试（含 alpha）" else "更新通道：稳定"
    }

    private fun channelRevision(): Long =
        SoftwareUpdateSchedule.preferences(hostContext).getLong(SoftwareUpdateSchedule.KEY_CHANNEL_REVISION, 0L)

    private fun resetApkAction(message: String) {
        apkButton.isEnabled = true
        apkButton.text = "检查安装包更新"
        apkButton.setOnClickListener { onApkCheck() }
        apkStateView.text = message
    }

    private fun syncApkChannel() {
        val revision = channelRevision()
        if (revision == observedChannelRevision) return
        observedChannelRevision = revision
        updateChannelLabel()
        apkRequestId++
        resetApkAction("通道已切换，请检查安装包更新")
    }

    private fun isCurrentApkRequest(request: Long, revision: Long): Boolean =
        request == apkRequestId && revision == channelRevision()

    private fun onApkCheck() {
        syncApkChannel()
        val request = ++apkRequestId
        val revision = channelRevision()
        val testChannel = SoftwareUpdateSchedule.isTestChannel(hostContext)
        apkButton.isEnabled = false
        apkStateView.text = "正在检查安装包更新…"
        Thread {
            val result = runCatching { updater.apkUpdateAvailable(testChannel) }
            postUi {
                if (!isCurrentApkRequest(request, revision)) return@postUi
                apkButton.isEnabled = true
                result.onSuccess { checked ->
                    val update = checked.update
                    if (update == null) {
                        apkStateView.text = checked.message
                    } else {
                        apkStateView.text = buildString {
                            append("可用安装包 ${update.version}")
                            if (update.size > 0) append(" · ${update.size / 1024 / 1024}MB")
                            if (update.notes.isNotEmpty()) append(" · ${update.notes}")
                        }
                        apkButton.text = "下载并安装 ${update.version}"
                        apkButton.setOnClickListener { startApkDownload(update, revision) }
                    }
                }.onFailure { error -> apkStateView.text = "检查失败：${error.message}" }
            }
        }.start()
    }

    private fun startApkDownload(update: DataPackUpdater.ApkUpdate, revision: Long) {
        if (revision != channelRevision()) {
            syncApkChannel()
            return
        }
        val request = ++apkRequestId
        apkButton.isEnabled = false
        apkStateView.text = "开始下载安装包 ${update.version}"
        Thread {
            var target: File? = null
            val result = runCatching {
                val directory = File(hostContext.cacheDir, "file_manager_open/datapack")
                directory.mkdirs()
                File.createTempFile("androiddesktop-", ".apk", directory).also { apk ->
                    target = apk
                    updater.downloadApkTo(update, apk) { _, message ->
                        postUi {
                            if (isCurrentApkRequest(request, revision)) apkStateView.text = message
                        }
                    }
                }
            }
            if (result.isFailure) target?.delete()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!isAttachedToWindow || !isCurrentApkRequest(request, revision)) {
                    result.getOrNull()?.delete()
                    return@post
                }
                apkButton.isEnabled = true
                result.onSuccess { apk ->
                    val handoff = runCatching {
                        if (onInstallApk?.invoke(apk) == true) {
                            "已交给桌面安装界面，请按提示完成安装 ${update.version}"
                        } else {
                            val uri = FileProvider.getUriForFile(
                                hostContext,
                                "${hostContext.packageName}.fileprovider",
                                apk,
                            )
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            hostContext.startActivity(intent)
                            "已交给系统安装器，请确认安装 ${update.version}"
                        }
                    }
                    resetApkAction(handoff.getOrElse { error ->
                        "安装包已下载，但无法打开安装界面：${error.message ?: error.javaClass.simpleName}"
                    })
                }.onFailure { error ->
                    resetApkAction("安装包下载失败：${error.message}")
                }
            }
        }.start()
    }

    private fun onPrimaryAction() {
        val ready = remote
        if (ready != null) {
            startDownload(ready)
            return
        }
        primaryButton.isEnabled = false
        stateView.text = "正在检查更新…"
        Thread {
            val result = runCatching { updater.check() }
            postUi {
                primaryButton.isEnabled = true
                result.onSuccess { pack ->
                    if (pack == null) {
                        stateView.text = "已是最新版本：${updater.currentVersion().ifEmpty { "内置资源" }}"
                        primaryButton.text = "检查数据包更新"
                    } else {
                        remote = pack
                        stateView.text = "发现新版本 ${pack.version}（当前 ${updater.currentVersion().ifEmpty { "内置" }}）${pack.note.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()}"
                        primaryButton.text = "下载并应用 ${pack.version}"
                    }
                }.onFailure { error ->
                    stateView.text = "检查失败：${error.message}"
                }
            }
        }.start()
    }

    private fun startDownload(pack: DataPackUpdater.RemotePack) {
        primaryButton.isEnabled = false
        rollbackButton.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        updater.download(pack, object : DataPackUpdater.Listener {
            override fun onProgress(fraction: Float, message: String) {
                progress.progress = (fraction * 100).toInt().coerceIn(0, 100)
                stateView.text = message
            }

            override fun onSuccess(version: String) {
                primaryButton.isEnabled = true
                rollbackButton.isEnabled = true
                progress.visibility = View.GONE
                remote = null
                primaryButton.text = "检查数据包更新"
                refreshState()
                onMessage("数据包 $version 已就绪，重启桌面后生效")
            }

            override fun onResult(result: DataPackUpdater.DataPackUpdateResult) {
                // 新版本已切换且能自动拉起桌面时，展示“立即重启 / 稍后”两个按钮。
                restartRow.visibility = if (result.needsRestart && result.canRestartNow) View.VISIBLE else View.GONE
            }

            override fun onFailure(message: String) {
                primaryButton.isEnabled = true
                rollbackButton.isEnabled = true
                progress.visibility = View.GONE
                stateView.text = "$message（已保持上一版本）"
                onMessage(message)
            }
        })
    }

    private fun rollback() {
        val ok = updater.rollback()
        if (ok) {
            refreshState()
            onMessage("已回滚数据包，重启桌面后生效")
            restartRow.visibility = if (updater.canRestartNow(hostContext)) View.VISIBLE else View.GONE
        } else {
            stateView.text = "没有可回滚的历史版本"
        }
    }

    private fun refreshState() {
        val state = updater.state()
        primaryButton.text = "检查数据包更新"
        remote = null
        restartRow.visibility = View.GONE
        stateView.text = buildString {
            append("当前数据包：")
            append(state.currentVersion.ifEmpty { "内置资源（未安装数据包）" })
            state.previousVersion?.takeIf { it.isNotEmpty() }?.let { append(" · 可回滚到 ${if (it == DataPackUpdater.BUILTIN_VERSION) "内置资源" else it}") }
            if (updater.pendingRestartHint()) append(" · 重启桌面后生效")
        }
        rollbackButton.isEnabled = state.previousVersion?.isNotEmpty() == true
        val runtime = DataPackRuntimeConsumer(hostContext)
        packWebButton.visibility = if (runtime.isActive() && runtime.dataPackWebEntry() != null) View.VISIBLE else View.GONE
        contentView.text = if (!runtime.isActive()) {
            "数据包内容：未安装，全部使用内置资源"
        } else {
            buildString {
                append("数据包内容：config ")
                append(runtime.keys().size)
                append(" 项")
                runtime.dataPackWebEntry()?.let { append(" · web/${it.name}") }
                val scripts = runtime.dataPackScripts()
                if (scripts.isNotEmpty()) append(" · scripts ${scripts.size} 个")
            }
        }
    }

    private fun actionButton(text: String, secondary: Boolean = false, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            this.text = text
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(42)
            cornerRadius = dp(14)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(14), 0, dp(14), 0)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (secondary) ColorUtils.setAlphaComponent(Material3Tokens.SecondaryContainer, 220)
                else Material3Tokens.PrimaryContainer,
            )
            setTextColor(if (secondary) Material3Tokens.OnSurface else Material3Tokens.OnPrimaryContainer)
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

    private fun postUi(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (isAttachedToWindow) block()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
