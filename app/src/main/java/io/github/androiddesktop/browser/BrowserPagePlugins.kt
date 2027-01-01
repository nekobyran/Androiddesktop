package io.github.androiddesktop.browser

import android.webkit.WebView
import io.github.androiddesktop.KotlinDesignActionMenu
import org.json.JSONObject

internal class BrowserFindPlugin(
    private val enabled: () -> Boolean,
    private val page: () -> WebView?,
    private val closeTool: () -> Unit,
    private val event: (String, JSONObject) -> Unit,
) {
    var opened = false
        private set
    private var query = ""

    fun bind(view: WebView) {
        view.setFindListener { index, count, done ->
            if (opened && done && enabled() && page() === view) {
                val label = if (count == 0) "0/0" else "${index + 1}/$count"
                event("browser.findCount", JSONObject().put("text", label))
            }
        }
    }

    fun open() {
        if (!enabled()) return
        val target = page() ?: return
        closeTool()
        opened = true
        event("browser.find", JSONObject().put("open", true))
        target.findAllAsync(query)
    }

    fun close() {
        if (!opened) return
        opened = false
        page()?.clearMatches()
        event("browser.find", JSONObject().put("open", false))
    }

    fun dispatch(method: String, params: JSONObject): Boolean {
        if (!enabled()) return false
        when (method) {
            "browser.find.open" -> open()
            "browser.find.close" -> close()
            "browser.find" -> {
                query = params.optString("value")
                page()?.findAllAsync(query)
            }
            "browser.find.next" -> page()?.findNext(params.optBoolean("forward", true))
            else -> return false
        }
        return true
    }
}

internal class BrowserSharePlugin(
    private val onStatus: (String) -> Unit,
    private val enabled: () -> Boolean,
) {
    /** 把当前标签的网址交给第三方浏览器（ACTION_VIEW），不销毁本标签。 */
    fun open(anchor: android.view.View, url: String, host: String) {
        if (!enabled()) return
        val context = anchor.context
        val handlers = BrowserTabDragCoordinator.browserHandlers(context)
        if (handlers.isEmpty()) {
            BrowserTabDragCoordinator.openInBrowser(context, url)
            onStatus("已交给系统打开网页 · ${host}")
            return
        }
        if (handlers.size == 1) {
            if (BrowserTabDragCoordinator.openInBrowser(context, url, handlers.first())) {
                onStatus("已在 ${handlers.first().label} 打开 · ${host}")
            } else onStatus("无法唤起 ${handlers.first().label}")
            return
        }
        KotlinDesignActionMenu.show(
            anchor = anchor,
            items = handlers.mapIndexed { index, handler ->
                KotlinDesignActionMenu.Item(index + 1, "在 ${handler.label} 中打开") {
                    if (BrowserTabDragCoordinator.openInBrowser(context, url, handler)) {
                        onStatus("已在 ${handler.label} 打开 · ${host}")
                    } else onStatus("无法唤起 ${handler.label}")
                }
            },
        )
    }
}
