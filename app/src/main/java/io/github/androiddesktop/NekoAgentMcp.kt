package io.github.androiddesktop

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** Streamable HTTP MCP client. Definitions are refreshed explicitly, not on the UI thread. */
internal class NekoAgentMcp(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("neko_agent_mcp", Context.MODE_PRIVATE)
    private val ids = AtomicInteger()
    private val endpoints = LinkedHashMap<String, Endpoint>()
    private class Endpoint(
        val id: String,
        val url: String,
        var toolNames: JSONArray = JSONArray(),
        var session: String = "",
        var version: String = "",
        @Volatile var tools: JSONArray = JSONArray(),
        @Volatile var status: String = "未连接",
        val enabled: Boolean = true,
        @Volatile var resources: HegimiMcpResources? = null,
        var connectedCredential: String? = null,
    )
    init {
        val saved = JSONArray(prefs.getString("servers", "[]"))
        for (i in 0 until saved.length()) {
            val item = saved.getJSONObject(i)
            val endpoint = Endpoint(item.getString("id"), item.getString("url"), item.optJSONArray("toolNames") ?: JSONArray(),
                enabled = item.optBoolean("enabled", true))
            endpoints[endpoint.id] = endpoint
        }
    }
    @Synchronized fun save(id: String, url: String, token: String = "") {
        require(Regex("^[a-z][a-z0-9_]{0,20}$").matches(id)) { "服务器 ID 须为小写字母、数字或下划线" }
        val parsed = URL(url)
        require(parsed.protocol == "http" || parsed.protocol == "https") { "仅支持 HTTP(S)" }
        require(parsed.userInfo == null) { "地址中不能包含凭据" }
        if (endpoints[id]?.url != url) prefs.edit().remove("token_$id").apply()
        if (token.isNotBlank()) {
            require(parsed.protocol == "https") { "Bearer 令牌仅可用于 HTTPS" }
            saveToken(id, token)
        } else if (parsed.protocol != "https") require(!prefs.contains("token_$id")) { "已有令牌的服务器须使用 HTTPS" }
        val previous = endpoints[id]
        endpoints[id] = Endpoint(id, url, previous?.takeIf { it.url == url }?.toolNames ?: JSONArray(),
            enabled = previous?.enabled ?: true)
        persist()
    }
    @Synchronized fun remove(id: String) { endpoints.remove(id); prefs.edit().remove("token_$id").apply(); persist() }
    @Synchronized fun servers(): JSONArray = JSONArray().also { out -> endpoints.values.forEach {
        out.put(JSONObject().put("id", it.id).put("url", it.url).put("status", it.status).put("enabled", it.enabled).put("resources", it.resources != null).put("toolCount", it.tools.length()).put("hasToken", prefs.contains("token_${it.id}")))
    } }
    @Synchronized private fun persist() {
        val data = JSONArray()
        endpoints.values.forEach {
            data.put(JSONObject().put("id", it.id).put("url", it.url).put("toolNames", it.toolNames).put("enabled", it.enabled))
        }
        prefs.edit().putString("servers", data.toString()).apply()
    }
    private fun key(): javax.crypto.SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("neko_mcp_token", null) as? javax.crypto.SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("neko_mcp_token", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun saveToken(id: String, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        prefs.edit().putString("token_$id", Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
    }
    private fun token(raw: String?): String? {
        if (raw == null) return null
        val bytes = Base64.decode(raw, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        }
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }
    fun connect(id: String): String {
        val e = synchronized(this) { endpoints[id] } ?: error("服务器不存在")
        return synchronized(e) { try {
            check(e.enabled) { "MCP 服务器已停用" }
            e.resources = null
            e.connectedCredential = prefs.getString("token_$id", null)
            e.session = ""; e.version = ""; e.tools = JSONArray()
            val initialized = request(e, "initialize", JSONObject().put("protocolVersion", "2025-03-26")
                .put("capabilities", JSONObject()).put("clientInfo", JSONObject().put("name", "neko-agent").put("version", "1.0")))
            e.version = initialized.getString("protocolVersion")
            request(e, "notifications/initialized", JSONObject(), notification = true)
            val capabilities = initialized.optJSONObject("capabilities")
            val resources = capabilities?.optJSONObject("resources") != null
            val found = JSONArray()
            if (!resources || capabilities?.optJSONObject("tools") != null) {
                var cursor = ""
                do {
                    val params = JSONObject()
                    if (cursor.isNotEmpty()) params.put("cursor", cursor)
                    val result = request(e, "tools/list", params)
                    val page = result.getJSONArray("tools")
                    for (i in 0 until page.length()) found.put(page.getJSONObject(i))
                    cursor = result.optString("nextCursor", "")
                } while (cursor.isNotEmpty())
            }
            val names = JSONArray()
            for (i in 0 until found.length()) {
                val name = found.getJSONObject(i).opt("name")
                require(name is String && name.isNotBlank()) { "MCP 工具名称无效" }
                names.put(name)
            }
            synchronized(this) {
                check(endpoints[id] === e) { "MCP 服务器配置已更改" }
                e.toolNames = names
                persist()
                e.tools = found
                if (resources) e.resources = HegimiMcpResources(e.id)
            }
            e.status = "已连接 · ${e.tools.length()} 个工具"
            e.status
        } catch (error: Exception) {
            e.status = "连接失败：${error.message}"; throw error
        } }
    }
    @Synchronized fun definitions(): JSONArray = JSONArray().also { out ->
        if (endpoints.values.any { it.enabled && it.resources != null }) HegimiMcpResources.definitions(out)
        for (e in endpoints.values) {
            val current = e.tools
            for (i in 0 until current.length()) {
                val tool = current.getJSONObject(i)
                val local = tool.getString("name")
                val name = exposed(e.id, local, i)
                out.put(JSONObject().put("type", "function").put("function", JSONObject().put("name", name)
                    .put("description", tool.optString("description", "MCP 工具 $local"))
                    .put("parameters", tool.optJSONObject("inputSchema") ?: JSONObject().put("type", "object"))))
            }
        }
    }
    @Synchronized fun disconnectedTools(): JSONArray = JSONArray().also { out ->
        for (e in endpoints.values) {
            if (e.tools.length() != 0) continue
            for (i in 0 until e.toolNames.length()) {
                val function = JSONObject()
                    .put("name", exposed(e.id, e.toolNames.getString(i), i))
                    .put("description", "MCP 服务器 ${e.id} 未连接，需重新检查后才能使用")
                out.put(JSONObject().put("type", "function").put("function", function))
            }
        }
    }
    fun invoke(name: String, args: JSONObject, approveResource: () -> Boolean = { false }): String? {
        if (name in HegimiMcpResources.names) return invokeResource(name, args, approveResource)
        val snapshot = synchronized(this) { endpoints.values.toList() }
        snapshot.forEach { e ->
            val current = e.tools
            for (i in 0 until current.length()) {
                val local = current.getJSONObject(i).getString("name")
                if (exposed(e.id, local, i) == name) return synchronized(e) { try {
                    if (e.tools !== current) return null
                    request(e, "tools/call", JSONObject().put("name", local).put("arguments", args)).toString()
                } catch (error: Exception) { "MCP 调用失败：${error.message}" } }
            }
        }
        return null
    }
    // Other windows can replace or remove a saved server without replacing this client's object.
    private fun configured(e: Endpoint): Boolean {
        val saved = JSONArray(prefs.getString("servers", "[]"))
        for (i in 0 until saved.length()) {
            val item = saved.getJSONObject(i)
            if (item.getString("id") == e.id) {
                return item.getString("url") == e.url && item.optBoolean("enabled", true)
            }
        }
        return false
    }

    private fun invokeResource(name: String, args: JSONObject, approveResource: () -> Boolean): String {
        val server = args.opt("server") as? String
        if (args.has("server") && server.isNullOrBlank()) return "MCP 服务器 ID 无效"
        if (server == null && (args.has("cursor") || name == HegimiMcpResources.READ)) {
            return "读取资源或使用游标时必须指定 MCP 服务器"
        }
        val targets = synchronized(this) {
            endpoints.values.filter { it.enabled && (server == null || it.id == server) }
                .mapNotNull { e -> e.resources?.let { e to it } }.sortedBy { it.first.id }
        }
        if (targets.isEmpty()) return "没有已启用并连接的 MCP 资源服务器"
        val field = HegimiMcpResources.field(name)
        val rows = JSONArray()
        val cursors = JSONObject()
        val failures = JSONObject()
        for ((e, catalog) in targets) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            try {
                val approved = if (name == HegimiMcpResources.READ && !synchronized(e) { catalog.known(args.optString("uri")) }) {
                    if (!approveResource()) return AgentEngine.DENIED
                    true
                } else false
                val result = synchronized(e) {
                    fun current() = synchronized(this) {
                        endpoints[e.id] === e && e.resources === catalog && configured(e) &&
                            prefs.getString("token_${e.id}", null) == e.connectedCredential
                    }
                    check(current())
                    val page = catalog.invoke(name, args, approved) { method, params ->
                        check(current())
                        request(e, method, params)
                    }
                    check(current())
                    page
                }
                if (server != null) return result.toString()
                val entries = result.getJSONArray(field)
                for (i in 0 until entries.length()) rows.put(entries.getJSONObject(i))
                if (result.has("nextCursor")) cursors.put(e.id, result.getString("nextCursor"))
            } catch (error: InterruptedException) {
                throw error
            } catch (_: Exception) {
                // Do not forward remote diagnostics, transport credentials or arbitrary URIs.
                val reason = if (name == HegimiMcpResources.READ) "资源未授权或读取失败，请重新列出该服务器的资源或资源模板"
                    else "无法列出资源，请检查服务连接或游标"
                if (server != null) return "MCP $reason"
                failures.put(e.id, reason)
            }
        }
        val result = JSONObject().put(field, rows)
        if (cursors.length() > 0) result.put("nextCursors", cursors)
        if (failures.length() > 0) result.put("errors", failures)
        return result.toString()
    }

    private fun exposed(id: String, local: String, index: Int): String {
        val prefix = "mcp_${id}_${index}_"
        return prefix + local.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64 - prefix.length)
    }
    private fun request(e: Endpoint, method: String, params: JSONObject, notification: Boolean = false): JSONObject {
        val id = ids.incrementAndGet()
        val body = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
        if (!notification) body.put("id", id)
        val conn = URL(e.url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"; conn.connectTimeout = 15000; conn.readTimeout = 60000; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json, text/event-stream")
            val authorization = synchronized(this) {
                check(endpoints[e.id] === e) { "MCP 服务器配置已更改" }
                check(configured(e)) { "MCP 服务已停用或配置已更改" }
                val stored = prefs.getString("token_${e.id}", null)
                check(stored == e.connectedCredential) { "MCP 授权已更改，请重新连接" }
                token(stored)
            }
            authorization?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            if (e.session.isNotEmpty()) conn.setRequestProperty("Mcp-Session-Id", e.session)
            if (e.version.isNotEmpty()) conn.setRequestProperty("MCP-Protocol-Version", e.version)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code == 401 || code == 403 || code == 404) e.resources = null
            if (code !in 200..299) error("HTTP $code")
            conn.getHeaderField("Mcp-Session-Id")?.let {
                if (it != e.session) e.resources = null
                e.session = it
            }
            if (notification) return JSONObject()
            val response = conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                if (conn.contentType?.startsWith("text/event-stream") == true) {
                    var result: JSONObject? = null
                    val data = StringBuilder()
                    while (result == null) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) {
                            val event = runCatching { JSONObject(data.toString()) }.getOrNull()
                            if (event?.optString("method") == "notifications/resources/list_changed") {
                                e.resources?.invalidate()
                            }
                            if (event?.optInt("id", -1) == id) result = event
                            data.setLength(0)
                        } else if (line.startsWith("data:")) {
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(line.substring(5).trimStart())
                        }
                    }
                    result ?: error("SSE 未返回请求结果")
                } else JSONObject(reader.readText())
            }
            if (method.startsWith("resources/")) check(response.optInt("id", -1) == id)
            response.optJSONObject("error")?.let { error(it.optString("message", "MCP 错误")) }
            return response.getJSONObject("result")
        } finally { conn.disconnect() }
    }
}
