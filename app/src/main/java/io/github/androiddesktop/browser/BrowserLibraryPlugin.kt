package io.github.androiddesktop.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class BrowserLibraryPlugin(
    private val context: Context,
    private val status: (String) -> Unit,
    private val enabled: () -> Boolean,
) {
    fun visit(url: String, title: String) {
        if (!enabled() || !(url.startsWith("https://") || url.startsWith("http://"))) return
        BrowserLibraryStore.visitHistory(context, url, title, System.currentTimeMillis()) { result ->
            if (enabled()) result.onFailure { status("历史记录保存失败，${it.message}") }
        }
    }

    fun bookmark(url: String, title: String, changed: () -> Unit) {
        if (!enabled()) {
            status(DISABLED)
            return
        }
        BrowserLibraryStore.addBookmark(context, url, title, System.currentTimeMillis()) { result ->
            if (!enabled()) return@addBookmark
            result.onSuccess {
                changed()
                status("已添加到收藏夹")
            }.onFailure { status("收藏失败，${it.message}") }
        }
    }

    fun dispatch(method: String, params: JSONObject, done: (Result<Any?>) -> Unit): Boolean {
        if (!method.startsWith("browser.library.")) return false
        fun reject(message: String): Boolean {
            done(Result.failure(IllegalStateException(message)))
            return true
        }
        if (!enabled()) return reject(DISABLED)
        val complete: (Result<Unit>) -> Unit = { result -> done(result.map { JSONObject() }) }
        when (method) {
            "browser.library.open" -> return false
            "browser.library.edit" -> BrowserLibraryStore.editBookmark(
                context, params.optString("oldUrl"), params.optString("url").trim(),
                params.optString("title").trim().ifBlank { "未命名" }, System.currentTimeMillis(), complete
            )
            "browser.library.search", "browser.library.clear", "browser.library.remove" -> {
                val collection = when (params.optString("kind")) {
                    "bookmarks" -> BrowserLibraryStore.COLLECTION_BOOKMARKS
                    "history" -> BrowserLibraryStore.COLLECTION_HISTORY
                    else -> return reject("记录类型无效")
                }
                val bookmarks = collection == BrowserLibraryStore.COLLECTION_BOOKMARKS
                when (method) {
                    "browser.library.search" -> BrowserLibraryStore.search(
                        context, collection, params.optString("query"),
                        params.optInt("offset", 0).coerceAtLeast(0),
                        params.optInt("limit", 50).coerceIn(1, 100)
                    ) { result ->
                        done(result.mapCatching { page ->
                            check(enabled()) { DISABLED }
                            val entries = JSONArray()
                            page.entries.forEach {
                                entries.put(JSONObject().put("url", it.url).put("title", it.title)
                                    .put("timestamp", it.timestamp))
                            }
                            JSONObject().put("total", page.total).put("offset", page.offset).put("entries", entries)
                        })
                    }
                    "browser.library.clear" -> {
                        if (bookmarks) BrowserLibraryStore.clearBookmarks(context, complete)
                        else BrowserLibraryStore.clearHistory(context, complete)
                    }
                    else -> {
                        val url = params.optString("url")
                        if (bookmarks) BrowserLibraryStore.removeBookmark(context, url, complete)
                        else BrowserLibraryStore.removeHistory(context, url, complete)
                    }
                }
            }
            else -> return false
        }
        return true
    }

    private companion object {
        const val DISABLED = "历史记录和收藏夹插件已停用"
    }
}
