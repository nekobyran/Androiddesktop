# Androiddesktop 完整升级验收

持续目标：完整升级应用分身、桌面与移动 UI、内置应用、多窗口性能和远程控制。整体状态为进行中。

## 已取得的证据

| 项目 | 实现与实证 | 范围 |
| --- | --- | --- |
| 分身身份 | Rust/JNI 使用 `package@userId`；窗口查找同时匹配用户和包 | 两项 Rust 回归测试通过 |
| 独立数据 | 同一安装包在 UID 10052、1210052、1310052 下保留各自文件与 SQLite 数据 | MuMu 1 / Android 15；`clone-verification.json` |
| 原生配置档 | 当前父用户的原生配置档池，使用自有 owner 标记和每配置档 Secure settings 目录 | 同包两个分身、跨应用复用配置档；系统容量仍有限制 |
| 真实窗口 | UID 1000 核心创建受信 VirtualDisplay；两份 Settings 实例在不同显示器上拥有不同任务 | 协议 7 双显示器任务检查通过；用户 12/13 的认证画面流均通过 |
| 真实画面 | 普通 Settings 应用首个可见帧约 377 ms，窗口截图已人工查看 | 此计时来自协议 6；不能用于协议 7 的性能结论 |
| 历史画面样本 | 协议 7 的普通 Settings 窗口首帧约 547 ms，显示器创建约 23 ms | 单次 debug 样本，不能据此宣称当前性能提升；截图与日志 `real-window-protocol7.*` |
| 通信鉴权 | Unix socket 在发送凭据前验证内核 peer UID；画面连接验证令牌后才接管流 | 普通应用 UID 伪装被拒绝，凭据发送字节为 0；错误画面令牌得到 EOF |
| 设置下拉 | 统一 choiceRow 使用官方 Material exposed dropdown | 模拟器窗口设置已显示 Spinner 语义；选值保存与窄屏仍需完整验证 |
| Root 入口 | 明确点击授权、保存同意状态、关闭自动使用；优先恢复已授权 Root | Root ADB 的 UID 1000 核心已实测；应用内 su 正向授权尚未实测 |
| 解码器回收 | UI 停止操作取消解码，同一 Surface 的新旧编解码器在工作线程依次接管 | 不在界面线程 join；快速焦点切换与 Surface 失效/重建通过。视频包缓冲区复用，移除每包回调分配 |
| 前台调度 | 前台窗口恢复实时流，后台窗口先 PixelCopy 真帧占位，再停止解码与显示 Surface | 协议 8 GUI 实测：640×351 真帧占位；挂起期间无误重连，恢复同显示器与任务，真实画面截图已查看 |
| 编码资源回收 | 后台 8 秒回收编码器与其 Surface，保留 VirtualDisplay 和任务 | 编码帧计数停止；核心恢复样本约 88–90 ms；`window-lifecycle-verification.json`。不能用此包头计时代替 UI 首帧或整体性能结论 |
| 桌面标题栏 | 桌面模式普通窗口使用标准标题栏，包含最小化、最大化、关闭 | `background-snapshot-fixed.png`、`foreground-restored.png` |
| 占位预算 | 每真帧最长边 640 px，共享缓存预算 8 MiB；真实内存压力回收缓存 | UI 隐藏保留缓存。整体 PSS 与多窗口压力测量尚未完成 |
| Rust 门禁 | fmt、clippy 与全部 50 项测试通过 | 日志位于 `verification/desktop-upgrade/` |
| 浏览器实时移交 | 拖出保留同一个 WebView、未保存表单、脚本变量、sessionStorage、滚动位置；接收窗口可创建与关闭弹出页 | `BrowserTabTransferTest` 两项实测通过；源窗口销毁和最后一个标签移交均通过 |
| 浏览器标签操作 | 标签视图按身份保留，支持拖动排序、Ctrl+T/W/N/L/Tab、前进后退与 F5；后台窗口暂停 WebView | 顺序变化、键盘选中与关闭实测通过；完整功能与拖动中间帧仍待验证 |
| 文件实时标签 | 每标签持有原目录视图，保留路径、搜索、滚动和历史；拖出后重新绑定接收窗口的位置事件 | `FileTabTransferTest` 实测：独立目录、搜索词、滚动第 30 项、排序、源窗口销毁及最后标签移交通过 |
| 文件列表回收 | RecyclerView/ListAdapter 按需创建与复用行，刷新保留已有内容 | 420 项真实目录只挂载少于 50 行；目录切换取消清空搜索触发的重复读取 |
| 恢复计时 | 首次启动与返回前台分别记录，实际 PixelCopy 画面与目标任务确认后计时；过滤旧解码/焦点代次的回调 | 协议 8 双显示器 28/29；六个恢复样本 175.26–249.37 ms，中位 206.37 ms；12 次快速切换与 Surface 重建通过 |
| 宿主内存样本 | 同轮宿主进程 PSS：活跃 257.37 MiB、后台 241.04 MiB、最后 233.64 MiB | Debug/MuMu 单轮样本，未包含核心及被嵌入应用，不能用于整体内存或长期增长结论 |
| Android 构建 | arm64、armv7、x86_64、x86 debug APK 与 debug instrumentation APK 已产生；Lint 0 Error、178 Warning | `decoder-ownership-build`；4 项真实运行检查通过。当前开发版本 0.3.34-dev，尚非正式交付 |

## 发现并前向修复的问题

- 启动脚本检查旧核心协议、重复绑定控制端口：改为认证后复用及明确重启，令牌仅保留在内存中。
- Android 15 的 `settings` 命令在 UID 1000 下缺少调用包身份，读写元数据失败：改为带正确 AttributionSource 的外部 SettingsProvider Binder 调用，配置档和字号复用该路径。
- 配置档在模拟器重启后停止：仅任务记录不能证明有画面；移除错误的运行状态反射判断，启动前由原生 `am start-user -w` 激活已登记配置档。用户 13 从停止状态自动恢复后的认证画面流已通过。
- 本机 AVC 端口允许匿名连接：迁移控制、输入、视频及远程 TLS 转发调用至当前 Unix socket 路径；删除旧本机 TCP 入口。
- 编译错误触发无意义的离线/在线重试：仅缓存依赖缺失才切换在线构建，源代码失败直接保留诊断。
- Root/分身调用了 Android 26 的进程 API：当前最低版本为 24，改为有期限的原生子进程观察；不引入 SDK 分支，相关 Lint 错误已关闭。
- 单靠渲染回调判断出帧导致 MuMu 启动失败：该驱动已有真实画面仍不发送通知。输出可用与可选渲染通知共同触发同一条 PixelCopy/任务确认路径，提交缓冲区本身不表示画面确认成功。
- 上一个解码器尚未释放就连接同一 Surface 导致 Invalid argument：资源接管在每个 Surface 的工作线程锁中完成，界面停止操作仍不等待线程结束。

## 当前可复现检查

```powershell
pwsh -NoProfile -File command/Build-Debug.ps1 -AndroidTests
pwsh -NoProfile -File command/Verify-DesktopTabs.ps1 -SkipBuild
```

最近的 4 项标签/生命周期回归位于 `verification/desktop-upgrade/runtime/mumu-1/font-provider-final-tabs/`，全部通过，协议 9。浏览器保持 DOM、表单、滚动和 popup 回调；文件目录 420 项但挂载行数小于 50。两原生显示器与用户 12/13、12 次快速焦点边沿通过。六次恢复 189–472 ms，PSS 为 active 281 MiB / background 278 MiB / final 251 MiB；仅 debug 模拟器样本，尚不构成整体高性能验收。

## 独立显示配置与 Office 基础能力

- 桌面以 Android 160 dpi 对应 Windows 100% 逻辑像素比例，字体独立于手机。移动以设备 DPI 和真实手机字号为基准。四项 Material 下拉保存两套缩放/字号；旧单缩放入口删除。
- 模式与字号变化保留 Activity、窗口、WebView 和未保存 DOM，场景由 PixelCopy 捕获并淡出。系统字号变化曾使地址栏从应有 32.676 px 被错误放大到 37.968 px；已按控件上次真实显示参数计算比例，新增测试由失败转为通过。
- 三项 `DisplayProfileTest` 连续两轮通过：桌面/移动/返回、真实任务 160→240 dpi 与 1.25→1.4 字号、移动读取 1.6 手机偏好且桌面保持 1.25。证据 `runtime/mumu-1/display-controlled-phone/` 和 `display-consistency-repeat/`。UI 绕过 Settings NameValueCache 的延迟代次，读取当前值和租约；测试显式设置并还原手机字号基准。
- 模式中间帧已实拍，旧/新场景均显示 `profile unsaved` 表单，动画插值进度 0.823。截图在 `display-controlled-phone/display-profile-verification/mode-mobile-mid.png`，测试等待 WebView 视觉回调和真实绘制帧。快速采样适配模拟器 0.5 的动画倍率。
- 第三方原生应用字号由当前桌面会话共享，退出最后前台会话后还原手机值。原生任务字号不支持逐窗口独立值。字体租约强制终止后的恢复及保留手动 1.8 字号均通过，证据 `runtime/mumu-1/font-lease-recovery/`。
- LibreOffice 26.2.6.3 四 ABI 原生引擎已打包，真实 DOCX 中文/Ω/Emoji 编辑、表格/页眉保存重开、两页 PDF 导出及页面渲染通过。修复上游 JNI 输入截断和 PDF 位图 Emoji 不可见问题，详见 `libreoffice-engine.md`。
- Rust fmt、严格 Clippy 及 54 项测试通过；最新 Android debug 构建与 Lint 通过。原生引擎首次打开文档才初始化，UI 没有同步等待文件 IO 或瓦片编码。

已核对的开源逻辑参考：Lightning Browser 的 MPL-2.0 `TabPager.kt`（保留与重挂 WebView），Apache-2.0 Material Components `TabLayout`（文件标签），Apache-2.0 AndroidX Media `MediaCodecVideoRenderer`（渲染事件）。本项目使用自身的状态与生命周期实现。

## 后续必须完成的验收

| 范围 | 剩余工作 |
| --- | --- |
| 分身 | 自动激活后的双画面、GUI 创建/重命名、目录重启恢复、容量错误不影响现有实例 |
| 多窗口 | 更多窗口与真实桌面最小化压力、初始化期间最小化/焦点变化、不同尺寸与 DPI、60/高刷新帧时间、编码/解码开销与整体内存预算；缓存预算还需覆盖 View 持有的位图 |
| 桌面与移动 | 模式中间帧/中断与 reduced motion 验证、Windows 风格标题栏、移动图标大小与 dock/widgets |
| 动画与 Dock | 最小化正确目标、仅后台运行图标、固定黑点、内置程序缩略图、悬停预览、神奇效果、缩放与中断连续性 |
| 启动台 | 图标缓存与后台对比、跳过自定义图标比较、保留自定义图标、可测的启动开销 |
| 设置 | 下拉选值与保存、集中透明度/背景/圆角、窄窗口与键盘可达性 |
| 浏览器 | 拖动可视中间帧、原生主页未提交输入的移交、窄窗口适配、收藏/历史/下载等完整功能、真实网站与多标签性能 |
| 文件应用 | 拖动可视中间帧与窄窗口适配、内部存储拖到桌面、后缀处理与默认应用 |
| 内置程序 | 可用的图片、TXT、MP3、MP4、PDF 与 Office 程序 |
| Office | 原生窗口与 HTML 桥接入口、全部工具操作、复杂文件与 PDF 编辑、保存错误处理、多文档与长期性能。现有原生基础检查不构成 WPS 级完整生产验收 |
| 远程 | 流畅真实画面和输入、Alt+Shift 释放聚焦、权限保持/恢复、无障碍与无线调试设置 |
| 交付 | 完整代码审查、稳定签名构建、GitHub 推送与正式 Release |

## 测试边界

测试仅操作任务创建的 MuMu 1，Root ADB 由该模拟器开启。原有 MuMu 0 与 USB 真机未被用于此次运行检查。快速子代理此前重试及备用路径未取得源码执行证据，本轮短探测也未产出代码，由主代理按已授权的接管规则推进。所有原有非本任务改动和历史验证文件保留。

最终验收须使用对应影响的实际运行证据；任务记录、源代码检查、debug 编译与 UI fixture 不能替代生产功能和性能验证。
