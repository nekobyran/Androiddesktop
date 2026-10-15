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
