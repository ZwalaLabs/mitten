#!/bin/bash
# Builds and installs Mitten Dev (com.askmitten.app.dev), the debug build, which runs beside a release install. If Termux is on the device, also pairs it through a fresh token and installs the
# phone command there, for the "Termux" engine; the built-in engine needs neither. MITTEN_MIN_SDK=29 builds it for an Android 10 test phone.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
cd "$(dirname "$0")/.."
JAVA_HOME="${MITTEN_JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
export JAVA_HOME
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
(cd android && ./gradlew -q assembleDebug ${MITTEN_MIN_SDK:+-Pmitten.minSdk=$MITTEN_MIN_SDK})
PKG=com.askmitten.app.dev
SVC=$PKG/com.askmitten.app.MittenService
a11y_before=$(adb -s "$ANDROID_SERIAL" shell settings get secure enabled_accessibility_services | tr -d '\r')
adb -s "$ANDROID_SERIAL" install -r android/build/outputs/apk/debug/mitten-debug.apk
# Carries an older Mitten's one-time tasks, routines, rules, activity and memory into Mitten Dev; removes the old app only if told to
# and every file copied. Stopping the old app turns off its screen access and alarms, so its routines and rules stop firing twice.
carry() {
  local OLD=$1 NEW=$PKG REMOVE=$2 failed=0 copied=0
  adb -s "$ANDROID_SERIAL" shell am force-stop $OLD
  adb -s "$ANDROID_SERIAL" shell am force-stop $NEW
  for d in files shared_prefs; do
    for f in $(adb -s "$ANDROID_SERIAL" shell "run-as $OLD ls $d 2>/dev/null" | tr -d '\r'); do
      case "$f" in token|install-token|test-models.json|model-base-url|proxy-base-url|*.tmp) continue ;; esac
      # shell -T, unlike exec-out, returns the remote cat's exit status, so an unreadable file counts as a failure.
      if adb -s "$ANDROID_SERIAL" shell -T "run-as $OLD cat $d/$f" </dev/null | adb -s "$ANDROID_SERIAL" shell "run-as $NEW sh -c 'umask 077; mkdir -p $d && cat > $d/$f'"; then
        echo "carried over $d/$f"; copied=$((copied + 1))
      else
        echo "couldn't carry over $d/$f" >&2; failed=1
      fi
    done
  done
  [ $copied -gt 0 ] || failed=1
  [ $failed = 0 ] && adb -s "$ANDROID_SERIAL" shell "run-as $NEW sh -c 'mkdir -p files && touch files/carried-from-$OLD'"
  if [ "$REMOVE" = 1 ] && [ $failed = 0 ]; then
    adb -s "$ANDROID_SERIAL" uninstall $OLD >/dev/null && echo "removed the old $OLD app; turn Mitten Dev on again in Accessibility settings and pick it as the Assist app"
  elif [ "$REMOVE" = 1 ]; then
    echo "kept the old $OLD app because not every file copied" >&2
  else
    echo "kept the old $OLD app, stopped (its screen access is off); once Mitten Dev works, run with MITTEN_REMOVE_OLD=1 or uninstall it to install the release build"
  fi
}
# The Irona-era package is Mitten under its old name.
if adb -s "$ANDROID_SERIAL" shell pm path dev.irona.hands >/dev/null 2>&1; then carry dev.irona.hands 1; fi
# Debug builds used to install as com.askmitten.app, which blocks the release install (other signing key); run-as only works on a debug build, so a release install is never touched.
# Copied once, into a Mitten Dev that has no data yet, so a later run never overwrites newer Mitten Dev data.
if adb -s "$ANDROID_SERIAL" shell pm path com.askmitten.app >/dev/null 2>&1 && adb -s "$ANDROID_SERIAL" shell run-as com.askmitten.app true >/dev/null 2>&1; then
  if [ -z "$(adb -s "$ANDROID_SERIAL" shell "run-as $PKG ls shared_prefs 2>/dev/null" | tr -d '\r')" ]; then carry com.askmitten.app "${MITTEN_REMOVE_OLD:-0}"
  elif [ "${MITTEN_REMOVE_OLD:-0}" = 1 ]; then
    if adb -s "$ANDROID_SERIAL" shell "run-as $PKG ls files/carried-from-com.askmitten.app" >/dev/null 2>&1; then
      adb -s "$ANDROID_SERIAL" uninstall com.askmitten.app >/dev/null && echo "removed the old debug com.askmitten.app"
    else
      echo "kept the old debug com.askmitten.app: its data was never carried into Mitten Dev, so uninstall it by hand if you don't need it" >&2
    fi
  fi
fi
# Termux is only for the debug "Termux" engine; without it, skip the pairing.
if adb -s "$ANDROID_SERIAL" shell pm path com.termux >/dev/null 2>&1; then
TOKEN=$(openssl rand -hex 16)
adb -s "$ANDROID_SERIAL" shell "run-as $PKG sh -c 'umask 077; mkdir -p files && echo $TOKEN > files/token && chmod 600 files/token'"
{
  echo "umask 077; echo $TOKEN > ~/.phone_token; mkdir -p ~/work"
  echo "cat > \$PREFIX/bin/phone <<'PHONE_EOF'"; cat android/device/phone; echo "PHONE_EOF"
  echo "cat > \$PREFIX/bin/mitten-stop <<'STOP_EOF'"; cat android/device/mitten-stop; echo "STOP_EOF"
  echo "cat > \$PREFIX/bin/mitten-stats <<'STATS_EOF'"; cat android/device/mitten-stats; echo "STATS_EOF"
  echo "chmod 700 \$PREFIX/bin/phone \$PREFIX/bin/mitten-stop \$PREFIX/bin/mitten-stats"
  echo "mkdir -p ~/.termux; touch ~/.termux/termux.properties; sed -i '/^allow-external-apps/d' ~/.termux/termux.properties; echo 'allow-external-apps = true' >> ~/.termux/termux.properties; termux-reload-settings 2>/dev/null"
  # The runner and the agent's instructions now come from the app on every run; copies left here would only mislead.
  echo "rm -f \$PREFIX/bin/mitten-run ~/work/AGENTS.md"
  # The key is copied, never printed: only its presence is reported.
  cat <<'KEY_EOF'
if [ -d "$HOME/.irona" ]; then mkdir -p "$HOME/.mitten" && chmod 700 "$HOME/.mitten"; for f in key model record; do [ -e "$HOME/.irona/$f" ] || continue; t="$HOME/.mitten/$f"; if [ ! -e "$t" ] || { [ "$f" = key ] && { [ ! -s "$t" ] || [ "$(head -n 1 "$t")" = fake-provider-placeholder ]; }; }; then mv -f "$HOME/.irona/$f" "$t"; fi; done; rm -rf "$HOME/.irona/pi"; rmdir "$HOME/.irona" 2>/dev/null; fi
rm -f $PREFIX/bin/irona-stop $PREFIX/bin/irona-stats
mkdir -p ~/.mitten && chmod 700 ~/.mitten
if [ ! -s ~/.mitten/key ] && grep -q '^ *export OPENROUTER_API_KEY=.' ~/.bashrc 2>/dev/null; then
  (umask 077; sed -n 's/^ *export OPENROUTER_API_KEY=//p' ~/.bashrc | tail -n 1 | tr -d "\"' " > ~/.mitten/key)
  echo "copied the model key from ~/.bashrc to ~/.mitten/key"
fi
if [ ! -e ~/.mitten/model ] && grep -q '^ *export IRONA_MODEL=.' ~/.bashrc 2>/dev/null; then
  sed -n 's/^ *export IRONA_MODEL=//p' ~/.bashrc | tail -n 1 | tr -d "\"' " > ~/.mitten/model
  echo "copied IRONA_MODEL from ~/.bashrc to ~/.mitten/model: $(cat ~/.mitten/model)"
fi
if [ ! -e ~/.mitten/record ] && [ "$(sed -n 's/^ *export IRONA_RECORD=//p' ~/.bashrc 2>/dev/null | tail -n 1 | tr -d "\"' ")" = 1 ]; then
  touch ~/.mitten/record
  echo "IRONA_RECORD=1 in ~/.bashrc: created ~/.mitten/record"
fi
[ -s ~/.mitten/key ] && chmod 600 ~/.mitten/key && echo "model key: present" || echo "model key: missing; add it with the line under settings > my engine in Mitten, or scripts/emulator.sh key on the emulator"
KEY_EOF
} | scripts/tmx.sh
adb -s "$ANDROID_SERIAL" shell pm grant $PKG com.termux.permission.RUN_COMMAND || echo "grant the Termux permission from the Ask screen instead"
else
  echo "Termux isn't installed: skipped pairing (only the Termux engine on debug builds needs it)"
fi
adb -s "$ANDROID_SERIAL" shell pm grant $PKG android.permission.RECORD_AUDIO 2>/dev/null || echo "allow the microphone from the Ask screen instead"
adb -s "$ANDROID_SERIAL" shell cmd notification allow_listener $PKG/com.askmitten.app.NotifReader || echo "turn on notification access for Mitten Dev in Settings"
# Some Android versions drop an updated app from the accessibility list; put Mitten Dev back only if it was on before.
a11y_now=$(adb -s "$ANDROID_SERIAL" shell settings get secure enabled_accessibility_services | tr -d '\r')
case ":$a11y_before:" in *":$SVC:"*)
  case ":$a11y_now:" in *":$SVC:"*) ;; *)
    if [ -z "$a11y_now" ] || [ "$a11y_now" = null ]; then want=$SVC; else want="$a11y_now:$SVC"; fi
    if adb -s "$ANDROID_SERIAL" shell settings put secure enabled_accessibility_services "$want" >/dev/null 2>&1; then
      echo "turned Mitten Dev back on in Accessibility settings"
    else
      echo "the update turned Mitten Dev off in Accessibility settings; this phone blocks turning it back on from a computer, so turn it on there"
    fi ;;
  esac ;;
esac
echo "installed. On a first install, open Mitten Dev: its setup turns on screen access and, if you like, the power button, microphone, notification reading and background running. For the built-in engine, add a model key with scripts/dev-key.sh. Termux, node and pi are only for the Termux engine (settings > my engine, debug builds)."
