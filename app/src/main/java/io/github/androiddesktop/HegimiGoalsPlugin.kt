package io.github.androiddesktop

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/** Session goal and plan plugin backed by Rust transitions and app-private storage. */
internal class HegimiGoalsPlugin(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val started = mutableMapOf<String, Long>()

    fun handles(name: String) = name == "get_goal" || name == "create_goal" || name == "update_goal"

    fun definitions(all: JSONArray) {
        fun add(name: String, description: String, properties: JSONObject, vararg required: String) {
            val params = JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray(required.toList())).put("additionalProperties", false)
            val function = JSONObject().put("name", name).put("description", description).put("parameters", params)
            all.put(JSONObject().put("type", "function").put("function", function))
        }
        add("get_goal", "读取本会话目标、状态、预算、实际用量、耗时和剩余 token。", JSONObject())
        add("create_goal", "只在用户、系统或开发者明确要求创建目标时调用，不从普通任务推断。只有明确指定预算才传 token_budget。未完成的目标不能被覆盖。",
            JSONObject().put("objective", JSONObject().put("type", "string").put("maxLength", 4000))
                .put("token_budget", JSONObject().put("type", "integer").put("minimum", 1)), "objective")
        add("update_goal", "只有目标已实现且没有剩余必要工作才可 complete，完成时报告预算用量。仅用户明确要求暂停才可 paused，报告实际状态并停止，预算限制优先。仅同一阻碍连续至少三个目标轮次出现且无法继续才可 blocked，用户恢复后重新计数。不能用此工具恢复目标或设置限制状态。",
            JSONObject().put("status", JSONObject().put("type", "string")
                .put("enum", JSONArray(listOf("complete", "blocked", "paused")))), "status")
    }

    private fun transition(sessionId: String, name: String, args: JSONObject, tokens: Long = 0): JSONObject {
        val storageKey = key(sessionId)
        val stored = prefs.getString(storageKey, "").orEmpty()
        val now = SystemClock.elapsedRealtime()
        val elapsed = started[sessionId]?.let { now - it } ?: 0L
        val request = JSONObject().put("sessionId", sessionId).put("name", name).put("args", args)
            .put("elapsed", elapsed).put("tokens", tokens)
        val result = JSONObject(HegimiGoalsNative.lifecycle(stored, request.toString()))
        val next = result.getJSONObject("state")
        val prior = if (stored.isBlank()) null else JSONObject(stored).optJSONObject("lifecycle")
        if (next.has("lifecycle") && (name == "create_goal" || name == "update_goal" ||
                prior == null || prior.optString("status") == "active" && (elapsed > 0 || tokens > 0))) {
            check(prefs.edit().putString(storageKey, next.toString()).commit()) { "无法保存会话目标用量" }
        }
        if (sessionId in started || name == "create_goal") started[sessionId] = now
        return result.getJSONObject("response")
    }

    fun invokeLifecycle(sessionId: String, name: String, args: JSONObject): String = synchronized(lock) {
        try {
            require(handles(name)) { "未知目标工具" }
            transition(sessionId, name, args).toString()
        } catch (error: IllegalArgumentException) {
            JSONObject().put("error", error.message).toString()
        }
    }

    fun beginUsage(sessionId: String): Boolean = synchronized(lock) {
        key(sessionId)
        started[sessionId] = SystemClock.elapsedRealtime()
        recordUsage(sessionId, 0L)
    }

    /** Pass newly billed tokens only. True means no further goal request may start. */
    fun recordUsage(sessionId: String, tokens: Long): Boolean = synchronized(lock) {
        require(tokens >= 0) { "模型用量增量不能为负" }
        val response = transition(sessionId, "account", JSONObject(), tokens)
        response.optJSONObject("goal")?.optString("status") in setOf("budgetLimited", "usageLimited")
    }

    fun endUsage(sessionId: String): Boolean = synchronized(lock) {
        try {
            recordUsage(sessionId, 0L)
        } finally {
            started.remove(sessionId)
        }
    }

    fun state(sessionId: String): JSONObject = synchronized(lock) {
        val storageKey = key(sessionId)
        JSONObject(HegimiGoalsNative.state(prefs.getString(storageKey, "") ?: ""))
    }

    fun apply(sessionId: String, payload: JSONObject): JSONObject = synchronized(lock) {
        val storageKey = key(sessionId)
        val stored = prefs.getString(storageKey, "") ?: ""
        val next = JSONObject(HegimiGoalsNative.apply(stored, payload.toString()))
        check(prefs.edit().putString(storageKey, next.toString()).commit()) {
            "无法保存会话目标与计划，请重试。"
        }
        if (sessionId in started && (stored.isEmpty() || JSONObject(stored).optString("goal") != next.getString("goal"))) {
            started[sessionId] = SystemClock.elapsedRealtime()
        }
        next
    }

    fun instructions(sessionId: String, toolsAvailable: Boolean): String? = synchronized(lock) {
        val storageKey = key(sessionId)
        HegimiGoalsNative.instructions(
            prefs.getString(storageKey, "") ?: "",
            toolsAvailable,
        )
    }

    fun remove(sessionId: String) {
        synchronized(lock) {
            val storageKey = key(sessionId)
            check(prefs.edit().remove(storageKey).commit()) {
                "无法删除会话目标与计划，请重试。"
            }
            started.remove(sessionId)
        }
    }

    fun definition(): JSONObject = JSONObject(HegimiGoalsNative.definition())

    fun invoke(sessionId: String, args: JSONObject): String = synchronized(lock) {
        val storageKey = key(sessionId)
        val stored = prefs.getString(storageKey, "") ?: ""
        val result = JSONObject(HegimiGoalsNative.invoke(stored, args.toString()))
        if (result.optBoolean("ok", false)) {
            val next = result.getJSONObject("state")
            check(prefs.edit().putString(storageKey, next.toString()).commit()) {
                "无法保存会话计划，请重试。"
            }
        }
        result.toString()
    }

    private fun key(sessionId: String): String {
        require(sessionId.isNotBlank() && sessionId.length <= MAX_SESSION_ID_CHARS) {
            "会话编号不能为空，且不能超过 $MAX_SESSION_ID_CHARS 个字符。"
        }
        return "session:$sessionId"
    }

    private companion object {
        const val PREFS_NAME = "hegimi_goals_v1"
        const val MAX_SESSION_ID_CHARS = 256
        private val lock = Any()
    }
}

/** Thin JNI bridge to the Rust goal and plan state machine. */
private object HegimiGoalsNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }

    @JvmStatic external fun state(stateJson: String): String

    @JvmStatic external fun apply(stateJson: String, payloadJson: String): String

    @JvmStatic external fun instructions(stateJson: String, toolsAvailable: Boolean): String?

    @JvmStatic external fun definition(): String

    @JvmStatic external fun invoke(stateJson: String, argsJson: String): String

    @JvmStatic external fun lifecycle(stateJson: String, requestJson: String): String
}
