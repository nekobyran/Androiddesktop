# Hegimi 双形态对话工作台

在 Hegimi 的插件管理中搜索「双形态对话工作台」。它属于内置工具，默认开启。停用后立即恢复原来的侧栏、导航和输入框，不需要重启。插件只处理当前界面，不保存新的会话副本，不读取凭据，不增加模型调用或工具权限。

| 操作 | 桌面 | 手机 |
| --- | --- | --- |
| 切换会话 | 宽窗左侧停靠会话栏。窄窗改用浮层，放宽后恢复之前的展开状态 | 标题栏左侧打开抽屉。横屏仍使用手机界面，切换会话后抽屉收起 |
| 新聊天 | 会话栏或标题栏的编辑图标 | 标题栏的编辑图标 |
| 快速定位 | Ctrl+B 开关侧栏，Ctrl+J 打开会话搜索，Esc 关闭抽屉 | 点击抽屉里的搜索按钮。技能、插件、工具与设置在抽屉底部 |
| 筛选与草稿 | 按全部、运行中、子代理筛选，可叠加标题搜索 | 共用相同筛选和输入框，切换形态时保留草稿 |
| 打开工作区 | 空间足够时与对话并排 | 工作区单独占一页，关闭后返回对话 |

## 插件实现

原有隔离面板只能绘制自己的内容。采用已有官方界面插件的注册、启停和资源白名单，增加布局挂载与卸载回调。入口是 [official-chat-layout.js](../../app/src/main/assets/neko-agent/official-chat-layout.js)，[样式](../../app/src/main/assets/neko-agent/official-chat-layout.css)仅在挂载时生效。第三方插件仍在原隔离环境运行。这是 Android 端随应用发布的内置界面插件，不是可以导入其他客户端的模型或工具 APKG。

## 上游输入

固定 [Vercel Chatbot a8989b522f](https://github.com/vercel/ai-chatbot/tree/a8989b522fa3672a2ae52f053105e40993b36ca1)。保留 [侧栏](https://github.com/vercel/ai-chatbot/blob/a8989b522fa3672a2ae52f053105e40993b36ca1/components/ui/sidebar.tsx)和[窄窗判断](https://github.com/vercel/ai-chatbot/blob/a8989b522fa3672a2ae52f053105e40993b36ca1/hooks/use-mobile.ts)的[原始文件](../../app/src/agentLayout)。构建时由 GenerateAgentLayout 提取 16rem、18rem、3rem、快捷键 B 和 768 像素阈值，生成插件实际加载的常量模块。无需在 WebView 中运行 React 或安装其依赖。保留 [Vercel 与 shadcn 许可](../../app/src/main/assets/licenses/agent-layout)。

原件按字节保留。抽屉、工作区、会话筛选、图标和配色按 Hegimi 的实际数据和 Material 控件适配，不宣称整页像素与上游相同。

## 真机记录

Android 12 独立测试包中运行 [AgentLayoutPluginTest](../../app/src/androidTest/java/io/github/androiddesktop/AgentLayoutPluginTest.kt)。同一聊天从桌面切到手机，在 345 CSS 像素宽的视口中核对发送按钮右边与下边、单页工作区、会话筛选和草稿。再从插件管理页停用并重新启用，确认旧导航恢复、控件没有重复挂载。全程未发送草稿，也不需要登录。

该设备的 WebView 在缩窗时曾保留 380 像素的布局宽度。插件按当前可见宽高约束工作台，窄屏输入栏分两行。下图直接采集应用内的 WebView，保留原始尺寸。

[桌面会话栏](../../test/longterm/agent-layout-desktop.png) · [手机抽屉](../../test/longterm/agent-layout-drawer.png) · [手机输入栏](../../test/longterm/agent-layout-phone.png)
