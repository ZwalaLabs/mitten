#!/bin/bash
# Runs Mitten Dev's recorded-call steps on one device without a page, on recordings already in the dialer's folder. Debug builds only.
# Usage: ANDROID_SERIAL=<serial> scripts/calls.sh list | convert FILE | add FILE | kept | clients [NAME|NUMBER...]
#   list: length in ms, when, who and file of each recording found. FILE is one of those file names.
#   convert: makes the parts that would be sent and leaves them in files/debug-calls. add: sends them and keeps the words. kept: every call kept, as stored.
#   clients: sets whose calls are picked up by themselves when they end, until the people pages hold the real list; with nobody, none are.
# Recordings are named after people, so don't paste a real phone's output anywhere.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
PKG=com.askmitten.app.dev
as_app() { adb -s "$ANDROID_SERIAL" shell -T "run-as $PKG sh -c '$1'" </dev/null; }
case "${1:-}" in
  list | convert | add) ;;
  kept) as_app 'for f in files/call-*.json; do [ -e "$f" ] && cat "$f" && echo; done; true'; exit ;;
  clients)
    shift
    printf '%s\n' "$@" | adb -s "$ANDROID_SERIAL" shell -T "run-as $PKG sh -c 'cat > files/test-clients && cat files/test-clients'"; exit ;;
  *) echo "usage: scripts/calls.sh list | convert FILE | add FILE | kept | clients [NAME|NUMBER...]" >&2; exit 1 ;;
esac
ID="$$-$RANDOM"
FILE=${2:-}
# adb shell joins its arguments into one line for the phone's shell, so the name is quoted for that shell.
adb -s "$ANDROID_SERIAL" shell "am broadcast -n $PKG/com.askmitten.app.DebugCalls --es do $1 --es id $ID --es file '${FILE//\'/\'\\\'\'}'" </dev/null >/dev/null
for _ in $(seq 1 400); do
  OUT=$(as_app 'cat files/debug-calls.txt 2>/dev/null || true')
  if [ "$(printf '%s\n' "$OUT" | tail -1)" = "$ID" ]; then printf '%s\n' "$OUT" | sed '$d'; as_app 'rm -f files/debug-calls.txt'; exit 0; fi
  sleep 0.5
done
echo "no answer within 200 s" >&2
exit 1
