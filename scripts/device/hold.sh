#!/bin/bash
# hold.sh <ms>: holds the power button for <ms> with injected key events; builds and pushes the helper on first use.
set -e
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device}"
adb() { command adb -s "$ANDROID_SERIAL" "$@"; }
D=$(cd "$(dirname "$0")" && pwd)
if [ -z "$(adb shell ls /data/local/tmp/hold.dex 2>/dev/null | grep hold.dex)" ]; then
  SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
  BT=$(ls -d "$SDK"/build-tools/* | tail -1); PL=$(ls -d "$SDK"/platforms/* | tail -1)
  B=$(mktemp -d)
  javac -Xlint:-options --release 8 -cp "$PL/android.jar" -d "$B" "$D/Hold.java"
  "$BT/d8" --output "$B" "$B/Hold.class"
  adb push "$B/classes.dex" /data/local/tmp/hold.dex >/dev/null
fi
adb shell "CLASSPATH=/data/local/tmp/hold.dex app_process / Hold 26 $1" >/dev/null
