package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * 自有应用市场仓库读取器。
 *
 * 思路来源（需求 16 / 文档注释）：
 *  - 仅参考 LANZOUPLUS 项目的「静态仓库 + 客户端本地解析」这一思路，
 *    未复制或改写其任何代码、协议或资源；本文件全部为独立实现。
 *  - 仓库就是 GitHub 上的一组静态文件，根上放 index.json 列出全部应用 manifest；
 *  - 客户端只拉 index.json 做列表预览，缓存到本地；
 *  - 用户点安装时才下载应用包到私有目录，web 应用解压成目录并注册为本地桌面应用，
 *  - apk 应用下载后交给桌面安装界面或系统安装器。
 *
 * 后端能力（需求 16 P0）：
 *  - manifest 的 backend 字段为结构化 [AppBackendSpec]（type=linux-script|routes|none）；
 *  - linux-script：应用包内 backend/start.sh 或 backend/server.py，由 Linux(proot) 环境启动；
 *  - routes：应用包内 backend/routes.json，由内置 LoopbackServer 直接处理 GET/POST；
 *  - builtin:// 开头的下载地址表示随包离线示例，安装时由本地模板生成，不需要联网。
 *
 * 这里只使用 HttpURLConnection / org.json，不引入第三方依赖。
 */
class AppMarketRepository(context: Context) {

    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "appmarket")
    private val cacheFile = File(root, "index-cache.json")
    private val packagesDir = File(root, "packages")
    private val appsDir = File(root, "apps")
    private val prefs = appContext.getSharedPreferences("androiddesktop.appmarket", Context.MODE_PRIVATE)
    private val installedPrefs = appContext.getSharedPreferences("androiddesktop.appmarket.installed", Context.MODE_PRIVATE)

    private val io: ExecutorService = Executors.newFixedThreadPool(
        2,
        ThreadFactory { runnable ->
            Thread(runnable, "Androiddesktop-appmarket-${SEQUENCE.getAndIncrement()}").apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
            }
        },
    )

    /** 应用和插件共用官方目录与其中声明的投稿入口。 */
    fun repositoryUrl(): String = DEFAULT_REPOSITORY

    fun submissionUrl(): String {
        val text = cacheFile.takeIf {
            it.isFile && prefs.getString(KEY_CACHE_URL, "") == repositoryUrl()
        }?.readText()
        val declared = text?.let { runCatching { org.json.JSONObject(it).optString("submissionUrl").trim() }.getOrNull() }.orEmpty()
        return declared.takeIf { it.startsWith("https://") } ?: DEFAULT_SUBMISSION_URL
    }

    fun cachedIndex(): AppMarketIndex? {
        val file = cacheFile
        if (!file.isFile || prefs.getString(KEY_CACHE_URL, "") != repositoryUrl()) return null
        return runCatching { AppMarketIndex.parse(file.readText()) }.getOrNull()
    }

    fun cachedUpdatedAtMs(): Long = prefs.getLong(KEY_CACHE_TIME, 0L)

    /** Shared catalog for applications and Agent plugins. Callback runs on the main thread. */
    fun fetchCatalogJson(callback: (String?, String?) -> Unit) {
        val url = repositoryUrl()
        io.execute {
            val result = runCatching {
                if (url.isBlank()) builtinIndexText() ?: error("内置目录不可用")
                else validatedCatalog(httpGetText(url)).also { text ->
                    root.mkdirs()
                    cacheFile.writeText(text)
                    prefs.edit().putLong(KEY_CACHE_TIME, System.currentTimeMillis()).putString(KEY_CACHE_URL, url).apply()
                }
            }
            main { callback(result.getOrNull(), result.exceptionOrNull()?.message) }
        }
    }

    /** Resolve an item URL against the catalog that provided it. */
    fun resolveCatalogUrl(url: String): String = toAbsolute(url)

    /** 读取 apk 内 assets/appmarket/index.json；缺失或解析失败返回 null。 */
    fun builtinIndexText(): String? = runCatching {
        appContext.assets.open(BUILTIN_INDEX_ASSET).bufferedReader().use { it.readText() }
    }.getOrNull()

    /** 内置示例仓库（用于远程地址为空或拉取失败时回退）。 */
    fun builtinIndex(): AppMarketIndex? = builtinIndexText()?.let { text ->
        runCatching { AppMarketIndex.builtin(text) }.getOrNull()?.takeIf { it.apps.isNotEmpty() }
    }

    interface IndexListener {
        fun onLoaded(index: AppMarketIndex)
        fun onError(message: String)
        /** 远程失败但已回退内置示例仓库时的说明；不需要时可不实现。 */
        fun onFallback(message: String) {}
    }

    /**
     * 后台拉取 index.json。
     *  - 远程地址为空时使用内置示例；拉取失败先使用同源缓存，再回退内置示例；
     *  - 回退时通过 onFallback 说明数据来源。
     */
    fun refreshIndex(listener: IndexListener) {
        val url = repositoryUrl()
        io.execute {
            try {
                if (url.isBlank()) {
                    val builtin = builtinIndex() ?: throw IllegalStateException("未配置仓库地址，且内置示例仓库缺失")
                    main {
                        listener.onFallback("使用内置示例仓库（未配置仓库地址）")
                        listener.onLoaded(builtin)
                    }
                    return@execute
                }
                val text = validatedCatalog(httpGetText(url))
                val index = AppMarketIndex.parse(text)
                root.mkdirs()
                cacheFile.writeText(text)
                prefs.edit().putLong(KEY_CACHE_TIME, System.currentTimeMillis()).putString(KEY_CACHE_URL, url).apply()
                main { listener.onLoaded(index) }
            } catch (error: Exception) {
                val cached = cachedIndex()
                val builtin = builtinIndex()
                val fallback = cached ?: builtin
                if (fallback != null) {
                    val label = if (cached != null) "本地缓存" else "内置示例仓库"
                    val message = "使用$label（远程仓库不可用：${error.message ?: error.javaClass.simpleName}）"
                    main {
                        listener.onFallback(message)
                        listener.onLoaded(fallback)
                    }
                } else {
                    val message = error.message ?: error.javaClass.simpleName
                    main { listener.onError("读取应用仓库失败：$message") }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 安装

    data class InstallResult(
        val installed: Boolean,
        val message: String,
        val launchTarget: String? = null,
    )

    interface InstallListener {
        fun onProgress(fraction: Float, message: String)
        fun onFinished(result: InstallResult)
    }

    /**
     * 下载并安装一个应用。
     *  - web：下载 zip 并解压，或下载单文件 HTML 到版本目录，再注册本地入口；
     *  - apk：下载后在主线程交给桌面安装界面或系统安装器。
     */
    fun install(manifest: AppManifest, listener: InstallListener, onInstallApk: ((File) -> Boolean)? = null) {
        io.execute {
            try {
                if (manifest.isApk) {
                    val apk = downloadApk(manifest) { f, m -> main { listener.onProgress(f, m) } }
                    main {
                        val result = try {
                            handOffApk(manifest, apk, onInstallApk)
                        } catch (error: Exception) {
                            InstallResult(false, "无法打开安装界面：${error.message ?: error.javaClass.simpleName}")
                        }
                        listener.onFinished(result)
                    }
                } else {
                    val result = installWeb(manifest) { f, m -> main { listener.onProgress(f, m) } }
                    main { listener.onFinished(result) }
                }
            } catch (error: Exception) {
                val message = error.message ?: error.javaClass.simpleName
                main { listener.onFinished(InstallResult(false, "安装失败：$message")) }
            }
        }
    }

    private fun installWeb(manifest: AppManifest, progress: (Float, String) -> Unit): InstallResult {
        progress(0f, "准备下载 ${manifest.name}")
        val target = File(appsDir, manifest.id)
        val versionName = DataPackUpdater.safeVersion(manifest.version)
        val versionDir = File(target, "$versionName.staging")
        if (versionDir.exists()) versionDir.deleteRecursively()
        if (manifest.downloadUrl.startsWith(BUILTIN_URL_PREFIX)) {
            // 内置示例：不联网，直接在本地生成可运行的示例包（自校验、可离线体验）。
            progress(0.3f, "正在生成内置示例 ${manifest.name}")
            versionDir.mkdirs()
            writeBuiltinSample(manifest, versionDir)
        } else if (manifest.extra.optString("format").equals("html", ignoreCase = true) ||
            manifest.downloadUrl.substringBefore('?').endsWith(".html", ignoreCase = true)) {
            require(!manifest.backend.isEnabled) { "单文件 HTML 不支持后端，请使用应用 ZIP" }
            val entryFile = File(versionDir, manifest.entry.trimStart('/'))
            progress(0.1f, "正在下载 ${manifest.name}")
            download(toAbsolute(manifest.downloadUrl), entryFile, manifest.size) { f, m -> progress(f * 0.9f, m) }
            require(entryFile.length() > 0) { "HTML 应用内容为空" }
        } else {
            val zip = File(packagesDir, "${manifest.id}-${DataPackUpdater.safeVersion(manifest.version)}.zip")
            download(toAbsolute(manifest.downloadUrl), zip, manifest.size) { f, m -> progress(f * 0.7f, m) }
            progress(0.72f, "正在解压 ${manifest.name}")
            SafeZip.extract(zip.inputStream(), versionDir, maxTotalBytes = 256L * 1024 * 1024)
            zip.delete()
        }
        ensureBackendScaffold(versionDir, manifest.backend)
        val entryPath = manifest.entry.trimStart('/')
        require(File(versionDir, entryPath).isFile) { "应用包缺少入口文件：${manifest.entry}" }
        val finalDir = File(target, versionName)
        if (finalDir.exists()) finalDir.deleteRecursively()
        require(versionDir.renameTo(finalDir)) { "无法保存应用版本" }
        val entryFile = File(finalDir, entryPath)
        // 保留新版本，只有成功完成下载和校验后才移除旧版本。
        target.listFiles()?.forEach { dir ->
            if (dir.isDirectory && dir.name != finalDir.name) dir.deleteRecursively()
        }
        markInstalled(manifest, entryFile.absolutePath)
        progress(1f, "${manifest.name} 已安装")
        val backendHint = when {
            manifest.backend.isLinuxScript -> " · 含 Linux 脚本后端"
            manifest.backend.isRoutes -> " · 含内置路由后端"
            else -> ""
        }
        return InstallResult(true, "${manifest.name} 已安装为本地 Web 应用$backendHint", entryFile.absolutePath)
    }

    /** 内置示例应用：优先展开随包示例目录，缺省时按 manifest id 生成最小可运行包。 */
    private fun writeBuiltinSample(manifest: AppManifest, dir: File) {
        val sampleName = manifest.downloadUrl.removePrefix(BUILTIN_URL_PREFIX).substringBefore('?').trim('/')
        val assetDir = bundledSampleDir(sampleName)
        if (assetDir != null) {
            // 需求 16：linux-script 示例需要真实的 backend 脚本，不能靠模板拼装。
            dir.mkdirs()
            copyAssetTree(assetDir, dir)
            dir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("sh", "py") }
                .forEach { runCatching { it.setExecutable(true) } }
            return
        }
        val html = when {
            manifest.id.contains("clock") -> BUILTIN_CLOCK_HTML.replace("{{APP_NAME}}", manifest.name)
            manifest.id.contains("markdown") || manifest.id.contains("note") ->
                BUILTIN_NOTES_HTML.replace("{{APP_NAME}}", manifest.name)
            manifest.backend.isRoutes -> BUILTIN_ROUTES_DEMO_HTML.replace("{{APP_NAME}}", manifest.name)
            else -> BUILTIN_WELCOME_HTML.replace("{{APP_NAME}}", manifest.name)
        }
        File(dir, "index.html").apply { parentFile?.mkdirs() }.writeText(html)
        if (manifest.backend.isRoutes) {
            File(dir, manifest.backend.entry).apply { parentFile?.mkdirs() }.writeText(BUILTIN_ROUTES_JSON)
        }
    }

    /** 随包示例目录（assets/appmarket/samples/<name>）；不存在时返回 null。 */
    private fun bundledSampleDir(name: String): String? {
        if (name.isBlank() || name.contains("..")) return null
        val path = "$BUILTIN_SAMPLES_ASSET/$name"
        val exists = runCatching { appContext.assets.list(path)?.isNotEmpty() == true }.getOrDefault(false)
        return path.takeIf { exists }
    }

    /** 递归复制 assets 子树到应用目录（assets 没有目录遍历 API，按 list 逐层递归）。 */
    private fun copyAssetTree(assetPath: String, target: File) {
        val children = runCatching { appContext.assets.list(assetPath).orEmpty() }.getOrDefault(emptyArray())
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            runCatching {
                appContext.assets.open(assetPath).use { input -> target.outputStream().use(input::copyTo) }
            }
            return
        }
        target.mkdirs()
        children.forEach { child -> copyAssetTree("$assetPath/$child", File(target, child)) }
    }

    /**
     * 按 backend 契约补齐最小脚手架：
     *  - linux-script 但缺 entry：写一个只打印日志的 start.sh 提示用户替换；
     *  - routes 但缺 routes.json：写一个 hello 路由的示例。
     * 不覆盖已有文件。
     */
    private fun ensureBackendScaffold(versionDir: File, backend: AppBackendSpec) {
        when {
            backend.isLinuxScript -> {
                val entry = File(versionDir, backend.entry)
                if (!entry.isFile) {
                    entry.parentFile?.mkdirs()
                    entry.writeText(linuxScriptScaffold(backend.effectivePort))
                    entry.setExecutable(true)
                    // 配套的每连接响应脚本：随包 Alpine 的 busybox 没有 httpd，
                    // 用 nc -lk -e 组一个真正能跑的极简后端，用户改 hello.sh 即可换逻辑。
                    val handler = File(entry.parentFile, "hello.sh")
                    if (!handler.isFile) {
                        handler.writeText(linuxHandlerScaffold())
                        handler.setExecutable(true)
                    }
                }
            }
            backend.isRoutes -> {
                val entry = File(versionDir, backend.entry)
                if (!entry.isFile) {
                    entry.parentFile?.mkdirs()
                    entry.writeText(BUILTIN_ROUTES_JSON)
                }
            }
        }
    }

    /** linux-script 脚手架：容器内用 nc -lk 常驻监听，PORT 由运行时按应用注入。 */
    private fun linuxScriptScaffold(port: Int): String = """
#!/bin/sh
# 由 Androiddesktop 生成：proot/Alpine 容器里的极简后端骨架，改 hello.sh 即可换业务逻辑。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
PORT="${'$'}{PORT:-$port}"
APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
echo "[backend] listen 127.0.0.1:${'$'}PORT (app=${'$'}APP_DIR)"
exec busybox nc -lk -s 127.0.0.1 -p "${'$'}PORT" -e "${'$'}APP_DIR/backend/hello.sh"
""".trimStart()

    /** 每连接执行一次的响应骨架：这里返回后端实时生成的 JSON。 */
    private fun linuxHandlerScaffold(): String = """
#!/bin/sh
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
read -r METHOD TARGET PROTO
CR=$(printf '\r')
while read -r HEADER; do
  HEADER="${'$'}{HEADER%"${'$'}CR"}"
  [ -z "${'$'}HEADER" ] && break
done
NOW="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
BODY="{\"ok\":true,\"pid\":$$,\"method\":\"${'$'}METHOD\",\"path\":\"${'$'}{TARGET:-/}\",\"generatedAt\":\"${'$'}NOW\"}"
printf 'HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s\n' "${'$'}{#BODY}" "${'$'}BODY"
""".trimStart()

    private fun downloadApk(manifest: AppManifest, progress: (Float, String) -> Unit): File {
        progress(0f, "准备下载 ${manifest.name}")
        val apk = File(File(appContext.cacheDir, "file_manager_open/appmarket"), "${manifest.id}-${DataPackUpdater.safeVersion(manifest.version)}.apk")
        download(toAbsolute(manifest.downloadUrl), apk, manifest.size) { f, m -> progress(f * 0.9f, m) }
        val packageName = appContext.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)?.packageName
            ?: throw IllegalStateException("无法读取安装包信息")
        installedPrefs.edit().putString("${manifest.id}.package", packageName).apply()
        progress(0.95f, "下载完成，正在准备安装")
        return apk
    }

    private fun handOffApk(manifest: AppManifest, apk: File, onInstallApk: ((File) -> Boolean)?): InstallResult {
        if (onInstallApk?.invoke(apk) == true) {
            return InstallResult(false, "已交给桌面安装界面，请按提示完成安装 ${manifest.name}")
        }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        return InstallResult(false, "已交给系统安装器，请确认安装 ${manifest.name}")
    }

    private fun download(url: String, target: File, expectedSize: Long, progress: (Float, String) -> Unit) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", "text/html,application/zip,application/vnd.android.package-archive,*/*")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val declared = connection.contentLengthLong
            val total = if (declared > 0) declared else expectedSize
            require(total <= MAX_PACKAGE_BYTES || total <= 0) { "应用包超过上限" }
            target.parentFile?.mkdirs()
            var received = 0L
            var last = -1f
            connection.inputStream.use { input ->
                FileOutputStream(target).buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        received += read
                        require(received <= MAX_PACKAGE_BYTES) { "应用包超过上限" }
                        output.write(buffer, 0, read)
                        if (total > 0) {
                            val fraction = (received.toFloat() / total).coerceIn(0f, 1f)
                            if (fraction - last >= 0.02f) {
                                last = fraction
                                progress(fraction, "已下载 ${received / 1024 / 1024}MB / ${total / 1024 / 1024}MB")
                            }
                        }
                    }
                }
            }
            // 体积校验：只用大小，不做哈希。
            if (expectedSize > 0) require(received == expectedSize) { "应用包大小不匹配：$received / $expectedSize" }
        } finally {
            connection.disconnect()
        }
    }

    // ---------------------------------------------------------------- 已安装状态

    fun isInstalled(manifest: AppManifest): Boolean = installedVersion(manifest) != null

    fun installedPackageName(manifest: AppManifest): String? =
        manifest.extra.optString("packageName").trim().ifEmpty {
            installedPrefs.getString("${manifest.id}.package", "").orEmpty()
        }.takeIf { it.isNotEmpty() }

    fun installedVersion(manifest: AppManifest): String? {
        if (!manifest.isApk) return installedPrefs.getString("${manifest.id}.version", null)
        val packageName = installedPackageName(manifest) ?: return null
        return try {
            val info = appContext.packageManager.getPackageInfo(packageName, 0)
            info.versionName ?: androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info).toString()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            null
        }
    }

    /** 已安装的 web 应用入口文件路径；apk 应用返回 null。 */
    fun installedEntry(manifest: AppManifest): String? =
        installedPrefs.getString("${manifest.id}.entry", null)?.takeIf { File(it).isFile }

    /** 列出全部已安装的 web 应用，供桌面图标注册使用。 */
    fun installedWebApps(): List<InstalledApp> {
        val ids = installedPrefs.all.keys.mapNotNull { key ->
            if (key.endsWith(".version")) key.removeSuffix(".version") else null
        }.toSortedSet()
        return ids.mapNotNull { id ->
            val entry = installedPrefs.getString("$id.entry", null) ?: return@mapNotNull null
            if (!File(entry).isFile) return@mapNotNull null
            InstalledApp(
                id = id,
                name = installedPrefs.getString("$id.name", id) ?: id,
                version = installedPrefs.getString("$id.version", "") ?: "",
                entry = entry,
                icon = installedPrefs.getString("$id.icon", "") ?: "",
                backend = readBackend(id),
            )
        }
    }

    data class InstalledApp(
        val id: String,
        val name: String,
        val version: String,
        val entry: String,
        val icon: String,
        val backend: AppBackendSpec = AppBackendSpec.none(),
    )

    fun uninstall(id: String) {
        File(appsDir, id).deleteRecursively()
        installedPrefs.edit().apply {
            remove("$id.version")
            remove("$id.entry")
            remove("$id.name")
            remove("$id.icon")
            remove("$id.time")
            remove("$id.backendType")
            remove("$id.backendEntry")
            remove("$id.backendPort")
        }.apply()
    }

    private fun markInstalled(manifest: AppManifest, entryOrApkPath: String) {
        installedPrefs.edit()
            .putString("${manifest.id}.version", manifest.version)
            .putString("${manifest.id}.entry", if (manifest.isApk) "" else entryOrApkPath)
            .putString("${manifest.id}.name", manifest.name)
            .putString("${manifest.id}.icon", manifest.icon)
            .putLong("${manifest.id}.time", System.currentTimeMillis())
            .putString("${manifest.id}.backendType", manifest.backend.type)
            .putString("${manifest.id}.backendEntry", manifest.backend.entry)
            .putInt("${manifest.id}.backendPort", manifest.backend.port)
            .apply()
    }

    /** 读取已安装应用的后端契约；缺省为 none。 */
    private fun readBackend(id: String): AppBackendSpec = AppBackendSpec(
        type = installedPrefs.getString("$id.backendType", AppBackendSpec.TYPE_NONE) ?: AppBackendSpec.TYPE_NONE,
        entry = installedPrefs.getString("$id.backendEntry", "") ?: "",
        port = installedPrefs.getInt("$id.backendPort", 0),
    )

    /** 应用包根目录（入口文件的父目录）；不存在时返回 null。 */
    fun appRootOf(entryPath: String): File? {
        val file = File(entryPath)
        if (!file.isFile) return null
        return file.parentFile
    }

    /** 按入口文件反查该应用的后端契约（供运行时面板直接使用）。 */
    fun backendForEntry(entryPath: String): AppBackendSpec {
        val id = installedPrefs.all.entries.firstOrNull { (key, value) ->
            key.endsWith(".entry") && value is String && value == entryPath
        }?.key?.removeSuffix(".entry") ?: return AppBackendSpec.none()
        return readBackend(id)
    }

    /**
     * 列出可在内置编辑器里编辑的文件：index.html、backend/ 下的脚本与路由，以及常见前端源码。
     * 只返回应用包内真实文件，避免编辑器越权访问其他目录。
     */
    fun editableFiles(root: File): List<File> {
        val allowed = setOf("html", "htm", "js", "mjs", "css", "json", "sh", "py", "txt", "md")
        return root.walkTopDown()
            .maxDepth(3)
            .filter { it.isFile && it.extension.lowercase() in allowed }
            .filter { it.name != ".keep" }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
            .toList()
    }

    /** 读取文本文件（限 2MB，防止误开超大文件）。 */
    fun readTextFile(file: File): String {
        require(file.isFile) { "文件不存在：${file.name}" }
        require(file.length() <= 2L * 1024 * 1024) { "文件过大（>2MB），请用外部编辑器修改" }
        return file.readText()
    }

    /** 保存文本并落盘；返回保存后的字节数。 */
    fun saveTextFile(file: File, text: String): Long {
        file.parentFile?.mkdirs()
        file.writeText(text)
        return file.length()
    }

    /** 在应用包内创建 backend 文件（相对路径），返回创建的文件。 */
    fun createBundleFile(root: File, relativePath: String): File {
        val normalized = relativePath.trim().trimStart('/')
        require(normalized.isNotEmpty() && !normalized.contains("..")) { "非法文件路径" }
        val file = File(root, normalized)
        require(file.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "路径越界" }
        file.parentFile?.mkdirs()
        if (!file.isFile) file.createNewFile()
        return file
    }

    /**
     * 用户自建 Web 应用：生成本地模板（index.html），注册到已安装列表。
     * 用户可以直接编辑应用私有目录下的 index.html 实现自己的 Web 功能，
     * 前端统一由软件内置 WebView 承载，不需要任何构建步骤。
     */
    fun createUserWebApp(
        name: String,
        templateHtml: String = DEFAULT_WEB_TEMPLATE,
        backend: AppBackendSpec = AppBackendSpec.none(),
        sourceDirectory: File? = null,
    ): InstalledApp {
        val safeName = name.trim().ifEmpty { "我的 Web 应用" }
        val id = "local.user." + java.util.UUID.randomUUID().toString()
        check(appsDir.isDirectory || appsDir.mkdirs() || appsDir.isDirectory) { "无法创建应用目录" }
        val dir = File(appsDir, id)
        check(dir.mkdir()) { "无法创建应用目录" }
        try {
            if (sourceDirectory != null) {
                require(File(sourceDirectory, "index.html").isFile) { "Web 入口不存在" }
                check(sourceDirectory.copyRecursively(dir, overwrite = true)) { "复制 Web 应用失败" }
            } else {
                File(dir, "index.html").writeText(templateHtml.replace("{{APP_NAME}}", safeName))
                ensureBackendScaffold(dir, backend)
            }
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
        val entry = File(dir, "index.html").absolutePath
        installedPrefs.edit()
            .putString("$id.version", "1.0.0")
            .putString("$id.entry", entry)
            .putString("$id.name", safeName)
            .putString("$id.icon", "")
            .putLong("$id.time", System.currentTimeMillis())
            .putString("$id.backendType", backend.type)
            .putString("$id.backendEntry", backend.entry)
            .putInt("$id.backendPort", backend.port)
            .apply()
        return InstalledApp(id, safeName, "1.0.0", entry, "", backend)
    }

    // ---------------------------------------------------------------- 工具

    private fun toAbsolute(url: String): String {
        val base = repositoryUrl()
        val resolved = if (base.isEmpty()) URL(url) else URL(URL(base), url)
        require(resolved.protocol in setOf("http", "https") && resolved.host.isNotBlank()) { "应用地址须为有效的 HTTP(S) URL" }
        return resolved.toString()
    }

    private fun validatedCatalog(text: String): String {
        val clean = text.trim().removePrefix("\uFEFF")
        val root = if (clean.startsWith("[")) org.json.JSONObject().put("apps", org.json.JSONArray(clean))
            else org.json.JSONObject(clean)
        require(root.optJSONArray("apps") != null || root.optJSONArray("agentPlugins") != null) {
            "目录须包含 apps 或 agentPlugins 数组"
        }
        return root.toString()
    }

    private fun httpGetText(urlText: String): String {
        val connection = (URL(urlText).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", "application/json,*/*")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun main(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(block)
    }

    companion object {
        private const val KEY_CACHE_TIME = "cache_time_v1"
        private const val KEY_CACHE_URL = "cache_url_v1"
        private const val MAX_PACKAGE_BYTES = 256L * 1024 * 1024
        private const val BUILTIN_INDEX_ASSET = "appmarket/index.json"
        private const val BUILTIN_SAMPLES_ASSET = "appmarket/samples"
        private val SEQUENCE = AtomicInteger(1)

        /** 内置离线示例的下载地址前缀：不联网，安装时本地生成。 */
        const val BUILTIN_URL_PREFIX = "builtin://"

        const val DEFAULT_REPOSITORY = "https://gist.githubusercontent.com/nekobyran/fbc0d621e4a5d9b0ccfe1f3b79a321a3/raw/index.json"
        private const val DEFAULT_SUBMISSION_URL = "https://gist.github.com/nekobyran/fbc0d621e4a5d9b0ccfe1f3b79a321a3#comments"

        private val BUILTIN_WELCOME_HTML = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{{APP_NAME}}</title>
<style>
  :root { color-scheme: light dark; }
  body { margin: 0; font-family: system-ui, -apple-system, "Segoe UI", sans-serif;
         background: #14131a; color: #e6e1e5; display: grid; place-items: center; min-height: 100vh; }
  main { padding: 28px 30px; border-radius: 22px; background: #232129; max-width: 560px; }
  h1 { font-size: 21px; margin: 0 0 10px; }
  p { color: #c8c2cf; font-size: 13.5px; line-height: 1.7; }
  code { background: #2f2c38; padding: 1px 6px; border-radius: 6px; }
</style>
</head>
<body>
<main>
  <h1>{{APP_NAME}}</h1>
  <p>这是随包内置的离线示例应用，无需联网即可安装和运行。</p>
  <p>在应用市场点“编辑代码”可以改 <code>index.html</code> 与 <code>backend/*</code>，保存后立即热重载。</p>
</main>
</body>
</html>
""".trimIndent()

        private val BUILTIN_CLOCK_HTML = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{{APP_NAME}}</title>
<style>
  body { margin: 0; height: 100vh; display: grid; place-items: center; background: #0b0b12; }
  #clock { font-family: ui-monospace, "Courier New", monospace; font-size: 64px; letter-spacing: 6px;
           color: #6ef2c3; text-shadow: 0 0 18px rgba(110,242,195,.6); }
</style>
</head>
<body>
<div id="clock">--:--:--</div>
<script>
  function tick() {
    const now = new Date();
    const pad = n => String(n).padStart(2, '0');
    document.getElementById('clock').textContent = pad(now.getHours()) + ':' + pad(now.getMinutes()) + ':' + pad(now.getSeconds());
  }
  tick(); setInterval(tick, 1000);
</script>
</body>
</html>
""".trimIndent()

        private val BUILTIN_NOTES_HTML = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{{APP_NAME}}</title>
<style>
  body { margin: 0; font-family: system-ui, sans-serif; background: #17161d; color: #e6e1e5; }
  header { padding: 16px 20px; font-weight: 600; border-bottom: 1px solid #2c2a34; }
  textarea { width: 100%; height: calc(100vh - 58px); box-sizing: border-box; padding: 18px 20px;
             border: 0; outline: 0; resize: none; background: transparent; color: #e6e1e5;
             font-family: ui-monospace, monospace; font-size: 14px; line-height: 1.7; }
</style>
</head>
<body>
<header>{{APP_NAME}} · 内容保存在本机 localStorage</header>
<textarea id="note" placeholder="在这里记点什么…"></textarea>
<script>
  const area = document.getElementById('note');
  area.value = localStorage.getItem('neko-note') || '';
  area.addEventListener('input', () => localStorage.setItem('neko-note', area.value));
</script>
</body>
</html>
""".trimIndent()

        // 必须使用 LoopbackRoute 真正读取的字段（method/path/status/contentType/body）；
        // 旧示例写成 response: {status,json} 会被解析器忽略，导致 /api/hello 只回 {}。
        private val BUILTIN_ROUTES_JSON = """
{
  "routes": [
    {
      "id": "hello",
      "method": "GET",
      "path": "/api/hello",
      "status": 200,
      "contentType": "application/json; charset=utf-8",
      "body": "{\"ok\":true,\"message\":\"Hello from builtin routes backend\"}"
    },
    {
      "id": "echo",
      "method": "POST",
      "path": "/api/echo",
      "status": 200,
      "contentType": "application/json; charset=utf-8",
      "body": "{\"ok\":true,\"received\":\"${'$'}{body.text}\"}"
    }
  ]
}
""".trimIndent()

        /** 内置 routes 后端示例的首页：直接 fetch /api/hello，验证「页面 + 动态接口」在同一次安装内离线可用。 */
        private val BUILTIN_ROUTES_DEMO_HTML = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{{APP_NAME}}</title>
<style>
  :root { color-scheme: light dark; }
  body { margin: 0; font-family: system-ui, -apple-system, "Segoe UI", sans-serif;
         background: #101018; color: #e6e1e5; display: grid; place-items: center; min-height: 100vh; }
  main { padding: 26px 28px; border-radius: 22px; background: #1f1d26; max-width: 560px; }
  h1 { font-size: 20px; margin: 0 0 10px; }
  p { color: #c8c2cf; font-size: 13px; line-height: 1.7; }
  pre { background: #2a2733; padding: 12px 14px; border-radius: 12px; font-size: 12.5px;
        white-space: pre-wrap; word-break: break-all; }
  code { background: #2f2c38; padding: 1px 6px; border-radius: 6px; }
</style>
</head>
<body>
<main>
  <h1>{{APP_NAME}}</h1>
  <p>这是内置 <code>routes</code> 后端示例：静态页面由 WebView 加载，<code>/api/hello</code> 由
     内置 loopback 按 <code>backend/routes.json</code> 规则直接应答，不需要联网、也无需 Linux 环境。</p>
  <pre id="out">正在请求 /api/hello …</pre>
</main>
<script>
  fetch('/api/hello').then(function(r){ return r.text(); })
    .then(function(t){ document.getElementById('out').textContent = t; })
    .catch(function(e){ document.getElementById('out').textContent = '请求失败: ' + e; });
</script>
</body>
</html>
""".trimIndent()

        private val DEFAULT_WEB_TEMPLATE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{{APP_NAME}}</title>
<style>
  :root { color-scheme: light dark; }
  body { margin: 0; font-family: system-ui, -apple-system, "Segoe UI", sans-serif;
         background: #1c1b1f; color: #e6e1e5; display: grid; place-items: center;
         min-height: 100vh; }
  main { padding: 32px; border-radius: 24px; background: #2b2930; max-width: 520px; }
  h1 { font-size: 22px; margin: 0 0 8px; }
  p { color: #cac4d0; font-size: 14px; line-height: 1.6; }
  button { margin-top: 16px; padding: 10px 18px; border: 0; border-radius: 14px;
           background: #d0bcff; color: #381e72; font-size: 14px; font-weight: 600; }
</style>
</head>
<body>
<main>
  <h1>{{APP_NAME}}</h1>
  <p>这是由 Androiddesktop 生成的本地 Web 应用模板。直接编辑应用私有目录里的
     index.html 即可添加你的 Web 功能，无需任何构建步骤。</p>
  <button onclick="document.querySelector('p').textContent = '已运行 · ' + new Date().toLocaleString()">
    点我测试脚本
  </button>
</main>
</body>
</html>
""".trimIndent()
    }
}
