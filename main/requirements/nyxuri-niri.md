# Androiddesktop 的窗口与工作区

在桌面模式中，打开「设置 → 个性化 → 窗口」可以选择 niri 滚动平铺或自由窗口。窗口菜单提供列宽、行高、移动、焦点和工作区操作。「设置 → 快捷键」可以修改默认组合键。

## 默认键位

下表采用 niri 键位。Meta 通常是键盘上的 Windows 键。Android 15 会截获 Meta 组合键。在桌面模式使用 niri 键位时，单独的 Meta 修饰键可以换成 Alt，Ctrl 和 Shift 保留。Alt 加反斜杠返回上次工作区。已经设置的 Alt 组合优先。

| 操作 | 快捷键 |
| --- | --- |
| 工作区概览 | Meta + 空格 |
| 切换工作区 | Meta + Page Up / Page Down 或数字 1–9 |
| 移动整列到工作区 | 在切换组合键中加 Ctrl |
| 返回上次工作区 | Meta + Tab |
| 切换焦点 | Meta + 方向键，或 H、J、K、L |
| 移动列或调整行顺序 | 在方向组合键中加 Ctrl |
| 聚焦首列、末列 | Meta + Home / End，加 Ctrl 移动列 |
| 当前列居中、可见列居中 | Meta + C、Meta + Ctrl + C |
| 最大化或还原列、窗口全屏 | Meta + F、Meta + Shift + F |
| 切换列宽、反向切换 | Meta + R、Meta + Shift + R |
| 切换行高、重置行高 | Meta + Ctrl + Shift + R、Meta + Ctrl + R |
| 减小、增大列宽 | Meta + 减号、等号，加 Shift 调整行高 |
| 合并窗口、移出本列 | Meta + 逗号、句号 |
| 向左、右合并或拆列 | Meta + 左、右方括号 |
| 列内标签模式 | Meta + W |
| 平铺与浮动互换 | Meta + V，加 Shift 切换焦点层 |
| 独立浮动终端 | Meta + 反引号 |

## 手势和鼠标

三指左右滑动切换列，上下滑动切换工作区。四指上滑打开概览，下滑收起。概览中可以长按拖动单个窗口到另一个工作区。末尾保留一个空工作区。

按住 Meta 滚动鼠标滚轮可切换工作区，按住 Shift 改为左右切列，再加 Ctrl 移动。左上角触发概览默认关闭，可在窗口设置中打开。

## 对照基准

参考 [Nyxuri 的设置窗口](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ControlCenterWindow.qml)、[导航行](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavRow.qml)、[快速设置](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/sidebars/quicksettings/QuickSliders.qml)、[niri 默认键位](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/resources/default-config.kdl)及[动画参数](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/animations.rs)。Android 版使用现有 Rust 布局核心和原生视图独立实现。

工作区管理范围为 Androiddesktop 托管的窗口。概览使用窗口预览或应用图标。系统任务、其他桌面、Wayland 合成器和 Linux 会话服务不受应用控制。
