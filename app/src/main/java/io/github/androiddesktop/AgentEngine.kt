package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.File
import java.io.ByteArrayOutputStream
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64

/**
 * 轻量级 Agent 引擎（需求 19，参考 PI Agent 的工具循环思路）：
 *
 *   LLM 输出 tool call → 执行（本机 ShellCommandBus）→ 结果回填 → 再次请求，
 *   直到模型不再请求工具或达到最大轮数。
 *
 * 不内置任何 key。支持 OpenAI 兼容的 `/chat/completions` 端点。
 */
class AgentEngine(
    private val bus: ShellCommandBus,
    context: android.content.Context,
) {
    private val chatgptAccount = HegimiSiwcAccount.get(context.applicationContext)

    data class Config(
        val endpoint: String = "https://api.openai.com/v1/chat/completions",
        val model: String = "gpt-4o-mini",
        val apiKey: String = "",
        val chatgpt: Boolean = false,
        val contextTokens: Int = 0,
        val imageInput: Boolean = true,
        /** 当前选择的模型提供者插件是否启用；由宿主写入请求快照。 */
        val providerEnabled: Boolean = true,
    )

    data class ContextUsage(val used: Long, val limit: Long? = null, val source: String = "upstream")

    data class ImageView(val title: String, val bytes: ByteArray)
    data class Step(val role: String, val text: String, val toolName: String? = null, val toolArgs: String? = null, val images: List<ImageView> = emptyList())

    data class Result(val reply: String, val steps: List<Step>, val error: String? = null)

    /** 外部扩展工具（插件等）：并入在线 tools 数组，并在原生工具缺失时兜底分发。 */
    internal interface ExtensionTools {
        fun definitions(): JSONArray
        fun nativeEnabled(name: String): Boolean = true
        fun invoke(name: String, args: JSONObject): String?
    }

    /** 执行一轮对话；[emit] 在后台线程被调用，UI 需自行切主线程。 */
    internal fun ask(
        history: List<Step>,
        userMessage: String,
        config: Config,
        maxRounds: Int = 12,
        skill: NekoAgentSkill? = null,
        extensionTools: ExtensionTools? = null,
        profileInstructions: String? = null,
        images: List<ImageView> = emptyList(),
        onUsage: (ContextUsage) -> Unit = {},
        emit: (Step) -> Unit,
    ): Result {
        if (images.isNotEmpty() && !config.imageInput)
            return Result("", emptyList(), "当前模型未启用图片输入。")
        if (images.isNotEmpty() && !config.chatgpt && (config.apiKey.isBlank() || config.endpoint.isBlank() || config.model.isBlank()))
            return Result("", emptyList(), "图片输入需要已配置的在线模型。")
        val selectedHistory = boundedHistory(history, userMessage, config.contextTokens)
        // `/tool` 明确指令先于安装与模型判断：否则插件文本参数含 install/linux 会被当成系统安装。
        if (images.isEmpty() && Regex("""^/tool(?:\s|$)""", RegexOption.IGNORE_CASE).containsMatchIn(userMessage.trim())) {
            val parsed = parseToolDirective(userMessage)
                ?: return runToolDirectiveError(emit)
            if (parsed.first == "view_images") return runDirectImageView(parsed.second, selectedHistory, config, profileInstructions, skill, extensionTools, onUsage, emit)
            return runToolDirective(parsed.first, parsed.second, extensionTools, emit)
        }
        // 通用安装请求（中英文动词 + 多目标）是确定性操作，直接走真实安装编排，
        // 避免模型把“开始安装”当成“已安装”，也保证同一请求在两种模式下结果一致。
        val installTargets = AgentRuntimeSetup.detectInstallTargets(userMessage)
        if (images.isEmpty() && installTargets != null && AgentRuntimeSetup.isPureInstallRequest(userMessage) && extensionTools?.nativeEnabled("agent_install") != false) {
            return runInstallRequest(installTargets, emit)
        }
        return HegimiModelProviders.forConfig(config).run(
            HegimiModelRequest(
                engine = this,
                bus = bus,
                history = selectedHistory,
                userMessage = userMessage,
                config = config,
                maxRounds = maxRounds,
                skill = skill,
                extensionTools = extensionTools,
                profileInstructions = profileInstructions,
                images = images,
                instructions = if (config.chatgpt)
                    chatgptInstructions(skill, profileInstructions, images.isNotEmpty())
                else "",
                onUsage = onUsage,
                emit = emit,
            ),
            chatgptAccount,
        )
    }

    /**
     * 兼容 API 的既有工具循环。由 official-model-provider 调用，
     * 保留原有请求、工具分发和收尾行为，避免在插件层复制循环。
     */
    internal fun runCompatibleTurn(request: HegimiModelRequest): Result {
        val config = request.config
        if (config.apiKey.isBlank() || config.endpoint.isBlank() || config.model.isBlank()) {
            return Result("", emptyList(), "请在模型设置中填写 API 地址、模型 ID 和密钥，或连接 ChatGPT 账号。")
        }

        val steps = ArrayList<Step>()
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
        val profileInstructions = request.profileInstructions
        if (!profileInstructions.isNullOrBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", profileInstructions))
        }
        val skill = request.skill
        if (skill != null) {
            messages.put(
                JSONObject().put("role", "system").put(
                    "content",
                    "当前选中的可复用技能《${skill.title}》：\n${skill.instructions}\n\n" +
                        "以上是附加执行指南；仍须调用工具并以真实返回为准，不得跳过验证或虚构结果。"
                )
            )
        }
        request.history.filter { it.role == "user" || it.role == "assistant" }.forEach {
            val previousImages = if (config.imageInput && it.role == "user") it.images else emptyList()
            messages.put(JSONObject().put("role", it.role).put("content", userContent(it.text, previousImages)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userContent(request.userMessage, request.images)))

        var round = 0
        var pendingImages = emptyList<ImageView>()
        while (round < request.maxRounds) {
            round++
            val response = runCatching { postChat(messages, config, extensionTools = request.extensionTools, onUsage = request.onUsage) }
                .getOrElse { return Result("", steps, "请求失败：${it.message}") }
            val message = response.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?: return Result("", steps, "响应格式异常：${response.toString().take(200)}")
            if (pendingImages.isNotEmpty()) {
                val viewed = Step("image_views", "查看了 ${pendingImages.size} 张图片", images = pendingImages)
                steps.add(viewed); request.emit(viewed)
                pendingImages = emptyList()
            }

            val content = message.opt("content") as? String ?: ""
            val toolCalls = message.optJSONArray("tool_calls")
            android.util.Log.i(
                "NekoAgent",
                "round=$round content=${content.length} tools=${toolCalls?.length() ?: 0} finish=${response.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason")}",
            )
            if (content.isNotBlank()) {
                val s = Step("assistant", content)
                steps.add(s); request.emit(s)
            }
            if (toolCalls == null || toolCalls.length() == 0) {
                if (content.isBlank()) {
                    val reason = message.opt("refusal") as? String
                        ?: response.getJSONArray("choices").getJSONObject(0).optString("finish_reason")
                    return Result("", steps, "模型没有返回正文，请检查模型和输出限制。$reason")
                }
                return Result(content, steps)
            }
            messages.put(message)
            val imagesForNextRound = ArrayList<ImageView>()
            for (i in 0 until toolCalls.length()) {
                val call = toolCalls.optJSONObject(i) ?: continue
                val id = call.optString("id")
                val fn = call.optJSONObject("function") ?: continue
                val name = fn.optString("name")
                val argsRaw = fn.optString("arguments", "{}")
                val argsObj = runCatching { JSONObject(argsRaw) }.getOrDefault(JSONObject())
                steps.add(Step("tool", "调用 $name $argsRaw", name, argsRaw)); request.emit(steps.last())
                val output = if (AgentToolBridge.findTool(name) != null && request.extensionTools?.nativeEnabled(name) == false) {
                    "错误：所属官方插件已停用"
                } else if (name == "view_images" && !config.imageInput) {
                    "错误：当前模型未启用图片输入"
                } else if (name == "view_images") {
                    val paths = argsObj.optJSONArray("paths")
                    if (paths == null || paths.length() == 0 || paths.length() > 4) {
                        "错误：paths 必须包含 1 至 4 个图片路径"
                    } else {
                        val start = imagesForNextRound.size
                        val failures = ArrayList<String>()
                        for (j in 0 until paths.length()) {
                            val path = paths.optString(j)
                            if (imagesForNextRound.size >= 4) { failures.add("最多同时查看 4 张图片"); break }
                            val image = runCatching { readImage(path) }.getOrElse {
                                failures.add("${File(path).name}: ${it.message}"); null
                            }
                            if (image != null) imagesForNextRound.add(image)
                        }
                        "已加载 ${imagesForNextRound.size - start} 张图片，将在下一次模型请求中提供。" +
                            if (failures.isEmpty()) "" else " 读取失败：${failures.joinToString("；")}"
                    }
                } else if (AgentToolBridge.findTool(name) != null) {
                    AgentToolBridge.invoke(bus, name, argsObj) { progress ->
                        val s = Step("tool", progress, name)
                        steps.add(s); request.emit(s)
                    }
                } else {
                    request.extensionTools?.invoke(name, argsObj) ?: "错误：未知工具 $name"
                }
                android.util.Log.i("NekoAgent", "tool=$name out=${output.length}")
                steps.add(Step("tool_result", output, name)); request.emit(steps.last())
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", id)
                        .put("content", output),
                )
            }
            if (imagesForNextRound.isNotEmpty()) {
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", "以下是刚才请求查看的图片。"))
                imagesForNextRound.forEach { image ->
                    content.put(JSONObject().put("type", "text").put("text", image.title))
                    content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}")))
                }
                messages.put(JSONObject().put("role", "user").put("content", content))
                pendingImages = imagesForNextRound
            }
        }
        // 轮数用完但任务可能已经做完：再要一次「不带工具」的收尾，避免长任务停在半截。
        val wrapUp = runCatching { postChat(messages, config, toolsEnabled = false, onUsage = request.onUsage) }.getOrNull()
        if (wrapUp?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message") != null && pendingImages.isNotEmpty()) {
            val viewed = Step("image_views", "查看了 ${pendingImages.size} 张图片", images = pendingImages)
            steps.add(viewed); request.emit(viewed)
        }
        val summary = wrapUp?.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content", "").orEmpty()
        if (summary.isNotBlank()) {
            val step = Step("assistant", summary)
            steps.add(step)
            request.emit(step)
            return Result(summary, steps)
        }
        return Result("（已达到最大工具轮数）", steps)
    }

    /**
     * 直接执行安装编排：每个目标开始/完成都以 tool/assistant Step 正常推送，
     * 最终回复只包含真实校验后的成功/失败，不提前宣称成功。
     */
    private fun runInstallRequest(
        targets: List<String>,
        emit: (Step) -> Unit,
    ): Result {
        val steps = ArrayList<Step>()
        val intro = Step("assistant", "开始安装：${targets.joinToString("、")}（依赖项会自动补齐，等真实校验通过才计为成功）。")
        steps.add(intro); emit(intro)
        val args = JSONObject().put("targets", JSONArray(targets))
        val call = Step("tool", "调用 agent_install $targets", "agent_install", args.toString())
        steps.add(call); emit(call)
        val result = runCatching {
            bus.runAgentInstall(targets) { progress ->
                val s = Step("tool", progress, "agent_install")
                steps.add(s); emit(s)
            }
        }.getOrElse { ShellCommandResult(false, "安装编排异常：${it.message}", 1) }
        val toolResult = Step("tool_result", result.output.trimEnd(), "agent_install")
        steps.add(toolResult); emit(toolResult)
        val summary = if (result.success) {
            "安装完成：所有目标均已通过真实校验。"
        } else {
            "安装未全部成功（exit=${result.exitCode}）。"
        }
        val finalStep = Step("assistant", summary)
        steps.add(finalStep); emit(finalStep)
        return Result(summary, steps)
    }

    /** 解析 `/tool <name> <json>`；仅在调用方已确认 `/tool` 前缀时使用，返回 null 表示参数无效。 */
    private fun parseToolDirective(userMessage: String): Pair<String, JSONObject>? {
        val match = Regex("""^/tool\s+(\S+)(?:\s+([\s\S]+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(userMessage.trim()) ?: return null
        val name = match.groupValues[1].trim()
        if (name.isEmpty()) return null
        val rawArgs = match.groupValues[2].trim()
        val args = if (rawArgs.isEmpty()) JSONObject()
        else runCatching { JSONObject(rawArgs) }.getOrElse {
            return null
        }
        return name to args
    }

    /** `/tool` 指令参数无效时直接返回用法错误，不交给模型或安装编排。 */
    private fun runToolDirectiveError(emit: (Step) -> Unit): Result {
        val steps = ArrayList<Step>()
        val text = "用法错误：/tool <name> <json>，例如 /tool plugin_demo_count {\"text\":\"abc\"}"
        steps.add(Step("assistant", text)); emit(steps.last())
        return Result(text, steps)
    }

    /** 真实执行一条显式工具指令：原生工具优先，缺失时交给扩展工具兜底。 */
    private fun runToolDirective(
        name: String,
        args: JSONObject,
        extensionTools: ExtensionTools?,
        emit: (Step) -> Unit,
    ): Result {
        val steps = ArrayList<Step>()
        val call = Step("tool", "调用 $name", name, args.toString())
        steps.add(call); emit(call)
        val output = if (AgentToolBridge.findTool(name) != null && extensionTools?.nativeEnabled(name) == false) {
            "错误：所属官方插件已停用"
        } else if (AgentToolBridge.findTool(name) != null) {
            AgentToolBridge.invoke(bus, name, args) { progress ->
                val s = Step("tool", progress, name)
                steps.add(s); emit(s)
            }
        } else {
            extensionTools?.invoke(name, args) ?: "错误：未知工具 $name"
        }
        val resultStep = Step("tool_result", output, name)
        steps.add(resultStep); emit(resultStep)
        return Result("", steps)
    }

    private fun userContent(text: String, images: List<ImageView>): Any {
        if (images.isEmpty()) return text
        val content = JSONArray()
        if (text.isNotEmpty()) content.put(JSONObject().put("type", "text").put("text", text))
        images.forEach { image ->
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject()
                .put("url", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}")))
        }
        return content
    }

    internal fun readImage(path: String): ImageView {
        require(path.isNotBlank()) { "图片路径为空" }
        val file = File(bus.resolvePath(path))
        require(file.isFile && file.canRead()) { "文件不可读取" }
        require(file.length() in 1L..16_777_216L) { "图片为空或超过 16 MiB" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "不是可解码的图片" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("图片解码失败")
        val bytes = ByteArrayOutputStream().use { output ->
            try { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)); output.toByteArray() }
            finally { bitmap.recycle() }
        }
        return ImageView(file.name, bytes)
    }

    private fun chatgptInstructions(skill: NekoAgentSkill?, profile: String?, withTools: Boolean = true): String = buildString {
        if (withTools) append(SYSTEM_PROMPT) else append("请直接回答用户，不要声称执行了设备操作。")
        if (withTools) append("\n请使用 " + chatgptAccount.config().getJSONObject("responses").getJSONObject("namespace").getString("name") +
            " 命名空间中的工具操作 Android 桌面。")
        if (!profile.isNullOrBlank()) append("\n\n").append(profile)
        if (skill != null) append("\n\n当前选中的可复用技能《").append(skill.title).append("》：\n").append(skill.instructions)
    }

    private fun runDirectImageView(args: JSONObject, history: List<Step>, config: Config, profile: String?, skill: NekoAgentSkill?, extensionTools: ExtensionTools?, onUsage: (ContextUsage) -> Unit, emit: (Step) -> Unit): Result {
        val steps = ArrayList<Step>()
        fun record(step: Step) { synchronized(steps) { steps.add(step) }; emit(step) }
        record(Step("tool", "调用 view_images", "view_images", args.toString()))
        if (!config.providerEnabled) {
            record(Step("tool_result", "错误：当前模型提供者插件已停用。", "view_images"))
            return Result("", steps)
        }
        if (!config.imageInput) {
            record(Step("tool_result", "错误：当前模型未启用图片输入。", "view_images"))
            return Result("", steps)
        }
        if ((!config.chatgpt && (config.apiKey.isBlank() || config.endpoint.isBlank() || config.model.isBlank())) || extensionTools?.nativeEnabled("view_images") == false) {
            record(Step("tool_result", "错误：查看图片需要启用工具并配置在线模型。", "view_images"))
            return Result("", steps)
        }
        val paths = args.optJSONArray("paths")
        if (paths == null || paths.length() !in 1..4) {
            record(Step("tool_result", "错误：paths 必须包含 1 至 4 个图片路径", "view_images"))
            return Result("", steps)
        }
        val images = ArrayList<ImageView>()
        val failures = ArrayList<String>()
        for (i in 0 until paths.length()) {
            val path = paths.optString(i)
            val image = runCatching { readImage(path) }.getOrElse { failures.add("${File(path).name}: ${it.message}"); null }
            if (image != null) images.add(image)
        }
        record(Step("tool_result", "已加载 ${images.size} 张图片。" + if (failures.isEmpty()) "" else " 读取失败：${failures.joinToString("；")}", "view_images"))
        if (images.isEmpty()) return Result("", steps)
        if (config.chatgpt) {
            record(Step("image_views", "查看了 ${images.size} 张图片", images = images))
            val result = HegimiSiwcTurn(chatgptAccount, bus, extensionTools, ::readImage, config, onUsage, ::record)
                .run(history, "请查看这些图片并描述实际内容。", chatgptInstructions(skill, profile), images)
            return Result(result.reply, steps, result.error)
        }
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
        if (!profile.isNullOrBlank()) messages.put(JSONObject().put("role", "system").put("content", profile))
        if (skill != null) messages.put(JSONObject().put("role", "system").put("content", "当前选中的可复用技能《${skill.title}》：\n${skill.instructions}"))
        history.filter { it.role == "user" || it.role == "assistant" }.forEach {
            messages.put(JSONObject().put("role", it.role).put("content", it.text))
        }
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", "请查看这些图片并描述实际内容。"))
        images.forEach { image ->
            content.put(JSONObject().put("type", "text").put("text", image.title))
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}")))
        }
        messages.put(JSONObject().put("role", "user").put("content", content))
        val response = runCatching { postChat(messages, config, toolsEnabled = false, onUsage = onUsage) }
            .getOrElse { return Result("", steps, "请求失败：${it.message}") }
        val message = response.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: return Result("", steps, "响应格式异常")
        record(Step("image_views", "查看了 ${images.size} 张图片", images = images))
        val text = message.optString("content", "")
        if (text.isNotBlank()) record(Step("assistant", text))
        return Result(text, steps)
    }

    private fun postChat(
        messages: JSONArray,
        config: Config,
        toolsEnabled: Boolean = true,
        extensionTools: ExtensionTools? = null,
        onUsage: (ContextUsage) -> Unit = {},
    ): JSONObject {
        val body = JSONObject()
            .put("model", config.model)
            .put("messages", messages)
        if (toolsEnabled) {
            val tools = JSONArray()
            val native = AgentToolBridge.toOpenAiJson()
            for (i in 0 until native.length()) {
                val item = native.getJSONObject(i)
                val name = item.getJSONObject("function").getString("name")
                if ((config.imageInput || name != "view_images") && extensionTools?.nativeEnabled(name) != false) tools.put(item)
            }
            extensionTools?.definitions()?.let { extra ->
                for (i in 0 until extra.length()) {
                    extra.optJSONObject(i)?.let { tools.put(it) }
                }
            }
            if (tools.length() > 0) body.put("tools", tools).put("tool_choice", "auto")
        }
        val startedAt = System.currentTimeMillis()
        val conn = (URL(HegimiModels.chatEndpoint(config.endpoint)).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 90_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer ${config.apiKey}")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        android.util.Log.i("NekoAgent", "POST done code=$code in ${System.currentTimeMillis() - startedAt}ms bytes=${text.length}")
        if (code !in 200..299) {
            // Only a rejected first request can be retried without tool definitions.
            if ((code == 400 || code == 422) && body.has("tools") &&
                (0 until messages.length()).none { messages.getJSONObject(it).has("tool_calls") }) {
                val error = runCatching { JSONObject(text).optJSONObject("error") }.getOrNull()
                val detail = error?.optString("message") ?: text
                val parameter = error?.optString("param")
                if ((parameter in listOf("tools", "tool_choice") || detail.contains("tool", true)) &&
                    Regex("unsupported|not support|not allowed|not available|不支持", RegexOption.IGNORE_CASE).containsMatchIn(detail)) {
                    return postChat(messages, config, toolsEnabled = false, onUsage = onUsage)
                }
            }
            throw IllegalStateException("HTTP $code ${text.take(300)}")
        }
        val response = JSONObject(text)
        val usage = response.optJSONObject("usage")
        val used = usage?.opt("total_tokens") as? Number
        if (used != null) onUsage(ContextUsage(used.toLong()))
        return response
    }

    // No portable tokenizer exists across compatible providers: retain recent history within a
    // conservative UTF-8 byte budget and leave one quarter for instructions/tools/output.
    private fun boundedHistory(history: List<Step>, prompt: String, contextTokens: Int): List<Step> {
        if (contextTokens <= 0) return history
        var remaining = (contextTokens.toLong() * 3 / 4 - prompt.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
        val kept = ArrayList<Step>()
        for (step in history.asReversed()) {
            val size = step.text.toByteArray(Charsets.UTF_8).size + 32L
            if (size > remaining) break
            kept.add(step)
            remaining -= size
        }
        return kept.asReversed()
    }

    companion object {
        private const val SYSTEM_PROMPT =
            "你是 hegimi，运行在 Android 桌面系统上。你可以调用工具来操作应用与窗口、" +
                "截图、点击、在常驻终端会话里执行 bash 风格命令，以及使用 ASL 工具查询、安装、验证和运行 Linux 环境。" +
                "安装运行环境时调用 agent_install（按 ASL→OpenCode→ASW→可信 PCL2 的顺序，依赖自动补齐），" +
                "用 agent_status 查询聚合状态；OpenCode 用 opencode_status/opencode_install/opencode_verify，" +
                "Windows 兼容层用 asw_status/asw_install/asw_install_pcl2/open_pcl2。" +
                "用户要求创建或修改 Agent 插件时，必须实际调用 agent_plugin_install 并传入完整 package 对象，不要只回复 JSON 文本；" +
                "theme 只能使用 schema 列出的扁平颜色键和 #RGB/#RRGGBB/#RRGGBBAA 值，tools 每项必须是 {name,description,parameters} 对象。" +
                "安装失败时按错误修正字段并重试；成功后以该工具返回为真实状态，仅当用户要求确认能力生效时再调用插件工具或 agent_plugin_list 验证。" +
                "只有工具返回真实验证通过才能说安装成功，不要因为已开始安装就宣称成功。" +
                "多步文件操作优先用 terminal_run（cd/export 会保留），需要一次性命令用 shell。" +
                "回答简洁，必要时先调用工具获取真实状态，不要编造结果。"
    }
}
