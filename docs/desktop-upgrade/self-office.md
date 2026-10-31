# 自研 Office 核心：文件模型、会话与格式

## 0.3.44 生产入口

正式文档窗口已切换到自研 `SelfOfficeWindowPanel`，生产文件入口仅接受 DOCX 和 ODT。LibreOffice 的 Kotlin/JNI、C 头文件、HTML、字体与许可证资源已从工程移除；构建脚本不再下载或生成长式 Office 原生库，Debug/Release 打包脚本会检查 APK 中是否仍带旧引擎条目。XLSX 的 Rust 文件模型保留，但 Android 生产界面尚未接入；PDF、PPTX/PPT、ODS/ODP 不支持生产编辑。

## DOCX/ODT 选区文字格式（2026-10-27）

自研文件模型、会话与 JSON 桥新增 `apply_text_style`，按 UTF-16 选区修改粗体、斜体、下划线、删除线、点字号、字体与 RGB 文字色。Word 拆分实际 run，保留未选中文字的格式；ODT 增加或复用自动文字样式与字体声明，保留计数空格。一次有效格式修改进入一次撤销记录，失败与 no-op 保留 redo；ODT 撤销后重建派生样式目录。加入共享缓存与历史记账优化后，完整宿主 **200/200**、格式与严格 Clippy、四 ABI 与 APK 构建通过，MuMu 2 的真实 JNI 回归 **14/14** 无跳过。接口、文件语义、实测耗时与生产界面接入范围见 [self-office-formatting.md](self-office-formatting.md)。

## XLSX 单元格 XML 保真（2026-10-27）

编辑保存保留已有单元格元数据、外来属性与扩展原文，精确替换类型和值；读写区分命名空间并共用省略地址的推断。新增行、列和自闭合节点展开保留有效前缀，单元格按列顺序插入到扩展之前。四项文件回归先取得实际失败，修复后完整宿主 **193/193**、格式与严格 Clippy、四 ABI 与 APK 构建，以及真机 JNI **12/12** 通过。实现与验证范围见 [xlsx.md](../self-office/xlsx.md)。

## XLSX 保存不再依赖原文件（2026-10-27）

工作簿持有打开时的不可变 ZIP 包，移除保存时重开原路径的依赖。另存为后原文件删除或替换，继续保存及撤销不会因此读错输入包。宿主 **189/189**、四 ABI 与 APK 构建、真机 JNI **10/10** 通过；输入所有权与资源生命周期见 [xlsx.md](../self-office/xlsx.md)。

## 撤销与重做（2026-10-27）

Rust 文件会话与 JSON 桥新增 DOCX/ODT/XLSX 撤销、重做、保存点、单调 revision 和历史回收。普通输入使用改动片段，结构操作保留精确缓存状态，避免 Tab 物化后旧 run 编号失效。宿主 **187/187**、四 ABI 构建和真机 JNI **9/9** 通过；接口、性能数据与生产 UI 接通状态见 [self-office-undo.md](self-office-undo.md)。

## 有效段落样式与 JNI 验证（2026-10-27）

新增 `OfficeDocument::computed_paragraph_style(paragraph)`，在读取段落时缓存计算结果。DOCX 按文档默认值、段落 `basedOn` 链和直接 `pPr` 合并；ODT 按默认样式、命名样式和自动样式合并。缩进、段前段后距使用点、百分比、字符或行单位，避免把文档格式绑定到 Android 的 DPI。Word 的 `line` 与 `lineRule` 分别继承，合并后再区分倍数、固定值与最小行距；显式 false 可以覆盖继承的分页控制。

公开字段包括对齐、左右及逻辑首尾缩进、首行缩进、段前段后距、行距、最小行高、附加行距、与下段同页、段中不分页、孤行控制、分页、双向文字和样式名。`paragraphs[].computedStyle` 提供段落格式；`paragraphs[].runs[].computedStyle` 继续提供文字格式。文本输入保留段落缓存，结构编辑沿用既有样式表重新建立段落映射。

四项文件回归最先取得缺少计算接口的 RED；JSON 桥回归又实际复现了缺少 `computedStyle`、对齐字段为 null 的失败。补齐后格式检查、严格 Clippy、完整宿主测试 **180/180**（库 156、集成 10+6+8）通过，覆盖两种格式的跨桥查询、输入、保存及重开。四种 Android ABI 动态库、Debug APK、测试 APK 及 Lint 构建通过（0 错误、250 项现有警告）。BRQ-AN00 / Android 12 实际 APK 的 JNI 回归 **8/8** 通过，用时 0.523 秒；其中样式用例同时验证段落与文字格式的查询、输入、保存和重开。

后续首帧 Surface 修复的最终 APK 再次通过同一组 **8/8** JNI 回归，用时 0.714 秒。日志分别在 `verification/self-office/paragraph-style-Red.log`、`paragraph-style-Final.log`、`paragraph-bridge-Red.log`、`paragraph-bridge-Final.log`、`paragraph-style-AndroidBuild.log`、`paragraph-style-DeviceJni.log`、`mode-surface-AndroidBuild.log` 和 `mode-surface-DeviceJni.log`。JNI 用例不要求解锁设备，不代表真实 Office 编辑窗口或排版视觉验收。

结构参考 GitHub [docx-rs ParagraphProperty](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/paragraph_property.rs)、[LineSpacing](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/line_spacing.rs) 与 [Indent](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/indent.rs)（MIT）。ODT 长度按 [OASIS ODF 1.3 schema](https://github.com/LibreOffice/core/blob/master/schema/odf1.3/OpenDocument-v1.3-schema.rng) 核对；实现沿用现有 XML/ZIP 依赖。段落计算结果仍需排版和生产编辑界面消费。

## 有效文字样式与 Android 验证（2026-10-27）

Rust 新增 DOCX/ODT 有效文字样式查询。DOCX 按文档默认值、段落样式的 `basedOn` 链、字符样式链、直接 `rPr` 合并；样式链中的粗斜体/删除线使用 toggle 语义，直接格式的 false 则关闭对应属性。ODT 分别管理段落和文字样式，读取命名与自动样式，按外层到内层合并 span。读取按命名空间 URI 匹配，不依赖 `w:` 等固定前缀。

样式表在打开文档时读取；解析正文原始 Node 时计算每个 run 的结果，不重新解析缺少根命名空间的 XML 片段。同 run 文字输入保留缓存，结构修改使用既有样式表重建 run 映射。文字文档在会话枚举中使用 Box，避免扩展样式表后放大会话枚举。未知 ZIP 条目和原格式 XML 继续由原包保存路径保留。

`OfficeDocument::computed_style(paragraph, run)` 返回现有文字 run 的有效格式；`paragraphs` JSON 的每个 run 增加 `computedStyle`。字段为 `bold`、`italic`、`underline`、`strikeout`、`fontSizePt`、`fontFamily`、`colorRgb`、`highlightRgb`、`styleName`，未声明的可选字段省略，显式 false 保留。Word 自动文字颜色/无高亮、ODT 透明背景可以清除继承值；ODT 下划线和删除线不依赖 XML 属性排列顺序。

验证包括八项文件模型用例、JSON 桥的实际字段与修改后保持用例，以及两项清除/属性顺序回归，均先取得 RED 再修复。格式检查、严格 Clippy 和 **175/175 宿主测试**（库 151、集成 10+6+8）通过；四种 Android ABI 的检查及实际动态库、Debug APK、测试 APK 构建通过，Lint 为 0 错误、250 项现有警告。BRQ-AN00（Android 12、arm64-v8a）实际 APK 的 `SelfOfficeNativeTest` **8/8** 通过，其中新增用例验证 DOCX/ODT 有效格式跨 JNI 查询、文字修改、保存和重开。

同一真机的 2000 段、100 次同 run UTF-16 范围输入 JSON/JNI 微基准为 p50 **0.135 ms**、p95 **0.155 ms**、max **0.181 ms**。这是 Debug JNI 输入路径的结果，不衡量排版、完整样式查询或 UI 帧率。证据见 `verification/self-office/style-*.log`、`style-Performance.json` 与 `style-verification.json`。最初 RED 的原日志目前仅保留调用头，根线程实际观察的 14 项缺失方法诊断记录在 `style-red-observed.json`；后续 RED/失败与绿色日志分别保留。

实施前在 GitHub 核对 Apache POI `XWPFStyles` 的引用链遍历（Apache-2.0）；本实现自行计算格式，不将 `next`/`link` 当作继承，没有新增依赖。该记录描述格式层完成时的历史状态；0.3.44 已接入自研窗口。主题字体、复杂文字属性、表格/编号样式、完整排版与分页、批注及 WPS 级功能仍未完成。

## 文件模型起点（2026-10-24）

Androiddesktop 的 Office 目标是由轻量 Rust 核心处理文档、排版与导出，Android 层负责输入、窗口和系统文件。目标正式 APK 约 20 MB。0.3.36 ARM64 APK 为 211.24 MiB，其中 LibreOffice 原生库约 195.32 MiB、资源约 6.88 MiB。该版本仍内置 LibreOffice；自研核心的接入和替换尚未完成。

后续补齐 [XLSX 文件模型、单元格编辑和基础公式计算](../self-office/xlsx.md)、三种文件的空白新建、独立会话和段落结构编辑。段落结构阶段宿主 Rust 全量测试 **134/134 通过**，该阶段新增 8 项；记录见 `verification/self-office/paragraph-Final.log`。此前空白新建阶段 122 项、会话阶段 126 项均为历史结果。

本段位于 `project/androiddesktop-rust-core/src/office/`，提供 DOCX 和 ODT 的可编辑结构化文档模型与持久化文件输出。它已从现有 Rust crate 的 `pub mod office` 导出，可被未来 JNI 适配器调用；本段不修改现有 `NativeOfficeEngine` 和 `OfficeWindowPanel`。当前 Kotlin `Session` 的 `org.libreoffice.kit.Document`、瓦片绘制和 UNO 命令仍属于旧引擎契约。

### 已实现的文件垂直路径

1. `OfficeDocument::create(OfficeFormat::Docx | OfficeFormat::Odt)` 在内存生成可编辑空白文档，提供真正空的首段 run（无可见空格或提示文字），且构造时不占用文件路径；`OfficeDocument::open(path)` 从磁盘打开 DOCX/ODT ZIP 包，分别读取 `word/document.xml`、`content.xml`。
2. 模型按原有文档顺序保留段落、表格单元格中的段落及可编辑文本段。DOCX 暴露段落 `w:pPr` 和文本所在 `w:rPr` 原始属性片段；ODT 暴露 `text:p`、`text:h` 及文本 `text:span` 样式名。
3. `replace_run_text(paragraph, run, text)` 编辑指定文本段。XML 实体按 XML 规则转义；DOCX 的首尾空格按需设置 `xml:space="preserve"`。
4. `snapshot()` 冻结当前编辑版；之后继续编辑原模型不影响已冻结快照。`OfficeSnapshot::write_to(path)` 和 `OfficeDocument::save_to(path)` 将完整 DOCX/ODT 文件写入同目录临时文件后提交。
5. 文字编辑只替换选中的正文 XML 字节区间；段落增删按原父容器中的节点位置修改正文。未修改的段落属性、run 属性、表格 XML、未知元素以及批注/关系/图片等包条目保持原样；其他 ZIP 条目使用原始压缩流复制。源文件在另存为时保持原样。

### 程序接口示例

```rust
use androiddesktop_core::office::{OfficeDocument, OfficeFormat};

let mut document = OfficeDocument::open("/documents/example.docx")?;
let before_more_edits = {
    document.replace_run_text(0, 0, "修订 <&> 猫")?;
    document.snapshot()
};
document.replace_run_text(0, 0, "后续版本")?;

before_more_edits.write_to("/documents/first.docx")?;
document.save_to("/documents/latest.docx")?;

// 生成没有占位字符、可立即编辑的空白文档。
let mut blank = OfficeDocument::create(OfficeFormat::Docx)?;
assert_eq!(blank.paragraphs()[0].runs()[0].text(), "");
blank.replace_run_text(0, 0, "新建文档：猫 <&> Ω")?;
blank.save_to("/documents/new.docx")?;
```

`OfficeDocument::create(format)` 在内存组装真实 Office ZIP 包并复用 `open` 的解析/编辑模型；DOCX 带 `[Content_Types].xml`、包根及正文关系、`word/document.xml` 和 `word/styles.xml`。ODT 第一 ZIP 条目是无 extra field 的 Stored `mimetype`，含 `META-INF/manifest.xml` 的 `/`、`content.xml`、`styles.xml` 声明与对应 XML。空 `<w:t></w:t>` 和 `<text:p></text:p>` 的零宽文本锚点可被 `replace_run_text(0, 0, ...)` 编辑；清空后保存、重开仍保留编辑入口。`create` 不接受目标路径，首次输出使用既有的显式 `save_to(path)` 覆盖语义。

文档格式目前由文件扩展名识别，两个 API 都输出可由标准 ZIP/OOXML/ODF 读取器重新打开的文件，而非 JSON 或纯文本。每个 run 对应一个底层 XML 文本节点；原有样式和非文本节点在写回时完整保留。

## 开源来源、策略与许可

实施前通过 GitHub 核对了 [docx-rs](https://github.com/bokuweb/docx-rs) 的文档包写入逻辑，并参照 [OOXML Word 文档结构](https://learn.microsoft.com/en-us/office/open-xml/word/structure-of-a-wordprocessingml-document) 和 [ODF 包约束](https://docs.oasis-open.org/office/OpenDocument/v1.3/os/part2-packages/OpenDocument-v1.3-os-part2-packages.html) 生成根关系、内容类型、样式和 ODT 首条 Stored `mimetype`、manifest。选择保留原始 XML 字节范围并做局部替换，是为了完整保留尚未建模的办公对象和未知包条目。依赖只承担 ZIP/XML 基础设施，不引入成品 Office 引擎。

| 上游源码 | 许可 | 本工程使用 |
| --- | --- | --- |
| [bokuweb/docx-rs](https://github.com/bokuweb/docx-rs) | MIT | DOCX 段落、run、样式等对象模型的结构参考；目前没有链接或复制该项目代码。 |
| [RazrFalcon/roxmltree](https://github.com/RazrFalcon/roxmltree) | MIT OR Apache-2.0 | 通过命名空间感知的只读 XML 树取得文本节点原始字节范围与样式上下文；使用 crates.io 依赖。 |
| [zip-rs/zip2](https://github.com/zip-rs/zip2)（`zip` crate） | MIT | ZIP 条目读取、原始压缩数据复制和包生成；使用 crates.io 依赖，关闭默认多编解码功能，仅保留 Deflate。 |
| [rust-lang/flate2-rs](https://github.com/rust-lang/flate2-rs) | MIT OR Apache-2.0 | ZIP 的纯 Rust Deflate 后端；不依赖原生 zlib。 |
| [Stebalien/tempfile](https://github.com/Stebalien/tempfile) | MIT OR Apache-2.0 | 同目录临时保存和落盘提交。 |

上游许可证按依赖的实际打包要求随未来发行物分发。此次未修改发行 APK 或现有 LibreOffice 许可资源。

## 已覆盖的单元测试

`office::tests` 包含：

- DOCX 中中文、特殊字符、段落属性、粗体/颜色/斜体 run、表格内段落、页面结构，编辑后保存重开。
- ODT 中标题、段落、span 样式以及混排文本，编辑后保存重开。
- 未知 XML 包条目与二进制图片的完整字节保留、原文件不受另存为影响。
- 保存快照与之后继续编辑形成两个独立文件版本。
- 对现有 DOCX 原路径直接覆盖保存，重开内容和自定义 XML 包条目。
- 非法主文档结构明确报错，不降为纯文本输出。

2026-10-24 测试证据：先写 4 项用例，首次编译因 `OfficeDocument` / `OfficeFormat` 未实现得到预期 RED（11 处符号缺失，退出码 1）；补齐核心后 4/4 通过。新增覆盖保存第 5 项后，`cargo test` 全部 **112/112 通过**（库测试 88、已有集成测试 24、文档测试 0），`cargo fmt --all --check` 退出码 0，`cargo clippy --all-targets` 退出码 0。Clippy 仅保留旧代码 `lib.rs`、`office_tiles.rs` 的 `chunks_exact` 建议，新增 Office 文件没有警告。这些是 Windows 宿主 Rust 测试，不代表 Android JNI 接入、真实 APK 或排版功能验收。

空白新建阶段继续按 TDD：先新增 3 项结构与编辑往返测试，`cargo test --locked --lib test_create_blank` 因缺少构造入口产生 7 项预期符号错误（RED，退出码 101，`verification/self-office/12-create-red.log`）；实现后 3/3 通过，完整 `cargo test --locked` 为 **122/122 通过**（库测试 98、集成测试 10+6+8、文档测试 0）。测试同时核对 ODT 首个 ZIP 条目为 Stored 且无额外字段、manifest 内容，DOCX 内容类型和关系、真实空 run 多次编辑，以及 XLSX 内容类型、关系、空表、公式计算和存在文件拒绝覆盖。证据见 `verification/self-office/15-create-green-roundtrip.log`、`16-create-full-test.log`。限定 Office 源文件完成 rustfmt（`17-create-rustfmt.log`），`cargo fmt --all -- --check` 退出码 0（`18-create-fmt-check.log`）；`cargo clippy --all-targets --locked` 退出码 0（`19-create-clippy.log`），仅输出 `lib.rs` 和 `office_tiles.rs` 已有的 `chunks_exact` 风格建议，本次 Office 新建源文件未出现 Clippy 警告。

所有 `cargo test`、`cargo clippy` 等工程构建均需经 `D:\vibecoding\project\codex-desktop-keeper\command\Invoke-LowMemoryBuild.ps1` 的共享内存队列启动。

## 多窗口会话管理（2026-10-25）

`office::OfficeSessions` 现在统一持有 DOCX、ODT 与 XLSX 文档。每个窗口或标签绑定一个递增且关闭后不复用的 ID；只读访问文档，编辑通过会话入口执行。成功编辑后标记未保存；保存完成后才更新路径和清除未保存状态。没有首次保存路径、输出扩展名与格式不符、写入失败均返回明确错误，保留会话内容、原路径和未保存状态。现有文件保护沿用 XLSX 新建的 `persist_noclobber`，另存为沿用已有模型的同目录临时提交。

实施前检索 GitHub `bokuweb/docx-rs` 会话接口，未找到可直接复用的会话实现；本层自行实现，复用上表已列出的 ZIP/XML 文件模型与依赖。未增加依赖。

证据：`verification/self-office/20-session-red-result.json` 记录缺少会话 API 时的预期编译失败；`21-session-green-result.json` 记录四项通过，覆盖文本/表格往返、独立编辑、公式、清空单元格、关闭失效、保存失败及已有文件保留。最初的外层 `20/21/22-*.log` 只捕获队列输出，编译器输出由工具会话返回；之后在子进程内持久化完整输出，`Final-cargo.log` 中 fmt 检查、严格 Clippy、完整宿主回归 **126/126** 通过（库 102、集成 10+6+8）。此会话层尚未接入 Android JNI 和编辑界面，不属于 0.3.38 APK。

## Android JNI 与多文档调用

`OfficeBridge` 复用现有 `OfficeSessions`，注册表将递增的 `i64` 句柄映射到 `Arc<Mutex<OpenedDocument>>`。打开和创建在注册锁之外执行；查询、编辑、保存仅持有相应文档的锁。关闭移除注册表引用，句柄不复用；已取得引用的在途调用可完成，之后的旧句柄调用返回错误。不同文档可以并行工作，同一文档顺序执行。

`DesktopCoreNative` 增加 `selfOfficeCreate`、`selfOfficeCreateWorkbook`、`selfOfficeOpen`、`selfOfficeQuery`、`selfOfficeExecute`、`selfOfficeClose`。JNI 仅转换字符串、句柄和异常，不持有 Android Context。Kotlin `SelfOfficeDocument` 负责 `AutoCloseable` 生命周期和 JSON 传输，所有阻塞入口标记 `@WorkerThread`，窗口所有者负责工作线程调度。

`selfOfficeCreateWorkbook` 会在新路径创建实际 XLSX，拒绝覆盖已有文件；文本新建先保留在内存，首次保存需提供路径。原始 JNI 对无效请求、关闭句柄及文件错误抛出 `IllegalArgumentException`；Kotlin 所有者重复关闭可安全返回，关闭后调用抛出 `IllegalStateException`。窗口调用者应使用 `use` 或在销毁时关闭会话。

| 请求 | 关键字段 |
| --- | --- |
| `{"query":"info"}` | 返回句柄、格式、dirty、当前路径。 |
| `{"query":"paragraphs","offset":0,"limit":100}` | 返回总段落数、revision 和指定范围的段落/run/原始格式信息。 |
| `{"query":"sheets"}` | 返回工作表名称。 |
| `{"query":"cells","sheet":"Sheet1","start":"A1","end":"B20"}` | 只读取指定行列范围内存储的单元格，行列从 1 开始；包含带样式或刚清空的 Blank 单元格。 |
| `{"query":"evaluate","sheet":"Sheet1","reference":"B1"}` | 返回现有公式引擎计算的类型和值。 |
| `replace_run_text` / `append_paragraph` / `insert_paragraph_before` / `remove_paragraph` | 使用 `action` 字段；参数沿用会话入口的段落/run 索引及文本。 |
| `{"action":"replace_text_range","paragraph":0,"start_utf16":1,"end_utf16":3,"text":"猫"}` | 单段 UTF-16 范围替换；跨 run 时由局部 XML patch 完成。 |
| `{"action":"set_cell","sheet":"Sheet1","reference":"A1","value":{"kind":"number","value":12}}` | 值类型为 blank、text、number、boolean、formula。 |
| `{"action":"save"}` / `{"action":"save_to","path":"..."}` | 成功后返回元数据，不把整份文档复制回 Kotlin。 |

单元格范围查询用已有 `BTreeMap` 限定行范围，再筛选列。清空后保留内存中的 Blank 状态及原样式供界面刷新；保存重开后，无样式的空单元格可省略，带样式的空单元格仍保留。反向矩形或非法地址返回错误。

实施前核对 [jni-rs 0.21.1 示例](https://github.com/jni-rs/jni-rs/blob/v0.21.1/example/mylib/src/lib.rs) 的 JNI 资源与导出方式（MIT OR Apache-2.0）。本工程复用已有 `jni` 依赖和异常转换，不增加依赖或复制裸指针方案。该段描述的是 0.3.39 的历史阶段；0.3.44 已将 Android 文档入口切到自研 JNI。

### 本轮验证（2026-10-25）

`bridge-AddressRed.log` 实际复现旧地址解析器将 `a1` 当作 `AG1` 的错误；已统一大小写解析，覆盖 `$a$1`、混合大小写与最大合法地址。清空单元格的测试按存储契约验证 Blank 状态，并确认带样式的空单元格保存重开后保留样式。

`Verify-BridgePipeline.ps1` 在单层共享构建队列内依次完成格式检查、严格 Clippy、**142/142** 宿主测试（库 118、集成 10+6+8），再执行 `assembleDebug`、`assembleDebugAndroidTest`、`lintDebug`。四个 Android ABI 实际生成新动态库，每个均含六个 Office JNI 导出；Lint 为 0 错误、248 项现有警告。宿主旧 PDB 与增量缓存损坏造成的链接失败日志已保留；损坏 PDB 改名保留后重新生成，宿主验证禁用增量缓存，未回退源码。

专用 MuMu 2（Android 15、x86_64、`127.0.0.1:16448`）安装本轮 APK 后，`SelfOfficeNativeTest` **4/4** 通过。测试直接跨越 JNI，验证 DOCX/ODT 中文路径和 Emoji、段落增删、独立文档、分页、实际 ZIP 主文档、保存关闭重开；XLSX 小写地址、范围读取、公式计算、清空与已有文件保护；Kotlin 所有者的错误与重复关闭行为。证据见 `verification/self-office/bridge-AndroidRuntime.log` 和 JSON 记录。此结果证明 Android 文件和调用链，编辑界面、排版和 WPS 级功能仍待迁移，约 20 MB 目标仍未达成。

## 有序内容与 UTF-16 映射（2026-10-26）

`OfficeParagraph` 增加 `inlines()`、`plain_text()` 与 `utf16_len()`。文字内容项引用原有 run 索引，文字修改后查询直接读取该 run，避免再缓存一份文字。控制项记录类型、数量和对应 run/span 的格式信息；普通文字项使用紧凑引用，控制项属性单独分配。

- DOCX 识别 `w:tab`、`w:ptab`、`w:br` 的换行/分页/分栏、`w:cr`、不换行连字符和软连字符。段落属性中的 Tab 停靠点、上次排版产生的分页标记不会混入文字。
- ODT 识别 `text:s` 的显式空格数量、Tab 和断行；无样式内层 span 会继承最近具有显式样式的外层 span，文字与控制项共用同一查找规则。
- 嵌套文本框仍有各自的段落与 run 索引，外层内容不会重复包含内层文字或控制项。修改文字、保存重开后仍保留原包中未知条目和定位 Tab 属性。

`paragraphs` 查询增加 `inlines` 与 `utf16Length`，每项提供 `startUtf16` / `endUtf16`，文字项通过 `run` 引用已返回的文字。新增 `{"query":"paragraph_text","paragraph":1}` 按需返回单段逻辑文本、revision 与 UTF-16 长度，避免每次段落分页查询再复制一份完整文字。Emoji 等非 BMP 字符占两个 UTF-16 单位，Tab/断行等控制项按其对应字符占位。

该逻辑文本保留解码后的 XML 文字并补齐显式控制项；ODF 普通文字的空白折叠、字体塑形、分页几何与实际绘制仍由后续排版层实现。定位 Tab 的几何属性继续保留在原 XML。模型和偏移查询已接入现有 JNI，编辑选择、格式操作和自研编辑界面仍需继续实现。

实施前通过 GitHub 核对 [docx-rs RunChild](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/run.rs)（MIT）的 Tab、PTab、Break、NoBreakHyphen 和 SoftHyphen 分类；本模块自行实现命名空间感知的读取与有序表示，未复制或链接该项目。

验证：`inline-Red.log` 记录缺少模型入口时的预期编译失败；`inline-FidelityRed.log` 复现定位 Tab、嵌套 span 样式和查询字段缺失，补齐后 8 项相关用例通过。最终格式检查、严格 Clippy、完整宿主回归 **149/149**（库 125、集成 10+6+8）通过，四个 Android ABI 的新动态库与 Debug APK、测试 APK 构建成功，Lint 为 0 错误、248 项现有警告。首次完整回归有一个原有覆盖保存用例返回 Windows `PermissionDenied`；增加失败步骤诊断后，隔离检查与原两线程完整回归均通过，原因未确认，首次失败日志保存在 `inline-Final-first.log`，生产保存实现未加入重试或替代路径。

MuMu 2（Android 15、x86_64）运行真实 APK 的 JNI 回归 **5/5** 通过，包括新增 DOCX/ODT 显式控制项、Emoji 的 UTF-16 偏移、待保存文字修改，以及保存重开后的逻辑文本一致性。证据为 `verification/self-office/inline-AndroidRuntime.json`、`inline-AndroidRuntime.log` 和 `inline-verification.json`。此次未更新正式 Release；0.3.39 仍使用原 Office 界面与引擎。

## 单段字符范围编辑（2026-10-26）

`replace_text_range(paragraph, start_utf16, end_utf16, text)` 在单个段落内按 UTF-16 偏移替换字符。偏移落在代理对中间、起止倒置或超出段落长度时返回 `TextRange` 错误，文档 revision、快照与未保存内容都不改变；合法范围内的空文本是 noop，同样先完成边界校验。范围覆盖 Tab、换行、分页符等控制项时按控制项字符计数推进。

选区完全落在一个 run 内时走惰性文本修改，不重新解析文档；跨 run、跨控制项或落在空锚点时，`range_edit` 重新扫描所属段落，只对所选文本节点与控制元素生成局部字节 patch，再倒序应用。插入文字继承首个被选 token 的格式；空插入边界优先取左侧 token，控制项内的插入留在原父 run/span 中。未选文字、run 属性、批注、处理指令和未建模对象保持原位。Word 文本节点按原 `w:t` 起始标签重写；ODT 只调整被拆分的 `text:s` 的 `text:c`，其余属性原样保留。

换行处理只规范化新输入的 CRLF/CR，文档中未选中的原有 CR 不改写。ODT 用 `text:s`、`text:tab`、`text:line-break` 输出空格、Tab 与换行；ODT 不支持的换页符（FF）和纵向制表符（VT）直接拒绝。DOCX 对应 `w:tab`、`w:br`，并保留 `w:ptab` 等定位属性。

实施前参考 Apache POI [XWPFParagraph.TextSegment](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xwpf/usermodel/XWPFParagraph.java) 与 `searchText` 的按字符遍历、跨 run 定位思路（Apache-2.0）；本文实现为自有的 XML 局部 patch，没有引入新依赖，也未复制其代码。

验证：宿主 `fmt`、严格 Clippy 与完整回归 **164/164** 通过（库 140、集成 10+6+8）。四个 Android ABI 重新生成动态库，`assembleDebug`、`assembleDebugAndroidTest` 与 `lintDebug` 成功；MuMu 2（Android 15、x86_64）真实 APK 的 `SelfOfficeNativeTest` **7/7** 通过。`range-Performance.json` 记录 2000 段、100 次 JSON 与 JNI 端到端调用的 p50 0.033 ms、p95 0.054 ms、最大 0.961 ms。该数字只是同 run 末段范围输入的微基准，不代表排版、帧率或完整窗口性能。证据见 `verification/self-office/range-Final.log`、`range-AndroidBuild.log`、`range-AndroidRuntime.log` 与 `range-Performance.json`。

范围编辑在 0.3.44 已接入自研编辑面板，但完整分页、对象排版、批注及 WPS 级能力仍未完成。正式 APK 的文档入口由自研 Office 承担，约 20 MB 目标仍未完成。

## 面向约 20 MB APK 与 WPS 级能力的后续工程

| 层次 | 必须补齐的生产功能 |
| --- | --- |
| 文档对象模型 | 富文本选择、表格编辑、编号样式、页眉页脚、图文定位、嵌入对象、链接、批注、追踪修订、加密及格式保真对照语料。 |
| 电子表格 | XLSX/ODS 单元格、公式语义、重算依赖图、筛选排序、合并/冻结、格式、图表和大型表格性能。 |
| 演示文稿 | PPTX/ODP 幻灯片/母版、对象布局、动画、字体、批注、导出及交互编辑。 |
| PDF | 原生查看与文本/图形对象编辑、搜索选择、字体嵌入、页面合并拆分、重排输出和 PDF/PDF-A 兼容验证。 |
| 排版渲染 | Unicode 双向排版、复杂文字塑形、字体替换、段落换行、分页、表格版面、打印/导出与像素级回归。 |
| Android 集成 | 编辑界面与工作线程调度、编辑选择光标、触摸键盘、瓦片渲染、撤销/重做、ContentResolver 原子保存、打印快照和原有工具栏操作对应的新 API；Rust/JNI 会话已接通。 |
| 交付门禁 | 0.3.44 已移除 LibreOffice 库与资源；后续仍需跨 Android ABI 构建、真实文档语料往返、内存/CPU/启动耗时和正式 APK 实际体积验收。 |

### 首段的实际限制

文本编辑支持单段 UTF-16 字符范围替换，也保留原有 run 级与段落结构入口；空白 `<w:t></w:t>` / `<text:p></text:p>` 锚点可首次输入并在清空后再次输入。跨段落选择、富文本 run 的自由拆分合并和格式编辑界面尚未完成。`w:tab`、`text:s`、断行、图形和表格等对象会保留，但还没有完整的可编辑对象模型；`runs()` 仅表示 XML 文本节点，不能直接拼接来替代包含空格/Tab/断行实体的完整排版文字。`replace_run_text` 仍要求存在文本锚点，范围编辑可在段落级空锚点插入。XML 主文档需为 UTF-8；加密包和受密码保护文档尚未实现。数字签名在修改被签名内容后不再有效。文档排版、打印、PDF 转换、PPTX 等尚无自研执行路径，XLSX 文件模型也尚未接入 Android 编辑界面，因此不能作为 WPS 级生产编辑器替代现有 APK。

## 段落结构编辑（2026-10-25）

新增 `append_paragraph(text) -> index`、`insert_paragraph_before(index, text)`、`remove_paragraph(index)`，并由 `OfficeSessions` 提供对应的会话入口。索引沿用 `paragraphs()` 的扁平文档顺序；前插保留目标的父容器，因此表格单元格、列表项和文本框中的插入仍留在该容器。追加写入正文根容器，DOCX 写在末尾 `w:sectPr` 之前；空的自闭合正文容器会展开。

结构编辑先物化已有文本修改，再按原始 XML 范围操作并重建可编辑节点位置；只有新 XML 解析成功才提交模型、增加 revision 和设置会话 dirty。旧快照仍持有此前的 XML 和原 ZIP。删除 DOCX 单元格必需的末段、文本框唯一段落时保留一个可输入的空段，并保留其原属性和 `w:pPr`。新段落中的 Tab/换行使用 OOXML `w:tab`/`w:br`，ODT 使用 `text:s`、`text:tab`、`text:line-break` 保留空白语义。

实施前核对 GitHub [docx-rs Document::add_paragraph](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/document.rs) 的子节点追加顺序；本层自行实现局部结构修改，未复制或链接 docx-rs，没有新增依赖。专项测试先确认缺失 API 的编译失败，随后补查并复现原生空白元素缺失及清空末段丢失属性，再向前修复。日志在 `verification/self-office/paragraph-*.log`；最终 fmt、严格 Clippy、完整宿主回归 **134/134** 通过，四个 Android ABI 的 `cargo check` 均通过。Android 检查证明目标编译兼容性，运行及编辑界面接入仍待完成；0.3.39 安装包继续使用原引擎。
