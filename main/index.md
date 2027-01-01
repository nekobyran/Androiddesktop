# Androiddesktop Index

## 关键路径

- [顶栏组件、内置应用缩放与设置清理](requirements/topbar-widgets-scale.md)包含入口、实现依据和真机验收。

- [1.0.6 顶栏、灵动岛换页与窗口管理](requirements/nyxuri-topbar.md)说明双向换页、自由窗口入口、默认开窗规则和真机验收。

- [0.9.5 浏览器](requirements/browser-095.md)记录桌面和手机布局、标签右键、地址建议、书签栏和快捷键。

- [0.9.4 桌面和文件管理器](requirements/desktop-and-files-094.md)说明回收站网格、文件标签、右键新建与 ZIP 操作。

- [Hegimi 模型和工作区](requirements/hegimi-agent.md) 包括模型连接、思考档位、上下文预算、会话目标与计划、逐次工具审批、默认技能和窗口授权。平台入口为 `NekoAgentPanel`，界面在 `app/src/main/assets/neko-agent`，共享模型路由见 [AinaVol 接入](../docs/AINAVOL-AGENT-SDK.md)。

- 工程根目录：`D:\vibecoding\project\Androiddesktop`
- 正式 APK 按处理器架构分包。1.0.3 的文件名为 `Androiddesktop-1.0.3-vc214-<ABI>.apk`，保存在受管构建指定的 `CODEXMAX_RELEASE_DIR`。
- 真机验收使用后缀为 `.builtinui` 的独立调试包。[双形态对照页](../test/longterm/Androiddesktop-ui.html)从同一目录读取原图。
- APK 静态分析输出：`resource\analysis\`

## 当前产品定位

Androiddesktop 是一个 clean-room Android 桌面容器原型。正常 2D 桌面现在采用无边框自由窗口：所有 App 与工具窗口都移除标题栏和常驻关闭按钮，仅在顶部中央保留半透明拖拽横条；点击横条打开“最小化 / 全屏 / 关闭”动作菜单，拖动横条移动窗口，拖动窗口边缘或角落连续缩放。新窗口默认以横向比例居中并轻微错位叠放。普通手机/平板默认横屏；VR/XR 设备由运行时 gate 自动切到专用 VR 空间桌面 Activity。当前界面内置默认壁纸、默认/真实应用图标、完整无线调试导引，以及能在桌面多目录标签与手机抽屉之间切换的文件管理器；文件管理器可浏览共享存储，并通过与 NekoStar 文件注入器同类的 Shizuku/Sui 受限 UserService 访问 Android/data 与 Android/obb。真实嵌入其他 App 画面仍需要特权核心创建/管理 display session，并转发输入。

## 入口文件

- `app/src/main/java/io/github/androiddesktop/MainActivity.kt`：Material 3 风格正常 2D 桌面容器 UI、默认横屏、默认壁纸、Dock、启动台、无边框自由窗口层、无线导引、内建文件管理器/浏览器入口、session contract 和核心脚本入口。
- `app/src/main/java/io/github/androiddesktop/browser/AndroidDesktopBrowserPanel.kt` 管理多标签 WebView、标签拆分和页面恢复。`app/src/main/assets/neko-web-app/browser-items.js` 负责收藏、历史和下载列表。
- [浏览器与桌面](requirements/browser-and-desktop-091.md)记录标签搜索、全屏边界与桌面图标布局。
- [Hegimi 双形态对话工作台](requirements/agent-layout.md)包括插件启停、快捷键和原始资源。
- [内置应用双形态和上游资源](requirements/material-apps.md#桌面和手机如何切换)记录桌面和手机的差异、版本和核对范围。`BuiltinDisplayTarget.kt` 将显示模式传给已打开的面板。
- `app/src/fileTabs/` 保存 Files 与 WinUI 的标签模板。`files/FileTabStrip.kt` 使用由模板生成的尺寸和轮廓，`files/TabbedFileManagerPanel.kt` 管理多目录与手机位置抽屉之间的切换。
- `app/src/main/java/io/github/androiddesktop/files/FileManagerPanel.kt` 与 `files/FilePathBar.kt` 负责路径导航、列表、网格、预览和选择。文件选择器也使用这组 DocumentsUI 资源。
- `app/src/main/assets/office/office-tools.css` 负责文档、表格的工具栏和工作表标签。
- `app/src/main/java/io/github/androiddesktop/media/MediaWorkbench.kt` 负责图片和视频预览区与工具栏的宽窄窗布局。
- `app/src/main/java/io/github/androiddesktop/ide/IdePanel.kt` 连接项目页、模板、文件树、编辑区和输出面板。
- `app/src/main/java/io/github/androiddesktop/files/AndroidFileManagerController.kt`：共享存储与受限目录访问控制器；普通目录走直接文件 API，Android/data/obb 在 Android 11+ 通过 Shizuku/Sui UserService 访问。
- `app/src/main/java/io/github/androiddesktop/files/AndroidRestrictedStorageUserService.kt`：只允许 Android/data 与 Android/obb 的 Shizuku/Sui AIDL UserService，包含规范化、越界/符号链接防护、目录搜索和文件操作。
- `app/src/main/java/io/github/androiddesktop/BorderlessDesktopWindow.kt`：统一无边框窗口外壳；顶部中央半透明拖拽横条、最小化/全屏/关闭动作菜单、点外收起、自由移动和边缘/角落连续缩放。
- `app/src/main/java/io/github/androiddesktop/DesktopWallpaperDrawable.kt`：代码绘制默认壁纸。
- `app/src/main/java/io/github/androiddesktop/DefaultAppIconDrawable.kt`：代码绘制 fallback 默认图标；可解析包名优先读取系统真实应用图标。
- `app/src/main/java/io/github/androiddesktop/WirelessDebugGuide.kt`：完整无线调试、ADB 配对/连接、授权、shell core 和验证导引。
- `app/src/main/java/io/github/androiddesktop/EmbeddedAppSurfaceView.kt`：SurfaceView + VirtualDisplay 会话槽，连接 privileged core 后用于目标 App 显示/输入桥接；允许领航工作台接管会话加载态展示。
- `app/src/main/java/io/github/androiddesktop/VoyageWorkbenchView.kt`：领航工作台薄显示层；按参考视频还原全屏暗色毛玻璃主卡、右侧应用轨道、添加应用面板、App 标题栏、中央会话加载态及切换动效，白色引导页明确不属于实现范围。
- `app/src/main/java/io/github/androiddesktop/PrivilegedCoreClient.kt`：LocalSocket core 客户端。
- `app/src/main/java/io/github/androiddesktop/PrivilegedShellCore.kt`：app_process shell-UID core 原型。
- `app/src/main/java/io/github/androiddesktop/NiriStyleWindowManager.kt`：保留窗口状态/焦点索引职责，当前记录自由窗口 bounds 并为无边框层提供焦点快照。
- `app/src/main/java/io/github/androiddesktop/NiriWindowMotion.kt`：窗口入场与焦点 scale/alpha/elevation 动画；自由窗口移动和缩放由直接手势驱动，不使用滚动列。
- `app/src/main/java/io/github/androiddesktop/VrRuntimeDetector.kt`：VR/XR 运行时 gate；普通设备留在 MainActivity，VR/XR 设备切到 VrDesktopActivity。
- `app/src/main/java/io/github/androiddesktop/VrDesktopActivity.kt`：VR-only 空间桌面 Activity，承载双目漂浮面板和 VR Dock。
- `app/src/main/java/io/github/androiddesktop/VrSpatialPreviewView.kt`：VR 专用双目空间桌面渲染，使用窗口列映射到漂浮面板。
- `app/src/main/java/io/github/androiddesktop/DesktopCustomizationStore.kt`：桌面个性化持久化；包含 System / Wallpaper / Custom 三种 Material Monet 颜色源及种子色。
- `app/src/main/java/io/github/androiddesktop/WallpaperTransitions.kt` 连接桌面与概览的壁纸动效。硬件着色器入口在 `WallpaperMask.kt`，较早的系统用 `CanvasWallpaperMask.kt` 和 `WallpaperStripeMesh.kt`。
- `app/src/main/java/io/github/androiddesktop/DesktopWallpaperController.kt`：本地/远程/内置壁纸 IO、渐隐切换，并使用 Material QuantizerCelebi + Score 从当前实际壁纸提取内容动态色种子。
- `app/src/main/java/io/github/androiddesktop/Material3Tokens.kt`：绑定官方 Material 3 语义角色与完整 SurfaceContainerLowest → Highest 层级，供经典 View 桌面壳统一使用。
- `app/src/main/java/io/github/androiddesktop/DesktopCoreNative.kt`：Kotlin → Rust JNI 薄桥；浏览器输入解析、搜索引擎契约及其他确定性桌面逻辑由 Rust 核心实现。
- `project/androiddesktop-rust-core/src/lib.rs` 连接桌面状态、浏览器和窗口管理模块。桌面原生调用入口见 `src/desktop_jni.rs`，文本查找和替换见 `src/editor_search.rs`，主题分段按钮的缩放绘制见 `src/segment_raster.rs`。
- `app/src/main/java/io/github/androiddesktop/DesktopContainerModels.kt`：桌面 App、窗口、特权核心状态模型。
- `app/src/main/java/io/github/androiddesktop/CoreSessionContracts.kt`：特权核心会话、显示 Surface、输入桥接和窗口生命周期契约。
- `app/src/main/java/io/github/androiddesktop/ContainerCorePlanner.kt`：无线调试/特权核心/虚拟显示架构说明、session blueprint 与 bootstrap 脚本规划。
- `app/src/main/java/io/github/androiddesktop/DesktopModeController.kt`：设备显示、输入、freeform 状态探测。
- `app/src/main/java/io/github/androiddesktop/PrivilegedCommandPlanner.kt`：ADB windowingMode/bounds 级命令规划。

## 构建脚本

- `upload.ps1 -Publish -NotesFile docs/release-<version>.md -Files @(<源码路径>)` 递增 Android 的语义版本和构建号，构建四种签名 APK、推送源码并发布 Release。默认递增补丁版本，可用 `-Version` 指定更高的三段版本。
- `upload.ps1 -PublishDataPack -DataPackDirectory <目录>` 独立生成并发布数据包。目录直接包含 `docs/`、`config/`、`wallpaper/` 等内容，由脚本生成 `pack.json`。数据包默认按日期和序号递增，也可指定 `-DataPackVersion` 和 `-MinAppVersionCode`。
- 为以上任一入口加 `-ValidateOnly` 可生成本地数据包及清单并预览版本。APK 正式发布时，默认随包携带当前数据包，可同时传入 `-DataPackDirectory` 发布新数据包。
- `command/Build-Release.ps1`：构建、zipalign、签名、验证 release APK。
- `command/Build-Debug.ps1`：构建 debug APK。
- `command/Verify-Project.ps1`：分析原 APK 并验证当前 release APK。
- `command/Analyze-Apk.ps1`：授权 APK 的 Manifest/权限/字符串证据分析。
- `command/Publish-GitHubRelease.ps1`：将四种 ABI 的签名 APK 和更新资源发布到 GitHub Releases。通过 `-TargetCommitish` 指定构建所用的源码提交。
- `command/Run-HuaweiForwardingTest.ps1`：华为真机验证默认横屏、无线导引、两个系统 App freeform 多窗口转发显示、bounds resize 和 dumpsys/screenshot 证据。

## Androiddesktop Remote 桌面控制端

- `project/androiddesktop-desktop-flutter/`：Windows / Linux / macOS Flutter 薄显示层，多设备发现、配对入口、远程画面与输入工作区。
- `project/androiddesktop-remote-rust-core/`：桌面端 mDNS 发现、永久配对存储、TLS pin、会话/控制协议与视频流转发核心。
- `project/androiddesktop-pairing-core/`：Android 与桌面端共享的 SPAKE2、双向 key confirmation 与 TLS binding Rust 核心。
- `app/src/main/java/io/github/androiddesktop/RemoteDesktopInitializer.kt`：Android 进程初始化时自动启动远程配对服务。
- `app/src/main/java/io/github/androiddesktop/RemoteDesktopGateway.kt`：Android 侧 mDNS、SPAKE2 配对、TLS 控制/视频网关与多客户端授权边界。
- `command/Build-DesktopRemote.ps1`：Windows 短路径 Flutter 构建及正式 ZIP/SHA-256 打包。
- `command/Verify-DesktopRemote.ps1`：Flutter + Rust remote/pairing core 统一验证；可附带 Windows Debug 构建。
- Windows Release：`release/androiddesktop-desktop-flutter/windows/release/`。
