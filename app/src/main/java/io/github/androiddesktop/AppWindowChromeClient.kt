package io.github.androiddesktop

import android.net.Uri
import android.view.View
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView

/** Android normally creates a native dialog when a WebChromeClient returns false. */
internal open class AppWindowChromeClient : WebChromeClient() {
    override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) =
        prompt(view, url, message, result, alert = true)

    override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) =
        prompt(view, url, message, result)

    override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult) =
        prompt(view, url, message, result, leaving = true)

    override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult) =
        prompt(view, url, message, result, initial = defaultValue.orEmpty())

    private fun prompt(
        page: WebView,
        url: String,
        message: String,
        result: JsResult,
        initial: String? = null,
        alert: Boolean = false,
        leaving: Boolean = false,
    ): Boolean {
        val context = page.context
        if (context.desktopDialogOwner() == null) return false
        if (!page.isAttachedToWindow || !page.isShown) {
            result.cancel()
            return true
        }
        val origin = Uri.parse(url).host ?: "网页"
        val input = initial?.let { createDesktopMaterialTextField(context, "输入内容", it) }
        val dialog = AppWindowDialog(context).setTitle(origin)
            .setMessage(if (leaving) "离开此页面？未保存的修改可能会丢失。" else message)
        if (input != null) dialog.setView(input.layout)
        var settled = false
        val watch = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = dialog.cancel()
        }
        fun finish(accept: Boolean) {
            if (settled) return
            settled = true
            page.removeOnAttachStateChangeListener(watch)
            when {
                !accept -> result.cancel()
                result is JsPromptResult -> result.confirm(input?.input?.text?.toString().orEmpty())
                else -> result.confirm()
            }
        }
        dialog.setPositiveButton(if (leaving) "离开" else "确定") { _, _ -> finish(true) }
        if (!alert) dialog.setNegativeButton(if (leaving) "留下" else "取消") { _, _ -> finish(false) }
        dialog.setOnCancelListener { finish(false) }
        dialog.setOnDismissListener { finish(false) }
        page.addOnAttachStateChangeListener(watch)
        dialog.show()
        return true
    }
}
