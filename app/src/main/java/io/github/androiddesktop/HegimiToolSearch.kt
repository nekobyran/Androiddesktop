package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/** One instance per turn. See openai/codex codex-rs/core/src/tools/handlers/tool_search.rs. */
internal class HegimiToolSearch {
    companion object {
        const val ID = "official-tool-search"
        const val NAME = "tool_search"
        private const val DEFAULT_LIMIT = 8
        private val words = Regex("""[㐀-鿿]+|[\p{L}\p{N}&&[^㐀-鿿]]+""")
        private val camelCase = Regex("""(?<=[a-z])(?=[A-Z])""")
    }

    private val discovered = mutableSetOf<String>()

    fun definition(): JSONObject {
        val properties = JSONObject()
            .put("query", JSONObject().put("type", "string").put("description", "工具名、服务名或功能关键词"))
            .put("limit", JSONObject().put("type", "integer").put("minimum", 1).put("default", DEFAULT_LIMIT))
        val parameters = JSONObject().put("type", "object").put("properties", properties)
            .put("required", JSONArray().put("query")).put("additionalProperties", false)
        val function = JSONObject().put("name", NAME).put("parameters", parameters)
            .put("description", "搜索尚未列出的 MCP 和用户插件工具。匹配工具会在下次请求中可用。发现工具请用此搜索，资源列表仅用于查找资源。")
        return JSONObject().put("type", "function").put("function", function)
    }

    private fun deferred(name: String) = name.startsWith("mcp_") || name.startsWith("plugin_")

    // Retain names only. Never replay a schema from a previous authorization snapshot.
    @Synchronized
    fun visible(definitions: JSONArray): JSONArray {
        val result = JSONArray()
        var enabled = false
        for (i in 0 until definitions.length()) {
            val item = definitions.getJSONObject(i)
            val name = item.getJSONObject("function").getString("name")
            if (name == NAME) enabled = true
            if (!deferred(name) || name in discovered) result.put(item)
        }
        return if (enabled) result else definitions
    }

    private fun terms(text: String): List<String> = buildList {
        for (match in words.findAll(text.replace(camelCase, " ").lowercase())) {
            val word = match.value
            if (word.length > 1 && word.first() in '㐀'..'鿿') {
                addAll(word.windowed(2))
            } else add(word)
        }
    }

    private data class Document(val name: String, val description: String, val tokens: List<String>)

    @Synchronized
    fun invoke(args: JSONObject, definitions: JSONArray): String {
        fun failure(message: String) = JSONObject().put("error", message).toString()
        val query = (args.opt("query") as? String)?.trim().orEmpty()
        if (query.isEmpty()) return failure("query 必须是非空字符串")
        val limit = if (args.isNull("limit")) DEFAULT_LIMIT else {
            val value = args.opt("limit")
            if (value !is Number || value.toInt() <= 0 || value.toDouble() != value.toInt().toDouble())
                return failure("limit 必须是正整数")
            value.toInt()
        }
        val documents = mutableListOf<Document>()
        for (i in 0 until definitions.length()) {
            val function = definitions.getJSONObject(i).getJSONObject("function")
            val name = function.getString("name")
            if (!deferred(name)) continue
            val description = function.optString("description")
            val fields = function.optJSONObject("parameters")?.optJSONObject("properties")
                ?.keys()?.asSequence()?.joinToString(" ").orEmpty()
            documents.add(Document(name, description, terms("$name $description $fields")))
        }
        val matches = JSONArray()
        if (documents.isNotEmpty()) {
            val keywords = terms(query).distinct()
            val average = documents.map { it.tokens.size }.average()
            val frequencies = documents.map { it.tokens.groupingBy { token -> token }.eachCount() }
            val weights = keywords.associateWith { word ->
                val count = frequencies.count { word in it }
                ln(1.0 + (documents.size - count + 0.5) / (count + 0.5))
            }
            // BM25, k1 = 1.2 and b = 0.75. Exact tool names always come first.
            val ranked = documents.mapIndexed { index, doc ->
                val norm = 1.2 * (0.25 + 0.75 * doc.tokens.size / average)
                val score = weights.entries.sumOf { (word, weight) ->
                    val hits = frequencies[index][word] ?: 0
                    weight * hits * 2.2 / (hits + norm)
                }
                doc to if (doc.name.equals(query, true)) Double.POSITIVE_INFINITY else score
            }.filter { it.second > 0 }.sortedByDescending { it.second }
            for ((doc, _) in ranked.take(limit)) {
                discovered.add(doc.name)
                matches.put(JSONObject().put("name", doc.name).put("description", doc.description))
            }
        }
        return JSONObject().put("tools", matches).toString()
    }
}
