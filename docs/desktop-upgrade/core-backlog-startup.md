# 旧核心交接与 UNIX 连接阻塞

## 真机证据

BRQ-AN00 / Android 12 在开发包测试切回正式 0.3.38 后，Shizuku 授权仍有效，宿主报告核心启动中。匹配正式 APK 的诊断测试读取到：

```text
CORE_BRIDGE stage=core-await-state-call binding=false resetPending=false coreStart=STARTING serviceAlive=true
CORE_SERVICE stage=stop-stale-core start=STARTING uid=2000 startJobAlive=true coreThreadAlive=false processAlive=false error=none
```

内核控制套接字 `adesktop_core_control` 的监听 inode 为 5454599，持有者为 shell UID 的 `io.github.androiddesktop.dev:desktop_core`（PID 8073）；开发宿主当时已停用。核对进程名称、UID、FD 对应 inode 和停用状态后，仅清理本次测试的这个残留进程。现有正式 UserService（PID 8327）随后直接进入 `READY`，无需替换正式 APK：

```text
CORE_BRIDGE stage=core-ready-existing coreStart=READY serviceAlive=true detail=OK shellUid=2000 pid=8327 protocol=11 trustedDisplayAllowed=false
CORE_SERVICE stage=ready-existing start=READY uid=2000 startJobAlive=false coreThreadAlive=true processAlive=false error=none
```

正式包通过真实设置与启动台流程，确认 `Desktop 桌面模式`、`Shizuku / Sui` 后将 Shizuku 放入 **display 47**，1/1 通过、7.214 秒。证据为 `physical/release38-core-after-stale-cleanup.log` 和 `physical/release38-real-window-restored.log`。

## 满监听队列复现

`LocalSocket.setSoTimeout` 约束读取，无法限制 `connect`。先用真实 LocalServerSocket 和非阻塞客户端填满监听队列，再调用原正式版的 `connectTrusted(name, 80)`：调用在 800 ms 后仍未返回，测试按预期失败（0.817 秒）。这是连接阻塞的独立复现；没有把它当成原监听队列长度的实测值。

## 0.3.39 修复

- 依据 AOSP Android 12 LocalSocket 的 FD 创建与连接语义，先绑定进程内唯一的客户端抽象地址，连接阶段设置 `O_NONBLOCK`。连接成功后恢复原 FD 标志，再设置既有读取超时、验证内核对端 UID；Binder FD 通道及其读写协议保持现有契约。满队列由 I/O 失败返回，不阻塞核心启动线程。
- 现有核心交接清理增加开发宿主的准确进程名称，继续排除当前 UserService PID。同一设备上的正式宿主与开发宿主按现有协议交接一个核心，多应用窗口由该核心管理。

## 验证

- `core-backlog-red-saturated.log`：旧版连接在真实满队列下超过 800 ms，预期失败。
- `core-backlog-green.log`：相同用例在新实现中通过，0.018 秒。
- `core39-debug-regression.log`：FD 双向传输、读取超时、关闭唤醒、Shizuku 启动状态、DPI/字体生命周期、真实窗口前后台与编码器回收、GPU 模糊画面、设置下拉选择共 **15/15 通过，25.999 秒**。
- 四 ABI debug、instrumentation 与 Lint 构建成功，4 分 16 秒。

## 正式 0.3.39 真机复测

BRQ-AN00 / Android 12 的开发核心 PID 23492 以 shell UID 持有 `adesktop_core_control`，FD 84 对应监听 inode 5661289。停用开发宿主后，该 daemon 仍存在。随后启用正式 0.3.39，使用真实设置和启动台流程恢复桌面：旧开发核心自动退出，正式核心 PID 23985 接管，Shizuku 在 **display 51** 启动，**1/1 通过，7.597 秒**。没有执行手工 kill。

证据位于 `verification/shizuku-regression/physical/` 的 `release39-stale-owner-before.log`、`release39-first-stale-handover.log` 和 `release39-stale-owner-after.log`。用于建立开发核心的公开界面测试起初被旧 debug 测试包的正式包名断言拒绝；改用既有字体生命周期测试建立开发核心，**1/1 通过，5.709 秒**，随后再次核实进程及监听 FD。被拒绝的那次未计入成功。

最终四 ABI 正式 APK 签名构建成功，2 分 17 秒；匹配签名测试包及 Release Lint 构建成功，1 分 59 秒。真机最终 ARM64 包通过三应用间 **12 次实际焦点切换和 3 次音量往返**；每一步使用系统栏的“当前焦点”语义确认焦点确实切换。采样期间没有新增 `AndroiddesktopScale` 配置事件、移动模式回退或配置重排。首版验证脚本要求三个标题同时可见，被平铺窗口横向滚动正确拒绝；现改为逐步验证运行任务的焦点状态。

脚本为 `physical/Verify-FocusConfiguration.ps1`，最终 APK 的完整逐步结果和 UI 证据在 `physical/focus39-api-final-measured/`。原媒体音量 7 已恢复。该测试覆盖本机所复现的焦点/音量配置路径；性能数据另见 `chrome-blur-performance.md`，完整桌面升级目标保持进行中。
