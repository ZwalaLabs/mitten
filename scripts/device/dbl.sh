#!/bin/bash
# dbl.sh <hold_ms> <gap_s>: a hold that opens the listening sheet, then a short press that locks the phone.
# Reports whether the sheet finished and how long after "Going to sleep" the mic closed.
. "$(dirname "$0")/lib.sh"
ms=$1; gap=$2
adb logcat -b all -c 2>/dev/null
adb shell "CLASSPATH=/data/local/tmp/hold.dex app_process / Hold 26 $ms; sleep $gap; CLASSPATH=/data/local/tmp/hold.dex app_process / Hold 26 150" >/dev/null
sleep 4
L=$(adb logcat -b all -d -v time)
sl=$(grep -m1 'Going to sleep due to power_button' <<<"$L" | cut -c1-18)
off=$(grep -m1 'DisplayPowerController.*updatePowerState: state = 1' <<<"$L" | cut -c1-18)
fin=$(grep -m1 -E 'am_(finish|destroy)_activity.*AskActivity' <<<"$L" | cut -c1-18)
start=$(grep -m1 'RecognitionService#onStartListening' <<<"$L" | cut -c1-18)
stop=$(adb shell dumpsys audio | grep 'rec stop' | grep googlequicksearchbox | tail -1 | cut -c1-18)
r=$(recording)
echo "$L" > "$LOGDIR/dbl_${ms}_$gap.txt"
d=""; [ -n "$sl" ] && [ -n "$stop" ] && d=$(( $(ms "$stop") - $(ms "$sl") ))
o=""; [ -n "$off" ] && [ -n "$stop" ] && o=$(( $(ms "$stop") - $(ms "$off") ))
echo "hold=$ms gap=$gap listen_at=${start:-none} sleep_at=${sl:-none} display_off_at=${off:-none} sheet_finished=${fin:-no} mic_stop_at=${stop:-none}"
echo "  mic_stop_after_sleep=${d:-?}ms mic_stop_after_display_off=${o:-?}ms recording_now=$r"
unlock
echo "after unlock: $(focus) recording=$(recording)"
home
