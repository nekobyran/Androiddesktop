# Androiddesktop 的窗口与工作区

在桌面模式中，打开「设置 → niri 窗口管理」可以选择 niri 滚动平铺或自由窗口。窗口菜单提供列宽、行高、移动、焦点和工作区操作。「设置 → 快捷键」可以修改默认组合键。

## 命名与重排

在桌面模式打开「设置 → niri 窗口管理 → 管理工作区」。点击名称或铅笔可编辑，点击箭头调整顺序。给末尾的空工作区命名后，桌面会保留它并在下方补一个新的空工作区。清空名称并保存即可取消保留。名称去除首尾空白，英文字母不区分大小写。

打开概览也能直接管理。点击编号命名，长按编号拖到另一行调整顺序。长按窗口缩略图仍只移动该窗口。键盘聚焦工作区或窗口后，按 F2 修改工作区名称，按 Ctrl + Shift + ↑ 或 ↓ 移动整个工作区。

数字快捷键按屏幕上的位置切换。窗口分组、焦点记录和滚动位置绑定工作区本身，重排不改变它们的归属。桌面重新启动后只恢复命名工作区及其相对顺序，不恢复已退出的应用进程。没命名的空工作区在离开后自动回收，末尾始终保留一个空工作区。

工作区顺序和清理规则参照 [niri 的工作区移动逻辑](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs#L1266-L1366) 和 [命名逻辑](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/mod.rs#L4690-L4751)。设置对话框和跨启动保留是 Android 端提供的操作方式。

### 验收范围

Rust 的 4 个用例覆盖顺序、移动边界、空区清理和历史目标。Android 集成用例验证重名拒绝、命名空区、数字键目标、移动后焦点、清名回收和重新读取。模拟器中先创建 Work 和 Read，拖动编号后 Work 保持活动。设置页上移和概览中 Ctrl + Shift + ↓ 均能调整顺序，F2 打开焦点工作区的命名框。更新到 0.2.2 调试包并重新启动后，顺序为 Read、Work、空工作区。模拟器仅验证单显示器。

## 设置与搜索

- 左栏从搜索框开始，按账户与主题、桌面组件、窗口管理、连接、设备、系统和关于分组。在窄窗口中，先点分类，再用返回按钮回到列表。
- 在「账户」点封面可选图片、纯色或跟随桌面壁纸。点击头像或用户名可单独更改。网络按钮打开网络设置。
- 在「主题」点浅色、深色预览选择模式。打开「跟随系统」后由系统控制明暗。壁纸来源与轮换在「壁纸」页面。
- 已改动的设置旁如果显示还原图标，点按只还原这一项。全部重置入口在「关于」底部。
- 在「语言与地区」选择时钟跟随系统、12 小时制或 24 小时制。语言入口打开 Android 系统设置。
- 在启动器输入设置分类、窗口名或操作名来搜索。输入 `/wallpaper` 可直接进入壁纸设置，`/find-settings` 查看设置分类。

## 默认键位

下表采用 niri 键位。Meta 通常是键盘上的 Windows 键。Android 15 会截获 Meta 组合键。在桌面模式使用 niri 键位时，单独的 Meta 修饰键可以换成 Alt，Ctrl 和 Shift 保留。Alt 加反斜杠返回上次工作区。已经设置的 Alt 组合优先。

| 操作 | 快捷键 |
| --- | --- |
| 工作区概览 | Meta + 空格 |
| 快捷键映射 | Meta + Shift + / |
| 切换工作区 | Meta + Page Up / Page Down 或数字 1–9 |
| 移动整列到工作区 | 在切换组合键中加 Ctrl |
| 返回上次工作区 | Meta + Tab |
| 切换焦点 | Meta + 方向键，或 H、J、K、L |
| 移动列或调整行顺序 | 在方向组合键中加 Ctrl |
| 聚焦首列、末列 | Meta + Home / End，加 Ctrl 移动列 |
| 当前列居中、可见列居中 | Meta + C、Meta + Ctrl + C |
| 最大化或还原列、窗口全屏 | Meta + F、Meta + Shift + F |
| 将当前列扩展到可用宽度 | Meta + Ctrl + F |
| 将单个窗口铺到工作区边缘或还原 | Meta + M |
| 切换列宽、反向切换 | Meta + R、Meta + Shift + R |
| 切换行高、重置行高 | Meta + Ctrl + Shift + R、Meta + Ctrl + R |
| 减小、增大列宽 | Meta + 减号、等号，加 Shift 调整行高 |
| 合并窗口、移出本列 | Meta + 逗号、句号 |
| 向左、右合并或拆列 | Meta + 左、右方括号 |
| 列内标签模式 | Meta + W |
| 平铺与浮动互换 | Meta + V，加 Shift 切换焦点层 |
| 独立浮动终端 | Meta + 反引号 |

## 手势和鼠标

三指左右滑动切换列，上下滑动切换工作区。四指上滑打开概览，下滑收起。概览中可以长按拖动单个窗口到另一个工作区。方向键选择窗口或工作区，回车确认，按 Ctrl 或 Shift 加上下键可移动窗口。末尾保留一个空工作区。

按住 Meta 滚动鼠标滚轮可切换工作区，按住 Shift 改为左右切列，再加 Ctrl 移动。左上角触发概览默认关闭，可在窗口设置中打开。

## 对照基准

参考 [Nyxuri 的设置窗口](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ControlCenterWindow.qml)、[导航行](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavRow.qml)、[快速设置](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/sidebars/quicksettings/QuickSliders.qml)、[niri 默认键位](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/resources/default-config.kdl)及[动画参数](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/animations.rs)。Android 版使用现有 Rust 布局核心和原生视图独立实现。

工作区管理范围为 Androiddesktop 托管的窗口。概览使用窗口预览或应用图标。系统任务、其他桌面、Wayland 合成器和 Linux 会话服务不受应用控制。

## 界面与动画核对标准

尺寸以 Nyxuri 的逻辑像素为基准，Android 布局用 dp，排版用 sp。比较屏幕像素时，应先固定字体缩放、系统密度、窗口尺寸、语言、壁纸和明暗模式。下表是验收基准，不代表所有条目均已实测。

| 部位 | 参考值与可观察行为 |
| --- | --- |
| 设置窗口 | 浮窗高度为屏幕高度的 70%，最低 500，首选宽高比 16∶9，最低宽 800。平铺时由工作区决定实际尺寸 |
| 导航区 | 内容宽度为窗口宽度的四分之一，最大 480，四周留白 16。搜索框位于左上方，首项为账户 |
| 分类项 | 标题 14，说明 11，图文相距 12，行间距 4，换组另加 12。组首尾圆角 28，组内 4，选中 32，按下 12 |
| 账户 | 封面高度取内容宽度的 23%，限制在 150 至 220。头像直径 104，宽屏下资料区高度 120 |
| 主题 | 浅色、深色卡片间距 12，高度 180。预览内侧留白 10，底部标签区高 33。窄屏保持两列并缩小预览图形 |
| 形状与表面 | 拖动预览，松开保存。前景层对比度 5% 至 100%，每步 5%，默认 10%。圆角 0 至 200%，每步 10%，默认 100%。边框默认关闭，开启后显示不透明度 0 至 100%，每步 5%，默认 35%。Android 用 Material 表面色插值，未核实与 Qt 合成结果一致 |
| 壁纸取色 | 主题页即时采样当前静态图片，切换到壁纸色源。视频、网页和主题生成的背景不参与取色 |
| 热角 | 账户和窗口页共用四角设置。新用户左上角打开概览，其余停用。保留旧开关选择。支持应用抽屉、日期信息、控制中心、网络、蓝牙、音频输出和麦克风。天气、空闲控制和夜灯未接入 |
| 详情 | 窗口边缘留白 28，内容最大宽度 800。标题 22，分组标签 12。相邻偏好项间距 2，水平内边距 20，垂直内边距 12 |
| 切换分类 | 旧页 80 毫秒淡出，新页按顺序从上方或下方 28 处滑入并淡显 140 毫秒。两段采用 OutCubic |
| 工作区与概览 | 临界阻尼，刚度分别为 1000 和 800，停止阈值 0.0001。垂直工作区间距为高度的 10% |
| 多指滑动 | 按手指中心位移锁定方向，观察最近 150 毫秒的速度，取消时不改变工作区。切换回来应恢复原焦点和水平滚动位置 |

更多上游依据见 [路由清单](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/manifest.toml)、[尺寸定义](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/NexusStyle.qml)、[账户资料](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/AccountProfileHeader.qml)、[主题页](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml)和 [niri 滑动跟踪](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/input/swipe_tracker.rs)。

Android 保留宿主窗口控制按钮、窄屏返回操作和跟随系统的主题开关。蓝牙、语言与地区使用 Android 已开放的系统入口。逐帧曲线采样可验证时序和数学参数，不能替代同条件的渲染画面对比。

## 0.4.5 的图标主题

在「设置 → 主题 → 图标主题」选择已安装的 Android 图标包，或从启动器搜索 `icon pack`。选项按 [ThemePage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml) 与 [ThemeService.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/ThemeService.qml) 的方式排列。系统默认排在首位，其余按名称排序。选择项暂时不可用时保留包名并标出不可用，可以单独重置。

Android 使用声明了兼容启动器主题入口的应用，参考 [Lawnchair 的图标包资源映射](https://github.com/LawnchairLauncher/lawnchair/blob/b4c1d3930c38a9e0c5f82a999fe0eafbaa448109/lawnchair/src/app/lawnchair/icons/iconpack/CustomIconPack.kt)，独立读取 `res/xml/appfilter.xml` 或 `assets/appfilter.xml` 中的静态条目。优先使用用户单独指定的图片，其次查找启动组件对应的主题图标。没有匹配时回退到系统图标，不覆盖原有磁盘缓存。图标包变更后，旧加载请求不能写回当前缓存。内置应用保留动态配色 SVG，工作资料继续使用带资料标记的图标。纯色模式在所选图标上应用。

在只读 Android 15 模拟器安装独立测试 APK。测试包通过两个入口声明相同主题，列表只显示一项。验证同包不同活动的图标匹配、主题缺失时回退、磁盘原图保留和旧请求失效。实际在桌面、Dock 和启动器切换系统设置应用的图标，重启后仍使用所选主题，单项重置后恢复原图。叠加纯色模式时，Dock 也能显示重新着色的图标。

原始画面为 2400 × 1080。以还原默认主题前的初始图标为基准，Dock 中 80 × 78 像素的取样区共 24,960 个 RGBA 字节一致。启动器中 100 × 98 的取样区有 30 个像素不同。该对照只验证本机切换和恢复，不代表与 Linux 桌面逐像素一致。实际测试使用编译后的 XML，未实测仅带 assets 的第三方主题、动态日历和时钟图标。

## 0.4.4 的桌面界面语言

「账户 → 显示语言」与「语言与地区 → 界面语言」现在共用下拉选择器。对应 [AccountPage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AccountPage.qml) 与 [LanguageAndRegionPage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/LanguageAndRegionPage.qml)。选项顺序、名称和保存值采用 [I18nService.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/I18nService.qml) 的 English（en_US）与简体中文（zh_CN）。保留 Androiddesktop 原有中文作为未设置时的默认界面。「系统语言」仍打开设备设置。

切换时刷新桌面上下文、设置面板、内置应用的默认标题、系统栏和启动器。不重建主活动，不把文档标题、用户改过的应用名称或 Wi-Fi 名称当作界面文案翻译。应用的桌面语言不会修改 Android 系统语言。中英文搜索共用原有分类和位置标识，在任一语言下都可以搜索 `interface language` 或「界面语言」。

新增 155 个英文 Android 字符串资源。桌面词表含 1,154 项，覆盖设置导航、偏好、系统栏、窗口菜单和启动器等。此数量是资源清点，不代表所有界面都已完成本地化。内置应用各自的内容页、部分动态消息、外部网页和系统权限对话框不在本次全量验收范围。

### 语言选择器验收

Android 15 调试包的 `languagePickerPersistenceAndSearch` 验证了两页的选择写回、其他偏好保持、英文快捷键资源、21 个分类的英文标题及说明、英文搜索定位和系统语言不变。另在模拟器从启动器按英文搜索进入中文账户页，切换为英文，确认原窗口、顶栏和 Dock 使用英文名称。切回中文后重启应用，仍按中文启动。

在 Qt 离屏使用 [PreferenceSelect.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceSelect.qml) 的列布局和间距，替换外壳依赖，固定 725 逻辑像素宽、112 逻辑像素按钮宽、Noto Sans 和两倍密度。分别记录行宽、行高、标题左偏移、标题上偏移、标题宽、标题高及文字区高。账户行的实测值为 1450、86、40、26、1130、38、38，语言与地区行为 1450、116、104、24、1066、38、68。Android 与 Qt 的 14 个 32 位整数共 56 字节一致，未据此判定字形或整屏像素完全相同。

## 0.4.3 的窗口与整列跨工作区移动

点窗口手柄进入「工作区」，选择「移动单个窗口到工作区」或「移动整列到工作区」。概览的窗口预览右上角也有移动入口。可以选择已有工作区、末尾空位，或在来源工作区紧邻的上方或下方插入新工作区。命名和重排后的工作区按稳定编号定位。浮动窗口不属于平铺列，只移动自身。

在「设置 → niri 窗口管理」搜索 `follow`。默认开启「移动后切换工作区」，关闭后当前工作区保持不变。标签移出后独立成列，原列优先选择下一个标签，最后一个移出时选择前一个。整列移动会带走隐藏的标签、列宽与顺序。

| 概览中的操作 | 结果 |
| --- | --- |
| Page Up 或 Page Down | 将键盘焦点移到上方或下方工作区 |
| Shift 加 Page Up 或 Page Down | 把当前列移到相邻工作区 |
| Ctrl 加 Page Up 或 Page Down | 在来源上方或下方新建工作区并移入当前窗口 |
| Ctrl 加 Shift 加 Page Up 或 Page Down | 在来源上方或下方新建工作区并移入当前列 |
| Ctrl 或 Shift 加上下方向键 | 保留原有的单窗移动 |
| Ctrl 加 Shift 加上下方向键 | 保留工作区重排 |

行为参照 [niri 工作区创建](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/mod.rs)、[跨工作区移动](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs) 与 [动画参数](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/animations.rs)。跟随时用刚度 1000 的临界阻尼弹簧，窗口起始位置抵消工作区的进场位移。不跟随时在来源层用刚度 800 的弹簧移动窗口预览。Android 没有 Wayland 合成器的跨工作区表面，预览无法取得时显示应用图标。概览内移动后收起概览，不额外叠加工作区滑动。

### 跨工作区验收

Rust 的三项测试覆盖稳定编号插入与空位回收、隐藏标签拆出后的列宽隔离、整列移动后的行序。Android 15 的 `transferTabsAcrossWorkspaces` 覆盖三标签列、相邻窗口、返回上一个工作区、不跟随发送整列、相对非当前工作区插入和移回原工作区。另在模拟器用概览菜单移动设置窗口、用窗口菜单移动终端整列，并检查切换跟随设置前后的焦点。

`workspaceTransferFrameContinuity` 从三标签列中移动当前标签到下方新工作区，采集 Android 绘制前的窗口位置和工作区位移。该场景的起止左上角相同，均为 (36, 36) 像素。一次实测的 9 帧包含 7 帧中间状态，补偿工作区滑动后，横纵坐标最大偏差均为 0 像素。这是窗口位置连续性检查，未比较两端合成器的完整像素，也未覆盖不同起止坐标的外观差异。

## 0.4.2 的 Super 键和蓝牙开关

在「设置 → 主题 → Super 键外观」选择 `Super` 或 `⌘ Command`。也可搜索 `command`、`meta` 或「键帽」。默认显示 Super，选择值按 [PersonalizationConfig.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml) 保存为 `text` 或 `command`。该设置只影响显示，Android 仍按 Meta 修饰位匹配。映射页、编辑器、窗口菜单和系统栏快捷键随之更新。窗口页的说明读取实际快捷键，包括 niri 键位和手动修改的组合。

选择区参考 [ThemePage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml)，两个选项各 84 × 56 dp，间距 8 dp，内容宽度小于 176 dp 时换行。选择区和快捷键映射共用 [ShortcutKeycap.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/ShortcutKeycap.qml) 的 32 dp 高度与 5、4 dp 外内圆角，文字使用用户设置的等宽字体。媒体播放、暂停、停止、上一首、下一首、音量增加、静音和睡眠按键使用对应 Material 图标。

在 Android 15 调试包运行 `SettingsStateConsistencyTest.superKeySelectionAndGeometry`。与 Qt 离屏布局比较 160、240、320 dpi 下的 120、175、176、300 dp 可用宽度。按钮和键帽合计 48 个矩形的位置、宽高按 32 位整数编码，共 768 字节一致。该对照使用 JetBrains Mono、正常字号，不包含字形和水波纹像素。切换样式前后验证了原组合的编码和键盘匹配，重启应用后仍显示已选的 Command。

账户和已连接设备页使用同一个蓝牙开关。Android 需要附近设备权限时，用户点击后才请求。开启通过系统确认，关闭在系统蓝牙面板中完成。取消权限请求后，界面按实际权限显示，未授权不会当作已连接。未进行真实设备配对。

用 `python command/longterm/Compare-ShortcutKeycap.py <导出的 keycaps153.bin>` 在工程根目录复核，环境需要 PySide6 和随包的 JetBrains Mono 字体。

窗口菜单按实际图标、文字和快捷键测量宽度，超出可用高度时在菜单内部滚动。2400 × 1080 画面中「铺到工作区边缘」与 ⌘+M 可同时完整显示。将只读模拟器切换到 1920 × 780，在「移动与并排」下滚动后可以看到末尾的「向右合并或拆列」。

## 0.4.1 的设置行与交互动画

操作行参照 [PreferenceAction.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceAction.qml)。两端图标均为 24 dp，使用次要前景色，图文间距 8 dp，双行文字之间不再加额外空隙。开关行参照 [PreferenceToggle.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceToggle.qml)，行高随文字和开关自然尺寸变化，上下内边距各为 12 dp。单行开关的正常高度为 48 dp。鼠标指向开关、直接按下开关及按下整行都会改变行背景。禁用的操作行降至 50% 不透明度。

分组使用 [ConnectedRect.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/ConnectedRect.qml) 的圆角切换规则。相邻行出现或消失时，保留行从当前半径过渡到新的 4 或 28 dp，默认时长 500 毫秒。按 [StateLayer.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/StateLayer.qml) 设置悬停 8%、按下 10%，过渡 150 毫秒。减少动效时直接更新。普通不透明表面参照 Qt 6.10.2 [绘制引擎](https://github.com/qt/qtbase/blob/v6.10.2/src/gui/painting/qpaintengine_raster.cpp) 和 [软件矩形节点](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/scenegraph/adaptations/software/qsgsoftwareinternalrectanglenode.cpp) 分别处理矩形和圆角的色值取整。自定义边框和半透明色仍使用 Android 原生合成。

在隔离测试包运行 `SettingsStateConsistencyTest.preferenceSurfaceFrames`，将应用私有文件 `files/preference152.bin` 原样导出。使用 PySide6 6.10.2 与 NumPy 执行 `python command/longterm/Compare-SettingsSurface.py <导出的文件>`。程序使用 [Qt 离屏参考组件](../../test/longterm/SettingsSurface.qml) 逐帧比较 128 × 64 像素的背景，不含文字与图标。按 60、90、120 Hz 采样从组中间行变为单独一组的前 500 毫秒，同时依次悬停、按下、移出。

本次使用 Android 15 调试包与 Qt 6.10.2 软件渲染，背景色为 `#211F26`，前景色为 `#E6E1E5`。圆角按 32 位浮点数、状态层透明度按 0 到 255 的整数核对，合计 138 帧的两项参数全部相同。画面按 ARGB 四通道逐像素比较，任何通道不同即计一次。中央 68 列未发现不同，两侧仍有 33,869 个像素样本不同。此结果不能代表完整页面、实际显示时序或 GPU 渲染已一致。

| 采样率 | 帧数 | 差异像素样本 | 总像素样本 |
| --- | --- | --- | --- |
| 60 Hz | 31 | 7,562 | 253,952 |
| 90 Hz | 46 | 11,263 | 376,832 |
| 120 Hz | 61 | 15,044 | 499,712 |

在两倍密度下，按下「单个标签时隐藏」开关时整行响应，重置后恢复默认状态。未修改时该行高度为 96 像素，修改后随 28 dp 重置按钮变为 104 像素。另修复了设置搜索别名未统一大小写的问题，在启动器搜索 `ssid` 已能定位「添加网络」。

## 0.4.0 的网络设置

在启动器或设置中搜索 `DNS`、`gateway`、`SSID`。网络页按 [NetworkPage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NetworkPage.qml) 区分有线连接、Wi-Fi、其他设置和连接信息。附近网络的可滚动区域按五行计算，单行 53 dp，行间 2 dp。没有位置权限时只显示授权入口，不自动请求。默认网络改变时更新详情。接口、地址、网关、DNS 和 MAC 取自同一默认网络，VPN 不回填底层 Wi-Fi 信息。可用的 MAC 仅显示前三组，不可用的值显示破折号。安全类型和频率仅属于 Wi-Fi，有线链路速度在系统未提供时不显示估算值。

「添加网络」参照 [AddNetworkPage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AddNetworkPage.qml)，网络名支持 1 到 32 个 UTF-8 字节，隐藏网络选项传给 Android。开放网络无需密码，个人网络采用 8 到 63 个字符的口令，不将 64 位十六进制原始密钥传给 Android 口令接口。Android 11 及以上通过系统确认保存，Android 10 使用网络建议。系统接受申请并不保证已经连接。Wi-Fi 开关打开系统网络面板，保存的网络交由系统 Wi-Fi 设置管理。

### 网络行布局验收

使用 Qt 离屏加载 [PreferenceInfo.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceInfo.qml) 的布局部分。保留行列布局、标题、副标题和空的右侧值，替换外壳依赖，省去不可见的图标。测试采用 Noto Sans 常规字重、两倍密度和 725 逻辑像素宽的 DNS 行。Qt 得到行高 58，文字列宽 677，两行高 19 和 15。按上游内边距水平 20、垂直 12 换算物理坐标。

Android 15 模拟器中，该行宽高、文字左上偏移、文字区宽高、两行各自高度实测依次为 1450、116、40、24、1354、68、38、30 像素。八项按小端 32 位整数编码共 32 字节一致。该证据仅适用于此布局，不代表跨平台字形、色彩、实际动画帧一致。

实际打开 Wi-Fi 系统面板并返回，检查隐藏网络开关、开放网络免密切换和 32 与 33 字节的提交边界。未申请连接或保存网络，未实测外接网卡及真实路由切换。

## 0.3.9 的标签列和按编号操作

在启动器搜索 `tabbed` 进入「列内标签」。点击窗口顶部手柄，在「工作区」选择「切换为标签列」。在「移动与并排」可将相邻窗口并入本列，点击标签或在标签上滚动可切换窗口。再次打开「工作区」，可切回纵向平铺。

「聚焦窗口」可按列号或列内序号切换焦点。「移动与并排」可按编号移动整列。编号从 1 开始，最小化窗口和其他工作区的窗口不参与列内选择。移出标签时保留其余标签的顺序。

默认值取自 [niri 的外观配置](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/appearance.rs)。指示器默认开启，单个标签也显示，默认位于列外左侧。宽度 4 dp，间隙 5 dp，长度 50%，分段间距和圆角均为零。九项均可独立重置。Android 工作区边界会裁掉外侧触摸区域，靠边时只向内补足缺少的空间，滚动离屏的列仍可离屏。窗口菜单打开时收起软键盘。

对照 [标签分段算法](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/tab_indicator.rs) 和 [动画参数](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/animations.rs)，在三种密度、60、90、120 Hz 下采样 1、2、3、7 个标签和两档间距。7,254 个区间的起止坐标共 58,032 字节一致。此项只验证几何采样。Android 使用 Material 主题色，未验证与原生合成器的最终画面逐帧相同。

## 0.3.8 的锁屏样式

打开「设置 → 主题 → 锁屏」，选择默认或 Caelestia。当前页面沿用打开时的样式，重置后下次使用默认样式。启动器的 `/lock-preview` 只预览，不锁定设备。默认样式下点击时钟、按空格或回车显示账户区域，按 Esc 返回时钟，再按一次退出。Caelestia 将时钟和操作放在中间，横屏空间足够时显示天气缓存、系统、媒体状态、电池、温度、内存和存储卡片。

「锁定设备」或 `/lock` 会先请求确认。尚未设置系统 PIN 码、密码或图案时，只提供系统安全设置和预览。Android 9 及以上可在已有 Androiddesktop 无障碍服务处于连接状态时，经确认调用 [Android 锁屏操作](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#GLOBAL_ACTION_LOCK_SCREEN)。否则需按电源键并等待系统锁定，打开页面本身不锁定设备。没有新增设备管理员、悬浮窗或读取密码的权限。

锁定状态来自 [Android KeyguardManager](https://developer.android.com/reference/android/app/KeyguardManager)。真正的锁屏会话使用独立的非导出窗口，验证由系统处理。应用不收集解锁凭据，不显示通知正文、曲目名称或个人资料。返回键可退出该页面，设备是否仍需验证由系统决定。该样式用于从本桌面主动发起的会话，不替换厂商锁屏或息屏显示。Android 8.0 以下返回原生锁屏操作。

参照 [Nyxuri 锁屏模块](https://github.com/ech678/Nyxuri/tree/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/lock) 的 DefaultLock、DefaultLockContent 和 CaelestiaLock 实现。为避免露出桌面窗口，过渡使用静态壁纸或内置波浪，不截取锁定前的应用画面。Android 12 起用 RenderEffect 模糊壁纸，更早版本用暗色遮罩。Caelestia 在窄屏隐藏侧栏，在竖屏按可用空间调整卡片比例。图标来自 [Material Icons 的 lock](https://github.com/google/material-design-icons/blob/master/src/action/lock/materialicons/24px.svg)。

Android 15 预览中实际检查了两种布局、样式重置、键盘切换、关闭动效和未设置安全锁时的提示。按 60、90、120 Hz 在进入与退出时间轴上共取 327 个时点，每个时点比较 21 个动画参数，另比较四种屏幕尺寸的布局比例和时钟字号。Qt 与 Android 的输出共 54,968 字节相同。该范围不是整屏像素比较。测试设备未设置安全锁，尚未验证实际熄屏、唤醒、系统凭据验证与厂商限制。

## 0.3.7 的桌面光标

打开「设置 → 主题 → 光标主题」，或搜索 `cursor`。默认跟随系统，大小 24 像素，按键隐藏和闲置隐藏默认关闭。可选浅色、深色或主题色箭头。大小从 12 到 128 像素，每次调整 1 像素。保留系统样式且大小为 24 时沿用设备自身箭头，系统实际显示尺寸也受辅助功能设置影响。其余大小由桌面绘制。菜单保持打开，选择后可继续切换，按 Esc 或点击外部收起。

开启「输入时隐藏光标」后，桌面收到键盘按下事件时隐藏鼠标。移动、点击或滚动可恢复。闲置时间从 0 到 5,000 毫秒，每档 100 毫秒，0 表示关闭。自由窗口和窗口化启动器沿用现有调整尺寸区域，边缘显示水平、垂直或对角线指针。平铺与全屏窗口不显示调整尺寸指针。

对照 [Nyxuri 光标设置](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml)、[选择字段](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/SearchSelectMenuField.qml)、[niri 输入事件](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/input/mod.rs) 和 [闲置计时](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/niri.rs)。Android 仅在本应用桌面根视图解析指针，不安装 Linux 光标包，不接管系统或其他应用的鼠标。触控笔使用 Android 原生逻辑，软键盘直接提交的文本不一定产生按键事件。

Android 15 模拟输入检查了按键隐藏、滚轮恢复、100 毫秒闲置、移动恢复和触控笔图标。用 Qt 复算 15 组菜单矩形，以及 200 毫秒进入、150 毫秒退出和 350 毫秒箭头旋转的 703 个曲线采样。加上默认大小和两个隐藏设置，共 5,873 字节一致。该结果不包括真实鼠标的系统合成层，也不证明整屏逐帧相同。

## 0.3.6 的主题字体

打开「设置 → 主题 → 字体」，或在设置搜索框输入 `font`。界面字体用于设置标题、正文、按钮和桌面栏。等宽字体用于终端命令输入，终端字符网格仍按原来的列宽绘制。数字字体用于时钟、滑块读数和电池等桌面卡片。表现字体用于天气面板的大号读数。四项分别保存和重置，原有字号与缩放偏好不变。

字体菜单支持搜索、清除、上下键选择和 Esc 关闭。Android 10 及以上额外列出系统公开的字体，按字体文件名整理，同一字体集合中的不同字体按序号区分。Android 7 至 9 使用随包字体和公共字体别名。界面字重提供常规和中等，系统较旧时可能只能显示常规或粗体。Android 使用原生文字渲染及平台的字体微调开关，不提供 Qt 曲线、距离场或仅垂直微调。

依据 [Nyxuri 主题页](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml) 与 [字体回退顺序](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/FontService.qml)，随包提供 [Noto Sans](https://github.com/google/fonts/tree/ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9/ofl/notosans)、[JetBrains Mono](https://github.com/google/fonts/tree/ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9/ofl/jetbrainsmono)、[Google Sans Flex](https://github.com/google/fonts/tree/ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9/ofl/googlesansflex)，保留原有 Inter。三份变体字体文件原样收录，许可和商标说明在 `app/src/main/assets/fonts`。未内置 Nerd Font 的额外图标，使用上游的 JetBrains Mono 回退。中文缺字交给系统字体绘制。

Qt 与 Android 在相同随包字体集合下比较了四个默认字体名和四个字重、微调状态，共 84 字节一致。另用 [SplitMenuButton.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/SplitMenuButton.qml) 的搜索菜单定位函数比对三种密度、五个按钮位置、三种标签宽度和四种结果数量，180 组矩形共 2,880 字节一致。该范围不代表跨平台字形、输入法占位或整页动画逐帧一致。

## 0.3.5 的透明度与模糊

打开「设置 → 主题 → 透明度与模糊」。背景不透明度从 0% 到 100%，步长 1%，拖动时预览，松开后保存。取消手势恢复原值。设置窗口、顶栏、底栏、Dock 和启动器使用这项偏好，不改变各自保存的局部材质、透明度或壁纸模糊半径。文字和设置控件保持可读，不随窗口底色一起变透明。

「背景模糊」控制背景采样。Android 12 及以上还可以切换「仅模糊壁纸」。启用时从独立壁纸层采样，关闭时允许合成设置窗口下方的桌面窗口，开销更高。不会读取其他设置窗口或从屏幕截图生成背景。Android 系统合成器独立管理的外部应用画面和受保护内容不保证出现在模糊层中。Android 12 以前的设置窗口仅提供壁纸模糊。

参数参照 [ThemePage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml) 和 [PersonalizationConfig.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml)。默认不透明度 100%，两个开关均开启。使用 Qt 执行 [Appearance.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/Appearance.qml) 的颜色转换，101 档背景透明通道和 Android 输出逐字节相同。Android 使用现有的 [BlurView](https://github.com/Dimezis/BlurView/tree/version-3.2.0) 和系统绘制节点，未验证与桌面合成器的模糊像素逐帧一致。

Android 15 的 `themeBackgroundLayers` 用蓝黑双色壁纸和红黑双色窗口分辨采样来源。每次等画面提交后读取原尺寸的 193 个连续像素。仅壁纸模式左端为蓝色，同时模糊窗口时为红色，两者交界处均有过渡。关闭模糊后，相邻红黑像素保持清晰。另在实际设置窗口验证了搜索、41% 持久化及三项重置。

## 0.3.4 的关于页

在启动器搜索 `about` 或打开「设置 → 关于」。参照 [AboutPage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AboutPage.qml) 与 [PreferenceInfo.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceInfo.qml)，顶部使用 48 dp 应用标志、32 sp 标题和 14 sp 版本号。系统和软件各自分组，标签左对齐、数值右对齐，过长的数值可点击展开。下方保留原有的软件更新、文档和重置功能。

Android 版使用本机设备名称、型号、系统版本、内核、安全补丁和设备支持的首选架构。窗口管理模式显示桌面偏好，不能用它判断 Android 系统合成器。应用配置保存在私有存储中，因此配置组提供应用信息入口和复制系统信息操作，不公开内部配置路径。复制内容不包含设备名称、序列号、账户或位置。

## 0.3.3 的语言与地区

打开「设置 → 语言与地区」，或在启动器搜索 `region`。页面按照 [Nyxuri 的语言与地区设置](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/LanguageAndRegionPage.qml) 排列语言、地区与天气位置、单位、时间与日期四组。Android 保留系统语言入口、跟随系统时间格式和按城市搜索天气。

在坐标框中先输入纬度，再输入经度，用逗号或空格分隔。按键盘完成键只校验并格式化，点击「保存位置」才会更改天气位置。参照 [LocationPicker](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/LocationPicker.qml)，纬度允许 −90 至 90，经度允许 −180 至 180，显示六位小数。Android 额外接受中文逗号。清除位置会清掉天气和空气缓存，不启用自动定位。

天气温度和硬件温度可以分别设成华氏度或摄氏度。硬件读数来自 Android 电池广播，桌面电池卡和仪表盘的辅助功能读数跟随单位，仪表比例和告警仍使用摄氏值。没有 CPU 或 GPU 测温数据时不显示这两种温度。

## 0.3.2 的天气详情

在应用启动器输入 `/weather`，选择城市后向下滚动。降水量、风、空气质量、湿度、紫外线、能见度、气压和日出日落分卡显示。风速和阵风跟随天气设置中的单位。能见度优先使用当前值，缺失时只取当地日期和小时都匹配的记录。没有数据的地方显示「暂无」。

空气质量卡的大号读数按 [Nyxuri 天气面板](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/sidebars/dashboard/WeatherView.qml) 对臭氧、二氧化氮、PM10 和 PM2.5 分段换算，取已有数据的最高分。下方的美标 AQI 由服务直接提供，两者分级不同。空气数据来自 [Open-Meteo 和 CAMS ENSEMBLE](https://open-meteo.com/en/docs/air-quality-api)。两类请求仅发送用户选定城市的坐标，无需设备定位。预报和空气质量各自缓存 15 分钟。刷新失败时显示对应的旧读数和数据时间。清除位置会移除两份缓存。

背景按 [WeatherBackground.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/sidebars/dashboard/WeatherBackground.qml) 选择 12 组昼夜配色。晴、多云或阴天遇到风速或阵风达到每秒 8 米时显示风吹落叶。详情卡参照 [WeatherRevealCard.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/sidebars/dashboard/WeatherRevealCard.qml) 从下方 120 dp 进入，两列分别用 500 和 450 毫秒，右列延迟 200 毫秒。关闭系统动画后直接显示静态内容。Android Canvas 独立绘制颗粒，半透明衬底用于保持文字对比度，未验证与 Qt 整屏逐帧相同。

空气质量和气压使用 270° 圆弧，气压仪表从 963 到 1063 hPa，超出量程时仍保留数值。能见度和紫外线使用 [Material Components 1.13.0 的 COOKIE_12](https://github.com/material-components/material-components-android/blob/1.13.0/lib/java/com/google/android/material/shape/MaterialShapes.java)。能见度的三层轮廓宽度分别为卡宽的 93%、89%、85%，旋转角依次为 −8°、0°、8°。降水、风向、湿度、日出日落是 Android 适配版，尚未复现上游全部插画和天体轨迹。

Android 15 的 weatherSceneAndAir 验证了当地小时匹配、缺失读数和阵风边界。另用 Qt QJSEngine 执行固定版本的指数与颜色函数，分别向四种污染物输入 0 到 1050、步长 0.5 的浓度，对照 8,404 组指数和颜色。加上 12 组场景各 8 个色值和 1 个刷新间隔，共 67,664 字节相同。比较范围不包括画面像素或真实刷新率。

## 0.3.1 的热角与天气

在“账户”或“niri 窗口管理”里选择四个热角的动作。参照 [Nyxuri 的动作表](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AccountPage.qml) 和 [HotCorners](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/HotCorners.qml)，桌面模式下用指针进入 8 dp 见方的角落触发。离开再进入才会再次触发。左上角默认打开概览，其他三个角默认停用。锁屏时不触发。

- “休眠管理”控制桌面运行期间是否保持屏幕常亮，和设置中“显示”页共用同一项。系统休眠时长仍由 Android 管理。
- “夜间护眼”显示系统可提供的状态，点按进入 Android 护眼或显示设置调整，不代替用户写入系统设置。
- “天气”也可以从日期面板、“语言与地区”或启动器命令 `/weather` 打开。首次使用需手动搜索并选择城市。在“语言与地区”中调整温度和风速单位。点击天气页编辑按钮可以切换或清除所选城市。

天气布局参考 [WeatherView](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/sidebars/dashboard/WeatherView.qml)。不读取 GPS，不通过 IP 定位。用户搜索时将城市名发送给 [Open-Meteo 地名服务](https://open-meteo.com/en/docs/geocoding-api)，选择后按该城市坐标获取[天气预报](https://open-meteo.com/en/docs)。地名来自 GeoNames，天气数据来自 Open-Meteo，按 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 显示和换算单位。公共 API 受 [Open-Meteo 免费服务条款](https://open-meteo.com/en/terms) 约束，商业部署需另外配置取得许可的服务。

### 热角和天气验收记录

Android 15 模拟器通过 hotCornerActionsAndWeatherPreferences、weatherUsesCityTimeAndRejectsMissingReadings 和 physicalCornerEntryOpensAssignedPanels。12 个热角动作标识按上游顺序用换行连接，UTF-8 编码共 220 字节一致。测试覆盖触发区内外边界、配置保存及读取、温度与风速换算、预报小时过滤、缺失数据处理。向桌面派发鼠标悬停事件，分别打开休眠管理、夜间护眼和天气，关闭后在同一角落继续移动不会再次触发。

在只读模拟器从启动器输入 `/weather`，搜索 Tokyo 并选择日本东京。实际显示当前天气、逐小时和每日预报及气压、湿度、风速和日出日落。模拟断网时刷新会提示使用上次预报，恢复网络后重试可更新。换成华氏度后重新打开，当前、体感和预报温度均切换。清除城市后，城市名、经纬度和预报缓存均已移除，保留温度单位。原图见 test/longterm/nyx142-weather-final.png 和 nyx142-offline-final.png。

当前没有上游空气质量、能见度、月相和动态天气背景的完整对照。热角事件使用模拟器输入，未验证实体鼠标或不同厂商的护眼设置页面。

## 0.3.0 的快捷键映射

在账户页或快捷键页点“快捷键映射”，或在启动器输入 `/keys`。默认热键为 Meta + Shift + /，启用 niri 键位时可用 Alt + Shift + /。左右方向键和 Page Up、Page Down 按可见宽度翻页，也可滚轮或触摸横向滚动。按 Escape、返回、右上角关闭按钮或点窗口外部退出。编辑键位仍在“快捷键”页，重新打开映射时读取保存后的值。

参考 [Nyxuri ShortcutMap](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ShortcutMap.qml)、[ShortcutKeycap](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/ShortcutKeycap.qml) 和 [niri 默认热键](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/resources/default-config.kdl)。Android 使用 Meta 键名，以工程已注册的操作分组。保留窄屏下较短的左右边距。

SettingsStateConsistencyTest.shortcutMapLayoutAndDefaults 将 71 个操作分别放进 120、188、364、508 和 776 dp 高的区域。将相同分组交给 Qt 6.10.2 的 JavaScript 引擎运行上游分栏逻辑，分别得到 42、42、17、11 和 7 列。区域高度、列号、标题占高、行纵坐标和操作编号共 355 条记录，转换为小端 32 位整数后 7100 字节相同。记录在 test/longterm/android-map141.csv 和 qt-map141.csv。没有对字体、图标或整个窗口做像素一致性判定。

Android 15 模拟器实测账户页打开速查表、点击空白处退出、进入编辑器和从快捷键页再次打开。临时将全局搜索改为 Ctrl + Shift + Z，映射显示了新组合。还验证了 Alt + Shift + /、启动器命令、方向键翻页、触摸横向滚动和 Escape。模拟器验证使用独立调试包，不修改用户键位。

## 0.2.9 的窗口尺寸动画

依据 [niri 窗口布局](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/tile.rs)、[弹簧实现](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/animation/spring.rs) 和 [默认缩放着色器](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/render_helpers/shaders/resize.frag)。重新指定目标时从上一次绘制的位置和尺寸开始，初速度归零。相同目标的重复布局不重启动画。尺寸变化不超过 10 dp 时立即采用新尺寸，位置仍可单独移动。系统关闭动画时直接到达目标。

普通原生窗口缩放时，旧内容随弹簧进度淡出，新布局在下方显示。旧图仅保留在内存中，动画结束或取消后移除。为避免读取外部画面，含托管应用、SurfaceView、TextureView 或 WebView 的窗口只做几何变换。缩放图层单独使用与预览相同的 8 MiB 总预算，超出时也只改变几何。没有对整屏截图。

### 窗口尺寸动画验收

Android 15 模拟器通过 NiriWorkspaceIntegrationTest.resizeFramesRetargetAndMix。测试在同一个原生视图上从 120 × 80 放大到 240 × 144，另一次在第 60 毫秒改为缩小到 90 × 64。两段均从 0 到 320 毫秒每 10 毫秒取样，并记录第 326 毫秒终态。还检查了相同目标不重启、10 dp 变更立即生效和旧图层清除。实际设置窗口连续切换列宽后进入全屏，再次切换后恢复原尺寸。

在 320 × 192 的相同纯色场景下，参考端使用上游默认弹簧的解析解，并在 OpenGL 4.6 离屏缓冲区执行上述版本的 resize.frag，纹理坐标使用单位矩阵。Android 端按时间驱动真实动画并在软件画布上绘制。比较不包含 niri 合成器、窗口阴影、实时屏幕刷新或外部应用表面。

| 比较项 | 结果 |
| --- | --- |
| 68 帧的横纵位置和宽高 | 272 个 Float32 中 240 个相同，最大绝对差小于 0.000015 像素 |
| 反向前后中心点 RGB | Android 均为 (138, 120, 99)，OpenGL 均为 (138, 120, 100) |
| 逐帧 RGB | 4177920 个像素中有 674432 个不同，33230 个像素至少有一个通道相差超过 1，最大通道差为 117 |

原始证据保留在 test/longterm 的 android-resize140 和 niri-resize140 文件中。只读模拟器上 CORE 中继报告连接被拒，桌面主进程未退出。没有据此判定托管应用通过。

## 0.2.8 的列宽与窗口边缘

使用 [niri 默认键位](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/resources/default-config.kdl)，布局参照 [滚动平铺](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/scrolling.rs) 和 [工作区切换浮动状态](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/workspace.rs)。

- Meta + Ctrl + F 保留完整可见的相邻列和间隙，把剩余宽度分给当前列。只有当前列完整可见时会使用整列宽度。没有剩余空间时不改变宽度。窗口菜单的宽度分组和启动器中的“扩展当前列”都可执行。
- Meta + F 切换整列宽度，保留同列中的其他窗口和外侧间隙。Meta + M 让单个窗口铺到可用工作区的四条边，桌面栏仍可用。普通多行列会先将当前窗口拆到右侧独立列，标签模式保留原列。浮动窗口再次执行时恢复原浮动位置和尺寸。Meta + Shift + F 仍执行全屏。
- 系统占用 Meta 时可以通过窗口菜单或启动器搜索“铺到工作区边缘”执行。Alt + M 已绑定最小化，不覆盖原快捷键。可到“窗口管理”下的“列宽与窗口边缘”进入快捷键设置修改。

### 列宽与窗口边缘验收记录

4 项 Rust 测试覆盖可见邻列与隐藏窗口、滚动后左侧对齐、单列全宽和无剩余空间。Android 15 模拟器通过 NiriWorkspaceIntegrationTest.niriExpandAndEdgeMaximize，覆盖默认键位、列间距、重复扩展、工作区缩放、浮动窗口还原、多行列和单个可见标签。另从启动器搜索“maximize edges”执行并通过菜单还原，窗口操作按钮的上边缘从 156 像素移至 120 像素再回到 156 像素，桌面栏保留。窗口调为三分之一宽后，列宽菜单的扩展操作恢复可用宽度。

Android 用比例存储扩展后的宽度，视口改变时按比例重新布局。这里核对了操作和几何结果，未与 niri 合成器逐帧对照窗口缩放。

## 0.2.7 的侧栏和已连接设备

侧栏采用 [NexusNavRow](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavRow.qml) 的颜色过渡和 [ConnectedRect](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/ConnectedRect.qml) 的圆角动画。行背景、图标底色和图标颜色在 200 毫秒内变化。圆角单独使用 500 毫秒的 expressiveDefaultSpatial 曲线。按下时圆角为 12 dp，选中为 32 dp，普通行按分组位置使用 28 或 4 dp。点击输入框外部会解除编辑焦点，Escape 优先退出搜索。

参照 [已连接设备](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ConnectedDevicesPage.qml)、[配对新设备](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/BluetoothPairingPage.qml) 和 [设备详情](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/BluetoothDevicePage.qml)。窄窗中从子页返回已连接设备，再返回分类。宽窗中返回上级时保留左侧选中项。直接搜索“附近蓝牙设备”可以定位到子页，搜索和窗口恢复不会自动扫描。

Android 使用[经典蓝牙发现和配对接口](https://developer.android.com/develop/connectivity/bluetooth/find-bluetooth-devices)。主动点击配对入口且权限已授予时开始搜索。缺少权限时提供授权入口。退出配对页时只尝试停止本窗口启动的扫描。系统处理配对确认、断开和取消配对。已配对设备沿用工程的 CORE 连接请求，受理请求不等于连接成功。这里没有实现 BlueZ 专属的信任、屏蔽和唤醒开关，也没有添加 BLE 扫描。

### 侧栏和子页验收记录

参考 [VerticalFadeFlickable](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/VerticalFadeFlickable.qml)，列表仅在可以继续滚动的一侧使用可见高度 20% 的渐隐区。上下留白随列表移动。选中项留出 16 dp 边距，以免文字贴住边缘。

Android 15 模拟器通过 SettingsStateConsistencyTest.bluetoothSubpageAndBackStack 和 navShapeAndColorFrames。前者测了 440 dp 窄窗、960 dp 宽窗、配对子页返回顺序和切换分类。实际从启动器输入“bluetooth pairing”，可以打开配对子页，在没有附近设备权限时看到授权说明，点返回进入已连接设备。没有连接真实蓝牙外设，未验证扫描结果、配对确认或连接成功。

在两倍密度下对首行选中和取消选中各采集 51 帧，每 10 毫秒取一帧。Android 端绘制真实行背景，Qt Quick 6.10.2 端使用上游 ConnectedRect 的矩形和 QEasingCurve、QVariantAnimation 计算的同时间点数值。上下圆角以小端 Float32 保存，行背景和图标底色以 32 位 ARGB 保存。共 1632 字节一致。480 × 136 的行背景合计 6658560 个像素中有 35626 个不同，最大单通道差值为 7。此结果不含图标、文字、按压或整窗合成。原始证据见 test/longterm 中的 android-nav138、qt-nav138 和 nyx138 文件。

## 0.2.6 的滑块和下拉菜单

滑块参照 [PreferenceSlider](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceSlider.qml)。点击按落点取值，拖动按原值加上手指移动距离占轨道宽度的比例取值。拖动时手柄跟手，文字和预览按步长取整，松手才保存。取消拖动会恢复数值与预览。滚轮每次调整一个步长，键盘沿用 Material Slider 的操作。为便于在触摸屏滚动长页面，Android 使用系统触摸阈值区分点击、横向拖动与纵向滚动。

轨道保留项目要求的 Material 胶囊端点，Nyxuri 原版的外端圆角更小。手柄在 350 毫秒内从 15 dp 增长至 19.2 dp，点击定位使用 150 毫秒的 expressiveFastEffects。开关和下拉框共用曲线资源，新增 150 毫秒曲线后资源总长为 5636 字节。

下拉菜单参照 [SplitMenuButton](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/SplitMenuButton.qml)。常规宽度按最长标签加 64 dp 计算，限制在 190 到 260 dp。菜单与按钮右端对齐，间距 6 dp，距可见区域边缘至少 12 dp。高度按选项数及屏幕剩余空间决定。当前项在左侧显示勾号，长列表可滚动。按 Escape 关闭菜单，不更改设置。

### 滑块和菜单验收记录

Android 15 模拟器中，从轨道约 78% 的位置按下并右移约 10% 的轨道宽度，“圆角程度”从 100% 变为 120%，点击重置后回到 100%。打开移动模式 DPI 菜单，100% 为当前项，按一次下键后焦点移至 105%，回车后字段更新为 105%。按 Escape 退出时保留原值。

SettingsStateConsistencyTest.preferenceSliderFrames 在两倍密度下采集按住和松开各 36 帧。按住从 25% 开始，松开时模拟点击 75% 的位置。每段在 0 到 350 毫秒之间每 10 毫秒采一帧。Qt Quick 6.10.2 端使用上游 PreferenceSlider 的轨道绘制部分，换用相同主题色和 QEasingCurve 的受控时间。箭头角度单独按 0 到 180 度的 200 毫秒曲线核对。

| 比较内容 | 结果 |
| --- | --- |
| 滑块值和下拉箭头角度 | 72 帧共 144 个 Float32，576 字节一致 |
| 手柄高度 | Android 使用整像素，最大差 0.4981 像素，Qt 取整后 72 帧一致 |
| 480 × 56 像素的滑块区域 | 1935360 个像素中有 49160 个不同，单通道最大差值 157 |

原始帧和参数在 test/longterm 的 android-slider137 和 qt-slider137 文件中。比较没有覆盖整个菜单的绘制，也没有测量真实设备的掉帧和触摸延迟。

## 0.2.5 的设置开关

依据 [PreferenceToggle](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceToggle.qml) 和 [StyledSwitch](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/StyledSwitch.qml)，设置页把开关绘制尺寸调整为 39 × 24 dp。关闭、开启和按住时的滑块直径分别是 12、18 和 21 dp。开关仍由 MaterialSwitch 处理输入和无障碍操作。点文字也能切换，拖动后可用同行的重置按钮恢复默认值。勾号来自 [Google Material Icons](https://github.com/google/material-design-icons/blob/master/src/navigation/check/materialicons/24px.svg)。

位移和尺寸用 350 毫秒，颜色和勾号透明度用 200 毫秒，分别采用 [Animations.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/Animations.qml) 中的 expressiveFastSpatial 和 expressiveDefaultEffects。Android 的 PathInterpolator 与 Qt 在曲线中间的取值有偏差。开发时用 PySide6 6.10.2 执行 `python command/longterm/Bake-SettingsMotion.py`，按毫秒导出两条曲线到 settings-motion.dat，共 4424 字节。Android 运行时由 ValueAnimator 按系统动画速度取样，不需要安装 Qt。

### 验收记录

Android 15 模拟器通过 SettingsStateConsistencyTest.preferenceSwitchFrames。实际在桌面设置页拖动“双击打开”后，控件树报告已选中，重置按钮出现，点击重置后按钮消失。模拟器中的轨道为 78 × 48 像素。

在两倍密度下对开启和关闭各取 36 帧，从 0 到 350 毫秒，每 10 毫秒取一帧。Android 端在测试画布上绘制真实控件。Qt Quick 6.10.2 使用上游 StyledSwitch，提供同色主题和相同曲线，禁用自动计时，按 QEasingCurve 的进度设置几何、颜色和透明度。两个终态与直接加载上游组件所得图像逐像素一致。

| 比较内容 | Android 与 Qt 的结果 |
| --- | --- |
| 左边距、直径、颜色进度 | 216 个值转换为小端 Float32 后，864 字节全部相同 |
| 72 帧 RGB | 479232 个像素中有 39106 个不同，单通道最大差值 161 |
| 关闭和开启终态 | 每帧 6656 个像素，分别有 434 和 554 个不同 |

这次比较覆盖独立开关的受控动画，不包含整页合成、真实掉帧或触摸延迟。原始证据保留在 test/longterm 的 android-toggle136、qt-toggle136、qt-native-toggle136 和 settings136-switch 文件中。

## 0.2.4 的设置搜索

设置和启动器共用条目索引。可输入“Dock 预览圆角”“终端 字号”“dpi”或“dock preview corner”。按回车打开第一项，点选结果打开对应项。搜索时不会创建蓝牙、网络或配对页面。隐藏的选项不会被自动开启，能找到控制项时会定位到控制项并提示。

以 [Nyxuri 的设置定位组件](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/SettingsSearchAnchor.qml) 为参照。定位时在目标上方保留 12 dp，接近页面底部时以可滚动距离为限。高亮圆角为 17 dp，填充和 1 dp 边框分别使用主色的 10% 和 38%。开始后 200 毫秒淡入，第 1100 毫秒开始淡出，第 1300 毫秒移除。切走页面会取消旧定位。

Android 15 模拟器通过 SettingsStateConsistencyTest.searchResolvesRowAndScrolls。该用例覆盖回车后目标行可见、多个词联合搜索、两种显示模式的 DPI 条目和桌面模式排除自有应用分类。

把 2400 × 1080 截图中高亮消退后的画面作为同一底图，由 Qt Quick 6.10.2 按上述参数绘制高亮，比较“预览圆角”行的 1450 × 192 像素。将填充限制在描边以内后，RGB 不同的像素从 3950 降至 819，共 278400 个像素。其中 533 个像素至少有一个通道相差超过 1，最大通道差为 28。保留原图 nyx135-during.png 和 nyx135-after.png。这只比较高亮停留时的覆盖层，不代表整页或动画逐帧相同。

## 0.2.3 的设置页切换

宽窗切换分类时先更新标题，再对正文做 80 毫秒淡出和 140 毫秒淡入滑动。连续选择时，从可见正文当前的透明度和位移继续淡出，只在换页时创建最后选择的页面。侧栏只在目标行超出可见范围时移动。账户快捷入口和搜索回车也走这段过渡。窄窗从分类列表进入详情仍保留返回操作，系统关闭动画时直接切换。

对照 [ControlCenterWindow.qml 的切换动画](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ControlCenterWindow.qml#L538-L572) 和 [NexusNavPane.qml 的滚动条件](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavPane.qml#L50-L59)。Qt 6.10.2 在 Direct3D 11 上使用 AnimationController 定位上游两段动画。Android 15 的 SettingsStateConsistencyTest.pageMotionFramesAndInterruptions 设置实际 ValueAnimator 的播放时间，使用 Bitmap Canvas 绘制 SettingsPageHost。在 128 × 160 像素的背景上，两端使用相同的 96 × 32 像素色块，每隔 10 毫秒采样，两个方向各 23 帧。

| 比较项 | 结果 |
| --- | --- |
| 每帧透明度和垂直位移，统一为小端单精度 | 92 个值共 368 字节相同 |
| 所有 RGB 通道完全相同的帧 | 14 / 46 |
| 至少一通道不同的像素 | 86,400 / 942,080 |
| 通道误差超过 1 的像素 | 8,256 |
| 最大通道偏差，取值范围 0 到 255 | 72 |

另在淡出第 40 毫秒和进入第 35 毫秒中断，检查透明度与位移不跳变，取消的目标页不会创建。模拟器实测快速点选主题、壁纸、主题，最终停留在主题。搜索 niri 后回车会收起键盘。切换图标纯色模式后，滚动位置不变。该对照验证固定时刻的控件渲染，不包含完整设置页字体、图标、设备调度和实际掉帧。

## 0.2.0 的四指概览

四指上滑时概览随手指出现，下滑时收起。取消手势返回开始前的开合状态。手势中途接管动画时，从接管瞬间的进度开始，不回到端点。对照 [niri 的概览手势和缩放](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/mod.rs#L3895-L3962)，默认完整行程 300，进度从 0 到 1 时桌面缩放从 1 到 0.5。松手后使用投影落点和末速度，沿用刚度 800 的临界阻尼弹簧。

Android 15 模拟器上的 nyxuriSwipeAndFrameContract 已覆盖三指工作区切换和取消、恢复焦点、四指开合过程中的缩放、从两个方向取消和最终复位。Android 概览仍使用工作区预览行，不能视作 niri 原生合成器画面逐帧一致。

## 主题波形逐帧对照

基准取自 [MiniMaterialWaveLine.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/MiniMaterialWaveLine.qml) 及 [ThemePage.qml](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml#L214-L228)。Qt 6.10.2 使用 Direct3D 11，在独立组件中注入主题颜色并固定相位。Android 15 使用调试 APK 中的 NyxuriThemePreview.Wave 和 Bitmap Canvas。两端都以 300 × 18 逻辑单位、2 倍密度、浅色背景 #FBF7F8、波形 #4F378B 和轨道 #D7D3D8 渲染。每帧 600 × 36 像素。以 60 Hz 在 1600 毫秒周期内等间隔取 96 个不同相位，不重复采样周期终点。

| 比较项 | 0.1.9 | 0.2.0 |
| --- | --- | --- |
| 与 Qt 不同的单精度坐标数，共 134 个 | 118 | 0 |
| 不同坐标字节数，共 536 字节 | 231 | 0 |
| 不同像素数，共 2,073,600 个 | 223,752 | 223,723 |
| 至少一个通道相差超过 3 的像素数 | 85,715 | 85,102 |
| 单通道最大差值 | 61 | 55 |
| 波形中心平均绝对偏差，像素 | 0.05638 | 0.05173 |
| 波形中心最大绝对偏差，像素 | 0.22302 | 0.22302 |

坐标按上游 SVG 的两位小数转单精度后与 Android PathIterator 输出按相同字节序比较。旧版局部坐标先还原到相同原点。波形中心按前 428 个像素列中红色通道相对背景的覆盖率加权计算。轨道与端点纳入像素比较，不计入中心偏差。固定相位比对不测量设备的实际呈现时刻或掉帧。全屏设置、文字、悬停、窗口过渡和概览没有对应的完整上游场景录制。

## 0.4.6 的设置行圆角

沿用 0.4.1 的 128 × 64 离屏场景。使用 [Qt 6.10.2 软件矩形节点](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/scenegraph/adaptations/software/qsgsoftwareinternalrectanglenode.cpp) 核对分区和透明度计算。生成工具通过 PySide6 的 QPainter 绘制不带主题色的圆角覆盖率，不嵌入 Qt 运行库或测试帧。运行时分别合成底色与状态层，再按当前行宽铺开中央区域。动态主题色仍由 Android 提供。

物理半径在 32 像素内按 1/256 像素取样，之后到 112 像素按 1/32 像素取样。统一半径的状态层取整。半径超限、描边或半透明背景继续使用原生绘制。覆盖率资源约 4.2 MiB，首次绘制时加载并共享，着色后的圆角图块缓存上限为 1 MiB。

| 采样率 | 帧数 | 原始 ARGB 完全相同的帧 | 原始差异像素样本 | 重新预乘后仍不同 |
| --- | --- | --- | --- | --- |
| 60 Hz | 31 | 12 | 281 | 191 |
| 90 Hz | 46 | 21 | 455 | 337 |
| 120 Hz | 61 | 26 | 592 | 438 |

Android 15 的 preferenceSurfaceFrames 采样由 command/longterm/Compare-SettingsSurface.py 与 Qt 比较。共 1,130,496 个像素样本，原始差异由 33,869 降至 1,328。138 帧的半径和状态透明度参数全部相同。起始帧原始差异为零。每组结束帧仍有 8 个像素不同，透明度同为 20，绿色通道在 Android 为 26，在 Qt 为 25。两个值重新预乘后都为 2。预乘统计仅供定位，不替代原始字节比较。动画中间仍有覆盖率差异，不能推及整页、真实显示帧率或硬件合成。

## 0.4.7 的窗口交换和连续导航

对照 niri [滚动布局](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/scrolling.rs) 的 swap_window_in_direction、[显示器工作区](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs) 的 focus_window_or_workspace_up 和 focus_window_or_workspace_down。以下是 Android 桌面的默认绑定，可以在设置中修改。原有操作的编号和快捷键保持不变。

| 操作 | 默认按键 | 窗口菜单 |
| --- | --- | --- |
| 与左列或右列交换，焦点跟随原窗口 | Meta + Shift + ← 或 → | 移动 |
| 与左列或右列交换，焦点留在原列 | Meta + Ctrl + Shift + ← 或 → | 移动 |
| 上下导航，到达边缘后切换工作区 | Meta + Shift + ↑ 或 ↓ | 聚焦 |

交换以相邻列的选中标签或上次聚焦窗口为目标。两列各只有一个可用窗口时整列移动，否则只交换这两个窗口的位置。最小化窗口、其他工作区和浮动窗口不成为交换目标。没有相邻列时对应菜单项不可用。上下导航先切换标签或寻找当前方向的窗口，找不到时才切换工作区。原有的聚焦上方和下方窗口操作仍然停留在当前工作区。

Android 15 的 swapActiveTabsAndFocusAcrossWorkspaceEdges 通过真实 Activity 的按键分发和菜单回调，验证三标签列与单窗口列的双向交换、两种焦点策略、边界菜单禁用以及上下工作区的焦点恢复。swappedWindowFrameContinuity 在绘制前采集 11 帧，两个窗口的左边缘从 36 和 1138 像素交换到 1138 和 36 像素。两者相向移动的水平位移量之差最大约 0.00008 像素。测试只验证 Android 同一次交换的同步性，不是与 niri 的同条件录屏比较。

## 0.4.8 的设置搜索与导航反馈

搜索框采用 [NexusSearchBar](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/NexusSearchBar.qml) 的图标颜色、留白和焦点规则。输入框、两边留白及清除按钮共用焦点边界。未聚焦时悬停与按压的状态层分别为 8% 和 10%，聚焦后淡出。清空文字时立即禁用清除按钮，保留输入焦点。使用上下键可以选择搜索结果，回车和输入法搜索键打开选中项。快捷键和底栏资源标题可跨中英文检索，定位使用当前界面的文字。

导航行参照 [NexusNavRow](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavRow.qml) 将状态层与底色分开。状态层按压半径 12，选中 32，分组首尾 28，中间 4。102 个选中及取消选中样本的圆角和背景、徽章颜色共 1632 字节与原 Qt 参照相同。背景仍有 35,626 个像素样本不同，最大通道偏差 7。此组不含按压。

Android 15 的 searchFocusAndStateFrames 在 180 × 56 的背景上每 5 毫秒采样。使用 command/longterm/Compare-SettingsSearch.py 在 Qt Quick 6.10.2 软件渲染下按相同时刻核对。每段 150 毫秒，含首尾采样点。

| 主题 | 逐像素相同的帧 | 悬停差异像素样本 | 按压差异像素样本 | 聚焦差异像素样本 |
| --- | --- | --- | --- | --- |
| 浅色 | 85 / 93 | 53 | 0 | 42 |
| 深色 | 75 / 93 | 124 | 0 | 102 |

原始 RGBA 共 1,874,880 个像素样本，其中 321 个不同，最大单通道偏差 1。所有帧中心颜色一致，按透明度重新预乘后整张背景的差异为零。该统计不含文字、图标、光标、输入法、整窗及设备呈现时序。真实窗口的 searchResolvesRowAndScrolls 另验收清除按钮、输入焦点与跳到 Dock 预览圆角。

## 0.4.9 的设置导航

导航行按 [NexusNavRow](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavRow.qml) 用实际文字高度确定图标圆底尺寸，上下各伸出 1 dp，不再撑高整行。按 [NexusNavPane](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/NexusNavPane.qml) 只在选中行超出视口时滚动到可见边界。Android 15 在两种字号下核对行高、圆底尺寸和图文间距，另在四种密度下检查半透明背景。

参考 [Qt Quick 6.10.2 圆角几何](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/scenegraph/qsgbasicinternalrectanglenode.cpp) 和 [平滑着色器](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/scenegraph/shaders_ng/smoothcolor.vert)，按物理像素对角线计算边缘覆盖率，半透明底色不预先混入圆角。Compare-NavFrames.py 将 android-nav160 与 qt-nav138 在两倍密度下的 102 帧背景对照。半径与颜色共 1,632 字节一致，6,658,560 个像素样本内差异由 35,626 降至 8,636，最大单通道差值由 7 降至 1。此组不含文字、图标和按压态。

[VerticalFadeFlickable](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/VerticalFadeFlickable.qml) 的上下渐变各占视口的 20%，使用 300 毫秒 expressiveSlowEffects 曲线，内容无需滚动时取消遮罩。Compare-NavFade.py 比较 64 × 200 视口从顶部到底部的渐变，Qt Quick 使用 Direct3D 11，Android 使用 Bitmap Canvas。每 5 毫秒采样，61 帧曲线值共 488 字节一致，中心列 12,200 个透明度样本有 295 个不同，最大偏差 2。该测试不测量真实滚动帧率或全屏合成。

## 0.5.0 的详情页标题和返回按钮

0.2.3 的标题先行切换方式已替换。[ControlCenterWindow](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ControlCenterWindow.qml) 的独立标题只用于没有自带标题的页面。[账户](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AccountPage.qml) 和 [主题](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml) 等页面使用 [NexusPageBase](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/NexusPageBase.qml) 自带的标题。

Android 详情页现在把标题、返回按钮和正文放在同一容器内。旧页淡出 80 毫秒后替换整页，新页从相距 28 dp 的位置滑入并淡入 140 毫秒。淡出期间，返回按钮仍按正在显示的页面决定是否可见。桌面模式保留窗口操作按钮所需的右侧空间。

Android 15 的 pageTitleAndBodyMoveTogether 每 10 毫秒采样一次，核对账户与语言地区之间双向切换的 46 个时刻。检查标题内容、正文归属、共同容器的透明度与位移以及标题下方间距。bluetoothSubpageAndBackStack 检查 440 和 960 dp 下的返回行为。searchResolvesRowAndScrolls 在实际窗口中验证搜索跳转与定位。上述结果不包含与上游完整文字和图标画面的逐像素比对。

## 0.5.1 的概览壁纸

在「设置 → 窗口管理 → niri 工作区」打开「概览壁纸」。参照 [ShellPage](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ShellPage.qml) 和 [PersonalizationConfig](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml)，默认关闭，开启后跟随打开概览时的桌面图片。关闭跟随后可从已添加的本地图片中独立选择，也可使用默认壁纸。切换概览背景不改动桌面轮换列表。

支持裁切铺满、完整适配、拉伸铺满。默认裁切铺满。调暗和模糊为 0% 至 100%，默认均为 0%。饱和度为 0% 至 200%，对比度为 50% 至 200%，默认均为 100%。Android 12 及以上显示模糊选项。参照 [OverviewWallpaper](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/OverviewWallpaper.qml)，背景覆盖概览窗口并抵消前景缩放。Android 使用 RenderEffect 和颜色矩阵，未验证与 Qt MultiEffect 逐像素相同。

Android 15 的 overviewWallpaperControlsAndEffects、independentOverviewImage、stationaryOverviewWallpaper 分别验收开关与持久化、搜索、灰度与调暗、独立 PNG 加载、关闭时移除背景及 61 个进度点的缩放抵消。跟随模式在进入时取当前静态图，不在概览内同步视频、网页或轮换过程。视频、网页和已失效的独立图片使用默认背景。不读取应用窗口画面。尚未实现按显示器分配概览壁纸和上游着色器转场。

## 0.5.2 的动态概览背景

本版替换 0.5.1 中跟随模式只取进入时静态图的行为。「跟随桌面壁纸」开启时，视频与网页使用已有播放器和 WebView 的输出，不另开解码器或重新加载页面。概览开启期间，桌面切换壁纸也会更新概览。关闭跟随后仍可独立选择静态图片。

对应 [Nyxuri OverviewWallpaper](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/OverviewWallpaper.qml) 的来源更新。Android 12 及以上在硬件画布复用现有 [BlurTarget](https://github.com/Dimezis/BlurView/blob/version-3.2.0/library/src/main/java/eightbitlab/com/blurview/BlurTarget.java) 的壁纸绘制节点。该节点不含应用窗口、图标和概览层。动态来源沿用桌面缩放，静态图缩放设置不同时单独绘制图片。旧系统使用壁纸视图绘制路径，未在旧版设备验证动态输出。

Android 15 的 liveOverviewWallpaper 在同一次概览中依次切换视频、图片、网页。以 PixelCopy 读取窗口左侧距边缘 6 dp 处的一个像素，视频和网页均检测到青色与黄色，静态图片为品红色，退出后监听解除。测试仅确认画面变化和来源切换，不代表逐帧时序或上游着色器一致。

## 0.5.3 的按显示器概览壁纸

在「设置 → 窗口管理 → niri 工作区」开启「概览壁纸」和「按显示器设置概览壁纸」，再从「配置显示器」选择全局默认、主显示器或外接屏。关闭「跟随桌面壁纸」后可以单独选图。可分别指定图片和缩放，未指定的项目沿用全局值。「恢复全局壁纸和缩放」只移除所选显示器的独立记录。关闭按屏设置保留记录，重新打开后继续生效。

参照 [PersonalizationConfig](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml) 和 [WallpaperService](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/WallpaperService.qml)。主显示器单独识别，其他显示器按 Android 提供的名称匹配。同名外接屏共用记录。已从图片列表移除的选图回退到全局图，若全局图也已移除则跟随桌面。动态来源仍沿用桌面缩放。内部托管、镜像与网页壁纸使用的虚拟屏不列为配置目标。

按屏选择取决于实际承载概览视图的显示器。整屏镜像传输已合成的画面，接收端不再单独替换背景。Android 15 的 overviewUsesHostingDisplay 在 640 × 360 的独立虚拟显示器上使用 Presentation 承载真实壁纸视图，读取输出中心像素并核对显示器编号和缩放。独立配置为蓝图完整适配，关闭后为红图裁切铺满。overviewScreenOverrides 检查配置保存、图片和缩放分别继承及按屏重置，liveOverviewWallpaper 检查动态跟随。未验证物理外接屏及多台显示器同时运行完整桌面。

## 0.5.4 的壁纸显示模式

「壁纸 → 壁纸缩放方式」与「窗口管理 → 概览壁纸缩放」采用 [Nyxuri 通用选项](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml) 的顺序，支持拉伸铺满、完整适配、裁切铺满、双向平铺、纵向平铺、横向平铺和原尺寸居中。单向平铺时另一轴拉伸，原尺寸居中时超出视口的部分裁掉。旧版存储的 Crop、Fit 和 Stretch 保持有效。单屏概览也可以选用新增模式。

静态图以 [Qt 6.10.2 Image](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/items/qquickimage.cpp) 为参照，平铺从居中位置向外重复，裁切按整数源矩形取样。视频采样参照 [wp_fade.frag](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/shaders/frag/wp_fade.frag) 的坐标规则。网页仅调整背景样式，不复制网页中的脚本、视频或交互元素。程序绘制的波浪壁纸仍按视口生成。

Android 15 的 wallpaperFillModes 验证桌面和概览七种选项的保存与读回。Compare-WallpaperFill.py 使用 Qt Quick Direct3D 11 对照同一张 24 × 16 色块图片，在 96 × 80、密度 1、关闭过滤、黑底的条件下，七种模式共 53,760 个 RGBA 像素全部相同。首轮完整适配和裁切铺满分别有 764 和 4,080 个像素不同，修正原图尺寸和裁切取整后归零。videoWallpaperFillModes 仅在实际窗口输出中检查原尺寸与双向平铺的边缘和中心颜色。未验证所有密度、开启过滤时的采样、网页输出或视频逐帧一致。全景跨屏拼接和壁纸着色器转场仍未完成。

## 0.5.5 的图片壁纸转场

在「设置 → 壁纸」选择壁纸转场、缓动和时长。参照 [WallpaperTransitionSurface](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/WallpaperTransitionSurface.qml) 和 [PersonalizationConfig](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml)。新配置默认淡入淡出、正弦缓动、1000 毫秒。已有时长保留。滑块采用上游界面的 0 至 5000 毫秒、每步 50 毫秒。上游配置文件校验下限另为 150 毫秒，Android 保留运行时的 0 毫秒立即切换语义。系统关闭动画或选择无转场也会直接换图。

Android 13 及以上的硬件画布支持淡入淡出、擦除、圆形展开、条纹、光圈绽放、像素化和传送门。随机模式可选择参与的效果，全部取消时恢复完整集合。使用 Android RuntimeShader 独立实现遮罩，按当前视图尺寸取样。早期系统保留无转场和淡入淡出。旧图在淡入时保持不透明，连选时先完成当前过渡，再处理最后一个候选。切换到视频或网页时停止图片过渡。

Android 15 的 wallpaperTransitionOutput 用 PixelCopy 在 128 × 80 的红蓝图层间采集七种转场的中点，检查空间遮罩、亮度和淡入混合，另检查连选及立即切换。wallpaperTransitionPreferences 验收设置和时长读回。wallpaperEasingSamples 与 Compare-WallpaperEasing.py 对照 Qt 6.10.2，在 1000 毫秒内每毫秒取样。九条曲线共 9009 个单精度数，36036 字节相同。贝塞尔使用上游默认控制点，不含可拖动曲线编辑器。此结果不代表任意时长的实际显示时刻、独立概览转场或七种着色器整段画面逐帧相同。

## 0.5.6 的转场曲线编辑器

「设置 → 壁纸 → 转场缓动」可正向播放、暂停和反向播放。选择「贝塞尔曲线」后可拖动两个方形控制点、翻转、复制坐标或打开编辑窗口。输入四个坐标或 cubic-bezier(...)，终点固定为 (1, 1)。控制点纵坐标可越界，但整条曲线须留在单位方框内，横向不得折返。直接拖动在松手时提交，取消手势时恢复原值。编辑窗口中的修改需按保存才提交。切换预设后仍保留之前的自定义值。

参照 [BezierCurveEditor](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/BezierCurveEditor.qml) 的 14 dp 图内留白、120 段曲线、18 dp 命中距离和播放规则。宽窗图表最大 420 dp，控制栏宽 172 dp，内容不足 428 dp 时改为上下排列。自定义曲线反解使用 Cardano 方法，数值精度参照 [Qt 6.10.2 QEasingCurve](https://github.com/qt/qtbase/blob/v6.10.2/src/corelib/tools/qeasingcurve.cpp#L598-L846) 的立方根初值、单次 Halley 修正、三实根拟合和降阶阈值。

Android 15 的 editWallpaperCurve 验收拖动、取消、翻转、预设切换、坐标校验及保存，360 和 720 dp 原图为 test/longterm/curve167-360.png 与 curve167-720.png。editedWallpaperTransitionOutput 通过实际窗口红蓝淡入中点验证自定义曲线生效。editedCurveSamples 与 Compare-EditedBezier.py 在六条曲线上各取 1001 个时刻，6006 个单精度样本共 24024 字节相同。此结论不涵盖任意输入、编辑窗口缩放平移、翻转过程和整屏逐帧渲染。

## 0.5.7 壁纸曲线大画布

参照 [Nyxuri 的独立曲线编辑器](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/BezierCurveLayerEditor.qml) 和 [标准动画](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/Animations.qml)，用 Android Canvas 独立实现。壁纸设置中选择贝塞尔缓动，打开编辑器。方框标出时间和进度从 0 到 1 的范围。控制点可以在方框外，曲线本身必须留在框内，时间不能折返。拖动控制点时逐轴求可用范围，超限时二分 24 次。

- 默认单位长度取短边的 46%，限制为 140 至 280 dp。拖动空白区域平移，滚轮按 1.12 或 0.89 倍缩放，保持光标下坐标，单位长度限制为 48 至 720 dp。Android 另支持双指缩放。
- 在 80、160 和 320 dp 切换网格细度。曲线按 180 段绘制，两个控制点用 15 dp 方块表示，选中为 17 dp，命中半径 18 dp。默认第一个控制点的纵坐标为 1.19。
- 大画布沿曲线参数正放或倒放，全程 1000 毫秒，剩余时长最少 160 毫秒。翻转时四个坐标在 400 毫秒内按标准曲线 (0.2, 0, 0, 1) 插值。减少动态效果开启时直接显示终值。
- 重置视图保留草稿，底部重置恢复默认曲线，保存后才更新壁纸设置。Android 使用桌面 Material 对话框，保留常显坐标框和工具行，未复现浮动按钮的展开动画。

Android 15 的 editWallpaperCurve 验收通过。360 dp 内容区核对框外控制点拖动与取消、平移、鼠标锚点、重置、文字对比度和草稿，原尺寸绘制结果见 test/longterm/curve168-360.png。双指验收采用 720 dp 宽画布。模拟器报告 420 dpi，系统识别最小跨度 32 毫米，约 529 像素。最初测试的双指最大跨度仅 360 像素，未触发缩放。扩大手势后实测单位长度增加且画布中心不变，窄屏小跨度手势仍受系统阈值限制。未完成上游同条件画面或翻转逐帧核验。

## 0.5.8 曲线编辑窗口和浮动工具

参考 [独立编辑窗口](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/BezierCurveLayerEditor.qml#L715-L1039)，取代 0.5.7 的常显工具行。左上角按最多三位小数显示两个控制点，右上角依次是复制、保存、重置视图和关闭。长按重置视图可恢复默认曲线草稿。右下角加号展开后从上到下是播放、倒放、翻转和手动输入。左下角输入框的对勾只更新草稿，右上角保存才会写入设置。未应用的输入文本不会覆盖当前草稿。

主按钮距右下角 18 dp，边长 72 到 50 dp，加号旋转 45 度。操作高 50 dp、间距 4 dp，与主按钮相距 8 dp。使用 [快速空间动画](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/Animations.qml)，350 毫秒，控制点 (0.42, 1.67) 和 (0.21, 0.9)。展开从下往上各延迟 18 毫秒，收起从上往下各延迟 12 毫秒。保留超调，不对缩放或旋转裁剪。输入面板淡入 200 毫秒，缩放 400 毫秒。Android 在宽度小于 540 dp 时打开输入框会收起菜单，矮窗按高度缩小菜单。这两项是防止遮挡的适配。新增图标来自 [Google Material Icons](https://github.com/google/material-design-icons)，许可见应用 assets/licenses/material-icons/NOTICE.txt。

### 验收范围

Android 15 的 editWallpaperCurve 通过。360 × 468 dp 画布的原尺寸绘制结果为 test/longterm/curve169-360.png。验证展开、收起、窄窗输入框位置、草稿校验、翻转和保存。按 60 Hz 时间点取展开 26 帧、收起 25 帧，含首尾。test/longterm/curve169.bin 逐帧记录 Android View 的旋转、缩放及主按钮 120 × 120 像素透明度。command/longterm/Compare-CurveAction.py 以 Qt 6.10.2 QEasingCurve 计算变换，以 Qt Quick 在同样尺寸下绘制圆角矩形。测试通过设定时间点取帧，未测设备掉帧、真实输入延迟或上游整窗渲染。

| 比较量 | 展开 | 收起 |
| --- | --- | --- |
| 主按钮旋转和四个操作的缩放，单精度不同字节数 | 0 / 520 | 0 / 500 |
| 轮廓透明度不同像素采样数 | 7784 / 374400 | 7273 / 360000 |

第一轮变换差 89 字节，轮廓差 16426 个采样。改用双精度计算后再转为 Android 属性值，并保留亚像素边界。轮廓仍差 15057 个采样，不能认定整屏逐帧一致。

## 0.5.9 滚动平铺布局和新列标签

在桌面模式进入「设置 → niri 窗口管理 → 滚动平铺布局」。参照 niri 的 [布局选项](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/layout.rs) 和 [激活列时的视口计算](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/scrolling.rs#L575-L714)。

- 窗口间距从原有固定的 18 dp 改为默认 16 dp。滑块范围为 0 至 64 dp，同时控制行间距、列间距和工作区边距。上游允许更大值，Android 在设置中限制为 64 dp。VR 预览仍使用独立间距。
- 焦点列居中默认为不自动居中，保留已有滚动方式。选择始终居中后，首列和末列也可以移至工作区中央。选择相邻两列放不下时，焦点跨列才判断。以目标列和来向紧邻列为准，两列的总跨度加上两侧间距超过可用宽度才居中。浮动窗口不作为居中目标。
- 单列始终居中优先于上述策略。只计可见的平铺列，隐藏列和其他工作区不计入。修改间距或居中策略时重新计算当前布局，清除旧的工作区滚动偏移。
- 「列内标签 → 新列默认使用标签」只作用于新列。关闭时新列按行平铺。使用 Meta + W 可单独切换，自动布局不会覆盖手动选择。整列移动时沿用原显示方式。

Rust centering 的四个测试通过。Android 15 的 columnLayoutPreferencesAndFocus 通过真实设置控件修改四个选项，核对偏好和搜索，使用 1220 × 720 像素视口和 20 像素间距验证首列、超宽切换、再次布局和隐藏列。半宽单列的边界为 (320, 20) 至 (900, 700)，中心横坐标为 610。defaultTabsRespectManualOverride 在实际桌面创建两列四个窗口，检查默认标签、切换回平铺以及后续焦点变化。上述验收不覆盖 VR、多显示器和上游合成帧。

## 0.6.0 系统状态与诊断

在「设置 → 系统状态与诊断」查看模块、会话日志、资源采样、配置与路径及诊断。设置中搜索 RSS 可以跳到采样开关，启动器支持搜索诊断。布局按 [ShellPage](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ShellPage.qml) 和 [PreferenceInfo](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceInfo.qml) 独立实现。信息行左右留白 20 dp，上下 12 dp，图标 24 dp，间距 8 dp，数值右对齐，宽度不超过行宽一半。

- 模块状态反映打开页面时的桌面布局、概览壁纸、网络连接和蓝牙状态。网络已连接不保证互联网可用。蓝牙缺少权限时如实显示，不弹授权框。剪贴板历史未接入，不读取剪贴板。
- 会话日志仅保留当前进程最近 40 条固定类型事件，包括启动、前后台切换、主题、壁纸、布局、采样开关和导出结果。不收集应用窗口标题或文件名，不持久化上次会话。首帧准备完成取首个预绘制回调，不等于实际屏幕呈现时刻。
- 「显示资源占用」默认关闭。开启时立即读取当前进程的 /proc/self/status 和 /proc/self/stat，后续间隔 5000 毫秒，CPU 按两次采样的实际时间差和用户态、内核态时钟计数计算。首次 CPU 显示横线，单核满载为 100%，多核可以超过 100%。RSS 使用 VmRSS，按 1024 换算。退出或隐藏页面、关闭开关均撤销后续采样并清空本页基线。参照 [采样服务](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ShellControlService.qml) 与 [计数算法](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ShellSamplerMath.js)。
- 「导出脱敏诊断」原子写入应用私有 cache/diagnostics。成功后可点「复制诊断内容」手动复制同一份 JSON。导出只组装固定字段，不导出环境变量、绝对路径、配置内容、窗口标题、剪贴板或会话日志。格式参考 [ShellDiagnostics](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ShellDiagnostics.js)。Android 无独立 Wayland 合成器或对应的 IPC，未测时刻填 -1。配置使用 Android 偏好存储，不提供 TOML 合并。

验收包含 Rust 的状态解析、CPU 算法和部分读取失败三个用例。Android 15 的 diagnosticsSamplingAndExport 在实际桌面窗口启用采样，验证首次 RSS、第二次 CPU、切页清空、返回后基线重建、关闭开关，以及导出的字段、路径过滤和复制入口。测试未写系统剪贴板。原尺寸内容区为 test/longterm/diagnostics171.png，截取于导出前。不代表已和上游整页做同条件像素比较。

## 0.6.1 插件管理

「设置 → 插件」按 [Nyxuri 插件页](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/PluginsPage.qml) 的内置插件、第三方插件顺序呈现。复用项目现有的分组、开关、行反馈和启动器搜索。内置提示卡使用 [Google Material Icons verified_user](https://github.com/google/material-design-icons/blob/master/src/action/verified_user/materialicons/24px.svg)，Apache 2.0 许可，转换为可着色的 24 dp 矢量图。

- 内置六项对应顶栏、Dock、底栏、桌面卡片、领航工作台、niri 滚动平铺。关闭 Dock 会移除桌面上的 Dock 并释放工作区预留位置。桌面卡片开关控制卡片和 Android 小组件所在层的可见性，不删除卡片或取消系统绑定。关闭 niri 滚动平铺将使用自由窗口。移动模式中仅桌面卡片立即适用，其余开关调整桌面模式偏好。
- 点击单个模块的「恢复默认配置」，确认文字和图标会在原位替换，再点一次才重置。切换到其他模块的重置操作会撤销上一个待确认状态。保留通知名单、固定应用、工作区名称及卡片内容。
- 第三方列表只读取已提交的共享插件。启停与安装、回退共用互斥锁，状态变更通过已有通知机制同步给 hegimi 和网页宿主。卸载需要二次确认，会永久删除当前插件与备份。若记录在确认前变化，拒绝旧确认，重新显示最新状态。
- 「安装与管理插件」打开现有 hegimi 插件管理器，继续使用本地 JSON、ZIP 和已有网络来源的包校验与试运行。Android 不执行 Nyxuri 的 QML 插件，未提供对任意 Git 仓库的直接安装、上游目录浏览或 Git 更新检查。

Android 15 上 pluginControlsAndReset 验证了搜索、顶部 Dock 占位释放、卡片层隐藏与恢复、单项二次确认，以及 Dock 重置不改变顶栏高度和卡片开关。内容区原尺寸见 test/longterm/plugins172.png。sharedToggleVisibility 和 staleUninstallDoesNotRemoveReplacement 使用隔离的测试插件，验证共享列表、过期确认拒绝及当前版本与备份移除。未操作用户插件，未验证联网安装、真实第三方脚本运行、跨宿主实时刷新或上游整屏逐帧效果。

## 0.6.2 从设置安装共享插件

在「设置 → 插件 → 第三方插件」展开「安装插件」。可以输入公开 GitHub 仓库主页、以 .git 结尾的 GitHub HTTPS 地址或插件包的 HTTPS 直链，也可以点文件夹选择本地 JSON 或 ZIP。仓库默认分支的根目录应包含 Androiddesktop 格式的 manifest.json，可同时提供 panel.html 和 main.js。仓库必须是可信来源，不能直接运行 Linux QML 插件。

- 公开仓库通过 [GitHub 归档接口](https://docs.github.com/en/rest/repos/contents#download-a-repository-archive-zip) 获取默认分支。只去掉归档最外面的一层目录，拒绝不同仓库根目录混在同一个压缩包的情况。普通 ZIP 仍要求清单在顶层。沿用既有 2 MiB 压缩包和解包大小限制、工具名检查以及只允许 HTTPS 的下载链路。
- 「安装后启用」默认开启。启用时由 hegimi 先验证候选再激活，失败时沿用原有回退流程。关闭时只校验并保存为停用，不提交脚本给运行时。不保存来源网址。插件标识与已安装记录相同时先显示前后版本，只有再次确认才提交。修改输入或开关会使确认失效。
- [插件安装表单](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/PluginsPage.qml) 和 [紧凑输入框](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/PreferenceInput.qml) 是布局基准。输入框宽度上限 250 dp，高 34 dp。Android 额外保留文件选择按钮。聚焦时边框从 1 dp 增至 2 dp，使用 200 毫秒效果曲线，清除按钮淡入 150 毫秒。
- 这不是通用 Git 客户端。不支持 SSH、私有仓库授权、其他 Git 服务的仓库克隆、本地目录导入和自动检查远端版本。可通过手动再次选择同一插件包更新。

Android 15 的 settingsPluginInstallLifecycle 使用真实设置面板和 hegimi 宿主，以测试回调代替系统选文件操作。检查输入框高度和宽度上限、清空禁用安装、取消、停用安装不启动宿主、二次确认前旧版保留、替换后运行时激活、从设置停用后运行时移除。样本只含主题颜色，无脚本。githubPluginArchive 通过仓库地址转换、单目录解包、混合根目录和深层文件拒绝。原图为 test/longterm/install173.png。测试只读模拟器曾在低存储下回收测试包，移到应用私有文件目录后通过。另观察到 ShellCoreMain.runRelay 连接被拒的独立进程日志，未对特权通道作通过声明。桌面端请求归档地址返回 302 后为 ZIP，未验证 Android 联网安装、浏览器和其他网页窗口刷新、系统文件选择交互或与上游逐帧画面一致。

## 0.6.3 概览壁纸转场与分段按钮

在「设置 → niri 窗口管理」启用概览壁纸后，可单独选择概览的转场类型。壁纸页也有跳转入口。默认淡入淡出。参照 [概览背景层](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/OverviewWallpaper.qml) 和 [配置](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml#L198-L214)，桌面和概览分别保存效果，共用时长、缓动和随机候选。任一已启用的背景使用随机模式时，壁纸页都能修改候选范围。单项还原不改另一处选择。

跟随桌面图片时复用解码后的位图，单独执行概览的缩放和转场，不采集桌面窗口，也不对桌面合成中的中间帧再做一次转场。概览转场期间只保留最后一次待切换图片，退出释放旧图和回调。模糊施加在合成结果上。视频和网页仍复用实时图层，切入和切出动态来源时直接切换。Android 13 及以上硬件加速时提供七种效果及随机、无转场，旧系统提供淡入淡出和无转场。Android 的背景随概览窗口挂载，不像上游那样在独立 Wayland 层常驻，概览关闭期间不播放切换动画。

[转场选择区](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/WallpaperPage.qml#L805-L838) 使用两行 [分段按钮](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/StyledButtonGroup.qml)。首行五项、次行四项。按钮高 40 dp，间隔 4 dp，文字两侧共留 24 dp。按下增加 10 dp 宽度并缩至 0.97。300 毫秒形状动画使用 Qt 6.10.2 的双段 emphasized 曲线，色彩过渡为 200 毫秒。窄窗允许横向滚动。settings-motion.dat 末尾追加 301 个双精度采样和长度字段，新增 2412 字节，已有部分逐字节不变。

Android 15 验收共七项。wallpaperTransitionPreferences 验证两处选择和单项还原。transitionSegmentLayout 检查布局、按压尺寸、缩放和九项文字像素，原尺寸见 test/longterm/effects174.png。overviewTransitionOutput 在桌面转场关闭时用 PixelCopy 分别读取七种效果的中间帧，检查颜色范围、最后请求、退出清理。wallpaperTransitionOutput 检查复用后的桌面输出。overviewWallpaperControlsAndEffects、independentOverviewImage 和 liveOverviewWallpaper 分别覆盖颜色处理、独立位图及视频与网页来源切换。中点检查不能证明 Qt 与 Android 的整段动画逐帧相同。

## 0.6.4 壁纸转场逐帧核对

以 [Nyxuri 的原始 QSB 着色器](https://github.com/ech678/Nyxuri/tree/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/shaders/qsb) 为参照。测试用的 [纹理输入](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/WallpaperTransitionSurface.qml#L286-L306) 使用 Qt Quick ShaderEffectSource，不用普通 Item 图层替代。两者对像素块中心处的插值不同。Android 使用原生 AGSL，不打包上游 QSB。

- 条纹在各自的延迟之后再次缓动，修复条纹过早或过迟扫过部分区域的现象。
- 像素化遇到不完整的末行、末列时，按填充模式在平铺方向回绕，非平铺模式中超出纹理的采样点填黑。保留相邻像素插值。
- 淡入淡出按最接近的 8 位透明度取整，减少 Android 直接截断的偏差。

### 测试条件和结果

Qt Quick 6.10.2 使用 D3D11，Android 15 只读模拟器用 PixelCopy 抓取实际窗口。两端均为 64 × 40 像素，旧图纯红，新图为蓝与青色交替的 8 × 5 像素方块，裁切铺满。时长 1000 毫秒，线性进度，60 Hz 时间点取最接近的毫秒，包含首尾。固定角度 37 度、条纹 11 条、方向 1、圆心 (0.375, 0.625)，光圈按上游固定居中。通过设置进度并等到提交后取帧，不是屏幕录制，不评价掉帧或触摸延迟。

| 效果 | 存在差异的帧数，共 61 帧 | 不同像素采样数 | 不同 RGBA 字节数 | 最大通道差 |
| --- | ---: | ---: | ---: | ---: |
| 淡入淡出 | 6 | 12903 | 19406 | 3 |
| 擦除 | 4 | 160 | 200 | 1 |
| 圆形展开 | 19 | 145 | 194 | 1 |
| 条纹 | 48 | 1734 | 2253 | 1 |
| 光圈绽放 | 10 | 66 | 80 | 1 |
| 像素化 | 8 | 18201 | 19293 | 1 |
| 传送门 | 12 | 72 | 93 | 1 |

427 帧共 4372480 字节，不同 41519 字节。淡入淡出的不同字节数由 173006 降到 19406。像素化的最大通道差从 217 降到 1。仍有淡入淡出首帧的 40 个边缘像素通道差超过 1，未证实原因。没有对其他几何参数、铺图模式、多种屏幕尺寸、整屏、90 Hz 和 120 Hz 做同等验证。

### 复现资料

取上述固定提交的 wp_*.frag.qsb 放在 test/shortterm，按工程规则创建测试文件。用 command/longterm/Compare-WallpaperFrames.py 的 render 模式生成 test/longterm/wallpaper175-qt.rgba。Android 的 wallpaperFrameSequence 生成 wallpaper175.rgba，导出为 test/longterm/wallpaper175-android.rgba。compare 模式对照所有效果。此次初次取帧已经包含条纹缓动修正，随后只复验发生变化的淡入淡出和像素化，wallpaperEdgeFrames 输出 test/longterm/edges175.rgba，edges 模式用这两组新帧替换初次采样对应的两组。所有文件未缩放、未压缩，RGBA 每通道 8 位。

## 0.6.5 顶部空工作区和编号往返

在「设置 → niri 窗口管理 → niri 工作区」中启用，两项默认均关闭。

- 「顶部保留空工作区」对应 [empty-workspace-above-first](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs#L664-L694)。有窗口或名称时，首尾都保留空位。在顶部空位放入窗口或为它命名后，顶部再补一个空位。全部无窗口且无名称时合并为一个，Android 保留当前工作区的标识。停用时如果仍在顶部空区，会等离开后再回收。
- 「再按编号返回上次工作区」对应 [workspace-auto-back-and-forth](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/input/mod.rs#L1893-L1917)。按当前工作区的数字快捷键返回上一个仍存在的工作区。没有历史记录时保持不动。移动窗口或整列的数字键不触发往返。
- 编号是显示位置，不是稳定标识。启用顶部空位后，原第一个有窗口的工作区显示为 2，焦点、名称和窗口仍属于原工作区。概览和管理器均不允许把非当前的无名备用空区作为工作区重排的来源或目标。仍可把窗口移入空位或为其命名。
- 概览缩略图按实际窗口比例布局，缩略图区完整容纳内容。移动按钮在标题旁，不再盖住窗口右上角。Dock 继续使用原有裁切方式。

Rust 的七项工作区用例覆盖首尾补位、全部清空、关闭开关、命名保留、重排、历史和插入目标。Android 15 的 dynamicWorkspaceEdgesAndReturn 验收真实设置开关、三指下滑到顶部、按当前编号返回、窗口焦点、整列发送不触发往返、命名后重新读取保存的工作区顺序、概览和关闭开关。重新读取使用新建的工作区对象，未重启操作系统。evictedAndClearedFramesRestoreEachWindowsIcon 检查 Dock 仍按原方式裁切并在缓存回收后恢复图标。概览全行原图与预览局部见 test/longterm/workspaces176.png、test/longterm/workspaces176-preview.png。未验证多显示器或与 niri 合成器逐帧画面一致。

## 0.6.7 账户资料和网络状态

账户页右侧按钮显示当前默认网络，点击进入网络设置。只更新图标、名称、连接详情和无障碍说明，不因信号波动重建设置页面。未连接时只留一行，正在认证时显示连接中的目标。等待系统批准添加网络不算正在连接。无线网络的名称或安全类型被系统隐藏时，使用通用名称或连接说明。Android 的 VPN、移动网络、需登录网络和未验证互联网连接有各自的提示。

参照 [AccountPage](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AccountPage.qml)、[AccountProfileHeader](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/AccountProfileHeader.qml) 和 [NetworkService](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/NetworkService.qml)。信号图标的六档分界点为 17、33、50、67、83，必须严格大于分界点才升档。使用 Android 的 WifiManager 将 RSSI 映射为 0 至 100，无法保证与 Linux 同一接入点的测量值相同。图标见 [Google Material Design Icons](https://github.com/google/material-design-icons/tree/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7)，来源清单及许可随应用分发。

按钮高度 48 dp，图标 20 dp，文字宽度上限 180 dp。悬停和聚焦的目标透明度为 0.5，按下为 0.7。按 [StateLayer](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/StateLayer.qml) 对单层做 150 毫秒过渡。封面与头像在目标状态未改变时不再反复启动动画。设备、运行时间图标使用固定的起始位置，英文资源补齐运行时间单位。

### 账户页验收

Android 15 只读模拟器在 240 dpi 下通过 SettingsStateConsistencyTest 的两项验收。accountNetworkStatesAndMotion 检查 101 个信号输入、离线单行、认证目标、320 和 800 dp 布局及点击跳转。liveAccountNetworkRefreshDoesNotReplaceHeader 在挂载的设置窗口注册系统监听，传入当前默认网络的真实能力回调，检查旧状态被替换、账户卡对象不变和移除窗口后注销。未切换真实外部网络、未连接 VPN 或验证运营商服务。

控件验收会把渲染样本写入应用私有目录 files/account178.bin。将其导出到 test/longterm/account178.bin 后，运行 python command/longterm/Compare-AccountNetwork.py 即可与 test/longterm/AccountNetwork.qml 对比。资料卡原图为 test/longterm/account178.png，Studio 是指定样本名称。对照程序使用 Qt Quick 6.10.2 软件渲染，按上游参数单独绘制网络按钮状态层。Android 也用软件画布绘制真实按钮背景，双方使用相同的 216 × 72 像素画布、底色 #2B2930 和叠加色 #4A4458。每段单独取首尾帧，包含重复的状态边界。

| 采样速率 | 悬停、按下、松开共计帧数 | 透明度双精度字节不匹配的帧 | 差异像素字节 |
| --- | ---: | ---: | ---: |
| 60 Hz | 30 | 0 | 0 |
| 90 Hz | 45 | 0 | 0 |
| 120 Hz | 57 | 0 | 0 |

首轮最大通道差为 8。复用 Qt 圆角覆盖数据，并分开计算前景预乘和背景衰减后，8,211,456 个像素字节均相同。只验证该尺寸和色对的背景状态层，不含原生水波纹、内容、屏幕合成、实时帧调度或完整 Quickshell 页面。

## 0.6.8 蓝牙设备和账户壁纸

在「设置 → 账户」开启蓝牙并授予附近设备权限后，已配对设备按名称排列。耳机、键盘、鼠标、手机与其他设备用不同图标。行尾可连接或断开，更多菜单提供取消配对。取消配对需要再确认设备名。也可以从「设置 → 蓝牙」打开已保存设备的详情页查看地址和系统反馈。

控件参照 Nyxuri 的 [AccountPage](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/AccountPage.qml)、[ActionButton](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/ActionButton.qml) 和 [IconButton](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/IconButton.qml)。左右边距 20 dp，上下 12 dp，间距 8 dp，设备图标 24 dp，主副文字分别 14 和 11 sp。按 Metrics 的 0.85 比例，操作高度为 34 dp，文字按钮最小宽度 64 dp。字体保留 Android 系统缩放。危险操作保留二次确认。

直接管理使用当前已授权的 CORE。只允许对系统已配对且地址相符的设备提交操作。调用权限和返回值参考 [Android 蓝牙模块的 BluetoothDevice](https://github.com/LineageOS/android_packages_modules_Bluetooth/blob/lineage-22.2/framework/java/android/bluetooth/BluetoothDevice.java)。Android 12 以前、系统接口不兼容、权限不足或 CORE 不支持时，请求失败后提供系统蓝牙设置入口。系统已受理不表示操作成功。连接状态来自已配对设备查询和 Android 广播。无法读取初始连接状态时先显示已配对。

账户壁纸缩略图按 [NexusStyle](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/NexusStyle.qml) 使用 12 dp 圆角和 2 dp 选中描边。账户页和壁纸设置复用后台解码。视频显示首帧，HTML 使用网页图标，不加载网页。封面跟随桌面时支持读取本地视频首帧和最近缓存的网络图像。首帧不代表实时播放，缓存也不保证与正在切换的桌面帧相同。

### 蓝牙与壁纸验收范围

Android 15，240 dpi。pairedControlsAndConfirmation 用模拟连接和断开广播检查不同设备的状态、连接和断开按钮回调、忙碌禁用、280 dp 窄窗排布、更多图标中心像素、主色和确认对话框的取消与确认回调。使用非法地址验证客户端与 CORE 均拒绝提交。没有向任何已配对设备发送指令。没有验证真实蓝牙权限、外设状态、菜单弹出定位或不同厂商的系统接口。

accountWallpaperVideoAndGrid 使用生成的 MP4、内置波浪和 HTML 地址，检查真实首帧颜色、卡片角落透明、使用壁纸的无障碍说明、选中描边、点击回调以及 600 dp 三列和 640 dp 六列。原图为 test/longterm/paired179.png 和 test/longterm/grid179.png。未对整个账户页或设备按钮做上游逐帧像素一致声明。

## 0.6.9 焦点跟随鼠标

在桌面模式打开「设置 → niri 窗口管理 → 指针与焦点」。默认仍用点击聚焦。开启「焦点跟随鼠标」后，指针进入另一扇窗口时切换焦点，浮动窗口保持原来的叠放顺序，点击仍可将其置顶。仅在同一窗口内移动，不会抢回由快捷键切走的焦点。鼠标按键拖动、触摸滑动、概览、标签指示条和其他工作区中的窗口不参与悬停切换。设置搜索也接受 focus-follows-mouse 和 max-scroll-amount。

「限制自动滚动」默认关闭。打开后，按窗口工作区宽度的百分比限制切换焦点所需的水平位移。比如宽度为 1000 像素，设为 50% 时允许移动 500 像素，超过 500 像素则保留当前焦点和滚动位置。设为 0% 只切换无需滚动的窗口。这个上限不影响点击和键盘操作。

参照 niri 的 [指针入口](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/niri.rs#L7657-L7712)、[工作区限制](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/mod.rs#L1531-L1564) 和 [滚动量计算](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/scrolling.rs)。由现有 Rust 布局计算目标位置，包括负偏移和列居中，按整数交叉相乘判断是否超出百分比，超出则不提交新状态。Android 的 [ViewGroup](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/view/ViewGroup.java) 在离开子窗口时可能向旧窗口补发一次移动事件。只接受命中窗口内部的事件，并按最新布局重新判断前一个指针位置。

当前范围为单个 Android 桌面工作区内的托管窗口。内部模态对话框打开时不切换，保留 Android 的对话框输入约束。未实现 Wayland 输出间的焦点路由或独立图层协议。系统未投递到桌面 Activity 的外部应用和硬件指针事件不在此路径内。

### 指针验收与搜索定位

Android 15 的 pointerFocusScrollContract 调用实际布局，检查 1000 像素工作区中的 500 像素边界。49% 拒绝并保持整个原生状态数组逐项不变，50% 允许。另覆盖 0% 下无位移切换、负偏移居中、隐藏窗口和中英文搜索索引。pointerFocusWindowEntry 打开设置更改两项开关并读回配置，向两个真实重叠的托管窗口注入 Android 悬停事件，检查触屏和按住鼠标键时不抢焦点、悬停不置顶、显式激活后置顶、返回另一窗口和窗口内部移动不抢回焦点。未接入真实外设，未验证硬件键盘在所有外部应用中的路由。test/longterm/pointer180.png 是发现定位高亮半径差异时的中间版本局部图。

更正 0.2.4 的高亮半径记录。[SettingsSearchAnchor](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/SettingsSearchAnchor.qml) 使用独立圆角，[Metrics](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/Metrics.qml) 的 cornerM 为 17 乘 0.85，换算为 14.45 dp。Qt 6.10.2 软件渲染在物理像素下向下取整。填充为主色 10%，边框为主色 38%，按 200 毫秒线性淡入、900 毫秒停留、200 毫秒线性淡出。不同于按偏好行外形裁切的状态层。

searchHighlightFrames 在深色实底上绘制实际 Android 高亮，将 files/reveal180.bin 导出至 test/longterm 后运行 python command/longterm/Compare-SearchHighlight.py 即可对照独立的 Qt Quick 图元。画布 240 × 112，1 dp 对应 2 像素。这是受控时刻的渲染，未测量实时显示延迟。

| 速率 | 高亮采样帧数 | 完全相同帧数 | 差异像素字节数 | 最大通道差 |
| --- | ---: | ---: | ---: | ---: |
| 60 Hz | 79 | 2 | 419791 | 24 |
| 90 Hz | 118 | 2 | 850215 | 24 |
| 120 Hz | 157 | 2 | 838359 | 24 |

只修正缩放时，第一轮的最大通道差为 68。对齐物理半径的取整及描边路径后，38,062,080 个像素字节中的差异数由 2,284,619 降至 2,108,365。每档仅首尾透明帧完全一致，淡入淡出的颜色混合与圆角抗锯齿仍不相同。上述数量不能用于推断整页的相似程度。

## 0.7.0 窗口焦点环

桌面模式下进入「设置 → niri 窗口管理 → 窗口焦点环」。默认开启，宽度 4 dp，显示在焦点窗口外侧，不占用应用内部空间，不拦截点击。桌面失去输入焦点后切换到非活动色。关闭焦点环不影响窗口焦点、键盘和鼠标行为。全屏展开时使用同一段窗口弹簧进度淡出，退出全屏时恢复。独立的内部模态对话框及贴边最大化窗口不绘制额外外环。

可选 niri 配色、Material 主题色或自定义颜色。niri 的活动色为 #7FC8FF，非活动色为 #505050。自定义颜色使用六位十六进制输入，保存会自动切换到自定义配色。渐变默认关闭，开启后可设置角度。0 度朝上，90 度向右，180 度向下。默认以窗口为参照，开启「相对工作区渐变」后，颜色固定在工作区坐标中。Android 在未指定自定义颜色时，为可选渐变使用 #FFC87F 作为终点。宽度可调范围 1 至 16 dp。

参数依据 [niri 外观定义](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/appearance.rs#L232-L260)、[焦点环外扩](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/focus_ring.rs)、[窗口过渡](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/tile.rs#L540-L558) 和 [渐变轴投影](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/render_helpers/border.rs)。Android 使用现有窗口变换矩阵和内容圆角，在窗口层背景绘制。默认色值可直接核对，抗锯齿、阴影和透明合成仍取决于 Android 渲染后端。没有接入 Wayland 的窗口紧急状态或 Oklab 等色彩空间。

### 焦点环验收

Android 15 的 focusRingOptionsAndPixels 覆盖默认开关、颜色、角度、保存与重读、自定义配色、设置搜索、窗口与工作区两种渐变参照。按 1、1.5、2、3 倍密度绘制活动和非活动状态，检查穿过中心的整条横向扫描线，要求窗口内侧和环外像素保持透明。focusRingManagedWindow 在实际设置窗口切换开关及渐变，确认窗口边界不变，切换同列标签后检查圆环归属与旧标签隐藏状态，并检查进入和退出全屏后的透明度。第一轮发现透明外框的半径与实际内容层不同，修正后在 2400 × 1080 截图直边与左上圆角内均读到默认活动色。原图见 test/longterm/ring181.png 和未缩放局部 ring181-corner.png。未验证真实多显示器及上游合成器的全程逐帧画面。

### 搜索高亮透明图层和底图合成

0.6.9 的对照程序将采样毫秒数除以 1300 后交给 Qt AnimationController，反算并截断会让第 58、111、183 毫秒的部分采样偏早一毫秒。现将控制器定位在对应毫秒内并断言 Qt 透明度与预期时刻一致。同一旧 Android 样本在修正后的时间轴有 2,086,042 个实底像素字节不同，最大通道差为 24。此数字是修正后的比较基线，旧表保留当时读数。

当前 Android 高亮使用已有 Qt 6.10.2 圆角覆盖数据，预先计算描边和内部填充的覆盖率。直边在当前透明度下计算源色，圆角先计算图元的预乘色，再施加透明度。以实际目标行的 ViewOverlay 取样，不使用参考帧替换运行时图层。SettingsStateConsistencyTest.searchHighlightFrames 将每帧实底 ARGB 和透明预乘 RGBA 写到 files/reveal181.bin.gz。将文件导出至 test/longterm 后运行 python command/longterm/Compare-SearchHighlight.py。

| 采样速率 | 透明层完全相同帧数 | 合成后完全相同帧数 | 合成差异字节数 | 合成最大通道差 |
| --- | ---: | ---: | ---: | ---: |
| 60 Hz | 79 / 79 | 2 / 79 | 56,275 | 1 |
| 90 Hz | 118 / 118 | 2 / 118 | 85,952 | 1 |
| 120 Hz | 157 / 157 | 2 / 157 | 110,781 | 1 |

在 240 × 112、每 dp 对应 2 像素、主色 #D0BCFF、底色 #211F26 下，透明图层的 38,062,080 个预乘 RGBA 字节一致。实底合成后，角落仍有 253,008 个字节相差 1，其余区域一致。只比较软件画布上此尺寸、配色和时间序列，不涵盖硬件合成、其他密度或整个设置窗口。

## 0.7.1 平铺窗口拖放

桌面模式使用滚动平铺时，按住窗口顶部的短手柄或标题栏文字区域拖动。移动距离不足 256 dp 时窗口有阻力，松手后回位。达到阈值后开始调整位置。指针越靠近两列之间的缝隙，越容易建立新列。移到同列上下方或两行之间可插入该列。拖入标签列后移动的窗口成为当前标签。拖出当前标签可分离为独立列。单击手柄仍打开操作菜单，浮窗仍按原来的自由移动方式处理。

松手前只展示候选布局，不提交源窗口的新列和行号。按 Esc 或收到手势取消时恢复布局。工作区切换、全屏及其他布局更新也会结束当前拖放。涉及其他工作区的移动仍通过原有概览和窗口菜单完成。当前拖动目标限于同一工作区内的平铺窗口，不包含概览中的跨工作区悬停切换。

在「设置 → niri 窗口管理 → 平铺拖放」可单独关闭拖动或插入提示，调整边缘滚动的触发宽度、延迟和最大速度。宽度设为 0 可关闭边缘滚动。默认值为 30 dp、100 毫秒和每秒 1500 dp。滚动速度随指针进入边缘区域的深度线性增大。

依据 [niri 交互移动](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/mod.rs#L4027-L4254)、[插入点](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/scrolling.rs#L836-L900)、[预览矩形](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/scrolling.rs#L2527-L2633)、[插入提示配色](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/appearance.rs#L580-L595) 和 [边缘手势](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/niri-config/src/gestures.rs#L33-L48) 实现。列间和行间的距离相等时优先新建列。新列预览宽 300 dp，首尾插入高 150 dp，中间插入高 300 dp，提示色为 RGBA(127, 200, 255, 128)。拖出后逐渐变为 75% 不透明，松开时用刚度 800 的临界阻尼弹簧恢复。Rust 接收稳定的窗口 ID 和相对位置，正式落位时先检查源与目标是否属于可操作集合。

### 平铺拖放验收范围

Rust 四项用例通过，覆盖间隙中心、首尾边界、滚动偏移、标签上下半区及相等距离判定、行重排、合并拆列、隐藏目标和最小化行保留。Android 15 的 NiriTileDragTest.handleDragAndDrop 在实际设置窗口切换插入提示，向托管测试窗口的可见标题栏注入触摸事件，检查阈值内阻力、拖出透明度、取消和 Esc 恢复、左侧边缘滚动、合入标签、拆出新列、焦点及松开后透明度恢复。原尺寸截图为 test/longterm/drag182.png，Notes 是测试窗口。未验证多显示器、跨工作区边缘切换、独立硬件触控板或与 niri 上游合成器的逐帧像素相等。

## 0.7.2 概览跨工作区拖放

打开概览，长按窗口卡片拖动。拖到另一张平铺窗口卡片的上方或下方，松手后将窗口放进目标列对应行。拖到左侧或右侧会在目标列旁边建列。落到空工作区或工作区行的空白处，按普通跨区移动处理。拖入两行间的空隙会在该处插入工作区。移动当前标签时，源列保留相邻标签，目标是标签列时选中刚移入的窗口。拖动预览时不修改窗口归属，取消拖动不会提交落位。

默认情况下，松手后概览保持打开，桌面不切到目标工作区，可以继续整理。关闭「设置 → niri 窗口管理 → 概览拖放 → 松手后保留概览」后，按原有的「移动后切换工作区」设置处理。窗口菜单、工作区编号拖动和键盘操作仍沿用各自的入口。

对照 [niri 概览工作区手势](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs#L1891-L1917)、[边缘速度计算](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs#L1975-L2047)、[落位与间隙](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/monitor.rs#L1618-L1666) 和 [放下时的焦点规则](https://github.com/niri-wm/niri/blob/87b894424e1e190517690de099542679a0eddb97/src/layout/mod.rs#L4254-L4509)。上下边缘滚动仅用于概览。触发范围默认为 50 dp，延迟为 100 毫秒，最大速度为每秒 1500 个逻辑单位，按 1500 个逻辑单位跨越一行及概览缩放比例换算。设为 0 dp 可关闭。左右边缘滚动复用平铺拖放参数。安卓端按实际卡片高度计算距离，保留每帧的小数部分。

### 概览拖放验收

Android 15 只读模拟器使用 2400 × 1080 屏幕。NiriTileDragTest.overviewPlacementAndWorkspaceGaps 经 UiAutomation 注入长按、移动、松开和取消事件。检查左侧新列提示、上方合列、跨区标签选择、拖放后概览保留、再次拖到两行之间新建工作区、源标签恢复、底部滚动及取消后窗口归属不变。拖动时临时隐藏源卡片，预览使用自身 75% 不透明度，标题下的文字会跟随落点改变。原图 test/longterm/overview183.png 捕获的是左侧新列预览。closeOverviewAndFollowEmptyDrop 通过设置开关关闭保留概览，调用实际落位回调将窗口送入空工作区，检查退出、焦点、可见性、末尾补位与英文配置名搜索。

未用硬件触控板或跨显示器拖动。概览以卡片代表窗口，提示占目标对应方向的三分之一，不能据此认定与上游原生合成场景等像素。未逐帧核验系统拖影或超宽工作区横向滚动。

## 0.7.3 主题配色

在「设置 → 主题 → 配色方案」中，选用壁纸或自定义颜色时，可在取色按钮下方选择九种方案。默认「内容」沿用先前种子色配色算法。切换到 Android 系统动态色会隐藏这两行，切回来恢复原选择。Android 11 以下没有所用资源加载接口，不显示这两行。

逐项核对了 [Nyxuri 方案表](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/services/PersonalizationConfig.qml) 和 [中文翻译](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/i18n/zh_CN.toml)。九个存储标识和各九个中英文名称共 27 项字符串相同，包括原译「音色斑点」。[主题页](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/settings/ThemePage.qml) 上排五项，下排四项，靠左排列。窄窗口每排独立横向滚动。

复用壁纸过渡控件，按 [StyledButtonGroup](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/StyledButtonGroup.qml) 设高 40、间距 4、内角 6、外角 20、按压增宽 10、缩放至 0.97。缩放使用 400 毫秒，宽度和圆角使用 300 毫秒，颜色使用 200 毫秒。图标取自 [Material Icons colorize](https://github.com/google/material-design-icons/blob/master/src/image/colorize/materialicons/24px.svg)，Apache 2.0。

颜色通过 [Material Components 1.13.0 的资源覆盖机制](https://github.com/material-components/material-components-android/blob/1.13.0/lib/java/com/google/android/material/color/DynamicColors.java) 写入主题。九种变体使用该版本库组内部接口，升级依赖时需核对兼容性。Android 继续使用本项目的壁纸取色，不启动 matugen。没有将 Android 与 matugen 的整套颜色输出、字体栅格、按压逐帧画面视作相同。

Android 15 模拟器通过 SettingsStateConsistencyTest.themeSchemeSelection。固定种子色 #6750A4，浅色和深色各检查九种变体、四个色彩角色组成的色板差异。逐个点击九个按钮核对持久化，再启动主界面，验证彩虹方案实际主色与表面色。中文控件在 720 dp 页面宽度下无省略，取色标题对比度至少 4.5，图标占位 18 dp。原始局部渲染见 test/longterm/theme184.png，不含系统窗口。

## 0.7.4 分段按钮短按

主题配色和壁纸过渡共用的分段按钮现在分别控制宽度、圆角、缩放、底色和文字色。松手选中时，圆角继续原来的 300 毫秒动画。缩放按 400 毫秒的曲线逐毫秒采样。颜色动画按 [Qt 6.10.2 的 QColor 插值规则](https://github.com/qt/qtbase/blob/v6.10.2/src/gui/animation/qguivariantanimation.cpp) 截断通道值。

在 240 dpi 模拟器运行 SettingsStateConsistencyTest.segmentPressFrames，按下中间的未选按钮，100 毫秒时松开并选中，记录至 500 毫秒。用 command/longterm/Compare-Segments.py 读取 test/longterm/segments185.bin.gz，按上节 StyledButtonGroup 的参数在 Segment185.qml 中重放。两端使用相同的 Android 起止宽度和主题色。采样时间由测试指定，不代表设备实际刷新率。

| 采样频率 | 帧数 | 五项参数不一致的帧数 | 透明度不同的像素累计数 | 差异像素中心距轮廓最远值 |
| --- | --- | --- | --- | --- |
| 60 Hz | 31 | 0 | 7692 | 0.838 px |
| 90 Hz | 46 | 0 | 11528 | 0.899 px |
| 120 Hz | 61 | 0 | 15317 | 0.869 px |

双方均完全不透明的背景像素一致。138 帧背景均有边缘差异。未比较文字绘制、整页布局或实际显示帧间隔。

## 0.7.5 分段按钮字体和静止轮廓

主题配色与壁纸转场按钮遵循界面字体，按住时不再切回系统字体。选中项使用 500 字重。界面字体改变后重新计算宽度。静止背景复用 SettingsCornerPainter 的 Qt 覆盖率数据，首尾按钮两端分别按外圆角和内圆角绘制。缩放中保留 Android 矢量绘制。

模拟器通过 SettingsStateConsistencyTest 的 segmentPressFrames 和 themeSchemeSelection。读取 test/longterm/theme186.png 的两排中文按钮，240 dpi 下左边距 30 像素，行间距和列间距均为 6 像素。九项高度均为 60 像素，宽度均为每个中文字符 21 像素加上左右合计 36 像素。九项均未省略文字。该图只截取取色和配色区域。

运行 python command/longterm/Compare-Segments.py 默认读取 segments186.bin.gz。附加 segments185.bin.gz 可读取上一版。60、90、120 Hz 共 138 个采样点的五项参数一致。三组起始帧背景逐字节相同。三组结束帧的透明度与预乘色相同，转为普通 ARGB 后各差 10 字节。各组透明度不同的像素累计为 7385、11221、15010。差异像素中心距轮廓均不足 0.9 像素。未将文字栅格和缩放过程视为逐字节一致。

## 分段按钮的缩放背景

主题配色与壁纸转场共用 SettingsSegmentGroup。按下或松开时，文字和点击区域跟随视图缩放。Rust 根据当前宽度、左右半径和弹性曲线算出圆角在屏幕上的位置，按行累加各段覆盖面积，一次生成预乘 RGBA。背景绘制时抵消视图对这张位图的二次缩放。静止时继续使用现有的圆角缓存。缩放原点遵循 [Qt Quick 的矩阵变换顺序](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/items/qquickwindow.cpp#L2138-L2156)，先用单精度计算围绕中心缩放产生的平移，再按变换后的宽高求右边和下边。在 3.25 倍显示密度下，10 个逻辑单位对应 32.5 个物理像素。按压增宽保留这个小数，逐帧插值后才对最终宽度取整。

绘制依据为 Qt 6.10.2 的 [Qt Quick 独立圆角](https://github.com/qt/qtdeclarative/blob/v6.10.2/src/quick/scenegraph/adaptations/software/qsgsoftwareinternalrectanglenode.cpp)、[曲线细分](https://github.com/qt/qtbase/blob/v6.10.2/src/gui/painting/qbezier.cpp)、[轮廓坐标](https://github.com/qt/qtbase/blob/v6.10.2/src/gui/painting/qoutlinemapper.cpp)和 [FreeType 灰度光栅](https://github.com/qt/qtbase/blob/v6.10.2/src/gui/painting/qgrayraster.c)。本项目在 Rust 中按几何关系独立实现，未链接 Qt。曲线按 0.25 像素的偏差阈值细分，顶点对齐至 1/64 像素，边缘面积用 1/256 像素单位计算。对每行存储相邻像素的面积差，只做一次前缀求和。

旧样本保留原始 ARGB 记录方式。新的 segments-coverage.bin.gz 以 QSG1 开头，保存 Android Bitmap 的预乘 RGBA 原始字节。对照脚本使用 Qt Quick 软件渲染相同的曲线与圆角，比较透明背景上的全部像素。采样中途在 100 毫秒处松开并选中按钮。频率表示按对应时间点重放动画，不代表设备实际刷新率。

## 设置行和壁纸转场

设置行沿用同一套 Rust 轮廓计算。圆角半径不再提前量化到 1/256 或 1/32 像素。绘制状态层与搜索高亮用的 112 个整数半径遮罩保持原始内容。资源文件从 4,300,011 字节减到 98,672 字节。结果以未压缩资源文件为准。圆角比较脚本使用 128 × 64 像素，同步播放圆角、悬停、按压和松开。

在 Android 12 真机录得的[设置行数据](../../test/longterm/rows-coverage.bin.gz)中，60、90、120 Hz 分别取 31、46 和 61 帧。与 Qt 的 1,130,496 个像素相比，动画参数、原始像素和预乘通道差异均为零。这个结果只适用于设置行背景，未计入文字和整页布局。

壁纸设置和概览共用 [Nyxuri 的转场选项](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/plugins/wallpaper/WallpaperTransitionSurface.qml)。Android 13 及以上的硬件窗口保留 AGSL。旧系统可选擦除、圆形展开、条纹、光圈绽放、像素化和传送门。它们与淡入淡出一起参与随机选取。关闭动画和时长为零的行为不变。

兼容实现不读取屏幕。Rust 用 [Android NDK 位图接口](https://developer.android.com/ndk/reference/group/bitmap)写入当前图层的预乘颜色和透明度，Canvas 用 [PorterDuff 乘法](https://developer.android.com/reference/android/graphics/PorterDuff.Mode#MULTIPLY)合成两张壁纸。淡入淡出只写一个像素，擦除只写一行或一列。圆形边缘逐行找交点，实心区域直接填色。条纹以画面中心为原点旋转，分别计算进入图和退出图的阴影。像素中心由纹理步长与半步偏移确定，边缘距离用向量长度的平方乘以长度的倒数计算。颜色按参考帧测得的量化方式先截取 12 位小数，再取最接近的 8 位值，恰在中点时向下。

像素化从 WallpaperImageView 缓存已排版的图片。对每一块在中心取样，非平铺模式的边界外填黑，平铺模式按对应方向重复。前四分之三只生成降低分辨率的网格，最后四分之一才逐像素混入原图。

对照程序 Compare-WallpaperFrames.py 的 compat 模式读取 [Qt 原始参考帧](../../test/longterm/wallpaper-qt.rgba.gz)及本次的安卓帧。两者均为无损压缩。每种效果按 60 Hz 取 61 个时间点，画面 64 × 40 像素，红色底图切换到蓝青棋盘图。七组参考帧的头尾均与源图一致。

## 0.8.3 真机与 Qt 的字节核对

在 Android 12 的独立测试包采集图层数据。设置行和分段按钮与 Qt Quick 6.10.2 软件绘制结果比较，兼容壁纸转场与原 QSB 经 Qt 的 D3D11 后端绘制的参考帧比较。原始图层数据均使用无损压缩。

| 内容 | 样本 | 帧数 | 参与比较的字节数 | 不同字节数 |
| --- | --- | ---: | ---: | ---: |
| [设置行背景](../../test/longterm/rows-coverage.bin.gz) | 128 × 64，60、90、120 Hz | 138 | 4,521,984 | 0 |
| [分段按压和释放](../../test/longterm/segments-coverage.bin.gz) | 256 × 130，显示密度 3.25，60、90、120 Hz | 138 | 18,370,560 | 0 |
| [壁纸兼容绘制](../../test/longterm/wallpaper-compat.rgba.gz) | 64 × 40，七种效果各 61 帧 | 427 | 4,372,480 | 0 |
| 合计 | | 703 | 27,265,024 | 0 |

从工程根目录运行 `python command/longterm/Compare-SettingsSurface.py`、`python command/longterm/Compare-Segments.py` 和 `python command/longterm/Compare-WallpaperFrames.py compat`。前两项需要 PySide6 6.10.2 和 NumPy，第三项直接读取已归档的两组像素。脚本比较解压后的图层，不比较压缩文件的元数据。该结果不涵盖文字、完整页面、任意壁纸、实际刷新间隔或 Android 13 及以上的 AGSL 路径。
