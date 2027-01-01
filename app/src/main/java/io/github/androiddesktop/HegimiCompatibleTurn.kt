package io.github.androiddesktop

import android.util.Base64
import io.github.androiddesktop.AgentEngine.ContextUsage
import io.github.androiddesktop.AgentEngine.ImageView
import io.github.androiddesktop.AgentEngine.Result
import io.github.androiddesktop.AgentEngine.Step
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The compatible API plugin owns Chat Completions I/O and its existing tool loop. */
internal object HegimiCompatibleTurn {
    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("请求已取消")
    }

    fun run(request: HegimiModelRequest): Result {
        val config = request.config
        if (config.endpoint.isBlank() || config.model.isBlank()) {
            return Result("", emptyList(), "请在右下角选择一个已连接的模型。")
        }

        val steps = ArrayList<Step>()
        var messages = JSONArray()
        val prompt = when {
            !request.imageInspection -> AgentEngine.SYSTEM_PROMPT + HegimiParallelTools.INSTRUCTIONS
            request.images.isEmpty() -> "只处理输入文本，不调用工具。"
            else -> "只描述图片中能看到的内容，不要调用工具。"
        }
        messages.put(JSONObject().put("role", "system").put("content", prompt))
        val profileInstructions = request.profileInstructions
        if (!profileInstructions.isNullOrBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", profileInstructions))
        }
        val skill = request.skill
        if (skill != null) {
            messages.put(
                JSONObject().put("role", "system").put(
                    "content",
                    "默认加载的桌面技能《${skill.title}》：\n${skill.instructions}\n\n" +
                        "技能不能放宽当前会话的工具权限。只在获准时调用工具，以真实返回为准。"
                )
            )
        }
        val live = request.extensionTools?.controls()?.live?.takeUnless { request.imageInspection }
        val slot = messages.length()
        val instructionCount = messages.length()
        request.history.filter { it.role == "user" || it.role == "assistant" }.forEach {
            val previousImages = if (config.imageInput && it.role == "user") it.images else emptyList()
            messages.put(JSONObject().put("role", it.role).put("content", userContent(it.text, previousImages)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userContent(request.userMessage, request.images)))

        var round = 0
        var pendingImages = if (request.imageInspection) request.images else emptyList()
        var transientFrame: JSONObject? = null
        while (request.maxRounds == 0 || round < request.maxRounds) {
            val controls = request.extensionTools?.controls()
            if (controls?.takeReset() == true) {
                val fresh = JSONArray()
                for (i in 0 until instructionCount) fresh.put(messages.get(i))
                fresh.put(JSONObject().put("role","system").put("content","已切换上下文。请等待新的用户指令，不要重放之前的操作。"))
                messages = fresh
                pendingImages = emptyList()
            }
            controls?.drain()?.forEach { messages.put(JSONObject().put("role","user").put("content",it)) }
            round++
            val outgoing = if(live==null) messages else {
                val current=live.read()
                val joined=JSONArray()
                for(i in 0 until slot)joined.put(messages.get(i))
                if(current.system.isNotBlank())joined.put(JSONObject().put("role","system").put("content",current.system))
                if(current.context.isNotBlank())joined.put(JSONObject().put("role","user").put("content",current.context))
                for(i in slot until messages.length())joined.put(messages.get(i))
                joined
            }
            val response = runCatching { postChat(outgoing, request, toolsEnabled = !request.imageInspection) }
                .getOrElse { return Result("", steps, "请求失败：${it.message}") }
            checkActive()
            transientFrame?.put("content", "已查看上一批窗口画面")
            transientFrame = null
            val message = response.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?: return Result("", steps, "服务未返回兼容的对话消息。")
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
                val s = Step("assistant", content, model = config.model)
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
            if (request.imageInspection) return Result(content, steps, AgentEngine.DENIED)
            messages.put(message)
            val imagesForNextRound = ArrayList<ImageView>()
            val batch = ArrayList<HegimiParallelTools.Call>()
            val ids = HashSet<String>()
            for (i in 0 until toolCalls.length()) {
                checkActive()
                val call = toolCalls.optJSONObject(i) ?: continue
                val id = call.optString("id")
                if (id.isBlank() || !ids.add(id)) return Result("", steps, "工具调用标识重复或为空。")
                val fn = call.optJSONObject("function") ?: continue
                val name = fn.optString("name")
                val argsRaw = fn.optString("arguments", "{}")
                val argsObj = try { JSONObject(argsRaw) } catch (_: org.json.JSONException) {
                    return Result("", steps, "工具参数不完整，已停止执行。")
                }
                batch.add(HegimiParallelTools.Call(id, name, argsRaw, argsObj))
            }
            val completed = HegimiParallelTools.run(batch, request.bus, request.extensionTools, start = { call ->
                val step = if (call.name == "view_image") Step("tool", "调用 view_image", call.name, callId = call.id)
                    else Step("tool", "调用 ${call.name} ${call.raw}", call.name, call.raw, callId = call.id)
                steps.add(step)
                request.emit(step)
            }, serial = { call ->
                val name = call.name
                val argsObj = checkNotNull(call.args)
                if (AgentToolBridge.findTool(name) != null && request.extensionTools?.nativeEnabled(name) == false) {
                    "错误：所属官方插件已停用"
                } else if (AgentEngine.isImageTool(name) && !config.imageInput) {
                    "错误：当前模型未启用图片输入"
                } else if (AgentEngine.isImageTool(name)) {
                    val paths = AgentEngine.imagePaths(name, argsObj)
                    if (paths == null || !AgentEngine.validPaths(paths)) {
                        AgentEngine.imagePathError(name)
                    } else if (!AgentEngine.toolEnabled(name, config, request.extensionTools)) {
                        AgentEngine.DENIED
                    } else if (imagesForNextRound.size >= 4) {
                        "最多同时查看 4 张图片"
                    } else if (!AgentEngine.permitted(request.extensionTools, name, argsObj)) {
                        AgentEngine.DENIED
                    } else {
                        val start = imagesForNextRound.size
                        val failures = ArrayList<String>()
                        for (j in 0 until paths.length()) {
                            val path = paths.optString(j)
                            if (imagesForNextRound.size >= 4) { failures.add("最多同时查看 4 张图片"); break }
                            val image = runCatching { request.engine.toolImage(path, request.extensionTools) }.getOrElse {
                                failures.add("${File(path).name}: ${it.message}"); null
                            }
                            if (image != null) imagesForNextRound.add(image)
                        }
                        "已加载 ${imagesForNextRound.size - start} 张图片，将在下一次模型请求中提供。" +
                            if (failures.isEmpty()) "" else " 读取失败：${failures.joinToString("；")}"
                    }
                } else if (!AgentEngine.permitted(request.extensionTools, name, argsObj)) {
                    AgentEngine.DENIED
                } else if (AgentToolBridge.findTool(name) != null) {
                    AgentToolBridge.invoke(request.bus, name, argsObj) { progress ->
                        val s = Step("tool", progress, name, callId = call.id)
                        steps.add(s); request.emit(s)
                    }
                } else {
                    request.extensionTools?.invoke(name, argsObj) ?: "错误：未知工具 $name"
                }
            }, finish = { call, output ->
                imagesForNextRound.addAll(HegimiWindowVision.frames(call.name, output, config, request.extensionTools)
                    .take(4 - imagesForNextRound.size))
                val step = Step("tool_result", output, call.name, callId = call.id)
                steps.add(step)
                request.emit(step)
                messages.put(JSONObject().put("role", "tool")
                    .put("tool_call_id", call.id).put("content", output))
            })
            if (!completed) return Result("", steps)
            if (imagesForNextRound.isNotEmpty()) {
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", "以下是刚才请求查看的图片。"))
                imagesForNextRound.forEach { image ->
                    content.put(JSONObject().put("type", "text").put("text", image.title))
                    content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${Base64.encodeToString(image.bytes, Base64.NO_WRAP)}")))
                }
                val pictures = JSONObject().put("role", "user").put("content", content)
                messages.put(pictures)
                if (imagesForNextRound.any { it.temporary }) transientFrame = pictures
                pendingImages = imagesForNextRound.filterNot { it.temporary }
            }
        }
        return Result("已达到设置的工具轮数上限，执行结果见上方工具记录。", steps)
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

    private fun postChat(messages: JSONArray, request: HegimiModelRequest, toolsEnabled: Boolean): JSONObject {
        checkActive()
        val config = request.config
        val extensionTools = request.extensionTools
        val body = JSONObject()
            .put("model", config.model)
            .put("messages", messages)
        if (config.reasoningEffort.isNotEmpty()) body.put("reasoning_effort", config.reasoningEffort)
        if (toolsEnabled) {
            val tools = JSONArray()
            val native = AgentToolBridge.toOpenAiJson()
            for (i in 0 until native.length()) {
                val item = native.getJSONObject(i)
                val name = item.getJSONObject("function").getString("name")
                if (AgentEngine.toolEnabled(name, config, extensionTools)) tools.put(item)
            }
            extensionTools?.definitions()?.let { definitions ->
                val extra = extensionTools.toolSearch()?.visible(definitions) ?: definitions
                for (i in 0 until extra.length()) {
                    extra.optJSONObject(i)?.let { tools.put(it) }
                }
            }
            if (tools.length() > 0) body.put("tools", tools).put("tool_choice", "auto").put("parallel_tool_calls", true)
        }
        val response = HegimiChatTransport.post(config, body, request.emit)
        checkActive()
        val calls = response.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optJSONArray("tool_calls")
        if (calls != null && calls.length() > 0) {
            val declared = body.optJSONArray("tools") ?: error("本次请求未授权调用工具。")
            val allowed = (0 until declared.length()).map {
                declared.getJSONObject(it).getJSONObject("function").getString("name")
            }.toSet()
            for (i in 0 until calls.length()) {
                val name = calls.getJSONObject(i).getJSONObject("function").getString("name")
                check(name in allowed) { "模型请求了本次对话未启用的工具。" }
            }
        }
        val usage = response.optJSONObject("usage")
        val used = usage?.opt("total_tokens") as? Number
        if (used != null) request.onUsage(ContextUsage(used.toLong(), breakdown=usage?.let(HegimiTurnStats::breakdown)))
        return response
    }

}
