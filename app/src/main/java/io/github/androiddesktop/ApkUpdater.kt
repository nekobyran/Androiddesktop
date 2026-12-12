package io.github.androiddesktop

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

internal class ApkUpdater(private val appContext: Context) {
    /** 可下载的安装包更新信息。 */
    data class ApkUpdate(
        val version: String,
        val url: String,
        val size: Long,
        val code: Long,
    )

    data class ApkCheckResult(val update: ApkUpdate?, val message: String)

    /** 从 GitHub Release 按设备架构和版本码选择安装包更新。 */
    fun apkUpdateAvailable(testChannel: Boolean): ApkCheckResult {
        val releases = JSONArray(httpGetText(RELEASES_URL))
        val deviceAbis = android.os.Build.SUPPORTED_ABIS.toList()
        val candidates = mutableListOf<ApkUpdate>()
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
            candidates += ApkUpdate(version, url, asset.optLong("size", 0L), code)
        }
        if (candidates.isEmpty()) return ApkCheckResult(null, "当前通道尚无适合本设备的安装包")
        val selected = candidates.maxByOrNull { it.code }!!
        val installed = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val installedCode = PackageInfoCompat.getLongVersionCode(installed)
        val newer = selected.code > installedCode
        if (!newer) return ApkCheckResult(null, "安装包已是最新版本：${installed.versionName}")
        return ApkCheckResult(selected, "发现安装包 ${selected.version}")
    }

    fun update(revision: Long, progress: (String) -> Unit): String {
        check(updating.compareAndSet(false, true)) { "已有更新正在进行" }
        try {
            val checked = apkUpdateAvailable(SoftwareUpdateSchedule.isTestChannel(appContext))
            val update = checked.update ?: return checked.message
            progress("发现 ${update.version}，正在连接本机无线调试…")
            val bridge = AndroidAdbBridge.get(appContext)
            val probe = bridge.probeShell(8_000L)
            check(probe.shellReady) {
                if (probe.transportConnected) "无线调试不可用，${probe.message}"
                else "请开启本机无线调试并确认 Androiddesktop 已配对"
            }
            val apk = File(appContext.cacheDir, "androiddesktop-update.apk")
            try {
                downloadTo(update.url, apk, update.size, progress)
                val info = appContext.packageManager.getPackageArchiveInfo(apk.path, 0)
                require(info != null && info.packageName == appContext.packageName &&
                    PackageInfoCompat.getLongVersionCode(info) == update.code) {
                    "安装包与本应用或发布版本不符"
                }
                check(SoftwareUpdateSchedule.preferences(appContext)
                    .getLong(SoftwareUpdateSchedule.KEY_CHANNEL_REVISION, 0L) == revision) {
                    "更新通道已切换，请重新更新"
                }
                progress("正在安装 ${update.version}，安装期间应用会退出")
                bridge.installSelfUpdate(apk)
                return "已安装 ${update.version}，请重新打开 Androiddesktop"
            } finally {
                if (apk.exists() && !apk.delete()) android.util.Log.w("ApkUpdater", "无法清理更新缓存")
            }
        } finally {
            updating.set(false)
        }
    }

    private fun downloadTo(urlText: String, target: File, expectedSize: Long, progress: (String) -> Unit) {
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
            require(declared <= MAX_APK_BYTES || declared < 0) { "安装包超过上限" }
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
                        require(received <= MAX_APK_BYTES) { "安装包超过上限" }
                        output.write(buffer, 0, read)
                        if (total > 0) {
                            val fraction = (received.toFloat() / total).coerceIn(0f, 1f)
                            if (fraction - lastFraction >= 0.01f) {
                                lastFraction = fraction
                                progress("已下载 ${(fraction * 100).toInt()}%")
                            }
                        }
                    }
                }
            }
            // 体积校验：只比大小，不做哈希。
            if (expectedSize > 0) require(received == expectedSize) { "安装包大小不匹配：$received / $expectedSize" }
            if (declared > 0) require(received == declared) { "安装包传输不完整" }
        } finally {
            connection.disconnect()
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

    companion object {
        private const val RELEASES_URL = "https://api.github.com/repos/nekobyran/Androiddesktop/releases?per_page=100"
        private const val MAX_APK_BYTES = 512L * 1024 * 1024
        private val updating = AtomicBoolean()
    }
}
