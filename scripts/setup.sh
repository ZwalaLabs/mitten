#!/bin/bash
# Takes a fresh clone to a working dev setup, with no keys: checks the tools, writes android/local.properties, builds the debug app,
# installs the proxy's and site's packages, starts an emulator if none is connected, installs Mitten Dev there and runs one eval.
# Usage: scripts/setup.sh [--check] [--no-emulator]
#   --check        check the prerequisites only
#   --no-emulator  build and install packages, but start, install on and test no emulator
# It only ever targets an emulator (an emulator-NNNN serial, ANDROID_SERIAL if it names one); a phone on USB is never touched.
# It asks for no keys and reads no secret files. The optional keys it lists at the end are for a person to set in their own terminal.
set -euo pipefail
set +x
cd "$(dirname "$0")/.."

CHECK_ONLY=0 EMULATOR=1
for arg in "$@"; do
  case "$arg" in
    --check) CHECK_ONLY=1 ;;
    --no-emulator) EMULATOR=0 ;;
    *) sed -n '4,6s/^# //p' "$0" >&2; exit 2 ;;
  esac
done

OS=$(uname -s)
case "$(uname -m)" in arm64|aarch64) ABI=arm64-v8a ;; *) ABI=x86_64 ;; esac
if [ "$OS" = Darwin ]; then SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"; else SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"; fi
IMAGE="system-images;android-35;google_apis_playstore;$ABI"
APK=android/build/outputs/apk/debug/mitten-debug.apk
CASE=day-01-dark-mode

say() { printf '\n== %s\n' "$*"; }
missing=0
# Prints what's missing and the command that installs it on this OS.
need() {
  local what=$1 mac=$2 linux=$3
  missing=1
  echo "missing: $what"
  if [ "$OS" = Darwin ]; then echo "  install: $mac"; else echo "  install: $linux"; fi
}

java17() {
  local h
  for h in "${MITTEN_JAVA_HOME:-}" "${JAVA_HOME:-}"; do
    [ -n "$h" ] && "$h/bin/java" -version 2>&1 | head -1 | grep -q '"17\.' && { echo "$h"; return; }
  done
  if [ "$OS" = Darwin ]; then
    /usr/libexec/java_home -v 17 2>/dev/null && return
  else
    for h in /usr/lib/jvm/java-17-*; do [ -x "$h/bin/java" ] && { echo "$h"; return; }; done
  fi
  return 1
}

emulators() { "$SDK/platform-tools/adb" devices 2>/dev/null | awk '$2 == "device" && $1 ~ /^emulator-[0-9]+$/ { print $1 }' || true; }

say "checking prerequisites"
SDKM="sdkmanager --sdk_root=\"$SDK\""
JH=$(java17) || { JH=; need "JDK 17" "brew install --cask zulu@17" "sudo apt-get install -y openjdk-17-jdk"; }
if [ ! -x "$SDK/platform-tools/adb" ] || [ ! -d "$SDK/platforms/android-35" ]; then
  need "Android SDK with adb and platform 35 at $SDK (set ANDROID_HOME if it lives elsewhere)" \
    "brew install --cask android-commandlinetools && yes | $SDKM --licenses && $SDKM \"platform-tools\" \"platforms;android-35\" \"build-tools;35.0.0\"" \
    "mkdir -p \"$SDK/cmdline-tools\" && curl -fsSLo /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip && unzip -q /tmp/clt.zip -d \"$SDK/cmdline-tools\" && mv \"$SDK/cmdline-tools/cmdline-tools\" \"$SDK/cmdline-tools/latest\" && export PATH=\"$SDK/cmdline-tools/latest/bin:\$PATH\" && yes | $SDKM --licenses && $SDKM \"platform-tools\" \"platforms;android-35\" \"build-tools;35.0.0\""
fi
# An emulator that's already running is used as it is; only starting one needs the image.
if [ "$EMULATOR" = 1 ] && [ -z "$(emulators)" ]; then
  if [ ! -x "$SDK/emulator/emulator" ] || [ ! -f "$SDK/${IMAGE//;//}/system.img" ]; then
    need "the Android emulator and its Android 15 image ($IMAGE)" "$SDKM \"emulator\" \"$IMAGE\"" "$SDKM \"emulator\" \"$IMAGE\"   (and KVM: sudo apt-get install -y qemu-kvm && sudo adduser \$USER kvm)"
  fi
fi
if ! command -v node >/dev/null || [ "$(node -p 'process.versions.node.split(".")[0]')" -lt 22 ]; then
  need "Node.js 22 or later (proxy/package.json has the exact range)" "brew install node" "curl -fsSL https://deb.nodesource.com/setup_24.x | sudo -E bash - && sudo apt-get install -y nodejs"
fi
if ! command -v pnpm >/dev/null || [ "$(pnpm --version | cut -d. -f1)" -lt 9 ]; then
  need "pnpm 9 or later" "npm install -g pnpm" "sudo npm install -g pnpm"
fi
if ! command -v python3 >/dev/null || ! python3 -c 'import sys; sys.exit(sys.version_info < (3, 9))'; then
  need "Python 3.9 or later, for evals/run" "brew install python" "sudo apt-get install -y python3"
fi
if [ "$missing" = 1 ]; then
  echo
  echo "install what's missing above, open a new terminal, and run scripts/setup.sh again" >&2
  exit 1
fi
echo "found: JDK 17 ($JH), Android SDK ($SDK), node $(node --version), pnpm $(pnpm --version), $(python3 --version)"
[ "$CHECK_ONLY" = 1 ] && exit 0

export JAVA_HOME="$JH" MITTEN_JAVA_HOME="$JH" ANDROID_HOME="$SDK"
export PATH="$SDK/platform-tools:$JAVA_HOME/bin:$PATH"

if [ ! -f android/local.properties ]; then
  say "writing android/local.properties"
  printf 'sdk.dir=%s\n' "$SDK" > android/local.properties
fi

say "building the debug app"
(cd android && ./gradlew --console=plain assembleDebug)
[ -f "$APK" ] || { echo "the build made no $APK" >&2; exit 1; }

say "installing the proxy's and site's packages"
(cd proxy && pnpm install --frozen-lockfile)
(cd site && pnpm install --frozen-lockfile)

keys() {
  say "optional keys (none are needed for the above)"
  cat <<EOF
Coding agents: don't ask for these in chat. Hand the commands to a person to run in their own terminal; each reads its key hidden.
  your own OpenRouter key, so a debug build's tasks skip Mitten's dev proxy and evals/run --model takes any model:
    ANDROID_SERIAL=<emulator serial> scripts/dev-key.sh
  PostHog project tokens (public, phc_...), to send your build's analytics: mitten.posthog.dev and mitten.posthog.prod in android/local.properties
  proxy, local cf dev: copy proxy/.dev.vars.example to proxy/.dev.vars and fill in TOKEN_SECRET and OPENROUTER_KEY
    (LANGFUSE_PUBLIC_KEY and LANGFUSE_SECRET_KEY turn on task records); proxy/README.md has the rest
  proxy, deploys (maintainers): cf workers secrets update NAME --worker mitten-api-dev|mitten-api
    for OPENROUTER_KEY, TOKEN_SECRET, LANGFUSE_PUBLIC_KEY, LANGFUSE_SECRET_KEY
  site (maintainers): TURNSTILE_SECRET as a Worker secret; PUBLIC_POSTHOG_KEY, PUBLIC_POSTHOG_HOST and PUBLIC_TURNSTILE_SITEKEY at build time
  release signing (maintainers): scripts/make-keystore.sh, once
  Termux engine on the emulator: scripts/emulator.sh provision, then scripts/emulator.sh key
EOF
}

if [ "$EMULATOR" = 0 ]; then
  keys
  say "done (no emulator). Done when: scripts/setup.sh runs without --no-emulator and evals/run --case $CASE passes"
  exit 0
fi

say "finding an emulator"
SERIAL=
list=$(emulators)
if [ -n "${ANDROID_SERIAL:-}" ]; then
  case "$ANDROID_SERIAL" in
    emulator-[0-9]*) grep -qx "$ANDROID_SERIAL" <<< "$list" && SERIAL=$ANDROID_SERIAL ;;
    *) echo "ignoring ANDROID_SERIAL=$ANDROID_SERIAL: setup only uses emulators" ;;
  esac
fi
[ -z "$SERIAL" ] && grep -qx emulator-5554 <<< "$list" && SERIAL=emulator-5554
[ -z "$SERIAL" ] && SERIAL=$(head -n 1 <<< "$list")
if [ -z "$SERIAL" ]; then
  EMU_SERIAL=emulator-5554 scripts/emulator.sh start
  SERIAL=emulator-5554
  echo "started $SERIAL; stop it later with: scripts/emulator.sh stop"
else
  echo "using $SERIAL, already running"
fi
AVD_NAME=$(adb -s "$SERIAL" emu avd name 2>/dev/null | head -n 1 | tr -d '\r')
[ -n "$AVD_NAME" ] || { echo "$SERIAL doesn't answer as an emulator" >&2; exit 1; }

say "installing Mitten Dev on $SERIAL"
ANDROID_SERIAL="$SERIAL" scripts/install.sh
EMU_SERIAL="$SERIAL" AVD="$AVD_NAME" scripts/emulator.sh grant

keys

say "done when: evals/run --case $CASE --repeat 1 passes on $SERIAL"
lock=()
# evals/run knows the shared lock of emulator-5554 only.
[ "$SERIAL" = emulator-5554 ] || lock=(--lock "${TMPDIR:-/tmp}/mitten-$SERIAL.lock")
out=$(mktemp)
python3 evals/run --case "$CASE" --repeat 1 --device "$SERIAL" --apk "$APK" ${lock[@]+"${lock[@]}"} | tee "$out" || true
if grep -q '^pass rate 1/1' "$out"; then
  rm -f "$out"
  echo
  echo "setup works: Mitten Dev on $SERIAL passed $CASE."
else
  rm -f "$out"
  echo "$CASE didn't pass on $SERIAL; its rows are in evals/results/. Rerun it alone with: evals/run --case $CASE --device $SERIAL" >&2
  exit 1
fi
