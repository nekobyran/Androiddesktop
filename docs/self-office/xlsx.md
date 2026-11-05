# 自研 XLSX 核心：新建、读取、编辑、公式与保存

## 行列尺寸与网格投影（0.3.52）

Rust 读取并保存默认行高、默认列宽、基础字符宽度、行列自定义尺寸和隐藏状态。`sheet_dimensions` 返回一基闭区间的有序稀疏区段；行高保持磅值，列宽保持 Excel 字符单位，Normal 字体来自工作簿样式。界面测量该字体的实际最大数字宽度，再投影到 CSS 像素，不把固定 20 px 行高或固定列宽写回文档。

`set_sheet_dimensions` 一次提交 `rows`、`columns` 补丁，形成一条撤销记录。省略属性保持现状，尺寸 `null` 恢复继承，显式尺寸设置自定义标记；整轴操作优先修改默认值和已有覆盖。重叠列按文件顺序合并，后声明的属性覆盖先前值，未声明属性继续继承。写回保留样式、轮廓、扩展属性及子节点的有效命名空间。

网格按可见行列区段查询、绘制和命中，方向键跳过隐藏区段；直接输入地址仍保留那个确切的逻辑位置。尺寸对话框允许输入行列序号，因此整轴隐藏后仍可恢复单行、单列或整轴。50–200% 工作表缩放独立于桌面/移动界面的 DPI 与文字设置，并保留滚动位置所在单元格及其内部比例。

“适合内容”分页读取所选完整行或列中的实际单元格，以 Canvas 测量字体、显示文字和换行，生成一个批量尺寸操作。取消测量不提交尺寸。百万行隐藏区段不展开成百万个前端对象；过密的可见网格按原生查询上限分片，读取完后统一安装该修订的视口缓存。

文件结构参考 ExcelJS [RowXform](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/sheet/row-xform.js) 和 [ColXform](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/sheet/col-xform.js)（MIT），重叠列属性参考 Apache POI [ColumnHelper](https://github.com/apache/poi/blob/trunk/poi-ooxml/src/main/java/org/apache/poi/xssf/usermodel/helpers/ColumnHelper.java)（Apache-2.0）；列宽单位和换算核对 Microsoft [Column.Width](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.spreadsheet.column.width)。未新增依赖或成品 Office 引擎。

本段 Rust 用例采用真实 XLSX ZIP，覆盖尺寸批量历史、保存重开、稀疏视口、分页内容、整轴默认与重置、重叠列和未知子节点命名空间。Android 界面验证结果以对应版本记录为准。

## 单元格 XML 与命名空间保真（2026-10-27）

已有单元格保留原始起始标签、命名空间声明和未知子元素，仅更新无命名空间的 `t` 类型属性以及 SpreadsheetML 命名空间内的直接 `f`、`v`、`is` 值节点。`r`、`s`、`cm`、`vm`、`ph`、外来同名属性、扩展 XML、实体和注释保持原字节；属性值中的 `>` 不会被误当作标签结束。`cm`、`vm` 保留已有元数据索引，不代表已实现元数据子包的编辑或求值。

读取单元格时同样区分命名空间：外来 `t` 属性、`v` 或 `is` 元素不会成为真实单元格的类型或值。读写共用地址推断，省略 `r` 的现有单元格会被原位更新，不再插入重复单元格。新单元格按列号插入到行扩展之前；新行按行号插入。新增节点使用父级当前有效的限定名称，展开自闭合的 `row`、`sheetData` 时保留原前缀，支持局部前缀重新绑定和不同的默认命名空间。

实施前核对 GitHub [Open XML SDK SpreadsheetML schema](https://github.com/dotnet/Open-XML-SDK/blob/main/data/schemas/schemas_openxmlformats_org_spreadsheetml_2006_main.json)（MIT）的 `CT_Cell` 属性与 `f` → `v` → `is` → `extLst` 顺序，并复查 [umya-spreadsheet Cell](https://github.com/MathNya/umya-spreadsheet/blob/master/src/structs/cell.rs) 的读写分层。实现继续使用本工程的原 XML 范围编辑和 `roxmltree`，未引入成品 Office 引擎或新依赖。

四项真实文件用例先取得运行时 RED：元数据丢失、外来 `t` 被误当作类型、前缀 `row` 和 `sheetData` 闭合错误。修复后完整宿主 **193/193**（库 169、集成 10+6+8）、格式与严格 Clippy 通过。用例覆盖文字、公式、布尔、清空后保存重开、原扩展字节、无地址单元格、局部前缀与默认命名空间、自闭合节点和列顺序。日志为 `verification/self-office/cell-xml-extended-red-semantic-Final.log` 与 `cell-xml-green-Final.log`。

四种 Android ABI 的实际 Rust 动态库、Debug APK、测试 APK 和 Lint 构建通过，用时 3 分 28 秒，Lint 为 0 错误、250 项现有警告。BRQ-AN00 / Android 12 的实际 APK JNI 回归 **12/12** 通过（1.076 秒，无跳过），新增两项验证前缀工作表真实命名空间，以及带元数据单元格的修改、撤销、重做、清空和每份输出重开。设备调试宿主原为 `disabled-user`，原地更新后保持该状态；没有卸载应用或改动正式安装包。日志为 `cell-xml-AndroidBuild.log`、`cell-xml-DeviceJni.log`，汇总见 `verification/self-office/cell-xml-verification.json`。生产 Office 界面和排版仍需接入自研引擎，这些数据用例不代表完整编辑窗口验收。

## 输入包由工作簿持有（2026-10-27）

打开工作簿时，将原始 ZIP 读入不可变的 `Arc<[u8]>`；解析与保存使用内存游标，不再根据打开时的文件路径重新读取压缩包。输出在这份原始包上应用当前工作表修改，保留对应的共享字符串、样式、关系与未知 ZIP 条目。当前保存路径仍由 `OfficeSessions` 管理，另存为与撤销保持各自的职责。

这修复了已实际复现的保存失败：另存为后删除原文件，继续编辑并保存会报找不到原文件。也避免原文件被替换时，保存把新文件的 ZIP 条目与当前缓存的旧工作表混在一起。包的压缩字节随打开的文档驻留内存，关闭且没有在途操作持有后释放；历史检查点不复制该包。

实施前核对 GitHub [calamine `Xlsx<RS>`](https://github.com/tafia/calamine/blob/master/src/xlsx/mod.rs)（MIT）持有 `ZipArchive<RS>` 的输入所有权，字节缓存沿用本工程 DOCX 的现有方案，没有新增依赖或原路径回退。

真实文件回归先取得删除原文件后保存失败的 RED，随后完整宿主 **189/189**（库 165、集成 10+6+8）、格式和严格 Clippy 通过。覆盖原文件删除、无效内容替换、另一有效工作簿替换，以及另存为后继续保存/撤销，核对共享字符串、样式、未修改工作表与未知 ZIP 条目。四种 Android ABI、Debug APK、测试 APK 和 Lint 通过（0 错误、250 项现有警告）。BRQ-AN00 / Android 12 实际 APK 的 JNI 回归 **10/10** 通过，用时 0.751 秒；新增用例验证删除/替换原文件后的保存、撤销和输出重开。

日志为 `verification/self-office/source-package-red-Final.log`、`source-package-green-Final.log`、`source-package-AndroidBuild.log` 和 `source-package-DeviceJni.log`，汇总见 `source-package-verification.json`。这些用例验证文件模型与 JNI，不代表生产编辑窗口已切换到自研引擎。

## 范围

本段位于 `project/androiddesktop-rust-core/src/office/spreadsheet.rs`，提供独立的 XLSX 文件模型。它复用现有 `zip`、`roxmltree`、`tempfile` 依赖，不调用 LibreOffice、WPS、`umya-spreadsheet`、`calamine` 或其它成品 Office 引擎。

当前实现覆盖：

- `Spreadsheet::create(path, sheet_name)` 新建真实 OOXML XLSX 压缩包：`[Content_Types].xml`、根关系、工作簿及关系、空工作表和默认样式；`persist_noclobber` 防止覆盖已有文件，新建完成立即返回可编辑模型。
- `xl/workbook.xml` 与 `xl/_rels/workbook.xml.rels` 的工作表名称、关系 ID 和目标 part 解析。
- 每个 worksheet 的 `sheetData`、单元格地址、文字、数值、布尔和公式。
- `sharedStrings.xml` 的普通字符串与 rich text 字符串。
- `styles.xml` 的 `cellXfs` 数量及单元格 `s` 样式索引。
- 文字、数值、布尔和公式的编辑，保存后重新打开。
- 同工作簿单元格引用、跨工作表引用、范围、括号、一元正负号及 `+ - * /` 优先级。
- `SUM`、`AVERAGE`、`MIN`、`MAX`、`COUNT` 的按需求值。
- 公式依赖递归求值、循环引用检测及明确公式错误。

## 公共 API

```rust
use androiddesktop_core::office::{CellValue, Spreadsheet};

// 不覆盖现有文件；表名支持中文和需转义的 XML 特殊字符。
let mut fresh = Spreadsheet::create("/documents/new.xlsx", "数据<&>猫")?;
fresh.set_text("数据<&>猫", "A1", "初始输入")?;
fresh.save_to("/documents/new.xlsx")?;

let mut book = Spreadsheet::open("/documents/example.xlsx")?;
book.set_text("数据", "A1", "修改 <&> 猫")?;
book.set_number("数据", "C1", 7.25)?;
book.set_boolean("数据", "D1", false)?;
book.set_formula("数据", "E1", "=SUM(C1:C2)")?;

let result = book.evaluate_cell("数据", "E1")?;
book.save_to("/documents/example-edited.xlsx")?;
```

主要入口：

| API | 契约 |
| --- | --- |
| `Spreadsheet::create(path, sheet_name)` | 创建单工作表的空白 XLSX 并立刻返回模型；已存在路径报 `Io(AlreadyExists)`，不覆盖。表名不得为空、超过 31 个 UTF-16 单元或含 Excel 保留字符，非法名报 `InvalidSheetName`。 |
| `Spreadsheet::open(path)` | 打开磁盘上的 XLSX ZIP 包，解析 workbook、关系、worksheet、共享字符串和样式。 |
| `sheets()` / `sheet(name)` | 按 workbook 顺序访问工作表；名称查找先精确匹配，再按 ASCII 大小写不敏感匹配。 |
| `Worksheet::cell("A1")` / `cells()` | 读取现有单元格；缺失单元格返回 `CellNotFound`。 |
| `Cell::value()` / `style_index()` | 返回 `CellValue` 和 `styles.xml` 的 `cellXfs` 索引。 |
| `set_text` / `set_number` / `set_boolean` / `set_formula` | 修改单元格并保留原样式索引。公式参数可带或不带前导 `=`。 |
| `evaluate_cell(sheet, "A1")` | 按依赖链计算目标单元格，返回 `ComputedValue`。 |
| `save_to(path)` | 同目录临时文件完成 ZIP 写入后提交；支持另存为和覆盖原文件。 |
| `style_count()` / `shared_strings()` | 暴露已解析的样式数量和共享字符串表。 |

`CellValue` 包含 `Blank`、`Text`、`Number`、`Boolean`、`Formula`。公式单元格保存公式文本，不把计算结果冒充为静态值。`ComputedValue` 包含 `Blank`、`Text`、`Number`、`Boolean`。

## 新建及保存契约

新建时先校验工作表名称，工作簿 `sheet` 与工作表关系使用同一个 `rId1`；`xl/styles.xml` 包含默认字体、填充、边框、`cellStyleXfs`、`cellXfs` 和 Normal 样式。空表的 `<sheetData/>` 本身不显示文字或伪造单元格；首次 `set_*` 可以插入行/单元格。创建过程将 ZIP 写入同目录临时文件并调用 `persist_noclobber`，不会静默覆盖已有文档。后续 `save_to(path)` 仍按原有 API 支持显式覆盖保存。

1. 修改先进入内存工作表模型，只有执行 `save_to` 才写盘。
2. 目标目录内的 `NamedTempFile` 接收完整 ZIP，`finish` 和 `sync_all` 后用 `persist` 提交。
3. 未修改的 worksheet、`sharedStrings.xml`、`styles.xml`、媒体、批注、关系、自定义 XML 及其它未知 ZIP 条目通过 `raw_copy_file` 原样复制压缩流和元数据。
4. 被修改的 worksheet 在原 XML 上更新目标单元格；保留该单元格的非类型属性、未知内容，以及工作表的 `<mergeCells>`、页面属性、扩展元素和未改单元格原字节。
5. 新单元格按列号插入已有行，并位于行扩展之前；缺失行按行号插入到下一个更大行号之前。生成节点遵循父级命名空间。
6. 新文字写成 worksheet 内的 `inlineStr`，不改动共享字符串表；原 `s` 样式索引随单元格写回。
7. 保存到当前路径时，先完成临时包，再关闭 ZIP 读取器并替换文件；原输入包由内存字节持有。

## 公式契约

支持：

- 本地引用 `A1`、绝对地址 `$A$1`、本地范围 `A1:B4`。
- 工作表引用 `Sheet1!A1`、`'North Wind'!A1` 和工作表范围 `Sheet1!A1:B4`。
- 数字常量、括号、一元 `+`/`-`、二元 `+ - * /`，乘法与除法优先于加减法。
- `SUM`、`AVERAGE`、`MIN`、`MAX`、`COUNT`，函数名大小写不敏感。
- 范围内文字、布尔和空白不参与 `SUM`、`AVERAGE`、`MIN`、`MAX`、`COUNT` 的数值集合。
- 公式引用公式时递归求值并缓存本次求值结果；活动依赖栈出现重复节点时返回 `CircularReference`。

明确错误：

- 未实现函数返回 `UnsupportedFunction`。
- 除零返回 `DivisionByZero`。
- 非法 A1 地址返回 `InvalidCellReference`。
- 语法错误返回 `InvalidFormula`。
- 循环引用返回 `CircularReference`。
- `AVERAGE`、`MIN`、`MAX` 无数值返回 `NoNumericValues`。
- 超出支持上限的范围返回 `RangeTooLarge`。
- 文本参与算术返回 `TypeError`。

## 当前限制

- 只处理 XLSX；XLS、XLSM、XLSB、ODS 不在本段范围。
- 公式仅实现上述五个函数和四则运算；日期函数、查找函数、文本函数、统计扩展、数组公式、动态数组、外部工作簿、命名范围和共享公式定义未实现。
- 日期和错误类型已进入读取与显示路径；日期序列及常用数字格式由现有格式化器处理，未实现 Excel 的全部格式码。
- 字体、字号、粗斜体、下划线、水平对齐、颜色、填充及六种常用数字格式可编辑；边框、条件格式和完整 Excel 样式语义尚未实现。
- 公式保存为 `<f>`，不写缓存 `<v>`；应用需要显示计算值时调用 `evaluate_cell`。
- 新单元格采用 `inlineStr`，不合并进共享字符串表。
- 合并区、筛选、冻结窗格、图表、透视表、批注和条件格式未建模，但未修改 XML 会原样保留。
- 文件会话、JSON/JNI 和生产表格窗口已接入自研模型；当前公式范围仍限于下文列出的运算符和五个函数，图表、打印及完整工作表结构操作继续开发。
- 不宣称达到 WPS 级电子表格能力。

## 开源来源与许可

实施前通过 GitHub 核对了两个 Rust 电子表格项目，并参考 OOXML [SpreadsheetML 文件包结构](https://learn.microsoft.com/en-us/office/open-xml/spreadsheet/structure-of-a-spreadsheetml-document) 检查新建时的 workbook → worksheet/styles 关系和 `[Content_Types].xml` 声明。借鉴 workbook、worksheet、shared strings、styles、relationships 和 writer 的分层方式，没有复制源码或链接其 crate：

| 上游 | 许可 | 借鉴范围 |
| --- | --- | --- |
| [MathNya/umya-spreadsheet](https://github.com/MathNya/umya-spreadsheet) | MIT | XLSX reader/writer 的 part、关系、worksheet、shared strings、styles 分层。 |
| [tafia/calamine](https://github.com/tafia/calamine) | MIT | XLSX 读取器的 worksheet/shared strings/styles/关系组织方式。 |

现有依赖：

| 依赖 | 许可 | 用途 |
| --- | --- | --- |
| [roxmltree](https://github.com/RazrFalcon/roxmltree) | MIT OR Apache-2.0 | 只读 XML 树与元素字节范围。 |
| [zip](https://github.com/zip-rs/zip2) | MIT | ZIP 读取、原始条目复制和写包。 |
| [flate2](https://github.com/rust-lang/flate2-rs) | MIT OR Apache-2.0 | Rust Deflate 后端。 |
| [tempfile](https://github.com/Stebalien/tempfile) | MIT OR Apache-2.0 | 同目录临时文件与提交。 |

## 验证

### 选区格式创作

`format_cells` 接收工作表 part ID、闭区间和样式补丁；支持字体、磅值字号、粗体、斜体、下划线、水平对齐、文字色、纯色填充及六种数字格式。数字格式映射为 `general` → `General`、`number` → `0.00`、`currency` → `$#,##0.00`、`percent` → `0.00%`、`date` → `yyyy-mm-dd`、`text` → `@`。一次范围操作形成一次历史记录；相同样式不增加修订，非法补丁或范围不修改工作簿。

写入时按现有样式合并补丁并复用或追加样式记录，保留其他 XF、字体、填充和工作簿部件；纯样式修改保留单元格原有公式缓存、共享字符串及扩展内容。缺少样式部件的工作簿保存时建立样式部件和相应的关系、内容类型声明。格式操作的结构参考 [ExcelJS 样式表写入](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/style/styles-xform.js) 和 [XF 写入](https://github.com/exceljs/exceljs/blob/master/lib/xlsx/xform/style/style-xform.js)（MIT）；XF 子节点顺序依据 [Open XML SDK SpreadsheetML schema](https://github.com/dotnet/Open-XML-SDK/blob/main/data/schemas/schemas_openxmlformats_org_spreadsheetml_2006_main.json)（MIT）。

2026-11-05 真实 ZIP 和 JSON 桥接测试覆盖混合样式、空白格、撤销重做、保存重开、六种数字格式、公式缓存、扩展节点及缺失样式部件的带前缀关系。Rust 1.97 `cargo fmt --all --check`、`cargo clippy --all-targets` 和完整 `cargo test` 均退出 0；完整测试为 **276/276**（库 252、集成 24）。Clippy 保留 7 项其他既有警告。本记录为 Rust 层证据，Android 实机交互验证另行记录。

真实 XLSX 夹具在测试运行时由 `ZipWriter` 生成，覆盖：

- workbook 关系、共享字符串 rich text、样式索引、文字/数值/布尔/公式单元格。
- 文字、数值、布尔、公式编辑，样式保留，另存为，覆盖原文件后重开。
- 未知 `customXml` 二进制条目和未修改 worksheet 的字节保留。
- 范围、优先级、依赖链、跨工作表引用和五个函数。
- 未支持函数、除零、非法引用、语法错误、循环引用和未知工作表。

测试命令：

```text
cargo test --lib office::spreadsheet -- --test-threads=2 --nocapture
```

首轮按 TDD 先写测试，得到 25 处符号缺失的 RED（退出码 101），实现后 4/4 通过。
旧 XLSX 首段完成时完整 `cargo test --locked` 为 119/119 通过（库测试 95、浏览器库集成测试 10、桌面文件项集成测试 6、dock 集成测试 8、文档测试 0）。新增空白 DOCX/ODT/XLSX 三项后，全量 **122/122 通过**（库测试 98、集成测试 24、文档测试 0），其中 XLSX 首次建立真实最小 ZIP 包、XML 特殊字符表名、公式编辑/计算、保存重开和目标路径防覆盖均经过实际断言。

证据：

- `verification/self-office/05-xlsx-red.log`
- `verification/self-office/06-xlsx-green.log`
- `verification/self-office/07-xlsx-clippy.log`
- `verification/self-office/08-xlsx-full-lib.log`
- `verification/self-office/11-xlsx-full-test.log`（原 119 项阶段）
- `verification/self-office/12-create-red.log`（新建接口 RED，缺 7 项符号）
- `verification/self-office/15-create-green-roundtrip.log`（3 项空白文件生成、结构、编辑往返验证）
- `verification/self-office/16-create-full-test.log`（完整 122 项通过）
- `verification/self-office/18-create-fmt-check.log`（格式检查，退出码 0）
- `verification/self-office/19-create-clippy.log`（Clippy 退出码 0；仅其他旧文件有 `chunks_exact` 建议，本次 Office 新增实现无警告）
