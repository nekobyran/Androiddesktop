---
name: neko-window-control
title: NEKO 窗口操作
description: 通过截图与坐标点击稳定操作 Android 桌面窗口。
---

# NEKO 窗口操作

1. `window_list` 获取窗口 id、标题、包名与聚焦状态。
2. `window_screenshot(window_id, path)` 截取目标窗口，path 为绝对路径或应用 home 相对路径。
3. 观察 PNG 后，用 `window_tap(window_id, x, y)` 点击窗口内坐标。
4. `window_focus`、`window_maximize`、`window_minimize`、`window_close` 控制窗口状态。

## 注意

- 坐标为窗口坐标系，不是屏幕坐标系。
- 每次点击后重新截图确认结果，避免盲目连点。
- 截图与点击需要桌面窗口服务可用；失败时如实报告错误。
- 离线模式可执行上述确定性窗口操作；依赖自然语言推理的步骤需要在线模型。
