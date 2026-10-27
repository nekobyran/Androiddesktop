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

正式发布仍为 0.3.40 / code 44；本节记录后续源码修复，不表示正式 APK 已包含本次修改。

## 设备重连后的复测（2026-10-27 18:38 +08）

BRQ-AN00 / Android 12 重连后，正式 code 44 的核心诊断与虚拟显示生命周期两项再次通过（7.345 秒）：核心 READY、UID 2000、protocol 11，框架确认 display 64 为 800×600 / 160 DPI，并确认释放。此次观察到的是已有核心就绪，不能作为再次撤销授权后冷启动的证据。日志为 `physical-reconnected-code44-core.log`。

当前调试构建的 `inheritedPhoneConfigurationKeepsDesktopProfileAndChrome` 与 `hidingWindowsDoesNotReleaseVisibleWorkspaceFont` 两项通过（14.315 秒，无跳过）：模拟手机配置输入 280 DPI / 1.7 字号时保留桌面 160 DPI / 1.35 字号和原 Dock；两个虚拟显示交替隐藏时保留工作区字体，离开工作区后恢复手机字体。前者是配置回调测试，后者是核心状态测试，均不证明应用画面已经显示或真实多窗口动画已经通过。日志为 `physical-reconnected-mode-font.log`。

调试宿主测试前原为 `disabled-user`，测试结束已恢复；随后正式宿主再次认证核心 READY（PID 26195），单项诊断通过（3.988 秒），见 `physical-reconnected-formal-restored.log`。本次没有安装新正式 APK。设备仍为 `secure=true / showing=true / SCREEN_STATE_OFF`，已请求用户手动解锁，应用画面、多窗口切换、音量变化与异步模式动画仍待实际界面验收。
