#!/bin/sh
# NEKO 内置 linux-script 示例后端（离线可跑）。
#
# 随包 Alpine 的 busybox 没有 httpd applet，但有 nc -lk -e：常驻监听，
# 每个连接 fork 一个 request.sh 生成 HTTP 响应，因此 /api/* 是后端进程实时生成的 JSON，
# 而不是静态文件兜底。PORT 由 Androiddesktop 按应用分配后注入。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
PORT="${PORT:-8080}"
APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"

echo "[server] neko linux-script backend pid=$$ port=$PORT app=$APP_DIR"
echo "[server] $(uname -srm 2>/dev/null)"

exec busybox nc -lk -s 127.0.0.1 -p "$PORT" -e "$APP_DIR/backend/request.sh"
