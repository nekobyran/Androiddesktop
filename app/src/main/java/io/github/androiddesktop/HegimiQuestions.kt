package io.github.androiddesktop

import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Wire format: https://github.com/openai/codex/blob/main/codex-rs/protocol/src/request_user_input.rs */
internal class HegimiQuestions(private val changed: () -> Unit) {
    private companion object {
        const val OTHER = "None of the above"
        const val NOTE = "user_note: "
    }

    private class Request(val questions: JSONArray, val isBlocking: Boolean, val async: Boolean = false) {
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
            .put("label", text("简短的选项名称，使用 1 至 5 个词"))
            .put("description", text("用一句话说明选择该项的影响或取舍")), "label", "description")
        val question = record(JSONObject()
            .put("id", text("使用 snake_case，标识在本次提问内唯一且稳定"))
            .put("header", text("不超过 12 个字符的标题"))
            .put("question", text("用一句话提出问题"))
            .put("options", array(option).put("description",
                "选择题必须给出 2 至 3 个互斥选项，推荐项放在首位。界面允许自定义输入。仅当确实无法列举答案时传空数组。")),
            "id", "header", "question", "options")
        val parameters = record(JSONObject().put("questions", array(question).put("minItems", 1)
            .put("description", "优先一次只问一题，最多三题。")), "questions")
        val function = JSONObject().put("name", "request_user_input")
            .put("description", "一次提出 1 至 3 个简短问题，等待用户选择、输入或取消。不要索取密码或密钥。")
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
            val choices = if (question.isNull("options")) JSONArray()
                else requireNotNull(question.optJSONArray("options")) { "options 必须是数组" }
            for (j in 0 until choices.length()) {
                val item = requireNotNull(choices.optJSONObject(j)) { "选项格式无效" }
                val description = item.opt("description")
                require(description is String) { "选项 description 必须是字符串" }
                options.put(JSONObject().put("label", item.requiredText("label"))
                    .put("description", description))
            }
            questions.put(JSONObject().put("id", id).put("header", question.requiredText("header"))
                .put("question", question.requiredText("question")).put("options", options)
                .put("isOther", options.length() == 0 || question.optBoolean("isOther", true)).put("isSecret", false))
        }
        return questions
    }

    fun askAsync(sessionId: String, args: JSONObject, deliver: (String) -> Unit): String {
        val input = args.optJSONArray("questions") ?: return "错误：缺少 questions"
        if (input.length() == 0) return "错误：至少需要一道问题"
        val converted = JSONArray()
        for (i in 0 until input.length()) {
            val item = input.optJSONObject(i) ?: return "错误：问题格式无效"
            val title = (item.opt("title") as? String)?.trim().orEmpty()
            if (title.isBlank()) return "错误：标题不能为空"
            val choices = JSONArray()
            if (!item.isNull("options")) {
                val options = item.optJSONArray("options") ?: return "错误：选项必须是数组"
                if (options.length() == 0) return "错误：选项不能为空"
                for (j in 0 until options.length()) {
                    val option = (options.opt(j) as? String)?.trim().orEmpty()
                    if (option.isBlank()) return "错误：选项不能为空"
                    choices.put(JSONObject().put("label",option).put("description",""))
                }
            }
            converted.put(JSONObject().put("id","q$i").put("header","问题 ${i+1}")
                .put("question",title).put("options",choices).put("isOther",true))
        }
        val request = Request(converted,false,true)
        if (pending.putIfAbsent(sessionId,request) != null) return "错误：此会话已有待回答的问题"
        request.result.thenAccept { response ->
            pending.remove(sessionId,request)
            if (response.startsWith("{")) {
                val answers = JSONObject(response).getJSONObject("answers")
                deliver((0 until converted.length()).joinToString("\n") { i ->
                    val values = answers.getJSONObject("q$i").getJSONArray("answers")
                    val answer = (0 until values.length()).map { values.getString(it).removePrefix(NOTE) }
                        .filterNot { it == OTHER }.joinToString("，").ifBlank { "已跳过" }
                    converted.getJSONObject(i).getString("question") + " — " + answer
                })
            }
            changed()
        }
        changed()
        return JSONObject().put("accepted",true).toString()
    }

    fun invoke(sessionId: String, args: JSONObject, isBlocking: Boolean = true): String {
        if (Looper.myLooper() == Looper.getMainLooper()) return "错误：提问必须在工作线程执行"
        if (sessionId.isBlank()) return "错误：缺少提问会话"
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val request = try {
            Request(parse(args), isBlocking)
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
            .put("async",request.async)
            .put("isBlocking", request.isBlocking).put("otherLabel", OTHER)
            .put("questions", JSONArray(request.questions.toString()))
    }

    // Returning a message lets the panel keep an invalid submission open for correction.
    fun answer(sessionId: String, args: JSONObject): String? {
        val request = pending[sessionId] ?: return null
        if (args.optString("requestId") != request.id || request.result.isDone) return null
        if (args.optBoolean("cancelled")) {
            finishCancelled(request)
            return null
        }
        val input = args.optJSONObject("answers") ?: return "缺少 answers 对象"
        val answers = JSONObject()
        for (i in 0 until request.questions.length()) {
            val question = request.questions.getJSONObject(i)
            val id = question.getString("id")
            val values = input.optJSONObject(id)?.optJSONArray("answers") ?: return "缺少问题 $id 的回答数组"
            val normalized = JSONArray()
            if (values.length() > 0) {
                val first = values.opt(0)
                if (first !is String || first.isBlank()) return "问题 $id 的回答不能为空白"
                val options = question.getJSONArray("options")
                val custom = question.getBoolean("isOther")
                val selected = (custom && first == OTHER) || (0 until options.length()).any {
                    options.getJSONObject(it).getString("label") == first
                }
                if (selected) normalized.put(first)
                else if (custom && values.length() == 1) {
                    // Legacy clients send the custom answer as a single untagged string.
                    normalized.put(OTHER).put(NOTE + first.trim())
                } else return "问题 $id 的选项无效"
                if (values.length() > 1) {
                    val note = values.opt(1)
                    if (values.length() != 2 || note !is String || !note.startsWith(NOTE))
                        return "问题 $id 只能选择一项并附加一条备注"
                    val text = note.removePrefix(NOTE).trim()
                    if (text.isNotEmpty()) normalized.put(NOTE + text)
                }
            }
            answers.put(id, JSONObject().put("answers", normalized))
        }
        request.result.complete(JSONObject().put("answers", answers).toString())
        return null
    }

    private fun finishCancelled(request: Request) {
        request.result.complete("错误：request_user_input 在收到回答前已取消。")
    }

    fun cancel(sessionId: String) {
        pending.remove(sessionId)?.let(::finishCancelled)
    }
}
