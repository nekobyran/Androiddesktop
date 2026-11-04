# Androiddesktop 0.3.47

versionCode 51。四种 ABI 的签名正式构建、三项 APK 运行验证及正式包启动检查已通过。

## 本次修复

- Office 窗口关闭时始终先提交页面输入，再判断是否需要保存。Rust 尚未标记 dirty 的输入法组合草稿也会进入这条流程。
- 顶部 Dock 始终显示时，工作区按 Dock 底边预留空间，窗口标题不会被盖住；开启自动隐藏后释放这部分空间。沿用原有安全区、字号、Dock 偏移与反射厚度。
- XLSX 核心增加稳定工作表 ID、已用范围和稀疏批量计算接口。每批共用一个求值器及缓存，公式原文与显示值分开返回，单格错误不会使整屏读取失败。
- 非有限数值使用结构化错误返回 `#NUM!`；公式错误退出时恢复依赖栈，后续单元格不会被误判为循环引用。

## 验证

| 验证项 | 结果 |
| --- | --- |
| Rust 宿主完整串行门禁 | 263/263，0 跳过；格式检查和 Clippy 通过，7 项既有警告 |
| Android 工作簿 JNI 保存、重开和计算查询 | 1/1，0.027 秒 |
| 真实输入连接、dirty=false 关闭、保存并重开 DOCX | 1/1，4.885 秒 |
| 320/360dp、大字体、RTL、安全区及顶部 Dock 避让 | 1/1，5.531 秒；包含自动隐藏后的工作区恢复 |
| Debug、测试 APK 和 Lint | 四种 ABI 构建通过；Lint 0 错误、0 fatal、263 警告；JVM unit 任务为 NO-SOURCE |
| 签名正式构建 | 四种 ABI 通过，9 分 7 秒；包名、版本及 v2/v3 签名已核对 |
| 正式 x86_64 包保数据更新与启动 | COLD / 666ms；3 秒采样后仍存活且在前台，自身 AndroidRuntime 错误及包名 ANR 匹配均为 0 |

Android 运行验证使用专用 Android 15 / API 35 x86_64 模拟器。原有数据、包启用状态及显示设置均已恢复。Office 首轮触摸检查失败后，测试改为等待两个绘制帧内的完整物理矩形稳定，并保留输入提交与保存重开的严格断言；仅复测这一用例。首次并行宿主门禁中有一项既有 XML 写回用例遇到 Windows 访问拒绝，最终串行完整门禁通过。

## 安装包与源码

| ABI | 文件 | 字节数 |
| --- | --- | ---: |
| ARM64 | `Androiddesktop-release-arm64-v8a.apk` | 9,350,914 |
| ARMv7 | `Androiddesktop-release-armeabi-v7a.apk` | 7,597,834 |
| x86_64 | `Androiddesktop-release-x86_64.apk` | 10,211,062 |
| x86 | `Androiddesktop-release-x86.apk` | 10,264,298 |

源码包按 508 个明确文件导出，原始设备截图、日志、跟踪文件与签名材料留在本机。脱敏验证信息见 [summary.json](../verification/release47-20261105/summary.json)。

## 当前能力边界

本次 XLSX 增量属于 Rust 核心接口，生产表格编辑窗口尚未接入，完整样式解析仍标记为不支持。当前生产文档编辑入口支持 DOCX/ODT；完整 WPS 级 Office、其余格式与表格创作能力继续开发。

本轮模拟器的 Shizuku/Sui 未运行，以上内置程序用例不代表第三方 VirtualDisplay、手机或平板 CORE 启动通过；受控多窗口性能对比也仍待完成。完整升级目标保持进行中。

错误码和空范围表达参考 calamine（MIT），具体来源见 [README](../README.md)。没有引入新的 Office 引擎或依赖。
