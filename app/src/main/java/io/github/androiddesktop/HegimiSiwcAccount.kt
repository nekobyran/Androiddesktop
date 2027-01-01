package io.github.androiddesktop

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.math.BigInteger
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Android consumer of the shared AinaVol SIWC protocol; no Codex runtime is required. */
internal class HegimiSiwcAccount private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("hegimi_siwc_v1", Context.MODE_PRIVATE)
    private val protocol = JSONObject(app.assets.open("ainavol/ainavol-siwc-1.0.0.json")
        .bufferedReader(Charsets.UTF_8).use { it.readText() })
    private val importContract by lazy {
        JSONObject(app.assets.open("ainavol/ainavol-siwc-auth-json-1.0.0.json")
            .bufferedReader(Charsets.UTF_8).use { it.readText() })
    }
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "hegimi-siwc").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val activeRequests = ConcurrentHashMap<HttpURLConnection, Thread>()
    private val refreshLock = Any()
    private var credentialGeneration = 0L
    private var refreshingAccountId: String? = null
    @Volatile private var busy = false
    @Volatile private var message = "尚未连接 ChatGPT"
    @Volatile private var errorCode: String? = null
    private var usageGeneration = -1L
    private var usage = HegimiChatGptQuota()
    private var quotaMessage: String? = null
    private var quotaTimestamp = 0L
    private var quotaFetchGeneration = -1L
    @Volatile private var rateLimit: JSONObject? = null
    @Volatile private var loginServer: ServerSocket? = null
    @Volatile private var attemptId: String? = null
    @Volatile private var retryClientId: String? = null

    init {
        val plugins = app.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
        val legacy = "official-chatgpt-account"
        if (plugins.contains(legacy)) {
            val enabled = plugins.getBoolean(legacy, true) && plugins.getBoolean(HegimiModelProviders.OPENAI, true)
            plugins.edit().remove(legacy).putBoolean(HegimiModelProviders.OPENAI, enabled).apply()
        }
        require(protocol.getInt("schema_version") == 1 && protocol.getString("version") == "1.0.0") {
            "不支持的 SIWC 协议配置"
        }
    }

    companion object {
        @Volatile private var shared: HegimiSiwcAccount? = null
        fun get(context: Context): HegimiSiwcAccount = shared ?: synchronized(this) {
            shared ?: HegimiSiwcAccount(context).also { shared = it }
        }
        private const val KEY_ALIAS = "hegimi_siwc_credentials_v1"
        private const val CODEX_USAGE = "https://chatgpt.com/backend-api/wham/usage"
        private const val CODEX_BASE = "https://chatgpt.com/backend-api/codex"
        const val CODEX_MODELS = "$CODEX_BASE/models?client_version=0.169.0"
        const val CODEX_RESPONSES = "$CODEX_BASE/responses"
        private const val DIRECT_SCOPE = "chatgpt.tokens.use.direct"
        private const val CALLBACK_TIMEOUT_MS = 10 * 60 * 1000
    }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
    private fun publish() { listeners.forEach { it() } }
    fun pluginEnabled(): Boolean = app.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
        .getBoolean(HegimiModelProviders.OPENAI, true)

    @Synchronized fun pluginChanged(enabled: Boolean) {
        if (!enabled) {
            credentialGeneration++
            cancel()
            cancelRequests()
            publish()
        } else refresh()
    }

    @Synchronized private fun hostId(): String {
        prefs.getString("host_id", null)?.let { return it }
        val value = "urn:uuid:" + UUID.randomUUID()
        check(prefs.edit().putString("host_id", value).commit()) { "无法保存设备身份" }
        return value
    }

    private val vault = HegimiCredentialVault(KEY_ALIAS)

    @Synchronized private fun accounts(): List<JSONObject> = prefs.all.keys.asSequence()
        .filter { it.startsWith("account_") }.sorted()
        .map { key ->
            vault.decode(prefs.getString(key, null) ?: error("账号记录损坏")).also {
                require((it.opt("id") as? String)?.isNotBlank() == true) { "账号记录损坏" }
            }
        }.toList()

    @Synchronized private fun account(id: String): JSONObject? =
        prefs.getString("account_" + id, null)?.let(vault::decode)

    @Synchronized private fun active(): JSONObject? =
        prefs.getString("active", null)?.let(::account)

    fun activeAccountId(): String? = prefs.getString("active", null)

    @Synchronized fun legacyModel(): String? = active()?.optString("selected_model")?.ifBlank { null }

    @Synchronized private fun save(record: JSONObject, makeActive: Boolean = false) {
        val edit = prefs.edit().putString("account_" + record.getString("id"), vault.encode(record))
        if (makeActive) edit.putString("active", record.getString("id"))
        check(edit.commit()) { "无法保存账号凭据" }
    }

    private fun scopes(record: JSONObject): Set<String> =
        record.optString("scope").split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
    @Synchronized fun isCodex(): Boolean = active()?.has("codex_account") == true

    private fun canInvoke(record: JSONObject): Boolean =
        if (record.has("codex_account")) record.optLong("expires_at") > System.currentTimeMillis()
        else scopes(record).containsAll(setOf(DIRECT_SCOPE, "resource.invoke"))

    @Synchronized fun isConnected(): Boolean {
        if (!pluginEnabled()) return false
        return try {
            val record = active() ?: return false
            record.optString("access_token").isNotBlank() && canInvoke(record)
        } catch (_: Exception) { false }
    }

    @Synchronized fun stateJson(): JSONObject {
        val selected = prefs.getString("active", null)
        val records = try { accounts() } catch (_: Exception) {
            return JSONObject().put("status", "error").put("busy", false).put("connected", false)
                .put("message", "无法读取已保存的 ChatGPT 账号").put("errorCode", "storage_error")
                .put("activeAccountId", JSONObject.NULL).put("accounts", JSONArray())
                .put("email", JSONObject.NULL).put("plan", JSONObject.NULL)
                .put("credits", JSONObject().put("kind", "unavailable").put("balance", JSONObject.NULL))
                .put("windows", JSONArray()).put("usageUrl", protocol.getString("usage_url"))
                .put("showPlanNotice", false).put("rateLimit", JSONObject.NULL)
        }
        val current = records.firstOrNull { it.optString("id") == selected }
        val connected = pluginEnabled() && current != null && current.optString("access_token").isNotBlank() && canInvoke(current)
        val items = JSONArray()
        records.forEach { item ->
            val id = item.getString("id")
            val enabled = pluginEnabled() && item.optString("access_token").isNotBlank() && canInvoke(item)
            items.put(JSONObject().put("id", id).put("label", item.optString("label"))
                .put("email", item.optString("email").ifBlank { null })
                .put("codex", item.has("codex_account"))
                .put("active", id == selected).put("connected", enabled))
        }
        val currentQuota = usage.takeIf { connected && usageGeneration == credentialGeneration }
        val status = when {
            busy && attemptId != null -> "authorizing"
            errorCode != null -> "error"
            connected -> "connected"
            else -> "disconnected"
        }
        return JSONObject().put("status", status).put("busy", busy).put("connected", connected)
            .put("message", if (pluginEnabled()) message else "OpenAI 供应商已停用")
            .put("errorCode", if (pluginEnabled()) errorCode ?: JSONObject.NULL else "plugin_disabled")
            .put("activeAccountId", selected ?: JSONObject.NULL).put("accounts", items)
            .put("email", current?.optString("email")?.ifBlank { null } ?: JSONObject.NULL)
            .put("plan", currentQuota?.plan ?: JSONObject.NULL).put("verificationUrl", JSONObject.NULL).put("userCode", JSONObject.NULL)
            .put("credits", currentQuota?.credits ?: JSONObject().put("kind", "unavailable").put("balance", JSONObject.NULL))
            .put("windows", currentQuota?.rows() ?: JSONArray())
            .put("quotaMessage", quotaMessage ?: JSONObject.NULL)
            .put("quotaUpdatedAt", quotaTimestamp.takeIf { currentQuota != null && it > 0 } ?: JSONObject.NULL)
            .put("quotaLoading", quotaFetchGeneration == credentialGeneration)
            .put("usageUrl", protocol.getString("usage_url"))
            .put("showPlanNotice", connected && !prefs.getBoolean("plan_notice_ack", false))
            .put("rateLimit", rateLimit ?: JSONObject.NULL)
    }

    fun updateUsageWindows(connection: HttpURLConnection) {
        acceptUsage(connection, HegimiChatGptQuota.headers(connection))
    }

    fun updateUsageEvent(connection: HttpURLConnection, event: JSONObject) {
        acceptUsage(connection, HegimiChatGptQuota.parse(event))
    }

    @Synchronized private fun acceptUsage(connection: HttpURLConnection, update: HegimiChatGptQuota) {
        if (!activeRequests.containsKey(connection) || !update.available) return
        usage = if (usageGeneration == credentialGeneration) usage.merge(update) else update
        usageGeneration = credentialGeneration
        quotaTimestamp = System.currentTimeMillis() / 1000
        quotaMessage = null
        publish()
    }

    @Synchronized fun refreshQuota(force: Boolean) {
        if (!pluginEnabled() || quotaFetchGeneration == credentialGeneration) return
        val record = try {
            active() ?: return
        } catch (_: Exception) {
            quotaMessage = "无法读取当前登录信息"
            publish()
            return
        }
        val generation = credentialGeneration
        if (!record.has("codex_account")) {
            if (force) {
                quotaMessage = "ChatGPT 计划额度来自模型响应，可在 ChatGPT 用量页查看"
                publish()
            }
            return
        }
        if (record.optLong("expires_at") <= System.currentTimeMillis() + 90_000L) {
            quotaMessage = "Codex 登录已到期，请在 Codex 更新登录并重新导入"
            publish()
            return
        }
        if (!force && usageGeneration == generation && usage.windows.isNotEmpty() &&
            System.currentTimeMillis() / 1000 - quotaTimestamp in 0L..59L) return
        val expected = record.getString("id")
        val account = record.getString("codex_account")
        quotaFetchGeneration = generation
        quotaMessage = null
        publish()
        kotlin.concurrent.thread(name = "hegimi-codex-quota", isDaemon = true) {
            val failure = try {
                readQuota(expected, account)
            } catch (_: java.io.IOException) {
                "Codex 额度网络请求失败"
            } catch (_: org.json.JSONException) {
                "Codex 额度响应格式无效"
            } catch (_: IllegalStateException) {
                "当前授权不可用，请检查登录状态"
            } catch (_: Exception) {
                "Codex 额度暂不可用"
            }
            synchronized(this) {
                if (generation != credentialGeneration || activeAccountId() != expected) return@synchronized
                quotaFetchGeneration = -1L
                quotaMessage = failure
                publish()
            }
        }
    }

    private fun readQuota(expected: String, account: String): String? {
        val conn = URL(CODEX_USAGE).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 8_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/json")
            authorizeRequest(conn, expected)
            when (val status = conn.responseCode) {
                200 -> Unit
                401 -> return "Codex 登录已失效，请更新登录并重新导入"
                403 -> return "当前账号无权限读取 Codex 额度"
                429 -> return "额度查询过于频繁，请稍后重试"
                else -> return "Codex 额度请求失败（HTTP $status）"
            }
            val body = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val supplied = body.opt("account_id") as? String
            if (!supplied.isNullOrBlank() && supplied != account) return "额度账号不匹配"
            val snapshot = HegimiChatGptQuota.parse(body)
            if (!snapshot.available) return "服务未返回可用额度"
            acceptUsage(conn, snapshot)
            return if (snapshot.windows.isEmpty()) "服务未返回额度窗口" else null
        } finally {
            finishRequest(conn)
            conn.disconnect()
        }
    }

    fun reportResponseError(code: String, detail: String) {
        rateLimit = if (code == "subscription_sharing_usage_limit_exceeded" ||
            code == "subscription_sharing_usage_unavailable") JSONObject().put("code", code).put("message", detail) else null
        publish()
    }

    fun clearResponseError() {
        if (rateLimit != null) { rateLimit = null; publish() }
    }

    fun reportError(code: String, detail: String) {
        errorCode = code
        message = detail
        publish()
    }

    fun refresh() {
        worker.execute {
            try {
                val selected = active()
                message = when {
                    selected == null -> "尚未连接 ChatGPT"
                    selected.optString("access_token").isBlank() -> "请选择账号重新登录"
                    selected.has("codex_account") -> if (canInvoke(selected)) "已连接 Codex" else "Codex 登录已过期，请重新导入 auth.json"
                    !canInvoke(selected) -> "请重新授权使用 ChatGPT 计划"
                    else -> "已连接 ChatGPT"
                }
                errorCode = null
            } catch (_: Exception) { message = "无法读取账号，请重新登录"; errorCode = "storage_error" }
            publish()
        }
    }

    fun acknowledgePlan() {
        check(prefs.edit().putBoolean("plan_notice_ack", true).commit()) { "无法保存提示状态" }
        errorCode = null
        publish()
    }

    fun importAuthFile(uri: Uri) {
        worker.execute {
            val generation = synchronized(this) {
                if (!pluginEnabled() || busy) {
                    reportError("auth_file_unavailable", "当前无法导入，请先结束正在进行的账号操作")
                    return@execute
                }
                busy = true
                message = "正在验证授权文件"
                errorCode = null
                credentialGeneration
            }
            publish()
            try {
                val file = app.contentResolver.openInputStream(uri)?.use {
                    HegimiSiwcAuthFile.read(it, importContract, System.currentTimeMillis())
                } ?: error("No file stream")
                val codex = file.codexAccount
                val identity = if (codex == null) validateIdToken(file.idToken, file.clientId, null) else null
                val endpoint = if (codex == null) protocol.getString("models_endpoint") else CODEX_MODELS
                val catalog = getJson(endpoint, file.accessToken, codex)
                check(catalog.optJSONArray("models") != null) { "Unexpected catalog" }
                synchronized(this) {
                    if (!pluginEnabled() || credentialGeneration != generation) return@execute
                    val subject = codex ?: requireNotNull(identity).getString("sub")
                    val saved = accounts()
                    val previous = saved.firstOrNull { it.optString("subject") == subject && it.optString("client_id") == file.clientId }
                    val record = JSONObject().put("id", previous?.getString("id") ?: UUID.randomUUID().toString())
                        .put("label", previous?.optString("label") ?: (if (codex == null) "ChatGPT " else "Codex ") + (saved.size + 1))
                        .put("codex_account", codex)
                        .put("client_id", file.clientId).put("subject", subject).put("email", identity?.optString("email"))
                        .put("id_token", file.idToken).put("access_token", file.accessToken)
                        .put("refresh_token", file.refreshToken).put("scope", file.scope).put("expires_at", file.expiresAt)
                    save(record, makeActive = true)
                    credentialGeneration++
                    cancelRequests()
                    rateLimit = null
                    message = if (codex == null) "已导入 ChatGPT 授权" else "已连接 Codex，凭据过期后需重新导入"
                }
            } catch (error: HegimiSiwcAuthFile.ReadFailure) {
                message = error.message ?: "无法读取授权文件"
                errorCode = error.code
            } catch (_: java.io.IOException) {
                message = "无法读取文件或连接账号服务，请检查文件权限与网络"
                errorCode = "auth_file_io_error"
            } catch (_: Exception) {
                message = "未能验证授权，请更新登录文件或使用浏览器重新授权"
                errorCode = "auth_file_verification_failed"
            } finally {
                busy = false
                publish()
            }
        }
    }

    fun selectAccount(id: String) {
        worker.execute {
            try {
                check(pluginEnabled()) { "OpenAI 供应商已停用" }
                val selected = synchronized(this) {
                    check(pluginEnabled()) { "OpenAI 供应商已停用" }
                    val item = account(id) ?: error("账号不存在")
                    credentialGeneration++
                    cancelRequests()
                    check(prefs.edit().putString("active", id).commit()) { "无法切换账号" }
                    item
                }
                rateLimit = null
                message = if (canInvoke(selected) && selected.optString("access_token").isNotBlank())
                    "已切换 ChatGPT 账号" else "请选择账号重新登录"
                errorCode = null
            } catch (error: Exception) { message = error.message ?: "切换账号失败"; errorCode = "account_error" }
            publish()
        }
    }

    fun login(accountId: String?, enablePlan: Boolean, openAuthorization: (Uri) -> Unit) {
        worker.execute {
            try {
                check(pluginEnabled()) { "OpenAI 供应商已停用" }
                check(attemptId == null) { "已有登录正在进行" }
                val old = accountId?.takeIf { it.isNotBlank() }?.let { account(it) ?: error("账号不存在") }
                check(old?.has("codex_account") != true) { "请重新导入 Codex 的 auth.json" }
                val id = UUID.randomUUID().toString()
                val state = random(32)
                val nonce = random(32)
                val verifier = random(64)
                val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
                val callback = protocol.getJSONObject("redirect_uri")
                val server = ServerSocket(0, 8, InetAddress.getByName(callback.getString("host")))
                server.soTimeout = CALLBACK_TIMEOUT_MS
                val redirect = callback.getString("scheme") + "://" + callback.getString("host") + ":" +
                    server.localPort + callback.getString("path")
                val initial = old == null && retryClientId == null
                val client = old?.getString("client_id") ?: retryClientId ?: protocol.getString("initial_client_id")
                val uri = Uri.parse(protocol.getString("authorization_endpoint")).buildUpon()
                    .appendQueryParameter("client_id", client)
                    .appendQueryParameter("ext_agent_host_id", hostId())
                    .appendQueryParameter("response_type", protocol.getString("response_type"))
                    .appendQueryParameter("redirect_uri", redirect)
                    .appendQueryParameter("scope", jsonStrings(protocol.getJSONArray("scopes")).joinToString(" "))
                    .appendQueryParameter("resource", protocol.getString("resource"))
                    .appendQueryParameter("state", state).appendQueryParameter("nonce", nonce)
                    .appendQueryParameter("code_challenge_method", protocol.getString("pkce_method"))
                    .appendQueryParameter("code_challenge", challenge)
                if (initial) uri.appendQueryParameter("agent_name_hint", "Androiddesktop")
                else {
                    old?.optString("id_token")?.takeIf { it.isNotBlank() }?.let { uri.appendQueryParameter("id_token_hint", it) }
                    old?.optString("email")?.takeIf { it.isNotBlank() }?.let { uri.appendQueryParameter("login_hint", it) }
                }
                if (enablePlan || (old != null && old.optString("access_token").isNotBlank() && !canInvoke(old)))
                    uri.appendQueryParameter("prompt", "consent")
                synchronized(this) {
                    if (!pluginEnabled()) { server.close(); error("OpenAI 供应商已停用") }
                    attemptId = id
                    loginServer = server
                    busy = true
                    errorCode = null
                    message = "请在系统浏览器完成 ChatGPT 授权"
                }
                publish()
                main.post {
                    try {
                        if (attemptId != id || !pluginEnabled()) return@post
                        openAuthorization(uri.build())
                    }
                    catch (_: Exception) { finishAttempt(id, "无法打开系统浏览器", "browser_unavailable") }
                }
                Thread({ awaitCallback(id, server, state, nonce, verifier, redirect, client, old, initial) },
                    "hegimi-siwc-callback").apply { isDaemon = true; start() }
            } catch (error: Exception) {
                busy = false
                message = error.message ?: "无法启动登录"
                errorCode = "authorization_start_failed"
                publish()
            }
        }
    }

    private fun awaitCallback(id: String, server: ServerSocket, state: String, nonce: String, verifier: String,
        redirect: String, client: String, old: JSONObject?, initial: Boolean) {
        try {
            while (attemptId == id) {
                server.accept().use { socket ->
                    socket.soTimeout = 10_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val request = reader.readLine().orEmpty()
                    while (reader.readLine()?.isNotEmpty() == true) { }
                    val parts = request.split(' ')
                    val uri = if (parts.size >= 2) Uri.parse(parts[1]) else Uri.EMPTY
                    if (parts.firstOrNull() != "GET" || uri.path != protocol.getJSONObject("redirect_uri").getString("path") ||
                        !same(state, uri.getQueryParameter("state").orEmpty())) {
                        httpReply(socket.getOutputStream(), 400, "无效的授权回调")
                        return@use
                    }
                    val oauthError = uri.getQueryParameter("error")
                    if (!oauthError.isNullOrBlank()) {
                        httpReply(socket.getOutputStream(), 200, "授权未完成，可返回 Androiddesktop。")
                        finishAttempt(id, "用户未完成授权", oauthError)
                        return
                    }
                    val code = uri.getQueryParameter("code").orEmpty()
                    val callbackClient = uri.getQueryParameter("client_id").orEmpty()
                    val issued = if (initial) callbackClient else client
                    if (code.isBlank() || issued.isBlank() || issued == protocol.getString("initial_client_id") ||
                        (!initial && callbackClient.isNotBlank() && callbackClient != client)) {
                        httpReply(socket.getOutputStream(), 400, "授权回调不完整")
                        finishAttempt(id, "授权回调不完整，请重新登录", "invalid_callback")
                        return
                    }
                    httpReply(socket.getOutputStream(), 200, "授权已返回，请切回 Androiddesktop。")
                    worker.execute {
                        try {
                            val token = postForm(protocol.getString("token_endpoint"), mapOf(
                                "grant_type" to "authorization_code", "client_id" to issued, "code" to code,
                                "code_verifier" to verifier, "redirect_uri" to redirect,
                                "resource" to protocol.getString("resource")))
                            check(token.optString("token_type").equals("Bearer", ignoreCase = true)) { "授权令牌类型无效" }
                            val identity = validateIdToken(token.getString("id_token"), issued, nonce)
                            if (old != null) check(identity.getString("sub") == old.getString("subject")) { "授权账号与所选账号不一致" }
                            val record = JSONObject().put("id", old?.getString("id") ?: UUID.randomUUID().toString())
                                .put("label", old?.optString("label")?.ifBlank { null } ?: "ChatGPT " + (accounts().size + 1))
                                .put("client_id", issued).put("subject", identity.getString("sub"))
                                .put("email", identity.optString("email")).put("id_token", token.getString("id_token"))
                                .put("access_token", token.getString("access_token"))
                                .put("refresh_token", token.optString("refresh_token"))
                                .put("scope", token.optString("scope"))
                                .put("expires_at", System.currentTimeMillis() + token.getLong("expires_in") * 1000L)
                            synchronized(this) {
                                if (attemptId != id || !pluginEnabled()) return@execute
                                credentialGeneration++
                                cancelRequests()
                                save(record, makeActive = true)
                                retryClientId = null
                                val hasScope = canInvoke(record)
                                finishAttempt(id, if (hasScope) "已连接 ChatGPT" else "已登录；请授权使用 ChatGPT 计划",
                                    if (hasScope) null else "plan_scope_missing")
                            }
                        } catch (error: Exception) {
                            synchronized(this) {
                                if (attemptId == id && error is SiwcOAuthFailure && error.code == "invalid_grant" && old == null)
                                    retryClientId = issued
                            }
                            finishAttempt(id, if (error is SiwcOAuthFailure && error.code == "invalid_grant")
                                "授权已过期，请重新连接 ChatGPT" else error.message ?: "授权失败", "authorization_failed")
                        }
                    }
                    return
                }
            }
        } catch (_: SocketException) {
            if (attemptId == id) finishAttempt(id, "授权连接已关闭", "callback_closed")
        } catch (_: Exception) {
            if (attemptId == id) finishAttempt(id, "授权超时，请重试", "callback_timeout")
        } finally { runCatching { server.close() } }
    }

    @Synchronized private fun finishAttempt(id: String, value: String, code: String?) {
        if (attemptId != id) return
        attemptId = null
        runCatching { loginServer?.close() }
        loginServer = null
        busy = false
        message = value
        errorCode = code
        publish()
    }

    @Synchronized fun cancel() {
        val id = attemptId ?: return
        retryClientId = null
        finishAttempt(id, "已取消登录", null)
    }

    fun logout(accountId: String? = null) {
        val (previous, refreshWasInFlight) = try {
            synchronized(this) {
                val record = (if (accountId.isNullOrBlank()) active() else account(accountId)) ?: error("账号不存在")
                val snapshot = JSONObject(record.toString())
                if (record.optString("id") == prefs.getString("active", null)) {
                    credentialGeneration++
                    cancelRequests()
                }
                cancel()
                record.remove("access_token"); record.remove("refresh_token"); record.remove("id_token")
                record.remove("expires_at"); record.remove("scope")
                save(record)
                snapshot to (refreshingAccountId == record.optString("id"))
            }
        } catch (error: Exception) {
            busy = false
            message = error.message ?: "退出账号失败"
            errorCode = "account_error"
            publish()
            return
        }
        busy = true; message = "正在退出…"; publish()
        worker.execute {
            try {
                val hadToken = previous.optString("refresh_token").isNotBlank()
                var revoked = !hadToken && !refreshWasInFlight
                if (hadToken) {
                    for (attempt in 0..1) {
                        try {
                            val discovery = getJson(protocol.getString("openid_configuration"), null)
                            val endpoint = URL(discovery.getString("revocation_endpoint"))
                            check(endpoint.protocol == "https" && endpoint.host == URL(protocol.getString("issuer")).host)
                            postForm(endpoint.toString(), mapOf("token" to previous.getString("refresh_token"),
                                "token_type_hint" to "refresh_token", "client_id" to previous.getString("client_id")), true)
                            revoked = !refreshWasInFlight
                            break
                        } catch (_: Exception) { if (attempt == 0) Thread.sleep(500) }
                    }
                }
                rateLimit = null
                busy = false
                message = if (revoked) "已退出 ChatGPT" else "本地已退出；远端撤销未确认，请在 ChatGPT 设置中断开应用"
                errorCode = if (revoked) null else "revocation_unconfirmed"
            } catch (error: Exception) {
                busy = false
                message = error.message ?: "退出账号失败"
                errorCode = "account_error"
            }
            publish()
        }
    }

    @Synchronized private fun cancelRequests() {
        quotaMessage = null
        quotaFetchGeneration = -1L
        val connections = activeRequests.keys.toList()
        activeRequests.clear()
        if (connections.isNotEmpty()) Thread({ connections.forEach { it.disconnect() } },
            "hegimi-siwc-cancel-all").apply { isDaemon = true; start() }
    }

    @Synchronized fun cancelThread(thread: Thread) {
        thread.interrupt()
        val connections = activeRequests.entries.filter { it.value === thread }.map { it.key }
        if (connections.isNotEmpty()) Thread({ connections.forEach { it.disconnect() } },
            "hegimi-siwc-cancel").apply { isDaemon = true; start() }
    }

    /** One fresh in-process bearer for the shared Agent core. The SDK clears its copy. */
    internal fun currentBearerForSharedCore(): ByteArray =
        accessToken().value.toByteArray(Charsets.UTF_8)

    fun authorizeRequest(connection: HttpURLConnection, expectedAccount: String? = null) {
        val token = accessToken()
        synchronized(this) {
            check(!Thread.currentThread().isInterrupted && pluginEnabled() &&
                credentialGeneration == token.generation && activeAccountId() == token.accountId &&
                (expectedAccount == null || expectedAccount == token.accountId)) {
                "账号已切换、停用或请求已取消"
            }
            active()?.let { current ->
                if (current.has("codex_account")) codexHeaders(connection, current.getString("codex_account"))
                else check(connection.url.host == "api.openai.com") { "账号连接方式已变化" }
            }
            connection.setRequestProperty("Authorization", "Bearer " + token.value)
            activeRequests[connection] = Thread.currentThread()
        }
    }

    fun finishRequest(connection: HttpURLConnection) { activeRequests.remove(connection) }

    private data class AccessToken(val value: String, val accountId: String, val generation: Long)

    private fun accessToken(): AccessToken = synchronized(refreshLock) {
        val thread = Thread.currentThread()
        val (record, generation, needsRefresh) = synchronized(this) {
            check(!thread.isInterrupted) { "请求已取消" }
            check(pluginEnabled()) { "OpenAI 供应商已停用" }
            val current = active() ?: error("请先连接 ChatGPT 账号")
            if (current.has("codex_account")) check(current.optLong("expires_at") > System.currentTimeMillis() + 90_000) {
                "Codex 登录已到期，请重新导入 auth.json"
            }
            check(canInvoke(current)) { "请先授权使用 ChatGPT 计划" }
            val needsRefresh = current.optLong("expires_at") <= System.currentTimeMillis() + 90_000L
            if (needsRefresh) {
                check(current.optString("refresh_token").isNotBlank()) { "登录已过期，请重新登录" }
                refreshingAccountId = current.getString("id")
            }
            Triple(current, credentialGeneration, needsRefresh)
        }
        val accountId = record.getString("id")
        if (!needsRefresh) {
            AccessToken(record.getString("access_token"), accountId, generation)
        } else {
            try {
                val refresh = record.optString("refresh_token")
                val token = try {
                    postForm(protocol.getString("token_endpoint"), mapOf("grant_type" to "refresh_token",
                        "client_id" to record.getString("client_id"), "refresh_token" to refresh,
                        "resource" to protocol.getString("resource")))
                } catch (error: SiwcOAuthFailure) {
                    if (error.code == "invalid_grant") throw IllegalStateException("登录已过期，请重新授权")
                    throw error
                }
                check(token.optString("token_type").equals("Bearer", ignoreCase = true)) { "授权令牌类型无效" }
                synchronized(this) {
                    check(!thread.isInterrupted && pluginEnabled() && credentialGeneration == generation &&
                        activeAccountId() == accountId) { "账号已切换、停用或请求已取消" }
                    val current = active() ?: error("账号不存在")
                    check(current.optString("refresh_token") == refresh) { "账号凭据已更新，请重试" }
                    val next = JSONObject(current.toString())
                        .put("access_token", token.getString("access_token"))
                        .put("refresh_token", token.getString("refresh_token"))
                        .put("expires_at", System.currentTimeMillis() + token.getLong("expires_in") * 1000L)
                    if (token.has("scope")) next.put("scope", token.getString("scope"))
                    save(next)
                    refreshingAccountId = null
                    check(canInvoke(next)) { "请重新授权使用 ChatGPT 计划" }
                    AccessToken(next.getString("access_token"), accountId, generation)
                }
            } finally {
                synchronized(this) { refreshingAccountId = null }
            }
        }
    }

    fun config(): JSONObject = JSONObject(protocol.toString())

    private fun validateIdToken(jwt: String, clientId: String, nonce: String?): JSONObject {
        val parts = jwt.split('.')
        require(parts.size == 3) { "身份令牌格式无效" }
        val header = JSONObject(String(unbase64Url(parts[0]), Charsets.UTF_8))
        require(header.optString("alg") == "RS256") { "身份令牌签名算法不支持" }
        val keys = getJson(protocol.getString("jwks_uri"), null).getJSONArray("keys")
        val kid = header.getString("kid")
        val jwk = (0 until keys.length()).map { keys.getJSONObject(it) }
            .firstOrNull { it.optString("kid") == kid && it.optString("kty") == "RSA" }
            ?: error("未找到身份验证公钥")
        val spec = RSAPublicKeySpec(BigInteger(1, unbase64Url(jwk.getString("n"))),
            BigInteger(1, unbase64Url(jwk.getString("e"))))
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(spec))
        verifier.update((parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII))
        check(verifier.verify(unbase64Url(parts[2]))) { "身份令牌签名无效" }
        val claims = JSONObject(String(unbase64Url(parts[1]), Charsets.UTF_8))
        check(claims.optString("iss") == protocol.getString("issuer")) { "身份令牌签发者无效" }
        val aud = claims.opt("aud")
        val audiences = when (aud) {
            is String -> listOf(aud)
            is JSONArray -> jsonStrings(aud)
            else -> emptyList()
        }
        check(clientId in audiences && (audiences.size <= 1 || claims.optString("azp") == clientId)) { "身份令牌受众无效" }
        check(claims.optLong("exp") > System.currentTimeMillis() / 1000L) { "身份令牌已过期" }
        if (nonce != null) check(same(nonce, claims.optString("nonce"))) { "身份令牌 nonce 无效" }
        check(claims.optString("sub").isNotBlank()) { "身份令牌缺少账号标识" }
        return claims
    }

    private fun random(size: Int): String = ByteArray(size).also { SecureRandom().nextBytes(it) }.let(::base64Url)
    private fun base64Url(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun unbase64Url(text: String): ByteArray = Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun same(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    private fun jsonStrings(array: JSONArray): List<String> = (0 until array.length()).map { array.getString(it) }
    private fun httpReply(output: java.io.OutputStream, status: Int, text: String) {
        val body = ("<!doctype html><meta charset=utf-8><title>Androiddesktop</title><p>" + text + "</p>").toByteArray(Charsets.UTF_8)
        output.write(("HTTP/1.1 " + status + " " + (if (status == 200) "OK\r\n" else "Bad Request\r\n")).toByteArray(Charsets.US_ASCII))
        output.write(("Content-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: " + body.size + "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
        output.write(body); output.flush()
    }

    private fun postForm(url: String, fields: Map<String, String>, allowEmpty: Boolean = false): JSONObject {
        val body = fields.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"; conn.connectTimeout = 15_000; conn.readTimeout = 30_000; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val text = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(4096) }.orEmpty()
                val oauth = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw SiwcOAuthFailure(oauth, code)
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return if (allowEmpty && text.isBlank()) JSONObject() else JSONObject(text)
        } finally { conn.disconnect() }
    }

    private class SiwcOAuthFailure(val code: String, status: Int) : Exception("授权请求失败（HTTP " + status + "）")

    private fun codexHeaders(connection: HttpURLConnection, account: String) {
        check(connection.url.toString() in setOf(CODEX_MODELS, CODEX_RESPONSES, CODEX_USAGE)) { "Codex 服务地址不匹配" }
        connection.setRequestProperty("ChatGPT-Account-Id", account)
        connection.setRequestProperty("originator", "hegimi")
        connection.setRequestProperty("User-Agent", "Hegimi/" + app.packageManager.getPackageInfo(app.packageName, 0).versionName)
    }

    fun getJson(url: String, bearer: String?, codex: String? = null): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000
            if (codex != null) codexHeaders(conn, codex)
            bearer?.let { conn.setRequestProperty("Authorization", "Bearer " + it) }
            val status = conn.responseCode
            check(status in 200..299) { "请求失败（HTTP " + status + "）" }
            return JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally { conn.disconnect() }
    }

    fun getAuthorizedJson(url: String, expectedAccount: String? = null): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000
            authorizeRequest(conn, expectedAccount)
            val status = conn.responseCode
            val requestId = conn.getHeaderField("x-request-id").orEmpty()
            check(status in 200..299) { "模型目录请求失败（HTTP " + status + "）" +
                if (requestId.isBlank()) "" else " · 请求 " + requestId }
            return JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally { finishRequest(conn); conn.disconnect() }
    }
}
