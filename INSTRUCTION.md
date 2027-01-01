# Androiddesktop 开发规范（图标 / 视觉）

本文件约束所有后续开发。修改本工程前先阅读本文件；新增 UI 反例一律不接受。

## 1. 图标使用规范

### 1.1 内部功能性操作图标 = Material Icons

- 所有内部功能性入口（顶栏、控制中心、设置面板、底栏、工作台、文件管理、媒体面板等）统一使用 `app/src/main/res/drawable/ic_*.xml` 中的 **Material Icons 矢量图**（24dp viewport，`android:fillColor="#FFFFFFFF"` 由 tint 覆盖）。
- 新增图标命名统一为 `ic_<语义>_24.xml`，语义用英文小写下划线，禁止用中文或拼音命名。
- 不允许在功能入口继续使用 `android.R.drawable.*` 旧系统图标（已在设置页导航替换完成）。历史存量文件按新需求逐步替换，新增代码禁止引入。
- 图标着色一律走 tint，禁止把颜色写死进 path 的 `fillColor`（除占位白色）。

### 1.2 自有应用图标 = SVG

- 自有应用（内置工具 App、浏览器、文件、Office、媒体编辑器等）的应用图标使用 **SVG** 定义，并经 `SvgAppIconRenderer` 渲染为 Drawable。
- 本规范只约束「用什么图、怎么配色、以谁为准」；SVG 解析与渲染实现由图标渲染模块负责，UI 层不重复实现。
- 应用图标配色遵循 Material 3 动态色：底色/前景从主题色板取，随主题与莫奈取色变化，禁止固定硬编码品牌色造成亮暗主题下失衡。
- 内部 UI 图标（第 1.1 节）和应用图标是两套体系：前者用 Material 矢量，后者用 SVG；不要在应用图标位置塞 Material 图标，反之亦然。

### 1.3 配色随主题

- 所有图标颜色从 `Material3Tokens`（`OnSurface` / `OnSurfaceVariant` / `Primary` 等）取，禁止绕过主题直接写 `Color.WHITE` 等常量。
- 图标在不同 surfaceStyle（Gaussian / Acrylic / Transparent / Solid）下都要保证对比度；透明底场景用 `OnSurface` 系列。

## 全局弹窗

- 应用内提示、确认、列表、单选和表单统一使用 `AppWindowDialog(context)`。天气、快捷键说明等自定义整页内容使用 `AppWindowPanel`。已有窗口可直接复用 `DesktopMaterialDialogHost.showDesktopMaterialDialog`。
- 展示时读取当前显示模式。桌面模式必须通过窗口管理器打开独立浮动窗口，允许移动、最小化、恢复和关闭。禁止业务页面直接创建 Material、Android 或 AppCompat 弹窗，禁止添加全屏黑色遮罩。
- 台前调度的独立页面通过 WindowPrompt.create(activity) 接入同一个 AppWindowDialog。桌面模式在当前页面打开可拖动的 WorkbenchDialog。
- Flutter 桌面遥控端使用 `showDesktopWindow` 与 `DesktopWindowContent`，禁止创建带遮罩的模态路由。
- 移动模式沿用原弹窗样式和交互。系统权限和身份验证由 Android 负责。新增入口需核对按钮校验、取消、关闭回调和焦点恢复。

## 2. 胶囊与圆角规范（Material 3）

- 独立控件、图标底板和按钮的圆角取短边一半。窗口、连续分组和会裁切内容的多行面板使用 2dp 小圆角。背景、描边、裁剪和按压层使用相同轮廓。

- 胶囊控件（按钮、滑块轨道）圆角 = 组件高度的一半，得到两侧全圆的胶囊形；横向胶囊长宽比约 3:1，避免正圆或过度药丸。
- 复用 Material 组件（`Slider`、`MaterialButton`、`MaterialCardView`）的既有能力，只调绘制参数，不为视觉 novelty 重造控件。
- 复用封装见 `DesktopCapsuleControls`：胶囊按钮 `capsuleButton`、胶囊轨道 `styleCapsuleSlider`、展开/收起 `animateExpandIn` / `animateCollapseOut`。

## 3. 动效规范

- 按压反馈：100–160ms（取 120ms），缩放 `0.97`。
- 常规展开/收起/卡片切换：150–250ms（取 200–210ms），统一 `MotionTokens.EaseOut`。
- 减少动效（系统关闭动画）时直接落到终态，不播放过渡。

## 4. 底栏布局模式

- 底栏支持四种布局：`FullWidth` 全宽、`SingleIsland` 单岛、`DoubleIsland` 左右双岛、`TripleIsland` 左小岛+中间大岛+右小岛。
- 布局生成统一走 `DesktopBottomBarVariants.build(...)`；底栏与屏幕底边默认间距由 `bottomBarBottomGapDp` 控制（默认 18dp）。

## 5. 顶栏展开卡片

- 三段式顶栏的展开面板与栏段之间留 8 dp，不画内凹连接弧，不改变栏段宽度。面板以触发位置对应的上沿为缩放中心，背景和内容一起从 74% 放大，使用 MotionTokens.Underdamped 在 300 毫秒内回弹至原尺寸。收起时再次点击同一入口要从当前比例继续。
- 其他布局沿用 DMS Connected 连接弧与 150 毫秒开合时序。关闭系统动画时所有布局直接显示最终状态。

## 6. hegimi 与 AinaVol

- hegimi 的能力优先由插件实现。界面、交互、账号授权、额度、模型、工具、系统提示词、记忆和壁纸先复用或扩展现有插件，沿用统一的发现、授权、启停和隔离机制。只有插件与宿主适配都无法实现时才改 AinaVol 上游核心，记录接口缺口和必要改动，禁止在上游写入 hegimi 专属业务。
- 只有现有插件接口无法满足需求、确实必须修改核心时，才允许改动宿主或共享核心。修改前说明插件接口缺少的能力和必须改动核心的原因。核心只补充必要的通用接口，具体界面和业务逻辑仍由插件实现。

- AinaVol 是两项目共用框架的上游。hegimi 的共用 Agent 核心、协议和插件机制优先在 AinaVol 改进，Androiddesktop 按明确版本接入，并提供 Android 平台的窗口、权限和执行适配。
- hegimi 新增功能按插件合同交付。内置官方插件与用户插件共用发现、授权、启停和隔离机制。
- hegimi 的内置 AI 使用 `app/libs/ainavol-embedded-agent-v1-api24.aar` 中的 `ai.ainavol.sdk.EmbeddedAgentNative`。Kotlin 入口为 `AinavolEmbeddedAgentSdk`；模型循环、模型目录、设置和工具都由已验证 APKG 插件提供，不在 Kotlin 层复制 Agent 循环或工具实现。
- ChatGPT 账号连接、可用模型和剩余额度由内置官方插件提供。账号连接和模型调用使用服务授权的接口，不依赖下载或启动额外原生程序包。界面显示服务实际返回的额度及其来源，账号凭据由宿主保管。
- 接入顺序和验收项见 [AinaVol Agent SDK 接入](docs/AINAVOL-AGENT-SDK.md)。

## 7. 发布版本号

- 正式版本号固定为三段，每段只能是 0 到 9 的一位十进制数字。末位满 9 向前进位，0.0.9 的下一版是 0.1.0，0.9.9 的下一版是 1.0.0。
- Android 的 versionCode 独立递增。源码中的 versionName、发布目录、安装包文件名和 GitHub Release 使用同一版本号。已发布的历史标签保持不变。

## 8. 内置应用密度与首帧

- hegimi 是内置界面的密度参照。设置、浏览器、文件、媒体、Office、引导页和其他自有应用统一读取当前模式的 GlobalUiScale。桌面和移动模式各自保留缩放与字号设置。
- 原生界面使用已应用显示配置的 Activity 上下文，几何尺寸用 dp，文字用 sp。需要重新计算配置时，从未缩放的 applicationContext 或 platformContext 读取系统基线，禁止对已包装的资源再乘一次缩放。
- 内置 WebView 外壳以当前窗口实际像素宽度除以目标密度得到 CSS 视口宽度。目标密度为 densityDpi 除以 160，初始比例为目标密度除以 devicePixelRatio。外壳的一个 CSS 像素对应一个桌面 dp。字号只换算一次，使用 textZoom 或页面自身的 fontScale。Office 已在编辑器中应用字号，保持 textZoom 为 100。
- 首次显示、改变窗口尺寸、切换模式、调整缩放或字号时同步配置。应用自身的工具栏、菜单和弹窗遵循上述标准。网页正文、文档、图片和视频保留各自的内容缩放与手势，不套用外壳的固定缩放。
- 首次显示内容前应用当前主题、用户皮肤与密度。壁纸解码和界面初始化可并行，加载失败要显示错误并恢复可操作的界面，不用固定等待时间掩盖闪屏。
