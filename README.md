# Androiddesktop

Androiddesktop 是开发中的 Android 桌面工作区。Kotlin 处理 Android 界面与生命周期，Rust 负责窗口、桌面项目、配置及协议等核心规则。桌面模式使用独立 DPI、字号和标准窗口标题栏；移动模式保留独立缩放与图标网格。内置文件、浏览器、文档、表格、图片、音乐、视频和文本应用由同一窗口系统管理。图片支持实际编辑与原图副本导出，视频支持基础剪辑与 MP4 导出。完整升级仍在推进，实际完成范围及运行证据以[验收记录](docs/desktop-upgrade/verification.md)为准。

> 普通 Android 三方应用的跨显示器启动受系统权限限制。本项目使用用户授权的特权核心创建真实 `VirtualDisplay`：有对应权限时使用 trusted 显示，普通 shell 身份使用 public own-content 显示，向对应显示器转发输入和真实画面。当前控制与本机画面通道通过已认证的 Unix socket 连接。配置档数量、Root、无线调试和系统权限能力取决于设备实际授权。

## 当前结论

- [0.3.52 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.52)新增自研 XLSX 行高、列宽、适合内容、隐藏状态及独立的 50–200% 工作表缩放，修复贴边按钮短按被当作窗口缩放。Rust 282/282、两项定点 Android 用例通过；正式包已从浏览器下载工作簿，完成 36 pt 大字适配、真实撤销重做、150% 缩放和另存关闭重开。ARM64 为 9,732,008 字节（约 9.73 MB）。证据及范围见[版本记录](docs/release-0.3.52.md)和[脱敏汇总](verification/release52-20261105/summary.json)；完整 Office/WPS、其余动画和受控性能仍在推进。
- [0.3.51 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.51)补齐自研 XLSX 选区格式编辑与保存，修正 niri 比例列宽、重复内边距和 RTL 物理坐标。Rust 276/276、三项定点 Android 用例通过；正式包经应用内 Shizuku 启动 UID 2000 核心，真实应用拖边后保持显示器和任务，双半宽窗口两轮恢复不再偏移。生产表格完成原生字号/数字格式选择及保存关闭重开。ARM64 为 9,563,989 字节（约 9.56 MB）。[版本记录](docs/release-0.3.51.md)与[脱敏汇总](verification/release51-20261105/summary.json)说明证据及性能限制；完整 Office/WPS 和实体设备复测继续进行。
- [0.3.50 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.50)修复普通平铺与浮动窗口获得焦点后未置顶的问题，同步显示层级与触摸顺序，弹窗保持上层。两项针对性 APK 用例通过，正式包经公开设置和窗口菜单完成双向点击置顶复核，原模式与系统设置已恢复。包含 0.3.49 表格改进；ARM64 约 9.48 MB。[版本记录](docs/release-0.3.50.md)及[脱敏汇总](verification/release50-20261105/summary.json)记录证据。完整 Office/WPS、niri/DMS 动画、实体设备 CORE 与受控性能目标继续进行。
- [0.3.49 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.49)新增外部 XLSX 基本样式、常用数字/日期格式与错误值保留，画面和剪贴板共用格式化器；白色表格纸面配合深色 Material 工具栏。Rust 272/272、两项针对性 APK 用例通过；正式包在专用 Android 15 模拟器 COLD 576ms 启动，并通过内置浏览器下载后打开实际工作簿。ARM64 为 9,482,069 字节（约 9.48 MB）。[版本记录](docs/release-0.3.49.md)与[脱敏汇总](verification/release49-20261105/summary.json)说明格式范围。完整 Office/WPS、多窗口置顶与动画、物理设备 CORE 和受控性能目标仍在进行。
- [0.3.48 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.48)接入自研 XLSX 表格窗口，支持输入、公式、TSV 粘贴、撤销重做、保存重开及同 URI 复用；修复对话框关闭后前台丢失、单元格首字裁切，以及真实窗口缩窄再恢复时的页面放大。Rust 267/267、三个针对性的 APK 用例通过，正式包完成中文和 1120→675→1120 真实拖边复核；ARM64 为 9,432,917 字节（约 9.43 MB）。[版本记录](docs/release-0.3.48.md)与[脱敏汇总](verification/release48-20261105/summary.json)说明范围。完整 Office/WPS、物理设备 CORE 和受控性能目标仍在进行。
- [0.3.47 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.47)修复 Office 关闭前的输入法草稿提交，以及常显顶部 Dock 覆盖窗口标题；XLSX 核心新增稳定工作表 ID、稀疏批量计算和单格错误隔离。Rust 263/263、三项 APK 运行验证通过，正式 x64 包保数据更新并 COLD 666ms 启动；ARM64 约 9.35 MB。[版本记录](docs/release-0.3.47.md)说明验证范围；完整 Office/WPS、表格生产界面、CORE 与实体设备复测仍在进行。
- [0.3.46 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.46)修正顶栏安全区、大字与 RTL 对齐，按窗口事件更新运行列表，并补齐弹层动画及 Material 对话框正文滚动。顶栏 4/4 通过、9 张新截图，正式 x64 包保数据安装与启动通过；每个 ABI 包为 7,581,450–10,215,146 字节，ARM64 约 9.32 MB。[版本记录](docs/release-0.3.46.md)包含完整证据范围；本轮未重验 CORE 就绪，完整 Office/WPS 与性能目标继续进行。
- 已授权 APK 保存于 `resource/apk/VoyageOS_demo.apk`，静态分析脚本输出到 `resource/analysis/`。
- 静态与华为真机界面证据显示原软件更接近“桌面容器 + 特权核心 + 虚拟显示”模型，而不只是普通 `ActivityOptions.launchBounds` 多窗口启动器。
- 当前 2D 桌面提供自由窗口与规则布局；桌面和移动模式分别保存显示与桌面项目配置。
- 华为 BRQ-AN00 真机已验证：Androiddesktop 同时创建两个 `1053×469` VirtualDisplay，系统设置运行在独立 display，华为文件管理器运行在另一独立 display；对应 display 截图均出现真实 App 内容。

## 实现模块

| 文件 | 作用 |
|---|---|
| `MainActivity.kt` | Material 3 风格正常 2D 桌面容器 UI：默认横屏、默认壁纸、Dock、启动台、无边框自由窗口层、无线导引、session contract、核心脚本入口。 |
| `BorderlessDesktopWindow.kt` | 统一无边框窗口外壳：顶部中央半透明横条、最小化/全屏/关闭菜单、点外收起、拖动移动和边缘/角落连续缩放。 |
| `DesktopWallpaperDrawable.kt` | 代码绘制默认壁纸，无外部素材依赖。 |
| `DefaultAppIconDrawable.kt` | 代码绘制 fallback 默认图标；可解析包名优先使用系统真实应用图标。 |
| `WirelessDebugGuide.kt` | 完整无线调试、ADB pairing/connect、授权、shell core 和验证命令导引。 |
| `EmbeddedAppSurfaceView.kt` | SurfaceView + VirtualDisplay 会话槽，尝试通过 privileged core 启动目标 App 并转发点击。 |
| `PrivilegedCoreClient.kt` | 认证的本机 Unix socket 客户端，连接特权核心并操作受信显示器、任务和输入。 |
| `CoreAuthTokenStore.kt` | 为特权核心生成并持久化 256-bit 随机认证令牌。 |
| `PrivilegedShellCore.kt` | 可由 app_process 启动的 shell-UID core，认证后提供 launch/tap/key 命令。 |
| `NiriStyleWindowManager.kt` | Kotlin 窗口状态 DTO 与 JNI 桥接；Rules 的滚动列、行布局及方向操作由 Rust 核心处理。 |
| `NiriWindowMotion.kt` | 窗口开关动画及移动、缩放过渡；默认 niri 动画参数见 [0.3.45 开发记录](docs/release-0.3.45.md)。 |
| `VrRuntimeDetector.kt` | VR/XR 运行时 gate：普通设备保持正常界面，VR/XR 设备切入 VR Activity。 |
| `VrDesktopActivity.kt` | VR-only 空间桌面 Activity：双目画面、漂浮窗口面板、VR Dock、核心状态面板。 |
| `VrSpatialPreviewView.kt` | VR 专用空间桌面渲染：双目画面、漂浮窗口面板、凝视准星。 |
| `Material3Tokens.kt` | Material 3 风格颜色、surface、ripple、圆角 token。 |
| `DesktopContainerModels.kt` | 桌面 App、窗口、显示模式、特权核心状态模型。 |
| `CoreSessionContracts.kt` | 特权核心会话、显示 Surface、输入桥接和窗口生命周期契约。 |
| `ContainerCorePlanner.kt` | 无线调试、Shizuku/ADB core、虚拟显示、输入转发的架构说明与命令规划。 |
| `DesktopModeController.kt` | 探测外接显示、输入设备、freeform 特性、Huawei/Honor ROM 特征和 global settings。 |
| `PrivilegedCommandPlanner.kt` | ADB windowingMode/bounds 级验证命令规划。 |
| `AdbPermissionDiagnostics.kt` | 检测悬浮窗、使用情况访问、`WRITE_SECURE_SETTINGS`，生成 ADB 授权命令。 |

## 窗口布局与操作

```text
1. Dock 或启动台打开 App；Rules 模式按滚动列与列内行组织窗口，Freeform 模式使用自由窗口。
2. 桌面模式使用带标题和最小化 / 最大化 / 关闭按钮的标准标题栏；移动模式可使用半透明操作横条。
3. 点击操作横条弹出“最小化 / 全屏 / 关闭”；点击菜单之外区域自动收起。
4. Freeform 模式可拖动标题栏或操作横条移动窗口；Rules 模式提供列、行及方向焦点和移动操作。
5. 拖动窗口四边或四角可连续缩放；嵌入 App 的 VirtualDisplay Surface 会随窗口尺寸变化同步调整。
6. 最小化窗口仍保留在 Dock 中，点击对应 Dock 项可恢复并置顶；全屏再次触发可恢复到原 bounds。
7. 普通 2D 界面不显示 VR 入口；VR/XR 设备自动进入 VR-only 空间桌面。
8. 默认横屏，桌面背景由代码绘制；默认图标优先读取系统 App 图标，缺失时生成 fallback 图标。
9. Dock 的“无线导引”提供从开发者选项、adb pair/connect 到 shell core、dumpsys 验证的完整流程。
```


## 构建

Release 构建与签名：

```powershell
cd D:\vibecoding\project\Androiddesktop
# 仅首次或全新开发机执行；初始化后请安全备份 app/signing 下的本地签名材料
.\command\Initialize-ReleaseSigning.ps1
& D:\vibecoding\project\codex-desktop-keeper\command\Invoke-LowMemoryBuild.ps1 `
  -Executable (Get-Command pwsh).Source `
  -Arguments @('-NoProfile', '-File', 'D:\vibecoding\project\Androiddesktop\command\Build-Release.ps1') `
  -WorkingDirectory D:\vibecoding\project\Androiddesktop
```

产物路径：

```text
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-arm64-v8a.apk
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-armeabi-v7a.apk
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-x86_64.apk
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-x86.apk
```

首次构建前只执行一次 `.\command\Initialize-ReleaseSigning.ps1`，它会在 `app/signing/` 创建固定的 `androiddesktop-release.jks` 与 `release.local.properties`；两者都被 `.gitignore` 排除，必须一起安全备份。`Build-Release.ps1` 绝不会自动生成替代密钥：任一文件缺失会直接失败，避免版本之间随机换签。也可通过 `ANDROIDDESKTOP_KEYSTORE`、`ANDROIDDESKTOP_KEY_ALIAS`、`ANDROIDDESKTOP_KEYSTORE_PASS`、`ANDROIDDESKTOP_KEY_PASS` 显式覆盖本地签名配置。

## 原理边界

- `DisplayManager.createVirtualDisplay()` 可以创建虚拟显示，并把虚拟显示内容渲染到调用方提供的 `Surface`；但普通 App 创建的虚拟显示不等于可以任意托管其他 App 的 Activity。
- `ActivityOptions.setLaunchDisplayId()` 可以请求把 Activity 启动到指定 display，但系统会根据 display 权限、Activity 策略和 ROM 策略决定是否允许。
- Shizuku 的价值在于让普通 App 通过一个由 adb/root 权限启动的 Java 进程调用系统 API；本工程参考 [Shizuku API UserService 示例](https://github.com/RikkaApps/Shizuku-API/blob/master/demo/src/main/java/rikka/shizuku/demo/service/UserService.java)（Apache-2.0），由 UserService 持有异步核心启动，界面观察超时后继续等待真实认证就绪。
- 参考 [ShizukuRemoteProcess](https://github.com/RikkaApps/Shizuku-API/blob/master/api/src/main/java/rikka/shizuku/ShizukuRemoteProcess.java)（Apache-2.0）的 Binder 文件描述符传递方式：Shizuku UserService 连接并验证核心 socket 的特权 UID，再传递 ParcelFileDescriptor；控制、输入与画面流均使用该连接，适用于禁止普通应用直接连接 shell socket 的 SELinux 系统。传递后读写不经过逐帧 Binder 转发。
- 窗口任务归属使用 AOSP [ITaskStackListener](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/core/java/android/app/ITaskStackListener.aidl)（Apache-2.0）的显示变更和移除事件：只按已创建任务的 ID 恢复所属 VirtualDisplay，显式移出与关闭解除归属，不按包名抢占其他任务，也不轮询整个桌面。
- 真实应用显示参考 [scrcpy NewDisplayCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/NewDisplayCapture.java)（Apache-2.0）与 [AOSP DisplayManagerService](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/services/core/java/com/android/server/display/DisplayManagerService.java)（Apache-2.0）的显示标志与权限规则；按身份权限选择 trusted 或 public own-content 显示，权限和画面验证记录见 [shell-display.md](docs/desktop-upgrade/shell-display.md)。
- 正式 Office 入口使用自研核心，可编辑 DOCX/ODT；XLSX 提供表格窗口、单元格与公式输入、剪贴板、撤销重做、保存重开，以及选区格式创作、日期和错误值显示、行高列宽、隐藏状态和独立工作表缩放。完整工作表结构操作及排版仍在开发，PPTX/PPT/PDF/ODS/ODP 没有生产编辑路径。文件模型与 ZIP/XML 依赖来源见 [self-office.md](docs/desktop-upgrade/self-office.md)；XLSX 的实现与开源参考见 [xlsx.md](docs/self-office/xlsx.md)。当前验证见 [0.3.52 版本记录](docs/release-0.3.52.md)；WPS 级完整功能尚未完成。
- 自研段落增删参考 [docx-rs Document::add_paragraph](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/document.rs)（MIT）的文档子节点顺序；本工程按原 XML 的父容器与字节位置插入/删除，保留 DOCX 末尾 section 属性、单元格/文本框末段属性，并以 OOXML/ODF 原生元素输出空格、Tab 和换行，没有引入成品 Office 引擎。
- 自研有序内容项参考 [docx-rs RunChild](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/run.rs)（MIT）的 Tab、定位 Tab、换行及连字符分类；Rust 保留文字 run 索引，并提供逻辑文本与 UTF-16 偏移。该数据模型与 Android 接入状态见 [self-office.md](docs/desktop-upgrade/self-office.md)。
- 自研单段 UTF-16 范围替换参考 Apache POI [XWPFParagraph](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFParagraph.java) 的 `TextSegment` 与 `searchText` 按字符跨 run 定位思路（Apache-2.0）；本工程只对原 XML 生成局部字节 patch，没有新增依赖。
- 顶栏和 Dock 的有界背景模糊参照 [Dimezis/BlurView 3.2.0](https://github.com/Dimezis/BlurView/tree/version-3.2.0)（Apache-2.0）采样、噪声与叠色顺序，在 Android RenderNode/RenderEffect 上将离屏区域裁到控件与模糊边缘，避免每枚胶囊重复模糊全屏。
- 特权核心的 UNIX 连接依据 [AOSP Android 12 LocalSocket](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r34/core/java/android/net/LocalSocket.java)（Apache-2.0）的 bind/connect/FD 语义，在连接阶段使用非阻塞标志，连接成功后恢复原标志与既有读取超时，避免旧核心监听队列满时卡在连接阶段。
- 真正的 App 内桌面窗口需要同时解决：显示会话创建、目标任务启动、Surface 显示、窗口管理、输入坐标映射、焦点/键盘、生命周期和权限提示。

## 使用方向

1. 打开 App 后默认横屏进入 Material 3 风格正常 2D 桌面容器。
2. 点击 Dock 或启动台选择目标应用；窗口按当前 Rules 或 Freeform 模式打开。
3. 拖动标题栏或操作横条移动窗口；标题栏按钮或横条菜单提供最小化 / 全屏 / 关闭。
4. 拖动窗口边缘或角落连续调整尺寸；最小化后可从 Dock 点击对应应用恢复。
5. 点击“无线导引”查看并复制完整无线调试、shell core 和验证命令。


## 开源来源与复用

实现前先核对 GitHub 上的现有方案；下表记录实际引入的依赖，以及借鉴其流程后在本工程实现的逻辑。具体第三方文件继续遵循各自的许可和版权声明。

| 来源 | 复用或借鉴范围 | 许可 |
| --- | --- | --- |
| [zip-rs/zip2](https://github.com/zip-rs/zip2)、[extract.rs](https://github.com/zip-rs/zip2/blob/master/examples/extract.rs) | 复用工程已有 ZIP 依赖，实现压缩、目录浏览、条目打开和解压；参考逐项读取及 `enclosed_name` 路径限制，目标文件使用排他提交 | MIT |
| [AOSP ApiDemos PresentationActivity](https://github.com/aosp-mirror/platform_development/blob/master/samples/ApiDemos/src/com/example/android/apis/app/PresentationActivity.java) | 参考外接显示器发现与 Presentation 生命周期；本工程复用自有 Shell 镜像及 AVC 解码，将完整桌面输出到目标 Surface | Apache-2.0 |
| [ProseMirror domcoords.ts](https://github.com/ProseMirror/prosemirror-view/blob/master/src/domcoords.ts) | 参考以内容节点前后坐标差恢复滚动位置；本工程针对 Android WebView 的 CSS zoom 使用单锚点位移校准并保留段落虚拟化 | MIT |
| Chromium [HTMLDialogElement](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/html/html_dialog_element.cc) | 核对 `close` 事件排入动画帧队列的时序；自研 Office 仅在逻辑选区仍等于对话框旧快照时恢复，避免覆盖后来设置的查找选区，未复制其实现 | 该文件为 BSD-2-Clause |
| AOSP [TypedValue](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/util/TypedValue.java) | SP 与像素转换参考；`deriveDimension` 从上一档指标恢复字号，`applyDimension` 使用当前指标及系统字体缩放曲线，避免旧 View 资源再次参与换算 | Apache-2.0 |
| AOSP [Drawable.ConstantState](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/graphics/java/android/graphics/drawable/Drawable.java) | 按 `newDrawable(Resources)` 与 `mutate()` 的所有权规则，为顶栏、窗口标题、Dock 和设置图标创建独立实例；缓存继续共享图标像素，避免边界、透明度与回调互相污染 | Apache-2.0 |
| AOSP [ViewGroup](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/ViewGroup.java) | 参考平台按 Z 和子视图顺序处理绘制及触摸分发的规则，同步窗口顺序与 elevation，实现普通窗口点击置顶并保留弹窗层 | Apache-2.0 |
| scrcpy [CleanUp](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/CleanUp.java) | 保存和恢复系统设置的通用生命周期参考；本工程自行维护字体覆盖记录，当前系统值已被外部修改时保留新手机值 | Apache-2.0 |
| [Taskbar](https://github.com/farmerbb/Taskbar) | Android 桌面入口与窗口能力组织方式的参考 | Apache-2.0 |
| YaLTeR/niri：[scrolling.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/scrolling.rs)、[floating.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/floating.rs)、[opening_window.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/opening_window.rs)、[closing_window.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/closing_window.rs)、[animations.rs](https://github.com/YaLTeR/niri/blob/main/niri-config/src/animations.rs)、[spring.rs](https://github.com/YaLTeR/niri/blob/main/src/animation/spring.rs) | 滚动布局、浮动窗口方向选择（主轴正距离最小）、窗口开关行为与弹簧动画公式的参考；本工程自行实现，未复制 GPL 源码 | GPL-3.0-or-later（参考项目） |
| DMS（DankMaterialShell，官方仓库现为 Dux Modular Shell）：[OverflowLayout.js](https://github.com/duxlabs-dev/dux-shell/blob/master/quickshell/Modules/DBar/OverflowLayout.js)、[DBarContent.qml](https://github.com/duxlabs-dev/dux-shell/blob/master/quickshell/Modules/DBar/DBarContent.qml)、[CenterLayout.js](https://github.com/duxlabs-dev/dux-shell/blob/master/quickshell/Modules/DBar/CenterLayout.js)、[BarMetrics.qml](https://github.com/duxlabs-dev/dux-shell/blob/master/quickshell/Modules/DBar/BarMetrics.qml)、[Theme.qml](https://github.com/duxlabs-dev/dux-shell/blob/master/quickshell/Common/Theme.qml) | 顶栏按安全内容宽度分配区域、保留边距、中央避让与按优先级溢出，并参考 48dp 触达区与较薄胶囊表面分离的设计；Android 顶栏自行实现，不引入 Quickshell 或 Go 运行时。具体运行验收见 [0.3.45 版本记录](docs/release-0.3.45.md) | [MIT](https://github.com/duxlabs-dev/dux-shell/blob/master/LICENSE) |
| AndroidX [RecyclerView 示例](https://github.com/android/views-widgets-samples/blob/main/RecyclerView/Application/src/main/java/com/example/android/recyclerview/CustomAdapter.java) / [ListAdapter](https://github.com/androidx/androidx/blob/androidx-main/recyclerview/recyclerview/src/main/java/androidx/recyclerview/widget/ListAdapter.java) | ZIP 创建选择、包内浏览和解压目录使用现有 RecyclerView 复用可见行，按路径保存复选状态；直接子目录单遍投影后排序 | Apache-2.0 |
| tempfile [NamedTempFile](https://github.com/Stebalien/tempfile/blob/v3.27.0/src/file/mod.rs) / [Unix 提交](https://github.com/Stebalien/tempfile/blob/v3.27.0/src/file/imp/unix.rs) / AOSP [FuseDaemon](https://github.com/aosp-mirror/platform_packages_providers_mediaprovider/blob/master/jni/FuseDaemon.cpp) | 核对临时文件、写入描述符及共享存储提交的生命周期；ZIP 创建和解压在关闭临时写入文件后，使用原有排他提交保护已存在目标 | MIT / Apache-2.0；AOSP Apache-2.0 |
| AndroidX Macrobenchmark [JankCollectionHelper](https://github.com/androidx/androidx/blob/androidx-main/benchmark/benchmark-macro/src/main/java/androidx/benchmark/macro/JankCollectionHelper.java) | 正式包窗口测量脚本参考 `gfxinfo framestats` 的采集与有效帧筛选；每段窗口操作单独重置和采样，界面状态检查在采样段外执行，宿主 UI 帧与远程视频帧分别记录 | Apache-2.0 |
| Perfetto [scheduling.cfg](https://github.com/google/perfetto/blob/main/test/configs/scheduling.cfg) / [atrace.cfg](https://github.com/google/perfetto/blob/main/test/configs/atrace.cfg) | 受控窗口测量的调度和 Android 图形事件配置参考；保留原始轨迹，由官方 Trace Processor 分析主线程、RenderThread 和帧事件 | Apache-2.0 |
| scrcpy [Controller](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/control/Controller.java) / [ScreenCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/ScreenCapture.java) | 远控鼠标按钮序列、双轴滚轮、主显示器镜像和坐标映射的实现参考；接入与验收状态见[远控输入](docs/desktop-upgrade/remote-input.md) | Apache-2.0 |
| scrcpy [SurfaceEncoder](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java) / [DisplayMonitor](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/display/DisplayMonitor.java) / AOSP [MediaCodec](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/media/java/android/media/MediaCodec.java) / [LocalSocket JNI](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/jni/android_net_LocalSocketImpl.cpp) | MediaCodec 使用 100 ms 静帧重复参数；镜像尺寸或旋转变化时按 scrcpy 的捕获重置生命周期重建镜像 VirtualDisplay 并复用固定视频 Surface。独立应用窗口明显 resize 时，按 `configure → createInputSurface → start` 和 `stop/reset → surface.release` 生命周期重建编码器，保留同一 display、任务和流 socket，再请求关键帧；宿主按返回的新宽高重连 decoder 并重新确认可见首帧。AOSP MediaCodec 的 csd 先于帧、格式变化与 buffer 释放约束用于编码代次（generation）约束，阻止旧编码线程在重置后写回旧 config 或发送 packet。网关本地流采用阻塞读取，由接管与释放显式关闭，避免将本地 Socket 超时当作断开 | Apache-2.0 |
| [AOSP Launcher3 / Lawnchair DragController](https://github.com/Goooler/LawnchairRelease/blob/trunk/src/com/android/launcher3/dragndrop/DragController.java) | 拖动来源、目标命中及结束时提交的流程参考；文件跨窗口拖放使用 Android `startDragAndDrop`、`DragEvent` 和原生拖动阴影 | 所参考文件标注 Apache-2.0 |
| AOSP [PixelCopy.java](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/graphics/java/android/view/PixelCopy.java) / [SurfaceView.java](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/SurfaceView.java) | 独立 Surface 像素异步复制并合成窗口预览；占位帧按会话绑定不可变键，复用同一缓存预算；最小化取得画面后隐藏，过期解码代次不写回 | Apache-2.0 |
| [AOSP ViewGroup](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/ViewGroup.java) | 核对原生拖放按最上层可接收子树分发的规则；桌面文件使用独立的透明拖放目标层，避开文件窗口输入框截获 | Apache-2.0 |
| AOSP [ContentProvider](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/content/ContentProvider.java) / [UriGrantsManagerService](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/uri/UriGrantsManagerService.java) / [ActivityStarter](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/wm/ActivityStarter.java) | 窗口文件投放复用平台内容提供器、精确包授权和特权 Activity 启动；独立 URI 路径由窗口生命周期回收，直接读取源文件 | Apache-2.0 |
| Lawnchair [TaskbarModelCallbacks](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/taskbar/TaskbarModelCallbacks.java) / [TaskbarView](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/taskbar/TaskbarView.java) | 包与 Android 用户联合身份、固定与运行项分组、按身份复用 Dock 视图的流程参考；本工程分组规则由 Rust 执行 | 所参考文件标注 Apache-2.0 |
| Lawnchair [PackageUserKey](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/util/PackageUserKey.java) | 包名与 Android 用户共同决定应用身份的规则参考；本工程以 `package@userId` 贯穿桌面记录、工作台与顶栏，旧记录在存储边界一次迁移 | 所参考文件标注 Apache-2.0 |
| Lawnchair [WidgetAddFlowHandler](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/widget/WidgetAddFlowHandler.java) / [Launcher](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/Launcher.java) | 系统 AppWidget 绑定与配置流程参考：首次配置取消释放新 ID，可选配置同时检查 OPTIONAL 与 RECONFIGURABLE；真实内容由 Android AppWidgetHostView 承载 | 所参考文件标注 Apache-2.0 |
| AOSP [AppWidgetHost](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/appwidget/AppWidgetHost.java) / [AppWidgetHostView](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/appwidget/AppWidgetHostView.java) | 按平台 Context 创建外部 RemoteViews，避免宿主 AppCompat inflater 将普通 Button 替换为 MaterialButton；新视图复制当前 DPI 与文字配置 | Apache-2.0 |
| [AOSP AtomicFile](https://github.com/aosp-mirror/platform_frameworks_base/blob/1cdfff555f4a21f71ccc978290e2e212e2f8b168/core/java/android/util/AtomicFile.java#L149-L184) / [Lawnchair IconCache](https://github.com/LawnchairLauncher/lawnchair/blob/85335d904a1c8b9790e40c581226684c59166297/src/com/android/launcher3/icons/IconCache.java#L272-L279) | 启动台图标与元数据缓存的原子提交和后台写入职责参考；本工程用进程共享文件锁串行提交，压缩在锁外执行，自定义图标跳过系统图标比较 | 所参考文件标注 Apache-2.0 |
| [AOSP UserHandle](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/os/UserHandle.java) | 按公开 Parcelable 的单整数格式读取组件提供方所属 Android 用户；保留系统用户身份用于绑定和重建 | Apache-2.0 |
| [Lightning Browser TabPager](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/browser/tab/TabPager.kt) | 保留并重新挂载同一个 WebView 的标签移交流程参考；项目自行管理标签与窗口状态 | MPL-2.0 |
| Lightning Browser [BookmarkRepository](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/database/bookmark/BookmarkRepository.kt) / [HistoryRepository](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/database/history/HistoryRepository.kt) | 按 URL 更新收藏、记录重复访问、按标题和地址搜索的职责参考；本工程由 Rust 处理集合规则，Android 单线程持有 AtomicFile | MPL-2.0 |
| [Lightning Browser 下载流程](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/download/DefaultFileDownloader.kt) | Cookie / User-Agent 传递、文件名推断和 Android DownloadManager 的用法参考；下载状态由系统保存 | MPL-2.0 |
| [Material Components Android](https://github.com/material-components/material-components-android) | Material 控件、下拉栏及文件标签 `TabLayout`；参考 `ExtendedFloatingActionButton` 的取消标记，避免反转动画执行过期的隐藏回调 | Apache-2.0 |
| [AndroidX Media3 1.9.1](https://github.com/androidx/media/tree/1.9.1) | 播放器、同一 `Composition` 的视频剪辑预览和导出、编码与效果接口 | Apache-2.0 |
| Flutter [AppLifecycleListener](https://github.com/flutter/flutter/blob/master/packages/flutter/lib/src/widgets/app_lifecycle_listener.dart) | Windows 客户端根据窗口可见生命周期暂停和恢复设备发现订阅，并在页面销毁时注销监听 | BSD-3-Clause |
| Flutter [HardwareKeyboard](https://github.com/flutter/flutter/blob/master/packages/flutter/lib/src/services/hardware_keyboard.dart) | 按框架全局按键处理器契约转发已捕获的远程输入，避免子 Focus 消耗事件；失焦或退出控制时释放输入，销毁时注销处理器 | BSD-3-Clause |
| [leanflutter/window_manager](https://github.com/leanflutter/window_manager) | Windows 原生真全屏切换流程参考：保存与恢复窗口样式、扩展样式与放置信息（`WINDOWPLACEMENT`），通过 `MonitorFromWindow` 覆盖监视器尺寸无边框全屏，在 `WM_GETMINMAXINFO` 使用监视器相对原点 (0,0) 移除尺寸跟踪约束，并在全屏 DPI 改变时保持监视器全屏边界与引擎缩放更新 | MIT |
| [mdns-sd 查询示例](https://github.com/keepsimple1/mdns-sd/blob/main/examples/query.rs) | 核对自动发现的解析与移除生命周期；本工程将手动直连地址独立保留到客户端退出，自动发现仍使用短租期，避免输入配对码期间丢失候选或覆盖 NAT 地址 | Apache-2.0 或 MIT |
| CMake [CMAKE_GENERATOR_INSTANCE](https://github.com/Kitware/CMake/blob/master/Help/variable/CMAKE_GENERATOR_INSTANCE.rst) / [InstallRequiredSystemLibraries](https://github.com/Kitware/CMake/blob/master/Modules/InstallRequiredSystemLibraries.cmake) | 便携 Visual Studio 使用安装路径和版本选择实例，按官方缓存约束重新配置现有构建目录；Debug UCRT 从同一 Windows SDK 复制到开发运行目录 | BSD-3-Clause |
| [AOSP TextureView](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/TextureView.java) | 按平台 `getBitmap(width, height)` 契约获取缩放后的视频层，再组合本窗口内容，避免软件 Canvas 黑帧或截入其他窗口 | Apache-2.0 |
| [uCrop](https://github.com/Yalantis/uCrop) | 图片变换与裁剪坐标逻辑参考；本工程用 Android Matrix、原图区域解码及 AndroidX ExifInterface 实现编辑与输出 | Apache-2.0 |
| [Grafika EncodeAndMux](https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/EncodeAndMuxActivity.java) | 真实 AVC/EGL 测试视频的编码器排空与 MP4 封装流程 | Apache-2.0 |
| [Material Design Icons](https://github.com/google/material-design-icons) | 编辑动作与桌面文件类别的标准矢量图标 | Apache-2.0 |
| [jni-rs 0.21.1 example/mylib](https://github.com/jni-rs/jni-rs/blob/v0.21.1/example/mylib/src/lib.rs) | 自研 Office 的 `JNIEnv`、`JString`、system ABI 和释放入口用法参考；本工程使用 Rust 注册表句柄及每文档锁，不使用示例中的裸指针句柄 | MIT OR Apache-2.0 |
| [Apache POI XWPFParagraph](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFParagraph.java) | `TextSegment` 与 `searchText` 的按字符、跨 run 定位思路参考；本工程自行实现单段 UTF-16 范围到 XML 局部 patch 的映射 | Apache-2.0 |
| [Apache POI XWPFStyles](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFStyles.java) | 自研有效文字样式的 `basedOn` 引用链遍历思路参考；本工程自行合并 DOCX/ODT 默认、继承与直接格式，不将 `next` 或 `link` 当作继承关系，没有新增依赖 | Apache-2.0 |
| docx-rs [ParagraphProperty](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/paragraph_property.rs)、[LineSpacing](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/line_spacing.rs) 与 [Indent](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/indent.rs) | 自研段落属性、twips/字符单位与行距规则的数据结构参考；按原 XML 属性级联后计算格式 | MIT |
图片和视频编辑行为、限制与实际输出验证见[内置媒体编辑器](docs/desktop-upgrade/media-editors.md)。

ODT 段落长度与百分比按 [OASIS ODF 1.3 schema](https://docs.oasis-open.org/office/OpenDocument/v1.3/os/schemas/OpenDocument-v1.3-schema.rng) 核对。项目不打包或调用 LibreOffice，继续沿用已有的 XML/ZIP 依赖。

模式动画的过期请求处理参考 [Lawnchair StateManager](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/statemanager/StateManager.java)（Apache-2.0）在立即状态切换前取消动画、用 `changeId` 忽略旧延迟任务的逻辑。本工程复用已有的截图代次失效机制，阻止过时的 PixelCopy 回调重新应用 DPI；没有引入 Lawnchair 运行库或复制其代码。

首帧绘制前截图的同步异常按 [AOSP PixelCopy](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/graphics/java/android/view/PixelCopy.java) 的 Surface 前置条件处理；真机已复现无 backing Surface 时抛出 `IllegalArgumentException`，此时沿用既有截图失败路径直接应用所选模式，避免模式更新中断。

自研 Office 撤销/重做参考 [evenorog/undo Record](https://github.com/evenorog/undo/blob/master/src/record.rs)（Apache-2.0）的线性命令历史、保存点和新编辑清除重做分支的逻辑。本工程使用文字改动片段、结构缓存检查点及单元格检查点实现，不引入该库，也不在每次输入时复制整篇文档；接口与验证见 [self-office-undo.md](docs/desktop-upgrade/self-office-undo.md)。

XLSX 输入所有权参考 [calamine `Xlsx<RS>`](https://github.com/tafia/calamine/blob/master/src/xlsx/mod.rs)（MIT）持有 ZIP 输入的边界；包缓存复用本工程 DOCX 的不可变字节方案，修复另存为后原文件删除或被替换导致的保存失败及条目混用，见 [xlsx.md](docs/self-office/xlsx.md)。

XLSX 单元格写回参照 [Open XML SDK SpreadsheetML schema](https://github.com/dotnet/Open-XML-SDK/blob/main/data/schemas/schemas_openxmlformats_org_spreadsheetml_2006_main.json)（MIT）的 `CT_Cell` 属性和子节点顺序，复查 [umya-spreadsheet Cell](https://github.com/MathNya/umya-spreadsheet/blob/master/src/structs/cell.rs)（MIT）的读写分层；本工程以原 XML 范围编辑保留元数据、外来属性和扩展内容，按有效父级命名空间生成行与单元格，无新增依赖，详见 [xlsx.md](docs/self-office/xlsx.md)。

自研 DOCX/ODT 选区文字格式参考 [docx-rs RunProperty](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/run_property.rs)（MIT）的文字属性、半磅字号与复杂脚本配对；本工程自行按 UTF-16 选区拆分原生 run/控制元素，在 ODT 创建或复用自动样式与字体声明，并接入文件会话撤销和 JSON/JNI，见 [self-office-formatting.md](docs/desktop-upgrade/self-office-formatting.md)。

自研编辑界面的组合输入生命周期参考 [ProseMirror input.ts](https://github.com/ProseMirror/prosemirror-view/blob/master/src/input.ts)（MIT）在组合期间保留 DOM、结束后再提交和刷新选区的逻辑。本工程自行实现 DOM 到段落／UTF-16 锚点的转换、输入队列与局部刷新，不引入 ProseMirror 运行库。当前代码及浏览器、Android 验证边界见 [自研编辑界面](docs/desktop-upgrade/self-office-editor.md)。

自研编辑器的宿主 DPI 适配核对 Chromium 的 [ViewportDescription](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/page/viewport_description.cc) 和 [HTMLMetaElement](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/html/html_meta_element.cc)（BSD 风格许可证）的视口宽度与初始缩放处理。界面按宿主物理宽度／目标密度设置 CSS 视口，按目标密度／WebView DPR 设置缩放，独立处理工具栏文字比例与文档点字号；未引入新运行库。

窄屏文档功能测试依据 Chromium [ViewAndroid::OnSizeChangedInternal](https://github.com/chromium/chromium/blob/main/ui/android/view_android.cc#L654-L656)（BSD 风格许可证）的整数 DIP 向上取整规则选择系统密度夹具，精确验证 320 CSS 像素的图片与表格对话框；桌面/移动 DPI 与文字配置使用独立测试验证。

自研 DOCX 表格、文本框和媒体关系参考 [mammoth.js body-reader](https://github.com/mwilliamson/mammoth.js/blob/master/lib/docx/body-reader.js) 与 [relationships-reader](https://github.com/mwilliamson/mammoth.js/blob/master/lib/docx/relationships-reader.js)（[BSD-2-Clause](https://github.com/mwilliamson/mammoth.js/blob/master/LICENSE)），合并单元格的 gridSpan/vMerge 语义及内嵌图片参考 [python-docx table](https://github.com/python-openxml/python-docx/blob/master/src/docx/table.py) 和 [shape](https://github.com/python-openxml/python-docx/blob/master/src/docx/shape.py)（[MIT](https://github.com/python-openxml/python-docx/blob/master/LICENSE)）。ODT 表格与 covered cell 参照 [odfpy](https://github.com/eea/odfpy) 的 ODF 结构语义（[Apache-2.0 或 GPL-2.0-or-later](https://github.com/eea/odfpy#redistribution-license)，仅阅读语义，未复制代码）。图片编辑采用 [ProseMirror Node.nodeSize](https://github.com/ProseMirror/prosemirror-model/blob/master/src/node.ts)（MIT）的叶节点占一个位置的原则，以 U+FFFC 表达图片原子。本工程自行实现 XML 结构树、图片引用及 UTF-16 编辑，没有引入这些项目的运行库；实现和验证边界见 [自研编辑界面](docs/desktop-upgrade/self-office-editor.md)。

自研表格与图片创作继续核对 [python-docx 表格 XML](https://github.com/python-openxml/python-docx/blob/master/src/docx/oxml/table.py) 和 [图片 XML](https://github.com/python-openxml/python-docx/blob/master/src/docx/oxml/shape.py)（MIT）的元素顺序、关系和几何尺寸，接口与当前验收状态见[自研文档创作](docs/desktop-upgrade/self-office-authoring.md)。Dock 神奇效果的动态网格绘制核对 [AOSP View](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/View.java) 与 [RenderProperties](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/libs/hwui/RenderProperties.h)（Apache-2.0）的硬件图层缓存规则；每帧变化的网格直接使用硬件 Canvas，预览按目标控件像素捕获，窗口动画保留原快照尺寸。

XLSX 批量视口的错误码与空工作表范围表达参考 [calamine `CellErrorType` 与 `Range`](https://github.com/tafia/calamine/blob/master/src/lib.rs#L135)（MIT），未新增依赖。

XLSX TSV 引号、双引号转义及 CRLF 处理参考 [rust-csv 的 reader](https://github.com/BurntSushi/rust-csv/blob/master/csv-core/src/reader.rs) 与 [writer](https://github.com/BurntSushi/rust-csv/blob/master/csv-core/src/writer.rs)（MIT），未引入新依赖。

表格界面的视口、Canvas 网格与活动输入框分层参考 [x-spreadsheet](https://github.com/myliang/x-spreadsheet)（MIT）；实现保留 Rust 单一工作簿状态与批量桥接，未打包该编辑器或新增前端依赖。

XLSX 主题色、HSL 色调和样式读取参考 [calamine 样式解析](https://github.com/tafia/calamine/blob/master/src/xlsx/style_parser.rs)（MIT）；日期和错误类型处理参考 [calamine 单元格读取](https://github.com/tafia/calamine/blob/master/src/xlsx/cells_reader.rs)（MIT），未新增依赖。

XLSX 选区格式写入参考 [ExcelJS 样式表](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/style/styles-xform.js) 与 [XF 写入](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/style/style-xform.js)（MIT）的字体、填充、数字格式及 XF 复用；元素顺序按 [Open XML SDK SpreadsheetML schema](https://github.com/dotnet/Open-XML-SDK/blob/main/data/schemas/schemas_openxmlformats_org_spreadsheetml_2006_main.json)（MIT）核对。本工程自行补丁原 XML，以范围差量记录撤销，保留无关样式、公式缓存和工作簿部件，未新增依赖。

XLSX 行高、列宽与隐藏状态的文件结构参考 [ExcelJS RowXform](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/sheet/row-xform.js) 和 [ColXform](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/sheet/col-xform.js)（MIT）；重叠列定义参考 [Apache POI ColumnHelper](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xssf/usermodel/helpers/ColumnHelper.java)（Apache-2.0）按后续明确属性覆盖、其余继承的处理。尺寸模型与历史由 Rust 持有，界面沿用 x-spreadsheet 的视口分层思路，以实际 Normal 字体测量投影原生尺寸，未新增依赖。

窗口边缘触摸参考 [AOSP Android 15 ViewGroup.dispatchTouchEvent](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/view/ViewGroup.java#L2622)（Apache-2.0）的移动拦截、`requestDisallowInterceptTouchEvent` 与子视图取消语义：短按继续送达内容，识别到越过系统阈值的法向拖动后，由平台取消子触摸并接管缩放。

## License

本项目自有源码使用 Apache-2.0；第三方组件按上述来源及随包许可证分发。
