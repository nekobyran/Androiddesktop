# 桌面背景模糊的绘制范围

## 真机定位

BRQ-AN00 / Android 12 上的 0.3.38 正式包在 Shizuku、浏览器窗口间执行 24 次焦点切换，采集 `atrace` 的 gfx/view/sched 事件。该跟踪包含操作前的空闲区间，仅用于定位耗时；版本间性能比较仍使用 `focus-38-performance-comparison.json` 的相同操作流程。

- 主线程 PID 31989：7,590 个完成的同步切片。最长 `Choreographer#doFrame` 为 39.375 ms，其中 `draw` 为 37.812 ms、`Record View#draw()` 为 0.065 ms；调度事件显示主线程在绘制提交后睡眠等待渲染线程。
- 渲染线程 TID 32067：1,174 次 `drawLayer [BlurView node] 2676.0 x 1236.0`。`flush commands` 累计 2,402.596 ms，`flush layers` 累计 992.842 ms。这些是该次跟踪的墙钟切片时间，包含驱动等待。
- 解析脚本及两份应用切片摘要位于 `verification/shizuku-regression/physical/`；原始系统跟踪只保留在本地。

## 当前实现

实施前查看 GitHub [Dimezis/BlurView 3.2.0 RenderNodeBlurController](https://github.com/Dimezis/BlurView/blob/version-3.2.0/library/src/main/java/eightbitlab/com/blurview/RenderNodeBlurController.java)。上游 `hardwarePath` 把每个模糊节点的尺寸设成整个目标视图，源文件 TODO 也记录了缩小区域与变换的关系。

`CroppedBlurView` 保留现有 BlurView 与 Android RenderNode/RenderEffect，只为桌面顶栏、Dock 和 MainActivity 的玻璃表面替换硬件采样控制器：

- 离屏范围为控件周围三倍模糊半径，并与目标视图的实际边界相交，保留屏幕边缘的 CLAMP 行为。
- 用平台矩阵把目标视图映射到控件坐标；在布局移动时重新录制采样。
- 缓存 RenderEffect，在 Android 12 仍重新录制节点以处理变换后的绘制失效。
- 保留上游的软件截图路径、噪声及叠色顺序；挂载/卸载仍由 BlurView 管理自动更新。

来源及改动已记录到 README。Apache-2.0 许可证与说明位于 `app/src/main/assets/licenses/blurview/`。

## 验证状态

首版四 ABI debug、instrumentation 和 Lint 构建成功（4 分 25 秒）。专用 MuMu 2 上的 `CroppedChromeBlurTest` **1/1 通过，3.316 秒**：使用 PixelCopy 读取实际 GPU 画面，在移动和改变宽度后与原 BlurView 对比，平均 RGB 通道差异低于 3。

随后补上屏幕边缘的采样边界，并新增角落位置、非纯色画面和更新开关检查。最终四 ABI debug、instrumentation 和 Lint 构建成功（1 分 35 秒）；APK 中已核对包含 BlurView 许可证及说明。

- Android 15 专用 MuMu 2：画面测试与设置下拉栏测试 **2/2 通过，7.36 秒**。
- BRQ-AN00 / Android 12：相同 GPU 画面测试 **1/1 通过，5.584 秒**，随后恢复启用正式 0.3.38、停用 dev。已人工查看测试色块画面，左上角的模糊区域与清晰背景可区分。
- 下拉栏测试起初在较矮的开发窗口中找到不可见控件并按旧坐标点击，组合及独立运行均失败。现场截图确认滚动位置问题；测试现先执行系统 `ACTION_SHOW_ON_SCREEN`，再获取可见控件并点击。原失败记录保留。该修正未改变产品下拉栏代码。
- 真机正式包使用匹配的签名测试 APK，设置下拉栏另测 **1/1 通过，6.56 秒**。此前设备上旧测试 APK 因 Kotlin 类映射不匹配而在测试前退出，未计为通过。

## 正式 0.3.39 性能采样

最终正式 ARM64 APK 在 BRQ-AN00 上执行三应用间 12 次焦点切换、3 次音量往返。每段先读取实际任务控件，再清空宿主 gfxinfo，执行一次切换并等待 600 ms，读取 framestats，最后从新 UI 树确认当前焦点。测量区间内没有 UI dump；这批数据仅代表 Androiddesktop 宿主界面，不是内嵌应用的帧率。

- 最终 APK 的系统统计：431 帧，130 帧被判为卡顿，**30.16%**。
- 逐帧数据排除带 flags 的记录后保留 118 帧，耗时 **P50 30.86 ms、P95 48.10 ms**；该集合与系统计数的统计口径不同。
- 12 次切换均确认到目标焦点，未出现显示配置事件或移动模式回退。
- 本轮更换了焦点确认及分段测量方法，不能与此前 0.3.38 的一整段采样直接计算优化比例。流畅度目标仍未达成。

原始数据及结果在 `verification/shizuku-regression/physical/focus39-api-final-measured/`，解析入口为 `Summarize-FocusFrames.ps1`。前一个保留 Kotlin runtime 类型的候选包采样为 402 帧、卡顿 28.11%，保留在 `focus39-final-measured/`，未用其代替最终结果。

签名 instrumentation 先后暴露 `Ref`/`CloseableKt` 被裁剪及 BlurView 三参入口被内联的问题。同一 GPU fixture 已改写为 Java，保留移动、宽度、屏幕边缘、非纯色和 PixelCopy 差异断言；测试直接调用的构造器、三个 BlurView 方法及 Facade 接口精确保留，内部控制器仍由 R8 优化，不保留无关 Kotlin runtime 类型。

最终签名 APK 和匹配的签名测试包在 Android 12 真机 **5/5 通过，21.345 秒**；Android 15 专用模拟器 **5/5 通过，14.582 秒**。两轮均包含 GPU 像素对比、设置下拉栏、满监听队列、核心 READY 诊断及真实 Shizuku 窗口。GPU 对比覆盖四个位置/宽度配置，逐 RGB 通道平均差异阈值保持低于 3。证据为 `physical/release39-api-final-runtime.log` 和 `release39-api-final-runtime.log`。此前所有失败日志仍保留；未把它们计为通过。
