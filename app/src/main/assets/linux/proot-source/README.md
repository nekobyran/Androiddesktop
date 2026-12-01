# Android x86_64 PRoot 对应源码

`../x86_64/proot` 与 `../../../jniLibs/x86_64/libproot.so` 由此目录的源码和补丁构建。上游是 [Termux PRoot v5.1.107.102](https://github.com/termux/proot/tree/52d65a4dc140ca554d241a1438ddd4f6b00c9813)；`termux-proot-5.1.107.102-src.tar.gz` 包含该版本原始 `src/`、构建文件和 GPL 许可证 `COPYING`。完整上游归档也可从 [v5.1.107.102](https://github.com/termux/proot/archive/refs/tags/v5.1.107.102.tar.gz) 获取。

正式签名 APK 中该归档被 AAPT 命名为 `termux-proot-5.1.107.102-src.tar`，文件内容仍是未压缩 tar；`build-x86_64.sh` 优先读取 `.tar.gz`，不存在时改用 `.tar`，并由 GNU tar 以 `-xf` 自动识别输入。

[Termux 对应构建配方](https://github.com/termux/termux-packages/blob/b734bc49dc0eedb2c454e1c5d3c48d35d81d4bc9/packages/proot/build.sh) 使用 `PROOT_WITH_LIBANDROID_SHMEM=true`、外置 `PROOT_UNBUNDLE_LOADER`、`ARG_MAX=131072` 和版本定义；该版本的配方目录没有额外 PRoot 源码补丁。`build-x86_64.sh` 保留这些条件，并加入以下两处本项目改动：

- `asw-no-x32.patch`：显式定义 `ASW_PROOT_NO_X32` 时，x86_64 系统调用不按 DS 选择子误判为 x32。Android x86_64 此构建不支持 Linux x32 进程，`CS=0x23` 的 i386 路径保留。
- `ashmem-string-header.patch`：补充 `<string.h>`，为 ashmem/memfd 代码中的 `strcmp` 和 `memset` 提供声明。

构建使用 NDK `30.0.16248370`、Android API 24 和两个并行任务。`include/talloc.h` 来自 [talloc 2.5.0](https://github.com/samba-team/samba/blob/talloc-2.5.0/lib/talloc/talloc.h)，`include/sys/shm.h` 来自 [Termux libandroid-shmem](https://github.com/termux/libandroid-shmem/blob/7f0bd7e25dbdd146265aff7c6a890029e374622d/shm.h)。链接使用项目已有的 `../x86_64/lib/libtalloc.so` 与 `../x86_64/lib/libandroid-shmem.so`；相应库的来源见[资源说明](../README.md)。程序以 `/system/bin/linker64` 启动，并保留 `PROOT_LOADER`、`PROOT_LOADER_32` 的外置 loader 行为。

## 构建

需要 bash、GNU make、tar、patch 和 Android NDK。以下变量均由构建者指定；路径使用 bash 能识别的绝对路径，NDK clang 路径不含空格，工作目录必须为空。Windows MSYS 环境可用 `/cygdrive/<盘符>/...` 路径。

```powershell
$env:ASW_PROOT_WORK_DIR = '<空工作目录的 bash 绝对路径>'
$env:ASW_PROOT_LIB_DIR = '<工程 app/src/main/assets/linux/x86_64/lib 的 bash 绝对路径>'
$env:ASW_ANDROID_CLANG = '<NDK toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe 的 bash 绝对路径>'
$bash = '<MSYS bash.exe 的 Windows 绝对路径>'
$buildScript = '<本目录 build-x86_64.sh 的 bash 绝对路径>'
$gate = '<共享 Invoke-LowMemoryBuild.ps1 的 Windows 绝对路径>'
& $gate -Executable $bash -Arguments @('--noprofile','--norc',$buildScript) -MaxParallelism 2
```

输出位于工作目录的 `proot-52d65a4dc140ca554d241a1438ddd4f6b00c9813/src/proot`。脚本禁止 MSYS 改写传给 NDK 的 Android 绝对路径，显式传入 NDK 30 的 `--rosegment` 和 `--build-id=none` 以避免 MSYS 对 `/dev/null` 的能力探测失效，并为 NDK 默认链接项启用 `--as-needed`，使动态依赖保持为 `libtalloc.so.2`、`libandroid-shmem.so` 和 `libc.so`。此处源码和补丁按 PRoot 的 GPLv2-or-later 条款提供；随附头文件的许可文本见本目录 `LICENSE-*` 文件。
