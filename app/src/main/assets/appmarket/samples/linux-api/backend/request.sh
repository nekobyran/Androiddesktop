#!/bin/sh
# 每个 HTTP 连接执行一次：读请求行，返回实时生成的 JSON。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

read -r METHOD TARGET PROTO
CR=$(printf '\r')
while read -r HEADER; do
  HEADER="${HEADER%"$CR"}"
  [ -z "$HEADER" ] && break
done

TARGET="${TARGET:-/}"
PATH_PART="${TARGET%%\?*}"
QUERY=""
[ "$PATH_PART" != "$TARGET" ] && QUERY="${TARGET#*\?}"

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
STATE_DIR=/tmp
[ -d "$STATE_DIR" ] || STATE_DIR="$APP_DIR/backend"
COUNT_FILE="$STATE_DIR/neko-requests.$PORT"
COUNT=$(cat "$COUNT_FILE" 2>/dev/null || echo 0)
COUNT=$((COUNT + 1))
echo "$COUNT" > "$COUNT_FILE" 2>/dev/null

NOW="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
UPTIME="$(cut -d' ' -f1 /proc/uptime 2>/dev/null || echo 0)"

BODY="{\"ok\":true,\"source\":\"linux-script\",\"engine\":\"busybox-nc\",\"pid\":$$,\"method\":\"$METHOD\",\"path\":\"$PATH_PART\",\"query\":\"$QUERY\",\"requests\":$COUNT,\"uptimeSeconds\":$UPTIME,\"generatedAt\":\"$NOW\"}"

if [ "$METHOD" = "HEAD" ]; then
  printf 'HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: %s\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n' "${#BODY}"
else
  printf 'HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: %s\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n%s\n' "${#BODY}" "$BODY"
fi
