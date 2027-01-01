# Nyxuri 顶栏、灵动岛与横向平铺

## 默认开窗规则

桌面模式下，默认的 niri 滚动平铺会把新窗口放在当前焦点列的右边。连续开窗时，工作区沿水平方向延伸。可见区域放不下新窗口时，视口横向滚动，让新窗口进入视野。切回旧窗口时，视口跟着焦点滚回。已有列的宽度和手动堆叠关系保持不变。

普通窗口和无线调试窗口共用 Rust 的新增列逻辑。取消每次打开后再次压缩成多行网格的步骤，避免覆盖已有的列宽、行号和滚动位置。设置、智能助手等窗口仍可按各自的尺寸规则占用较宽的一列。手动合列、拆列、自由浮窗及已有会话恢复继续沿用原有入口。

## 使用

打开「设置 → niri 窗口管理」，第一行「窗口管理方式」可选「niri 滚动平铺」或「自由窗口」。搜索「自由窗口」直接定位到这一行。默认仍按水平方向新增列。

新安装默认显示左、中、右三段悬浮栏。左侧用于启动和切换应用，中间显示时钟与实时活动，右侧显示通知和系统状态。设置里已经保存的全宽布局、日期、秒钟、时钟制式和通知筛选规则继续生效。

- 点击时钟打开日历。小时、分钟和可选的秒钟逐位滚动。横向空间不足时省去日期和秒钟。
- 鼠标悬停在无线网络、蓝牙和音量图标上可查看当前状态。键盘聚焦也会展开。焦点切换时，运行应用下的指示器从当前位置移到目标。
- 新通知在中间显示 5 秒。左键或轻触打开通知，右键或上划收起这次提示，不删除系统通知。长按可进通知中心，多个活动之间仍可横划。
- 在岛上滚动鼠标滚轮切换时钟、媒体和录制状态。中键返回时钟。通知、电池和音量或亮度提示优先显示。提示结束后回到原来的活动。
- 点击时钟旁的音符进入播放控制，需要用户已允许读取媒体会话。录制应用窗口时，岛上显示经过时间。停止按钮调用该次录制的保存操作。
- 充电、低电量及严重低电量提示停留 4 秒，音量与亮度提示停留 1.4 秒。启动时读取当前值，不弹出变更提示。

## 动画与布局

1.0.6 在 Nyxuri 原有岛宽动画上增加了 220 毫秒的内容转场。向后翻页时，新页从右侧 16 dp 处滑入并渐显，旧页向左滑出 10 dp 并渐隐。向前翻页时方向相反。中途反向时接续当前透明度和位置。通知时间、录制时长和同类音量数值更新不重新播放转场。

| 变化 | 默认时长 | 三次贝塞尔曲线的两个控制点 |
| --- | ---: | --- |
| 顶栏沿上边缘进出，时钟数字滚动 | 350 ms | (0.42, 1.67) 和 (0.21, 0.90) |
| 灵动岛和中段同步变宽或收窄 | 500 ms | (0.38, 1.21) 和 (0.22, 1.00) |
| 状态文字伸缩，应用焦点移动 | 350 ms | (0.27, 1.06) 和 (0.18, 1.00) |
| 悬停和焦点状态层 | 150 ms | (0.31, 0.94) 和 (0.34, 1.00) |

三段布局使用 36 dp 高的外层和 28 dp 高的岛，左右各留 4 dp。时钟内容区域最小宽度为 144 dp，通知、电池、音量或亮度、录制分别为 220、170、132、176 dp，媒体按内容取 180 至 380 dp。空间不足时按两侧实际占用限制宽度。中段固定在安全区域中轴。外层宽度和裁切范围同步变化。反向操作从当前帧开始，不重放入场动画。关闭系统动画后立即到达终点。

三段式顶栏的声音、无线网络等独立面板以独立卡片展开，距离栏段下沿 8 dp。背景和内容从触发位置下方同步缩放，300 毫秒内从 74% 放大、轻微超出原尺寸后回稳。切换入口时直接从新位置展开，原栏段保持不动。其他布局继续使用 DMS Connected 卡片。Android 的通知监听、窗口录制和媒体会话负责提供真实状态，沿用现有权限。Nyxuri 的 Linux 桌面服务、歌词提供器和独立计时服务没有移入 Android。

## 源码依据

采用 [Nyxuri 805246d3](https://github.com/ech678/Nyxuri/tree/805246d3b7555d19eb91dc0f23e371e8441e306b) 的行为和几何参数。上游使用 [GPLv3](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/LICENSE)。本项目使用 Android 原生视图、属性动画和已有 Material 组件独立实现，不分发上游 QML、JavaScript、素材或运行时。

- [顶栏进出](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/Bar.qml#L738-L768)、[三段布局](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/host/BarContent.qml#L686-L739)和[默认尺寸](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/services/bar/BarDefaults.js#L23-L82)
- [岛的内容和手势](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/island/DynamicIsland.qml#L424-L631)、[优先级](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/island/IslandModel.js)、[通知](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/island/DiNotifs.qml#L83-L166)和[录制](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/island/DiRecording.qml)
- [逐位时钟](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/island/clock/ClockContent.qml#L349-L397)、[各位数字的偏移与角度](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/services/personalization/PersonalizationOptions.js#L156-L191)
- [空间动画](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/ui/m3/SpatialAnim.qml)、[运动参数](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/commons/M3Motion.qml#L36-L124)、[悬停文字](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/common/BarHoverPill.qml)和[焦点位置](https://github.com/ech678/Nyxuri/blob/805246d3b7555d19eb91dc0f23e371e8441e306b/shell/plugins/bar/widgets/AnimatedTabIndexPair.qml)

## 灵动岛展开窗口

点击时钟打开面板。概览、媒体、壁纸按顶部导航顺序左右切换，页面与指示条使用同一段 440 毫秒的欠阻尼动画。卡片依次上移并放大至原尺寸。切换中再次选择页面时，从当前的位置和透明度继续。设置仍打开独立窗口。

BRQ-AN00 手机上，`expandedIslandNavigation` 从时钟进入面板，依次切换媒体、壁纸和概览，检查页面和指示条的回弹、卡片错开入场及最终可见页。[查看手机实测动图](../../test/longterm/nyxuri-expanded223-motion.gif)。

## 灵动岛跟手翻页与组件入场

横向拖动时，当前页跟随手指移动，最多露出内容区宽度的 45%。横移超过 24 dp 且方向以横向为主时，松手完成切页。短滑和取消会回到原位。按钮和方向键沿用同一套整页转场。

松手后的 400 毫秒内，页面按阻尼比 0.70 的欠阻尼曲线移动并回稳。图标、文字和尾部控件依次上移 8 dp、从 84% 放大到原尺寸并淡入，相邻组件相隔 36 毫秒。反向切换接续当前页位置与透明度，关闭系统动画后直接显示终态。

BRQ-AN00 上的 ARM64 独立用例 `islandPageTurns` 已通过。使用两条模拟通知，向左切页时新页越过终点约 14 像素后归零。见[手机动图](../../test/longterm/nyxuri-island219-motion.gif)和[切页采样](../../test/longterm/nyxuri-island219-turns.csv)。

## 原胶囊、消息中心和控制中心

点击中央胶囊时，轮廓的起点取自当前胶囊实际位置和尺寸，顶边保持原位。展开时复用时钟或当前活动作为头部，下面渐显详情。收起时轮廓回到胶囊，中途反向接续当前进度。三段式的其他按钮仍在栏段下方展开独立面板。

顶栏的每一段只采样一次背景，内部时钟、工作区、运行任务、通知托盘和状态容器不再叠加静态底板。选中和按压反馈单独保留。面板在全局模糊开启时用 CroppedBlurView 采样桌面或仅壁纸，文字和图标在独立层绘制。关闭全局模糊后改用主题色。控制中心在新配置和旧版升级后默认显示，优先保留在窄屏上，之后可在「顶栏 → 右侧组件」关闭。旧版把默认隐藏和手动隐藏写成同一个值，因此升级时会恢复一次入口。

铃铛打开收件箱，右键或面板内的铃铛可暂停桌面弹出提示。系统通知声音和系统勿扰设置保持不变。消息按应用分组，折叠预览最新两条。展开后支持查看正文、进度、复制和应用提供的操作。可划走允许清除的通知，清除按钮只处理当前列表中的可清除项目，保留常驻任务。未授权时可从空状态打开系统通知使用权页面。

参考 Nyxuri [岛的状态与尺寸](https://github.com/ech678/Nyxuri/blob/12ab3030c594b7be2219a9765a4919dd00146f06/shell/plugins/bar/island/DynamicIsland.qml)、[通知铃铛](https://github.com/ech678/Nyxuri/blob/12ab3030c594b7be2219a9765a4919dd00146f06/shell/plugins/bar/widgets/controls/NotificationHistoryWidget.qml)、[收件箱](https://github.com/ech678/Nyxuri/blob/12ab3030c594b7be2219a9765a4919dd00146f06/shell/plugins/sidebars/dashboard/notifications/NotificationList.qml)、[通知分组](https://github.com/ech678/Nyxuri/blob/12ab3030c594b7be2219a9765a4919dd00146f06/shell/plugins/sidebars/dashboard/notifications/NotificationGroup.qml)及[单条通知](https://github.com/ech678/Nyxuri/blob/12ab3030c594b7be2219a9765a4919dd00146f06/shell/plugins/sidebars/dashboard/notifications/NotificationItem.qml)。上游把收件箱放在侧栏。这里沿用 Android 顶栏的铃铛弹层，并按需求让中央胶囊本身展开。

### 手机验收

BRQ-AN00 的独立 ARM64 包通过 `islandInboxAndControlCenter`。胶囊从 304 × 72 像素展开至 1400 × 1194 像素，收起时在 1300 × 1093 像素处反向，下一帧从同一轮廓继续。观察[胶囊上部实录](../../test/longterm/nyxuri-inbox237-motion.gif)和[轮廓采样](../../test/longterm/nyxuri-inbox237-contour.csv)。

[分组](../../test/longterm/nyxuri-inbox237-groups.png)、[展开](../../test/longterm/nyxuri-inbox237-expanded.png)、[空状态](../../test/longterm/nyxuri-inbox237-empty.png)使用五条模拟通知和双色条纹背景。画面由手机窗口采集。三段顶栏、控制中心、灵动岛和消息中心检查了模糊层，通知组展开后面板随内容增高。没有操作用户的真实通知，没有向外部应用发送回复。

## 1.0.6 手机验收

BRQ-AN00 上的独立 ARM64 测试包使用模拟通知。左右滑动各一次，通知之间切换时岛宽保持 456 像素，两个方向分别采到 25 帧和 19 帧。用下一页按钮触发转场，再用方向键中途反向，验证接续原位置和透明度，结束时只保留一页。查看[动图](../../test/longterm/nyxuri-turn217-motion.gif)和[帧数据](../../test/longterm/nyxuri-turn217-turns.csv)。

搜索「自由窗口」命中[第一行选择框](../../test/longterm/nyxuri-turn217-window.png)。用例调用选择回调，确认两种模式分别保存，未模拟点击下拉菜单。

## 1.0.3 手机验收

在 BRQ-AN00（Android 12）上安装独立 ARM64 调试包 `io.github.androiddesktop.nyxuribar`。测试使用手机前台窗口，不覆盖正式应用。验收包为 1.0.1-dev，构建号 212。同期另一个受管构建已使用 1.0.2，正式版使用 1.0.3，构建号 214。

[真机界面帧动图](../../test/longterm/nyxuri-bar212-motion.gif)按各帧的采样时间播放，截取中间一段。下列 PNG 是原始顶栏视图，不含手机其他应用。测试通知、亮度值和录制状态由用例提供，不会发出系统通知、改变屏幕亮度或录制手机内容。

| 操作 | 结果 |
| --- | --- |
| [时钟](../../test/longterm/nyxuri-bar212-clock.png)切换到[通知](../../test/longterm/nyxuri-bar212-notice.png) | 视图密度为 2。含外层留白的宽度从 304 像素变为 456 像素，曲线峰值为 458 像素。各位时钟单独裁切，数字上沿没有相邻字符残留。 |
| [逐帧记录](../../test/longterm/nyxuri-bar212-frames.csv) | 宽屏中心在 1400.5 至 1401 像素之间。收起途中反向时从 432 像素继续展开。顶栏反向前后两帧的纵向位移均为 −10.185428 像素，透明度保持为 1。 |
| [亮度](../../test/longterm/nyxuri-bar212-level.png)与[录制](../../test/longterm/nyxuri-bar212-recording.png) | 通知优先，移除后显示亮度，计时结束回到时钟。录制状态显示时长，点击停止触发对应回调。 |
| [状态悬停](../../test/longterm/nyxuri-bar212-hover.png)与[窄屏通知](../../test/longterm/nyxuri-bar212-narrow.png) | 展开文字后恢复图标宽度。360 dp 宽的顶栏中，通知与两侧控件不重叠。 |
| [横向开窗记录](../../test/longterm/nyxuri-101-columns.csv) | 从桌面入口连续打开 5 个同类窗口，视口宽 2501 像素，每列宽 1202 像素，第三个窗口开始滚动。聚焦第五、第一、第五列时滚动位置依次为 3669、32、3669 像素。手动合列后再开第 6 个窗口，仍有 5 列且仅一列含两个窗口。 |

[验收用例](../../app/src/androidTest/java/io/github/androiddesktop/DesktopTopBarRuntimeTest.kt)中的 `nyxuriBarAndIslandMotion` 和 `openingFromDesktopExtendsOneHorizontalStrip` 首次前台执行共 10.629 秒，两项通过。检查时钟原图后修复了相邻数字露出的问题，只重新执行顶栏用例，8.973 秒通过。

## 分段面板验收

BRQ-AN00 的 ARM64 测试包通过 `segmentedCardMotion`。声音卡片以触发按钮下方为缩放中心，展开峰值为 101.25%，随后回到 100%。关闭中重开时缩放接续在 97.15%。整个采样期间栏段没有伸展，卡片上沿与栏底间隔 16 像素，设备密度为 2。切换到灵动岛时面板宽度由 720 像素变为 1400 像素，日期内容可见，最后关闭并移除覆盖层。

[右侧局部动图](../../test/longterm/nyxuri-card233-motion.gif)只展示声音卡片右侧及重开过程，不含卡片左侧和切换阶段。[帧记录](../../test/longterm/nyxuri-card233-cards.csv)包含切换阶段的尺寸和缩放数据。
