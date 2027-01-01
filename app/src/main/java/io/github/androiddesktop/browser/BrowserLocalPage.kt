package io.github.androiddesktop.browser

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

/** Per-document HTTPS origin, with no app bridge, file scheme or remote subrequests.
 * See Android Developers, Load in-app content in WebView (WebViewAssetLoader pattern).
 */
internal object BrowserLocalPage {
    private val types=mapOf(
        "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css",
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
        "webp" to "image/webp", "svg" to "image/svg+xml", "gif" to "image/gif",
        "avif" to "image/avif", "ico" to "image/x-icon", "woff" to "font/woff",
        "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
        "json" to "application/json", "wasm" to "application/wasm",
    )
    private val headers=mapOf(
        "Content-Security-Policy" to "default-src 'none'; script-src 'self' 'unsafe-inline'; " +
            "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; " +
            "connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
        "Cache-Control" to "no-store",
        "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "no-referrer",
    )

    fun matches(title:String,mime:String="") =
        title.substringAfterLast('.', "").lowercase() in setOf("html","htm","xhtml") ||
            mime in setOf("text/html","application/xhtml+xml")

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context:Context,source:BrowserLocalFiles.Source?,html:String?,external:(String)->Unit):WebView {
        val host = "local-" + UUID.randomUUID() + ".invalid"
        val url = "https://$host/" + Uri.encode(source?.title ?: "index.html")
        val base = if (source?.uri?.scheme=="file") source.uri.path?.let { File(it).parentFile } else null
        return WebView(context).apply {
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.javaScriptEnabled=true
            settings.setSupportMultipleWindows(false)
            settings.builtInZoomControls=true
            settings.displayZoomControls=false
            settings.useWideViewPort=true
            settings.loadWithOverviewMode=true
            webViewClient=object:WebViewClient() {
                override fun shouldOverrideUrlLoading(view:WebView, request:WebResourceRequest):Boolean {
                    val uri=request.url
                    if(uri.buildUpon().fragment(null).build().toString()==url)return false
                    if(request.hasGesture() && request.isForMainFrame && uri.host!=host &&
                        uri.scheme in setOf("http","https")) external(uri.toString())
                    return true
                }

                private fun missing(text:String="资源不可用")=WebResourceResponse("text/plain","UTF-8",
                    404,"Not Found",headers,ByteArrayInputStream(text.toByteArray()))

                override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse {
                    val uri=request.url
                    if (request.method!="GET" || uri.scheme!="https" || uri.authority!=host) return missing()
                    return try {
                        if(request.isForMainFrame && uri.encodedPath==Uri.parse(url).encodedPath)
                            return WebResourceResponse("text/html","UTF-8",200,"OK",headers,source?.openStream() ?: ByteArrayInputStream(checkNotNull(html).toByteArray()))
                        val dir=base ?: return missing()
                        val path=uri.path?.removePrefix("/") ?: return missing()
                        val candidate=File(dir,path).canonicalFile
                        if(!candidate.startsWith(dir) || candidate.absolutePath!=File(dir,path).absolutePath) return missing()
                        val mime=types[candidate.extension.lowercase()] ?: return missing()
                        val asset=BrowserLocalFiles.resolve(context,candidate.path) ?: return missing()
                        if(asset.uri.path!=candidate.path) return missing()
                        WebResourceResponse(mime,null,200,"OK",headers,asset.openStream())
                    } catch (error:Exception) {
                        missing(if(request.isForMainFrame) error.message ?: "文件打开失败" else "资源读取失败")
                    }
                }
            }
            loadUrl(url)
        }
    }
}
