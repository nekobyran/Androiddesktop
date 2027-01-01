# Androiddesktop 开发规范

修改前必读。超过 225 行时主动精简，保留全部约束。

## 菜单与弹窗

- 除非需求明确指定其他形式，所有操作菜单默认与桌面图标菜单一致。长按、右键和更多操作共用 `KotlinDesignActionMenu`，沿用图标、分组、危险项、子菜单、定位与动效，不另建系统 `PopupMenu` 或仿制样式。
- 提示、确认、列表选择与表单用 `AppWindowDialog(context)`，天气、快捷键等整页内容用 `AppWindowPanel`，已有窗口可用 `DesktopMaterialDialogHost.showDesktopMaterialDialog`。业务页禁直接创建 Material、Android 或 AppCompat 弹窗。
- 在 show 时按当前页面实际显示模式分流。只有移动模式允许使用 Material、Android 或 AppCompat 系统弹窗。桌面模式一律用独立的 BorderlessDesktopWindow，可移动、最小化、恢复和关闭，禁止全屏遮罩、调暗或模糊整个宿主。主桌面接入窗口管理器，台前调度等独立 Activity 用 ActivityWindowHost，找不到 MainActivity 不得回退到官方弹窗。调用方传当前页面上下文，禁止传 Application。
- 浏览器和网页应用的原生提示、确认、输入和离开页面确认统一通过 AppWindowChromeClient 转交 AppWindowDialog。hegimi 和办公编辑器内的网页表单使用 showAppWindow，桌面模式以无遮罩、可拖动和最小化的页面窗口打开。Flutter 遥控端用 showDesktopWindow 和 DesktopWindowContent，禁带遮罩的模态路由。
- 移动模式保留原弹窗样式与交互。系统权限和身份验证由 Android 处理。新增入口核对按钮校验、取消、关闭回调与焦点恢复。

## 图标与控件

- 内部操作只用 Material Icons 矢量图，放在 `app/src/main/res/drawable/ic_<英文小写下划线语义>_24.xml`。视口 24 dp，路径仅用占位白色 `#FFFFFFFF`，颜色由 tint 设置。禁新增 `android.R.drawable.*`，旧图标随需求替换。
- 自有应用图标只用 SVG，由 `SvgAppIconRenderer` 渲染，UI 不重复解析。前景和底色随 Material 3 主题与莫奈取色变化，不写死品牌色。
- 图标统一取 `Material3Tokens`，不直接写颜色常量。各材质保证对比度，透明底用 OnSurface 系列。
- 圆角按同圆心计算。窗口、弹窗和独立面板使用 24 dp 外圆角，嵌套面板按外半径减实际内缩量，且不超过自身短边的一半。只有内缩耗尽半径或连接处无法同心时才用 2 dp 小圆角。独立圆形图标、按钮和轨道按短边一半计算。背景、描边、裁剪、按压和动画共用轮廓，全屏贴边保留直角。
- 复用 Material 的 Slider、MaterialButton、MaterialCardView，只调绘制参数。胶囊按钮、滑轨和展开收起用 `DesktopCapsuleControls` 的 capsuleButton、styleCapsuleSlider、animateExpandIn、animateCollapseOut。

## 动效与栏位

- 按压缩至 0.97，耗时 100–160 ms，默认 120 ms。常规开合、卡片切换用 `MotionTokens.EaseOut`，耗时 150–250 ms，默认 200–210 ms。减少动效或系统关闭动画时直接显示终态。
- 底栏由 `DesktopBottomBarVariants.build` 生成 FullWidth 全宽、SingleIsland 单岛、DoubleIsland 左右双岛或 TripleIsland 中大两小三岛。`bottomBarBottomGapDp` 默认 18 dp。
- 中央灵动岛以当前胶囊位置和大小为起点展开，收起时回到原位。顶栏材质仅由栏段绘制，内部组件不重复铺底。弹层共用背景模糊，文字和图标保持清晰。
- 三段式顶栏与其他面板间隔 8 dp，不画连接弧，不改栏宽。背景和内容以触发位置对应的上沿为中心，从 74% 用 `MotionTokens.Underdamped` 在 300 ms 内回弹。收起中再点同一入口，从当前比例继续。
- 其余布局的非灵动岛面板用 DMS v1.5.3 Connected 和 `DmsConnectedPopout`，紧贴栏底，上沿内凹 23 dp，下沿与内容按同心圆角裁剪。沿用 Material 3 配色和 DMS Material 的 150 ms 开合，切换时按位移和尺寸变化计算时长。

## 内置应用与首帧

- 以 hegimi 为密度参照。所有自有应用及工具栏、菜单和弹窗读取当前模式的 `GlobalUiScale`，桌面与移动分别保存缩放和字号。首次显示、窗口改尺寸、切换模式或缩放字号变化时同步。
- 原生界面用已配置显示的 Activity，尺寸用 dp，文字用 sp。重算只读未缩放的 applicationContext 或 platformContext，禁重复缩放。
- WebView 外壳目标密度为 densityDpi / 160，CSS 视口宽为窗口像素宽除以目标密度，初始比例为目标密度除以 devicePixelRatio。一个 CSS 像素对应一个桌面 dp。字号仅用 textZoom 或页面 fontScale 之一，Office 编辑器已处理字号，textZoom 保持 100。网页正文、文档、图片和视频保留自身缩放与手势。
- 首帧前应用主题、皮肤和密度。壁纸解码可与初始化并行，失败需报错并恢复操作，不用固定延时掩盖闪屏。

## 浏览器插件

- 浏览器核心只负责 WebView 生命周期、标签页与窗口、导航、权限隔离、插件注册分发和独立设置页容器。下载、收藏和历史、查找、分享、站点偏好、主页和外观、Cookie 导入、密码簿、hegimi 联动等均由插件提供。新增功能先实现插件，不允许在核心另设绕过插件的入口。
- 插件声明菜单、设置和事件。关闭时同步撤销入口、监听与规则，不删除用户数据。使用已有 Material 3 设置控件，主页支持图片、视频、缩放、模糊和遮罩，背景媒体离开主页时暂停。
- hegimi 可通过现有授权安装工具编写和应用自身插件和浏览器插件。沿用清单校验、隔离运行、更新回滚和变更广播。用户插件仅有声明式浏览器权限，禁止读取 Cookie、密码、任意网页数据或向页面注入脚本。
- Cookie 工具只接受用户明确选择的文件，先显示当前 HTTPS 站点和数量，确认后批量写入。密码簿使用 Android Keystore 加密，按 HTTPS 来源和端口隔离，验证设备身份后由用户选择保存、填入或删除。不得把凭据交给模型、第三方插件、日志或剪贴板。

## hegimi 与 AinaVol

- HM 功能与修改通过插件交付，涵盖界面、交互、账号、额度、模型选择与请求、工具、系统提示词、记忆和壁纸。优先扩展现有插件，官方与用户插件共用发现、授权、启停和隔离机制。
- 仅插件接口不足时改宿主，仅宿主适配也无法满足时改共享核心。事先说明并记录接口缺口和必要性，只补通用接口，专属业务和界面留在插件。共用 Agent 核心、协议与插件机制在上游 AinaVol 改进，Androiddesktop 按明确版本接入，适配窗口、权限和执行。
- 内置 AI 经 `AinavolEmbeddedAgentSdk` 调用 `app/libs/ainavol-embedded-agent-v1-api24.aar` 的 `ai.ainavol.sdk.EmbeddedAgentNative`。模型循环、目录、设置和工具由已验证 APKG 插件提供，Kotlin 不重复实现。
- ChatGPT 连接、可用模型与剩余额度由内置官方插件提供。连接和调用只用服务授权接口，不另下载或启动原生包。宿主保管凭据，界面显示真实额度和来源。按 [SDK 接入文档](docs/AINAVOL-AGENT-SDK.md) 接入验收。

## 发布

正式版本为三段单个十进制数字，满十进位。Android versionCode 独立递增。versionName、发布目录、APK 文件名与 GitHub Release 版本一致，已发布标签不改。
