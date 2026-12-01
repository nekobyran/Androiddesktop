# jniLibs：随包提供 proot 二进制（需求 18）

Android 只会把 `jniLibs/<abi>/lib*.so` 打进 APK，并在安装时解压到
`ApplicationInfo.nativeLibraryDir`（带可执行权限），因此可用它随包分发
**可执行文件**。`LinuxEnvironment.prootPath()` 优先查找
`nativeLibraryDir/libproot.so`。

## 放哪个二进制

| 目录 | 设备 ABI | 需要的二进制 |
| --- | --- | --- |
| `arm64-v8a/` | 绝大多数真机 | `libproot.so`（ARM64 版 proot） |
| `armeabi-v7a/` | 32 位 ARM 旧机 | `libproot.so`（ARMv7 版 proot） |
| `x86_64/` | 模拟器 | `libproot.so`（x86_64 版 proot） |
| `x86/` | 旧模拟器 | `libproot.so`（x86 版 proot） |

`libprootloader32.so` 是 32 位 loader，**只能**放在 32 位的 `armeabi-v7a/` 与 `x86/`；
若把它放进 `arm64-v8a/` 或 `x86_64/`，安装时 NativeLibraryHelper 会尝试对 32 位 ELF
做 64 位 hole punching 并报 `Provided file is not ELF64`，MuMu 等设备的 PackageManager
会因此在 install 成功后又把包回滚掉（表现为 `pm path` 为空、`am start` 报 Activity 不存在）。

要求：

- 文件必须命名为 `libproot.so`（名字只是伪装成 .so，内容是 elf 可执行文件，不要加前缀 `lib` 以外的改动）。
- 必须是 **针对 Android/bionic 编译** 的 proot（例如 Termux 的 proot 包内二进制），
  直接用桌面 Linux(glibc) 的 proot 在手机上无法运行。
- 单架构 APK 只需把对应 ABI 的文件放进去即可；未放置的 ABI 包内不会有 proot，
  `neko linux status` 会显示「未找到」和放置提示。
- `app/build.gradle.kts` 已开启 `packaging.jniLibs.useLegacyPackaging = true`，
  保证安装时把 `.so` 真正解压到 `nativeLibraryDir`（否则会留在 APK 内无法以文件执行）。

## 调试期临时方案（不重新打包）

```sh
adb push proot-arm64 /data/local/tmp/proot
adb shell run-as io.github.androiddesktop sh -c \
  'mkdir -p files/linux && cp /data/local/tmp/proot files/linux/proot && chmod 700 files/linux/proot'
```

`prootPath()` 会退回到 `filesDir/linux/proot`。
