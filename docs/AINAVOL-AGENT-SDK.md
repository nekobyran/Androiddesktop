# AinaVol Agent SDK 接入

## 版本

模型选择扩展固定为 AinaVol `model-picker-v0.2.3`，对应源码提交 `2a9a291ad9dba34d9db79ecd202b93e8d8a73f75`。Androiddesktop 通过 `app/libs/ainavol-model-picker-v1-api24.aar` 接入。它与原 Agent SDK 共享 API 24 的最低版本及四种 ABI，无需替换或重新签名原来的工具插件。

- AAR：`app/libs/ainavol-embedded-agent-v1-api24.aar`
- JNI ABI：v1，最低 API 24，ABI：`arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`
- Java 入口：`ai.ainavol.sdk.EmbeddedAgentNative`
- Kotlin 入口：`io.github.androiddesktop.AinavolEmbeddedAgentSdk`

AAR 由 AinaVol 的 `sdk/android-agent` 同源码构建；升级时替换 AAR 并记录源码版本、插件 API 代次和签名 APKG 版本。

## 边界

- 核心负责组合、权限、代次、回滚、Agent 循环驱动、事件确认和会话结算。
- hegimi 负责界面、用户授权、凭据托管、应用私有存储和 Android 平台动作。
- 模型循环由编译内建的 `agent.base` 提供；工具仍由已验证 APKG 插件提供，Kotlin 层不实现产品工具。
- SDK 的无工具认证示例使用空的 `spec.tools`。Hegimi 的普通文字和图文请求按会话模式、插件启用状态及权限生成工具清单，单独的图片检查轮不调用工具。
- 插件启停、热替换和回滚走同一组合事务；停用工具插件后，下一次 Agent 请求不再包含该工具。

## 接入顺序

1. 宿主在后台工作线程调用 `AinavolEmbeddedAgentSdk.open()`。
2. 调用 `nativePreparePackage` 校验 APKG，向用户披露发布者、清单和权限。
3. 用户批准后调用 `nativeCommitPackage`；官方包使用 AinaVol 发行公钥，外部包使用宿主发布者记录。
4. 仅测试无工具认证文本时选择 `agent@1.advance` 提供者，构造 `nativePrepare` 规格：模型、地址、空工具选择、用户文本和请求次数。
5. 宿主按自身策略批准模型请求和实际编码正文后，提交一次性凭据。
6. 轮询 `nativePoll`，按顺序读取并确认 `nativeFrame`，把事件投递给 hegimi 界面。
7. 结算后调用 `nativeCheckpoint` 保存会话；冷接续重新授权并核对工具绑定。
8. 取消、关闭和撤销都由同一宿主处理，未确认帧保留票据。

## 0.8.8 的 OpenAI 供应商

宿主只注册 `official-openai`。账号和密钥共用启停状态，连接标识仍各自独立。账号使用 `chatgpt.<本机账号标识>`，API 密钥保留原连接标识。切换模型时由 AinaVol 选择器按连接和模型匹配，凭据不传入选择器。

浏览器授权继续使用 SIWC。导入 Codex 文件走独立的 Codex 模型目录和 Responses 请求。Codex 访问凭据只发往固定的 HTTPS 地址，不跟随重定向。导入时用目录服务验证，不把身份令牌当作访问凭据，也不轮换桌面的刷新令牌。纯文本 Codex 请求可调用已启用工具，图片检查请求不授予工具。

实现参考 [Codex 的文件凭据说明](https://developers.openai.com/codex/auth/)、[Codex 模型目录客户端](https://github.com/openai/codex/blob/main/codex-rs/codex-api/src/endpoint/models.rs) 和 [OpenCode 的 OpenAI 连接方式](https://github.com/anomalyco/opencode/blob/45cc6cfee98bf784bdb26404d9c2f7006670bf18/packages/core/src/plugin/provider/openai.ts)。复用宿主网络层，无需在 Android 下载或运行 Codex 命令行。

## 原嵌入 SDK 的验收历史

- AAR 已加入 Android 工程并随 APK 打包；`:app:compileDebugKotlin` 和 `:app:assembleDebug` 通过，`app-arm64-v8a-debug.apk` 包含 `lib/arm64-v8a/libainavol_embedded_agent.so`。
- Android 12 ARM64 真机以 `.ainavolqa` 安装包运行 `AinavolEmbeddedAgentSdkTest`，JNI v1 版本查询、宿主打开/关闭和仅有 Agent Profile 的文本轮 `nativePrepare` 通过；测试包随后卸载。
- 从 0.0.11 起，ChatGPT 计划的文本和图片请求共用现有的 `HegimiSiwcTurn`。0.9.6 及更早版本的非 Codex 账号纯文本轮未提供设备工具。账号插件接收流式终态和用量。共享核心的 `nativePrepare` 验收只覆盖请求准备，不代表已验证计划扣费。
- 请求遵循 [OpenAI 的模型与推理说明](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)。限额响应头字段参考 [OpenAI Codex](https://github.com/openai/codex/blob/main/codex-rs/codex-api/src/rate_limits.rs)。只在服务返回已用百分比和窗口时长时显示剩余比例，未返回时使用官方用量页。
- 正式签名 `official.agent-loop`、`official.browser-actions` 和真实付费账号联验未包含在本次模型选择扩展中。

## 模型服务插件

[连接、使用和插件清单](../main/requirements/hegimi-agent.md) 与 Android 原生授权各自独立。内置兼容服务由 `official-providers.json` 声明，用户插件通过 `provider` 字段注册。只有 `official-chatgpt-account` 能选择账号协议。密钥和令牌由宿主使用 Android Keystore 分开保护。

`HegimiProviderCatalog` 向 AinaVol 的 `ModelPickerNative.nativeResolveModels` 传递无凭据的插件标识、可用状态、模型标识、偏好和操作。Rust 的 `ainavol_agent_model::picker` 只返回可用的精确配对。宿主使用这个结果绑定同一份目录和请求适配器。禁用、断开或刷新时不会静默改用其他计费来源。

模型选择扩展只处理目录和路由。原嵌入 SDK 的包验签、操作票据和检查点格式保持不变。Hegimi 本地面板及兼容服务使用已有 Android 插件合同，不属于签名 APKG。兼容请求由 `HegimiCompatibleTurn` 和 `HegimiChatTransport` 处理，账号请求由 `HegimiSiwcTurn` 处理。两者共用分段事件读取和逐帧显示机制，收到完成信号才把正式回复存入会话。

## Androiddesktop 0.8.2 联验范围

AinaVol 的两项 Rust 路由用例通过。四种 ABI 的模型选择扩展均已构建，Android 15 的 x86_64 模拟器通过真实应用入口加载 JNI v1。验收使用 WebView 124 和两个只监听回环地址的测试服务。

| 场景 | 实际观察 |
| --- | --- |
| 迁移与选择 | 旧配置中的明文密钥已移除。两个服务提供同一模型 ID 时，切换前后收到请求的服务及凭据均与所选连接一致。停用当前模型后没有改用另一家 |
| 触屏与输入法 | 1080 × 2400 屏幕上点开模型列表不会自动弹出键盘。点搜索框后，列表底边为 1975，键盘顶边为 2039。输入 `code` 后实际触摸选中 `qa/code`，选择器收起并显示来源 |
| 回复与计划 | 分段工具参数收齐后更新步骤。正文在结束前可见，未完成的文字未写入历史。Markdown 列表只生成草稿，用户目标保留 |
| 工作区 | 原生文件选择器能打开应用文档，文本批注带行号，PDF 可翻到第二页。内置浏览器打开本机网页并保留截图批注的来源 |
| 插件与授权 | 安装和重新启用第三方声明式供应商后，连接表单使用清单地址，密钥为空。ChatGPT 插件生成了授权请求，停用时结束等待 |

设备用例为 `HegimiAgentPluginCreationTest#providerWorkbench`。触屏搜索和原生文件选择器另用模拟器实际操作检查。授权验证止于系统浏览器启动前，不涉及真实账号登录、付费推理或额度结算。其他架构只报告构建和打包结果。

## 0.9.7 的工具和技能

普通文字与图文对话都声明允许使用的工具。账号插件继续使用自己的请求格式。禁用、拒绝和当前模式禁止的工具不下发，需询问的工具执行前仍要得到用户确认。实际操作还取决于 Android 系统授权。

桌面技能随首轮请求加载。借鉴 [OpenCode 技能发现](https://opencode.ai/docs/skills/) 和 [工具权限](https://opencode.ai/docs/permissions/)，允许查看技能时提供目录。模型通过 agent_skill_read 读取适用的技能，不再要求用户选择。技能不能修改权限。

窗口输入服务的获取方式参考 [scrcpy 的 InputManager 封装](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/wrappers/InputManager.java)。从系统上下文获取服务，不依赖 shell 进程中存在 Application。
