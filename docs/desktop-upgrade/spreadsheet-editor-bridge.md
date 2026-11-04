# 表格视口与宿主桥接

生产视口位于 [`app/src/main/assets/office/spreadsheet-editor.html`](../../app/src/main/assets/office/spreadsheet-editor.html)，包含 Canvas 网格、选区、输入法编辑、工具栏、工作表标签和异步桥接。Android 宿主正在接入；界面运行结果以发布验证记录为准。

接口以 [生产编辑器合同](spreadsheet-production-contract.md) 和 Rust bridge 为准：所有新增请求的 `sheet` 使用稳定 worksheet part 路径，例如 `xl/worksheets/sheet1.xml`；工作表名称只用于显示。`set_cell_input` 的输入字段为 `text`，`paste_cells` 起点字段为 `reference`。

前端只保存视口缓存、选区、尚未提交的一个输入草稿、请求关联信息与绘制状态。工作簿、公式计算、类型推断、格式、历史、剪贴板表格解析、文件提交都由 Rust 负责。Kotlin 负责串行调度当前文档、WebView 生命周期、系统剪贴板、打开/保存选择器与显示配置。

## 已核对的现有接口

依据 0.3.48 候选源代码，核对以下文件：

- `app/src/main/java/io/github/androiddesktop/office/SelfOfficeDocument.kt`
- `app/src/main/java/io/github/androiddesktop/office/SelfOfficeEngine.kt`
- `app/src/main/java/io/github/androiddesktop/office/SelfOfficeWindowPanel.kt`
- `app/src/main/assets/office/self-editor.html`
- `project/androiddesktop-rust-core/src/office/bridge.rs`
- `project/androiddesktop-rust-core/src/office/spreadsheet.rs`
- `project/androiddesktop-rust-core/src/office/session.rs`

现有 `SelfOfficeDocument.query(JSONObject)` / `execute(JSONObject)` 都是 worker 上的阻塞入口。Rust `OfficeBridge` 对每份文档独立加锁；`OfficeSessions` 拥有 dirty、revision、undo/redo 与保存点。现有 WebView 使用 `SelfOfficeHost.postMessage(JSON)` 与 `SelfOfficeUi.receive(object)`。

| 现有 Rust 请求 | 当前返回/行为 | 此前端的用法 |
| --- | --- | --- |
| `{"query":"info"}` | `{id,format,dirty,path,canUndo,canRedo,revision}` | 原样用于响应 `info`，不向页面暴露本地 `path` |
| `{"query":"sheets"}` | `{"sheets":[{"id":"xl/worksheets/sheet1.xml","name":"Sheet1","rowCount":1048576,"columnCount":16384,"usedRange":null}]}` | 安装工作表列表；名称只用于显示，空工作表范围为 null |
| `{"query":"cells","sheet":"Sheet1","start":"A1","end":"D20"}` | `{sheet,start,end,cells:[{address,row,column,style,value}]}`，row/column 为 **1 起始**；value 为 tagged `kind/value`，style 为索引或 null | 可复用有界范围读取；尚不包含格式化文本、编辑文本、解析后的样式 |
| `{"query":"evaluate","sheet":"Sheet1","reference":"B2"}` | `{kind:"blank"}` 或 `{kind:"text"|"number"|"boolean",value:...}` | 复用计算实现；生产视口应增加批量接口，避免逐格 JNI 往返 |
| `{"action":"set_cell","sheet":"Sheet1","reference":"A1","value":{"kind":"number","value":42}}` | typed `blank/text/number/boolean/formula` 写入，并返回最新 info | 用作下述 Rust `set_cell_input` 的底层写入逻辑 |
| `{"action":"undo"}` / `{"action":"redo"}` | Rust 历史与 revision 更新 | 可直接复用 |
| `save` / `save_to` / `snapshot_to` / `mark_saved` | 保存、导出快照或确认某 revision 已保存 | Kotlin 沿用文件持久化流程；页面只发送 `save` / `save-as` 意图 |

`SelfOfficeEngine` 按窗口固定的 Text / Spreadsheet 类型分派渲染协议，共用文档句柄、串行 worker 和文件保存流程。表格不经过段落刷新路径，Kotlin 不解析单元格类型、公式或 TSV。

`computed_cells`、`set_cell_input`、`clipboard_range`、`paste_cells`、`clear_cells` 已在 Rust 实现；后三项及输入类型解析已有实际批量编辑门禁。`format_cells`、`add_sheet`、`rename_sheet` 尚未实现，能力开关保持关闭，界面隐藏对应操作。下文为完整接口规划，未实现项不代表当前产品能力。

## 连接与消息归属

前端载入后发送：

```json
{"type":"ready","editor":"spreadsheet","protocol":1}
```

宿主在 `ready` 之后、首份 `workbook` 之前可发送不带 `documentId/sessionId` 的初始化 `capabilities`，提供打开/新建能力。尚未安装工作簿时仅接受这种无归属消息；已安装工作簿时，同一个 `capabilities` 事件必须同时携带匹配当前文档的 `documentId` 和 `sessionId`。旧会话消息与加载后无归属的消息均被忽略。未注入宿主时页面显示“尚未打开工作簿”，按钮禁用，不创建示例工作簿。

```json
{"type":"capabilities","capabilities":{"open":true,"create":true}}
```

打开成功后，宿主发送一次完整安装消息。`documentId` 为当前文档的稳定字符串标识，`sessionId` 为本次打开的唯一字符串标识；重新打开同一文档也必须换 session。sheet id 在同一个 session 内重命名后保持不变。宿主不应在仍有输入草稿时直接换工作簿，应先走下述关闭协商。

```json
{
  "type":"workbook",
  "documentId":"document-17",
  "sessionId":"window-3-open-8",
  "title":"预算.xlsx",
  "info":{"id":17,"format":"xlsx","dirty":false,"canUndo":false,"canRedo":false,"revision":0},
  "activeSheetId":"xl/worksheets/sheet1.xml",
  "sheets":[
    {"id":"xl/worksheets/sheet1.xml","name":"预算","rowCount":1048576,"columnCount":16384,"usedRange":{"start":"A1","end":"D24"}}
  ],
  "capabilities":{
    "open":true,"create":true,"computedRange":true,"editCell":true,
    "save":true,"saveAs":true,"undo":true,"redo":true,
    "format":false,"copyRange":false,"clipboardWrite":false,"clipboardRead":false,
    "paste":false,"clearRange":false,"addSheet":false,"renameSheet":false
  }
}
```

以上 JSON 是协议说明，不是页面内置数据。`workbook.capabilities` 与会话内 `capabilities` 都是完整能力快照，只有宿主已实现并验证的能力才置 `true`，未列出的能力视为不可用。若继续允许打开/新建，必须在每次完整快照中显式包含 `open:true/create:true`；遗漏它们会禁用对应按钮，不继承启动或上一份快照。至少需要非空 sheets、有效 activeSheetId 和 `computedRange` 才能正常显示网格。`rowCount/columnCount` 表示可导航范围，`usedRange.end` 用于 End / Ctrl+End；空工作表的 usedRange 为 null，前端导航回退到 A1。前端不会根据数值内容扩展工作表或推导业务边界。

同一文档会话内刷新可编辑、保存、剪贴板等能力时，发送以下事件，其中 capabilities 必须为完整快照。页面只更新能力与控件，不重装工作簿、不改变 revision，也不清除当前选区或未提交草稿。若暂时取消 `editCell`，输入与确认编辑禁用，草稿保留；键盘/自动提交也不发写请求，用户仍可取消草稿，恢复能力后可继续编辑。

```json
{"type":"capabilities","documentId":"document-17","sessionId":"window-3-open-8",
 "capabilities":{"open":true,"create":true,"computedRange":true,"editCell":false,
 "save":false,"saveAs":false,"undo":true,"redo":true,"format":false,
 "copyRange":false,"clipboardWrite":false,"clipboardRead":false,"paste":false,
 "clearRange":false,"addSheet":false,"renameSheet":false}}
```

每个有响应的页面请求都携带以下关联字段。id 为页面生命周期内递增整数；revision 直接引用 Rust 版本，不由页面增加。

```json
{
  "type":"query",
  "id":21,
  "documentId":"document-17",
  "sessionId":"window-3-open-8",
  "revision":4,
  "query":{"query":"computed_cells","sheet":"xl/worksheets/sheet1.xml","start":"B10","end":"Q35"}
}
```

宿主必须回传相同 id/documentId/sessionId，`requestRevision` 原样回传请求 revision，`revision` 为响应所读版本：

```json
{
  "type":"result",
  "id":21,
  "documentId":"document-17",
  "sessionId":"window-3-open-8",
  "requestRevision":4,
  "revision":4,
  "result":{"cells":[]}
}
```

查询结果只在请求版本和当前版本完全一致时接受。视口同时最多有一个请求在执行，滚动期间仅记录最新所需范围，旧范围回复不会画到新范围；完成后请求最新范围。活动格与复制预取分别使用独立最新请求槽。重新打开时所有旧 Promise 解除等待，后续旧 session 响应被忽略。

宿主需在**同一份文档的串行 worker/锁**内执行命令并取得 info。查询返回实际 snapshot revision，`requestRevision` 原样关联请求；页面按会话和版本丢弃迟到结果，不新增 raw 查询的版本拒绝分支。单个命令、查询与保存必须最终返回成功、失败或取消，页面没有超时后自动重发写命令的路径。

```json
{
  "type":"result","id":22,"documentId":"document-17","sessionId":"window-3-open-8",
  "requestRevision":4,"revision":4,
  "error":{"code":"invalid_input","message":"请输入有效的公式。"}
}
```

错误文字为可展示给用户的说明，不携带路径、异常栈或文档正文。失败的输入草稿保留在编辑器内，可修正或取消。所有成功的 command/save/save-as 响应必须包含完整最新 `info`，成功命令可以另带 `sheets` 与 `activeSheetId`；页面不乐观修改工作簿，也不维护第二套撤销历史。

```json
{
  "type":"result","id":22,"documentId":"document-17","sessionId":"window-3-open-8",
  "requestRevision":4,"revision":5,
  "info":{"id":17,"format":"xlsx","dirty":true,"canUndo":true,"canRedo":false,"revision":5}
}
```

首次打开前可发送 `{type:"loading",message:"正在打开表格…"}` 或 `{type:"error",message:"无法打开此表格。"}`。宿主先以窗口 generation 过滤已过期的打开结果；这类未绑定 session 的生命周期消息不能替代带 id 的请求响应。

## 数据接口与后续规划

### 批量视口查询与样式解析

`query:computed_cells` 接收现有 `cells` 同形的 sheet/start/end，返回闭区间内的稀疏 cells。空白且无格式的格可省略，省略的格在该已完成范围内视为空白。所有字符串均通过 Canvas/input/textContent 渲染，不解释为 HTML。

```json
{
  "cells":[
    {
      "row":12,"column":2,"address":"B12",
      "display":"2,400.00",
      "editText":"=SUM(B2:B11)",
      "style":{
        "fontFamily":"Noto Sans CJK SC","fontSizePt":11,
        "bold":false,"italic":false,"underline":false,
        "align":"right","color":"#211e27","fill":"#ffffff","numberFormat":"number"
      }
    }
  ]
}
```

Rust 批量读取、计算并格式化 `display`，`editText` 是重新编辑时的规范输入文本（公式包括开头的 `=`）。计算失败应作为该格可展示的错误值返回，而不是让一个错误公式使整屏查询失败。`style` 必须给出已解析的颜色/填充配对；不要把仅有填充的导入样式交给深色 UI 猜测文字颜色。宿主可以限制字体集合；本文件不加载远程字体。

前端每次只保留一个视口范围，加上下各 3 行、左右各 2 列预取，以及最多一个活动格。Canvas 仅绘制实际可见格。一次范围请求应在 Rust 内共享计算缓存；不要由 Kotlin 对每一个格逐次 JNI 调用 evaluate。

### 原始输入提交

```json
{"type":"command","id":22,"documentId":"document-17","sessionId":"window-3-open-8","revision":4,
 "command":{"action":"set_cell_input","sheet":"xl/worksheets/sheet1.xml","reference":"B12","text":"=SUM(B2:B11)"}}
```

Rust 负责空值、数字、日期、布尔、文本前缀与公式的解释，再复用 typed `set_cell`。JS 不解析公式、数值区域设置或日期。一次成功提交应形成一次 Rust 历史项；IME composition 期间不提交，结束后只执行一次用户要求的确认/导航/保存。编辑中不自动发送每个 input 事件。

### 范围格式、清空与粘贴

```json
{"action":"format_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"D8","style":{"bold":true}}
```

style patch 可包含 `fontFamily`、`fontSizePt`、`bold`、`italic`、`underline`、`align:left|center|right`、`color`、`fill`、`numberFormat:general|number|currency|percent|date|text`。宿主负责区域多值状态、格式约束和实际 XLSX 样式表；当前工具栏显示活动格样式，范围格式操作应用到整个选区。

```json
{"action":"clear_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"D8"}
{"action":"paste_cells","sheet":"xl/worksheets/sheet1.xml","reference":"A1","text":"项目\t金额\n设备\t12000"}
{"query":"clipboard_range","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"D8"}
```

`clear_cells` 只清内容。`paste_cells` 由 Rust 解析行列分隔、引号与公式并原子提交，不能让 Kotlin/JS 逐格写入导致一次粘贴形成大量历史项。`clipboard_range` 返回 `{text:string}`，Rust 决定导出的规范文本；页面不把 Canvas 缓存拼成工作簿内容。

原生 copy/cut/paste 事件接入：页面为至多 10,000 格的选区预取复制文本，copy 事件同步写入 `event.clipboardData`；cut 成功写入剪贴板后才发清空意图；paste 事件原样转发文本。更大的选区提示使用工具栏复制，避免在每次移动选区时读取整张表。

工具栏使用宿主系统剪贴板接口：

```json
{"type":"clipboard-write","id":30,"documentId":"document-17","sessionId":"window-3-open-8","revision":5,
 "range":{"sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"D8"}}
{"type":"clipboard-read","id":31,"documentId":"document-17","sessionId":"window-3-open-8","revision":5}
```

write 的成功响应 `result:{}`；read 的成功响应 `result:{text:string}`。这比现有文字编辑器的 `clipboard-write` 直接带 text 多了范围导出处理，宿主需按 `editor` 路由。粘贴读取期间若 session/工作表/选区已改变，则丢弃读取结果。宿主对实际导出数据大小作明确限制并返回用户可读错误；不静默截断。

### 工作表管理与元数据

```json
{"action":"add_sheet","name":"明细"}
{"action":"rename_sheet","sheet":"xl/worksheets/sheet1.xml","name":"年度预算"}
```

宿主验证名称、唯一性和数量限制；新增/重命名必须更新 OOXML 工作簿关系、公式引用与 Rust 历史，成功响应携带完整 `sheets`。新增可通过 `activeSheetId` 切到新表，重命名保留 sheet id。页面没有本地先改标签再等待保存的路径。

加载与结构命令之后需要生成 sheets 元数据，包括稳定 id、名称、可导航行列数、已用范围。当前现有 `sheets` 只返回名称，需扩展 Rust 查询或增加 `workbook_metadata` 查询，由宿主组装上述安装消息。工作表切换是页面视图动作，不产生文档编辑历史。

## 保存、退出与显示配置

保存按钮仅发送带关联字段的 `type:save` 或 `type:save-as`。Kotlin 完成外部目标写入，并调用 Rust `mark_saved` 确认对应 revision 后，才返回 `info.dirty=false`。用户取消选择器时返回原 info，可附 `cancelled:true`；不能以工作副本快照成功代替目标文件保存成功。页面显示“正在保存”“未保存”“无未保存更改”，不自行宣布保存成功。

宿主退出前发送：

```json
{"type":"close-request","id":"close-9","documentId":"document-17","sessionId":"window-3-open-8"}
```

页面在 composition 结束后尝试提交草稿，回传 `{type:"close-ready",id,documentId,sessionId,revision,uncommitted:boolean}`。若输入失败或命令仍在执行，uncommitted 为 true；宿主保持窗口并处理未提交状态，再使用 Rust dirty 判断是否需保存。宿主不能把页面失焦当成已提交，也不能在 WebView 销毁后等待 compositionend。

显示配置保留现有文字编辑器的 `scale` 字段：

```json
{"type":"scale","widthPx":1280,"density":1.5,"fontScale":1.0,"desktop":true}
```

- `desktop:true` 使用 36 CSS px 工具控件、约 28 px 行高与 13 px 网格字体；false 使用 48 px 控件、约 36 px 行高与 14 px 字体。fontScale 来自宿主字体设置。
- widthPx/density 只调整 WebView viewport；窗口小幅变化不改变字体、密度档位或网格比例。
- Canvas backing size = CSS size × 实际 DPR，绘制与命中测试都使用 CSS 坐标。
- 320 CSS px 下保留打开、保存、定位、公式确认与工作表导航；工具栏横向滚动，所有格式/剪贴板/另存为操作可达。
- 窗口高度不足时 `.app` 允许外层纵向滚动，顶部操作、公式栏与底部工作表栏可依次触达；网格最小高度覆盖列标题、一整行和滚动条空间。窗口变矮不缩小字体或触摸控件。
- 选择与编辑框不使用位置动画；只对按钮底色应用短过渡，并支持 prefers-reduced-motion。

## 视口边界与整合验收

本版本采用固定行高/列宽。合并单元格、冻结业务行列、隐藏行列、变宽变高、边框/折行、筛选、排序、图表与打印不在本次前端范围；固定的是行号与列标。导入引擎必须把不支持的工作簿布局能力明确反馈给宿主，不能声称完整 Excel/WPS 格式保真。

滚动 spacer 每轴最多 8,000,000 CSS px，通过逻辑坐标映射覆盖 XLSX 1,048,576 行 × 16,384 列，避免浏览器最大元素尺寸截断末行。绘制由单个 requestAnimationFrame 合并，指针拖动只算命中行列和边缘滚动，不逐格测量 DOM。当前全表 DOM 数量与工作簿行列数无关。

整合时仍需完成：真实 XLSX 打开/保存闭环；所有新增 Rust 命令及原子历史测试；真实 Android 中文 IME、触摸滚动和系统剪贴板；多窗口快切/关闭/后台生命周期；复杂公式、样式和布局的导入边界。当前页面内存中的模拟宿主测试不能替代这些验收。

## 开源参考与许可

实现前查阅了公开 GitHub 的 [x-spreadsheet](https://github.com/myliang/x-spreadsheet)、其 [Canvas 视口绘制代码](https://github.com/myliang/x-spreadsheet/blob/master/src/component/table.js) 与 [MIT License](https://github.com/myliang/x-spreadsheet/blob/master/LICENSE)。本文件采用“只绘制可见区域、固定表头、独立输入层”的分层思路，代码独立实现；没有引入该编辑器、公式引擎、包管理依赖或外部运行库，也未复制 GPL 代码。主代理整合时可将以上来源与许可并入项目 README。

## 本阶段验证记录

- Node.js `--check` 通过嵌入脚本语法检查；文件为 UTF-8，单页无外部依赖。
- 自有 browser-act 无界面会话中的内存模拟宿主验证：无宿主按钮禁用；方向键/Shift 范围导航；编辑提交原始文本；composition 中 0 次提交、结束后 1 次提交；视口同时仅 1 个在途请求；旧视口和旧 session 回复不覆盖当前数据。
- 能力作用域用例通过：首份工作簿前接受无归属初始化消息；A→B 后旧 A 与无归属 capabilities 不改变 B；匹配 B 的完整快照可刷新可编辑/保存/剪贴板控件，并保持 C3:D4 选区、未提交草稿和 revision 7。撤销 editCell 时确认与键盘提交停止写请求，恢复后草稿可继续编辑。完整快照省略 open/create 时不继承先前能力。此前的旧 session 测试仅覆盖 result，此项专门覆盖 capabilities。
- 失败提交保留草稿、Escape 取消、保存消息与宿主 dirty 确认、格式请求、工具栏粘贴、工作表新增/重命名、close-ready 均通过模拟宿主检查，未捕获 JavaScript error/unhandledrejection。CDP 实际鼠标按下/拖动/抬起选择 A1:B3 通过。
- 320 × 720 CSS px 触摸密度检查：页面无横向溢出，工具栏可水平滚动，主要触摸控件高 48 px。实际 Android 软键盘和无障碍服务尚未验证。
- 320 × 240 CSS px 短窗口验证通过：默认/200% 字体分别保持 14/28 px，外层内容高 370/443 px，可纵向滚动；网格区域高 96/128 px，网格可用高 45/59 px，分别容纳 36/54 px 的完整数据行。打开、保存、定位、公式输入/确认、新增表、工作表标签与重命名均可滚动至完整可见且命中正确元素；200% 字体下实际点击网格再按方向键成功移至 A2。
- 同样两档字体在 320 × 720 CSS px 下外层 `scrollHeight=clientHeight=720`，没有额外纵向滚动；网格高 446/405 px，所有上述控件可见且命中，页面无横向溢出。此短窗口修复只增加外层滚动与网格最小高度，不改变字号。
- 1,048,576 × 16,384 的范围可定位到 XFD1048576；DOM 数量保持 130，滚动高度限制为 8,000,000 px，请求仅含末尾可见范围与有限预取。
- 同一 320 × 446 CSS px 网格从 DPR 1 切到 DPR 2，Canvas backing 从 320 × 446 更新到 640 × 892；窗口宽度改为 340 后 backing 为 680 × 892，UI 字体保持 14 px。验证覆盖仅改变 DPR、尺寸不变的情形。
- 未启动任何工程构建，未修改 Kotlin/Rust/Android assets 输入，未访问真实工作簿。此记录只证明独立前端范围。
