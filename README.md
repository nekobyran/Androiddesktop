# Androiddesktop

Androiddesktop 是开发中的 Android 桌面工作区。Kotlin 处理 Android 界面与生命周期，Rust 负责窗口、桌面项目、配置及协议等核心规则。桌面模式使用独立 DPI、字号和标准窗口标题栏；移动模式保留独立缩放与图标网格。内置文件、浏览器、文档、图片、音乐、视频和文本应用由同一窗口系统管理。图片支持实际编辑与原图副本导出，视频支持基础剪辑与 MP4 导出。完整升级仍在推进，实际完成范围及运行证据以[验收记录](docs/desktop-upgrade/verification.md)为准。

> 普通 Android 三方应用的跨显示器启动受系统权限限制。本项目使用用户授权的特权核心创建受信 `VirtualDisplay`，向对应显示器转发输入和真实画面。当前控制与本机画面通道通过已认证的 Unix socket 连接。配置档数量、Root、无线调试和系统权限能力取决于设备实际授权。

## 当前结论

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
| `NiriStyleWindowManager.kt` | 保留窗口状态、焦点索引和实时 bounds 快照，供无边框自由窗口层使用。 |
| `NiriWindowMotion.kt` | 窗口入场和焦点 scale/alpha/elevation 动画；移动/缩放使用直接手势驱动。 |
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

## 无边框自由窗口行为

```text
1. Dock 或启动台打开 App 时，新窗口以横向比例居中创建，并做轻微级联错位。
2. 桌面模式使用带标题和最小化 / 最大化 / 关闭按钮的标准标题栏；移动模式可使用半透明操作横条。
3. 点击操作横条弹出“最小化 / 全屏 / 关闭”；点击菜单之外区域自动收起。
4. 拖动操作横条按指针 1:1 移动窗口，不再依赖横向滚动列。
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
.\command\Build-Release.ps1
```

产物路径：

```text
D:\vibecoding\release\Androiddesktop\release\Androiddesktop-release.apk
```

首次构建前只执行一次 `.\command\Initialize-ReleaseSigning.ps1`，它会在 `app/signing/` 创建固定的 `androiddesktop-release.jks` 与 `release.local.properties`；两者都被 `.gitignore` 排除，必须一起安全备份。`Build-Release.ps1` 绝不会自动生成替代密钥：任一文件缺失会直接失败，避免版本之间随机换签。也可通过 `ANDROIDDESKTOP_KEYSTORE`、`ANDROIDDESKTOP_KEY_ALIAS`、`ANDROIDDESKTOP_KEYSTORE_PASS`、`ANDROIDDESKTOP_KEY_PASS` 显式覆盖本地签名配置。

## 原理边界

- `DisplayManager.createVirtualDisplay()` 可以创建虚拟显示，并把虚拟显示内容渲染到调用方提供的 `Surface`；但普通 App 创建的虚拟显示不等于可以任意托管其他 App 的 Activity。
- `ActivityOptions.setLaunchDisplayId()` 可以请求把 Activity 启动到指定 display，但系统会根据 display 权限、Activity 策略和 ROM 策略决定是否允许。
- Shizuku 的价值在于让普通 App 通过一个由 adb/root 权限启动的 Java 进程调用系统 API；这可以解释“无线调试 + 特权核心”的实现路线。
- 真正的 App 内桌面窗口需要同时解决：显示会话创建、目标任务启动、Surface 显示、窗口管理、输入坐标映射、焦点/键盘、生命周期和权限提示。

## 使用方向

1. 打开 App 后默认横屏进入 Material 3 风格正常 2D 桌面容器。
2. 点击 Dock 或启动台选择目标应用；目标会以横向无边框自由窗口打开。
3. 拖动标题栏或操作横条移动窗口；标题栏按钮或横条菜单提供最小化 / 全屏 / 关闭。
4. 拖动窗口边缘或角落连续调整尺寸；最小化后可从 Dock 点击对应应用恢复。
5. 点击“无线导引”查看并复制完整无线调试、shell core 和验证命令。


## 开源来源与复用

实现前先核对 GitHub 上的现有方案；下表记录实际引入的依赖，以及借鉴其流程后在本工程实现的逻辑。具体第三方文件继续遵循各自的许可和版权声明。

| 来源 | 复用或借鉴范围 | 许可 |
| --- | --- | --- |
| [Taskbar](https://github.com/farmerbb/Taskbar) | Android 桌面入口与窗口能力组织方式的参考 | Apache-2.0 |
| [AOSP Launcher3 / Lawnchair DragController](https://github.com/Goooler/LawnchairRelease/blob/trunk/src/com/android/launcher3/dragndrop/DragController.java) | 拖动来源、目标命中及结束时提交的流程参考；文件跨窗口拖放使用 Android `startDragAndDrop`、`DragEvent` 和原生拖动阴影 | 所参考文件标注 Apache-2.0 |
| [AOSP ViewGroup](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/ViewGroup.java) | 核对原生拖放按最上层可接收子树分发的规则；桌面文件使用独立的透明拖放目标层，避开文件窗口输入框截获 | Apache-2.0 |
| Lawnchair [TaskbarModelCallbacks](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/taskbar/TaskbarModelCallbacks.java) / [TaskbarView](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/quickstep/src/com/android/launcher3/taskbar/TaskbarView.java) | 包与 Android 用户联合身份、固定与运行项分组、按身份复用 Dock 视图的流程参考；本工程分组规则由 Rust 执行 | 所参考文件标注 Apache-2.0 |
| Lawnchair [PackageUserKey](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/util/PackageUserKey.java) | 包名与 Android 用户共同决定应用身份的规则参考；本工程以 `package@userId` 贯穿桌面记录、工作台与顶栏，旧记录在存储边界一次迁移 | 所参考文件标注 Apache-2.0 |
| [Lightning Browser TabPager](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/browser/tab/TabPager.kt) | 保留并重新挂载同一个 WebView 的标签移交流程参考；项目自行管理标签与窗口状态 | MPL-2.0 |
| Lightning Browser [BookmarkRepository](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/database/bookmark/BookmarkRepository.kt) / [HistoryRepository](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/database/history/HistoryRepository.kt) | 按 URL 更新收藏、记录重复访问、按标题和地址搜索的职责参考；本工程由 Rust 处理集合规则，Android 单线程持有 AtomicFile | MPL-2.0 |
| [Lightning Browser 下载流程](https://github.com/anthonycr/Lightning-Browser/blob/main/app/src/main/java/acr/browser/lightning/download/DefaultFileDownloader.kt) | Cookie / User-Agent 传递、文件名推断和 Android DownloadManager 的用法参考；下载状态由系统保存 | MPL-2.0 |
| [Material Components Android](https://github.com/material-components/material-components-android) | Material 控件、下拉栏及文件标签 `TabLayout`；参考 `ExtendedFloatingActionButton` 的取消标记，避免反转动画执行过期的隐藏回调 | Apache-2.0 |
| [AndroidX Media3 1.9.1](https://github.com/androidx/media/tree/1.9.1) | 播放器、同一 `Composition` 的视频剪辑预览和导出、编码与效果接口 | Apache-2.0 |
| [AOSP TextureView](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/TextureView.java) | 按平台 `getBitmap(width, height)` 契约获取缩放后的视频层，再组合本窗口内容，避免软件 Canvas 黑帧或截入其他窗口 | Apache-2.0 |
| [uCrop](https://github.com/Yalantis/uCrop) | 图片变换与裁剪坐标逻辑参考；本工程用 Android Matrix、原图区域解码及 AndroidX ExifInterface 实现编辑与输出 | Apache-2.0 |
| [Grafika EncodeAndMux](https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/EncodeAndMuxActivity.java) | 真实 AVC/EGL 测试视频的编码器排空与 MP4 封装流程 | Apache-2.0 |
| [Material Design Icons](https://github.com/google/material-design-icons) | 编辑动作与桌面文件类别的标准矢量图标 | Apache-2.0 |
| [LibreOffice 26.2.6.3](https://github.com/LibreOffice/core/tree/libreoffice-26.2.6.3) | 实际文档排版、编辑、保存和 PDF 导出的原生引擎，以及保留上游身份的 JNI 包装 | MPL-2.0 及随引擎分发的第三方许可 |
| [Noto Emoji](https://github.com/googlefonts/noto-emoji) | 文档引擎的单色 Emoji 轮廓字体 | SIL OFL-1.1 |

引擎来源、构建版本及对应源码见 [LibreOffice 原生引擎](docs/desktop-upgrade/libreoffice-engine.md)；图片和视频编辑行为、限制与实际输出验证见[内置媒体编辑器](docs/desktop-upgrade/media-editors.md)。打包许可证位于 `app/src/main/assets/office/licenses`。

## License

本项目自有源码使用 Apache-2.0；第三方组件按上述来源及随包许可证分发。
