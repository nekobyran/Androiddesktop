---
name: neko-window-control
title: NEKO 窗口操作
description: 通过截图与坐标点击稳定操作 Android 桌面窗口。
---

# NEKO 窗口操作

1. `window_list` 获取窗口 id、标题、包名与聚焦状态。
2. 执行模式下用 `window_vision` 的 `locate` 操作获取目标窗口截图。传入 `window_id`，可用 `query` 匹配控件文字。核对原图与候选中心。
3. 用 `tap_batch` 提交 `taps` 数组。每项传入 `window_id`、原图像素 `x`、`y` 和原图 `width`、`height`。同窗按顺序操作，最多四窗并行。依赖上一步结果时先看回图，窗口变化后重新定位。
4. `window_focus`、`window_maximize`、`window_minimize`、`window_close` 控制窗口状态。

## 注意

- 不把整窗截图坐标交给使用内容区坐标的 `window_tap`。只需保存 PNG 时用 `window_screenshot`。
- 查看各窗口的 completed 和 error，避免重发已完成的操作。没有收到画面时可用 view_images 读取返回的临时附件。
- 截图与点击需要桌面窗口服务可用；失败时如实报告错误。
- 离线模式可执行上述确定性窗口操作；依赖自然语言推理的步骤需要在线模型。
