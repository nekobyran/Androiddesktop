package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

class PrivilegedCoreClient(context: Context) {
    data class Result(val success: Boolean, val response: String)

    data class TrustedDisplayInfo(
        val displayId: Int,
        val streamPort: Int,
        val width: Int,
        val height: Int,
        val densityDpi: Int,
        val fps: Int,
        val codec: String,
    )

    data class TrustedDisplayCreateResult(
        val success: Boolean,
        val info: TrustedDisplayInfo?,
        val response: String,
    )

    private val authToken = CoreAuthTokenStore(context.applicationContext).ensureToken()

    fun ping(timeoutMs: Int = 1_500): Result =
        request(
            "ping",
            connectTimeoutMs = timeoutMs.coerceIn(100, 3_500),
            readTimeoutMs = timeoutMs.coerceIn(250, 3_500),
        )

    fun createTrustedDisplay(width: Int, height: Int, densityDpi: Int, fps: Int): TrustedDisplayCreateResult {
        require(width in 320..4096) { "invalid trusted display width=$width" }
        require(height in 320..4096) { "invalid trusted display height=$height" }
        require(densityDpi in 80..1000) { "invalid trusted display density=$densityDpi" }
        require(fps in 15..120) { "invalid trusted display fps=$fps" }
        val raw = request(
            "display-create|$width|$height|$densityDpi|$fps",
            connectTimeoutMs = 2_000,
            readTimeoutMs = 10_000,
        )
        if (!raw.success) return TrustedDisplayCreateResult(false, null, raw.response)
        return parseTrustedDisplay(raw.response)
    }

    fun releaseTrustedDisplay(displayId: Int): Result {
        require(displayId >= 0) { "invalid displayId=$displayId" }
        return request("display-release|$displayId", readTimeoutMs = 5_000)
    }

    fun launch(displayId: Int, packageName: String): Result =
        request(
            "launch|$displayId|${sanitizePackage(packageName)}",
            connectTimeoutMs = 1_500,
            readTimeoutMs = 10_000,
        )

        fun findTask(packageName: String): Result =
        request("task-find|${sanitizePackage(packageName)}", readTimeoutMs = 4_000)

    fun setTaskFreeform(taskId: Int, bounds: Rect): Result {
        require(taskId > 0) { "invalid taskId=$taskId" }
        val safe = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)
        return request(
            "task-freeform|$taskId|${safe.left}|${safe.top}|${safe.right}|${safe.bottom}",
            readTimeoutMs = 5_000,
        )
    }

    fun resizeTask(taskId: Int, bounds: Rect): Result {
        require(taskId > 0) { "invalid taskId=$taskId" }
        val safe = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)
        return request(
            "task-resize|$taskId|${safe.left}|${safe.top}|${safe.right}|${safe.bottom}",
            readTimeoutMs = 5_000,
        )
    }

    fun removeTask(taskId: Int): Result {
        require(taskId > 0) { "invalid taskId=$taskId" }
        return request("task-remove|$taskId", readTimeoutMs = 5_000)
    }

        fun parseTaskId(response: String): Int? =
        DesktopCoreNative.adbParseTaskId("", response, "").takeIf { it > 0 }


    fun tap(displayId: Int, x: Int, y: Int): Result =
        request("tap|$displayId|${x.coerceAtLeast(0)}|${y.coerceAtLeast(0)}")


    fun key(displayId: Int, keyCode: Int): Result =
        request("key|$displayId|${keyCode.coerceAtLeast(0)}")

    private fun parseTrustedDisplay(response: String): TrustedDisplayCreateResult {
        val prefix = "OK trustedDisplay "
        if (!response.startsWith(prefix)) {
            return TrustedDisplayCreateResult(false, null, "malformed trusted display response: $response")
        }
        val fields = response.removePrefix(prefix)
            .split(' ')
            .filter { it.isNotBlank() }
            .associate { token ->
                val separator = token.indexOf('=')
                require(separator > 0 && separator < token.lastIndex) { "invalid field=$token" }
                token.substring(0, separator) to token.substring(separator + 1)
            }
        return runCatching {
            check(fields["trusted"] == "true") { "trusted flag missing" }
            val codec = fields.getValue("codec")
            check(codec == "avc") { "unsupported codec=$codec" }
            val info = TrustedDisplayInfo(
                displayId = fields.getValue("displayId").toInt(),
                streamPort = fields.getValue("streamPort").toInt(),
                width = fields.getValue("width").toInt(),
                height = fields.getValue("height").toInt(),
                densityDpi = fields.getValue("density").toInt(),
                fps = fields.getValue("fps").toInt(),
                codec = codec,
            )
            check(info.displayId >= 0) { "displayId=${info.displayId}" }
            check(info.streamPort in 1..65535) { "streamPort=${info.streamPort}" }
            check(info.width in 320..4096 && info.height in 320..4096) { "size=${info.width}x${info.height}" }
            check(info.densityDpi in 80..1000) { "density=${info.densityDpi}" }
            check(info.fps in 15..120) { "fps=${info.fps}" }
            TrustedDisplayCreateResult(true, info, response)
        }.getOrElse { error ->
            TrustedDisplayCreateResult(
                false,
                null,
                "malformed trusted display response: ${error.message.orEmpty()} · $response",
            )
        }
    }

    private fun request(
        command: String,
        connectTimeoutMs: Int = 1_500,
        readTimeoutMs: Int = 3_500,
    ): Result = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(LOOPBACK_HOST, PORT), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            val writer = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
            writer.write(authToken)
            writer.write('|'.code)
            writer.write(command)
            writer.write("\n")
            writer.flush()
            val response = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8)).readLine().orEmpty()
            Result(response.startsWith("OK"), response.ifEmpty { "empty response" })
        }
    }.getOrElse { Result(false, "${it.javaClass.simpleName}: ${it.message}") }

        private fun sanitizePackage(value: String): String {
        val normalized = value.trim()
        require(DesktopCoreNative.adbValidPackage(normalized)) { "invalid package: $value" }
        return normalized
    }

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val PORT = 38388
    }

}
