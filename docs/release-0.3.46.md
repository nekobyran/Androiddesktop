# Androiddesktop 0.3.46

版本 0.3.46 / versionCode 50。**尚未发布。** GitHub 最新正式版本仍为 [v0.3.45](https://github.com/nekobyran/Androiddesktop/releases/tag/v0.3.45)。最终四 ABI 签名包已由最新生产源码构建，x64 保数据安装与启动冒烟通过；正式 Release 与 source ZIP 尚待上传。

## 顶栏与胶囊

- 按当前屏幕安全区同步测量两侧胶囊与中心时钟，覆盖左右不对称 Insets、窄屏 200% 大字号与 RTL；窗口内容及顶部 Dock、任务栏按实际栏高避让。
- 胶囊可见面 32dp、触摸区 48dp、内部图标 20dp；中央时钟最小宽度 64dp。
- 用户设置的胶囊透明度与圆角参数生效；时钟文本未变化时不再重复设置文本。
- RTL 下焦点高亮与图标按视觉方向对齐。
- 主窗口事件变化时直接刷新顶栏，不再等待 1 秒定时器刷新运行列表。

## 弹层

- 弹层限制在真实 Activity 可见区与 Insets 内，超出高度改为内部滚动；关闭控件保持 48dp 触摸。
- 150ms 锚点渐显缩放进入，遵循系统减少动画设置。
- 大字模式下受管 Material 说明窗底部按钮曾裁切 4px；正文现按可用高度滚动，标题与底部操作固定。

## x64 安装与启动冒烟

- 正式 x64 包以 `io.github.androiddesktop` / 0.3.46 / code 50 保数据 `install -r` 成功，并可直接启动 `MainActivity`。
- 恢复正式配置后再次启动为 COLD，耗时 579ms；采样 3 秒后进程存活且主界面在前台；采样期 `AndroidRuntime:E` 为 0，包名 ANR 匹配为 0。
- 该轮 Shizuku/Sui 显示“未运行”；未验证 CORE ready、真实第三方 VirtualDisplay 创建或 Root 授权，UI 冒烟不能推断核心成功。

## 桌面默认图标

源码核对：fresh Desktop profile 不自动播种默认图标，已有保存项保留。这是既有行为，不是本版新增功能；未在全新设备上实测，也未清空任何用户数据。

## Office 边界

本版未接入 XLSX 生产编辑器；XLSX 已有 Rust 模型、接口合同与待应用测试补丁。DOCX/ODT 仍为基础编辑。完整 WPS 级 Office、全面性能、远控等整体目标继续进行，本版只是其中一步。

## 验证状态

| 项目 | 状态 |
| --- | --- |
| R5 debug + test + Lint | 成功；Lint 0 error / 0 fatal / 263 warnings |
| 单元测试 | Gradle 单元任务 NO-SOURCE，不计为测试通过 |
| 顶栏最终运行 | 4/4 方法通过，0 失败、0 跳过；compact 6.622s、focus 4.269s、narrow 5.158s、small panels 2.826s |
| 无遮挡截图 | 9/9 张全新 PNG |
| 四 ABI 包 | `io.github.androiddesktop` / 0.3.46 / code 50，已签名 |
| 包体积 | 7,581,450–10,215,146 字节；ARM64 9,318,146 字节 |
| 打包门禁 | 四 ABI 签名与无 LibreOffice 打包检查通过；Gradle 3m55s |
| x64 安装/启动冒烟 | 通过；保数据 `install -r` 与 MainActivity 启动成功，COLD 579ms，3 秒存活，AndroidRuntime 0，ANR 0 |
| CORE / 第三方 VD / Root | 本轮未验证 |
| 发布资产 | 四个签名 APK 与 505 个文件的白名单源码包 |
| 手机 / 平板 | 本版未复验；仅 Android 15 / API 35 专用模拟器 |

compact 用例在 ticker 暂停后通过真实 Main 窗口验证 overflow、全部菜单项及逐项 focus；narrow 覆盖 320/360、200% 字体、非对称 Insets、RTL、draw、workspace、topDock 与消息岛；small panels 验证真实 360×260 Activity 的边界、滚动、动画与关闭。R4 曾读取旧 overflow 名单，前向修复 Main 窗口事件入口与 readiness 后，R5 对同 4 项复验通过。

原始 PNG、tree 与日志只留本机，不上传；发布脱敏汇总 [summary.json](../verification/release46-20261104/summary.json)。

## 性能

本版未完成新的成对性能测量，性能目标继续验证。

开源来源与许可证见 [README](../README.md)。