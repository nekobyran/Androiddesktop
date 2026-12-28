package io.github.androiddesktop

import org.json.JSONObject
import java.io.InputStream

/** The portable SIWC registration fields supplied by a user-selected auth.json file. */
internal data class HegimiSiwcAuthFile(
    val clientId: String,
    val accessToken: String,
    val refreshToken: String,
    val idToken: String,
    val scope: String,
    val expiresAt: Long,
    val codexAccount: String? = null,
) {
    companion object {
        fun read(stream: InputStream, contract: JSONObject, now: Long): HegimiSiwcAuthFile {
            val cap = contract.getInt("max_bytes")
            val bytes = ByteArray(cap + 1)
            var count = 0
            while (count < bytes.size) {
                val read = stream.read(bytes, count, bytes.size - count)
                if (read <= 0) break
                count += read
            }
            if (count > cap) fail("auth_file_too_large", "授权文件太大，请选择 auth.json")
            val record = try {
                JSONObject(String(bytes, 0, count, Charsets.UTF_8).removePrefix("\uFEFF"))
            } catch (_: org.json.JSONException) {
                fail("invalid_auth_file", "文件无法识别为 auth.json")
            }
            val groups = contract.getJSONArray("token_groups")
            val tokens = (0 until groups.length()).firstNotNullOfOrNull { record.optJSONObject(groups.getString(it)) }
                ?: record
            fun field(name: String) = (record.opt(name) as? String ?: tokens.opt(name) as? String).orEmpty().trim()
            if (record.optString("auth_mode") == "chatgpt") {
                val access = tokens.optString("access_token")
                val claims = try {
                    val body = android.util.Base64.decode(access.split('.')[1], android.util.Base64.URL_SAFE)
                    JSONObject(String(body, Charsets.UTF_8))
                } catch (_: IllegalArgumentException) {
                    fail("invalid_auth_file", "无法读取 Codex 访问凭据")
                } catch (_: IndexOutOfBoundsException) {
                    fail("invalid_auth_file", "该文件不包含 Codex 访问凭据")
                }
                val account = tokens.optString("account_id")
                val auth = claims.optJSONObject("https://api.openai.com/auth")
                if (account.isBlank() || account != auth?.optString("chatgpt_account_id") ||
                    claims.optString("iss") != "https://auth.openai.com") {
                    fail("invalid_auth_file", "Codex 账号信息与访问凭据不一致")
                }
                val expires = claims.getLong("exp") * 1000
                if (expires <= now + 90_000) fail("auth_file_expired", "请在 Codex 中更新登录后重新导入")
                // The fixed Codex catalog authenticates the bearer before it can be saved.
                // Never rotate or revoke the CLI's refresh token on another device.
                return HegimiSiwcAuthFile("codex", access, "", "", "", expires, account)
            }
            val client = field(contract.getString("client_id_field"))
            val scope = field("scope")
            val scopes = scope.split(Regex("\\s+")).toSet()
            val required = contract.getJSONArray("required_scopes")
            if (client.isBlank() || client == "dynamic_agent_client" ||
                (0 until required.length()).any { required.getString(it) !in scopes }) {
                fail("plan_scope_missing", "该文件缺少 ChatGPT 计划授权。请使用浏览器完成授权，或选择已授权的 auth.json")
            }
            val access = (tokens.opt("access_token") as? String).orEmpty().trim()
            val identity = (tokens.opt("id_token") as? String).orEmpty().trim()
            val tokenType = field("token_type")
            if (access.isBlank() || identity.isBlank() || (tokenType.isNotBlank() && !tokenType.equals("Bearer", true))) {
                fail("invalid_auth_file", "授权文件缺少有效的 ChatGPT 凭据")
            }
            val expiryKey = contract.getString("expiry_field")
            val expiry = record.optLong(expiryKey, tokens.optLong(expiryKey, 0))
            val millis = if (expiry in 1L until 10_000_000_000L) expiry * 1000 else expiry
            if (millis <= now) fail("auth_file_expired", "授权已过期或缺少到期时间，请使用浏览器重新授权")
            return HegimiSiwcAuthFile(client, access, (tokens.opt("refresh_token") as? String).orEmpty().trim(),
                identity, scope, millis)
        }

        private fun fail(code: String, message: String): Nothing = throw ReadFailure(code, message)
    }

    class ReadFailure(val code: String, message: String) : IllegalArgumentException(message)
}
