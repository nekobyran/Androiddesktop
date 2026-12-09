# 远控输入与桌面镜像接入

本阶段已接通远控输入链路。Rust 的 42 项测试、严格 Clippy 和格式检查通过，Flutter 分析及 23 项测试通过。Android 真实镜像帧、黑边拖动和主任务保留已经通过；完整设备输入与 Windows 宿主验收仍在进行。

## 来源与职责

实际读取了 scrcpy 的 [ControlMessage](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/control/ControlMessage.java)、[Controller](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/control/Controller.java)、[ScreenCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/ScreenCapture.java)、[DisplayManager](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/wrappers/DisplayManager.java) 与 [DisplayMonitor](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/display/DisplayMonitor.java)。借鉴鼠标按钮事件顺序、双轴滚轮、原显示器镜像与坐标映射，以及显示属性变化时重置捕获；来源许可为 Apache-2.0。

- Flutter 展示层：采集输入、画面几何映射、当前焦点与全屏视图。
- Rust：键码及修饰键转换、会话输入队列、连续 MOVE 合并、TLS 连接、心跳及错误返回。
- Android Gateway：配对身份与显示会话归属、常驻控制连接的输入所有权、转发及断开释放。
- Android 特权核心：实际 MotionEvent/KeyEvent、Android 时钟、按住状态及最终释放。

## Flutter 与 Rust 接口

高频 `pointer`、`scroll`、`keyboard` 操作只将输入放入 Rust 队列并立即返回；返回成功仅表示入队。原生注入或连接错误通过 `inputErrors` 返回。`releaseInput` 同步入队一个有序屏障并返回不透明的整数 `ticket`，随后 `waitInputRelease` 在后台等待实际释放结果。先入队再切换焦点，避免后台 isolate 启动延迟让新按下事件排到旧释放之前。

| 操作 | 参数 |
| --- | --- |
| `pointer` | `sessionId`、`event`：`phase,x,y,buttons,changedButton,modifiers` |
| `scroll` | `sessionId`、`event`：`x,y,horizontal,vertical,buttons,modifiers` |
| `keyboard` | `sessionId`、`event`：`phase,physicalKey,logicalKey,modifiers` |
| `releaseInput` | `sessionId` |
| `waitInputRelease` | `sessionId,ticket` |
| `inputErrors` | `sessionId,timeoutMs`；返回 `errors` 字符串数组和 `closed` |

`modifiers` 包含 `shift,control,alt,meta,capsLock,numLock` 布尔值。`physicalKey` 是 USB HID usage，`logicalKey` 是 Flutter logical key ID；Android 键码转换由 Rust 执行。物理 Home 对应编辑行首 `KEYCODE_MOVE_HOME=122`。pointer 的 phase 为 `down/up/move/cancel/hoverEnter/hoverMove/hoverExit`，keyboard 为 `down/up/repeat`。滚轮参数保留 Flutter 原始 logical pixel delta，由 Rust 按 `hScroll=-horizontal/48`、`vScroll=-vertical/48` 转换为 Android 轴值。

Alt+Shift 立即退出本地捕获并请求 `releaseInput`。窗口失焦、全屏离开、关闭及断开同样释放。已开始的拖动在画面边界之外继续发送夹取坐标的 UP/CANCEL。普通页面不拼接网络协议，也不持有网络队列。

## 网络协议与连接

本阶段控制前缀迁移为 `ADREMOTE/5`，发现公告和 info 的 `protocol` 同步为 `5`；配对仍使用现有 `ADPAIR/2`。客户端和 Android 同步迁移，删除远控旧 `tap/key` 分发，不保留兼容别名。

一个输入连接只绑定一个已授权的显示会话。握手是带当前配对凭据的 `input-open|displayId`，后续每行仍带同一控制前缀与凭据。只有该显示会话的 owner 可建立输入连接。

| 命令 | 字段 |
| --- | --- |
| `display-create` | `width,height,fps`；创建当前主屏的捕获会话，不设置 DPI |
| `input-open` | `displayId` |
| `pointer` | `displayId,action,x,y,buttons,actionButton,metaState` |
| `scroll` | `displayId,x,y,hScroll,vScroll,buttons,metaState` |
| `keyboard` | `displayId,action,keyCode,metaState,repeatCount` |
| `release-input` | `displayId` |
| `ping` | 无附加字段 |

网络与本地核心的 pointer action 使用 `DOWN/UP/MOVE/CANCEL/HOVER_ENTER/HOVER_MOVE/HOVER_EXIT` 字符串，keyboard action 使用 Android DOWN/UP 数值；Rust 显式转换 typed intent，不接受另一套兼容拼法。

输入连接每 4 秒发送一次 ping；Gateway 读取超时为 12 秒。连接断开或超时后释放该连接拥有的按键和鼠标状态。新连接接管前先释放旧输入状态，再关闭旧 socket；旧连接的 finally 仅在其仍为当前 owner 时执行释放，避免清掉新连接的按住状态。

Rust 每会话仅保留一个输入 worker 和一条 TLS 控制连接。队列只合并相邻且语义相同的 MOVE/HOVER_MOVE；DOWN/UP、键盘、滚轮和释放屏障都保持次序。网络失败不自动重放具有副作用的输入。队列锁和全局会话锁不跨网络 I/O。

## Android 核心协议

特权核心协议从 `9` 升为 `10`，调用端仅接受当前版本，避免旧进程通过探测后拒绝新增输入。新增 `pointer/scroll/keyboard/release-input` 复用现有 `PrivilegedCoreClient.requestInput` 的常驻串行 LocalSocket，显示优先级白名单同步更新。

Android 核心使用本机 uptime 维护 downTime；Windows 时钟不直接进入 Android 事件。每个显示会话持有临时的键盘、鼠标按钮、悬停和最后位置状态。最终释放发送真实按键 UP、BUTTON_RELEASE 和鼠标 UP；存在悬停时再发送 HOVER_EXIT。Android 会在 DOWN 时结束悬停，重复发送没有对应悬停的 HOVER_EXIT 会被 InputDispatcher 拒绝，本轮实测已定位并修正该状态处理，修复后 Android 远控六项全部通过，证据为 `runtime/mumu-1/remote-widget-office-ack-fixed/instrumentation.log`。

鼠标采用 `TOOL_TYPE_MOUSE/SOURCE_MOUSE`。首个按钮按下依次发 DOWN、BUTTON_PRESS；每个按钮释放发 BUTTON_RELEASE，最后一个按钮释放后发 UP。滚轮使用 ACTION_SCROLL 和 AXIS_HSCROLL/AXIS_VSCROLL。仍被本地窗口调用的 touch/key-event 等入口保留；本阶段删除的是远控旧离散输入入口。

## 主屏镜像

Android 核心已接入 scrcpy 使用的 DisplayManager 隐藏镜像 API，`createMirrorDisplay(width,height,fps)` 创建主屏 0 的捕获会话。Gateway 使用该接口；输入通过捕获会话校验后映射回主屏，释放时销毁捕获资源。源尺寸和旋转通过 DisplayListener 更新。MuMu 1 的 TextureView/Surface 实测已解码出主屏探针颜色，验证黑边首次按下与滚轮拒绝、拖动出界夹取、主屏收到 UP，以及捕获释放后原 Activity、任务和显示器 0 保留。

主屏旋转后镜像曾停在旧帧：DisplayListener 已把源尺寸和旋转更新为 `1688x780 / rotation=1`，`visible=true`、编码线程存活、`encodedFrames` 保持 4474 两次采样不变，说明镜像合成器不再向既有 VirtualDisplay 输出，不是监听丢失、编码器崩溃或 MPEG-TS 链路断开。scrcpy 在同一场景由 DisplayMonitor 通知捕获重置，SurfaceEncoder 重新准备捕获与编码路径。核心按此在几何变化时重建投影主屏 0 的 VirtualDisplay：复用原 1280×720 编码 Surface 和同一条 stream socket，释放旧 VirtualDisplay，请求同步帧；`displayId`、视频尺寸与输入坐标契约保持不变。会话隐藏期间的几何变化记为待重建，`setVisible(true)` 时先重建再恢复画面。

## 验证门禁

2026-10-23 后续：全屏展示改为应用内共享状态。进入全屏时隐藏自绘标题栏，保留同一个 Navigator 与路由状态；退出后恢复桌面壳。状态只由当前全屏会话释放，关闭普通会话不会影响另一全屏会话。`windows-chrome-verify.log` 记录 Flutter 分析与 42 项测试、配对核心 11 项单元及 2 项协议测试、远控核心 45 项测试和严格 Clippy 全部通过；`windows-chrome-build.log` 记录 Windows Debug 重建成功，18.8 秒，固定快捷方式已更新。新 EXE 曾启动且响应正常；本轮前台激活失败、截图被其他窗口遮挡，尚不计入真实全屏视觉与 Windows 键盘验收。

镜像旋转与主屏键盘组合在唯一任务设备 MuMu 1（`127.0.0.1:16416`，创建标识 `1791822551030470`）实测 **2/2 通过，2.804 秒**，日志 `runtime/mumu-1/remote-rotation-display-info/instrumentation.log`。旋转测试先解码洋红色探针，再请求 Activity 改变方向，确认实时方向变化后将探针改绿，要求同一解码器获得绿色新帧；另一项覆盖主屏鼠标、键盘按下/抬起与镜像释放。早期测试错误读取 `dumpsys display` 的静态 `mBaseDisplayInfo`，先于帧检查超时；现使用 Android `DisplayManager` 读取实时逻辑方向。上述结果证明 Android 捕获与解码链路，Windows DLL 到 MPEG-TS 的旋转场景继续单独验证。

2026-10-23：Windows 全屏补齐原生窗口行为。沿用 `leanflutter/window_manager` 的窗口样式与 monitor bounds 思路，经现有 runner MethodChannel 切换；退出还原 `WINDOWPLACEMENT`，包含此前的最大化状态。输入在两种画面呈现交接前释放，进入和恢复期间禁止重复进入，进入途中销毁由尚未完成的任务恢复窗口。Native 系统调用失败回传到现有错误界面；通道只保留 `isFullScreen` 与 `setFullScreen({fullscreen: bool})`。

`command/Verify-DesktopRemote.ps1` 已通过 Flutter 分析、38 项 Flutter 测试、配对核心 11 项单元与 2 项协议测试、远控核心 45 项测试和严格 Clippy。新增覆盖 Windows 平台直连弹窗、进入及恢复中重复请求、进入途中销毁、原生错误及非 Windows 既有客户区呈现。Windows Debug 构建通过（26.6 秒），固定桌面快捷方式已更新；日志 `verification/desktop-upgrade/windows-fullscreen-verify.log` 与 `windows-fullscreen-build.log`。这些检查尚不证明真实窗口全屏、远端按键和多屏 DPI 已通过。

同轮已通过真实 Windows DLL 与 Android 网关在 D 盘独立测试配置目录完成永久配对，配对码仅在内存使用，未输出凭据。Windows 普通文本框在重新按下并释放 Alt/Ctrl/Shift 后能完整键入直连地址；远端输入仍须实测。2026-10-23 的真实 GUI 复验因其他任务持有全局 UI 锁而未执行，已关闭本轮启动的客户端。

2026-10-22 Windows 输入复查：OS Alt 状态曾为按下，释放后 Alt/Ctrl/Shift 均为 false。ASCII 地址键入仍只留下 `:56943`，鼠标菜单粘贴可完整输入同一地址；当前证据尚不能归因于产品键盘实现。直连成功识别永久配对设备，随后保存配对记录返回 os error 5。只读检查确认当前验证账户对默认 LOCALAPPDATA 配对目录仅有读取执行权限，未读取或复制配对凭据，未修改 ACL。该验证进程现已终止。接续验证使用 D 盘独立 LOCALAPPDATA 进程环境并正常重新配对；鼠标、键盘、Alt+Shift、全屏和失焦释放仍未计通过。

2026-10-21：手动直连候选与自动发现分开管理。自动发现保留原 6 秒租期；用户明确探测的地址保留到客户端退出，后续 mDNS 结果不会覆盖该地址。重新手动探测可以更新地址，同一地址返回新设备身份时移除旧候选；已配对地址身份发生变化时也清除旧身份缓存。新增三项回归先得到缺函数的编译失败，再完成实现；远控 Rust 全部 45 项测试、严格 Clippy 和格式化通过，Windows Debug 重建成功。

实际 Windows DLL 经 MuMu 1 的临时 ADB 转发完成延时配对：等待 33.78 秒、执行 3 次发现扫描后，候选和地址仍保留，随后真实认证成功。原生接口创建 1280×720 / 60 FPS 镜像会话，收到 36,660 字节有效 MPEG-TS 传输包，并成功释放会话；证据为 `windows-lifecycle-build/delayed-native-pairing.json`。

Windows 播放器首次实测在来源页面变化后停留在旧帧。真实 TLS 静止场景测试在 2.707 秒得到首帧前 EOF，确认原路径失败。修复包括：网关本地流取消 1 秒读取轮询，改为由已有接管、释放路径主动关闭阻塞 Socket；MediaCodec 使用 scrcpy 同样的 `KEY_REPEAT_PREVIOUS_FRAME_AFTER=100000`，使静止画面的晚接入解码器仍可获得首帧及关键帧。初建真实窗口、镜像和后台回收后重建编码器均使用该设置。新核心 UID 1000 / 协议 10 上，静止 3.5 秒后同一 TLS 连接继续传帧，1 项 / 5.107 秒通过。Windows DLL 到 Android 网关、核心编码器与 FFmpeg 的实际链路，在 6 秒内连续解码 63 帧，原永久配对有效并成功释放会话，证据为 `windows-lifecycle-build/native-continuous-video.json`；这不替代 GUI 播放与输入验收。

完整远控回归通过四项网关及一项镜像测试后，在后续 Activity 切换中发现启动台回调向已关闭线程池提交任务，触发 `RejectedExecutionException`。`MainActivity` 已将启动回调保存为独立 Runnable，并在销毁时从 View 消息队列移除。后续组合检查暴露受信窗口测试在目标已布局、尚未获焦点时便开始注入；InputDispatcher 同时报告无焦点和 `ActivityRecordInputSink`。测试改为等待目标窗口真实焦点，保留所有事件断言。最新四 ABI、instrumentation、单元检查及 Lint 构建通过（5 分 14 秒）；完整远控组合 7/7、12.637 秒通过，证据为 `runtime/mumu-1/remote-focus-ready-suite/instrumentation.log`，涵盖四项网关、主屏镜像、真实鼠标键盘事件和释放检查。

Windows GUI 已人工查看当前桌面帧，画面内时钟由 23:15 更新至 23:18，前台取证分别为 `windows-lifecycle-build/live-desktop-scene.png` 和 `live-after-remote-browser-click.png`。来源显示器、窗口及内置桌面内容真实解码，但该次鼠标双击未确认打开目标应用；随后前台恢复检查失败，因此未计为 Windows 输入通过。鼠标、键盘、Alt+Shift、失焦释放和全屏交互仍保留验收。主机仅有一块屏幕，截图范围为客户端窗口；本轮 UI 锁与临时网关转发已释放，客户端为安装测试包而关闭。

2026-10-20：Windows 设备发现订阅接入 Flutter `AppLifecycleListener`。窗口 hidden、paused 或 detached 时暂停该页面拥有的订阅；resumed、inactive 时恢复，页面销毁时注销监听并取消订阅。原生 `watchDevices` 使用 `async*`，暂停订阅会阻止下一轮发现，无需额外轮询器。生命周期测试在隐藏状态强制完成卸载帧后再恢复窗口，验证排队的发现事件不会向已销毁页面发起连接。配对与远控输入两组共 12 项通过，`flutter analyze --no-pub` 无问题（12.3 秒）；真实 Windows 恢复与远端输入仍需运行验收。

同日完整 Flutter 回归 24/24 通过。Windows Debug 在便携工具链下完成构建（最新一轮 30 秒），快捷方式指向新的 Debug EXE。构建入口使用 CMake 官方的 `location,version=` 选择便携 Visual Studio，`-Clean` 可清理失效的 Debug 编译数据库；MSBuild 的短跟踪目录按项目和配置分开，避免并行目标争用 `unsuccessfulbuild`。Debug UCRT 从当前 Windows SDK 复制到开发运行目录，修复了实际启动时找不到 `ucrtbased.dll` 的系统错误。

已查看当前客户端无遮挡前台画面 `windows-lifecycle-build/client-current-foreground.png`：设备栏、直连入口和等待连接工作区均正常显示。实际 Windows Rust DLL 经临时 ADB 回环转发调用 `probeEndpoint`，成功识别 MuMu 1 的 Androiddesktop 网关，返回 `Direct / LAN` 且无错误；转发已移除。这证明真实原生调用与 TLS 网关探测，不代表已完成配对或画面控制。

真实窗口的最小化、恢复及响应状态通过；这不等于视频、配对和输入已通过。进一步启动日志确认，当前验证进程在默认 C 盘临时目录和 SDK 缓存临时目录创建 MediaKit 文件均被拒绝；仅该验证进程将 `TEMP` / `TMP` 指向工程 `.tmp/remote-runtime` 后，MediaKit 初始化成功，进程开始周期性创建发现用 UDP 端点。未改系统目录权限，也未给产品添加绕过权限失败的分支。共享 UI 锁曾由其他任务持有，早期截图受到覆盖；释放后取得上述前台证据，随后的直连交互又遇到其他任务占用锁，尚未执行配对。

MuMu 1 已恢复在线，创建标识 `1791822551030470` 和 ADB `127.0.0.1:16416` 均重新核对。特权核心认证复用成功：UID 1000、协议 10，受信显示器能力可用。此前一次启动约 4.6 秒后收到关闭窗口操作并正常退出；没有据此更改 Vulkan 后端或认定模拟器崩溃。

2026-10-18：现有 Windows Release 客户端已真实启动并人工查看 `runtime/windows/remote-live/client-initial.png`，设备列表能发现 Androiddesktop。首次验证命令错误地使用 `WindowStyle Hidden`；Windows 首次 `ShowWindow` 采用启动标记的 `SW_HIDE`，随后 runner 取消显示计时器，因此保持隐藏。仅关闭该次验证创建的进程，以 Normal 启动交互 GUI 后，窗口标题、有效句柄与可见状态均正常；子代理独立核对源代码与窗口样式，无需修改产品代码。后台监听仍采用隐藏启动。

后续主显示器上的输入与截图受到窗口重叠及最小化状态影响，尚未完成实际配对、视频、输入和 Alt+Shift 验收；该次启动截图不能代替这些门禁。UI 控制锁已释放。当天只重新启动了已核对创建标识的 MuMu 1，启动完成后应用冷启动 `Status=ok`，1958 ms；其他设备未操作。

- 原生 Activity 接收到实际鼠标拖动、按钮、hover、双轴 scroll、键盘按下/抬起/重复/修饰键及最终释放。
- Rust 测试证明键码转换、MOVE 合并不跨事件边界、网络期间无全局锁、常驻连接、错误传播及释放屏障。
- Windows 窗口和全屏中的实际焦点、Alt+Shift、拖动出界、失焦释放与远端画面响应。
- 最终只在本任务创建的 MuMu 1（`127.0.0.1:16416`）验证；未使用真实设备或其他模拟器。

## 0.0.1 构建号 98 转向复验

构建号 97 与 Windows 1.0.6 发布组件完成实际配对和镜像首帧。Android 15 从横屏切到竖屏时，网关连接保持打开，新虚拟镜像显示器在原显示器移除后出现 68 次缓冲区取用错误 `-19`，40 秒内没有收到后续画面。 [构建号 97 日志](D:/vibecoding/test/picture/Androiddesktop-20261115/emulator/remote-live-gateway-vc97/rotation-log-diagnostic.json)

构建号 98 在现代 VirtualDisplay 路径为下一代镜像准备独立的 AVC 编码输入 Surface，保留视频尺寸、当前流连接和镜像会话。借鉴 scrcpy 重建输入 Surface 的处理。新编码代从当前时间轴继续，Android 12/13 的 SurfaceControl 投影沿用原路径。 [scrcpy SurfaceEncoder](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java)

在隔离 MuMu Android 15 上，Windows 1.0.6 发行 ZIP 的原生组件通过 ADB TCP 正常配对。一次加载的 libmpv 播放器收到 640×480 首帧。在同一会话实际转到竖屏约 2.45 秒收到新帧，转回横屏约 2.22 秒再收到新帧。两项 WindowManager 配置及底层旋转设置均已恢复。Flutter 窗口的可交互画面和华为实体链路仍待验证。 [逐帧与清理证据](D:/vibecoding/test/picture/Androiddesktop-20261115/emulator/remote-live-gateway-vc98/wm-rotation/evidence.md) · [Flutter 窗口记录](D:/vibecoding/test/picture/Androiddesktop-20261115/emulator/remote-live-gateway-vc98/flutter-window/evidence.md)
