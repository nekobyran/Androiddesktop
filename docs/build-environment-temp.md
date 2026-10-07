# 构建环境：C: 盘 TEMP 不可写（本机根因）

本机 `C:\Users\Administrator\AppData\Local\Temp` 对部分进程**不可写**。任何把临时文件
放在 `%TEMP%` 的构建步骤都会失败，症状千奇百怪，很容易误判成别的问题。

## 症状清单（都是同一个根因）

| 工具 | 报错 |
|---|---|
| Gradle / JVM | `Configuring project ':' without an existing directory is not allowed`（`File.canWrite()` 探测先行失败） |
| MSVC `link.exe` | `LNK1104: cannot open file 'C:\Users\Administrator\AppData\Local\Temp\lnk{GUID}.tmp'` |
| Kotlin 编译器 | `Could not connect to Kotlin compile daemon` + `AccessDeniedException: ...kotlin-daemon-client-tsmarker*.tmp` |
| AGP 设备测试 | `Unable to initialize metrics, ensure C:\Users\Administrator\.android is writable` |

## 关键鉴别特征

- **Python 能写 C:**（`open(..., 'w')` 成功），**cmd / PowerShell 能写**，但 **java.exe 和 MSVC `link.exe` 写不了**。
- `File.canWrite("C:\\")` 返回 **true**，但实际写入抛 `AccessDeniedException` —— 权限检查与实际行为不一致。
- 换成 D: 盘临时目录后**同一命令立刻成功**。

这不是 ACL、UAC、MOTW、AppLocker、SRP、Defender/ASR/SAC 造成的（逐项排查过），
也不是"可执行文件不受信任"。火绒 `HipsDaemon`（`sysdiag` 微过滤驱动）**在记录**本机开发工具行为，
但**未证实**它拦了 java 写 C: —— 在没有确证前不要改杀软配置。

## 重要区分：这是两个不同的问题，不要混为一谈

| 问题 | 受 TEMP 影响？ | 状态 |
|---|---|---|
| `link.exe` / Kotlin daemon / Gradle 临时文件失败 | **是**，改 TEMP 到 D 盘即解决 | 已解决 |
| `java.exe` 无法在 **C: 盘任何位置**写入 | **否**，改 TEMP 后**依然失败** | **未查明** |

`java.exe` 的独立性证据（用 Temurin 21.0.12.1，TEMP 已指向 D 盘）：

```
OK   D-check :: D:\vibecoding\check\w7-d.txt
FAIL C-profile :: C:\Users\Administrator\w7-c.txt :: AccessDeniedException
FAIL C-wintemp :: C:\Windows\Temp\w7-c.txt        :: AccessDeniedException
FAIL C-root    :: C:\w7-c.txt                     :: AccessDeniedException
canWrite D=true canWrite C-profile=true canWrite C-root=true
```

对照组同一时刻：Python `open(r'C:\Users\Administrator\py-temp-test.txt','w')` → 成功；
cmd / PowerShell 写 C: 也成功。即**同样是"写 C:"，java 被拒而其他进程被允许**。

`canWrite=true` 与实际 `AccessDeniedException` 相矛盾，说明拦截发生在**权限检查之后**的 IO 路径上
（典型位置是文件系统微过滤驱动）。本机非微软微过滤驱动有两个：`sysdiag`（火绒 HIPS，altitude 324600）
和 `bfs`（altitude 150000）。**但尚未取得把 java 写 C: 归因到火绒的证据**：
`Stop-Service HipsDaemon -Force` 因服务自保护无效，无法做"关掉再测"的决定性实验。
在获得确证前，**不要修改杀软配置或它的数据库**。

影响面：Gradle 构建已由 `org.gradle.java.home` 指到 Temurin 绕过；但任何"java 进程需要在 C: 写文件"
的场景（如 AGP 设备测试写 `C:\Users\Administrator\.android\analytics.settings`）仍会失败。

## 处置：所有构建/测试命令设置 TEMP/TMP 到 D 盘

PowerShell：

```powershell
$env:TEMP = 'D:\vibecoding\sdk\temp'
$env:TMP  = 'D:\vibecoding\sdk\temp'
```

cmd / Rust（`link.exe` 依赖注入的 TEMP）：

```bat
set TEMP=D:\vibecoding\sdk\temp
set TMP=D:\vibecoding\sdk\temp
call "D:\vibecoding\sdk\visual-studio-build-tools-vs2022\VC\Auxiliary\Build\vcvars64.bat"
```

`D:\vibecoding\sdk\temp` 需要预先存在。

## JVM 工具链的额外要求

本机 `D:\vibecoding\sdk\jdk` 是 **JetBrains Runtime 21.0.10**，其 `File.canWrite()` 对**所有路径**
返回 false，会直接打断 Gradle 的 settings 校验。因此：

- `gradle.properties` 固定 `org.gradle.java.home=D:/vibecoding/sdk/jdk-temurin21`
- Temurin 21.0.12.1 安装在 `D:\vibecoding\sdk\jdk-temurin21`

不要为了"统一"去重命名或替换 `D:\vibecoding\sdk\jdk`：本机上 `Rename-Item` / `Test-Path`
的结果不可靠（曾报告"已改名"但实际未移动），会被误判成操作成功。

## 验证记录

- `cargo check --offline`（TEMP 在 C:）→ `LNK1104 ... lnk{GUID}.tmp`，构建失败
- `cargo check --offline`（TEMP 指向 `D:\vibecoding\sdk\temp`）→ `Finished dev profile in 4.45s`
- `cargo test --offline`（同上）→ `6 passed; 0 failed`
- Gradle `:app:assembleDebug`（TEMP 指向 D 盘）→ `BUILD SUCCESSFUL`
