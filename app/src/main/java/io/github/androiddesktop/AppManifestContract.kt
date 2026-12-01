package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 应用后端描述（需求 16 的正式契约，不只是展示字段）。
 *
 * type 取值：
 *  - `linux-script`：应用包内 `backend/start.sh` 或 `backend/server.py` 之类的启动脚本，
 *    由内置 Linux（proot / Alpine）环境启动真实服务进程，再把 loopback 反代给 WebView；
 *  - `routes`：不依赖 Linux 的轻量后端，由内置 LoopbackServer 按 `backend/routes.json`
 *    的规则处理 GET/POST（返回静态 JSON、模板替换、代理到本地端口）；
 *  - `none`：纯静态 Web 应用。
 *
 * `entry` 是包内相对路径（linux 脚本或 routes.json），`port` 是后端监听端口。
 */
data class AppBackendSpec(
    val type: String = TYPE_NONE,
    val entry: String = "",
    val port: Int = 0,
) {
    val isLinuxScript: Boolean get() = type == TYPE_LINUX_SCRIPT
    val isRoutes: Boolean get() = type == TYPE_ROUTES
    val isEnabled: Boolean get() = type != TYPE_NONE

    /** 端口落到真实可用值：未填或越界时统一 8080，避免 0 端口被误解为“已关闭”。 */
    val effectivePort: Int get() = port.takeIf { it in 1..65535 } ?: DEFAULT_PORT

    /** 面板上展示的一行摘要。 */
    fun summary(): String = when (type) {
        TYPE_LINUX_SCRIPT -> "Linux 脚本后端 · ${entry.ifEmpty { DEFAULT_LINUX_ENTRY }} · :$effectivePort"
        TYPE_ROUTES -> "内置路由后端 · ${entry.ifEmpty { DEFAULT_ROUTES_ENTRY }}"
        else -> "静态 Web 应用（无后端）"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        if (entry.isNotEmpty()) put("entry", entry)
        if (port > 0) put("port", port)
    }

    companion object {
        const val TYPE_NONE = "none"
        const val TYPE_LINUX_SCRIPT = "linux-script"
        const val TYPE_ROUTES = "routes"
        const val DEFAULT_LINUX_ENTRY = "backend/start.sh"
        const val DEFAULT_ROUTES_ENTRY = "backend/routes.json"
        const val DEFAULT_PORT = 8080

        fun none(): AppBackendSpec = AppBackendSpec()

        /** 解析正式 backend 对象。非法路径直接降级为 none，由面板提示而不是崩溃。 */
        fun parse(json: JSONObject?): AppBackendSpec {
            if (json == null) return none()
            val rawType = json.optString("type").trim().lowercase()
            val type = when (rawType) {
                TYPE_LINUX_SCRIPT -> TYPE_LINUX_SCRIPT
                TYPE_ROUTES -> TYPE_ROUTES
                else -> return none()
            }
            val defaultEntry = if (type == TYPE_LINUX_SCRIPT) DEFAULT_LINUX_ENTRY else DEFAULT_ROUTES_ENTRY
            val entry = json.optString("entry").trim().trimStart('/').ifEmpty { defaultEntry }
            if (entry.contains("..")) return none()
            val port = json.optInt("port", 0).let { if (it in 1..65535) it else 0 }
            return AppBackendSpec(type = type, entry = entry, port = port)
        }

        /** 兼容旧 manifest 里的字符串写法（如 `"linux-script"` / `"后端服务"`）。 */
        fun parseLegacy(raw: String): AppBackendSpec {
            val value = raw.trim().lowercase()
            if (value.isEmpty() || value == TYPE_NONE) return none()
            return when {
                value.contains("linux") || value.contains("script") || value.contains("shell") ->
                    AppBackendSpec(TYPE_LINUX_SCRIPT, DEFAULT_LINUX_ENTRY, DEFAULT_PORT)
                value.contains("route") || value.contains("json") || value.contains("内置") ->
                    AppBackendSpec(TYPE_ROUTES, DEFAULT_ROUTES_ENTRY, 0)
                else -> none()
            }
        }
    }
}

/**
 * 自有应用市场的 manifest 契约。
 *
 * 仓库是一个静态目录：根上放 index.json（AppMarketIndex 结构），逐条列出各应用的 manifest。
 * 作者只需把 manifest 与安装包（zip 形式的 web 应用，或 apk）放上 GitHub，不需要搭建服务端。
 * 客户端只读 index.json 做列表预览，用户点安装时才下载真正的应用包。
 */
data class AppManifest(
    /** 稳定身份，建议使用反向域名或 owner/repo 形式，同一仓库内不得重复。 */
    val id: String,
    val name: String,
    val version: String,
    /** web 应用为包内相对入口（如 index.html）；apk 应用可留空。 */
    val entry: String,
    /** 图标地址：仓库内相对路径或 https 直链，允许为空。 */
    val icon: String,
    val permissions: List<String>,
    /** 应用包地址：zip（web 应用）或 apk。也允许仓库内相对路径。 */
    val downloadUrl: String,
    /** 包体字节数，用于下载后的体积校验（不做哈希）。 */
    val size: Long,
    val description: String,
    /** "web" 或 "apk"，缺省按包后缀推断。 */
    val kind: String,
    /** 该应用声明的后端能力；type/entry/port 会真正参与运行时启动。 */
    val backend: AppBackendSpec = AppBackendSpec.none(),
    val author: String = "",
    /** 分类，用于市场面板的分类筛选，例如 "工具" / "娱乐"。 */
    val category: String = "",
    /** 标签，用于搜索与展示。 */
    val tags: List<String> = emptyList(),
    /** 原始 manifest 对象，保留未知字段供后续扩展。 */
    val extra: JSONObject = JSONObject(),
) {
    val isWeb: Boolean get() = kind == KIND_WEB
    val isApk: Boolean get() = kind == KIND_APK

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("version", version)
        put("entry", entry)
        put("icon", icon)
        put("permissions", JSONArray(permissions))
        put("downloadUrl", downloadUrl)
        put("size", size)
        put("description", description)
        if (category.isNotEmpty()) put("category", category)
        if (tags.isNotEmpty()) put("tags", JSONArray(tags))
        put("kind", kind)
        if (backend.isEnabled) put("backend", backend.toJson())
        if (author.isNotEmpty()) put("author", author)
    }

    companion object {
        const val KIND_WEB = "web"
        const val KIND_APK = "apk"

        private val RE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\$")

        /** 解析单条 manifest；缺必填项时返回 null，由调用方跳过而不是整仓库失败。 */
        fun fromJson(json: JSONObject): AppManifest? {
            val id = json.optString("id").trim()
            val name = json.optString("name").trim()
            // 兼容 downloadUrl 与简写的 url 两种写法。
            val downloadUrl = json.optString("downloadUrl").trim().ifEmpty { json.optString("url").trim() }
            if (!RE_ID.matches(id) || name.isEmpty() || downloadUrl.isEmpty()) return null
            val entryRaw = json.optString("entry").trim().trimStart('/')
            val declaredKind = json.optString("kind").trim().lowercase()
            val kind = when {
                declaredKind == KIND_WEB || declaredKind == KIND_APK -> declaredKind
                json.optString("format").trim().equals(KIND_APK, ignoreCase = true) -> KIND_APK
                downloadUrl.substringBefore('?').endsWith(".apk", ignoreCase = true) -> KIND_APK
                else -> KIND_WEB
            }
            if (entryRaw.contains("..")) return null
            val permissions = json.optJSONArray("permissions")?.let { array ->
                buildList {
                    for (index in 0 until array.length()) {
                        val value = array.optString(index).trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }
            }.orEmpty()
            val tags = json.optJSONArray("tags")?.let { array ->
                buildList {
                    for (index in 0 until array.length()) {
                        val value = array.optString(index).trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }
            }.orEmpty()
            val backend = when (val rawBackend = json.opt("backend")) {
                is JSONObject -> AppBackendSpec.parse(rawBackend)
                is String -> AppBackendSpec.parseLegacy(rawBackend)
                else -> AppBackendSpec.none()
            }
            val declaredEntry = if (kind == KIND_WEB && entryRaw.isEmpty()) "index.html" else entryRaw
            return AppManifest(
                id = id,
                name = name,
                version = json.optString("version").trim().ifEmpty { "1.0.0" },
                entry = declaredEntry,
                icon = json.optString("icon").trim(),
                permissions = permissions,
                downloadUrl = downloadUrl,
                size = json.optLong("size", 0L).coerceAtLeast(0L),
                description = json.optString("description").trim(),
                category = json.optString("category").trim(),
                tags = tags,
                kind = kind,
                backend = backend,
                author = json.optString("author").trim(),
                extra = json,
            )
        }
    }
}

/**
 * 仓库 index.json：一个静态文件列出全部应用。
 *
 * 既接受 `{"schema":1,"apps":[...]}` 的新格式，也接受直接是数组的极简格式，
 * 以便作者手写仓库时不用记住外层字段。
 */
data class AppMarketIndex(
    val name: String,
    val description: String,
    val apps: List<AppManifest>,
    /** 是否来自内置 assets 示例仓库（远端不可用时回退）。 */
    val fromBuiltin: Boolean = false,
) {
    companion object {
        fun parse(text: String): AppMarketIndex {
            val trimmed = text.trim().removePrefix("\uFEFF")
            val root = if (trimmed.startsWith("[")) {
                JSONObject().put("apps", JSONArray(trimmed))
            } else {
                JSONObject(trimmed)
            }
            val array = root.optJSONArray("apps") ?: JSONArray()
            val apps = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    AppManifest.fromJson(item)?.let { add(it) }
                }
            }
            return AppMarketIndex(
                name = root.optString("name").trim().ifEmpty { "自有应用市场" },
                description = root.optString("description").trim(),
                apps = apps,
            )
        }

        fun builtin(text: String): AppMarketIndex = parse(text).copy(fromBuiltin = true)
    }
}

/**
 * 极简 zip 展开工具：只接受相对路径，拒绝绝对路径与 `..`，
 * 并且限制单条目与总解压体积，避免仓库里塞入超大压缩包。
 */
object SafeZip {
    const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    fun extract(
        input: InputStream,
        targetDir: File,
        skipEntry: (String) -> Boolean = { false },
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
    ): List<File> {
        require(targetDir.exists() || targetDir.mkdirs()) { "无法创建解压目录" }
        val root = targetDir.canonicalFile
        val written = ArrayList<File>()
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val rawName = entry.name.replace('\\', '/')
                if (entry.isDirectory) {
                    zip.closeEntry()
                    continue
                }
                if (skipEntry(rawName)) {
                    zip.closeEntry()
                    continue
                }
                val normalized = rawName.trimStart('/')
                require(normalized.isNotEmpty() && !normalized.contains("..")) { "非法压缩包路径：$rawName" }
                val outFile = File(root, normalized)
                require(
                    outFile.canonicalPath.startsWith(root.path + File.separator) ||
                        outFile.canonicalPath == root.path,
                ) { "压缩包条目逃出目标目录：$rawName" }
                outFile.parentFile?.let { parent -> require(parent.exists() || parent.mkdirs()) { "无法创建目录" } }
                outFile.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var entryBytes = 0L
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        entryBytes += read
                        total += read
                        require(entryBytes <= MAX_ENTRY_BYTES) { "压缩包条目过大：$rawName" }
                        require(total <= maxTotalBytes) { "压缩包解压体积超限" }
                        output.write(buffer, 0, read)
                    }
                }
                written += outFile
                zip.closeEntry()
            }
        }
        return written
    }
}
