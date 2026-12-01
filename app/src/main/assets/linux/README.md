# Linux 运行时随包资源：来源与许可证

本目录（`app/src/main/assets/linux/`）随 APK 分发的二进制均以**独立可执行文件 / 独立压缩包**形式提供，
不与应用自身的 Java/Kotlin 代码链接、也不被静态并入其中，因此各自遵循其原始许可证。
应用主体代码继续使用仓库根目录 `LICENSE`（Apache-2.0）。

## 目录结构

```
linux/<abi>/proot                      # Termux proot 可执行文件
linux/<abi>/loader                     # proot 的 loader（PROOT_LOADER）
linux/<abi>/lib/libandroid-shmem.so    # proot 依赖的 Android 共享内存 shim
linux/<abi>/lib/libtalloc.so           # proot 依赖的 talloc（soname: libtalloc.so.2）
linux/<abi>/alpine.tar                 # Alpine Linux minirootfs（未压缩 tar，AAPT 会解压 .gz 资源）
```

ABI 覆盖 `x86_64`、`arm64-v8a`。

## 1. PRoot 与运行库

| 随包文件 | 来源 | 许可证 |
| --- | --- | --- |
| `proot`、`loader` | [Termux PRoot](https://github.com/termux/proot)，源自 [PRoot](https://github.com/proot-me/proot) | GPL-2.0-or-later |
| `lib/libandroid-shmem.so` | [Termux libandroid-shmem](https://github.com/termux/libandroid-shmem) | [BSD-3-Clause](proot-source/LICENSE-libandroid-shmem) |
| `lib/libtalloc.so` | [Samba talloc](https://git.samba.org/?p=samba.git;a=tree;f=lib/talloc) | [LGPL-3.0-or-later](proot-source/LICENSE-talloc) |

x86_64 PRoot 的对应源码、补丁和构建命令随附在 [`proot-source/`](proot-source/README.md)。
其余 Termux 二进制的构建配方见 [Termux Packages](https://github.com/termux/termux-packages)
的 `packages/proot`、`packages/libandroid-shmem` 与 `packages/libtalloc`。

## 2. Alpine Linux rootfs（alpine.tar）

随包文件为未压缩的 `alpine.tar`：AAPT 会解压 .gz 资源，因此随包使用未压缩 tar。

- 来源：Alpine Linux 官方 minirootfs
  - 官网：<https://alpinelinux.org/>
  - 下载目录：<https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/>
  - 具体文件：`alpine-minirootfs-3.20.0-<arch>.tar.gz`（本包内 `/etc/alpine-release` = **3.20.0**）
- 许可证：包内各软件包遵循各自许可证。
  其中 `/bin/busybox`（提供 `sh`、`ls`、`cat` 等 applet）为 **GPL v2**（实测版本 BusyBox v1.36.1），
  `/lib/ld-musl-*.so.1`（musl libc）为 **MIT**。minirootfs 未附带许可证目录，包内软件包清单见 `/lib/apk/db/installed`。
- 获取源码：
  - Alpine 构建脚本（aports）：<https://gitlab.alpinelinux.org/alpine/aports>（对应 `v3.20.0` tag）
  - BusyBox：<https://busybox.net/downloads/busybox-1.36.1.tar.bz2>
  - musl：<https://musl.libc.org/>

## 3. 分发说明

- 上述 proot 相关二进制作为独立文件随 APK 分发；其中 x86_64 PRoot 使用本项目补丁重新构建，对应源码与构建说明见 [`proot-source/`](proot-source/README.md)，其余文件保持上游版本。
- Alpine rootfs 为未经修改的官方 minirootfs 归档，仅在设备上首次运行时解压到应用私有目录 `files/linux/rootfs`。
- 各组件许可证全文可分别从上述链接获取；GPLv2 全文见 <https://www.gnu.org/licenses/old-licenses/gpl-2.0.html>。
- 本文件不改变仓库根目录 `LICENSE`，仅补充随包第三方资源的来源与许可证信息（本仓库根目录无单独 NOTICE 文件）。

## 4. 运行时说明（供排查）

- rootfs 内 `/bin` 下为指向 `/bin/busybox` 的**绝对**符号链接；若解压工具丢失软链，应用会在启动前执行
  `/bin/busybox --install -s /bin` 重建 applet（`LinuxEnvironment.ensureBusyboxApplets()`）。
- proot 的 `DT_NEEDED` 需要 `libtalloc.so.2` / `libandroid-shmem.so.1`，应用在展开时会为无版本号的文件补建别名。
