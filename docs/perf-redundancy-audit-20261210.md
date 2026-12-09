# 窗口获取/缩放性能与冗余审计（2026-12-10）

- 基线：`997d84ad Release Androiddesktop 0.3.79` + 工作树未提交改动（2026-12-10 01:00–01:30 期间有并发修改）。
- 行号为此快照实测值，并附符号名作锚点；工作树仍在被并发编辑，后续行号可能漂移，定位请以符号名为准。
- 本文件只做只读审计，未修改任何源码。

---

## 1) 结论摘要

1. 缩放链路里“每帧重建编码器”的结构性成本仍是 50ms 目标的最大变量：`TrustedDisplaySession.resizeLive → swapEncoder` 会 `MediaCodec.createEncoderByType` + `createInputSurface` + `start()`，属于百毫秒量级操作，无法靠 UI 侧优化掩盖（`TrustedDisplaySession.java:579-613`、`689-754`）。
2. 工作树里已经修掉了两个最明显的重复：`resizeLive` 不再在 `swapEncoder` 之后再调一次 `virtualDisplay.resize`；`applyDisplayConfiguration` 只在 density 真正变化时下发（`TrustedDisplaySession.java:586-602`）。审计不应再把这些列为待办。
3. `WindowFrameCache.isVisibleFrame` 已改为 Rust 提供采样步长 + 逐行 `getPixels`（`WindowFrameCache.kt:86-126`），但 `Session.get()` 每次命中主线程预览都会重新跑一遍可见性判定（`39-47`），新增的 `latestFrame()`（`53-56`）只用于缩放快照，未覆盖预览回退路径。
4. 同一张 Surface 目前有 4 条互不共享的抓帧实现：首帧校验、占位帧缓存、预览 `capturePreviewPixels`、最小化快照，全部各自 `Bitmap.createBitmap` + `PixelCopy`（`EmbeddedAppSurfaceView.kt:900 / 1155 / 1490 / 1647`），没有 single-flight 与帧复用。
5. 缩略图/预览成本被“整窗软件重绘”放大：`captureLiveSnapshot` 在拿到 Surface 位图后仍会 `captureViewSnapshot(view, scale)` 整窗 `view.draw()`，再叠画 + 圆角 mask（`NiriWindowMotion.kt:1077-1135`、`1147-1159`、`1186-1196`）。这是 Dock 每 700ms 刷新（`DockPreviewTimers.kt:57-69`）的主要 CPU 来源。
6. 截图存在两条语义重复的路径：正常窗口走 `NiriWindowMotion.captureWindowScreenshot`（PixelCopy，`897-900`），最小化/冻结窗口走 `captureAutomationFrame` → shell core `display-capture` → 新建 `ImageReader` + 临时 mirror VirtualDisplay + 3 张 Bitmap + PNG(100) + Base64 + 客户端 Base64/PNG 解码（`EmbeddedAppSurfaceView.kt:1775-1794`、`TrustedDisplaySession.java:1032-1077`、`PrivilegedCoreClient.kt:131-141`）。
7. Rust 侧 `resize_plan` / `frame_sample_strides`（`window_resource.rs:142-169`）已落地 JNI；审计过程中 `scheduleTrustedResize` 已改为调用 `DesktopCoreNative.resizePlan`（`EmbeddedAppSurfaceView.kt:473 / 489`），但 `startTrustedSession`、resize 失败重试、`applyRenderingPolicy` 仍用本地 `alignEven`（`367-368 / 573-574 / 1592-1593`），`AswRfbView` 也另有一份（`AswRfbView.kt:582`）。同一 clamp+even 规则仍有 3 份实现，属“接线不彻底”而非能力缺失。
8. 预览尺寸上限有 5 个互不一致的常量：480（`EmbeddedAppSurfaceView.kt:2133`）、字面量 640（`1644`）、`SNAPSHOT_MAX_EDGE_PX=640`（`NiriWindowMotion.kt:1026`）、1280（`WorkbenchMobileModeView.kt:586-588`）、1280（`TrustedDisplaySession.java:1035`），同一窗口在不同入口产出不同分辨率的位图，缓存无法复用。
9. 测速埋点有明显盲区：`WindowPerfMetrics` 只覆盖缩放与预览（`WindowPerfMetrics.kt:21-35`），而 embedded 窗口的 `observe/tap/key/text/swipe`（走 core 输入，`EmbeddedAppSurfaceView.kt:1797+`）与 `captureAutomationFrame` 完全不记录；`computer_action` 也没有 `timed(...)` 包裹（`AgentToolBridge.kt:378`）。
10. 迁移收益最高的下一批不是布局（niri 已全量核心化），而是“抓帧编排 + 预览几何 + 截图编码”这三类纯确定性/可表驱动逻辑（见表 4）。

---

## 2) 热路径调用链

### A. 内嵌窗口缩放（目标 50ms）

```
View.onSizeChanged                                      EmbeddedAppSurfaceView.kt:252  [onSizeChanged]
  → scheduleTrustedResize(w,h)                          :468
      · 守卫 renderingSuspended / resizeRunnable!=null / resizeInFlight   :469
      · DesktopCoreNative.resizePlan(info.w, info.h, req, 160, 4096, even=true)  :473-483
      · requiresDisplayResize(6% 比率阈值)                :484, 621-628, 2129
      · resizeRequestNanos 打点                          :485
      · surfaceView.postOnAnimation(task)；task 内再次 resizePlan 取最新尺寸  :486-501
  → resizeTrustedSession                                :504
  → performTrustedResize                                :513
      · showResizeSnapshot()（覆盖旧帧）                   :1208-1225, 2131
      · CoreIoDispatcher.executeDisplay                 :529
      · coreClient.resizeTrustedDisplay(live=true)       :531-539
          → PrivilegedCoreClient.resizeTrustedDisplay    PrivilegedCoreClient.kt:93-113
              → 文本协议 "display-resize-live|..."        :107-110
              → ShellCoreMain case display-resize(-live) ShellCoreMain.java:585-619
                  → session.resizeLive(w,h,density)      :607
                      → applyDisplayConfiguration(仅 density 变)  TrustedDisplaySession.java:588
                      → swapEncoder(...drainRetired=false)        :592, 689
                          → MediaCodec.createEncoderByType/createInputSurface/start   :698, 621-642
                          → virtualDisplay.resize(...)               :715-719
                          → retireForSwap(false)（不 join）           :708, 756+
                          → startEncoding()                          :724
                      → requestSyncFrame()                        :612
      · 回主线程 post → recordResizeCoreMs / recordResizeVisualMs   :557, 585, 591
      · requestLayout → 再次 scheduleTrustedResize         :597, 616
```

旁路（容易漏计的第二次 resize）：前台恢复时 `applyRenderingPolicy` 先做一次**非 live** `resizeTrustedDisplay`，再 `setDisplayVisible(true)`，最后又 `scheduleTrustedResize`（`EmbeddedAppSurfaceView.kt:1581-1618`）。

### B. 预览 / 缩略图 / 标题栏 / 冻结

```
Dock 悬停
  showDockWindowPreview                                 DesktopActivityDock.kt:807
    → captureDockHoverFrame                             :868
        → NiriWindowMotion.captureHoverPreview          NiriWindowMotion.kt:743-751
            → previewTargetScale（scaleType+padding 数学） :1047-1075
            → captureLiveSnapshot(scale)                :1077
                → findEmbeddedSurface                   :1137-1145
                → embedded.capturePreviewPixels(...)    EmbeddedAppSurfaceView.kt:1440
                    → previewSize / previewContentSize  :1505 / 1516
                    → Bitmap.createBitmap + PixelCopy   :1477-1490
                    → compositePreview（可能再建 1 张）   :1532-1553
                    → WindowFrameCache.isVisibleFrame   WindowFrameCache.kt:86
                → captureViewSnapshot（整窗软件重绘）     NiriWindowMotion.kt:1122, 1147-1159
                → maskRoundedCornersInPlace（Path+CLEAR） :1186-1196
    → DockPreviewTimers.setLiveRefresh（700ms 循环）      DockPreviewTimers.kt:57-69, DesktopActivityDock.kt:890-899

工作台（移动模式）缩略图
  buildMobileWindows                                    DesktopActivityBars.kt:216-233
    → mobileThumbCache.request(id, frame)               MobileWorkbenchThumbnails.kt:15-40
        → WorkbenchThumbnailCapture.capture             WorkbenchMobileModeView.kt:586
            → embedded.capturePreviewPixels(w/2,h/2)    :595
            → 失败回退 drawWindow（整窗 view.draw）      :597, 612-620
            → callerOwned=false 时再 bitmap.copy 一次     :603
  WorkbenchMobileModeView.renderRail                    WorkbenchMobileModeView.kt:336-399

标题栏实时模糊
  updateSurface（每 125ms；成功 125ms、失败 750ms）       WindowTitleEffects.kt:113-118, 412-413
    → requestSurfaceStrip                              :309-370
        → titleBarCaptureSurface                        EmbeddedAppSurfaceView.kt:1433-1437
        → 新建 Bitmap + PixelCopy(source.surface, src)   WindowTitleEffects.kt:339-347
    → onDraw / updateSoftwareStrip（RenderScript 或软件模糊）:174-222, 196

5 分钟失焦冻结
  WindowFreezeController.onTick（每 tick ≤3 个）          WindowFreezeController.kt:137-170, 247
    → target.captureFrozenFrame                         DesktopActivityWindows.kt:733
        → NiriWindowMotion.captureIdleFreezeFrame        NiriWindowMotion.kt:883-890
            → captureLiveSnapshot(liveOnly=true)         :1077
```

### C. Agent 观察 / 截图

```
computer_action(observe)
  AgentToolBridge.invoke                                AgentToolBridge.kt:360
    → bus.windowAction（主线程 post + latch 28s）         ShellCommandBus.kt:230-245
        → DesktopHost.runWindowAutomation                DesktopActivityApps.kt:490
            ├ embedded!=null → observeAutomation         EmbeddedAppSurfaceView.kt:1711
            │    → JSONObject state(20 字段) + core displayStats + displayAccessibility  :1711-1772
            │    → 回到宿主再 merge 一次 state            DesktopActivityApps.kt:516-526
            └ embedded==null → DesktopWindowAutomation.observe   DesktopWindowAutomation.kt:24-83
                 （≤400 节点，每节点 ~10 个 JSONObject）

window screenshot
  screenshotWindowFn → WindowCapture.captureToFile       ShellHostAdapter.kt:69-90
    → captureWindowForCommand                            DesktopActivityApps.kt:537-556
        ├ 正常 → NiriWindowMotion.captureWindowScreenshot（PixelCopy, full res） :897-900
        └ 最小化/冻结 → embedded.captureAutomationFrame   EmbeddedAppSurfaceView.kt:1775
            → coreClient.captureDisplay                  PrivilegedCoreClient.kt:131-141
                → ShellCoreMain display-capture          ShellCoreMain.java:654-661
                → TrustedDisplaySession.capturePng        TrustedDisplaySession.java:1032-1077
                    （ImageReader + 临时 mirror VirtualDisplay + padded/cropped/scaled 3 张 Bitmap + PNG100 + Base64）
```

### D. Rust 核心布局（已核心化）

```
NiriStyleWindowManager.nativeTransition                 NiriStyleWindowManager.kt:300-319
  → DesktopCoreNative.niriTransition(...)               DesktopCoreNative.kt:492-504
  → lib.rs Java_..._niriTransition                      lib.rs:4073
Dock: DesktopCoreNative.dockWindowPlan                  DesktopActivityDock.kt:477-481 → dock_windows.rs:4-56
资源预算: windowResourcePlan                            WindowResourceCoordinator.kt:40 → window_resource.rs:19-115
缩放计划: windowResizePlan / frameSampleStrides          window_resource_jni.rs:41-98（resizePlan 无 Kotlin 调用点）
```

---

## 3) 冗余 / 重复清单

| # | 位置（证据） | 冗余内容 | 影响 | 建议动作 | 风险 |
|---|---|---|---|---|---|
| R1 | `EmbeddedAppSurfaceView.kt:900 / 1155 / 1490 / 1647` | 同一 Surface 4 条独立 PixelCopy 抓帧，各自建 Bitmap、各自判代际，无共享在途请求 | CPU-中（4 处可同帧并发）、内存-中（4 张 ARGB）、延迟-低 | 抽 `SurfaceCaptureHub`：按 displayId single-flight + 最后请求者复用同一帧；标题栏与预览共享一次 copy | 中（代际/回收语义易错，需保留 generation 校验） |
| R2 | `WindowFrameCache.kt:39-47` + `EmbeddedAppSurfaceView.kt:1465 / 1485 / 1676 / 2007` | `Session.get()` 每次命中都跑 `isVisibleFrame`（逐行 getPixels）；`latestFrame()` 已存在但只给缩放快照用 | CPU-低中（每行一次 getPixels，480px 帧约 480 行）、延迟-低 | 预览回退/挂起路径改用 `latestFrame()`；可见性判定只在 `put()` 与首帧确认时执行 | 低 |
| R3 | `NiriWindowMotion.kt:1122-1133 / 1147-1159` | 内嵌窗口已用 Surface 像素，仍整窗 `view.draw()` 做底图（标题栏+边框+面板），再叠画 + 圆角 mask | CPU-高（整窗软件绘制 × 640px，700ms 一次）、内存-中 | 内嵌窗口直接对 Surface 结果做圆角/描边，跳过整窗重绘；仅非 Surface 窗口保留软件路径 | 中（视觉需比对标题栏圆角与阴影） |
| R4 | `TrustedDisplaySession.java:1032-1077` + `PrivilegedCoreClient.kt:131-141` | 截图 = 新建 ImageReader + 临时 mirror VirtualDisplay + 3 张 Bitmap + PNG100 + Base64 + IPC + 客户端 Base64 解码 + PNG 解码 | CPU-高、延迟-高（秒级，`readTimeoutMs=12_000`）、内存-峰值高 | 最小化窗口优先用 `WindowFrameCache`/冻结帧；必须实拍时改用 RGBA 直传（跳过 PNG+Base64），或复用 PixelCopy 路径 | 中（Shell 进程无 native lib，跨进程格式需协议扩展） |
| R5 | `EmbeddedAppSurfaceView.kt:1581-1618` | 前台恢复：非 live `resizeTrustedDisplay` → `setDisplayVisible(true)` → `scheduleTrustedResize`，一次恢复最多 2~3 次核心 resize | CPU-中、延迟-中（每次含编码器重建） | 恢复路径只保留一次 resize（复用 `scheduleTrustedResize` 的 coalesce），`setVisible` 前不再单独 resize | 中（需验证首帧恢复时序） |
| R6 | `TrustedDisplaySession.java:557-577` + `ShellCoreMain.java:1151-1173` | 非 live `resize()` 无条件 `applyDisplayConfiguration`，即使 density 未变；API34+ 会遍历任务并 applyTransaction | CPU-低、跨进程 binder-中 | 与 `resizeLive` 对齐：仅 density 变化时下发 | 低 |
| R7 | `EmbeddedAppSurfaceView.kt:367-368 / 573-574 / 1592-1593 / 2097`、`AswRfbView.kt:582`、`window_resource.rs:142-169` | clamp+even 仍有 3 份实现（Rust、EmbeddedAppSurfaceView 本地、AswRfbView 本地）；`scheduleTrustedResize` 已接 Rust（`473/489`），其余 3 处调用点未接 | 一致性风险（阈值漂移） | 其余 3 处改用 `DesktopCoreNative.resizePlan(...)`，删除本地 `alignEven`；`AswRfbView` 独立帧缓冲可复用同一 plan | 低（已有 fallback 实现，`DesktopCoreNative.kt:298-325`） |
| R8 | `EmbeddedAppSurfaceView.kt:1505-1514` vs `NiriWindowMotion.kt:1029-1032` vs `1644` vs `WorkbenchMobileModeView.kt:586-588` vs `TrustedDisplaySession.java:1035` | 5 个不同的“最长边上限”与 3 份 scale 公式 | 内存-中（同窗多分辨率位图）、缓存命中率-低 | 统一 `preview_plan`（Rust 或 Kotlin 单点），按用途给 cap：thumbnail=480、dock=640、screenshot=原尺寸 | 低 |
| R9 | `WindowTitleEffects.kt:113-118 / 309-370 / 339-343` | 每个启用效果的窗口每 125ms 一次 PixelCopy + 每次新建 Bitmap + 软件模糊（RenderScript） | CPU-高（N 窗 × 8Hz × 全条宽）、内存-中（频繁分配/回收） | 位图池复用；效果关闭/被遮挡时停止；与 R1 共享 Surface 帧 | 中（模糊视觉需回归） |
| R10 | `DockPreviewTimers.kt:57-69` + `DesktopActivityDock.kt:890-899` | 悬停预览固定 700ms 全量重抓（含整窗重绘）；与 `WindowTitleEffects` 同时对同一 Surface 抓帧 | CPU-中高、功耗-中 | 预览刷新与内容变化事件绑定（`onContentDrawn`），或降为 1s 且复用缓存帧 | 低中 |
| R11 | `DesktopActivityApps.kt:537-556` | 同一“窗口截图”按窗口状态分裂为两条实现（PixelCopy vs core capture） | 延迟-高（最小化/冻结路径）、行为不一致 | 统一入口：先取缓存帧，再回落 live；core capture 仅作最后兜底 | 中 |
| R12 | `AgentEngine.kt:195 / 302-303 / 376` | 同一图片每次加入消息都重新 `Base64.encodeToString`（≤16MiB 级 bytes，见 `308-325`） | CPU-中、内存-中（每轮生成新大字符串） | `ImageView` 增加惰性缓存的 `dataUrl`，只编码一次 | 低 |
| R13 | `AgentToolBridge.kt:360-399` + `AgentEngine.kt:282-291` + `NekoAgentPanel.kt:892-900 / 2028-2035` | 工具分发三处：`ToolSpec` 列表、`invoke` 的 `setOf(...)`+长 `when`、`runToolDirective` 再判一次；每次调用重建 `setOf` 并线性 `findTool` | CPU-低、可维护性-高 | `ToolSpec` 增加 `dispatch: Kind` 枚举，`invoke` 改为 `when(tool.dispatch)`；删掉重复 `setOf` 与二次判定 | 低 |
| R14 | `EmbeddedAppSurfaceView.kt:1711-1772` + `DesktopActivityApps.kt:516-526` | observe 的 state JSON 构造两次（core 侧一次、宿主 merge 一次），字段靠手写 key 列表 | CPU-低、易漏字段 | 单一 `WindowObservationState` 数据类统一序列化 | 低 |
| R15 | `DesktopWindowAutomation.kt:24-83` | ≤400 节点、每节点 4~10 个 `JSONObject`，全在主线程；`windowAction` 又用 28s latch 等它 | CPU/GC-中、延迟-中（observe 可秒级） | 限制默认节点数（如 120）+ 只输出可见/可交互节点；Rust 侧拼 JSON 见候选 M7 | 中（Agent 可观测范围变化） |
| R16 | `ShellCommandBus.kt:230-245 / 203-218 / 374-380` | 所有窗口/浏览器/截图操作都“后台线程 → post 主线程 → latch 阻塞”，超时值分散（28s/10s/18s） | 延迟-高（主线程排队时串行阻塞）、吞吐-低 | 改为 suspend/Future 回调链，主线程只做视图快照，I/O 在后台 | 中 |

---

## 4) Rust 迁移候选表

> 现状（已核心化）：niri 布局/迁移（`niri.rs:498/620`）、dock 计划（`dock_windows.rs:4`）、资源预算（`window_resource.rs:19`）、缩放计划与采样步长（`142/163`，**未接线**）、桌面条目/小组件迁移（`desktop_app_widgets.rs`、`lib.rs:2944-3160`）、快捷方式、壁纸、启动策略、浏览器库、Office/归档。
> 仍在 Kotlin/Java 的确定性逻辑：抓帧编排、预览几何、缩放阈值与对齐、冻结/预览节奏、输入坐标映射、observe JSON、工具表分发、截图编码。

| 编号 | 建议函数签名（不实现） | 输入 → 输出 | 预计收益 | 风险 |
|---|---|---|---|---|
| M1 | `pub fn resize_decision(cur_w: i32, cur_h: i32, req_w: i32, req_h: i32, ratio_permille: i32) -> [i32; 4]`（在现有 `resize_plan` 上加阈值与 `needed` 标志） | 当前/请求尺寸、比率 → [w,h,changed,needed] | 消除 R7、R8 的阈值漂移；为 debounce 提供稳定 key | 低 |
| M2 | `pub fn preview_plan(purpose: i32, src_w: i32, src_h: i32, layout_w: i32, layout_h: i32, pad_l: i32, pad_t: i32, pad_r: i32, pad_b: i32, scale_type: i32) -> [i32; 5]` | 用途/源尺寸/目标框 → [cap, out_w, out_h, content_w, content_h] | 统一 5 处上限与 3 份 scale 公式（R8），减少重复位图 | 低 |
| M3 | `pub fn capture_plan(req: &[i32], flags: &[i32], max_in_flight: i32, now_ms: i32) -> Vec<i32>`（仿 `window_resource::plan` 的预算分配） | 请求(id/优先级/类型)、状态位 → 本轮准入 + 合并目标 | 消除 R1/R9/R10 的同帧重复抓取，主线程 PixelCopy 有上限 | 中 |
| M4 | `pub fn preview_refresh_ms(now_ms: i64, last_ms: i64, interval_ms: i64, focused: bool, visible: bool, frozen: bool) -> i64` | 时间/状态 → 下次延迟(0=跳过) | 统一 Dock/标题栏/冻结节奏，降低空转 | 低 |
| M5 | `pub fn map_mirror_input(vx: i32, vy: i32, vw: i32, vh: i32, sw: i32, sh: i32, clamp: bool) -> Option<[i32; 2]>`（替代 `TrustedDisplaySession.java:523-542`） | 视频坐标 → 源坐标 | 输入映射单一实现，便于测试 | 低 |
| M6 | `pub fn frame_visible(w: i32, h: i32, x_step: i32, y_step: i32, rows: &[u32]) -> bool` | 采样像素 → 可见性 | 把 `WindowFrameCache.kt:86-126` 的判定与阈值搬进 Rust，Kotlin 只负责取行 | 低 |
| M7 | `pub fn observe_pack(node_flags: &[i32], node_texts: &[String], node_ids: &[String]) -> Result<String, String>` | 扁平节点数组 → 观察 JSON | 去掉每节点 ~10 个 `JSONObject`（R15），GC 明显下降 | 中（密码脱敏必须留在 Kotlin） |
| M8 | `pub fn encode_png_rgba(rgba: &[u8], w: i32, h: i32, scale_permille: i32) -> Vec<u8>` | RGBA → PNG | 替换截图路径的 `Bitmap.compress(PNG,100)`+3 张 Bitmap 的一部分（R4） | 中（需 zlib 依赖；Shell 进程当前未加载 native lib） |
| M9 | `pub fn display_resize_args(parts: &[String]) -> Result<[i32; 5], String>` | `display-resize` 参数 → [display, w, h, density, fps] | 校验与边界单一来源（`ShellCoreMain.java:585-619`） | 中高（需给 Shell core 进程加 `System.loadLibrary`） |
| M10 | `pub fn tool_kind(name: &str) -> i32` + 常量表 | 工具名 → 分发枚举 | 消除 R13 的 `setOf`+`when` 与线性查找 | 低 |

排序建议（收益/风险比）：M1 → M2 → M4 → M6 → M10 → M5 → M3 → M7 → M8 → M9。

---

## 5) 50ms 验收建议

### 5.1 必须记录的指标

| 指标 | 含义 | 目标 |
|---|---|---|
| `resizeRequestMs` | onSizeChanged → 核心 resize 派发（含 postOnAnimation 等待） | p95 ≤ 8ms |
| `resizeCoreMs` | 一次 `display-resize-live` 往返（含 swapEncoder） | p50 ≤ 35ms，p95 ≤ 60ms |
| `resizeVisualMs` | 尺寸请求 → 新尺寸下首个布局/接受帧 | p95 ≤ 50ms |
| `resizeSnapshotMs` | `showResizeSnapshot` → `hideResizeSnapshot`（覆盖层可见时长） | p95 ≤ 120ms |
| `previewCaptureMs` | `capturePreviewPixels` 调用 → 回调出帧 | p50 ≤ 25ms |
| `capturePixelCopyMs` | 单次 `PixelCopy.request` 回调耗时（按 surface 类型分桶） | p95 ≤ 16ms |
| `frameVisibleMs` | `isVisibleFrame` 单次耗时 | p95 ≤ 4ms |
| `encoderSwapMs` | `swapEncoder` 内部：createEncoderTarget / retire / resize / startEncoding 分段 | 每段单独打点 |
| `automationObserveMs` / `automationInputMs` | embedded + 非 embedded 分开 | observe p95 ≤ 200ms |
| `agentCaptureMs` | `captureAutomationFrame`（含 PNG/Base64/解码） | p95 ≤ 400ms |
| `skippedCaptures` / `coalescedCaptures` | 被合并/丢弃的抓帧数 | 用于验证 R1/R3 收益 |

### 5.2 采样点（必须成对，避免只有单边样本）

1. `EmbeddedAppSurfaceView.onSizeChanged`（`252`）→ `performTrustedResize` 派发（`513`+）。
2. `performTrustedResize` 内：`resizeStart`、`requestNanos`（`522`）、core 返回、主线程 post 执行、`requestLayout` 完成（`597`）。
3. `showResizeSnapshot`（`1208`）→ `hideResizeSnapshot`（`1228`）；记录是否超时（`2131`）。
4. `capturePreviewPixels` 入口（`1440`）→ PixelCopy 回调 → `compositePreview` 完成（当前只在 `1449` 记录总时长，缺分段）。
5. `WindowTitleEffects.requestSurfaceStrip`（`309`）→ 回调；同时记录 `surfaceCopyInFlight` 丢弃次数。
6. `NiriWindowMotion.captureViewSnapshot`（`1147`）单独计时（整窗重绘是最大单项）。
7. `TrustedDisplaySession.resizeLive` 的分段：`applyDisplayConfiguration`、`swapEncoder`（内部再分 4 段）、`requestSyncFrame`。
8. `capturePng` 分段：锁内等待、ImageReader 等帧、`copyPixelsFromBuffer`、`compress`、`Base64`。
9. `DesktopWindowAutomation.observe`：节点数、深度、JSON 构建时间。
10. 客户端解码分段：`Base64.decode`、`BitmapFactory.decodeByteArray`。

### 5.3 日志字段（建议统一一行 JSON，tag `AndroiddesktopPerf`）

```json
{"ev":"resize","seq":12,"display":7,"from":[812,610],"to":[1024,768],
 "requestMs":3.4,"queueMs":1.9,"coreMs":38.6,"visualMs":46.2,
 "snapshotShown":true,"snapshotMs":52.1,"timeout":false,
 "encoder":{"createMs":18.2,"retireMs":2.1,"resizeMs":6.4,"startMs":1.3},
 "cfgApplied":false,"coalescedPrev":2,"thread":"main"}
```

```json
{"ev":"preview","kind":"dock|workbench|title|freeze","surface":"embedded",
 "src":[1024,768],"out":[480,360],"pixelCopyMs":9.8,"composeMs":14.2,
 "visibleCheckMs":1.7,"viewDrawMs":11.5,"fromCache":false,"callerOwned":true}
```

```json
{"ev":"capture","kind":"screenshot|automation","mode":"pixelcopy|core",
 "pngMs":210.4,"base64Ms":35.2,"decodeMs":42.8,"bitmaps":3,"bytes":1843200}
```

```json
{"ev":"automation","op":"observe|tap|key|text|swipe","surface":"embedded|view",
 "nodes":86,"latchMs":143.2,"handled":true}
```

### 5.4 验收方法

- 用 `EmbeddedAppSurfaceView.performanceSnapshot()`（`1430`）与新增采集器快照，跑“连续拖动窗口边缘 3 秒 + 松手”固定脚本，取 p95。
- 必须同时给三条曲线：`requestMs`、`coreMs`、`visualMs`；只报 `visualMs` 无法区分是 UI 排队还是编码器重建。
- 验收门槛建议：10 次连续缩放中 ≥9 次 `visualMs ≤ 50ms`，且 `coreMs` p95 ≤ 60ms；若 `coreMs` 已超线，则必须走“覆盖旧帧 + 后台换编码器”策略而不是继续压 UI。
- 稳定性项：`snapshotMs` 不得因 resize 链式触发而 >200ms；`framesDroppedDuringResize`（解码器输出序列跳变）与 `blackFrameFlashes` 必须为 0。
