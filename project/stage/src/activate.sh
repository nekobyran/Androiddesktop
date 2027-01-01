#!/system/bin/sh
PATH="${PATH:-/system/bin}:/system/bin"
export PATH
[ "$(id -u)" = 2000 ] || { echo "Use a standard ADB shell for this activation (uid=$(id -u))"; exit 41; }
CR=$(printf '\r')
find_apk() {
  while IFS= read -r LINE; do
    LINE=${LINE%"$CR"}
    case "$LINE" in
      package:*) printf '%s\n' "${LINE#package:}"; return 0 ;;
    esac
  done
  return 1
}
APK=$(pm path cn.paperfly.workbench | find_apk)
[ -n "$APK" ] || APK=$(pm path --user 0 cn.paperfly.workbench | find_apk)
[ -n "$APK" ] || APK=$(cmd package path cn.paperfly.workbench | find_apk)
[ -n "$APK" ] || { echo 'OpenWorkbench 2.0 is not installed'; exit 42; }
[ -x /system/bin/app_process ] || command -v app_process >/dev/null 2>&1 || { echo 'app_process is unavailable'; exit 43; }
PID_FILE=/data/local/tmp/androiddesktop-stage-server.pid
if [ -f "$PID_FILE" ]; then
  OLD=$(cat "$PID_FILE")
  case "$OLD" in ''|*[!0-9]*) ;; *)
    NAME=$(tr '\000' ' ' 2>/dev/null < /proc/$OLD/cmdline)
    case "$NAME" in androiddesktop_stage_server*) kill "$OLD" 2>/dev/null; sleep 1 ;; esac
  esac
fi
LOG=/data/local/tmp/androiddesktop-stage-server.log
# Clear the previous attachment marker before the child can run. Keep the shell
# alive through nohup initialization even on hosts that close the transport at EOF.
: > "$LOG" || exit 44
CLASSPATH="$APK" nohup app_process /system/bin cn.paperfly.workbench.StandaloneServer \
  >> "$LOG" 2>&1 < /dev/null &
HELPER=$!
echo "$HELPER" > "$PID_FILE"
for attempt in 1 2 3 4 5 6 7 8 9 10; do
  sleep 0.2
  if grep -q 'Another workbench helper is already attached' "$LOG"; then
    echo 'An existing helper is connected. Check activation in the app.'
    exit 0
  fi
  kill -0 "$HELPER" 2>/dev/null || { echo 'Workbench helper exited before connecting.'; exit 44; }
  if grep -q '^Attached to app process ' "$LOG"; then
    echo 'Workbench helper connected. Check activation in the app.'
    exit 0
  fi
done
echo 'Waiting for the app. Open Paperfly Workbench and check activation.'
