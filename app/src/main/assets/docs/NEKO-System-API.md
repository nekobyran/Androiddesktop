# NEKO 系统 API

NEKO 终端和 hegimi 共用桌面命令总线。终端适合交互操作和脚本，Agent 工具接受 JSON 参数。设置中的「API 文档」可以获取这份文档的最新版本。

## 应用和文件

```sh
neko app list
neko app launch io.github.androiddesktop.internal.browser
neko app launch io.github.androiddesktop.internal.ide
neko system open '/sdcard/Download/示例文档.docx' choose
```

`neko app list` 返回系统应用和 NEKO 内置应用的包名、名称及运行状态。内置应用示例包括 `internal.files` 文件、`internal.browser` 浏览器、`internal.office` 文档、`internal.spreadsheet` 表格、`internal.terminal` 终端、`internal.nekoagent` Agent 和 `internal.ide` IDE。包名前缀是 `io.github.androiddesktop.`。`system open` 将可访问的绝对文件路径交给文件打开服务，`choose` 显示应用选择器。Agent 等价工具为 `app_list`、`app_launch` 和 `system`。

文件和目录操作由文件管理器处理：

```sh
neko files list '/storage/emulated/0/Download'
neko files search '/storage/emulated/0/Download' 'report 2026'
neko files mkdir '/storage/emulated/0/Download' 'report 2026'
neko files copy '/storage/emulated/0/Download/example.txt' '/storage/emulated/0/Documents'
```

路径须为 Android 绝对路径。带空格的路径、名称或关键词用引号包围。`list` 和 `search` 的结果包含 `ok`、`exitCode`、`path`、`parentPath` 和 `entries` 等字段。搜索还返回 `searchedNodes`。`entries` 中每项包含名称、路径、是否目录、大小、修改时间、隐藏和只读状态。

`mkdir` 的第二个参数是一个合法叶名称，只创建一级文件夹，不递归创建父目录。成功结果为 `ok`、`exitCode` 和 `path`（最终文件夹）。接口沿用文件管理器的名称校验和 Android/data 授权通道。共享存储未获授权时返回权限拒绝。接口不提供删除、移动或权限提升。

`copy` 只复制普通文件，目标参数是已有目录；同名时自动追加序号，成功返回实际路径。直接访问路径与 Shizuku 受限目录沿用文件管理器授权；涉及无线 ADB 或 Root 受限目录通道时返回不支持。同一共享存储路径需要现有全部文件访问权限。复制超时表示结果未知，操作可能仍在进行，应先检查目标目录。

失败 JSON 包含 `ok`、`exitCode` 和 `error`。退出码 2 表示参数错误。退出码 13 表示权限拒绝。退出码 124 表示超时。其他失败为 1。终端内置命令显示失败码，不设置交互 shell 的 `$?`。Agent 使用 `files_list`、`files_search`、`files_mkdir` 或 `files_copy`；复制参数为 `{"source":"绝对源文件路径","destination":"绝对目标目录路径"}`。

## 媒体信息

```sh
neko media info '/storage/emulated/0/Movies/example.mp4'
```

hegimi 使用 `media_info`，参数例如 `{"path":"/storage/emulated/0/Movies/example.mp4"}`。路径必须是文件管理器可直接读取的 Android 绝对文件路径，位于共享存储、应用文档或 ASW C 盘范围。命令不通过 Shizuku 或 shell 授权通道暂存 Android/data 文件，不增加存储权限。

成功时返回 JSON：`ok`、`exitCode`、`path`、`mimeType`、`durationMs`、`trackCount`、`hasAudio`、`hasVideo`、`videoWidth`、`videoHeight` 和 `videoRotation`。时长单位为毫秒，视频尺寸为编码尺寸，旋转单位为度。`tracks` 是平台提取的轨道数组，每项包含 `index`、`mimeType`、`durationUs`、`width`、`height`、`sampleRate`、`channelCount`、`language`；轨道时长单位为微秒，采样率单位为 Hz。平台未提供的字段为 `null`；音视频标记仅在平台报告存在时为 `true`，`null` 不表示不存在。轨道读取失败时 `tracks` 为 `null`，`tracksError` 给出原因；其余元数据仍会返回。

路径无效、文件不可访问或平台无法解析时返回 `ok: false`、`exitCode` 和 `error`。退出码 2 表示参数错误，13 表示权限拒绝，124 表示文件解析超时，其余失败为 1。支持的格式和字段取决于设备的 Android 媒体实现，不按扩展名推断。接口只读取信息，不控制播放。

## Office 文档信息

```sh
neko office info '/storage/emulated/0/Documents/example.xlsx'
```

hegimi 使用 `office_info`，参数例如 `{"path":"/storage/emulated/0/Documents/example.xlsx"}`。路径和授权规则与 `media_info` 相同：必须是文件管理器可直接读取的 Android 绝对文件路径，位于共享存储、应用文档或 ASW C 盘范围；不通过 Shizuku 或 shell 暂存受限目录，不增加存储权限。

成功返回 `ok`、`exitCode`、`path`、`name`、`size`（字节）、`modifiedAt`（Unix 毫秒）、`format`、`kind`、`paragraphCount`、`sheetCount` 和 `sheets`。当前原生会话支持 DOCX、ODT 和 XLSX；按扩展名选择解析器，成功打开后 `format` 为原生会话返回的格式。DOCX、ODT 返回实际段落总数，工作表字段为 `null`；XLSX 返回工作表数及名称、`usedRange`（包含 `start`、`end`，空表为 `null`），段落数为 `null`。接口只读，不返回正文、不编辑或保存文件。

失败返回 `ok: false`、`exitCode` 和 `error`：参数错误为 2，权限拒绝为 13，文件解析或格式失败为 1，路径解析超时为 124。

## 窗口和桌面

| Agent 工具 | 参数与用途 |
|---|---|
| `window_list` | 列出当前窗口、ID、标题、应用包名、聚焦状态和边界 |
| `window_focus`、`window_minimize`、`window_maximize`、`window_close` | `window_id`，操作已有窗口。最大化支持切换还原 |
| `window_screenshot` | `window_id`、`path`，保存 PNG。最小化或冻结的托管 Android 窗口在显示会话仍可用时可临时抓取目标显示器画面。其他窗口可使用保留的画面 |
| `computer_action` | `window_id`、`action`，支持 `observe`、`tap`、`swipe`、`key`、`text`。观察桌面时使用 `window_id: 0`。托管 Android 窗口可返回显示资源计数和系统可访问树 |

```json
{"window_id": 5, "action": "tap", "x": 160, "y": 240}
```

手势默认为窗口内容像素，原点是窗口内容区左上角。托管 Android 应用的可访问节点 `bounds` 使用虚拟显示器坐标，直接使用这些坐标时设置 `coordinate_space` 为 `display`。滑动增加 `end_x`、`end_y`，可以指定 `duration_ms`。`key` 接受 Android 键名或数字键码，`text` 接受字符串。`observe` 返回焦点、最小化、冻结状态及可用的资源计数，`accessibility.available` 表示系统是否提供节点。会话已关闭、Android 拒绝访问或应用保护内容时，工具会返回相应的不可用状态。

## 内置浏览器

`browser_action` 接受内置浏览器窗口的 `window_id`。`tabs` 返回标签列表，`select_tab` 使用 `value` 传标签 ID，`navigate` 使用 `value` 传 HTTP 或 HTTPS 地址。`observe` 返回当前页面的文字和可交互元素，`click`、`type`、`select` 使用 `selector` 定位 CSS 元素，`scroll` 通过 `value` 指定滚动量。跨域 iframe 遵循 WebView 的同源限制。

```json
{"window_id": 3, "action": "type", "selector": "input[name=q]", "value": "NEKO desktop"}
```

## Android、ADB、ASL 和开发环境

| 入口 | 作用 |
|---|---|
| `neko android shell getprop ro.product.model` 或 `android_shell` | 以 NEKO 的 Android 应用身份执行系统命令 |
| `neko adb shell id` 或 `adb_shell` | 使用已配对、已连接的本机无线 ADB shell。配对和连接从 NEKO 授权窗口完成 |
| `neko adb devices`、`neko adb get-state` 或 `adb_action` | 查询当前本机无线 ADB 连接 |
| `neko adb push <本地文件> <远端路径>`、`neko adb pull <远端文件> <本地路径>` | 使用 ADB sync 流传输单个文件。对包含空格的路径加引号 |
| `neko asl install`、`neko asl verify`、`neko asl run '<命令>'` | 安装、核验和使用 Alpine 开发环境 |
| `neko agent install asl opencode asw pcl2` | 按依赖顺序部署 Linux、OpenCode、ASW 和 PCL2 |
| `neko ide help`、`neko ide sdk list` | 查看 IDE 工作区和当前 SDK 命令，真实工具链取决于设备架构和已安装组件 |

```sh
neko ide create hello web
neko ide tree hello
neko ide run hello 'pwd && ls -la'
```

Agent 使用 `ide` 的 `args` 字符串数组。写文件时最后一个参数可以包含完整多行文本。IDE 工程在已安装的 ASL 与 ASW Ubuntu 中使用 `/asw/ide-workspace`。APK 安装由 Android 安装器确认，悬浮窗、无障碍及特权能力由目标应用和设备各自授权。

```sh
neko ide sdk doctor
neko ide create demo android
neko ide build demo android
neko ide create webdemo flutter
neko ide build webdemo flutter-web
```

Android 和 Flutter 构建使用 ASW Ubuntu。Android SDK 下载与许可确认分开执行，按 `neko ide help` 中的当前命令完成组件安装。Agent 调用文件传输使用 `adb_action`，例如 `{"action":"push","args":["/sdcard/Download/source.txt","/data/local/tmp/destination.txt"]}`。

## 扩展与发现

在 Agent「工具」查看当前可调用的工具与参数。在「技能」查看官方技能和创建自己的技能。在「插件」启停、更新和恢复版本。在「MCP」添加 Streamable HTTP URL 并连接，连接成功后发现的工具出现在当前 Agent 工具集合。具有认证的 MCP 服务器可以在界面填写 Bearer 令牌。模型调用时请使用界面返回的实际工具名和参数定义。

在线模型可调用 `agent_plugin_install` 编写并安装插件。`theme` 的颜色字段使用平铺结构。`tools` 每项使用包含 `name`、`description` 和 `parameters` 的对象。声明 `webSearch: true` 的插件可在工具处理函数内调用 `context.searchWeb(query)`，在内置浏览器的新标签打开搜索。工具返回窗口 ID 和查询 URL，页面载入后可使用 `browser_action observe` 读取内容。
