package io.github.androiddesktop

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.zip.ZipInputStream

/**
 * NEKO AGENT 插件（参考 DeepSeek Harness 的“插件贡献工具 + UI”思路）。
 *
 * 安装源支持两种：
 *  1. 单 JSON：{id,name,version,description,theme:{...},html,script,tools:[{name,description,parameters}],provider:{...}}
 *  2. ZIP：根 manifest.json + 可选 panel.html、main.js（其它条目仅在内存读取，不解包到路径）
 *
 * 安全边界：不落盘解压、解压总量上限防 zip bomb、id/工具名 ASCII 白名单、
 * theme 仅接受白名单颜色键且值为 3/6/8 位十六进制，禁止任何 CSS 代码、
 * provider 仅接受公开目录字段，不接受凭据、请求头或登录方式。
 */
internal data class NekoAgentPlugin(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val theme: JSONObject,
    val html: String,
    val script: String,
    val tools: JSONArray,
    val webSearch: Boolean,
    val provider: JSONObject? = null,
    val browser: JSONObject? = null,
)

/** Installed user plugins available to the trusted Web application host. */
object NekoSharedPlugins {
    internal val executionGate = java.util.concurrent.locks.ReentrantReadWriteLock(true)

    internal fun installDisabled(store: NekoAgentPluginStore, candidate: NekoAgentPluginStore.Candidate) {
        require(!candidate.plugin.enabled)
        mutate {
            val gate = executionGate.writeLock()
            gate.lockInterruptibly()
            try {
                store.commit(candidate)
            } finally {
                gate.unlock()
            }
        }
        notifyChanged()
    }
    private val changeListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private val mutations = java.util.concurrent.locks.ReentrantLock(true)

    internal fun <T> mutate(block: () -> T): T {
        mutations.lockInterruptibly()
        try {
            return block()
        } finally {
            mutations.unlock()
        }
    }

    internal fun setEnabled(store: NekoAgentPluginStore, id: String, enabled: Boolean) = mutate {
        check(store.committedList().any { it.id == id }) { "插件不存在" }
        store.setEnabled(id, enabled)
    }

    fun addChangeListener(listener: () -> Unit) { changeListeners.add(listener) }
    fun removeChangeListener(listener: () -> Unit) { changeListeners.remove(listener) }
    fun notifyChanged() { changeListeners.forEach { it() } }

    fun list(context: Context): JSONArray = JSONArray().also { array ->
        NekoAgentPluginStore(context).committedList().filter { it.enabled }.forEach { plugin ->
            val item = JSONObject().put("id", plugin.id).put("name", plugin.name)
                .put("version", plugin.version).put("description", plugin.description)
                .put("theme", plugin.theme).put("html", plugin.html).put("script", plugin.script)
                .put("tools", plugin.tools).put("webSearch", plugin.webSearch)
            plugin.provider?.let { item.put("provider", it) }
            plugin.browser?.let { item.put("browser", it) }
            array.put(item)
        }
    }
}

internal class NekoAgentPluginStore(context: Context) {

    private val dir = File(context.applicationContext.filesDir, DIR_NAME)

    fun list(): List<NekoAgentPlugin> = synchronized(lock) {
        ensureDir()
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty().mapNotNull { readPlugin(it) }.sortedBy { it.name.lowercase() }
    }

    /** Keep the previous package visible until the candidate has actually activated. */
    fun committedList(): List<NekoAgentPlugin> = synchronized(lock) {
        val plugins = list().associateBy { it.id }.toMutableMap()
        pendingCandidate?.let { candidate ->
            plugins.remove(candidate.plugin.id)
            candidate.original?.let { plugins[it.id] = it }
        }
        plugins.values.sortedBy { it.name.lowercase() }
    }

    internal data class Candidate(
        val plugin: NekoAgentPlugin,
        val expectedCurrent: String?,
        val expectedSnapshot: String?,
        val rollback: Boolean,
        val original: NekoAgentPlugin?,
        val originalSnapshot: NekoAgentPlugin?,
    )

    private fun signature(plugin: NekoAgentPlugin?): String? = plugin?.let {
        val value = JSONObject().put("id", it.id).put("name", it.name).put("version", it.version)
            .put("description", it.description).put("enabled", it.enabled).put("theme", it.theme)
            .put("html", it.html).put("script", it.script).put("tools", it.tools)
            .put("webSearch", it.webSearch)
        it.provider?.let { provider -> value.put("provider", provider) }
        it.browser?.let { browser -> value.put("browser", browser) }
        value.toString()
    }

    private fun checkTools(parsed: NekoAgentPlugin, existing: List<NekoAgentPlugin>) {
        val used = HashSet<String>()
        existing.filter { it.id != parsed.id }.forEach { p ->
            toolsOf(p.tools).forEach { used.add(globalToolName(p.id, it.name)) }
        }
        val seen = HashSet<String>()
        toolsOf(parsed.tools).forEach {
            val global = globalToolName(parsed.id, it.name)
            require(seen.add(global)) { "插件内工具重复：$global" }
            require(!used.contains(global)) { "工具名冲突：$global 已被其它插件占用" }
        }
    }

    /** Prepare without changing the installed record, snapshot or tool registry. */
    fun prepare(
        input: InputStream,
        expectedMarketItem: Pair<String, String>? = null,
        repositoryArchive: Boolean = false,
    ): Candidate {
        val parsed = validate(unpack(input, repositoryArchive))
        if (expectedMarketItem != null) {
            require(parsed.id == expectedMarketItem.first && parsed.version == expectedMarketItem.second) {
                "下载的插件 ID 或版本与市场条目不一致"
            }
        }
        return synchronized(lock) {
            val existing = committedList()
            checkTools(parsed, existing)
            val current = existing.firstOrNull { it.id == parsed.id }
            Candidate(parsed.copy(enabled = current?.enabled ?: true), signature(current), null, false, current,
                snapshotFile(parsed.id)?.let { readPlugin(it) })
        }
    }

    fun prepareRollback(id: String): Candidate = synchronized(lock) {
        val snapshot = snapshotFile(id)?.let { readPlugin(it) } ?: error("没有可恢复的版本")
        val current = pluginFile(id)?.let { readPlugin(it) } ?: error("插件不存在")
        Candidate(snapshot.copy(enabled = current.enabled), signature(current), signature(snapshot), true, current, snapshot)
    }

    /** Compare and commit under the same lock used by enable, remove and all other commits. */
    fun commit(candidate: Candidate): NekoAgentPlugin = synchronized(lock) {
        val plugin = candidate.plugin
        val current = pluginFile(plugin.id)?.let { readPlugin(it) }
        check(signature(current) == candidate.expectedCurrent) { "插件在初始化期间已更改，请重试" }
        if (candidate.rollback) {
            val snapshot = snapshotFile(plugin.id)?.let { readPlugin(it) }
            check(signature(snapshot) == candidate.expectedSnapshot) { "回退版本在初始化期间已更改，请重试" }
        }
        checkTools(plugin, list())
        if (current != null) writeSnapshot(current)
        try { writePlugin(plugin) } catch (error: Throwable) {
            if (candidate.originalSnapshot == null) snapshotFile(plugin.id)?.let { AtomicFile(it).delete() }
            else writeSnapshot(candidate.originalSnapshot)
            throw error
        }
        plugin
    }

    /** Restore the pre-commit state if the host disappears before activation acknowledgement. */
    fun restore(candidate: Candidate) = synchronized(lock) {
        val id = candidate.plugin.id
        val current = pluginFile(id)?.let { readPlugin(it) }
        check(signature(current) == signature(candidate.plugin)) { "插件已被其他操作更改，无法恢复" }
        if (candidate.original == null) pluginFile(id)?.let { AtomicFile(it).delete() }
        else writePlugin(candidate.original)
        if (candidate.originalSnapshot == null) snapshotFile(id)?.let { AtomicFile(it).delete() }
        else writeSnapshot(candidate.originalSnapshot)
    }

    fun hasSnapshot(id: String): Boolean = synchronized(lock) { snapshotFile(id)?.exists() == true }

    private fun writeSnapshot(plugin: NekoAgentPlugin) {
        val file = snapshotFile(plugin.id) ?: error("插件 ID 无效")
        ensureDir()
        val content = JSONObject().put("id", plugin.id).put("name", plugin.name).put("version", plugin.version)
            .put("description", plugin.description).put("enabled", plugin.enabled).put("theme", plugin.theme)
            .put("html", plugin.html).put("script", plugin.script).put("tools", plugin.tools)
            .put("browser", plugin.browser)
            .put("webSearch", plugin.webSearch).apply { plugin.provider?.let { put("provider", it) } }.toString()
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(content.toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (error: Throwable) { atomic.failWrite(stream); throw error }
    }

    private fun snapshotFile(id: String): File? = if (!ID_RE.matches(id)) null else File(dir, "$id.previous")

    fun setEnabled(id: String, enabled: Boolean) {
        synchronized(lock) {
            val file = pluginFile(id) ?: return
            val plugin = readPlugin(file) ?: return
            writePlugin(plugin.copy(enabled = enabled))
        }
    }

    fun remove(id: String, expected: NekoAgentPlugin? = null) {
        synchronized(lock) {
            val file = requireNotNull(pluginFile(id))
            val previous = requireNotNull(snapshotFile(id))
            val root = File(requireNotNull(dir.parentFile).canonicalFile, DIR_NAME)
            check(dir.canonicalFile == root) { "插件目录不在应用目录内" }
            for (target in listOf(file, previous)) {
                check(target.canonicalFile == File(root, target.name)) { "插件文件指向其他位置" }
            }
            if (expected != null) check(signature(readPlugin(file)) == signature(expected)) { "插件已更改" }
            if (file.exists()) AtomicFile(file).delete()
            check(!file.exists()) { "无法删除插件" }
            if (previous.exists()) check(previous.delete()) { "无法删除插件快照" }
        }
    }

    // ---- 解包与校验 ----

    private fun unpack(input: InputStream, repositoryArchive: Boolean): JSONObject {
        val bytes = readCapped(input, MAX_TOTAL_BYTES)
        require(bytes.isNotEmpty()) { "插件内容为空" }
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            return readZip(bytes, repositoryArchive)
        }
        require(!repositoryArchive) { "插件仓库未返回 ZIP" }
        val text = String(bytes, Charsets.UTF_8).trim()
        require(text.isNotEmpty()) { "插件 JSON 为空" }
        return runCatching { JSONObject(text) }
            .getOrElse { throw IllegalArgumentException("插件 JSON 解析失败：${it.message}") }
    }

    private fun readZip(bytes: ByteArray, repositoryArchive: Boolean): JSONObject {
        var root: String? = null
        var manifest: JSONObject? = null
        var panelHtml: String? = null
        var mainJs: String? = null
        val seen = HashSet<String>()
        var total = 0L
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val path = entry.name.replace('\\', '/')
                val name = if (repositoryArchive) {
                    val prefix = path.substringBefore('/', "")
                    require(prefix.isNotBlank() && prefix != "." && prefix != ".." &&
                        (root == null || root == prefix)) { "插件仓库根目录不唯一" }
                    root = prefix
                    path.substringAfter('/')
                } else path.trimStart('/')
                val data = readEntry(zip) { remaining -> total + remaining <= MAX_TOTAL_BYTES }
                total += data.size
                if (entry.isDirectory) { zip.closeEntry(); continue }
                if (name.contains("..")) { zip.closeEntry(); continue }
                when (name) {
                    "manifest.json", "panel.html", "main.js" -> {
                        require(seen.add(name)) { "ZIP 条目重复：$name" }
                        when (name) {
                            "manifest.json" -> manifest = JSONObject(String(data, Charsets.UTF_8))
                            "panel.html" -> panelHtml = String(data, Charsets.UTF_8)
                            "main.js" -> mainJs = String(data, Charsets.UTF_8)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        val base = manifest ?: throw IllegalArgumentException("ZIP 缺少根 manifest.json")
        if (!base.has("html")) panelHtml?.let { base.put("html", it) }
        if (!base.has("script")) mainJs?.let { base.put("script", it) }
        return base
    }

    /** 逐块读取当前 ZIP 条目，超出剩余配额立即中止，防 zip bomb。 */
    private fun readEntry(zip: ZipInputStream, fits: (Long) -> Boolean): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var size = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            size += read
            require(fits(size)) { "插件解压体积超限" }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun validate(obj: JSONObject): NekoAgentPlugin {
        require(!obj.has("webSearch") || obj.opt("webSearch") is Boolean) { "webSearch 必须是布尔值" }
        val id = obj.optString("id").trim()
        require(ID_RE.matches(id)) { "非法插件 id（须 ^[a-z][a-z0-9-]{0,27}$）：$id" }
        require(!id.startsWith("official-")) { "official- 前缀保留给内置插件" }
        val html = obj.optString("html", "")
        val script = obj.optString("script", "")
        val theme = validateTheme(obj.optJSONObject("theme"))
        val tools = validateTools(obj.optJSONArray("tools"))
        val provider = if (obj.has("provider")) validateProvider(obj.opt("provider")) else null
        val browser = BrowserManifest.read(obj)
        require(browser != null || html.isNotBlank() || script.isNotBlank() || tools.length() > 0 || theme.length() > 0 || provider != null) {
            "插件至少需要 html、script、tools、theme、browser 或 provider 之一"
        }
        return NekoAgentPlugin(
            id = id,
            name = obj.optString("name").trim().ifBlank { id },
            version = obj.optString("version").trim().ifBlank { "0.0.0" },
            description = obj.optString("description").trim(),
            enabled = true,
            theme = theme,
            html = html,
            script = script,
            tools = tools,
            webSearch = obj.optBoolean("webSearch", false),
            provider = provider,
            browser = browser,
        )
    }

    private fun validateProvider(raw: Any?): JSONObject {
        val provider = raw as? JSONObject ?: throw IllegalArgumentException("provider 必须是对象")
        val keys = provider.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(key in PROVIDER_KEYS) { "provider 非法键：$key" }
        }
        val protocol = provider.opt("protocol") as? String
            ?: throw IllegalArgumentException("provider.protocol 必须是 $PROVIDER_PROTOCOL")
        require(protocol == PROVIDER_PROTOCOL) { "provider.protocol 必须是 $PROVIDER_PROTOCOL" }
        val endpoint = provider.opt("endpoint") as? String
            ?: throw IllegalArgumentException("provider.endpoint 必须是字符串")
        val uri = runCatching { URI(endpoint) }.getOrNull()
        require(uri != null && uri.isAbsolute && uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "provider.endpoint 必须是无用户名、密码、query 或 fragment 的 HTTPS 地址"
        }
        val models = JSONArray()
        if (provider.has("models")) {
            val rawModels = provider.opt("models") as? JSONArray ?: throw IllegalArgumentException("provider.models 必须是数组")
            for (index in 0 until rawModels.length()) {
                val model = rawModels.opt(index) as? String ?: throw IllegalArgumentException("provider.models[$index] 必须是字符串")
                require(MODEL_ID_RE.matches(model)) { "provider.models[$index] 格式无效" }
                models.put(model)
            }
        }
        return JSONObject().put("protocol", protocol).put("endpoint", endpoint).put("models", models)
    }

    private fun validateTheme(raw: JSONObject?): JSONObject {
        val theme = JSONObject()
        raw ?: return theme
        val keys = raw.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(THEME_KEYS.contains(key)) { "theme 非法键：$key" }
            val value = raw.opt(key)
            if (value !is String || !COLOR_RE.matches(value)) {
                throw IllegalArgumentException("theme.$key 必须是 3/6/8 位十六进制颜色")
            }
            theme.put(key, value)
        }
        return theme
    }

    private fun validateTools(raw: JSONArray?): JSONArray {
        val out = JSONArray()
        raw ?: return out
        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: throw IllegalArgumentException("tools[$i] 必须是对象")
            val name = item.optString("name").trim()
            require(TOOL_RE.matches(name)) { "非法工具名（须 ^[a-z][a-z0-9_]{0,24}$）：$name" }
            out.put(
                JSONObject()
                    .put("name", name)
                    .put("description", item.optString("description").trim())
                    .put("parameters", item.optJSONObject("parameters") ?: emptySchema()),
            )
        }
        return out
    }

    private data class ValidatedTool(val name: String, val description: String, val parameters: JSONObject)

    private fun toolsOf(raw: JSONArray): List<ValidatedTool> {
        val list = ArrayList<ValidatedTool>()
        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: continue
            val name = item.optString("name")
            if (!TOOL_RE.matches(name)) continue
            list.add(
                ValidatedTool(name, item.optString("description"), item.optJSONObject("parameters") ?: emptySchema()),
            )
        }
        return list
    }

    private fun emptySchema(): JSONObject =
        JSONObject().put("type", "object").put("properties", JSONObject())

    private fun readCapped(input: InputStream, limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= limit) { "插件包体积超限（>${limit} 字节）" }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    // ---- 持久化 ----

    private fun writePlugin(plugin: NekoAgentPlugin) {
        ensureDir()
        val json = JSONObject()
            .put("id", plugin.id)
            .put("name", plugin.name)
            .put("version", plugin.version)
            .put("description", plugin.description)
            .put("enabled", plugin.enabled)
            .put("theme", plugin.theme)
            .put("html", plugin.html)
            .put("script", plugin.script)
            .put("tools", plugin.tools)
            .put("webSearch", plugin.webSearch)
            .put("browser", plugin.browser)
            .apply { plugin.provider?.let { put("provider", it) } }
        val atomic = AtomicFile(pluginFile(plugin.id)!!)
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
    }

    private fun readPlugin(file: File): NekoAgentPlugin? = runCatching {
        if (!file.exists()) return@runCatching null
        val text = AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        val obj = JSONObject(text)
        val id = obj.optString("id")
        if (!ID_RE.matches(id)) return@runCatching null
        NekoAgentPlugin(
            id = id,
            name = obj.optString("name").ifBlank { id },
            version = obj.optString("version").ifBlank { "0.0.0" },
            description = obj.optString("description"),
            enabled = obj.optBoolean("enabled", true),
            theme = obj.optJSONObject("theme") ?: JSONObject(),
            html = obj.optString("html", ""),
            script = obj.optString("script", ""),
            tools = obj.optJSONArray("tools") ?: JSONArray(),
            webSearch = obj.optBoolean("webSearch", false),
            provider = if (obj.has("provider")) validateProvider(obj.opt("provider")) else null,
            browser = BrowserManifest.read(obj),
        )
    }.getOrNull()

    private fun pluginFile(id: String): File? =
        if (!ID_RE.matches(id)) null else File(dir, "$id.json")

    private fun ensureDir() {
        if (!dir.exists()) dir.mkdirs()
    }

    companion object {
        private val lock = Any()
        private var pendingCandidate: Candidate? = null

        fun beginActivation(candidate: Candidate) = synchronized(lock) {
            check(pendingCandidate == null) { "已有插件正在激活" }
            pendingCandidate = candidate
        }

        fun finishActivation(candidate: Candidate) = synchronized(lock) {
            if (pendingCandidate === candidate) pendingCandidate = null
        }

        private const val DIR_NAME = "neko_agent_plugins"
        private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024
        private const val PROVIDER_PROTOCOL = "openai-compatible"
        internal val ID_RE = Regex("^[a-z][a-z0-9-]{0,27}$")
        internal val TOOL_RE = Regex("^[a-z][a-z0-9_]{0,24}$")
        private val MODEL_ID_RE = Regex("^[A-Za-z0-9._:/-]{1,128}$")
        internal val COLOR_RE = Regex("^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
        private val PROVIDER_KEYS = setOf("protocol", "endpoint", "models")
        internal val THEME_KEYS = setOf(
            "rail", "sidebar", "surface", "panel", "composer", "text",
            "muted", "accent", "accentText", "bubble", "border",
        )

        private fun globalToolName(id: String, local: String): String =
            "plugin_${id.replace('-', '_')}_$local"
    }
}
