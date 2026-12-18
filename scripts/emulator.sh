#!/bin/bash
# Creates, starts, provisions and stops a stock Android 15 Pixel 7 emulator as a test target for Mitten.
# Usage: scripts/emulator.sh create|start|provision|grant|key|stop|status
#   grant: turns on Mitten Dev's screen access, notification access and assistant role, as provision does, without Termux.
# The emulator has no window; to see it: adb -s emulator-5554 exec-out screencap -p > shot.png
# Only ever talks to EMU_SERIAL (default emulator-5554); refuses any serial that is not an emulator.
# Other scripts need ANDROID_SERIAL=emulator-5554, such as scripts/dev-key.sh for the in-app loop's key (key here is for pi in Termux).
set -euo pipefail
cd "$(dirname "$0")/.."

case "$(uname -s)" in Darwin) SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}" ;; *) SDK="${ANDROID_HOME:-$HOME/Android/Sdk}" ;; esac
case "$(uname -m)" in arm64|aarch64) ABI=arm64-v8a ARCH=arm64 ;; *) ABI=x86_64 ARCH=x86_64 ;; esac
AVD="${AVD:-pixel-35}"
AVD_DIR="$HOME/.android/avd/$AVD.avd"
IMAGE="system-images/android-35/google_apis_playstore/$ABI"
SERIAL="${EMU_SERIAL:-emulator-5554}"
# The GitHub build is debuggable, so run-as com.termux works here as it does on the phone.
TERMUX_TAG="v0.118.3"
TERMUX_APK="termux-app_${TERMUX_TAG}+github-debug_$ABI.apk"
TERMUX_SUMS="termux-app_${TERMUX_TAG}+github-debug_sha256sums"
PI_VERSION="1.8.0"
PKG=com.askmitten.app.dev

case "$SERIAL" in emulator-[0-9]*) ;; *) echo "refusing: EMU_SERIAL=$SERIAL is not an emulator serial" >&2; exit 1 ;; esac
export ANDROID_SERIAL="$SERIAL"
PORT="${SERIAL#emulator-}"
# adb shell reads stdin, which would swallow input meant for tmx.sh or read.
a() { adb -s "$SERIAL" "$@" < /dev/null; }
# A serial alone could name another emulator on the same port, so also check which AVD answers.
up() {
  [ "$(adb -s "$SERIAL" get-state 2>/dev/null)" = device ] || return 1
  local name
  name=$(a emu avd name 2>/dev/null | head -1 | tr -d '\r')
  [ "$name" = "$AVD" ] || { echo "refusing: $SERIAL runs AVD '${name:-unknown}', not $AVD" >&2; exit 1; }
}
booted() { up && [ "$(a shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
need_up() { booted || { echo "$SERIAL is not running; run: scripts/emulator.sh start" >&2; exit 1; }; }

create() {
  [ -f "$SDK/$IMAGE/system.img" ] || { echo "missing $IMAGE; install it with the SDK manager" >&2; exit 1; }
  if [ -f "$AVD_DIR/config.ini" ]; then echo "AVD $AVD exists"; return; fi
  mkdir -p "$AVD_DIR"
  cat > "$HOME/.android/avd/$AVD.ini" <<EOF
avd.ini.encoding=UTF-8
path=$AVD_DIR
path.rel=avd/$AVD.avd
target=android-35
EOF
  # Pixel 7 hardware profile, written by hand since cmdline-tools (avdmanager) is not installed.
  cat > "$AVD_DIR/config.ini" <<EOF
AvdId=$AVD
avd.ini.displayname=Pixel 7 API 35
avd.ini.encoding=UTF-8
PlayStore.enabled=true
abi.type=$ABI
disk.dataPartition.size=8G
hw.audioInput=yes
hw.cpu.arch=$ARCH
hw.cpu.ncore=4
hw.device.manufacturer=Google
hw.device.name=pixel_7
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
hw.keyboard=yes
hw.lcd.density=420
hw.lcd.height=2400
hw.lcd.width=1080
hw.mainKeys=no
hw.ramSize=4096
image.sysdir.1=$IMAGE/
showDeviceFrame=no
skin.dynamic=yes
skin.name=1080x2400
tag.display=Google Play
tag.id=google_apis_playstore
target=android-35
EOF
  echo "created AVD $AVD in $AVD_DIR"
}

start() {
  [ -f "$AVD_DIR/config.ini" ] || create
  if ! up; then
    if lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then echo "port $PORT is busy but $SERIAL is not a device" >&2; exit 1; fi
    nohup "$SDK/emulator/emulator" -avd "$AVD" -port "$PORT" -no-window -no-audio -no-snapshot-save -no-boot-anim \
      > "$AVD_DIR/emulator.log" 2>&1 < /dev/null &
    disown
    echo "starting $AVD on $SERIAL (log: $AVD_DIR/emulator.log)"
  fi
  for _ in $(seq 1 180); do booted && break; sleep 2; done
  booted || { echo "$SERIAL did not finish booting; see $AVD_DIR/emulator.log" >&2; exit 1; }
  # Keep the screen on and unlocked so accessibility actions and the assistant sheet can be driven.
  a shell svc power stayon true
  a shell settings put system screen_off_timeout 1800000
  a shell locksettings set-disable true >/dev/null 2>&1 || true
  a shell input keyevent KEYCODE_WAKEUP
  a shell wm dismiss-keyguard >/dev/null 2>&1 || true
  echo "$SERIAL booted"
}

stop() {
  if up; then a emu kill; echo "stopped $SERIAL"; else echo "$SERIAL is not running"; fi
}

termux_apk() {
  local dir="$HOME/.cache/mitten-emulator/termux-$TERMUX_TAG"
  mkdir -p "$dir"
  if ! (cd "$dir" && [ -f "$TERMUX_APK" ] && grep " $TERMUX_APK\$" "$TERMUX_SUMS" | shasum -a 256 -c - >/dev/null 2>&1); then
    # The sums come from the same release, so this catches a corrupt download, not a forged one.
    local url="https://github.com/termux/termux-app/releases/download/$TERMUX_TAG"
    curl -fsSL -o "$dir/$TERMUX_SUMS" "$url/${TERMUX_SUMS//+/%2B}"
    curl -fsSL -o "$dir/$TERMUX_APK" "$url/${TERMUX_APK//+/%2B}"
    (cd "$dir" && grep " $TERMUX_APK\$" "$TERMUX_SUMS" | shasum -a 256 -c -) >&2 || { echo "Termux checksum mismatch" >&2; exit 1; }
  fi
  echo "$dir/$TERMUX_APK"
}

tsh() { scripts/tmx.sh; }

provision() {
  need_up
  if ! a shell pm path com.termux >/dev/null 2>&1; then
    a install "$(termux_apk)"
  fi
  a shell pm grant com.termux android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  # Termux unpacks its bootstrap (bash, apt) only when its activity first opens.
  if ! a shell run-as com.termux test -x files/usr/bin/bash 2>/dev/null; then
    a shell am start -n com.termux/.app.TermuxActivity >/dev/null
    for _ in $(seq 1 90); do a shell run-as com.termux test -x files/usr/bin/bash 2>/dev/null && break; sleep 2; done
    a shell run-as com.termux test -x files/usr/bin/bash || { echo "Termux bootstrap did not finish" >&2; exit 1; }
    sleep 3
  fi
  tsh <<EOF
set -e
mkdir -p ~/.termux; touch ~/.termux/termux.properties
sed -i '/^allow-external-apps/d' ~/.termux/termux.properties
echo 'allow-external-apps = true' >> ~/.termux/termux.properties
export DEBIAN_FRONTEND=noninteractive
if ! command -v node >/dev/null; then
  apt-get update
  # The 2025 bootstrap needs a full upgrade before nodejs installs cleanly.
  apt-get -y -o Dpkg::Options::=--force-confnew full-upgrade
  apt-get -y -o Dpkg::Options::=--force-confnew install nodejs
fi
cli=\$PREFIX/lib/node_modules/@earendil-works/pi-coding-agent/package.json
if [ "\$(node -p "require('\$cli').version" 2>/dev/null)" != "$PI_VERSION" ]; then
  npm i -g @earendil-works/pi-coding-agent@$PI_VERSION
fi
echo "node \$(node --version), pi \$(node -p "require('\$cli').version")"
EOF
  # Restart Termux so it rereads termux.properties.
  a shell am force-stop com.termux
  scripts/install.sh
  a shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  grant_services
  echo "provisioned $SERIAL. Add the OpenRouter key with: scripts/emulator.sh key"
}

grant_services() {
  local acc="$PKG/com.askmitten.app.MittenService" cur
  cur=$(a shell settings get secure enabled_accessibility_services | tr -d '\r')
  case ":$cur:" in *":$acc:"*) ;; *)
    if [ -z "$cur" ] || [ "$cur" = null ]; then cur="$acc"; else cur="$cur:$acc"; fi
    a shell settings put secure enabled_accessibility_services "$cur" ;;
  esac
  a shell settings put secure accessibility_enabled 1
  # RECEIVE_SENSITIVE_NOTIFICATIONS (appops) would stop Android 15 hiding one-time codes from Mitten; testers can't grant it, so it stays off here.
  a shell cmd notification allow_listener "$PKG/com.askmitten.app.NotifReader"
  a shell cmd role add-role-holder android.app.role.ASSISTANT "$PKG"
  # Long-press power opens the default assistant (5 = LONG_PRESS_POWER_ASSISTANT) instead of the power menu.
  a shell settings put global power_button_long_press 5
  # Testers aren't on this allowlist until they tap the battery row, so background starts that pass here can fail for them.
  a shell cmd deviceidle whitelist +com.termux +"$PKG" >/dev/null
}

key() {
  need_up
  local k
  read -rsp "OpenRouter key (input hidden): " k; echo
  [[ "$k" =~ ^[A-Za-z0-9_-]+$ ]] || { echo "that does not look like an OpenRouter key" >&2; exit 1; }
  # mitten-run reads ~/.mitten/key; the key travels over stdin, never in a command line.
  printf "umask 077; mkdir -p ~/.mitten; echo '%s' > ~/.mitten/key; echo key saved\n" "$k" | tsh
}

status() {
  if ! booted; then echo "$SERIAL: not running"; return; fi
  echo "$SERIAL: $(a shell getprop ro.product.model | tr -d '\r'), Android $(a shell getprop ro.build.version.release | tr -d '\r')"
  echo "accessibility: $(a shell settings get secure enabled_accessibility_services | tr -d '\r')"
  echo "assistant: $(a shell cmd role get-role-holders android.app.role.ASSISTANT | tr -d '\r')"
  echo "voice_interaction_service: $(a shell settings get secure voice_interaction_service | tr -d '\r')"
}

case "${1:-}" in
  create|start|provision|key|stop|status) "$1" ;;
  grant) need_up; grant_services; echo "granted Mitten Dev's services on $SERIAL" ;;
  *) echo "usage: scripts/emulator.sh create|start|provision|grant|key|stop|status   (EMU_SERIAL=$SERIAL, AVD=$AVD)" >&2; exit 1 ;;
esac
