# 窗口首帧检查与显示会话

## 修正

`EmbeddedAppSurfaceView.retryFirstFrame` 在发送异步 `taskStatus` 前保存解码代次和渲染代次。回到界面线程时，只有两者仍与当前会话一致才继续恢复；旧回调不能停止后来创建的解码器。`confirmFirstFrameTask` 原有的代次校验保持不变。

未更改前台／后台调度语义、重试次数或首帧断言。新增的前台变化、解码重建和旧代次丢弃日志，仅在应用具有 `FLAG_DEBUGGABLE` 时构造，不输出流名或鉴权字段。

## 原始失败与对照

专用 MuMu 2（Android 15／API 35，ADB 5047:16448）在 DPI 用例后运行 14 项回归，首次为 **13 通过、1 失败，86.292 秒**。失败的 Shizuku 应用位于 display 6／task 352，核心已连接，任务已启动，但没有解码输出；PixelCopy 返回 SOURCE_INVALID，状态最终停在 AVC recovery 1/1。

同一旧代码的孤例随后 **1/1 通过，10.490 秒**，display 8／9、task 394／395，完成四次焦点切换，保持 160 DPI／1.35 字号并恢复音量。孤例通过不能消除首次失败。异步检查缺少代次绑定由源码审查确认；首次无 AVC 输出的全部因果尚不能仅由这些日志确定。

原始记录：

- `verification/self-office-structure/runtime-20261030/bootstrap-mode-focus-instrumentation.log`
- `verification/self-office-structure/runtime-20261030/focus-volume-isolated-before-fix.log`

## 修正后的模拟器结果

同一更新后的主 APK，先完成编辑器 DPI 检查，再连续运行 Shizuku bootstrap、显示模式和焦点回归，**14/14 通过、无跳过，32.552 秒**。检查包括保存模式和已应用模式一致、Activity 与窗口几何、两个真实任务／显示身份、四次焦点切换及实际音量变化。

之后真正撤销授权并重新允许，冷启动新的 shell UID 2000 核心，PID 11836／display 15 取得可见首帧，**1/1 通过、无跳过，4.136 秒**。这是包含权限交互的测试耗时，不是纯核心启动耗时或视频帧率。

最终记录：

- `verification/self-office-structure/runtime-ime-recovery-20261030/dpi-then-bootstrap-mode-focus-instrumentation.log`
- `verification/shizuku-timeout/office-ime-recovery-cold-20261030-AndroidRuntime.json`

正式 0.3.42（versionCode 46）覆盖安装与签名连续性验证成功；正式公开入口用例 **2/2 通过、无跳过，15.374 秒**。实际截图确认 Shizuku 设置子页面的画面位于桌面窗口内，核心为 shell UID 2000／PID 12418。记录在 `verification/self-office-structure/release42-20261030/public-ui-instrumentation.log` 与 `child-task-retained.png`。

同一正式包的五窗口、三个外部应用、五段操作检查通过，436 个宿主帧的 P50 7.90 ms／P95 36.93 ms／P99 69.17 ms。窗口和任务清理后基线保留，宿主 PSS 本次未下降，性能与缓存回收仍需继续优化。原始数据见同目录 `window-stress/summary.json`。
