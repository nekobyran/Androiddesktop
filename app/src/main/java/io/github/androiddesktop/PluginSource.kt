package io.github.androiddesktop

import android.content.Context
import android.net.Uri
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** A repository URL refers to the default branch, not to a web page inside that repository. */
internal data class PluginSource(val url: String, val repository: Boolean) {
    companion object {
        private val github = Regex("/([a-zA-Z0-9-]+)/([a-zA-Z0-9_.-]+)/?")

        fun parse(input: String): PluginSource {
            val raw = input.trim()
            val uri = URI(raw)
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null) {
                "插件来源必须使用 HTTPS"
            }
            if (uri.host.equals("github.com", true)) {
                val parts = github.matchEntire(uri.rawPath)
                if (parts != null) {
                    val owner = parts.groupValues[1]
                    val repo = parts.groupValues[2].removeSuffix(".git")
                    require(repo.isNotEmpty() && repo != "." && repo != "..")
                    return PluginSource("https://api.github.com/repos/$owner/$repo/zipball", true)
                }
            }
            return PluginSource(raw, false)
        }
    }
}

internal fun prepareSettingsPlugin(
    context: Context,
    local: Uri?,
    address: String,
    enable: Boolean,
): NekoAgentPluginStore.Candidate {
    val source = if (local == null) PluginSource.parse(address) else null
    val stream = if (local == null) openHttpsStream(requireNotNull(source).url)
        else requireNotNull(context.contentResolver.openInputStream(local))
    val store = NekoAgentPluginStore(context)
    val candidate = stream.use { store.prepare(it, repositoryArchive = source?.repository == true) }
    return candidate.copy(plugin = candidate.plugin.copy(enabled = enable))
}

private const val MAX_REDIRECTS = 5

/** 逐跳校验重定向，禁止任何 http 或非 https 终点。 */
internal fun openHttpsStream(url: String): InputStream {
    var current = url
    repeat(MAX_REDIRECTS) {
        require(current.startsWith("https://", ignoreCase = true)) { "插件地址必须是 https" }
        val connection = URL(current).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Androiddesktop-Plugins")
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept", "application/zip, application/json, */*")
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: throw IllegalStateException("重定向缺少 Location")
                current = URL(URL(current), location).toString()
                connection.disconnect()
                return@repeat
            }
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return DisconnectingInputStream(connection, connection.inputStream)
        } catch (error: Exception) {
            connection.disconnect()
            throw error
        }
    }
    throw IllegalStateException("重定向次数过多")
}

/** 关闭 HTTPS 响应流时一并断开连接，避免连接滞留。 */
private class DisconnectingInputStream(
    private val connection: HttpURLConnection,
    private val delegate: InputStream,
) : InputStream() {
    override fun read(): Int = delegate.read()
    override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
    override fun available(): Int = delegate.available()
    override fun close() {
        try {
            delegate.close()
        } finally {
            connection.disconnect()
        }
    }
}
