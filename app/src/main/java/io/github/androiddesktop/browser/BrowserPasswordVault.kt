package io.github.androiddesktop.browser

import android.content.Context
import android.util.AtomicFile
import io.github.androiddesktop.HegimiCredentialVault
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Blocking operations. The caller authenticates the user and supplies the live top-level URL. */
object BrowserPasswordVault {
    data class Entry(val origin: String, val username: String)

    // Separate Android Keystore AES-GCM keys keep listing independent of password decryption.
    private val indexCipher = HegimiCredentialVault("browser.password.index.v1")
    private val passwordCipher = HegimiCredentialVault("browser.password.entry.v1")

    fun origin(url: String): String? {
        val uri = try {
            URI(url).parseServerAuthority()
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host.isEmpty() || '%' in host || host.any { it.code > 127 }) return null
        val port = uri.port
        if (port !in -1..65535) return null
        return if (port == -1 || port == 443) "https://$host" else "https://$host:$port"
    }

    private fun requireOrigin(url: String) = requireNotNull(origin(url)) { "仅支持有效的 HTTPS 站点" }

    @Synchronized
    fun list(context: Context, url: String? = null): List<Entry> {
        val filter = url?.let(::requireOrigin)
        val index = read(file(context))
        return buildList {
            for (site in index.keys()) {
                if (filter != null && site != filter) continue
                for (name in index.getJSONObject(site).keys()) add(Entry(site, name))
            }
        }.sortedWith(compareBy(Entry::origin, Entry::username))
    }

    @Synchronized
    fun save(
        context: Context,
        url: String,
        username: String,
        password: String,
        previousUsername: String? = null,
    ) {
        val site = requireOrigin(url)
        require(username.isNotBlank() && password.isNotEmpty()) { "用户名和密码不能为空" }
        val file = file(context)
        val index = read(file)
        val accounts = index.optJSONObject(site) ?: JSONObject()
        if (previousUsername != null) {
            require(accounts.has(previousUsername)) { "原账号已不存在" }
            require(previousUsername == username || !accounts.has(username)) { "该用户名已存在" }
            accounts.remove(previousUsername)
        }
        val record = JSONObject()
            .put("origin", site)
            .put("username", username)
            .put("password", password)
        accounts.put(username, passwordCipher.encode(record))
        write(file, index.put(site, accounts))
    }

    @Synchronized
    fun delete(context: Context, url: String, username: String): Boolean {
        val site = requireOrigin(url)
        val file = file(context)
        val index = read(file)
        val accounts = index.optJSONObject(site) ?: return false
        if (accounts.remove(username) == null) return false
        if (accounts.length() == 0) index.remove(site)
        write(file, index)
        return true
    }

    @Synchronized
    fun decrypt(context: Context, url: String, username: String): String? {
        val site = requireOrigin(url)
        val accounts = read(file(context)).optJSONObject(site) ?: return null
        if (!accounts.has(username)) return null
        val record = passwordCipher.decode(accounts.getString(username))
        check(record.getString("origin") == site && record.getString("username") == username) {
            "密码记录与站点或账号不匹配"
        }
        return record.getString("password")
    }

    private fun file(context: Context) =
        AtomicFile(File(context.noBackupFilesDir, "browser-passwords.v1"))

    private fun read(file: AtomicFile): JSONObject {
        val input = try {
            file.openRead()
        } catch (failure: FileNotFoundException) {
            if (file.baseFile.exists()) throw failure
            return JSONObject()
        }
        return indexCipher.decode(input.bufferedReader().use { it.readText() })
    }

    private fun write(file: AtomicFile, index: JSONObject) {
        val bytes = indexCipher.encode(index).toByteArray()
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: Throwable) {
            file.failWrite(output)
            throw failure
        }
    }
}
