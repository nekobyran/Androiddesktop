# 自研 Office：选区文字格式

## 接口与范围

`OfficeDocument::apply_text_style`、`OfficeSessions::apply_text_style` 和 JSON/JNI 命令 `apply_text_style` 修改单个段落内的 UTF-16 选区。偏移与 `paragraph_text`、`paragraphs[].inlines` 使用相同坐标；不允许拆开代理对。空选区和没有改变有效格式的请求不产生编辑，插入点的待输入格式由后续编辑界面处理。

```json
{
  "action": "apply_text_style",
  "paragraph": 0,
  "start_utf16": 1,
  "end_utf16": 3,
  "style": {
    "bold": true,
    "italic": true,
    "underline": true,
    "strikeout": false,
    "fontSizePt": 14,
    "fontFamily": "Noto Sans",
    "colorRgb": 1193046
  }
}
```

对 `A😀B C` 使用此请求时，仅 emoji 获得新格式。`style` 中缺失或为 null 的字段保持现状，false 表示明确关闭对应效果；它不表示删除直接格式并恢复继承。字号以文档点值保存，不使用 Android DPI 或系统字号。DOCX 要求字号可表示为整数半磅，ODT 保存正有限点值；颜色使用 24 位 RGB。非法字段、字号、颜色、字体控制字符或选区在提交前报错。

## 原生文件写回

Word 的一个原生 `w:r` 可以含多个 `w:t`、Tab、换行和未知内容，因此写回按实际 run 分组，拆出普通与选中片段。未选中的文字保留格式；原 run 属性、未修改的 `rPr` 属性、注释及未知内容保留。新文字属性使用自己的命名空间声明，不依赖输入文件的 `w:` 绑定。空 `rPr` 可以展开，属性修改位于 `rPrChange` 之前。单、双删除线按各自的 toggle 链计算，查询返回通用 `strikeout` 和可选 `doubleStrikeout`。

ODT 仅在选中的文字或原生控制元素外增加 `text:span`，通过 `office:automatic-styles` 的文字样式声明属性。连续空格按选区拆分 `text:s` 的计数并保留原属性。字体引用使用已声明的 font-face，缺少时创建声明；相同字体和属性声明复用，反复开关粗体不会重复增加相同样式定义。原命名样式不被修改。

## 会话、撤销与线程

一次有效格式修改提交一个结构检查点，沿用现有保存点、revision、撤销/重做与历史软预算。失败和 no-op 不清空 redo。检查点保留原 XML、文字映射、待处理输入及计算格式，原 ZIP 和不可变样式表原文不进入历史副本。

ODT 自动样式和 font-face 来自当前正文 XML。结构提交与历史恢复会重新建立派生样式目录，避免撤销后继续编辑时使用已经移除的声明。普通同 run 输入继续使用原有文字差分路径。JNI 调用为同步操作，窗口接入时应由文档 worker 调用；Kotlin 不承担格式解析或文件写回。

2000 段文档的首轮 Debug JNI 采样发现格式操作 p50 为 340.545 ms、p95 为 350.423 ms。当前优化将选区处理的临时模型限制到目标段，结构检查点通过 `Arc` 共享只读的 run/inline 缓存，改字时只复制目标段的 run 缓存；no-op 在写时复制之前返回。不可变历史条目的字节记账在创建时计算一次，回收和 redo 清理不再反复遍历正文缓存。历史仍使用原来的内容软预算，共享内容可能按多个检查点重复计费，不是进程 RAM 上限。

2026-10-28 按用户指定改在 MuMu 2（Android 15、x86_64）运行优化版：同一 2000 段、4 次预热、30 次交替粗体命令，经同步 JSON/JNI 并保留历史，p50 为 20.758 ms、p95 为 25.280 ms、最大 27.262 ms。修复验证脚本的 raw 输出参数后重新运行，14/14 通过，p50 为 22.299 ms、p95 为 29.921 ms、最大 30.901 ms；四种 ABI 各保留 6 个 Office JNI 导出。首轮基线来自 BRQ-AN00（Android 12、arm64），两次使用不同硬件，不能据此计算优化比例。两次均为 Rust Debug 构建，计时覆盖数据操作；界面绘制、分页及 Release 性能另行验收。结构提交仍全量解析 XML、重建段落及创建检查点，操作耗时仍随文档规模增长。

## 验证与接入状态

桥测试首先取得 `unknown variant apply_text_style` 的真实 RED。文件回归覆盖原生 run 内的多文字节点、注释、Tab、空属性节点、计数空格、局部命名空间、字体/样式复用、Word 删除线继承，以及非法请求不改变历史。JNI 回归检查两种格式的选区、七个属性、no-op、撤销/重做和每份输出重开；结果记录在 `verification/self-office/text-style-verification.json`。

共享缓存优化另有“格式 → 替换 emoji → 撤销输入 → 撤销格式 → 重做格式 → 重做输入 → 保存重开”的 DOCX/ODT 业务回归，验证后续输入不会改变已有历史。最终宿主回归 200/200（库 176、集成 10+6+8）、格式与严格 Clippy 通过；四种 ABI、Debug APK、测试 APK 与 Lint 构建成功，Lint 为 0 错误、250 项已有警告。MuMu 2 的 JNI 回归 14/14 无跳过，原始日志为 `text-style-cow-EmulatorJni.log`。

生产编辑窗口仍使用现有引擎。自研布局、分页、选择画面、插入点格式和更多文档属性继续接入，这个数据接口不表示已完成 WPS 级生产界面或约 20 MB 安装包目标。

## 开源参考

实施前核对 [docx-rs RunProperty](https://github.com/bokuweb/docx-rs/blob/main/docx-core/src/documents/elements/run_property.rs)（MIT）的文字属性分层、半磅字号及复杂脚本配对属性。XML 源定位、UTF-16 边界和控制元素拆分复用本工程现有实现；没有引入成品 Office 引擎或新依赖。
