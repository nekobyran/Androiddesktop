# 自研文档表格与图片创作

## 编辑协议

沿用既有文档句柄、UTF-16 选区、单一后台所有者与保存握手。界面发出一次操作，Rust 提交一次历史记录并返回实际选区与结构变化；Kotlin 负责系统图片选择、URI 读取和平台图像元数据。

| 命令 | 参数与行为 |
| --- | --- |
| `insert_table` | `paragraph`、`rows`、`columns`；在锚点段落前插入可编辑表格。 |
| `append_table_row` | `paragraph`；在该段落最近的祖先表格末尾添加一行。 |
| `append_table_column` | `paragraph`；在最近的祖先表格末尾添加一列。 |
| `remove_table` | `paragraph`；删除最近的祖先表格，保持所在容器仍有合法可编辑段落。 |
| `insert_image` | `selection`、私有临时文件 `path`、`mime`、`width_pt`、`height_pt`；插入真实媒体部件与文档引用。 |
| `set_image_size` | `paragraph`、`offset_utf16`、`width_pt`、`height_pt`；修改所选图片的文档显示尺寸。 |

表格界面使用原生下拉选择行列数及当前表格操作。图片尺寸以磅显示，可锁定宽高比例。DOCX／ODT 使用相同的上层编辑接口，Rust 分别生成其原生 XML 与包内关系。

## 图片选择与输入

HTML 的 `pick-image` 请求与编辑命令共用串行队列、请求编号和输入屏障。成功后使用 Rust 返回的选区；有结构变化时查询结构树，其余只刷新受影响段落。

取消使用 `result` 加 `cancelled: true`，不修改文档历史或保存状态。输入屏障期间的键入在取消或无 DOM 改动的错误后继续提交到 Rust；已出现未提交 DOM 的错误沿原有可复制状态处理。切换文档后旧选择器回调失效，不能把旧图片插到新文档。

平台元数据读取与 URI 复制在既有 worker 上进行，导入完成后删除私有临时文件。支持的图片保留原始字节，缩小文档显示尺寸不重新编码原图。媒体部件名称、关系、保存快照与撤销历史由 Rust 持有。

## 验证状态

本轮宿主与集成回归 **240/240** 通过（216 lib、10 browser、6 desktop、8 dock），严格 Clippy 与 rustfmt 检查通过。13 个创作用例涵盖真实表格、合并信息、多图片关系、相邻图片、控制元素、命名空间前缀、边缘空格、几何尺寸及撤销后的媒体资源。最初六个原生业务用例在命令尚未实现时全部失败，原始记录为 `verification/self-office-authoring/red-authoring.log`；最终日志为 `full-suite.log`、`clippy.log`、`fmt-check.log`。

普通输入继续走局部文字编辑路径。2000 段中连续 400 次修改的宿主 Debug 测量为 5 ms、约 13 μs／键，记录为 `perf.log`。

专用 MuMu 2 上十五项 WebView／InputConnection 用例的最终记录均通过、无跳过。内容包含新建表格、单元格实际输入、增行列与删除／撤销、图片选择与尺寸、原始字节、保存重开、坏图与取消后缓冲输入、旧选择器回调、组合输入中切换文档、GIF／SVG 元数据、加载保护、长文结构和两模式实际 DPI。记录为 `runtime-20261030/office-final-records.json`。

首轮为 13/15：图片选区测试先设置 Range 再聚焦导致选区被重置，且没有等待工具栏按钮启用；窄窗口中只改变了 WebView 子视图大小，父容器的尺寸回调没有发送新的视口宽度。测试现先聚焦再选图并等待真实选区，平台层在 WebView 实际布局后更新视口。两个对话框的 320 CSS 像素边界断言随后通过。

第二轮为 14/15，72.321 秒。剩余失败来自表格流程误用了内含旧合并表的夹具，全局行数条件提前匹配旧表。该流程改为只有 `Intro` 的文档，原有插入 2×2、增行列、撤销、删除与保存重开断言全部保留；独立复测通过，2.871 秒。其余十四项没有改动。原始两轮失败均保留。

当前 APK 的 Dock／帧缓存与 bootstrap／模式／焦点批次 **22/22** 通过，无跳过，34.666 秒。正式 0.3.43 的公开核心入口与子页面保留检查 **2/2** 通过，无跳过，13.868 秒；窗口中实际 Shizuku 设置内容已目视确认。最终开发包的真实重新授权、冷核心和可见首帧检查 **1/1** 通过，4.583 秒。

自研面板没有正式入口，正式构建的 R8 输出也将其未使用的界面类裁剪。因此上述自研面板用例在开发包中运行；正式包的公开窗口和性能检查单独记录。

已发布的 0.3.42 基线在专用 MuMu 2 上重新进行了三次真实撤销授权、重新允许、冷核心启动与可见首帧检查，全部通过且无跳过，耗时 4.746、5.044、4.262 秒。对应核心均为 shell UID 2000，使用不同 PID 与 display 21／22／23；记录为 `verification/shizuku-timeout/authoring-baseline-cold-20261030-AndroidRuntime.json`。这组结果属于修改前基线。

## 开源依据

表格创作核对 [python-docx table XML](https://github.com/python-openxml/python-docx/blob/master/src/docx/oxml/table.py) 与 [picture XML](https://github.com/python-openxml/python-docx/blob/master/src/docx/oxml/shape.py)（MIT）的原生元素组织；ODT 参照 [odfpy](https://github.com/eea/odfpy) 的 ODF 表格与图片语义（Apache-2.0 或 GPL-2.0-or-later，仅阅读语义）。输入与 DOM 所有权沿用已记录的 [ProseMirror input.ts](https://github.com/ProseMirror/prosemirror-view/blob/master/src/input.ts)（MIT）依据。工程自行实现命令、包编辑与界面，没有引入这些项目的运行库。

当前自研面板仍未接入正式文件打开入口。完整自研 Office、完整排版与约 20 MB 安装包目标继续推进。

## 同轮窗口性能与画面检查

正式 0.3.43 完成两轮五窗口采样，均含三个外部应用。445 帧的 P50／P95／P99 为 7.55／32.83／58.10 ms；暖机后 446 帧为 9.70／36.34／51.76 ms。显示约 60 Hz，长帧仍存在；数值仅代表桌面宿主帧。

两轮窗口关闭后基线均保留；宿主 PSS 分别为 143,250 和 132,390 KiB，核心为 53,316 和 52,145 KiB。首次未满足核心进程前置条件的采样没有触碰窗口，失败记录单独保留。数据位于 `verification/self-office-authoring/release43-20261030/window-stress-1` 至 `window-stress-3`。

`runtime-20261030/dock-animation.mp4` 与帧图记录了开发包中同一绘制实现的最小化／恢复形变。已目视核对神奇效果的中间曲面与窗口内容；末尾的场景销毁／原显示配置恢复不属于窗口动画采样。正式包的真实嵌入内容另有 `release43-20261030/child-task-retained.png`。
