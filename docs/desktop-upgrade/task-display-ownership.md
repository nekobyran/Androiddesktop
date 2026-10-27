# 桌面窗口的任务归属

## 两条已复现的回退路径

设置面板各自持有配置快照。旧窗口修改选项时，曾把旧 `displayMode` 一并写回；调整 DPI 或字号的回调也会携带旧模式。现在修改从 `store.load()` 的最新值计算，显示参数回调同样读取最新配置。颜色分量修改保留其他窗口已经提交的分量。

另一条路径发生在真实 VirtualDisplay 中：Shizuku 主页面的任务已在独立显示器上，打开其设置子页面后，同一任务迁回显示器 0，导致桌面失去前台。旧包在 `child-task-red.log` 中实际失败；手动将该任务移回原显示器后，宿主立即恢复前台，子页面仍保留。

## 核心处理

`TaskDisplayOwnership` 按成功启动的具体任务 ID 记录所属显示器，接收系统的 `onTaskDisplayChanged` 与 `onTaskRemoved` 事件。显示器变化后在单个工作线程上恢复自己的任务，不按包名查找或接管其他任务，不周期轮询任务列表。

显式移出先解除原归属；成功移到另一个自有显示器后登记新归属。关闭窗口和移除任务会解除登记。归属变更与恢复使用同一个锁，避免排队的旧事件在显式移动完成后把任务拉回。恢复前核对显示器会话仍有效，再恢复对应 DPI/字号配置并请求编码关键帧。

接口与移动行为参考 AOSP [ITaskStackListener.aidl](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/core/java/android/app/ITaskStackListener.aidl) 和 `ActivityTaskManagerService.moveRootTaskToDisplay`（Apache-2.0）。接口访问位于 shell/root 核心中。

## 当前验证

专用 MuMu 2，Android 15、x86_64，Debug code 44：

- `SettingsStateConsistencyTest` 两项与 `DisplayModeLifecycleRegressionTest` 三项通过。
- `childActivityStaysInItsDesktopWindow` 通过真实工具栏打开子页面，确认原显示器与桌面可见；等待画面稳定后再次核对归属，保存截图，并关闭窗口验证子任务被移除。
- `ownedDisplayExplicitMoveDoesNotBounceBack` 主动把系统设置任务移回主屏，确认不会自动回拉，释放原显示器后任务仍保留。

七项合并运行结果见 `verification/shizuku-regression/connected-device-20261026/task-ownership-seven.log`；截图为 `child-task-retained-final-debug.png`。Debug 构建和 Lint 通过，Lint 为 0 错误、250 项警告。DEX 类定义检查确认入口及新增归属类都在 `classes6.dex` 中，独立核心提取所用的入口标记也只存在于该 DEX，见 `dex-dependencies.json`。

真机 BRQ-AN00 最初连接时 Shizuku 服务未运行，启动官方服务后已观察到应用自行取得 shell UID 2000 并完成核心认证；安全锁屏仍限制真实窗口交互复测。完整升级、自研 Office 界面与约 20 MB 安装包目标继续推进。

## 正式交付

2026-10-27 08:20（UTC+8）发布 [0.3.40 正式 Release](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.40)，versionCode 44。GitHub latest API 确认非草稿、非预发布，四种 ABI 的签名 APK 与源码共五项资产均已完整上传。发布源码快照为 `692efd4`，正式构建后没有修改生产代码。

同一签名 x86_64 APK 在专用 MuMu 2 的公开 UI 用例中通过子页面归属、桌面可见及关闭回收检查（1/1，9.863 秒），见 `release44-child-diagnostic.log` 和已目视核对的 `child-task-retained-release44.png`。正式构建、签名与 Release Lint 通过，Lint 为 0 错误、250 项警告。

其他坐标点击测试失败时，实时任务列表与画面均显示 Shizuku 主页面仍在原显示器，尚未打开设置子页面。测试已改用目标显示器内控件的 `ACTION_CLICK`；修正后的 Release AndroidTest 与 Lint 构建通过（1 分 55 秒），测试包的 v2/v3 签名通过验证，生产 R8 任务为 UP-TO-DATE。运行前专用 MuMu 2 的虚拟机 COM 服务出现 `0x80080005` 与创建超时，Android 未能启动，因此修正后的用例仍未取得运行结果，见 `release44-semantic-verification.json`。直接访问 Kotlin 内部类型的 Debug 用例不适合对混淆正式包执行，七项 Debug 回归和公开 UI 的正式包结果分别记录。

BRQ-AN00 重新连接后已安装正式 code 44。核心进程加载路径与当前 APK 一致；签名包诊断取得 Shizuku UID 2000、coreStart READY、coreThreadAlive true、error none（1/1，4.21 秒）。另一个签名包用例通过授权 UserService 的真实 Binder/socket 创建 800×600、160 DPI 的 VirtualDisplay，核对 Android DisplayManager 的实际显示器，再释放并确认移除（1/1，3.518 秒）。测试没有绕过锁屏或打开其他应用；应用窗口显示与多窗口切换仍待设备解锁后验证。

上述运行日志、截图、`physical-code44-verification.json`、`release-published.json` 与 `release-verification.json` 均位于 `verification/shizuku-regression/connected-device-20261026/`。
