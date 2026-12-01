# LibreOffice 原生引擎

## 来源与打包

- 引擎：LibreOffice `26.2.6.3`，官方 `LibreOffice/core` 同名版本标签。
- JNI 包装：官方 `android/Bootstrap/src/org/libreoffice/kit`，保留原始类名、字段、回调和 MPL 2.0 版权。
- 原生二进制：F-Droid `org.documentfoundation.libreoffice` 的 128 / 129 / 130 / 131 四包，分别对应 x86 / x86_64 / armeabi-v7a / arm64-v8a。
- `command/Prepare-LibreOffice.ps1 -Download` 获取缺少的固定版本包，核对实际 APK 包名、版本、ABI，逐 ABI 提取 14 个原生库及匹配的 program/share/unpack 资源。
- 引擎文件生成于 `app/build/generated/`，原始 APK 保存在 Git 忽略的 `resource/upstream/libreoffice-android/`。Gradle 资产与 JNI 合并任务依赖同一准备任务，按 ABI 分发。
- 未引入上游 Android 应用的 UI。许可证位于 `assets/office/licenses`；完整对应源码与构建资料：[LibreOffice 26.2.6.3](https://github.com/LibreOffice/core/tree/libreoffice-26.2.6.3) 与 [F-Droid 包记录](https://f-droid.org/packages/org.documentfoundation.libreoffice/)。

## 生命周期和处理边界

`NativeOfficeEngine` 首次打开文档时解包并初始化。JNI、文件读取、保存及瓦片渲染在一个工作线程上依次执行；Kotlin 负责 Android 生命周期和 URI，文档解析、排版、编辑与导出由原生 LibreOffice 处理。每个文档保留独立原生对象和工作目录，关闭时销毁对象及临时文件。

Rust 计算当前可见区域及一圈瓦片。固定瓦片为 384 个物理像素，缩放及 DPI 改变 CSS 和 twip 映射。原生 RGBA 缓冲区和 Bitmap 复用，避免整份长文档渲染。上游字体缓存目录改为当前应用自己的缓存目录。

上游 String paste JNI 错将 UTF-16 字符数当作 UTF-8 字节数，实际截断中文输入。`office_jni.c` 通过匹配版本的官方 C ABI 传输字节数组，选择文字也以 UTF-8 字节返回并释放原生返回内存。四 ABI 均以 `-Wall -Wextra -Werror` 编译。新增 Google Fonts 的 Noto Emoji 轮廓字体及 OFL 许可证，仅用于引擎自己的字体目录；PDF 的单色 Emoji 字形已实际渲染验证。

每个 Session 保留自己的原生 viewId，操作前激活对应视图，初始化期间转到后台仍能接收完成结果。只读文件以原生只读视图打开；密码缺失或错误会返回明确的密码请求，密码不进入最近记录或持久设置。

保存原文件先用 LibreOffice `TakeOwnership` 在当前 Session 目录建立原生检查点，再把检查点复制到目标同目录的临时文件并原子 rename。目标写入失败会保留原文件和编辑脏状态。UI 用编辑版本与已保存版本判断保存期间的新修改；另存为成功后更新文档身份、窗口标题和最近记录。已有获授权 content URI 的写入由 Android 文件边界处理；应用内选择文件使用自己的文件浏览器。

新建 DOCX、XLSX、PPTX 保存在 `files/documents`，最近记录由 AtomicFile 索引保存。打印创建独立 PDF 快照；原编辑窗口关闭后，打印仍可输出选定页，取消及废弃导出会清理对应临时文件。

## 验证要求

`OfficeEngineTest` 使用含中文、表格、页眉和显式分页的 DOCX：执行 Unicode 编辑、生成真实像素、保存原文件、检查表格/页眉、重开后读回编辑内容，并导出至少两页 PDF。页面还需渲染检查。

2026-10-13：四 ABI debug 与 instrumentation 构建成功，MuMu 1 Android 15 原生测试通过。文档保存后 7,093 bytes，PDF 31,447 bytes / 2 页，中文、Ω、猫咪字符、表格与页眉保留。PDFium 页面渲染已人工检查，末尾字形可见。证据为 `verification/desktop-upgrade/runtime/mumu-1/office-outline-emoji/`，复现入口为 `command/Verify-OfficeEngine.ps1`。

当前文档仅说明已接入的路径，不表示已经完成 WPS 级生产验收。完整 Office 窗口入口、工具栏各功能、复杂版式、字体、PDF 编辑、保存错误、多窗口及长期性能仍按总体验收矩阵推进。

## 查找与替换

现有 HTML 查找面板增加替换输入、单次替换及全部替换。`Ctrl+F` 打开查找，`Ctrl+H` 打开替换；替换内容留空表示删除匹配内容。面板宽度随窗口约束变化，替换行展开使用连续动画，并遵守 reduced motion。只读文档保留查找，替换操作禁用。

实际操作使用匹配版本 LibreOffice 的 [SvxSearchCmd](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/include/svl/srchitem.hxx) 和 [SearchItem 参数转换](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/svl/source/items/srchitem.cxx)：`SearchItem.SearchString`、`ReplaceString`、`Backward` 和 `Command`；查询为 0，单次替换为 2，全部替换为 3。

Kotlin 按显式 `SearchItem.Command` 将替换 2/3 记为编辑，将查询 0/1 保持为非编辑。2026-10-16 两项真实 DOCX 检查通过：三处中文/Ω/Emoji 全部替换、保存及重开，以及只读搜索和桥接替换拒绝，4.918 秒。证据为 `runtime/mumu-1/office-find-replace-focus-final/`。修复了查找面板 visibility 过渡阻止即时聚焦的问题；打开立即可聚焦，关闭保留渐隐。

## 批注面板接入中

2026-10-17：批注侧栏已加入审阅工具栏。宽窗口在画布右侧展开，窄窗口采用浮层；关闭保留渐隐并立即退出键盘焦点。侧栏提供作者、时间、批注文字、回复与操作表单，列表更新保留输入草稿和光标。只读文档保持先另存副本再编辑的规则。

命令与数据结构依据匹配版本的 [Writer 批注输出](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sw/source/uibase/uno/unotxdoc.cxx)、[Draw/Impress 批注输出](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sd/source/ui/unoidl/unomodel.cxx) 和 [Draw/Impress 原生批注测试](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sd/qa/unit/tiledrendering/tiledrendering.cxx)。`ViewAnnotations` 返回原生批注快照，用于显示及核对编辑结果；文档内容仍由 LibreOffice 保存。

Writer 的 [EditAnnotation 分支](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sw/source/uibase/shells/textfld.cxx#L573-L597) 更新批注后没有标记 `SfxRequest` 完成，而[通用派发结果](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sfx2/source/control/unoctitm.cxx#L733-L739) 据此返回失败。设备已实测收到包含新文字的 `CALLBACK_COMMENT Modify`，随后通用 ACK 仍为 `success=false`。本工程仅对此 Writer 编辑动作在命令完成后回读快照，按批注 ID 及 Rust 转换后的批注文字精确确认；其他批注动作保持各自原生结果处理。同文重复提交也按最终快照确认，正文内部空格保留。转换只提取引擎批注片段的文字与段落边界，再单次解码实体，避免 Android HTML 显示转换折叠连续空格或增加段间空行。

Calc 的新增、编辑和删除分别复用 `InsertAnnotation`、`EditAnnotation` 和 `DeleteNote`；参数依据同版本 [Calc 原生批注测试](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sc/qa/unit/tiledrendering/tiledrendering.cxx#L746)。新增传 `Text` 和 `Author`，编辑/删除通过原生返回的 `Id` 定位。Calc 列表由 `getPostIts()` 输出 `comments` 数组，空文档为 `{"comments":[]}`。回复仅在 Writer、Impress 和 Draw 提供。

Writer 使用同版本 [ResolveComment / ResolveCommentThread 声明](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sw/sdi/swriter.sdi#L7823) 和 [Id 分派](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sw/source/uibase/shells/textfld.cxx#L482) 切换单条或整个讨论的解决状态，只传字符串 `Id`。界面按整个讨论的实际状态显示“解决整个讨论”或“重新打开整个讨论”，一次操作未完成时阻止重复提交；不会自动重试翻转命令。真实切换与 ODT 重开测试已加入，运行结果待验证。

原生 UTF-8 查询桥和命令接线已编译并在 MuMu 1 运行：Writer 批注增删改回复、解决态与持久化，以及 Impress 批注往返三项通过。真实侧栏编辑曾因上述通用 ACK 误报失败；快照确认、多行文字和同文重复提交的修复正在重新构建，尚未计为通过。

新增 `OfficePdfEditingTest` 从 Android `PdfDocument` 生成的一页 PDF 开始，验证 Draw 可编辑导入、真实页数增加、两页导出标记像素、原文件保留、重开及实际原生 tile。复制页命令参考 LibreOffice 的 [AnnotationTest](https://github.com/LibreOffice/core/blob/master/sd/qa/unit/AnnotationTest.cxx#L384-L387) 和匹配版本的 [tiledrendering 测试](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sd/qa/unit/tiledrendering/tiledrendering.cxx)。当前测试源码已加入统一构建，运行结果待记录。

## 2026-10-14 原生窗口及生产路径实测

`command/Verify-OfficeWindow.ps1 -SkipBuild` 在唯一任务设备 MuMu 1（Android 15，`127.0.0.1:16416`）完成 7 项测试，33.515 秒全部通过。证据位于 `verification/desktop-upgrade/runtime/mumu-1/office-checkpoint-full-suite/`：

- 真实 managed 窗口绘制 384 px 原生瓦片，编辑并保存中文、Ω、Emoji。
- 两文档交错编辑互不串写，独立打印快照在编辑器关闭后仍能输出选定页和取消。
- 后台初始化完成后恢复前台；持久新建三种格式并进入最近文档。
- 原生只读保护、原文件保存失败后字节不变、脏状态保留及恢复写入。
- 密码缺失与错误被拒绝，正确密码可以打开。
- 工具栏真实写入 DOCX：加粗、18 pt 和 A5 横向，页面为 11906 × 8391 twips。

字体和页面命令使用匹配上游的 UNO 属性：`FontHeight.Height`、`CharFontName.FamilyName`、`Color.Color`、`AttributePageSize.Width/Height`。旧的字号参数会打开当前引擎未携带的原生属性对话框并中止进程；修正后上述完整序列通过。

该轮宿主截图曾被 Windows `git-remote-https.exe` 错误弹窗遮挡，因此只把 instrumentation 和设备图片作为该轮运行证据；宿主无遮挡视觉验收单独推进。此前完整序列曾出现保存状态等待失败，随后针对性两项和完整七项通过，尚未将历史失败精确归因于环境。

2026-10-15 的最新完整回归位于 `runtime/mumu-1/office-host-final/`，7 项 / 33.348 秒通过。该轮宿主图片仍被其他 Codex 窗口及 Git 错误弹窗覆盖，不能计作宿主视觉通过；验证脚本已增加实际前台检查。设备原生窗口图片与运行证据分别保留。

2026-10-16 完整回归 `runtime/mumu-1/office-browser-dock-host-final/` 七项 / 34.233 秒通过。已恢复并激活任务拥有的 MuMu 1，实际查看 `host-office.png`：Windows 宿主窗口中是本项目原生 Office 文档、工具栏和标题栏，没有其他 Windows 窗口遮挡。主机只有一块显示器，取证范围为该模拟器窗口。查找替换的设备截图仍可能受到此前连续操作排队的系统 Toast 遮挡，不把该图视为完整视觉验收。

## 2026-10-17 PDF 导入对象与绘制定位

绘制器实验 `runtime/mumu-1/pdf-vcl-original/` 的完整 PDF 方法已通过（1 项，3.36 秒）：原生 tile 中有 34454 个红色像素和 7751 个黑色像素，实际 MainActivity 文档窗口完成非空 tile 和复制到三页的检查。已人工查看 `native-tile.png`，原文和红色矩形均真实绘出。该次实验在引擎初始化前设定 `DISABLE_SYSTEM_DEPENDENT_PRIMITIVE_RENDERER=1`，依据匹配版本的 [processor2dtools](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/drawinglayer/source/processor2d/processor2dtools.cxx#L106) 选择 `VclPixelProcessor2D`。生产初始化已加入同一个明确选择；`office-current-state-regression/` 的 12 项办公检查全部通过，16.446 秒，具体覆盖见总体验收。

内存 `SelectAll` / `Break` 拆解实验生成 12783 字节压缩 ODG，实际包含 80 个文字段、4 个矢量对象且无图片；避免了平面 FODG 导出内嵌字体导致的约 157 MB 文档与 Java 堆耗尽。其直接 tile 仍为空（`pdf-vcl-native-break/`）。压缩 ODG 重载，以及重载后先导出真实两页 PDF，均未恢复 tile；导出 PDF 的文字与红矩形断言通过，失败仍在 tile 像素（`pdf-decomposed-print-initialization/`）。当前压缩 ODG 的文字框和 polygon 是 page 的直接子项，没有旧 FODG 路线中的顶层 `draw:g`，不能将问题归因于该分组。尚未接入生产自动拆解流程。下述空白证据属于此前默认绘制器或拆解路径，不能推翻已通过的原始 PDF 绘制实验。

单独新进程已验证：Draw tile 的外部缓冲区可以画出 LOK 调试红点，0→1→0 换页不恢复实际内容；原始 PDF 在关闭前也同样为空。ODG 快照的可见、可打印图层均为 `Hw==`（标准图层位 0–4），对象在 `layout` 层，不能把问题归为缺少 view ID、缓冲区未写或图层全隐藏。

`runtime/mumu-1/pdf-source-layer-state/` 的真实 ODG 只有两页各一个整页 PDF Graphic 及其 PNG 预览，尚没有拆出的文字或矢量对象。已查看内嵌 PNG，黑字、红矩形均完整；导出 PDF 同样完整。这些证据证明内容与预览存在，但不足以证明原文 PDF 文字能够编辑。

匹配版本 [SdPdfFilter](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sd/source/filter/pdf/sdpdffilter.cxx#L63) 先将 PDF 页导入为 Graphic；[testExplodedPdf](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sd/qa/unit/export-tests.cxx#L1012) 使用 `DecomposePDF` 导出 FODG 并重载，断言得到多个真实对象。本工程新增独立实验复用相同选项，检查原文字、矢量对象与原生 tile，当前正在构建，尚未作为生产 PDF 打开路径或验收通过。

2026-10-22 首次绘制对照 `runtime/mumu-1/pdf-initial-paint-control/`：同一测试先绘制原始 PDF，得到 34454 个红色像素、7772 个黑色像素，全部像素 alpha 有效；随后拆解为 80 段文字、4 个 polygon、0 张图片。两页 PDF 导出仍保留文字与红框。重载 ODG 后，384 px 瓦片分别覆盖 576、5760、57600 twips，三个缓冲区均为 RGB=0、alpha=0；严格原生像素断言失败（1 项，4.644 秒）。该实验排除了首次绘制尚未初始化和简单瓦片范围/尺度不匹配，普通对象可见性及绘制路径继续定位。

## 独立 Draw 图元对照

2026-10-22：新增 `OfficeDrawPrimitiveTest`，从独立 A4 FODG 的红矩形与黑色文字开始，分别检查导出前瓦片、原生 PNG 导出与导出后瓦片。`runtime/mumu-1/draw-primitive-control/` 的 1 项测试在 2.355 秒严格失败：PNG 为 794 × 1123，含 21244 个红色像素、3505 个黑色像素且 alpha 有效；两份 384 px 瓦片均全透明。已查看原生导出 PNG，矩形和文字完整。由此确认问题同时影响普通 Draw 文件，不能仅归因于 PDF 拆解，也不能归因于普通对象无法被原生像素渲染器绘出。

测试对应四 ABI debug、AndroidTest、单元任务及 Lint 构建成功，3 分 26 秒，日志 `build/draw-primitive-control/`。独立运行时向本轮新建的 Office profile 设置 `PaintBuffer_DrawImpress=false` 后结果相同（1 项，1.844 秒，`runtime/mumu-1/draw-paint-buffer-control/`）；该设置的运行时读取值尚未查询，不将此实验表述为已排除全部缓冲路径。测试完成后已移除本轮新建的该配置文件。

匹配源码中 `setHideDraw` 的调用集中于 Calc 的 gridwin3/printfun，默认值为 false，暂不据此修改 Draw 生产行为。后续对照在同页加入蓝色位图，保留红矩形和黑字的严格断言，用于区分页面整体输出问题与普通图元路径；尚未计为通过。

同页位图对照已运行：runtime/mumu-1/draw-raster-vector-control/ 的 1 项 / 1.534 秒严格失败。原生 PNG 导出红 21244、黑 3505、蓝 5700，而导出前后瓦片三色及 alpha 均为 0；普通位图在该 Draw 文件中也不可见，不能将问题限定为文字/矢量被过滤。三份 PNG 与 FODG 已拉取。对应四 ABI、AndroidTest、单元任务及 Lint 构建通过（14 分 38 秒）。下一项对照只通过测试参数在加载后让出 3 秒，不在生产代码增加固定延迟。

加载后在测试线程让出 3 秒的对照仍失败（runtime/mumu-1/draw-view-readiness-control/，1 项 / 4.367 秒），瓦片与原生导出统计不变；对应构建通过 3 分 58 秒。随后在同一 MuMu 1 换装本轮 arm64 APK，PackageManager 确认 primaryCpuAbi=arm64-v8a，严格测试仍失败（1 项 / 3.062 秒，runtime/mumu-1/draw-arm64-architecture-control/）。此项通过模拟器翻译运行，只用于功能对照；测试后已重新安装当前 x86_64 APK，确认 primaryCpuAbi=x86_64，应用数据保留。该结果不支持将问题限定为 x86_64 引擎。

2026-10-22 活动视图对照 `runtime/mumu-1/draw-view-selection-control/`：`.uno:SelectAll` 原生 ACK 为 success=true，图形选区回调返回矩形、文字框与蓝色位图三个 ObjectRectangles，选择后瓦片仍全透明（1 项 / 1.945 秒，严格失败）。活动页及 DrawViewShell 包含真实对象，后续定位转向页面输出管线。匹配版本的 `SdrPageView::IsObjMarkable` 同时检查对象可见、已插入、属于当前页，以及所在层可见且未锁定，三对象的成功选择支持这些条件成立。临时用于诊断的 selectionType JNI 已移除；其 getSelectionType 返回 0，不能用它推断没有图形选区。

移除临时桥后的四 ABI Debug、AndroidTest、单元任务与 Lint 构建成功，5 分 52 秒，日志 `build/draw-selection-bridge-clean/`。当前 x86_64 APK 与测试包已安装到同一 MuMu 1。`runtime/mumu-1/office-selection-clean/` 的原生 Office 窗口、生产与工具回归 7/7 通过，10.673 秒；本轮跳过宿主截图，不替代尚未通过的 Draw 像素门禁。

## 2026-10-23 上游加载与功能位对照

在同一 MuMu 1 安装匹配的官方 LibreOffice Viewer `26.2.6.3` / x86_64，打开完全相同的 FODG。原生编辑窗口完整显示红矩形、蓝位图和黑字；页面截图范围内分别有 6848、1847、940 个对应像素，证据 `runtime/mumu-1/upstream-draw-control/`。这将调查收窄到本项目接入流程。单独移除全局 VCL 强制选择后，本项目严格瓦片检查仍失败（1 项 / 1.606 秒，`draw-upstream-renderer-control/`），不能把渲染器选择单独视为修复。

随后在本项目进程直接重放匹配上游 [LOKitTileProvider](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/android/source/src/java/org/libreoffice/LOKitTileProvider.java) 的加载顺序，功能位只启用密码支持：1 项 / 1.952 秒通过，384 px 原生瓦片含红 21244、蓝 5700、黑 3490，证据 `draw-upstream-sequence-control/`。六项单变量对照中，不调用 `setPart(0)`、设置可写、激活视图、使用 file URI、初始化前读取类型均通过；只有将可选功能从 `1` 改为 `9` 时三色均为零，完整结果 `draw-upstream-session-controls/results.json`。由此确认本版 `NO_TILED_ANNOTATIONS` 是普通 Draw 对象空白的可重复触发条件，未测量的 PageWindow 数量不作为根因。

生产初始化已移除该功能位，保留此前真实 PDF Graphic 绘制所需的 VCL OutputDevice 处理器。普通 Draw、PDF 拆解及批注的最终组合回归 7/7 通过，10.82 秒，证据 `runtime/mumu-1/writer-context-production/instrumentation.log`。

Writer 瓦片批注激活后进入原生 `Annotation` 编辑上下文，其按 Id 的操作会被批注 shell 接管。匹配版本 [SidebarTextControl](https://github.com/LibreOffice/core/blob/libreoffice-26.2.6.3/sw/source/uibase/docvw/SidebarTxtControl.cxx#L345) 的 Escape 调用 `SwitchToFieldPos` 返回正文。引擎在这些操作前发送原生 Escape，并等待 `LOK_CALLBACK_CONTEXT_CHANGED` 返回 `Text` 再分派 UNO；等待使用每文档的 future，关闭文档时释放。生产路径没有固定延迟。关闭批注、等待 ACK、补一次瓦片绘制的单独对照均未修复，原生上下文等待对照 2/2 通过后，已移除临时诊断参数，并通过原始严格组合用例。
