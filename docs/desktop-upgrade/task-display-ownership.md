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
