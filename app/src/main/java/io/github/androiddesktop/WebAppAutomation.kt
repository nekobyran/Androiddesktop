package io.github.androiddesktop

import android.webkit.WebView
import org.json.JSONObject
import org.json.JSONTokener

/** One document's selection, valid until the owning page changes. */
internal class WebPageSelection(
    val view: WebView,
    val isCurrent: () -> Boolean,
) {
    fun read(done: (String?) -> Unit) {
        if (!isCurrent()) return done(null)
        val script = """(function(){
            const e=document.activeElement;
            if(e && (e.localName==='input' || e.localName==='textarea')) return '';
            return String(window.getSelection() || '').slice(0,12000);
        })()""".trimIndent()
        view.evaluateJavascript(script) { raw ->
            if (!isCurrent()) return@evaluateJavascript done(null)
            val value = try { JSONTokener(raw ?: "null").nextValue() as? String } catch (_: org.json.JSONException) { null }
            done(value)
        }
    }
}

/** Operations are evaluated only in the content WebView bound by the window host. */
internal class WebAppAutomation(
    private val webView: WebView,
    private val windowId: Int,
    private val isCurrent: (String) -> Boolean,
) {
    fun execute(instanceId: String, action: String, args: JSONObject, done: (JSONObject) -> Unit) {
        fun failure(message: String) = JSONObject().put("ok", false).put("action", action).put("windowId", windowId).put("error", message)
        if (!isCurrent(instanceId)) return done(failure("Web 窗口已关闭或来源已改变"))
        if (webView.url.isNullOrBlank() || webView.url == "about:blank") return done(failure("网页尚未加载"))
        if (action == "reload") {
            webView.reload()
            return done(JSONObject().put("ok", true).put("action", action).put("windowId", windowId)
                .put("title", webView.title.orEmpty()).put("url", webView.url.orEmpty()).put("message", "已开始刷新"))
        }
        val selector = JSONObject.quote(args.optString("selector"))
        val value = JSONObject.quote(args.optString("value"))
        val x = args.optDouble("x", 0.0).takeIf { it.isFinite() } ?: 0.0
        val y = args.optDouble("y", args.optDouble("value", 600.0)).takeIf { it.isFinite() } ?: 600.0
        val operation = when (action) {
            "observe" -> """
                const root=selector ? document.querySelector(selector) : document.body;
                if(!root) throw Error('未找到目标');
                const visible=e=>{const r=e.getBoundingClientRect(),s=getComputedStyle(e);return r.width>0&&r.height>0&&s.visibility!=='hidden'&&s.display!=='none'};
                const path=e=>{if(e.id)return '#'+CSS.escape(e.id);const p=[];while(e&&e.nodeType===1&&e!==document.documentElement){let n=e.localName;if(e.parentElement)n+=':nth-child('+(Array.prototype.indexOf.call(e.parentElement.children,e)+1)+')';p.unshift(n);e=e.parentElement}return p.join(' > ')};
                const elements=Array.from(root.querySelectorAll('a,button,input,textarea,select,[role],h1,h2,h3')).filter(e=>e.type!=='password'&&visible(e)).slice(0,200).map(e=>({selector:path(e),tag:e.localName,role:e.getAttribute('role'),text:(e.innerText||e.getAttribute('aria-label')||e.getAttribute('placeholder')||'').trim().slice(0,300)}));
                return {title:document.title,url:location.href,text:(root.matches('input,textarea')||!visible(root)?'':(root.innerText||'')).slice(0,12000),elements};
            """.trimIndent()
            "click" -> "const e=document.querySelector(selector);if(!e)throw Error('未找到目标');e.scrollIntoView({block:'center'});e.click();return {clicked:true};"
            "type" -> """const e=document.querySelector(selector);if(!e)throw Error('未找到目标');
                if(e.type && e.type.toLowerCase()==='password') throw Error('不能操作密码字段');
                e.focus();if(e.isContentEditable){e.textContent=value;e.dispatchEvent(new Event('input',{bubbles:true}));return {typed:true};}
                const p=e instanceof HTMLTextAreaElement?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
                const d=Object.getOwnPropertyDescriptor(p,'value');if(!d||!d.set)throw Error('目标不是文本输入框');
                d.set.call(e,value);e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return {typed:true};""".trimIndent()
            "scroll" -> """const e=selector?document.querySelector(selector):null;if(selector&&!e)throw Error('未找到目标');
                const target=e||window;target.scrollBy({left:$x,top:$y,behavior:'instant'});
                return {x:e?e.scrollLeft:window.scrollX,y:e?e.scrollTop:window.scrollY};""".trimIndent()
            else -> return done(failure("不支持的网页操作：$action"))
        }
        val script = "(function(){try{const selector=$selector,value=$value;return (function(){$operation})();}catch(e){return {error:String(e.message||e)};}})()"
        webView.evaluateJavascript(script) { raw ->
            if (!isCurrent(instanceId)) return@evaluateJavascript done(failure("Web 窗口已关闭或来源已改变"))
            val result = try { JSONObject(raw ?: "null") } catch (_: org.json.JSONException) { return@evaluateJavascript done(failure("网页未返回有效结果")) }
            if (result.has("error")) return@evaluateJavascript done(failure(result.optString("error")))
            result.put("ok", true).put("action", action).put("windowId", windowId)
            if (!result.has("title")) result.put("title", webView.title.orEmpty())
            if (!result.has("url")) result.put("url", webView.url.orEmpty())
            done(result)
        }
    }
}
