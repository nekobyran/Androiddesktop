# Androiddesktop

Androiddesktop 是开发中�?Android 桌面工作区。Kotlin 处理 Android 界面与生命周期，Rust 负责窗口、桌面项目、配置及协议等核心规则。桌面模式使用独�?DPI、字号和标准窗口标题栏；移动模式保留独立缩放与图标网格。内置文件、浏览器、文档、表格、图片、音乐、视频和文本应用由同一窗口系统管理。图片支持实际编辑与原图副本导出，视频支持基础剪辑�?MP4 导出。完整升级仍在推进，实际完成范围及运行证据以[验收记录](docs/desktop-upgrade/verification.md)为准�?

> 普�?Android 三方应用的跨显示器启动受系统权限限制。本项目使用用户授权的特权核心创建真�?`VirtualDisplay`：有对应权限时使�?trusted 显示，普�?shell 身份使用 public own-content 显示，向对应显示器转发输入和真实画面。当前控制与本机画面通道通过已认证的 Unix socket 连接。配置档数量、Root、无线调试和系统权限能力取决于设备实际授权�?

媒体信息读取使用 Android 平台 `MediaMetadataRetriever` �?`MediaExtractor`；实现参�?AOSP 开源源码：[MediaMetadataRetriever](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/media/java/android/media/MediaMetadataRetriever.java)、[MediaExtractor](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/media/java/android/media/MediaExtractor.java)（Apache-2.0）。命令及返回字段�?[NEKO 离线 API 文档](docs/NEKO-Terminal-and-Agent.md#媒体信息)�?

打开文件使用自有文件管理器的目录、导航与权限界面，单文件选择参�?[AOSP DocumentsUI PickActivity](https://github.com/LineageOS/android_packages_apps_DocumentsUI/blob/lineage-22.2/src/com/android/documentsui/picker/PickActivity.java)（Apache-2.0）。另存窗口参考工作区 FlutterDesign �?`AppFilePickerButton`；文件夹、位置和选中图标使用 [Google Material Design Icons](https://github.com/google/material-design-icons)（Apache-2.0）�?

hegimi 设置可搜索模型、账号、个性化和扩展。已连接服务可一键获取模型，逐模型设置上下文窗口和图片输入。聊天输入区显示本轮上下文用量，标明服务提供的估算或缺失值。选择的图片由文件管理器打开，随后作为所选模型的图片输入�?

## 视频壁纸帧率

在设置的性能页开启「视频壁纸跟随片源帧率」，视频按原始时间戳播放，网页壁纸仍受目标帧率限制。关闭后视频也按目标值限帧。首次升级时，旧默认值 30 fps 启用跟随片源，其他已保存的限帧值继续生效。系统刷新率和解码性能仍会影响实际显示帧数。

## 移动 Dock 和底栏

移动模式的 Dock 沿用桌面布局和操作。要接管底栏，请在移动模式的「设置 → Dock」先开启「伪窗口」，按提示授权窗口核心，再开启「接管底栏」。两个开关默认关闭。关闭伪窗口也会关闭接管并恢复系统导航。

伪窗口让核心在虚拟显示器中承载外部应用，画面铺满移动工作区。接管栏贴住屏幕底边，桌面显示返回、主页、多任务三个按钮。应用前台会额外显示 Dock 固定应用和运行应用。长按 Dock 可调整固定项。未开启接管时仍可单独使用普通 Dock。接管范围限本桌面和它承载的窗口。

## 浏览器设置和插件

从主页或菜单打开「浏览器设置」。停用下载插件会阻止新请求，交给 Android 的已有下载仍会继续。主页支持本地图片和静音视频，可设置裁剪、遮罩、标题和快捷入口。Android 12 及以上可调背景模糊。

在已打开的 HTTPS 网站选择「导入 Cookie」，选取自己的 UTF-8 Netscape cookies.txt 或 JSON 数组文件，最大 2 MiB。检查域名与有效数量后点「一键导入」，刷新网页生效。仅导入当前主机的 Secure 记录。不要把 Cookie 文件发给聊天助手或插件。JSON 记录至少包含 domain、name、value 和 secure。

打开「网站密码簿」并验证系统锁屏。在当前网站选择「保存本站账号」，手动录入账号和密码。再次访问时选中账号，点「填入本站」。只支持当前 HTTPS 来源下唯一的可见登录密码框，不自动提交。切换端口或子域名需要单独保存。可从「管理所有网站」更新或删除记录。

在 hegimi 中可要求它创建并应用一个浏览器插件，例如「给主页加一个名为 Android 的快捷入口，打开 https://developer.android.com，并将该站文字设为 125%」。安装沿用现有授权流程。浏览器清单的最小示例如下。

```json
{
  "id": "android-docs",
  "name": "Android 文档",
  "browser": {
    "shortcutTitle": "Android",
    "shortcutUrl": "https://developer.android.com",
    "siteOrigin": "https://developer.android.com",
    "textZoom": 125
  }
}
```

可另加 homeTitle 更改主页标题。站点文字大小范围为 75% 到 200%，手动设置优先。停用插件会撤销规则。插件面板脚本仍在沙箱内运行，不获得页面脚本权限。

架构参考 [DuckDuckGo Android](https://github.com/duckduckgo/Android) 的功能拆分和 [Mozilla 扩展清单](https://github.com/mozilla/gecko-dev/blob/master/toolkit/components/extensions/schemas/manifest.json) 的声明式校验。设置复用项目的 Material 3 分组、开关和下拉控件。文件格式参考 [curl Cookie 文档](https://curl.se/docs/http-cookies.html)。

## 当前结论

- 0.3.75 修复�?DOC 正文编码�?PPT 幻灯片文本提取。Android 15 文件管理器已验证压缩�?Unicode DOC 正文，以及旧 PPT 的当前版本、两页正文和翻页控件�?[0.3.75 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.75) · [逐项验收](docs/NEKO-acceptance.md)
- 0.3.74 �?Agent 桌面窗控预留独立空间，修复内�?Flutter APK 构建结束后不返回的问题。Android 15 已验�?Agent 插件更新与回退，以及自�?Web 应用调用 ASL 后端�?[0.3.74 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.74) · [逐项验收](docs/NEKO-acceptance.md)
- [0.3.73 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.73)支持单卷 RAR，并修复一�?Flutter 安装退出和内置 Web 预览。在 Android 15 签名包上验证�?RAR4／RAR5、加密归档及�?Agent 构建并打开 Flutter Web。[逐项验收](docs/NEKO-acceptance.md)
- [0.3.72 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.72)新增文件管理器的固实与加�?7z 支持、随�?Gradle Wrapper �?Android SDK 下载续传，并�?SDR 视频提供 GPU FSR EASU 空间放大。[逐项验收](docs/NEKO-acceptance.md)
- [0.3.71 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.71)更新 NEKO Agent �?Material 3 界面，桌面保留聊天侧栏，窄窗可从「聊天」展开。工具活动用灰色折叠行显示，Agent 查看过的图片可从会话中展开和放大。Android 15 实测图片发送到模型测试接口、重启后的历史恢复，以及 Shizuku 访问其他应用�?`Android/data` 子目录。[逐项验收](docs/NEKO-acceptance.md)
- [0.3.70 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.70)修复 Android 15 x86_64 �?ASW 安装时的 Alpine 硬链接错误。模拟器从受影响�?0.3.69 升级后重新运行内�?Agent 流程，通过 ASL、OpenCode、Wine �?PCL2 桌面入口校验。[逐项验收](docs/NEKO-acceptance.md)
- [0.3.69 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.69)加入 NEKO Agent 右侧工作区、可切换�?Markdown 人格和独立子代理对话。真实网页、应用窗口、终端退出状态和截图批注可从工作区查看。[两份需求清单的逐项验收](docs/NEKO-acceptance.md)
- [0.3.61 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.61)新增 Agent 一键安�?Alpine、Material 3 桌面属性，以及 Windows 客户端的 USB／局域网镜像与独立扩展屏�?
- [0.3.60 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.60)修复分身弹窗�?Linux 终端，发布四�?ABI 签名包。Alpine 内实�?OpenCode 1.19.5、缩放和退出，两个应用分身分别写入和读回各自数据。五窗循环的宿主 UI 帧时 P50 18.49 ms，P95 27.81 ms�?
- 0.3.53 开发版按手写需求清�?01�?9 集中落地桌面体验与生态能力：窗口冻结与静态末帧、Dock 与启动器图标缓存、桌面回收站与文件拖放、SVG/Material 3 图标、PDF/PPTX 内置预览、四套底栏与顶栏共享元素动效、独立任务栈的移动模式工作台、数据包更新与自有应用市场、图�?视频/HTML 壁纸、`neko` 终端与随�?Alpine/proot，以及带工具调用循环�?NEKO AGENT。版本档案见[0.3.53 版本记录](docs/release-0.3.53.md)；该档案为开发版说明，尚未发布正式包�?GitHub Release，正式包数据以发布后的验收记录为准�?
- [0.3.52 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.52)新增自研 XLSX 行高、列宽、适合内容、隐藏状态及独立�?50�?00% 工作表缩放，修复贴边按钮短按被当作窗口缩放。Rust 282/282、两项定�?Android 用例通过；正式包已从浏览器下载工作簿，完�?36 pt 大字适配、真实撤销重做�?50% 缩放和另存关闭重开。ARM64 �?9,732,008 字节（约 9.73 MB）。证据及范围见[版本记录](docs/release-0.3.52.md)和[脱敏汇总](verification/release52-20261105/summary.json)；完�?Office/WPS、其余动画和受控性能仍在推进�?
- [0.3.51 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.51)补齐自研 XLSX 选区格式编辑与保存，修正 niri 比例列宽、重复内边距�?RTL 物理坐标。Rust 276/276、三项定�?Android 用例通过；正式包经应用内 Shizuku 启动 UID 2000 核心，真实应用拖边后保持显示器和任务，双半宽窗口两轮恢复不再偏移。生产表格完成原生字�?数字格式选择及保存关闭重开。ARM64 �?9,563,989 字节（约 9.56 MB）。[版本记录](docs/release-0.3.51.md)与[脱敏汇总](verification/release51-20261105/summary.json)说明证据及性能限制；完�?Office/WPS 和实体设备复测继续进行�?
- [0.3.50 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.50)修复普通平铺与浮动窗口获得焦点后未置顶的问题，同步显示层级与触摸顺序，弹窗保持上层。两项针对�?APK 用例通过，正式包经公开设置和窗口菜单完成双向点击置顶复核，原模式与系统设置已恢复。包�?0.3.49 表格改进；ARM64 �?9.48 MB。[版本记录](docs/release-0.3.50.md)及[脱敏汇总](verification/release50-20261105/summary.json)记录证据。完�?Office/WPS、niri/DMS 动画、实体设�?CORE 与受控性能目标继续进行�?
- [0.3.49 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.49)新增外部 XLSX 基本样式、常用数�?日期格式与错误值保留，画面和剪贴板共用格式化器；白色表格纸面配合深�?Material 工具栏。Rust 272/272、两项针对�?APK 用例通过；正式包在专�?Android 15 模拟�?COLD 576ms 启动，并通过内置浏览器下载后打开实际工作簿。ARM64 �?9,482,069 字节（约 9.48 MB）。[版本记录](docs/release-0.3.49.md)与[脱敏汇总](verification/release49-20261105/summary.json)说明格式范围。完�?Office/WPS、多窗口置顶与动画、物理设�?CORE 和受控性能目标仍在进行�?
- [0.3.48 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.48)接入自研 XLSX 表格窗口，支持输入、公式、TSV 粘贴、撤销重做、保存重开及同 URI 复用；修复对话框关闭后前台丢失、单元格首字裁切，以及真实窗口缩窄再恢复时的页面放大。Rust 267/267、三个针对性的 APK 用例通过，正式包完成中文�?1120�?75�?120 真实拖边复核；ARM64 �?9,432,917 字节（约 9.43 MB）。[版本记录](docs/release-0.3.48.md)与[脱敏汇总](verification/release48-20261105/summary.json)说明范围。完�?Office/WPS、物理设�?CORE 和受控性能目标仍在进行�?
- [0.3.47 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.47)修复 Office 关闭前的输入法草稿提交，以及常显顶部 Dock 覆盖窗口标题；XLSX 核心新增稳定工作�?ID、稀疏批量计算和单格错误隔离。Rust 263/263、三�?APK 运行验证通过，正�?x64 包保数据更新�?COLD 666ms 启动；ARM64 �?9.35 MB。[版本记录](docs/release-0.3.47.md)说明验证范围；完�?Office/WPS、表格生产界面、CORE 与实体设备复测仍在进行�?
- [0.3.46 正式构建](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.46)修正顶栏安全区、大字与 RTL 对齐，按窗口事件更新运行列表，并补齐弹层动画�?Material 对话框正文滚动。顶�?4/4 通过�? 张新截图，正�?x64 包保数据安装与启动通过；每�?ABI 包为 7,581,450�?0,215,146 字节，ARM64 �?9.32 MB。[版本记录](docs/release-0.3.46.md)包含完整证据范围；本轮未重验 CORE 就绪，完�?Office/WPS 与性能目标继续进行�?
- 已授�?APK 保存�?`resource/apk/VoyageOS_demo.apk`，静态分析脚本输出到 `resource/analysis/`�?
- 静态与华为真机界面证据显示原软件更接近“桌面容�?+ 特权核心 + 虚拟显示”模型，而不只是普�?`ActivityOptions.launchBounds` 多窗口启动器�?
- 当前 2D 桌面提供自由窗口与规则布局；桌面和移动模式分别保存显示与桌面项目配置�?
- 华为 BRQ-AN00 真机已验证：Androiddesktop 同时创建两个 `1053×469` VirtualDisplay，系统设置运行在独立 display，华为文件管理器运行在另一独立 display；对�?display 截图均出现真�?App 内容�?

## 实现模块

| 文件 | 作用 |
|---|---|
| `MainActivity.kt` | Material 3 风格正常 2D 桌面容器 UI：默认横屏、默认壁纸、Dock、启动台、无边框自由窗口层、无线导引、session contract、核心脚本入口�?|
| `BorderlessDesktopWindow.kt` | 统一无边框窗口外壳：顶部中央半透明横条、最小化/全屏/关闭菜单、点外收起、拖动移动；仅移动显示模式允许边�?角落连续缩放，桌面显示模式把边缘点击与滚动交还窗口内容�?|
| `DesktopWallpaperDrawable.kt` | 代码绘制默认壁纸，无外部素材依赖�?|
| `DefaultAppIconDrawable.kt` | 代码绘制 fallback 默认图标；可解析包名优先使用系统真实应用图标�?|
| `WirelessDebugGuide.kt` | 完整无线调试、ADB pairing/connect、授权、shell core 和验证命令导引�?|
| `EmbeddedAppSurfaceView.kt` | SurfaceView + VirtualDisplay 会话槽，尝试通过 privileged core 启动目标 App 并转发点击�?|
| `PrivilegedCoreClient.kt` | 认证的本�?Unix socket 客户端，连接特权核心并操作受信显示器、任务和输入�?|
| `CoreAuthTokenStore.kt` | 为特权核心生成并持久�?256-bit 随机认证令牌�?|
| `PrivilegedShellCore.kt` | 可由 app_process 启动�?shell-UID core，认证后提供 launch/tap/key 命令�?|
| `NiriStyleWindowManager.kt` | Kotlin 窗口状�?DTO �?JNI 桥接；Rules 的滚动列、行布局及方向操作由 Rust 核心处理�?|
| `NiriWindowMotion.kt` | 窗口开关动画及移动、缩放过渡；默认 niri 动画参数�?[0.3.45 开发记录](docs/release-0.3.45.md)�?|
| `VrRuntimeDetector.kt` | VR/XR 运行�?gate：普通设备保持正常界面，VR/XR 设备切入 VR Activity�?|
| `VrDesktopActivity.kt` | VR-only 空间桌面 Activity：双目画面、漂浮窗口面板、VR Dock、核心状态面板�?|
| `VrSpatialPreviewView.kt` | VR 专用空间桌面渲染：双目画面、漂浮窗口面板、凝视准星�?|
| `Material3Tokens.kt` | Material 3 风格颜色、surface、ripple、圆�?token�?|
| `DesktopContainerModels.kt` | 桌面 App、窗口、显示模式、特权核心状态模型�?|
| `CoreSessionContracts.kt` | 特权核心会话、显�?Surface、输入桥接和窗口生命周期契约�?|
| `ContainerCorePlanner.kt` | 无线调试、Shizuku/ADB core、虚拟显示、输入转发的架构说明与命令规划�?|
| `DesktopModeController.kt` | 探测外接显示、输入设备、freeform 特性、Huawei/Honor ROM 特征�?global settings�?|
| `PrivilegedCommandPlanner.kt` | ADB windowingMode/bounds 级验证命令规划�?|
| `AdbPermissionDiagnostics.kt` | 检测悬浮窗、使用情况访问、`WRITE_SECURE_SETTINGS`，生�?ADB 授权命令�?|

## 窗口布局与操�?

```text
1. Dock 或启动台打开 App；Rules 模式按滚动列与列内行组织窗口，Freeform 模式使用自由窗口�?
2. 桌面模式使用带标题和最小化 / 最大化 / 关闭按钮的标准标题栏；移动模式可使用半透明操作横条�?
3. 点击操作横条弹出“最小化 / 全屏 / 关闭”；点击菜单之外区域自动收起�?
4. Freeform 模式可拖动标题栏或操作横条移动窗口；Rules 模式提供列、行及方向焦点和移动操作�?
5. 仅移动显示模式（Android）可拖动窗口四边或四角连续缩放；Windows 桌面显示模式忽略边缘手势，尺寸由平铺、自动布局或显式全�?还原改变。嵌�?App �?VirtualDisplay Surface 会随窗口尺寸变化同步调整�?
6. 最小化窗口仍保留在 Dock 中，点击对应 Dock 项可恢复并置顶；全屏铺满可用显示区，再次触发全屏恢复到原 bounds，退出后顶栏重新显示�?
7. 普�?2D 界面不显�?VR 入口；VR/XR 设备自动进入 VR-only 空间桌面�?
8. 默认横屏，桌面背景由代码绘制；默认图标优先读取系�?App 图标，缺失时生成 fallback 图标�?
9. Dock 的“无线导引”提供从开发者选项、adb pair/connect �?shell core、dumpsys 验证的完整流程�?
10. 桌面图标网格为实际底栏和所选方向的 Dock 预留空间，Dock 换边后按该方向的占用重算可用行列�?
```

全屏边界对照 [niri scrolling.rs](https://github.com/niri-wm/niri/blob/v25.11/src/layout/scrolling.rs) �?fullscreen 跳过工作区留白；桌面网格按底栏与 Dock 占用推导可用区域，思路�?[Lawnchair DeviceProfile](https://github.com/LawnchairLauncher/lawnchair/blob/15-dev/src/com/android/launcher3/DeviceProfile.java) �?hotseat 尺寸计算 workspace�?

在「设�?�?顶栏 �?布局模式」可选全宽或三段式。三段式的左、中、右各有独立背景，展开卡片沿对应一段的边缘衔接。两种布局共享顶栏材质与透明度。参�?[DMS 顶栏布局](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/DankBar/DankBarContent.qml) �?[DMS 顶栏设置](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/Settings/DankBarAppearanceTab.qml)�?

在桌面文件或应用图标上右键打开「属性」。名称和图标可以在属性窗口修改。文件显示所在目录和文件大小，应用显示数据目录和安装包大小。点击位置按钮可�?NEKO 文件管理器中打开该目录，实际读取权限�?Android 管理�?无线 ADB �?Root 访问受限目录时，暂存文件使用应用专属外部缓存�?[Android 应用专属存储](https://developer.android.com/training/data-storage/app-specific#external)

## Windows 远程显示

1. �?Android 端打开 Androiddesktop，确认特权核心已就绪。首次配对时，从「设�?�?远程配对」查�?6 位码�?
2. �� Windows ��ѹ Androiddesktop Remote ���������򿪿ͻ��ˡ�ͬһ���������Զ����֣����ÿͻ��˵ġ�ֱ���豸�������豸 IP��USB �����豸�����������Ӳ��� Android ������ǰ���ԣ����ߵ����豸��ִ�� adb pair / adb connect��Ȼ���ڿͻ��˵�� ADB ͼ��ѡ���豸��
3. �豸�Կ�Ƭ��ʾ�������Ƭ�������Ӳ������ޱ߿�ȫ����Ĭ�ϰ��豸ԭ���ֱ�����Դˢ���ʳ�����Э�鷢�� 0|0|0�����豸����Ĭ����ʾ�����߼��ֱ����뵱ǰˢ���ʣ���H.264 �������� 40 Mbps�������豸�������ܾ�ԭ��ģʽʱ���˵� 60 FPS���ٻ��˵���� 1920�����Ͻǡ��������á����л�����/��չ�� 1080p��720p��

USB 与无线共�?Androiddesktop 的配对、加密视频和输入通道。Windows 安装包附�?Android SDK Platform-Tools，USB 连接由客户端完成�?

配对后可在设备工具中打开 Android 应用。每个应用使用独立的电脑窗口，不支持拖动边框或四角调整大小；Windows 的最大化/还原等系统操作仍会更�?Android 端的应用显示分辨率。应用列表也可创建系统桌面快捷方式，下次使用已有配对启动�?

要把电脑应用放到 Android 桌面，在 Androiddesktop Remote 中选择要共享的窗口，然后在 Android 的「电脑窗口」中打开。画面按原始像素显示，超出可用空间时缩小。仅 Android 移动显示模式接受四边/四角拖动改尺寸，并同步调整电脑上的原窗口；桌面显示模式忽略边缘手势，尺寸由平铺、自动布局或显式全�?还原改变。Linux 的窗口托管使�?X11。macOS 捕获和调整尺寸分别使用系统的屏幕录制和辅助功能权限�?

## 运行环境和截�?

hegimi 的工作台使用�?APK 安装�?HTML，左侧管理对话，中间查看工具记录并输入任务。点对话标题旁的「工作区」，可在右侧查看当前对话实际操作过的网页和应用、后台命令输出，并在窗体预览上添加位置批注。「子代理」页可以查看子代理的消息、工具输出和运行状态，也可打开完整对话。小屏幕可用「返回对话」切回主对话。切换对话、设置分类和插件面板时使用透明度过渡，开启系统减少动效后直接切换�?

�?Agent 设置中可新建和编辑多�?`agent.md` �?`subagent.md`。用输入框左下角切换主代理角色，选择随会话保存，下一轮在线请求会带上选中�?Markdown 指令。通过会话菜单或右栏「子代理」页创建子代理对话，每个子代理有独立的消息记录。[OpenCode �?Markdown Agent 定义](https://github.com/anomalyco/opencode/blob/dev/services/site/src/docs/content/agents.mdx) · [Easy Annotation 的归一化坐标](https://github.com/emagarotto/easy-annotation)

Agent 的聊天栏沿用现有布局，导航选中态、会话抽屉和控件采用 Material 3。工具活动使用低强调色，文字汇报使用高强调色。调用参数、进度与原始输出收进默认关闭的原�?`details/summary`，点击或键盘操作可展开。`view_images` 将本地图片送入支持图片的模型，聊天中可展开批量查看记录。[HTML details/summary 规范来源](https://github.com/mdn/content/blob/main/files/en-us/web/html/reference/elements/details/index.md) · [Material Design 3 配色与主题](https://github.com/material-components/material-components-android/blob/master/docs/theming/Color.md) · [Chat Completions 图片输入](https://platform.openai.com/docs/guides/images-vision)

输入「安�?ASL Linux、OpenCode �?ASW，并创建 PCL2 桌面应用」，Agent 会按依赖顺序执行。PCL2 从原作者的便携包导�?ASW 的共�?Windows 前缀。可展开工具记录查看每一步的校验结果�?

打开「技能库」可阅读并选用官方�?NEKO 应用导览和窗口操作指南，也可新建、编辑与删除自定义技能。选用的技能随会话保存。配置在线模型后，选中技能的正文随请求发送。离线时可以阅读技能正文并使用内置桌面命令。名称、简介与按需加载正文的设计参�?[Agent Skills 规范](https://github.com/agentskills/agentskills)�?

在「插件管理」可导入本地 JSON／ZIP、从 HTTPS 链接安装或从示例创建插件，也可以�?hegimi 的在线模型编写并安装。插件可提供工作台配色、独�?HTML 面板�?Agent 可调用的 JavaScript 工具。声明网页搜索能力的工具可在内置浏览器打开搜索结果。面板和脚本在隔离的网页框架中运行，工具通过声明的输入和返回值与 Agent 交换数据。安装、工具注册和界面扩展参�?DeepSeek Harness�?[NEKO 终端�?Agent](docs/NEKO-Terminal-and-Agent.md#六agent-插件) · [DeepSeek Harness 扩展示例](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/cookbook/extension-cookbook.md)

Agent 可观察桌面和窗口，使�?CSS 选择器控制内置浏览器，并连接 Streamable HTTP MCP 服务。插件管理可独立启停官方工具、ASL Linux 面板和工具活动面板。Linux 面板显示状态、进度和安装入口，关闭面板后宿主继续已启动的安装。工具活动面板显示当前会话的工具结果数，并打开宿主工具列表。自行安装的插件支持热更新与恢复上一版�?[NEKO 系统 API](https://gist.github.com/nekobyran/fbc0d621e4a5d9b0ccfe1f3b79a321a3#file-neko-system-api-md) · [DeepSeek Harness 热重载](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/client/hmr/README.md) · [MCP 规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)

�?hegimi 的「设�?�?账号」打开官方 ChatGPT 账号插件。手机默认浏览器负责登录和计划授权，授权后可直接获取模型并进行对话。插件会显示服务返回的限额状态，具体剩余额度可在 ChatGPT 的用量页面查看。Androiddesktop 内置 AinaVol SIWC 1.0.0 协议，无需安装 Codex �?ASL�?[OpenAI 授权流程](https://developers.openai.com/siwc/token-sharing-open-source/sign-in) · [ChatGPT 用量](https://chatgpt.com/settings/usage)

账号插件也可导入 `auth.json`。文件需要包含已�?ChatGPT 计划权限的注册客户端 ID、授权范围、到期时间、访问令牌和 ID 令牌。应用验证身份和官方模型目录后保存授权。普�?Codex 登录缓存缺少对应权限时会提示使用浏览器授权。可移植格式�?AinaVol �?`sdk/README-siwc-auth.md`�?[AinaVol 上游](https://github.com/nekobyran/Ainavol) · [Codex 登录缓存](https://learn.chatgpt.com/docs/auth#login-caching)

内置 Web 应用使用 HTML 操作栏。点击「发送到 hegimi」会用当前标题、地址和选中内容创建可编辑草稿。该会话�?`web_app_action` 可操作原窗口，回复返回该窗口。Web 应用�?hegimi 共用插件管理和隔离运行方式，可继续导入已有的 JSON／ZIP 插件。Android APK 固定内置 AinaVol Web Bridge 1.0.0（MIT），上游源码位于 `sdk/ainavol-web-bridge-1.0.0.js`，AinaVol �?Chromium 插件客户端也使用同一版本�?[AinaVol 上游](https://github.com/nekobyran/Ainavol)

首次引导页的介绍文字和卡片使用 Android 端提供的欠阻尼曲线采样。开启减少动效后，页面直接显示最终状态。

终端�?hegimi 共用文件列表、搜索、建目录和普通文件复制接口。受限目录沿用文件管理器的授权通道，设计调研参�?[AF File Manager](https://github.com/sinegard/AF-File-Manager)。文件复制复用现有文件管理器的目标命名与授权通道。Android 的文档提供程�?API 为同一提供程序内的 URI 提供 `copyDocument`。[AOSP DocumentsContract](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/provider/DocumentsContract.java)

启动器中的「Android IDE」可新建和编�?Kotlin、Android、Flutter、Java �?Web 工程。项目首页、模板选择和编辑工作台参�?CodeAssist 3.46.0，界面使用本项目�?Android Views �?Material 组件实现。项目里�?hegimi 按钮会打开一条带项目路径和类型的可编辑草稿。终端可�?`neko ide help` 查看构建�?SDK 安装命令。Kotlin 控制台构建会编译同工程内的源文件。Flutter 文件检查可使用已安装的 Ubuntu Flutter 工具链�?[CodeAssist 3.46.0](https://github.com/tyron12233/CodeAssist/tree/v3.46.0) · [Kotlin 命令行编译器](https://kotlinlang.org/docs/command-line.html) · [Dart 文件检查](https://dart.dev/tools/dart-analyze)

自有应用、启动台和回收站�?SVG 图标共用 Material 3 �?`PrimaryContainer` 底板�?`OnPrimaryContainer` 字形。启用纯色模式时，第三方应用也使用相同底板和主题字形色。桌面、Dock、启动器和窗口工作台使用同一套颜色，并随当前主题更新。[Lawnchair 主题图标](https://github.com/LawnchairLauncher/docs/blob/main/help/core-features/theming-and-icons.md) · [Material 3 主题颜色](https://github.com/material-components/material-components-android/blob/master/docs/theming/Color.md)

应用和 hegimi 插件共用官方市场目录与投稿审核入口。在「设置 → 软件详情」选择稳定或测试通道，点击「一键更新 APK」。应用按设备架构和版本码选择新版，通过本机已配对的无线调试直接安装。安装时应用会退出，请先保存工作。若设备拒绝安装，页面会显示失败原因，不会打开安装界面。后台自动检查仅提醒，不会安装。旧版已启用的本地资源仍可使用。[官方市场与投稿](https://gist.github.com/nekobyran/fbc0d621e4a5d9b0ccfe1f3b79a321a3) · [LanzouPlus 静态市场](https://github.com/nekobyran/lanzouplus-market)

桌面模式在应用内确认 APK，并使用 Android PackageInstaller 会话记录提交结果。系统要求确认时，桌面会提示打开系统确认页。GitHub Release 更新�?APK 会话参考下列上游接口�?[githubAppUpdate](https://github.com/hannesa2/githubAppUpdate) · [AOSP PackageInstaller](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/content/pm/PackageInstaller.java)

窗口与网页自动化参�?Android Agent Bridge，无线命令复�?libadb-android。Dock 的悬停弹跳与预览淡入参�?DankMaterialShell，媒体画面处理复�?AndroidX Media3。视频壁纸在 Media3 1.11.0 的渲染器中按时间戳限制送显帧率。[Android Agent Bridge](https://github.com/pluginslab/android-agent-bridge) · [libadb-android](https://github.com/MuntashirAkon/libadb-android) · [DankMaterialShell Dock](https://github.com/AvengeMedia/DankMaterialShell/tree/master/quickshell/Modules/Dock) · [AndroidX Media3](https://github.com/androidx/media) · [Media3 视频渲染器](https://github.com/androidx/media/blob/1.11.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/video/MediaCodecVideoRenderer.java)

ADB 文件传输沿用 Android �?sync 协议。TAR、GZIP、BZIP2 �?XZ 处理复用 tar-rs、flate2、bzip2-rs �?lzma-rust2。实时视频插帧复�?Apache-2.0 许可�?SmoothMotion 及其 open-svpflow 移植，启用条件包括设备支�?OpenGL ES 3.2。Android 设备上的 ARM64 SDK 构建使用 Commit451 �?AOSP 发布的工具。[AOSP ADB sync](https://android.googlesource.com/platform/system/core/+/android10-release/adb/SYNC.TXT) · [tar-rs](https://github.com/composefs/tar-rs) · [flate2](https://github.com/rust-lang/flate2-rs) · [bzip2-rs](https://github.com/trifectatechfoundation/bzip2-rs) · [lzma-rust2 0.25.0](https://github.com/hasenbanck/lzma-rust2/tree/v0.25.0) · [SmoothMotion 许可说明](https://github.com/Ivorisnoob/smoothmotion-android/blob/0.1.0/THIRD_PARTY_NOTICES.md) · [Android ARM Build Tools](https://github.com/Commit451/android-arm-build-tools)

ASL 复用 Termux PRoot 的硬链接模拟，容器重启后继续使用同一目录保存链接内容。终端读�?Linux 进程状态，识别 PRoot 交互 shell 的前台组，使内置命令行在 shell 提示符处可用。ASW 在安�?Wine 前调�?Alpine �?`apk fix` 修复包数据库已标记的损坏文件。[Termux PRoot](https://github.com/termux/proot/blob/master/src/extension/link2symlink/link2symlink.c) · [Kern �?Android PRoot 验证](https://github.com/Bentlybro/kern/blob/main/docs/11-embedded-linux.md) · [Linux 进程状态源码](https://github.com/torvalds/linux/blob/v6.1/fs/proc/array.c) · [Alpine apk-tools](https://github.com/alpinelinux/apk-tools/blob/v2.14.4/src/app_fix.c)

两份 NEKO 清单的验收和剩余项见 [逐项验收记录](docs/NEKO-acceptance.md)�?

终端�?`asl status`、`asl verify` 查看和验证容器，�?`asl run <命令>` 执行 Linux 命令。在已安装的 Alpine 交互终端输入 `opencode` 打开 TUI。OpenCode 安装沿用上游的架构与 musl 构建选择。PCL2 入口指向正式�?Windows 程序，启动需�?ASW 前缀中的原生 .NET Framework 4.8 �?WPF。见 [OpenCode 安装脚本](https://github.com/anomalyco/opencode/blob/dev/install)、[OpenCode 会话布局](https://github.com/anomalyco/opencode/blob/dev/packages/app/src/session/session-layout.ts) �?[PCL 原作者仓库](https://github.com/Meloong-Git/PCL)�?

在「Windows 应用」选择 ASW 运行环境，可选择单个 EXE �?MSI 文件，也可输入路径或下载地址打开安装器。文件导入参�?[Android Open Document 示例](https://github.com/android/storage-samples/tree/main/ActionOpenDocument)。安装完成后可以从应用列表打开程序或添加到桌面。应用共�?`/asw/prefix`，ASL 和交互终端都能访�?`/asw`。Proton 引擎直接使用官方 GE-Proton 自带�?`files/bin/wine` �?Ubuntu 原生桌面运行 Win32 程序，不经过 Steam、umu �?pressure-vessel；它面向普�?Windows 桌面应用，不承诺 Steam 游戏兼容。Proton 从随发行版提供的 `default_pfx` 初始化新前缀，安装面板用独立前缀启动 Wine 并检查实际输出。见 [GE-Proton 前缀初始化](https://github.com/GloriousEggroll/proton-ge-custom/blob/GE-Proton11-12/proton)。ASW �?Wine 运行环境会为按钮、输入框、菜单、表格、状态栏等标�?Win32 控件应用 Material 3 �?暗视觉样式；主题�?Wine 官方 UxTheme �?light.msstyles 资源格式生成（[UxTheme 源码](https://github.com/wine-mirror/wine/tree/wine-9.0/dlls/uxtheme)、[light.msstyles 源码](https://github.com/wine-mirror/wine/blob/wine-9.0/dlls/light.msstyles/light.rc)）�?

在「截图与录屏」拖动选择截图区域，或选择目标窗口开始录制。PNG �?MP4 保存到设备媒体库。托管窗口默认失�?30 秒后限为 15 FPS；Android 托管窗口的编码目标帧率低于会话帧率时，尝试将编码线程降为后台优先级。正在录制的目标继续更新。Android 托管窗口�?Surface 失效后，若已缓存真实画面，将以最近成功缓存的帧过渡到重建后的首帧。显式最小化 Android 托管窗口后停止解码，并在设定的后台延时后释放编码器（默认 8 秒），恢复时继续原有会话。窗口设置可调整限帧延时、帧率以及最小化后的编码器释放时间。Android 窗口的限帧沿�?[AOSP MediaCodec](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/media/java/android/media/MediaCodec.java) 编码参数�?

## 构建

工程内直接执�?`cargo` 时，`project/.cargo/config.toml` 与各 crate �?`.cargo/config.toml` 将默认输出路由到 `H:/vibecoding/Androiddesktoptarget` 下与构建脚本一致的子目录；脚本显式设置�?`CARGO_TARGET_DIR` 仍然优先。配置语义见 [Cargo 配置参考](https://github.com/rust-lang/cargo/blob/master/doc/book/src/reference/config.md)�?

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

产物路径�?

```text
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-arm64-v8a.apk
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-armeabi-v7a.apk
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-x86_64.apk
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release-x86.apk
```

首次构建前只执行一�?`.\command\Initialize-ReleaseSigning.ps1`，它会在 `app/signing/` 创建固定�?`androiddesktop-release.jks` �?`release.local.properties`；两者都�?`.gitignore` 排除，必须一起安全备份。`Build-Release.ps1` 绝不会自动生成替代密钥：任一文件缺失会直接失败，避免版本之间随机换签。也可通过 `ANDROIDDESKTOP_KEYSTORE`、`ANDROIDDESKTOP_KEY_ALIAS`、`ANDROIDDESKTOP_KEYSTORE_PASS`、`ANDROIDDESKTOP_KEY_PASS` 显式覆盖本地签名配置�?

## 原理边界

- `DisplayManager.createVirtualDisplay()` 可以创建虚拟显示，并把虚拟显示内容渲染到调用方提供的 `Surface`；但普�?App 创建的虚拟显示不等于可以任意托管其他 App �?Activity�?
- `ActivityOptions.setLaunchDisplayId()` 可以请求�?Activity 启动到指�?display，但系统会根�?display 权限、Activity 策略�?ROM 策略决定是否允许�?
- Shizuku 的价值在于让普�?App 通过一个由 adb/root 权限启动�?Java 进程调用系统 API；本工程参�?[Shizuku API UserService 示例](https://github.com/RikkaApps/Shizuku-API/blob/master/demo/src/main/java/rikka/shizuku/demo/service/UserService.java)（Apache-2.0），�?UserService 持有异步核心启动，界面观察超时后继续等待真实认证就绪�?
- 参�?[ShizukuRemoteProcess](https://github.com/RikkaApps/Shizuku-API/blob/master/api/src/main/java/rikka/shizuku/ShizukuRemoteProcess.java)（Apache-2.0）的 Binder 文件描述符传递方式：Shizuku UserService 连接并验证核�?socket 的特�?UID，再传�?ParcelFileDescriptor；控制、输入与画面流均使用该连接，适用于禁止普通应用直接连�?shell socket �?SELinux 系统。传递后读写不经过逐帧 Binder 转发�?
- 窗口任务归属使用 AOSP [ITaskStackListener](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/core/java/android/app/ITaskStackListener.aidl)（Apache-2.0）的显示变更和移除事件：只按已创建任务的 ID 恢复所�?VirtualDisplay，显式移出与关闭解除归属，不按包名抢占其他任务，也不轮询整个桌面�?
- 真实应用显示参�?[scrcpy NewDisplayCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/NewDisplayCapture.java)（Apache-2.0）与 [AOSP DisplayManagerService](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/services/core/java/com/android/server/display/DisplayManagerService.java)（Apache-2.0）的显示标志与权限规则；按身份权限选择 trusted �?public own-content 显示，权限和画面验证记录�?[shell-display.md](docs/desktop-upgrade/shell-display.md)�?
- 正式 Office 入口使用自研核心，可编辑 DOCX/ODT；XLSX 提供表格窗口、单元格与公式输入、剪贴板、撤销重做、保存重开，以及选区格式创作、日期和错误值显示、行高列宽、隐藏状态和独立工作表缩放。完整工作表结构操作及排版仍在开发，PPTX/PPT/PDF/ODS/ODP 没有生产编辑路径。文件模型与 ZIP/XML 依赖来源�?[self-office.md](docs/desktop-upgrade/self-office.md)；XLSX 的实现与开源参考见 [xlsx.md](docs/self-office/xlsx.md)。当前验证见 [0.3.52 版本记录](docs/release-0.3.52.md)；WPS 级完整功能尚未完成�?
- 旧版 DOC �?PPT 提供只读文本预览。DOC 使用 Word 的文本片段表读取正文，PPT 按当前编辑版本的幻灯片顺序读取占位符和文本框。解析参�?Apache POI 及微软二进制格式规范�?[Apache POI HWPF](https://github.com/apache/poi/blob/trunk/poi-scratchpad/src/main/java/org/apache/poi/hwpf/model/TextPieceTable.java) · [Apache POI HSLF](https://github.com/apache/poi/blob/trunk/poi-scratchpad/src/main/java/org/apache/poi/hslf/record/SlideListWithText.java) · [MS-DOC PlcPcd](https://learn.microsoft.com/en-us/openspecs/office_file_formats/ms-doc/1caae71f-35c4-49d7-adf0-af5fc766331c) · [MS-PPT SlideListWithText](https://learn.microsoft.com/en-us/openspecs/office_file_formats/ms-ppt/307e6d12-7304-47a8-acbd-3e7b8041ad3c)
- 自研段落增删参�?[docx-rs Document::add_paragraph](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/document.rs)（MIT）的文档子节点顺序；本工程按�?XML 的父容器与字节位置插�?删除，保�?DOCX 末尾 section 属性、单元格/文本框末段属性，并以 OOXML/ODF 原生元素输出空格、Tab 和换行，没有引入成品 Office 引擎�?
- 自研有序内容项参�?[docx-rs RunChild](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/run.rs)（MIT）的 Tab、定�?Tab、换行及连字符分类；Rust 保留文字 run 索引，并提供逻辑文本�?UTF-16 偏移。该数据模型�?Android 接入状态见 [self-office.md](docs/desktop-upgrade/self-office.md)�?
- 自研单段 UTF-16 范围替换参�?Apache POI [XWPFParagraph](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFParagraph.java) �?`TextSegment` �?`searchText` 按字符跨 run 定位思路（Apache-2.0）；本工程只对原 XML 生成局部字�?patch，没有新增依赖�?
- 顶栏�?Dock 的有界背景模糊参�?[Dimezis/BlurView 3.2.0](https://github.com/Dimezis/BlurView/tree/version-3.2.0)（Apache-2.0）采样、噪声与叠色顺序，在 Android RenderNode/RenderEffect 上将离屏区域裁到控件与模糊边缘，避免每枚胶囊重复模糊全屏�?
- 「设�?�?个性化 �?窗口」可调整应用窗口标题栏的高斯模糊和倒影。模糊默认为开启，半径�?18 dp。倒影默认关闭，开启后会把窗口内容上沿的一小段画面垂直翻转。标题栏的模糊复�?BlurView 的共享绘制思路，在 Android 12 及以上由 RenderEffect 处理，旧版使�?BlurView �?RenderScriptBlur�?[Dimezis/BlurView 3.2.0](https://github.com/Dimezis/BlurView/tree/version-3.2.0) · [AOSP RenderEffect](https://github.com/aosp-mirror/platform_frameworks_base/blob/android12-release/graphics/java/android/graphics/RenderEffect.java)
- 特权核心�?UNIX 连接依据 [AOSP Android 12 LocalSocket](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r34/core/java/android/net/LocalSocket.java)（Apache-2.0）的 bind/connect/FD 语义，在连接阶段使用非阻塞标志，连接成功后恢复原标志与既有读取超时，避免旧核心监听队列满时卡在连接阶段�?
- 真正�?App 内桌面窗口需要同时解决：显示会话创建、目标任务启动、Surface 显示、窗口管理、输入坐标映射、焦�?键盘、生命周期和权限提示�?

顶栏卡片沿用 DMS Connected 的 150ms 开合时序。卡片切换、侧栏高亮、窗口移动、Dock 和浏览器标签回位共用 `MotionTokens.Underdamped`。阻尼比为 0.70，静止起步时首次回弹约为位移的 4.8%。透明度单独渐变。

## 使用方向

1. 打开 App 后默认横屏进�?Material 3 风格正常 2D 桌面容器�?
2. 点击 Dock 或启动台选择目标应用；窗口按当前 Rules �?Freeform 模式打开�?
3. 拖动标题栏或操作横条移动窗口；标题栏按钮或横条菜单提供最小化 / 全屏 / 关闭�?
4. 移动显示模式下可拖动窗口边缘或角落调整尺寸，桌面显示模式忽略边缘手势；最小化后可�?Dock 点击对应应用恢复�?
5. 点击“无线导引”查看并复制完整无线调试、shell core 和验证命令�?

「无线导引」窗口提供授权方式选择：自动、Shizuku / Sui、无线调试、Root，四项均可直接执行，不需要先进入 Androiddesktop 设置。Shizuku �?Sui 复用设备上已有服务及 [Shizuku API](https://github.com/RikkaApps/Shizuku-API/blob/master/api/src/main/java/rikka/shizuku/Shizuku.java)，Root 沿用系统 su 授权入口，异步等待授权的做法参�?[libsu](https://github.com/topjohnwu/libsu)，无线调试按 AOSP [adb_wifi.md](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/docs/dev/adb_wifi.md) 配对。较�?Android 首次启用无线调试仍需在系统开发者选项打开开关并完成系统配对提示；本工程复用现有提供方，没有新增依赖�?

开始菜单的磁贴在长按或鼠标右键中可选择、移除图片，或设定适应缩放与原尺寸。原尺寸以图片一个像素对应屏幕一个物理像素居中显示，超出磁贴时裁切；读取沿用 Android 文档授权。布局与长按编辑思路参�?[MetroLauncherAndroid](https://github.com/lorddie/MetroLauncherAndroid)，无源码复制�?

## 开源来源与复用

实现前先核对 GitHub 上的现有方案；下表记录实际引入的依赖，以及借鉴其流程后在本工程实现的逻辑。具体第三方文件继续遵循各自的许可和版权声明�?

| 来源 | 复用或借鉴范围 | 许可 |
| --- | --- | --- |
| [zip-rs/zip2](https://github.com/zip-rs/zip2)、[extract.rs](https://github.com/zip-rs/zip2/blob/master/examples/extract.rs) | 复用工程已有 ZIP 依赖，实现压缩、目录浏览、条目打开和解压；参考逐项读取�?`enclosed_name` 路径限制，目标文件使用排他提�?| MIT |
| [AOSP ApiDemos PresentationActivity](https://github.com/aosp-mirror/platform_development/blob/master/samples/ApiDemos/src/com/example/android/apis/app/PresentationActivity.java) | 参考外接显示器发现�?Presentation 生命周期；本工程复用自有 Shell 镜像�?AVC 解码，将完整桌面输出到目�?Surface | Apache-2.0 |
| [ProseMirror domcoords.ts](https://github.com/ProseMirror/prosemirror-view/blob/master/src/domcoords.ts) | 参考以内容节点前后坐标差恢复滚动位置；本工程针�?Android WebView �?CSS zoom 使用单锚点位移校准并保留段落虚拟�?| MIT |
| Chromium [HTMLDialogElement](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/html/html_dialog_element.cc) | 核对 `close` 事件排入动画帧队列的时序；自�?Office 仅在逻辑选区仍等于对话框旧快照时恢复，避免覆盖后来设置的查找选区，未复制其实�?| 该文件为 BSD-2-Clause |
| AOSP [TypedValue](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/util/TypedValue.java) | SP 与像素转换参考；`deriveDimension` 从上一档指标恢复字号，`applyDimension` 使用当前指标及系统字体缩放曲线，避免�?View 资源再次参与换算 | Apache-2.0 |
| AOSP [Drawable.ConstantState](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/graphics/java/android/graphics/drawable/Drawable.java) | �?`newDrawable(Resources)` �?`mutate()` 的所有权规则，为顶栏、窗口标题、Dock 和设置图标创建独立实例；缓存继续共享图标像素，避免边界、透明度与回调互相污染 | Apache-2.0 |
| AOSP [ViewGroup](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/ViewGroup.java) | 参考平台按 Z 和子视图顺序处理绘制及触摸分发的规则，同步窗口顺序与 elevation，实现普通窗口点击置顶并保留弹窗�?| Apache-2.0 |
| scrcpy [CleanUp](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/CleanUp.java) | 保存和恢复系统设置的通用生命周期参考；本工程自行维护字体覆盖记录，当前系统值已被外部修改时保留新手机�?| Apache-2.0 |
| [Taskbar](https://github.com/farmerbb/Taskbar) | Android 桌面入口与窗口能力组织方式的参�?| Apache-2.0 |
| YaLTeR/niri：[scrolling.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/scrolling.rs)、[floating.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/floating.rs)、[opening_window.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/opening_window.rs)、[closing_window.rs](https://github.com/YaLTeR/niri/blob/main/src/layout/closing_window.rs)、[animations.rs](https://github.com/YaLTeR/niri/blob/main/niri-config/src/animations.rs)、[spring.rs](https://github.com/YaLTeR/niri/blob/main/src/animation/spring.rs) | 滚动列移动与单独合并的边界、浮动窗口方向平移（50 逻辑像素）和方向选择、窗口开关行为与弹簧动画公式的参考；本工程自行实现，未复�?GPL 源码 | GPL-3.0-or-later（参考项目） |
| DMS（DankMaterialShell `v1.5.3`�?| 连续主栏参�?[DankBarContent.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/DankBar/DankBarContent.qml)。附着式卡片的轮廓、开合和切换参�?[DankPopoutConnected.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Widgets/DankPopoutConnected.qml) �?[AnimVariants.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Common/AnimVariants.qml)。控制中心参�?[ControlCenterPopout.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/ControlCenter/ControlCenterPopout.qml)、[CompoundPill.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/ControlCenter/Widgets/CompoundPill.qml) �?[DankSlider.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Widgets/DankSlider.qml)。时钟弹层参�?[DankDashPopout.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/DankDash/DankDashPopout.qml) �?[OverviewTab.qml](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/quickshell/Modules/DankDash/OverviewTab.qml)。平台功能连�?Android 系统数据，配色使�?Material 3 动态色。Inter 字体�?DMS 许可位于 `app/src/main/assets/dms/`�?| [MIT](https://github.com/duxlabs-dev/dux-shell/blob/v1.5.3/LICENSE) |
| [Expressive Cutout](https://github.com/Jorgeprdz/ExpressiveCutout-OneUI-DynamicIsland) / [GNOME Dash to Dock](https://github.com/ubuntu/dash-to-dock) / [MetroLauncherAndroid](https://github.com/lorddie/MetroLauncherAndroid) | 仅按交互原理参考：cutout 贴合展开、Dock 自动隐藏与任务唤起、磁贴式应用的尺寸与排列。Android 端为自行实现，不复制其源�?| 各上游仓库声明（参考项目） |
| AndroidX [RecyclerView 示例](https://github.com/android/views-widgets-samples/blob/main/RecyclerView/Application/src/main/java/com/example/android/recyclerview/CustomAdapter.java) / [ListAdapter](https://github.com/androidx/androidx/blob/androidx-main/recyclerview/recyclerview/src/main/java/androidx/recyclerview/widget/ListAdapter.java) | ZIP 创建选择、包内浏览和解压目录使用现有 RecyclerView 复用可见行，按路径保存复选状态；直接子目录单遍投影后排序 | Apache-2.0 |
| tempfile [NamedTempFile](https://github.com/Stebalien/tempfile/blob/v3.27.0/src/file/mod.rs) / [Unix 提交](https://github.com/Stebalien/tempfile/blob/v3.27.0/src/file/imp/unix.rs) / Android 15 [FuseDaemon](https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/android15-platform-release/jni/FuseDaemon.cpp) | 归档先写入临时文件，再排他提交。Android 共享存储拒绝重命名标志和硬链接时，以独占创建将已写完的内容复制到新文件，保护已有目标�?| MIT / Apache-2.0，AOSP Apache-2.0 |
| [sevenz-rust2](https://github.com/hasenbanck/sevenz-rust2) | 内置文件管理器使�?0.25.0 读取 7z 目录、解码所选条目与提取固实包，沿用归档进度、取消及排他提交�?| Apache-2.0 |
| [Junrar 8.1.2](https://github.com/junrar/junrar/tree/v8.1.2) / [SLF4J 2.0.17](https://github.com/qos-ch/slf4j/tree/v_2.0.17) / [Desugar JDK Libraries 2.1.5](https://github.com/google/desugar_jdk_libs/tree/73170c345e6a762fc6a1f0301bb15218850023ef) | 文件管理器通过 Junrar 浏览及解压单�?RAR。SLF4J �?Junrar 引入，Android Java NIO 兼容�?desugaring 提供�?| [UnRAR](app/src/main/assets/licenses/junrar/LICENSE.txt) / [MIT](app/src/main/assets/licenses/slf4j/LICENSE.txt) / [GPL-2.0 �?Classpath Exception](app/src/main/assets/licenses/desugar_jdk_libs/LICENSE.txt) |
| [Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html) / [curl 续传](https://curl.se/docs/manpage.html#-C) | IDE 模板使用工程�?APK 打包�?Gradle Wrapper。Android 命令行工具安装器使用 HTTP Range 续传�?| Apache-2.0（Gradle Wrapper�?|
| [Flutter Web 构建参数](https://github.com/flutter/flutter/blob/stable/packages/flutter_tools/lib/src/commands/build_web.dart) | IDE 调用官方 `--no-web-resources-cdn`，让内置 Web 预览从工程本地加�?Flutter 渲染资源�?| BSD-3-Clause |
| [AMD FidelityFX Super Resolution 1.0](https://github.com/GPUOpen-Effects/FidelityFX-FSR/blob/master/ffx-fsr/ffx_fsr1.h) | �?EASU 改编�?Media3 片元着色器，用�?SDR 视频的空间放大。完整许可保留在 `FsrEasuEffect.kt`�?| MIT |
| AndroidX Macrobenchmark [JankCollectionHelper](https://github.com/androidx/androidx/blob/androidx-main/benchmark/benchmark-macro/src/main/java/androidx/benchmark/macro/JankCollectionHelper.java) | 正式包窗口测量脚本参�?`gfxinfo framestats` 的采集与有效帧筛选；每段窗口操作单独重置和采样，界面状态检查在采样段外执行，宿�?UI 帧与远程视频帧分别记�?| Apache-2.0 |
| Perfetto [scheduling.cfg](https://github.com/google/perfetto/blob/main/test/configs/scheduling.cfg) / [atrace.cfg](https://github.com/google/perfetto/blob/main/test/configs/atrace.cfg) | 受控窗口测量的调度和 Android 图形事件配置参考；保留原始轨迹，由官方 Trace Processor 分析主线程、RenderThread 和帧事件 | Apache-2.0 |
| scrcpy [Controller](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/control/Controller.java) / [ScreenCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/ScreenCapture.java) | 远控鼠标按钮序列、双轴滚轮、主显示器镜像和坐标映射的实现参考；接入与验收状态见[远控输入](docs/desktop-upgrade/remote-input.md) | Apache-2.0 |
| scrcpy [ADB 连接](https://github.com/Genymobile/scrcpy/blob/master/doc/develop.md) / [设备类型](https://github.com/Genymobile/scrcpy/blob/master/app/src/adb/adb_device.c) / [Windows 打包](https://github.com/Genymobile/scrcpy/blob/master/release/build_windows.sh) | 沿用物理 USB 设备判别、端口转发及随包分发 Android SDK Platform-Tools 的方式，传输使用 Androiddesktop 现有协议 | Apache-2.0；ADB 许可�?Windows 包内 NOTICE |
| [Files 的常规属性](https://github.com/files-community/Files/blob/main/src/Files.App/Views/Properties/GeneralPage.xaml) / [快捷方式属性](https://github.com/files-community/Files/blob/main/src/Files.App/Views/Properties/ShortcutPage.xaml) | 参�?Windows 属性窗口中的图标、名称、位置和大小布局，使�?Androiddesktop �?Material 3 组件实现 | MIT |
| scrcpy [SurfaceEncoder](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java) / [DisplayMonitor](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/display/DisplayMonitor.java) / AOSP [MediaCodec](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/media/java/android/media/MediaCodec.java) / [LocalSocket JNI](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/jni/android_net_LocalSocketImpl.cpp) | MediaCodec 使用 100 ms 静帧重复参数；镜像尺寸或旋转变化时按 scrcpy 的捕获重置生命周期重建镜�?VirtualDisplay 并复用固定视�?Surface。独立应用窗口明�?resize 时，�?`configure �?createInputSurface �?start` �?`stop/reset �?surface.release` 生命周期重建编码器，保留同一 display、任务和�?socket，再请求关键帧；宿主按解码能力切�?AVC 配置，在同一流上接续画面。AOSP MediaCodec �?csd 先于帧、格式变化与 buffer 释放约束用于编码代次（generation）约束，阻止旧编码线程在重置后写回旧 config 或发�?packet。网关本地流采用阻塞读取，由接管与释放显式关闭，避免将本�?Socket 超时当作断开 | Apache-2.0 |
| scrcpy [独立虚拟显示](https://github.com/Genymobile/scrcpy/blob/master/doc/virtual-display.md) | 复用显示与应用会话的生命周期。窗口小幅变化时拉伸当前 Surface，超过阈值后在下一帧请求真实尺�?| Apache-2.0 |
| [TigerVNC](https://github.com/TigerVNC/tigervnc) / [Alpine Wine](https://pkgs.alpinelinux.org/package/v3.20/community/x86_64/wine) | ASW �?x86_64 运行环境�?Alpine 安装。TigerVNC �?Xvnc 提供每个托管窗口的显示和输入，客户端�?RFB（VNC）协议取帧并回传键鼠事件；Wine 应用共用数据前缀 | GPL-2.0 / LGPL-2.1-or-later |
| [Openbox](https://openbox.org/help/Applications) / [rc.xml](https://github.com/danakj/openbox/blob/main/data/rc.xml) | 每个 ASW Xvnc 会话启动一�?Openbox：普通窗口按 `type="normal"` 去装饰并最大化，随 RandR 变化填满显示；对话框�?`type="dialog"` 保持自然尺寸并居中。配置只含应用规则，不引入桌面环�?| GPL-2.0-or-later |
| [icoutils](https://www.nongnu.org/icoutils/)（[Alpine v3.20](https://pkgs.alpinelinux.org/package/v3.20/community/x86_64/icoutils) / [Ubuntu 24.04](https://packages.ubuntu.com/noble/icoutils)�?| ASW 注册桌面快捷方式时用 `wrestool -l -t 14` 取第一�?RT_GROUP_ICON，`wrestool -x -n` 导出单个 ico，再�?`icotool -x` �?PNG，按真实像素面积取最大一帧写入工程既有的自定义图标存�?| GPL-2.0-or-later |
| [Xcap](https://github.com/nashaofu/xcap) / [Xpra 无缝窗口](https://github.com/Xpra-org/xpra/blob/master/docs/Usage/Seamless.md) | Xcap 捕获 Windows、X11 �?macOS 的指定窗口。应用级窗口托管参�?Xpra 的窗口与尺寸同步方式 | Apache-2.0 / GPL-2.0-or-later |
| [Ubuntu Base](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/) / [Hangover](https://github.com/AndreRH/hangover/releases/tag/hangover-11.16) / [GE-Proton](https://github.com/GloriousEggroll/proton-ge-custom/releases/tag/GE-Proton11-12) | ASW 从上游下载独立运行环境，ARM64 Wine 使用 Hangover，GitHub 下载失败时重试同版本�?[SourceForge 镜像](https://sourceforge.net/projects/hangover.mirror/files/hangover-11.16/)。Proton 引擎直接复用 GE-Proton 自带�?`files/bin/wine` �?`files/lib` �?Ubuntu 桌面运行 EXE/MSI/wineboot，不经过 Steam/umu/pressure-vessel，也不承�?Steam 游戏兼容 | 各上游组件原许可�?|
| [Wine 11.16 `map_file_into_view`](https://github.com/wine-mirror/wine/blob/wine-11.16/dlls/ntdll/unix/virtual.c) | ARM64 Ubuntu �?[PE 映射兼容库](app/src/main/asw/wine-pe-mapping.c) 使用 Zig `aarch64-linux-gnu.2.28` 构建。对私有固定�?PE 映射启用 Wine 自带的匿名内存读入，�?Android 沙箱中的 Wine 执行重定位后的代�?| Wine 上游 LGPL-2.1 |
| [Hangover �?FEX 运行选项](https://github.com/AndreRH/hangover#fex) | ARM64 ASW 在安装原�?.NET 和启动官�?PCL2 时选用 Hangover 随附�?`libwow64fex.dll`。从桌面�?ASW 面板打开 PCL2 时，程序先检查并准备共享前缀中的 .NET 4.8 �?WPF | Hangover 上游 LGPL-2.1 |
| [Fontconfig 目录配置](https://fontconfig.pages.freedesktop.org/fontconfig/fontconfig-user.html) / [Wine DirectWrite 字体替换](https://github.com/wine-mirror/wine/blob/wine-11.16/dlls/dwrite/font.c) | ASW �?Ubuntu 用户会话在标准字体目录下读取 Android 系统字体。PCL2 请求微软雅黑 UI 时，优先沿用用户现有映射，缺少映射时使用设备自带�?Noto Sans CJK SC。[PCL2 字体设置](https://github.com/Meloong-Git/PCL/blob/main/Plain%20Craft%20Launcher%202/Application.xaml) | 字体遵循 Android 设备随附的许可证 |
| [Termux PRoot-Distro](https://github.com/termux/proot-distro#restore) | 参考容器归档把硬链接还原成独立副本的做法。ASW 据此展开 Ubuntu Base �?Perl �?gzip 别名 | GPL-3.0 |
| [Winetricks](https://github.com/Winetricks/winetricks/blob/20260125/src/winetricks) | ASW 参�?`dotnet40`、`dotnet48` 的安装顺序、固定下载地址�?Windows 版本切换。安装后检查共享前缀中的 .NET 注册表和 WPF 程序�?| LGPL-2.1 |
| [Grafika VideoEncoderCore](https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/VideoEncoderCore.java) | 参�?MediaCodec 输出格式切换、样本写入和 MediaMuxer 收尾流程，用于锁定窗口的 MP4 录屏 | Apache-2.0 |
| [AOSP Launcher3 / Lawnchair DragController](https://github.com/Goooler/LawnchairRelease/blob/trunk/src/com/android/launcher3/dragndrop/DragController.java) | 拖动来源、目标命中及结束时提交的流程参考；文件跨窗口拖放使�?Android `startDragAndDrop`、`DragEvent` 和原生拖动阴�?| 所参考文件标�?Apache-2.0 |
| AOSP [PixelCopy.java](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/graphics/java/android/view/PixelCopy.java) / [SurfaceView.java](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/SurfaceView.java) | 独立 Surface 像素异步复制并合成窗口预览；复用缓存保存本会话已确认的真实帧，Surface 失效后过渡到重建后的首帧；Android 14 �?Surface 生命周期跟随附着 | Apache-2.0 |
| [AOSP ViewGroup](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/ViewGroup.java) | 核对原生拖放按最上层可接收子树分发的规则；桌面文件使用独立的透明拖放目标层，避开文件窗口输入框截�?| Apache-2.0 |
| AOSP [ContentProvider](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/content/ContentProvider.java) / [UriGrantsManagerService](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/uri/UriGrantsManagerService.java) / [ActivityStarter](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/wm/ActivityStarter.java) | 窗口文件投放复用平台内容提供器、精确包授权和特�?Activity 启动；独�?URI 路径由窗口生命周期回收，直接读取源文�?| Apache-2.0 |
| Lawnchair [TaskbarModelCallbacks](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/taskbar/TaskbarModelCallbacks.java) / [TaskbarView](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/taskbar/TaskbarView.java) | 包与 Android 用户联合身份、固定与运行项分组、按身份复用 Dock 视图的流程参考；本工程分组规则由 Rust 执行 | 所参考文件标�?Apache-2.0 |
| Lawnchair [PackageUserKey](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/util/PackageUserKey.java) | 包名�?Android 用户共同决定应用身份的规则参考；本工程以 `package@userId` 贯穿桌面记录、工作台与顶栏，旧记录在存储边界一次迁�?| 所参考文件标�?Apache-2.0 |
| Lawnchair [WidgetAddFlowHandler](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/widget/WidgetAddFlowHandler.java) / [Launcher](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/Launcher.java) | 系统 AppWidget 绑定与配置流程参考：首次配置取消释放�?ID，可选配置同时检�?OPTIONAL �?RECONFIGURABLE；真实内容由 Android AppWidgetHostView 承载 | 所参考文件标�?Apache-2.0 |
| AOSP [AppWidgetHost](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/appwidget/AppWidgetHost.java) / [AppWidgetHostView](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/appwidget/AppWidgetHostView.java) | 按平�?Context 创建外部 RemoteViews，避免宿�?AppCompat inflater 将普�?Button 替换�?MaterialButton；新视图复制当前 DPI 与文字配�?| Apache-2.0 |
| [AOSP AtomicFile](https://github.com/aosp-mirror/platform_frameworks_base/blob/1cdfff555f4a21f71ccc978290e2e212e2f8b168/core/java/android/util/AtomicFile.java#L149-L184) / [Lawnchair IconCache](https://github.com/LawnchairLauncher/lawnchair/blob/85335d904a1c8b9790e40c581226684c59166297/src/com/android/launcher3/icons/IconCache.java#L272-L279) | 启动台图标与元数据缓存的原子提交和后台写入职责参考；本工程用进程共享文件锁串行提交，压缩在锁外执行，自定义图标跳过系统图标比�?| 所参考文件标�?Apache-2.0 |
| [AOSP UserHandle](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/os/UserHandle.java) | 按公开 Parcelable 的单整数格式读取组件提供方所�?Android 用户；保留系统用户身份用于绑定和重建 | Apache-2.0 |
| [Lightning Browser TabPager](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/browser/tab/TabPager.kt) | 保留并重新挂载同一�?WebView 的标签移交流程参考；项目自行管理标签与窗口状�?| MPL-2.0 |
| Lightning Browser [BookmarkRepository](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/database/bookmark/BookmarkRepository.kt) / [HistoryRepository](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/database/history/HistoryRepository.kt) | �?URL 更新收藏、记录重复访问、按标题和地址搜索的职责参考；本工程由 Rust 处理集合规则，Android 单线程持�?AtomicFile | MPL-2.0 |
| [Lightning Browser 下载流程](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/download/DefaultFileDownloader.kt) | Cookie / User-Agent 传递、文件名推断�?Android DownloadManager 的用法参考；下载状态由系统保存 | MPL-2.0 |
| [Material Components Android](https://github.com/material-components/material-components-android) | Material 控件、下拉栏及文件标�?`TabLayout`；参�?`ExtendedFloatingActionButton` 的取消标记，避免反转动画执行过期的隐藏回�?| Apache-2.0 |
| [AndroidX Media3 1.9.1](https://github.com/androidx/media/tree/1.9.1) | 播放器、同一 `Composition` 的视频剪辑预览和导出、编码与效果接口 | Apache-2.0 |
| Flutter [AppLifecycleListener](https://github.com/flutter/flutter/blob/master/packages/flutter/lib/src/widgets/app_lifecycle_listener.dart) | Windows 客户端根据窗口可见生命周期暂停和恢复设备发现订阅，并在页面销毁时注销监听 | BSD-3-Clause |
| Flutter [HardwareKeyboard](https://github.com/flutter/flutter/blob/master/packages/flutter/lib/src/services/hardware_keyboard.dart) | 按框架全局按键处理器契约转发已捕获的远程输入，避免�?Focus 消耗事件；失焦或退出控制时释放输入，销毁时注销处理�?| BSD-3-Clause |
| [leanflutter/window_manager](https://github.com/leanflutter/window_manager) | Windows 原生真全屏切换流程参考：保存与恢复窗口样式、扩展样式与放置信息（`WINDOWPLACEMENT`），通过 `MonitorFromWindow` 覆盖监视器尺寸无边框全屏，在 `WM_GETMINMAXINFO` 使用监视器相对原�?(0,0) 移除尺寸跟踪约束，并在全�?DPI 改变时保持监视器全屏边界与引擎缩放更�?| MIT |
| [Termux TerminalEmulator / JNI](https://github.com/termux/termux-app/blob/master/terminal-emulator/src/main/java/com/termux/terminal/TerminalEmulator.java) | 核对 `forkpty` 子进程、`TIOCSWINSZ` 尺寸同步�?`TERM`/`COLUMNS`/`LINES` 环境注入的顺序；本工程在 Rust `terminal_pty.rs` 自行实现 `forkpty` + `execve`，JNI 只做读写与窗口尺寸设置，不依�?Termux 代码。字符网格参�?Termux 的终止边界，截住 OpenCode TUI 发出�?DCS �?[Kitty APC 图形查询](https://github.com/kovidgoyal/kitty/blob/master/docs/graphics-protocol.rst) | 所参考文件标�?Apache-2.0 |
| [Termux TerminalBuffer](https://github.com/termux/termux-app/blob/master/terminal-emulator/src/main/java/com/termux/terminal/TerminalBuffer.java) | 参考主屏与备用屏切换时同步视口尺寸及光标位置的做法，NEKO 终端使用自己的字符网�?| Apache-2.0 |
| [AOSP pty.h](https://github.com/aosp-mirror/platform_bionic/blob/master/libc/include/pty.h) / [termios.h](https://github.com/aosp-mirror/platform_bionic/blob/master/libc/include/termios.h) | 核对 `openpty`/`forkpty` �?`winsize` 结构�?Android bionic 上的可用形式；伪终端分配失败时终端回退到管道模式并在首行明确提�?| Apache-2.0 |
| [OpenCode v1.19.5](https://github.com/anomalyco/opencode/releases/tag/v1.19.5) | 使用上游 Linux x64 baseline-musl 二进制验�?Alpine PTY 内的实际 TUI。安装步骤见[终端文档](docs/NEKO-Terminal-and-Agent.md#�?alpine-x86_64-安装-opencode) | MIT |
| [AinaVol SIWC 1.0.0](https://github.com/nekobyran/Ainavol) · [OpenAI Sign in with ChatGPT](https://developers.openai.com/siwc/token-sharing-open-source/sign-in) | hegimi 的官方账号插件用系统浏览器完�?OAuth 授权，通过上游模型目录�?Responses API 提供对话与工具调用�?| AinaVol 协议文件 MIT |
| [SWE-agent ACI](https://github.com/SWE-agent/SWE-agent/blob/main/sweagent/tools/commands.py) / [openai/codex shell 工具](https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/shell.rs) | Agent 命令工具的设计参考：单条命令、退出码与输出一并回传、超时后中断而不是挂死；本工程的 `terminal_run` 额外保持同一�?shell 会话，让 `cd`/`export` 跨调用生�?| MIT / Apache-2.0 |
| [busybox nc](https://github.com/mirror/busybox/blob/master/networking/nc.c) | `linux-script` 后端示例�?`busybox nc -lk -e` �?proot/Alpine 容器内提供真�?HTTP 服务；健康检查按端口探测而非进程名判�?| GPL-2.0（随�?Alpine 组件�?|
| [mdns-sd 查询示例](https://github.com/keepsimple1/mdns-sd/blob/main/examples/query.rs) | 核对自动发现的解析与移除生命周期；本工程将手动直连地址独立保留到客户端退出，自动发现仍使用短租期，避免输入配对码期间丢失候选或覆盖 NAT 地址 | Apache-2.0 �?MIT |
| CMake [CMAKE_GENERATOR_INSTANCE](https://github.com/Kitware/CMake/blob/master/Help/variable/CMAKE_GENERATOR_INSTANCE.rst) / [InstallRequiredSystemLibraries](https://github.com/Kitware/CMake/blob/master/Modules/InstallRequiredSystemLibraries.cmake) | 便携 Visual Studio 使用安装路径和版本选择实例，按官方缓存约束重新配置现有构建目录；Debug UCRT 从同一 Windows SDK 复制到开发运行目�?| BSD-3-Clause |
| [AOSP TextureView](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/TextureView.java) | 按平�?`getBitmap(width, height)` 契约获取缩放后的视频层，再组合本窗口内容，避免软�?Canvas 黑帧或截入其他窗�?| Apache-2.0 |
| [uCrop](https://github.com/Yalantis/uCrop) | 图片变换与裁剪坐标逻辑参考；本工程用 Android Matrix、原图区域解码及 AndroidX ExifInterface 实现编辑与输�?| Apache-2.0 |
| [Grafika EncodeAndMux](https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/EncodeAndMuxActivity.java) | 真实 AVC/EGL 测试视频的编码器排空�?MP4 封装流程 | Apache-2.0 |
| [Material Design Icons](https://github.com/google/material-design-icons) | 编辑动作与桌面文件类别的标准矢量图标 | Apache-2.0 |
| [jni-rs 0.21.1 example/mylib](https://github.com/jni-rs/jni-rs/blob/v0.21.1/example/mylib/src/lib.rs) | 自研 Office �?`JNIEnv`、`JString`、system ABI 和释放入口用法参考；本工程使�?Rust 注册表句柄及每文档锁，不使用示例中的裸指针句�?| MIT OR Apache-2.0 |
| [Apache POI XWPFParagraph](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFParagraph.java) | `TextSegment` �?`searchText` 的按字符、跨 run 定位思路参考；本工程自行实现单�?UTF-16 范围�?XML 局�?patch 的映�?| Apache-2.0 |
| [Apache POI XWPFStyles](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFStyles.java) | 自研有效文字样式�?`basedOn` 引用链遍历思路参考；本工程自行合�?DOCX/ODT 默认、继承与直接格式，不�?`next` �?`link` 当作继承关系，没有新增依�?| Apache-2.0 |
| docx-rs [ParagraphProperty](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/paragraph_property.rs)、[LineSpacing](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/line_spacing.rs) �?[Indent](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/indent.rs) | 自研段落属性、twips/字符单位与行距规则的数据结构参考；按原 XML 属性级联后计算格式 | MIT |
图片和视频编辑行为、限制与实际输出验证见[内置媒体编辑器](docs/desktop-upgrade/media-editors.md)�?
媒体启动页保留应用内“打开文件”，并新增次级“从系统文件打开”，后者使�?AndroidX SAF `ActivityResultContracts.OpenDocument` 按音频、视频或图片 MIME 选择单个文件，再把获得授权的 URI 交给现有文件路由与内置媒体窗口。实现来源为 Apache-2.0 许可�?[AndroidX ActivityResultContracts](https://github.com/androidx/androidx/blob/androidx-main/activity/activity/src/main/java/androidx/activity/result/contract/ActivityResultContracts.kt)�?

视频拖动预览使用 Android �?[MediaMetadataRetriever](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/media/java/android/media/MediaMetadataRetriever.java) 读取最接近目标时间的帧；提帧不可用时使�?[AndroidX Media3 1.11.0 ExoPlayer 拖动模式](https://github.com/androidx/media/blob/1.11.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/ExoPlayer.java)，松手后恢复普通定位和原播放状态�?

ODT 段落长度与百分比�?[OASIS ODF 1.3 schema](https://docs.oasis-open.org/office/OpenDocument/v1.3/os/schemas/OpenDocument-v1.3-schema.rng) 核对。项目不打包或调�?LibreOffice，继续沿用已有的 XML/ZIP 依赖�?

模式动画的过期请求处理参�?[Lawnchair StateManager](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/statemanager/StateManager.java)（Apache-2.0）在立即状态切换前取消动画、用 `changeId` 忽略旧延迟任务的逻辑。本工程复用已有的截图代次失效机制，阻止过时�?PixelCopy 回调重新应用 DPI；没有引�?Lawnchair 运行库或复制其代码�?

首帧绘制前截图的同步异常�?[AOSP PixelCopy](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/graphics/java/android/view/PixelCopy.java) �?Surface 前置条件处理；真机已复现�?backing Surface 时抛�?`IllegalArgumentException`，此时沿用既有截图失败路径直接应用所选模式，避免模式更新中断�?

自研 Office 撤销/重做参�?[evenorog/undo Record](https://github.com/evenorog/undo/blob/master/src/record.rs)（Apache-2.0）的线性命令历史、保存点和新编辑清除重做分支的逻辑。本工程使用文字改动片段、结构缓存检查点及单元格检查点实现，不引入该库，也不在每次输入时复制整篇文档；接口与验证见 [self-office-undo.md](docs/desktop-upgrade/self-office-undo.md)�?

XLSX 输入所有权参�?[calamine `Xlsx<RS>`](https://github.com/tafia/calamine/blob/master/src/xlsx/mod.rs)（MIT）持�?ZIP 输入的边界；包缓存复用本工程 DOCX 的不可变字节方案，修复另存为后原文件删除或被替换导致的保存失败及条目混用，见 [xlsx.md](docs/self-office/xlsx.md)�?

XLSX 单元格写回参�?[Open XML SDK SpreadsheetML schema](https://github.com/dotnet/Open-XML-SDK/blob/main/data/schemas/schemas_openxmlformats_org_spreadsheetml_2006_main.json)（MIT）的 `CT_Cell` 属性和子节点顺序，复查 [umya-spreadsheet Cell](https://github.com/MathNya/umya-spreadsheet/blob/master/src/structs/cell.rs)（MIT）的读写分层；本工程以原 XML 范围编辑保留元数据、外来属性和扩展内容，按有效父级命名空间生成行与单元格，无新增依赖，详见 [xlsx.md](docs/self-office/xlsx.md)�?

自研 DOCX/ODT 选区文字格式参�?[docx-rs RunProperty](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/run_property.rs)（MIT）的文字属性、半磅字号与复杂脚本配对；本工程自行�?UTF-16 选区拆分原生 run/控制元素，在 ODT 创建或复用自动样式与字体声明，并接入文件会话撤销�?JSON/JNI，见 [self-office-formatting.md](docs/desktop-upgrade/self-office-formatting.md)�?

自研编辑界面的组合输入生命周期参�?[ProseMirror input.ts](https://github.com/ProseMirror/prosemirror-view/blob/master/src/input.ts)（MIT）在组合期间保留 DOM、结束后再提交和刷新选区的逻辑。本工程自行实现 DOM 到段落／UTF-16 锚点的转换、输入队列与局部刷新，不引�?ProseMirror 运行库。当前代码及浏览器、Android 验证边界�?[自研编辑界面](docs/desktop-upgrade/self-office-editor.md)�?

自研编辑器的宿主 DPI 适配核对 Chromium �?[ViewportDescription](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/page/viewport_description.cc) �?[HTMLMetaElement](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/html/html_meta_element.cc)（BSD 风格许可证）的视口宽度与初始缩放处理。界面按宿主物理宽度／目标密度设�?CSS 视口，按目标密度／WebView DPR 设置缩放，独立处理工具栏文字比例与文档点字号；未引入新运行库�?

窄屏文档功能测试依据 Chromium [ViewAndroid::OnSizeChangedInternal](https://github.com/chromium/chromium/blob/main/ui/android/view_android.cc#L654-L656)（BSD 风格许可证）的整�?DIP 向上取整规则选择系统密度夹具，精确验�?320 CSS 像素的图片与表格对话框；桌面/移动 DPI 与文字配置使用独立测试验证�?

自研 DOCX 表格、文本框和媒体关系参�?[mammoth.js body-reader](https://github.com/mwilliamson/mammoth.js/blob/master/lib/docx/body-reader.js) �?[relationships-reader](https://github.com/mwilliamson/mammoth.js/blob/master/lib/docx/relationships-reader.js)（[BSD-2-Clause](https://github.com/mwilliamson/mammoth.js/blob/master/LICENSE)），合并单元格的 gridSpan/vMerge 语义及内嵌图片参�?[python-docx table](https://github.com/python-openxml/python-docx/blob/master/src/docx/table.py) �?[shape](https://github.com/python-openxml/python-docx/blob/master/src/docx/shape.py)（[MIT](https://github.com/python-openxml/python-docx/blob/master/LICENSE)）。ODT 表格�?covered cell 参照 [odfpy](https://github.com/eea/odfpy) �?ODF 结构语义（[Apache-2.0 �?GPL-2.0-or-later](https://github.com/eea/odfpy#redistribution-license)，仅阅读语义，未复制代码）。图片编辑采�?[ProseMirror Node.nodeSize](https://github.com/ProseMirror/prosemirror-model/blob/master/src/node.ts)（MIT）的叶节点占一个位置的原则，以 U+FFFC 表达图片原子。本工程自行实现 XML 结构树、图片引用及 UTF-16 编辑，没有引入这些项目的运行库；实现和验证边界见 [自研编辑界面](docs/desktop-upgrade/self-office-editor.md)�?

自研表格与图片创作继续核�?[python-docx 表格 XML](https://github.com/python-openxml/python-docx/blob/master/src/docx/oxml/table.py) �?[图片 XML](https://github.com/python-openxml/python-docx/blob/master/src/docx/oxml/shape.py)（MIT）的元素顺序、关系和几何尺寸，接口与当前验收状态见[自研文档创作](docs/desktop-upgrade/self-office-authoring.md)。Dock 神奇效果的动态网格绘制核�?[AOSP View](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/View.java) �?[RenderProperties](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/libs/hwui/RenderProperties.h)（Apache-2.0）的硬件图层缓存规则；每帧变化的网格直接使用硬件 Canvas，预览按目标控件像素捕获，窗口动画保留原快照尺寸�?

XLSX 批量视口的错误码与空工作表范围表达参�?[calamine `CellErrorType` �?`Range`](https://github.com/tafia/calamine/blob/master/src/lib.rs#L135)（MIT），未新增依赖�?

XLSX TSV 引号、双引号转义�?CRLF 处理参�?[rust-csv �?reader](https://github.com/BurntSushi/rust-csv/blob/master/csv-core/src/reader.rs) �?[writer](https://github.com/BurntSushi/rust-csv/blob/master/csv-core/src/writer.rs)（MIT），未引入新依赖�?

表格界面的视口、Canvas 网格与活动输入框分层参�?[x-spreadsheet](https://github.com/myliang/x-spreadsheet)（MIT）；实现保留 Rust 单一工作簿状态与批量桥接，未打包该编辑器或新增前端依赖�?

XLSX 主题色、HSL 色调和样式读取参�?[calamine 样式解析](https://github.com/tafia/calamine/blob/master/src/xlsx/style_parser.rs)（MIT）；日期和错误类型处理参�?[calamine 单元格读取](https://github.com/tafia/calamine/blob/master/src/xlsx/cells_reader.rs)（MIT），未新增依赖�?

XLSX 选区格式写入参�?[ExcelJS 样式表](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/style/styles-xform.js) �?[XF 写入](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/style/style-xform.js)（MIT）的字体、填充、数字格式及 XF 复用；元素顺序按 [Open XML SDK SpreadsheetML schema](https://github.com/dotnet/Open-XML-SDK/blob/main/data/schemas/schemas_openxmlformats_org_spreadsheetml_2006_main.json)（MIT）核对。本工程自行补丁�?XML，以范围差量记录撤销，保留无关样式、公式缓存和工作簿部件，未新增依赖�?

XLSX 行高、列宽与隐藏状态的文件结构参�?[ExcelJS RowXform](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/sheet/row-xform.js) �?[ColXform](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/sheet/col-xform.js)（MIT）；重叠列定义参�?[Apache POI ColumnHelper](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xssf/usermodel/helpers/ColumnHelper.java)（Apache-2.0）按后续明确属性覆盖、其余继承的处理。尺寸模型与历史�?Rust 持有，界面沿�?x-spreadsheet 的视口分层思路，以实际 Normal 字体测量投影原生尺寸，未新增依赖�?

窗口边缘触摸参�?[AOSP Android 15 ViewGroup.dispatchTouchEvent](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/view/ViewGroup.java#L2622)（Apache-2.0）的移动拦截、`requestDisallowInterceptTouchEvent` 与子视图取消语义：短按继续送达内容，识别到越过系统阈值的法向拖动后，由平台取消子触摸并接管缩放。同路径对照 AOSP [DragResizeInputListener](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/libs/WindowManager/Shell/src/com/android/wm/shell/windowdecor/DragResizeInputListener.java)（Apache-2.0）：仅移动显示模式启用边缘命中，桌面显示模式�?`ACTION_DOWN` 前放弃命中，边缘点击与滚动留给窗口内容。伴侣端独立窗口不做自定义边缘命中；Windows 最大化/还原等系统操作的回传行为对照 [Microsoft WM_SYSCOMMAND](https://learn.microsoft.com/en-us/windows/win32/menurc/wm-syscommand)，macOS 原生缩放语义�?[NSWindow.StyleMask.resizable](https://developer.apple.com/documentation/appkit/nswindow/stylemask-swift.struct/resizable)，Linux 端缩放开关见 [GTK3 Window.set_resizable](https://docs.gtk.org/gtk3/method.Window.set_resizable.html)�?

底栏的附着卡片�?Dock 窗口预览参�?[DankMaterialShell v1.5.3 Connected popout](https://github.com/AvengeMedia/DankMaterialShell/blob/v1.5.3/quickshell/Widgets/DankPopoutConnected.qml) 与工程现有顶栏几何：23dp 连接圆角沿实际轨道边缘朝工作区镜像，四个方向均限制在安全区域内；自行实现 Android View 适配，未引入 QML 运行库。设�?�?底栏可独立启用时钟、系统信息和运行应用，状态取�?Android 电量及当前网络；运行应用按真实桌面窗口和应用身份聚合，最小化窗口可恢复，固定应用不会�?Dock 运行区重复�?

## 第三方组件与许可

随包 Linux 运行时以独立可执行文件与独立压缩包形式分发，不与应用自身�?Java/Kotlin 代码链接或静态合并，各自遵循其原始许可证：Termux proot（含 loader、libandroid-shmem、libtalloc）为 GPL v2，Alpine minirootfs 基础系统�?MIT，其�?BusyBox �?GPL v2、musl libc �?MIT。上述组件均为未修改的官方构建（proot 仅为通过安装器解压而重命名�?`libproot.so`），许可证与获取源码的完整说明见[随包 Linux 资源说明](app/src/main/assets/linux/README.md)�?

市场参考本�?LanzouPlus �?`project/lanzouyou-market/src/market_repositories/aggregation.rs` �?`publication.rs`，将已批准的 Gist 评论合成固定批次，在发布验收后登记。离线工具接�?GitHub CLI 的两种分页输出。[GitHub CLI](https://github.com/cli/cli/blob/trunk/pkg/cmd/api/api.go)

## License

本项目自有源码使�?Apache-2.0；第三方组件按上述来源及随包许可证分发�?

### Connected 顶栏来源

三段布局�?Connected 弹卡参�?[DMS v1.5.3](https://github.com/duxlabs-dev/dux-shell/tree/v1.5.3/quickshell) �?DankBarContent、DankPopoutConnected、Theme �?AnimVariants；Android 使用 dp 对应其逻辑坐标。普通圆角与 Connected frame 圆角分别默认 12dp �?23dp，段间距默认 4dp；现�?4dp 外边距之外，三段左右内边距默�?4dp。窗口布局另参�?[niri v25.11](https://github.com/YaLTeR/niri/blob/v25.11/docs/wiki/Configuration%3A-Layout.md)，其窗口 gaps 与顶栏间距是不同配置。Android 绘制实现不承诺与 Qt 逐像素一致�?

内置应用显示名沿用启动台标签覆盖存储；交互参�?[Lawnchair CustomizeDialog](https://github.com/LawnchairLauncher/lawnchair/blob/ebc3ac9fabfca89122a609dcf682641c6252888c/lawnchair/src/app/lawnchair/override/CustomizeDialog.kt)，未引入其代码�?

移动模式抽屉和图标拖放参�?[Lawnchair/Launcher3 AllAppsSwipeController](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/touch/AllAppsSwipeController.java)、[BaseSwipeDetector](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/touch/BaseSwipeDetector.java)、[DragLayer](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/dragndrop/DragLayer.java) 与[配置常量](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/res/values/config.xml)（Apache-2.0）：沿用手机抽屉 0.4 完成阈值、按速度结算�?100�?00ms 拖放吸附。自有应用以实际图标为锚点，使用自行实现的二次贝塞尔轨迹，时长参�?[Quickstep 应用启动](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/QuickstepTransitionManager.java)�?500ms；外部应用使�?[Android ActivityOptions](https://developer.android.com/reference/android/app/ActivityOptions#makeScaleUpAnimation(android.view.View,%20int,%20int,%20int,%20int)) 的公开锚点缩放接口。竖屏设置的主从页面状态参考工作区 FlutterDesign �?settings_page.dart �?app_master_detail_page_route.dart，横屏保留双栏布局�?

移动模式抽屉按可用宽度分列，应用列表纵向滚动，长按图标可拖到桌面。纵向应用网格参�?Lawnchair 的应用抽屉实现�?[Lawnchair All Apps](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/allapps/ActivityAllAppsContainerView.java)

HTML 壁纸暂停或更换时，只控制壁纸自身�?WebView 和已排队的动画帧。同一进程中的浏览器与 hegimi 可继续运行�?[Android WebView 生命周期](https://developer.android.com/reference/android/webkit/WebView#onPause%28%29)

视频壁纸 GPU 采样沿用工程已有 `FsrEasuEffect` �?Media3 `GlEffect` / `BaseGlShaderProgram` 结构，并参�?[AndroidX Media3 1.11.0 视频帧处理](https://github.com/androidx/media/blob/1.11.0/libraries/effect/src/main/java/androidx/media3/effect/DefaultVideoFrameProcessor.java) �?[Presentation 缩放布局](https://github.com/androidx/media/blob/1.11.0/libraries/effect/src/main/java/androidx/media3/effect/Presentation.java)（Apache-2.0）；未新增依赖�?
