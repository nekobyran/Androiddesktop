# Shizuku 启动与真实应用显示

## 2026-10-24 模拟器证据

专用 MuMu Android 15/API 35 实例：index 2，创建时间戳 1792820406245259，ADB 127.0.0.1:16448。旧正式版本 0.3.35 经官方 Shizuku 13.6 的真实权限弹窗授权。

- Root 后端授权至核心认证约 0.78 秒，至相机任务确认首帧约 1.86 秒。
- shell UID 2000 冷启动出现 Shizuku 与 Wireless ADB 同时拉起核心，后者进程因 LocalServerSocket 地址占用退出。日志：`verification/shizuku-timeout/old-shell-cold.log`。
- 此系统的 shell 身份没有 ADD_TRUSTED_DISPLAY。旧代码在创建显示前主动抛错，核心认证成功也无法创建应用窗口。

## 修正契约

UserService 的启动请求快速入队，清理、进程创建与就绪观察由服务负责。界面的有限等待结束后保留连接和启动；晚到的连接继续推进，认证 ping 成功才发出 core-ready。MainActivity 收到事件后重试未启动的应用窗口。启动期间不落到另一个后端并行创建核心；真实失败保留终态诊断。

显示按实际能力创建。持有 ADD_TRUSTED_DISPLAY 的核心创建可信显示，并使用相应独立焦点/显示组标志；其他 shell 核心使用 PUBLIC、OWN_CONTENT_ONLY、PRESENTATION、SUPPORTS_TOUCH、DESTROY_CONTENT_ON_REMOVAL 标志创建真实显示，不请求需要可信权限的显示组、常亮解锁或独立焦点标志。协议原有 trusted 字段报告实际值，不将 public 显示标为 trusted。

普通显示上的应用启动、安全内容、焦点与输入仍由 Android 权限及目标应用策略决定；创建显示本身不等于成功启动应用。既有验收继续要求指定任务位于该 display，并解码得到可见首帧。

## 开源参考

| 来源 | 借鉴内容 | 许可 |
| --- | --- | --- |
| [RikkaApps/Shizuku-API UserService](https://github.com/RikkaApps/Shizuku-API/blob/master/demo/src/main/java/rikka/shizuku/demo/service/UserService.java) | UserService 生命周期和 Binder 调用职责；启动任务脱离 UI 等待预算 | Apache-2.0 |
| [Genymobile/scrcpy NewDisplayCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/NewDisplayCapture.java) | 独立应用显示的基础标志和版本相关显示能力 | Apache-2.0 |
| [AOSP Android 15 DisplayManagerService](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/services/core/java/com/android/server/display/DisplayManagerService.java) | TRUSTED、OWN_DISPLAY_GROUP、ALWAYS_UNLOCKED 的系统权限边界 | Apache-2.0 |

以上为逻辑参考，没有引入额外成品显示引擎。修复版构建和运行结果以 `verification/shizuku-timeout/` 后续记录为准；旧版 Root 成功不能替代修复版 shell 验证。

## 修复版首轮运行

四 ABI Debug APK、测试 APK 和 Lint 已通过。真实 UID 2000 的 Shizuku UserService 在缺少 ADD_TRUSTED_DISPLAY 的模拟器上创建 public 显示，能力测试完成创建和释放；启动状态测试 6/6 通过。

将真实 UserService 进程暂停约 9 秒后启动系统设置窗口，期间宿主报告 terminal=false 并保持等待；恢复同一进程后，core-ready 自动触发窗口继续创建，任务 20 在 display 3 上获得可见首帧。点击互联网行后系统任务进入 SubSettings。关闭窗口后 DisplayManager 已无匹配的虚拟显示；WindowManager 仍保留无焦点的空显示记账容器，历史暂停 Activity 的 taskId 为 -1，不能把这个结果扩大为全部系统记账对象已消失。

首轮证据：[runtime-verification.json](../../verification/shizuku-timeout/runtime-verification.json)。该轮之后新增的恢复入口共享锁和设置下拉触摸回归用例，按下一轮构建及运行记录验收。

## 0.3.36 正式包运行

最终签名包为 `io.github.androiddesktop`、versionCode 39，四 ABI 构建通过。Shizuku 管理器真实授权后，核心由 UID 2000 的 UserService 自行启动。将该服务 PID 6573 暂停 13064 ms，界面观察窗口结束后仍保持非失败状态；恢复同一 PID 后，自动认证就绪并将系统设置任务 31 启动到 public display 5，得到可见首帧。整个过程没有由 PC 手动启动 Androiddesktop 核心，也没有落穿 Wireless ADB。

通过宿主窗口点击“互联网”后，实际目标为 `com.android.settings/.SubSettings`。关闭窗口后，DMS 中匹配本应用的活动显示条目为 0；WMS 的空显示记账容器仍可保留。图片、延迟摘要及最终交付范围见 [release-0.3.36-verification.json](../../verification/shizuku-timeout/release-0.3.36-verification.json) 和 `final-release-delay/`。

延迟方法覆盖已授权 UserService 的启动观察与恢复，不能代表所有 OEM 或首次权限弹窗场景。运行目标为 Android 15 x86_64；ARM64、ARMv7、x86 的证据为正式构建与签名验证。
