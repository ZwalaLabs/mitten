# Shared helpers for the power-button race scripts. Source it; targets the device named by ANDROID_SERIAL.
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device}"
adb() { command adb -s "$ANDROID_SERIAL" "$@"; }
D=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
LOGDIR=${LOGDIR:-${TMPDIR:-/tmp}/mitten-race}
mkdir -p "$LOGDIR"
focus() { adb shell dumpsys window | grep -m1 mCurrentFocus | sed 's/.*u0 //;s/}//'; }
awake() { adb shell dumpsys power | grep -q 'mWakefulness=Awake'; }
# Active recordings, from AudioService's live list (not its event history).
recording() { adb shell dumpsys audio | sed -n '/RecordActivityMonitor dump/,/Audio event log/p' | grep -c 'riid'; }
unlock() { adb shell input keyevent KEYCODE_WAKEUP; sleep 0.8; adb shell input swipe 360 1400 360 400 300; sleep 1.5; }
home() { focus | grep -q AskActivity && { adb shell input keyevent KEYCODE_BACK; sleep 0.6; }; adb shell input keyevent KEYCODE_HOME; sleep 0.5; }
# Milliseconds of the day from "MM-DD HH:MM:SS.mmm" or AudioService's "MM-DD HH:MM:SS:mmm".
ms() { echo "$1" | awk '{split($2,t,/[:.]/); print ((t[1]*60+t[2])*60+t[3])*1000+t[4]}'; }
