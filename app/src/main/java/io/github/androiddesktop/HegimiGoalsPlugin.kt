package io.github.androiddesktop

import android.content.Context
import org.json.JSONObject

/** Session goal and plan plugin backed by Rust transitions and app-private storage. */
internal class HegimiGoalsPlugin(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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
}
