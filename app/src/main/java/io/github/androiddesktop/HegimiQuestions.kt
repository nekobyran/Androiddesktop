package io.github.androiddesktop

import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Wire format: https://github.com/openai/codex/blob/main/codex-rs/protocol/src/request_user_input.rs */
internal class HegimiQuestions(private val changed: () -> Unit) {
    private class Request(val questions: JSONArray) {
        val id = UUID.randomUUID().toString()
        val result = CompletableFuture<String>()
    }

    // Requests follow their originating sessions, not the currently visible chat.
    private val pending = ConcurrentHashMap<String, Request>()

    fun definitions(all: JSONArray) {
        fun text(description: String) = JSONObject().put("type", "string").put("description", description)
        fun record(properties: JSONObject, vararg required: String) = JSONObject()
            .put("type", "object").put("properties", properties)
            .put("required", JSONArray(required.toList())).put("additionalProperties", false)
        fun array(items: JSONObject) = JSONObject().put("type", "array").put("items", items)

        val option = record(JSONObject()
            .put("label", text("选项名称"))
            .put("description", text("选择该项的影响")), "label", "description")
        val question = record(JSONObject()
            .put("id", text("本次提问内唯一的标识"))
            .put("header", text("简短标题"))
            .put("question", text("需要用户回答的问题"))
            .put("options", array(option).put("description", "可省略以仅使用自由输入。界面自动提供其他输入方式。")),
            "id", "header", "question")
        val parameters = record(JSONObject().put("questions", array(question).put("minItems", 1)), "questions")
        val function = JSONObject().put("name", "request_user_input")
            .put("description", "一次提出一个或多个问题，等待用户选择、输入或取消。不要索取密码或密钥。")
            .put("parameters", parameters)
        all.put(JSONObject().put("type", "function").put("function", function))
    }

    private fun JSONObject.requiredText(key: String): String {
        val value = opt(key)
        require(value is String && value.isNotBlank()) { "请提供非空的 $key" }
        return value
    }

    private fun parse(args: JSONObject): JSONArray {
        val input = args.optJSONArray("questions")
        require(input != null && input.length() > 0) { "questions 必须是非空数组" }
        val ids = mutableSetOf<String>()
        val questions = JSONArray()
        for (i in 0 until input.length()) {
            val question = requireNotNull(input.optJSONObject(i)) { "问题格式无效" }
            val id = question.requiredText("id")
            require(ids.add(id)) { "问题标识不能重复" }
            require(!question.optBoolean("isSecret")) { "不支持收集保密信息" }
            val options = JSONArray()
            if (!question.isNull("options")) {
                val choices = requireNotNull(question.optJSONArray("options")) { "options 必须是数组" }
                for (j in 0 until choices.length()) {
                    val item = requireNotNull(choices.optJSONObject(j)) { "选项格式无效" }
                    options.put(JSONObject().put("label", item.requiredText("label"))
                        .put("description", item.optString("description")))
                }
            }
            questions.put(JSONObject().put("id", id).put("header", question.requiredText("header"))
                .put("question", question.requiredText("question")).put("options", options).put("isOther", true))
        }
        return questions
    }

    fun invoke(sessionId: String, args: JSONObject): String {
        if (Looper.myLooper() == Looper.getMainLooper()) return "错误：提问必须在工作线程执行"
        if (sessionId.isBlank()) return "错误：缺少提问会话"
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val request = try {
            Request(parse(args))
        } catch (error: IllegalArgumentException) {
            return "错误：${error.message}"
        }
        if (pending.putIfAbsent(sessionId, request) != null) return "错误：此会话已有待回答的问题"
        try {
            changed()
            return request.result.get()
        } finally {
            pending.remove(sessionId, request)
            changed()
        }
    }

    fun state(sessionId: String): JSONObject? {
        val request = pending[sessionId] ?: return null
        if (request.result.isDone) return null
        return JSONObject().put("sessionId", sessionId).put("requestId", request.id)
            .put("questions", JSONArray(request.questions.toString()))
    }

    fun answer(sessionId: String, args: JSONObject) {
        val request = pending[sessionId] ?: return
        if (args.optString("requestId") != request.id || request.result.isDone) return
        if (args.optBoolean("cancelled")) {
            finishCancelled(request)
            return
        }
        val input = args.optJSONObject("answers") ?: return
        val answers = JSONObject()
        for (i in 0 until request.questions.length()) {
            val id = request.questions.getJSONObject(i).getString("id")
            val values = input.optJSONObject(id)?.optJSONArray("answers") ?: return
            if (values.length() == 0) return
            for (j in 0 until values.length()) {
                val value = values.opt(j)
                if (value !is String || value.isBlank()) return
            }
            answers.put(id, JSONObject().put("answers", values))
        }
        request.result.complete(JSONObject().put("answers", answers).toString())
    }

    private fun finishCancelled(request: Request) {
        request.result.complete(JSONObject().put("cancelled", true).put("answers", JSONObject()).toString())
    }

    fun cancel(sessionId: String) {
        pending.remove(sessionId)?.let(::finishCancelled)
    }
}
