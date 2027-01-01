# 顶栏组件、内置应用缩放与设置清理

在设置的「顶栏」页选布局和组件样式。全宽、三段、悬浮整栏和贴边框架都可配合组合胶囊、独立胶囊或无底色。工作区编号可切换工作区，点当前编号或长按可打开概览。运行应用默认开启，按应用和用户去重。点图标切换窗口，中键关闭时沿用应用自己的保存确认。空间不足先保留焦点图标，只有一个位置时点该图标可选择其余应用。

声音、麦克风、键盘布局、无线局域网、蓝牙及通知中心可分别设为悬停展开、仅图标、图标与文字或隐藏。状态区按实际宽度把放不下的入口收入更多菜单。电量开关会显示电量，旧配置保留。控制中心默认显示。应用启动器和性能入口默认关闭，可在原处打开。参见[原胶囊与消息中心](nyxuri-topbar.md#原胶囊消息中心和控制中心)。

## 实现依据与差异

参照 Nyxuri 的 [BarDefaults](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/services/bar/BarDefaults.js)、[组件默认值](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/services/bar/BarWidgetDefaults.js)、[任务栏](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/widgets/compositor/Taskbar.qml)和[悬停组件](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/common/BarHoverPill.qml)，使用 Android 原生视图实现。三段布局基准高度 36 dp，控件高 28 dp，系统图标 18 dp，运行应用图标 16 dp，任务间距 4 dp。新增功能图标取自 [Google Material Icons](https://github.com/google/material-design-icons/tree/master/src)，按 Apache 2.0 使用，源路径见各矢量文件。

Nyxuri 默认左侧为工作区和媒体，此处按用户要求加上运行应用。使用 Android 通知和本桌面的窗口列表，不能枚举系统中所有后台进程。电源按钮提供电量和系统省电设置，不执行 Linux 电源操作。框架贴合顶边，不接管整个屏幕的系统边框。

## 真机记录

BRQ-AN00 上独立 ARM64 包的 nyxuriBarVariants 和 hegimiSkinnedFirstFrame 两项通过。下列图像是直接绘制应用视图得到的记录。

- [三段](../../test/longterm/nyxuri-rail-TripleSection.png)、[全宽](../../test/longterm/nyxuri-rail-FullWidth.png)、[悬浮](../../test/longterm/nyxuri-rail-Floating.png)、[贴边](../../test/longterm/nyxuri-rail-Framed.png)和 [400 dp 窄屏模拟布局](../../test/longterm/nyxuri-rail-narrow.png)。启动设置和浏览器后可来回切换。中心按安全区域计算，运行图标与无线图标纵向中心相差不超过 1 像素。
- [浏览器外壳](../../test/longterm/nyxuri-rail-browser.png)按窗口实际宽度计算视口，工具栏无横向溢出。[尺寸记录](../../test/longterm/nyxuri-rail-profile.txt)显示密度约 2.001，目标为 2.0。网页正文保留独立缩放。
- [hegimi 冷启动采样](../../test/longterm/nyxuri-rail-hegimi.txt)记录了从隐藏到首次可见时的透明度、主题、壁纸、显示模式、密度、页面加载状态、启动标记及视口宽度。首次可见时已启用浅色主题、内置壁纸和桌面密度。未实测自选视频与图片解码失败路径。
- 设置清除纯介绍行及搜索锚点。特权通道提示并入选择框，保留设备状态、实时数据和配对码。应用缩放标准见 [INSTRUCTION.md](../../INSTRUCTION.md)。
