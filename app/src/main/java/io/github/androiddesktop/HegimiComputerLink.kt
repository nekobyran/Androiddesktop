package io.github.androiddesktop

import android.graphics.Bitmap
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Uses the paired client's existing window stream. No shell server or stored credentials. */
internal class HegimiComputerLink {
    companion object {
        const val NAME = "computer_link"
        private val keys = mapOf("enter" to 66, "tab" to 61, "escape" to 111, "backspace" to 67,
            "up" to 19, "down" to 20, "left" to 21, "right" to 22, "space" to 62)
        private val terminal = Regex("powershell|pwsh|cmd(?:\\.exe)?|terminal|终端|命令提示符|bash|zsh|konsole|xterm", RegexOption.IGNORE_CASE)

        fun definition(): JSONObject {
            fun field(type: String) = JSONObject().put("type", type)
            val fields = JSONObject().put("action", field("string").put("enum",
                JSONArray(listOf("list","screenshot","click","scroll","type","key","command"))))
                .put("window_id",field("string")).put("x",field("integer")).put("y",field("integer"))
                .put("delta",field("integer")).put("text",field("string")).put("command",field("string"))
                .put("key",field("string").put("enum",JSONArray(keys.keys)))
            val params = field("object").put("properties",fields).put("required",JSONArray(listOf("action")))
                .put("additionalProperties",false)
            val description = "通过跨平台联接操作电脑主动共享的窗口。先 list，再指定 window_id。screenshot 后用 view_images 查看附件，坐标按原始像素。scroll 的 delta 正值向上。type 输入英文键盘字符。command 仅向已聚焦的共享终端键入单行并回车，不能直接获取退出码，需截图检查结果，不得自动重发。"
            return field("function").put("function",JSONObject().put("name",NAME)
                .put("description",description).put("parameters",params))
        }
    }

    private val images = LinkedHashMap<String, AgentEngine.ImageView>()
    fun image(id: String) = images[id]

    fun invoke(args: JSONObject, approve: (JSONObject) -> Boolean): String {
        try {
            val action = args.getString("action")
            if (action == "list") {
                if (!approve(JSONObject().put("操作","列出已共享的电脑窗口标题和尺寸"))) return AgentEngine.DENIED
                val windows = RemoteHostWindows.list()
                if (windows.isEmpty()) return "未收到电脑窗口，请在跨平台联接中配对并共享目标窗口或终端。"
                return JSONArray(windows.map { JSONObject().put("window_id",it.id).put("title",it.title)
                    .put("width",it.width).put("height",it.height) }).toString()
            }
            val id = args.getString("window_id")
            val link = RemoteHostWindows.session(id) ?: return "电脑窗口已断开，请重新列出窗口。"
            val window = link.window
            val request = JSONObject().put("共享窗口",window.title).put("编号",id).put("操作",action)
            if (action == "screenshot") {
                request.put("用途","截取此窗口，当前会话可将图片发送给模型")
                if (!approve(request)) return AgentEngine.DENIED
                val frame = link.capture()
                val bytes = ByteArrayOutputStream()
                check(frame.compress(Bitmap.CompressFormat.JPEG,90,bytes)) { "截图编码失败" }
                val ref = UUID.randomUUID().toString()
                if (images.size >= 3) images.remove(images.keys.first())
                images[ref] = AgentEngine.ImageView(window.title,bytes.toByteArray())
                return "电脑窗口截图 ${frame.width} × ${frame.height}，用 view_images 查看 attachment://$ref"
            }
            val events = when (action) {
                "click","scroll" -> {
                    val x = args.getInt("x")
                    val y = args.getInt("y")
                    require(x in 0 until window.width && y in 0 until window.height) { "坐标超出窗口" }
                    request.put("x",x).put("y",y).put("提示","请确保电脑窗口未被遮挡，鼠标将移动到指定位置")
                    if (action == "click") listOf("pointer|0|$x|$y|1|1|0","pointer|1|$x|$y|0|1|0")
                    else {
                        val delta = args.getInt("delta")
                        require(delta in -20..20 && delta != 0) { "滚动量应为正负 1 到 20" }
                        request.put("滚动",delta)
                        listOf("scroll|$x|$y|0|$delta|0|0")
                    }
                }
                "key","command","type" -> {
                    request.put("确认前请检查","按键发往电脑当前焦点。请保持目标窗口聚焦、使用美式英文键盘并关闭大写锁定，命令需在空白提示符输入。")
                    if (action == "key") {
                        val key = args.getString("key")
                        request.put("按键",key)
                        stroke(keys[key] ?: error("不支持此按键"))
                    } else {
                        val run = action == "command"
                        if (run) require(terminal.containsMatchIn(window.title)) { "请共享命令提示符或终端窗口" }
                        val value = args.getString(if (run) "command" else "text")
                        require(value.length in 1..240 && value.all { it in ' '..'~' }) { "仅支持 1 到 240 个单行英文键盘字符" }
                        request.put(if (run) "执行命令" else "输入文本",value)
                        value.flatMap(::character) + if (run) stroke(KeyEvent.KEYCODE_ENTER) else emptyList()
                    }
                }
                else -> error("不支持此电脑操作")
            }
            if (!approve(request)) return AgentEngine.DENIED
            check(link.window.width == window.width && link.window.height == window.height) { "窗口尺寸已变化，请重新截图" }
            link.sendBatch(events)
            return "电脑客户端已取走输入事件，请截图确认结果，勿重复发送。"
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            return "电脑联接失败，${e.message}。请先检查共享窗口状态，不要自动重发命令。"
        }
    }

    private fun stroke(code: Int) = listOf("keyboard|0|$code|0|0","keyboard|1|$code|0|0")

    private fun character(c: Char): List<String> {
        val plain = "0123456789abcdefghijklmnopqrstuvwxyz ,.`-=[]\\;'/"
        val shifted = ")!@#$%^&*(ABCDEFGHIJKLMNOPQRSTUVWXYZ <>~_+{}|:\"?"
        val codes = (7..16) + (29..54) + listOf(62,55,56,68,69,70,71,72,73,74,75,76)
        val index = plain.indexOf(c)
        if (index >= 0) return stroke(codes[index])
        return listOf("keyboard|0|59|0|0") + stroke(codes[shifted.indexOf(c)]) + "keyboard|1|59|0|0"
    }
}
