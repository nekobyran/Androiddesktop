# 薮猫桌面 1.3.4

## 三段式底栏和磁贴开始菜单

新配置进入桌面模式后，左侧是开始、启动台和设置，中间显示运行应用，右侧是返回桌面和系统托盘。点「开始」打开磁贴菜单。长按磁贴可固定、分组、换图，或切换小、中、宽、大四种尺寸。按住后移动可拖放排序。

升级保留原来的底栏选择。要切换布局，在设置中搜索「三段式底栏与磁贴开始菜单」。该操作会关闭 Dock，打开底栏和运行应用区。

底栏参考 [Command Center](https://github.com/ramensoftware/windows-11-taskbar-styling-guide/tree/main/Themes/Command%20Center)，磁贴网格参考 [Metrology Start Menu](https://github.com/ramensoftware/windhawk-mods/blob/main/mods/metrology-start-menu.wh.cpp)。Android 版使用 Material 主题和按屏幕密度换算的触摸尺寸。

## 外观

在「设置 → 外观 → 自有应用背景」中选择全部应用，或为终端、台前调度等单独设置背景和模糊半径。壁纸共用同一图库。未选图片时可以模糊下方桌面。弹窗只提供模糊开关，不单独铺图。系统弹窗的背后模糊需要设备支持。

## 台前调度

工作台由 Kotlin 和 Rust 实现，复用薮猫窗口服务。支持台前调度、多任务平铺、连排分屏、全景屏、PC 多窗口、无限屏和怀旧服。多选应用可以一次加入多个窗口。自由窗口拖动只更新当前窗口，松手后提交尺寸。

布局和动效参考 [PaperFly Stage v2.3.0](https://github.com/businiaoyo/paperfly-stage/releases/tag/v2.3.0)。原作者为 businiaoyo，授权文本随安装包分发。原 Java 工作台不参与打包。
