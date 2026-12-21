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

### 其他十个入口的参照和范围

下列项目按应用用途及可复用边界选择，仍未迁移。实际复制文件前需核对对应版本的文件许可及依赖。既有固定版本链接见上表。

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
