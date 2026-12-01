# NEKO 终端与 hegimi（需求 18 / 19）

## 一、终端应用（TerminalPanel）

- 独立窗口提供字符网格、ANSI 颜色、备用屏和键盘输入。用 ↑/↓ 浏览历史，输入 `neko help` 查看命令，按 Ctrl+C 中断，输入 `clear` 清屏。
- 在设置页调整终端背景不透明度、字号和透明背景。设置写入 `DesktopCustomization`。
  `transparentBackground` 打开时，窗口底板与内容层一起按不透明度透出桌面壁纸（模拟透明）。

## 二、Shell 能力（TerminalSession）

- 交互终端通过 PTY 运行常驻 shell。安装 Linux 容器后，新开的终端直接进入 Alpine。当前目录和环境变量由 shell 保留。
- 全屏程序接收原始按键，窗口尺寸同步给 PTY。设备分配 PTY 失败时，终端会提示并使用管道输入。
- `runOnce(command, timeout)` 用于带超时的一次性命令。

### Android 权限边界（重要）

| 能力 | 普通应用 | 说明 |
| --- | --- | --- |
| 应用私有目录读写 | ✅ | `filesDir` / `cacheDir` |
| `/sdcard` 读写 | ⚠️ | 需存储权限，Android 11+ 受分区存储限制 |
| 其他应用私有目录 | ❌ | 沙箱隔离 |
| `/system` 写入、`mount`、`chroot` | ❌ | 需 root |
| PTY 与 Alpine `apk` | ✅ | PTY 由 NEKO 创建，`apk` 在 Alpine 容器内运行 |

## 三、自有命令（ShellCommandBus）

```
neko help
neko app list
neko app launch <package>
neko files list <absolute-directory-path>
neko files search <absolute-directory-path> <query>
neko files mkdir <absolute-parent-path> <name>
neko files copy <absolute-source-file> <absolute-target-directory>
neko media info <absolute-file-path>
neko office info <absolute-file-path>
neko window list
neko window focus <id>
neko window close <id>
neko window minimize <id>
neko window maximize <id>          # 最大化 / 还原
neko window screenshot <id> <path>
neko window tap <id> <x> <y>
neko system <op> [args...]        # info/brightness/volume/wifi/notify
neko linux status|install|run|verify
neko tool list
```

其余输入交给当前 shell 执行。

### 文件管理

终端支持 `neko files list`、`neko files search`、`neko files mkdir` 和 `neko files copy`。hegimi 分别调用 `/tool files_list`、`/tool files_search`、`/tool files_mkdir` 和 `/tool files_copy`。

路径必须是 Android 绝对路径。含空格的路径、名称或关键词使用引号。`files_mkdir` 的 `path` 是父目录，`name` 是一个合法叶名称。名称可含空格和 Unicode。接口沿用文件管理器的名称校验和 Android/data 授权通道。共享存储未获授权时返回权限拒绝。

`files_copy` 接收 `source` 源文件和 `destination` 已有目标目录，支持直接访问和 Shizuku 的普通文件；同名自动追加序号，不覆盖。涉及无线 ADB 或 Root 受限目录通道时返回不支持。超时表示结果未知，操作可能仍在进行，应先检查目标目录。接口只创建一级文件夹，不递归创建父目录，也不提供删除、移动或权限提升。成功 JSON 包含 `ok`、`exitCode` 和 `path`（实际文件或文件夹路径）。失败 JSON 包含 `ok`、`exitCode` 和 `error`。退出码 2 表示参数错误。退出码 13 表示权限拒绝。退出码 124 表示超时。其他失败为 1。

### 媒体信息

终端执行 `neko media info '/storage/emulated/0/Movies/example.mp4'`；hegimi 可调用 `/tool media_info {"path":"/storage/emulated/0/Movies/example.mp4"}`。两者共用文件管理器的桌面引用解析和 Android 平台媒体读取器，路径必须是绝对文件路径，且位于文件管理器可直接读取的共享存储、应用文档或 ASW C 盘范围。不可访问、目录、无法识别或解析失败时返回 `ok: false`、`exitCode` 和 `error`；不会新增受限目录授权。

成功 JSON 中 `durationMs` 为毫秒，`videoWidth`、`videoHeight` 和 `videoRotation` 为平台返回的编码尺寸及角度，`trackCount` 是元数据中的轨道数。`tracks` 是平台提取到的轨道数组，含 `index`、`mimeType`、`durationUs`（微秒）、`width`、`height`、`sampleRate`、`channelCount` 和 `language`；读取轨道失败时为 `null`，原因见 `tracksError`。字段不可用时为 `null`；`hasAudio` 和 `hasVideo` 仅在平台报告存在时为 `true`，`null` 不代表不存在。实际支持格式与字段取决于设备 Android 媒体实现，不由扩展名判断。该接口只读取信息，不控制播放。

### Office 文档信息

终端执行 `neko office info '/storage/emulated/0/Documents/example.xlsx'`，hegimi 调用 `/tool office_info {"path":"/storage/emulated/0/Documents/example.xlsx"}`。路径和授权规则与 `media_info` 相同。原生 Office 会话按扩展名选择 DOCX、ODT 或 XLSX 解析器；成功结果返回该会话的 `format`、文件大小和修改时间，以及文档的 `paragraphCount` 或工作簿的 `sheetCount` 和工作表名称、`usedRange`（空表为 `null`）。不适用的字段为 `null`。此接口只读，失败返回 `ok: false`、`exitCode` 和 `error`。

### Android IDE

从项目首页选择模板并填写名称。Kotlin 和 Android 模板还可设置包名。进入编辑器后，可以用文件树、搜索和标签切换文件，也可以打开构建面板、终端以及带当前项目资料的 hegimi 草稿。

终端可用 `ide create <工程> <web|java|kotlin|android|flutter|empty>` 新建工程。hegimi 的 `ide` 工具接收相同命令的参数数组，例如 `{"args":["install-web","我的应用"]}`。

- 普通 Web 工程可直接用 `ide web <工程>` 预览，用 `ide install-web <工程>` 安装到应用市场并打开。Flutter Web 先执行 `ide build <工程> flutter-web`，预览和安装会读取完整的 `build/web` 产物。[Flutter Web 部署文档](https://docs.flutter.dev/deployment/web)
- `ide sdk install ubuntu-android` 会先准备 IDE 与 ASW 共享的 Ubuntu 基础环境，再下载 Android 工具。阅读并同意授权条款后，可用 `ide sdk accept-licenses` 接受 SDK 许可，再执行 `ide sdk install ubuntu-platform`。安装 Flutter 使用 `ide sdk install ubuntu-flutter`，工具就绪情况可用 `ide sdk doctor` 查看。[Android sdkmanager](https://developer.android.com/tools/sdkmanager)

## 四、Linux 容器环境（LinuxEnvironment）

- 容器根目录为 `filesDir/linux/rootfs`，容器内的 `/root` 对应 `filesDir/linux/home`。
- 安装：`neko linux install` 默认展开随包 Alpine rootfs（`assets/linux/<abi>/alpine.tar`）；
  也可 `neko linux install <rootfs.tar.gz>` 导入自定义归档，后台解压并生成 `bootstrap.sh`。
- 运行：`neko linux run <cmd>`，经 proot 进入 rootfs（`-0 -r rootfs -b /dev -b /proc -b /sys -w /root`）。
- 验证：`neko linux verify`，在 rootfs 内执行 `uname -a` 并返回 `neko-linux-ok`。
- proot 与 loader 随包提供：`jniLibs/<abi>/libproot.so`、`libprootloader.so`
  （Android 10+ 不允许执行应用私有目录里的 ELF，因此必须走 nativeLibraryDir）。
- **边界**：普通应用无 `mount`/`chroot` 权限；proot 缺失时 verify 明确失败，不伪造成功。

### 在 Alpine x86_64 安装 OpenCode

打开 hegimi，点击「安装 Linux」。面板显示安装进度，并在容器内运行验证。显示 `neko-linux-ok` 后，新开一个 NEKO 终端进入 Alpine。也可以在终端用 `linux install` 和 `linux verify` 完成同一流程。容器能访问软件仓库和 GitHub 时，可执行以下命令。

```sh
apk add --no-cache libstdc++
mkdir -p "$HOME/.local/bin"
wget -O /tmp/opencode.tar.gz \
  https://github.com/anomalyco/opencode/releases/download/v1.19.5/opencode-linux-x64-baseline-musl.tar.gz
tar -xzf /tmp/opencode.tar.gz -C "$HOME/.local/bin" opencode
"$HOME/.local/bin/opencode" --version
TMPDIR=/tmp "$HOME/.local/bin/opencode" "$PWD"
```

MuMu Android 15 x86_64 实测使用同一归档和 Alpine 3.20 签名依赖包。打开 TUI 后，可用 `/help` 查看帮助、用 Tab 切换代理、用 `/exit` 返回 shell。联网模型可在 TUI 中通过 `/connect` 配置。[OpenCode v1.19.5 发布页](https://github.com/anomalyco/opencode/releases/tag/v1.19.5) · [OpenCode TUI 手册](https://opencode.ai/v1/docs/tui/)

## 五、hegimi

- 使用工作台左侧的新聊天、搜索和历史会话管理任务。窄窗口点顶部的「聊天」打开会话抽屉。灰色工具记录可展开查看参数和结果，Agent 的文字汇报直接显示在对话中。
- ARM64 与 x86-64 可在右侧「ASL Linux」一键安装或验证 APK 随附的 Alpine 和 PRoot。在聊天中也可输入「安装 ASL Linux、OpenCode 和 ASW，并创建 PCL2 桌面应用」。OpenCode 安装按设备架构选官方 musl 包，并执行 `opencode --version`。新开 NEKO 终端后可以直接运行 `opencode`。安装器参考 [OpenCode 官方脚本](https://github.com/anomalyco/opencode/blob/dev/install)。
- PCL2 从原作者仓库获取正式版 ZIP，直链下载失败时改用同一文件的 GitHub Contents API。Agent 校验 EXE 后将其放进 ASW 共用的 Wine 前缀，并登记桌面入口。[PCL 原作者仓库](https://github.com/Meloong-Git/PCL) · [GitHub Contents API](https://docs.github.com/en/rest/repos/contents#get-repository-content)
- 从「技能库」读取官方应用导览和窗口操作指南，或创建、编辑、选用自己的技能。选用状态随会话保存。在线模型会收到该技能的使用说明。
- 在「模型设置」填写兼容 Chat Completions 的 API 地址、模型和密钥。密钥保存在 Android 应用私有配置里。显式 `/tool` 调用可安装运行环境、按包名打开应用、管理窗口、截图和调用插件工具。
- 从「模型设置」进入「Agent 人格与子代理」，创建或编辑 `agent.md` 和 `subagent.md`。输入框左下角可切换当前主代理角色，选项随会话保存并应用于下一轮在线请求。在会话菜单或工作区的「子代理」页选择新建子代理，可指定角色、标题和首个任务。
- 点对话标题旁的「工作区」可查看会话打开的网页、应用及后台命令。点击对象可查看最新预览或工具输出，网页和应用可从右栏聚焦原窗口。选择「添加批注」，点图中的位置并保存，可把对象信息、位置与批注一起发送给 Agent。切到「子代理」可查看该对话的子代理状态、消息和工具输出。
- Agent 可用 `view_images` 查看本地图片。也可输入 `/tool view_images {"paths":["screenshots/window_1.png"]}`。使用支持图片输入的在线模型时，模型收到图片并响应后，会话中显示「查看了 N 张图片」，展开后点缩略图可放大查看。[Chat Completions 图片输入](https://platform.openai.com/docs/guides/images-vision)
- 打开「工具」查看内置与插件工具的实际名称和参数。Kotlin 工具桥的 `AgentToolBridge.describeAll()` 输出内置工具的 JSON Schema，`AgentToolBridge.invoke(bus, name, args)` 执行并返回工具结果。

## 六、Agent 插件

在「插件管理」选择「从文件安装」「从链接安装」或「创建插件」。可交付单个 UTF-8 JSON，也可将根目录中的 `manifest.json`、可选的 `panel.html` 和 `main.js` 打包成 ZIP。已安装插件可停用、启用或卸载。再次安装相同 `id` 会更新内容并沿用启用状态。

启用在线模型后，可以在对话里请 hegimi 编写、安装和试用插件。安装工具 `agent_plugin_install` 接收完整清单作为 `package` 参数。

下面的 JSON 可直接粘贴到「创建插件」。启用后，侧栏会出现面板入口，工作台会应用配色，工具列表会出现 `plugin_text_stats_count`。

```json
{
  "id": "text-stats",
  "name": "文字统计",
  "version": "1.0.0",
  "description": "统计文本字符数",
  "theme": { "accent": "#559994", "bubble": "#245b58" },
  "html": "<p>文字统计</p>",
  "script": "neko.registerTool('count', ({text}) => ({characters: Array.from(text).length}));",
  "tools": [{
    "name": "count",
    "description": "统计字符数",
    "parameters": { "type": "object", "properties": { "text": { "type": "string" } }, "required": ["text"] }
  }]
}
```

- `theme` 可以覆盖 `rail`、`sidebar`、`surface`、`panel`、`composer`、`text`、`muted`、`accent`、`accentText`、`bubble` 和 `border`，值使用十六进制颜色。
- `html` 和 `script` 在插件独立的网页框架里运行。插件可在自己的面板内使用 HTML 和 CSS。面板可在右侧打开，也可以展开填满工作区。用 `neko.registerTool(name, handler)` 注册同步或异步工具。处理函数接收本次调用的参数和上下文，返回字符串或可序列化的结果。
- 工具名以 `plugin_` 开头，接插件 `id`（连字符转为下划线）、下划线和工具名。模型可直接调用。在聊天中输入 `/tool plugin_text_stats_count {"text":"NEKO"}` 可显式调用，结果为 `{"characters":4}`。
- 清单声明 `"webSearch": true` 后，工具可通过 `neko.registerTool("search", ({query}, context) => context.searchWeb(query))` 调用内置浏览器。宿主使用浏览器当前的搜索引擎打开新标签，返回 `{windowId, url}`。搜索页面载入后可用 `browser_action` 的 `observe` 操作读取结果。

界面和工具分开贡献的设计参考 [DeepSeek Harness 扩展示例](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/cookbook/extension-cookbook.md)。插件使用 NEKO 的 JSON／ZIP 清单和浏览器 JavaScript API。
