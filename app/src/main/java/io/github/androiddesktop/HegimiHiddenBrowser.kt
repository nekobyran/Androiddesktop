package io.github.androiddesktop

import android.app.KeyguardManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import org.json.JSONObject
import java.util.concurrent.CompletableFuture

/** UI-thread owner. Keep the browser attached for WebView, outside the visible window tree. */
internal class HegimiHiddenBrowser(
    private val host: FrameLayout,
    private val factory: HegimiBrowserFactory?,
) {
    private val panels = mutableMapOf<String, AndroidDesktopBrowserPanel>()

    fun title(session: String) = panels[session]?.agentWorkspacePage()?.first

    fun preview(session: String): android.graphics.Bitmap {
        val browser = panels[session] ?: error("后台浏览器已关闭")
        check(browser.width > 0 && browser.height > 0) { "网页仍在加载" }
        val bitmap = android.graphics.Bitmap.createBitmap(browser.width, browser.height, android.graphics.Bitmap.Config.ARGB_8888)
        browser.draw(android.graphics.Canvas(bitmap))
        return bitmap
    }

    fun exists(session: String) = session in panels

    fun perform(session: String, args: JSONObject): CompletableFuture<JSONObject> {
        val result = CompletableFuture<JSONObject>()
        fun finish(ok: Boolean, text: String) {
            result.complete(JSONObject().put("ok", ok).put(if (ok) "result" else "error", text))
        }
        val action = args.getString("action")
        val panel = panels[session]
        val locked = host.context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked
        when {
            action == "close" && panel != null -> {
                remove(session)
                finish(true, "后台浏览器已关闭")
            }
            locked != false -> finish(false, "设备已锁定")
            action == "create" -> {
                if (panel != null) finish(true, "本会话已有后台浏览器")
                else if (factory == null) finish(false, "当前窗口不支持内置浏览器")
                else {
                    val browser = factory.create({ remove(session) },
                        { Result.failure(IllegalStateException("后台窗口不共享网页")) },
                        { Result.failure(IllegalStateException("后台窗口不打开插件管理")) },
                        { _, _ -> })
                    val container = FrameLayout(host.context).apply {
                        visibility = View.INVISIBLE
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        addView(browser, FrameLayout.LayoutParams(-1, -1))
                    }
                    panels[session] = browser
                    host.addView(container, FrameLayout.LayoutParams(1080, 1440))
                    finish(true, "后台浏览器已创建")
                }
            }
            panel == null -> finish(false, "请先创建本会话的后台浏览器")
            action in setOf("navigate", "tabs", "observe", "click", "type", "scroll") ->
                panel.agentAction(action, args.optString("selector"), args.optString("value")) {
                    if (panels[session] === panel) finish(it.success, it.output)
                    else finish(false, "后台浏览器已关闭")
                }
            else -> finish(false, "不支持此后台操作")
        }
        return result
    }

    fun remove(session: String) {
        val panel = panels.remove(session) ?: return
        host.removeView(panel.parent as View)
        panel.dispose()
    }

    fun clear() = panels.keys.toList().forEach(::remove)
}
