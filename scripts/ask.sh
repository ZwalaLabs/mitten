#!/bin/bash
# Starts a task in Mitten Dev as if typed into its sheet, for live tests: ANDROID_SERIAL=<serial> scripts/ask.sh "call Naomi on WhatsApp"
# or scripts/ask.sh -f task.txt. Debug builds only. No key is pressed: the app sends the task from its own field once it holds it.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
PKG=com.askmitten.app.dev
if [ "${1:-}" = "-f" ]; then TEXT=$(cat "$2"); else TEXT="${1:?usage: scripts/ask.sh \"TASK\" | -f FILE}"; fi
printf '%s' "$TEXT" | adb exec-in run-as $PKG sh -c 'cat > files/debug-task.txt'
SINCE=$(adb shell "date +'%m-%d %H:%M:%S.000'")
ID="$$-$RANDOM"
OUT=$(adb shell am start -W -n $PKG/com.askmitten.app.DebugTask --es id "$ID" 2>&1 || true)
case "$OUT" in *Error*|*Exception*) echo "not started: $OUT" >&2; exit 1 ;; esac
for _ in $(seq 1 20); do
  LOG=$(adb logcat -d -s mitten -T "$SINCE" || true)
  # Only a run that starts after the task was sent is this one.
  AFTER=$(printf '%s\n' "$LOG" | sed -n "/debug task $ID sent/,\$p")
  case "$AFTER" in *"started by"*) echo "started: ${TEXT:0:80}"; exit 0 ;; esac
  case "$LOG" in *"debug task $ID: "*) echo "not started: $(printf '%s\n' "$LOG" | sed -n "s/.*debug task $ID: //p" | tail -1)" >&2; exit 1 ;; esac
  sleep 0.5
done
echo "not started: no run began within 10 s (is Mitten busy or set up?)" >&2
exit 1
