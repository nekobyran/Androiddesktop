package io.github.androiddesktop.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import androidx.annotation.Keep
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.Executors

@Keep
object BrowserCookieImport {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    init {
        System.loadLibrary("androiddesktop_core")
    }

    @JvmStatic private external fun parseNative(input: String, host: String): String

    fun pickerIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/json", "text/json"))

    data class Report(val imported: Int, val failed: Int, val expired: Int, val rejected: Int)

    class Preview internal constructor(
        val domain: String,
        val count: Int,
        val expired: Int,
        val rejected: Int,
        private var pending: JSONObject?,
    ) {
        @Synchronized
        fun cancel() {
            pending = null
        }

        @Synchronized
        fun confirm(done: (Result<Report>) -> Unit) {
            val plan = pending
            pending = null
            main.post {
                if (plan == null || count == 0) {
                    done(Result.failure(IllegalStateException("没有待确认的 Cookie")))
                    return@post
                }
                val manager = try {
                    CookieManager.getInstance()
                } catch (_: RuntimeException) {
                    done(Result.failure(IllegalStateException("无法访问 WebView Cookie")))
                    return@post
                }
                val writes = plan.getJSONArray("writes")
                var index = 0
                var imported = 0
                var failed = 0
                var skipped = expired
                fun next() {
                    while (index < count) {
                        val item = writes.getJSONObject(index++)
                        val expires = item.getLong("expires")
                        val seconds = expires - System.currentTimeMillis() / 1000
                        if (expires != 0L && seconds <= 0) {
                            skipped++
                            continue
                        }
                        val age = if (expires == 0L) "" else "; Max-Age=$seconds"
                        try {
                            manager.setCookie("https://$domain/", item.getString("header") + age) { ok ->
                                if (ok == true) imported++ else failed++
                                main.post { next() }
                            }
                            return
                        } catch (_: RuntimeException) {
                            failed++
                        }
                    }
                    done(Result.success(Report(imported, failed, skipped, rejected)))
                }
                next()
            }
        }
    }

    /** Pass only the URI returned by the user's document picker. Both callbacks run on main. */
    fun preview(context: Context, uri: Uri, pageUrl: String, done: (Result<Preview>) -> Unit) {
        val resolver = context.applicationContext.contentResolver
        io.execute {
            val result = try {
                val page = URI(pageUrl)
                val host = page.host
                if (uri.scheme != "content" || !page.scheme.equals("https", true) ||
                    host == null || page.rawUserInfo != null
                ) {
                    throw IllegalArgumentException("请在 HTTPS 站点选择 Cookie 文件")
                }
                val bytes = ByteArrayOutputStream()
                val stream = resolver.openInputStream(uri) ?: throw java.io.IOException()
                stream.use {
                    val buffer = ByteArray(8192)
                    while (true) {
                        val size = it.read(buffer)
                        if (size < 0) break
                        require(bytes.size() + size <= MAX_BYTES) { "Cookie 文件超过 2 MiB" }
                        bytes.write(buffer, 0, size)
                    }
                }
                val text = bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
                val plan = JSONObject(parseNative(text, host))
                Result.success(
                    Preview(
                        host.lowercase(), plan.getJSONArray("writes").length(),
                        plan.getInt("expired"), plan.getInt("rejected"), plan,
                    ),
                )
            } catch (_: Exception) {
                Result.failure<Preview>(IllegalArgumentException("请在 HTTPS 页面选择有效的 UTF-8 cookies.txt 或 JSON 文件，最大 2 MiB"))
            }
            main.post { done(result) }
        }
    }
}
