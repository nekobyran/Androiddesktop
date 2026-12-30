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
        val messages = JSONArray()
        val prompt = if (request.imageInspection) "只描述图片中能看到的内容，不要调用工具。" else AgentEngine.SYSTEM_PROMPT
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
                    "当前选中的可复用技能《${skill.title}》：\n${skill.instructions}\n\n" +
                        "技能不能放宽当前会话的工具权限。只在获准时调用工具，以真实返回为准。"
                )
            )
        }
        request.history.filter { it.role == "user" || it.role == "assistant" }.forEach {
            val previousImages = if (config.imageInput && it.role == "user") it.images else emptyList()
            messages.put(JSONObject().put("role", it.role).put("content", userContent(it.text, previousImages)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userContent(request.userMessage, request.images)))

        var round = 0
        var pendingImages = if (request.imageInspection) request.images else emptyList()
        while (round < request.maxRounds) {
            round++
            val response = runCatching { postChat(messages, request, toolsEnabled = !request.imageInspection) }
                .getOrElse { return Result("", steps, "请求失败：${it.message}") }
            checkActive()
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
            messages.put(message)
            val imagesForNextRound = ArrayList<ImageView>()
            for (i in 0 until toolCalls.length()) {
                checkActive()
                val call = toolCalls.optJSONObject(i) ?: continue
                val id = call.optString("id")
                val fn = call.optJSONObject("function") ?: continue
                val name = fn.optString("name")
                val argsRaw = fn.optString("arguments", "{}")
                val argsObj = try { JSONObject(argsRaw) } catch (_: org.json.JSONException) {
                    return Result("", steps, "工具参数不完整，已停止执行。")
                }
                steps.add(Step("tool", "调用 $name $argsRaw", name, argsRaw)); request.emit(steps.last())
                val output = if (AgentToolBridge.findTool(name) != null && request.extensionTools?.nativeEnabled(name) == false) {
                    "错误：所属官方插件已停用"
                } else if (name == "view_images" && !config.imageInput) {
                    "错误：当前模型未启用图片输入"
                } else if (name == "view_images") {
                    val paths = argsObj.optJSONArray("paths")
                    if (paths == null || !AgentEngine.validPaths(paths)) {
                        "错误：paths 必须包含 1 至 4 个图片路径"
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
                            val image = runCatching { request.engine.readImage(path) }.getOrElse {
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
                        val s = Step("tool", progress, name)
                        steps.add(s); request.emit(s)
                    }
                } else {
                    request.extensionTools?.invoke(name, argsObj) ?: "错误：未知工具 $name"
                }
                android.util.Log.i("NekoAgent", "tool=$name out=${output.length}")
                steps.add(Step("tool_result", output, name)); request.emit(steps.last())
                if (output == AgentEngine.DENIED) return Result("", steps)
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
        val wrapUp = runCatching { postChat(messages, request, toolsEnabled = false) }.getOrElse {
            return Result("", steps, "无法获取本轮总结，" + it.message)
        }
        if (wrapUp.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message") != null && pendingImages.isNotEmpty()) {
            val viewed = Step("image_views", "查看了 ${pendingImages.size} 张图片", images = pendingImages)
            steps.add(viewed); request.emit(viewed)
        }
        val summary = wrapUp.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content", "").orEmpty()
        if (summary.isNotBlank()) {
            val step = Step("assistant", summary, model = config.model)
            steps.add(step)
            request.emit(step)
            return Result(summary, steps)
        }
        return Result("（已达到最大工具轮数）", steps)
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
                if ((config.imageInput || name != "view_images") && extensionTools?.nativeEnabled(name) != false) tools.put(item)
            }
            extensionTools?.definitions()?.let { extra ->
                for (i in 0 until extra.length()) {
                    extra.optJSONObject(i)?.let { tools.put(it) }
                }
            }
            if (tools.length() > 0) body.put("tools", tools).put("tool_choice", "auto")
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
        if (used != null) request.onUsage(ContextUsage(used.toLong()))
        return response
    }

}
