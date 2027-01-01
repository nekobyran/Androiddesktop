package io.github.androiddesktop

import ai.ainavol.sdk.ModelPickerNative
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.net.URI
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Host adapter for declared providers. The SDK owns visibility and model routing. */
internal class HegimiProviderCatalog(
    context: Context,
    private val store: NekoAgentConfigStore,
    private val account: HegimiChatGptPlugin,
    private val installed: () -> List<NekoAgentPlugin>,
    private val changed: () -> Unit,
    private val report: (String, Boolean) -> Unit,
    private val codex: HegimiCodexProvider? = null,
) {
    private val enabled = context.applicationContext.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private class Discovery(val thread: Thread, val driver: HegimiModelProvider, val endpoint: String)
    private val jobs = mutableMapOf<String, Discovery>()
    private val errors = mutableMapOf<String, String>()
    private val bundled = JSONArray(context.assets.open("neko-agent/official-providers.json")
        .bufferedReader().use { it.readText() }).objects().map { item ->
        val declaration = item.getJSONObject("provider")
        Plugin(HegimiModelProviders.declared(item.getString("id"), item.getString("name"), declaration), declaration, true)
    }
    val plugins = listOfNotNull(codex?.let { Triple(it.id, it.name, "使用独立的 ChatGPT 账号和 ASL 中的官方 Codex app-server") }) + bundled.map {
        Triple(it.id, it.name, if (it.id == API) "连接多个自定义兼容服务，管理模型和密钥" else "连接 ${it.name}，管理模型并发起对话")
    }

    private data class Plugin(val driver: HegimiModelProvider, val declaration: JSONObject, val enabled: Boolean) {
        val id get() = driver.id
        val name get() = driver.name
        val endpoint get() = declaration.optString("endpoint")
        val local get() = declaration.optBoolean("local")
    }

    private data class Source(
        val id: String,
        val plugin: Plugin,
        val name: String,
        val endpoint: String,
        val connected: Boolean,
        val items: List<JSONObject>,
        val accountId: String? = null,
        val manual: JSONArray = JSONArray(),
    ) {
        val available get() = plugin.enabled && connected
        fun config(model: String = "") = AgentEngine.Config(providerId = id, pluginId = plugin.id,
            accountId = accountId, endpoint = endpoint, model = model, providerEnabled = available)
    }

    private fun declarations(): List<Plugin> {
        val external = installed().mapNotNull { plugin ->
            plugin.provider?.let { Plugin(HegimiModelProviders.declared(plugin.id, plugin.name, it), it, plugin.enabled) }
        }
        return bundled.map { it.copy(enabled = enabled.getBoolean(it.id, true)) } + external
    }

    private val accountProvider get() = account.providerId
    private var sources = emptyList<Source>()
    private var preferences = JSONObject()
    private var view = JSONArray()
    var active = inactive()
        private set

    private fun inactive() = AgentEngine.Config(endpoint = "", model = "", providerId = "", pluginId = "",
        imageInput = false, providerEnabled = false)

    private fun inventory(): List<Source> {
        val records = store.records()
        val list = mutableListOf<Source>()
        val accountId = account.activeAccountId
        val gpt = Plugin(account, JSONObject(), account.enabled)
        list.add(Source(accountProvider, gpt, gpt.name, "", accountId != null && account.connected,
            records.optJSONObject(accountProvider)?.optJSONArray("discovered")?.objects().orEmpty(), accountId))
        val declarations = declarations()
        for (plugin in declarations) {
            val ids = if (plugin.id == API) records.keys().asSequence()
                .filter { records.getJSONObject(it).optString("plugin") == API }.sorted().toList()
            else listOf(if (plugin.id.startsWith("official-")) plugin.id else "plugin." + plugin.id)
            for (id in ids) {
                val record = records.optJSONObject(id)
                val endpoint = if (plugin.id == API) {
                    record?.optString("endpoint")?.takeIf(::validEndpoint).orEmpty()
                } else plugin.endpoint
                // Replacing an installed manifest does not transfer a key to its new endpoint.
                val same = record != null && endpoint.isNotEmpty() && record.optString("plugin") == plugin.id && record.optString("endpoint") == endpoint
                val name = if (plugin.id == API) record!!.getString("name") else if (plugin.id == HegimiModelProviders.OPENAI) "OpenAI · API Key" else plugin.name
                val manual = if (same) record?.optJSONArray("manual") ?: JSONArray() else JSONArray()
                val models = if (same) {
                    val discovered = record?.optJSONArray("discovered")?.objects().orEmpty()
                    val declared = plugin.declaration.optJSONArray("models")?.strings().orEmpty()
                    val custom = (manual.strings() + declared).map { HegimiModels.Item(it, it).json() }
                    (discovered + custom).distinctBy { it.getString("id") }
                } else emptyList()
                list.add(Source(id, plugin, name, endpoint, same && (plugin.local || store.hasKey(id)), models, manual = manual))
            }
        }
        codex?.let { cli ->
            if (!cli.connected) cli.models = emptyList()
            val plugin = Plugin(cli, JSONObject(), cli.enabled)
            list.add(Source(cli.id, plugin, cli.name, "", cli.connected, cli.models.map { it.json() }))
        }
        return list
    }

    private fun resolve(action: JSONObject): JSONObject {
        val providers = JSONArray()
        val saved = store.preferences()
        val selected = if (action.optString("kind") == "select") action.optString("provider")
            else saved.optJSONObject("selected")?.optString("provider")
        sources.forEach { source ->
            providers.put(JSONObject().put("id", source.id).put("plugin", source.plugin.id)
                .put("available", source.available && (source.plugin.driver !== codex || selected == source.id))
                .put("models", JSONArray(source.items.map { it.getString("id") })))
        }
        val request = JSONObject().put("version", ModelPickerNative.ABI_VERSION).put("providers", providers)
            .put("preferences", saved).put("action", action)
        val result = ModelPickerNative.nativeResolveModels(request.toString().toByteArray(Charsets.UTF_8))
        return JSONObject(String(result, Charsets.UTF_8))
    }

    fun sync(action: JSONObject = operation("sync")) {
        sources = inventory()
        jobs.filter { (id, job) ->
            sources.none { it.id == id && it.available && it.endpoint == job.endpoint }
        }.keys.forEach(::cancel)
        val snapshot = resolve(action)
        preferences = snapshot.getJSONObject("preferences")
        if (action.getString("kind") != "sync") store.setPreferences(preferences)
        val route = snapshot.optJSONObject("route")
        active = if (route == null) inactive() else {
            val source = sources.first { it.id == route.getString("provider") && it.plugin.id == route.getString("plugin") }
            val model = route.getString("model")
            store.withOptions(source.config(model), source.items.first { it.getString("id") == model })
        }
        view = JSONArray()
        for (source in sources) {
            val disabled = preferences.optJSONObject("disabled")?.optJSONArray(source.id)?.strings().orEmpty().toSet()
            val items = JSONArray()
            source.items.forEach { item -> items.put(item.put("enabled", item.getString("id") !in disabled)) }
            view.put(JSONObject().put("id", source.id).put("name", source.name).put("plugin", source.plugin.id)
                .put("manual", source.manual)
                .put("enabled", source.plugin.enabled).put("connected", source.connected)
                .put("chatgpt", source.plugin.driver === account).put("codexCli", source.plugin.driver === codex)
                .put("custom", source.plugin.id == API)
                .put("local", source.plugin.local)
                .put("endpoint", source.endpoint.substringBefore('?')).put("items", items)
                .put("loading", jobs.containsKey(source.id))
                .put("error", if (source.plugin.id == API && source.endpoint.isEmpty())
                    "原地址无法安全使用，请重新填写服务地址并连接。" else errors[source.id].orEmpty()))
        }
    }

    fun json() = JSONObject().put("providers", view).put("customEnabled", enabled.getBoolean(API, true))

    fun configJson() = JSONObject().put("providerId", active.providerId).put("pluginId", active.pluginId)
        .put("providerName", sources.firstOrNull { it.id == active.providerId }?.name.orEmpty())
        .put("connected", active.providerEnabled).put("model", active.model)
        .put("chatgpt", active.chatgpt).put("contextTokens", active.contextTokens)
        .put("reasoningEffort", active.reasoningEffort)
        .put("reasoningEfforts", JSONArray(active.reasoningEfforts))
        .put("defaultReasoningEffort", active.defaultReasoningEffort)
        .put("contextOverride", active.contextOverride).put("contextLimit", active.contextLimit)
        .put("reserveTokens", active.reserveTokens).put("maxRounds", active.maxRounds)
        .put("historyTurns", active.historyTurns)
        .put("imageInput", active.imageInput).put("streamReplies", active.streamReplies)

    fun accountState(state: JSONObject): JSONObject {
        val models = JSONArray()
        view.objects().firstOrNull { it.optBoolean("chatgpt") }?.optJSONArray("items")
            ?.objects()?.filter { it.getBoolean("enabled") }?.forEach { models.put(it) }
        return state.put("models", models).put("modelLoading", jobs.containsKey(accountProvider))
            .put("modelError", errors[accountProvider].orEmpty())
            .put("selectedModel", if (active.chatgpt) active.model else "")
            .put("usingChatgptPlan", active.chatgpt && active.providerEnabled)
    }

    /** Read credentials only for the matching action, not for every UI state update. */
    fun selectedDriver(): HegimiModelProvider? = sources.firstOrNull { it.id == active.providerId }?.plugin?.driver

    // The opaque identity changes on a vault replacement, including edits from another window.
    private val quotaPrefs = context.applicationContext.getSharedPreferences("neko_agent_config", Context.MODE_PRIVATE)
    private var quotaRecord: String? = null
    private var quotaIdentity = Any()

    internal fun quotaAuthorization(id: String, endpoint: String): Any? {
        if (active.providerId != id || active.pluginId != id || active.endpoint != endpoint ||
            !active.providerEnabled || !enabled.getBoolean(id, true) ||
            bundled.none { it.id == id && it.endpoint == endpoint }) return null
        val record = quotaPrefs.getString("credential.$id", null)
        if (quotaRecord != record) {
            quotaRecord = record
            quotaIdentity = Any()
        }
        return if (record == null) null else quotaIdentity
    }

    internal fun quotaKeyReader(id: String, endpoint: String, identity: Any): (() -> String?)? {
        if (quotaAuthorization(id, endpoint) !== identity) return null
        val record = quotaRecord
        return {
            val key = store.apiKey(id)
            key.takeIf { it.isNotBlank() && quotaPrefs.getString("credential.$id", null) == record }
        }
    }

    fun taskConfig(message: JSONObject): AgentEngine.Config {
        sync()
        val id = message.getString("providerId")
        val model = message.getString("model")
        require(id == active.providerId && permits(id, model)) { "所选模型不可用" }
        val provider = source(id)
        val item = provider.items.first { it.getString("id") == model }
        val config = store.withOptions(provider.config(model), item)
        val effort = message.optString("effort").ifBlank { config.reasoningEffort }
        require(effort.isBlank() || effort in config.reasoningEfforts) { "所选模型不支持该档位" }
        return authorized(config.copy(reasoningEffort = effort))
    }

    fun requestConfig(): AgentEngine.Config {
        sync()
        return authorized(active)
    }

    private fun authorized(config: AgentEngine.Config): AgentEngine.Config =
        if (!config.providerEnabled || config.chatgpt || config.pluginId == HegimiCodexProvider.ID) config else config.copy(apiKey = store.apiKey(config.providerId))

    private fun source(id: String): Source = sources.firstOrNull { it.id == id }
        ?: throw IllegalArgumentException("此供应商已移除，请重新选择。")

    fun handle(message: JSONObject) {
        try {
            val id = message.optString("provider")
            val kind = message.getString("operation")
            sync()
            when (kind) {
                "connect" -> connect(id, message)
                "connect-go" -> {
                    val original = source("official-opencode")
                    val go = source("official-opencode-go")
                    require(original.available && go.plugin.enabled && !go.connected) { "请检查 OpenCode 的连接和启用状态。" }
                    connect(go.id, JSONObject().put("apiKey", store.apiKey(original.id)))
                }
                "refresh" -> refresh(id)
                "select" -> {
                    val model = message.getString("model")
                    check(source(id).available) { "当前供应商未连接或已停用。" }
                    sync(operation("select").put("provider", id).put("model", model))
                }
                "set-enabled" -> sync(operation("set_enabled").put("provider", id)
                    .put("models", message.getJSONArray("models")).put("enabled", message.getBoolean("enabled")))
                "disconnect" -> {
                    require(source(id).plugin.driver !== codex) { "请在 Codex CLI 中退出账号。" }
                    require(source(id).plugin.driver !== account) { "请在 OpenAI 中断开账号。" }
                    cancel(id)
                    val next = resolve(operation("forget").put("provider", id))
                    store.forget(id, next.getJSONObject("preferences"))
                    sync()
                }
                "options", "effort" -> {
                    require(active.providerEnabled && active.providerId == id && active.model == message.optString("model")) {
                        "模型已切换，请重新确认设置。"
                    }
                    val changes = JSONObject()
                    if (kind == "effort" || message.has("reasoningEffort")) {
                        val effort = message.opt("reasoningEffort") as? String
                        require(effort != null && (effort.isEmpty() || effort in active.reasoningEfforts)) {
                            "当前模型不支持此思考档位。"
                        }
                        changes.put("reasoningEffort", effort)
                    }
                    if (kind == "options") collectOptions(message, changes)
                    store.saveOptions(active, changes)
                    report("模型偏好已保存", false)
                    sync()
                }
                else -> throw IllegalArgumentException("无法识别模型操作。")
            }
            changed()
        } catch (e: IllegalArgumentException) {
            report(e.message ?: "请检查服务地址和模型。", true)
        } catch (e: IllegalStateException) {
            report("当前模型不可用，请检查连接和启用状态。", true)
        } catch (e: java.security.GeneralSecurityException) {
            report("Android 无法访问凭据，请重新连接。", true)
        }
    }

    private fun collectOptions(message: JSONObject, changes: JSONObject) {
        fun number(key: String, current: Int, range: IntRange, error: String): Int {
            if (!message.has(key)) return current
            val value = message.optString(key).toIntOrNull()
            require(value != null && value in range) { error }
            changes.put(key, value)
            return value
        }
        val limit = number("contextTokens", active.contextOverride, 0..Int.MAX_VALUE, "上下文上限必须为非负整数。")
        require(limit == 0 || limit >= 1024) { "上下文上限至少为 1,024，填 0 使用自动设置。" }
        require(active.contextLimit <= 0 || limit <= active.contextLimit) { "上下文长度不能超过模型标称上限。" }
        val effective = if (limit == 0) minOf(active.contextLimit.takeIf { it > 0 } ?: Int.MAX_VALUE, AgentEngine.DEFAULT_CONTEXT) else limit
        val reserve = number("reserveTokens", active.reserveTokens, 0..Int.MAX_VALUE, "预留量必须为非负整数。")
        require(effective == 0 || reserve < effective) { "预留量必须小于上下文上限。" }
        number("maxRounds", active.maxRounds, 0..Int.MAX_VALUE, "工具轮数须为非负整数，0 表示自动。")
        number("historyTurns", active.historyTurns, 0..100, "历史轮数须为 0 到 100。")
        for (key in listOf("imageInput", "streamReplies")) {
            if (message.has(key)) {
                val value = message.opt(key)
                require(value is Boolean) { "开关值无效。" }
                changes.put(key, value)
            }
        }
    }

    private fun connect(requested: String, message: JSONObject) {
        val fresh = requested.isBlank()
        val current = if (fresh) null else source(requested)
        val plugin = current?.plugin ?: bundled.first { it.id == API }
        require(plugin.driver !== codex) { "请使用 Codex CLI 独立账号登录。" }
        require(plugin.driver !== account && plugin.enabled && enabled.getBoolean(plugin.id, true)) { "请先启用供应商插件。" }
        val id = if (fresh) "custom." + UUID.randomUUID() else requested
        val name = if (plugin.id == API) message.optString("name").trim() else if (plugin.id == HegimiModelProviders.OPENAI) "OpenAI · API Key" else plugin.name
        require(name.isNotEmpty() && name.length <= 64) { "请填写不超过 64 个字符的供应商名称。" }
        val endpoint = if (plugin.id == API) message.optString("endpoint").trim().trimEnd('/') else plugin.endpoint
        require(validEndpoint(endpoint)) {
            "请使用 HTTPS 服务地址或本机回环地址，不要在地址中填写密钥。"
        }
        val secret = if (plugin.local) null else message.optString("apiKey").trim().ifBlank { null }
        val keep = current?.connected == true && current.endpoint == endpoint
        require(plugin.local || secret != null || keep) { "新连接或更改地址时需输入对应的 API 密钥。" }
        val manual = message.optJSONArray("manual")?.strings().orEmpty().map { model ->
            when (plugin.id) {
                "official-opencode-go" -> model.removePrefix("opencode-go/")
                "official-opencode" -> {
                    require(!model.startsWith("opencode-go/")) { "请在 OpenCode Go 订阅连接中添加此模型。" }
                    model.removePrefix("opencode/")
                }
                else -> model
            }
        }.distinct()
        require(manual.all { NekoAgentConfigStore.MODEL_ID.matches(it) }) { "模型 ID 只允许字母、数字及 . _ : / -，最多 128 字符。" }
        val record = JSONObject().put("plugin", plugin.id).put("name", name).put("endpoint", endpoint)
            .put("manual", JSONArray(manual))
        if (keep && secret == null) record.put("discovered", store.records().getJSONObject(id).optJSONArray("discovered"))
        if (!fresh && !keep) {
            val cleared = resolve(operation("forget").put("provider", id))
            store.setPreferences(cleared.getJSONObject("preferences"))
        }
        cancel(id)
        store.put(id, record, secret, resetOptions = !fresh && !keep)
        sync()
        report("已保存 $name", false)
        refresh(id)
    }

    fun refresh(id: String) {
        val source = source(id)
        require(source.available) { "请先连接并启用该供应商。" }
        cancel(id)
        val snapshot = authorized(source.config())
        val task = Thread({
            val thread = Thread.currentThread()
            val result = runCatching { source.plugin.driver.listModels(snapshot) }
            main.post {
                if (jobs[id]?.thread !== thread) return@post
                jobs.remove(id)
                val current = inventory().firstOrNull { it.id == id }
                if (current?.available != true || current.endpoint != source.endpoint) return@post
                result.onSuccess { items ->
                    val valid = items.filter { NekoAgentConfigStore.MODEL_ID.matches(it.id) }.distinctBy { it.id }
                    if (codex != null && source.plugin.driver === codex) {
                        codex.models = valid
                    } else {
                        val record = store.records().optJSONObject(id) ?: JSONObject().put("plugin", HegimiModelProviders.OPENAI)
                        record.put("discovered", JSONArray(valid.map { it.json() }))
                        store.put(id, record)
                    }
                    if (valid.isEmpty()) errors[id] = "服务没有返回可用模型。"
                    else if (items.size != valid.size) errors[id] = "已略过重复或不支持的模型 ID。"
                }.onFailure { error ->
                    val code = Regex("HTTP [0-9]{3}").find(error.message.orEmpty())?.value
                    errors[id] = if (source.plugin.driver === codex)
                        "无法读取 Codex CLI 模型，请检查独立账号和 ASL 运行环境后刷新。"
                    else if (code == "HTTP 402" && source.plugin.driver !== account)
                        HegimiChatTransport.paymentMessage(java.net.URL(source.endpoint))
                    else "获取模型失败" + (code?.let { "（$it）" } ?: "") +
                        if (source.plugin.driver === account) "，请重新授权或刷新。" else "，可手动填写模型 ID。"
                }
                sync()
                changed()
            }
        }, "hegimi-models-$id")
        task.isDaemon = true
        jobs[id] = Discovery(task, source.plugin.driver, source.endpoint)
        sync()
        task.start()
    }

    fun cancel(id: String) {
        jobs.remove(id)?.let {
            it.thread.interrupt()
            it.driver.cancel(it.thread)
        }
        errors.remove(id)
    }

    fun permits(provider: String, model: String): Boolean {
        val source = sources.firstOrNull { it.id == provider } ?: return false
        return source.available && source.items.any { it.getString("id") == model && it.getBoolean("enabled") }
    }

    fun removePlugin(plugin: String) {
        val id = "plugin.$plugin"
        cancel(id)
        val next = resolve(operation("forget").put("provider", id))
        store.forget(id, next.getJSONObject("preferences"))
        sync()
    }

    fun changedPlugin(id: String) {
        if (codex != null && id == codex.id) codex.pluginChanged(codex.enabled)
        sources.filter { it.plugin.id == id }.forEach { cancel(it.id) }
        sync()
    }

    fun dispose() {
        jobs.keys.toList().forEach(::cancel)
    }

    companion object {
        private const val API = HegimiModelProviders.OFFICIAL_MODEL_PROVIDER
        private fun validEndpoint(endpoint: String): Boolean {
            val uri = try { URI(endpoint) } catch (_: java.net.URISyntaxException) { return false }
            if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null)
                return false
            return uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1", "[::1]"))
        }

        private fun operation(kind: String) = JSONObject().put("kind", kind)
        private fun JSONArray.strings() = List(length()) { getString(it) }
        private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
    }
}
