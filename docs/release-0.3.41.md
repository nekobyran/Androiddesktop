# Androiddesktop 0.3.41

## 显示模式切换修复

- 修复快速来回切换模式后，旧截图回调重新应用过期模式的问题。
- 修复窗口首帧尚未绘制时切换模式不能生效的问题。
- 界面重建和核心状态刷新保留已应用的模式，避免提前读取尚未提交的设置而改变桌面、DPI 和文字大小。

## 正式签名包验证

正式 0.3.41／code 45 的 x86_64 APK 已在专用 MuMu 2（Android 15）覆盖安装 0.3.40／code 44，保留原签名与应用数据。真实包冷启动成功；新构建并正式签名的测试 APK 对正式宿主运行两项公开界面回归，**2/2 通过、无跳过，用时 12.644 秒**：

- 已授权 Shizuku 核心创建窗口并显示 Settings；
- Settings 打开子 Activity 后仍保留在原桌面窗口。

两项测试分别使用真实 display 18、19。另一次手动打开 Settings 时，核心为 shell UID 2000，Settings 与子页位于 display 17，宿主留在默认显示器。Android 原始截图中桌面和窗口内容方向正常；MuMu 的 Windows 前端截图把横屏内容旋转到竖屏区域，宿主方向验证仍未通过。Android Lint 为 0 错误、250 项已有警告。

## 模拟器源码回归

当前源码的 Debug APK 在 MuMu 2（Android 15）已通过：

- bootstrap、显示模式与焦点相关的 13 项回归；
- 3 项 Dropdown 加真实 VirtualDisplay、子 Activity 回归；
- 连续三轮真实 UI 撤销授权、关闭旧核心进程、重新允许授权并显示 Settings 首帧；三轮均创建新的 shell UID 2000 核心进程。
- 从移动模式 224 DPI／1.0 字号切到桌面模式 160 DPI／1.35 字号，保留同一个宿主 Activity，再打开 Settings 与 Shizuku 两个真实窗口。交替焦点并按音量键四次后，桌面模式、DPI、字号和原任务均保留，音量也恢复原值。

完整模式切换与双窗口音量专项通过，JUnit 用时 10.119 秒。三轮冷授权的整个回归流程分别用时 4.657、4.627、4.584 秒；这些数字包含授权交互与验证步骤，测试环境为模拟器。

四个 ABI 均提供正式签名 APK；大多数 ARM64 手机选择 `Androiddesktop-release-arm64-v8a.apk`。ARM64 包约 212.2 MiB，32 位 ARM 包约 148.9 MiB，目前仍包含生产 Office 引擎。源码与验证记录随版本提供。

## 自研 Office 进度

Office COW 宿主测试 200 项、14 项 JNI 格式回归与 strict Clippy 全部通过。Debug 构建的 2000 段样式微基准 p50/p95 为 20.758 / 25.280 ms，复跑为 22.299 / 29.921 ms。这组数字是 Debug 下的样式处理耗时，不衡量 Release 包体与 UI 帧率，也不与物理机基线比较增速。

正式 Office 窗口仍使用 LibreOffice 引擎。完整自研编辑界面、WPS 级功能覆盖与约 20 MB 安装包目标仍在开发中，本版本没有完成这些目标。
