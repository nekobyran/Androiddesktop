package io.github.androiddesktop

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hegimi's own Codex account. The CLI owns its credentials in a dedicated CODEX_HOME;
 * this class exchanges only app-server account messages and never opens its auth file.
 */
internal class HegimiCodexAccount private constructor(private val linux: LinuxEnvironment) {
    companion object {
        private const val VERSION = "0.169.0"
        private const val RUNTIME = "/root/.hegimi-codex-runtime"
        private const val CODEX_HOME = "/root/.hegimi-codex"
        private val removedEnvironment = setOf(
            "OPENAI_API_KEY", "CODEX_API_KEY", "CODEX_ACCESS_TOKEN", "OPENAI_BASE_URL",
        )
        @Volatile private var shared: HegimiCodexAccount? = null

        fun get(linux: LinuxEnvironment): HegimiCodexAccount = shared ?: synchronized(this) {
            shared ?: HegimiCodexAccount(linux).also { shared = it }
        }
    }

    private data class Window(val name: String, val used: Double?, val minutes: Int?, val resetsAt: Long?)
    private data class Credits(val kind: String = "unavailable", val balance: String? = null)
    private class AccountFailure(message: String) : Exception(message)
    private data class State(
        val busy: Boolean = false,
        val connected: Boolean = false,
        val message: String = "尚未连接 ChatGPT",
        val email: String? = null,
        val plan: String? = null,
        val verificationUrl: String? = null,
        val userCode: String? = null,
        val credits: Credits = Credits(),
        val windows: List<Window> = emptyList(),
    )

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "hegimi-codex-account").apply { isDaemon = true }
    }
    @Volatile private var state = State()
    @Volatile private var client: Rpc? = null
    private var loginId: String? = null
    private val turns = ConcurrentHashMap<String, TurnHandler>()

    internal interface TurnHandler {
        fun event(method: String, params: JSONObject)
        fun request(rpc: Rpc, id: Any, method: String, params: JSONObject)
        fun stopped()
    }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
    fun verificationUrl(): String? = state.verificationUrl
    fun isConnected(): Boolean = state.connected
    internal fun registerTurn(threadId: String, handler: TurnHandler) { turns[threadId] = handler }
    internal fun unregisterTurn(threadId: String) { turns.remove(threadId) }
    internal fun connection(): Rpc = connect()

    fun stateJson(): JSONObject {
        val current = state
        val windows = JSONArray()
        current.windows.forEach {
            windows.put(JSONObject().put("name", it.name).put("used", it.used ?: JSONObject.NULL)
                .put("minutes", it.minutes ?: JSONObject.NULL).put("resetsAt", it.resetsAt ?: JSONObject.NULL))
        }
        return JSONObject().put("busy", current.busy).put("connected", current.connected)
            .put("message", current.message).put("email", current.email ?: JSONObject.NULL)
            .put("plan", current.plan ?: JSONObject.NULL)
            .put("verificationUrl", current.verificationUrl ?: JSONObject.NULL)
            .put("userCode", current.userCode ?: JSONObject.NULL)
            .put("credits", JSONObject().put("kind", current.credits.kind)
                .put("balance", current.credits.balance ?: JSONObject.NULL))
            .put("windows", windows)
    }

    private fun publish(value: State) {
        state = value
        listeners.forEach { it() }
    }

    fun refresh() = submit {
        if (loginId != null) return@submit
        if (!runtimeReady()) {
            publish(State(message = "首次连接需下载官方 Codex 运行包，约 184–186 MiB。"))
            return@submit
        }
        publish(state.copy(busy = true, message = "正在读取账号…"))
        readAccount(connect())
    }

    fun login() = submit {
        if (loginId != null) return@submit
        publish(state.copy(busy = true, message = "正在准备官方 Codex 运行时；首次下载约 184–186 MiB…"))
        ensureRuntime()
        val rpc = connect()
        if (readAccount(rpc)) return@submit
        publish(state.copy(busy = true, message = "正在申请设备码…"))
        val response = rpc.request("account/login/start", JSONObject().put("type", "chatgptDeviceCode"))
        check(response.optString("type") == "chatgptDeviceCode")
        val id = response.getString("loginId")
        val url = response.getString("verificationUrl")
        val parsed = android.net.Uri.parse(url)
        check(parsed.scheme == "https" && parsed.host == "auth.openai.com")
        loginId = id
        publish(state.copy(busy = false, message = "请在浏览器输入设备码并完成授权。",
            verificationUrl = url, userCode = response.getString("userCode")))
    }

    fun cancel() = submit {
        val id = loginId ?: return@submit
        connect().request("account/login/cancel", JSONObject().put("loginId", id))
        loginId = null
        publish(State(message = "已取消登录。"))
    }

    /** Stop the dedicated app-server without revoking its saved ChatGPT login. */
    fun stop() {
        turns.values.forEach { it.stopped() }
        worker.execute {
            loginId = null
            client?.close()
            client = null
            publish(State(message = "Codex CLI 已停用。"))
        }
    }

    fun logout() = submit {
        publish(state.copy(busy = true, message = "正在退出…"))
        connect().request("account/logout")
        loginId = null
        publish(State(message = "已退出 ChatGPT。"))
    }

    private fun submit(action: () -> Unit) {
        worker.execute {
            try {
                action()
            } catch (error: Exception) {
                turns.values.forEach { it.stopped() }
                client?.close()
                client = null
                loginId = null
                publish(state.copy(busy = false, connected = false, email = null, plan = null,
                    verificationUrl = null, userCode = null, credits = Credits(), windows = emptyList(),
                    message = (error as? AccountFailure)?.message
                        ?: "Codex 账户服务不可用，请检查网络后重试。"))
            }
        }
    }

    private fun readAccount(rpc: Rpc): Boolean {
        val account = rpc.request("account/read", JSONObject().put("refreshToken", false))
            .optJSONObject("account")
        if (account?.optString("type") != "chatgpt") {
            publish(State(message = "尚未连接 ChatGPT。"))
            return false
        }
        val connected = State(connected = true, message = "ChatGPT 已连接；正在读取额度。",
            email = account.stringOrNull("email"), plan = account.stringOrNull("planType"))
        publish(connected)
        try {
            val result = rpc.request("account/rateLimits/read")
            val limits = result.getJSONObject("rateLimits")
            val credits = limits.optJSONObject("credits")
            val creditState = when {
                credits == null -> Credits()
                credits.optBoolean("unlimited") -> Credits("unlimited")
                credits.stringOrNull("balance") != null -> Credits("balance", credits.stringOrNull("balance"))
                credits.has("hasCredits") && !credits.isNull("hasCredits") && credits.optBoolean("hasCredits") ->
                    Credits("available")
                credits.has("hasCredits") && !credits.isNull("hasCredits") -> Credits("none")
                else -> Credits()
            }
            val windows = mutableListOf<Window>()
            val byId = result.optJSONObject("rateLimitsByLimitId")
            if (byId == null || byId.length() == 0) addWindows(windows, limits)
            else {
                val ids = byId.keys()
                while (ids.hasNext()) byId.optJSONObject(ids.next())?.let { addWindows(windows, it) }
            }
            publish(connected.copy(message = "ChatGPT 已连接，可用于对话和工具。",
                credits = creditState, windows = windows))
        } catch (_: Exception) {
            publish(connected.copy(message = "ChatGPT 已连接，当前未能读取额度；可刷新重试。"))
        }
        return true
    }

    private fun addWindows(output: MutableList<Window>, limits: JSONObject) {
        val name = limits.stringOrNull("limitName") ?: limits.stringOrNull("limitId") ?: "Codex"
        listOf("primary", "secondary").forEach { key ->
            val window = limits.optJSONObject(key) ?: return@forEach
            output.add(Window(name, window.numberOrNull("usedPercent")?.toDouble(),
                window.numberOrNull("windowDurationMins")?.toInt(), window.numberOrNull("resetsAt")?.toLong()))
        }
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null
    private fun JSONObject.numberOrNull(key: String): Number? =
        if (has(key) && !isNull(key)) opt(key) as? Number else null

    @Synchronized private fun connect(): Rpc {
        client?.let { if (it.alive) return it }
        if (!linux.isInstalled()) throw AccountFailure("ASL Linux 环境尚未就绪。")
        if (!runtimeReady()) throw AccountFailure("官方 Codex 运行时尚未安装。")
        File(linux.homeDir(), ".hegimi-codex").mkdirs()
        val process = linux.startCommand(
            "$RUNTIME/bin/codex -c 'cli_auth_credentials_store=\"file\"' app-server --listen stdio://",
            mergeErrorStream = false,
            extraEnv = mapOf("CODEX_HOME" to CODEX_HOME),
            unsetEnv = removedEnvironment,
        )
        val rpc = Rpc(process,
            notification = { method, params ->
                if (method == "account/login/completed") worker.execute {
                    if (params.stringOrNull("loginId") != loginId || loginId == null) return@execute
                    loginId = null
                    if (params.optBoolean("success")) submit { readAccount(connect()) }
                    else publish(State(message = "ChatGPT 登录未完成，请重试。"))
                }
                turns[params.optString("threadId")]?.event(method, params)
            },
            serverRequest = { peer, id, method, params ->
                val handler = turns[params.optString("threadId")]
                if (handler == null) peer.fail(id) else handler.request(peer, id, method, params)
            },
            stopped = { peer ->
                if (client === peer) turns.values.forEach { it.stopped() }
            }
        )
        try {
            rpc.request("initialize", JSONObject().put("clientInfo",
                JSONObject().put("name", "hegimi").put("title", "hegimi").put("version", "0.3"))
                .put("capabilities", JSONObject().put("experimentalApi", true)))
            rpc.notify("initialized")
        } catch (error: Exception) {
            rpc.close()
            throw error
        }
        client = rpc
        return rpc
    }

    private fun runtimeReady(): Boolean {
        val dir = File(linux.homeDir(), ".hegimi-codex-runtime")
        val manifest = File(dir, "codex-package.json")
        if (!manifest.isFile || !manifest.canRead()) return false
        return listOf("bin/codex", "bin/codex-code-mode-host", "bin/codex-exec-server",
            "codex-path/rg", "codex-resources/bwrap").all { path ->
            val executable = File(dir, path)
            executable.isFile && executable.canExecute()
        }
    }

    private fun ensureRuntime() {
        val target = when {
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull()?.startsWith("arm64") == true ->
                "aarch64-unknown-linux-musl"
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "x86_64" ->
                "x86_64-unknown-linux-musl"
            else -> throw AccountFailure("官方 Codex 运行时仅支持 ARM64 和 x86_64。")
        }
        if (!linux.isInstalled()) {
            if (!linux.hasBundledEnvironment()) throw AccountFailure("当前设备架构没有随包 ASL 环境。")
            linux.startBundledSetup()
            if (linux.awaitSetupResult(15L * 60_000L)?.success != true)
                throw AccountFailure("ASL 安装或验证失败。")
        }
        if (!runtimeReady()) {
            val directory = File(linux.homeDir(), ".hegimi-codex-runtime").apply { mkdirs() }
            val archive = File(directory, "codex.tar.gz")
            val url = "https://github.com/openai/codex/releases/download/rust-v$VERSION/codex-package-$target.tar.gz"
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 30_000
                connection.readTimeout = 120_000
                connection.instanceFollowRedirects = true
                if (connection.responseCode !in 200..299) throw AccountFailure("下载官方 Codex 失败，请检查网络。")
                connection.inputStream.use { input -> archive.outputStream().use { input.copyTo(it) } }
                val length = connection.contentLengthLong
                if (length >= 0 && archive.length() != length) throw AccountFailure("Codex 下载不完整，请重试。")
            } catch (_: IOException) {
                throw AccountFailure("下载官方 Codex 失败，请检查网络。")
            } finally {
                connection.disconnect()
            }
            val extracted = linux.runCommand(
                "tar -xzf $RUNTIME/codex.tar.gz -C $RUNTIME && " +
                    "chmod 755 $RUNTIME/bin/codex $RUNTIME/bin/codex-code-mode-host " +
                    "$RUNTIME/bin/codex-exec-server $RUNTIME/codex-path/rg $RUNTIME/codex-resources/bwrap",
                180_000,
            )
            if (!extracted.success || !runtimeReady()) throw AccountFailure("Codex 运行时解包失败。")
            archive.delete()
        }
        val version = linux.runCommand(
            "env -u OPENAI_API_KEY -u CODEX_API_KEY -u CODEX_ACCESS_TOKEN -u OPENAI_BASE_URL " +
                "CODEX_HOME=$CODEX_HOME $RUNTIME/bin/codex --version", 60_000,
        )
        if (!version.success || !version.output.contains(VERSION))
            throw AccountFailure("官方 Codex 无法在当前 ASL 环境运行，尚未开始授权。")
    }

    internal class Rpc(
        private val process: java.lang.Process,
        private val notification: (String, JSONObject) -> Unit,
        private val serverRequest: (Rpc, Any, String, JSONObject) -> Unit,
        private val stopped: (Rpc) -> Unit,
    ) {
        private val nextId = AtomicInteger()
        private val pending = ConcurrentHashMap<Int, CompletableFuture<JSONObject>>()
        private val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
        val alive: Boolean get() = try {
            process.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }

        init {
            Thread({ try {
                process.errorStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (input.read(buffer) >= 0) Unit
                }
            } catch (_: IOException) { } },
                "hegimi-codex-stderr").apply { isDaemon = true; start() }
            Thread({
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { line ->
                            val message = JSONObject(line)
                            val method = message.optString("method")
                            if (method.isNotEmpty()) {
                                if (message.has("id")) serverRequest(this, message.get("id"), method,
                                    message.optJSONObject("params") ?: JSONObject())
                                else notification(method, message.optJSONObject("params") ?: JSONObject())
                            } else if (message.has("id")) pending.remove(message.getInt("id"))?.complete(message)
                        }
                    }
                } catch (_: Exception) {
                    process.destroy()
                } finally {
                    pending.values.forEach { it.completeExceptionally(IOException("Codex process stopped")) }
                    pending.clear()
                    stopped(this)
                }
            }, "hegimi-codex-stdout").apply { isDaemon = true; start() }
        }

        fun request(method: String, params: JSONObject? = null): JSONObject {
            val id = nextId.incrementAndGet()
            val result = CompletableFuture<JSONObject>()
            pending[id] = result
            try {
                val request = JSONObject().put("id", id).put("method", method)
                if (params != null) request.put("params", params)
                send(request)
                val reply = result.get(60, TimeUnit.SECONDS)
                check(!reply.has("error"))
                return reply.getJSONObject("result")
            } finally {
                pending.remove(id)
            }
        }

        fun notify(method: String) = send(JSONObject().put("method", method).put("params", JSONObject()))
        fun reply(id: Any, result: JSONObject) = send(JSONObject().put("id", id).put("result", result))
        fun fail(id: Any) = send(JSONObject().put("id", id)
            .put("error", JSONObject().put("code", -32601).put("message", "Unsupported request")))

        private fun send(message: JSONObject) = synchronized(writer) {
            writer.write(message.toString())
            writer.newLine()
            writer.flush()
        }

        fun close() {
            process.destroy()
            runCatching { writer.close() }
        }
    }
}
