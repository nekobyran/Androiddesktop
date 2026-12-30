package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * 轻量级 Agent 引擎（需求 19，参考 PI Agent 的工具循环思路）：
 *
 *   LLM 输出 tool call → 执行（本机 ShellCommandBus）→ 结果回填 → 再次请求，
 *   直到模型不再请求工具或达到最大轮数。
 *
 * 不内置任何 key。支持 OpenAI 兼容的 `/chat/completions` 端点。
 */
class AgentEngine(private val bus: ShellCommandBus) {

    data class Config(
        val endpoint: String = "https://api.openai.com/v1/chat/completions",
        val model: String = "gpt-4o-mini",
        val apiKey: String = "",
        val providerId: String = "custom",
        val pluginId: String = HegimiModelProviders.OFFICIAL_MODEL_PROVIDER,
        val accountId: String? = null,
        val contextTokens: Int = 0,
        val imageInput: Boolean = true,
        val streamReplies: Boolean = true,
        /** 当前选择的模型提供者插件是否启用；由宿主写入请求快照。 */
        val providerEnabled: Boolean = true,
        val reasoningEffort: String = "",
        val reasoningEfforts: List<String> = emptyList(),
        val defaultReasoningEffort: String = "",
        val contextOverride: Int = contextTokens,
        val contextLimit: Int = 0,
        val reserveTokens: Int = 0,
        val maxRounds: Int = 12,
        val historyTurns: Int = 0,
    ) {
        val chatgpt: Boolean get() = pluginId == HegimiModelProviders.OPENAI && accountId != null
    }

    data class ContextUsage(val used: Long, val limit: Long? = null, val source: String = "upstream")

    data class ImageView(val title: String, val bytes: ByteArray)
    data class Step(val role: String, val text: String, val toolName: String? = null, val toolArgs: String? = null, val images: List<ImageView> = emptyList(), val model: String = "")

    data class Result(val reply: String, val steps: List<Step>, val error: String? = null)

    /** 外部扩展工具（插件等）：并入在线 tools 数组，并在原生工具缺失时兜底分发。 */
    internal interface ExtensionTools {
        fun definitions(): JSONArray
        fun authorize(name: String, args: JSONObject): Boolean = true
        fun nativeEnabled(name: String): Boolean = true
        fun invoke(name: String, args: JSONObject): String?
    }

    /** 执行一轮对话；[emit] 在后台线程被调用，UI 需自行切主线程。 */
    internal fun ask(
        history: List<Step>,
        userMessage: String,
        config: Config,
        provider: HegimiModelProvider?,
        maxRounds: Int = config.maxRounds,
        skill: NekoAgentSkill? = null,
        extensionTools: ExtensionTools? = null,
        profileInstructions: String? = null,
        images: List<ImageView> = emptyList(),
        onUsage: (ContextUsage) -> Unit = {},
        emit: (Step) -> Unit,
    ): Result {
        if (images.isNotEmpty() && !config.imageInput)
            return Result("", emptyList(), "当前模型未启用图片输入。")
        fun runModel(text: String, pictures: List<ImageView>, inspection: Boolean, sink: (Step) -> Unit): Result {
            if (config.model.isBlank() || !config.providerEnabled || provider == null || provider.id != config.pluginId)
                return Result("", emptyList(), "请在输入框右下角选择已连接的模型。")
            if (config.reasoningEffort.isNotEmpty() && config.reasoningEffort !in config.reasoningEfforts)
                return Result("", emptyList(), "当前模型不支持已选思考档位，请重新选择。")
            val selectedHistory = boundedHistory(history, text, config)
            return provider.run(HegimiModelRequest(
                engine = this,
                bus = bus,
                history = if (inspection) selectedHistory.map { it.copy(images = emptyList()) } else selectedHistory,
                userMessage = text,
                config = config,
                maxRounds = maxRounds,
                skill = skill,
                extensionTools = extensionTools,
                profileInstructions = profileInstructions,
                images = pictures,
                imageInspection = inspection,
                onUsage = onUsage,
                emit = sink,
            ))
        }
        // `/tool` 明确指令先于安装与模型判断：否则插件文本参数含 install/linux 会被当成系统安装。
        if (images.isEmpty() && Regex("""^/tool(?:\s|$)""", RegexOption.IGNORE_CASE).containsMatchIn(userMessage.trim())) {
            val parsed = parseToolDirective(userMessage)
                ?: return runToolDirectiveError(emit)
            if (parsed.first == "view_images") return runDirectImageView(parsed.second, config, extensionTools, emit) { pictures, sink ->
                runModel("请查看这些图片并描述实际内容。", pictures, true, sink)
            }
            return runToolDirective(parsed.first, parsed.second, extensionTools, emit)
        }
        // 通用安装请求（中英文动词 + 多目标）是确定性操作，直接走真实安装编排，
        // 避免模型把“开始安装”当成“已安装”，也保证同一请求在两种模式下结果一致。
        val installTargets = AgentRuntimeSetup.detectInstallTargets(userMessage)
        if (images.isEmpty() && installTargets != null && AgentRuntimeSetup.isPureInstallRequest(userMessage) && extensionTools?.nativeEnabled("agent_install") != false) {
            return runInstallRequest(installTargets, extensionTools, emit)
        }
        return runModel(userMessage, images, false, emit)
    }

    /**
     * 直接执行安装编排：每个目标开始/完成都以 tool/assistant Step 正常推送，
     * 最终回复只包含真实校验后的成功/失败，不提前宣称成功。
     */
    private fun runInstallRequest(
        targets: List<String>,
        extensionTools: ExtensionTools?,
        emit: (Step) -> Unit,
    ): Result {
        val steps = ArrayList<Step>()
        val args = JSONObject().put("targets", JSONArray(targets))
        if (!permitted(extensionTools, "agent_install", args)) {
            val denied = Step("tool_result", DENIED, "agent_install")
            emit(denied)
            return Result("", listOf(denied))
        }
        val intro = Step("assistant", "开始安装：${targets.joinToString("、")}（依赖项会自动补齐，等真实校验通过才计为成功）。")
        steps.add(intro); emit(intro)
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
        } else if (!permitted(extensionTools, name, args)) {
            DENIED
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

    private fun runDirectImageView(
        args: JSONObject,
        config: Config,
        extensionTools: ExtensionTools?,
        emit: (Step) -> Unit,
        describe: (List<ImageView>, (Step) -> Unit) -> Result,
    ): Result {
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
        if (config.model.isBlank() || extensionTools?.nativeEnabled("view_images") == false) {
            record(Step("tool_result", "错误：查看图片需要启用工具并配置在线模型。", "view_images"))
            return Result("", steps)
        }
        val paths = args.optJSONArray("paths")
        if (paths == null || !validPaths(paths)) {
            record(Step("tool_result", "错误：paths 必须包含 1 至 4 个图片路径", "view_images"))
            return Result("", steps)
        }
        if (!permitted(extensionTools, "view_images", args)) {
            record(Step("tool_result", DENIED, "view_images"))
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
        val result = describe(images, ::record)
        return Result(result.reply, steps, result.error)
    }

    // Estimate text in UTF-8 bytes and retain only whole turns.
    private fun boundedHistory(history: List<Step>, prompt: String, config: Config): List<Step> {
        val limit = config.contextTokens.toLong()
        val reserve = config.reserveTokens.takeIf { it > 0 }?.toLong() ?: ((limit + 3) / 4)
        var remaining = if (limit > 0) limit - reserve - prompt.toByteArray().size - 32 else Long.MAX_VALUE
        var start = history.size
        var turns = 0
        for (index in history.indices.reversed()) {
            val step = history[index]
            if (step.role != "user" && step.role != "assistant") continue
            remaining -= step.text.toByteArray().size + 32L
            if (remaining < 0) break
            if (step.role == "user") {
                start = index
                turns++
                if (turns == config.historyTurns) break
            }
        }
        return history.subList(start, history.size)
    }

    companion object {
        internal const val DENIED = "错误：本次工具操作未获允许"

        internal fun validPaths(paths: JSONArray) = paths.length() in 1..4 &&
            (0 until paths.length()).all { !(paths.opt(it) as? String).isNullOrBlank() }

        internal fun permitted(tools: ExtensionTools?, name: String, args: JSONObject): Boolean {
            if (Thread.currentThread().isInterrupted) return false
            return try {
                tools?.authorize(name, args) != false && !Thread.currentThread().isInterrupted
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }

        internal const val SYSTEM_PROMPT =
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
