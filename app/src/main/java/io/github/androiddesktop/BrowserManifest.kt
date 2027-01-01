package io.github.androiddesktop

import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Declarative browser settings only. No page access or script execution is granted. */
internal object BrowserManifest {
    fun schema() = JSONObject(
        """
        {
          "type": "object", "additionalProperties": false, "minProperties": 1,
          "description": "浏览器设置无需脚本。快捷方式标题和地址成对提供，站点来源和文字缩放成对提供。禁止包含网页凭证。",
          "properties": {
            "shortcutTitle": {"type":"string", "minLength":1},
            "shortcutUrl": {"type":"string", "description":"不含用户信息的 HTTPS 地址"},
            "homeTitle": {"type":"string", "minLength":1},
            "siteOrigin": {"type":"string", "description":"仅 HTTPS 来源，如 https://example.org，不含路径、查询或片段"},
            "textZoom": {"type":"integer", "minimum":75, "maximum":200}
          },
          "dependentRequired": {
            "shortcutTitle":["shortcutUrl"], "shortcutUrl":["shortcutTitle"],
            "siteOrigin":["textZoom"], "textZoom":["siteOrigin"]
          }
        }
        """.trimIndent(),
    )

    fun read(pkg: JSONObject): JSONObject? {
        if (!pkg.has("browser")) return null
        val raw = requireNotNull(pkg.optJSONObject("browser")) { "browser 必须是对象" }
        require(raw.length() > 0) { "browser 不得为空" }
        require(raw.has("shortcutTitle") == raw.has("shortcutUrl")) { "shortcutTitle 和 shortcutUrl 必须成对提供" }
        require(raw.has("siteOrigin") == raw.has("textZoom")) { "siteOrigin 和 textZoom 必须成对提供" }
        val result = JSONObject()
        for (key in raw.keys()) {
            val value = raw.get(key)
            when (key) {
                "shortcutTitle", "homeTitle" -> {
                    require(value is String && value.isNotBlank()) { "$key 必须是非空文本" }
                    result.put(key, value.trim())
                }
                "shortcutUrl", "siteOrigin" -> {
                    require(value is String) { "$key 必须是 HTTPS 地址" }
                    result.put(key, validateUrl(key, value))
                }
                "textZoom" -> {
                    require(value is Number && value.toInt() in 75..200 && value.toDouble() == value.toInt().toDouble()) {
                        "textZoom 必须是 75 到 200 的整数"
                    }
                    result.put(key, value.toInt())
                }
                else -> throw IllegalArgumentException("browser 含不支持的字段")
            }
        }
        return result
    }

    private fun validateUrl(key: String, value: String): String {
        val message = "$key 必须是无用户信息的 HTTPS 地址"
        val uri = try {
            URI(value).parseServerAuthority()
        } catch (_: URISyntaxException) {
            throw IllegalArgumentException(message)
        }
        val host = requireNotNull(uri.host) { message }.lowercase(Locale.ROOT)
        require(uri.scheme.equals("https", true) && uri.rawUserInfo == null &&
            host.isNotEmpty() && '%' !in host && host.all { it.code < 128 } &&
            uri.port in -1..65535 && !uri.rawAuthority.endsWith(':')) { message }
        if (key == "shortcutUrl") return value
        require(uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null) {
            "siteOrigin 不能包含路径、查询或片段"
        }
        return if (uri.port == -1 || uri.port == 443) "https://$host" else "https://$host:${uri.port}"
    }
}
