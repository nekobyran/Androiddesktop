# 自研 Office 核心：DOCX / ODT 文件模型首段

## 当前实现（2026-10-24）

Androiddesktop 的 Office 目标是由轻量 Rust 核心处理文档、排版与导出，Android 层负责输入、窗口和系统文件。目标正式 APK 约 20 MB。0.3.36 ARM64 APK 为 211.24 MiB，其中 LibreOffice 原生库约 195.32 MiB、资源约 6.88 MiB。该版本仍内置 LibreOffice；自研核心的接入和替换尚未完成。

后续已补齐 [XLSX 文件模型、单元格编辑和基础公式计算](../self-office/xlsx.md)，合并后的宿主 Rust 测试为 119/119 通过，严格 Clippy 无警告，记录见 `verification/self-office/11-xlsx-full-test.log`、`07-xlsx-clippy.log`。下文的 112 项是 DOCX/ODT 首段完成时的历史结果。

本段位于 `project/androiddesktop-rust-core/src/office/`，提供 DOCX 和 ODT 的可编辑结构化文档模型与持久化文件输出。它已从现有 Rust crate 的 `pub mod office` 导出，可被未来 JNI 适配器调用；本段不修改现有 `NativeOfficeEngine` 和 `OfficeWindowPanel`。当前 Kotlin `Session` 的 `org.libreoffice.kit.Document`、瓦片绘制和 UNO 命令仍属于旧引擎契约。

### 已实现的文件垂直路径

1. `OfficeDocument::open(path)` 从磁盘打开 DOCX/ODT ZIP 包，分别读取 `word/document.xml`、`content.xml`。
2. 模型按原有文档顺序保留段落、表格单元格中的段落及可编辑文本段。DOCX 暴露段落 `w:pPr` 和文本所在 `w:rPr` 原始属性片段；ODT 暴露 `text:p`、`text:h` 及文本 `text:span` 样式名。
3. `replace_run_text(paragraph, run, text)` 编辑指定文本段。XML 实体按 XML 规则转义；DOCX 的首尾空格按需设置 `xml:space="preserve"`。
4. `snapshot()` 冻结当前编辑版；之后继续编辑原模型不影响已冻结快照。`OfficeSnapshot::write_to(path)` 和 `OfficeDocument::save_to(path)` 将完整 DOCX/ODT 文件写入同目录临时文件后提交。
5. 保存仅改变选中的正文 XML 文本字节区间。段落属性、run 属性、表格 XML、未知元素、批注/关系/图片等未修改包条目使用 ZIP 原始压缩流复制，不展开再序列化。源文件在另存为时保持原样。

### 程序接口示例

```rust
use androiddesktop_core::office::OfficeDocument;

let mut document = OfficeDocument::open("/documents/example.docx")?;
let before_more_edits = {
    document.replace_run_text(0, 0, "修订 <&> 猫")?;
    document.snapshot()
};
document.replace_run_text(0, 0, "后续版本")?;

before_more_edits.write_to("/documents/first.docx")?;
document.save_to("/documents/latest.docx")?;
```

文档格式目前由文件扩展名识别，两个 API 都输出可由标准 ZIP/OOXML/ODF 读取器重新打开的文件，而非 JSON 或纯文本。每个 run 对应一个底层 XML 文本节点；原有样式和非文本节点在写回时完整保留。

## 开源来源、策略与许可

实施前通过 GitHub 检索了 Rust DOCX/ODF/ZIP/XML 项目。选择保留原始 XML 字节范围并做局部替换，是为了完整保留尚未建模的办公对象和未知包条目。依赖只承担 ZIP/XML 基础设施，不引入成品 Office 引擎。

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

所有 `cargo test`、`cargo clippy` 等工程构建均需经 `D:\vibecoding\project\codex-desktop-keeper\command\Invoke-LowMemoryBuild.ps1` 的共享内存队列启动。

## 面向约 20 MB APK 与 WPS 级能力的后续工程

| 层次 | 必须补齐的生产功能 |
| --- | --- |
| 文档对象模型 | DOCX/ODT 段落插入删除、富文本选择、表格编辑、编号样式、页眉页脚、图文定位、嵌入对象、链接、批注、追踪修订、加密及格式保真对照语料。 |
| 电子表格 | XLSX/ODS 单元格、公式语义、重算依赖图、筛选排序、合并/冻结、格式、图表和大型表格性能。 |
| 演示文稿 | PPTX/ODP 幻灯片/母版、对象布局、动画、字体、批注、导出及交互编辑。 |
| PDF | 原生查看与文本/图形对象编辑、搜索选择、字体嵌入、页面合并拆分、重排输出和 PDF/PDF-A 兼容验证。 |
| 排版渲染 | Unicode 双向排版、复杂文字塑形、字体替换、段落换行、分页、表格版面、打印/导出与像素级回归。 |
| Android 集成 | Rust/JNI session、线程调度、编辑选择光标、触摸键盘、瓦片渲染、撤销/重做、ContentResolver 原子保存、打印快照和原有工具栏操作对应的新 API。 |
| 交付门禁 | 跨 Android ABI 构建、真实文档语料往返、内存/CPU/启动耗时、正式 APK 实际体积测量，验收通过后才移除 LibreOffice 库与资源。 |

### 首段的实际限制

当前 DOCX/ODT 编辑粒度为原本存在的 XML 文本节点。它保留 `w:tab`、`text:s`、断行、图形、表格等未修改结构，但尚未把这些对象表示为可编辑实体；不能插入新段落或新 run。XML 主文档需为 UTF-8；加密包和受密码保护文档尚未实现。数字签名在修改被签名内容后不再有效。文档排版、打印、PDF 转换、PPTX 等尚无自研执行路径，XLSX 文件模型也尚未接入 Android 编辑界面，因此不能作为 WPS 级生产编辑器替代现有 APK。
