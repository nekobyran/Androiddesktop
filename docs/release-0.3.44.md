# Androiddesktop 0.3.44

versionCode：48。提供 ARM64、ARMv7、x86_64、x86 四种正式签名 APK。

## 安装包体积

四个 APK 分别按 CPU 架构打包，均小于 10 MB；手机通常使用 ARM64 包。

| 架构 | 文件字节数 | 大小（十进制 MB） |
| --- | ---: | ---: |
| ARM64 | 9,096,906 | 9.10 |
| ARMv7 | 7,409,362 | 7.41 |
| x86_64 | 9,903,806 | 9.90 |
| x86 | 9,944,754 | 9.94 |

这是移除 LibreOffice 后的包体积。自研 Office 目前为基础 DOCX/ODT 编辑器，完整 WPS 级生产能力仍在开发。

## 文档入口

- “文档”窗口切换到自研 `SelfOfficeWindowPanel`。
- 生产入口仅支持编辑 DOCX 与 ODT；XLSX 只有 Rust 文件模型，PPTX/PPT、PDF、ODS/ODP 等没有生产编辑入口。
- 不支持的格式会显示明确提示，原文件保持不变；文档应用不再被注册为这些格式的默认内置处理器。
- 同一 URI 只保留一个文档窗口；另存为名称与当前 DOCX/ODT 格式一致。

## 非自有文档核心

- 移除 LibreOffice 的 Kotlin/JNI、C 包装、HTML、字体、许可证资源、准备脚本与旧测试。
- Gradle 不再下载或合并 LibreOffice 原生库和资源。
- Debug 与 Release 构建会检查生成的 APK，发现旧引擎文件即失败，避免残留生成物被误认为已清理。
- 移除仅服务旧引擎的 Rust 注释转换、分块计算、`html-escape` 依赖及其 JNI 入口。

## 保存与恢复边界

- 本地 `file://` 文档使用 `AtomicFile` 提交。
- 系统共享的 `content://` 文档禁止不可靠的原位覆盖，保留未保存内容并要求“另存为”到本地文件。
- 冷启动不恢复未保存内容。进程终止后重新打开文件得到最后一次成功保存的版本；最近文档索引不保存编辑正文或 revision。

## 系统设置同任务跨包跳转

真实平板 Android 16 上，系统设置可能在同一个任务内跳转到另一个包的前台 Activity。此时 `topActivity` 的包名已经不等于最初登记的目标包，但任务根仍是系统设置；旧 `task-status` 只比较前台 Activity 包名，会把这次合法跳转误判为“目标包不在顶部”并返回错误。

`ShellCoreMain` 已修正任务归属判断：前台包名不匹配时，同时检查任务的 `baseActivity` 与 `baseIntent` 组件是否属于目标包。根节点匹配时仍返回同一个 `taskId`，并把 `redirected=true` 随状态返回，供调用方区分“同任务跨包跳转”和真正的任务缺失或归属错误。

Android 16 平板上的候选记录已确认同一个任务的根为系统设置、前台为厂商无线设置，状态返回 `redirected=true`。完整画面与交互验收尚未通过，随后设备断开；正式 APK 已构建，平板复测保留为待完成。

## 外部应用窗口缩放与编码器尺寸

真实平板 Android 16 的外框曾从 `1462×1932` 调整到 `2968×1974`：`displayResize` 已成功更新 VirtualDisplay，但系统编码器持续报告旧尺寸 `1462×1932`，宿主 decoder 也继续使用旧配置，表现为外框变化而内容没有跟随。

现在独立应用窗口在任一边变化达到已提交显示尺寸的 6% 时执行实际显示尺寸更新；更小的拖拽差异继续由 SurfaceView 按当前窗口尺寸缩放已有画面。尺寸变化沿用同一 `displayId`、应用任务和流 socket，释放旧编码器及旧输入 Surface，按 scrcpy `SurfaceEncoder` 的完整生命周期创建新编码器和新 Surface，再请求关键帧。宿主收到新宽高后重连 decoder，并重新通过 AVC 输出、PixelCopy 与任务身份确认首帧。

拖拽仍以 160 ms 去抖合并；请求执行期间产生的最终尺寸会在成功后继续处理。后台窗口恢复时应用相同的 6% 门槛，并在实际更新显示尺寸后同步重建 decoder。小尺寸差异不更新 VirtualDisplay，触摸坐标分别按当前 View 宽高与当前逻辑显示宽高映射。

短暂失焦的 750 ms 宽限期间，返回前台的快速恢复分支会重新调度最新尺寸，补齐“缩放尚在去抖等待时切走，去抖在后台到期后立即切回”的遗漏。该分支继续复用运行中的 decoder；只有达到尺寸门槛时才按原有路径重建。

编码线程的 codec-config 与 packet 提交现在同时在 `clientLock` 内核对编码 generation；输出格式变化、csd 缓存和媒体 packet 提交均拒绝旧编码会话。旧线程不会在新编码器配置完成后把旧 config 或帧混入新 decoder。

`displayStats` 内部诊断新增 `logicalWidth`、`logicalHeight`、`codedWidth`、`codedHeight`，用于分别核对 VirtualDisplay 逻辑尺寸与实际编码尺寸，不进入用户界面。

参考依据：

- [scrcpy SurfaceEncoder](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java)：编码器与输入 Surface 的重建、停止、释放生命周期。
- [AOSP Android 15 MediaCodec](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/media/java/android/media/MediaCodec.java)：csd/codec-config 必须先于帧，`INFO_OUTPUT_FORMAT_CHANGED` 后的数据遵循新格式，输出 buffer 必须释放。

手机 Android 12 的 Debug 专项已通过：初始逻辑/编码尺寸均为 `800×600`；3% 调整不重建；大幅调整及短暂失焦后均更新到 `1100×800`；后台挂起后改为 `960×700`，恢复时逻辑/编码尺寸一致、真实首帧重新就绪，`displayId` 与任务保持。最终专项 1/1、4.894 秒、无跳过。正式签名包已构建，实际窗口拖动与切窗验收继续记录在下方验证汇总。

## CORE 升级替换

CORE 控制协议由 11 升至 12，Shizuku UserService 的版本组件由 3 升至 4。旧版本 CORE 即使在 APK 覆盖安装后仍存活，也会被新客户端识别为协议过期，通过现有 `stale-core-protocol` 路径解绑并替换 UserService，再启动当前 APK 的 CORE，确保新的编码器尺寸修复生效。

新 UserService 的 CORE 探测也要求协议 12；发现旧 CORE 后沿用现有旧进程清理及 socket 释放流程。手机 Debug 覆盖升级已验证旧 CORE 自动退出并创建新 CORE，Shizuku 服务保持运行；没有人工结束 CORE 或从电脑另行启动。协议 12 APK 的缩放专项通过。正式包的安装与运行结果另行记录。

## 打印

自研编辑器使用 Android `PrintManager` 打印当前 HTML 页面；系统可按打印服务能力输出 PDF。应用没有独立的 PDF 编辑、PDF 新建或 PDF 导出功能。

## 验证汇总

- 四 ABI Debug 与正式签名 Release 构建成功，APK 内无旧 Office 引擎。Debug Lint 为 0 错误、247 警告；`testDebugUnitTest` 为 `NO-SOURCE`。
- Rust 主机测试 231/231 通过；文件处理器路由 4/4 通过；包含短失焦交错的缩放专项 1/1 通过，无跳过。
- BRQ-AN00 / Android 12 上保留数据覆盖安装正式 0.3.44。应用自动切换到正式 CORE，Shizuku 服务保持运行；系统设置真实首帧约 905.96 ms。
- 正式窗口手动小幅/大幅拖动并切到另一窗口再返回：同一显示器和任务保持，逻辑尺寸从 `1182×1094` 更新到 `830×1094`，系统媒体诊断中的 encoder、decoder 均为 `830×1094`。已在本机查看窗口前后截图。
- 正式“文档”入口完成新建 DOCX、实际输入、另存到应用文档、关闭，再从文件选择器重新打开；已保存状态与测试正文保留。自动化触摸使用 80 ms 短按；零时长 ADB tap 曾未触发原生控件，没有据此修改触摸坐标。
- 全部测试后恢复正式宿主前台，开发包恢复原 `disabled-user` 状态，既有开发包和数据保留。正式版重新打开设置创建新的 `1246×1094` 会话，约 887.71 ms 确认目标任务与真实首帧。
- 宿主 UI 单轮交互的最后累计观察为 11,415 帧，P50/P95/P99 为 26/53/69 ms，janky 为 59.53%；同轮较早的 5,578 帧累计点为 26/57/73 ms、58.05%。两个累计点不是受控性能对照；整体高性能目标尚未达成。

文档功能类最终 15/15 通过，42.354 秒、无跳过，包含独立桌面/移动 DPI 与文字测试；两项原失败用例先单独复测为 2/2、6.968 秒。早期的两项失败发生在 320 CSS 像素夹具：Chromium 原生尺寸转整数 DIP 时向上取整，手机 DPR 3.25、宿主 density 1 下稳定度量只能落在相邻的 318/322 桶。两个 DOM 功能用例改用系统密度夹具，继续严格断言 320±1，独立 DPI 测试保持不变。

脱敏结果见 [验证汇总 JSON](../verification/release44-20261031/summary.json)。包含账号、网络名称的原始截图、UI XML 和设备转储仅保留在本机。
