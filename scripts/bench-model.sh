#!/bin/bash
# Sets the model a debug build's in-app loop asks for (files/model), for benchmarking; the next task uses it.
# The dev proxy honours only the ids in BENCH_MODELS (proxy/src/chat.ts) and runs its pinned model for any other; a developer key (scripts/dev-key.sh) honours any.
# Usage: ANDROID_SERIAL=<serial> scripts/bench-model.sh <openrouter-model-id> | remove
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
: "${1:?give an OpenRouter model id, or remove}"
PKG=com.askmitten.app.dev
if [ "$1" = remove ]; then
  adb -s "$ANDROID_SERIAL" shell run-as "$PKG" rm -f files/model
  echo "removed files/model from $PKG on $ANDROID_SERIAL: back to the default model"
  exit 0
fi
[[ "$1" =~ ^[A-Za-z0-9._/:~-]{1,128}$ ]] || { echo "that doesn't look like an OpenRouter model id" >&2; exit 1; }
grep -qF "[\"$1\", { prompt:" "$(dirname "$0")/../proxy/src/chat.ts" || echo "note: $1 isn't in BENCH_MODELS, so only a developer key will honour it" >&2
printf '%s\n' "$1" | adb -s "$ANDROID_SERIAL" shell "run-as $PKG sh -c 'cat > files/model'"
echo "$PKG on $ANDROID_SERIAL now asks for $(adb -s "$ANDROID_SERIAL" shell run-as "$PKG" cat files/model | tr -d '\r')"
