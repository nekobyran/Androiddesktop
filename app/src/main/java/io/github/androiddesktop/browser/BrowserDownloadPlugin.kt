package io.github.androiddesktop.browser

import android.content.Context
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject

class BrowserDownloadPlugin(
    private val context: Context,
    private val status: (String) -> Unit,
    private val enabled: () -> Boolean,
    private val onOpenDownloadedFile: (BrowserDownloadFile) -> Unit,
) {
    fun enqueue(url: String, userAgent: String?, disposition: String?, mime: String?) {
        if (!enabled()) {
            status(DISABLED)
            return
        }
        val request = BrowserDownloadRequest(
            url, userAgent, disposition, mime, CookieManager.getInstance().getCookie(url)
        )
        BrowserDownloads.enqueue(context, request) callback@{ result ->
            if (!enabled()) return@callback
            result.onSuccess { status("下载已加入系统任务") }
                .onFailure { status("下载失败，${it.message}") }
        }
    }

    fun dispatch(method: String, params: JSONObject, done: (Result<Any?>) -> Unit): Boolean {
        if (!method.startsWith("browser.downloads.")) return false
        if (!enabled()) {
            done(Result.failure(IllegalStateException(DISABLED)))
            return true
        }
        when (method) {
            "browser.downloads.list" -> BrowserDownloads.query(context) { result ->
                done(result.mapCatching { records ->
                    check(enabled()) { DISABLED }
                    val list = JSONArray()
                    records.forEach { record ->
                        list.put(JSONObject()
                            .put("id", record.id)
                            .put("title", record.title)
                            .put("fileName", record.fileName)
                            .put("status", record.status)
                            .put("reason", record.reason)
                            .put("bytesDownloaded", record.bytesDownloaded)
                            .put("totalBytes", record.totalBytes)
                            .put("active", record.isActive))
                    }
                    list
                })
            }
            "browser.downloads.open" -> BrowserDownloads.openFile(context, params.optLong("id", -1)) { result ->
                done(result.mapCatching { file ->
                    check(enabled()) { DISABLED }
                    onOpenDownloadedFile(file)
                    JSONObject()
                })
            }
            "browser.downloads.cancel" -> BrowserDownloads.cancel(context, params.optLong("id", -1)) { result ->
                done(result.map { JSONObject() })
            }
            else -> return false
        }
        return true
    }

    private companion object {
        const val DISABLED = "下载插件已停用"
    }
}
