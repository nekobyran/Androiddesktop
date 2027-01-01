package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal object HegimiBrowserTools {
    const val NAME = "browser_workspace"

    fun localRequest(args:JSONObject, roots:List<String>):JSONObject? {
        if(args.optString("action","navigate") !in setOf("navigate","new_tab","open_file"))return null
        val address=args.optString("path").ifBlank { args.optString("url") }.ifBlank { args.optString("value") }.trim()
        if(!io.github.androiddesktop.browser.BrowserLocalFiles.isLocal(address) && args.optString("action")!="open_file")return null
        val file=if(address.startsWith("file:",true)) {
            val uri=android.net.Uri.parse(address)
            require(uri.authority.isNullOrBlank() || uri.authority=="localhost") { "不支持远程文件地址" }
            uri.path.orEmpty()
        } else address
        require(file.isNotBlank() && !file.startsWith("content:",true)) { "请通过侧栏手动选择授权内容" }
        val root=roots.filter { file.startsWith("$it/") }.maxByOrNull { it.length } ?: roots.firstOrNull()
        require(root!=null) { "请先选择已授权项目目录" }
        return JSONObject().put("root",root).put("path",file).put("display",args.optString("display","sidebar"))
    }

    fun definition(): JSONObject {
        val operations = listOf("open_file","render_html","navigate","new_tab","search","tabs","select_tab","close_tab",
            "reload","back","forward","observe","type","select","scroll","click")
        fun text(label: String) = JSONObject().put("type","string").put("description",label)
        val properties = JSONObject().put("action",text("浏览器操作").put("enum", JSONArray(operations)))
            .put("url",text("网页地址，可省略 https 前缀。本地项目 HTML 用 files_open。"))
            .put("path",text("open_file 使用的项目文件路径"))
            .put("display",text("项目文件默认在 sidebar 显示，background 仅后台选取"))
            .put("html",text("render_html 要显示的完整 HTML 源码，内嵌样式和脚本，不加载外部网站"))
            .put("value",text("网址、查询内容、标签编号、表单值或滚动距离"))
            .put("selector",text("页面元素的 CSS 选择器"))
        val params = JSONObject().put("type","object").put("properties",properties)
            .put("additionalProperties",false)
        val tool = JSONObject().put("name",NAME).put("parameters",params)
            .put("description","直接操作当前对话侧栏的内置浏览器，无需窗口编号。传 url 自动打开网页，加载后用 observe 查看元素。")
        return JSONObject().put("type","function").put("function",tool)
    }

    fun invoke(id: String, args: JSONObject, sidebar: HegimiSidebar, plugins: HegimiWorkspacePlugins,
        current: () -> Boolean): String {
        val action = args.optString("action","navigate")
        val value = args.optString("url").ifBlank { args.optString("value") }
        if (!current()) return "错误，当前会话不可用"
        val opened = sidebar.invoke(id, JSONObject().put("action","create").put("kind","browser").put("reuse",true))
        if (opened.startsWith("错误")) return opened
        val result = CompletableFuture<ShellCommandResult>()
        Handler(Looper.getMainLooper()).post {
            if (result.isDone) return@post
            try {
                check(current()) { "会话已切换或操作已停止" }
                val panel = checkNotNull(plugins.ensureBrowser()) { "浏览器不可用" }
                if(action=="render_html") {
                    panel.showHtml(args.optString("html").ifBlank { value })
                    result.complete(ShellCommandResult(true,"已在当前侧栏打开 HTML 预览"))
                } else panel.agentAction(action,args.optString("selector"),value) { result.complete(it) }
            } catch (error: Exception) {
                result.complete(ShellCommandResult(false, error.message ?: "无法调用浏览器"))
            }
        }
        return try {
            val reply = result.get(12,TimeUnit.SECONDS)
            if (reply.success) reply.output else "错误，" + reply.output
        } catch (_: TimeoutException) {
            "错误，浏览器操作超时"
        } finally {
            result.cancel(false)
        }
    }
}
