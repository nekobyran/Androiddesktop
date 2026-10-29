# 显示模式异步切换顺序

## 修复路径（2026-10-27）

`MainActivity.applyDesktopCustomization` 在 DPI 或字号变化时，先通过 PixelCopy 捕获旧场景，再应用新模式。切换尚未完成时立即回到原模式，会因资源仍符合原模式而进入立即应用分支。原分支没有取消前一次捕获，旧回调随后仍可应用已经过期的模式。后续顶栏重建读取已保存配置时，可能出现内存模式、保存模式和资源参数不一致。

立即应用分支现在先调用已有的 `DesktopModeTransition.dispose()`，递增截图代次并清理旧动画；旧捕获回调只释放自己的位图，不再提交过期模式。核心恢复任务只读取最新配置中的授权通道，不再通过一次设置读取提前替换已应用的 `customization`。

顶栏与 Dock 的重建同样使用当前已经应用的状态，不再从持久配置提前替换 `customization`。持久配置可能只是引导中已经保存、尚未完成应用的选择；配置变化或桌面刷新不能把这次选择当作已经提交。`chromeRebuildKeepsAppliedModeUntilSelectionIsCommitted` 通过实际引导选择和界面重建验证这一约束。

真机回归随后实际复现了首帧绘制前的另一条异常：`PixelCopy.request` 在 Window 没有 backing Surface 时同步抛出 `IllegalArgumentException`，原代码在进入异步结果回调之前就中断。实现现在沿用已有的截图失败路径，释放位图并应用当前请求。此行为参照 [AOSP PixelCopy](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/graphics/java/android/view/PixelCopy.java) 的 Surface 前置条件。`missingBackingSurfaceStillAppliesRequestedState` 使用从未显示的 Dialog Window 确定性验证这条路径。

新增 `DisplayModeLifecycleRegressionTest.immediateReturnToMobileSupersedesPendingDesktopCapture`，在同一主线程回调中先请求桌面模式、再立即请求移动模式，允许真实捕获回调完成后检查保存模式、Activity 状态、DPI、字号和 Activity 身份。测试使用独立的显示参数，并在结束时恢复原设置。动画关闭或窗口尚未绘制、只能同步应用时，该异步专项会跳过，不能把同步失败路径的通过当作过期回调已验收。

实现前核对 GitHub [Lawnchair StateManager](https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/statemanager/StateManager.java)（文件头为 Apache-2.0）：该实现进入立即状态前也取消旧动画，并通过变更代次忽略旧延迟任务。本工程沿用现有截图代次，没有增加状态框架或运行库。

## 验证边界

四 ABI、APK、测试 APK 与 Lint 构建已通过（0 错误、250 警告）。BRQ-AN00 / Android 12 的缺失 Surface 与重建状态专项均通过；同一次运行中异步捕获用例因安全锁屏下窗口尚未绘制而跳过，最终结果为 **2 通过、1 跳过**，不能把运行器的 `OK (3 tests)` 解释为三项均通过。原始异常和修复后结果分别见 `mode-callback-no-surface-red.log`、`mode-surface-state.log`、`mode-ownership-state.log`，汇总在 `verification/shizuku-regression/connected-device-20261026/mode-callback-verification.json`。

调试宿主此前处于 `disabled-user` 状态，ActivityScenario 的两次解析失败均保留日志；测试临时启用宿主后已恢复其禁用状态。生命周期测试统一使用指向宿主包的显式 Intent。正式 code 44 的核心在最终清理后确认 READY / UID 2000 / protocol 11，真实创建、核对并释放 display 63（800×600 / 160 DPI），两项签名包用例通过，日志为 `physical-code44-final-core.log`。外部应用子页面归属、多个窗口间切换、音量变化后的 DPI/字号以及动画中间帧，仍需在已解锁的设备上复测。

以上是 2026-10-27 正式 0.3.40 / code 44 的历史验证；这些后续源码修复已纳入 0.3.41 / code 45 候选包，签名包验证见下文。

## 设备重连后的复测（2026-10-27 18:38 +08）

BRQ-AN00 / Android 12 重连后，正式 code 44 的核心诊断与虚拟显示生命周期两项再次通过（7.345 秒）：核心 READY、UID 2000、protocol 11，框架确认 display 64 为 800×600 / 160 DPI，并确认释放。此次观察到的是已有核心就绪，不能作为再次撤销授权后冷启动的证据。日志为 `physical-reconnected-code44-core.log`。

当前调试构建的 `inheritedPhoneConfigurationKeepsDesktopProfileAndChrome` 与 `hidingWindowsDoesNotReleaseVisibleWorkspaceFont` 两项通过（14.315 秒，无跳过）：模拟手机配置输入 280 DPI / 1.7 字号时保留桌面 160 DPI / 1.35 字号和原 Dock；两个虚拟显示交替隐藏时保留工作区字体，离开工作区后恢复手机字体。前者是配置回调测试，后者是核心状态测试，均不证明应用画面已经显示或真实多窗口动画已经通过。日志为 `physical-reconnected-mode-font.log`。

调试宿主测试前原为 `disabled-user`，测试结束已恢复；随后正式宿主再次认证核心 READY（PID 26195），单项诊断通过（3.988 秒），见 `physical-reconnected-formal-restored.log`。本次没有安装新正式 APK。设备仍为 `secure=true / showing=true / SCREEN_STATE_OFF`，已请求用户手动解锁，应用画面、多窗口切换、音量变化与异步模式动画仍待实际界面验收。

## 用户指定模拟器后的复测（2026-10-29）

用户明确改用模拟器验证。专用 MuMu 2（Android 15、x86_64、实例标识 `1792820406245259`）运行当前 Debug APK：`ShizukuBootstrapTest`、原有 `DisplayModeLifecycleRegressionTest` 与 `EmbeddedFocusRenderingTest` 合计 13/13 通过，无跳过。异步截图返回、缺 Surface、应用状态所有权与配置回调均实际执行；真实 Settings 窗口的快速焦点切换、后台停止编码及保留原任务恢复也通过。设置下拉与两个公开界面窗口/子页面用例另有 3/3 通过。

新增 `focusAndVolumeKeepDesktopModeProfileAndRealWindowTasks` 从移动模式附着 Activity，调用生产模式切换入口后等待实际提交，再走 `MainActivity.addWindow` 和 `focusColumn` 打开、切换两个外部应用。结果为移动 224 DPI／1.0 字号 → 桌面 160 DPI／1.35 字号；同一 Activity 内四次焦点与音量键操作后，保存模式、已应用模式、资源密度及字号保持一致。Settings 的 display 15／task 257 和 Shizuku 的 display 16／task 235 均保留；媒体音量 96 → 100，finally 恢复原值 100。JUnit 为 1/1 通过、无跳过，耗时 10.119 秒。结束画面实际包含 Shizuku 内容与音量浮层，原始日志及设备截图为 `mode-volume-switched-20261029-Runtime.log`、`mode-volume-switched-20261029-Before.png`、`mode-volume-switched-20261029-After.png`。

连续三轮冷授权先终止本包的旧 UserService 核心，再从 Shizuku 管理页撤销授权，随后通过真实权限弹窗重新允许。三轮均启动新的 shell UID 2000 进程（PID 9005、9383、9752），在 display 12、13、14 显示真实 Settings 首帧，且无跳过。完整回归流程分别为 4.657、4.627、4.584 秒，不是单独的核心启动微基准。汇总与每轮撤销 XML、进程记录、原始仪器日志见 `verification/shizuku-timeout/cold-auth-final-20261029-AndroidRuntime.json` 及同前缀文件。

准备阶段的失败记录单独保留：Android `pm revoke` 不能替代 Shizuku 自己的授权开关；管理器可以停留在应用列表；运行脚本的进程名插值曾写成作用域变量。修正这些测试准备问题后才取得上述三轮结果。设备截图证明实际应用内容；模拟器宿主可见窗口的截屏与正式包验证另行记录。此次验证不衡量动画帧率或所有厂商设备的行为。

## 正式 0.3.41 候选包验证（2026-10-29）

四 ABI 正式签名构建通过，x86_64 APK 以 `install -r` 覆盖 0.3.40，无卸载。包管理确认 `0.3.41 / 45`；正式宿主冷启动 `Status: ok`，TotalTime 1248 ms。随后手动从正式启动台打开系统 Settings，核心 UID 2000／PID 11263，Settings 的 task 260 及 NetworkDashboard 子页留在 display 17，宿主 MainActivity 留在默认 display 0。

重新构建、正式签名并安装当前测试 APK 后，`ReleaseCoreUiRecoveryTest.childActivityStaysInItsDesktopWindow` 和 `authorizedSetupControlStartsARealShizukuWindow` **2/2 通过，无跳过，12.644 秒**。这两项打开 Shizuku 应用及其自己的 SettingsActivity 子页；日志记录真实 display 18、19 及子页归属。这次核心已就绪，不能用这两项结果代替前述三轮冷授权证据。Release Lint XML 为 0 错误、250 警告。

`release41-20261029-SettingsDevice.png` 是 1920×1080 的 Android 原始截图，窗口与内容方向正常。`release41-20261029-SettingsHost-rotation-issue.png` 是 Windows 宿主实拍，MuMu 前端将横屏画面旋转到竖屏区域；该宿主方向检查未通过。收取最终 JUnit 日志时模拟器已停止，管理器再次启动请求未使进程进入运行状态，因此没有把已有宿主截图标成通过，也没有为了模拟器前端修改应用逻辑。正式包、签名测试及截图汇总见 `verification/shizuku-timeout/release41-20261029-verification.json`。

## 模拟器重启后的复测（2026-10-30）

按照用户继续使用模拟器的要求，恢复同一专用 MuMu 2，并通过 Shizuku 管理器显示的 ADB 启动指令启动服务。测试前关闭仍停留在前台的“查看指令”对话框；首次准备脚本因该对话框无法找到授权开关而停止，其 XML 单独保留，未计入测试通过。

再次从 Shizuku 管理页实际撤销开发宿主授权、停止旧核心、点击真实授权弹窗后，冷授权回归 **1/1 通过、无跳过**，整个流程 5.664 秒。新核心 PID 2572、UID 2000，在 display 2 显示 Settings 首帧。记录为 `cold-auth-20261030-ready-AndroidRuntime.json` 及对应的原始日志、撤销 XML 和进程记录。

已安装开发包的 bootstrap、显示模式和焦点批次运行 14 项，结果为 **13 通过、1 失败**，31.001 秒。失败是 `inheritedPhoneConfigurationKeepsDesktopProfileAndChrome` 的 Dock 对象身份发生变化，模式、密度及字号断言已通过；该失败保留在 `mode-bootstrap-focus-20261030-Runtime.log`。随后该用例独立运行 **1/1 通过**（1.493 秒），完整显示模式类 **7/7 通过**（17.55 秒），均无跳过，并额外采集了 `AndroiddesktopScale` 日志。首次失败的配置及屏幕旋转时序仍在定位，不能用重跑通过替代原因分析。

上述两个批次的真实双窗口与音量专项均通过：移动 224 DPI／1.0 字号切到桌面 160 DPI／1.35 字号后，Settings 与 Shizuku 的任务、显示器及同一宿主 Activity 在四次焦点／音量操作后保留，媒体音量最终恢复。首次批次的设备截图为 `mode-focus-volume-20261030-Before.png` 和 `mode-focus-volume-20261030-After.png`；它们是当时 1080×1920 的 Android 原始截图，不是 Windows 宿主前端截图。

已安装的正式 **0.3.41／code 45** 再次运行公开界面的 Shizuku 窗口与子 Activity 用例，**2/2 通过、无跳过**，12.576 秒，使用 display 12、13；日志为 `release41-20261030-public-Runtime.log`。这是现有正式 APK 的复验，本轮尚未发布新版本，也不证明所有厂商设备、动画帧率或新自研 Office 界面已经验收。

随后在新 Debug APK 与最终测试 APK 上，bootstrap、显示模式、焦点整组 **14/14 通过、无跳过**，30.963 秒。配置专项先有界等待已应用配置与真实平台有效配置一致，再按当前尺寸及密度推导手机 dp，保留 Dock 身份断言。诊断记录 `appliedDiff=0x0`、注入后 `geometryRetained=true`；新一轮 Settings 的 display 16／task 340、Shizuku 的 display 17／task 341 在四次焦点／音量操作后保留，音量恢复原值。日志为 `verification/self-office-ui/shizuku-14-20261030-033000/batch-instrumentation.log`。这次修正的是测试的几何前提，生产重排代码未改，首次失败的确切原因仍保持候选。
