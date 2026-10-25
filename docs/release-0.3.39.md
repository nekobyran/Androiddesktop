# Androiddesktop 0.3.39

## 核心启动与交接

修复旧核心的 UNIX 监听队列拥堵时，连接操作无视读取超时而阻塞启动的问题。连接阶段采用非阻塞方式，成功后恢复原有读写方式，并继续验证内核对端 UID。核心交接会清理旧开发宿主留下的核心进程，避免切回正式版后卡在“清理旧核心”阶段。

## 桌面背景模糊

顶栏、Dock 和 MainActivity 玻璃表面使用控件周围的有界 RenderNode 进行背景模糊，减少每枚小胶囊重复过滤整屏区域。保留屏幕边缘采样、噪声、叠色和软件截图路径，并复用 RenderEffect 对象。

## 正式包验证

- 真实 UNIX 满监听队列用例：旧版超时失败，新实现通过（0.018 秒）。
- Android 15 专用模拟器：FD、核心状态、DPI/字体生命周期、真实窗口前后台与回收、GPU 画面和设置下拉栏 **15/15 通过，25.999 秒**。
- 最终正式签名包：BRQ-AN00 / Android 12 **5/5 通过，21.345 秒**；专用 Android 15 模拟器 **5/5 通过，14.582 秒**。覆盖真实 GPU 像素对比、设置下拉栏、满连接队列、核心 READY 和通过启动台创建真实 Shizuku 窗口。真机窗口位于 display 57，模拟器位于 display 32。
- 真机旧开发核心交接：确认已停用开发包的 daemon 仍持有控制监听套接字后，正式 0.3.39 自动接管并启动 display 51，**1/1 通过，7.597 秒**，未手工杀进程。
- 最终 APK 在浏览器、文件管理、Shizuku 间 **12 次切换均确认到实际焦点**，并执行 3 次音量往返；没有显示配置重排或切回移动模式，原音量已恢复。
- 四 ABI 正式签名构建与 Release Lint 通过。GPU 签名测试使用 Java fixture，并保留必要的 BlurView 公开测试入口，解决测试运行时被 R8 裁剪的问题。

## 性能采样

最终 ARM64 APK 的分段焦点切换采样记录宿主 UI 431 帧，系统判定卡顿 130 帧（**30.16%**）。排除带 flags 的逐帧记录后有 118 帧，耗时 P50 **30.86 ms**、P95 **48.10 ms**。本轮方法增加逐次焦点确认并在采样区间外读取 UI 树，与旧版整段采样的口径不同，不计算版本间提升比例。长帧和整套高性能目标继续处理。

## 自研 Office

源码加入 DOCX、ODT、XLSX 的独立文档会话、未保存状态和保存提交管理，宿主 Rust 回归 **126/126 通过**。自研会话尚未接入 Android 编辑界面，当前 APK 的 Office 仍使用现有引擎；完整自研 Office、约 20 MB 体积及其余桌面升级继续进行。

## 正式交付

2026-10-25 **08:21:36（UTC+8）** 正式发布为 GitHub Latest，非草稿、非预览版。四个 ABI 安装包和源码共五项资产均已核对 `uploaded` 状态与本地字节数；BRQ-AN00 再次确认安装版本为 **0.3.39 / versionCode 42**。

- 下载：<https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.39>
- ARM64 安装包：221,537,109 字节。旧 Office 主库占 196,227,296 字节，约 88.6%；20 MB 目标尚未完成。
- 源码包：固定提交 `9ce11cd`，3,102,920 字节，包含工程源码、构建入口和文档；排除历史安装包、测试录屏/截图及任务流数据。
- 发布核对：`verification/desktop-upgrade/release-0.3.39-published.json`
- 真机及验证记录：`verification/desktop-upgrade/latest-release-delivery.json`、`verification/shizuku-regression/release39-final-verification.json`
