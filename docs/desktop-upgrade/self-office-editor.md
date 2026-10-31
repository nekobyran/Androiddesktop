# 自研文档编辑界面

## 0.3.44 生产接入与边界

正式“文档”入口已切换到 `SelfOfficeWindowPanel`，不再构建、下载或打包 LibreOffice。文件选择器和文件应用路由只把 DOCX、ODT 交给自研编辑器；其他格式会显示明确的不支持提示并保持原文件不变。标题栏的打印动作使用 WebView 的 Android `PrintManager`，是否保存 PDF 由系统打印服务决定；产品没有独立 PDF 编辑或 PDF 导出能力。

同一 URI 只保留一个文档窗口，重复打开会聚焦已有窗口。另存为在选择器和引擎两层校验扩展名，DOCX 只能写成 `.docx`，ODT 只能写成 `.odt`。普通 `file://` 保存使用 `AtomicFile`；系统 `content://` 源不做不可靠的原位截断写入，保存时会要求使用“另存为”落到本地文件。

冷启动恢复边界：当前未保存修改只在进程内的 Rust 文档对象和窗口生命周期中存在，最近文档索引只记录 URI 与标题，不记录编辑内容或未提交 revision。应用进程被系统终止后无法恢复 dirty 内容；重新打开源文件得到的是最后一次成功保存的版本。工作副本仍是 `filesDir` 下的临时文件，不构成崩溃恢复协议。

## 开发与验证记录（2026-10-30）

新增 `SelfOfficeWindowPanel`、后台文档所有者 `SelfOfficeEngine` 和 `office/self-editor.html`，直接调用现有 Rust 文档句柄。正文使用真实 DOM 选区，按段落和 UTF-16 偏移发送编辑命令；组合输入结束后才提交一次操作。普通输入只查询受影响段落，Rust 确认的 DOM 与当前内容相等时保留正在输入的节点。结构变化才重查块树与段落，并复用未变段落和图片。文档点字号、纸张尺寸与工具栏的系统字号分开设置。

这些文件已经接入 0.3.44 的正式应用入口。下列构建和运行结果记录生产接线前的组件验证；0.3.44 移除 LibreOffice 后的 APK 与 AndroidTest 验收需按本节边界重新执行。完整分页、对象排版、批注及 WPS 级能力尚未完成。

## 结构与图片编辑（本轮）

Rust 的 `query: structure` 返回段落、表格和容器树，复用原有整数段落索引；每个源段落恰好出现一次。DOCX 合并单元格归一化为 `colSpan`／`rowSpan`，covered cell 保留空段索引。文本框使用源 XML 最近祖先段落的 `ownerParagraph`。ODT 重复行／列作为 `repeatRows`／`repeatColumns` 元数据保留，尚未展开为可独立编辑的重复副本。

HTML 按结构树创建实际 `table`／`tr`／`td`，文本框以块状边框显示；段落和未改动图片节点可复用。替换文字限制在同一物理容器的连续段落内，跨单元格格式可逐段应用且保持表格拓扑。普通输入只刷新受影响段落；块结构变化和撤销／重做才重新取得结构。嵌套文本框所有者的拆并段等待 Rust 返回真实光标位置，期间缓冲后续输入。

图片在逻辑文字中占 U+FFFC（一个 UTF-16 单位），可区分图前／图后光标，支持选中删除和撤销恢复。Rust 仅导出当前文档实际引用的包内媒体，不修改 revision 或保存点。Android 单线程文档所有者后台导出并缓存媒体；WebView 用 `https://androiddesktop.office/media/<info.id>/<resource>` 按文档句柄隔离资源，切换文档后旧 URL 返回 404。媒体超时或中断时关闭未被消费的流。外部网络仍被禁用。

宿主最终回归 **226/226** 通过（库 202，集成 10+6+8），严格 Clippy（`--all-targets --all-features -- -D warnings`）及 rustfmt 通过。`verification/self-office-structure/finish-style-red.log` 和 `finish-owner-red.log` 保存新增断言在实现前失败的记录；最终日志为 `finish-suite-2.log`、`finish-clippy.log`。四 ABI／APK／AndroidTest／Lint 已通过，最终整体构建为 `android-ime-recovery-20261030`，3 分 59 秒，Lint 0 错误、251 项警告。

专用 MuMu 2 上九项检查的最终记录均通过、无跳过。日志在 `verification/self-office-structure/runtime-ime-recovery-20261030/`；最后一次测试代码修改只修正长文消息选择条件，单独构建 AndroidTest 后复测，没有改动主 APK。

| 检查 | 耗时 | 日志 |
| --- | --- | --- |
| 图前／图后真实 IC 插字、删除图片、撤销恢复、保存重开 | 2.166 秒 | `image-instrumentation.log` |
| 跨容器组合输入拒绝后，文本框 owner 回车与连续输入，Box 索引 1／新段 Z 索引 2，保存重开 | 1.935 秒 | `textbox-instrumentation.log` |
| DOCX／ODT 结构、段落唯一索引、只在结构变化时附树 | 2.050 秒 | `protocol-instrumentation.log` |
| 合并单元格内真实中文／回车、界面撤销、保存重开 | 2.205 秒 | `table-instrumentation.log` |
| 实际 8px／12px 图片、切文档旧 URL 失效、非媒体 part 拒绝 | 2.151 秒 | `media-instrumentation.log` |
| 2000 正文段＋4 表的首批结构载荷与索引覆盖 | 1.998 秒 | `payload-fixed-instrumentation.log` |
| 加载中禁保存／输入 | 2.655 秒 | `loading-instrumentation.log` |
| 257 段输入、格式、撤销、保存失败／覆盖／另存、关闭 flush | 2.876 秒 | `full-instrumentation.log` |
| 移动／桌面 CSS 与原生实际像素 | 3.753 秒 | `dpi-instrumentation.log` |

长文的结构载荷实测为 **76,227 字节、2004 块、4 表、2016 段**，记录为 `structure-size.json`。初次失败来自测试把后续批次当作首批读取；等待条件现明确匹配 `offset == 0`，仍保留 `getJSONObject("structure")` 的协议断言。

图片用例曾实际出现 `YIntroX[图片]Tail`：图后字符插到了段首，失败截图在 `runtime-fixed-20261030/editor-wait.png`。界面现在先比较 Rust 结果和现有 DOM，等值时保留原段落，避免重建活动编辑节点。最终 `image-ime-trace.json` 记录图前 X 的 DOM／输入目标均为 UTF-16 5，图后 Y 均为 7，删除目标为 6..7。未以 JS 模拟键入或放宽文字断言。

同一主 APK 在 DPI 用例后紧接 bootstrap／模式／焦点批次 **14/14 通过、无跳过，32.552 秒**；最终再次实际撤销并重新授权 Shizuku，新的 shell UID 2000 核心 PID 11836／display 15 确认可见首帧，**1/1 通过、4.136 秒**。原先 13/14 首帧失败与后续孤例通过的记录均保留；窗口代次修正与证据见 [窗口首帧会话](window-first-frame-session.md)。

当前文本框采用块状展示；表格列宽、边框与浮动对象的完整排版，以及 ODT 重复单元格的独立编辑仍待实现。新编辑器仍没有正式生产入口，完整自研 Office 与约 20 MB 目标继续推进。

## 编辑与保存协议

| 操作 | 所有者与约束 |
| --- | --- |
| `replace_selection` | Rust 按 anchor/head 的段落与 UTF-16 偏移完成替换；换行拆段，删除段边界合段。一次用户操作对应一次历史记录和 revision。 |
| `apply_selection_style` | Rust 完成跨段选区格式修改；界面不循环提交多个单段命令。 |
| `snapshot_to` | 只写导出副本，不移动文档路径或保存点。 |
| `mark_saved` | Android 目标写入成功后，以快照 revision 确认保存点；期间若已有编辑则不能标记新内容已保存。 |
| 关闭握手 | 窗口先发送 `flush`，等待组合输入和队列结束，再根据 `close-ready` 检查未保存内容。提交失败的 DOM 内容仍可复制，不可当作已成功保存。 |

上述 Rust 新命令已通过宿主协议与文件往返测试，Android 所有者与界面的实际 JNI 验证仍在继续。界面代码没有引入备用 Office 引擎。

## 已取得的浏览器证据

`verification/self-office-ui/BrowserFixture.js` 是仅用于界面检查的桥接夹具；`BrowserChecks.js` 在 Chromium 中执行了十项交互检查，结果为 **10/10 通过**：

- 延迟响应下回车后连续输入、反向选区及 emoji 的 UTF-16 锚点；
- 跨段中文组合输入只提交一次，中间候选与取消不增加历史；
- 软换行、撤销期间继续输入、保存及关闭等待输入队列；
- 工具栏字号变化不改变文档点字号与纸张宽度；
- 2000 段文档中输入仅查询一段，保留未修改段落的 DOM 节点；
- 编辑失败时保留可复制的未提交文字，并阻止显示虚假的保存成功。

原始结果为 `verification/self-office-ui/browser-checks-20261030.json`。这批浏览器检查不证明 Rust XML 保真、Android JNI、文件写入、实际键盘或 UI 帧率。BrowserAct 的 Enter 操作在本环境只发出了 keydown，没有 beforeinput，因此结构输入检查显式发送 InputEvent，并让浏览器执行 DOM 插入；后续真实 Android InputConnection 的结果见下文。

十项浏览器结果取得后，关闭握手统一为 `receive({type:"flush",id})`，软换行改为原子的 `insert_line_break`，并调整了无 DOM 修改的失败处理。这些后续接线通过 JavaScript 解析及下述 Android 检查，未重新计入十项浏览器结果。浏览器补查遇到会话注册故障，Codex 内置浏览器的 URL 策略拒绝 `file:` 协议；后续使用应用自身的 Android WebView 和输入连接验证。

## 编译与工具链状态

最新 Kotlin 主源码与 AndroidTest 已在共享构建队列中以 2048 MiB 堆编译通过：`compile-latest-20261030-011958` 实际执行主源码与测试编译，`compile-latest-20261030-012436` 对后续测试修改再次实际编译成功，`012924` 确认当前源码均为 up-to-date。最初 `010035` 记录的测试失败来自将 `WebView.VisualStateCallback` 当作普通 View API 调用，已修正调用类型，失败日志保留。00:17 的旧结果没有用作当前源码的通过证据。

当时完成四 ABI、APK、AndroidTest 与 Lint，以及专用 MuMu 2 上的 WebView／InputConnection、保存／关闭和两模式 DPI 检查；该历史 APK 仍包含 LibreOffice，不能作为 0.3.44 的无 LibreOffice 证据。

## Rust 宿主结果（2026-10-30）

选区专项 **13/13**、桥接专项 **15/15**、严格 Clippy（`--all-targets -- -D warnings`）与变更文件的 rustfmt 检查通过。完整串行宿主回归 **215/215** 通过（库 191，集成 10+6+8），退出码均为 0。原始日志位于同目录验证记录的 `selection-final-20261030.log`、`bridge-final-20261030.log`、`full-host-final-serial-20261030.log`、`clippy-final-20261030.log` 和 `fmt-final-20261030.log`。

跨段格式现在一次解析 XML，收集原生 run/span 的局部修改后按顺序一次拼接、提交；未加格式的同段输入继续走原来的 run 热路径。2000 段全选加粗的一次宿主 Debug 事务为 **70 ms**，仅代表该次模型事务耗时，不衡量 Android 窗口帧率。

首次并行完整回归中，两项既有文件覆盖／往返用例出现 Windows `PermissionDenied`；这两项隔离复测及串行完整回归均通过，原因尚未确认，失败日志 `full-host-final-20261030.log` 保留。生产代码没有增加重试。Rust 源码在四 ABI 构建前冻结。

## Android 实际画面与输入检查

`build-androidtest-20261030-013857` 完成四 ABI、Debug APK、AndroidTest 与 Lint，**BUILD SUCCESSFUL，8 分 13 秒**。Lint 为 0 错误、251 项警告。新 APK 和测试 APK 已安装到专用 MuMu 2（Android 15／API 35，`-P 5047 -s 127.0.0.1:16448`）。

首次 DPI 用例只记录数据，运行器虽返回 1/1 通过，测量却显示错误：WebView DPR 固定为 1.75，100 CSS px 在移动和桌面都画成 175 物理像素；原生 100dp 在移动 224 DPI 下为 140 像素、桌面 160 DPI 下为 100 像素。记录为 `office-ui-20261030-014759/dpi-report.json` 及四张 CSS／原生探针对比截图。

修正为 Kotlin 传入 WebView 的物理宽度，HTML 使用 `widthPx / density` 的 CSS 视口宽度和 `density / devicePixelRatio` 的视口缩放；工具栏字号比例和文档点字号仍独立。增加 CSS／原生方块尺寸相等的断言（容许 1 像素取整）后，实际移动画面为 **140×140 = 140×140**、桌面画面为 **100×100 = 100×100**。11pt 的 CSS 文字始终为 14.6667px，A4 页面实际宽度由移动的约 1110 像素变为桌面的约 794 像素，正文点字号与 UI 字号分开处理。

加载专项实际发现 `loading` 没有立即禁用旧文档的保存按钮，已用统一控件状态更新修正。输入专项首次在 `ThreadedInputConnection.beginBatchEdit` 失败，原因是测试从主线程直接调用输入连接，已改为在连接的 handler 线程提交真实组合输入。脚本 `execCommand` 只改 DOM 而没有提交跨段编辑，测试随后改为真实选区和 `InputConnection.commitText`，最终验证保存重开后的 ZIP 文档内容。

最终三个用例分别 **1/1 通过、无跳过**：

| 检查 | 耗时 | 原始记录 |
| --- | --- | --- |
| 257 段全量加载、真实中文组合输入／一次撤销、软换行、真实输入连接跨段替换、保存失败／取消后恢复、覆盖保存与另存后重开、关闭 flush | 3.077 秒 | `office-full-20261030-032000/full-instrumentation.log` |
| 加载中禁用保存和正文输入，保留保存按钮断言 | 2.683 秒 | `office-loading-20261030-032200/loading-instrumentation.log` |
| 同一面板移动→桌面的 CSS／原生实际像素与独立正文点字号 | 3.810 秒 | `office-dpi-20261030-032200/dpi-instrumentation.log` 与 `self-office-dpi-3798326.json` |

截图采样曾读取旧 Surface，而 DOM 已采用新的视口；过渡 overlay 当时为空。测试在 `awaitPaint` 后有界等待最多 4 秒，直至实际探针可见再测尺寸，没有放宽像素断言。原始初次失败记录保留，未将这组等待解释为帧率测量。

同一最新测试 APK 的 Shizuku bootstrap、显示模式和焦点回归 **14/14 通过、无跳过**，30.963 秒。配置专项记录 `appliedDiff=0x0`、`geometryRetained=true`，四次焦点／音量操作保持桌面 160 DPI／1.35 字号及两个真实任务，日志为 `shizuku-14-20261030-033000/batch-instrumentation.log`。

构建环境中全局 Cargo/rustc shim 为损坏的零字节文件。工程的两个 Rust 构建入口改为明确调用已完整安装的 Rust 1.97，Cargo、rustc、rustdoc 使用同一工具链，四个 Android std target 已存在；没有修改全局 SDK 或安装其他工具链。

## 安装包体积基线

正式 0.3.41 ARM64 APK 为 **222,503,765 字节（212.2 MiB）**。按固定 LibreOffice 上游包的 14 个 native 文件名、`program/share/unpack` 资源及 Office JNI 包装器识别，相关压缩负载共 **213,252,538 字节**。静态扣除后剩余 **9,251,227 字节（8.823 MiB）**。

保留的 Rust 核心、配对 JNI、Conscrypt 与 SPAKE2 四个 native 库的 ELF `NEEDED` 项均只引用 Android 系统库，未引用上述 Office native 库。原始记录为 `package-size-baseline-0.3.41.json` 与 `retained-native-dependencies-0.3.41.json`，位于 `verification/self-office-ui/`。

这是体积来源分析，没有移除当前生产引擎，也没有产生一个 8.823 MiB 安装包。完整自研实现的代码、资源、最终 ZIP 对齐与签名开销仍需实际构建验证；约 20 MB 目标尚未完成。

组合输入与选区生命周期的开源依据为 [ProseMirror input.ts](https://github.com/ProseMirror/prosemirror-view/blob/master/src/input.ts)，许可证为 MIT；没有复制或打包其运行库。
