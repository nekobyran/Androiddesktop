# Androiddesktop 完整升级验收

持续目标：完整升级应用分身、桌面与移动 UI、内置应用、多窗口性能和远程控制。整体状态为进行中。

## 2026-11-05 0.3.48 交付记录

自研 XLSX 已接入实际表格窗口与文件路由，Rust 负责输入类型、公式、TSV 批量编辑及差量历史，Kotlin 共用既有串行保存与生命周期。267 项 Rust 门禁通过，0 失败、0 跳过；Clippy 通过并保留 7 项已有警告。Android Lint 0 错误、263 警告，JVM 单元任务为 NO-SOURCE。

对话框关闭时丢失原窗口前台的缺陷，用旧主包和新测试取得真实失败：表格仍可见，但 Niri 焦点转至另一窗口、foreground=false。修复后相同表格流程通过；最终表格 E2E 6.299 秒、文档 IME 关闭 3.263 秒、程序化 viewport 往返 3.564 秒。程序化用例在旧包也通过，未将其当作连续手势缺陷的复现证据。

首次正式 UI 发现真实拖边恢复后页面放大，暂缓发布并补齐与文档页一致的 viewport 约束。更新后的正式包再以同样手势完成 1120→675→1120 往返，主代理查看了实际缩窄和恢复稳定图，中文首字、保存按钮和底栏均完整。四 ABI 的版本、签名及所打包表格 HTML 与源码一致均已核验，ARM64 约 9.43 MB。原始截图、日志和设备状态仅留本机；公开范围见[版本记录](../release-0.3.48.md)和[脱敏汇总](../../verification/release48-20261105/summary.json)。完整 Office/WPS、实体设备核心与受控性能目标保持进行中。

## 2026-11-04 0.3.45 C5 交付记录

C5 四 ABI 正式构建和签名通过，最终图标实例隔离已在真实 Settings 开窗、拖边后查看，顶栏、窗口标题和桌面齿轮均完整。C4 的未改变边界证据继续使用：ZIP 创建/浏览/内部打开/选目录解压、DOCX 另存覆盖关闭重开、保留 Files/Office 从 200% 回 100%，以及 Shizuku 官方启动后宿主自动 core14、同显示器任务 resize 到 836×470 新首帧，均已完成实际操作。字体外部更改及退出恢复通过，QA 临时状态精确恢复并正常关机。

Rust 260/260，v14 顶栏 3/3、Dock 6/6，v15 三个失败点定点通过；没有重复整套门禁。C4 正常 120 文件目录性能对照结果混合，C5 原几何门禁因文件窗口偏移 1 px 退出，未启动 trace、没有有效最终包配对分数。整体性能目标、完整 Office 与物理设备验收继续进行。功能和性能的具体范围见 [版本记录](../release-0.3.45.md) 与 [脱敏汇总](../../verification/release45-20261103/summary.json)。

以下为按日期保留的历史过程，早期“待验证”或失败状态以对应日期为准。
## 2026-11-02 0.3.45 开发验证

前一轮 Rust 格式检查与 Clippy 通过，Clippy 报 6 条测试辅助代码未使用警告；完整测试 250 项通过、0 项失败，含 Niri 20 项。此后修复 Niri 过渡样式枚举映射并新增回归，251 项门禁等待运行。默认 C 盘临时目录下的 3 项 Office 测试曾报拒绝访问，切换 `TEMP` / `TMP` 到 D 盘测试目录后，三项单独重跑和完整测试均通过；该结果尚不足以确定唯一根因。

Android Debug v2 在 TopBar 可空性检查处编译失败，修复后 Debug v3 四 ABI 和测试 APK 构建成功；Lint 为 0 错误、251 警告，单元任务为 NO-SOURCE。首轮仪器测试共 44 项：37 通过、6 失败、1 跳过。分类为 Dock 3/3、顶栏 1 通过 / 1 跳过、显示模式 7/7、Niri 快照 5/5、嵌入显示 resize 0/2、Niri 工作区 6/9、Office 窗口 15/16；跳过的顶栏窄屏用例需要小于 600dp 的环境。

已修复两处生产问题：Rust 漏映射 Niri 过渡样式，以及顶栏运行图标默认内边距、对齐和 36dp 槽位被 34dp 父容器裁切。其余失败针对实际合同修正了测试时序、类型或线程处理，并提供可恢复的 400×800 紧凑屏夹具，保留功能断言。上述修复尚未重测；Rust 与 Debug v4 组合门禁正在排队，0.3.45 尚未发布。

正式 0.3.44 的对照基线按重复聚焦、切换、最小化恢复三段采集宿主 UI，样本数为 83 / 118 / 120，P95 为 7.144196 / 8.843036 / 9.870724 ms。`gfxinfo` 仅含末尾 120 项环形缓冲，不能视为完整 18 秒全部帧或嵌入视频帧率。完整 20 秒 Perfetto 调度轨迹的主线程 / RenderThread CPU 时间分别为 282.4 / 1186.74、349.6 / 756.52、224.79 / 641.65 ms，与 18 秒进程计数采样分开统计。基线见 `verification/release45-20261101/performance-qa/baseline-20261102-032835/summary.json`；本版性能对照尚待完成。

## 2026-10-31 0.3.44 自研文档接入与窗口内容缩放

移除 LibreOffice 原生核心、包装层、资源和旧测试，正式文档入口使用基础自研 DOCX/ODT 编辑器。四 ABI 正式签名包为 7.41–9.94 MB，ARM64 为 9,096,906 字节。WPS 级完整 Office 与生产 XLSX/PDF/演示文稿编辑仍未完成。

修复 VirtualDisplay 更新而编码器/解码器仍保持旧尺寸的问题；保留显示器和任务，在明显尺寸变化时重建编解码器，小幅变化保持画面伸缩。补齐 160 ms 缩放去抖期间失焦、750 ms 挂起前返回时漏调最终尺寸的问题。手机 Debug 缩放专项 1/1 通过，包含短失焦交错、3% 小幅调整、大幅调整和挂起恢复。

BRQ-AN00 / Android 12 上正式 0.3.44 保留数据覆盖安装、Shizuku 核心自动切换与真实首帧通过。手动拖动和切窗后，同一显示器/任务保持，逻辑、编码及解码尺寸均为 830×1094。正式文档入口完成实际输入、另存 DOCX、关闭与重新打开，正文一致。

Rust 231/231、文件路由 4/4、自研文档 15/15 和缩放 1/1 通过；文档类包含独立桌面/移动 DPI 与文字验证。Debug Lint 为 0 错误、247 警告，单元任务为 NO-SOURCE。两项窄屏 DOM 用例采用能精确表达 320 CSS 像素的系统密度夹具，保留 320±1 强断言；原始失败与前向修复保留在本机。

宿主单轮交互最后累计观察 P50/P95/P99 为 26/53/69 ms，11,415 帧中 janky 59.53%；同轮较早累计点为 5,578 帧、26/57/73 ms、58.05%。这些累计点不构成受控性能对照，整体高性能目标未达成。OPD2404 平板已断开，其 Android 16 完整画面与交互仍待复测。

详细范围见 [0.3.44 版本记录](../release-0.3.44.md)，脱敏结果见 [验证汇总](../../verification/release44-20261031/summary.json)。原始设备截图、账号/网络信息与转储不随源码 ZIP 发布。

## 2026-10-25 0.3.38 焦点连接复用与回收

`EmbeddedAppSurfaceView` 对普通失焦增加 750 ms 宽限，期间返回前台且解码器实际仍在运行时保留连接与画面；最小化和宿主 onStop 立即暂停。会话释放取消待执行回调，持续后台仍按原策略暂停并在空闲 8 秒后释放编码器。解码器运行状态用于排除已经结束的流，避免失焦期间 EOF 后复用停止的解码器。没有增加逐帧 Binder 转发。

最终 Debug 构建 `build-38-stream-state/` 四 ABI、测试包及 Lint 成功。`focus-38-final-debug-tests.log` 13/13、24.794 秒通过：8 轮 90 ms 失焦/聚焦期间显示保持 ON 且没有重连状态；人为关闭失焦中的流后恢复；持续后台显示 OFF，8.5 秒后协议统计 `encoderLive=false`；再次显示首帧且 displayId/taskId 保持；立即暂停、DPI/文字配置、FD 生命周期与 Shizuku 启动状态继续通过。

正式包候选阶段的 `stress-release-38/summary.json` 为 Passed=true：4 窗口、2 个真实外部 VirtualDisplay，全部最小化/恢复、原任务和显示器身份检查及清理成功，基线空工作区保留。宿主 312 个有效帧 P50 9.57 / P95 43.58 / P99 57.43 ms，关闭后匹配的活动 VirtualDisplay 为 0。该脚本已修正 PowerShell 变量大小写冲突、XML 原文件读取及遮挡窗口先经 Dock 激活的测试操作问题。

最终正式包重新构建与 Release Lint/测试签名通过，`stress-release-38-final/summary.json` 再次 Passed=true：315 个有效帧 P50 9.58 / P95 44.01 / P99 59.30 ms，四个窗口全部完成流程且 Cleanup.BaselinePreserved=true、RemainingTitles=[]。正式包设置下拉回归 1/1、3.208 秒通过。`release-0.3.38-verification.json` 汇总最终构建运行证据。

真机 BRQ-AN00 API 31 同一脚本对比见 `focus-38-performance-comparison.json`：0.3.37 为 345 帧、214 个 janky 帧、P50 25 ms / P95 46 ms；0.3.38 候选正式包为 362 帧、113 个 janky 帧、P50 22 ms / P95 46 ms。两轮各 24 次焦点操作与 3 组音量往返，均恢复音量 7。这是宿主 UI 单轮采样，P95 未改善，整体性能目标仍未通过。启动台搜索已在同一真机的华为百度输入法人工查看，EditorInfo 为 0x1a000005、mIsFullscreen=false，桌面和搜索栏保留在键盘上方。

最终正式包真机复测为 353 帧、181 个 janky 帧（51.27%）、P50 25 ms / P95 46 ms。没有稳定维持候选阶段结果，所有采样一并保留，继续以主线程长帧定位为后续方向；不将连接复用回归通过等同于整体流畅度目标通过。

## 2026-10-25 0.3.37 真机 Shizuku、DPI 与模式回归

[0.3.37 正式 Release](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.37) 已发布并核验为 Latest、非草稿、非预发布，四 ABI APK 与源码 ZIP 五项均 uploaded。发布证据为 `verification/desktop-upgrade/release-0.3.37-published.json`；最新交付记录为 `verification/desktop-upgrade/latest-release-delivery.json`。真机保留已启用的正式 0.3.37，开发包保持停用。

用户连接的 BRQ-AN00 / Android 12 API 31 上，0.3.36 已真实复现授权 UID 2000 后仍无法连接核心。SELinux 日志明确拒绝 `untrusted_app -> shell unix_stream_socket connectto`。当前由官方 Shizuku UserService 连接、验证核心对端 UID 并传递 ParcelFileDescriptor；应用使用带超时与关闭唤醒的双向连接，控制、持续输入、AVC 流均已迁移。参考来源已写入 README。

第二处真机失败为 `WindowContainerTransaction.setDensityDpi` 不存在；对照 AOSP Android 12、13、14 源码，确认该接口自 Android 14 引入。Android 11–13 使用 VirtualDisplay 的密度继承，Android 14 及以上继续使用任务密度设置。0.3.37 正式包真机 display 38 / task 83 Shizuku 首帧 640.22 ms，display 39 / task 84 系统设置已确认首帧；新的核心 PID 22339 经官方 UserService 冷启动后认证成功，协议 11、UID 2000。真实安装版本为 code 40 / 0.3.37。

冷启动后再次创建 display 40 / task 86，真实触摸 Shizuku 窗口的授权应用卡片后进入 `ApplicationManagementActivity`，任务仍位于 display 40，已人工检查窗口内实际画面，证明输入转发有效。汇总证据为 `verification/shizuku-regression/release-0.3.37-verification.json`。

`verification/shizuku-regression/build-37-api31/` 四 ABI Debug、AndroidTest、单元任务与 Lint 成功。真机 `physical/lifecycle-transport-debug-tests.log` 12/12（9.814 秒）通过，含独立桌面配置档激活、框架配置变化后有效 DPI/字体和同一 Dock 视图保持、隐藏两个显示器时字体不恢复、离开工作区字体恢复，以及 FD 双向传输、超时和阻塞读取释放。修复后的引导测试清理使用专门的文件夹删除动作，未删除其他桌面数据。

正式四 ABI 构建及 Release Lint/测试包签名见 `release-37-{build,checks}.stdout.log`；专用 MuMu 2（创建标识 1792820406245259）安装正式 x86_64 包后，设置下拉真实触摸与持久化测试 1/1 通过。真机 `physical/release-focus-summary.json` 记录 24 次焦点切换、3 组音量往返，音量从原值 7 改动后恢复。运行日志未出现移动模式回退或窗口启动终止。宿主 gfxinfo 332 帧、P50 27 ms、P95 57 ms、243 帧错过 deadline，性能目标仍未达成；不能把此样本写成视频 FPS 或高性能验收通过。

全部 Office、体积、远控及多窗口性能目标继续保持进行中。真机个人界面截图和完整 UI 树保留在本地，公开交付记录仅保留必要的运行证据。

## 2026-10-24 0.3.36 Shizuku 修复交付

0.3.36 / versionCode 39 已完成四 ABI 正式签名构建、Release Lint、测试 APK 构建与签名，并在专用 MuMu 2 / Android 15 x86_64 上安装运行。[0.3.36 Release](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.36) 于 2026-10-24 20:41:46（UTC+8）正式发布，已核验为 Latest、非草稿、非预发布；四 APK 和源码 ZIP 五项资产均为 uploaded，名称和字节数与本地产物一致。在线发布证据为 `verification/desktop-upgrade/release-0.3.36-published.json`，最新交付摘要为 `verification/desktop-upgrade/latest-release-delivery.json`。

UID 2000 的真实 Shizuku UserService 暂停 13064 ms 后仍由同一进程恢复；等待中的窗口没有提前进入失败终态，恢复后自动得到系统设置任务 31 / public display 5 的可见首帧，没有无线 ADB 并发启动。实际窗口输入进入 SubSettings，关闭后 DMS 匹配活动显示条目为 0。正式包的设置下拉真实触摸选择与偏好持久化测试 1/1 通过。最终证据见 `verification/shizuku-timeout/release-0.3.36-verification.json`；原 Debug 启动状态 6/6 和显示能力创建释放 1/1 是独立的早期证据。

自研 Office 新增 DOCX/ODT 包保留编辑保存与 XLSX 单元格/基础公式，合并宿主 Rust 测试 119/119 通过，严格 Clippy 与格式检查通过。它尚未接入 Android 编辑及排版界面；ARM64 APK 仍为 221500082 字节（211.24 MiB）。约 20 MB、WPS 级全部自研能力、完整多窗口压力和整套桌面升级继续验收，未标记完成。

## 2026-10-24 正式发布与多窗口验收基线

Android 本体 **0.3.35 / versionCode 38** 已正式发布至 [GitHub Release](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.35)，并已核验为 Latest、非草稿、非预发布。四 ABI 正式签名 APK 与对应源码 ZIP 共五项资产均为 `uploaded`；在线发布证据为 `verification/desktop-upgrade/release-0.3.35-published.json`。后文的开发版本与未发布描述保留为各轮历史记录。

当前正式包的性能证据仍限于 MuMu 1 的七次冷启动和启动台、控制中心、工作区开关六步交互：冷启动平均 918.3 ms，67 帧样本 P95 为 42 ms。该结果不覆盖完整多窗口压力；测试覆盖与原始数据见 `runtime/mumu-1/release-0.3.35-performance/summary.json`。

同一正式包新增单窗口预检：系统设置实际运行于 VirtualDisplay 2 / task 1730，首个经过 PixelCopy 与任务确认的画面为 800.26 ms（单样本）。设备截图 `runtime/mumu-1/multi-window-release-preflight/host.png` 已查看；通过该窗口真实关闭按钮关闭后，新鲜 UI 树中的窗口标题栏数量为零，显示器与任务状态分别留存在 `displays-after-close.txt`、`tasks-after-close.txt`。关闭后的单次宿主 PSS 为 79957 KiB、核心 PSS 为 53503 KiB，属于后续压力测量的基线，不代表峰值或长期内存预算。

该设备主屏实际支持 60 Hz 和 15 Hz，当前为 60 Hz；90/120 Hz 尚无运行证据。`uiautomator dump` 在外部应用获得焦点时返回虚拟显示器内的界面；返回宿主的 `singleTask` Activity 可以恢复宿主控件树，但也触发 Surface 恢复，因此这项准备操作不得混入纯窗口动画的帧时间采样。

完整升级仍需四个及更多真实托管窗口的压力、初始化中最小化和焦点中断、编码器回收、全部相关进程内存与尺寸/DPI 验收，以及 Windows 真实鼠标键盘、Alt+Shift 和全屏交互等证据。正式发布完成不改变这些验收项的状态。

## 2026-10-21 直连、静帧与生命周期修复

- 手动直连候选从自动发现的 6 秒租期分离；实际等待 33.78 秒并执行三次扫描后仍完成认证。Rust 全部 45 项测试及严格 Clippy 通过，Windows Debug 重建成功。
- 修复网关本地流超时退出，并按 scrcpy 使用 MediaCodec 静帧重复设置。新核心上静止 3.5 秒后的同一 TLS 连接继续出帧；Windows DLL 至 Android 核心和 FFmpeg 的链路在 6 秒内解码 63 帧，永久配对保持有效。
- 修复 Activity 销毁后启动台回调向关闭线程池提交任务；受信输入测试等待真实窗口焦点后，完整远控组合 7/7、12.637 秒通过。四 ABI、instrumentation、单元检查及 Lint 构建通过，证据 `runtime/mumu-1/remote-focus-ready-suite/`。
- Windows GUI 已实际显示桌面且画面时钟继续更新；鼠标双击未确认打开目标，后续前台恢复检查失败。Windows 输入、全屏、Alt+Shift 与失焦释放尚未通过；PDF 原文对象绘制、最终 Release 性能和正式交付继续推进。图片实际编辑五项、视频基本剪辑四项的已有证据仍保留，未退化为只读查看或播放。

## 2026-10-20 Windows 生命周期与开发产物

- Flutter 配对、远控输入及完整客户端回归共 24/24 通过；静态分析无问题。
- Windows Debug 构建通过，当前日志为 `windows-lifecycle-build/build-isolated-tracker-debug.log`。便携 Visual Studio 实例、并行 MSBuild 跟踪目录及缺失 Debug UCRT 已按真实失败前向修复。
- 原生窗口最小化和恢复成功；带工程内临时目录的验证进程已完成 MediaKit 初始化，并出现周期性的发现 UDP 端点。
- 当前客户端无遮挡前台画面已查看：`windows-lifecycle-build/client-current-foreground.png`。实际 Windows DLL 经 ADB 回环转发探测 Android 网关成功；配对、视频及真实鼠标键盘验收仍未完成，直连交互受其他任务持有的共享 UI 锁影响。MuMu 1 已在线，UID 1000 / 协议 10 核心复用成功。
- PDF 拆解对象的原生 tile、完整 release 多窗口性能与正式交付仍未完成；当前开发产物未发布为目标完成版本。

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

## 内置媒体、文件打开与 Office 窗口进展

- Office 最新完整 7 项实测全部通过（33.515 秒），覆盖 Unicode 编辑保存、交错文档隔离、编辑器关闭后的打印快照、后台初始化、三格式持久新建、只读/密码及保存失败恢复、真实工具栏格式与页面尺寸。详见 `libreoffice-engine.md`。不据此宣称复杂 Word/PDF 全部工具或 WPS 级生产能力已经完成。
- 官方内置音乐/视频使用 Media3 1.9.1，TextureView 遵循 managed 窗口层级；后台暂停、恢复和关闭释放已实测。图片使用异步采样和 Exif 1.4.2，支持缩放、拖动、旋转，关闭回收位图。
- 文本编辑支持 UTF-8/Unicode、编码选择、查找替换、保存快照、另存身份和脏关闭确认。首次五项媒体实测发现“放弃”会再次触发关闭确认，已把确认后的关闭动画从询问路径拆开。修复后的完整五项全部通过，32.122 秒，证据 `runtime/mumu-1/builtin-media-fixed/`。
- 媒体测试使用本地生成的真实 WAV、MP3 和 MediaCodec/EGL/MediaMuxer 编码的 AVC MP4，验证播放时钟、真实 TextureView 像素与释放。3200 × 2200 JPEG 覆盖 Exif 旋转、采样和手势。设备视频窗口图片已人工查看；首次宿主视频截图有 Windows 错误弹窗遮挡，不作为宿主视觉通过证据。
- `FileApplicationRouter` 统一应用内打开方式、显式外部 ComponentName、FileProvider 只读授予和后缀默认索引。默认应用界面用 Material 后缀与应用下拉；输入新后缀立即使旧列表失效。设置页 TextInputLayout 布局参数错误已修复；两项完整运行验证通过，覆盖 TXT/DOCX 真实窗口、菜单实际点击、每次询问、持久内置默认值、Activity 重启读取及显式“打开方式”。

### 2026-10-15 最新回归及视觉修复

- 功能测试通过后仍检查设备像素：发现 `enforceVisualPolicy()` 把 focused 弹窗的 elevation 归零，导致文本窗口盖住设置和打开方式。现保留窗口管理器的 focus elevation，用平台 Outline 的零 shadow alpha 保持圆角和无阴影外观。实测原生按钮坐标点击、弹窗层级及稳定画面全部通过；三张设备图片已人工查看。
- 最新默认应用测试 `runtime/mumu-1/file-applications-stacking-fixed/`：2 项，7.551 秒。媒体回归 `runtime/mumu-1/builtin-media-stacking-final/`：5 项，7.349 秒。Office 回归 `runtime/mumu-1/office-host-final/`：7 项，33.348 秒。各轮测试记录和对应生成文件独立保留。
- 最新四 ABI debug、debug instrumentation 和严格 Lint 构建位于 `media-office-lint-final-build/`。修复三个 SuspiciousIndentation 错误，并把 Gradle `abortOnError` 恢复为 true；当前 Lint 0 Error / 218 Warning。此前仅“Lint 任务执行成功”不能代表没有错误，已以实际 XML 报告补正证据。
- Windows 宿主取证仍受其他 Codex 窗口及 Git 错误弹窗遮挡，`office-host-final/host-office.png` 不作为视觉通过证据。宿主验证脚本现在检查实际前台状态，并在错误路径等待自身 instrumentation 完成，避免遗留并发测试。Android 设备图片和运行证据通过；无遮挡宿主取证仍待完成。
- 应用文档位置此前指向整个私有根目录，而且旧文件控制器只允许共享存储，导致新建 Word 无法从自己的文件选择器选取。控制器现在线程内建立 documents 目录，直接操作范围统一为共享存储和应用文档两个根；应用文档无需共享存储授权，父目录保持在对应根内。文件应用与媒体/Office 选择器复用同一位置列表，目录所属范围由 IO 结果提供，兼顾 Android 路径别名。三项完整实测通过（9.351 秒）：真实新建 Word、下拉进入应用文档、滚动并选中该文件、打开原生编辑器，以及此前全部默认应用检查。证据 `runtime/mumu-1/file-applications-documents-scope-fixed/`。
- 00:53 最新源码基线复验 `runtime/mumu-1/file-applications-baseline-final/` 三项全部通过，覆盖应用文档、默认应用重启持久化和原生窗口路由。对应四 ABI debug、instrumentation 与严格 Lint 构建 `managed-apps-document-scope-final-build/` 成功；阶段 APK 元数据记录于 `managed-apps-stage-artifacts.json`。此基线用于继续图片编辑及视频剪辑实现。

## 新增图片编辑与视频剪辑要求

2026-10-15 用户明确要求图片程序可以编辑、视频程序具有基本剪辑。已实现图片实际裁剪、旋转/翻转、亮度和对比度、撤销/重做及全分辨率 PNG/JPEG 副本导出；视频提供入出点、分割、顺序/合并、速度/旋转、真实 Composition 预览、MP4 导出与取消。实现及来源见 [内置媒体编辑器](media-editors.md)。

新增完整九项实测全部通过（18.641 秒），证据 `runtime/mumu-1/media-editors-full-regression/`。覆盖八种 Exif 的实际像素和方向、原图区域分辨率、FileProvider 与文件路径的同文件保护、真实 Material 比例下拉及小裁剪/多指手势；真实 AVC/AAC 拼接顺序和声音样本、速度/旋转、混合源尺寸与明确 720p 输出、排队及运行中的取消、TextureView 实际颜色、最小化释放和恢复、导出时继续编辑及撤销回已导出状态。对应严格四 ABI debug、测试 APK 与 Lint 成功，日志 `media-editors-export-diagnostic-build/`。

原有媒体、图片查看和文本功能再次完整回归通过（5 项 / 7.363 秒），证据 `runtime/mumu-1/media-editors-builtin-regression/`。最新 Lint 报告为 0 Error / 234 Warning；两张完整设备编辑器窗口图片已人工查看。该轮不进行 Windows 宿主截屏，不以设备截图代替宿主视觉验收。整机资源样本 CPU 47%，空闲 RAM 14.1 GiB；该样本仅说明本轮测试符合宿主资源约束，不作为应用性能提升结论。

两位 66 叶子代理完成实际源码只读审查，提出的来源别名、裁剪、画布、输出校验和脏状态问题均已前向修复。最初视频生成器因零超时排空编码器停滞，改用 Grafika 模式的 10 ms 排空；单次 MP4 尺寸检查曾未计轨道方向矩阵，已修正并用解码后的图片尺寸确认。首轮九项曾有两项失败：下拉测试未开启交互窗口检索，另一个窗口导出失败未记录具体错误；补足取证后针对性两项及完整九项通过，尚未将该次窗口导出失败精确归因于环境。全部失败记录保留，不计作通过。

复现入口：`command/Verify-MediaEditors.ps1`、`command/Verify-BuiltinMedia.ps1`、`command/Verify-FileApplications.ps1`、`command/Verify-OfficeWindow.ps1`。本轮四 ABI debug、instrumentation 与 Lint 已通过；当前仍是开发版本，正式签名交付与完整目标验收继续推进。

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
| 文件应用 | 拖动可视中间帧与窄窗口适配、内部存储拖到桌面；更多后缀及外部应用 URI 边界 |
| 内置程序 | 图片与基础视频编辑的九项实测已通过；继续验证尺寸/DPI、更多格式/媒体轨道、大文件与多窗口性能、PDF 全工具与生产流程 |
| Office | 全部工具操作、复杂文件与 PDF 编辑、多文档和长期性能、保存期间继续编辑及关闭路径；窗口与七项生产边界检查不构成 WPS 级完整生产验收 |
| 远程 | 流畅真实画面和输入、Alt+Shift 释放聚焦、权限保持/恢复、无障碍与无线调试设置 |
| 交付 | 完整代码审查、稳定签名构建、GitHub 推送与正式 Release |

## 测试边界

测试仅操作任务创建的 MuMu 1，Root ADB 由该模拟器开启。原有 MuMu 0 与 USB 真机未被用于此次运行检查。快速子代理此前重试及备用路径未取得源码执行证据，本轮短探测也未产出代码，由主代理按已授权的接管规则推进。所有原有非本任务改动和历史验证文件保留。

最终验收须使用对应影响的实际运行证据；任务记录、源代码检查、debug 编译与 UI fixture 不能替代生产功能和性能验证。

## 2026-10-17 媒体回归与远控输入集成

`office-rust-text-widget-pdf-diagnostic-fixed-build/` 已完成四 ABI、测试 APK 和 Lint；四个 APK 的原生库均确认包含新的批注 JNI 入口。三个针对性设备用例耗时 17.929 秒，Writer 多行、连续空格和同文重复提交的实际侧栏编辑通过；组件与 PDF tile 两项仍失败。证据：`runtime/mumu-1/office-rust-text-widget-pdf-diagnostic/`。

实时抓取 `runtime/mumu-1/widget-inflate-live/filtered-live.log` 确认组件的配置 ID 正确，失败源于外部布局中的普通 Button 被宿主 Material inflater 替换，触发 Theme.AppCompat 主题检查。独立平台 Context 修复已进入下一轮构建，未把 fixture 改为全限定控件来绕过问题。

实际两页 PDF 已拉取并经 Poppler 渲染，`export-page-1.png` 与 `export-page-2.png` 均已人工查看，黑字和红色矩形完整。原生 tile 的 alpha 范围为 0..0，全部 147456 个像素透明；文档模型及导出正常，tile 绘制问题继续定位，尚未完成 PDF 用户编辑闭环。

按用户最新规则，固定 Windows 快捷方式为 `C:/Users/Administrator/Desktop/project/Androiddesktop Remote.lnk`。已创建并回读确认目标为当前 Release EXE；`Build-DesktopRemote.ps1` 只在成功构建后更新同一链接。此检查未重新执行 Windows 构建或视觉验收。

最新构建 `widget-office-pdf-cache-forward-fixed-build/` 四 ABI、AndroidTest 和 Lint 成功，3 分 31 秒；Lint 为 0 Error / 248 Warning。实际 APK 的 DEX 已确认包含批注快照确认与启动台共享文件锁。MuMu 1 的 `runtime/mumu-1/widget-office-pdf-cache-forward/` 共运行 19 项，11 项通过、8 项失败，逐项记录见 `results.json`。

- 启动台缓存三项全部通过：多个 Repository 实例并发写入完整快照、并发写入后图标可解码，以及自定义图标跳过系统图标比较。写入使用 AtomicFile 与进程共享文件锁，图片压缩在锁外执行。
- Office 原生批注三项、Calc/Impress 格式与菜单三项通过。Writer 侧栏多行编辑的原生 HTML 已包含正确文字和连续空格，但 Android HTML 解码改变了空格与段落换行，导致确认失败；正在将该文本转换移到 Rust 核心。
- 系统组件八项中，尺寸提交与首次配置取消两项通过；其余六项取得已附着 HostView 后仍无预期内容。旧 fixture 的内容存在，下一轮将记录实际子树，继续定位新组件内容未加载的原因。
- PDF 已实际通过 Draw 可编辑导入、复制成两页、导出两页标记像素、源文件仍为一页和重开检查；重开后的原生首块 tile 为空白，完整 PDF 用例尚未通过。实际窗口路由检查排在该断言之后，尚未执行。

- 当前已安装 APK 的图片编辑 5 项、视频剪辑 4 项真实仪器测试全部通过，耗时 25.064 秒。证据和实际输出位于 `runtime/mumu-1/media-current-input-stage/`；覆盖原始图片、实际 MP4、裁剪与方向、轨道和时长、取消、预览与前后台恢复。
- 远控 Rust 输入核心完成 21 项运行时测试；FFI 两项真实 RED 后集成六个当前操作。最终共 42 项测试通过，严格 `clippy --all-targets -- -D warnings` 和格式检查通过；日志为 `remote-input-integrated-tests-final.log`、`remote-input-integrated-clippy-fixed.log`。Flutter 分析及 23 项测试通过。
- Android 主屏镜像实测通过：TextureView 解码到探针颜色，黑边首次按下和滚轮被拒绝，拖动出界的 UP 夹取到主屏边缘，释放捕获后原 Activity、任务及主屏保留。证据：`runtime/mumu-1/remote-input-texture/instrumentation.log`。
- 新设备输入验证暴露了原生悬停状态缺陷：没有对应悬停时重复 HOVER_EXIT 被 Android 拒绝；已有悬停时重复 HOVER_ENTER 也被拒绝。当前核心按实际状态释放悬停，并将进入意图注入为 Android HOVER_MOVE，由平台建立或更新悬停。修复后的 Android 远控六项已全部通过，证据为 `runtime/mumu-1/remote-widget-office-ack-fixed/instrumentation.log`；Windows 实际操作仍待验收。
- AppWidget 和 Office 新增测试仍在前向修复。此前 AppWidget 7 项中 4 项通过，Office 导出及批注 7 项中 5 项通过；不能将它们计为完整组件或 Office 生产验收。整体升级保持进行中，尚未提交、推送或正式发布本阶段改动。

## 2026-10-16 浏览器、Dock 与截图集成

本节新增功能已经完成下列分组设备检查，整体验收及正式签名交付继续推进。

- 浏览器收藏/历史由 Rust 处理 URL 身份、排序、独立集合、Unicode 搜索和分页，Android 单 IO writer 使用 AtomicFile；下载由系统 DownloadManager 保存进度和完成文件 URI。收藏、历史、下载和页内查找已接入浏览器，工具页使用整个内容高度，后台下载面板停止轮询。
- 浏览器与文件标签 MOVE 仅预排并平移邻居，UP 一次提交并在 pre-draw 中执行 FLIP；取消保留顺序，标签拖出传递实际屏幕坐标和原来的 WebView/目录 View。
- Dock 用 `package@userId` 区分分身，由 Rust 计算固定目标、后台应用和内置窗口预览。Android 按身份复用 item View；固定运行项使用黑点。旧固定包名列表一次迁移为当前用户身份列表，成功后移除旧键。
- `WindowFrameCache` 和 Niri 预览各有独立 8 MiB 预算；不能把全应用描述成仅 8 MiB。捕获最长边 640px，PixelCopy 直接缩放；每个身份可弱绑定多个 ImageView，淘汰与清空同步移除画面引用。已发布帧交由 GC 回收，动画临时持图单独跟踪。
- 构建使用项目脚本、单 worker 和低优先级。主机 `Win32_Processor.LoadPercentage` 与真实性能计数器不符；资源门禁改以 `Processor(_Total) / % Processor Time` 实测值判断。测试目标仍仅为任务拥有的 MuMu 1（127.0.0.1:16416）。

Rust 78 项通过（54 unit + 10 browser library + 6 desktop files + 8 Dock）；严格 Clippy 首次发现 JNI 条目放在 test module 之后，移动后 `clippy --all-targets -- -D warnings`、Dock 8 项复验和 fmt check 均通过。日志：`browser-dock-rust-tests.log`、`browser-dock-clippy-fixed.log`、`browser-dock-native-final.log`、`browser-dock-fmt.log`。

| Android 检查 | 结果 | 证据目录（`runtime/mumu-1/` 下） |
| --- | --- | --- |
| 浏览器 6、文件标签 2、真实双 VD 1、收藏历史 1、下载 6、缓存 4、工具页 1、Dock 2、中断动画 3、截图 5 | 31 项 / 45.196 秒 | `browser-dock-snapshot-direct/` |
| 根拖放目标层及图标按钮修复后的浏览器/文件标签/Dock | 10 项 / 14.396 秒 | `tabs-native-drag-target/` |
| 文件引用、真实触摸及鼠标、重建后打开、满网格实际位置、340/900px 切换 | 5 项 / 8.186 秒 | `desktop-files-reflow-final/` |
| Office 原生查找替换及只读保护 | 2 项 / 4.918 秒 | `office-find-replace-focus-final/` |
| 视频编辑及导出，释放解码器后的真实绿色缩略图像素和 640px 上限 | 4 项 / 16.747 秒 | `video-snapshot-browser-dock-final/` |
| 原有图片/文本/MP3/WAV/AVC 窗口 | 5 项 / 8.317 秒 | `builtin-media-drain-final/` |
| Office 生产边界、保存、密码、页面及工具栏 | 7 项 / 34.233 秒 | `office-browser-dock-host-final/` |

最新四 ABI debug、instrumentation、单元任务及严格 Lint 构建为 `file-office-reflow-final-build/`（4 分 4 秒，0 Error / 237 Warning）。产物为 `0.3.34-dev`，不能将旧的正式 v0.3.34 Release 当成本目标交付。各组日志对应其构建阶段；后续仅按实际修改影响复验，没有把重复执行数当成新增用例。

截图路径已改为本窗口的软件绘制、局部 Surface PixelCopy 及缩放后的 TextureView 像素组合。异步回调冻结几何，尺寸或位置变化时丢弃结果；不会截入覆盖窗口。五项截图检查覆盖真实红色 Surface 的同回合最小化/恢复、被绿色窗口覆盖后的独立图像、TextureView 和窗口 chrome、预算淘汰，以及关闭系统动画。启动台、对话框和预览反转也会取消旧隐藏回调，从当前属性继续。

失败与修复记录均保留：早期身份调用方仍传包名导致启动崩溃；下载夹具被 MuMu 1 继承的失效全局代理转发至 127.0.0.1:17888；原生拖放被前面的输入控件截获；旧桌面重排在 layout 前累加位移；查找面板初始不可聚焦。下载检查现在仅在本任务设备上临时采用直连，并在 finally 恢复三个原设置，已核对恢复成功。

基础 AVC 夹具曾以零超时排空导致背压停滞，整组未通过。仅停止本任务测试包后，按已验证的 Grafika 排空方式改为 10ms，再次完整五项通过；验证脚本也加入五分钟门禁。没有以旧文件覆盖代码或把中止的执行记为通过。

已人工查看浏览器移交、文件拖动、Dock 恢复及窄文件菜单画面；Office 的 Windows 宿主窗口已完成无遮挡取证。部分设备图被连续反馈排队的系统 Toast 覆盖，不构成完整视觉通过。桌面下系统 Toast 字号和队列需改为应用内 Material 反馈。

双 VD 样本：display 6/7，初始可见约 1072.6/1570.7ms，六次恢复约 284.3–730.5ms，宿主 App PSS 活跃/后台/最终为 302742/293465/247574KB。它是 debug/MuMu 单轮样本，不包含核心与被嵌入应用，不据此宣称全应用性能提升。

下一阶段重点：DesktopItemRecord 与工作台保留分身 userId；移动组件与全局视觉反馈；完整多窗口 release 性能、真实网站负载、复杂 Office/PDF、远控和 Root su 正向授权，以及最终签名及正式 Release。

## 2026-10-16 分身联合身份与 Material 反馈

桌面记录、文件夹中的应用、工作台和顶栏现在统一使用 `package@userId`。桌面 `items` 与工作台 `state` 在存储边界各迁移一次，成功写入新版本才删除旧键；损坏的旧记录保留原值并暴露错误。分身重命名后，运行窗口与入口按身份更新标题，冷启动读取持久化分身目录。

应用内的 32 处系统 Toast 已换为 Material Snackbar。相同宿主连续反馈更新当前提示和显示期限；宿主销毁或异步回调的 anchor 已分离时，不再挂载提示。反馈由当前窗口的密度与文字配置布局。

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| Rust 联合身份、迁移及原有核心 | 90 项通过；fmt、严格 Clippy 通过 | `clone-identity-test-final.log`、`clone-identity-fmt-final.log`、`clone-identity-clippy-final.log` |
| 四 ABI debug APK | 构建成功，4 分 1 秒 | `clone-feedback-four-abi-build/` |
| AndroidTest、单元任务及 Lint | 构建成功，2 分 42 秒；单元源集为空；Lint 0 Error / 242 Warning | `clone-feedback-tests-build/` |
| 桌面分身持久化 6、反馈 5、真实双分身窗口入口 1 | 12 项 / 11.479 秒通过 | `runtime/mumu-1/clone-feedback-first/` |
| 桌面文件拖放及记录回归 | 5 项 / 7.877 秒通过 | `runtime/mumu-1/clone-feedback-desktop-files/` |
| 工作台迁移、损坏状态保护、双分身选择及重建 | 3 项 / 4.153 秒通过 | `runtime/mumu-1/clone-workbench-theme-fixed/` |
| 最终 APK 分身持久化、反馈、双分身窗口与工作台 | 15 项 / 14.077 秒通过 | `runtime/mumu-1/clone-feedback-serialized-final/` |
| 最终 APK 应用内 Root 授权、新启动及免首次授权恢复 | 1 项 / 1.253 秒通过 | `runtime/mumu-1/root-authorization-serialized-final/` |
| Root 单通道进程冷启动及并发启动合并 | 16 次采样，核心峰值 1，自动恢复成功 | `runtime/mumu-1/root-only-serialized-final/` |
| 设置页授权后滚动位置、分类切换位置 | 同分类保留位置；切换分类从顶部开始 | `runtime/mumu-1/root-settings-scroll-final/` |

最终四 ABI debug、测试 APK、单元任务及严格 Lint 构建 `clone-feedback-root-serialized-settings-final-build/` 成功，Lint 为 0 Error / 244 Warning；单元源集为空。该构建包含 Root 并发串行修复与设置滚动修复，产物元数据见 `clone-feedback-stage-artifacts.json`。构建在单核、Idle 优先级下执行，避免与其他工程争用宿主资源。

已人工查看 `clone-entrypoints.png`：用户 12/13 的 Settings 各有真实窗口和独立顶栏按钮，点击按身份切换，并且重新打开同一身份复用已有会话。`native-file-drop.png` 中的 Material 提示在桌面窗口内完整显示，原文件拖放流程仍通过。Workbench 的实际显示器为 13/14，释放再重建后显示器 15 仍启动所选用户 13。当前版本仍为 `0.3.34-dev`。

Root 前置授权通过 MuMu 1 的正规 KernelSU 3.2.5 管理器开启，仅授予当前开发应用 UID 10052。最终 APK 由应用自己的 `RootCoreBridge` 调用标准 `su` 得到 UID 0，先启动核心 PID 42150，再停止并免首次授权恢复为 PID 42169，两次均通过协议 9 和受信显示器检查。保留 Root 单通道设置并强制停止应用及该核心后，冷启动自动恢复为 PID 42350，16 次进程采样的核心峰值严格为 1；并行的 probe 复用已有核心。

该轮发现 `app_process --nice-name` 的内核 `comm` 仍为 `main`，旧停止检查会拒绝真正的核心；当前改为通过 `ps -p PID -o NAME` 严格检查 `adesktop_core`。Root 已加入进程启动恢复门禁，后台启动入口串行执行并再次探测，修复 autostart 与 probe 同时拉起两个核心的问题。KernelSU 的 `su_compat` 按获准 UID 提供标准 `su`；ADB 或其他 UID 找不到实体 `su` 文件，不能替代对获准应用的实际授权验证。

设置页在同分类刷新时于 pre-draw 恢复旧滚动位置。实际点击 Root 授权前后，按钮边界均为 `[314,438][808,494]`；切到显示后再返回窗口分类，两页标题均从 y=198 开始。设备截图 `root-settings-scroll-final/root-settings-scroll.png` 已人工查看。完整目标继续推进，真实第三方 AppWidget、Office/PDF 生产流程、远控、release 性能及正式交付仍有待完成。

## 2026-10-17 组件平台 inflater 与真实指针验证

`platform-widgets-office-pointer-build/` 四 ABI debug、AndroidTest、单元任务与严格 Lint 构建成功。MuMu 1 运行 `DesktopAppWidgetTest` 与 `OfficePointerGesturesTest`，9 项中 7 项通过、2 项失败，46.572 秒；证据为 `runtime/mumu-1/platform-widgets-office-pointer/instrumentation.log`。

组件原先的“无法添加微件”已由实时过滤堆栈定位：Activity 的 AppCompat Factory2 将第三方 RemoteViews 的平台 Button 替换为要求 AppCompat 主题的 MaterialButton。Host 及新 HostView 现在用 application 的独立平台 Context，并复制当前 Activity 的 Configuration。7 项通过覆盖真实普通 Button、配置/重配、更新与生命周期等；DPI 恢复用例过早读取了同尺寸的待替换 HostView，等待条件已修为新实例挂载，密度、字号和 options 断言保留，待复验。

真实鼠标双击未选择 Writer 标记词，触屏断言尚未执行；正在增加实际事件目标诊断。PDF 的两页导出经 Poppler 渲染保留黑字与红矩形，但 Draw 原生 tile 仍全透明；下一轮同时记录匹配 C ABI 的 view ID/视图数/edit mode 和哨兵缓冲区写入情况。此阶段未通过完整验收，保持开发版本。

复验：`widget-pointer-pdf-probe-build-fixed/` 四 ABI APK、AndroidTest、单元任务及 Lint 构建成功。`runtime/mumu-1/widget-pointer-pdf-probe/` 10 项中组件 **8/8 全部通过**；Writer 双击与 PDF tile 两项仍失败，总 47.318 秒。PDF 初始化前后始终各有一个有效 view，重开保存 ID=2；激活后的原生状态为 `[2,1,0,0,2]`（view、count、part、edit mode、IDs）。589824 字节哨兵缓冲区全部被改写，最终像素仍全透明，证据 `paint-probe.log`；尚不能据此断定内部 DrawViewShell 或页面视图正常。鼠标真实注入后 DOM 事件数组为空，继续定位原生投递与坐标，未声称网页计数已通过真实验证。

## 2026-10-17 PDF 绘制器实验

生产初始化选择 VCL 后，`office-ui-state-vcl-build/` 四 ABI debug、AndroidTest、单元任务和严格 Lint 构建成功（5 分 11 秒）。`office-current-state-regression/` **12/12 通过，16.446 秒**，覆盖实际 Writer 窗口编辑保存、两文档独立编辑/打印、后台打开、持久新建三种格式、只读与失败保存、密码、实际格式工具栏、Writer/Impress 批注和复杂 DOCX 往返。

此前同组有两项“未保存”界面失败。失败状态文件确认 `editVersion=1,savedEditVersion=0,dirty=true` 而网页显示所有更改已保存。根因是原生几何查询携带了异步读取的旧 UI 状态；现在仅在引擎线程采集几何，回到 UI 线程后附加当前标题、只读和编辑状态，上述完整组已通过。

`pdf-decomposed-print-initialization/` 仍失败（1 项，2.574 秒）：拆解 ODG 重载后导出的两页 PDF 保留真实文字与红矩形，但 native tile 仍为空。由此排除单纯重载或预先导出可恢复绘制的方案，生产自动对象拆解尚未接入。原始 PDF 的 VCL 绘制与实际窗口页管理通过记录继续保留。

`pdf-vcl-renderer-probe-build/` 四 ABI debug 与 instrumentation 构建成功。分别新进程运行两个 PDF 方法：`pdf-vcl-native-break/` 的对象拆解后直接 tile 失败；`pdf-vcl-original/` 完整原始 PDF 方法 **1/1 通过，3.36 秒**，包含复制页、真实两页 PDF 导出、原文件保留、重开原生 tile 和实际窗口复制至三页。`native-tile.png` 已人工查看，原文和红矩形正确出现。该证据来自测试初始化前选择上游 VCL 绘制器，生产初始化选择及去除测试环境变量后的复验正在构建。

拆解后的 12783 字节 ODG 中已确认 80 个文字段和 4 个矢量对象，图片为零；直接绘制仍失败，不能据此宣称 PDF 原文编辑能力完成。完整升级目标和交付状态仍未完成。

## 2026-10-17 窗口首次聚焦与媒体窗口复验

`opening-pointer-pdf-experiment-build/` 四 ABI debug、AndroidTest、单元任务与 Lint 构建通过，3 分 34 秒，Lint 0 Error / 248 Warning。新窗口现在先落到规则布局目标尺寸，再播放打开动画；其他窗口仍平滑重排，避免打开动画取消布局动画后遗留初始尺寸、首次点击再跳位。

`runtime/mumu-1/opening-pointer-media-ui/` 六项 / 13.409 秒全部通过：真实鼠标及触屏双击选择 Writer 标记词，首次聚焦后窗口几何不变；三个中断动画用例；图片窗口真实裁剪、撤销与导出；视频窗口真实预览、编辑、导出与恢复。已查看 `writer-before-mouse.png`，内容与目标窗口边界一致。此前媒体完整九项和组件八项结果继续分别保留。

PDF 独立新进程实验 `runtime/mumu-1/pdf-debug-marker-page-switch/` 仍失败（3.264 秒）：基线及 0→1→0 换页后，原始缓冲区各只有左上角 6×6 调试红点的 36 个不透明像素，其余内容为空。已查看基线 PNG；真实红矩形、黑字及非白像素断言排除了 32 px 调试角落，保持失败。由此确认原生外部缓冲区与像素传递可用，问题在 Draw 页面绘制路径；没有把换页实验写入生产修复。

为打包腾内存，仅按创建标识核对并关闭任务 MuMu1，构建后重启同一实例，数据保留；其他设备未操作。窗口打开修复与 PDF 实验的临时探针仍属开发阶段，整体目标、Windows 实际远控、完整 release 性能与正式交付尚未完成。

2026-10-22：远控与 Activity 启动回调生命周期修复后的最新四 ABI debug 基线，再次执行 command/Verify-MediaEditors.ps1 -SkipBuild；图片 5 项、视频 4 项共 9/9 通过，24.352 秒。证据 runtime/mumu-1/media-editors-after-lifecycle-fix/，确认唯一任务设备 MuMu 1 创建标识与端口匹配。该轮沿用已有真实像素、媒体轨道、声音、取消及生命周期断言，没有新增性能结论。

## 2026-10-23 远控键盘焦点修复验证

捕获中的远程按键改由 Flutter `HardwareKeyboard` 处理；子 `Focus` 返回 `handled` 时，按下和松开事件仍转发到远端 API。Surface 的 `Focus` 同时消费已捕获按键，阻止祖先 Escape 快捷键弹出本地全屏路由；该消费器不重复转发。新增 Escape 用例修复前失败（本地回调实际触发 1 次），修复后输入 10 项与全屏 2 项共 12/12 通过，静态检查无问题，证据 `windows-keyboard-escape-{red,green,analyze}.log`。`command/Build-DesktopRemote.ps1 -Configuration debug` 重建成功，Flutter Windows 构建阶段 18.0 秒，固定桌面快捷方式已更新，日志 `windows-keyboard-escape-build.log`。

本轮系统输入检查未通过：控制脚本移动和点击后，鼠标仍停在 `(1280, 720)`，窗口激活失败，因此尚未验证真实 Windows 键入。检查仅有一个显示器，截图限定客户端窗口；已释放全局 UI 锁。首次启动发现 media_kit 无法在 C 盘 TEMP 写入引用文件；改用项目内 `.tmp/windows-keyboard-runtime` 启动最新客户端后，进程存活、响应正常，未再出现该错误，日志 `windows-keyboard-escape-client.stderr.log`。上述单元测试与构建不替代端到端文字输入验收。

## 0.3.45 Office 查找定位的 DOM 验证

字体缩放后的延迟视口锚点恢复曾覆盖随后查找的滚动位置，选区仍存在但落在视口外。命中查找后取消旧锚点恢复；隔离 Edge 的 DOM 桥接夹具 5/5 项通过：320 CSS px、200% 字号与文档缩放时，长段末尾选区在第二帧和 500 ms 均可见；连续调整视口及缩放时锚点最大偏差 0.484375 CSS px，显示缩放未变化时段落矩形扫描为 0。该结果覆盖 DOM 行为；0.3.45 修复后的 Android 构建和设备重测仍待完成。

### 2026-11-04 候选代码与测试环境

Rust 格式检查、Clippy 和 255 项测试通过（231 项单元测试及 10、6、8 项集成测试，无失败或跳过）。ZIP 核心和规则平铺窗口拖边回归各 2 项通过。

Android v7 主包和测试包已打包；完整门禁因一处 API 26 判断缺失未通过 Lint（1 错误、254 警告）。已前向修复该处，v8 四 ABI 主包、测试包及 Lint 门禁通过（0 错误、254 警告；单元任务为 NO-SOURCE）。正式候选构建已排队。首项 Office 缩放运行出现 ANR，未取得线程栈，归因尚未完成；随后 MuMu 原实例和厂商模板新实例均 ROM 启动超时，官方 Android 15 无加速模拟器访问冲突退出。新增 UI、文件投放、ZIP 共享存储、镜像输出和性能对照仍未验收。

已准备官方签名 AEHD 驱动及明确的系统变更确认，尚未执行安装或更改共享虚拟化配置。专用挂死实例进程已按身份核对收尾，磁盘和原始日志留在本机。0.3.45 尚未发布；当前代码范围、失败及剩余门禁见 [本轮脱敏汇总](../../verification/release45-20261103/summary.json) 和 [开发记录](../release-0.3.45.md)。
## 2026-11-04 正式候选产物核验与前向修复

前轮构建进程已结束；实际 Gradle 日志记录 `BUILD SUCCESSFUL in 8m 12s`。四 ABI 正式候选均为 0.3.45 / code 49，ARM64 / ARMv7 / x86_64 / x86 分别为 9,318,146 / 7,581,450 / 10,161,910 / 10,231,530 字节。重新执行签名检查全部退出 0，v2 与 v3 均有效；无 LibreOffice 打包检查全部通过，R8 保留 ZIP JNI 进度回调名称。

关键审查发现 ZIP 遍历不能及时取消、取消或失败后的部分解压结果未刷新，以及切换目录加载期间列表与压缩目标不一致。窗口还存在延迟开窗覆盖关闭/最小化、工作区重排中断开窗的竞态。正在修复上述问题，该候选未包含这些后续改动，不能作为最终运行验证或稳定交付证据。完整 Office 与整体升级目标仍在进行。

## 2026-11-05 0.3.46 当前状态

- 状态更正：历史段落中的“0.3.45 尚未发布”已由 [v0.3.45 正式交付](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.45)替代；本节记录 0.3.46 / code 50 的构建与验收，产物及源码见 [v0.3.46](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.46)。
- 0.3.46 R5 的 debug、test 与 Lint 已成功；Lint 为 0 error / 0 fatal / 263 warnings，Gradle 单元任务 NO-SOURCE 不计为测试通过。
- 顶栏最终运行 4/4 方法通过，0 失败、0 跳过：compact 6.622s，在 ticker 暂停后由真实 Main 窗口验证 overflow、全部菜单项及逐项 focus；focus 4.269s；narrow 5.158s，覆盖 320/360、200% 字体、非对称 Insets、RTL、draw、workspace、topDock 与消息岛；small panels 2.826s，覆盖真实 360×260 Activity 的边界、滚动、动画与关闭。
- 9/9 张全新无遮挡 PNG 已生成。
- 前向修复来源：R4 compact 曾读取旧 overflow 名单；修复 Main 窗口事件入口与 readiness 后，R5 完成同 4 项复验。
- 最终四 ABI 签名包已从最新生产源码构建，Gradle 3m55s。实际 aapt 均确认 `io.github.androiddesktop` / 0.3.46 / code 50；arm64-v8a、armeabi-v7a、x86_64、x86 分别为 9,318,146 / 7,581,450 / 10,161,910 / 10,215,146 字节。四 ABI 签名与无 LibreOffice 打包门禁通过。
- x64 正式包保数据 `install -r` 成功，直接启动 `MainActivity` 成功；恢复正式配置后再次启动为 COLD 579ms，采样 3 秒后进程存活且主界面在前台，采样期 `AndroidRuntime:E` 为 0、包名 ANR 匹配为 0。
- 该轮 Shizuku/Sui 显示“未运行”；未验证 CORE ready、真实第三方 VirtualDisplay 创建或 Root 授权，不能从 UI smoke 推断核心成功。
- 发布资产为四个 ABI 正式 APK 与 505 个文件的白名单源码包；原始设备记录留在本机。
- 验证设备范围仅为 Android 15 / API 35 专用模拟器；本版手机与平板未复验。没有新的成对性能结论。
- Desktop 默认图标：当前源码在 fresh Desktop 不自动播种，已有保存项保留；这是既有行为，本版未新增，也未声称清空用户数据或完成全新设备实测。
- 完整 Office/WPS 目标仍在进行：DOCX/ODT 为基础编辑，XLSX 无生产编辑器。脱敏汇总：[summary.json](../../verification/release46-20261104/summary.json)。

## 2026-11-05 0.3.47 当前状态

- 修复 Office 关闭入口：无论 Rust dirty 是否已更新，都先走 HTML/IME flush。常显顶部 Dock 的工作区预留按其实际布局厚度与偏移计算，自动隐藏时释放；沿用既有安全区高度源。
- XLSX 核心增加稳定 worksheet part ID、usedRange、单求值器稀疏 computed_cells、公式原文和显示值及单格错误；非有限输入或结果以结构化 NonFiniteNumber 返回 #NUM!。样式只给默认对象，caps.resolveStyle=false，生产 XLSX 编辑界面尚未接入。
- 先取得 3 项真实 RED，再 3/3 GREEN；另一个非有限数值用例实际从 #VALUE! 对 #NUM! 失败转绿。完整宿主最终以单线程执行 263/263（库 239、集成 10+6+8），0 跳过；首次并行运行一项旧 XML 临时文件写回遇到 Windows PermissionDenied 5，未增加生产重试。格式检查与 Clippy all-targets 通过，7 项既有警告保留。
- Debug R1/R2 均经共享构建入口通过：R1 5m32s，R2 1m41s。Lint 0 error、0 fatal、263 warnings；JVM unit 为 NO-SOURCE，不计为测试通过。
- Android 15/API35 专用 x64 模拟器：JNI workbook 0.027s、窄栏/顶部 Dock 5.531s、Office 真实输入连接关闭保存 4.885s，各 1/1，无跳过。前两项沿用生产源未变的 R1 结果；Office 首次触摸完整可见性检查失败，R2 仅修测试的两帧稳定同步和目标几何诊断，完整可见、dirty=false、pendingFlush、非直接 closing、真实保存与重开严格断言保留。
- 本轮 4 张窄栏图有新的设备修改时间，主代理已审代表画面。正式包画面也已审阅；原始 PNG/XML/运行日志不加入源码导出。
- 正式四 ABI 构建 9m7s，通过包名 io.github.androiddesktop / 0.3.47 / code51、v2/v3 签名及无 LibreOffice 门禁。ARM64/ARMv7/x64/x86 分别为 9,350,914 / 7,597,834 / 10,211,062 / 10,264,298 字节。
- 正式 x64 保数据更新；安装把 enabled 重置为 0 后恢复原显式启用 1，随后实际 COLD 666ms 启动。3 秒采样进程存活、MainActivity 前台，自身 AndroidRuntime:E 与包名 ANR 匹配均 0。dev 原 disabled-user 3、test 原 0 与显示、字体、旋转、动画设置均已回读恢复；指定模拟器正常关闭，正式 .47 和数据保留。
- Shizuku/Sui 当前未运行，未新授权限、起 CORE 或验证第三方 VirtualDisplay；手机和平板未参与。没有新增受控多窗口性能结论。完整 Office/WPS 与整体目标保持 active；bulk 输入/粘贴/清除的下一步 RED 补丁仅准备，未应用或运行。
- 交付包含四个签名 APK 与 508 文件白名单源码包，详见 [版本记录](../release-0.3.47.md)及[脱敏汇总](../../verification/release47-20261105/summary.json)。

## 2026-11-05 0.3.48 交付记录

- [v0.3.48](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.48) 已正式发布，接入生产 XLSX 窗口、批量编辑与现有保存引擎，并修复对话框返回焦点及表格缩放恢复。
- Rust 267/267、三个针对性 APK 用例通过；正式包完成中文输入和 1120→675→1120 连续拖边复核。四 ABI APK 及 514 文件源码包已发布，ARM64 为 9,432,917 字节。
- 完整范围与证据见 [版本记录](../release-0.3.48.md)及[脱敏汇总](../../verification/release48-20261105/summary.json)。

## 2026-11-05 0.3.49 验证记录

- G3 共享样式读取、常用数字/日期格式、ISO 日期与错误类型保留通过 5 项实际 RED→GREEN；最终 Rust 272/272，0 失败、0 跳过，fmt/Clippy 通过，保留 7 项已有警告。
- Debug/Lint 通过，0 error / 0 fatal / 263 warnings，JVM unit NO-SOURCE。实际表格 E2E 8.42s、外部样式文件编辑保存重开 9.975s，均 1/1 通过；首次新用例的 JSON 字面量比较已改为解码后精确文本比较，内容及超时断言保留。
- 四 ABI 正式包为 0.3.49/code53，v2/v3 与无 LibreOffice 门禁通过；ARM64/ARMv7/x64/x86 分别为 9,482,069 / 7,696,221 / 10,338,121 / 10,428,221 字节。
- 正式包在专用 Android 15/API35 模拟器 COLD 576ms 启动；通过现有浏览器下载、下载列表打开及生产表格显示流程，无新增存储授权。主代理审阅三张新原图，确认导入颜色、日期、错误和百分比，以及编辑后重开内容。自身 AndroidRuntime/ANR 采样均 0；本次下载、服务和转发已清理，原设置与包启用状态恢复，指定模拟器正常关闭。
- 本版沿用 0.3.48 连续拖边的几何证据；不新增实体手机/平板、CORE 或受控性能结论。点击置顶、niri/DMS 动画及完整 Office/WPS 仍在 active 目标内，详见 [版本记录](../release-0.3.49.md)及[脱敏汇总](../../verification/release49-20261105/summary.json)。

## 2026-11-05 0.3.50 验证记录

- 普通窗口显示顺序及 elevation 由现有 Rust 焦点驱动，Material 弹窗保持更高层级。旧实现的真实触摸用例在焦点已匹配后仍于子视图顺序断言失败（3.33s）。
- 修复后普通重叠窗口 1/1 通过（4.181s），独立弹窗保护及恢复 1/1 通过（2.625s）。活体诊断查明启动通知说明挡住了早期测试触点，测试初始化经普通 UI 拒绝通知并关闭说明后，完整原断言通过；未新增权限。
- 主代理审阅五张新原图。正式包经公开 UI 暂选规则、切换文件窗浮动并部分重叠，点击双方露出及重叠区均可置顶；新设置文案可见，原「自由」模式恢复。COLD 1128ms、进程与前台正常、自身 Runtime/ANR 采样均 0；正式/开发/测试包启用状态和系统设置恢复，指定模拟器正常关闭。
- 四 ABI 均为 0.3.50/code54，v2/v3、无 LibreOffice 门禁通过；ARM64/ARMv7/x64/x86 分别为 9,482,069 / 7,696,221 / 10,338,121 / 10,428,221 字节。Lint 0 error / 0 fatal / 263 warnings；Rust 核心证据沿用 0.3.49 的 272 项，本轮变更位于 Android 显示层。
- 本版不新增受控性能或实体设备 CORE 结论；完整 Office/WPS、其余动画和整体升级目标保持 active。详见 [版本记录](../release-0.3.50.md)及[脱敏汇总](../../verification/release50-20261105/summary.json)。

## 2026-11-05 0.3.51 验证记录

- XLSX 选区格式写入经过真实 ZIP/桥接 RED→GREEN，覆盖混合格式、空白格、一次历史、六种数字格式、命名空间和原 XML 保留；Niri 比例宽经过真实 RED 后改为计入各列间隙，并同步拖边的比例逆映射。Rust 完整 276/276、fmt/Clippy 通过，7 项既有警告。
- 窗口原点旧版实测相差 4 px；移除重复 padding，并以物理 TOP/LEFT 放置窗口。新原生用例 1/1、4.479s，LTR/RTL 各两轮恢复及首触完成；Dock 锚点与偏移 1/1、2.254s。格式编辑、Canvas 和保存重开 1/1、7.356s；首次测试误认为夹具未加粗，已按真实默认格式设置初态，最终断言保留。
- 正常 Debug 四 ABI、测试包与 Lint 通过：0 error、264 warnings；JVM unit 为 NO-SOURCE。正式四 ABI 0.3.51/code55，v2/v3 与无 LibreOffice 门禁通过；ARM64 9,563,989 字节。
- 正式 x64 保数据安装，COLD 716ms；通过应用 UI 的 Shizuku 入口实际启动自有核心 UID2000。真实 Settings 与 DOCX 两半宽窗两轮恢复均不移位；Settings 拖边宽921→803，Display3/task1263 与160DPI保持、逻辑920×934→802×934，并重新确认首帧和实际触摸导航；拖回半宽位置正常。原图已审。
- 正式生产路径完成浏览器下载、表格打开、原生16pt/百分比下拉和粗体开关、应用文档另存、关闭重开，12.50%及格式保留；颜色原生弹层未覆盖，颜色编辑有定点 DOM change 测试证据。正式保存、重开原图已审。
- 正式自身 Runtime/ANR 采样均0；包、Desktop/自由模式及系统参数已回读恢复，专用下载/服务/reverse已清理。两个自建应用文档保留，专用模拟器正常关闭。编码器实际输出尺寸未在保留日志中核验，不把逻辑尺寸当作编码器尺寸。
- 性能轨迹只有旧正式50的同焦点和最小化段约20s完整；切窗32MiB缓冲覆盖，保留约14.6s，不能算完整切窗段。FrameTimeline均Unknown Jank。本版改变几何，未宣称整体提速；测量脚本已支持64MiB/单段复播，后续按新几何建立基准。完整Office/WPS、行列尺寸和实体设备仍在active范围。详见[版本记录](../release-0.3.51.md)及[脱敏汇总](../../verification/release51-20261105/summary.json)。

## 2026-11-05 0.3.52 验证记录

- XLSX 尺寸批量修改、稀疏视口、分页内容、整轴隐藏、重叠列及局部命名空间保存经过真实 ZIP RED→GREEN；最终 Rust 282/282，fmt 通过，Clippy 保留 7 项既有警告。Node 几何用例覆盖隐藏百万行、锚点、列宽换算及超过百万交叉格的视口分片。
- Debug 四 ABI、测试包与 Lint 通过，0 error / 264 warnings，JVM unit NO-SOURCE。窗口边缘短按/法向拖动/子控件取消用例 1/1、2.704s；Office 尺寸、真实触摸及 IME、150% 缩放、整轴隐藏恢复、历史与保存重开 1/1、9.717s。几何脚本拦截和贴边撤销被误判为缩放两次实际失败均已前向修复，原断言保留。
- 正式四 ABI 均为 0.3.52/code56，v2/v3、单 ABI 及编辑器脚本资源、无 LibreOffice 门禁通过；ARM64/ARMv7/x64/x86 分别为 9,732,008 / 7,880,624 / 10,641,308 / 10,780,560 字节。
- 正式 x64 保数据安装、COLD 679ms。生产入口经浏览器下载、36pt、行列适合内容、贴边撤销重做、150% 缩放、应用文档另存及关闭重开完成；大字完整显示，48.75pt 行高、列宽和隐藏标号保留，原图已审。应用内 Shizuku/Core 入口打开真实 Settings；120px 拖边后同 Display2/task1277，逻辑576×316→696×316@160，新 AVC 首帧与真实触摸导航通过。权限页为 UID2000 已授权、实际路由 core=true；未把 UI READY 徽标或逻辑尺寸当作编码器尺寸证据。
- 正式自身 Runtime/ANR 采样均0；原包与系统状态恢复，唯一测试下载/服务/reverse清理，自建应用文档保留，专用模拟器正常关闭。本版没有整体提速或物理设备新增结论，完整 Office/WPS、其余 niri/DMS 动画和受控性能继续保持 active。详见[版本记录](../release-0.3.52.md)及[脱敏汇总](../../verification/release52-20261105/summary.json)。

## 2026-12-08 文件应用缓存与 Rust 文件签名

- 打开方式处理器按「后缀 + MIME」缓存 32 项，外部应用图标缓存 24 项；安装、卸载、替换应用时通过包广播失效，避免每次打开选择器都重复查询 `PackageManager` 和加载图标。
- 删除已不再使用的系统 `ACTION_VIEW` chooser 路径，桌面右键与文件管理器统一走应用内 4 列卡片选择器。
- 文件头签名识别下沉 Rust：新增 `file_signature.rs`（PDF / ZIP / RAR / 7z），JNI 入口 `DesktopCoreNative.fileSignature`；Kotlin 仅转发路径，移除原字节解析与 `runCatching`。
- Rust 签名单测 6/6 通过；4 ABI `libandroiddesktop_core.so` 重新生成，`llvm-nm` 确认导出 `Java_io_github_androiddesktop_DesktopCoreNative_fileSignature`；四 ABI debug APK 构建通过。
- `emulator-5558` 实测：打开方式 4 列卡片正常；文件管理器本地打开 `.txt` 触发 Rust 签名识别并成功进入文本编辑器，无 `UnsatisfiedLinkError` 或崩溃。
- 证据：`verification/file_signature_test.exe`、`verification/rust-file-signature-test*.log`、`verification/open-with-grid-20261207/`、`release/Androiddesktop/debug/desktop-upgrade/`。
