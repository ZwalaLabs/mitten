#!/bin/bash
# Builds and installs the hands app, pairs it with Termux through a fresh token, and installs the phone command and pi notes.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
cd "$(dirname "$0")/.."
JAVA_HOME="${HANDS_JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
export JAVA_HOME
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
(cd hands && ./gradlew -q assembleDebug)
adb -s "$ANDROID_SERIAL" install -r hands/build/outputs/apk/debug/hands-debug.apk
TOKEN=$(openssl rand -hex 16)
adb -s "$ANDROID_SERIAL" shell "run-as dev.irona.hands sh -c 'mkdir -p files && echo $TOKEN > files/token && chmod 600 files/token'"
{
  echo "umask 077; echo $TOKEN > ~/.phone_token; mkdir -p ~/work"
  echo "cat > \$PREFIX/bin/phone <<'PHONE_EOF'"; cat phone/phone; echo "PHONE_EOF"
  echo "cat > \$PREFIX/bin/irona-run <<'RUN_EOF'"; cat phone/irona-run; echo "RUN_EOF"
  echo "cat > \$PREFIX/bin/irona-stop <<'STOP_EOF'"; cat phone/irona-stop; echo "STOP_EOF"
  echo "cat > \$PREFIX/bin/irona-stats <<'STATS_EOF'"; cat phone/irona-stats; echo "STATS_EOF"
  echo "chmod 700 \$PREFIX/bin/phone \$PREFIX/bin/irona-run \$PREFIX/bin/irona-stop \$PREFIX/bin/irona-stats"
  echo "mkdir -p ~/.termux; touch ~/.termux/termux.properties; sed -i '/^allow-external-apps/d' ~/.termux/termux.properties; echo 'allow-external-apps = true' >> ~/.termux/termux.properties; termux-reload-settings 2>/dev/null"
  echo "cat > ~/work/AGENTS.md <<'AGENTS_EOF'"; cat phone/AGENTS.md; echo "AGENTS_EOF"
} | scripts/tmx.sh
adb -s "$ANDROID_SERIAL" shell pm grant dev.irona.hands com.termux.permission.RUN_COMMAND || echo "grant the Termux permission from the Ask screen instead"
adb -s "$ANDROID_SERIAL" shell pm grant dev.irona.hands android.permission.RECORD_AUDIO 2>/dev/null || echo "allow the microphone from the Ask screen instead"
adb -s "$ANDROID_SERIAL" shell cmd notification allow_listener dev.irona.hands/dev.irona.hands.NotifReader || echo "turn on notification access for Ask agent in Settings"
echo "installed. On a first install also: turn on Ask agent in Accessibility settings, pick it under Settings > Default apps > Assist app, and check Termux has node, pi and OPENROUTER_API_KEY."
