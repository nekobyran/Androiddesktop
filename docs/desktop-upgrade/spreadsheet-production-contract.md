# XLSX 生产编辑器接口合同

状态：G1 批量视口与 G2 输入、粘贴、清除已实现并通过 Rust 门禁；0.3.48 Android 生产入口正在验证。结构编辑与格式能力仍待实现。本合同保留完整 Office/WPS 目标，不代表 XLSX 编辑器已完成。
生产界面位于 `app/src/main/assets/office/spreadsheet-editor.html`，消息约定见 `spreadsheet-editor-bridge.md`。以下结构与格式接口继续作为后续实现合同。
标注：`implemented` 表示已实现；`proposed` 表示已定案、待实现。

## 0. 本纵切面覆盖

打开/保存 XLSX、稀疏格读写、有限公式求值、批量粘贴、sheet 增改名、格式属性入口。
完整目标的其余项（日期、错误值、完整样式、合并单元格、列宽/dimensions、跨文件引用、打印等）继续保留为后续工作，本文件不关闭这些目标。

## 1. 现有接口（implemented，已读源码确认）

query（bridge.rs:162-183）：

- `info` → 269-282 `{"id","format","dirty","path","canUndo","canRedo","revision"}`
- `sheets` → 576-578 `{"sheets":["Sheet1"]}`（仅名称数组）
- `cells {sheet,start,end}` → 579-594 `{"sheet","start","end","cells":[{"address","row","column","style","value"}]}`；仅已存稀疏格，`style` 为整数索引或 null，无 revision
- `evaluate {sheet,reference}` → 595-606 裸 `{"kind","value"}`；任一单格错误使整次 query 失败
- `paragraphs`/`paragraph_text`/`structure` 属 DOCX 语义，XLSX 不适用

action（35-122）：

- `set_cell {sheet,reference,value:InputCell}`（445-461），每格一次编辑，无文本自动类型分析
- `undo` / `redo` / `save` / `save_to {path}` / `snapshot_to {path}` / `mark_saved {revision}`
- `InputCell`（152-160）：`blank` / `text{value}` / `number{value}` / `boolean{value}` / `formula{value}`

模型（spreadsheet.rs）：

- 行 1_048_576、列 16_384、单范围 1_000_000 格（43-45）
- `CellValue` 仅 Blank/Text/Number/Boolean/Formula（229-236）
- `Worksheet` 仅 name/part_name/cells/original_xml/updated_cells/modified（277-285）；未保留 sheetId/rId/dimension/merges/cols
- `evaluate_cell` 每次重建 Evaluator 与空 cache（526-540）；函数仅 SUM/AVERAGE/MIN/MAX/COUNT（1437-1480）
- 保存只替换已改 worksheet part，其余 ZIP entry 原样复制（1653-1706）

## 2. query（已实现）

### 2.1 query:sheets

```json
{"sheets":[{"id":"xl/worksheets/sheet1.xml","name":"Sheet1","rowCount":1048576,
            "columnCount":16384,"usedRange":{"start":"A1","end":"C10"}}]}
```

- `id` 为稳定 OOXML worksheet part 路径；`usedRange` 无已存格时为 `null`
- 后续所有新 query/action 一律传稳定 `id`；名称到 part 的映射只在 Rust 内部，Kotlin 不建业务映射
- `usedRange` 由已存 cells 派生，不声称读取原 `dimension`
- 直接迁移 bridge.rs:1083-1115 唯一相关测试断言，不保留名称数组或旧字段别名

### 2.2 query:computed_cells

请求：`{"query":"computed_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"C10"}`

```json
{"revision":42,"sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"C10",
 "cells":[{"row":1,"column":1,"address":"A1","display":"1","editText":"=1+0",
   "style":{"fontFamily":"Calibri","fontSizePt":11,"bold":false,"italic":false,
            "underline":false,"align":"general","color":null,"fill":null,"numberFormat":"General"},
   "styleIndex":0,
   "error":null}]}
```

- 稀疏：缺失格不返回，客户端按空白渲染；禁止 dense 返回
- `editText`：公式保留前导 `=`；文本若会被识别为其他类型，则带前导单引号，确保再次编辑仍为文本
- `display` 遇错误给可显示错误码；错误只放该 cell 的 `error` 字段，不另设 `errors` 数组
- 一批一个 Evaluator 共享 cache；单格错误只置该格，不 fail 整 range，不逐格 JNI
- `style` 为 resolved style 对象（上列 9 字段）；`styleIndex` 仅作底层元数据附加
- 现状：完整样式与 numberFormat 解析**未实现**，实现前 `caps.resolveStyle=false`；不得用整数冒充样式对象，也不得声称已有生产样式显示
- 显示层将 `general` 转为合法的 Canvas 对齐值，不能把 Office 枚举直接赋给 `CanvasRenderingContext2D.textAlign`。

## 3. action 与后续规划

UI 请求包含 `{type,id,documentId,sessionId,revision,command:{action,...}}`；响应复制请求版本为 `requestRevision`，`revision` 为实际读取版本。失败响应使用 `error:{message}`。下表中的结构和格式动作仍待实现。

| action | payload | result |
|---|---|---|
| `set_cell_input` | `{sheet,reference,text}` | `{revision,address}` |
| `clear_cells` | `{sheet,start,end}` | `{revision,cleared}` |
| `paste_cells` | `{sheet,reference,text}` | `{revision,cellsWritten,start,end}` |
| `add_sheet` | `{name}` | `{revision,sheet}` |
| `rename_sheet` | `{sheet,name}` | `{revision,sheet}` |
| `format_cells` | `{sheet,start,end,style:{...}}` | `{revision,styled}` |
| query `clipboard_range` | `{sheet,start,end}` | `{revision,text}` (TSV) |

- `set_cell_input`：Rust 独占文本判定（数字/布尔/公式）；日期语义本阶段未实现，按文本存储且 `caps.date=false`
- `paste_cells`：Rust 解析 TSV，整批一次 history、一次 revision；禁止逐格 JNI 与整簿 clone
- `clear_cells` 单次编辑，无格式空白格从稀疏 map 移除，有格式空白格保留样式
- `clipboard_range` 是批量读取 query，不与 action 混用
- `format_cells`：前端发 style 属性对象，Rust 负责读取/合并样式并写 `xl/styles.xml`；当前**未实现**，不接受“只改既有 styleIndex”作为完整格式能力
- 结构编辑阶段的 `rename_sheet` 必须实现：内存 part 映射 + `xl/workbook.xml` name + 对现有已支持公式语法的跨表引用重写 + undo；复杂外部引用或未支持语法列为缺口，保留数据并明确报错，不得静默改写

## 4. revision 与消息关联

- 请求使用 `revision`，响应使用 `requestRevision` 原样关联；宿主过滤旧会话，页面过滤旧视口版本
- 读查询返回实际 snapshot revision；不新增与之冲突的 raw `stale_revision` 拒绝路径，迟到结果由 envelope 关联丢弃
- `mark_saved {revision}` 沿用 exact revision 语义：只有落盘 snapshot revision 仍等于当前 revision 才清 dirty；期间的新编辑必须保留 dirty，迟到保存不得丢失新修改

## 5. 保存与关闭（proposed，沿用原型协议）

- 本地同目录：`snapshot_to tmp` → 同目录 rename 原子替换 → 写入真正完成后 `mark_saved {revision}`
- SAF/content URI：复用现有安全另存/写入完成协议；无法可靠覆盖原 URI 时提供另存，不承诺任意 provider 支持原子 rename
- 只有写入确已完成才 mark_saved；失败或中断保持 dirty
- session 过期后忽略迟到响应，不回滚已保存文件
- native 关闭请求：无论当前 Rust dirty 与否，先发 JS close-request、flush 未提交 IME 草稿，等 close-ready 与提交 ack 后再判断 dirty/保存/关闭；未确认不得自动丢草稿
- 切 sheet 同样等待草稿提交完成再切换

## 6. 结构编辑与保存落点（proposed）

`add_sheet` 同步四处：`xl/workbook.xml`（sheets/sheet）、`xl/_rels/workbook.xml.rels`、`[Content_Types].xml`（Override）、新 `xl/worksheets/sheetN.xml`。

`rename_sheet` 同步 workbook.xml name、part 映射与受支持公式的跨表引用。

结构或公式变更后 `xl/calcChain.xml` 删除或标记全量重算，不得留过期链。

ZIP 写回：其余 entry 原样保留（未知 XML、styles.xml、merges、extLst），新增 part 追加；禁止复用 DOCX TextPackage，XLSX manifest 走 workbook 专用路径。

undo：结构操作需新增工作簿级历史；现有 history 为 Text/Cells，单格与批量单元格编辑共用差量记录。

## 7. caps 与剩余工作

`caps` 逐项反映实际动作：`open/save/setCell/computedCells/paste/addSheet/renameSheet/formatCells/undoRedo/resolveStyle`。

当前为 true：`computedCells/setCellInput/paste/clearCells/clipboardRange`。当前必须为 false：`addSheet/renameSheet/formatCells/resolveStyle/date/errorValue/merge/dimensions/columnWidth`，直到对应实现通过门禁。

完整目标继续保留的剩余工作：日期与错误值语义、完整样式与 numberFormat 显示、合并单元格编辑、列宽/dimensions、跨文件引用、更多公式函数。

UI 文案不得出现“WPS 已完成”。

## 8. 验收 fixtures

G1/G2 的 Rust 门禁已执行，0.3.48 全 Rust 267 项通过。Android 生产保存与关闭流程仍在验证；结构、重命名与格式编辑用例待对应实现后运行。

1. `query:sheets` 返回 `id/name/rowCount/columnCount/usedRange`，旧名称数组断言已迁移且无别名。
2. `computed_cells` 稀疏空白；同批共享缓存；A1 除零只置该格 `error` 且 B1 正常；公式 `editText` 含 `=`。
3. `computed_cells` `style` 为 9 字段对象 + `styleIndex` 附加；未解析时 `caps.resolveStyle=false`。
4. envelope 迟到结果按 `id/sessionId` 过滤，不出现额外 raw stale 拒绝路径。
5. `paste_cells` 2x2 TSV 一次 revision、一次 undo 回滚整批；数字/布尔/公式识别在 Rust。
6. `add_sheet` + save 重开 manifest/part 一致；undo 恢复。
7. `rename_sheet` 重写受支持跨表公式 + undo；复杂外部引用明确报错且数据保留。
8. `format_cells` 写 styles.xml 合并样式 + undo（本阶段未实现，标待做）。
9. 结构编辑保存后未知 ZIP entry、mergeCells、extLst 原样保留。
10. `mark_saved` 迟到 revision 不清新编辑的 dirty。
