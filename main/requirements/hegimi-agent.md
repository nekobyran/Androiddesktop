# Hegimi 的模型和工作区

## 1.0.0 会话和输入栏

会话列表按项目显示。当前会话使用透明背景、流光描边和渐变标题，沿用本地 CodexMax 的 `runtime/nahida-overrides.css`。关闭动画后保留静态轮廓。只有会话运行时显示旋转彩环。

桌面左侧历史图标切换会话列表，手机点聊天标题打开列表。移除侧栏插件区、筛选条、欢迎区快捷按钮、图片按钮和标题栏上的工具权限、侧栏按钮及分隔线。工作区和设置仍然能打开，原有工具授权规则保持不变。

模型未声明思考档位时隐藏档位条和对应设置。模型不再支持已保存的档位时，后续请求使用服务默认值。

### 管理项目

点击「项目」右侧的加号，输入名称，可从手机上添加一个或多个源文件夹。创建后自动打开项目的第一个会话。名称和文件夹可在项目右侧的「项目设置」修改。文件夹只提供路径上下文，权限仍由文件管理器和工具授权控制。点击文件夹行展开或收起，使用右侧的编辑图标新建对话。桌面悬停会话或用键盘聚焦时显示图钉和归档按钮，手机点选会话后可用。置顶按项目生效，归档保留历史，可从「已归档」恢复。

### 窗口和设置

左下角齿轮进入独立设置页。窄窗口先显示分类，点进详情后可逐级返回。导航和控件参照 Androiddesktop 的 DesktopNavList 和 PreferenceRow。首次运行使用 CodexMax 的内置梦境主题原图和高斯模糊。外观页可关闭模糊、改用桌面的液态玻璃或选择手机图片。更改仅影响 hegimi，恢复默认值会恢复内置图和高斯模糊。

原侧栏的技能入口与「设置 → 技能」使用同一份目录。技能列表支持搜索、启停、查看详情和试用。试用填入草稿，不自动发送。关闭的技能不再默认加载，也不会出现在助手可读目录中。内置技能不可卸载。

输入框加号菜单分为添加与插件两组。Ctrl+U 可选择文件或目录，把路径添加到草稿。允许图片输入时可选择图片或绘制草图。上下文圆环在模型名称左侧，悬停、点击或聚焦时显示用量。

右侧栏支持多个标签页、查找会话内文件、打开网页和进入工具。终端入口只打开相应工具，不执行命令。

切换会话只更新当前 ID，旧正文渐隐时同时请求下一个会话，收到即淡入。批注页按手机网页内容更新事件同步。网页端模拟窗口背景，原生文件选择器仍在手机上操作。

## 0.9.9 OpenCode Go、思考档位与后台窗口

### OpenCode Go 订阅

在「设置 → 供应商」选择「OpenCode Go · 订阅」。如果之前已将 Go 密钥保存到「OpenCode · 按量计费」，点击该连接旁的「用此密钥连接 Go」。宿主只在两条内置 OpenCode 连接间复用你指定的密钥，不把密钥送给界面。等目录加载完，从输入框的模型选择器选 **Go 连接下的模型**。原来的计费连接与模型选择不会被静默替换。

每个对话发送稳定的 `x-opencode-session` 标识。Go 请求使用 [官方订阅接口](https://opencode.ai/docs/console/go/) 的 OpenAI 兼容地址 `https://opencode.ai/inference/go/openai/v1`。按量计费仍用 `https://opencode.ai/inference/openai/v1`。模型 ID 可填写带有相应供应商前缀的名称。HTTP 402 时检查当前连接、工作区订阅、额度和模型权限，不会自动改用付费余额接口。只读目录能确认模型与参数，不能证明某个账号还有额度。

输入栏直接显示模型目录提供的思考档位。点击、拖动、滚轮或左右方向键切换，Home 和 End 选择两端。按 Ctrl+Shift+E 聚焦档位条。在「模型偏好」可恢复服务默认。没有声明默认值时不预选档位。窄窗口将档位条放在模型按钮上方。交互和动效取自本地 CodexMax 的 `runtime/control-center.js` 与 `runtime/control-panel.js`，按 Android WebView 的可用宽度布局。

### 操作提示与取消

Agent 操作可见窗口时，蓝光沿目标边缘显示，顶部胶囊显示「hegimi 操作中」。操作桌面或全屏窗口时沿桌面边缘提示。点击「取消」中断对应会话本轮，未派发的动作不执行，已发送给应用的操作不能撤销。后台窗口不会被带到前台，可在会话里停止。

带坐标的操作将内容或虚拟显示坐标映射到桌面，用 [AndroidX SpringAnimation](https://github.com/androidx/androidx/tree/androidx-main/dynamicanimation) 显示欠阻尼鼠标与衰减拖影。无坐标的窗口管理操作指向目标中心。鼠标只提供视觉提示，不向物理屏幕注入点击。关闭系统动效时直接显示目标位置。

### 不占用前台的窗口

在「窗口核验」选择后台操作，编辑输入框中的命令并发送。也可直接告诉 Agent 在后台操作，不要打开前台窗口。新插件「后台窗口」按会话管理，停用插件、删除会话或关闭 Agent 面板时释放对应窗口。

- `window_background_browser` 使用内置浏览器工厂，创建的内容不显示、不接收前台焦点。每个会话独立使用一个浏览器，可创建、导航、读取网页、点击、输入、滚动、查询标签或关闭。浏览器沿用应用的 WebView 数据目录，不是无痕环境。
- `window_background_create` 以包名启动外部应用，要求 Android 14 及以上、已授权的 CORE、未锁屏以及系统支持独立显示焦点。失败不会改为前台启动。用返回的 `display_id` 查看界面、点击或关闭，对应 `window_background_observe`、`window_background_tap` 和 `window_background_close`。
- `window_background_list` 列出本会话的后台应用和浏览器状态。后台显示编号与前台窗口编号分开。计划和只读模式只允许查询列表，操作仍受工具权限控制。

## 0.9.6 使用指南

点击对话左侧的设置按钮，或按 `Ctrl+,`。在工具权限中选择计划、执行、只读或仅对话，在输入框右下角选择已启用的模型。按 `Ctrl+K` 打开操作列表。输入 `/` 筛选操作和命令模板，输入 `@` 切换技能。用上下方向键选择，回车或 Tab 确认，Esc 收起。

| 功能 | 入口和实际行为 |
| --- | --- |
| 计划与执行 | 在「目标与计划」保存目标。点「请 Agent 制订计划」切到计划模式并填写草稿。允许查询和 `update_plan`，不开放外部修改。查看计划后点击「转入执行」切换模式，确认草稿后再发送 |
| 思考档位 | 在模型旁选择档位。服务默认不发送档位参数。仅显示当前模型声明的档位。Chat Completions 发送 `reasoning_effort`，Responses 发送 `reasoning.effort`。设置不展示模型内部推理 |
| 模型偏好 | 上下文长度、预留 Token、历史轮数、工具轮数、流式回复和图片输入按连接与模型保存。上下文是本地历史预算，不能增加模型实际容量。长度至少 1024，默认自动。预留默认四分之一，历史按完整轮次保留。工具轮数 1–32，默认 12 |
| 上下文精简 | 只对发出的历史副本做本地截取，不修改原文，不额外调用模型。自动模式以历史文本 UTF-8 字节数估算用量，达到可用预算的 80% 时，对较早的长消息保留首尾。未提供上限时使用 128000 的估算基数。可按会话切换为始终精简或不精简 |
| 工具权限 | 按分类或单项设置允许、每次询问或拒绝。单项优先，规则不能突破模式与插件开关。每次询问只允许本次调用。两分钟内没有确认、取消或拒绝均不执行 |
| 工具列表 | 默认列出已注册的工具。可按名称、说明或分类搜索，也可只看当前可用的工具。停用插件仍能看到它声明的工具。Hegimi 启动时自动重连已保存的 MCP 服务器。连接失败时保留上次获取的工具名称，不能调用。恢复服务后点击「检查」重新连接。换址或删除服务器会清除旧目录 |
| 技能与主代理 | 初始使用 Androiddesktop 桌面助手。主会话选择和停用技能都会保留到新会话。分支和子代理继承源会话的技能，主代理选择也记作新会话默认值。技能并不授予工具权限 |
| 桌面能力 | 「Androiddesktop → 检查窗口」或 `/windows` 可查看服务、授权与窗口。查询复用现有可信连接，不申请权限、不启动配对。工具 `desktop_permissions` 返回检查状态，`desktop_observe` 核实窗口变化 |
| 输入、显示和快捷键 | 自选发送方式、输入建议、工具展开方式、跟随消息、完成提示、主题、强调色、文字大小、阅读宽度、间距、代码字体和动效。可重绑常用操作，退格清空绑定 |
| 已有工作区 | 支持工作区文件、批注、浏览器、会话分支、摘录、子代理、技能、命令模板、模型供应商、插件管理和 MCP 连接。新聊天不继承资料授权 |

交互参考 [OpenCode](https://github.com/anomalyco/opencode) 的 [Agent](https://opencode.ai/docs/agents/)、[模型变体](https://opencode.ai/docs/models/)、[工具权限](https://opencode.ai/docs/permissions/)、[命令](https://opencode.ai/docs/commands/)、[上下文管理](https://opencode.ai/docs/compaction/) 和 [设置](https://opencode.ai/docs/config/)。推理参数见 [OpenAI 文档](https://developers.openai.com/api/docs/guides/reasoning/)。沿用已有插件、WebView 和原生工具，无需启动 OpenCode 服务。此版本不导入 OpenCode 配置文件，不包含代码仓库的语言服务器或 Git 工作树管理。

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

按 `Ctrl+K` 或点击输入框左下角的加号打开快捷操作。输入 `/models` 选模型，`/connect` 连接供应商，`/effort` 调整思考档位，`/context` 编辑模型偏好，`/permissions` 设置工具权限。用 `/goal 描述` 打开目标草稿。单独选择 `/plan` 会切到计划模式，输入 `/plan 目标内容` 仍使用原来的提示词模板。自定义模板与普通导航重名时，斜杠命令优先使用模板。选择模板只填入草稿，不自动发送。

用 `/browser`、`/files`、`/notes`、`/windows`、`/references` 和 `/journal` 打开相应面板。目标和计划面板中的「转入执行」会填写待发送的草稿。可先编辑再发给模型。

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

「仅对话」不允许模型使用工具。「只读」仅提供应用列表、桌面窗口与授权查询、窗口核验和本会话资料查询。「计划」在只读基础上允许更新计划步骤。「执行」使用已启用且获准的工具。模型请求和手动 `/tool` 都受限制。停用权限插件仍会保留限制，需要询问的工具暂停使用。要修改限制请先重新启用插件。

窗口授权面板区分通道偏好、已保存的 Root 授权记录、ADB 连接、Shizuku 服务与授权、CORE 协议响应。CORE 就绪要以通过认证且协议匹配的响应为准。只有 Shizuku 在线时才判断其权限。查询失败的字段列在 `unknownFields` 中，不能当作已经拒绝。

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

## 手机联机批注

开发时在已授权手机的独立调试包打开 hegimi。用 ADB 把该调试进程的 WebView 调试接口转发到本机 19099 端口。通过安装了 aiohttp 的 Python 运行 `command/longterm/HegimiReview.py`，在 Codex 内置浏览器打开 [本机批注页](http://127.0.0.1:39199/)。调试包重启后需要重新绑定进程，页面会自动重连。

预览页使用手机上当前会话的网页元素和工作区的样式，按浏览器宽度布局。设置和权限弹窗按层级显示，模型菜单以网页上的模型按钮为定位依据。点击和输入会作用于手机。只在无私人数据的测试会话使用，勿输入凭据。页面不代理 Android 原生窗口、文件选择、密码框或插件子页面。结束时停止预览服务并撤销该端口转发。正式包不包含预览服务。

## 会话标签与能力设置

- 右侧栏按当前聊天展示后台应用、无窗口浏览器、终端和文件。后台预览读取该会话所属的独立显示器或隐藏浏览器，切出标签后停止刷新。关闭预览标签不结束后台应用。终端命令放入草稿，经用户发送后仍走工具权限检查。
- 聊天区使用清晰壁纸。左右侧栏使用透明高斯效果，分隔线按 DreamSkin 的 320 像素渐变每 4 秒循环。减少动效时静止。右侧设置项连续排列，用细线分隔。
- 能力页统一列出技能、插件、MCP 和工具。技能保留侧栏入口。个性化页直接编辑 AGENTS.md，已归档的聊天在设置中查找和恢复。
- 上下文默认 524288 个标记。以模型上限和手动选择约束实际容量，扣除显式预留后在 95% 触发自动精简。只向模型重复发送最近两轮内的图片，每次连同新图最多四张。保留会话文件及消息，提供最近 32 个附件的编号，view_images 仅允许找回当前会话的附件。参考 [OpenCode 历史精简](https://github.com/anomalyco/opencode/blob/dev/packages/core/src/session/compaction.ts) 和 [图片缓存插件](https://github.com/Sugamsss/opencode-prune-images) 的思路。
- 额度按输入框当前连接展示。ChatGPT 使用账户响应中的限额窗口，[OpenCode Go](https://opencode.ai/docs/console/go/) 和 [DeepSeek](https://api-docs.deepseek.com/api/get-user-balance/) 等使用各自的官方接口。仅在授权与连接匹配时发起查询，无法获取时不推测余额。

## 插件和运行环境

### 后台和恢复

常规设置的后台运行默认开启。仅在有活动对话时运行前台服务，最后一轮结束即停止。通知支持停止全部请求。关闭后台开关不会取消当前对话。系统强制停止、撤销权限或销毁窗口时，不能保证原线程继续执行。

恢复上次未完成的对话默认关闭。开启后重新打开工作台时，匹配最近一个未完成主会话的供应商、账号与模型，使用已保存的对话记录及工具返回状态继续。手动停止的任务不恢复。恢复不会重新执行命令历史、还原终端进程或替用户回答问题。

兼容接口和 ChatGPT 的可重试请求在首次失败后最多再试 5 次。等待依次为 1、2、4、8、16 秒，服务要求更长等待时按服务要求执行。收到正文增量后、账号授权失败、取消或工具执行失败时不自动重发。Codex CLI 仅在启动对话前重试可判定的连接失败，后续请求由 CLI 管理。

### 自有应用

桌面设置插件从现有分类及搜索索引列出设置项。直接读写的常用字段复用桌面配置存储和宿主通知。其他控件从当前已打开的设置页获取，编号仅在当前工具轮次有效。只读状态、设备授权、配对及未提供程序接口的独立弹窗不按普通开关处理。

在项目的文件夹选择器中打开内置 IDE 工程列表，选择具体工程后保存。授权目录仅限该工程。IDE 工具支持打开、读取、写入和构建，并按会话返回最近的构建结果。Java 和 Kotlin 构建会执行工程代码。构建前需要在设备的 IDE 中准备对应 SDK。

### 工具与对话

- 需要用户决策时通过 `request_user_input` 给出选项和说明。每题独立保存选择与备注，允许自定义时可直接输入。Codex CLI 的原生提问和扩展工具共用同一个问答界面。取消和跳过不得替用户选择默认项。
- `manage_sidebar` 操作当前可见会话。左右侧栏都支持查看、展开和收起。右侧工作区按标签编号创建、选择和关闭标签，回传实际可见状态。新建终端标签不执行命令，新建浏览器标签不接受任意网址参数。
- 在输入框上方显示本轮已返回的工作、仍在运行的任务和异常数。多个同名工具按调用编号匹配结果。旧记录未提供编号时沿用工具名。摘要只使用公开执行记录，不需要额外的模型请求。
- Codex CLI 使用 [0.169.0 的动态工具协议](https://github.com/openai/codex/blob/rust-v0.169.0/codex-rs/protocol/src/dynamic_tools.rs)。支持原生工具搜索时按需提交扩展声明。其他模型通过已授权目录查找工具，按轮次更新可见定义。停用搜索时直接提供可用工具。代码模式和联网搜索默认关闭，仅由用户在插件设置启用。
- 子代理沿用 [Codex 多代理协议](https://github.com/openai/codex/tree/rust-v0.169.0/codex-rs/core/src/tools/handlers/multi_agents)，模型限当前供应商已启用的模型。继承上下文时复制对话文本，图片需明确引用当前会话附件。队列执行前重新检查父任务与授权。终端复用 ASL，`tty=true` 用于交互输入，普通管道支持空轮询。

- `hegimi.md` 介绍运行环境和能力边界，独立于主代理与子代理的自定义指令。新一轮请求会读取最新已保存角色。当前轮次已提交的内容不追溯修改。
- 项目记忆在本机加密保存。普通偏好闲置 90 天、明确记忆闲置 365 天后清退，每项目保留 64 条、每条至多 240 字，每轮最多召回 5 条。用户可查看、添加、删除、清空或停用。子代理任务不学习。参考 [Codex 记忆](https://github.com/openai/codex/blob/main/codex-rs/memories/README.md) 的筛选与合并思路，本地使用规则和加权排序，不依赖另一轮模型请求。
- 高斯模糊共用外观设置，选关闭或拖到零时取消模糊。图片壁纸和静音循环 MP4 持久保存在设备。视频不支持液态玻璃。批注页只在当前已连接的手机测试包选用该壁纸时提供视频流。
- 兼容接口和 ChatGPT 请求默认持续到模型完成、请求失败或用户中断。自定义正数仍限制轮次。参考 [Codex 并行调度](https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/parallel.rs) 对独立读取并行分派，改写与窗口输入串行。终端续取复用设备 ASL。工具按权限和插件状态开放，项目文件写入限制在用户选择的目录。
- 需要官方运行时可在供应商列表单独连接 Codex CLI。它使用独立的 ChatGPT 授权以及 [app-server](https://developers.openai.com/codex/app-server/) 传递工具请求。设备端的命令、应用窗口和项目访问仍须经过 hegimi 的授权。OpenCode Go 继续使用自己的连接，不共享账号令牌。
