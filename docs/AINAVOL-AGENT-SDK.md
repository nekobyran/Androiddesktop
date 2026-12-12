# AinaVol Agent SDK 接入

## 版本

- AAR：`app/libs/ainavol-embedded-agent-v1-api24.aar`
- JNI ABI：v1，最低 API 24，ABI：`arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`
- Java 入口：`ai.ainavol.sdk.EmbeddedAgentNative`
- Kotlin 入口：`io.github.androiddesktop.AinavolEmbeddedAgentSdk`

AAR 由 AinaVol 的 `sdk/android-agent` 同源码构建；升级时替换 AAR 并记录源码版本、插件 API 代次和签名 APKG 版本。

## 边界

- 核心负责组合、权限、代次、回滚、Agent 循环驱动、事件确认和会话结算。
- hegimi 负责界面、用户授权、凭据托管、应用私有存储和 Android 平台动作。
- 模型循环由编译内建的 `agent.base` 提供；工具仍由已验证 APKG 插件提供，Kotlin 层不实现产品工具。
- 纯文本轮使用无工具认证文本入口（`spec.tools` 为空），不披露、不回执、不授权任何工具。
- 插件启停、热替换和回滚走同一组合事务；停用工具插件后，下一次 Agent 请求不再包含该工具。

## 接入顺序

1. 宿主在后台工作线程调用 `AinavolEmbeddedAgentSdk.open()`。
2. 调用 `nativePreparePackage` 校验 APKG，向用户披露发布者、清单和权限。
3. 用户批准后调用 `nativeCommitPackage`；官方包使用 AinaVol 发行公钥，外部包使用宿主发布者记录。
4. 纯文本轮选择 `agent@1.advance` 提供者，构造 `nativePrepare` 规格：模型、地址、空工具选择、用户文本和请求次数。
5. 宿主按自身策略批准模型请求和实际编码正文后，提交一次性凭据。
6. 轮询 `nativePoll`，按顺序读取并确认 `nativeFrame`，把事件投递给 hegimi 界面。
7. 结算后调用 `nativeCheckpoint` 保存会话；冷接续重新授权并核对工具绑定。
8. 取消、关闭和撤销都由同一宿主处理，未确认帧保留票据。

## 当前状态

- AAR 已加入 Android 工程并随 APK 打包；`:app:compileDebugKotlin` 和 `:app:assembleDebug` 通过，`app-arm64-v8a-debug.apk` 包含 `lib/arm64-v8a/libainavol_embedded_agent.so`。
- Android 12 ARM64 真机以 `.ainavolqa` 安装包运行 `AinavolEmbeddedAgentSdkTest`，JNI v1 版本查询、宿主打开/关闭和仅有 Agent Profile 的文本轮 `nativePrepare` 通过；测试包随后卸载。
- 从 0.0.11 起，ChatGPT 计划的文本和图片请求共用现有的 `HegimiSiwcTurn`。纯文本轮不提供设备工具。账号插件接收流式终态和用量。共享核心的 `nativePrepare` 验收只覆盖请求准备，不代表已验证计划扣费。
- 请求遵循 [OpenAI 的模型与推理说明](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)。限额响应头字段参考 [OpenAI Codex](https://github.com/openai/codex/blob/main/codex-rs/codex-api/src/rate_limits.rs)。只在服务返回已用百分比和窗口时长时显示剩余比例，未返回时使用官方用量页。
- 正式签名 `official.agent-loop`、`official.browser-actions`、hegimi 真实在线模型回合仍待完成。
## 模型服务插件

内置插件参考 [OpenCode 的插件启停方式](https://opencode.ai/docs/plugins/)。在 hegimi 的插件管理中可以分别启停「兼容 API 模型」和「ChatGPT 账号」。两者都停用后，模型设置页保留插件管理入口。

宿主通过 HegimiModelProviders 注册 official-model-provider 与 official-chatgpt-account。前者使用兼容 API，后者使用账号授权和计划用量。模型列表与请求按同一插件分发。official-model-provider.js 提供设置页面，账号面板由 official-chatgpt-account.json 提供。密钥和账号令牌由 Android 宿主管理，不会随设置状态返回页面。这里使用的是 hegimi 的内置插件接口，不加载 OpenCode 的 npm 包。
