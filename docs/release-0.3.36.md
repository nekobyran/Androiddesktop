# Androiddesktop 0.3.36

## Shizuku 核心与真实窗口

- 核心启动改为 UserService 后台任务。界面等待结束后保留连接，晚到的服务继续启动，认证完成后自动恢复等待中的窗口。
- Shizuku 启动期间停止向其他特权后端落穿，恢复入口共用启动锁，避免并发拉起核心造成 socket 地址占用。
- 普通 shell 身份可创建真实 public own-content VirtualDisplay；具有 ADD_TRUSTED_DISPLAY 权限的身份继续使用可信显示及独立焦点能力。协议报告实际能力，目标任务和可见首帧均确认后才报告启动成功。
- 修正启动等待状态的显示与自动重试；保留真实失败的诊断。

## 自研 Office 进展

新增轻量 Rust DOCX/ODT 编辑保存模型，以及 XLSX 单元格、基础公式和保留原包内容的保存路径，源码随版本提供。宿主 Rust 测试已通过；新核心尚未替换 Android Office 界面与渲染引擎。

当前安装包仍内置原 Office 引擎，尚未达到约 20 MB；完整自研 Office、WPS 级生产能力和整套桌面升级仍在进行。本版本交付 Shizuku 启动及窗口修正，不代表全部升级目标已完成。

## 验证

四 ABI 正式签名包、Release Lint 与测试包构建通过。Android 15 x86_64 上，将真实已授权 Shizuku UserService 暂停 13064 ms 后恢复，同一服务自动完成核心认证及系统设置窗口首帧，期间没有无线 ADB 并发启动；真实点击进入 SubSettings，关闭后 DMS 中匹配的活动显示条目为 0。正式包设置下拉的触摸选择与持久化测试 1/1 通过。

原 Debug 启动状态测试 6/6、显示能力创建释放 1/1 为独立的早期证据；自研 Office 宿主 Rust 测试 119/119 通过。最终运行范围及截图见 `verification/shizuku-timeout/release-0.3.36-verification.json`。

普通显示上的受保护内容和应用启动限制由 Android 与目标应用决定。本版本的运行验证设备为 Android 15 x86_64 模拟器；其他系统和设备的对应能力仍需实测。
