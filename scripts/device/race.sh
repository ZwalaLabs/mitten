#!/bin/bash
# race.sh <ms> [trials]: (WAIT=<s> before unlocking, default 4) holds power for <ms> on an unlocked phone (no screen lock) and reports, per trial,
# whether it slept, whether an ASSIST started after "Going to sleep", whether the mic opened, and what shows after unlock.
. "$(dirname "$0")/lib.sh"
ms=$1; n=${2:-1}; bad=0
for t in $(seq 1 "$n"); do
  adb logcat -b all -c 2>/dev/null
  "$D/hold.sh" "$ms"
  sleep 2.5
  L=$(adb logcat -b all -d -v time)
  sl=$(grep -c 'Going to sleep due to power_button' <<<"$L")
  late=$(awk '/Going to sleep due to power_button/{s=1} s && /START u0 \{act=android.intent.action.ASSIST/{c++} END{print c+0}' <<<"$L")
  li=$(grep -c 'RecognitionService#onStartListening' <<<"$L")
  sk=$(grep -c 'assist skipped: screen off' <<<"$L")
  line="$ms #$t sleep=$sl assist_after_sleep=$late skipped=$sk listen=$li"
  if [ "$sl" -gt 0 ]; then
    sleep "${WAIT:-4}"
    unlock
    f=$(focus); r=$(recording)
    line="$line after_unlock=${f##*/} recording=$r"
    { echo "$f" | grep -q AskActivity || [ "$r" -gt 0 ] || [ "$late" -gt 0 ]; } && { bad=$((bad+1)); echo "$L" > "$LOGDIR/race_${ms}_$t.txt"; }
  fi
  echo "$line"
  home
done
echo "$ms: $bad bad of $n"
