# 自研 Office 撤销与重做

## 实现约束

撤销和重做属于 Rust 会话，窗口/标签之间不共享历史。范围覆盖现有 DOCX/ODT 的 run 输入、UTF-16 范围替换、段落增删，以及 XLSX 单元格文字、数值、布尔、公式和清空。`OfficeSessions::undo/redo(id)` 在有操作时返回 true、到达边界时返回 false；未知或已关闭会话仍返回错误。JSON `execute` 支持 `{"action":"undo"}` 与 `{"action":"redo"}`，状态包含 `canUndo`、`canRedo`、`revision`、`dirty`、`path`。Android 沿用既有 JNI execute 入口，不另建历史副本；生产编辑界面的接通仍在后续工作中。

- 普通文字输入记录受影响 run 的改动片段；UTF-16 范围输入直接复用已经验证的字节区间，全 run 替换则在字符边界计算公共前后缀。会话通过私有记录入口取得一次编辑的结果，独立文件模型调用不分配历史。
- 跨 run 和段落结构操作沿用现有 XML 重建路径。检查点保存原始 XML、段落/run/inline 及计算格式缓存、待处理文本修改和 XML 修改标记，不复制不可变 ZIP 与样式表。只保存物化后的 XML 会使 Tab/换行重新解析后的 run 编号改变，无法安全重放更早的 run 编辑，因此恢复时使用精确缓存状态。
- 单元格历史保留值、样式、原来是否存在，以及该地址原有的修改标记。撤销到原单元格时，应恢复尚未修改的原 XML，而非丢弃未建模属性。
- 历史限制为 128 条及按保留内容估算的 8 MiB 软预算，统计 Undo 与 Redo 的内容；容器分配仍有额外开销。预算不足时移除最早条目，但保留最近一次操作，即使单项超过预算。一次新编辑清除重做分支；失败和无实际变化的操作保留该分支。
- 保存成功才移动保存点；保存失败不改变路径或保存点。撤销回保存点时 `dirty=false`，重做离开保存点时恢复 `dirty=true`。保存不清空历史，撤销/重做不撤销“另存为”的目标路径。
- 分支使用不会复用的内容状态编号。对外 revision 在编辑、撤销、重做后递增，不因恢复旧内容而倒退。

XLSX 当前以 `Spreadsheet.source` 路径为 ZIP 来源，保存可能覆盖该文件。恢复某个单元格原有的修改标记后，worksheet 仍须参与保存：即便地址修改集合为空，也必须输出缓存的原 worksheet XML，不能直接复制磁盘中较新版本的内容。这是对现有保存路径的约束。

## 开源参考

已通过 GitHub 查看 [evenorog/undo Record](https://github.com/evenorog/undo/blob/master/src/record.rs)（Apache-2.0）的线性命令历史、保存点与新编辑清除重做分支。当前设计沿用现有 XML/ZIP 与会话模型，不引入该库或整套文档快照依赖。

## 验证状态

已取得缺少撤销接口/状态字段的真实 RED；修正测试辅助代码后保留的 `undo-fixture-Red.log` 包含 21 项 E0599/E0609。JSON 桥又实际复现 `unknown variant undo`，见 `undo-bridge-Red.log`。实现后格式检查、严格 Clippy、完整宿主 **187/187**（库 163、集成 10+6+8）通过，见 `undo-bridge-final-Final.log`。

回归覆盖保存点与历史分支、失败和 no-op、Unicode 字符边界、Tab 物化前后结构撤销、跨窗口独立历史、128 条回收、128 KiB run 连续输入的增量保留、单项超过软预算、XLSX 覆盖原文件保存后撤销及单元格缺失/样式/原 XML 属性恢复。DOCX/ODT 的 JSON 样式回归同时检查撤销/重做后的段落格式、保存点和 revision。

首轮测试辅助调用错误、后续测试初值错误和 Windows 上 ZIP fixture 句柄未释放的失败日志分别保留；最终通过结果以上述最终日志为准。Android 四 ABI 动态库、Debug APK、测试 APK 与 Lint 构建通过（0 错误、250 项现有警告），见 `undo-AndroidBuild.log`。BRQ-AN00 / Android 12 实际 APK 的 JNI 回归 **9/9** 通过，用时 0.522 秒，覆盖文字/段落格式、结构 Undo/Redo、保存点、历史分支和 XLSX 覆盖保存后的恢复，见 `undo-DeviceJni.log`。

同一真机的 2000 段、100 次同 run 范围输入微基准为 p50 **0.180 ms**、p95 **0.329 ms**、max **0.376 ms**，见 `undo-Performance.json`。测量包含 JSON/JNI 与历史记录，不衡量完整文档布局、绘制或窗口帧率；不同阶段的测量不是受控对比。

生产 UI 的撤销按钮、IME/复合操作分组、完整文档排版与分页仍待实现。当前 XLSX 保存仍依赖打开时的 source 路径；另存为后移动或删除原文件的行为需继续完善。单元格编辑元数据的完整保留也尚未覆盖。完整自研 Office、WPS 级功能与约 20 MB 目标保持进行中。
