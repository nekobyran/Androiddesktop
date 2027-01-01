package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject

/**
 * AI Agent 系统操作接口（需求 18/19）。
 *
 * 把 [ShellCommandBus] 的自有命令暴露成 OpenAI/Anthropic 风格的 JSON 工具清单，
 * 并提供一个统一的 [invoke] 入口：Agent 拿到 tool call 后调用这里执行并回填文本结果。
 */
object AgentToolBridge {

    internal fun browserValue(action: String, args: JSONObject): String {
        if (action != "navigate" && action != "create" && action != "new_tab") return args.optString("value")
        val url = (args.opt("url") as? String)?.trim().orEmpty()
        val value = (args.opt("value") as? String)?.trim().orEmpty()
        require(url.isEmpty() || value.isEmpty() || url == value) { "url 和 value 不能指定不同地址" }
        val input = url.ifEmpty { value }
        val address = if (input.isNotEmpty() && !input.contains("://") && !input.startsWith("/")) "https://$input" else input
        if (action == "create" && address.isEmpty()) return ""
        val uri = android.net.Uri.parse(address)
        require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) { "请提供完整的 HTTP 或 HTTPS 地址" }
        return address
    }

    data class ToolSpec(
        val name: String,
        val description: String,
        val parameters: JSONObject,
        /** 把参数转成 `neko` 命令行。 */
        val buildCommand: (JSONObject) -> String,
    )

    private fun param(props: JSONObject, required: List<String>): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", props)
        .put("required", JSONArray(required))

    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun int(desc: String) = JSONObject().put("type", "integer").put("description", desc)

    val tools: List<ToolSpec> = listOf(
        ToolSpec(
            name = "clock",
            description = "读取当前 UTC 时间、设备本地时间、时区和 Unix 毫秒时间戳，无需执行命令。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "exec_command",
            description = "仅在 ASL 已部署时启动独立命令，返回合并输出和退出码。未部署时请用 android_shell 或 terminal_run 的 command 参数。若返回 session_id，用 write_stdin 继续读取或输入。不会获得额外权限。",
            parameters = param(JSONObject()
                .put("cmd", str("要执行的命令"))
                .put("workdir", str("ASL 工作目录，默认 /root"))
                .put("shell", str("ASL 内的 shell，默认 /bin/sh"))
                .put("login", JSONObject().put("type", "boolean").put("description", "是否启动登录 shell，默认开启"))
                .put("tty", JSONObject().put("type", "boolean").put("description", "需要伪终端时启用，默认使用管道"))
                .put("yield_time_ms", int("默认等待 10000 毫秒，实际范围为 250 到 30000 毫秒").put("minimum", 0).put("maximum", 300000))
                .put("max_output_tokens", int("单次输出近似 Token 上限，默认 10000").put("minimum", 1).put("maximum", 65536)),
                listOf("cmd")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "write_stdin",
            description = "向当前对话以 tty=true 启动的进程原样写入字符，不自动添加换行。空字符串只读取新增输出，管道进程也能轮询。返回 session_id 时可继续调用。",
            parameters = param(JSONObject()
                .put("session_id", int("exec_command 返回的执行进程编号"))
                .put("chars", str("原样写入的字符，空字符串仅轮询"))
                .put("yield_time_ms", int("输入默认等待 250 毫秒，范围 250 到 30000。空轮询等待 5000 到 300000 毫秒").put("minimum", 0).put("maximum", 300000))
                .put("max_output_tokens", int("单次输出近似 Token 上限，默认 10000").put("minimum", 1).put("maximum", 65536)),
                listOf("session_id")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "delay",
            description = "延迟指定毫秒后返回，可随当前轮次取消。不会执行任何命令。",
            parameters = param(JSONObject().put("duration_ms", int("延迟毫秒数，0 至 3600000")
                .put("minimum", 0).put("maximum", HegimiWaitTools.MAX_MS)), listOf("duration_ms")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "wait",
            description = "等待指定会话当前任务结束，只查询状态，不发送消息或命令。超时不会取消目标任务。",
            parameters = param(JSONObject()
                .put("task_id", str("目标会话的 ID"))
                .put("timeout_ms", int("最多等待的毫秒数，默认 30000，0 仅查询状态")
                    .put("minimum", 0).put("maximum", HegimiWaitTools.MAX_MS)), listOf("task_id")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "office_info",
            description = "读取可访问的 DOCX、ODT 或 XLSX 文档会话信息及段落总数或工作表范围；结果为 JSON。",
            parameters = param(JSONObject().put("path", str("Android 绝对文件路径")), listOf("path")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "media_info",
            description = "读取可访问媒体文件的实际时长、视频尺寸和轨道信息；结果为 JSON。",
            parameters = param(JSONObject().put("path", str("Android 绝对文件路径")), listOf("path")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "files_list",
            description = "列出文件管理器可访问目录；绝对路径，结果为包含条目信息和 exitCode 的 JSON。",
            parameters = param(JSONObject().put("path", str("Android 绝对目录路径")), listOf("path")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "files_search",
            description = "在文件管理器可访问目录递归搜索文件名；结果数量和搜索范围遵循文件管理器限制。",
            parameters = param(JSONObject().put("path", str("Android 绝对目录路径"))
                .put("query", str("文件名关键词")), listOf("path", "query")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "files_mkdir",
            description = "在文件管理器可访问目录创建单个文件夹；不递归创建父目录，成功结果包含最终路径。",
            parameters = param(JSONObject().put("path", str("Android 绝对父目录路径"))
                .put("name", str("新文件夹名称，可含空格和 Unicode")), listOf("path", "name")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "files_copy",
            description = "复制一个普通文件到目标目录；同名自动改名，不覆盖。无线 ADB 或 Root 受限目录通道暂不支持。",
            parameters = param(JSONObject().put("source", str("Android 绝对源文件路径"))
                .put("destination", str("Android 绝对目标目录路径")), listOf("source", "destination")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "app_list",
            description = "列出本机可启动的应用（包名与标题）。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "app list" },
        ),
        ToolSpec(
            name = "app_launch",
            description = "按包名请求启动应用。后台桌面会话中仅在独立虚拟窗口启动，随后用 window_list 和 computer_action 确认窗口已就绪。",
            parameters = param(JSONObject().put("package", str("应用包名，例如 com.android.settings")), listOf("package")),
            buildCommand = { "app launch ${it.optString("package")}" },
        ),
        ToolSpec(
            name = "window_list",
            description = "列出当前桌面窗口（包含窗口 id、标题、包名、聚焦状态）；id 0 表示桌面。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "window list" },
        ),
        ToolSpec(
            name = "window_focus",
            description = "聚焦（切换到）指定窗口。",
            parameters = param(JSONObject().put("window_id", int("窗口 id")), listOf("window_id")),
            buildCommand = { "window focus ${it.optInt("window_id")}" },
        ),
        ToolSpec(
            name = "window_close",
            description = "关闭指定窗口。",
            parameters = param(JSONObject().put("window_id", int("窗口 id")), listOf("window_id")),
            buildCommand = { "window close ${it.optInt("window_id")}" },
        ),
        ToolSpec(
            name = "window_minimize",
            description = "最小化指定窗口到任务栏。",
            parameters = param(JSONObject().put("window_id", int("窗口 id")), listOf("window_id")),
            buildCommand = { "window minimize ${it.optInt("window_id")}" },
        ),
        ToolSpec(
            name = "window_maximize",
            description = "最大化或还原指定窗口。",
            parameters = param(JSONObject().put("window_id", int("窗口 id")), listOf("window_id")),
            buildCommand = { "window maximize ${it.optInt("window_id")}" },
        ),
        ToolSpec(
            name = "view_image",
            description = "查看一张可读取的本机图片，或用 attachment://编号 找回当前会话的图片附件。沿用 view_images 的权限和图片大小限制。",
            parameters = param(JSONObject().put("path", str("单张图片路径或本会话的 attachment://编号")), listOf("path")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "view_images",
            description = "查看本机实际图片，可传入最多 4 个可读取的绝对路径或当前目录相对路径；截图后需调用此工具才能看到像素。",
            parameters = param(JSONObject().put("paths", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))), listOf("paths")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "window_screenshot",
            description = "截取指定窗口并保存为 PNG。window_id=0 截取桌面；Android 应用窗口从该窗口的虚拟显示读取，内置界面只读取应用本地视图。宿主退后台时不切前台，也不回退到物理屏幕。",
            parameters = param(
                JSONObject()
                    .put("window_id", int("窗口 id；0 表示桌面"))
                    .put("path", str("保存路径，绝对路径或以应用 home 为基准的相对路径")),
                listOf("window_id", "path"),
            ),
            buildCommand = { "window screenshot ${it.optInt("window_id")} ${it.optString("path")}" },
        ),
        ToolSpec(
            name = "window_tap",
            description = "在指定窗口内容坐标系内点击 (x, y)，走虚拟显示或应用本地视图，不聚焦窗口、不向物理屏注入输入。",
            parameters = param(
                JSONObject()
                    .put("window_id", int("窗口 id"))
                    .put("x", int("窗口内 x 坐标"))
                    .put("y", int("窗口内 y 坐标")),
                listOf("window_id", "x", "y"),
            ),
            buildCommand = { "window tap ${it.optInt("window_id")} ${it.optInt("x")} ${it.optInt("y")}" },
        ),
        ToolSpec(
            name = "browser_action",
            description = "操作指定内置浏览器窗口的当前标签页：tabs、select_tab、navigate、observe、click、type、select、scroll。observe 返回页面文字与可交互元素的 CSS selector；网页脚本与跨域 iframe 受 WebView 平台限制。",
            parameters = param(JSONObject()
                .put("window_id", int("内置浏览器窗口 ID"))
                .put("action", str("tabs/select_tab/navigate/observe/click/type/select/scroll/search/new_tab/close_tab/back/forward/reload"))
                .put("selector", str("CSS 选择器，observe/scroll 可留空"))
                .put("url", str("navigate 使用的 HTTP 或 HTTPS 地址，也可用 value"))
                .put("value", str("网址、标签 ID、输入内容、选项值或滚动像素")), listOf("window_id", "action")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "computer_action",
            description = "观察或操作指定窗口：observe、text、key、tap、swipe。window_id=0 仅支持 observe 且只读桌面本地视图；托管 Android 窗口在后台使用其虚拟显示，观察返回资源与可访问树，系统节点 bounds 可配合 coordinate_space=display。内置界面只对应用本地视图操作。不会切换到宿主前台、操作物理屏或其他前台应用；无可用会话或授权时明确拒绝。",
            parameters = param(JSONObject()
                .put("window_id", int("窗口 ID；0 表示桌面，仅 observe"))
                .put("action", str("observe/text/key/tap/swipe"))
                .put("text", str("输入文字"))
                .put("key", str("Android 键名或键码"))
                .put("x", int("起点 x"))
                .put("y", int("起点 y"))
                .put("end_x", int("终点 x"))
                .put("end_y", int("终点 y"))
                .put("coordinate_space", str("content（默认，为窗口内容像素）或 display（Android 虚拟显示像素）"))
                .put("duration_ms", int("滑动时间，毫秒")), listOf("window_id", "action")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "computer_perf",
            description = "返回本机 AI 电脑操作耗时的 p50/p95/max 与样本数，覆盖 observe/text/key/tap/swipe 等；数据来自真实调用。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "computer_reset_perf",
            description = "清空电脑操作耗时统计，之后 computer_perf 只反映新的真实调用。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "android_shell",
            description = "在 Android 原生应用沙箱中执行一次 shell 命令；无 root 或 ADB 特权。",
            parameters = param(JSONObject().put("command", str("shell 命令")), listOf("command")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "adb_shell",
            description = "通过已连接的本机 ADB 执行 shell 命令；需要已完成无线调试配对并连接。",
            parameters = param(JSONObject().put("command", str("ADB shell 命令")), listOf("command")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "adb_action",
            description = "使用已授权且已连接的本机 ADB：devices、get-state、shell、push、pull。push/pull 传输单个文件；本地路径受应用存储权限限制，远端路径受 adbd shell 权限限制。不会配对或连接其他设备。",
            parameters = param(JSONObject()
                .put("action", str("devices/get-state/shell/push/pull"))
                .put("args", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "push: [本地文件, 远端路径]；pull: [远端文件, 本地路径]。每项为完整路径。"))
                .put("command", str("shell 原始命令；保留引号和管道")), listOf("action")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "ide",
            description = "操作内置 IDE 工作区。调用 args=[\"help\"] 获取完整命令及 SDK 列表；write 最后一项可含完整多行内容。",
            parameters = param(JSONObject().put("args", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))), listOf("args")),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "system",
            description = "系统操作：op 为操作名，args 每项是一个完整参数。例：{\"op\":\"open\",\"args\":[\"/path/file with spaces\",\"choose\"]}。另有 info、brightness、volume、wifi、notify。",
            parameters = param(
                JSONObject()
                    .put("op", str("系统操作名"))
                    .put("args", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))),
                listOf("op"),
            ),
            buildCommand = { "" },
        ),
        ToolSpec(
            name = "terminal_run",
            description = "在 Android 常驻 /system/bin/sh 执行 POSIX 命令，无需 ASL，保留 cd 和 export 状态。" +
                "适合多步操作（先建目录再写文件再读取）。返回命令输出与结果。",
            parameters = param(JSONObject().put("command", str("要执行的 shell 命令")), listOf("command")),
            buildCommand = { it.optString("command") },
        ),
        ToolSpec(
            name = "shell",
            description = "执行内置命令或 Android 原生命令，无需 ASL。可用 android shell pwd 等兼容写法。",
            parameters = param(JSONObject().put("command", str("要执行的 shell 命令")), listOf("command")),
            buildCommand = { it.optString("command") },
        ),
        ToolSpec(
            name = "asl_status",
            description = "查看 ASL 安装和验证状态。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asl status" },
        ),
        ToolSpec(
            name = "asl_install",
            description = "启动随应用提供的 ASL Alpine 环境安装和验证；用 asl_status 查询结果。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asl install" },
        ),
        ToolSpec(
            name = "asl_verify",
            description = "在 ASL 环境中执行验证并返回实际结果。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asl verify" },
        ),
        ToolSpec(
            name = "asl_run",
            description = "在 ASL 环境中执行命令，支持引号、管道和重定向。",
            parameters = param(JSONObject().put("command", str("ASL 内的 shell 命令")), listOf("command")),
            buildCommand = { "asl run ${it.optString("command")}" },
        ),
        ToolSpec(
            name = "linux_run",
            description = "在 Linux 容器 rootfs 中执行命令（需已安装 rootfs 且存在 proot）。",
            parameters = param(JSONObject().put("command", str("容器内命令")), listOf("command")),
            buildCommand = { "linux run ${it.optString("command")}" },
        ),
        ToolSpec(
            name = "agent_install",
            description = "按依赖顺序安装运行环境并等待真实校验：ASL → OpenCode → ASW → 可信 PCL2。" +
                "可只装部分目标；ASL/ASW 等依赖会自动补齐。安装过程中会返回真实进度与成功/失败结果。",
            parameters = param(
                JSONObject().put(
                    "targets",
                    JSONObject()
                        .put("type", "array")
                        .put("description", "目标列表，可选：asl / opencode / asw / pcl2；留空表示全部")
                        .put("items", JSONObject().put("type", "string")),
                ),
                emptyList(),
            ),
            buildCommand = {
                val arr = it.optJSONArray("targets")
                val tail = if (arr == null) "" else (0 until arr.length()).joinToString(" ") { i -> arr.optString(i) }
                "agent install $tail".trim()
            },
        ),
        ToolSpec(
            name = "agent_status",
            description = "查看 ASL / OpenCode / ASW / PCL2 的聚合安装状态（只读，不触发安装）。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "agent status" },
        ),
        ToolSpec(
            name = "agent_cancel",
            description = "取消正在进行的安装编排；未完成目标不会被标记为已安装。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "agent cancel" },
        ),
        ToolSpec(
            name = "opencode_status",
            description = "查看 OpenCode CLI 安装状态并返回 opencode --version 的真实校验结果。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "opencode status" },
        ),
        ToolSpec(
            name = "opencode_install",
            description = "在 ASL 内安装 OpenCode 官方 musl CLI（linux-arm64/x64-musl），并用 opencode --version 校验。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "opencode install" },
        ),
        ToolSpec(
            name = "opencode_verify",
            description = "执行 opencode --version，返回真实版本或失败原因。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "opencode verify" },
        ),
        ToolSpec(
            name = "asw_status",
            description = "查看 ASW Windows 兼容层状态与已安装应用。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asw status" },
        ),
        ToolSpec(
            name = "asw_install",
            description = "安装 ASW Windows 兼容层（Wine / Hangover / Proton），安装会等待真实就绪回执。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asw install" },
        ),
        ToolSpec(
            name = "asw_install_pcl2",
            description = "通过 ASW 从可信来源安装 PCL2 并创建桌面应用，返回安装与桌面回执。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asw install-pcl2" },
        ),
        ToolSpec(
            name = "open_pcl2",
            description = "启动已安装的 PCL2 窗口，返回真实窗口回执。",
            parameters = param(JSONObject(), emptyList()),
            buildCommand = { "asw open-pcl2" },
        ),
    )

    /** OpenAI tools 数组（functions 形态）。 */
    fun describeAll(): String = toOpenAiJson().toString(2)

    fun toOpenAiJson(): JSONArray {
        val arr = JSONArray()
        tools.forEach { t ->
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put("function", JSONObject()
                        .put("name", t.name)
                        .put("description", t.description)
                        .put("parameters", t.parameters)),
            )
        }
        return arr
    }

    fun findTool(name: String): ToolSpec? {
        val canonicalName = if (name == "neko_linux_run") "linux_run" else name
        return tools.firstOrNull { it.name == canonicalName }
    }

    /** 执行一个 tool call，返回回填给模型的文本。 */
    fun invoke(
        bus: ShellCommandBus,
        name: String,
        arguments: JSONObject,
        progress: ((String) -> Unit)? = null,
    ): String {
        val tool = findTool(name) ?: return "错误：未知工具 $name"
        if (AgentEngine.isImageTool(name)) return "错误：查看图片需通过已启用图片输入的模型执行"
        if (name == "clock") return HegimiWaitTools.clock()
        if (name == "delay" || name == "wait") return HegimiWaitTools.invoke(name, arguments)
        if (name == "exec_command" || name == "write_stdin") {
            return HegimiUnifiedExec.invoke(bus.linuxEnvironment(), name, arguments)
        }
        if (name in setOf("browser_action", "computer_action", "computer_perf", "computer_reset_perf", "android_shell", "adb_shell", "adb_action", "ide", "window_screenshot", "system")) {
            val result = runCatching {
                when (name) {
                    "computer_perf" -> ShellCommandResult(true, WindowAutomationMetrics.snapshot().toString())
                    "computer_reset_perf" -> {
                        WindowAutomationMetrics.reset()
                        ShellCommandResult(true, JSONObject().put("reset", true).put("message", "已清空电脑操作耗时统计").toString())
                    }
                    "browser_action" -> timed("browser") {
                        val action = arguments.optString("action")
                        bus.browserAction(arguments.optInt("window_id"), action, arguments.optString("selector"), browserValue(action, arguments))
                    }
                    "computer_action" -> timed("computer_action") {
                        bus.windowAction(arguments.optInt("window_id"), arguments.optString("action"), arguments)
                    }
                    "window_screenshot" -> timed("screenshot") {
                        bus.screenshotWindow(arguments.optInt("window_id"), arguments.optString("path"))
                    }
                    "system" -> {
                        val args = arguments.optJSONArray("args") ?: JSONArray()
                        bus.systemAction(arguments.optString("op"), (0 until args.length()).map { args.optString(it) })
                    }
                    "android_shell" -> bus.nativeShell(arguments.optString("command"))
                    "adb_shell" -> bus.adbShell(arguments.optString("command"))
                    "adb_action" -> {
                        val args = arguments.optJSONArray("args") ?: JSONArray()
                        bus.adbAction(listOf(arguments.optString("action")) + (0 until args.length()).map { args.optString(it) }, arguments.optString("command"))
                    }
                    else -> {
                        val args = arguments.optJSONArray("args") ?: JSONArray()
                        bus.ideAction((0 until args.length()).map { args.optString(it) })
                    }
                }
            }.getOrElse { return "错误：执行失败 ${it.message}" }
            return if (result.success) result.output.ifBlank { "(no output)" } else "错误(exit=${result.exitCode})：${result.output}"
        }
        if (name == "media_info") return bus.mediaInfo(arguments.optString("path")).output
        if (name == "office_info") return bus.officeInfo(arguments.optString("path")).output
        if (name == "files_list" || name == "files_search") {
            return bus.filesAction(if (name == "files_list") "list" else "search",
                arguments.optString("path"), arguments.optString("query")).output
        }
        if (name == "files_mkdir") {
            return bus.createFolder(arguments.optString("path"), arguments.optString("name")).output
        }
        if (name == "files_copy") {
            return bus.copyFile(arguments.optString("source"), arguments.optString("destination")).output
        }
        // terminal_run 走常驻会话，不经过单次执行的命令总线。
        if (name == "terminal_run") {
            val command = arguments.optString("command")
            if (command.isBlank()) return "错误：command 不能为空"
            return AgentTerminal.run(command)
        }
        // ASL 安装：这里阻塞等待共享安装任务的真实 verify 结果，避免“已开始安装”被当成成功。
        if (name == "asl_install") {
            val env = bus.linuxEnvironment()
            val finished = env.setupState.result
            if (env.isInstalled() && finished?.success == true) {
                return finished.output.ifBlank { "ASL 已安装并通过验证。" }
            }
            env.startBundledSetup()
            val result = runCatching { env.awaitSetupResult(15L * 60_000, { false }, { progress?.invoke(it) }) }
                .getOrElse { return "错误：ASL 安装等待失败 ${it.message}" }
                ?: return "错误：ASL 安装任务未启动。"
            return if (result.success) result.output.ifBlank { "ASL 验证成功。" }
            else "错误(exit=${result.exitCode})：${result.output}"
        }
        // 安装编排需要边执行边回传进度，且要拿到真实结果，单独走 bus 的阻塞入口。
        if (name == "agent_install") {
            val arr = arguments.optJSONArray("targets")
            val targets = when {
                arr != null && arr.length() > 0 -> (0 until arr.length()).map { i -> arr.optString(i) }
                arguments.optString("targets").isNotBlank() ->
                    arguments.optString("targets").split(Regex("[,\\s]+")).filter { it.isNotBlank() }
                else -> AgentRuntimeSetup.ALL_TARGETS
            }
            val result = runCatching { bus.runAgentInstall(targets) { progress?.invoke(it) } }
                .getOrElse { return "错误：安装编排失败 ${it.message}" }
            return if (result.success) result.output.ifBlank { "安装完成" }
            else "错误(exit=${result.exitCode})：${result.output}"
        }
        val command = runCatching { tool.buildCommand(arguments) }.getOrElse { return "错误：工具参数无效 ${it.message}" }
        val result = runCatching {
            if (name == "window_tap") timed("tap") { bus.execute(command) { } }
            else bus.execute(command) { }
        }.getOrElse { return "错误：执行失败 ${it.message}" }
        return if (result.success) result.output.ifBlank { "(no output)" }
        else "错误(exit=${result.exitCode})：${result.output}"
    }

    private inline fun timed(operation: String, block: () -> ShellCommandResult): ShellCommandResult {
        val started = System.nanoTime()
        return try {
            block()
        } finally {
            WindowAutomationMetrics.record(operation, (System.nanoTime() - started) / 1_000_000.0)
        }
    }
}
