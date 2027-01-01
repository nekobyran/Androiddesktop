package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.Locale

/** openai/codex rust-v0.169.0 backend-client, codex-api/rate_limits and app-server v2. */
internal data class HegimiChatGptQuota(
    val windows: Map<String, JSONObject> = emptyMap(),
    val credits: JSONObject? = null,
    val plan: String? = null,
) {
    val available get() = windows.isNotEmpty() || credits != null
    fun rows() = JSONArray(windows.values.toList())

    // Stream notifications and HTTP headers are sparse, not a replacement for the account snapshot.
    fun merge(update: HegimiChatGptQuota) = HegimiChatGptQuota(
        windows + update.windows, update.credits ?: credits, update.plan ?: plan,
    )

    companion object {
        private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() }
        private fun JSONObject.number(key: String): Double? = when (val value = opt(key)) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }

        private fun credit(value: JSONObject?): JSONObject? {
            value ?: return null
            val balance = value.text("balance") ?: (value.opt("balance") as? Number)?.toString()
            val has = value.opt("hasCredits") as? Boolean ?: value.opt("has_credits") as? Boolean
            val kind = when {
                value.optBoolean("unlimited") -> "unlimited"
                balance != null -> "balance"
                has == true -> "available"
                has == false -> "none"
                else -> return null
            }
            return JSONObject().put("kind", kind).put("balance", balance ?: JSONObject.NULL)
        }

        fun parse(payload: JSONObject): HegimiChatGptQuota {
            val rows = linkedMapOf<String, JSONObject>()
            fun bucket(record: JSONObject, fallback: String) {
                val id = record.text("limitId") ?: record.text("metered_feature")
                    ?: record.text("metered_limit_name") ?: fallback
                val name = record.text("limitName") ?: record.text("limit_name") ?: id
                val limits = record.optJSONObject("rate_limit") ?: record.optJSONObject("rate_limits") ?: record
                for (slot in listOf("primary", "secondary")) {
                    val window = limits.optJSONObject(slot) ?: limits.optJSONObject("${slot}_window") ?: continue
                    val used = window.number("usedPercent") ?: window.number("used_percent") ?: continue
                    if (used !in 0.0..100.0) continue
                    val minutes = (window.number("windowDurationMins") ?: window.number("window_minutes")
                        ?: window.number("limit_window_seconds")?.let { kotlin.math.ceil(it / 60.0) })
                        ?.toLong()?.takeIf { it > 0 }
                    val reset = (window.number("resetsAt") ?: window.number("reset_at"))?.toLong()?.takeIf { it > 0 }
                    val key = id.lowercase(Locale.ROOT).replace('-', '_') + ":" + slot
                    rows[key] = JSONObject().put("name", name).put("label", key)
                        .put("used", used).put("remaining", 100.0 - used)
                        .put("minutes", minutes ?: JSONObject.NULL).put("resetsAt", reset ?: JSONObject.NULL)
                }
            }
            val primary = payload.optJSONObject("rateLimits") ?: payload
            bucket(primary, "codex")
            val extra = payload.optJSONArray("additional_rate_limits")
            if (extra != null) for (i in 0 until extra.length()) {
                val item = extra.optJSONObject(i) ?: continue
                bucket(item.optJSONObject("details") ?: item, item.text("limit_name") ?: "additional_$i")
            }
            val byId = payload.optJSONObject("rateLimitsByLimitId")
            if (byId != null) for (id in byId.keys()) byId.optJSONObject(id)?.let { bucket(it, id) }
            val main = byId?.optJSONObject("codex")
            return HegimiChatGptQuota(rows,
                credit(main?.optJSONObject("credits")) ?: credit(primary.optJSONObject("credits")),
                main?.text("planType") ?: primary.text("planType") ?: primary.text("plan_type"))
        }

        fun headers(connection: HttpURLConnection): HegimiChatGptQuota {
            val groups = linkedSetOf("codex")
            for (name in connection.headerFields.keys) {
                val key = name?.lowercase(Locale.ROOT) ?: continue
                for (suffix in listOf("-primary-used-percent", "-secondary-used-percent")) {
                    if (key.startsWith("x-") && key.endsWith(suffix)) {
                        groups.add(key.removePrefix("x-").removeSuffix(suffix))
                    }
                }
            }
            val limits = JSONObject()
            for (id in groups) {
                val bucket = JSONObject().put("limit_name", connection.getHeaderField("x-$id-limit-name"))
                for (slot in listOf("primary", "secondary")) {
                    val prefix = "x-$id-$slot"
                    val percent = connection.getHeaderField("$prefix-used-percent") ?: continue
                    val minutes = connection.getHeaderField("$prefix-window-minutes")?.toLongOrNull()
                    val reset = connection.getHeaderField("$prefix-reset-at")?.toLongOrNull()
                    if (percent.toDoubleOrNull() == 0.0 && (minutes ?: 0L) <= 0 && reset == null) continue
                    bucket.put(slot, JSONObject().put("used_percent", percent)
                        .put("window_minutes", minutes).put("reset_at", reset))
                }
                limits.put(id, bucket)
            }
            fun flag(name: String) = when (connection.getHeaderField(name)?.trim()?.lowercase(Locale.ROOT)) {
                "1", "true" -> true
                "0", "false" -> false
                else -> null
            }
            val credits = JSONObject()
                .put("has_credits", flag("x-codex-credits-has-credits"))
                .put("unlimited", flag("x-codex-credits-unlimited"))
                .put("balance", connection.getHeaderField("x-codex-credits-balance"))
            return parse(JSONObject().put("rateLimitsByLimitId", limits).put("credits", credits))
        }
    }
}
