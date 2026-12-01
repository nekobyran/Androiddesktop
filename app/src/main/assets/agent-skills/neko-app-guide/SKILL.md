---
name: neko-app-guide
title: hegimi 应用导览
description: 介绍 hegimi 的真实能力、工具边界与运行依赖。
---

# hegimi 应用导览

hegimi 运行在 Android 桌面环境，内置窗口管理、终端、ASL Linux 环境与 ASW Windows 兼容层。
应用操作：`app_list` 列出可启动应用，`app_launch` 按包名启动；`window_list` 枚举窗口及其 id。
截图与点击：`window_screenshot(window_id, path)` 保存 PNG，观察后用 `window_tap(window_id, x, y)` 在窗口坐标系内点击。
窗口控制：`window_focus`、`window_close`、`window_minimize`、`window_maximize`。
终端：`terminal_run` 保持 cd/export 会话状态；`shell` 每次新进程，适合单条命令。
ASL：`asl_install` / `asl_verify` / `asl_status` 管理 Linux 环境，`asl_run` 在其中执行命令。
容器：已安装 rootfs 且存在 proot 时，`linux_run` 在 Linux 容器执行命令。
OpenCode：`opencode_install` / `opencode_verify` / `opencode_status` 管理官方 CLI，依赖 ASL 与网络。
ASW 与 PCL2：`asw_status` 查看兼容层状态，`asw_install` 安装 Windows 兼容层，`asw_install_pcl2` 安装启动器，`open_pcl2` 打开真实窗口。
PCL2 是 .NET Framework 4.8 的 Windows 应用，必须经 ASW（Wine / Hangover / Proton）运行，不能当作 Android 原生应用启动。
批量安装与状态：`agent_install` 按依赖顺序安装，`agent_status` 查看聚合状态，`agent_cancel` 取消未完成编排；自然语言“安装 OpenCode、Linux、ASW 并创建 PCL2 应用”会识别为聚合安装，安装后“打开 PCL2”/“查看环境状态”分别走 `open_pcl2`/`agent_status`。
系统：`system` 支持 info、brightness、volume、wifi、notify 等操作。

## 文件、媒体与办公

- 用 `files_list` 查看目录，用 `files_search` 按名称查找。`files_mkdir` 的 `path` 是父目录，`name` 是一级子目录名。`files_copy` 接收 `source` 文件路径与 `destination` 目标目录路径，成功返回实际路径；同名自动改名。无线 ADB 或 Root 受限目录通道不支持复制。超时时先检查目标目录。
- 用 `media_info` 查看媒体时长、画面尺寸和轨道信息。用 `office_info` 查看 DOCX、ODT 的段落总数或 XLSX 的工作表和使用范围。
- 这些工具接收 Android 绝对路径。目录工具沿用文件管理器的授权。媒体和办公接口要求文件可直接读取。直接调用时使用 `/tool 工具名 {JSON 参数}`。

## HTML 工作台与插件

hegimi 工作台由内置 HTML（assets/neko-agent）承载，侧栏可打开插件管理、工具清单、技能和独立面板。
插件支持从文件安装单个 JSON，或根目录含 `manifest.json`、可选 `panel.html` / `main.js` 的 ZIP；也支持 HTTPS 链接下载，并可在“创建插件”中直接粘贴 JSON 示例。
清单核心字段：`id`（小写字母/数字/hyphen）、`name`、`version`、`description`、`theme`、`html`、`script`、`tools`。`script` 内用 `neko.registerTool("count", ({ text }) => ...)` 注册本地工具，对外名为 `plugin_<id>_<tool>`；`theme` 提供工作台配色，`html` 渲染独立面板。
示例插件 id 为 `text-stats`、工具为 `count`，创建后在本地直接发送 `/tool plugin_text_stats_count {"text":"NEKO"}` 即可执行，无需模型。
用户请你编写插件时，用 `agent_plugin_install` 提交完整 `package`，再验证对应面板、主题或工具。需要搜索的插件在清单声明 `webSearch: true`，处理函数通过 `neko.registerTool("search", ({query}, context) => context.searchWeb(query))` 注册。用返回的窗口 ID 等待浏览器载入后执行 `browser_action observe`，以读取到的页面内容为准。

## 离线支持范围

- 离线模式只执行确定性入口：打开应用、窗口聚焦/关闭/最小化/最大化、截图、点击、打开 PCL2、查看环境状态，以及纯安装请求。
- 纯安装请求会直接走真实安装编排；只有工具返回验证通过才能说安装成功。
- 任意自然语言技能需要在线模型；离线时只展示技能正文，不宣称已按自然语言执行。

## 边界与依赖

- 截图、点击依赖桌面窗口服务；无窗口或权限不足时会返回真实错误，不要假设成功。
- ASL、OpenCode、ASW 需要先安装并等待真实就绪回执；安装依赖网络和可用存储。
- 只使用工具列表中的能力，不虚构结果，不读取或暴露 API Key 等凭据。
