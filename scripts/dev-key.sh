#!/bin/bash
# Puts a developer OpenRouter key into Mitten's private files (files/model-key, mode 600) on one device, for the in-app loop.
# It overrides the hosted proxy (api-dev.askmitten.com in debug builds) on that device: the APK never holds a key, and only a debuggable build allows run-as.
# The key is read hidden, passed on stdin, and never echoed, logged or put on a command line.
# Usage: ANDROID_SERIAL=<serial> scripts/dev-key.sh [remove]
set -euo pipefail
set +x
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
PKG=com.askmitten.app.dev
as_app() { adb -s "$ANDROID_SERIAL" shell "run-as $PKG sh -c '$1'"; }

adb -s "$ANDROID_SERIAL" get-state >/dev/null || { echo "$ANDROID_SERIAL is not connected" >&2; exit 1; }
as_app 'true' < /dev/null >/dev/null 2>&1 || { echo "can't reach $PKG's files on $ANDROID_SERIAL: is a debug build installed?" >&2; exit 1; }

if [ "${1:-}" = remove ]; then
  as_app 'rm -f files/model-key files/model-key.tmp' < /dev/null
  echo "removed the key from $PKG on $ANDROID_SERIAL"
  exit 0
fi

read -rsp "OpenRouter key for $PKG on $ANDROID_SERIAL (hidden): " key
echo
key="${key//[[:space:]]/}"
if ! [[ "$key" =~ ^sk-or-v1-[A-Za-z0-9]{32,128}$ ]]; then
  unset key
  echo "that doesn't look like an OpenRouter key (sk-or-v1-…); nothing was written" >&2
  exit 1
fi
# printf is a shell builtin, so the key never shows in a process list.
printf '%s\n' "$key" | as_app 'umask 077; cat > files/model-key.tmp && mv -f files/model-key.tmp files/model-key'
unset key
mode=$(as_app 'stat -c %a files/model-key' < /dev/null | tr -d '\r')
echo "saved to $PKG on $ANDROID_SERIAL (files/model-key, mode $mode); the in-app loop uses it from the next task"
