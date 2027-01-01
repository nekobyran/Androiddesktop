package io.github.androiddesktop

import org.json.JSONObject

/** Per-turn measurements. Unknown counters stay absent, including restored legacy messages. */
internal class HegimiTurnStats {
    private var snapshot: JSONObject? = null
    private var started=0L
    private var output=0L
    private var hasBreakdown=true

    fun begin(model:String) {
        started=System.currentTimeMillis()
        output=0L
        hasBreakdown=true
        snapshot=JSONObject().put("model",model).put("last",started)
    }

    fun progress(firstText:Boolean=false) {
        val info=snapshot ?: return
        val now=System.currentTimeMillis()
        info.put("last",now)
        if (firstText && !info.has("firstMs")) info.put("firstMs",now-started)
    }

    fun record(usage:AgentEngine.ContextUsage) {
        val info=snapshot ?: return
        if(usage.billed<=0L || usage.source=="estimated") return
        progress()
        info.put("tokens", info.optLong("tokens")+usage.billed)
        val parts=usage.breakdown
        if(parts==null || usage.used!=usage.billed) {
            hasBreakdown=false
            info.remove("usage")
            info.remove("tps")
            return
        }
        if(!hasBreakdown)return
        val totals=info.optJSONObject("usage") ?: JSONObject()
        for(key in listOf("input_tokens","output_tokens","cached_input_tokens","cache_write_input_tokens")) {
            totals.put(key,totals.optLong(key)+parts.optLong(key))
        }
        info.put("usage",totals)
        output=totals.optLong("output_tokens")
        val elapsed=info.getLong("last")-started
        if(elapsed>0 && output>0) info.put("tps",output*1000.0/elapsed)
    }

    fun restore(data:JSONObject?) { snapshot=data }
    fun state():JSONObject? = snapshot

    companion object {
        fun breakdown(source:JSONObject):JSONObject? {
            fun read(vararg keys:String) = keys.firstNotNullOfOrNull { (source.opt(it) as? Number)?.toLong() }
            val input=read("input_tokens","prompt_tokens","inputTokens") ?: return null
            val output=read("output_tokens","completion_tokens","outputTokens") ?: return null
            val cached=read("cached_input_tokens","cachedInputTokens")
                ?: source.optJSONObject("input_tokens_details")?.optLong("cached_tokens")
                ?: source.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens") ?: 0
            return JSONObject().put("input_tokens",input).put("output_tokens",output)
                .put("cached_input_tokens",cached).put("cache_write_input_tokens",source.optLong("cache_write_input_tokens"))
        }
    }
}
