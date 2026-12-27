# 内置应用的 Material 界面核对

以 DesktopActivityWindowContent.kt 的窗口分发为入口，逐项检查控件构造、资源样式和实际绘制者。应用主题继承 Theme.Material3.DayNight.NoActionBar。继承主题不代表 WebView、Canvas、视频帧或终端字符网格使用 Material 控件。

## 比对方法

原生按钮直接使用工程已有的 [Material Components 1.13.0](https://github.com/material-components/material-components-android/blob/1.13.0/lib/java/com/google/android/material/button/res/values/styles.xml)，由官方实现处理焦点、按压、水波纹和禁用色。采用 [Now in Android 的按钮分工](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/designsystem/src/main/kotlin/com/google/samples/apps/nowinandroid/core/designsystem/component/Button.kt) 和 [图标按钮语义](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/designsystem/src/main/kotlin/com/google/samples/apps/nowinandroid/core/designsystem/component/IconButton.kt)，不引入 Compose 或 Flutter 运行库。其他应用仅用作排布、动作和尺寸参照，未移植其源码、图标或品牌资源。

SettingsStateConsistencyTest.builtinMaterialActionPixels 在同一 Android 环境分别从工程 XML 和官方主题属性创建按钮。图标、浅色填充、描边、文字四类按钮各取浅色、深色及启用、禁用的组合，以 Bitmap.sameAs 比较尺寸、像素格式和像素内容。结果只覆盖这 16 个控件状态，不涵盖外部应用整屏、文字布局、实际窗口裁切、硬件水波纹或跨平台动画。

## 范围和参照

| 内置入口 | 原生 Material 部分及参照 | 不参与字节核对的区域 |
| --- | --- | --- |
| 设置 | [Nyxuri 账户](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/WallpaperActions.qml) 封面按钮 32，图标 18，间距 4，淡入淡出 160 毫秒，OutSine。主题和工作区另见 [设置对照表](nyxuri-niri.md) | Qt 与 Android 的字体、窗口装饰和渲染后端 |
| 文件、回收站 | [Material Files](https://github.com/zhanghai/MaterialFiles/blob/93c333960aa897836ba3f215a19d0cb0de494db1/app/src/main/res/values/styles_material3.xml) 的中圆角 12 dp 用于位置选择，工具栏使用原生图标按钮 | 文件行、缩略图、PDF、EPUB 和演示文稿内容 |
| 浏览器、收藏、下载 | [Fulguris](https://github.com/Slion/Fulguris/blob/4bd2882df737315c06d6f78baa2c4464dafe644a/app/src/main/res/values/styles.xml) 的小圆角 8 dp 用于收藏搜索，导航和操作使用原生图标按钮 | 网站、地址栏输入实现和自绘标签 |
| 文档、电子表格 | 共享文件选择器沿用 Material Files 的导航，取消用文字按钮，确认用填充按钮。[Artefact](https://github.com/ArtefactApp/Artefact/blob/688ecdcfa594b291d28ba2cfa7839f540a25bd19/android/app/src/main/java/com/chethan616/clearpdf/ui/Theme.kt) 用于查阅文档阅读器的主题层级 | Office 两个网页编辑器、文档排版 |
| 音频、视频 | [Auxio](https://github.com/OxygenCobalt/Auxio/blob/5f23379437f4c0cc2af3585b78307d2f8aff287b/app/src/main/res/values/styles_ui.xml) 的进度条无标签和刻度，轨道及内外圆角参数为 4 dp，滑块高 24 dp。[Jetcaster](https://github.com/android/compose-samples/blob/924e1b5587f54f1a8b48c39aee0f30c2f503f97d/Jetcaster/mobile/src/main/java/com/example/jetcaster/ui/player/PlayerScreen.kt) 用于核对播放控制分工 | PlayerView、解码输出、视频合成 |
| 图片、视频剪辑、文本编辑器 | [Image Toolbox](https://github.com/T8RIN/ImageToolbox/blob/87ba121303440236355cbe2657224bdbec8bfced/core/ui/src/main/kotlin/com/t8rin/imagetoolbox/core/ui/widget/image/ImagePreviewGrid.kt) 区分预览与编辑操作，原生工具栏文字操作用浅色填充，单图标操作附工具提示 | 图片画布、时间线内容、正文 |
| Android IDE | [CodeAssist](https://github.com/tyron12233/CodeAssist/blob/dc8cb122aed92fa6d57e9f2987fe35f05d468c0b/app/ide-ui-components/src/commonMain/kotlin/dev/ide/ui/components/EditorChrome.kt) 顶栏末端留白 12 dp，项目入口区分主按钮与描边操作 | 代码区、输出区、文件树 |
| 终端 | [Termux](https://github.com/termux/termux-app/blob/e61a5bec9cb0a4b69476c35d08381a3ab94c6c4d/app/src/main/res/layout/activity_termux.xml) 区分命令操作与字符网格，仅运行按钮使用 Material 浅色填充 | ANSI 配色、命令输入、字符网格 |
| 应用市场 | [Droid-ify](https://github.com/Droid-ify/client/blob/1e1550ba5b88a6be3025c732aada6434c5aff227/app/src/main/kotlin/com/looker/droidify/compose/appList/AppListScreen.kt) 搜索框按压从 32 dp 变到 20 dp，缩放至 0.97。[Neo Store](https://github.com/NeoApplications/Neo-Store/blob/1eda32476b9b45ec6f3a7dddca76146abe31358a/src/main/kotlin/com/machiav3lli/fdroid/ui/components/appsheet/Header.kt) 用于核对详情的操作层次 | 目录数据、网页包内容 |
| ASW 运行环境 | [Shizuku](https://github.com/RikkaApps/Shizuku/blob/b844bc491f1790c72328e1a8e5b2349f8978f0ea/manager/src/main/res/layout/home_manage_apps_item.xml) 管理入口和官方按钮层次。安装为主操作，选文件为描边，刷新为文字 | Wine 主题、RFB 画面 |
| 远程窗口 | [RustDesk](https://github.com/rustdesk/rustdesk/blob/df2602df264d38c291cca7954e3e4417ad8da64e/flutter/lib/mobile/pages/connection_page.dart) 的连接操作与远程画面分开，窗口列表使用浅色填充操作 | 远程帧和输入转发 |
| 截图、录屏 | [Fossify Voice Recorder](https://github.com/FossifyOrg/Voice-Recorder/blob/2a1e291f6e5f667abe9aaf3c6a6ca34f3089dd03/app/src/main/res/layout/activity_main.xml) 作为录制界面参照。录制为主操作，区域选择为次操作，刷新为文字 | 选区覆盖层和采集内容 |
| 键位编辑 | [Fossify Keyboard](https://github.com/FossifyOrg/Keyboard/blob/3594dae58c289ff71456b7e38fbb45f94fba16e6/app/src/main/res/layout/activity_main.xml) 的原生配置入口。操作行可横向滚动 | 游戏画面、自绘按键 |
| hegimi、网页应用和托管工具 | [RikkaHub](https://github.com/rikkahub/rikkahub/blob/7a8a551646fec43abac70185461a90ae42afd40a/app/src/main/java/me/rerere/rikkahub/ui/components/ai/ChatInput.kt) 仅作聊天输入区边界参照。仅有宿主底色不足以认定网页使用 Material | HTML、CSS、脚本及第三方窗口均保持原样 |

各参照链接固定到核对时的提交。不同工具包即使尺寸相同也可能产生不同的抗锯齿、字体和动效结果，不据此认定逐帧一致。

## 同类应用的原生控件范围

主注册表的 16 个入口之外，无线调试由 DesktopActivityServices 动态打开。以下仅登记能查到源文件的参照，尚未做同屏像素比较。

| 窗口 | 本项目实际控件 | 同类项目的核对位置 |
| --- | --- | --- |
| 视频剪辑 | NativeVideoEditorPanel 的导出操作 | [LibreCuts](https://github.com/tharunbirla/LibreCuts/blob/a510390371fae96f0b44b833c941213bba8f3570/app/src/main/res/layout/export_screen.xml) 的导出卡片使用 28 dp 圆角、32 dp 内边距和 160 × 44 dp 按钮。MIT 许可 |
| 文本编辑 | NativeTextEditorPanel 的操作栏和确认弹窗 | [Xed-Editor](https://github.com/Xed-Editor/Xed-Editor/blob/84bad4242c72ab2065ed3127e5de53e4678a3f82/core/main/src/main/java/com/rk/activities/main/ui/TopBar.kt) 顶栏使用 Material 3 TopAppBar 和 IconButton。GPL-3.0 许可 |
| 截图与录屏 | DesktopCapturePanel 的录制和区域选择操作 | [FadCam](https://github.com/anonfaded/FadCam/blob/73804ba37395fd4bc7d714f85f394ee7339c1d17/app/src/main/res/layout/fragment_settings_screen_recording.xml) 录屏设置页顶栏水平留白 16 dp，图标 24 dp。GPL-3.0 许可 |
| 无线调试 | WirelessDebugGuidePanel 的配对、发现和启动按钮 | [wireless-adb-switch](https://github.com/Smooth-E/wireless-adb-switch/blob/20d88387816fad7401a890d4b55ff6f0eff5310d/app/src/main/java/moe/smoothie/wadbs/GrantPermissionsActivity.kt) 权限页用 MaterialButton、MaterialAlertDialogBuilder 和 Snackbar。GPL-3.0 许可 |

SelfOfficeWindowPanel 的文档和表格正文由网页编辑器绘制，仅原生文件选择和确认弹窗属于核对范围。NekoAgentPanel 使用 Material 表面色作为背景，其聊天、工具调用和控制页面均由 WebView 呈现，不修改网页内容。上述参照仅用于查阅，没有引入第三方实现。

## 验收记录

在只读 Android 15 模拟器上使用 2400 × 1080 横屏，系统密度 240 dpi。桌面自身缩放后，设置窗口中 1 dp 对应 2 像素。

- 原生按钮 16 个状态的像素比较通过。比较在调试包中执行，没有把调试包与正式包作二进制相等断言。
- 封面悬停后三个按钮宽高均为 64 像素，间距 8 像素。点中间按钮直接显示封面颜色对话框。设置分类行悬停前后同一背景点 RGB 从 (236, 230, 238) 变为 (219, 213, 221)。[状态层](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/ui/StateLayer.qml) 使用悬停 8% 和按压 10%，[动画参数](https://github.com/ech678/Nyxuri/blob/31d080ca8c321a322dd05c07cb8f60c8a19fe74d/shell/commons/Animations.qml) 为 150 毫秒、贝塞尔控制点 (0.31, 0.94) 和 (0.34, 1)。
- 应用市场搜索框正常宽度 994 像素。按压截图按非背景像素计宽 965，边缘包含抗锯齿像素。IDE 窄窗项目标题的左边界从 680 回到 240 像素，隐藏的侧栏不再占用 440 像素。
- niri 手势验收在更新前的 0.1.7 调试包上通过。测试覆盖取消、切换到空工作区、恢复焦点、概览开合和不同帧率下的曲线采样，未录制上游的实际渲染帧。

## 0.6.6 文本和视频编辑器

本次只修改原生 Material 编辑器控件。文本编辑器以表中的 Xed-Editor 为参考，沿用 Android View 和 MaterialToolbar。单文档窗口没有项目抽屉和标签栏，文件名留在顶栏。常规高度 64 dp，窗口低于 220 dp 时压缩到 48 dp。宽度不足 384 dp 时文件名转为无障碍说明，五个 48 dp 操作允许横向滚动。另存为采用 Google Material Icons 的 content/save_as。

导出卡沿用 LibreCuts 的 320 dp 宽度、28 dp 圆角、1 dp 描边、16 dp 阴影、32 dp 内边距和 160 × 44 dp 取消按钮。标题、说明和进度分别用 20、14 和 18 sp。遮罩黑色通道的透明度字节为 179。进度区为 80 dp，使用 Material 的 69 dp 圆环和 8 dp 描边，保留组件原有圆头和动态色，未复制参考项目的渐变。点遮罩可继续编辑，点状态栏可以再展开。卡片放不下时只显示行内进度。

Android 15 模拟器调试包在 240 dpi 下通过两项控件验收。文本窗口从 640 × 300 dp 缩到 320 × 160 dp 后仍能显示一行并查找文字。导出卡验证排队、63% 进度、圆弧主色像素、居中位置、取消按钮大小、缩小恢复及收起重开。最初离屏绘制的圆环缺失，改用挂到窗口的控件取图。原尺寸文件为 test/longterm/text177.png 和 test/longterm/export177.png。63% 为指定测试值，没有用它代表真实编码速度。两款参考应用均未在相同环境中整屏逐像素比对。

真实导出首轮出现音轨误判。现按 [MediaExtractor](https://developer.android.com/reference/android/media/MediaExtractor#getSampleTrackIndex()) 的轨道索引一次遍历两条轨道，保留无音频样本时的导出失败检查。修正后，托管窗口从预览、剪辑、最小化与还原到 MP4 导出通过。输出音频和视频样本数均大于零，时长偏差小于 150 毫秒。导出期间的新编辑保留未保存状态，撤销回导出内容后恢复已保存。

## 0.7.6 自有应用界面迁移

按 DesktopActivityApps.defaultBuiltinDesktopApps 计数。16 个入口含设置，其余 15 个中，本版改到 5 个。视频剪辑属于视频，打开文档或表格复用文件管理的选择器。以下记录取代前文对应部位仅参照尺寸的说明。

| 入口 | 采用的开源实现 | 实际范围 |
| --- | --- | --- |
| 音乐、视频 | [AndroidX Media3 1.11.0](https://github.com/androidx/media/blob/1.11.0/libraries/ui/src/main/java/androidx/media3/ui/DefaultTimeBar.java) | 直接使用已有依赖的 DefaultTimeBar，显示缓冲、播放位置和拖动手柄，保留视频抽帧预览。比 Auxio 的进度条参数更适合直接接入现有 ExoPlayer，不增加播放器依赖。 |
| 视频剪辑 | [LibreCuts 导出页](https://github.com/tharunbirla/LibreCuts/blob/a510390371fae96f0b44b833c941213bba8f3570/app/src/main/res/layout/export_screen.xml) 和 [圆环](https://github.com/tharunbirla/LibreCuts/blob/a510390371fae96f0b44b833c941213bba8f3570/app/src/main/res/drawable/circular_progress_bar.xml) | 直接加载两份原始 XML，替代手工拼装的卡片和单色进度环。原始 MIT 许可在 app/src/main/assets/licenses/librecuts。主题色、文案、排队状态和小窗口收起由宿主控制。 |
| 文件管理、文档、表格 | [DocumentsUI 消息布局](https://github.com/LineageOS/android_packages_apps_DocumentsUI/blob/5ca1f8493f546a5ead58eae4d364375bb3abac70/res/layout/item_doc_inflated_message_content.xml) 和 [Material 3 插画](https://github.com/LineageOS/android_packages_apps_DocumentsUI/tree/5ca1f8493f546a5ead58eae4d364375bb3abac70/res/flag%28com.android.documentsui.flags.use_material3%29/drawable) | 空目录和搜索无结果页使用 AOSP 的布局、empty_m3.xml 与 empty_search.xml。可独立加载，无需引入另一套文件管理器或存储服务。保留 Apache 2.0 版权头和来源说明。文档和表格正文没有改动。 |

五份 XML 与固定提交的上游原件通过 cmp 逐字节比较。Git 保留换行和空白。Android 编译后的资源与原始文本是不同格式。运行时文案和颜色由本项目提供，未将源文件相同计为整屏像素相同。

### 0.7.6 时其他十个入口的参照和范围

0.7.6 当时仅选定下列参照。后续采用的项目、许可和接入范围见文末的自有应用界面迁移记录。

| 入口 | 参考项目 | 核对范围 |
| --- | --- | --- |
| 浏览器 | [Fulguris](https://github.com/Slion/Fulguris) | 标签、地址输入、收藏和下载。项目有多种许可，按文件核对。 |
| 应用市场 | [Droid-ify](https://github.com/Droid-ify/client) | 搜索、目录、详情和安装进度 |
| 终端 | [Termux](https://github.com/termux/termux-app) | 会话切换和扩展键，不替换终端核心 |
| hegimi | [RikkaHub](https://github.com/rikkahub/rikkahub) | 会话列表、输入区和工具结果，仅在插件内实现 |
| Android IDE | [CodeAssist](https://github.com/tyron12233/CodeAssist) | 项目、文件树、编辑页和构建输出 |
| 截图与录屏 | [FadCam](https://github.com/anonfaded/FadCam) | 录屏参数、录制状态和控制按钮 |
| Windows 应用 | [Winlator](https://github.com/brunodev85/winlator) | 容器、快捷方式和环境配置，保留本项目 ASW 运行时 |
| 电脑窗口 | [RustDesk](https://github.com/rustdesk/rustdesk) | 主机列表和连接操作，不迁移远程协议 |
| 图片 | [Image Toolbox](https://github.com/T8RIN/ImageToolbox) | 预览、调整面板和导出 |
| 文本 | [Xed-Editor](https://github.com/Xed-Editor/Xed-Editor) | 查找替换、编辑操作和保存 |

### 验收

音乐播放生成的 WAV，视频播放实际编码的 AVC MP4。两次均在同尺寸、同主题及相同进度下与独立构建的 Media3 时间轴进行 Bitmap.sameAs 比较，并拖动至中点，验证最小化、恢复和释放。导出卡检查排队、63% 示例进度、取消、收起、恢复及窄窗处理。见 test/longterm/export187.png。

统一文件选择器进入实际空目录并输入搜索词。独立绘制 400 × 360 dp 的两种状态，与同主题下直接载入 DocumentsUI 的布局及插画逐像素相同。缩小到 72 dp 高时隐藏插画，保留消息，恢复后画面仍相同。原尺寸局部图见 test/longterm/empty187.png 和 test/longterm/search187.png。以上均未验证其他应用的整屏和动效。

## 自有应用界面迁移

0.8.5 包含 0.8.4 的多窗口调度更新。启动器的 16 个默认入口中，设置另见 [Nyxuri 与 niri](nyxuri-niri.md)。本章覆盖其他 15 个入口。以下区分直接打包上游文件、按相同参数适配和实际绘制结果。Android 自有窗口、主题、文字和业务数据仍由本项目提供。

### 桌面和手机如何切换

桌面设置里的显示模式决定交互方式。横屏手机继续使用触控界面，窄桌面窗口继续使用桌面界面。程序先读取模式，再根据窗口尺寸调整控件位置。[窗口分发](../../app/src/main/java/io/github/androiddesktop/DesktopActivityWindowContent.kt)会通知已经打开的面板。手机全屏时隐藏窗控和留白，恢复桌面时按当前密度给窗控留出位置。

| 应用 | 桌面 | 手机 |
| --- | --- | --- |
| 文件管理与选择器 | [Files](https://files.community/docs/features/tabs) 的多目录标签栏。加号紧跟最后一个标签。可中键打开目录、滚轮换页、右键操作和拖出窗口。文件选择器不允许拖出独立窗口 | [DocumentsUI](https://github.com/LineageOS/android_packages_apps_DocumentsUI/blob/5ca1f8493f546a5ead58eae4d364375bb3abac70/res/flag%28com.android.documentsui.flags.use_material3%29/layout/drawer_layout_m3.xml) 的位置抽屉、单页列表、预览和底栏。已有多个目录时，抽屉列出打开的标签页 |
| 图片 | [Pinta](https://github.com/PintaProject/Pinta/blob/9fedfda29ef9847fa08177ff48e3630bf37f514f/Pinta/MainWindow.cs) 左侧工具箱、画布和右侧操作区。桌面横窗宽度达到 680 dp 时允许分栏 | Image Toolbox 比例选择与底部工具。切换模式保留选区和色彩参数 |
| 视频 | 参照 [Kdenlive](https://github.com/KDE/kdenlive/blob/d2c9b4f6c9f70b606b1ed53bb1897a34c5168326/src/kdenliveui.rc) 的底部时间线，修剪使用 OpenRV 的入点、出点和重置。未引入 Kdenlive 源码 | 播放和剪辑按触控尺寸排列。打开剪辑器继承当前模式，返回时先处理未保存的修改 |
| IDE | [VS Code](https://github.com/microsoft/vscode/tree/7d842fb85a0275a4a8e4d7e040d2625abbf7f084/extensions/theme-defaults/themes) 的活动栏、文件标签、快速打开和编辑器配色。保留本项目的工程、编译和保存机制 | [CodeAssist](https://github.com/tyron12233/CodeAssist/blob/dc8cb122aed92fa6d57e9f2987fe35f05d468c0b/app/ide-ui-screens/src/commonMain/kotlin/dev/ide/ui/screens/EditorBottomNav.kt) 式底部五项操作，文件树与输出按页打开，切换时保留草稿和光标 |
| 音乐 | [Museeks](https://github.com/martpie/museeks/blob/4399bd25390aceb99709ec43d28f636764168b3e/src/components/PlayerControls.tsx) 顶部播放控制和独立音量。优先使用音频内嵌封面 | 采用 [Jetcaster](https://github.com/android/compose-samples/blob/924e1b5587f54f1a8b48c39aee0f30c2f503f97d/Jetcaster/mobile/src/main/java/com/example/jetcaster/ui/player/PlayerScreen.kt) 的大尺寸播放控制 |
| 浏览器 | 标签栏和地址栏 | 单行工具栏与显示数量的标签切换器，切换时保留网页 |
| 文档、表格、文本 | 编辑工具放在上方 | 工具栏移至下方。文本短窗优先给正文留出至少一行 |
| 终端 | 扩展键位于输入行上方 | 两行扩展键移到输入行下方，返回键先解除修饰键 |
| 应用市场 | 在目录中展开详情 | 单独显示详情，返回后保留关键词、分类和滚动位置 |
| 截图与录屏、电脑窗口、Windows 应用 | 横向状态栏、共享窗口卡片、顶部分类 | 录屏操作纵向排列，短窗改为同行。共享窗口使用单列，Windows 分类移到底部 |
| hegimi | 官方模型插件在宽窗分两列 | 单列选择与底部确认区。宿主仅传递显示模式，筛选和选择由插件处理 |
| 设置 | 宽窗同时显示导航与内容 | 单页进入详情，系统返回键回到分类 |

[Files 标签模板](https://github.com/files-community/Files/blob/11acf0e84f6d301fb2c17269d13cd6e9f6ad44b9/src/Files.App/UserControls/TabBar/TabBar.xaml)和[样式](https://github.com/files-community/Files/blob/11acf0e84f6d301fb2c17269d13cd6e9f6ad44b9/src/Files.App/Styles/TabBarStyles.xaml)提供加号尺寸、边线和标签底角路径。[WinUI 标签资源](https://github.com/microsoft/microsoft-ui-xaml/blob/bfb1ed6c4835fd76abc1bf667641f0ff4a18347d/controls/dev/TabView/TabView_themeresources.xaml)及[圆角资源](https://github.com/microsoft/microsoft-ui-xaml/blob/bfb1ed6c4835fd76abc1bf667641f0ff4a18347d/controls/dev/CommonStyles/CornerRadius_themeresources.xaml)提供 100 至 240 的标签宽度、32 的高度和 8 的上圆角。构建时将逻辑尺寸转为 dp、字号转为 sp。触控区至少保留 48 dp 的行高。选中轮廓依据 [WinUI 的路径构造](https://github.com/microsoft/microsoft-ui-xaml/blob/bfb1ed6c4835fd76abc1bf667641f0ff4a18347d/controls/dev/TabView/TabViewItem.cpp)绘制。Android 原生标签、动态色与窗口控件由本项目提供。DocumentsUI 的[个人和工作资料标签](https://github.com/LineageOS/android_packages_apps_DocumentsUI/blob/5ca1f8493f546a5ead58eae4d364375bb3abac70/src/com/android/documentsui/ProfileTabs.java)仅提供手机抽屉中标签项的选择背景。

[Files 导航栏原件](https://github.com/files-community/Files/blob/11acf0e84f6d301fb2c17269d13cd6e9f6ad44b9/src/Files.App/UserControls/NavigationToolbar.xaml)提供返回、前进、上一级和刷新的顺序、48 的栏高、36 × 32 的图标按钮、4 的间距及 540 的宽屏断点。桌面窄窗把前进、上一级和刷新放进更多菜单。Android 使用原有的 Material 矢量图标，路径和搜索仍各占一个区域。按 [Files 地址栏说明](https://files.community/docs/features/omnibar)，单击路径栏空白或按 Ctrl+L 可选中完整路径，输入目录后按回车跳转，Esc 恢复面包屑。目录访问继续走原有文件管理器的权限检查。手机底栏和侧栏不受桌面断点控制。

桌面目录标签支持 [Files 的快捷键](https://files.community/docs/features/tabs)。每个标签保留自己的导航历史。关闭后可在当前窗口重新打开目录，不保留已关闭预览的播放状态。侧栏支持 Ctrl 加点击、中键和右键菜单。手机切换目录时不新建桌面窗口。

| 操作 | 按键 |
| --- | --- |
| 新标签、复制当前目录、恢复最近关闭的目录 | Ctrl+T、Ctrl+Shift+K、Ctrl+Shift+T |
| 切到第 1 至 9 页、下一页、上一页 | Ctrl+数字、Ctrl+Tab、Ctrl+Shift+Tab |
| 关闭当前标签、关闭文件窗口 | Ctrl+W、Ctrl+Shift+W |
| 返回、前进、上一级、刷新 | Alt+左、Alt+右、Alt+上、F5 |

### 文件、图片、视频与 IDE

| 入口 | 界面和操作 | 来源与边界 |
| --- | --- | --- |
| 文件管理 | 路径分段可回到上级。宽窗显示位置栏和预览，窄窗按需打开。列表行至少 56 dp，网格的缩略图区宽 128 dp，图像容器 112 dp。选择器共用列表和网格。 | [DocumentsUI Material 3](https://github.com/LineageOS/android_packages_apps_DocumentsUI/tree/5ca1f8493f546a5ead58eae4d364375bb3abac70/res/flag%28com.android.documentsui.flags.use_material3%29) 的 5 份布局、20 份绘制资源及 5 份颜色表原样载入。图标、两种自定义视图、多列信息及多选操作由本项目绑定。[文件对应表](../../app/src/main/assets/licenses/files_ui_documentsui/NOTICE.txt) |
| 图片 | 画布与工具分区，支持原图比例、自定义宽高、预设比例、色彩滑杆、撤销重做及输出。小窗口保留图像预览。 | [Image Toolbox 比例模型](https://github.com/T8RIN/ImageToolbox/blob/87ba121303440236355cbe2657224bdbec8bfced/core/domain/src/main/kotlin/com/t8rin/imagetoolbox/core/domain/model/DomainAspectRatio.kt) 直接编译原文件，共 26 个选项。[裁剪选择器](https://github.com/T8RIN/ImageToolbox/blob/87ba121303440236355cbe2657224bdbec8bfced/core/ui/src/main/kotlin/com/t8rin/imagetoolbox/core/ui/widget/image/AspectRatioSelector.kt) 使用 Android View 适配，选项最小宽度 90 dp，间距 4 dp。未引入 Compose 运行库。 |
| 视频 | 播放、定位、静音、循环和剪辑入口分组。时间线展示片段真实首帧，可选片、分割、重排、修剪、变速及调整输出尺寸。宽桌面剪辑窗口把时间线放在预览下方。 | 直接载入 [LibreCuts 帧布局](https://github.com/tharunbirla/LibreCuts/blob/a510390371fae96f0b44b833c941213bba8f3570/app/src/main/res/layout/item_frame.xml)，使用 Media3 时间轴，保留原有剪辑和导出引擎。 |
| Android IDE | 首页选择工程模板或最近项目。文件树在宽窗停靠，窄窗覆盖。文件标签显示修改状态，输出区支持紧凑模式。 | [CodeAssist 编辑框架](https://github.com/tyron12233/CodeAssist/blob/dc8cb122aed92fa6d57e9f2987fe35f05d468c0b/app/ide-ui-components/src/commonMain/kotlin/dev/ide/ui/components/EditorChrome.kt) 用作交互参照。原生顶栏至少 52 dp，末尾 12 dp，编辑标签至少 40 dp。模板项和选项直接加载 Material Components 的两份原始布局。[来源对应表](../../app/src/main/assets/licenses/ide_ui/NOTICE.txt) |

桌面文件预览和播放器共用 [Media3 的 TextureView 布局](../../app/src/main/res/layout/androiddesktop_media_player_view.xml)。在 Android 12 真机上，从原有 VideoView 预览打开视频时，系统在窗口缩放期间更新 SurfaceView 位置，渲染线程在设置矩阵时崩溃。现在文件预览先读取缩略图，点击播放后才建立播放实例。切换标签、关闭预览或进入完整播放器时释放它。实现参考 [Media3 显示表面说明](https://developer.android.com/media/media3/ui/surface)和 [PlayerView 源码](https://github.com/androidx/media/blob/1.11.0/libraries/ui/src/main/java/androidx/media3/ui/PlayerView.java)。这个选择服务于可缩放和相互覆盖的窗口，不涉及系统视频解码器的替换。

在同一台 Android 12 真机上，点按测试片预览的播放键后进入完整播放器。Media3 日志按顺序记录了预览初始化、同一预览实例释放和另一播放实例初始化。[播放结束时的原图](../../test/longterm/ui-real-video-handoff.png)显示进度已到终点。该片为本地无声测试素材，未用用户视频。

连续点按入点、出点和重置时，[CompositionPlayer 切换合成内容](https://github.com/androidx/media/blob/1.11.0/libraries/transformer/src/main/java/androidx/media3/transformer/CompositionPlayer.java#L1560-L1605)会释放上一组播放器。设备日志曾报告播放器释放超时。编辑器逐次保存可撤销的历史，在下一帧集中更新预览。拖动播放头后立即分割时，分割点采用刚选中的位置。播放器处于缓冲状态时，编辑器先保留变更，等缓冲结束再切换片段。剪辑和输出配置均未改变时只需定位。时间线按缩略图和间距预留卡片高度，避免异步读取片段时把下方按钮推出屏幕。真机[分割、换序与倍速后的原图](../../test/longterm/ui-media_ui_edit.png)中，绿色的后半段已移至首位。播放速度为 2 倍，片段时长为 0.5 秒。

缩小暂停中的剪辑窗口时，[Android 的 TextureView](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/view/TextureView.java#L375-L383)会把缓冲尺寸改成窗口里的预览尺寸。[Media3 的输出层](https://github.com/androidx/media/blob/1.11.0/libraries/effect/src/main/java/androidx/media3/effect/FinalShaderProgramWrapper.java#L412-L438)在继续使用同一个 Surface 时保留原有的 EGL 绘制表面。真机从 760 × 440 dp 缩到 320 × 180 dp 后，416 × 234 像素的预览区域只有左下角 121 × 68 像素出现画面，播放器报告就绪 30 秒后仍未恢复。

编辑器根据项目宽高比和屏幕像素上限确定预览的缓冲尺寸。调整窗口时保留这个尺寸，让 TextureView 显示完整帧。修改输出尺寸或旋转素材导致预览缓冲规格改变时，再按 [Android 的缓冲尺寸说明](https://developer.android.com/reference/android/graphics/SurfaceTexture#setDefaultBufferSize(int,%20int)) 更换绘制表面。导出沿用项目选择的分辨率。0.8.5 在同一设备上核对了预览中心及周围共九处像素。[缩窗后的原图](../../test/longterm/ui-media_ui_edit_small.png)中，测试片段的红色画面覆盖预览区全部 97,344 个像素。

### 其他入口

| 入口 | 来源及范围 |
| --- | --- |
| 文档、表格 | 两个编辑器在 WebView 中直接读取 jSuites 的[工具栏](https://github.com/jsuites/jsuites/blob/d01678b8b3cfd054ddf549a5067524f77261498b/src/style/toolbar.css)，工作表使用同一提交的[标签栏](https://github.com/jsuites/jsuites/blob/d01678b8b3cfd054ddf549a5067524f77261498b/src/style/tabs.css)及其指示条动画。选择该项目是因为富文本编辑器和 Jspreadsheet 均有现成的这组控件，不需要引入另一套排版或公式引擎。离线读取两份原始样式，应用图标、明暗配色、触控尺寸和窄窗滚动由本地代码适配。两个入口共用 DocumentsUI 文件选择与预览。 |
| 音乐 | 与视频共享播放控制及 AndroidX Media3 时间轴。音乐、视频、图片、文本四个打开页采用 [Image Toolbox 选择页](https://github.com/T8RIN/ImageToolbox/blob/87ba121303440236355cbe2657224bdbec8bfced/core/ui/src/main/kotlin/com/t8rin/imagetoolbox/core/ui/widget/image/ImageNotPickedWidget.kt) 的 480 dp 大屏分界、420 dp 宽度和 250 dp 最小高度。Material Shapes 在按下时从四瓣形态过渡到圆角方形。 |
| 文本 | [Xed-Editor 查找面板](https://github.com/Xed-Editor/Xed-Editor/blob/84bad4242c72ab2065ed3127e5de53e4678a3f82/core/main/src/main/java/com/rk/search/EditorSearch.kt) 用作交互参照。查找和替换行分别为 42 dp。支持上一个、下一个、计数、忽略大小写、整词及正则表达式。Rust 核心使用 UTF-16 选区与 Android 对接。正则模式支持捕获组替换，不支持回溯引用匹配或环视。 |
| 终端 | [Termux 的 MIT 配置](https://github.com/termux/termux-app/blob/e61a5bec9cb0a4b69476c35d08381a3ab94c6c4d/termux-shared/src/main/java/com/termux/shared/termux/settings/properties/TermuxPropertyConstants.java#L329) 中默认两行键位字符串原样读取。14 个按键由本地控件绑定终端和行输入。长按减号输入竖线，Ctrl 和 Alt 只作用于下一次输入。保留本项目字符网格和终端后端。 |
| 浏览器 | 实际收藏、历史及下载界面由 WebView 显示。直接引入 [Chromium 历史记录](https://github.com/chromium/chromium/tree/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/resources/history)、[收藏](https://github.com/chromium/chromium/blob/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/resources/bookmarks/item.css) 和 [下载](https://github.com/chromium/chromium/blob/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/resources/downloads/item.css) 四份原始样式。构建时选 Android 条件分支。各行独立绑定记录和菜单，不加载远程图标。 |
| 应用市场 | 按 [Droid-ify 的 AppItem](https://github.com/Droid-ify/client/blob/1e1550ba5b88a6be3025c732aada6434c5aff227/app/src/main/kotlin/com/looker/droidify/compose/appList/AppListScreen.kt) 适配 80 dp 条目、56 dp 图标、12 dp 侧边间距和最大 96 dp 版本标签。桌面详情在列表内展开，筛选时保留安装进度。分类、更新和 IDE 模板筛选共享 [Material 筛选项](https://github.com/material-components/material-components-android/blob/84c0e6d6d493fcf176d2099683245b78afbeb78d/catalog/java/io/material/catalog/chip/res/layout/cat_chip_group_item_filter.xml)。 |
| 截图与录屏 | 参照 [FadCam 的分组设置](https://github.com/anonfaded/FadCam/blob/73804ba37395fd4bc7d714f85f394ee7339c1d17/app/src/main/res/layout/fragment_settings_screen_recording.xml)，显示所选窗口的实际编码尺寸、目标帧率和格式。录制时显示计时并锁定选择。没有增加录音或系统投影权限。 |
| 电脑窗口 | 参照 [RustDesk 的对端卡片](https://github.com/rustdesk/rustdesk/blob/df2602df264d38c291cca7954e3e4417ad8da64e/flutter/lib/common/widgets/peer_card.dart)，使用 16 dp 圆角、2 dp 焦点边框、60 dp 图标。放不下两列时载入 [FreeRDP 原始书签行布局](https://github.com/FreeRDP/FreeRDP/blob/8f9b706b36396b012128da5f82bdd4ef53b8a658/client/Android/Studio/freeRDPCore/src/main/res/layout/bookmark_list_item.xml)，按共享窗口标题筛选并显示尺寸。整行只执行打开操作，末尾使用本地的前进图标。 |
| Windows 应用 | 直接加载 [Winlator 的快捷方式行](https://github.com/brunodev85/winlator/blob/f4afbe0a5ab97fb31c2e8581528362335776fd18/app/src/main/res/layout/shortcut_list_item.xml)，保留 36 dp 图标、16 dp 左右边距、双行标题与 34 dp 菜单按钮，菜单触控范围扩至 48 dp。配色和图标由本地主题提供。快捷方式、安装应用、运行环境分为三页，保留 ASW 安装与启动机制。 |
| hegimi | [RikkaHub 模型列表](https://github.com/rikkahub/rikkahub/blob/7a8a551646fec43abac70185461a90ae42afd40a/app/src/main/java/me/rerere/rikkahub/ui/components/ai/ModelList.kt) 用作交互参照。官方模型插件处理列表、关键词检索、图片能力筛选和确认选择。显示通知新增模式字段。 |

### 一致性说明

上游原件在进入构建系统前用 cmp 比较文件内容。Android 编译资源、Chromium 条件编译后的样式、原生控件适配和整屏画面分别核对。保留 Chromium 的 BSD 许可、Image Toolbox、DocumentsUI 和 FreeRDP 的 Apache 许可、LibreCuts、jSuites、Winlator 和 Termux 配置的 MIT 许可。没有把按参数独立编写的界面列为上游原件。

### 原始文件与配置

本次新增 58 份按字节保留的输入。桌面专用的 15 份包括 5 份 XAML、6 份 VS Code 主题和 4 份媒体资源。另有 30 份 DocumentsUI 资源、2 份 Material 布局、1 份 Image Toolbox 比例模型、1 份 LibreCuts 帧布局、4 份 Chromium 样式、2 份 jSuites 样式、1 份 Winlator 快捷方式布局、1 份 FreeRDP 列表布局和 1 段 Termux 默认键位字符串。Termux 只取配置值，不含声明它的 Java 语句。

| 应用 | 本地路径 | 运行时用途 |
| --- | --- | --- |
| 桌面文件 | [五个 XAML 文件](../../app/src/fileTabs)和[许可说明](../../app/src/main/assets/licenses/file-tabs/NOTICE.txt) | Gradle 从原件生成标签和导航栏尺寸、命令次序和两条底角路径。Files 的 MIT 和 MPL 文本、WinUI 的 MIT 文本随包提供 |
| 桌面 IDE | [VS Code 1.105.1 原始主题](../../app/src/main/assets/ide-ui-desktop)和[许可说明](../../app/src/main/assets/licenses/ide_ui_desktop/NOTICE.txt) | 使用明暗 Modern 主题和各自继承的 Plus、VS 两层语法颜色。按 MIT 许可分发 |
| 桌面图片 | Pinta 的 [style.css](https://github.com/PintaProject/Pinta/blob/9fedfda29ef9847fa08177ff48e3630bf37f514f/Pinta.Resources/Resources/style.css) 与[矩形选区光标](https://github.com/PintaProject/Pinta/blob/9fedfda29ef9847fa08177ff48e3630bf37f514f/Pinta.Resources/Resources/Cursor.RectangleSelect.png) | 用原始样式参数设置工具与画布，用原始位图绘制选区光标。[MIT 许可](../../app/src/main/assets/licenses/media_ui_desktop_pinta/license-mit.txt) |
| 桌面视频 | OpenRV 的 [source.ui](https://github.com/AcademySoftwareFoundation/OpenRV/blob/d96c62cb40517e0e4a41151db478a9f288652690/src/plugins/rv-packages/session_manager/source.ui) | 读取原表单的行号、控件、尺寸和重置命令。Android 使用本地化标签和已有修剪引擎，不显示会话同步项。[Apache 2.0 与声明](../../app/src/main/assets/licenses/media_ui_desktop_openrv) |
| 桌面音乐 | Museeks 的[默认唱片图](https://github.com/martpie/museeks/blob/4399bd25390aceb99709ec43d28f636764168b3e/src/assets/placeholder.png) | 缺少音频封面时加载。[MIT 许可](../../app/src/main/assets/licenses/media_ui_desktop_museeks/LICENSE) |
| 文件 | [资源映射表](../../app/src/main/assets/licenses/files_ui_documentsui/NOTICE.txt) | 侧栏位置、面包屑、列表、网格、选中反馈、搜索栏、预览内容与选择器背景 |
| IDE | [两份布局](../../app/src/main/assets/licenses/ide_ui/NOTICE.txt) | 模板卡片、筛选项与编辑标签。应用市场复用同一份筛选布局 |
| 图片 | [DomainAspectRatio.kt](../../app/src/main/java/io/github/androiddesktop/media/imagetoolbox/DomainAspectRatio.kt) | 生成比例选项和自定义值 |
| 视频 | [media_ui_item_frame.xml](../../app/src/main/res/layout/media_ui_item_frame.xml) | 填入每个片段的实际首帧 |
| 浏览器 | [四份样式表](../../app/src/chromium) | 构建时按 Android 分支生成样式，分别用于历史、收藏和下载项 |
| 文档、表格 | [工具栏与标签栏](../../app/src/main/assets/office/jsuites) | 随 APK 离线分发，绑定既有的编辑命令和工作表切换 |
| 电脑窗口 | [窄窗列表](../../app/src/main/res/layout/remote_ui_bookmark.xml) | 搜索并打开已连接电脑主动共享的窗口 |
| Windows 应用 | [快捷方式布局](../../app/src/main/res/layout/winlator_shortcut_list_item.xml) | 展示运行环境扫描到的程序名、可执行文件名及菜单 |
| 终端 | [termux-extra-keys.txt](../../app/src/main/assets/termux-extra-keys.txt) | 解析两行按键和长按操作 |

本版纳入 Git 的 58 份输入均与上游原件逐字节相同。前 43 份用 cmp 核对，15 份桌面资源用原始字节比较。未将许可证、改名之外有改动的文件、上个版本已有的资源或 Android 编译后的二进制 XML 计入。

### 查看两种形态

在本地打开[双形态对照页](../../test/longterm/Androiddesktop-ui.html)，从 24 组场景中选择一组，再切换桌面或手机。原图按自身像素尺寸显示。切换形态时保留查看位置，换应用时回到左上角。对照页与同目录的 PNG 文件可以一起离线查看。

| 画面 | 桌面 | 手机 |
| --- | --- | --- |
| 目录 | [真机标签栏](../../test/longterm/ui-real-file-tabs.png) · [编辑完整路径](../../test/longterm/ui-files-ui-desktop-address.png) | [已开目录](../../test/longterm/ui-files-ui-mobile-tabs.png) · [真机多选](../../test/longterm/ui-real-file-selection.png) |
| IDE | [代码与工程树](../../test/longterm/ui-ide-desktop-same-width.png) | [同宽编辑页](../../test/longterm/ui-ide-phone-editor.png) |
| 图片 | [调色与工具栏](../../test/longterm/ui-media_ui_color_desktop.png) | [同宽底部工具](../../test/longterm/ui-media_ui_color_phone.png) |
| 视频 | [时间线与速度选项](../../test/longterm/ui-media_ui_edit_desktop_wide.png) | [同宽片段页](../../test/longterm/ui-media_ui_edit_phone.png) |

### 真机核对范围

文件 4 项、IDE 3 项、图片与视频 5 项，共 12 项应用操作在真机分批通过。合入多窗口调度并修正缩窗预览后，在 0.8.5 构建号 196 上核对了受影响的三项操作。文件从手机切回桌面后保留窗口并恢复窗控。桌面剪辑在缩窗后仍显示完整片段。手机打开剪辑器后沿用触控布局，返回时确认未保存的修改。

验收使用独立应用 ID 后缀 `.builtinui` 和 AndroidJUnitRunner。本次 Android 12 真机拒绝在私有虚拟显示区域启动 Activity，使用 `privatePanel=false` 在实体屏幕上运行。正式包未被替换。IDE 使用独立的主题和字体配置。文件名以 `ui-real-` 开头的图片以及两张终端扩展键图截取真机前台的应用区域，其他界面图由测试包按控件实际尺寸绘制，视频画面取自 TextureView。两者均不拉伸到设备屏幕。离屏输入框按 [Material 1.13 的布局回调](https://github.com/material-components/material-components-android/blob/84c0e6d6d493fcf176d2099683245b78afbeb78d/lib/java/com/google/android/material/textfield/TextInputLayout.java)留出图标位置，工具面板按自身窗口边界处理系统栏。选择器、浏览器、文档、终端和录屏的测试输入均由测试包生成。

| 用例 | 验收内容 | 证据边界 |
| --- | --- | --- |
| FileUiMigrationTest | 桌面中键与侧栏打开目录，切换、复制、关闭、恢复标签，检查前进和返回。手机用抽屉切换目录。手机启动后切回桌面，检查原窗口、窗控留白、预览与多选 | 对照 4 个真实背景层与原始 DocumentsUI 图形。文件名、工具按钮、路径和缩略图是项目自己的内容 |
| IdeUiMigrationTest | 项目与模板、筛选、编辑、切换文件、文件树、输出面板。紧凑布局使用 1.35 倍字体。同宽切换桌面和手机，检查草稿、光标和快速打开 | 独立加载 Material 筛选布局，比较选中与未选中两项的自然尺寸和静态像素。编辑器内容不在该像素比较内 |
| MediaUiMigrationTest | 图片裁剪比例、调色、撤销重做、保存入口。视频播放、剪辑、分割、重排、倍速、分辨率和导出入口 | 核对 26 项比例的文字和次序、Pinta 光标与工具箱、OpenRV 修剪操作和 Museeks 封面。视频使用带红绿两段的测试片，按片段确认缩略图后，与原始 LibreCuts 帧布局比较。导出入口检查文件名，不作为完整编码验收 |
| BuiltinUiRenderingTest | 打开页、文本查找替换、终端、市场、录屏、共享窗口和 Windows 应用 | 核对两种模式下扩展键顺序、市场详情返回、工具栏位置和焦点，不实际录屏、安装第三方软件或建立远程连接 |
| BrowserCapabilitiesTest 与 OfficeUiMigrationTest | 收藏与历史菜单、保留网页状态、新建文档与工作表 | 在应用自己的 WebView 内执行，核对实际加载的样式和控件。不替代外部网页或 Office 文件兼容性测试 |
| ModelCatalogTest | 按关键词检索、筛出支持图片的模型、区分不同供应商的同名模型、确认后选择及停用后的状态 | 仅使用离线模型数据，不触发真实登录或模型请求 |
