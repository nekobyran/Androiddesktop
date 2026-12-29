# Hegimi 的模型和工作区

## 连接与选择

触屏点开选择器时会先显示模型列表。点搜索框才会唤起键盘。通过快捷键打开时，焦点直接进入搜索框。

1. 点击输入框右下角的模型名称，选择「连接供应商」。OpenAI 提供「登录 ChatGPT」「导入 Codex」和 API 密钥。使用其他地址时，选择「兼容接口」下的「添加连接」。云服务使用各自的 API 密钥。Ollama 本机连接只访问此设备的回环地址，不发送密钥。
2. 在「模型管理」按名称、模型 ID 或供应商搜索。每个开关只作用于这一家供应商。列表处于筛选状态时，「全部启用」和「全部停用」只修改可见结果。
3. 点击「使用」或回到输入框右下角选择。键盘用户可以输入关键字，用上下方向键移动，按 Enter 确认或 Esc 关闭。「模型偏好」按供应商和模型保存图片输入、上下文上限和兼容服务的流式回复开关。
4. 断开连接、停用当前模型或停用插件后，不会改用其他服务。选定的模型与实际请求不一致时，宿主保留草稿，等待重新确认。

兼容服务预设包括 OpenAI、Anthropic Claude、DeepSeek、OpenCode、Kimi、智谱 GLM、硅基流动、Mistral AI、OpenRouter、Google Gemini、Groq 和 Ollama 本机。Claude 使用 Chat Completions 兼容接口，不包含 Claude 网站账号登录。自定义供应商可以添加多条连接。地址接受 HTTPS 服务根路径、版本路径或完整的 `/chat/completions` 地址。本机回环服务可以用 HTTP。更换地址需重新填写密钥。没有模型目录的服务可以手动填写模型 ID。

OpenAI 只有一个插件开关。停用会取消授权请求并停止该插件下的账号和 API 密钥调用。升级时若原 ChatGPT 或 OpenAI 任一插件已停用，合并后的插件保持停用，需要手动开启。自定义兼容服务使用单独的连接和密钥，不会收到账号凭据。

从 Codex 导入时请使用自己的 auth.json。先向 Codex 验证当前访问凭据，通过后由设备加密保存。不会复制或刷新桌面端的刷新令牌。访问凭据到期后，在 Codex 更新登录再重新导入。用「模型管理」分别决定哪些账号模型和 API 模型显示在输入框。两个连接提供相同模型时，选择器显示各自的连接方式。

ChatGPT 目录只显示当前授权账号可见的项。兼容服务使用 Chat Completions，目录明确标为非对话或仅支持其他协议的项目不进入选择器。实际可调用的模型由账号权限和服务支持的请求格式决定。预设不包含任何凭据。

兼容服务默认边生成边显示，也接受一次返回的完整 JSON。只有服务明确拒绝某个可选参数时才会去掉该参数重试。流式连接意外中断时不自动重发，临时文字不会进入历史，也不会执行尚未收齐的工具调用。部分服务没有返回用量，界面会标明无法获取。

「插件管理」按工作区、模型供应商、已安装插件和内置工具分组。搜索名称或服务地址即可打开对应的连接表单、管理该供应商的模型或启停插件。停用保留连接，断开才清除密钥。

## 工作区

按 Ctrl+K 或点击输入框左下角的加号打开快捷操作。输入 `/models` 选模型，`/connect` 连接供应商，`/goal 描述` 打开目标草稿。还可以用 `/browser`、`/files`、`/notes`、`/windows`、`/references` 和 `/journal` 打开对应面板。同名的用户模板优先，原有 `/plan` 提示词模板保持可用。

| 插件 | 使用方式 | 保存范围 |
| --- | --- | --- |
| 侧栏浏览器 | 在真实浏览器标签页中打开网页，点击「引用网页」把标题、地址及选区放进草稿。选取网页后才允许 Agent 使用该页面的操作接口 | 绑定到当前会话和原来的页面实例 |
| 文件预览 | 在文件选择器打开文本、代码、图片或 PDF。文本可以选区引用，PDF 可以逐页翻阅 | 宿主保存文件引用，预览不自动上传 |
| 批注 | 标记网页截图、窗口、图片或 PDF 的位置，或给文本片段添加批注。从批注列表可以定位、编辑和引用 | 记录所属会话、原始来源、页码或行号。只有主动发送的内容才进入模型请求 |
| 目标与计划 | 保存目标、添加或排序步骤、标记当前工作。点击输入框上方的进度可回到计划 | 每个会话独立保存。模型只能更新步骤，不能修改用户目标。版本冲突时保留草稿 |
| 工具权限 | 点击对话标题旁的「执行」切换工具范围。任务运行时先停止，再切换 | 记录在当前会话，创建分支和子代理时继承 |
| 窗口核验 | 用 `/windows` 查看窗口编号、应用、焦点、尺寸与状态，点击刷新获取新快照 | 最近一次手动快照只留在当前面板内，不截屏 |
| 会话资料 | 在 `/references` 粘贴文字，或在文件预览选中文字后点击「加入资料」。核对内容后点「允许本会话检索」 | 设备密钥加密保存，每个会话最多 12 份，每份最多 24000 字。分支与子代理不会获得原资料库的读取权限 |
| 执行记录 | 用 `/journal` 筛选工具与异常，展开查看原始结果。「整理交接」放入可编辑草稿，不自动发送 | 读取现有会话消息，不另存一套工具日志 |
| 回复排版 | 渲染列表、表格、引用和代码块。可复制代码、复制完整原文或将列表添加到计划草稿 | 不执行回复中的 HTML，不自动请求远程图片。只有点击保存才会替换会话计划 |

在插件管理中可以分别停用这些功能。浏览器登录的 ChatGPT 计划纯文本请求不开放设备工具。Codex 文件连接和兼容服务可以在文字对话中调用工具。允许使用工具的请求可通过 `update_plan` 同步进度。

## 工具权限与资料

「仅对话」不允许模型使用工具。「只读」最多提供应用列表、桌面窗口列表、窗口核验与本会话资料的查询工具，不开放终端、文件系统、网页点击、插件管理和第三方工具。「执行」使用已启用的工具。模型请求和手动 `/tool` 都受限制。停用权限插件不会自动把原有的受限会话切回执行模式。要修改限制请先重新启用插件。

权限只限制工具。你主动发送的消息、图片和已有对话上下文仍会交给所选模型。允许检索后，模型可按需请求资料标题、命中段落或原文。移除资料不会撤回此前已发送的片段，也不会改写已有记录。请勿把登录文件或密钥加入资料。

窗口核验工具 `desktop_observe` 返回当前窗口、匹配编号和等待耗时。以启动新浏览器为例，先按包名查询已有编号。启动后按同一包名等待 visible，并用 exclude_ids 排除旧编号。随后按新编号等待 maximized、minimized 或 focused。只有 matched 为 true 才表示目标条件成立。等待上限为 10 秒。已显示表示应用窗口已显示，不代表未被其他窗口遮挡。缺少窗口时不能仅凭最小化操作的受理回执判定成功。

资料工具 `reference_list`、`reference_search`、`reference_read` 只接收本会话内的资料编号或关键词。行号从 1 开始。搜索同时匹配多个空格分隔的词，最多显示 16 条结果。原文按行读取，单次最多 80 行、5000 个字符，超长行可继续读取。

窗口状态等待与结构化观察参考 [Playwright MCP](https://github.com/microsoft/playwright-mcp)。工具过滤与执行记录参考 [OpenAI Agents SDK](https://github.com/openai/openai-agents-python)。这里复用已有 Android 窗口数据、插件工具和会话消息，不安装额外浏览器或代理进程。

## 插件作者

Hegimi 的 JSON 和 ZIP 插件可以声明一个兼容服务，不需要运行脚本。下面的字段示例只描述协议，不包含授权信息。

```json
{
  "id": "my-provider",
  "name": "团队服务",
  "version": "1.0.0",
  "provider": {
    "protocol": "openai-compatible",
    "endpoint": "https://example.org/v1",
    "models": ["team/chat"]
  }
}
```

清单仅接受 HTTPS，不能声明密钥、请求头、用户名、密码、查询参数或登录方式。插件启用后由用户连接。安装、替换、回滚沿用已有插件流程。宿主只向界面提供目录、启用状态和显示用信息，外部插件脚本拿不到连接密钥或 ChatGPT 授权。

## 设计参考

键盘避让使用已有文件选择器的窗口重叠计算，按 Hegimi 自己的窗口高度调整。旧版 WebView 不会自动为输入法缩小可视区域，宿主处理后不再向子视图重复分发键盘遮挡。见 [Chromium 的 WebView 窗口边距说明](https://chromium.googlesource.com/chromium/src.git/+/d562e23d1a31b69bd8b4099b2abd0ba42628db9b/android_webview/docs/insets.md) 和 [Android 软键盘布局指南](https://developer.android.com/develop/ui/views/layout/sw-keyboard)。

流式适配参考 [OpenAI 的 Chat 接口](https://developers.openai.com/api/reference/resources/chat)、[OpenAI Java 的分段合并方式](https://github.com/openai/openai-java/blob/main/openai-java-core/src/main/kotlin/com/openai/helpers/ChatCompletionAccumulator.kt) 和 [Vercel AI SDK 的兼容协议适配](https://github.com/vercel/ai/blob/main/packages/openai-compatible/src/chat/openai-compatible-chat-language-model.ts)。两个网络插件共用 Android 的事件读取逻辑。工具参数按调用序号收齐后才交给执行器。

Markdown 使用 [pulldown-cmark](https://github.com/pulldown-cmark/pulldown-cmark) 解析。宿主把事件交给界面，用确定的元素类型和纯文本节点显示，不加载远端脚本。MIT 许可随应用打包在 `licenses/pulldown-cmark` 与 `licenses/unicase`。

供应商连接、搜索分组和可见性分别参考 OpenCode 的 [连接流程](https://github.com/anomalyco/opencode/blob/v1.4.0/packages/app/src/components/dialog-connect-provider.tsx)、[选择器](https://github.com/anomalyco/opencode/blob/v1.4.0/packages/app/src/components/dialog-select-model.tsx) 和 [模型设置](https://github.com/anomalyco/opencode/blob/v1.4.0/packages/app/src/components/settings-models.tsx)。计划更新参考其 [待办工具](https://github.com/anomalyco/opencode/blob/dev/packages/core/src/tool/plugin/todo.ts)。交互在 Hegimi 现有界面中实现，不引入 OpenCode 客户端运行时或 npm 插件代码。

账号请求遵循 [OpenAI 的账号目录和推理协议](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)。服务地址参考 [OpenCode Console](https://opencode.ai/docs/console/models/)、[OpenAI](https://developers.openai.com/api/reference/resources/models/methods/list)、[Claude 兼容接口](https://platform.claude.com/docs/en/cli-sdks-libraries/libraries/openai-sdk) 和[模型目录](https://platform.claude.com/docs/en/api/models/list)、[智谱](https://docs.bigmodel.cn/cn/guide/develop/openai/introduction)、[Ollama](https://docs.ollama.com/api/openai-compatibility)、[DeepSeek](https://api-docs.deepseek.com/)、[Kimi](https://platform.kimi.com/docs/api/chat)、[硅基流动](https://docs.siliconflow.cn/docs/userguide/quickstart)、[Mistral AI](https://docs.mistral.ai/api/endpoint/chat)、[OpenRouter](https://openrouter.ai/docs/api-reference/overview)、[Gemini](https://ai.google.dev/gemini-api/docs/openai) 和 [Groq](https://console.groq.com/docs/openai)。
