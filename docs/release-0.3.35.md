# Androiddesktop 0.3.35

Android 本体正式签名版本，versionCode 38，包名 `io.github.androiddesktop`。沿用原发布签名，支持覆盖安装。

## 本版内容

- 同应用分身身份与独立窗口、Root 核心恢复、后台窗口画面占位和编码器回收改进。
- 内置浏览器收藏、历史与下载，桌面文件拖放和默认打开应用改进。
- 图片编辑与原分辨率导出、视频时间线基础剪辑与导出。
- LibreOffice 26.2.6.3 原生文档处理；修复普通 Draw 图元空白，以及 Writer 批注编辑、回复和解决状态操作目标错误。
- Android 系统组件绑定、配置、取消清理及启动台图标缓存改进。

## 安装包

| 文件 | 适用设备 |
| --- | --- |
| `Androiddesktop-release-arm64-v8a.apk` | 大多数 Android 手机和平板，优先选择 |
| `Androiddesktop-release-armeabi-v7a.apk` | 32 位 ARM 设备 |
| `Androiddesktop-release-x86_64.apk` | 64 位 x86 模拟器 |
| `Androiddesktop-release-x86.apk` | 32 位 x86 设备 |
| `Androiddesktop-0.3.35-source.zip` | 对应源码和构建脚本 |

## 验证

- 四 ABI Release 构建完成，APK v2/v3 签名验证通过。
- 普通 Draw、PDF 编辑、Writer/Impress 批注及批注界面组合回归 7/7 通过；原有像素、文字、解决状态和保存重开断言保留。
- 正式 x86_64 包在 MuMu 1 覆盖安装并运行；启动台、控制中心和工作区开关的六步交互均通过独立重放校验。
- 该模拟器 7 次冷启动平均 918.3 ms；六步界面交互样本共 67 帧，P95 为 42 ms。该样本仅覆盖上述界面操作。

## 仍在验收

Windows 远控键盘文字输入和完整多窗口压力性能仍在验证。本次发布交付 Android 本体，完整桌面升级目标继续推进。
