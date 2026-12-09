# Androiddesktop 真机显示问题定位与转交稳档

日期：2026-09-03
项目：Android desktop
项目路径：D:\vibecoding\project\Androiddesktop
架构约束：Kotlin 薄显示层，Rust 核心逻辑

## 本次任务范围

继续定位并修复 Androiddesktop 在华为 BRQ-AN00 真机上的显示异常，重点是横屏刘海/挖孔区域造成的黑边、整体右移、壁纸不满屏以及系统 DisplayCutout 兼容裁切问题；同步检查 VR 桌面入口，避免同类问题重复出现。

## 真机与对照设备

- 华为 BRQ-AN00，ADB：JXB0221819006346
- 对照设备：OPD2404 / 其他无横屏 cutout 设备
- 华为横屏物理分辨率：2676 × 1236
- 华为横屏 DisplayCutout 左侧安全区：127 px

## 已确认根因

### 1. 系统 WindowManager 对 Activity 做 DISPLAY_CUTOUT letterbox

修复前华为真机 dumpsys 证据：

- `areBoundsLetterboxed=true`
- `letterboxReason=DISPLAY_CUTOUT`
- MainActivity 实际窗口 frame 从 x=127 开始，例如：`mFrame=[127,0][2676,1236]`
- 这说明黑边发生在 WindowManager 给应用分配窗口/Surface 之前，不是壁纸、Canvas、BlurView 或桌面布局自己画出来的。

根因是 Activity 已经采用 edge-to-edge，但没有显式允许内容延伸到 DisplayCutout 区域。

### 2. 应用根布局又把 displayCutout 当成整个桌面的 padding

原 `MainActivity.buildDesktopShell()` 对整个 root 使用：

`WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()`

随后直接 `root.setPadding(safe.left, safe.top, safe.right, safe.bottom)`。

因此即使系统 letterbox 被移除，壁纸、BlurTarget、桌面工作区、Finder、Dock 等仍会一起被 cutout 安全区向内推，形成第二层“内容偏移/壁纸不满”。

## 已落地修复

### MainActivity

1. 保持 edge-to-edge：
   - `WindowCompat.setDecorFitsSystemWindows(window, false)`

2. Android 11+：
   - `layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`

   Android 9/10：
   - `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`

3. Insets 改为分层处理：
   - `rootLayer` 不再整体吃 safe padding，保持 0 inset。
   - 壁纸、BlurTarget、桌面背景层允许真正铺满物理屏幕。
   - `shellContent` 单独使用 systemBars + displayCutout safe inset。
   - Finder、Dock、BottomBar、启动台、开始菜单、工具面板、缩放面板分别按自身所在边缘应用 safe offset。
   - 目标是“背景 edge-to-edge，交互控件 safe-area”。

### VrDesktopActivity

同步采用相同原则：

- `layoutInDisplayCutoutMode=ALWAYS/SHORT_EDGES`
- VR 空间预览背景允许铺满全屏
- 顶部控制栏、Dock、诊断框单独避让 systemBars + displayCutout

## 已验证结果

### 系统层修复真机验证通过

在华为 BRQ-AN00 安装包含 cutout window 修复的 Debug APK 后：

- `layoutInDisplayCutoutMode=always`
- `areBoundsLetterboxed=false`
- MainActivity `mFrame=[0,0][2676,1236]`
- Surface/Window 已覆盖完整横屏物理区域
- crash buffer 为空

说明系统级 127px 黑边已经确认消失。

### 编译验证

MainActivity Insets 分层后：

- `:app:compileDebugKotlin` -> BUILD SUCCESSFUL
- `:app:assembleDebug` -> BUILD SUCCESSFUL

加入 VR Insets 分层后再次验证：

- `:app:compileDebugKotlin` -> BUILD SUCCESSFUL
- 最终 `:app:assembleDebug` -> BUILD SUCCESSFUL in 1m 29s

最新 Debug APK（当时生成）：

- 路径：`app/build/outputs/apk/debug/app-debug.apk`
- 大小：34,009,718 bytes
- SHA-256：`7D680F5F5D4D66D981E0CCC2DC22332BE257CA9A8DB6DC9D05389A75AE4AF014`

## 当前尚未完成的最后一步

第二层 Insets 分层代码已编译并打包，但最终横屏视觉确认时华为真机处于：

- `mWakefulness=Asleep`
- Display viewport `isActive=0`

睡眠态 dumpsys 保留的是竖屏休眠 Configuration，因此不能把该数据当作横屏视觉验证。

出于安全边界，没有通过 ADB 绕过锁屏。

下一次继续时：

1. 手动点亮并解锁华为 BRQ-AN00。
2. 安装/确认安装当前最新 Debug APK。
3. 冷启动 `io.github.androiddesktop.dev/io.github.androiddesktop.MainActivity`。
4. 等待横屏稳定。
5. 核对：
   - `mFrame=[0,0][2676,1236]`
   - `areBoundsLetterboxed=false`
   - `layoutInDisplayCutoutMode=always`
   - Display orientation=1 / ROTATION_90
   - crash buffer 为空
6. 肉眼确认：
   - 壁纸铺满左侧刘海区域，不再出现 127px 黑边或整体偏右。
   - Finder/Dock/BottomBar 等交互控件没有被刘海遮挡。
   - 窗口工作区、启动台和弹出面板的安全间距正常。
7. 如视觉仍有偏移，优先检查具体浮层自身 LayoutParams margin，不要恢复 root 全局 cutout padding。

## 相关源码文件

本任务直接修改/关注：

- `app/src/main/java/io/github/androiddesktop/MainActivity.kt`
- `app/src/main/java/io/github/androiddesktop/VrDesktopActivity.kt`

注意：同一工作树存在大量其他并行任务修改，禁止使用 `git add -A`、clean、reset 或覆盖整个文件来提交本任务。

## 并行工作树注意事项

当前 Androiddesktop 工作树有大量并发修改与临时验证目录。后续操作必须：

- forward-fix，不回滚其他会话修改
- 不删除共享 `app/build`
- 不 kill 与本任务无关的 Gradle/Kotlin 进程
- 发布前重新检查 git status、源码稳定性、APK 时间戳和哈希
- 不使用旧的 release APK 冒充当前版本

## GitHub / Release 注意事项

用户要求稳定源码后推 GitHub 并建立正式 GitHub Release，而不是只打 tag。

发布前必须重新确认：

- 当前 HEAD / branch / versionCode / versionName
- GitHub 已存在 release/tag，避免撞版本
- 源码在构建期间未变化
- APK 是本次源码的新产物
- `apksigner verify`
- `aapt dump badging`
- 真机 smoke test
- SHA-256

不要发布旧 APK。

## 结论

已确定真机显示异常是“双重避让”：

1. 华为 WindowManager 因 DISPLAY_CUTOUT 做系统 letterbox；
2. Androiddesktop 自己又对整个 root 应用 cutout padding。

第 1 层已真机验证修复；第 2 层已完成显示层分层实现并通过 Kotlin/Debug APK 构建，剩余仅为设备点亮后的最终横屏视觉验收。
