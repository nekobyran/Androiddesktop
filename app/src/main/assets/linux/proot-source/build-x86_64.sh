#!/usr/bin/env bash
set -eu
export PATH="/usr/bin:$PATH"
: "${ASW_PROOT_WORK_DIR:?set an empty absolute working directory}"
: "${ASW_PROOT_LIB_DIR:?set the directory containing the bundled x86_64 libraries}"
: "${ASW_ANDROID_CLANG:?set the path to Android NDK clang}"
case "$ASW_PROOT_WORK_DIR" in /*) ;; *) echo 'ASW_PROOT_WORK_DIR must be absolute' >&2; exit 2 ;; esac
if [ -e "$ASW_PROOT_WORK_DIR" ] && [ -n "$(ls -A "$ASW_PROOT_WORK_DIR")" ]; then
    echo 'ASW_PROOT_WORK_DIR must be empty' >&2
    exit 2
fi
source_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
work=$ASW_PROOT_WORK_DIR
src=$work/proot-52d65a4dc140ca554d241a1438ddd4f6b00c9813
mkdir -p "$work/include/sys" "$work/lib"
cp "$source_dir/include/talloc.h" "$work/include/talloc.h"
cp "$source_dir/include/sys/shm.h" "$work/include/sys/shm.h"
cp "$ASW_PROOT_LIB_DIR/libtalloc.so" "$ASW_PROOT_LIB_DIR/libandroid-shmem.so" "$work/lib/"
source_archive=$source_dir/termux-proot-5.1.107.102-src.tar.gz
if [ ! -f "$source_archive" ]; then
    source_archive=${source_archive%.gz}
fi
if [ ! -f "$source_archive" ]; then
    echo 'missing termux-proot-5.1.107.102-src.tar.gz or .tar' >&2
    exit 2
fi
tar -xf "$source_archive" -C "$work"
patch -d "$src" -p1 < "$source_dir/asw-no-x32.patch"
patch -d "$src" -p1 < "$source_dir/ashmem-string-header.patch"
export MSYS2_ARG_CONV_EXCL='*'
export CC="$ASW_ANDROID_CLANG --target=x86_64-linux-android24"
export CPPFLAGS='-I../../include -DASW_PROOT_NO_X32 -DARG_MAX=131072'
export CFLAGS='-DVERSION=\"5.1.107.102\"'
export LDFLAGS='-L../../lib -Wl,--as-needed -Wl,-rpath,/data/data/com.termux/files/usr/lib'
export PROOT_WITH_LIBANDROID_SHMEM=true
export PROOT_UNBUNDLE_LOADER=/data/data/com.termux/files/usr/libexec/proot
cd "$src/src"
make --eval='.SECONDARY:' 'ROSEGMENT=,--rosegment' 'BUILD_ID_NONE=,--build-id=none' -j2
printf 'Built: %s\n' "$src/src/proot"
